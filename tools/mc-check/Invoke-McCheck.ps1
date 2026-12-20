<#
.SYNOPSIS
  Runs a data-driven in-game check of a Minecraft mod on top of CMA (CodexMinecraftAugment).

.DESCRIPTION
  Reads a JSON spec (see mc-check.schema.json and README.md), then: quits the instance, installs the jar, prepares the
  world, starts the client in the world, runs the setup commands and steps, quits the client, and scans the log and
  crash reports. Every Minecraft interaction is a CMA script call; nothing here names a mod, version or loader.

  Run it through the CMA logged-command wrapper (CMA rule), from the CMA worktree, in the background (it launches a
  client and can take many minutes):
    Invoke-CmaLoggedCommand.ps1 -File <this script> -ArgumentListJson '["-Spec","<spec.json>","-Var","loader=neoforge"]'

  Exit codes: 0 every check passed, 1 a check or phase failed, 2 bad spec/arguments.

.PARAMETER Spec          Path of the spec JSON.
.PARAMETER Instance      Prism instance name (display name or folder id). Overrides spec.instance.
.PARAMETER Jar           Jar to install. Overrides spec.jars[instance] and spec.jar.
.PARAMETER Var           key=value variables, comma-joined (-Var a=1,b=2: under pwsh -File the parameter cannot be repeated).
                 Override spec.vars. A value holding a comma followed by name= needs -VarJson.
.PARAMETER VarJson       Variables as a JSON object (no quoting problems).
.PARAMETER CmaRepo       CMA checkout. Default: the enclosing CMA checkout (or $env:CMA_ROOT).
.PARAMETER GameDir       The instance's .minecraft folder. Default: found through Prism's instances folder.
.PARAMETER PrismRoot     Prism data folder. Default: $env:APPDATA/PrismLauncher on Windows or XDG data home on Linux.
.PARAMETER WorkDir       Where batch files and results go. Default: <CMA_CODEX_WORKSPACES_ROOT or %LOCALAPPDATA%/codex-workspaces>/CodexMinecraftAugment/scratch/mc-check/<spec>.
.PARAMETER Json          Print the result as one JSON object instead of the table.
.PARAMETER Transport     http: bridge actions and command batches are sent in this process (the bridge is resolved once);
                 process: every call is a cma-agent.ps1 / cma-native-plan.ps1 process. Launch, install and quit are always processes.
.PARAMETER WhatIf       Build everything and print the CMA calls that would run; start nothing, change nothing.
.PARAMETER KeepClient    Leave the client running at the end (no final quit), so a later run can use it with -NoLaunch.
                 The log is scanned while the client runs. Default off: the client is quit at the end.
.PARAMETER NoLaunch      A client from an earlier run is already open: do not quit it, install the jar or launch.
                 Releases keys, closes any screen, disconnects to the title screen (client.disconnect), makes a fresh
                 world copy, enters the world, then runs setup and steps. The log is scanned from the byte offset
                 latest.log had at the start of the run. Default off: quit, install, launch (the original flow).
#>
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory = $true)][string]$Spec,
    [string]$Instance,
    [string]$Jar,
    [string[]]$Var,
    [string]$VarJson,
    [string]$CmaRepo,
    [string]$GameDir,
    [string]$PrismRoot,
    [string]$WorkDir,
    [switch]$Json,
    [ValidateSet('http', 'process')][string]$Transport = $(if ($env:MCCHECK_TRANSPORT) { $env:MCCHECK_TRANSPORT } else { 'http' }),
    [switch]$KeepClient,
    [switch]$NoLaunch,
    [switch]$NoPreQuit,
    [ValidateRange(0, 2147483647)][int]$ExpectedProcessId = 0,
    [string]$ExpectedProcessStartTimeUtc = ''
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'McCheck.Lib.ps1')
. (Join-Path $PSScriptRoot 'McCheck.Session.ps1')
Set-McTransport $Transport

function Write-McProgress([string]$Text) { [Console]::Error.WriteLine($Text) }

# ---- load and validate (exit 2) -------------------------------------------------------------------------------
try {
    $specObject = Read-McSpec -Path $Spec
    $overrides = ConvertTo-McVarMap -Items $Var -Json $VarJson
    $ctx = New-McContext -Spec $specObject -SpecPath $Spec -Instance $Instance -Jar $Jar -Overrides $overrides `
        -CmaRepo $CmaRepo -GameDir $GameDir -PrismRoot $PrismRoot -WorkDir $WorkDir
}
catch {
    if ($_.FullyQualifiedErrorId -eq 'McSpec') { [Console]::Error.WriteLine("mc-check: $($_.Exception.Message)"); exit 2 }
    throw
}

# ---- -WhatIf: show the calls, do nothing ----------------------------------------------------------------------
if ($WhatIfPreference) {
    $plan = Get-McCallPlan -Ctx $ctx
    $batches = @(@($ctx.SetupOps) + @($ctx.Ops) | Where-Object { $_.kind -eq 'batch' } | ForEach-Object {
            [ordered]@{ file = (Get-McBatchFile $ctx $_); commands = @($_.commands | ForEach-Object { $_.command }) } })
    if ($Json) {
        [ordered]@{
            whatIf = $true; spec = $ctx.SpecName; instance = $ctx.Instance; world = $ctx.World.name; jar = $ctx.Jar
            gameDir = $ctx.GameDir; workDir = $ctx.WorkDir; worldCopy = $(if ($ctx.World.copyFrom) { $ctx.World.copyFrom } else { $null })
            cleanBefore = @($ctx.CleanBefore); copyBefore = @($ctx.CopyBefore | ForEach-Object { [ordered]@{ from = $_.from; to = $_.to } })
            restarts = @(@($ctx.Ops) | Where-Object { $_.kind -eq 'restart' } | ForEach-Object { [ordered]@{ where = $_.where; world = $_.world; files = @($_.files) } }); calls = @($plan | ForEach-Object { [ordered]@{ phase = $_.Phase; label = $_.Label; script = $_.Script; args = $_.Args } })
            batches = $batches; collect = @($ctx.Collect)
        } | ConvertTo-Json -Depth 8
    }
    else {
        Write-Output "mc-check (WhatIf): $($ctx.SpecName)  instance=$($ctx.Instance)  world=$($ctx.World.name)  jar=$($ctx.Jar)"
        Write-Output "game dir: $($ctx.GameDir)$(if (-not $ctx.GameDirExists) { '  (not found)' })"
        if ($ctx.World.copyFrom) { Write-Output "world copy: $($ctx.World.copyFrom) -> saves/$($ctx.World.folder) (rename level: $($ctx.World.renameLevel))" }
        foreach ($path in $ctx.CleanBefore) { Write-Output "delete before start: $path" }
        foreach ($item in $ctx.CopyBefore) { Write-Output "copy before start: $($item.from) -> $($item.to)" }
        foreach ($op in @($ctx.Ops | Where-Object { $_.kind -eq 'restart' })) {
            foreach ($f in @($op.files)) { Write-Output "restart ($($op.where)): $(if ($f.op -eq 'delete') { "delete $($f.path)" } else { "copy $($f.from) -> $($f.to)" })" }
        }
        foreach ($call in $plan) { Write-Output ("[{0}] {1}`n    {2} {3}" -f $call.Phase, $call.Label, (Split-Path -Leaf $call.Script), ($call.Args -join ' ')) }
        foreach ($batch in $batches) { Write-Output "batch file $($batch.file):"; $batch.commands | ForEach-Object { Write-Output "    $_" } }
        foreach ($item in $ctx.Collect) { Write-Output "collect after quit: $($item.from) -> $($item.to)" }
    }
    exit 0
}

