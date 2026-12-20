<#
.SYNOPSIS
  Self-contained tests for tools/mc-check (no Pester, no Minecraft). The end-to-end cases run the real runner against a
  stub CMA repository (scripts that log their arguments and answer with canned JSON), so no client is ever started.
  Run: pwsh -NoProfile -File tools/tests/mc-check.tests.ps1
#>
$ErrorActionPreference = 'Stop'
$toolDir = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../mc-check'))
$runner = Join-Path $toolDir 'Invoke-McCheck.ps1'
. (Join-Path $toolDir 'McCheck.Lib.ps1')
. (Join-Path $toolDir 'McCheck.Session.ps1')
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('mc-check-tests-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $testRoot | Out-Null
$failures = 0

function Assert($Condition, [string]$Message) { if (-not $Condition) { throw $Message } }
function AssertEqual($Actual, $Expected, [string]$What) {
    if ("$Actual" -ne "$Expected") { throw "$What`: expected '$Expected', got '$Actual'" }
}
function Case([string]$Name, [scriptblock]$Test) {
    if ($env:MC_CHECK_TEST_ONLY -and $Name -notmatch $env:MC_CHECK_TEST_ONLY) { return }
    try { & $Test; Write-Output "PASS $Name" }
    catch { $script:failures++; Write-Output "FAIL ${Name}: $($_.Exception.Message)" }
}
function Expect-SpecError([scriptblock]$Block, [string]$Pattern) {
    try { & $Block } catch {
        if ($_.FullyQualifiedErrorId -ne 'McSpec') { throw "expected a spec error, got: $($_.Exception.Message)" }
        if ($_.Exception.Message -notmatch $Pattern) { throw "spec error '$($_.Exception.Message)' does not match /$Pattern/" }
        return
    }
    throw 'expected a spec error, none was thrown'
}
function Write-Text([string]$Path, [string]$Text) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    [IO.File]::WriteAllText($Path, $Text, [Text.UTF8Encoding]::new($false))
}
function ConvertFrom-TestJson([string]$Text) { ConvertFrom-Json -InputObject $Text -AsHashtable }

