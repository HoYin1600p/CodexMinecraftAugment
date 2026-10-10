[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$diagnosticsScript = Join-Path $repository 'scripts/cma-startup-diagnostics.ps1'
# Fixtures live only in the external shadow workspace; there is deliberately no system-temp fallback.
. (Join-Path $repository 'scripts/cma-shadow-paths.ps1')
try {
    $tempRoot = Get-CmaOperationalDirectory -Name 'test-temp'
} catch {
    throw "Shadow workspace unavailable for startup-diagnostics fixtures: $($_.Exception.Message)"
}
$fixtureId = 'cma-startup-diag-' + [Guid]::NewGuid().ToString('N')
$workspace = Join-Path $tempRoot $fixtureId
$instances = Join-Path $workspace 'instances'
$attempt = [DateTimeOffset]::UtcNow.AddMinutes(-5)
$t0 = $attempt.UtcDateTime.AddMinutes(-10)
$fakeToken = 'QkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJ'
$script:checks = 0

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "FAILED: $Message" }
    $script:checks++
}

function New-Instance {
    param([string]$Name)
    $path = Join-Path $instances $Name
    $game = Join-Path $path '.minecraft'
    New-Item -ItemType Directory -Path $game -Force | Out-Null
    return [pscustomobject]@{ path = $path; game = $game; slash = $path.Replace('\', '/') }
}

function New-Proc {
    param([int]$Id, [int]$Parent, [string]$Name, [string]$CommandLine, [DateTime]$Created)
    return [pscustomobject]@{
        ProcessId = $Id; ParentProcessId = $Parent; Name = $Name; CommandLine = $CommandLine; CreationDate = $Created
    }
}

function Invoke-Diagnostics {
    param($Instance, [object[]]$Processes = @(), [hashtable]$Titles = @{}, [int]$Depth = 4, $Baseline = $null, [switch]$NoAttempt,
        [int]$ObservedPid = 0, [hashtable]$WindowContent = @{})
    $arguments = @{
        GameRoot = $Instance.game; InstancePath = $Instance.path; Format = 'Object'
        ProcessSnapshot = $Processes; WindowTitles = $Titles; ParentChainDepth = $Depth
        UpdaterWindowContent = $WindowContent
    }
    if (-not $NoAttempt) { $arguments.AttemptStartedUtc = $attempt.ToString('o') }
    if ($ObservedPid -gt 0) { $arguments.ObservedGameProcessId = $ObservedPid }
    if ($null -ne $Baseline) { $arguments.LogBaseline = $Baseline }
    return & $diagnosticsScript @arguments
}

function Get-ForgeStamp {
    param([DateTime]$Utc)
    return '[' + $Utc.ToLocalTime().ToString('ddMMMyyyy HH:mm:ss.fff', [System.Globalization.CultureInfo]::InvariantCulture) + ']'
}

function Add-Fixture {
    param([string]$Path, [string]$Text, [DateTime]$LastWriteUtc)
    [System.IO.File]::AppendAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
    [System.IO.File]::SetLastWriteTimeUtc($Path, $LastWriteUtc)
}

function Write-Fixture {
    param([string]$Path, [string]$Text, [DateTime]$LastWriteUtc)
    New-Item -ItemType Directory -Path (Split-Path -Parent $Path) -Force | Out-Null
    [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
    [System.IO.File]::SetLastWriteTimeUtc($Path, $LastWriteUtc)
}

function Get-Sha256 {
    param([string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
}

try {
    $pack = New-Instance 'Pack'
    $packSpace = New-Instance 'Pack 2'
    $packPrefix = New-Instance 'Pack2'
    $prism = New-Proc 10 1 'prismlauncher.exe' '"C:\Prism\prismlauncher.exe"' $t0
    $puppetLine = 'C:\Java\bin\javaw.exe -cp C:\Temp\unsup-1.1.jar com.unascribed.sup.puppet.Puppet'
    function New-GameJvm {
        param([int]$Id, $Instance, [DateTime]$Created)
        return New-Proc $Id 10 'javaw.exe' ("`"C:\Java\bin\javaw.exe`" -Djava.library.path=$($Instance.slash)/natives " +
            "-javaagent:$($Instance.slash)/.minecraft/unsup.jar -cp C:/Prism/libraries org.prismlauncher.EntryPoint") $Created
    }
    $game = New-GameJvm 20 $pack $t0.AddMinutes(1)
    $puppet = New-Proc 30 20 'javaw.exe' $puppetLine $t0.AddMinutes(2)
    $siblingSpace = New-GameJvm 40 $packSpace $t0.AddMinutes(1)
    $siblingSpacePuppet = New-Proc 50 40 'javaw.exe' $puppetLine $t0.AddMinutes(2)
    $siblingPrefix = New-GameJvm 60 $packPrefix $t0.AddMinutes(1)
    $siblingPrefixPuppet = New-Proc 70 60 'javaw.exe' $puppetLine $t0.AddMinutes(2)
    $siblings = @($prism, $siblingSpace, $siblingSpacePuppet, $siblingPrefix, $siblingPrefixPuppet)
    $titles = @{ 20 = 'Minecraft* 1.18.2'; 30 = 'unsup'; 50 = 'unsup'; 70 = 'unsup' }

    # Parent-chain ownership from the exact instance; prefix siblings are never attributed.
    $result = Invoke-Diagnostics $pack (@($game, $puppet) + $siblings) $titles
    $json = $result | ConvertTo-Json -Depth 20
    $ownedIds = @($result.updater.ownedProcesses | ForEach-Object { $_.processId })
    Assert-True ($result.state -eq 'prelaunch_updater_active') "owned unsup window yields prelaunch_updater_active (got $($result.state))"
    Assert-True ($result.stopWaiting -and $result.needsUserAttention) 'owned unsup window stops waiting and needs the user'
    Assert-True (-not $result.updater.updatePromptConfirmed) 'a bare unsup title does not confirm an update prompt'
    Assert-True ($result.reason -match 'not confirmed') 'reason states the prompt is not confirmed'
    Assert-True ((@($ownedIds) -join ',') -eq '20,30') "only this instance's processes are owned (got $($ownedIds -join ','))"
    $puppetEntry = @($result.updater.ownedProcesses | Where-Object { $_.processId -eq 30 })[0]
    Assert-True ($puppetEntry.ownership -eq 'parent_chain' -and $puppetEntry.parentDepth -eq 1) 'puppet ownership comes from the verified parent'
    $gameEntry = @($result.updater.ownedProcesses | Where-Object { $_.processId -eq 20 })[0]
    Assert-True ($gameEntry.ownership -eq 'command_line_path' -and -not $gameEntry.blocksBridge) 'game JVM with Minecraft window does not block'
    Assert-True ($result.updater.unattributedUnsupProcessCount -eq 4) 'sibling instances stay unattributed'
    Assert-True ($result.updater.gameProcess.processId -eq 20) 'game process is identified by exact path'
    Assert-True ($result.updater.automaticActionTaken -eq 'none' -and @($result.mutationsPerformed).Count -eq 0 -and $result.readOnly) 'no automatic updater action or mutation'
    Assert-True ($result.nextStep -match 'must not accept') 'next step forbids accepting the update'
    foreach ($leak in @('javaagent', 'com.unascribed', 'EntryPoint', 'library.path', $fixtureId)) {
        Assert-True (-not $json.Contains($leak)) "diagnostics omit command-line content '$leak'"
    }
    Assert-True ($null -ne $result.prelaunchUpdater -and -not $result.prelaunchUpdater.readable -and $result.prelaunchUpdater.classification -eq 'unknown' -and
        $result.prelaunchUpdater.processId -eq 30) 'an updater window that cannot be read is reported as unknown for the blocking process'

    # Read-only view of the updater window: classified, truncated, redacted, and returned in the report.
    $prompt = @{ 30 = @{
        title = 'unsup v1.2.4'
        texts = @('A new version of the pack is available.', "Install it to C:\Users\Bob\AppData\Roaming\PrismLauncher? Id abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ")
        buttons = @(@{ name = 'Update'; enabled = $true }, @{ name = 'Skip'; enabled = $true }, @{ name = 'Close'; enabled = $true })
        hasProgressBar = $false } }
    $result = Invoke-Diagnostics $pack (@($game, $puppet) + $siblings) $titles -WindowContent $prompt
    $view = $result.prelaunchUpdater
    Assert-True ($view.readable -and $view.classification -eq 'update_prompt' -and $view.readOnly -and $view.processId -eq 30) 'a prompt with Update/Skip buttons is classified update_prompt'
    Assert-True ($view.text -match 'new version' -and $view.text -match 'Users.<user>' -and $view.text -notmatch 'Bob' -and $view.text -notmatch 'abcdefghijklmnop') 'updater text is returned and redacted'
    Assert-True (@($view.buttons).Count -eq 3 -and $view.buttons[0].name -eq 'Update' -and $view.buttons[0].enabled -and -not $view.hasProgressBar) 'buttons are listed with their enabled state'
    Assert-True ($result.reason -match 'update_prompt' -and $result.reason -notmatch 'not confirmed' -and $result.state -eq 'prelaunch_updater_active') 'the reason carries the classification'
    Assert-True ($result.nextStep -match 'must not accept') 'a readable prompt still leaves the decision to the user'
    $long = @{ 30 = @{ title = 'unsup'; texts = @(('word ' * 800)); buttons = @(); hasProgressBar = $true } }
    $result = Invoke-Diagnostics $pack (@($game, $puppet) + $siblings) $titles -WindowContent $long
    Assert-True ($result.prelaunchUpdater.text.Length -le 1003 -and $result.prelaunchUpdater.classification -eq 'progress' -and $result.prelaunchUpdater.hasProgressBar) 'long updater text is truncated and a progress bar classifies as progress'
    $result = Invoke-Diagnostics $pack (@($game, $puppet) + $siblings) $titles -WindowContent @{ 30 = @{ title = 'unsup'; texts = @(); buttons = @(); hasProgressBar = $false } }
    Assert-True ($result.prelaunchUpdater.readable -and $result.prelaunchUpdater.classification -eq 'unknown' -and $result.reason -match 'not confirmed') 'an empty window stays unknown'
    $result = Invoke-Diagnostics $pack @($prism) $titles
    Assert-True ($null -eq $result.prelaunchUpdater) 'no updater, no updater window view'

    # Only prefix/space siblings present: unknown, never attributed, keep waiting.
    $result = Invoke-Diagnostics $pack $siblings $titles
    Assert-True ($result.updater.state -eq 'unknown' -and @($result.updater.ownedProcesses).Count -eq 0) 'siblings alone leave ownership unknown'
    Assert-True (-not $result.stopWaiting -and $result.state -ne 'prelaunch_updater_active') 'siblings alone do not stop waiting'

    # A parent id reused by a newer process cannot attach an older unsup process.
    $reusedParent = New-GameJvm 20 $pack $t0.AddMinutes(5)
    $result = Invoke-Diagnostics $pack @($prism, $reusedParent, $puppet) $titles
    Assert-True (@($result.updater.ownedProcesses | Where-Object { $_.processId -eq 30 }).Count -eq 0) 'reused parent id is rejected'
    Assert-True ($result.updater.state -eq 'unsup_agent_loaded' -and -not $result.stopWaiting) 'agent-only JVM with Minecraft window keeps waiting'

    # A game JVM with the agent blocks only on an explicit unsup title; Forge early-loading and branded titles do not.
    foreach ($ordinaryTitle in @('Loading Minecraft 1.18.2 - Forge', 'Early Loading Window', 'All the Mods 7')) {
        $result = Invoke-Diagnostics $pack @($prism, $game) @{ 20 = $ordinaryTitle }
        Assert-True (-not $result.stopWaiting -and $result.updater.state -eq 'unsup_agent_loaded') "game title '$ordinaryTitle' does not stop waiting"
        Assert-True ($result.updater.ownedProcesses[0].windowEvidence -eq 'game_window_title_uncertain') "game title '$ordinaryTitle' is labelled uncertain"
    }
    $result = Invoke-Diagnostics $pack @($prism, $game) @{ 20 = 'unsup' }
    Assert-True ($result.state -eq 'prelaunch_updater_active' -and $result.updater.ownedProcesses[0].windowEvidence -eq 'unsup_title') 'game JVM showing an unsup title needs the user'

    # Parent chains are bounded.
    $chain = @($prism, $game)
    $parentId = 20
    for ($index = 1; $index -le 4; $index++) {
        $chain += New-Proc (20 + $index * 100) $parentId 'cmd.exe' 'cmd.exe /c run' $t0.AddMinutes(1 + $index * 0.1)
        $parentId = 20 + $index * 100
    }
    $chain += New-Proc 999 $parentId 'javaw.exe' $puppetLine $t0.AddMinutes(3)
    $result = Invoke-Diagnostics $pack $chain @{ 999 = 'unsup' }
    Assert-True (@($result.updater.ownedProcesses | Where-Object { $_.processId -eq 999 }).Count -eq 0) 'chain deeper than the bound is not attributed'
    $result = Invoke-Diagnostics $pack $chain @{ 999 = 'unsup' } 8
    Assert-True (@($result.updater.ownedProcesses | Where-Object { $_.processId -eq 999 }).Count -eq 1) 'chain within a larger bound is attributed'

    # A relative prelaunch command under Prism cannot be proved to belong to this instance.
    $relative = New-Proc 80 10 'java.exe' 'java -jar unsup.jar' $t0.AddMinutes(1)
    $result = Invoke-Diagnostics $pack @($prism, $relative) @{ 80 = 'unsup' }
    Assert-True ($result.updater.state -eq 'unknown' -and -not $result.stopWaiting) 'relative unsup under Prism stays unknown'

    # Exact command-line path ownership.
    $exact = New-Proc 90 10 'javaw.exe' "javaw -jar `"$($pack.game)\unsup.jar`"" $t0.AddMinutes(1)
    $result = Invoke-Diagnostics $pack @($prism, $exact) @{ 90 = 'Pack updater' }
    Assert-True ($result.state -eq 'prelaunch_updater_active' -and $result.updater.ownedProcesses[0].ownership -eq 'command_line_path') 'exact command-line path is owned'
    $result = Invoke-Diagnostics $pack @($prism, $exact) @{}
    Assert-True ($result.updater.state -eq 'prelaunch_updater_running' -and -not $result.stopWaiting) 'windowless owned unsup does not stop waiting'

    # Crash reports: stale reports are never attributed; fresh ones are bounded and redacted.
    $crashRoot = New-Instance 'Crash'
    $crashDir = Join-Path $crashRoot.game 'crash-reports'
    Write-Fixture (Join-Path $crashDir 'crash-2026-01-01_00.00.00-client.txt') "Description: Old stale cause`n`njava.lang.IllegalStateException: old" $attempt.UtcDateTime.AddHours(-1)
    $result = Invoke-Diagnostics $crashRoot
    Assert-True ($result.crash.state -eq 'none_for_attempt' -and $result.state -ne 'crashed') 'stale crash report is not this attempt'
    Assert-True ($result.crash.latestPriorReport.attribution -eq 'prior_attempt_not_this_attempt') 'stale crash is labelled prior attempt'
    $freshText = "---- Minecraft Crash Report ----`nTime: now`nDescription: Initializing game for fixtureuser@example.com`n`n" +
        "java.lang.RuntimeException: failed in C:\Users\fixtureuser\mods token=SECRETVALUE123 $fakeToken --accessToken abc.def`n`tat a.B.c(B.java:1)`n" +
        ('x' * 40000)
    Write-Fixture (Join-Path $crashDir 'crash-2026-09-27_00.00.00-client.txt') $freshText $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $crashRoot
    $json = $result | ConvertTo-Json -Depth 20
    Assert-True ($result.state -eq 'crashed' -and $result.stopWaiting) 'fresh crash report stops waiting'
    Assert-True (@($result.crash.freshReports).Count -eq 1) 'only the fresh report is summarised'
    Assert-True ($result.reason -match 'java\.lang\.RuntimeException') 'crash reason names the exception'
    Assert-True ($result.crash.freshReports[0].bytesRead -le 16384 -and $result.crash.freshReports[0].truncated) 'crash read is bounded'
    foreach ($leak in @('fixtureuser', 'example.com', 'SECRETVALUE123', $fakeToken, 'abc.def', 'Old stale cause')) {
        Assert-True (-not $json.Contains($leak)) "crash diagnostics redact '$leak'"
    }
    # Without a launch attempt (reused instance) crash and log evidence is not assessed; updater checks still run.
    $result = Invoke-Diagnostics $crashRoot @($prism, $exact) @{ 90 = 'Pack updater' } -NoAttempt
    Assert-True ($result.crash.state -eq 'not_assessed_no_launch_attempt' -and $result.log.state -eq 'not_assessed_no_launch_attempt') 'no attempt: crash/log not assessed'
    $result = Invoke-Diagnostics $pack @($prism, $exact) @{ 90 = 'Pack updater' } -NoAttempt
    Assert-True ($result.state -eq 'prelaunch_updater_active' -and $result.attemptStartedUtc -eq '') 'no attempt: owned updater still detected'

    # An unreadable fresh report is reported honestly without an invented cause.
    $lockedRoot = New-Instance 'Locked'
    $lockedPath = Join-Path $lockedRoot.game 'crash-reports/crash-2026-09-27_00.00.01-client.txt'
    Write-Fixture $lockedPath 'Description: hidden' $attempt.UtcDateTime.AddMinutes(1)
    $lock = [System.IO.File]::Open($lockedPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::None)
    try {
        $result = Invoke-Diagnostics $lockedRoot
    } finally {
        $lock.Dispose()
    }
    Assert-True ($result.crash.freshReports[0].state -eq 'unreadable' -and $result.reason -match 'unknown') 'unreadable crash keeps the cause unknown'

    # latest.log: stale logs are not read; fresh tails are bounded and redacted.
    $logRoot = New-Instance 'Logs'
    $logPath = Join-Path $logRoot.game 'logs/latest.log'
    Write-Fixture $logPath '[main/FATAL] stale failure' $attempt.UtcDateTime.AddMinutes(-2)
    $result = Invoke-Diagnostics $logRoot
    Assert-True ($result.log.state -eq 'stale_prior_attempt' -and @($result.log.matches).Count -eq 0) 'stale latest.log is not attributed'
    $freshStamp = Get-ForgeStamp $attempt.UtcDateTime.AddSeconds(30)
    $oldStamp = Get-ForgeStamp $attempt.UtcDateTime.AddHours(-1)
    $logText = ("$freshStamp [main/INFO] [x/]: filler line`n" * 3000) +
        "$freshStamp [main/INFO] [x/]: Setting user: FixturePlayer`n" +
        "$freshStamp [main/FATAL] [x/]: Bridge failed --accessToken tokvalue123 Bearer bearervalue at C:\Users\fixtureuser\x`n"
    Write-Fixture $logPath $logText $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot
    $json = $result | ConvertTo-Json -Depth 20
    Assert-True ($result.log.state -eq 'fatal_evidence' -and $result.state -eq 'fatal_log_evidence') 'fresh dated FATAL line is reported'
    Assert-True (-not $result.stopWaiting) 'FATAL without crash marker does not stop waiting'
    Assert-True ($result.updater.observedGameProcess.state -eq 'not_requested') 'observed process is not assessed without a PID'
    Assert-True ($result.log.bytesRead -le 65536 -and $result.log.truncated) 'log read is bounded to the tail'
    foreach ($leak in @('tokvalue123', 'bearervalue', 'fixtureuser', 'FixturePlayer')) {
        Assert-True (-not $json.Contains($leak)) "log diagnostics redact '$leak'"
    }

    # Regression (Mixin apply failure, no crash report): the JVM seen earlier in this attempt has exited.
    $logGame = New-GameJvm 80 $logRoot $t0.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot @($prism, $logGame) @{ 80 = 'Minecraft* 1.18.2' } -ObservedPid 80
    Assert-True ($result.updater.observedGameProcess.state -eq 'running' -and -not $result.stopWaiting) 'running observed game JVM keeps waiting'
    $result = Invoke-Diagnostics $logRoot @($prism) -ObservedPid 80
    $json = $result | ConvertTo-Json -Depth 20
    Assert-True ($result.updater.observedGameProcess.state -eq 'exited') 'vanished observed game JVM is reported as exited'
    Assert-True ($result.state -eq 'exited_during_startup' -and $result.stopWaiting) "exited game JVM stops waiting (got $($result.state))"
    Assert-True ($result.reason.Contains('Bridge failed') -and $result.source -eq 'logs/latest.log') 'exit reason carries the last fatal line'
    Assert-True (-not $json.Contains('tokvalue123')) 'exit reason stays redacted'
    $replacement = New-GameJvm 81 $logRoot $t0.AddMinutes(3)
    $result = Invoke-Diagnostics $logRoot @($prism, $replacement) @{ 81 = 'Minecraft* 1.18.2' } -ObservedPid 80
    Assert-True ($result.updater.observedGameProcess.state -eq 'replaced' -and -not $result.stopWaiting) 'restarted game JVM is replaced, not exited'

    # Regression: an old dated crash marker plus a fresh benign append is not a crash of this attempt.
    Write-Fixture $logPath "$oldStamp [main/FATAL] [x/]: boom`n#@!@# Game crashed! Crash report saved to: .\crash-reports\x.txt`n" $attempt.UtcDateTime.AddHours(-1)
    Add-Fixture $logPath "$freshStamp [main/INFO] [x/]: benign append`n" $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot
    Assert-True ($result.state -ne 'crashed' -and -not $result.stopWaiting) 'old dated marker with fresh append is not a current crash'
    Assert-True ($result.log.priorMatchCount -eq 2 -and @($result.log.matches).Count -eq 0) 'old dated marker is counted as prior'

    # Undated (vanilla-format) old marker plus fresh append stays uncertain and does not stop waiting.
    Write-Fixture $logPath "[12:00:00] [main/FATAL]: boom`n#@!@# Game crashed!`n" $attempt.UtcDateTime.AddHours(-1)
    Add-Fixture $logPath "[12:00:05] [main/INFO]: benign append`n" $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot
    Assert-True ($result.log.state -eq 'uncertain_attribution' -and $result.state -ne 'crashed' -and -not $result.stopWaiting) 'undated old marker stays uncertain'

    # With a launch baseline, only content written after it counts; a replaced file is wholly current.
    Write-Fixture $logPath "[12:00:00] [main/FATAL]: boom`n#@!@# Game crashed!`n" $attempt.UtcDateTime.AddHours(-1)
    $baseline = & $diagnosticsScript -GameRoot $logRoot.game -CaptureLogBaseline -Format Object
    Assert-True ($baseline.exists -and $baseline.length -gt 0 -and $baseline.headSha256.Length -eq 64) 'log baseline is captured'
    Add-Fixture $logPath "[12:00:05] [main/INFO]: benign append`n" $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot -Baseline $baseline
    Assert-True ($result.log.attribution -eq 'launch_baseline' -and $result.log.state -eq 'no_fatal_evidence_for_attempt' -and -not $result.stopWaiting) 'baseline excludes the old marker'
    Add-Fixture $logPath "[12:00:06] [main/INFO]: #@!@# Game crashed!`n" $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot -Baseline $baseline
    Assert-True ($result.state -eq 'crashed' -and $result.source -eq 'logs/latest.log' -and $result.stopWaiting) 'crash marker after the baseline stops waiting'
    Add-Fixture $logPath ("[12:00:07] [main/FATAL]: later fatal line`n" * 6) $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot -Baseline $baseline
    Assert-True ($result.state -eq 'crashed' -and $result.stopWaiting -and $result.reason.Contains('Game crashed!')) 'terminal summary survives more than five later matches'
    Assert-True (@($result.log.matches).Count -le 5 -and $result.log.lastCurrentTerminalLine.Contains('Game crashed!')) 'bounded match list retains a separate terminal summary'
    Write-Fixture $logPath "[12:30:00] [main/INFO]: new launch started`n#@!@# Game crashed!`n" $attempt.UtcDateTime.AddMinutes(1)
    $result = Invoke-Diagnostics $logRoot -Baseline $baseline
    Assert-True ($result.state -eq 'crashed' -and $result.stopWaiting) 'replaced latest.log after the baseline is fully current'

    # Bridge setup: diagnosed, never modified or fabricated.
    $setupRoot = New-Instance 'Setup'
    $configPath = Join-Path $setupRoot.game 'config/cma/cma-client.toml'
    $tokenPath = Join-Path $setupRoot.game 'config/cma/bridge-token.txt'
    $result = Invoke-Diagnostics $setupRoot
    Assert-True ($result.state -eq 'bridge_setup_missing' -and $result.bridgeSetup.token -eq 'missing') 'missing config is diagnosed'
    Assert-True (-not (Test-Path -LiteralPath $configPath) -and -not (Test-Path -LiteralPath $tokenPath)) 'missing config and token are not created'
    # Unrelated sections with enabled/port keys never affect bridge status.
    Write-Fixture $configPath "[general]`n`tenabled = false`n`tport = 1`n[bridge]`n`t#Whether the bridge starts`n`tenabled = true`n`tport = 47653`n[bridge.extra]`n`tenabled = false`n" $attempt.UtcDateTime
    $result = Invoke-Diagnostics $setupRoot
    Assert-True ($result.bridgeSetup.config -eq 'enabled' -and $result.bridgeSetup.configuredPort -eq 47653) 'unrelated enabled/port keys are ignored'
    Write-Fixture $configPath "[general]`n`tenabled = true`n[bridge]`n`t#Whether the bridge starts`n`tenabled = false`n`t#Loopback port`n`tport = 47653`n" $attempt.UtcDateTime
    $before = Get-Sha256 $configPath
    $result = Invoke-Diagnostics $setupRoot
    Assert-True ($result.state -eq 'bridge_disabled' -and $result.needsUserAttention) 'disabled bridge needs the user'
    Assert-True ($result.bridgeSetup.enabledKey -eq 'bridge.enabled' -and $result.bridgeSetup.configuredPort -eq 47653) 'bridge key and port are reported'
    Assert-True ((Get-Sha256 $configPath) -eq $before -and -not (Test-Path -LiteralPath $tokenPath)) 'disabled config is unchanged and no token fabricated'
    Write-Fixture $configPath "[bridge]`nenabled = true`n" $attempt.UtcDateTime
    Write-Fixture $tokenPath 'not-a-valid-token-SECRETISH' $attempt.UtcDateTime
    $result = Invoke-Diagnostics $setupRoot
    Assert-True ($result.state -eq 'bridge_token_unavailable' -and $result.bridgeSetup.token -eq 'malformed') 'malformed token is diagnosed'
    Assert-True (-not ($result | ConvertTo-Json -Depth 20).Contains('SECRETISH')) 'token content is never returned'
    Write-Fixture $tokenPath $fakeToken $attempt.UtcDateTime
    $result = Invoke-Diagnostics $setupRoot
    $json = $result | ConvertTo-Json -Depth 20
    Assert-True ($result.state -eq 'unknown' -and -not $result.stopWaiting -and $result.reason -match 'unknown') 'no evidence stays explicitly unknown'
    Assert-True (-not $json.Contains($fakeToken)) 'valid token value is never returned'

    # JSON output mode parses.
    $parsed = & $diagnosticsScript -GameRoot $setupRoot.game -AttemptStartedUtc $attempt.ToString('o') -ProcessSnapshot @() -WindowTitles @{} | ConvertFrom-Json
    Assert-True ($parsed.schemaVersion -eq 1) 'JSON output parses'

    # The diagnostics script contains no UI, process or file mutation primitives.
    $source = Get-Content -LiteralPath $diagnosticsScript -Raw
    foreach ($forbidden in @('Stop-Process', 'Start-Process', 'SendKeys', 'SetForegroundWindow', 'PostMessage', 'CloseMainWindow',
            '.Kill(', 'taskkill', 'Set-Content', 'Add-Content', 'Out-File', 'Remove-Item', 'Move-Item', 'New-Item', 'WriteAll')) {
        Assert-True (-not $source.Contains($forbidden)) "diagnostics script does not use $forbidden"
    }

    $windowSource = Get-Content -LiteralPath (Join-Path $repository 'scripts/cma-updater-window.ps1') -Raw
    foreach ($forbidden in @('InvokePattern', 'TogglePattern', 'SelectionItemPattern', 'ValuePattern', 'ExpandCollapsePattern', 'WindowPattern',
            'GetCurrentPattern', 'SetFocus', 'SendKeys', 'SetForegroundWindow', 'PostMessage', 'CloseMainWindow', 'Stop-Process', 'Start-Process', '.Kill(')) {
        Assert-True (-not $windowSource.Contains($forbidden)) "updater window reader does not use $forbidden"
    }

    Write-Output "CMA startup diagnostics fixture test passed: $($script:checks) checks"
} finally {
    $cleanupPath = [IO.Path]::GetFullPath($workspace)
    $cleanupBase = [IO.Path]::GetFullPath($tempRoot).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    if (-not $cleanupPath.StartsWith($cleanupBase, [StringComparison]::OrdinalIgnoreCase)) { throw 'Refusing fixture cleanup outside the verified test root.' }
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