# ---- real run --------------------------------------------------------------------------------------------------
foreach ($name in 'cma-instance.ps1', 'cma-fast-session.ps1', 'cma-agent.ps1', 'cma-native-plan.ps1') {
    if (-not (Test-Path -LiteralPath (Get-McCmaScript $ctx $name))) { [Console]::Error.WriteLine("mc-check: CMA script not found: $(Get-McCmaScript $ctx $name) (pass -CmaRepo)"); exit 2 }
}
if (-not $ctx.GameDirExists) { [Console]::Error.WriteLine("mc-check: the game folder of '$($ctx.Instance)' was not found ($($ctx.GameDir)); pass -GameDir or -PrismRoot"); exit 2 }

$script:Results = [System.Collections.Generic.List[object]]::new()
$script:Shots = [System.Collections.Generic.List[object]]::new()
$script:SuppressedWarnings = 0
$script:SuppressedList = [System.Collections.Generic.List[object]]::new()
$script:WarnedCrashPaths = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
$script:LastOpResult = $null
$script:LastOpFailed = $false
$script:LastOpDisconnectText = ''
$ctx.CrashSnapshot = Get-McCrashSnapshot -GameDir $ctx.GameDir
$ctx.ExpectInWorld = $false
$ctx.Aborted = $false
$ctx.AbortReason = ''
$script:LaunchedByRun = $false
$script:LaunchedProcess = $null
$hasExpectedPidParam = $PSBoundParameters.ContainsKey('ExpectedProcessId')
$hasExpectedStartParam = $PSBoundParameters.ContainsKey('ExpectedProcessStartTimeUtc')
if ($hasExpectedPidParam -or $hasExpectedStartParam) {
    if (-not $hasExpectedPidParam -or -not $hasExpectedStartParam -or $ExpectedProcessId -le 0 -or [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        [Console]::Error.WriteLine('mc-check: -ExpectedProcessId (> 0) and non-empty -ExpectedProcessStartTimeUtc must be supplied together.')
        exit 2
    }
}
$script:OwnershipGuarded = ([bool]$NoPreQuit -or $hasExpectedPidParam)
$script:OwnedProcess = if ($ExpectedProcessId -gt 0) {
    [ordered]@{ processId = $ExpectedProcessId; startTimeUtc = $ExpectedProcessStartTimeUtc }
} else { $null }
$script:RestartedByRun = $false
$script:RestartPreviousProcess = $null
$started = Get-Date
$launched = $false
$clientExited = $null
[long]$logOffset = 0

function Test-McHasCompleteIdentity($Identity) {
    return (
        $null -ne $Identity -and
        [int]$Identity.processId -gt 0 -and
        -not [string]::IsNullOrWhiteSpace([string]$Identity.startTimeUtc)
    )
}

function Get-McGuardedQuitCall {
    param($Identity = $script:OwnedProcess)
    if (Test-McHasCompleteIdentity $Identity) {
        return Get-McQuitCall $ctx -ExpectedProcessId ([int]$Identity.processId) -ExpectedProcessStartTimeUtc ([string]$Identity.startTimeUtc)
    }
    if ($script:OwnershipGuarded) {
        return $null
    }
    return Get-McQuitCall $ctx
}

function Record-McLaunchIdentity($ReadyResult) {
    if ($null -eq $ReadyResult -or $ReadyResult.ExitCode -ne 0 -or $null -eq $ReadyResult.Json) { return }
    $j = $ReadyResult.Json
    if ($j['launched'] -eq $true -and $null -ne $j['launchedProcess']) {
        $lp = $j['launchedProcess']
        $lpPid = if ($null -ne $lp['processId']) { [int]$lp['processId'] } else { 0 }
        $lpStartRaw = $lp['startTimeUtc']
        $lpStart = if ($lpStartRaw -is [DateTime]) {
            $lpStartRaw.ToUniversalTime().ToString('o')
        } elseif ($lpStartRaw -is [DateTimeOffset]) {
            $lpStartRaw.UtcDateTime.ToString('o')
        } else {
            [string]$lpStartRaw
        }
        if ($lpPid -gt 0 -and -not [string]::IsNullOrWhiteSpace($lpStart)) {
            $script:LaunchedByRun = $true
            $script:LaunchedProcess = [ordered]@{
                processId    = $lpPid
                startTimeUtc = $lpStart
            }
            $script:OwnedProcess = $script:LaunchedProcess
        }
    }
}

function Add-McResult {
    param([string]$Kind, [string]$Name, [string]$Status, [string]$Detail = '', [int]$Attempts = 1)
    $script:Results.Add([ordered]@{ kind = $Kind; name = $Name; status = $Status; detail = $Detail; attempts = $Attempts })
    Write-McProgress ("  {0,-5} {1}{2}" -f $Status, $Name, $(if ($Detail -and $Status -ne 'PASS') { "  ($Detail)" } else { '' }))
}

function Add-McSuppressedWarning {
    param([string]$Command, [string]$Reason)
    $script:SuppressedWarnings++
    if ($script:SuppressedList.Count -lt 200) {
        $script:SuppressedList.Add([ordered]@{ command = $Command; reason = (Limit-McText $Reason 200) })
    }
}

function Set-McFatalAbort {
    param([string]$Reason, [string]$Tag, [string]$Detail)
    if ($ctx.Aborted) { return }
    $ctx.Aborted = $true
    $ctx.AbortReason = $Reason
    Add-McResult 'fatal' $Tag 'FAIL' $Detail
}

function Test-McFatalAbort {
    param($Op, $LastResult = $null, [bool]$LastFailed = $false, [string]$DisconnectText = '')
    if ($ctx.Aborted) { return $true }

    # 1. New/modified crash report check (respects log.failOnCrash).
    $newCrashes = @(Find-McNewCrashReports -GameDir $ctx.GameDir -Baseline $ctx.CrashSnapshot)
    if ($newCrashes.Count -gt 0) {
        if ($ctx.Log.failOnCrash -ne $false) {
            Set-McFatalAbort -Reason 'crash_report' -Tag 'crash-report' -Detail "New crash report detected mid-run: $($newCrashes[0]); aborting remaining steps."
            return $true
        }
        foreach ($cPath in $newCrashes) {
            if (-not $script:WarnedCrashPaths.Contains($cPath)) {
                [void]$script:WarnedCrashPaths.Add($cPath)
                Add-McResult 'crash' 'crash-report' 'WARN' "New crash report detected mid-run (log.failOnCrash=false): $cPath"
            }
        }
    }

    # 2. Dead owned JVM / dead bridge check (when an op failed after ready).
    if ($LastFailed) {
        if ($null -ne $script:OwnedProcess -and (Test-McHasCompleteIdentity $script:OwnedProcess)) {
            $ownedProc = Get-Process -Id ([int]$script:OwnedProcess.processId) -ErrorAction SilentlyContinue
            if ($null -eq $ownedProc) {
                Set-McFatalAbort -Reason 'bridge_lost' -Tag 'bridge-lost' -Detail "Owned client process $($script:OwnedProcess.processId) exited unexpectedly; aborting remaining steps."
                return $true
            }
        }
        if (Test-McBridgeLostResult -Ctx $ctx -Result $LastResult -ProbeTimeoutSec 2) {
            Set-McFatalAbort -Reason 'bridge_lost' -Tag 'bridge-lost' -Detail "Bridge connection lost during $($Op.kind)$(if ($Op.where) { " ($($Op.where))" }): $(Limit-McText $LastResult.Text 200)"
            return $true
        }
    }

    # 3. Unexpected world-unload / disconnect check (only when ExpectInWorld and failFastOnDisconnect).
    if ($ctx.ExpectInWorld -and $ctx.Options.failFastOnDisconnect -and $DisconnectText -and (Test-McClientLostText $DisconnectText)) {
        $screenNote = ''
        try {
            $scr = Invoke-McCall (Get-McActionCall $ctx 'screen.inspect' @{} 'screen.inspect') 2
            if ($scr -and $scr.Json -and $scr.Json['data']) {
                $info = ConvertTo-McScreenInfo $scr.Json['data']
                if ($info -and $info.Class) {
                    $screenNote = " [screen: $($info.Class)$(if ($info.Title) { " '$($info.Title)'" })]"
                }
            }
        } catch { $null = $_ }
        Set-McFatalAbort -Reason 'client_disconnected' -Tag 'client-disconnected' -Detail "Client disconnected or world unloaded unexpectedly${screenNote}: $(Limit-McText $DisconnectText 200)"
        return $true
    }

    return $false
}

function Invoke-McCall {
    param($Call, [int]$TimeoutSec = 600)
    return Invoke-McTransportCall -Ctx $ctx -Call $Call -TimeoutSec $TimeoutSec
}

# Staged ready (answer launch dialogs at once, intervene within 90 s):
#   1. launch to the menu only (cma-fast-session ready -MenuOnly), under the launch watchdog;
#   2. open the world with screen.enter_world, which returns at once;
#   3. poll every ~2 s with short wait.world calls, so the bridge is never blocked for long, and answer vanilla's
#      "Experimental Settings" warning the moment it shows; stop after 90 s if a launch is stuck on another screen;
#   4. run the normal ready call, which is a no-op once the player is in the world.
# Only the Experimental Settings warning is answered; every other screen is left alone and reported.
function Invoke-McReadyStaged {
    param($Call, [int]$TimeoutSec = 2400, [switch]$SkipMenu)
    $menuArgs = [System.Collections.Generic.List[string]]::new()
    $selector = @{}
    for ($i = 0; $i -lt $Call.Args.Count; $i++) {
        $a = [string]$Call.Args[$i]
        if ($a -eq '-WorldName') { $selector.name = [string]$Call.Args[$i + 1]; $i++; continue }
        if ($a -eq '-WorldFolderId') { $selector.folderId = [string]$Call.Args[$i + 1]; $i++; continue }
        if ($a -eq '-WorldTimeoutSeconds') { $i++; continue }
        $menuArgs.Add($a)
    }
    if ($selector.Count -eq 0) {
        if ($SkipMenu) { throw 'ready without a world name or folder id cannot enter a world from the title screen' }
        $readyDirect = Invoke-McReadyGuarded $Call $TimeoutSec
        Record-McLaunchIdentity $readyDirect
        return $readyDirect
    }
    # -SkipMenu: the client is already open at the title screen (-NoLaunch), so there is no menu launch to do.
    if (-not $SkipMenu) {
        $menuArgs.Add('-MenuOnly')
        $menu = Invoke-McReadyGuarded ([pscustomobject]@{ Label = 'ready-menu'; Script = $Call.Script; Args = @($menuArgs) }) $TimeoutSec
        if ($menu.ExitCode -ne 0) { return $menu }
        Record-McLaunchIdentity $menu
    }

    $enter = Invoke-McCall (Get-McActionCall $ctx 'screen.enter_world' $selector 'screen.enter_world') 120
    if ($enter.Json -and $enter.Json['status'] -and $enter.Json['status'] -ne 'SUCCEEDED') {
        return @{ ExitCode = 1; TimedOut = $false; Text = "screen.enter_world failed: $(Limit-McText $enter.Text 300)"; Json = $enter.Json }
    }
    $began = Get-Date
    $watchSeconds = if ($env:MCCHECK_WATCHDOG_SECONDS) { [int]$env:MCCHECK_WATCHDOG_SECONDS } else { 90 }
    $worldLimit = if ($ctx.Ready.Contains('worldTimeoutSeconds')) { [int]$ctx.Ready.worldTimeoutSeconds } else { 300 }
    $nextWatch = $began.AddSeconds($watchSeconds)
    $lastFingerprint = $null
    $answered = 0
    while ($true) {
        $wait = Invoke-McCall (Get-McActionCall $ctx 'wait.world' @{ timeoutTicks = 40 } 'wait.world') 30
        if ($wait.Json -and $wait.Json['status'] -eq 'SUCCEEDED') { break }
        $button = Find-McExperimentalButton
        if ($button -and $answered -lt 3) {
            $x = [double]$button['x'] + [double]$button['width'] / 2
            $y = [double]$button['y'] + [double]$button['height'] / 2
            $click = Invoke-McCall (Get-McActionCall $ctx 'ui.click' @{ x = $x; y = $y } 'ui.click') 30
            $answered++
            Add-McResult 'ready' "answered the Experimental Settings warning ('$(([string]$button['text']).Trim())', exit $($click.ExitCode))" 'INFO'
            continue
        }
        $elapsed = ((Get-Date) - $began).TotalSeconds
        if ((Get-Date) -ge $nextWatch) {
            $nextWatch = (Get-Date).AddSeconds([Math]::Min(30, $watchSeconds))
            $stuck = Test-McLaunchStuck -Began $began -LastFingerprint ([ref]$lastFingerprint)
            if ($stuck) {
                Add-McResult 'ready' "world entry stuck after $([int]$elapsed) s: $stuck" 'FAIL'
                return @{ ExitCode = 1; TimedOut = $false; Text = "world entry stuck: $stuck"; Json = $null }
            }
        }
        if ($elapsed -gt $worldLimit) {
            return @{ ExitCode = 1; TimedOut = $true; Text = "world not loaded after $worldLimit s"; Json = $null }
        }
    }
    return Invoke-McCall $Call $TimeoutSec
}

# Runs one ready call under the launch watchdog (see Test-McLaunchStuck); used for the menu-only launch.
function Invoke-McReadyGuarded {
    param($Call, [int]$TimeoutSec = 2400)
    $start = [System.Diagnostics.ProcessStartInfo]::new((Get-Process -Id $PID).Path)
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in (@('-NoProfile', '-NonInteractive', '-File', $Call.Script) + @($Call.Args))) { $start.ArgumentList.Add($argument) }
    if ($ctx.CmaRepo -and (Test-Path -LiteralPath $ctx.CmaRepo -PathType Container)) { $start.WorkingDirectory = $ctx.CmaRepo }
    $process = [System.Diagnostics.Process]::Start($start)
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $began = Get-Date
    $seen = $false
    $lastFingerprint = $null
    $watchSeconds = if ($env:MCCHECK_WATCHDOG_SECONDS) { [int]$env:MCCHECK_WATCHDOG_SECONDS } else { 90 }
    $nextWatch = $began.AddSeconds($watchSeconds)
    $stuck = $null
    while (-not $process.WaitForExit(4000)) {
        if ((Get-Date) -gt $deadline) { break }
        if (-not $seen -and (Find-McExperimentalButton)) {
            $seen = $true
            Add-McResult 'ready' 'Experimental Settings warning is open; answering it once the world wait releases the bridge' 'INFO'
        }
        # Watchdog: a launch that has not reached the world after 90 s gets inspected and,
        # when it is stuck rather than still loading, stopped instead of waiting out the long timeout.
        if (-not $seen -and (Get-Date) -ge $nextWatch) {
            $nextWatch = (Get-Date).AddSeconds([Math]::Min(30, $watchSeconds))
            $stuck = Test-McLaunchStuck -Began $began -LastFingerprint ([ref]$lastFingerprint)
            if ($stuck) { break }
        }
    }
    if ($stuck) {
        try { $process.Kill($true) } catch { $null = $_ }
        $process.WaitForExit()
        $process.Dispose()
        Add-McResult 'ready' "launch stuck after $([int]((Get-Date) - $began).TotalSeconds) s: $stuck" 'FAIL'
        return @{ ExitCode = 1; TimedOut = $false; Text = "launch stuck: $stuck"; Json = $null }
    }
    $timedOut = -not $process.WaitForExit([Math]::Max(1000, ($deadline - (Get-Date)).TotalMilliseconds))
    if ($timedOut) { try { $process.Kill($true) } catch { $null = $_ } }
    $process.WaitForExit()
    $text = $stdout.Result + $stderr.Result
    $result = @{ ExitCode = $(if ($timedOut) { -1 } else { $process.ExitCode }); TimedOut = $timedOut; Text = $text; Json = (ConvertFrom-McMixedJson $text) }
    $process.Dispose()
    if ($result.ExitCode -eq 0 -or -not $seen) { return $result }

    # CMA runs actions one at a time, so the click could not run while the ready's wait.world held the queue.
    # Now that it has given up: answer the dialog, wait for the world, and run ready again (a no-op once in world).
    $button = Find-McExperimentalButton
    if ($button) {
        $x = [double]$button['x'] + [double]$button['width'] / 2
        $y = [double]$button['y'] + [double]$button['height'] / 2
        $click = Invoke-McCall (Get-McActionCall $ctx 'ui.click' @{ x = $x; y = $y } 'ui.click') 60
        Add-McResult 'ready' "answered the Experimental Settings warning ('$(([string]$button['text']).Trim())', exit $($click.ExitCode))" 'INFO'
    }
    $null = Invoke-McCall (Get-McActionCall $ctx 'wait.world' @{ timeoutTicks = 3600 } 'wait.world') 240
    return Invoke-McCall $Call $TimeoutSec
}