# ---- stub CMA repository ---------------------------------------------------------------------------------------
$repo = Join-Path $testRoot 'cma'
Write-Text (Join-Path $repo 'scripts/cma-instance.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$Instance, [string]$TimeoutSec, [string]$Jar, [string]$Match)
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value "instance`t$Operation`t$Instance`t$Jar`t$Match" -Encoding utf8
Write-Output 'launcher chatter {x}'
if ($Operation -eq 'quit') {
    if ($env:MCCHECK_STUB_QUIT_FAIL) { Write-Output '{"exited":false,"pid":4242}'; exit 1 }
    Write-Output '{"instance":"stub","exited":true}'; exit 0
}
Write-Output '{"ok":true}'
'@
Write-Text (Join-Path $repo 'scripts/cma-fast-session.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$InstanceName, [string]$WorldName, [string]$WorldFolderId, [string]$LaunchTimeoutSeconds, [string]$WorldTimeoutSeconds, [switch]$MenuOnly)
$mode = if ($MenuOnly) { 'menu' } else { 'world' }
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value "ready`t$InstanceName`t$WorldName`t$WorldFolderId`t$mode" -Encoding utf8
if ($env:MCCHECK_STUB_READY_FAIL) { Write-Output 'no world'; exit 1 }
if ($MenuOnly) { Write-Output 'menu { "playerPresent": false }'; exit 0 }
if ($env:MCCHECK_STUB_CRASH) {
    $dir = Join-Path $env:MCCHECK_STUB_GAMEDIR 'crash-reports'
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    Set-Content -LiteralPath (Join-Path $dir 'crash-new.txt') -Value 'boom'
}
Write-Output 'text before { "playerPresent": true }'
'@
Write-Text (Join-Path $repo 'scripts/cma-agent.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$InstanceName, [string]$Action, [string]$ArgumentsJson)
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value "agent`t$Action`t$ArgumentsJson" -Encoding utf8
Write-Output 'bridge chatter {not json}'
$a = if ($ArgumentsJson) { $ArgumentsJson | ConvertFrom-Json } else { $null }
$status = 'SUCCEEDED'; $feedback = @('ok'); $data = @{ routing = 'local' }
if ($Action -eq 'command') {
    $c = [string]$a.command
    if ($c -match 'always-fail') { $status = 'FAILED'; $feedback = @('Unknown command') }
    elseif ($c -match 'flaky') {
        $counter = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'flaky.count'
        $n = if (Test-Path -LiteralPath $counter) { [int](Get-Content -LiteralPath $counter) } else { 0 }
        $n++; Set-Content -LiteralPath $counter -Value $n
        if ($n -lt 2) { $status = 'FAILED' }
    }
    elseif ($c -match 'rejected') { $data.routing = 'rejected' }
    elseif ($c -match '^data get') { $feedback = @('Entity data: [{id:"minecraft:glass_bottle"}]') }
}
if ($Action -eq 'observe.capture') {
    $data.imagePath = 'C:/shots/shot.png'
    if ($env:MCCHECK_STUB_IMAGE_DIR) {
        # Hands out img1.png, img2.png ... in turn (a different image per capture).
        $counter = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'capture.count'
        $n = if (Test-Path -LiteralPath $counter) { [int](Get-Content -LiteralPath $counter) } else { 0 }
        $n++; Set-Content -LiteralPath $counter -Value $n
        $data.imagePath = (Join-Path $env:MCCHECK_STUB_IMAGE_DIR "img$n.png")
    }
}
if ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_SCREEN) {
    # A pause-menu-like screen, in the 1.18.2 shape (data.screen.*, actionable) or the 26.x shape (flat, active + visible).
    $buttons = @(
        @{ id = 'pausescreen.button.options.aa11'; text = 'Options...'; x = 100; y = 60; width = 200; height = 20 },
        @{ id = 'pausescreen.button.disabled.bb22'; text = 'Disabled'; x = 100; y = 90; width = 200; height = 20; off = $true },
        @{ id = 'pausescreen.button.back.cc33'; text = 'Back to Game'; x = 100; y = 30; width = 200; height = 20 })
    $data.widgets = @(foreach ($b in $buttons) {
            if ($env:MCCHECK_STUB_FLAT) { @{ id = $b.id; text = $b.text; x = $b.x; y = $b.y; width = $b.width; height = $b.height; active = (-not $b.off); visible = $true } }
            else { @{ id = $b.id; text = $b.text; x = $b.x; y = $b.y; width = $b.width; height = $b.height; actionable = (-not $b.off) } }
        }) + @(@{ id = 'pausescreen.listener.x'; text = ''; actionable = $false })
    if ($env:MCCHECK_STUB_FLAT) { $data.class = 'net.minecraft.client.gui.screens.PauseScreen'; $data.title = 'Game Menu' }
    else { $data.screen = @{ className = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu' } }
    $data.text = @(
        @{ source = 'font'; text = 'Game Menu'; x = 140; y = 10; color = 16777215 },
        @{ source = 'font'; text = 'S-P12'; x = 10; y = 20; color = 0 },
        @{ source = 'tooltip'; text = 'S-P99'; x = 10; y = 30; color = 0 })
}
if ($Action -eq 'world.inspect.block') {
    # A crop that grows one stage per call, so a retrying expectation has something to wait for.
    $counter = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'age.count'
    $n = if (Test-Path -LiteralPath $counter) { [int](Get-Content -LiteralPath $counter) } else { 0 }
    $n++; Set-Content -LiteralPath $counter -Value $n
    $data.id = 'minecraft:wheat'; $data.properties = @{ age = [string]$n }
}
if ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_EXPERIMENTAL -and $env:MCCHECK_STUB_FLAT -and -not (Test-Path -LiteralPath (Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'experimental.clicked'))) {
    # The 26.x CMA editions answer screen.inspect flat (data.class / data.title), widgets with active + visible.
    $data.class = 'net.minecraft.client.gui.screens.ConfirmScreen'; $data.title = 'Worlds using Experimental Settings are not supported'
    $data.widgets = @(
        @{ text = 'Create Backup and Load'; x = 10; y = 100; width = 100; height = 20; active = $true; visible = $true },
        @{ text = "I Know What I'm Doing!"; x = 200; y = 100; width = 100; height = 20; active = $true; visible = $true },
        @{ text = 'Cancel'; x = 100; y = 130; width = 100; height = 20; active = $true; visible = $true })
}
elseif ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_EXPERIMENTAL -and -not (Test-Path -LiteralPath (Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'experimental.clicked'))) {
    $data.screen = @{ className = 'net.minecraft.client.gui.screens.ConfirmScreen'; title = 'Experimental Settings' }
    $data.widgets = @(
        @{ text = 'Cancel'; x = 10; y = 100; width = 100; height = 20; actionable = $true },
        @{ text = 'Proceed'; x = 200; y = 100; width = 100; height = 20; actionable = $true })
}
if ($Action -eq 'wait.world') {
    # Like CMA: the world stays unloaded while the experimental dialog is open (until the stub ui.click writes the
    # marker) or while a launch is stuck on another screen.
    $marker = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'experimental.clicked'
    if ($env:MCCHECK_STUB_STUCK -or ($env:MCCHECK_STUB_EXPERIMENTAL -and -not (Test-Path -LiteralPath $marker))) { $status = 'FAILED' }
}
if ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_STUCK) {
    $data.screen = @{ className = 'net.minecraft.client.gui.screens.AlertScreen'; title = 'Something unexpected' }
    $data.widgets = @(@{ text = 'Back'; x = 10; y = 100; width = 100; height = 20; actionable = $true })
}
if ($Action -eq 'ui.click' -and $env:MCCHECK_STUB_EXPERIMENTAL) {
    Set-Content -LiteralPath (Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'experimental.clicked') -Value $ArgumentsJson
}
if ($Action -eq 'client.disconnect' -and $env:MCCHECK_STUB_DISCONNECT_FAIL) { $status = 'FAILED' }
if ($Action -eq 'command' -and $env:MCCHECK_STUB_LOG_APPEND) {
    Add-Content -LiteralPath (Join-Path $env:MCCHECK_STUB_GAMEDIR 'logs/latest.log') -Value '[12:10:00] [Render thread/ERROR] [mymod]: appended error' -Encoding utf8
}
$data.feedback = $feedback
[pscustomobject]@{ status = $status; message = ''; data = $data } | ConvertTo-Json -Depth 5
'@
Write-Text (Join-Path $repo 'scripts/cma-native-plan.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$InstanceName, [string]$File, [string]$Chunk, [string]$FeedbackTicks, [string]$OnFailure, [switch]$Json)
$lines = @(Get-Content -LiteralPath $File)
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value ("plan`t" + ($lines -join ' ; ')) -Encoding utf8
$failed = @()
for ($i = 0; $i -lt $lines.Count; $i++) { if ($lines[$i] -match 'badcmd') { $failed += [ordered]@{ line = $i + 1; command = $lines[$i]; reason = 'stub failure' } } }
Write-Output 'plan chatter'
[ordered]@{ ok = ($failed.Count -eq 0); exitCode = [int]($failed.Count -gt 0); chunks = @([ordered]@{ failures = $failed }); failedSteps = $failed.Count; chunksNotRun = 0 } | ConvertTo-Json -Depth 6
exit ([int]($failed.Count -gt 0))
'@

function New-TestLevelDat([string]$Path, [string]$Name) {
    function Bytes-OfString([string]$Text) { $raw = [Text.Encoding]::UTF8.GetBytes($Text); , [byte[]](@(0, $raw.Length) + $raw) }
    $nbt = [System.Collections.Generic.List[byte]]::new()
    $nbt.AddRange([byte[]]@(10, 0, 0))                                         # root compound, empty name
    $nbt.AddRange([byte[]]@(10)); $nbt.AddRange((Bytes-OfString 'Data'))      # Data compound
    $nbt.AddRange([byte[]]@(8)); $nbt.AddRange((Bytes-OfString 'LevelName')); $nbt.AddRange((Bytes-OfString $Name))
    $nbt.AddRange([byte[]]@(0, 0))                                             # end Data, end root
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    $file = [IO.File]::Create($Path)
    $zip = [IO.Compression.GZipStream]::new($file, [IO.Compression.CompressionMode]::Compress)
    $zip.Write($nbt.ToArray(), 0, $nbt.Count); $zip.Dispose(); $file.Dispose()
}

function New-TestGame([string]$Name) {
    $game = Join-Path $testRoot "$Name/game"
    New-TestLevelDat (Join-Path $game 'saves/Source World/level.dat') 'Source Name'
    Write-Text (Join-Path $game 'saves/Source World/region/r.0.0.mca') 'region data'
    Write-Text (Join-Path $game 'cache/old.bin') 'old'
    Write-Text (Join-Path $game 'cache/data.bin') 'runtime cache'
    Write-Text (Join-Path $game 'logs/latest.log') @'
[12:00:01] [Render thread/ERROR] [mymod]: Failed to load recipe 123 for 3f2504e0-4f89-11d3-9a0c-0305e82c3301
[12:00:02] [Render thread/ERROR] [mymod]: Failed to load recipe 456 for 3f2504e0-4f89-11d3-9a0c-0305e82c3302
[12:00:03] [Server thread/INFO] [mymod]: BDRE ready
[12:00:04] [main/ERROR] [other]: unrelated Exception here
	at com.mymod.Foo.bar(Foo.java:12)
'@
    return $game
}

function Invoke-Runner([string[]]$Arguments, [hashtable]$Env = @{}) {
    $start = [Diagnostics.ProcessStartInfo]::new((Get-Process -Id $PID).Path)
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    # The stub CMA scripts answer as processes, so the runner uses the process transport unless a case asks for HTTP.
    if ($Arguments -notcontains '-Transport') { $Arguments = @($Arguments) + @('-Transport', 'process') }
    foreach ($arg in (@('-NoProfile', '-NonInteractive', '-File', $runner) + $Arguments)) { $start.ArgumentList.Add($arg) }
    foreach ($key in $Env.Keys) { $start.Environment[$key] = [string]$Env[$key] }
    $process = [Diagnostics.Process]::Start($start)
    $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $result = @{ Code = $process.ExitCode; Out = $out.Result; Err = $err.Result }
    $process.Dispose()
    return $result
}

function Get-StubLog([string]$Path) { if (Test-Path -LiteralPath $Path) { @(Get-Content -LiteralPath $Path) } else { @() } }

$mainSpec = @'
{
  "instance": "Stub Inst",
  "jar": "${jarPath}",
  "installMatch": "mymod-*.jar",
  "vars": { "loader": "neoforge", "block": "minecraft:stone" },
  "world": { "name": "Run World", "copyFrom": "Source World" },
  "cleanBefore": ["cache/old.bin"],
  "options": { "settleMs": 0, "retryDelayMs": 10, "checkRetries": 1 },
  "setup": ["gamerule doFireTick false", "weather clear"],
  "steps": [
    { "tp": "1 2 3 0 0" },
    { "cmd": "setblock 1 2 3 ${block}" },
    { "sleepMs": 10 },
    { "check": { "name": "block placed (${loader})", "execute": "if block 1 2 3 ${block}" } },
    { "check": { "name": "flaky check", "execute": "if flaky" } },
    { "check": { "name": "quoted nbt", "execute": "if data block 1 2 3 DisplayedItem{id:\"minecraft:pig_spawn_egg\"}" } },
    { "checkData": { "name": "inventory has bottle", "command": "data get entity @s Inventory", "expectContains": "glass_bottle", "expectNotContains": "diamond" } },
    { "use": { "item": "minecraft:pig_spawn_egg", "aim": [302, -60, "${x}"], "expectedId": "mymod:pillar", "settleMs": 0 } },
    { "capture": { "name": "shot1", "reason": "first" } },
    { "repeat": { "times": 2, "steps": [ { "cmd": "say hi ${n}" } ] } },
    { "cmd": "badcmd one" }
  ],
  "log": { "mustMatch": ["mymod"], "showPatterns": ["BDRE"], "failOnErrors": false },
  "collect": [ { "from": "cache/data.bin", "to": "out/data.bin" } ]
}
'@

# =================================================================================================================
Case 'mixed output: JSON is taken from the first complete object' {
    $o = ConvertFrom-McMixedJson "launcher says {x} and {not json}`nmore {`n{`"a`":1,`"b`":{`"c`":[1,2]},`"s`":`"}{`"}`ntrailing {"
    AssertEqual $o.a 1 'a'; AssertEqual $o.b.c.Count 2 'nested'; AssertEqual $o.s '}{' 'braces inside a string'
    Assert ($null -eq (ConvertFrom-McMixedJson 'no json here')) 'text without JSON gives $null'
    Assert ($null -eq (ConvertFrom-McMixedJson '')) 'empty gives $null'
    $multi = ConvertFrom-McMixedJson "line1`n{`n  `"status`": `"SUCCEEDED`",`n  `"data`": { `"feedback`": [`"a`", `"b`"] }`n}"
    AssertEqual (Get-McFeedbackText $multi) 'a b' 'feedback'
}

Case 'variables: plain, dotted, arithmetic, env, escape' {
    $vars = @{ loader = 'fabric'; c = @{ x = 10; y = -8; id = 'm:b' }; n = 2 }
    AssertEqual (Expand-McString 'a-${loader}-b' $vars) 'a-fabric-b' 'plain'
    AssertEqual (Expand-McString '${c.x} ${c.y+2} ${c.y - 2} ${n*3}' $vars) '10 -6 -10 6' 'dotted and arithmetic'
    AssertEqual (Expand-McString '$${literal} ${c.id}' $vars) '${literal} m:b' 'escape'
    $env:MC_CHECK_TEST_VAR = 'envvalue'
    AssertEqual (Expand-McString '${env:MC_CHECK_TEST_VAR}/x' $vars) 'envvalue/x' 'env'
    Remove-Item Env:MC_CHECK_TEST_VAR
    AssertEqual (Expand-McString 'no variables $ here' $vars) 'no variables $ here' 'lone dollar'
    $deep = Expand-McValue @{ a = @('${loader}', @{ b = '${n}' }) } $vars
    AssertEqual $deep.a[0] 'fabric' 'list'; AssertEqual $deep.a[1].b '2' 'nested object'
    $typed = Expand-McValue @{ x = '${c.x}'; t = 'p${c.x}' } $vars -Typed
    Assert ($typed.x -is [int]) 'typed number'; Assert ($typed.t -is [string]) 'mixed text stays text'
}

Case 'variables: undefined names and bad arithmetic are spec errors' {
    Expect-SpecError { Expand-McString 'x ${missing} y' @{} } "undefined variable 'missing'"
    Expect-SpecError { Expand-McString '${c.nope}' @{ c = @{ x = 1 } } } "c\.nope"
    Expect-SpecError { Expand-McString '${t+1}' @{ t = 'abc' } } 'not a number'
    Expect-SpecError { Expand-McString '${env:MC_CHECK_SURELY_UNSET_VAR}' @{} } 'not set'
    Expect-SpecError { Expand-McString '${a b}' @{} } 'cannot evaluate'
}

Case '-Var parsing: repeated, comma-joined, JSON' {
    $m = ConvertTo-McVarMap @('a=1', 'b=two words') ''
    AssertEqual $m.a '1' 'a'; AssertEqual $m.b 'two words' 'b'
    $m = ConvertTo-McVarMap @('a=1,b=x=y,c=1,2') ''
    AssertEqual $m.a '1' 'comma a'; AssertEqual $m.b 'x=y' 'value with ='; AssertEqual $m.c '1,2' 'value with a comma'
    $m = ConvertTo-McVarMap @('a=1') '{"a":"2","j":"3"}'
    AssertEqual $m.a '2' 'json wins'; AssertEqual $m.j '3' 'json var'
    Expect-SpecError { ConvertTo-McVarMap @('novalue') '' } 'key=value'
    Expect-SpecError { ConvertTo-McVarMap @('1bad=x') '' } 'not a valid variable name'
    Expect-SpecError { ConvertTo-McVarMap @() '[1]' } 'JSON object'
}

Case 'validation: good specs pass' {
    $spec = ConvertFrom-TestJson $mainSpec
    $problems = Test-McSpec $spec
    Assert ($problems.Count -eq 0) "unexpected problems: $($problems -join '; ')"
    foreach ($example in Get-ChildItem (Join-Path $toolDir 'examples') -Filter '*.spec.json') {
        $problems = Test-McSpec (Read-McSpec $example.FullName)
        Assert ($problems.Count -eq 0) "$($example.Name): $($problems -join '; ')"
    }
}

Case 'validation: bad specs name the problem' {
    $base = { ConvertFrom-TestJson $mainSpec }
    $table = @(
        @{ Edit = { param($s) $s.typo = 1 }; Expect = "unknown key 'typo'" }
        @{ Edit = { param($s) $s.Remove('steps') }; Expect = 'spec.steps: required' }
        @{ Edit = { param($s) $s.Remove('world') }; Expect = 'spec.world: required' }
        @{ Edit = { param($s) $s.world.Remove('name') }; Expect = 'spec.world.name' }
        @{ Edit = { param($s) $s.world.renameLevel = $true; $s.world.Remove('copyFrom') }; Expect = 'only apply together with copyFrom' }
        @{ Edit = { param($s) $s.steps = @(@{ cmd = 'a'; tp = '1 2 3' }) }; Expect = 'exactly one of' }
        @{ Edit = { param($s) $s.steps = @(@{ wait = 1 }) }; Expect = 'exactly one of' }
        @{ Edit = { param($s) $s.steps = @(@{ cmd = 'a'; extra = 1 }) }; Expect = "unknown key 'extra'" }
        @{ Edit = { param($s) $s.steps = @(@{ check = @{ name = 'n' } }) }; Expect = "'execute' must be" }
        @{ Edit = { param($s) $s.steps = @(@{ checkData = @{ name = 'n'; command = 'data get x' } }) }; Expect = 'needs expectContains' }
        @{ Edit = { param($s) $s.steps = @(@{ use = @{ aim = @(1, 2) } }) }; Expect = 'three numbers' }
        @{ Edit = { param($s) $s.steps = @(@{ repeat = @{ times = 0; steps = @() } }) }; Expect = 'times must be an integer >= 1' }
        @{ Edit = { param($s) $s.steps = @(@{ forEach = @{ as = 'x'; steps = @() } }) }; Expect = 'exactly one of file or items' }
        @{ Edit = { param($s) $s.steps = @(@{ sleepMs = -5 }) }; Expect = 'integer >= 0' }
        @{ Edit = { param($s) $s.steps = @(@{ check = @{ name = 'n'; execute = 'if x'; onFail = @(@{ sleepMs = 1 }) } }) }; Expect = 'only cmd and action' }
        @{ Edit = { param($s) $s.options.settleMs = 'soon' }; Expect = 'options.settleMs' }
        @{ Edit = { param($s) $s.options.bogus = 1 }; Expect = "unknown key 'bogus'" }
        @{ Edit = { param($s) $s.log.groupBy = @('colors') }; Expect = "unknown normaliser 'colors'" }
        @{ Edit = { param($s) $s.log.failOnErrors = 'yes' }; Expect = 'failOnErrors' }
        @{ Edit = { param($s) $s.collect = @(@{ from = 'a' }) }; Expect = 'to must be a path' }
        @{ Edit = { param($s) $s.vars = @{ 'bad name' = 1 } }; Expect = 'not a valid variable name' }
        @{ Edit = { param($s) $s.setup = @(1) }; Expect = 'spec.setup' }
    )
    foreach ($row in $table) {
        $spec = & $base
        & $row.Edit $spec
        $problems = Test-McSpec $spec
        Assert ($problems.Count -gt 0) "no problem found for: $($row.Expect)"
        Assert (($problems -join "`n") -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)' in: $($problems -join '; ')"
    }
    Assert ((Test-McSpec @(1)).Count -eq 1) 'a non-object spec is one error'
}

Case 'schema file matches the validator' {
    $schema = Get-Content -LiteralPath (Join-Path $toolDir 'mc-check.schema.json') -Raw | ConvertFrom-Json -AsHashtable
    $schemaTop = @($schema.properties.Keys | Sort-Object)
    AssertEqual ($schemaTop -join ',') (($script:McTopKeys | Sort-Object) -join ',') 'top-level keys'
    AssertEqual (@($schema.properties.options.properties.Keys | Sort-Object) -join ',') (($script:McOptionKeys | Sort-Object) -join ',') 'option keys'
    AssertEqual (@($schema.properties.log.properties.Keys | Sort-Object) -join ',') (($script:McLogKeys | Sort-Object) -join ',') 'log keys'
    $schemaKinds = @($schema.definitions.step.oneOf | ForEach-Object { $_.required[0] } | Sort-Object)
    AssertEqual ($schemaKinds -join ',') (($script:McStepKinds.Keys | Sort-Object) -join ',') 'step kinds'
    AssertEqual (@($schema.properties.log.properties.groupBy.items.enum | Sort-Object) -join ',') (($script:McGroupByNames | Sort-Object) -join ',') 'groupBy names'
    $example = Get-Content -LiteralPath (Join-Path $toolDir 'examples/alias-removal.spec.json') -Raw
    $valid = $null
    try { $valid = Test-Json -Json $example -SchemaFile (Join-Path $toolDir 'mc-check.schema.json') -ErrorAction Stop } catch { $valid = $_.Exception.Message }
    Assert ($valid -eq $true) "example does not satisfy the schema: $valid"
    Assert (-not (Test-Json -Json '{"world":{"name":"w"},"steps":[{"cmd":"x","tp":"1 2 3"}]}' -SchemaFile (Join-Path $toolDir 'mc-check.schema.json') -ErrorAction SilentlyContinue)) 'schema rejects a step with two kinds'
}

Case 'step expansion: repeat, forEach (inline and file), tp, typed aim' {
    $options = Get-McDefaultOptions
    $vars = @{ base = 5 }
    $file = Join-Path $testRoot 'items.json'
    Write-Text $file '[{"id":"a","x":1},{"id":"b","x":2}]'
    $steps = @(
        @{ tp = '1 ${base+1} 3' },
        @{ tp = '1 2 3 90 45' },
        @{ repeat = @{ times = 2; steps = @(@{ cmd = '/say ${n}/${i}' }) } },
        @{ forEach = @{ items = @(@{ id = 'p'; x = '7' }); as = 'it'; steps = @(@{ cmd = 'give ${it.id} ${it.x} ${i}' }) } },
        @{ forEach = @{ file = $file; as = 'f'; steps = @(@{ check = @{ name = 'c ${f.id}'; execute = 'if block ${f.x} 0 0 stone'; retries = 3 } }) } },
        @{ use = @{ item = 'm:i'; aim = @('${base}', -61, 2.5) } },
        @{ action = @{ id = 'world.inspect.blocks'; args = @{ radius = '${base}'; selector = '*' }; name = 'inspect' } },
        @{ capture = @{ name = 'shot' } }
    )
    $ops = Expand-McSteps -Steps $steps -Vars $vars -BaseDir $testRoot -Options $options
    AssertEqual $ops.Count 10 'op count'
    AssertEqual $ops[0].command 'tp @s 1 6 3' 'tp'
    AssertEqual $ops[1].command 'tp @s 1 2 3 90 45' 'tp with rotation'
    AssertEqual $ops[2].command 'say 1/0' 'repeat 1'; AssertEqual $ops[3].command 'say 2/1' 'repeat 2'
    AssertEqual $ops[4].command 'give p 7 0' 'inline forEach'
    AssertEqual $ops[5].name 'c a' 'file forEach name'; AssertEqual $ops[5].command 'execute if block 1 0 0 stone' 'check command'
    AssertEqual $ops[5].retries 3 'explicit retries'; $plain = Expand-McSteps @(@{ check = @{ name = 'n'; execute = 'if x' } }) $vars $testRoot $options
    AssertEqual $plain[0].retries 1 'default retries'
    AssertEqual ($ops[7].aim -join ',') '5,-61,2.5' 'aim'; Assert ($ops[7].aim[0] -is [int]) 'aim is numeric'
    Assert ($ops[8].args.radius -is [int]) 'action arg typed'
    AssertEqual $ops[9].reason 'shot' 'capture reason defaults to the name'
    Expect-SpecError { Expand-McSteps @(@{ tp = '1 2' }) $vars $testRoot $options } 'steps\[0\]: tp must be'
    Expect-SpecError { Expand-McSteps @(@{ cmd = 'a'; ticks = 'x' }) $vars $testRoot $options } 'ticks'
    Expect-SpecError { Expand-McSteps @(@{ cmd = 'x ${nope}' }) $vars $testRoot $options } "steps\[0\]: .*undefined variable 'nope'"
    Expect-SpecError { Expand-McSteps @(@{ forEach = @{ file = 'missing.json'; as = 'z'; steps = @() } }) $vars $testRoot $options } 'file not found'
}

Case 'adjacent commands are batched, other steps break the batch' {
    $options = Get-McDefaultOptions
    $ops = Expand-McSteps -Steps @(@{ cmd = 'a' }, @{ tp = '1 2 3' }, @{ sleepMs = 1 }, @{ cmd = 'b' }, @{ cmd = 'c' }, @{ check = @{ name = 'n'; execute = 'if x' } }, @{ cmd = 'solo' }) -Vars @{} -BaseDir $testRoot -Options $options
    $merged = Merge-McCommandBatches $ops 3
    AssertEqual ($merged | ForEach-Object { $_.kind }) 'batch sleep batch check command' 'kinds'
    AssertEqual $merged[0].file 'batch-003.txt' 'first batch file'; AssertEqual $merged[2].file 'batch-004.txt' 'second batch file'
    AssertEqual @($merged[0].commands).Count 2 'batch size'
}

Case 'call construction: arguments are passed as separate values' {
    $spec = ConvertFrom-TestJson $mainSpec
    $specPath = Join-Path $testRoot 'built.spec.json'
    Write-Text $specPath $mainSpec
    $ctx = New-McContext -Spec $spec -SpecPath $specPath -Overrides @{ jarPath = 'C:\mods\my mod.jar'; x = '304' } -CmaRepo $repo -GameDir (Join-Path $testRoot 'nogame') -WorkDir (Join-Path $testRoot 'work')
    $plan = Get-McCallPlan $ctx
    AssertEqual $plan[0].Phase 'quit-before' 'first phase'; AssertEqual $plan[$plan.Count - 1].Phase 'quit-after' 'last phase'
    $install = $plan | Where-Object Phase -eq 'install'
    AssertEqual ($install.Args -join '|') 'install-mod|-Instance|Stub Inst|-Jar|C:\mods\my mod.jar|-Match|mymod-*.jar' 'install args'
    $ready = $plan | Where-Object Phase -eq 'ready'
    AssertEqual ($ready.Args -join '|') 'ready|-InstanceName|Stub Inst|-WorldName|Run World|-WorldTimeoutSeconds|75' 'ready args (75 s default world wait)'
    $click = $plan | Where-Object Label -eq 'use: click'
    $json = ConvertFrom-TestJson $click.Args[6]
    AssertEqual $json.z 304 'click z'; AssertEqual $json.expectedId 'mymod:pillar' 'click expectedId'
    Assert ($json.z -is [int] -or $json.z -is [long]) 'z is numeric in the JSON'
    $quoted = $plan | Where-Object Label -eq 'check: quoted nbt'
    AssertEqual (ConvertFrom-TestJson $quoted.Args[6]).command 'execute if data block 1 2 3 DisplayedItem{id:"minecraft:pig_spawn_egg"}' 'quotes survive'
    $setupBatch = @($plan | Where-Object { $_.Phase -eq 'setup' })
    AssertEqual $setupBatch.Count 1 'setup is one native-plan call'
    AssertEqual $setupBatch[0].Args[0] 'commands' 'native plan operation'
    Assert ($setupBatch[0].Args -contains '-Json') 'native plan asked for JSON'
    $vars = $ctx.Vars
    AssertEqual $vars.instance 'Stub Inst' 'builtin instance'; AssertEqual $vars.world 'Run World' 'builtin world'
}

Case 'instance and jar resolution order' {
    $spec = ConvertFrom-TestJson '{"instance":"A","jar":"default.jar","jars":{"B":"b.jar"},"vars":{"l":"x"},"world":{"name":"W"},"steps":[{"cmd":"say ${instance}"}]}'
    $p = Join-Path $testRoot 'order.spec.json'; Write-Text $p '{}'
    $args1 = @{ Spec = $spec; SpecPath = $p; CmaRepo = $repo; GameDir = $testRoot; WorkDir = $testRoot }
    AssertEqual (New-McContext @args1).Jar 'default.jar' 'spec jar'
    AssertEqual (New-McContext @args1 -Instance 'B').Jar 'b.jar' 'jars[instance]'
    AssertEqual (New-McContext @args1 -Instance 'B' -Jar 'cli.jar').Jar 'cli.jar' '-Jar'
    AssertEqual (New-McContext @args1 -Instance 'B').Ops[0].command 'say B' 'builtin instance var follows -Instance'
    $noInstance = ConvertFrom-TestJson '{"world":{"name":"W"},"steps":[{"cmd":"say x"}]}'
    Expect-SpecError { New-McContext -Spec $noInstance -SpecPath $p -CmaRepo $repo -GameDir $testRoot -WorkDir $testRoot } 'no instance'
    $vref = ConvertFrom-TestJson '{"instance":"Test ${v}","vars":{"v":"Alpha"},"world":{"name":"W"},"steps":[{"cmd":"say x"}]}'
    AssertEqual (New-McContext -Spec $vref -SpecPath $p -CmaRepo $repo -GameDir $testRoot -WorkDir $testRoot).Instance 'Test Alpha' 'instance with a variable'
    AssertEqual (New-McContext -Spec $vref -SpecPath $p -CmaRepo $repo -GameDir $testRoot -WorkDir $testRoot -Overrides @{ v = 'Beta' }).Instance 'Test Beta' '-Var overrides spec vars'
}

Case 'game folder lookup by Prism display name' {
    $prism = Join-Path $testRoot 'prism'
    Write-Text (Join-Path $prism 'instances/folder-id-1/instance.cfg') "InstanceType=OneSix`nname=My Display Name`n"
    New-Item -ItemType Directory -Force -Path (Join-Path $prism 'instances/folder-id-1/.minecraft') | Out-Null
    $found = Resolve-McGameDir -Instance 'My Display Name' -PrismRoot $prism
    Assert $found.Exists 'found by display name'; Assert ($found.Path -like '*folder-id-1*.minecraft') 'path'
    Assert (Resolve-McGameDir -Instance 'folder-id-1' -PrismRoot $prism).Exists 'found by folder id'
    Assert (-not (Resolve-McGameDir -Instance 'nope' -PrismRoot $prism).Exists) 'unknown instance reports not found'
}

Case 'log grouping: normalisation, mustMatch, ignore, stack frames' {
    $lines = @(
        '[12:00:01] [Render thread/ERROR] [mymod]: Failed recipe 12 for 3f2504e0-4f89-11d3-9a0c-0305e82c3301',
        '[12:00:09] [Render thread/ERROR] [mymod]: Failed recipe 987 for 3f2504e0-4f89-11d3-9a0c-0305e82c3302',
        '[12:00:10] [Render thread/ERROR] [mymod]: Different problem 1.5',
        '[12:00:11] [main/ERROR] [other]: unrelated',
        '[12:00:12] [main/WARN] [mymod]: just a warning with Exception text',
        "`tat com.mymod.Foo.bar(Foo.java:12) Exception",
        '[12:00:13] [main/INFO] [mymod]: BDRE one', '[12:00:14] [main/INFO] [mymod]: BDRE two', '[12:00:15] [main/INFO] [mymod]: BDRE three',
        '[12:00:16] [Render thread/ERROR] [mymod]: ignore-me please'
    )
    $log = Get-McDefaultLog; $log.mustMatch = @('mymod'); $log.showPatterns = @('BDRE'); $log.maxShow = 2; $log.ignorePatterns = @('ignore-me')
    $report = Get-McLogReport $lines $log
    AssertEqual $report.Total 4 'total (two grouped, one different, one warning containing Exception)'
    AssertEqual @($report.Groups).Count 3 'groups'
    AssertEqual $report.Groups[0].Count 2 'most frequent group first'
    Assert ($report.Groups[0].Key -match 'Failed recipe # for <uuid>') "normalised key: $($report.Groups[0].Key)"
    AssertEqual @($report.Shown).Count 2 'maxShow'
    $noMust = Get-McDefaultLog
    AssertEqual (Get-McLogReport $lines $noMust).Total 6 'without mustMatch/ignore (unrelated and ignore-me count, stack frame does not)'
    $frames = Get-McDefaultLog; $frames.includeStackFrames = $true
    AssertEqual (Get-McLogReport $lines $frames).Total 7 'stack frames included on request'
    $custom = Get-McDefaultLog; $custom.groupBy = @(); $custom.normalize = @(@{ pattern = 'Failed recipe \d+'; replacement = 'Failed recipe N' })
    AssertEqual (Get-McLogReport @($lines[0], $lines[1]) $custom).Groups.Count 2 'no builtin normalisers keeps timestamps and uuids apart'
    AssertEqual (ConvertTo-McLogKey '[12:00:01] x 5' @('timestamp', 'numbers') @()) 'x #' 'timestamp stripped'
    AssertEqual (ConvertTo-McLogKey '[01Jan2026 12:00:01.123] x   5' @('timestamp', 'numbers', 'whitespace') @()) 'x #' 'long timestamp stripped'
}

Case 'report formatting' {
    $report = @{ spec = 's'; instance = 'i'; world = 'w'; jar = ''; results = @(@{ status = 'PASS'; name = 'ok one'; detail = ''; attempts = 1 }, @{ status = 'FAIL'; name = 'bad one'; detail = 'why'; attempts = 2 })
        screenshots = @(@{ name = 'a'; path = 'C:/a.png' }); log = @{ total = 2; groups = @(@{ count = 2; sample = 'boom' }); shown = @('BDRE') }
        crashes = @(); collected = @(); clientExited = $true; ok = $false; counts = @{ pass = 1; fail = 1; warn = 0 } }
    $text = (Format-McReport $report) -join "`n"
    foreach ($needle in 'PASS  ok one', 'FAIL  bad one [attempt 2]  (why)', 'shot  a: C:/a.png', '2x boom', 'new crash reports: 0', 'RESULT: 1 passed, 1 failed, 0 warning(s) -> FAILED') {
        Assert $text.Contains($needle) "missing '$needle' in:`n$text"
    }
}

Case 'runner -WhatIf: prints the calls, starts nothing, changes nothing' {
    $game = New-TestGame 'whatif'
    $work = Join-Path $testRoot 'whatif/work'
    $logPath = Join-Path $testRoot 'whatif/stub.log'
    $specPath = Join-Path $testRoot 'whatif/main.spec.json'; Write-Text $specPath $mainSpec
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Var', 'jarPath=C:\x\m.jar,x=304', '-WhatIf', '-Json') @{ MCCHECK_STUB_LOG = $logPath }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $plan = ConvertFrom-TestJson $r.Out
    Assert $plan.whatIf 'whatIf flag'; Assert ($plan.calls.Count -gt 10) 'calls listed'
    AssertEqual (@(Get-StubLog $logPath)).Count 0 'no stub was called'
    Assert (-not (Test-Path (Join-Path $game 'saves/Run World'))) 'no world copy was made'
    Assert (Test-Path (Join-Path $game 'cache/old.bin')) 'cleanBefore file untouched'
    Assert (-not (Test-Path $work)) 'no work folder created'
    $text = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Var', 'jarPath=C:\x\m.jar,x=304', '-WhatIf') @{ MCCHECK_STUB_LOG = $logPath }
    Assert ($text.Out -match '\[quit-before\]' -and $text.Out -match 'batch file') 'readable plan'
}

Case 'runner exit 2: bad spec, bad variable, bad file, bad -Var' {
    $game = New-TestGame 'bad'
    $common = @('-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'bad/work'))
    $env = @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'bad/stub.log') }
    $p1 = Join-Path $testRoot 'bad/unknown-key.spec.json'; Write-Text $p1 '{"world":{"name":"w"},"steps":[],"bogus":1}'
    $r = Invoke-Runner (@('-Spec', $p1) + $common) $env; AssertEqual $r.Code 2 'unknown key'; Assert ($r.Err -match "unknown key 'bogus'") $r.Err
    $p2 = Join-Path $testRoot 'bad/undef.spec.json'; Write-Text $p2 '{"instance":"I","world":{"name":"w"},"steps":[{"cmd":"say ${nowhere}"}]}'
    $r = Invoke-Runner (@('-Spec', $p2) + $common) $env; AssertEqual $r.Code 2 'undefined variable'; Assert ($r.Err -match 'nowhere') $r.Err
    $p3 = Join-Path $testRoot 'bad/broken.spec.json'; Write-Text $p3 '{ not json'
    $r = Invoke-Runner (@('-Spec', $p3) + $common) $env; AssertEqual $r.Code 2 'invalid JSON'
    $r = Invoke-Runner (@('-Spec', (Join-Path $testRoot 'bad/missing.json')) + $common) $env; AssertEqual $r.Code 2 'missing file'
    $r = Invoke-Runner (@('-Spec', $p2, '-Var', 'nonsense') + $common) $env; AssertEqual $r.Code 2 'bad -Var'
    $r = Invoke-Runner @('-Spec', $p2, '-CmaRepo', (Join-Path $testRoot 'norepo'), '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'bad/work'), '-Var', 'nowhere=1') $env
    AssertEqual $r.Code 2 'missing CMA repository'; Assert ($r.Err -match 'CMA script not found') $r.Err
    AssertEqual (@(Get-StubLog $env.MCCHECK_STUB_LOG)).Count 0 'nothing was started for a bad spec'
}

Case 'runner end to end (stub CMA): sequence, checks, retry, batches, world copy, log, collect' {
    $game = New-TestGame 'e2e'
    $work = Join-Path $testRoot 'e2e/work'
    $logPath = Join-Path $testRoot 'e2e/stub.log'
    $specPath = Join-Path $testRoot 'e2e/main.spec.json'; Write-Text $specPath $mainSpec
    $jar = Join-Path $testRoot 'e2e/mymod-1.0.jar'; Write-Text $jar 'jar'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Jar', $jar, '-Var', 'x=304', '-Json') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    Assert $report.ok 'report ok'
    $byName = @{}; foreach ($row in $report.results) { $byName[$row.name] = $row }
    AssertEqual $byName['block placed (neoforge)'].status 'PASS' 'variable in a check name'
    AssertEqual $byName['flaky check'].status 'PASS' 'flaky check passes on the retry'; AssertEqual $byName['flaky check'].attempts 2 'attempts'
    AssertEqual $byName['quoted nbt'].status 'PASS' 'quoted check'
    AssertEqual $byName['inventory has bottle'].status 'PASS' 'checkData'
    $warn = @($report.results | Where-Object { $_.status -eq 'WARN' })
    AssertEqual $warn.Count 2 'two warnings (log errors not failing, the failed batch command)'
    Assert (($warn | ForEach-Object { $_.name }) -match 'badcmd one') 'failed batch line is named'
    AssertEqual $report.screenshots[0].path 'C:/shots/shot.png' 'screenshot path'
    AssertEqual $report.log.total 2 'log errors (mustMatch drops the unrelated mod and stack frames)'
    AssertEqual @($report.log.groups).Count 1 'the two numbered errors form one group'
    AssertEqual $report.log.groups[0].count 2 'group count'
    AssertEqual @($report.log.shown).Count 1 'showPatterns line'
    AssertEqual @($report.crashes).Count 0 'no crash'
    AssertEqual $report.clientExited $true 'client exited'
    AssertEqual $report.collected[0].sha256 (Get-FileHash -LiteralPath (Join-Path $work 'out/data.bin') -Algorithm SHA256).Hash 'collected hash'
    AssertEqual (Get-Content -LiteralPath (Join-Path $work 'out/data.bin') -Raw).Trim() 'runtime cache' 'collected content'
    Assert (-not (Test-Path (Join-Path $game 'cache/old.bin'))) 'cleanBefore deleted the file'
    Assert (Test-Path (Join-Path $game 'cache/data.bin')) 'other files kept'

    # World copy: made, marked, renamed.
    $copy = Join-Path $game 'saves/Run World'
    Assert (Test-Path (Join-Path $copy 'mc-check-copy.txt')) 'marker written'
    Assert (Test-Path (Join-Path $copy 'region/r.0.0.mca')) 'world content copied'
    $python = Find-McPython
    AssertEqual (& $python -B (Join-Path $toolDir 'nbt_level_name.py') --get $copy) 'Run World' 'LevelName renamed in the copy'
    AssertEqual (& $python -B (Join-Path $toolDir 'nbt_level_name.py') --get (Join-Path $game 'saves/Source World')) 'Source Name' 'source world untouched'

    # Call sequence as seen by the stubs.
    $log = Get-StubLog $logPath
    $kinds = @($log | ForEach-Object { ($_ -split "`t")[0] + ':' + ($_ -split "`t")[1] })
    AssertEqual $kinds[0] 'instance:quit' 'first call quits'
    AssertEqual $kinds[1] 'instance:install-mod' 'then installs'
    AssertEqual $kinds[2] 'ready:Stub Inst' 'then readies the world'
    AssertEqual $kinds[$kinds.Count - 1] 'instance:quit' 'last call quits'
    $install = ($log[1] -split "`t")
    AssertEqual $install[3] $jar 'jar path with -Jar override'; AssertEqual $install[4] 'mymod-*.jar' 'match glob'
    $plans = @($log | Where-Object { $_ -like 'plan*' })
    AssertEqual $plans.Count 3 'setup batch, tp+cmd batch, repeat+badcmd batch'
    Assert ($plans[0] -match 'gamerule doFireTick false ; weather clear') 'setup batch content'
    Assert ($plans[1] -match 'tp @s 1 2 3 0 0 ; setblock 1 2 3 minecraft:stone') 'first step batch'
    Assert ($plans[2] -match 'say hi 1 ; say hi 2 ; badcmd one') 'third batch'
    $click = @($log | Where-Object { $_ -like "agent`tworld.use.block*" })[0] -split "`t"
    $clickArgs = ConvertFrom-TestJson $click[2]
    AssertEqual $clickArgs.z 304 'use click z from -Var'; AssertEqual $clickArgs.expectedId 'mymod:pillar' 'expectedId'
    $held = @($log | Where-Object { $_ -like "agent`tcommand*pig_spawn_egg*" })
    AssertEqual $held.Count 2 'item replace command (1) and the quoted nbt check (1) mention the egg'
    AssertEqual (@($log | Where-Object { $_ -like "agent`tcommand*flaky*" }).Count) 2 'flaky check was called twice'

    # Second run replaces its own copy; a folder without the marker is never replaced.
    $r2 = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Jar', $jar, '-Var', 'x=304', '-Json') @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'e2e/stub2.log') }
    AssertEqual $r2.Code 0 "second run exit code (stderr: $($r2.Err))"
    Remove-Item -LiteralPath (Join-Path $copy 'mc-check-copy.txt')
    $r3 = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Jar', $jar, '-Var', 'x=304', '-Json') @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'e2e/stub3.log') }
    AssertEqual $r3.Code 1 'refusal is a failure'
    $report3 = ConvertFrom-TestJson $r3.Out
    Assert ((@($report3.results | Where-Object { $_.status -eq 'FAIL' }) | ForEach-Object { $_.detail }) -match 'refusing to replace') 'refusal reported'
    Assert (Test-Path (Join-Path $copy 'region/r.0.0.mca')) 'the unmarked folder was left alone'
    Assert (@(Get-StubLog (Join-Path $testRoot 'e2e/stub3.log') | Where-Object { $_ -like 'ready*' }).Count -eq 0) 'no client was readied after the refusal'
    Assert ((Get-StubLog (Join-Path $testRoot 'e2e/stub3.log'))[-1] -like "instance`tquit*") 'the final quit still ran'
}

Case 'log reading from a byte offset: whole file, from the offset, past the end (rotated log)' {
    $path = Join-Path $testRoot 'offset/latest.log'
    Write-Text $path "line one`nline two`n"
    AssertEqual (Get-McLogLength $path) 18 'length in bytes'
    AssertEqual (Get-McLogLength (Join-Path $testRoot 'offset/none.log')) 0 'missing file has length 0'
    AssertEqual (@(Read-McLogLinesFrom $path 0) -join '|') 'line one|line two' 'offset 0 reads everything'
    Add-Content -LiteralPath $path -Value 'line three' -Encoding utf8
    AssertEqual (@(Read-McLogLinesFrom $path 18) -join '|') 'line three' 'from the recorded offset'
    AssertEqual (@(Read-McLogLinesFrom $path 99999) -join '|') 'line one|line two|line three' 'an offset past the end reads the new file from the start'
    Assert ($null -eq (Read-McLogLinesFrom (Join-Path $testRoot 'offset/none.log') 0)) 'missing file gives null'
}

Case 'world copy: the marker is written first, so an interrupted copy is still replaceable (never refused as foreign)' {
    $game = Join-Path $testRoot 'copyint/game'
    $src = Join-Path $testRoot 'copyint/src'
    Write-Text (Join-Path $src 'level.dat') 'a'; Write-Text (Join-Path $src 'region/r.0.0.mca') 'b'
    $ctxLike = @{ GameDir = $game; World = @{ copyFrom = $src; folder = 'Copy World'; name = 'Copy World'; marker = 'mc-check-copy.txt'; renameLevel = $false } }
    New-Item -ItemType Directory -Force -Path (Join-Path $game 'saves') | Out-Null
    # 1. A source file the copy cannot read (locked) stops the copy half way.
    $lock = [IO.File]::Open((Join-Path $src 'region/r.0.0.mca'), 'Open', 'ReadWrite', 'None')
    try { $threw = $false; try { Copy-McWorld -Ctx $ctxLike -Attempts 1 | Out-Null } catch { $threw = $true } } finally { $lock.Dispose() }
    Assert $threw 'the half copy failed'
    Assert (Test-Path (Join-Path $game 'saves/Copy World/mc-check-copy.txt')) 'the interrupted copy still carries the marker'
    # 2. The next run replaces it instead of refusing.
    Copy-McWorld -Ctx $ctxLike -Attempts 1 | Out-Null
    Assert (Test-Path (Join-Path $game 'saves/Copy World/region/r.0.0.mca')) 'the retry completed the copy'
    # 3. A folder that was not made by mc-check is still refused.
    Remove-Item (Join-Path $game 'saves/Copy World/mc-check-copy.txt')
    $refused = $false; try { Copy-McWorld -Ctx $ctxLike -Attempts 1 | Out-Null } catch { $refused = $_.Exception.Message -match 'refusing to replace' }
    Assert $refused 'a foreign folder is refused'
}

Case 'runner -KeepClient / -NoLaunch: reuses an open client; no quit, install or launch; log scanned from the start offset' {
    $game = New-TestGame 'keep'
    $work = Join-Path $testRoot 'keep/work'
    $jar = Join-Path $testRoot 'keep/mymod-1.0.jar'; Write-Text $jar 'jar'
    $spec = '{"instance":"Stub Inst","jar":"' + ($jar -replace '\\', '/') + '","world":{"name":"Run World","copyFrom":"Source World"},"options":{"settleMs":0},"setup":["weather clear"],"steps":[{"cmd":"say first"},{"check":{"name":"fine","execute":"if ok"}}],"log":{"mustMatch":["mymod"],"failOnErrors":false}}'
    $specPath = Join-Path $testRoot 'keep/keep.spec.json'; Write-Text $specPath $spec
    $common = @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json')
    $kinds = { param($p) @(Get-StubLog $p | ForEach-Object { ($_ -split "`t")[0] + ':' + ($_ -split "`t")[1] }) }

    # Run 1: a normal launch that leaves the client open.
    $log1 = Join-Path $testRoot 'keep/stub1.log'
    $r1 = Invoke-Runner ($common + '-KeepClient') @{ MCCHECK_STUB_LOG = $log1; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r1.Code 0 "run 1 exit (stderr: $($r1.Err))"
    $k1 = & $kinds $log1
    AssertEqual $k1[0] 'instance:quit' 'the first run still quits an old client'
    AssertEqual $k1[1] 'instance:install-mod' 'and installs the jar'
    Assert (@($k1 | Where-Object { $_ -eq 'instance:quit' }).Count -eq 1) 'no final quit with -KeepClient'
    $rep1 = ConvertFrom-TestJson $r1.Out
    Assert $rep1.keepClient 'report says keepClient'; AssertEqual $rep1.logOffset 0 'a launch scans the whole log'
    AssertEqual $rep1.log.total 2 'both errors of the fresh log'
    Write-Text (Join-Path $game 'saves/Run World/leftover.txt') 'from the previous spec'
    $before = (Get-Item (Join-Path $game 'logs/latest.log')).Length

    # Run 2: -NoLaunch -KeepClient on the open client.
    $log2 = Join-Path $testRoot 'keep/stub2.log'
    $r2 = Invoke-Runner ($common + @('-NoLaunch', '-KeepClient')) @{ MCCHECK_STUB_LOG = $log2; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_LOG_APPEND = '1' }
    AssertEqual $r2.Code 0 "run 2 exit (stderr: $($r2.Err))"
    $k2 = & $kinds $log2
    Assert (@($k2 | Where-Object { $_ -like 'instance:*' }).Count -eq 0) 'no quit and no install-mod'
    Assert (@($k2 | Where-Object { $_ -like 'ready:*' -and $_ -ne 'ready:Stub Inst' }).Count -eq 0) 'only the no-op ready call'
    Assert (@(Get-StubLog $log2 | Where-Object { $_ -like "ready*`tmenu" }).Count -eq 0) 'no menu launch'
    $agent = @($k2 | Where-Object { $_ -like 'agent:*' })
    AssertEqual ($agent[0..2] -join ',') 'agent:key.release_all,agent:screen.close,agent:client.disconnect' 'resets, then disconnect, first'
    $enter = [array]::IndexOf($agent, 'agent:screen.enter_world')
    Assert ($enter -gt 2) 'enter_world comes after the disconnect'
    Assert ([array]::IndexOf($agent, 'agent:wait.world') -gt $enter) 'then wait.world'
    Assert (-not (Test-Path (Join-Path $game 'saves/Run World/leftover.txt'))) 'the world was recopied after the disconnect'
    Assert (Test-Path (Join-Path $game 'saves/Run World/region/r.0.0.mca')) 'the fresh copy is in place'
    $rep2 = ConvertFrom-TestJson $r2.Out
    AssertEqual $rep2.logOffset $before 'offset recorded at the start of the run'
    $appended = @(Get-Content -LiteralPath (Join-Path $game 'logs/latest.log') | Where-Object { $_ -match 'appended error' }).Count
    Assert ($appended -ge 1) 'the stub wrote lines during run 2'
    AssertEqual $rep2.log.total $appended 'only the lines written during this run are scanned (not the two older errors)'
    Assert (-not (@($rep2.log.groups | ForEach-Object { $_.sample }) -match 'Failed to load recipe')) 'older lines are not in the report'
    AssertEqual $rep2.clientExited $null 'the client was not quit'
    Assert $rep2.noLaunch 'report says noLaunch'

    # Run 3: -NoLaunch without -KeepClient quits at the end.
    $log3 = Join-Path $testRoot 'keep/stub3.log'
    $r3 = Invoke-Runner ($common + '-NoLaunch') @{ MCCHECK_STUB_LOG = $log3; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r3.Code 0 "run 3 exit (stderr: $($r3.Err))"
    $k3 = & $kinds $log3
    AssertEqual @($k3 | Where-Object { $_ -like 'instance:*' }).Count 1 'one instance call'
    AssertEqual $k3[$k3.Count - 1] 'instance:quit' 'the last call quits'
    AssertEqual (ConvertFrom-TestJson $r3.Out).clientExited $true 'client exited'

    # Run 4: client.disconnect fails: the run aborts without launching and the client is quit.
    $log4 = Join-Path $testRoot 'keep/stub4.log'
    $r4 = Invoke-Runner ($common + @('-NoLaunch', '-KeepClient')) @{ MCCHECK_STUB_LOG = $log4; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_DISCONNECT_FAIL = '1' }
    AssertEqual $r4.Code 1 'a failed disconnect fails the run'
    Assert ((ConvertFrom-TestJson $r4.Out).results | Where-Object { $_.kind -eq 'fatal' -and $_.detail -match 'client.disconnect failed' }) 'the fatal row names client.disconnect'
    $k4 = & $kinds $log4
    Assert (@($k4 | Where-Object { $_ -like 'ready:*' -or $_ -eq 'instance:install-mod' }).Count -eq 0) 'nothing was launched or installed'
    AssertEqual $k4[$k4.Count - 1] 'instance:quit' 'an aborted -KeepClient run quits the client'
}

Case 'runner failures: failing check with diagnostics, crash, log errors, ready failure, quit failure' {
    $game = New-TestGame 'fail'
    $work = Join-Path $testRoot 'fail/work'
    $spec = @'
{
  "instance": "Stub Inst",
  "world": { "name": "Existing World" },
  "options": { "settleMs": 0, "retryDelayMs": 10 },
  "steps": [
    { "check": { "name": "never works", "execute": "if always-fail", "retries": 2, "onFail": [ { "action": { "id": "world.inspect.blocks", "args": { "radius": 2 } } } ] } },
    { "check": { "name": "rejected by routing", "execute": "if rejected", "retries": 0 } },
    { "checkData": { "name": "data mismatch", "command": "data get entity @s Inventory", "expectContains": "diamond", "retries": 0 } },
    { "checkData": { "name": "regex ok", "command": "data get entity @s Inventory", "expectMatches": "id:\"minecraft:\\w+\"", "retries": 0 } },
    { "cmd": "always-fail required", "required": true }
  ],
  "log": { "mustMatch": "mymod" }
}
'@
    $specPath = Join-Path $testRoot 'fail/f.spec.json'; Write-Text $specPath $spec
    $logPath = Join-Path $testRoot 'fail/stub.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 1 'exit code 1'
    $report = ConvertFrom-TestJson $r.Out
    $byName = @{}; foreach ($row in $report.results) { $byName[$row.name] = $row }
    AssertEqual $byName['never works'].status 'FAIL' 'failing check'; AssertEqual $byName['never works'].attempts 3 'retried twice'
    Assert ($byName['never works'].detail -match 'diagnostics: .*world.inspect.blocks') 'onFail diagnostics attached'
    AssertEqual $byName['rejected by routing'].status 'FAIL' 'rejected routing fails'
    AssertEqual $byName['data mismatch'].status 'FAIL' 'checkData mismatch'; Assert ($byName['data mismatch'].detail -match "missing 'diamond'") 'mismatch reason'
    AssertEqual $byName['regex ok'].status 'PASS' 'expectMatches'
    AssertEqual $byName['command: always-fail required'].status 'FAIL' 'required command fails the run'
    $logRow = $report.results | Where-Object { $_.kind -eq 'log' }
    Assert ($logRow.name -match '^log errors: 2 line') 'log errors counted'
    AssertEqual $logRow.status 'FAIL' 'log errors fail by default'
    Assert (-not $report.ok) 'overall not ok'
    Assert ((Get-StubLog $logPath)[-1] -like "instance`tquit*") 'the client is quit at the end'

    # crash report created during ready aborts steps and is reported at the end.
    $logCrashRun = Join-Path $testRoot 'fail/crash.log'
    $rc = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logCrashRun; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_CRASH = '1' }
    AssertEqual $rc.Code 1 'crash exit code 1'
    $crashReport = ConvertFrom-TestJson $rc.Out
    $crashByName = @{}; foreach ($row in $crashReport.results) { $crashByName[$row.name] = $row }
    Assert (@($crashReport.crashes).Count -eq 1) 'crash detected'
    AssertEqual $crashByName['new crash reports: 1'].status 'FAIL' 'crash fails'
    AssertEqual $crashReport.aborted $true 'crash aborts remaining steps'
    AssertEqual $crashReport.abortReason 'crash_report' 'crash abortReason'

    # ready failure aborts the steps but still quits.
    $logReady = Join-Path $testRoot 'fail/ready.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logReady; MCCHECK_STUB_READY_FAIL = '1' }
    AssertEqual $r.Code 1 'ready failure exit'
    $lines = Get-StubLog $logReady
    Assert (@($lines | Where-Object { $_ -like 'agent*' }).Count -eq 0) 'no action ran after a failed ready'
    Assert ($lines[-1] -like "instance`tquit*") 'quit ran after a failed ready'
    Assert ((ConvertFrom-TestJson $r.Out).results[0].detail -match 'ready failed') 'ready failure reported'

    # The Experimental Settings dialog during world load is answered with its Proceed button, then the steps run.
    $logExp = Join-Path $testRoot 'fail/experimental.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logExp; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_EXPERIMENTAL = '1' }
    $expReport = ConvertFrom-TestJson $r.Out
    Assert (@($expReport.results | Where-Object { $_.name -match "answered the Experimental Settings warning \('Proceed'" }).Count -eq 1) 'experimental dialog answered once'
    $clicked = Get-Content -LiteralPath (Join-Path $testRoot 'fail/experimental.clicked') -Raw | ConvertFrom-Json
    Assert ($clicked.x -eq 250 -and $clicked.y -eq 110) 'clicked the centre of the Proceed button, not Cancel'
    Assert (@(Get-StubLog $logExp | Where-Object { $_ -like "agent`tcommand*" }).Count -gt 0) 'steps ran after the dialog'
    Assert (@(Get-StubLog $logExp | Where-Object { $_ -like "ready*`tmenu" }).Count -eq 1) 'launched to the menu first'
    Assert (@(Get-StubLog $logExp | Where-Object { $_ -like "agent`tscreen.enter_world*" }).Count -eq 1) 'opened the world without a blocking wait'
    Assert (@(Get-StubLog $logExp | Where-Object { $_ -like "ready*`tworld" }).Count -eq 1) 'final ready confirmed the world'

    # The same dialog in the 26.x editions' flat screen.inspect format is answered with "I Know What I'm Doing!".
    $logFlat = Join-Path $testRoot 'flat/experimental.log'
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $logFlat) | Out-Null
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logFlat; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_EXPERIMENTAL = '1'; MCCHECK_STUB_FLAT = '1' }
    $flatReport = ConvertFrom-TestJson $r.Out
    Assert (@($flatReport.results | Where-Object { $_.name -match "answered the Experimental Settings warning \('I Know What I'm Doing!'" }).Count -eq 1) 'flat-format dialog answered with I Know What I''m Doing!'
    $flatClick = Get-Content -LiteralPath (Join-Path $testRoot 'flat/experimental.clicked') -Raw | ConvertFrom-Json
    Assert ($flatClick.x -eq 250 -and $flatClick.y -eq 110) 'clicked the I Know What I''m Doing! button, not backup or cancel'

    # A launch blocked on an unknown screen is stopped by the watchdog instead of waiting out the timeout.
    $logStuck = Join-Path $testRoot 'fail/stuck.log'
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logStuck; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_STUCK = '1'; MCCHECK_WATCHDOG_SECONDS = '3' }
    $sw.Stop()
    AssertEqual $r.Code 1 'stuck launch fails'
    $stuckRows = @((ConvertFrom-TestJson $r.Out).results | Where-Object { $_.name -match '^(launch|world entry) stuck' })
    Assert ($stuckRows.Count -eq 1 -and $stuckRows[0].name -match 'AlertScreen') 'stuck screen is named in the report'
    Assert ($sw.Elapsed.TotalSeconds -lt 35) 'the watchdog stops the run long before the stub would give up'
    Assert (@(Get-StubLog $logStuck | Where-Object { $_ -like "agent`tobserve.capture*" }).Count -eq 1) 'a screenshot of the stuck screen is taken'

    # A client that will not exit before the test stops the run; one that will not exit after fails it.
    $logQuit = Join-Path $testRoot 'fail/quit.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logQuit; MCCHECK_STUB_QUIT_FAIL = '1' }
    AssertEqual $r.Code 1 'quit failure exit'
    Assert (@(Get-StubLog $logQuit | Where-Object { $_ -like 'ready*' -or $_ -like 'agent*' }).Count -eq 0) 'nothing started while the old client is running'
    Assert (((ConvertFrom-TestJson $r.Out).results | ForEach-Object { $_.detail }) -match 'still running') 'running client reported'
}

Case 'runner: a passing run exits 0 and prints the table' {
    $game = New-TestGame 'table'
    $spec = '{"instance":"Stub Inst","world":{"name":"Existing World"},"options":{"settleMs":0},"steps":[{"check":{"name":"fine","execute":"if ok"}},{"capture":{"name":"s"}}],"log":{"mustMatch":"nomatch"}}'
    $specPath = Join-Path $testRoot 'table/t.spec.json'; Write-Text $specPath $spec
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'table/work')) @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'table/stub.log'); MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    foreach ($needle in 'PASS  fine', 'shot  s: C:/shots/shot.png', 'new crash reports: 0', 'client exited: True', 'RESULT: 3 passed, 0 failed, 0 warning(s) -> OK') {
        Assert $r.Out.Contains($needle) "missing '$needle' in:`n$($r.Out)"
    }
    Assert (Test-Path (Join-Path $testRoot 'table/work/last-run.json')) 'last-run.json written'
}

