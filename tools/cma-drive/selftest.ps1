# Offline self-test for CmaDrive.psm1 (no Pester, no game, no network): the HTTP layer is replaced by a mock.
# Run: pwsh -NoProfile -File tools/cma-drive/selftest.ps1   (exit 0 = all passed)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Import-Module (Join-Path $here 'CmaDrive.psm1') -Force

$script:pass = 0; $script:fail = 0
function Check([string]$name, [bool]$ok, [string]$detail = '') {
    if ($ok) { $script:pass++; Write-Output "PASS $name" } else { $script:fail++; Write-Output "FAIL $name $detail" }
}

$work = Join-Path ([IO.Path]::GetTempPath()) ('cmadrive-test-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force $work | Out-Null
# A fake token (43 url-safe characters); the test proves it never shows up in any output.
$token = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopq'
$tokenFile = Join-Path $work 'bridge-token.txt'
[IO.File]::WriteAllText($tokenFile, $token)

# ---- mock bridge ----
$script:results = @{}      # action -> scriptblock(args) returning result {status,message,data}
$script:pending = @{}      # requestId -> result
$script:calls = New-Object System.Collections.ArrayList
$script:screenPolls = 0
Set-CmaTransport {
    param($Method, $Path, $Body, $OutFile)
    [void]$script:calls.Add("$Method $Path")
    if ($Path -eq '/v1/status') { return [pscustomobject]@{ running = $true; armed = $true } }
    if ($Path -eq '/v1/actions' -and $Method -eq 'POST') {
        $req = $Body | ConvertFrom-Json
        $handler = $script:results[$req.action]
        $res = if ($handler) { & $handler $req.arguments } else { [pscustomobject]@{ status = 'FAILED'; message = "no mock for $($req.action)"; data = $null } }
        $script:pending[$req.requestId] = $res
        return [pscustomobject]@{ accepted = $true }
    }
    if ($Path -match '^/v1/requests/([0-9a-f-]{36})\?') { return [pscustomobject]@{ result = $script:pending[$Matches[1]] } }
    if ($Path -match '/cancel$') { return [pscustomobject]@{} }
    throw "unmocked $Method $Path"
}
function Ok($data = $null, $msg = '') { [pscustomobject]@{ status = 'SUCCEEDED'; message = $msg; data = $data } }

# ---- Connect ----
$c = Connect-Cma -BaseUrl 'http://mock:1' -TokenFile $tokenFile -GameRoot $work -Evidence (Join-Path $work 'ev')
Check 'connect returns connection' ($c.BaseUrl -eq 'http://mock:1')
Check 'connection has no token property' (-not ($c.PSObject.Properties.Name -contains 'Token'))
Check 'connection json has no token' (($c | ConvertTo-Json -Depth 4) -notmatch [regex]::Escape($token))

# ---- Invoke-CmaAction ----
$script:results['screen.inspect'] = { param($a)
    $script:screenPolls++
    if ($a.PSObject.Properties['actionableOnly']) {
        return Ok ([pscustomobject]@{ screen = [pscustomobject]@{ className = $(if ($script:screenPolls -ge 3) { 'none' } else { 'TitleScreen' }) }; widgets = @([pscustomobject]@{ text = 'Singleplayer'; x = 10; y = 20; width = 100; height = 20 }) })
    }
    if ($script:screenPolls -lt 3) { return Ok ([pscustomobject]@{ text = @() ; screenEpoch = 4 }) }
    Ok ([pscustomobject]@{ screenEpoch = 5; text = @([pscustomobject]@{ source = 'font'; text = 'Done'; x = 100; y = 50; width = 40 }, [pscustomobject]@{ source = 'tooltip'; text = 'Done'; x = 0; y = 0 }) })
}
$r = Invoke-CmaAction 'screen.inspect' @{ includeText = $true }
Check 'action ok' ($r.status -eq 'SUCCEEDED')
$r = Invoke-CmaAction 'no.such' @{}
Check 'unknown action reports status' ($r.status -eq 'FAILED')
$threw = $false; try { Invoke-CmaAction 'no.such' @{} -Throw | Out-Null } catch { $threw = $true }
Check '-Throw raises' $threw

# ---- command feedback ----
$script:results['command'] = { param($a) Ok ([pscustomobject]@{ feedback = @([pscustomobject]@{ text = "echo: $($a.command)" }, [pscustomobject]@{ text = 'second' }) }) }
Check 'command feedback joined' ((Invoke-CmaCommand 'say hi') -eq 'echo: say hi | second')
$script:results['command'] = { param($a)
    if ($a.command -like 'data get entity*') { return Ok ([pscustomobject]@{ feedback = @([pscustomobject]@{ text = 'Player1 has the following entity data: {Health: 20.0f}' }) }) }
    Ok ([pscustomobject]@{ feedback = @() }) }
Check 'player nbt parsed' ((Get-CmaPlayerNbt) -eq '{Health: 20.0f}')

# ---- screens and click polling (screen is empty for the first polls) ----
$script:screenPolls = 0
$clicked = $null
$script:results['ui.click'] = { param($a) $script:clickArgs = $a; Ok }
$sw = [Diagnostics.Stopwatch]::StartNew()
$clicked = Invoke-CmaClickText 'Done' -TimeoutSeconds 5
Check 'click-text polls then clicks' ($clicked -eq $true -and $script:clickArgs.x -eq 120 -and $script:clickArgs.screenEpoch -eq 5) "x=$($script:clickArgs.x)"
Check 'click-text under 3 s' ($sw.Elapsed.TotalSeconds -lt 3)
Check 'click-text alias' ((Get-Alias Click-CmaText).ResolvedCommand.Name -eq 'Invoke-CmaClickText')
$script:screenPolls = 0
Check 'click-text times out false' ((Invoke-CmaClickText 'NoSuchText' -TimeoutSeconds 1) -eq $false)
$script:screenPolls = 0
Check 'screen class' ((Get-CmaScreenClass) -eq 'TitleScreen')
$script:screenPolls = 0
Check 'wait-world reaches none' ((Wait-CmaWorld -TimeoutSeconds 10) -eq $true)
$script:screenPolls = 5
Check 'text joined font only' ((Get-CmaScreenText -Joined) -eq 'Done')
$script:screenPolls = 0
Check 'wait-screen class' ((Wait-CmaScreen -Class 'none' -TimeoutSeconds 10) -eq 'none')
$script:results['screen.inspect'] = { param($a) Ok ([pscustomobject]@{ screen = [pscustomobject]@{ className = 'DisconnectedScreen' } }) }
Check 'wait-world fails fast on Disconnected' ((Wait-CmaWorld -TimeoutSeconds 5) -eq $false)

# ---- block state ----
$script:results['world.inspect.block'] = { param($a) Ok ([pscustomobject]@{ id = 'minecraft:oak_stairs'; properties = [pscustomobject]@{ facing = 'north'; half = 'top' } }) }
Check 'block state' ((Get-CmaBlockState 1 2 3) -eq 'minecraft:oak_stairs facing=north,half=top')

# ---- chat ----
$script:results['state.full'] = { param($a) Ok ([pscustomobject]@{ chat = [pscustomobject]@{ messages = @([pscustomobject]@{ text = 'a' }, [pscustomobject]@{ text = 'b' }); nextSequence = 7 } }) }
$chat = Get-CmaChat
Check 'chat lines' (($chat.Lines -join ',') -eq 'a,b' -and $chat.NextSequence -eq 7)

# ---- screenshot ----
$png = Join-Path $work 'src.png'; [IO.File]::WriteAllBytes($png, [byte[]](1, 2, 3))
$script:results['observe.capture'] = { param($a) Ok ([pscustomobject]@{ latestImagePath = $png }) }
$saved = Save-CmaScreenshot 'shot1'
Check 'screenshot copied to evidence' ($saved -and (Split-Path -Leaf $saved) -eq 'shot1.png' -and (Test-Path $saved))

# ---- log offsets ----
$log = Join-Path $work 'latest.log'
[IO.File]::WriteAllText($log, "line1`nline2`n")
$off = Get-CmaLogOffset -Path $log
Check 'log offset is byte length' ($off -eq 12)
[IO.File]::AppendAllText($log, "ERROR boom`nWARN soft`npartial")
$l = Read-CmaLog -Since $off -Path $log
Check 'log since offset, partial line held back' (($l.Lines -join '|') -eq 'ERROR boom|WARN soft' -and $l.Offset -eq ($off + 21)) ($l.Lines -join '|')
Check 'log pattern filter' ((Read-CmaLog -Since $off -Path $log -Pattern '^ERROR').Lines.Count -eq 1)
Check 'rotated log read from start' ((Read-CmaLog -Since 99999 -Path $log).From -eq 0)
$conn2 = $c
Check 'log path from GameRoot' ((Get-CmaLogPath) -eq (Join-Path $work 'logs/latest.log'))

# ---- Send-CmaCommands with a fake plan script ----
$fakePlan = Join-Path $work 'fake-plan.ps1'
Set-Content -LiteralPath $fakePlan -Value @'
param([string]$Operation, [string]$BaseUrl, [string]$TokenFile, [string]$File, [int]$Chunk, [int]$FeedbackTicks, [string]$OnFailure, [switch]$Json)
$n = @(Get-Content -LiteralPath $File).Count
'noise before json'
[ordered]@{ ok = $true; commands = $n; okSteps = $n; failedSteps = 0; baseUrl = $BaseUrl } | ConvertTo-Json
'@
$s = Send-CmaCommands -Commands @('say a', 'say b', 'say c') -PlanScript $fakePlan
Check 'send-commands batch summary' ($s.ok -eq $true -and $s.commands -eq 3 -and $s.baseUrl -eq 'http://mock:1')
Check 'send-commands temp file removed' (@(Get-ChildItem (Join-Path $work 'ev') -Filter 'cmds-*.txt').Count -eq 0)

# ---- Stop-CmaClient with a fake quit script ----
$fakeQuit = Join-Path $work 'fake-quit.ps1'
Set-Content -LiteralPath $fakeQuit -Value @'
param([string]$Operation, [string]$Instance, [int]$TimeoutSec)
[ordered]@{ instance = $Instance; pid = 1234; exited = ($Instance -ne 'STUCK'); reason = $(if ($Instance -ne 'STUCK') { 'exited' } else { 'still_running_after_retry' }) } | ConvertTo-Json
'@
$q = Stop-CmaClient -Instance 'CMA Test' -QuitScript $fakeQuit
Check 'stop-client verdict exited' ($q.exited -eq $true -and $q.instance -eq 'CMA Test')
$q = Stop-CmaClient -Instance 'STUCK' -QuitScript $fakeQuit -WarningAction SilentlyContinue
Check 'stop-client reports a stuck client' ($q.exited -eq $false)

# ---- Connect via a fake CMA repo (instance resolution path) ----
Disconnect-Cma
$fakeRepo = Join-Path $work 'cma'
New-Item -ItemType Directory -Force (Join-Path $fakeRepo 'scripts') | Out-Null
Set-Content -LiteralPath (Join-Path $fakeRepo 'scripts/cma-instance-bridge.ps1') -Value @"
function Resolve-CmaInstanceBridge { param([string]`$InstanceName, [string]`$PrismRoot = '')
    [pscustomobject]@{ GameRoot = '$($work -replace "'", "''")'; TokenFile = '$($tokenFile -replace "'", "''")'; BaseUrl = "http://mock:2" } }
"@
$c2 = Connect-Cma -Instance 'CMA Fake' -CmaRepo $fakeRepo
Check 'connect by instance via repo resolver' ($c2.BaseUrl -eq 'http://mock:2' -and $c2.GameRoot -eq $work)
Check 'resolver functions did not leak' ($null -eq (Get-Command Resolve-CmaInstanceBridge -ErrorAction SilentlyContinue))

# ---- no token anywhere in what the calls returned or logged ----
$leak = ($script:calls -join "`n") -match [regex]::Escape($token)
Check 'token not in call log' (-not $leak)
$errText = ''
Set-CmaTransport { param($Method, $Path, $Body, $OutFile) throw "boom with $token" }
try { Invoke-CmaAction 'x' -Throw | Out-Null } catch { $errText = $_.Exception.Message }
Check 'token scrubbed from errors' ($errText -notmatch [regex]::Escape($token))

Remove-Item -Recurse -Force $work
Write-Output "passed=$script:pass failed=$script:fail"
if ($script:fail -gt 0) { exit 1 }