# Watchdog check for a launch that has not reached the world yet. Returns a reason string when the launch is stuck
# (a crash report appeared; a non-loading screen stayed unchanged across two checks; or the bridge is down and the
# game log has not moved for 60 s), otherwise $null (still loading). Records what it saw.
function Test-McLaunchStuck {
    param([datetime]$Began, [ref]$LastFingerprint)
    if ($ctx.GameDir) {
        $crashDir = Join-Path $ctx.GameDir 'crash-reports'
        $crash = Get-ChildItem -LiteralPath $crashDir -Filter '*.txt' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -gt $Began } | Select-Object -First 1
        if ($crash) { return "crash report $($crash.Name)" }
    }
    $screenInfo = Get-McScreen -Raw
    if ($null -eq $screenInfo) {
        $log = if ($ctx.GameDir) { Get-Item -LiteralPath (Join-Path $ctx.GameDir 'logs/latest.log') -ErrorAction SilentlyContinue } else { $null }
        if ($log -and ((Get-Date) - $log.LastWriteTime).TotalSeconds -gt 60) {
            $tail = (Get-Content -LiteralPath $log.FullName -Tail 3) -join ' | '
            return "bridge not answering and the game log has not changed for $([int]((Get-Date) - $log.LastWriteTime).TotalSeconds) s; last lines: $(Limit-McText $tail 300)"
        }
        Add-McResult 'ready' "watchdog: still loading after $([int]((Get-Date) - $Began).TotalSeconds) s (bridge not up yet, log moving)" 'INFO'
        return $null
    }
    if (-not $screenInfo.Class -and -not $screenInfo.Title) { return $null }
    $class = $screenInfo.Class
    $texts = @($screenInfo.Title) + @($screenInfo.Widgets | ForEach-Object { [string]$_['text'] }) | Where-Object { $_ }
    $fingerprint = "$class|$($texts -join '|')"
    if ($class -match '(?i)loading|progress|generating|receiving|connect|overlay|title|worldselection|selectworld') {
        $LastFingerprint.Value = $fingerprint
        Add-McResult 'ready' "watchdog: still on $class after $([int]((Get-Date) - $Began).TotalSeconds) s" 'INFO'
        return $null
    }
    if ($LastFingerprint.Value -ne $fingerprint) {
        $LastFingerprint.Value = $fingerprint
        Add-McResult 'ready' "watchdog: unexpected screen $class ('$(Limit-McText ($texts -join ' / ') 200)'); checking again in 30 s" 'WARN'
        return $null
    }
    $shot = Invoke-McCall (Get-McActionCall $ctx 'observe.capture' @{ reason = 'launch stuck on a screen' } 'observe.capture') 30
    $image = if ($shot.Json -and $shot.Json['data']) { [string]$shot.Json['data']['imagePath'] } else { '' }
    return "blocked on screen $class ('$(Limit-McText ($texts -join ' / ') 240)')$(if ($image) { "; screenshot $image" })"
}