# ---- action expectations ---------------------------------------------------------------------------------------

$sampleResponse = ConvertFrom-TestJson @'
{ "status": "SUCCEEDED", "message": "Screen read",
  "data": {
    "screen": { "title": "Anvil", "className": "net.minecraft.AnvilScreen", "open": true },
    "widgets": [ { "text": "Rename", "active": true }, { "text": "Done", "active": false } ],
    "items": [ "minecraft:stone", "minecraft:oak_log" ],
    "slots": [ { "item": "minecraft:diamond_sword", "count": 1 }, { "item": "minecraft:apple", "count": 12 } ],
    "sounds": [ { "id": "block.anvil.use" }, { "id": "entity.player.levelup" } ],
    "properties": { "age": "7" },
    "level": 7, "ratio": 0.5, "nothing": null, "empty": []
  } }
'@
function Check-Expect($Expectation) { (Test-McExpectation -Json $sampleResponse -Expectation (ConvertFrom-TestJson $Expectation)) }
function Assert-Holds([string]$Json, [string]$What) { $o = Check-Expect $Json; Assert $o.Ok "$What should hold: $($o.Detail)" }
function Assert-Fails([string]$Json, [string]$What, [string]$DetailPattern = '') {
    $o = Check-Expect $Json
    Assert (-not $o.Ok) "$What should fail"
    if ($DetailPattern) { Assert ($o.Detail -match $DetailPattern) "$What detail '$($o.Detail)' does not match /$DetailPattern/" }
}

Case 'expect: path resolution' {
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.screen.title').Values[0] 'Anvil' 'dotted path'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.widgets[0].text').Values[0] 'Rename' 'index path'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.widgets[1].text').Values[0] 'Done' 'second index'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'status').Values[0] 'SUCCEEDED' 'top level'
    AssertEqual @((Resolve-McResponsePath -Json $sampleResponse -Path 'data.items').Values[0]).Count 2 'array value kept whole'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.nope.deeper').Values.Count 0 'missing path'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.widgets[5].text').Values.Count 0 'index out of range'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.screen.title[0]').Values.Count 0 'index into a string'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.nothing').Values.Count 1 'null value exists'
    $wild = Resolve-McResponsePath -Json $sampleResponse -Path 'data.sounds[*].id'
    Assert $wild.Wildcard 'wildcard flagged'; AssertEqual ($wild.Values -join ',') 'block.anvil.use,entity.player.levelup' 'wildcard values'
    AssertEqual (Resolve-McResponsePath -Json $sampleResponse -Path 'data.widgets[*].missing').Values.Count 0 'wildcard skips branches without the key'
    foreach ($bad in 'data..x', 'data.[0]', 'data.x[', 'data.x[a]', '.data', 'data.') { Assert (-not (Test-McPathSyntax $bad)) "path '$bad' is invalid" }
    foreach ($good in 'a', 'data.a[0].b', 'data.a[*].b[1]', 'data.properties.age', 'data.minecraft:x') { Assert (Test-McPathSyntax $good) "path '$good' is valid" }
}

Case 'expect: equals' {
    Assert-Holds '{"path":"data.screen.title","equals":"Anvil"}' 'string equals'
    Assert-Fails '{"path":"data.screen.title","equals":"anvil"}' 'case matters' "equals 'anvil' but was 'Anvil'"
    Assert-Holds '{"path":"data.level","equals":7}' 'number equals'
    Assert-Holds '{"path":"data.level","equals":7.0}' 'number equals 7.0'
    Assert-Holds '{"path":"data.properties.age","equals":7}' 'numeric text equals a number'
    Assert-Holds '{"path":"data.properties.age","equals":"7"}' 'numeric text equals text'
    Assert-Fails '{"path":"data.level","equals":8}' 'wrong number' 'but was 7'
    Assert-Holds '{"path":"data.screen.open","equals":true}' 'bool equals'
    Assert-Fails '{"path":"data.screen.open","equals":false}' 'wrong bool'
    Assert-Fails '{"path":"data.missing","equals":1}' 'missing path' 'path not found'
}

Case 'expect: contains' {
    Assert-Holds '{"path":"data.screen.className","contains":"AnvilScreen"}' 'substring'
    Assert-Fails '{"path":"data.screen.className","contains":"Furnace"}' 'absent substring'
    Assert-Holds '{"path":"data.items","contains":"oak_log"}' 'array element text'
    Assert-Fails '{"path":"data.items","contains":"dirt"}' 'array without the text'
    Assert-Holds '{"path":"data.slots","contains":"diamond_sword"}' 'array of objects, JSON text'
    Assert-Holds '{"path":"data.slots","contains":"\"count\":12"}' 'JSON text of an object element'
    Assert-Fails '{"path":"data.empty","contains":"x"}' 'empty array'
}

Case 'expect: matches' {
    Assert-Holds '{"path":"data.screen.title","matches":"^An.il$"}' 'regex'
    Assert-Fails '{"path":"data.screen.title","matches":"^anvil$"}' 'regex is case-sensitive'
    Assert-Holds '{"path":"data.screen.title","matches":"(?i)^anvil$"}' 'inline ignore-case'
    Assert-Holds '{"path":"data.level","matches":"^\\d$"}' 'number as text'
}

Case 'expect: exists' {
    Assert-Holds '{"path":"data.screen","exists":true}' 'present'
    Assert-Holds '{"path":"data.nothing","exists":true}' 'null counts as present'
    Assert-Holds '{"path":"data.missing","exists":false}' 'absent'
    Assert-Fails '{"path":"data.missing","exists":true}' 'absent but wanted' 'exists=true but was missing'
    Assert-Fails '{"path":"data.screen","exists":false}' 'present but unwanted' 'but was present'
    Assert-Holds '{"path":"data.sounds[*].id","exists":true}' 'wildcard exists'
    Assert-Holds '{"path":"data.sounds[*].nope","exists":false}' 'wildcard none'
}

Case 'expect: gte and lte' {
    Assert-Holds '{"path":"data.level","gte":7}' 'gte equal'
    Assert-Holds '{"path":"data.level","gte":6.5}' 'gte lower'
    Assert-Fails '{"path":"data.level","gte":8}' 'gte too high' 'gte 8 but was 7'
    Assert-Holds '{"path":"data.level","lte":7}' 'lte equal'
    Assert-Fails '{"path":"data.level","lte":6}' 'lte too low'
    Assert-Holds '{"path":"data.properties.age","gte":7}' 'numeric text'
    Assert-Holds '{"path":"data.ratio","lte":"0.5"}' 'numeric expected as text'
    Assert-Fails '{"path":"data.screen.title","gte":1}' 'non-numeric value'
    Assert-Fails '{"path":"data.missing","lte":1}' 'missing' 'path not found'
}

Case 'expect: count' {
    Assert-Holds '{"path":"data.items","count":{"equals":2}}' 'count equals'
    Assert-Holds '{"path":"data.items","count":{"gte":1}}' 'count gte'
    Assert-Holds '{"path":"data.items","count":{"lte":2}}' 'count lte'
    Assert-Holds '{"path":"data.items","count":{"gte":1,"lte":3}}' 'count range'
    Assert-Fails '{"path":"data.items","count":{"gte":3}}' 'count too small' 'count gte 3 but length was 2'
    Assert-Fails '{"path":"data.items","count":{"equals":1}}' 'count not equal'
    Assert-Holds '{"path":"data.empty","count":{"equals":0}}' 'empty array'
    Assert-Fails '{"path":"data.screen.title","count":{"gte":1}}' 'not an array' 'not an array'
    Assert-Fails '{"path":"data.missing","count":{"equals":0}}' 'missing path' 'path not found'
    Assert-Holds '{"path":"data.widgets[*].text","count":{"equals":2}}' 'wildcard counts values'
}

Case 'expect: wildcards pass when any value matches' {
    Assert-Holds '{"path":"data.sounds[*].id","contains":"levelup"}' 'wildcard contains'
    Assert-Holds '{"path":"data.sounds[*].id","matches":"^entity\\."}' 'wildcard matches'
    Assert-Holds '{"path":"data.sounds[*].id","equals":"block.anvil.use"}' 'wildcard equals'
    Assert-Holds '{"path":"data.slots[*].count","gte":12}' 'wildcard gte'
    Assert-Fails '{"path":"data.slots[*].count","gte":13}' 'wildcard gte too high' '\[1,12\]'
    Assert-Fails '{"path":"data.sounds[*].id","contains":"explosion"}' 'wildcard no match' 'but was \["block.anvil.use","entity.player.levelup"\]'
    Assert-Holds '{"path":"data.widgets[*].active","equals":false}' 'wildcard bool'
    Assert-Fails '{"path":"data.widgets[*].missing","contains":"x"}' 'wildcard with no values' 'path not found'
}

Case 'expect: all expectations must hold, failures are listed, long values are cut' {
    $outcome = Test-McExpectations -Json $sampleResponse -Expect @(
        (ConvertFrom-TestJson '{"path":"data.screen.title","equals":"Anvil"}'),
        (ConvertFrom-TestJson '{"path":"data.level","equals":1}'),
        (ConvertFrom-TestJson '{"path":"data.items","contains":"dirt"}'))
    Assert (-not $outcome.Ok) 'one pass, two fail'
    AssertEqual $outcome.Failures.Count 2 'two failures listed'
    Assert ((Test-McExpectations -Json $sampleResponse -Expect @()).Ok) 'no expectations is ok'
    $long = @{ status = 'SUCCEEDED'; data = @{ text = ('x' * 500) } }
    $o = Test-McExpectation -Json $long -Expectation @{ path = 'data.text'; equals = 'y' }
    Assert ($o.Detail.Length -lt 330) "actual value is truncated (detail length $($o.Detail.Length))"
    Assert ($o.Detail.Contains(('x' * 200) + '...')) 'truncated to 200 characters'
    $op = @{ expect = @((ConvertFrom-TestJson '{"path":"data.screen.title","equals":"Anvil"}')) }
    Assert (Test-McActionResponse -Json $sampleResponse -Op $op).Ok 'status and expectations ok'
    $failed = Test-McActionResponse -Json @{ status = 'FAILED'; message = 'no screen'; data = @{} } -Op $op
    Assert ((-not $failed.Ok) -and $failed.Detail -match 'status=FAILED no screen') 'a failed status fails before the expectations'
    Assert (-not (Test-McActionResponse -Json $null -Op $op -Raw 'garbage').Ok) 'no JSON fails'
}

Case 'expect: validation errors' {
    function Errors($Expect) {
        $errors = [System.Collections.Generic.List[string]]::new()
        Test-McExpectList -Expect $Expect -Where 'e' -Errors $errors
        return ($errors -join "`n")
    }
    function ExpectList([string]$Json) { , (ConvertFrom-Json -InputObject $Json -AsHashtable -NoEnumerate) }
    AssertEqual (Errors (ExpectList '[{"path":"data.a","equals":1}]')) '' 'valid list'
    AssertEqual (Errors (ExpectList '[{"path":"data.a[*].b","count":{"gte":1,"lte":3}}]')) '' 'valid count'
    $table = @(
        ,@('[]', 'non-empty list')
        ,@('[{"equals":1}]', 'path must be')
        ,@('[{"path":"data.a"}]', 'needs exactly one of')
        ,@('[{"path":"data.a","equals":1,"contains":"x"}]', 'needs exactly one of')
        ,@('[{"path":"data.a","equal":1}]', "unknown key 'equal'")
        ,@('[{"path":"data..a","equals":1}]', 'not valid')
        ,@('[{"path":"data.a[x]","equals":1}]', 'not valid')
        ,@('[{"path":"data.a","equals":[1]}]', 'equals must be')
        ,@('[{"path":"data.a","equals":null}]', 'equals must be')
        ,@('[{"path":"data.a","contains":5}]', 'contains must be a string')
        ,@('[{"path":"data.a","matches":"("}]', 'not a valid regular expression')
        ,@('[{"path":"data.a","exists":"yes"}]', 'exists must be true or false')
        ,@('[{"path":"data.a","gte":"high"}]', 'gte must be a number')
        ,@('[{"path":"data.a","lte":true}]', 'lte must be a number')
        ,@('[{"path":"data.a","count":5}]', 'count must be an object')
        ,@('[{"path":"data.a","count":{}}]', 'count must be an object')
        ,@('[{"path":"data.a","count":{"min":1}}]', "unknown key 'min'")
        ,@('[{"path":"data.a","count":{"gte":-1}}]', 'integer >= 0')
        ,@('[5]', 'must be an object')
    )
    foreach ($row in $table) {
        $text = Errors (ExpectList $row[0])
        Assert ($text -match [regex]::Escape($row[1])) "expected '$($row[1])' for $($row[0]), got: $text"
    }
    # Through the whole-spec validator, plus the new action keys.
    $base = { ConvertFrom-TestJson $mainSpec }
    $cases = @(
        @{ Edit = { param($s) $s.steps = @(@{ action = @{ id = 'x'; expect = 'nope' } }) }; Expect = 'non-empty list' }
        @{ Edit = { param($s) $s.steps = @(@{ action = @{ id = 'x'; retries = -1 } }) }; Expect = 'retries must be an integer >= 0' }
        @{ Edit = { param($s) $s.steps = @(@{ action = @{ id = 'x'; retryDelayMs = 'slow' } }) }; Expect = 'retryDelayMs must be an integer >= 0' }
        @{ Edit = { param($s) $s.steps = @(@{ action = @{ id = 'x'; saveAs = 'v' } }) }; Expect = "unknown key 'saveAs'" }
        @{ Edit = { param($s) $s.steps = @(@{ action = @{ id = 'x'; expect = @(@{ path = 'a' }) } }) }; Expect = 'needs exactly one of' }
    )
    foreach ($row in $cases) {
        $spec = & $base; & $row.Edit $spec
        $problems = (Test-McSpec $spec) -join "`n"
        Assert ($problems -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)' in: $problems"
    }
    $good = & $base
    $good.steps = @(@{ action = @{ id = 'screen.inspect'; args = @{ includeText = $true }; name = 'n'; retries = 3; retryDelayMs = '${delay}'; expect = @(@{ path = 'data.text[*].text'; contains = 'x' }) } })
    Assert ((Test-McSpec $good).Count -eq 0) "a good action step validates: $((Test-McSpec $good) -join '; ')"
}

Case 'expect: expansion keeps expectations, applies defaults and converts numbers' {
    $steps = @(
        @{ action = @{ id = 'world.inspect.block'; args = @{ x = 1; y = 2; z = 3 }; retries = '${tries}'; expect = @(
                    @{ path = 'data.properties.age'; gte = '${age}' }, @{ path = 'data.items'; count = @{ gte = '${age}' } },
                    @{ path = 'data.id'; equals = '${block}' }) } },
        @{ action = @{ id = 'plain' } })
    $ops = Expand-McSteps -Steps $steps -Vars @{ tries = '5'; age = '7'; block = 'minecraft:wheat' } -BaseDir $testRoot -Options @{ retryDelayMs = 250; feedbackTicks = 4; checkRetries = 1 }
    AssertEqual $ops[0].retries 5 'retries expanded'; AssertEqual $ops[0].retryDelayMs 250 'delay defaults to the option'
    AssertEqual @($ops[0].expect).Count 3 'expectations kept'
    Assert ($ops[0].expect[0].gte -is [double] -or $ops[0].expect[0].gte -is [int]) 'gte is a number'
    Assert ($ops[0].expect[1].count.gte -is [int]) 'count bound is an int'
    AssertEqual $ops[0].expect[2].equals 'minecraft:wheat' 'equals expanded'
    AssertEqual $ops[1].retries 0 'retries default to 0'; AssertEqual @($ops[1].expect).Count 0 'no expectations'
    Expect-SpecError { Expand-McSteps -Steps @(@{ action = @{ id = 'a'; expect = @(@{ path = 'x'; matches = '(' }) } }) -Vars @{} -BaseDir $testRoot -Options @{ retryDelayMs = 1; feedbackTicks = 4 } } 'not a valid regular expression'
}