# Returns the proceed button of an open Experimental Settings warning, or $null.
function Find-McExperimentalButton {
    $screen = Get-McScreen
    if ($null -eq $screen) { return $null }
    $texts = @($screen.Title, $screen.Class) + @($screen.Widgets | ForEach-Object { [string]$_['text'] })
    if (-not ($texts | Where-Object { $_ -match '(?i)experimental' })) { return $null }
    # 'Yes' is the create-world dialog (WorldOpenFlows.confirmWorldCreation); the others are the load warning.
    return @($screen.Widgets | Where-Object { (Test-McWidgetClickable $_) -and ([string]$_['text']).Trim() -match "(?i)^(proceed|i know what i.m doing!?|load|yes)$" }) | Select-Object -First 1
}

# Reads the open screen through screen.inspect and normalises the editions' two formats: the 1.18.2/1.21.1 editions
# return data.screen.{className,title} and widgets with 'actionable'; the 26.x editions return flat data.class /
# data.title and widgets with 'active' + 'visible'. Returns $null when no screen is open or the bridge is down;
# otherwise @{ Class; Title; Widgets; Bridge = $true }. With -Raw, also returns the bridge's answer when no screen.
function Get-McScreen {
    param([switch]$Raw)
    $s = Invoke-McCall (Get-McActionCall $ctx 'screen.inspect' @{} 'screen.inspect') 20
    $info = ConvertTo-McScreenInfo $(if ($s.Json) { $s.Json['data'] } else { $null })
    if ($null -eq $info) { return $null }
    if (-not $info.Class -and -not $info.Title) { return $(if ($Raw) { @{ Open = $false; Class = ''; Title = ''; Widgets = @(); Text = @(); Bridge = $true } } else { $null }) }
    return $info
}

function Get-McFirstCall {
    param($Op)
    $calls = Get-McOpCalls $ctx $Op
    return $calls[0]
}

function Invoke-McOpFailureSteps {
    param($Ops)
    $notes = @()
    foreach ($op in $Ops) {
        foreach ($call in (Get-McOpCalls $ctx $op)) {
            $r = Invoke-McCall $call 120
            $data = if ($r.Json -and $r.Json['data']) { ConvertTo-Json -InputObject $r.Json['data'] -Compress -Depth 6 } else { $r.Text }
            $notes += "$($call.Label): $(Limit-McText $data 600)"
        }
    }
    return ($notes -join ' || ')
}

function Invoke-McCheckLike {
    param($Op)
    $call = (Get-McOpCalls $ctx $Op)[0]
    $outcome = $null
    $r = $null
    $attempt = 0
    for ($attempt = 1; $attempt -le 1 + $Op.retries; $attempt++) {
        $r = Invoke-McCall $call 300
        $outcome = if ($Op.kind -eq 'checkData') { Test-McDataResponse -Json $r.Json -Op $Op -Raw $r.Text } else { Test-McCommandResponse -Json $r.Json -Raw $r.Text }
        if ($outcome.Ok) { break }
        if ($attempt -le $Op.retries) { Start-Sleep -Milliseconds $Op.retryDelayMs }
    }
    $attempt = [Math]::Min($attempt, 1 + $Op.retries)
    $script:LastOpResult = $r
    $script:LastOpFailed = (-not $outcome.Ok) -or ($null -ne $r -and $r.ExitCode -ne 0)
    if ($outcome.Ok) { Add-McResult $Op.kind $Op.name 'PASS' $outcome.Detail $attempt; return }
    $script:LastOpDisconnectText = "$($outcome.Detail) $(if ($r) { $r.Text })"
    $detail = $outcome.Detail
    if (@($Op.onFail).Count -gt 0) { $detail += " | diagnostics: $(Invoke-McOpFailureSteps $Op.onFail)" }
    Add-McResult $Op.kind $Op.name 'FAIL' $detail $attempt
}

# clickWidget / clickText: screen.inspect, pick the target (Find-McClickTarget), ui.click at its centre.
# Retries the lookup (a screen opened by the previous click can take a moment). Named: PASS/FAIL; unnamed: WARN on failure.
function Invoke-McClick {
    param($Op)
    $label = if ($Op.name) { $Op.name } else { "$($Op.kind): $(Get-McSelectorText $Op)" }
    $inspect = (Get-McOpCalls $ctx $Op)[0]
    $target = $null
    $detail = ''
    $r = $null
    for ($attempt = 1; $attempt -le 1 + $Op.retries; $attempt++) {
        $r = Invoke-McCall $inspect 60
        if ($null -eq $r.Json -or $r.Json['status'] -ne 'SUCCEEDED') { $detail = "screen.inspect: status=$($r.Json['status']) $($r.Json['message']) $(Limit-McText $r.Text 120)".Trim() }
        else {
            $found = Find-McClickTarget -Data $r.Json['data'] -Op $Op
            if ($found.Found) { $target = $found; break }
            $detail = $found.Detail
        }
        if ($attempt -le $Op.retries) { Start-Sleep -Milliseconds $Op.retryDelayMs }
    }
    $attempt = [Math]::Min($attempt, 1 + $Op.retries)
    $failStatus = if ($Op.name) { 'FAIL' } else { 'WARN' }
    if (-not $target) {
        $script:LastOpResult = $r
        $script:LastOpFailed = $true
        $script:LastOpDisconnectText = "$detail $(if ($r) { $r.Text })"
        Add-McResult 'click' $label $failStatus $detail $attempt
        return
    }
    $click = Invoke-McCall (Get-McActionCall $ctx 'ui.click' $target.Args 'ui.click') 60
    $script:LastOpResult = $click
    if ($click.Json -and $click.Json['status'] -eq 'SUCCEEDED') {
        if ($Op.name) { Add-McResult 'click' $label 'PASS' $target.Detail $attempt }
        else { Write-McProgress "  click $label -> $($target.Label)" }
        if ($Op.settleMs -gt 0) { Start-Sleep -Milliseconds $Op.settleMs }
        if ($script:McTransport -eq 'http') {
            try {
                $postLeftWorld = $false
                $postPhase = ''
                $statusOk = $false
                try {
                    $postStatus = Invoke-McBridgeRequest -Ctx $ctx -Method GET -Path '/v1/status' -TimeoutSec 2 -RateLimitWindowSeconds 2
                    if ($postStatus) {
                        $phaseProp = $postStatus.PSObject.Properties['lifecyclePhase']
                        if ($phaseProp -and $null -ne $phaseProp.Value) { $postPhase = ([string]$phaseProp.Value).Trim() }
                        $statusOk = $true
                    }
                } catch { $null = $_ }
                if ($postPhase -in @('title_screen', 'world_loading') -or $postPhase -like 'screen:*') {
                    $postLeftWorld = $true
                }
                elseif (-not $statusOk -or [string]::IsNullOrWhiteSpace($postPhase)) {
                    $postScr = Invoke-McCall (Get-McActionCall $ctx 'screen.inspect' @{} 'screen.inspect') 2
                    if ($postScr -and $postScr.Json -and $postScr.Json['data']) {
                        $postInfo = ConvertTo-McScreenInfo $postScr.Json['data']
                        if ($postInfo -and $postInfo.Open -and $postInfo.Class -match '(?i)(TitleScreen|DisconnectedScreen|MultiplayerScreen|SelectWorldScreen|ProgressScreen|GenericMessageScreen)') {
                            $postLeftWorld = $true
                        }
                    }
                }
                if ($postLeftWorld) { $ctx.ExpectInWorld = $false }
            } catch { $null = $_ }
        }
        elseif ($target.Label -match '(?i)\b(quit|disconnect|title|leave|exit)\b' -or $label -match '(?i)\b(quit|disconnect|title|leave|exit)\b') {
            try {
                $postScr = Invoke-McCall (Get-McActionCall $ctx 'screen.inspect' @{} 'screen.inspect') 10
                if ($postScr -and $postScr.Json -and $postScr.Json['data']) {
                    $postInfo = ConvertTo-McScreenInfo $postScr.Json['data']
                    if ($postInfo -and $postInfo.Open -and $postInfo.Class -match '(?i)(TitleScreen|DisconnectedScreen|MultiplayerScreen|SelectWorldScreen|ProgressScreen|GenericMessageScreen)') {
                        $ctx.ExpectInWorld = $false
                    }
                }
            } catch { $null = $_ }
        }
        return
    }
    else {
        $script:LastOpFailed = $true
        $script:LastOpDisconnectText = [string]$click.Text
        Add-McResult 'click' $label $failStatus "ui.click at $($target.Args.x),$($target.Args.y): status=$($click.Json['status']) $(Limit-McText $click.Text 160)" $attempt
    }
    if ($Op.settleMs -gt 0) { Start-Sleep -Milliseconds $Op.settleMs }
}

# captureDiff: compares two earlier captures (the kept copies in shots/) with capture_diff.py.
function Invoke-McCaptureDiffOp {
    param($Op)
    $paths = @{}
    foreach ($ref in 'a', 'b') {
        $shot = @($script:Shots | Where-Object { $_.name -eq $Op[$ref] }) | Select-Object -Last 1
        if (-not $shot -or -not (Test-Path -LiteralPath $shot.path -PathType Leaf)) {
            Add-McResult 'captureDiff' $Op.name 'FAIL' "capture '$($Op[$ref])' ($ref) has no image file (its capture step failed or was not reached)"
            return
        }
        $paths[$ref] = $shot.path
    }
    $diff = Invoke-McCaptureDiff -PathA $paths.a -PathB $paths.b -Region $Op.region -Threshold $Op.threshold
    if (-not $diff.Ok) { Add-McResult 'captureDiff' $Op.name 'FAIL' $diff.Detail; return }
    $verdict = Test-McCaptureDiffResult -Result $diff -Op $Op
    Add-McResult 'captureDiff' $Op.name $(if ($verdict.Ok) { 'PASS' } else { 'FAIL' }) $verdict.Detail
}