Case 'runner: action expectations pass, fail with the actual value and poll with retries' {
    $game = New-TestGame 'expect'
    $work = Join-Path $testRoot 'expect/work'
    $spec = @'
{
  "instance": "Stub Inst",
  "world": { "name": "Existing World" },
  "options": { "settleMs": 0, "retryDelayMs": 10 },
  "steps": [
    { "action": { "id": "world.inspect.block", "args": { "x": 1, "y": 2, "z": 3 }, "name": "wheat grows", "retries": 10, "retryDelayMs": 10,
        "expect": [ { "path": "data.id", "equals": "minecraft:wheat" }, { "path": "data.properties.age", "gte": 4 } ] } },
    { "action": { "id": "observe.capture", "name": "wrong expectation", "expect": [ { "path": "data.imagePath", "contains": "nowhere" }, { "path": "data.feedback", "count": { "equals": 1 } } ] } },
    { "action": { "id": "observe.capture", "expect": [ { "path": "data.imagePath", "matches": "shot\\.png$" } ] } },
    { "action": { "id": "world.inspect.block", "args": { "x": 1, "y": 2, "z": 3 }, "name": "never old enough", "retries": 2, "retryDelayMs": 5,
        "expect": [ { "path": "data.properties.age", "lte": 1 } ] } },
    { "action": { "id": "observe.capture", "name": "status only" } }
  ]
}
'@
    $specPath = Join-Path $testRoot 'expect/e.spec.json'; Write-Text $specPath $spec
    $logPath = Join-Path $testRoot 'expect/stub.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 1 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    $byName = @{}; foreach ($row in $report.results) { $byName[$row.name] = $row }
    AssertEqual $byName['wheat grows'].status 'PASS' 'polling passed'
    AssertEqual $byName['wheat grows'].attempts 4 'it took four reads for age 4'
    AssertEqual $byName['wrong expectation'].status 'FAIL' 'failing expectation'
    Assert ($byName['wrong expectation'].detail -match "data.imagePath contains 'nowhere' but was 'C:/shots/shot.png'") "actual value reported: $($byName['wrong expectation'].detail)"
    Assert ($byName['wrong expectation'].detail -notmatch 'data.feedback count') 'a holding expectation is not listed as failing'
    AssertEqual $byName['action: observe.capture'].status 'PASS' 'an expect-only action is reported without a name'
    AssertEqual $byName['never old enough'].status 'FAIL' 'polling that never succeeds fails'
    AssertEqual $byName['never old enough'].attempts 3 'retried twice'
    Assert ($byName['never old enough'].detail -match "lte 1 but was '\d+'") 'last actual value reported'
    AssertEqual $byName['status only'].status 'PASS' 'status-only action still passes'
    AssertEqual @(Get-StubLog $logPath | Where-Object { $_ -like "agent`tworld.inspect.block*" }).Count 7 'stub read count: 4 + 3 attempts'
}

# ---- clickWidget / clickText -----------------------------------------------------------------------------------

$options0 = Get-McDefaultOptions
function Expand-One($Step, $Vars = @{ world = 'W' }) { (Expand-McSteps -Steps @($Step) -Vars $Vars -BaseDir $testRoot -Options $options0)[0] }
function Get-StepProblems($Step) {
    $spec = ConvertFrom-TestJson $mainSpec
    $spec.steps = @($Step)
    $found = Test-McSpec $spec
    return ($found -join "`n")
}
function New-ScreenData([bool]$Flat) {
    $w = @(
        @{ id = 'pause.button.options.aa'; text = 'Options...'; x = 100; y = 60; width = 200; height = 20 },
        @{ id = 'pause.button.options.bb'; text = 'Options...'; x = 100; y = 120; width = 100; height = 20 },
        @{ id = 'pause.button.off'; text = 'Disabled'; x = 100; y = 90; width = 200; height = 20; off = $true },
        @{ id = 'pause.listener'; text = 'Options...'; off = $true; nogeometry = $true })
    $widgets = @(foreach ($b in $w) {
            $h = @{ id = $b.id; text = $b.text }
            if (-not $b.nogeometry) { $h.x = $b.x; $h.y = $b.y; $h.width = $b.width; $h.height = $b.height }
            if ($Flat) { $h.active = (-not $b.off); $h.visible = $true } else { $h.actionable = (-not $b.off) }
            $h })
    $data = @{ widgets = $widgets
        text = @(@{ source = 'font'; text = 'S-P12'; x = 10; y = 20 }, @{ source = 'font'; text = 'S-P7'; x = 10; y = 40; width = 30; height = 10 },
            @{ source = 'tooltip'; text = 'S-P99'; x = 0; y = 0 }, @{ source = 'item'; text = 'examplemod:blue_flower x3'; x = 347; y = 286 }) }
    if ($Flat) { $data.class = 'net.minecraft.client.gui.screens.PauseScreen'; $data.title = 'Game Menu' }
    else { $data.screen = @{ className = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu' } }
    return $data
}

Case 'click: validation' {
    foreach ($row in @(
            @{ Step = @{ clickWidget = @{} }; Expect = 'needs at least one of text, contains, matches, idPrefix' },
            @{ Step = @{ clickText = @{ idPrefix = 'x' } }; Expect = "unknown key 'idPrefix'" },
            @{ Step = @{ clickText = @{ text = 'a'; extra = 1 } }; Expect = "unknown key 'extra'" },
            @{ Step = @{ clickWidget = @{ text = '' } }; Expect = 'text must be a non-empty string' },
            @{ Step = @{ clickWidget = @{ text = 'a'; button = 9 } }; Expect = 'button must be at most 7' },
            @{ Step = @{ clickWidget = @{ text = 'a'; modifiers = 16 } }; Expect = 'modifiers must be at most 15' },
            @{ Step = @{ clickWidget = @{ text = 'a'; index = -1 } }; Expect = 'index must be an integer >= 0' },
            @{ Step = @{ clickText = @{ matches = '(' } }; Expect = 'not a valid regular expression' },
            @{ Step = @{ clickWidget = @{ text = 'a'; name = '' } }; Expect = 'name must be a non-empty string' },
            @{ Step = @{ clickWidget = 'Options' }; Expect = 'must be an object' },
            @{ Step = @{ clickWidget = @{ text = 'a' }; clickText = @{ text = 'b' } }; Expect = 'exactly one of' })) {
        $text = Get-StepProblems $row.Step
        Assert ($text -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)', got: $text"
    }
    foreach ($good in @(
            @{ clickWidget = @{ text = 'Pillar IDs' } }, @{ clickWidget = @{ idPrefix = 'exampleconfigscreen.button.others' } },
            @{ clickText = @{ matches = '^S-P\d+$' } }, @{ clickText = @{ contains = 'Pillar'; button = 1; modifiers = 1; index = '${n}'; name = 'tab'; retries = 0 } })) {
        $text = Get-StepProblems $good
        AssertEqual $text '' "a good step validates ($($good.Keys[0]))"
    }
}

Case 'click: expansion keeps selectors, converts numbers and applies defaults' {
    $op = Expand-One @{ clickWidget = @{ text = 'Tab ${n}'; button = '1'; modifiers = 2; index = '${n}'; name = 'go ${n}' } } @{ world = 'W'; n = 3 }
    AssertEqual $op.kind 'clickWidget' 'kind'; AssertEqual $op.text 'Tab 3' 'text expanded'; AssertEqual $op.name 'go 3' 'name expanded'
    AssertEqual $op.button 1 'button'; Assert ($op.button -is [int]) 'button is an int'; AssertEqual $op.modifiers 2 'modifiers'; AssertEqual $op.index 3 'index'
    AssertEqual $op.retries $options0.checkRetries 'retries default to options.checkRetries'; AssertEqual $op.settleMs 400 'settle default'
    $plain = Expand-One @{ clickText = @{ matches = '^S-P\d+$' } }
    AssertEqual $plain.kind 'clickText' 'kind'; Assert ($null -eq $plain.button) 'no button unless given'; AssertEqual $plain.index 0 'index default'; Assert ($null -eq $plain.name) 'unnamed'
    Expect-SpecError { Expand-One @{ clickWidget = @{ text = 'a'; button = 9 } } } 'button must be 0..7'
    Expect-SpecError { Expand-One @{ clickText = @{ matches = '(' } } } 'not a valid regular expression'
    Expect-SpecError { Expand-One @{ clickWidget = @{ text = '${nope}' } } } "undefined variable 'nope'"
    $calls = Get-McOpCalls @{ CmaRepo = $repo; Instance = 'I'; Options = $options0 } $op
    AssertEqual $calls[0].Label 'clickWidget: find text ''Tab 3''' 'WhatIf label'
    AssertEqual (ConvertFrom-TestJson $calls[0].Args[6]).includeText $true 'screen.inspect asks for the text'
}

Case 'click: clickWidget finds a clickable widget in both screen.inspect shapes' {
    foreach ($flat in $false, $true) {
        $data = New-ScreenData $flat
        $shape = if ($flat) { 'flat 26.x' } else { 'nested 1.18.2' }
        $t = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; text = 'options...' }
        Assert $t.Found "$shape`: exact text (ignoring case) found: $($t.Detail)"
        AssertEqual $t.Args.x 200 "$shape`: centre x"; AssertEqual $t.Args.y 70 "$shape`: centre y"
        AssertEqual $t.Count 2 "$shape`: two widgets match (the geometry-less listener is skipped)"
        $second = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; text = 'Options...'; index = 1; button = 1; modifiers = 1 }
        AssertEqual $second.Args.x 150 "$shape`: second match x"; AssertEqual $second.Args.y 130 "$shape`: second match y"
        AssertEqual $second.Args.button 1 "$shape`: button passed"; AssertEqual $second.Args.modifiers 1 "$shape`: modifiers passed"
        $none = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; text = 'Options...'; index = 2 }
        Assert (-not $none.Found) "$shape`: index past the matches"
        $byId = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; idPrefix = 'PAUSE.button.options.b' }
        AssertEqual $byId.Args.y 130 "$shape`: idPrefix (case-insensitive)"
        $both = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; contains = 'opt'; idPrefix = 'pause.button.options.bb' }
        Assert $both.Found "$shape`: contains and idPrefix together"
        $rx = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; matches = '^Opt.*\.$'; idPrefix = 'pause.button.off' }
        Assert (-not $rx.Found) "$shape`: every selector must match"
        $disabled = Find-McClickTarget -Data $data -Op @{ kind = 'clickWidget'; text = 'Disabled' }
        Assert (-not $disabled.Found) "$shape`: a disabled widget is not clickable"
        Assert ($disabled.Detail -match 'disabled or hidden' -and $disabled.Detail -match "text 'Disabled'" -and $disabled.Detail -match 'PauseScreen') "$shape`: failure detail: $($disabled.Detail)"
    }
    $nothing = Find-McClickTarget -Data $null -Op @{ kind = 'clickWidget'; text = 'x' }
    Assert (-not $nothing.Found) 'no data'
}

Case 'click: clickText finds drawn text, skips tooltips, estimates a missing size' {
    $data = New-ScreenData $false
    $font = Find-McClickTarget -Data $data -Op @{ kind = 'clickText'; matches = '^S-P\d+$' }
    Assert $font.Found "font text found: $($font.Detail)"
    AssertEqual $font.Count 2 'S-P12 and S-P7 match, the tooltip S-P99 does not'
    AssertEqual $font.Args.x 23.75 'S-P12: x + 5 chars * 5.5 / 2 = 10 + 13.75'; AssertEqual $font.Args.y 24 'S-P12: y + 8 / 2'
    $sized = Find-McClickTarget -Data $data -Op @{ kind = 'clickText'; text = 'S-P7' }
    AssertEqual $sized.Args.x 25 'explicit width is used'; AssertEqual $sized.Args.y 45 'explicit height is used'
    $item = Find-McClickTarget -Data $data -Op @{ kind = 'clickText'; contains = 'blue_flower' }
    AssertEqual $item.Args.x 355 'item icon is 16 wide'; AssertEqual $item.Args.y 294 'item icon is 16 high'
    $second = Find-McClickTarget -Data $data -Op @{ kind = 'clickText'; matches = '^S-P\d+$'; index = 1 }
    AssertEqual $second.Args.y 45 'index picks the second match in screen order'
    $tooltipOnly = Find-McClickTarget -Data $data -Op @{ kind = 'clickText'; text = 'S-P99' }
    Assert (-not $tooltipOnly.Found) 'tooltip text is not clickable'
    Assert ($tooltipOnly.Detail -match "text matching text 'S-P99'" -and $tooltipOnly.Detail -match '4 text entries') "detail: $($tooltipOnly.Detail)"
    $flatText = Find-McClickTarget -Data (New-ScreenData $true) -Op @{ kind = 'clickText'; text = 'S-P12' }
    Assert $flatText.Found 'flat shape also carries data.text'
}

Case 'click: runner clicks the centre, retries, and reports named or unnamed lookups (stub CMA)' {
    foreach ($flat in $false, $true) {
        $tag = if ($flat) { 'clickflat' } else { 'clicknested' }
        $game = New-TestGame $tag
        $spec = @'
{
  "instance": "Stub Inst", "world": { "name": "Run World" },
  "options": { "settleMs": 0, "retryDelayMs": 5, "checkRetries": 1 },
  "steps": [
    { "clickWidget": { "text": "Options...", "name": "open options", "settleMs": 0 } },
    { "clickWidget": { "idPrefix": "pausescreen.button.back", "button": 1, "modifiers": 1, "settleMs": 0 } },
    { "clickText": { "matches": "^S-P\\d+$", "name": "first pillar row", "settleMs": 0 } },
    { "clickWidget": { "text": "Nowhere", "name": "missing named", "retries": 1, "settleMs": 0 } },
    { "clickWidget": { "text": "Nowhere", "settleMs": 0 } },
    { "clickWidget": { "text": "Disabled", "name": "disabled one", "retries": 0 } }
  ]
}
'@
        $specPath = Join-Path $testRoot "$tag/c.spec.json"; Write-Text $specPath $spec
        $logPath = Join-Path $testRoot "$tag/stub.log"
        $envs = @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_SCREEN = '1' }
        if ($flat) { $envs.MCCHECK_STUB_FLAT = '1' }
        $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot "$tag/work"), '-Json') $envs
        AssertEqual $r.Code 1 "exit code (stderr: $($r.Err))"
        $report = ConvertFrom-TestJson $r.Out
        $byName = @{}; foreach ($row in $report.results) { $byName[$row.name] = $row }
        AssertEqual $byName['open options'].status 'PASS' 'named click passes'
        AssertEqual $byName['first pillar row'].status 'PASS' 'clickText passes'
        AssertEqual $byName['missing named'].status 'FAIL' 'named lookup failure is a FAIL'
        AssertEqual $byName['missing named'].attempts 2 'the lookup was retried'
        Assert ($byName['missing named'].detail -match "no clickable widget matching text 'Nowhere'") "failure detail: $($byName['missing named'].detail)"
        AssertEqual $byName['disabled one'].status 'FAIL' 'a disabled widget is not clicked'
        $unnamed = @($report.results | Where-Object { $_.name -eq "clickWidget: text 'Nowhere'" })
        AssertEqual $unnamed.Count 1 'unnamed lookup failure is reported'; AssertEqual $unnamed[0].status 'WARN' 'unnamed failure is a WARN'
        $clicks = @(Get-StubLog $logPath | Where-Object { $_ -like "agent`tui.click*" } | ForEach-Object { ConvertFrom-TestJson ($_ -split "`t")[2] })
        AssertEqual $clicks.Count 3 'three clicks dispatched (the failed lookups click nothing)'
        AssertEqual $clicks[0].x 200 'first click x (centre of Options...)'; AssertEqual $clicks[0].y 70 'first click y'
        Assert (-not $clicks[0].ContainsKey('button')) 'no button unless given'
        AssertEqual $clicks[1].x 200 'back button x'; AssertEqual $clicks[1].y 40 'back button y'; AssertEqual $clicks[1].button 1 'button passed'; AssertEqual $clicks[1].modifiers 1 'modifiers passed'
        AssertEqual $clicks[2].x 23.75 'text click x'; AssertEqual $clicks[2].y 24 'text click y'
        $inspects = @(Get-StubLog $logPath | Where-Object { $_ -like "agent`tscreen.inspect*" })
        Assert ($inspects.Count -ge 6) 'screen.inspect ran for every lookup and retry'
        Assert ($inspects[0] -match 'includeText') 'includeText is requested'
    }
}

# ---- scriptExpect ----------------------------------------------------------------------------------------------

Write-Text (Join-Path $testRoot 'checks/ok.py') @'
import json, sys
r = json.load(sys.stdin)
print("data.n is", r["data"]["n"])
sys.exit(0 if r["data"]["n"] == 5 else 1)
'@
Write-Text (Join-Path $testRoot 'checks/fail.py') @'
import sys
print("wanted something else")
print("boom", file=sys.stderr)
sys.exit(3)
'@

Case 'scriptExpect: validation and expansion' {
    $text = Get-StepProblems @{ action = @{ id = 'x'; scriptExpect = '' } }
    Assert ($text -match 'scriptExpect must be a Python file path') "got: $text"
    AssertEqual (Get-StepProblems @{ action = @{ id = 'x'; scriptExpect = 'checks/ok.py'; retries = 2; expect = @(@{ path = 'data.n'; gte = 1 }) } }) '' 'a good step validates'
    $op = Expand-One @{ action = @{ id = 'x'; scriptExpect = 'checks/ok.py' } }
    AssertEqual $op.scriptExpect (Join-Path $testRoot 'checks/ok.py') 'relative to the spec folder'
    $abs = Expand-One @{ action = @{ id = 'x'; scriptExpect = (Join-Path $testRoot 'checks/fail.py') } }
    AssertEqual $abs.scriptExpect (Join-Path $testRoot 'checks/fail.py') 'absolute path kept'
    Assert ($null -eq (Expand-One @{ action = @{ id = 'x' } }).scriptExpect) 'no scriptExpect by default'
    Expect-SpecError { Expand-One @{ action = @{ id = 'x'; scriptExpect = 'checks/missing.py' } } } 'scriptExpect file not found'
}

Case 'scriptExpect: exit code decides, stdout is the detail, expectations run first' {
    $response = ConvertFrom-TestJson '{"status":"SUCCEEDED","message":"","data":{"n":5,"text":"caf\u00e9"}}'
    $pass = Test-McActionResponse -Json $response -Op @{ expect = @(); scriptExpect = (Join-Path $testRoot 'checks/ok.py') }
    Assert $pass.Ok "script exit 0 passes: $($pass.Detail)"
    Assert ($pass.Detail -match 'data\.n is 5') "stdout is the detail: $($pass.Detail)"
    $other = ConvertFrom-TestJson '{"status":"SUCCEEDED","message":"","data":{"n":6}}'
    $bad = Test-McActionResponse -Json $other -Op @{ expect = @(); scriptExpect = (Join-Path $testRoot 'checks/ok.py') }
    Assert (-not $bad.Ok) 'script exit 1 fails'
    Assert ($bad.Detail -match 'exit 1' -and $bad.Detail -match 'data\.n is 6') "detail: $($bad.Detail)"
    $failing = Test-McActionResponse -Json $response -Op @{ expect = @(); scriptExpect = (Join-Path $testRoot 'checks/fail.py') }
    Assert ((-not $failing.Ok) -and $failing.Detail -match 'exit 3' -and $failing.Detail -match 'wanted something else' -and $failing.Detail -match 'stderr: boom') "detail: $($failing.Detail)"
    $expectFirst = Test-McActionResponse -Json $response -Op @{ expect = @((ConvertFrom-TestJson '{"path":"data.n","equals":4}')); scriptExpect = (Join-Path $testRoot 'checks/ok.py') }
    Assert ((-not $expectFirst.Ok) -and $expectFirst.Detail -notmatch 'scriptExpect') 'a failed expectation stops before the script runs'
    $statusFirst = Test-McActionResponse -Json (ConvertFrom-TestJson '{"status":"FAILED","message":"no","data":{"n":5}}') -Op @{ expect = @(); scriptExpect = (Join-Path $testRoot 'checks/ok.py') }
    Assert (-not $statusFirst.Ok) 'a failed status fails before the script runs'
}

Case 'scriptExpect: runner reports it as a check and retries until the script passes' {
    $game = New-TestGame 'script'
    # The stub's world.inspect.block grows data.properties.age by one per call; the script wants age 3.
    Write-Text (Join-Path $testRoot 'script/checks/age3.py') @'
import json, sys
age = int(json.load(sys.stdin)["data"]["properties"]["age"])
print("age", age)
sys.exit(0 if age >= 3 else 1)
'@
    $spec = @'
{
  "instance": "Stub Inst", "world": { "name": "Run World" },
  "options": { "settleMs": 0, "retryDelayMs": 5 },
  "steps": [
    { "action": { "id": "world.inspect.block", "args": { "x": 1, "y": 2, "z": 3 }, "name": "script waits", "scriptExpect": "checks/age3.py", "retries": 6, "retryDelayMs": 5 } },
    { "action": { "id": "observe.capture", "scriptExpect": "checks/age3.py" } }
  ]
}
'@
    $specPath = Join-Path $testRoot 'script/s.spec.json'; Write-Text $specPath $spec
    $logPath = Join-Path $testRoot 'script/stub.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'script/work'), '-Json') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    $report = ConvertFrom-TestJson $r.Out
    $byName = @{}; foreach ($row in $report.results) { $byName[$row.name] = $row }
    AssertEqual $byName['script waits'].status 'PASS' "polling passed (stderr: $($r.Err))"
    AssertEqual $byName['script waits'].attempts 3 'the script passed on the third read'
    AssertEqual $byName['action: observe.capture'].status 'FAIL' 'a scriptExpect-only action is reported without a name'
    Assert ($byName['action: observe.capture'].detail -match 'scriptExpect age3\.py') "detail: $($byName['action: observe.capture'].detail)"
}

# ---- captureDiff -----------------------------------------------------------------------------------------------

Write-Text (Join-Path $testRoot 'make_images.py') @'
import sys
from PIL import Image
out = sys.argv[1]
base = Image.new("RGB", (100, 80), (60, 60, 60))
base.save(out + "/a.png")
changed = base.copy()
changed.paste((255, 255, 255), (20, 20, 30, 30))          # a 10x10 white square at (20,20): 100 of 8000 px
changed.save(out + "/b.png")
faint = base.copy()
faint.paste((65, 60, 60), (0, 0, 100, 80))                # every pixel differs by 5 in one channel
faint.save(out + "/faint.png")
Image.new("RGB", (50, 40), (0, 0, 0)).save(out + "/small.png")
'@
$imageDir = Join-Path $testRoot 'images'
New-Item -ItemType Directory -Force -Path $imageDir | Out-Null
$imageRun = Invoke-McPython -Arguments @('-B', (Join-Path $testRoot 'make_images.py'), $imageDir)
$havePillow = $imageRun.ExitCode -eq 0
if (-not $havePillow) { Write-Output "NOTE Pillow is not installed ($($imageRun.Err.Trim())); the image comparison cases are skipped" }

Case 'captureDiff: validation, expansion and capture references' {
    $diff = @{ name = 'moved'; a = 'before'; b = 'after'; region = @(0, 0, 10, 10); minChangedFraction = 0.01 }
    AssertEqual (Get-StepProblems @{ captureDiff = $diff }) '' 'a good step validates'
    AssertEqual (Get-StepProblems @{ captureDiff = @{ name = 'n'; a = 'a'; b = 'b'; maxChangedFraction = '${f}'; threshold = 0 } }) '' 'a variable fraction and threshold 0 validate'
    foreach ($row in @(
            @{ Edit = { param($d) $d.Remove('minChangedFraction') }; Expect = 'needs minChangedFraction and/or maxChangedFraction' },
            @{ Edit = { param($d) $d.minChangedFraction = 2 }; Expect = 'minChangedFraction must be between 0 and 1' },
            @{ Edit = { param($d) $d.maxChangedFraction = 'lots' }; Expect = 'maxChangedFraction must be a number' },
            @{ Edit = { param($d) $d.region = @(1, 2, 3) }; Expect = 'region must be a list [x, y, width, height]' },
            @{ Edit = { param($d) $d.region = @(0, 0, 0, 5) }; Expect = 'region[2] must be an integer >= 1' },
            @{ Edit = { param($d) $d.region = @(-1, 0, 5, 5) }; Expect = 'region[0] must be an integer >= 0' },
            @{ Edit = { param($d) $d.threshold = 300 }; Expect = 'threshold must be an integer 0..255' },
            @{ Edit = { param($d) $d.Remove('a') }; Expect = 'a must be a non-empty string' },
            @{ Edit = { param($d) $d.extra = 1 }; Expect = "unknown key 'extra'" })) {
        $copy = @{} + $diff
        & $row.Edit $copy
        $text = Get-StepProblems @{ captureDiff = $copy }
        Assert ($text -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)', got: $text"
    }
    $op = Expand-One @{ captureDiff = @{ name = 'n'; a = 'a'; b = 'b'; region = @('${w}', 0, 5, 5); maxChangedFraction = '${f}' } } @{ world = 'W'; w = 7; f = '0.001' }
    AssertEqual $op.kind 'captureDiff' 'kind'; AssertEqual ($op.region -join ',') '7,0,5,5' 'region'; AssertEqual $op.maxChangedFraction 0.001 'max fraction'
    Assert ($null -eq $op.minChangedFraction) 'min fraction unset'; AssertEqual $op.threshold 16 'default threshold'
    Expect-SpecError { Expand-One @{ captureDiff = @{ name = 'n'; a = 'a'; b = 'b'; minChangedFraction = 1.5 } } } 'between 0 and 1'
    # Both names must be earlier capture steps (checked when the context is built, before anything starts).
    $specPath = Join-Path $testRoot 'refs.spec.json'
    $build = {
        param($steps)
        $s = ConvertFrom-TestJson $mainSpec; $s.steps = $steps
        New-McContext -Spec $s -SpecPath $specPath -Overrides @{ jarPath = 'x.jar'; x = '304' } -CmaRepo $repo -GameDir (Join-Path $testRoot 'nogame') -WorkDir (Join-Path $testRoot 'work')
    }
    Write-Text $specPath $mainSpec
    $d = @{ captureDiff = @{ name = 'd'; a = 'one'; b = 'two'; minChangedFraction = 0.1 } }
    $ctx = & $build @(@{ capture = @{ name = 'one' } }, @{ cmd = 'say x' }, @{ capture = @{ name = 'two' } }, $d)
    AssertEqual @($ctx.Ops | Where-Object kind -eq 'captureDiff').Count 1 'a valid diff builds'
    Expect-SpecError { & $build @(@{ capture = @{ name = 'one' } }, $d) } "captureDiff b 'two' does not name an earlier capture step \(captures so far: one\)"
    Expect-SpecError { & $build @($d, @{ capture = @{ name = 'one' } }, @{ capture = @{ name = 'two' } }) } "steps\[0\]: captureDiff a 'one'"
}