# restart: quit the client (the same quit call as the start and end of the run), apply the file operations inside the
# game folder, then run the staged ready call into the world again. A failure aborts the run (later steps need a client).
function Invoke-McRestart {
    param($Op)
    $prevOwned = $script:OwnedProcess
    $quitCall = Get-McGuardedQuitCall -Identity $prevOwned
    if ($null -eq $quitCall) {
        throw 'restart: refusing unguarded quit in ownership-guarded run without both owned processId and startTimeUtc.'
    }
    $r = Invoke-McCall $quitCall ($ctx.Options.quitTimeoutSec + 120)
    if ($r.ExitCode -ne 0 -or ($r.Json -and $r.Json['exited'] -eq $false)) { throw "restart: the client did not exit (quit exit $($r.ExitCode)): $(Limit-McText $r.Text 200)" }
    $script:OwnedProcess = $null
    $script:LaunchedProcess = $null
    $script:LaunchedByRun = $false
    $notes = Invoke-McFileOperations -GameDir $ctx.GameDir -Operations $Op.files
    foreach ($note in $notes) { Write-McProgress "  restart: $note" }
    $r = Invoke-McReadyStaged (Get-McReadyCall $ctx $Op.world) 2400
    if ($r.ExitCode -ne 0) { throw "restart: ready failed (exit $($r.ExitCode)): $(Limit-McText $r.Text 300)" }
    $ctx.ExpectInWorld = $true
    $script:RestartedByRun = $true
    if ($null -eq $script:RestartPreviousProcess -and $null -ne $prevOwned) {
        $script:RestartPreviousProcess = $prevOwned
    }
    if ($ctx.Options.settleMs -gt 0) { Start-Sleep -Milliseconds $ctx.Options.settleMs }
    Add-McResult 'restart' "restart into '$($Op.world)'" 'INFO' "$(@($Op.files).Count) file operation(s)"
}

function Invoke-McOp {
    param($Op)
    $script:LastOpResult = $null
    $script:LastOpFailed = $false
    $script:LastOpDisconnectText = ''
    switch ($Op.kind) {
        'sleep' { Start-Sleep -Milliseconds $Op.ms }
        'check' { Invoke-McCheckLike $Op }
        'checkData' { Invoke-McCheckLike $Op }
        'command' {
            $r = Invoke-McCall -Call (Get-McFirstCall $Op) -TimeoutSec 300
            $outcome = Test-McCommandResponse -Json $r.Json -Raw $r.Text
            $script:LastOpResult = $r
            $script:LastOpFailed = (-not $outcome.Ok) -or ($r.ExitCode -ne 0)
            if (-not $outcome.Ok) {
                $script:LastOpDisconnectText = "$($outcome.Detail) $($r.Text)"
                if (-not $Op.required -and -not $ctx.Options.strictCommands -and (Test-McBenignCommandNoOp -Command $Op.command -Reason $outcome.Detail)) {
                    Add-McSuppressedWarning -Command $Op.command -Reason $outcome.Detail
                }
                else {
                    $status = if ($Op.required -or $ctx.Options.strictCommands) { 'FAIL' } else { 'WARN' }
                    Add-McResult 'command' "command: $($Op.command)" $status $outcome.Detail
                }
            }
        }
        'batch' {
            $file = Get-McBatchFile $ctx $Op
            [IO.File]::WriteAllLines($file, [string[]]@($Op.commands | ForEach-Object { $_.command }), [Text.UTF8Encoding]::new($false))
            $r = Invoke-McCall -Call (Get-McFirstCall $Op) -TimeoutSec 900
            $script:LastOpResult = $r
            $script:LastOpFailed = ($r.ExitCode -ne 0 -or $null -eq $r.Json)
            $label = "commands $([IO.Path]::GetFileName($file)) ($(@($Op.commands).Count) lines from $($Op.where))"
            if ($r.ExitCode -ne 0 -and $r.ExitCode -ne 1 -or $null -eq $r.Json) {
                $script:LastOpDisconnectText = [string]$r.Text
                Add-McResult 'batch' $label 'FAIL' "could not run (exit $($r.ExitCode)): $(Limit-McText $r.Text 200)"
            }
            else {
                $failReasons = [System.Collections.Generic.List[string]]::new()
                foreach ($failure in @($r.Json['chunks'] | ForEach-Object { $_['failures'] } | Where-Object { $_ })) {
                    $line = [int]$failure['line']
                    $cmdText = [string]$failure['command']
                    $reasonText = [string]$failure['reason']
                    $failReasons.Add($reasonText)
                    $entry = if ($line -ge 1 -and $line -le @($Op.commands).Count) { $Op.commands[$line - 1] } else { $null }
                    $isRequired = [bool]($entry -and $entry.required)
                    if (-not $isRequired -and -not $ctx.Options.strictCommands -and (Test-McBenignCommandNoOp -Command $cmdText -Reason $reasonText)) {
                        Add-McSuppressedWarning -Command $cmdText -Reason $reasonText
                    }
                    else {
                        $status = if ($isRequired -or $ctx.Options.strictCommands) { 'FAIL' } else { 'WARN' }
                        Add-McResult 'command' "command: $cmdText" $status "$($Op.where) line ${line}: $reasonText"
                    }
                }
                if ($failReasons.Count -gt 0) {
                    $script:LastOpDisconnectText = ($failReasons -join ' | ')
                }
                elseif ($r.ExitCode -ne 0) {
                    $script:LastOpDisconnectText = [string]$r.Text
                }
                if ([int]$r.Json['chunksNotRun'] -gt 0) { Add-McResult 'batch' $label 'FAIL' "$($r.Json['chunksNotRun']) chunk(s) not run" }
            }
        }
        'capture' {
            $r = Invoke-McCall -Call (Get-McFirstCall $Op) -TimeoutSec 300
            $script:LastOpResult = $r
            $path = if ($r.Json -and $r.Json['data']) { [string]$r.Json['data']['imagePath'] } else { '' }
            if ($path -and (Test-Path -LiteralPath $path -PathType Leaf)) {
                # CMA keeps only a short rolling history of observation images, so keep a copy of each shot at once.
                $shotDir = Join-Path $ctx.WorkDir 'shots'
                New-Item -ItemType Directory -Force -Path $shotDir | Out-Null
                $safe = ($Op.name -replace '[^A-Za-z0-9._-]+', '_').Trim('_')
                $kept = Join-Path $shotDir ("{0:D3}-{1}{2}" -f $script:Shots.Count, $safe, [IO.Path]::GetExtension($path))
                try { Copy-Item -LiteralPath $path -Destination $kept -Force; $path = $kept }
                catch { Add-McResult 'capture' "capture: $($Op.name)" 'WARN' "could not keep a copy of $path : $($_.Exception.Message)" }
                $script:Shots.Add([ordered]@{ name = $Op.name; path = $path }); Write-McProgress "  shot  $($Op.name): $path"
            }
            elseif ($path) { $script:Shots.Add([ordered]@{ name = $Op.name; path = $path }); Write-McProgress "  shot  $($Op.name): $path" }
            else {
                $script:LastOpFailed = $true
                $script:LastOpDisconnectText = [string]$r.Text
                Add-McResult 'capture' "capture: $($Op.name)" 'WARN' "no imagePath in answer: $(Limit-McText $r.Text 160)"
            }
        }
        'clickWidget' { Invoke-McClick $Op }
        'clickText' { Invoke-McClick $Op }
        'captureDiff' { Invoke-McCaptureDiffOp $Op }
        'restart' { Invoke-McRestart $Op }
        'action' {
            if ($Op.id -in @('client.disconnect', 'vault.exit', 'replay.exit')) { $ctx.ExpectInWorld = $false }
            $call = Get-McFirstCall $Op
            $hasExpect = (@($Op.expect).Count -gt 0) -or [bool]$Op.scriptExpect
            $attempt = 0
            $r = $null
            for ($attempt = 1; $attempt -le 1 + $Op.retries; $attempt++) {
                $r = Invoke-McCall -Call $call -TimeoutSec 300
                $outcome = Test-McActionResponse -Json $r.Json -Op $Op -Raw $r.Text
                if ($outcome.Ok) { break }
                if ($attempt -le $Op.retries) { Start-Sleep -Milliseconds $Op.retryDelayMs }
            }
            $attempt = [Math]::Min($attempt, 1 + $Op.retries)
            $ok = $outcome.Ok
            $script:LastOpResult = $r
            $script:LastOpFailed = (-not $ok) -or ($null -ne $r -and $r.ExitCode -ne 0)
            if (-not $ok) {
                $script:LastOpDisconnectText = "$($outcome.Detail) $(if ($r) { $r.Text })"
            }
            elseif ($Op.id -eq 'wait.world') {
                $ctx.ExpectInWorld = $true
            }
            # On Forge 1.21.1/26.x, creating a world with modded worldgen opens an experimental-settings Yes/No dialog,
            # and re-opening one opens the "I know what I'm doing!" warning; both block entry mid-test, so answer them
            # here like the ready stage does at batch start.
            if ($ok -and $Op.id -in 'screen.create_world', 'screen.enter_world', 'screen.open_world') {
                for ($poll = 0; $poll -lt 20; $poll++) {
                    $button = Find-McExperimentalButton
                    if ($button) {
                        $x = [double]$button['x'] + [double]$button['width'] / 2
                        $y = [double]$button['y'] + [double]$button['height'] / 2
                        $click = Invoke-McCall (Get-McActionCall $ctx 'ui.click' @{ x = $x; y = $y } 'ui.click') 60
                        Add-McResult 'action' "answered the Experimental Settings dialog after $($Op.id) ('$(([string]$button['text']).Trim())', exit $($click.ExitCode))" 'INFO'
                        break
                    }
                    if ($null -eq (Get-McScreen)) { break }
                    Start-Sleep -Milliseconds 500
                }
            }
            if ($Op.name -or $hasExpect) {
                $label = if ($Op.name) { $Op.name } else { "action: $($Op.id)" }
                Add-McResult 'action' $label $(if ($ok) { 'PASS' } else { 'FAIL' }) $outcome.Detail $attempt
            }
            elseif (-not $ok) { Add-McResult 'action' "action: $($Op.id)" 'WARN' "status=$($r.Json['status']) $(Limit-McText $r.Text 160)" $attempt }
        }
        'use' {
            $calls = Get-McOpCalls $ctx $Op
            $ok = $true; $detail = @(); $r = $null
            foreach ($call in $calls) {
                $r = Invoke-McCall $call 300
                $good = $r.Json -and $r.Json['status'] -eq 'SUCCEEDED'
                if (-not $good) { $ok = $false; $detail += "$($call.Label): status=$($r.Json['status']) $($r.Json['message'])" }
                if ($call.Label -eq 'use: aim') { Start-Sleep -Milliseconds 150 }
            }
            $script:LastOpResult = $r
            $script:LastOpFailed = (-not $ok) -or ($null -ne $r -and $r.ExitCode -ne 0)
            if (-not $ok) { $script:LastOpDisconnectText = "$($detail -join '; ') $(if ($r) { $r.Text })" }
            $label = if ($Op.name) { $Op.name } else { "use: $($Op.item) at $($Op.aim -join ' ')" }
            if ($Op.name) { Add-McResult 'use' $label $(if ($ok) { 'PASS' } else { 'FAIL' }) ($detail -join '; ') }
            elseif (-not $ok) { Add-McResult 'use' $label 'WARN' ($detail -join '; ') }
            if ($Op.settleMs -gt 0) { Start-Sleep -Milliseconds $Op.settleMs }
        }
    }
}

# -NoLaunch: reset a client that is still in an earlier run's world and bring it back to the title screen.
# Key and screen resets are best effort (a client with nothing held or open answers with a failure we ignore);
# client.disconnect is a standalone action that returns once the title screen is up, and its failure aborts the run
# (the caller then launches a fresh client).
function Invoke-McClientRecycle {
    foreach ($action in 'key.release_all', 'screen.close') {
        $null = Invoke-McCall (Get-McActionCall $ctx $action @{} $action) 60
    }
    $r = Invoke-McCall (Get-McActionCall $ctx 'client.disconnect' @{} 'client.disconnect') 180
    if ($null -eq $r.Json -or $r.Json['status'] -ne 'SUCCEEDED') {
        $disconnectStatus = if ($null -ne $r.Json) { $r.Json['status'] } else { 'no response (client gone?)' }
        throw "client.disconnect failed (exit $($r.ExitCode), status $disconnectStatus): $(Limit-McText $r.Text 200)"
    }
    Write-McProgress '  client disconnected to the title screen'
}

try {
    New-Item -ItemType Directory -Force -Path $ctx.WorkDir | Out-Null
    Write-McProgress "mc-check: $($ctx.SpecName) on '$($ctx.Instance)', world '$($ctx.World.name)'"

    if ($NoLaunch) {
        # The client from an earlier run is open: keep it, bring it back to the title screen (the world copy below needs
        # the save folder closed). latest.log continues, so the log scan starts at its current size.
        $launched = $true
        $logOffset = Get-McLogLength (Resolve-McUnder $ctx.GameDir $ctx.Log.path)
        Invoke-McClientRecycle
    }
    elseif (-not $NoPreQuit) {
        $preQuitCall = Get-McGuardedQuitCall -Identity $script:OwnedProcess
        if ($null -eq $preQuitCall) {
            throw 'pre-launch: refusing unguarded quit in ownership-guarded run without both owned processId and startTimeUtc.'
        }
        $r = Invoke-McCall $preQuitCall ($ctx.Options.quitTimeoutSec + 120)
        if ($r.ExitCode -ne 0) { throw "the client is still running before the test (quit exit $($r.ExitCode)): $(Limit-McText $r.Text 200)" }
        $script:OwnedProcess = $null
    }

    foreach ($path in $ctx.CleanBefore) {
        if (-not (Test-McInside $ctx.GameDir $path)) { throw "cleanBefore path is outside the game folder: $path" }
        if (Test-Path -LiteralPath $path -PathType Leaf) { [IO.File]::Delete($path); Write-McProgress "  removed $path" }
    }
    if ($ctx.World.copyFrom) {
        $python = Find-McPython
        if ($ctx.World.renameLevel -and -not $python) { throw 'python was not found; it is needed to rename the copied world' }
        $copy = Copy-McWorld -Ctx $ctx -Python $python -Helper (Join-Path $PSScriptRoot 'nbt_level_name.py')
        Add-McResult 'world' "world copy ready: $copy" 'INFO'
    }
    if (@($ctx.CopyBefore).Count -gt 0) {
        # After the world copy, so a datapack can go into saves/<world>/datapacks.
        $notes = Invoke-McFileOperations -GameDir $ctx.GameDir -Operations $ctx.CopyBefore
        foreach ($note in $notes) { Write-McProgress "  $note" }
        Add-McResult 'copy' "copyBefore: $(@($ctx.CopyBefore).Count) item(s) copied" 'INFO'
    }
    if ($ctx.Jar -and -not $NoLaunch) {
        if (-not (Test-Path -LiteralPath $ctx.Jar -PathType Leaf)) { throw "jar not found: $($ctx.Jar)" }
        $r = Invoke-McCall (Get-McInstallCall $ctx) 300
        if ($r.ExitCode -ne 0) { throw "install-mod failed (exit $($r.ExitCode)): $(Limit-McText $r.Text 300)" }
        $alreadyInstalled = $false
        if ($r.Json) {
            if ($r.Json['instances'] -and @($r.Json['instances']).Count -gt 0 -and $r.Json['instances'][0]['alreadyInstalled'] -eq $true) {
                $alreadyInstalled = $true
            }
            elseif ($r.Json['alreadyInstalled'] -eq $true) {
                $alreadyInstalled = $true
            }
        }
        $jarLeaf = [IO.Path]::GetFileName($ctx.Jar)
        if ($alreadyInstalled) {
            Add-McResult 'install' $jarLeaf 'INFO' 'already installed (sha256 match)'
        }
        else {
            Add-McResult 'install' "installed $jarLeaf" 'INFO'
        }
    }

    # Refresh crash-reports baseline after pre-launch quit / recycle so any prior-session crash is excluded.
    $ctx.CrashSnapshot = Get-McCrashSnapshot -GameDir $ctx.GameDir
    $launched = $true
    $r = Invoke-McReadyStaged (Get-McReadyCall $ctx) 2400 -SkipMenu:$NoLaunch
    if ($r.ExitCode -ne 0) { throw "ready failed (exit $($r.ExitCode)): $(Limit-McText $r.Text 300)" }
    $ctx.ExpectInWorld = $true
    if ($ctx.Options.settleMs -gt 0) { Start-Sleep -Milliseconds $ctx.Options.settleMs }

    foreach ($op in $ctx.SetupOps) {
        Invoke-McOp $op
        if (Test-McFatalAbort -Op $op -LastResult $script:LastOpResult -LastFailed $script:LastOpFailed -DisconnectText $script:LastOpDisconnectText) { break }
    }
    if (-not $ctx.Aborted) {
        foreach ($op in $ctx.Ops) {
            Invoke-McOp $op
            if (Test-McFatalAbort -Op $op -LastResult $script:LastOpResult -LastFailed $script:LastOpFailed -DisconnectText $script:LastOpDisconnectText) { break }
        }
    }
}
catch {
    Add-McResult 'fatal' 'run aborted' 'FAIL' $_.Exception.Message
}
finally {
    # -KeepClient leaves the client open for the next run, unless this run aborted (then its state is unknown: quit it).
    $aborted = $ctx.Aborted -or (@($script:Results | Where-Object { $_.kind -eq 'fatal' }).Count -gt 0)
    if ($KeepClient -and -not $aborted) { Write-McProgress '  client left open (-KeepClient)' }
    elseif ($script:OwnershipGuarded -and -not (Test-McHasCompleteIdentity $script:OwnedProcess)) {
        # Ownership-guarded run without a confirmed owned process identity: never issue an unguarded quit.
        Write-McProgress '  skipping unguarded quit (no confirmed owned process identity)'
    }
    else {
        try {
            $quitCall = Get-McGuardedQuitCall -Identity $script:OwnedProcess
            if ($null -eq $quitCall) {
                Write-McProgress '  skipping unguarded quit (no confirmed process identity)'
            } else {
                $r = Invoke-McCall $quitCall ($ctx.Options.quitTimeoutSec + 120)
                $clientExited = ($r.ExitCode -eq 0) -and ($null -eq $r.Json -or $r.Json['exited'] -ne $false)
                if (-not $clientExited) { Add-McResult 'quit' 'client exited' 'FAIL' "quit exit $($r.ExitCode): $(Limit-McText $r.Text 200) (report the process to the owner; do not force-kill)" }
            }
        }
        catch { $clientExited = $false; Add-McResult 'quit' 'client exited' 'FAIL' $_.Exception.Message }
    }
}