Case 'captureDiff: capture_diff.py counts changed pixels in a region' {
    if (-not $havePillow) { return }
    $a = Join-Path $imageDir 'a.png'; $b = Join-Path $imageDir 'b.png'
    $whole = Invoke-McCaptureDiff -PathA $a -PathB $b
    Assert $whole.Ok "whole image: $($whole.Detail)"
    AssertEqual $whole.Changed 100 'changed pixels'; AssertEqual $whole.Total 8000 'total pixels'; AssertEqual $whole.Fraction 0.0125 'fraction'
    $inside = Invoke-McCaptureDiff -PathA $a -PathB $b -Region @(20, 20, 10, 10)
    AssertEqual $inside.Fraction 1 'the changed square is 100% of its own region'
    $outside = Invoke-McCaptureDiff -PathA $a -PathB $b -Region @(0, 0, 10, 10)
    AssertEqual $outside.Changed 0 'no change outside the square'
    $clipped = Invoke-McCaptureDiff -PathA $a -PathB $b -Region @(90, 70, 50, 50)
    AssertEqual $clipped.Total 100 'a region past the edge is clipped to the image'
    $faint = Join-Path $imageDir 'faint.png'
    AssertEqual (Invoke-McCaptureDiff -PathA $a -PathB $faint -Threshold 16).Changed 0 'a difference of 5 is below the default threshold'
    AssertEqual (Invoke-McCaptureDiff -PathA $a -PathB $faint -Threshold 4).Changed 8000 'a difference of 5 counts at threshold 4'
    $mismatch = Invoke-McCaptureDiff -PathA $a -PathB (Join-Path $imageDir 'small.png')
    Assert ((-not $mismatch.Ok) -and $mismatch.Detail -match 'differ in size: 100x80 vs 50x40') "size mismatch: $($mismatch.Detail)"
    $empty = Invoke-McCaptureDiff -PathA $a -PathB $b -Region @(500, 500, 10, 10)
    Assert ((-not $empty.Ok) -and $empty.Detail -match 'region .* is empty') "empty region: $($empty.Detail)"
    $missing = Invoke-McCaptureDiff -PathA $a -PathB (Join-Path $imageDir 'nope.png')
    Assert ((-not $missing.Ok) -and $missing.Detail -match 'cannot read an image') "missing file: $($missing.Detail)"
}

Case 'captureDiff: verdicts for minChangedFraction and maxChangedFraction' {
    $result = @{ Ok = $true; Changed = 100; Total = 8000; Fraction = 0.0125; Region = @(0, 0, 100, 80) }
    Assert (Test-McCaptureDiffResult -Result $result -Op @{ minChangedFraction = 0.01; threshold = 16 }).Ok 'min met'
    $low = Test-McCaptureDiffResult -Result $result -Op @{ minChangedFraction = 0.05; threshold = 16 }
    Assert ((-not $low.Ok) -and $low.Detail -match 'changed 1\.25%' -and $low.Detail -match 'wanted at least 5%') "min missed: $($low.Detail)"
    Assert (Test-McCaptureDiffResult -Result $result -Op @{ maxChangedFraction = 0.02; threshold = 16 }).Ok 'max met'
    $high = Test-McCaptureDiffResult -Result $result -Op @{ maxChangedFraction = 0.001; threshold = 16 }
    Assert ((-not $high.Ok) -and $high.Detail -match 'wanted at most 0\.1%') "max exceeded: $($high.Detail)"
    Assert (Test-McCaptureDiffResult -Result $result -Op @{ minChangedFraction = 0.01; maxChangedFraction = 0.02; threshold = 16 }).Ok 'band met'
    Assert (-not (Test-McCaptureDiffResult -Result @{ Changed = 0; Total = 10; Fraction = 0.0; Region = @(0, 0, 5, 2) } -Op @{ minChangedFraction = 0.0001; threshold = 16 }).Ok) 'no change fails a min'
}

# ---- copyBefore, file operations and restart -------------------------------------------------------------------

Case 'copyBefore and restart: validation and expansion' {
    $spec = ConvertFrom-TestJson $mainSpec
    $spec.copyBefore = @(@{ from = 'packs/a.zip'; to = 'resourcepacks/a.zip' })
    $found = Test-McSpec $spec
    AssertEqual ($found -join '; ') '' 'a good copyBefore validates'
    foreach ($row in @(
            @{ Value = 'x'; Expect = 'must be a list of {from, to}' },
            @{ Value = @(@{ from = 'a' }); Expect = 'to must be a path string' },
            @{ Value = @(@{ from = 'a'; to = 'b'; mode = 1 }); Expect = "unknown key 'mode'" },
            @{ Value = @('a'); Expect = 'must be an object {from, to}' })) {
        $bad = ConvertFrom-TestJson $mainSpec; $bad.copyBefore = $row.Value
        $found = Test-McSpec $bad
        $text = $found -join "`n"
        Assert ($text -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)', got: $text"
    }
    foreach ($row in @(
            @{ Step = @{ restart = @{ files = 'x' } }; Expect = 'files must be a list' },
            @{ Step = @{ restart = @{ files = @(@{ delete = 'a'; copy = @{ from = 'a'; to = 'b' } }) } }; Expect = 'exactly one of delete, copy' },
            @{ Step = @{ restart = @{ files = @(@{ delete = '' }) } }; Expect = 'delete must be a path inside the game folder' },
            @{ Step = @{ restart = @{ files = @(@{ copy = @{ from = 'a' } }) } }; Expect = 'to must be a path string' },
            @{ Step = @{ restart = @{ files = @(@{ remove = 'a' }) } }; Expect = "unknown key 'remove'" },
            @{ Step = @{ restart = @{ world = '' } }; Expect = 'world must be a non-empty world name' },
            @{ Step = @{ restart = @{ extra = 1 } }; Expect = "unknown key 'extra'" })) {
        $text = Get-StepProblems $row.Step
        Assert ($text -match [regex]::Escape($row.Expect)) "expected '$($row.Expect)', got: $text"
    }
    AssertEqual (Get-StepProblems @{ restart = @{} }) '' 'a bare restart validates'
    $onFail = Get-StepProblems @{ check = @{ name = 'n'; execute = 'if x'; onFail = @(@{ restart = @{} }) } }
    Assert ($onFail -match 'only cmd and action') 'restart is not allowed in onFail'
    $op = Expand-One @{ restart = @{ world = '${world}'; files = @(@{ delete = 'saves/${world}/data/x.dat' }, @{ copy = @{ from = 'fixtures/p.json'; to = 'config/p.json' } }) } } @{ world = 'My World' }
    AssertEqual $op.kind 'restart' 'kind'; AssertEqual $op.world 'My World' 'world'
    AssertEqual $op.files[0].op 'delete' 'delete op'; AssertEqual $op.files[0].path 'saves/My World/data/x.dat' 'delete path expanded'
    AssertEqual $op.files[1].op 'copy' 'copy op'; AssertEqual $op.files[1].from (Join-Path $testRoot 'fixtures/p.json') 'copy source is relative to the spec'
    AssertEqual (Expand-One @{ restart = @{} } @{ world = 'Dflt' }).world 'Dflt' 'the spec world is the default'
    Assert (@((Expand-One @{ restart = @{} }).files).Count -eq 0) 'no file operations by default'
}

Case 'copyBefore and restart: targets outside the game folder are spec errors' {
    $specPath = Join-Path $testRoot 'outside.spec.json'; Write-Text $specPath $mainSpec
    $gameDir = Join-Path $testRoot 'outsidegame'
    $build = {
        param($edit)
        $s = ConvertFrom-TestJson $mainSpec; & $edit $s
        New-McContext -Spec $s -SpecPath $specPath -Overrides @{ jarPath = 'x.jar'; x = '304' } -CmaRepo $repo -GameDir $gameDir -WorkDir (Join-Path $testRoot 'work')
    }
    $ctx = & $build { param($s) $s.copyBefore = @(@{ from = 'fx/pack.zip'; to = 'resourcepacks/pack.zip' }, @{ from = 'fx/dp'; to = 'saves/${world}/datapacks/dp' }) }
    AssertEqual $ctx.CopyBefore[0].to (Join-Path $gameDir 'resourcepacks/pack.zip') 'to resolved under the game folder'
    AssertEqual $ctx.CopyBefore[0].from (Join-Path $testRoot 'fx/pack.zip') 'from resolved under the spec folder'
    Assert ($ctx.CopyBefore[1].to -like "*saves*Run World*datapacks*dp") 'variables expand in to'
    Expect-SpecError { & $build { param($s) $s.copyBefore = @(@{ from = 'a'; to = '../escape.txt' }) } } 'copyBefore: target is outside the game folder'
    Expect-SpecError { & $build { param($s) $s.copyBefore = @(@{ from = 'a'; to = (Join-Path $testRoot 'elsewhere/x') }) } } 'outside the game folder'
    Expect-SpecError { & $build { param($s) $s.copyBefore = @(@{ from = 'a'; to = '.' }) } } 'outside the game folder'
    Expect-SpecError { & $build { param($s) $s.steps = @(@{ restart = @{ files = @(@{ delete = '../../x' }) } }) } } 'steps\[0\]: restart delete path is outside the game folder'
    Expect-SpecError { & $build { param($s) $s.steps = @(@{ restart = @{ files = @(@{ copy = @{ from = 'a'; to = '..\y' } }) } }) } } 'restart copy path is outside'
    $fine = & $build { param($s) $s.steps = @(@{ restart = @{ files = @(@{ delete = 'saves/${world}/data/x.dat' }) } }) }
    AssertEqual @($fine.Ops | Where-Object kind -eq 'restart').Count 1 'a restart inside the game folder builds'
}

Case 'file operations: copy a file and a folder, delete a file and a folder, refuse the outside' {
    $root = Join-Path $testRoot 'fileops'
    $gameDir = Join-Path $root 'game'
    Write-Text (Join-Path $root 'fx/pack.zip') 'zip'
    Write-Text (Join-Path $root 'fx/dp/pack.mcmeta') 'meta'
    Write-Text (Join-Path $root 'fx/dp/data/x/recipes/r.json') 'recipe'
    Write-Text (Join-Path $gameDir 'saves/W/data/state.dat') 'state'
    Write-Text (Join-Path $gameDir 'saves/W/datapacks/old/old.txt') 'old'
    $notes = Invoke-McFileOperations -GameDir $gameDir -Operations @(
        @{ op = 'copy'; from = (Join-Path $root 'fx/pack.zip'); to = 'resourcepacks/pack.zip' },
        @{ op = 'copy'; from = (Join-Path $root 'fx/dp'); to = 'saves/W/datapacks/dp' },
        @{ op = 'delete'; path = 'saves/W/data/state.dat' },
        @{ op = 'delete'; path = 'saves/W/datapacks/old' },
        @{ op = 'delete'; path = 'saves/W/never-there.dat' })
    AssertEqual (Get-Content -LiteralPath (Join-Path $gameDir 'resourcepacks/pack.zip') -Raw).Trim() 'zip' 'file copied, parent folders created'
    AssertEqual (Get-Content -LiteralPath (Join-Path $gameDir 'saves/W/datapacks/dp/data/x/recipes/r.json') -Raw).Trim() 'recipe' 'folder copied with its contents'
    Assert (-not (Test-Path -LiteralPath (Join-Path $gameDir 'saves/W/data/state.dat'))) 'file deleted'
    Assert (-not (Test-Path -LiteralPath (Join-Path $gameDir 'saves/W/datapacks/old'))) 'folder deleted'
    AssertEqual @($notes).Count 5 'a note per operation'; Assert (($notes -join '|') -match 'nothing to delete') 'a missing path is noted, not an error'
    Write-Text (Join-Path $gameDir 'resourcepacks/pack.zip') 'older'
    [void](Invoke-McFileOperations -GameDir $gameDir -Operations @(@{ op = 'copy'; from = (Join-Path $root 'fx/pack.zip'); to = 'resourcepacks/pack.zip' }))
    AssertEqual (Get-Content -LiteralPath (Join-Path $gameDir 'resourcepacks/pack.zip') -Raw).Trim() 'zip' 'an existing target is overwritten'
    foreach ($bad in @(
            @{ op = 'delete'; path = '../fx/pack.zip' }, @{ op = 'delete'; path = '.' }, @{ op = 'delete'; path = $root },
            @{ op = 'copy'; from = (Join-Path $root 'fx/pack.zip'); to = '../pack.zip' })) {
        $threw = $false
        try { [void](Invoke-McFileOperations -GameDir $gameDir -Operations @($bad)) } catch { $threw = $_.Exception.Message -match 'refusing' }
        Assert $threw "refused: $($bad | ConvertTo-Json -Compress)"
    }
    Assert (Test-Path -LiteralPath (Join-Path $root 'fx/pack.zip')) 'nothing outside the game folder was touched'
    $threw = $false
    try { [void](Invoke-McFileOperations -GameDir $gameDir -Operations @(@{ op = 'copy'; from = (Join-Path $root 'fx/none.zip'); to = 'a.zip' })) } catch { $threw = $_.Exception.Message -match 'copy source not found' }
    Assert $threw 'a missing copy source is an error'
}

Case 'restart and copyBefore: -WhatIf lists them and the call plan has the quit and ready' {
    $game = New-TestGame 'restartplan'
    $spec = @'
{
  "instance": "Stub Inst", "world": { "name": "Run World", "copyFrom": "Source World" },
  "copyBefore": [ { "from": "fx/pack.zip", "to": "resourcepacks/pack.zip" } ],
  "options": { "settleMs": 0 },
  "steps": [
    { "cmd": "say before" },
    { "restart": { "world": "${world}", "files": [ { "delete": "saves/${world}/data/x.dat" }, { "copy": { "from": "fx/p.json", "to": "config/p.json" } } ] } },
    { "cmd": "say after" }
  ]
}
'@
    $specPath = Join-Path $testRoot 'restartplan/r.spec.json'; Write-Text $specPath $spec
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'restartplan/work'), '-WhatIf') @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'restartplan/stub.log') }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    foreach ($needle in 'copy before start:', 'resourcepacks', 'restart (steps[1]): delete saves/Run World/data/x.dat', 'restart (steps[1]): copy', '[steps] restart: quit', '[steps] restart: ready') {
        Assert $r.Out.Contains($needle) "missing '$needle' in:`n$($r.Out)"
    }
    $json = ConvertFrom-TestJson (Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', (Join-Path $testRoot 'restartplan/work'), '-WhatIf', '-Json') @{ MCCHECK_STUB_LOG = (Join-Path $testRoot 'restartplan/stub.log') }).Out
    AssertEqual @($json.copyBefore).Count 1 'copyBefore in the JSON'; AssertEqual @($json.restarts).Count 1 'restarts in the JSON'
    Assert (-not (Test-Path -LiteralPath (Join-Path $testRoot 'restartplan/stub.log'))) 'WhatIf ran nothing'
    Assert (-not (Test-Path -LiteralPath (Join-Path $game 'resourcepacks/pack.zip'))) 'WhatIf copied nothing'
}

Case 'restart: quits, applies the file operations, enters the world again; copyBefore runs after the world copy' {
    $game = New-TestGame 'restart'
    $work = Join-Path $testRoot 'restart/work'
    Write-Text (Join-Path $testRoot 'restart/fx/pack.txt') 'pack v1'
    Write-Text (Join-Path $testRoot 'restart/fx/dp/pack.mcmeta') 'dp'
    Write-Text (Join-Path $testRoot 'restart/fx/restored.json') 'restored'
    $spec = @'
{
  "instance": "Stub Inst", "world": { "name": "Run World", "copyFrom": "Source World" },
  "copyBefore": [ { "from": "fx/pack.txt", "to": "resourcepacks/pack.txt" }, { "from": "fx/dp", "to": "saves/${world}/datapacks/dp" } ],
  "log": { "failOnErrors": false },
  "options": { "settleMs": 0, "retryDelayMs": 5 },
  "steps": [
    { "cmd": "say first session" },
    { "action": { "id": "observe.capture", "name": "first session" } },
    { "restart": { "world": "${world}", "files": [ { "delete": "cache/data.bin" }, { "copy": { "from": "fx/restored.json", "to": "config/restored.json" } } ] } },
    { "action": { "id": "observe.capture", "name": "second session" } },
    { "cmd": "say second session" }
  ]
}
'@
    $specPath = Join-Path $testRoot 'restart/r.spec.json'; Write-Text $specPath $spec
    $logPath = Join-Path $testRoot 'restart/stub.log'
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $repo, '-GameDir', $game, '-WorkDir', $work, '-Json') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    Assert $report.ok 'report ok'
    $restartRow = @($report.results | Where-Object { $_.kind -eq 'restart' })
    AssertEqual $restartRow.Count 1 'one restart result'; AssertEqual $restartRow[0].status 'INFO' 'restart is informational when it works'
    $copyRow = @($report.results | Where-Object { $_.kind -eq 'copy' }); AssertEqual $copyRow.Count 1 'copyBefore result'
    Assert (-not (Test-Path -LiteralPath (Join-Path $game 'cache/data.bin'))) 'the restart deleted the file'
    AssertEqual (Get-Content -LiteralPath (Join-Path $game 'config/restored.json') -Raw).Trim() 'restored' 'the restart copied the file'
    AssertEqual (Get-Content -LiteralPath (Join-Path $game 'resourcepacks/pack.txt') -Raw).Trim() 'pack v1' 'copyBefore copied the pack'
    Assert (Test-Path -LiteralPath (Join-Path $game 'saves/Run World/datapacks/dp/pack.mcmeta')) 'copyBefore reached into the freshly copied world (it ran after the world copy)'
    $sequence = @(Get-StubLog $logPath | ForEach-Object {
            $parts = $_ -split "`t"
            switch ($parts[0]) { 'instance' { "instance $($parts[1])" } 'ready' { "ready $($parts[-1])" } default { "$($parts[0]) $($parts[1])" } }
        } | Where-Object { $_ -match '^(instance|ready) ' -or $_ -eq 'agent observe.capture' })
    AssertEqual ($sequence -join ',') 'instance quit,ready menu,ready world,agent observe.capture,instance quit,ready menu,ready world,agent observe.capture,instance quit' 'quit, then the staged ready again, then the final quit'
}

Case 'schema: accepts the click, captureDiff, restart and scriptExpect steps and rejects bad ones' {
    $schemaFile = Join-Path $toolDir 'mc-check.schema.json'
    $good = @'
{
  "world": { "name": "w" },
  "copyBefore": [ { "from": "fx/pack.zip", "to": "resourcepacks/pack.zip" } ],
  "steps": [
    { "clickWidget": { "text": "Pillar IDs" } },
    { "clickWidget": { "idPrefix": "exampleconfigscreen.button.others", "button": 1, "modifiers": 1, "index": 2, "name": "n", "retries": 2, "settleMs": 0 } },
    { "clickText": { "matches": "^S-P[0-9]+$" } },
    { "action": { "id": "screen.inspect", "scriptExpect": "checks/a.py", "retries": 1 } },
    { "captureDiff": { "name": "d", "a": "x", "b": "y", "region": [0, 0, 10, 10], "minChangedFraction": 0.01, "threshold": 8 } },
    { "captureDiff": { "name": "d2", "a": "x", "b": "y", "maxChangedFraction": 0.001 } },
    { "restart": { "world": "${world}", "files": [ { "delete": "saves/w/data/x.dat" }, { "copy": { "from": "a", "to": "b" } } ] } },
    { "restart": {} }
  ]
}
'@
    $schemaError = $null
    $accepted = Test-Json -Json $good -SchemaFile $schemaFile -ErrorAction SilentlyContinue -ErrorVariable schemaError
    Assert $accepted "the new steps satisfy the schema: $(@($schemaError | ForEach-Object { $_.ToString() }) | Select-Object -First 3)"
    foreach ($bad in @(
            '{"world":{"name":"w"},"steps":[{"clickWidget":{}}]}',
            '{"world":{"name":"w"},"steps":[{"clickText":{"idPrefix":"x"}}]}',
            '{"world":{"name":"w"},"steps":[{"captureDiff":{"name":"d","a":"x","b":"y"}}]}',
            '{"world":{"name":"w"},"steps":[{"captureDiff":{"name":"d","a":"x","b":"y","minChangedFraction":2}}]}',
            '{"world":{"name":"w"},"steps":[{"restart":{"files":[{"delete":"a","copy":{"from":"a","to":"b"}}]}}]}',
            '{"world":{"name":"w"},"steps":[{"restart":{"files":[{"remove":"a"}]}}]}',
            '{"world":{"name":"w"},"copyBefore":[{"from":"a"}],"steps":[]}')) {
        Assert (-not (Test-Json -Json $bad -SchemaFile $schemaFile -ErrorAction SilentlyContinue)) "the schema rejects: $bad"
    }
}

# =================================================================================================================
# HTTP transport against a stub bridge (System.Net.HttpListener in a background runspace)
# =================================================================================================================

$stubServerScript = {
    param($State)
    $listener = [System.Net.HttpListener]::new()
    $listener.Prefixes.Add($State.Prefix)
    $listener.Start()
    $State.Ready = $true
    $requests = @{}
    $plans = @{}
    $send = {
        param($Context, [int]$Code, $Object)
        $bytes = [Text.Encoding]::UTF8.GetBytes(($Object | ConvertTo-Json -Depth 10 -Compress))
        $Context.Response.StatusCode = $Code
        $Context.Response.ContentType = 'application/json'
        $Context.Response.ContentLength64 = $bytes.Length
        $Context.Response.OutputStream.Write($bytes, 0, $bytes.Length)
        $Context.Response.OutputStream.Close()
    }
    while (-not $State.Stop) {
        $task = $listener.GetContextAsync()
        while (-not $task.Wait(100)) { if ($State.Stop) { break } }
        if ($State.Stop) { break }
        $context = $task.Result
        try {
            $method = $context.Request.HttpMethod
            $path = $context.Request.Url.AbsolutePath
            $body = if ($method -eq 'POST') { [IO.StreamReader]::new($context.Request.InputStream, [Text.Encoding]::UTF8).ReadToEnd() } else { '' }
            $auth = [string]$context.Request.Headers['Authorization']
            $State.Log.Add("$method $path | $auth | $body") | Out-Null
            if ($auth -ne "Bearer $($State.Token)") { & $send $context 401 @{ error = 'unauthorized' }; continue }
            if ($method -eq 'POST' -and ($path -eq '/v1/actions' -or $path -eq '/v1/plans') -and $State.Throttle -gt 0) {
                $State.Throttle = $State.Throttle - 1
                & $send $context 429 @{ error = 'rate limited' }; continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/status') { & $send $context 200 @{ running = $true; armed = $true; maxEventWaitMillis = 25000 }; continue }
            if ($method -eq 'POST' -and $path -eq '/v1/actions') {
                $request = ConvertFrom-Json -InputObject $body -AsHashtable
                if ($State.Reject -contains $request.action) { & $send $context 400 @{ error = "unknown argument 'bogus' for $($request.action)" }; continue }
                $status = 'SUCCEEDED'; $feedback = @('ok'); $data = @{ routing = 'local' }
                if ($request.action -eq 'command') {
                    $c = [string]$request.arguments.command
                    if ($c -match 'always-fail') { $status = 'FAILED'; $feedback = @('Unknown command') }
                    elseif ($c -match 'flaky') { $State.Flaky = $State.Flaky + 1; if ($State.Flaky -lt 2) { $status = 'FAILED' } }
                    elseif ($c -match 'rejected') { $data.routing = 'rejected' }
                    elseif ($c -match 'feedback-failed') { $feedback = @('Test failed: nothing') }
                    elseif ($c -match '^data get') { $feedback = @('Entity data: [{id:"minecraft:glass_bottle"}]') }
                }
                if ($request.action -eq 'observe.capture') { $data.imagePath = 'C:/shots/shot.png' }
                $data.feedback = $feedback
                $requests[$request.requestId] = @{ polls = 0; hang = ($State.Hang -contains $request.action); result = @{ status = $status; message = ''; data = $data } }
                & $send $context 202 @{ requestId = $request.requestId; cmaRequestId = [Guid]::NewGuid().ToString() }; continue
            }
            if ($method -eq 'GET' -and $path -match '^/v1/requests/([0-9a-f-]{36})$') {
                $entry = $requests[$Matches[1]]
                if ($null -eq $entry) { & $send $context 404 @{ error = 'unknown request' }; continue }
                $entry.polls++
                if ($entry.hang -or $entry.polls -le $State.PollsBefore) { & $send $context 200 @{ result = @{ status = $(if ($entry.polls % 2) { 'QUEUED' } else { 'RUNNING' }) } } }
                else { & $send $context 200 @{ result = $entry.result } }
                continue
            }
            if ($method -eq 'POST' -and $path -match '^/v1/(requests|plans)/[0-9a-f-]{36}/cancel$') { & $send $context 200 @{ cancelled = $true }; continue }
            if ($method -eq 'POST' -and $path -eq '/v1/plans') {
                $request = ConvertFrom-Json -InputObject $body -AsHashtable
                $plans[$request.planId] = @($request.plan.steps)
                & $send $context 202 @{ planId = $request.planId }; continue
            }
            if ($method -eq 'GET' -and $path -match '^/v1/plans/([0-9a-f-]{36})$') {
                $steps = $plans[$Matches[1]]
                if ($null -eq $steps) { & $send $context 404 @{ error = 'unknown plan' }; continue }
                $bad = @($steps | Where-Object { $_.arguments.command -match 'badcmd' }).Count
                $planStatus = if ($State.PlanHang) { 'RUNNING' } elseif ($bad -gt 0) { 'FAILED' } else { 'SUCCEEDED' }
                & $send $context 200 @{ plan = @{ status = $planStatus; message = $(if ($bad -gt 0) { 'a step failed' } else { '' }) } }; continue
            }
            if ($method -eq 'GET' -and $path -match '^/v1/plans/([0-9a-f-]{36})/events$') {
                $steps = $plans[$Matches[1]]
                $events = @(); $sequence = 0
                foreach ($step in $steps) {
                    $sequence++
                    if ($step.arguments.command -match 'badcmd') { $events += @{ sequence = $sequence; type = 'step.failed'; data = @{ stepId = $step.id; reason = 'stub failure' } } }
                    else { $events += @{ sequence = $sequence; type = 'step.succeeded'; data = @{ stepId = $step.id } } }
                }
                & $send $context 200 @{ events = $events; latestSequence = $sequence; truncated = $false }; continue
            }
            & $send $context 404 @{ error = "no route $method $path" }
        } catch {
            try { & $send $context 500 @{ error = $_.Exception.Message } } catch { $null = $_ }
        }
    }
    $listener.Stop()
}

$tcp = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0); $tcp.Start()
$stubPort = $tcp.LocalEndpoint.Port; $tcp.Stop()
$stubToken = 'A' * 43
$stubTokenFile = Join-Path $testRoot 'http/bridge-token.txt'
Write-Text $stubTokenFile $stubToken
$stub = [hashtable]::Synchronized(@{
        Prefix = "http://127.0.0.1:$stubPort/"; Token = $stubToken; Ready = $false; Stop = $false
        Log = [System.Collections.ArrayList]::new(); Throttle = 0; PollsBefore = 0; Reject = @(); Hang = @(); Flaky = 0; PlanHang = $false })