# ---- after the client has exited: log, crashes, collected files ------------------------------------------------
$logReport = $null
if ($launched) {
    # A launch starts a new latest.log (offset 0); a kept client continues the log from where this run began.
    $lines = Read-McLogLinesFrom (Resolve-McUnder $ctx.GameDir $ctx.Log.path) $logOffset
    if ($null -eq $lines) { Add-McResult 'log' 'log file present' 'WARN' "not found: $($ctx.Log.path)" }
    else {
        $found = Get-McLogReport -Lines $lines -Log $ctx.Log
        $logReport = [ordered]@{ total = $found.Total; groups = @($found.Groups | ForEach-Object { [ordered]@{ count = $_.Count; key = $_.Key; sample = $_.Sample } }); shown = $found.Shown }
        if ($found.Total -gt 0) {
            Add-McResult 'log' "log errors: $($found.Total) line(s) in $(@($found.Groups).Count) group(s)" $(if ($ctx.Log.failOnErrors) { 'FAIL' } else { 'WARN' }) (Limit-McText $found.Groups[0].Sample 200)
        }
        else { Add-McResult 'log' 'log has no matching errors' 'PASS' }
        if (@($logReport.groups).Count -gt $ctx.Log.maxGroups) { $logReport.groups = @($logReport.groups | Select-Object -First $ctx.Log.maxGroups) }
    }
}
$crashes = @()
if ($launched) {
    $crashes = @(Find-McNewCrashReports -GameDir $ctx.GameDir -Baseline $ctx.CrashSnapshot)
    if ($crashes.Count -gt 0) {
        if ($ctx.Log.failOnCrash) {
            Add-McResult 'crash' "new crash reports: $($crashes.Count)" 'FAIL' ($crashes -join '; ')
        }
        else {
            $unwarnedCrashes = @($crashes | Where-Object { -not $script:WarnedCrashPaths.Contains($_) })
            if ($unwarnedCrashes.Count -gt 0) {
                foreach ($cPath in $unwarnedCrashes) { [void]$script:WarnedCrashPaths.Add($cPath) }
                Add-McResult 'crash' "new crash reports: $($unwarnedCrashes.Count)" 'WARN' ($unwarnedCrashes -join '; ')
            }
            else {
                Add-McResult 'crash' 'crashes' 'INFO' "new crash reports: $($crashes.Count) (already warned mid-run)"
            }
        }
    }
    else { Add-McResult 'crash' 'no new crash reports' 'PASS' }
}
$collected = @()
foreach ($item in $ctx.Collect) {
    if (Test-Path -LiteralPath $item.from -PathType Leaf) {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $item.to) | Out-Null
        Copy-Item -LiteralPath $item.from -Destination $item.to -Force
        $collected += [ordered]@{ from = $item.from; to = $item.to; sha256 = (Get-FileHash -LiteralPath $item.to -Algorithm SHA256).Hash }
    }
    else { Add-McResult 'collect' "collect: $($item.from)" $(if ($item.required) { 'FAIL' } else { 'WARN' }) 'file not present' }
}

# ---- report ----------------------------------------------------------------------------------------------------
$counts = [ordered]@{
    pass = @($script:Results | Where-Object { $_.status -eq 'PASS' }).Count
    fail = @($script:Results | Where-Object { $_.status -eq 'FAIL' }).Count
    warn = @($script:Results | Where-Object { $_.status -eq 'WARN' }).Count
    suppressedWarnings = [int]$script:SuppressedWarnings
}
$report = [ordered]@{
    spec = $ctx.SpecName; instance = $ctx.Instance; world = $ctx.World.name; jar = $ctx.Jar; gameDir = $ctx.GameDir
    startedAt = $started.ToString('o'); ok = ($counts.fail -eq 0); aborted = [bool]$ctx.Aborted; abortReason = [string]$ctx.AbortReason
    counts = $counts; suppressed = @($script:SuppressedList); results = @($script:Results)
    screenshots = @($script:Shots); log = $logReport; crashes = $crashes; collected = $collected; clientExited = $clientExited
    keepClient = [bool]$KeepClient; noLaunch = [bool]$NoLaunch; logOffset = $logOffset
    launched = [bool]$script:LaunchedByRun; launchedProcess = $script:LaunchedProcess
    restarted = [bool]$script:RestartedByRun; previousProcess = $script:RestartPreviousProcess
}
try { [IO.File]::WriteAllText((Join-Path $ctx.WorkDir 'last-run.json'), ($report | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false)) } catch { $null = $_ }
if ($Json) { $report | ConvertTo-Json -Depth 8 }
else { Format-McReport -Report $report | ForEach-Object { Write-Output $_ } }
exit $(if ($report.ok) { 0 } else { 1 })