$stubShell = [powershell]::Create()
$null = $stubShell.AddScript($stubServerScript.ToString()).AddArgument($stub)
$stubHandle = $stubShell.BeginInvoke()
$deadline = [DateTime]::UtcNow.AddSeconds(10)
while (-not $stub.Ready -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 50 }
if (-not $stub.Ready) { Write-Output "FAIL stub bridge did not start: $($stubShell.Streams.Error | Select-Object -First 1)"; $failures++ }

$httpCtx = @{ CmaRepo = $repo; Instance = 'Stub Inst'; Options = @{ chunk = 2; feedbackTicks = 4 } }
function Reset-Stub { $stub.Log.Clear(); $stub.Throttle = 0; $stub.PollsBefore = 0; $stub.Reject = @(); $stub.Hang = @(); $stub.Flaky = 0; $stub.PlanHang = $false; $stub.Token = $stubToken; Write-Text $stubTokenFile $stubToken }
function Use-StubHttp { Reset-Stub; Set-McTransport http @{ BaseUrl = "http://127.0.0.1:$stubPort"; TokenFile = $stubTokenFile } }
function Get-StubRequests([string]$Pattern) { , @($stub.Log | Where-Object { $_ -match $Pattern }) }
function Get-StubBody([string]$Entry) { ConvertFrom-TestJson (($Entry -split ' \| ', 3)[2]) }
$script:McRateLimitDelaySeconds = 0.05

Case 'http: an action is submitted with the bridge protocol and returns the cma-agent JSON shape' {
    Use-StubHttp
    $call = Get-McCommandCall $httpCtx 'setblock 1 2 3 stone' 4
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call $call -TimeoutSec 30
    AssertEqual $r.ExitCode 0 'exit code'; Assert (-not $r.TimedOut) 'not timed out'
    AssertEqual $r.Json.status 'SUCCEEDED' 'status'; AssertEqual $r.Json.action 'command' 'action'
    Assert ($r.Json.ContainsKey('requestId') -and $r.Json.ContainsKey('message') -and $r.Json.ContainsKey('data')) 'compact keys'
    AssertEqual (Get-McFeedbackText $r.Json) 'ok' 'feedback'
    Assert (Test-McCommandResponse -Json $r.Json -Raw $r.Text).Ok 'classified as PASS'
    $post = (Get-StubRequests '^POST /v1/actions')
    AssertEqual $post.Count 1 'one POST'
    $body = Get-StubBody $post[0]
    AssertEqual $body.protocolVersion 1 "protocolVersion"; AssertEqual $body.action 'command' 'action'; AssertEqual $body.timeoutTicks 1200 'timeoutTicks'
    AssertEqual $body.arguments.command 'setblock 1 2 3 stone' 'command'; AssertEqual $body.arguments.feedbackTicks 4 'feedbackTicks'
    Assert ($post[0] -match '"feedbackTicks":4[,}]') 'feedbackTicks stays a number'
    Assert ($body.requestId -match '^[0-9a-f-]{36}$') 'requestId is a UUID'
    Assert ($post[0] -match "Bearer $stubToken") 'bearer token'
    AssertEqual $r.Json.requestId $body.requestId 'answer names the request'
}

Case 'http: polls until the result is terminal' {
    Use-StubHttp; $stub.PollsBefore = 4
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McActionCall $httpCtx 'screen.inspect' @{ includeText = $true }) -TimeoutSec 30
    AssertEqual $r.Json.status 'SUCCEEDED' 'terminal status'
    AssertEqual (Get-StubRequests '^GET /v1/requests/').Count 5 'four unfinished answers then the result'
    Assert ((Get-StubBody (Get-StubRequests '^POST /v1/actions')[0]).arguments.includeText) 'arguments are passed through'
}

Case 'http: PASS/FAIL classification matches the process path for failed, rejected and feedback failures' {
    Use-StubHttp
    $failed = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'always-fail' 3) -TimeoutSec 30
    AssertEqual $failed.ExitCode 0 'a FAILED action is still an answer'
    $o = Test-McCommandResponse -Json $failed.Json -Raw $failed.Text; Assert (-not $o.Ok) 'FAILED is a failure'; Assert ($o.Detail -match 'status=FAILED') $o.Detail
    $rejected = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'rejected thing' 3) -TimeoutSec 30
    $o = Test-McCommandResponse -Json $rejected.Json -Raw $rejected.Text; Assert (-not $o.Ok) 'rejected is a failure'; Assert ($o.Detail -match 'routing=rejected') $o.Detail
    $text = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'feedback-failed x' 3) -TimeoutSec 30
    $o = Test-McCommandResponse -Json $text.Json -Raw $text.Text; Assert (-not $o.Ok) 'failed feedback is a failure'
    $data = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'data get entity @s Inventory' 3) -TimeoutSec 30
    $op = @{ expectContains = @('glass_bottle'); expectNotContains = @('diamond') }
    Assert (Test-McDataResponse -Json $data.Json -Op $op -Raw $data.Text).Ok 'checkData expectations'
    $op2 = @{ expectContains = @('diamond') }
    Assert (-not (Test-McDataResponse -Json $data.Json -Op $op2 -Raw $data.Text).Ok) 'missing text fails'
}

Case 'http: the token file is read for every request (it rotates on restart)' {
    Use-StubHttp
    $first = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say a' 3) -TimeoutSec 30
    AssertEqual $first.Json.status 'SUCCEEDED' 'old token'
    $rotated = 'B' * 43
    $stub.Token = $rotated; Write-Text $stubTokenFile $rotated
    $second = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say b' 3) -TimeoutSec 30
    AssertEqual $second.Json.status 'SUCCEEDED' 'new token picked up'
    $stub.Token = 'C' * 43   # the token file now disagrees with the bridge
    $third = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say c' 3) -TimeoutSec 30
    AssertEqual $third.ExitCode 1 'unauthorised'; Assert ($third.Text -match 'CMA bridge request failed') $third.Text; Assert ($third.Text -match 'unauthorized') $third.Text
    Write-Text $stubTokenFile 'short'
    $bad = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say d' 3) -TimeoutSec 30
    AssertEqual $bad.ExitCode 1 'malformed token'; Assert ($bad.Text -match 'Malformed CMA bridge token file') $bad.Text
}

Case 'http: a 400 is exit 1 with the bridge message, and the body is still parsed' {
    Use-StubHttp; $stub.Reject = @('ui.click')
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McActionCall $httpCtx 'ui.click' @{ x = 1; y = 2 }) -TimeoutSec 30
    AssertEqual $r.ExitCode 1 'exit code'; Assert ($r.Text -match 'CMA bridge request failed') $r.Text; Assert ($r.Text -match 'unknown argument') $r.Text
    Assert ($r.Json -and $r.Json.error -match 'bogus') 'the error body is parsed like the process path does'
    AssertEqual (Get-StubRequests '^GET /v1/requests/').Count 0 'nothing polled after a rejected submit'
}

Case 'http: HTTP 429 is retried until accepted' {
    Use-StubHttp; $stub.Throttle = 2
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say hi' 3) -TimeoutSec 30
    AssertEqual $r.Json.status 'SUCCEEDED' 'eventually accepted'
    AssertEqual (Get-StubRequests '^POST /v1/actions').Count 3 'two 429s and the accepted POST'
}

Case 'http: an unreachable bridge is exit 1 for an action and exit 2 for a batch' {
    Use-StubHttp
    $dead = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0); $dead.Start(); $deadPort = $dead.LocalEndpoint.Port; $dead.Stop()
    Set-McTransport http @{ BaseUrl = "http://127.0.0.1:$deadPort"; TokenFile = $stubTokenFile }
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say hi' 3) -TimeoutSec 30
    AssertEqual $r.ExitCode 1 'action exit code'; Assert ($r.Text -match 'CMA bridge request failed') $r.Text
    $file = Join-Path $testRoot 'http/dead.txt'; Write-Text $file "say a`n"
    $b = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $file) -TimeoutSec 30
    AssertEqual $b.ExitCode 2 'batch exit code'; Assert ($null -eq $b.Json) 'no JSON'
}

Case 'http: the caller timeout ends a request that never finishes and cancels it' {
    Use-StubHttp; $stub.Hang = @('wait.world')
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McActionCall $httpCtx 'wait.world' @{ timeoutTicks = 40 }) -TimeoutSec 1
    Assert $r.TimedOut 'TimedOut'; AssertEqual $r.ExitCode -1 'exit code'
    Assert ($watch.Elapsed.TotalSeconds -lt 10) 'returns promptly'
    AssertEqual (Get-StubRequests '/cancel [|]').Count 1 'the request was cancelled'
}

Case 'http: launch, install and quit calls stay processes and forget the resolved bridge' {
    Use-StubHttp
    $script:McBridge = @{ BaseUrl = 'http://stale'; TokenFile = 'x' }
    $log = Join-Path $testRoot 'http/process.log'; $env:MCCHECK_STUB_LOG = $log
    try { $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McQuitCall $httpCtx) -TimeoutSec 60 } finally { Remove-Item Env:MCCHECK_STUB_LOG }
    AssertEqual $r.ExitCode 0 'quit exit code'; AssertEqual $r.Json.exited $true 'quit answer parsed'
    Assert (@(Get-StubLog $log)[0] -like "instance`tquit*") 'cma-instance.ps1 ran as a process'
    Assert ($null -eq $script:McBridge) 'bridge resolved again after a process call'
    AssertEqual $stub.Log.Count 0 'no HTTP request'
}

Case 'http: -Transport process keeps the process path for every call' {
    Reset-Stub; Set-McTransport process
    $log = Join-Path $testRoot 'http/process2.log'; $env:MCCHECK_STUB_LOG = $log
    try { $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say hi' 3) -TimeoutSec 60 } finally { Remove-Item Env:MCCHECK_STUB_LOG }
    AssertEqual $r.Json.status 'SUCCEEDED' 'stub cma-agent answered'
    Assert (@(Get-StubLog $log)[0] -like "agent`tcommand*") 'ran cma-agent.ps1'
    AssertEqual $stub.Log.Count 0 'no HTTP request'
}

Case 'http: command batches use plans with chunking, ids by file line and per-line failures' {
    Use-StubHttp
    $file = Join-Path $testRoot 'http/batch.txt'
    Write-Text $file "say one`n# comment`n`nsay two`nbadcmd three`nsay four`nsay five`n"
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $file) -TimeoutSec 60
    AssertEqual $r.ExitCode 1 'a failed line is exit 1'
    $j = $r.Json
    AssertEqual $j.ok $false 'ok'; AssertEqual $j.commands 5 'commands (comments and blanks skipped)'
    AssertEqual @($j.chunks).Count 3 'chunks of 2'; AssertEqual $j.okSteps 4 'okSteps'; AssertEqual $j.failedSteps 1 'failedSteps'; AssertEqual $j.chunksNotRun 0 'all ran'
    AssertEqual $j.chunks[0].status 'SUCCEEDED' 'first chunk'; AssertEqual $j.chunks[1].status 'FAILED' 'second chunk'
    $failure = $j.chunks[1].failures[0]
    AssertEqual $failure.line 5 'file line number of the failing command'; AssertEqual $failure.command 'badcmd three' 'command'; AssertEqual $failure.reason 'stub failure' 'reason'
    AssertEqual $j.chunks[1].firstLine 5 'chunk lines'; AssertEqual $j.chunks[1].ok 1 'chunk ok'
    $plans = Get-StubRequests '^POST /v1/plans'
    AssertEqual $plans.Count 3 'one plan per chunk'
    $plan = (Get-StubBody $plans[0])
    AssertEqual $plan.protocolVersion 1 'protocolVersion'; AssertEqual $plan.plan.schemaVersion 1 'schemaVersion'; AssertEqual $plan.plan.name 'cma-commands-1' 'plan name'
    AssertEqual $plan.plan.steps[0].id 'L1' 'step id'; AssertEqual $plan.plan.steps[1].id 'L4' 'step id follows the file line'
    AssertEqual $plan.plan.steps[0].action 'command' 'step action'; AssertEqual $plan.plan.steps[0].arguments.feedbackTicks 4 'feedbackTicks'
    AssertEqual $plan.plan.steps[0].onFailure 'continue' 'onFailure'
    AssertEqual $plan.plan.defaults.timeoutTicks 200 'defaults'
}

Case 'http: a command batch where everything works is exit 0; a stopped batch leaves the rest unrun' {
    Use-StubHttp
    $good = Join-Path $testRoot 'http/good.txt'; Write-Text $good "say a`nsay b`nsay c`n"
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $good) -TimeoutSec 60
    AssertEqual $r.ExitCode 0 'exit 0'; AssertEqual $r.Json.ok $true 'ok'; AssertEqual $r.Json.okSteps 3 'okSteps'
    $stub.Log.Clear()
    $bad = Join-Path $testRoot 'http/stop.txt'; Write-Text $bad "badcmd a`nsay b`nsay c`nsay d`n"
    $call = New-McCall (Get-McCmaScript $httpCtx 'cma-native-plan.ps1') @('commands', '-InstanceName', 'Stub Inst', '-File', $bad, '-Chunk', '2', '-FeedbackTicks', '3', '-OnFailure', 'stop', '-Json') 'stop'
    $s = Invoke-McTransportCall -Ctx $httpCtx -Call $call -TimeoutSec 60
    AssertEqual $s.ExitCode 1 'exit 1'; AssertEqual $s.Json.chunksNotRun 1 'second chunk not run'; AssertEqual $s.Json.chunks[1].status 'NOT_RUN' 'status'
    AssertEqual $s.Json.chunks[1].message 'Skipped after an earlier failure.' 'message'
    AssertEqual (Get-StubRequests '^POST /v1/plans').Count 1 'only one plan was sent'
}

Case 'http: batches split by size, retry HTTP 429 and report bad input as exit 2' {
    Use-StubHttp
    $big = Join-Path $testRoot 'http/big.txt'
    Write-Text $big ((1..3 | ForEach-Object { 'say ' + ('x' * 25000) }) -join "`n")
    $call = New-McCall (Get-McCmaScript $httpCtx 'cma-native-plan.ps1') @('commands', '-InstanceName', 'Stub Inst', '-File', $big, '-Chunk', '150', '-FeedbackTicks', '3', '-OnFailure', 'continue', '-Json') 'big'
    $r = Invoke-McTransportCall -Ctx $httpCtx -Call $call -TimeoutSec 60
    AssertEqual @($r.Json.chunks).Count 2 'three 25 KB lines do not fit one 64 KiB body'
    foreach ($post in (Get-StubRequests '^POST /v1/plans')) { Assert (($post -split ' \| ', 3)[2].Length -lt 65536) 'body under 64 KiB' }
    Use-StubHttp; $stub.Throttle = 2
    $small = Join-Path $testRoot 'http/small.txt'; Write-Text $small "say a`n"
    $t = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $small) -TimeoutSec 60
    AssertEqual $t.ExitCode 0 '429 on POST /v1/plans is retried'; AssertEqual (Get-StubRequests '^POST /v1/plans').Count 3 'three attempts'
    $none = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx (Join-Path $testRoot 'http/missing.txt')) -TimeoutSec 60
    AssertEqual $none.ExitCode 2 'missing file is exit 2'
    $empty = Join-Path $testRoot 'http/empty.txt'; Write-Text $empty "# nothing`n"
    AssertEqual (Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $empty) -TimeoutSec 60).ExitCode 2 'no commands is exit 2'
}

Case 'http: a plan that never finishes is cancelled and reported as TIMED_OUT' {
    Use-StubHttp; $stub.PlanHang = $true; $script:McChunkTimeoutSeconds = 1
    try {
        $file = Join-Path $testRoot 'http/hang.txt'; Write-Text $file "say a`nsay b`nsay c`n"
        $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $file) -TimeoutSec 60
    } finally { $script:McChunkTimeoutSeconds = 600 }
    AssertEqual $r.ExitCode 1 'exit 1'; AssertEqual $r.Json.chunks[0].status 'TIMED_OUT' 'chunk status'; AssertEqual $r.Json.chunks[0].failed 2 'chunk failed count'
    AssertEqual $r.Json.chunksNotRun 1 'rest not run'
    AssertEqual (Get-StubRequests '/cancel [|]').Count 1 'plan cancelled'
}

Case 'runner end to end over HTTP: same results as the process transport' {
    Use-StubHttp
    Set-McTransport process
    $httpRepo = Join-Path $testRoot 'cmahttp'
    New-Item -ItemType Directory -Path $httpRepo -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $repo 'scripts') -Destination (Join-Path $httpRepo 'scripts') -Recurse
    Write-Text (Join-Path $httpRepo 'scripts/cma-instance-bridge.ps1') @'
function Resolve-CmaInstanceBridge {
    param([string]$InstanceName, [string]$PrismRoot = '')
    [pscustomobject]@{ GameRoot = ''; TokenFile = $env:MCCHECK_STUB_TOKENFILE; BaseUrl = $env:MCCHECK_STUB_BASEURL }
}
'@
    $results = @{}
    foreach ($mode in 'process', 'http') {
        $game = New-TestGame "e2e-$mode"
        $work = Join-Path $testRoot "e2e-$mode/work"
        $logPath = Join-Path $testRoot "e2e-$mode/stub.log"
        $specPath = Join-Path $testRoot "e2e-$mode/main.spec.json"; Write-Text $specPath $mainSpec
        $jar = Join-Path $testRoot "e2e-$mode/mymod-1.0.jar"; Write-Text $jar 'jar'
        Reset-Stub
        $envs = @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_TOKENFILE = $stubTokenFile; MCCHECK_STUB_BASEURL = "http://127.0.0.1:$stubPort" }
        $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $(if ($mode -eq 'http') { $httpRepo } else { $repo }), '-GameDir', $game, '-WorkDir', $work, '-Jar', $jar, '-Var', 'x=304', '-Json', '-Transport', $mode) $envs
        AssertEqual $r.Code 0 "$mode exit code (stderr: $($r.Err))"
        $results[$mode] = ConvertFrom-TestJson $r.Out
        if ($mode -eq 'http') {
            Assert ((Get-StubRequests '^POST /v1/actions').Count -ge 8) 'actions went over HTTP'
            AssertEqual (Get-StubRequests '^POST /v1/plans').Count 3 'three batches went over HTTP'
            $agentCalls = @(Get-StubLog $logPath | Where-Object { $_ -like 'agent*' -or $_ -like 'plan*' })
            AssertEqual $agentCalls.Count 0 'cma-agent.ps1 and cma-native-plan.ps1 were not spawned'
            $launch = @(Get-StubLog $logPath | ForEach-Object { ($_ -split "`t")[0] + ':' + ($_ -split "`t")[1] })
            AssertEqual $launch[0] 'instance:quit' 'quit is still a process'; AssertEqual $launch[2] 'ready:Stub Inst' 'ready is still a process'
        }
    }
    AssertEqual (($results.http.results | ConvertTo-Json -Depth 6) -replace 'e2e-http', 'e2e-X') (($results.process.results | ConvertTo-Json -Depth 6) -replace 'e2e-process', 'e2e-X') 'result rows are identical'
    AssertEqual $results.http.ok $results.process.ok 'ok'
    AssertEqual $results.http.screenshots[0].path $results.process.screenshots[0].path 'screenshots'
}

Case 'shipped example alias-removal.spec.json plans cleanly under -WhatIf' {
    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
    $exampleSpec = Join-Path $repoRoot 'tools\mc-check\examples\alias-removal.spec.json'
    $exampleWork = Join-Path $testRoot 'alias-example-work'
    $r = Invoke-Runner @('-Spec', $exampleSpec, '-CmaRepo', $repoRoot, '-GameDir', $repoRoot, '-WorkDir', $exampleWork, '-WhatIf', '-Json') @{ EXAMPLE_MOD_JAR = '' }
    AssertEqual $r.Code 0 "alias-removal.spec.json -WhatIf failed (stderr: $($r.Err))"
    $plan = ConvertFrom-TestJson $r.Out
    Assert $plan.whatIf 'whatIf true'
    AssertEqual $plan.spec 'alias-removal' 'spec name'
    Assert ($plan.jar -match 'examplemod-neoforge\.jar$') "modJar expanded: $($plan.jar)"
    Assert ($plan.calls.Count -gt 5) "expected planned calls (got $($plan.calls.Count))"
}

Case 'http: unresponsive TCP socket honors caller timeout instead of hanging indefinitely' {
    $blackhole = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $blackhole.Start()
    $bhPort = $blackhole.LocalEndpoint.Port
    # Accept sockets into the backlog/list and intentionally never read or reply.
    $accepted = [System.Collections.Generic.List[System.Net.Sockets.TcpClient]]::new()
    try {
        Set-McTransport http @{ BaseUrl = "http://127.0.0.1:$bhPort"; TokenFile = $stubTokenFile }
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McCommandCall $httpCtx 'say hi' 3) -TimeoutSec 2
        $watch.Stop()
        Assert ($r.TimedOut -or $r.ExitCode -ne 0) "expected timeout or error exit, got ExitCode=$($r.ExitCode) TimedOut=$($r.TimedOut)"
        Assert ($r.TimedOut) "expected TimedOut=true on unresponsive socket, got ExitCode=$($r.ExitCode) Text=$($r.Text)"
        Assert ($watch.Elapsed.TotalSeconds -lt 6) "expected return in < 6s, took $([Math]::Round($watch.Elapsed.TotalSeconds, 2))s"
    } finally {
        foreach ($c in $accepted) { try { $c.Dispose() } catch { $null = $_ } }
        $blackhole.Stop()
        Set-McTransport process
    }
}

Case 'screen: ConvertTo-McScreenInfo handles Root closed "none", dual schema, and Test-McWidgetClickable guards disabled widgets' {
    $rootClosed = ConvertTo-McScreenInfo @{ screen = @{ className = 'none'; title = '' }; widgets = @() }
    AssertEqual $rootClosed.Open $false 'root closed Open'
    AssertEqual $rootClosed.Class '' 'root closed Class'
    AssertEqual $rootClosed.Title '' 'root closed Title'

    $explicitClosed = ConvertTo-McScreenInfo @{ open = $false; class = 'TitleScreen'; title = 'Main'; screen = @{ className = 'TitleScreen'; title = 'Main' } }
    AssertEqual $explicitClosed.Open $false 'explicit open=false wins'
    AssertEqual $explicitClosed.Class '' 'explicit closed Class'

    $rootOpen = ConvertTo-McScreenInfo @{ screen = @{ className = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu' }; widgets = @() }
    $edOpen = ConvertTo-McScreenInfo @{ open = $true; class = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu'; widgets = @() }
    $uniOpen = ConvertTo-McScreenInfo @{ open = $true; class = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu'; screen = @{ open = $true; className = 'net.minecraft.client.gui.screens.PauseScreen'; title = 'Game Menu' }; widgets = @() }
    foreach ($pair in @(@('rootOpen', $rootOpen), @('edOpen', $edOpen), @('uniOpen', $uniOpen))) {
        AssertEqual $pair[1].Open $true "$($pair[0]) Open"
        AssertEqual $pair[1].Class 'net.minecraft.client.gui.screens.PauseScreen' "$($pair[0]) Class"
        AssertEqual $pair[1].Title 'Game Menu' "$($pair[0]) Title"
    }

    AssertEqual (Test-McWidgetClickable @{ actionable = $true; active = $false; visible = $true }) $false 'disabled widget with actionable=true must NOT be clickable'
    AssertEqual (Test-McWidgetClickable @{ actionable = $true; active = $true; visible = $false }) $false 'hidden widget with actionable=true must NOT be clickable'
    AssertEqual (Test-McWidgetClickable @{ actionable = $true; active = $true; visible = $true }) $true 'active+visible+actionable widget is clickable'
    AssertEqual (Test-McWidgetClickable @{ actionable = $false; active = $true; visible = $true }) $false 'actionable=false stays non-clickable'
    AssertEqual (Test-McWidgetClickable @{ active = $true; visible = $true }) $true 'edition active+visible widget is clickable'
    AssertEqual (Test-McWidgetClickable @{ active = $false; visible = $true }) $false 'edition inactive widget is not clickable'
}

function New-FixTestRepo([string]$Name) {
    $fixRepo = Join-Path $testRoot $Name
    New-Item -ItemType Directory -Path (Join-Path $fixRepo 'scripts') -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $repo 'scripts/cma-fast-session.ps1') -Destination (Join-Path $fixRepo 'scripts/cma-fast-session.ps1')
    Copy-Item -LiteralPath (Join-Path $repo 'scripts/cma-native-plan.ps1') -Destination (Join-Path $fixRepo 'scripts/cma-native-plan.ps1')
    Write-Text (Join-Path $fixRepo 'scripts/cma-instance.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$Instance, [string]$TimeoutSec, [string]$Jar, [string]$Match)
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value "instance`t$Operation`t$Instance`t$Jar`t$Match" -Encoding utf8
    if ($Operation -eq 'quit') {
        $qCountFile = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'quit.count'
        $qn = if (Test-Path -LiteralPath $qCountFile) { [int](Get-Content -LiteralPath $qCountFile) } else { 0 }
        $qn++; Set-Content -LiteralPath $qCountFile -Value $qn
        if ($env:MCCHECK_STUB_PREQUIT_CRASH) {
            $dir = Join-Path $env:MCCHECK_STUB_GAMEDIR 'crash-reports'
            New-Item -ItemType Directory -Force -Path $dir | Out-Null
            $cp = Join-Path $dir 'crash-prequit.txt'
            if (-not (Test-Path -LiteralPath $cp)) { Set-Content -LiteralPath $cp -Value 'old session' }
        }
        if ($env:MCCHECK_STUB_POSTQUIT_CRASH -and $qn -ge 2) {
            $dir = Join-Path $env:MCCHECK_STUB_GAMEDIR 'crash-reports'
            New-Item -ItemType Directory -Force -Path $dir | Out-Null
            Set-Content -LiteralPath (Join-Path $dir 'crash-postquit.txt') -Value 'shutdown crash'
        }
        Write-Output '{"instance":"stub","exited":true}'; exit 0
    }
    if ($Operation -eq 'install-mod' -and $env:MCCHECK_STUB_ALREADY_INSTALLED) {
    Write-Output '{"ok":true,"instances":[{"ok":true,"alreadyInstalled":true,"backedUp":false,"replaced":[],"backup":""}]}'
    exit 0
}
Write-Output '{"ok":true}'
'@
    Write-Text (Join-Path $fixRepo 'scripts/cma-agent.ps1') @'
param([Parameter(Position = 0)][string]$Operation, [string]$InstanceName, [string]$Action, [string]$ArgumentsJson)
Add-Content -LiteralPath $env:MCCHECK_STUB_LOG -Value "agent`t$Action`t$ArgumentsJson" -Encoding utf8
$a = if ($ArgumentsJson) { $ArgumentsJson | ConvertFrom-Json } else { $null }
$status = 'SUCCEEDED'; $feedback = @('ok'); $data = @{ routing = 'local' }
if ($Action -eq 'command') {
    $c = [string]$a.command
    if ($c -eq 'trigger-crash') {
        $dir = Join-Path $env:MCCHECK_STUB_GAMEDIR 'crash-reports'
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        Set-Content -LiteralPath (Join-Path $dir 'crash-2026-test.txt') -Value 'boom'
        $status = 'FAILED'; $feedback = @('Server crashed')
    }
    elseif ($c -eq 'disconnect-error') {
        $status = 'FAILED'; $feedback = @('No client player is loaded')
    }
    elseif ($c -eq 'no-world-error') {
        $status = 'FAILED'; $feedback = @('No client world is loaded')
    }
    elseif ($c -match 'noop-fill') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Minecraft rejected the command: No blocks were filled') }
    elseif ($c -match 'noop-setblock') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Minecraft rejected the command: Could not set the block') }
    elseif ($c -match '^kill ') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Minecraft rejected the command: No entity was found') }
    elseif ($c -match '^summon ') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Minecraft rejected the command: No entity was found') }
    elseif ($c -match '^execute ') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Minecraft rejected the command: No entity was found') }
    elseif ($c -match 'noop-nothing') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Nothing changed. The specified properties already have these values') }
    elseif ($c -match '^difficulty ') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('The difficulty did not change') }
    elseif ($c -match '^effect clear') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Target has no effects to remove') }
    elseif ($c -match '^clear ') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('No items were found on player Dev') }
    elseif ($c -match '^gamemode ') { $status = 'FAILED'; $data.routing = 'no_feedback'; $feedback = @('Command produced no feedback within 4 ticks; pass allowUnverified for silent commands') }
    elseif ($c -match 'bad-syntax') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Unknown or incomplete command') }
    elseif ($c -match 'unloaded-pos') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('That position is not loaded') }
    elseif ($c -match 'outside-world') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Cannot place blocks outside of the world') }
    elseif ($c -match '^data get') { $status = 'FAILED'; $data.routing = 'rejected'; $feedback = @('Nothing changed') }
}
if ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_CLICK_QUIT) {
    $marker = Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'click-quit.clicked'
    if (-not (Test-Path -LiteralPath $marker)) {
        $data.open = $true; $data.class = 'net.minecraft.client.gui.screens.PauseScreen'; $data.title = 'Game Menu'
        $data.widgets = @(@{ text = 'Save and Quit to Title'; x = 100; y = 100; width = 120; height = 20; active = $true; visible = $true })
    } else {
        $data.open = $true; $data.class = 'net.minecraft.client.gui.screens.TitleScreen'; $data.title = 'Main Menu'; $data.widgets = @()
    }
}
elseif ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_CLICK_DONE) {
    $data.open = $true; $data.class = 'net.minecraft.client.gui.screens.PauseScreen'; $data.title = 'Game Menu'
    $data.widgets = @(@{ text = 'Done'; x = 100; y = 100; width = 80; height = 20; active = $true; visible = $true })
}
elseif ($Action -eq 'screen.inspect' -and $env:MCCHECK_STUB_MENU_FAIL_NO_PLAYER) {
    $status = 'FAILED'; $feedback = @('No client player is loaded')
}
elseif ($Action -eq 'screen.inspect') {
    $data.screen = @{ className = 'none'; title = '' }; $data.widgets = @()
}
if ($Action -eq 'ui.click' -and $env:MCCHECK_STUB_CLICK_QUIT) {
    Set-Content -LiteralPath (Join-Path (Split-Path -Parent $env:MCCHECK_STUB_LOG) 'click-quit.clicked') -Value $ArgumentsJson
}
$data.feedback = $feedback
[pscustomobject]@{ status = $status; message = ''; data = $data } | ConvertTo-Json -Depth 5
'@
    return $fixRepo
}

Case 'fail-fast: newly created crash report mid-spec aborts remaining steps immediately and still runs -QuitAfter' {
    $fixRepo = New-FixTestRepo 'ff-crash'
    $game = New-TestGame 'ff-crash'
    $work = Join-Path $testRoot 'ff-crash/work'
    $logPath = Join-Path $testRoot 'ff-crash/stub.log'
    $specPath = Join-Path $testRoot 'ff-crash/crash.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(
            @{ cmd = 'say step1' },
            @{ cmd = 'trigger-crash' },
            @{ cmd = 'say step3' },
            @{ cmd = 'say step4' },
            @{ cmd = 'say step5' },
            @{ cmd = 'say step6' },
            @{ cmd = 'say step7' },
            @{ cmd = 'say step8' },
            @{ cmd = 'say step9' },
            @{ cmd = 'say step10' }
        )
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 1 'exit code'
    $report = ConvertFrom-TestJson $r.Out
    AssertEqual $report.ok $false 'ok'
    AssertEqual $report.aborted $true 'aborted'
    AssertEqual $report.abortReason 'crash_report' 'abortReason'
    $fatal = @($report.results | Where-Object { $_.kind -eq 'fatal' -and $_.name -eq 'crash-report' })
    AssertEqual $fatal.Count 1 'fatal crash-report row'
    Assert ($fatal[0].detail -match 'crash-2026-test\.txt') "expected crash filename in detail: $($fatal[0].detail)"
    $lines = Get-StubLog $logPath
    AssertEqual (@($lines | Where-Object { $_ -match 'say step[3-9]|say step10' }).Count) 0 'steps 3-10 must never execute'
    AssertEqual (@($lines | Where-Object { $_ -like 'instance*quit*' }).Count) 2 'pre-quit and post-abort quit both ran'
}

Case 'fail-fast: pre-existing crash report in crash-reports baseline does NOT abort unrelated run' {
    $fixRepo = New-FixTestRepo 'ff-baseline'
    $game = New-TestGame 'ff-baseline'
    Write-Text (Join-Path $game 'crash-reports/crash-old.txt') 'old crash'
    $work = Join-Path $testRoot 'ff-baseline/work'
    $logPath = Join-Path $testRoot 'ff-baseline/stub.log'
    $specPath = Join-Path $testRoot 'ff-baseline/base.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(@{ cmd = 'say one' }, @{ cmd = 'say two' }, @{ cmd = 'say three' })
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    AssertEqual $report.ok $true 'ok'
    AssertEqual $report.aborted $false 'aborted'
    AssertEqual $report.abortReason '' 'abortReason'
    AssertEqual (@(Get-StubLog $logPath | Where-Object { $_ -match 'say (one|two|three)' }).Count) 3 'all steps ran'
}

Case 'fail-fast: mid-spec disconnect (No client player is loaded) aborts remaining batch chunks and remaining steps' {
    $discPort = (New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0))
    $discPort.Start(); $dp = $discPort.LocalEndpoint.Port; $discPort.Stop()
    $discState = [hashtable]::Synchronized(@{ Prefix = "http://127.0.0.1:$dp/"; Token = $stubToken; Ready = $false; Stop = $false; PlanPosts = 0; StepRanAfter = $false; Log = [System.Collections.ArrayList]::new() })
    $discServer = {
        param($State)
        $listener = [Net.HttpListener]::new(); $listener.Prefixes.Add($State.Prefix); $listener.Start(); $State.Ready = $true
        $plans = @{}; $reqs = @{}
        $send = {
            param($Ctx, [int]$Code, $Obj)
            $bytes = [Text.Encoding]::UTF8.GetBytes(($Obj | ConvertTo-Json -Depth 10 -Compress))
            $Ctx.Response.StatusCode = $Code; $Ctx.Response.ContentType = 'application/json'; $Ctx.Response.ContentLength64 = $bytes.Length
            $Ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length); $Ctx.Response.OutputStream.Close()
        }
        while (-not $State.Stop) {
            $t = $listener.GetContextAsync(); while (-not $t.Wait(100)) { if ($State.Stop) { break } }
            if ($State.Stop) { break }
            $ctx = $t.Result; $m = $ctx.Request.HttpMethod; $p = $ctx.Request.Url.AbsolutePath
            $b = if ($m -eq 'POST') { [IO.StreamReader]::new($ctx.Request.InputStream, [Text.Encoding]::UTF8).ReadToEnd() } else { '' }
            $State.Log.Add("$m $p") | Out-Null
            if ($m -eq 'GET' -and $p -eq '/v1/health') { & $send $ctx 200 @{ ok = $true }; continue }
            if ($m -eq 'GET' -and $p -eq '/v1/status') { & $send $ctx 200 @{ running = $true; armed = $true; maxEventWaitMillis = 1000 }; continue }
            if ($m -eq 'POST' -and $p -eq '/v1/plans') {
                $State.PlanPosts++
                $req = ConvertFrom-Json -InputObject $b -AsHashtable
                $plans[$req.planId] = @($req.plan.steps)
                & $send $ctx 202 @{ planId = $req.planId }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/plans/([0-9a-f-]{36})$') {
                & $send $ctx 200 @{ plan = @{ status = 'SUCCEEDED'; message = '' } }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/plans/([0-9a-f-]{36})/events$') {
                $steps = $plans[$Matches[1]]; $ev = @(); $seq = 0
                foreach ($s in $steps) {
                    $seq++
                    if ($seq -eq 2) { $ev += @{ sequence = $seq; type = 'step.failed'; data = @{ stepId = $s.id; reason = 'No client player is loaded' } } }
                    else { $ev += @{ sequence = $seq; type = 'step.succeeded'; data = @{ stepId = $s.id } } }
                }
                & $send $ctx 200 @{ events = $ev; latestSequence = $seq; truncated = $false }; continue
            }
            if ($m -eq 'POST' -and $p -eq '/v1/actions') {
                $req = ConvertFrom-Json -InputObject $b -AsHashtable
                if ($req.action -eq 'screen.inspect') {
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ open = $true; class = 'net.minecraft.client.gui.screens.TitleScreen'; title = 'Main Menu'; widgets = @() } }
                } else {
                    if ($req.action -eq 'command' -and $req.arguments.command -eq 'after-batch') { $State.StepRanAfter = $true }
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ routing = 'local'; feedback = @('ok') } }
                }
                $reqs[$req.requestId] = $res
                & $send $ctx 202 @{ requestId = $req.requestId }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/requests/([0-9a-f-]{36})$') {
                & $send $ctx 200 @{ result = $reqs[$Matches[1]] }; continue
            }
            & $send $ctx 404 @{ error = "no route $m $p" }
        }
        $listener.Stop()
    }
    $discPs = [powershell]::Create(); $null = $discPs.AddScript($discServer.ToString()).AddArgument($discState); $discH = $discPs.BeginInvoke()
    $dl = [DateTime]::UtcNow.AddSeconds(10); while (-not $discState.Ready -and [DateTime]::UtcNow -lt $dl) { Start-Sleep -Milliseconds 50 }
    Assert $discState.Ready 'disconnect stub listener failed to start'
    try {
        $fixRepo = New-FixTestRepo 'ff-disc'
        Write-Text (Join-Path $fixRepo 'scripts/cma-instance-bridge.ps1') @'
function Resolve-CmaInstanceBridge {
    param([string]$InstanceName, [string]$PrismRoot = '')
    [pscustomobject]@{ GameRoot = ''; TokenFile = $env:MCCHECK_STUB_TOKENFILE; BaseUrl = $env:MCCHECK_STUB_BASEURL }
}
'@
        $game = New-TestGame 'ff-disc'; $work = Join-Path $testRoot 'ff-disc/work'; $logPath = Join-Path $testRoot 'ff-disc/stub.log'
        $specPath = Join-Path $testRoot 'ff-disc/disc.spec.json'
        Write-Text $specPath (@{
            instance = 'Stub Inst'
            world = @{ name = 'Run World' }
            options = @{ settleMs = 0; chunk = 2 }
            steps = @(
                @{ cmd = 'say one' },
                @{ cmd = 'say two' },
                @{ cmd = 'say three' },
                @{ cmd = 'say four' },
                @{ action = @{ id = 'command'; args = @{ command = 'after-batch' }; name = 'should not run' } }
            )
            log = @{ failOnErrors = $false }
        } | ConvertTo-Json -Depth 6)
        $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'http') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_TOKENFILE = $stubTokenFile; MCCHECK_STUB_BASEURL = "http://127.0.0.1:$dp" }
        AssertEqual $r.Code 1 'exit code'
        $report = ConvertFrom-TestJson $r.Out
        AssertEqual $report.ok $false 'ok'
        AssertEqual $report.aborted $true 'aborted'
        AssertEqual $report.abortReason 'client_disconnected' 'abortReason'
        AssertEqual $discState.PlanPosts 1 'only chunk 1 posted'
        AssertEqual $discState.StepRanAfter $false 'step after disconnected batch must not run'
        $fatal = @($report.results | Where-Object { $_.kind -eq 'fatal' -and $_.name -eq 'client-disconnected' })
        AssertEqual $fatal.Count 1 'fatal client-disconnected row'
        Assert ($fatal[0].detail -match 'TitleScreen') "screen enriched in detail: $($fatal[0].detail)"
    } finally {
        $discState.Stop = $true; try { $null = $discPs.EndInvoke($discH) } catch { $null = $_ }; $discPs.Dispose()
    }
}

Case 'fail-fast: intentional client.disconnect followed by menu inspection and screen.enter_world does NOT trigger false disconnect abort' {
    $fixRepo = New-FixTestRepo 'ff-intentional'
    $game = New-TestGame 'ff-intentional'
    $work = Join-Path $testRoot 'ff-intentional/work'
    $logPath = Join-Path $testRoot 'ff-intentional/stub.log'
    $specPath = Join-Path $testRoot 'ff-intentional/intent.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(
            @{ action = @{ id = 'client.disconnect' } },
            @{ action = @{ id = 'screen.inspect' } },
            @{ action = @{ id = 'screen.enter_world'; args = @{ name = 'Run World' } } },
            @{ cmd = 'no-world-error' },
            @{ action = @{ id = 'wait.world'; args = @{ timeoutTicks = 40 } } },
            @{ cmd = 'say back' }
        )
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_MENU_FAIL_NO_PLAYER = '1' }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    AssertEqual $report.ok $true 'ok'
    AssertEqual $report.aborted $false 'aborted'
    AssertEqual (@(Get-StubLog $logPath | Where-Object { $_ -match 'say back' }).Count) 1 'step after re-entry ran'
}

Case 'fail-fast: log.failOnCrash=false warns without aborting, and pre-quit crash is excluded by refreshed baseline' {
    $fixRepo = New-FixTestRepo 'ff-failoncrash'
    $game = New-TestGame 'ff-failoncrash'
    $work = Join-Path $testRoot 'ff-failoncrash/work'
    $logPath = Join-Path $testRoot 'ff-failoncrash/stub.log'
    $specPath = Join-Path $testRoot 'ff-failoncrash/noabort.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(@{ cmd = 'trigger-crash' }, @{ cmd = 'say continued' })
        log = @{ mustMatch = @('__none__'); failOnErrors = $false; failOnCrash = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "failOnCrash=false should not fail (stderr: $($r.Err))"
    $rep = ConvertFrom-TestJson $r.Out
    AssertEqual $rep.aborted $false 'must not abort when failOnCrash=false'
    AssertEqual (@(Get-StubLog $logPath | Where-Object { $_ -match 'say continued' }).Count) 1 'continued after crash'
    AssertEqual (@($rep.results | Where-Object { $_.kind -eq 'crash' -and $_.status -eq 'WARN' }).Count) 1 'exactly 1 crash WARN row (not 2)'
    AssertEqual (@($rep.results | Where-Object { $_.kind -eq 'crash' -and $_.status -eq 'INFO' }).Count) 1 'exactly 1 end-of-run INFO crash summary row'

    # Post-quit crash when failOnCrash=false emits exactly 1 WARN row (and 0 INFO crash rows).
    $gamePq = New-TestGame 'ff-postquit-crash'
    $logPq = Join-Path $testRoot 'ff-postquit-crash/stub.log'
    $specPq = Join-Path $testRoot 'ff-postquit-crash/postquit.spec.json'
    Write-Text $specPq (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(@{ cmd = 'say ok' })
        log = @{ mustMatch = @('__none__'); failOnErrors = $false; failOnCrash = $false }
    } | ConvertTo-Json -Depth 6)
    $rPq = Invoke-Runner @('-Spec', $specPq, '-CmaRepo', $fixRepo, '-GameDir', $gamePq, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPq; MCCHECK_STUB_GAMEDIR = $gamePq; MCCHECK_STUB_POSTQUIT_CRASH = '1' }
    AssertEqual $rPq.Code 0 "post-quit crash with failOnCrash=false should not fail (stderr: $($rPq.Err))"
    $repPq = ConvertFrom-TestJson $rPq.Out
    AssertEqual $repPq.aborted $false 'post-quit crash must not abort when failOnCrash=false'
    AssertEqual (@($repPq.results | Where-Object { $_.kind -eq 'crash' -and $_.status -eq 'WARN' }).Count) 1 'post-quit crash emits exactly 1 WARN row'
    AssertEqual (@($repPq.results | Where-Object { $_.kind -eq 'crash' -and $_.status -eq 'INFO' }).Count) 0 'post-quit crash emits no already-warned INFO row'

    # Crash report written during pre-quit must be ignored after baseline refresh before ready.
    $game2 = New-TestGame 'ff-prequit-crash'
    $log2 = Join-Path $testRoot 'ff-prequit-crash/stub.log'
    $spec2 = Join-Path $testRoot 'ff-prequit-crash/prequit.spec.json'
    Write-Text $spec2 (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(@{ cmd = 'say ok' })
        log = @{ mustMatch = @('__none__'); failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r2 = Invoke-Runner @('-Spec', $spec2, '-CmaRepo', $fixRepo, '-GameDir', $game2, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $log2; MCCHECK_STUB_GAMEDIR = $game2; MCCHECK_STUB_PREQUIT_CRASH = '1' }
    AssertEqual $r2.Code 0 "pre-quit crash should be excluded by refreshed baseline (stderr: $($r2.Err))"
    $rep2 = ConvertFrom-TestJson $r2.Out
    AssertEqual $rep2.aborted $false 'not aborted'
    AssertEqual (@($rep2.crashes).Count) 0 'pre-quit crash excluded from crashes'
}

Case 'http: plan poll clamps waitMillis, cancels on timeout, and detects mid-response socket drop' {
    Use-StubHttp; $stub.PlanHang = $true; $script:McChunkTimeoutSeconds = 1
    try {
        $file = Join-Path $testRoot 'http/hang-clamp.txt'; Write-Text $file "say a`n"
        $r = Invoke-McTransportCall -Ctx $httpCtx -Call (Get-McBatchCall $httpCtx $file) -TimeoutSec 60
    } finally { $script:McChunkTimeoutSeconds = 600 }
    AssertEqual $r.ExitCode 1 'exit 1'
    AssertEqual $r.Json.chunks[0].status 'TIMED_OUT' 'chunk status TIMED_OUT (not REQUEST_FAILED)'
    AssertEqual (Get-StubRequests '/plans/.*/cancel').Count 1 'plan cancel POSTed on timeout'
    Assert ($r.Json.chunks[0].message -match 'chunk timeout') "binding timeout labeled: $($r.Json.chunks[0].message)"

    # Mid-response socket drop triggers bridge-lost check (confirmed dead on dead port; immune on live 200 stub).
    $dead = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0); $dead.Start(); $dp = $dead.LocalEndpoint.Port; $dead.Stop()
    Set-McTransport http @{ BaseUrl = "http://127.0.0.1:$dp"; TokenFile = $stubTokenFile }
    Assert (Test-McBridgeLostResult -Ctx $httpCtx -Result @{ ExitCode = 1; TimedOut = $false; Text = 'CMA bridge request failed: The response ended prematurely.' } -ProbeTimeoutSec 1) 'ended prematurely detected'
    Assert (Test-McBridgeLostResult -Ctx $httpCtx -Result @{ ExitCode = 1; TimedOut = $false; Text = 'CMA bridge request failed: An error occurred while sending the request.' } -ProbeTimeoutSec 1) 'sending the request detected'
    Use-StubHttp
    Assert (-not (Test-McBridgeLostResult -Ctx $httpCtx -Result @{ ExitCode = 1; TimedOut = $false; Text = 'CMA bridge request failed: The response ended prematurely.' } -ProbeTimeoutSec 1)) 'live bridge probe keeps transient error non-fatal'
    Assert (-not (Test-McBridgeLostResult -Ctx $httpCtx -Result @{ ExitCode = 1; TimedOut = $false; Text = 'CMA bridge request failed: HTTP 400 unknown argument' } -ProbeTimeoutSec 1)) 'HTTP 400 never triggers bridge-lost'
}

Case 'fail-fast: options.failFastOnDisconnect=false opts out of disconnect abort while still aborting on new crash reports' {
    $fixRepo = New-FixTestRepo 'ff-optout'
    $game = New-TestGame 'ff-optout'
    $work = Join-Path $testRoot 'ff-optout/work'
    $logPath = Join-Path $testRoot 'ff-optout/stub.log'
    $specPath = Join-Path $testRoot 'ff-optout/optout.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false; failFastOnDisconnect = $false }
        steps = @(
            @{ cmd = 'disconnect-error' },
            @{ cmd = 'say continued' }
        )
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 'opt-out run does not abort or fail on disconnect warning'
    $report = ConvertFrom-TestJson $r.Out
    AssertEqual $report.aborted $false 'aborted'
    AssertEqual (@(Get-StubLog $logPath | Where-Object { $_ -match 'say continued' }).Count) 1 'continued past disconnect error'

    # Still aborts on a new crash report even when failFastOnDisconnect=false.
    $specCrash = Join-Path $testRoot 'ff-optout/optout-crash.spec.json'
    Write-Text $specCrash (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false; failFastOnDisconnect = $false }
        steps = @(
            @{ cmd = 'trigger-crash' },
            @{ cmd = 'say after-crash' }
        )
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $logCrash = Join-Path $testRoot 'ff-optout/crash.log'
    $r2 = Invoke-Runner @('-Spec', $specCrash, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logCrash; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r2.Code 1 'crash report still aborts'
    $rep2 = ConvertFrom-TestJson $r2.Out
    AssertEqual $rep2.aborted $true 'aborted on crash'
    AssertEqual $rep2.abortReason 'crash_report' 'abortReason'
    AssertEqual (@(Get-StubLog $logCrash | Where-Object { $_ -match 'say after-crash' }).Count) 0 'did not run after crash'
}

Case 'warnings: benign vanilla setup/reset no-op rejections are counted in suppressedWarnings without inflating warn count' {
    Assert (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Minecraft rejected the command: No blocks were filled') 'fill no-op'
    Assert (Test-McBenignCommandNoOp 'setblock 0 0 0 stone' 'Minecraft rejected the command: Could not set the block') 'setblock no-op'
    Assert (Test-McBenignCommandNoOp 'kill @e[type=item]' 'Minecraft rejected the command: No entity was found') 'kill no-op'
    Assert (Test-McBenignCommandNoOp 'data merge entity @s {}' 'Nothing changed. The specified properties already have these values') 'nothing changed'
    Assert (Test-McBenignCommandNoOp 'difficulty peaceful' 'The difficulty did not change') 'difficulty no-op'
    Assert (Test-McBenignCommandNoOp 'effect clear @s' 'Target has no effects to remove') 'effect no-op'
    Assert (Test-McBenignCommandNoOp 'clear @s' 'No items were found on player Dev') 'clear no-op'
    Assert (Test-McBenignCommandNoOp 'gamemode creative' 'Command produced no feedback within 4 ticks; pass allowUnverified for silent commands') 'silent gamemode'
    Assert (Test-McBenignCommandNoOp 'difficulty peaceful' 'Command rejected: The difficulty did not change; it is already set to peaceful') 'Edition difficulty no-op'
    Assert (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Command rejected: No blocks were filled') 'Edition fill no-op'
    Assert (Test-McBenignCommandNoOp 'kill @e[type=item]' 'Command rejected: No entity was found') 'Edition kill no-op'
    Assert (Test-McBenignCommandNoOp 'effect clear @s' 'Command rejected: Target has no effects to remove') 'Edition effect clear no-op'
    Assert (Test-McBenignCommandNoOp 'effect clear @s' 'Command rejected: Unable to clear effects') 'Edition unable to clear effects no-op'
    Assert (Test-McBenignCommandNoOp 'clear @s' 'status=FAILED routing=rejected | Command rejected: No items were found on player Dev') 'Edition wrapped Command rejected no-op'
    Assert (Test-McBenignCommandNoOp 'tag @s remove foo' 'Command rejected: No entity was found') 'tag remove no-op'
    Assert (Test-McBenignCommandNoOp 'tag @e[type=item, tag=x] remove foo' 'No entity was found') 'tag remove with spaced selector'
    Assert (Test-McBenignCommandNoOp 'tag @e[type=item, tag=x] remove foo' 'Command rejected: No entity was found') 'Edition tag remove with spaced selector'

    $fixRepo = New-FixTestRepo 'warn-benign'
    $game = New-TestGame 'warn-benign'
    $work = Join-Path $testRoot 'warn-benign/work'
    $logPath = Join-Path $testRoot 'warn-benign/stub.log'
    $specPath = Join-Path $testRoot 'warn-benign/benign.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        setup = @(
            'noop-fill',
            'noop-setblock',
            'kill @e[type=item]',
            'noop-nothing',
            'difficulty peaceful',
            'effect clear @s',
            'clear @s',
            'gamemode creative'
        )
        steps = @(@{ cmd = 'say done' })
        log = @{ mustMatch = @('__none__'); failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $report = ConvertFrom-TestJson $r.Out
    AssertEqual $report.counts.warn 0 'warn count'
    AssertEqual $report.counts.fail 0 'fail count'
    AssertEqual $report.counts.suppressedWarnings 8 'suppressedWarnings count'
    AssertEqual @($report.suppressed).Count 8 'suppressed audit list recorded'
    $formatted = (Format-McReport $report) -join "`n"
    Assert ($formatted -match '8 suppressed') "footer shows suppressed count: $formatted"
}

Case 'warnings: real command errors, required commands, strictCommands, and check/checkData expectations are NEVER suppressed' {
    Assert (-not (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Unknown or incomplete command')) 'syntax error'
    Assert (-not (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Incorrect argument for command')) 'incorrect arg'
    Assert (-not (Test-McBenignCommandNoOp 'setblock 9999 64 9999 stone' 'That position is not loaded')) 'unloaded chunk'
    Assert (-not (Test-McBenignCommandNoOp 'setblock 0 500 0 stone' 'Cannot place blocks outside of the world')) 'outside world'
    Assert (-not (Test-McBenignCommandNoOp 'summon minecraft:pig' 'No entity was found')) 'summon verb rejected'
    Assert (-not (Test-McBenignCommandNoOp 'execute as @e[tag=x] run say hi' 'No entity was found')) 'execute verb rejected'
    Assert (-not (Test-McBenignCommandNoOp 'kill @e[type=item]' 'No client player is loaded')) 'disconnect never benign'
    Assert (-not (Test-McBenignCommandNoOp 'kill @e[type=item]' 'Player disconnected before paced command could be sent')) 'paced disconnect never benign'
    Assert (-not (Test-McBenignCommandNoOp 'tp @e[tag=foo] 0 64 0' 'No entity was found')) 'tp verb rejected'
    Assert (-not (Test-McBenignCommandNoOp 'data merge entity @e[tag=foo,limit=1] {}' 'No entity was found')) 'data merge verb rejected'
    Assert (-not (Test-McBenignCommandNoOp 'setblock 0 500 0 stone' 'Cannot place blocks out of this world')) 'out of this world never benign'
    Assert (-not (Test-McBenignCommandNoOp 'advancement grant @s only minecraft:story/root' 'Command produced no feedback within 4 ticks')) 'advancement not in silent allowlist'
    Assert (-not (Test-McBenignCommandNoOp 'recipe give @s *' 'Command produced no feedback within 4 ticks')) 'recipe not in silent allowlist'
    Assert (-not (Test-McBenignCommandNoOp 'function mypack:setup' 'Command produced no feedback within 4 ticks')) 'function not in silent allowlist'
    Assert (-not (Test-McBenignCommandNoOp 'unknowncmd' 'Command produced no feedback within 4 ticks')) 'unknown silent command never benign'
    Assert (-not (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Command rejected: Unknown or incomplete command')) 'Edition syntax error never benign'
    Assert (-not (Test-McBenignCommandNoOp 'tp @e[tag=foo] 0 64 0' 'Command rejected: No entity was found')) 'Edition tp verb rejected never benign'
    Assert (-not (Test-McBenignCommandNoOp 'tag @e[tag=remove_me] add x' 'No entity was found')) 'tag add with remove_me selector never benign'
    Assert (-not (Test-McBenignCommandNoOp 'tag @e[tag=remove_me] add x' 'Command rejected: No entity was found')) 'Edition tag add with remove_me selector never benign'
    Assert (-not (Test-McBenignCommandNoOp 'clear @s' 'Command rejected: bad | No entity was found.')) 'pipe without status= wrapper must not be split or suppressed'
    Assert (-not (Test-McBenignCommandNoOp 'fill 0 0 0 1 1 1 air' 'Command rejected: bad | No blocks were filled.')) 'pipe without status= wrapper (fill) must not be split or suppressed'

    $fixRepo = New-FixTestRepo 'warn-real'
    $game = New-TestGame 'warn-real'
    $work = Join-Path $testRoot 'warn-real/work'
    $logPath = Join-Path $testRoot 'warn-real/stub.log'

    $specWarn = Join-Path $testRoot 'warn-real/warn.spec.json'
    Write-Text $specWarn (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false; checkRetries = 0 }
        steps = @(
            @{ cmd = 'bad-syntax' },
            @{ cmd = 'unloaded-pos' },
            @{ cmd = 'outside-world' },
            @{ cmd = 'summon minecraft:pig' },
            @{ cmd = 'execute as @e[tag=missing] run say hi' },
            @{ cmd = 'noop-fill'; required = $true },
            @{ check = @{ name = 'chk'; execute = 'if block 0 0 0 stone' } },
            @{ checkData = @{ name = 'chkData'; command = 'data get entity @s Pos'; expectContains = '0' } }
        )
        log = @{ mustMatch = @('__none__'); failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specWarn, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r.Code 1 'exit code'
    $rep = ConvertFrom-TestJson $r.Out
    AssertEqual $rep.counts.warn 5 '5 real warnings unsuppressed'
    AssertEqual $rep.counts.fail 3 'required noop-fill + check + checkData all FAIL'
    AssertEqual $rep.counts.suppressedWarnings 0 'nothing suppressed'

    $specStrict = Join-Path $testRoot 'warn-real/strict.spec.json'
    Write-Text $specStrict (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false; strictCommands = $true }
        steps = @(@{ cmd = 'noop-fill' })
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r2 = Invoke-Runner @('-Spec', $specStrict, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game }
    AssertEqual $r2.Code 1 'strictCommands fails on noop-fill'
    $rep2 = ConvertFrom-TestJson $r2.Out
    AssertEqual $rep2.counts.fail 1 'strictCommands fail count'
    AssertEqual $rep2.counts.suppressedWarnings 0 'strictCommands suppresses nothing'
}

Case 'install-mod: alreadyInstalled reports already installed (sha256 match)' {
    $fixRepo = New-FixTestRepo 'inst-already'
    $game = New-TestGame 'inst-already'
    $work = Join-Path $testRoot 'inst-already/work'
    $logPath = Join-Path $testRoot 'inst-already/stub.log'
    $jar = Join-Path $testRoot 'inst-already/mymod-1.0.jar'; Write-Text $jar 'jar'
    $specPath = Join-Path $testRoot 'inst-already/inst.spec.json'
    Write-Text $specPath (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0 }
        steps = @(@{ cmd = 'say hi' })
        log = @{ failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Jar', $jar, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_ALREADY_INSTALLED = '1' }
    AssertEqual $r.Code 0 "exit code (stderr: $($r.Err))"
    $rep = ConvertFrom-TestJson $r.Out
    $inst = @($rep.results | Where-Object { $_.kind -eq 'install' })
    AssertEqual $inst.Count 1 'install row'
    AssertEqual $inst[0].status 'INFO' 'install status'
    AssertEqual $inst[0].detail 'already installed (sha256 match)' 'install detail'
}

Case 'click-to-title: Fabric obfuscated class_442 clears ExpectInWorld via /v1/status lifecyclePhase' {
    $tPort = (New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0))
    $tPort.Start(); $tp = $tPort.LocalEndpoint.Port; $tPort.Stop()
    $tState = [hashtable]::Synchronized(@{ Prefix = "http://127.0.0.1:$tp/"; Token = $stubToken; Ready = $false; Stop = $false; Phase = 'in_game'; StatusCallsAfterClick = 0; Clicked = $false })
    $tServer = {
        param($State)
        $listener = [Net.HttpListener]::new(); $listener.Prefixes.Add($State.Prefix); $listener.Start(); $State.Ready = $true
        $reqs = @{}
        $send = {
            param($Ctx, [int]$Code, $Obj)
            $bytes = [Text.Encoding]::UTF8.GetBytes(($Obj | ConvertTo-Json -Depth 10 -Compress))
            $Ctx.Response.StatusCode = $Code; $Ctx.Response.ContentType = 'application/json'; $Ctx.Response.ContentLength64 = $bytes.Length
            $Ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length); $Ctx.Response.OutputStream.Close()
        }
        while (-not $State.Stop) {
            $t = $listener.GetContextAsync(); while (-not $t.Wait(100)) { if ($State.Stop) { break } }
            if ($State.Stop) { break }
            $ctx = $t.Result; $m = $ctx.Request.HttpMethod; $p = $ctx.Request.Url.AbsolutePath
            $b = if ($m -eq 'POST') { [IO.StreamReader]::new($ctx.Request.InputStream, [Text.Encoding]::UTF8).ReadToEnd() } else { '' }
            if ($m -eq 'GET' -and $p -eq '/v1/health') { & $send $ctx 200 @{ ok = $true }; continue }
            if ($m -eq 'GET' -and $p -eq '/v1/status') {
                if ($State.Clicked) { $State.StatusCallsAfterClick++ }
                & $send $ctx 200 @{ running = $true; armed = $true; maxEventWaitMillis = 1000; lifecyclePhase = $State.Phase }; continue
            }
            if ($m -eq 'POST' -and $p -eq '/v1/actions') {
                $req = ConvertFrom-Json -InputObject $b -AsHashtable
                if ($req.action -eq 'screen.inspect') {
                    if (-not $State.Clicked) {
                        $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ open = $true; class = 'net.minecraft.class_433'; title = 'Game Menu'; widgets = @(@{ text = 'Save and Quit to Title'; x = 100; y = 100; width = 120; height = 20; active = $true; visible = $true }) } }
                    } else {
                        $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ open = $true; class = 'net.minecraft.class_442'; title = 'Title Screen'; widgets = @() } }
                    }
                } elseif ($req.action -eq 'ui.click') {
                    $State.Clicked = $true
                    $State.Phase = 'title_screen'
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ clicked = $true } }
                } elseif ($req.action -eq 'command') {
                    $res = @{ status = 'FAILED'; message = 'No client player is loaded'; data = @{ routing = 'rejected'; feedback = @('No client player is loaded') } }
                } else {
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{} }
                }
                $reqs[$req.requestId] = $res
                & $send $ctx 202 @{ requestId = $req.requestId }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/requests/([0-9a-f-]{36})$') {
                & $send $ctx 200 @{ result = $reqs[$Matches[1]] }; continue
            }
            & $send $ctx 404 @{ error = "no route $m $p" }
        }
        $listener.Stop()
    }
    $tPs = [powershell]::Create(); $null = $tPs.AddScript($tServer.ToString()).AddArgument($tState); $tH = $tPs.BeginInvoke()
    $tl = [DateTime]::UtcNow.AddSeconds(10); while (-not $tState.Ready -and [DateTime]::UtcNow -lt $tl) { Start-Sleep -Milliseconds 50 }
    Assert $tState.Ready 'click-to-title stub listener failed to start'
    try {
        $fixRepo = New-FixTestRepo 'click-title-442'
        Write-Text (Join-Path $fixRepo 'scripts/cma-instance-bridge.ps1') @'
function Resolve-CmaInstanceBridge {
    param([string]$InstanceName, [string]$PrismRoot = '')
    [pscustomobject]@{ GameRoot = ''; TokenFile = $env:MCCHECK_STUB_TOKENFILE; BaseUrl = $env:MCCHECK_STUB_BASEURL }
}
'@
        $game = New-TestGame 'click-title-442'; $work = Join-Path $testRoot 'click-title-442/work'; $logPath = Join-Path $testRoot 'click-title-442/stub.log'
        $specPath = Join-Path $testRoot 'click-title-442/quit.spec.json'
        Write-Text $specPath (@{
            instance = 'Stub Inst'
            world = @{ name = 'Run World' }
            options = @{ settleMs = 0; batchCommands = $false }
            steps = @(
                @{ clickWidget = @{ text = 'Save and Quit to Title'; name = 'click_quit'; retries = 0; settleMs = 0 } },
                @{ cmd = 'say after-quit' }
            )
            log = @{ mustMatch = @('__none__'); failOnErrors = $false }
        } | ConvertTo-Json -Depth 6)
        $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'http') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_TOKENFILE = $stubTokenFile; MCCHECK_STUB_BASEURL = "http://127.0.0.1:$tp" }
        AssertEqual $r.Code 0 "expected exit 0 after click-to-title on class_442 (stderr: $($r.Err))"
        $report = ConvertFrom-TestJson $r.Out
        AssertEqual $report.aborted $false 'must not falsely abort as client_disconnected after class_442 title screen'
        AssertEqual $report.abortReason '' 'abortReason'
        Assert ($tState.StatusCallsAfterClick -ge 1) 'expected /v1/status probe after clickWidget'
    } finally {
        $tState.Stop = $true; try { $null = $tPs.EndInvoke($tH) } catch { $null = $_ }; $tPs.Dispose()
    }
}

Case 'click-to-title: Fabric Intermediary screen:class_419, /v1/status fallback, and playable skip-inspect' {
    $tPort = (New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0))
    $tPort.Start(); $tp = $tPort.LocalEndpoint.Port; $tPort.Stop()
    $tState = [hashtable]::Synchronized(@{
        Prefix = "http://127.0.0.1:$tp/"; Token = $stubToken; Ready = $false; Stop = $false
        StatusMode = 'phase'; Phase = 'playable'; PostPhase = 'screen:class_419'; PostClass = 'net.minecraft.client.gui.screens.DisconnectedScreen'
        Clicked = $false; InspectAfterClick = 0; StatusAfterClick = 0; ButtonText = 'Save and Quit to Title'; CommandFailsNoPlayer = $true
    })
    $tServer = {
        param($State)
        $listener = [Net.HttpListener]::new(); $listener.Prefixes.Add($State.Prefix); $listener.Start(); $State.Ready = $true
        $reqs = @{}
        $send = {
            param($Ctx, [int]$Code, $Obj)
            $bytes = [Text.Encoding]::UTF8.GetBytes(($Obj | ConvertTo-Json -Depth 10 -Compress))
            $Ctx.Response.StatusCode = $Code; $Ctx.Response.ContentType = 'application/json'; $Ctx.Response.ContentLength64 = $bytes.Length
            $Ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length); $Ctx.Response.OutputStream.Close()
        }
        while (-not $State.Stop) {
            $t = $listener.GetContextAsync(); while (-not $t.Wait(100)) { if ($State.Stop) { break } }
            if ($State.Stop) { break }
            $ctx = $t.Result; $m = $ctx.Request.HttpMethod; $p = $ctx.Request.Url.AbsolutePath
            $b = if ($m -eq 'POST') { [IO.StreamReader]::new($ctx.Request.InputStream, [Text.Encoding]::UTF8).ReadToEnd() } else { '' }
            if ($m -eq 'GET' -and $p -eq '/v1/health') { & $send $ctx 200 @{ ok = $true }; continue }
            if ($m -eq 'GET' -and $p -eq '/v1/status') {
                if ($State.Clicked) { $State.StatusAfterClick++ }
                if ($State.StatusMode -eq 'fail') { & $send $ctx 500 @{ error = 'status unavailable' }; continue }
                if ($State.StatusMode -eq 'blank') { & $send $ctx 200 @{ running = $true; armed = $true; maxEventWaitMillis = 1000 }; continue }
                & $send $ctx 200 @{ running = $true; armed = $true; maxEventWaitMillis = 1000; lifecyclePhase = $State.Phase }; continue
            }
            if ($m -eq 'POST' -and $p -eq '/v1/actions') {
                $req = ConvertFrom-Json -InputObject $b -AsHashtable
                if ($req.action -eq 'screen.inspect') {
                    if (-not $State.Clicked) {
                        $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ open = $true; class = 'net.minecraft.class_433'; title = 'Game Menu'; widgets = @(@{ text = $State.ButtonText; x = 100; y = 100; width = 120; height = 20; active = $true; visible = $true }) } }
                    } else {
                        $State.InspectAfterClick++
                        $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ open = $true; class = $State.PostClass; title = 'Post'; widgets = @() } }
                    }
                } elseif ($req.action -eq 'ui.click') {
                    $State.Clicked = $true
                    $State.Phase = $State.PostPhase
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ clicked = $true } }
                } elseif ($req.action -eq 'command' -and $State.CommandFailsNoPlayer) {
                    $res = @{ status = 'FAILED'; message = 'No client player is loaded'; data = @{ routing = 'rejected'; feedback = @('No client player is loaded') } }
                } else {
                    $res = @{ status = 'SUCCEEDED'; message = ''; data = @{ routing = 'local'; feedback = @('ok') } }
                }
                $reqs[$req.requestId] = $res
                & $send $ctx 202 @{ requestId = $req.requestId }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/requests/([0-9a-f-]{36})$') {
                & $send $ctx 200 @{ result = $reqs[$Matches[1]] }; continue
            }
            & $send $ctx 404 @{ error = "no route $m $p" }
        }
        $listener.Stop()
    }
    $tPs = [powershell]::Create(); $null = $tPs.AddScript($tServer.ToString()).AddArgument($tState); $tH = $tPs.BeginInvoke()
    $tl = [DateTime]::UtcNow.AddSeconds(10); while (-not $tState.Ready -and [DateTime]::UtcNow -lt $tl) { Start-Sleep -Milliseconds 50 }
    Assert $tState.Ready 'fabric phase/fallback stub listener failed to start'
    try {
        $fixRepo = New-FixTestRepo 'click-http-cases'
        Write-Text (Join-Path $fixRepo 'scripts/cma-instance-bridge.ps1') @'
function Resolve-CmaInstanceBridge {
    param([string]$InstanceName, [string]$PrismRoot = '')
    [pscustomobject]@{ GameRoot = ''; TokenFile = $env:MCCHECK_STUB_TOKENFILE; BaseUrl = $env:MCCHECK_STUB_BASEURL }
}
'@
        $scenarios = @(
            @{ Name = 'screen-class-419'; Mode = 'phase'; PostPhase = 'screen:class_419'; Button = 'Save and Quit to Title'; CmdFails = $true; ExpectInspect = 0; ExpectAbort = $false }
            @{ Name = 'status-fail-fallback'; Mode = 'fail'; PostPhase = 'playable'; Button = 'Save and Quit to Title'; CmdFails = $true; ExpectInspect = 1; ExpectAbort = $false }
            @{ Name = 'status-blank-fallback'; Mode = 'blank'; PostPhase = 'playable'; Button = 'Save and Quit to Title'; CmdFails = $true; ExpectInspect = 1; ExpectAbort = $false }
            @{ Name = 'playable-skip-inspect'; Mode = 'phase'; PostPhase = 'playable'; Button = 'Done'; CmdFails = $false; ExpectInspect = 0; ExpectAbort = $false }
        )
        foreach ($sc in $scenarios) {
            $tState.StatusMode = $sc.Mode; $tState.Phase = 'playable'; $tState.PostPhase = $sc.PostPhase
            $tState.Clicked = $false; $tState.InspectAfterClick = 0; $tState.StatusAfterClick = 0
            $tState.ButtonText = $sc.Button; $tState.CommandFailsNoPlayer = $sc.CmdFails
            $game = New-TestGame "click-$($sc.Name)"; $work = Join-Path $testRoot "click-$($sc.Name)/work"; $logPath = Join-Path $testRoot "click-$($sc.Name)/stub.log"
            $specPath = Join-Path $testRoot "click-$($sc.Name)/s.spec.json"
            Write-Text $specPath (@{
                instance = 'Stub Inst'
                world = @{ name = 'Run World' }
                options = @{ settleMs = 0; batchCommands = $false }
                steps = @(
                    @{ clickWidget = @{ text = $sc.Button; name = 'click_btn'; retries = 0; settleMs = 0 } },
                    @{ cmd = 'say after-click' }
                )
                log = @{ mustMatch = @('__none__'); failOnErrors = $false }
            } | ConvertTo-Json -Depth 6)
            $r = Invoke-Runner @('-Spec', $specPath, '-CmaRepo', $fixRepo, '-GameDir', $game, '-WorkDir', $work, '-Json', '-Transport', 'http') @{ MCCHECK_STUB_LOG = $logPath; MCCHECK_STUB_GAMEDIR = $game; MCCHECK_STUB_TOKENFILE = $stubTokenFile; MCCHECK_STUB_BASEURL = "http://127.0.0.1:$tp" }
            AssertEqual $r.Code 0 "$($sc.Name): exit code (stderr: $($r.Err))"
            $rep = ConvertFrom-TestJson $r.Out
            AssertEqual $rep.aborted $sc.ExpectAbort "$($sc.Name): aborted"
            Assert ($tState.StatusAfterClick -ge 1) "$($sc.Name): expected /v1/status call after click"
            AssertEqual $tState.InspectAfterClick $sc.ExpectInspect "$($sc.Name): post-click screen.inspect count"
        }
    } finally {
        $tState.Stop = $true; try { $null = $tPs.EndInvoke($tH) } catch { $null = $_ }; $tPs.Dispose()
    }
}

Case 'click-to-title: -Transport process clears ExpectInWorld on quit click and skips probe on Done click' {
    $fixRepo = New-FixTestRepo 'click-process-cases'
    $gameQuit = New-TestGame 'click-proc-quit'; $workQuit = Join-Path $testRoot 'click-proc-quit/work'; $logQuit = Join-Path $testRoot 'click-proc-quit/stub.log'
    $specQuit = Join-Path $testRoot 'click-proc-quit/q.spec.json'
    Write-Text $specQuit (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(
            @{ clickWidget = @{ text = 'Save and Quit to Title'; name = 'click_quit'; retries = 0; settleMs = 0 } },
            @{ cmd = 'disconnect-error' }
        )
        log = @{ mustMatch = @('__none__'); failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $rQuit = Invoke-Runner @('-Spec', $specQuit, '-CmaRepo', $fixRepo, '-GameDir', $gameQuit, '-WorkDir', $workQuit, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logQuit; MCCHECK_STUB_GAMEDIR = $gameQuit; MCCHECK_STUB_CLICK_QUIT = '1' }
    AssertEqual $rQuit.Code 0 "process click-quit exit code (stderr: $($rQuit.Err))"
    $repQuit = ConvertFrom-TestJson $rQuit.Out
    AssertEqual $repQuit.aborted $false 'process click-quit must not falsely abort'
    AssertEqual (@(Get-StubLog $logQuit | Where-Object { $_ -like "agent`tscreen.inspect*" }).Count) 2 'quit click runs exactly 1 pre-click + 1 post-click screen.inspect'

    $gameDone = New-TestGame 'click-proc-done'; $workDone = Join-Path $testRoot 'click-proc-done/work'; $logDone = Join-Path $testRoot 'click-proc-done/stub.log'
    $specDone = Join-Path $testRoot 'click-proc-done/d.spec.json'
    Write-Text $specDone (@{
        instance = 'Stub Inst'
        world = @{ name = 'Run World' }
        options = @{ settleMs = 0; batchCommands = $false }
        steps = @(
            @{ clickWidget = @{ text = 'Done'; name = 'click_done'; retries = 0; settleMs = 0 } }
        )
        log = @{ mustMatch = @('__none__'); failOnErrors = $false }
    } | ConvertTo-Json -Depth 6)
    $rDone = Invoke-Runner @('-Spec', $specDone, '-CmaRepo', $fixRepo, '-GameDir', $gameDone, '-WorkDir', $workDone, '-Json', '-Transport', 'process') @{ MCCHECK_STUB_LOG = $logDone; MCCHECK_STUB_GAMEDIR = $gameDone; MCCHECK_STUB_CLICK_DONE = '1' }
    AssertEqual $rDone.Code 0 "process click-done exit code (stderr: $($rDone.Err))"
    AssertEqual (@(Get-StubLog $logDone | Where-Object { $_ -like "agent`tscreen.inspect*" }).Count) 1 'Done click skips post-click screen.inspect'
}

Case 'http: Invoke-McPlanChunk real HTTP request timeout shortens waitMillis, cancels plan, and returns TIMED_OUT' {
    $pPort = (New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0))
    $pPort.Start(); $pp = $pPort.LocalEndpoint.Port; $pPort.Stop()
    $pState = [hashtable]::Synchronized(@{
        Prefix = "http://127.0.0.1:$pp/"; Token = $stubToken; Ready = $false; Stop = $false
        PollUrls = [System.Collections.ArrayList]::new(); CancelPaths = [System.Collections.ArrayList]::new()
    })
    $pServer = {
        param($State)
        $listener = [Net.HttpListener]::new(); $listener.Prefixes.Add($State.Prefix); $listener.Start(); $State.Ready = $true
        $send = {
            param($Ctx, [int]$Code, $Obj)
            $bytes = [Text.Encoding]::UTF8.GetBytes(($Obj | ConvertTo-Json -Depth 10 -Compress))
            $Ctx.Response.StatusCode = $Code; $Ctx.Response.ContentType = 'application/json'; $Ctx.Response.ContentLength64 = $bytes.Length
            $Ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length); $Ctx.Response.OutputStream.Close()
        }
        while (-not $State.Stop) {
            $t = $listener.GetContextAsync(); while (-not $t.Wait(100)) { if ($State.Stop) { break } }
            if ($State.Stop) { break }
            $ctx = $t.Result; $m = $ctx.Request.HttpMethod; $p = $ctx.Request.Url.AbsolutePath; $pq = $ctx.Request.Url.PathAndQuery
            $b = if ($m -eq 'POST') { [IO.StreamReader]::new($ctx.Request.InputStream, [Text.Encoding]::UTF8).ReadToEnd() } else { '' }
            if ($m -eq 'POST' -and $p -eq '/v1/plans') {
                $req = ConvertFrom-Json -InputObject $b -AsHashtable
                & $send $ctx 202 @{ planId = $req.planId }; continue
            }
            if ($m -eq 'GET' -and $p -match '^/v1/plans/([0-9a-f-]{36})$') {
                $State.PollUrls.Add($pq) | Out-Null
                $sw = [Diagnostics.Stopwatch]::StartNew()
                while ($sw.ElapsedMilliseconds -lt 2600 -and -not $State.Stop) { Start-Sleep -Milliseconds 100 }
                try { & $send $ctx 200 @{ plan = @{ status = 'RUNNING'; message = '' } } } catch { $null = $_ }
                continue
            }
            if ($m -eq 'POST' -and $p -match '^/v1/plans/([0-9a-f-]{36})/cancel$') {
                $State.CancelPaths.Add($p) | Out-Null
                & $send $ctx 200 @{ cancelled = $true }; continue
            }
            & $send $ctx 404 @{ error = "no route $m $p" }
        }
        $listener.Stop()
    }
    $pPs = [powershell]::Create(); $null = $pPs.AddScript($pServer.ToString()).AddArgument($pState); $pH = $pPs.BeginInvoke()
    $pl = [DateTime]::UtcNow.AddSeconds(10); while (-not $pState.Ready -and [DateTime]::UtcNow -lt $pl) { Start-Sleep -Milliseconds 50 }
    Assert $pState.Ready 'plan-timeout stub listener failed to start'
    try {
        Set-McTransport http @{ BaseUrl = "http://127.0.0.1:$pp"; TokenFile = $stubTokenFile }
        $batch = [pscustomobject]@{
            steps = @([ordered]@{ id = 'L1'; action = 'command'; arguments = [ordered]@{ command = 'say slow'; feedbackTicks = 4 }; onFailure = 'continue' })
            entries = @([pscustomobject]@{ line = 1; command = 'say slow' })
        }
        $res = Invoke-McPlanChunk -Ctx $httpCtx -Batch $batch -Index 1 -Total 1 -Name 'timeout-test' -WaitMillis 25000 -OverallDeadline ([DateTimeOffset]::UtcNow.AddMilliseconds(1500))
        AssertEqual $res.status 'TIMED_OUT' 'chunk status'
        AssertEqual $res.failed 1 'failed count'
        AssertEqual $res.ok 0 'ok count'
        Assert ($pState.PollUrls.Count -ge 1) 'expected poll GET request'
        Assert ($pState.PollUrls[0] -match '\?waitMillis=(\d+)') "expected ?waitMillis= in URL: $($pState.PollUrls[0])"
        $sentWait = [int]$Matches[1]
        Assert ($sentWait -ge 250 -and $sentWait -lt 25000) "expected shortened waitMillis in [250, 24999], got $sentWait"
        AssertEqual $pState.CancelPaths.Count 1 'expected exactly 1 cancel POST'
        AssertEqual $pState.CancelPaths[0] "/v1/plans/$($res.planId)/cancel" 'cancel path matches planId'
    } finally {
        $pState.Stop = $true; try { $null = $pPs.EndInvoke($pH) } catch { $null = $_ }; $pPs.Dispose()
        Set-McTransport process
    }
}

$stub.Stop = $true
try { $null = $stubShell.EndInvoke($stubHandle) } catch { $null = $_ }
$stubShell.Dispose()
Set-McTransport process

Remove-Item -LiteralPath $testRoot -Recurse -Force -ErrorAction SilentlyContinue
if ($failures -gt 0) { Write-Output "$failures test(s) failed"; exit 1 }
Write-Output 'All mc-check tests passed'
