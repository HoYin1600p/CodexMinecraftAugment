[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-platform.ps1')
$hidden = Get-CmaHiddenWindowParameters

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$script = Join-Path $repository 'scripts/cma-instance.ps1'
$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-instance-test-" + [Guid]::NewGuid().ToString('N'))
$prismRoot = Join-Path $workspace 'PrismLauncher'
$instances = Join-Path $prismRoot 'instances'
$runtime = Join-Path $workspace 'runtime'

try {
    New-Item -ItemType Directory -Path $instances -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $prismRoot 'prismlauncher.cfg'),
        "[General]`nInstanceDir=instances`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    $instance = Join-Path $instances 'cma-test-id'
    New-Item -ItemType Directory -Path (Join-Path $instance '.minecraft/mods') -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $instance 'instance.cfg'),
        "[General]`nname=CMA Pipeline Test`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    [System.IO.File]::WriteAllText(
        (Join-Path $instance 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5),
        [System.Text.UTF8Encoding]::new($false)
    )

    $hostExecutable = (Get-Process -Id $PID).Path
    $result = (& $script ready `
        -InstanceName 'CMA Pipeline Test' `
        -PrismRoot $prismRoot `
        -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime `
        -DryRun) | ConvertFrom-Json
    if ($result.operation -ne 'ready' -or -not $result.deploy.dryRun -or -not $result.launch.dryRun) {
        throw 'CMA instance pipeline did not complete its dry-run lifecycle.'
    }
    if (-not (Test-Path -LiteralPath $result.eventPath -PathType Leaf)) {
        throw 'CMA instance pipeline did not retain its event log.'
    }
    if (@(Get-ChildItem -LiteralPath (Join-Path $instance '.minecraft/mods') -File).Count -ne 0) {
        throw 'CMA instance pipeline modified the synthetic instance during dry-run.'
    }
    $range = [pscustomobject]@{ first = 32768; last = 60999; source = 'test' }
    if (@(Get-CmaBridgePortWarnings -Port 47690 -EphemeralRange $range).Count -ne 1) { throw 'A bridge port inside the ephemeral range was not warned about.' }
    if (@(Get-CmaBridgePortWarnings -Port 29690 -EphemeralRange $range).Count -ne 0) { throw 'A bridge port below the ephemeral range was warned about.' }
    if (@(Get-CmaBridgePortWarnings -Port 47690 -EphemeralRange $null).Count -ne 0) { throw 'An unknown ephemeral range produced a warning.' }
    if (-not (Test-CmaWindowsPlatform)) {
        $rangeFile = Join-Path $workspace 'ip_local_port_range'
        [System.IO.File]::WriteAllText($rangeFile, "32768`t60999`n")
        $parsed = Get-CmaEphemeralPortRange -LinuxRangePath $rangeFile
        if ($parsed.first -ne 32768 -or $parsed.last -ne 60999) { throw 'The Linux ephemeral port range was not parsed.' }
        if ($null -ne (Get-CmaEphemeralPortRange -LinuxRangePath (Join-Path $workspace 'missing'))) { throw 'A missing range file did not return null.' }
    }

    . (Join-Path $repository 'scripts/cma-shutdown.ps1')
    $singleplayer = @(
        '[00:20:41] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Stopping server',
        '[00:20:42] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ThreadedAnvilChunkStorage: All dimensions are saved',
        '[00:20:44] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Stopping!'
    )
    if (-not (Get-CmaShutdownEvidence -LogLines $singleplayer).complete) { throw 'A saved singleplayer shutdown was not recognized.' }
    if ((Get-CmaShutdownEvidence -LogLines $singleplayer[0, 2]).complete) { throw 'An unsaved singleplayer shutdown was treated as complete.' }
    if (-not (Get-CmaShutdownEvidence -LogLines $singleplayer[2]).complete) { throw 'A multiplayer client shutdown was not recognized.' }
    if ((Get-CmaShutdownEvidence -LogLines @()).complete) { throw 'Missing shutdown evidence was treated as complete.' }
    $complete = Get-CmaShutdownEvidence -LogLines $singleplayer
    $incomplete = Get-CmaShutdownEvidence -LogLines @()
    $cases = @(
        @{ alive = $false; evidence = $incomplete; seconds = 0; force = 0; expected = 'exited' },
        @{ alive = $true; evidence = $incomplete; seconds = 99; force = 5; expected = 'waiting' },
        @{ alive = $true; evidence = $complete; seconds = 99; force = 0; expected = 'stalled' },
        @{ alive = $true; evidence = $complete; seconds = 2; force = 5; expected = 'waiting' },
        @{ alive = $true; evidence = $complete; seconds = 5; force = 5; expected = 'force' }
    )
    foreach ($case in $cases) {
        $decision = Get-CmaStopDecision -ProcessAlive $case.alive -Evidence $case.evidence -SecondsSinceEvidence $case.seconds `
            -ForceAfterShutdownSeconds $case.force
        if ($decision -ne $case.expected) { throw "Stop decision was '$decision', expected '$($case.expected)'." }
    }
    $stop = (& $script stop -InstanceName 'CMA Pipeline Test' -PrismRoot $prismRoot -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime -DryRun) | ConvertFrom-Json
    if ($stop.operation -ne 'stop' -or $stop.stop.state -ne 'not-running') { throw 'Stop did not report a stopped synthetic instance.' }
    Write-Output 'CMA instance lifecycle dry-run test passed.'

    # quit: stubbed resolver and CMA action submitter, a disposable pwsh process stands in for the game.
    $stubs = Join-Path $workspace 'stubs'
    New-Item -ItemType Directory -Path $stubs -Force | Out-Null
    $resolveStub = Join-Path $stubs 'resolve.ps1'
    $agentStub = Join-Path $stubs 'agent.ps1'
    $callLog = Join-Path $stubs 'calls.txt'
    Set-Content -LiteralPath $resolveStub -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $Instance, $PrismRoot, $PrismLauncher)
$id = [int]$env:CMA_TEST_PID
[ordered]@{ instance = [ordered]@{ name = 'Quit Test'; instanceId = 'quit-test'; running = ($id -gt 0); processId = $id } } | ConvertTo-Json
'@
    # Kills the stand-in process on call number $env:CMA_TEST_KILL_ON (never called by the script under test).
    Set-Content -LiteralPath $agentStub -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $InstanceName, $Action, $ArgumentsJson, $PrismRoot)
Add-Content -LiteralPath $env:CMA_TEST_CALLS -Value "$Operation $InstanceName $Action"
$count = @(Get-Content -LiteralPath $env:CMA_TEST_CALLS).Count
if ($env:CMA_TEST_THROW -eq '1') { throw 'bridge unavailable' }
if ($count -ge [int]$env:CMA_TEST_KILL_ON) { Stop-Process -Id ([int]$env:CMA_TEST_PID) -Force }
'{}'
'@
    # Graceful main-window close stand-in: records the PID, reports $env:CMA_TEST_WC_REQUESTED, and (CMA_TEST_WC_KILL=1)
    # ends the disposable stand-in process the way a closed window would. The script under test never kills.
    $windowStub = Join-Path $stubs 'windowclose.ps1'
    $windowLog = Join-Path $stubs 'windowclose.txt'
    Set-Content -LiteralPath $windowStub -Encoding utf8NoBOM -Value @'
param([int]$ProcessId)
Add-Content -LiteralPath $env:CMA_TEST_WINDOWLOG -Value "close $ProcessId"
if ($env:CMA_TEST_WC_KILL -eq '1') {
    if ($env:CMA_TEST_WC_MARKER) {
        Set-Content -LiteralPath $env:CMA_TEST_WC_MARKER -Value 'close'
    } else {
        Stop-Process -Id $ProcessId -Force
    }
}
$requested = ($env:CMA_TEST_WC_REQUESTED -ne '0')
[ordered]@{ requested = $requested; reason = if ($requested) { 'close_main_window_sent' } else { 'no_main_window' } } | ConvertTo-Json -Compress
'@
    $env:CMA_TEST_WINDOWLOG = $windowLog
    $env:CMA_TEST_WC_KILL = '0'
    $env:CMA_TEST_WC_REQUESTED = '1'
    function Invoke-QuitCase {
        param([int]$KillOn, [bool]$Running = $true, [string]$Throw = '0', [int]$Timeout = 2, [string]$ExitMarker = '', [int]$ExitDelayMs = 0)
        $env:CMA_TEST_CALLS = $callLog
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $callLog -ErrorAction SilentlyContinue
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $proc = $null
        if ($Running) {
            $childCommand = if ($ExitMarker) {
                $escapedMarker = $ExitMarker.Replace("'", "''")
                "while (-not (Test-Path -LiteralPath '$escapedMarker')) { Start-Sleep -Milliseconds 25 }; Start-Sleep -Milliseconds $ExitDelayMs"
            } else {
                'Start-Sleep 120'
            }
            $proc = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', $childCommand -PassThru @hidden
        }
        $env:CMA_TEST_PID = if ($Running) { [string]$proc.Id } else { '0' }
        $env:CMA_TEST_KILL_ON = [string]$KillOn
        $env:CMA_TEST_THROW = $Throw
        try {
            $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime `
                -TimeoutSec $Timeout -ResolveScript $resolveStub -AgentScript $agentStub -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
            $code = $LASTEXITCODE
            return [pscustomobject]@{
                result = ($json | ConvertFrom-Json); code = $code; pid = $env:CMA_TEST_PID
                calls = @(Get-Content -LiteralPath $callLog).Count
                alive = ($null -ne $proc -and $null -ne (Get-Process -Id $proc.Id -ErrorAction SilentlyContinue))
            }
        } finally {
            if ($null -ne $proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
        }
    }
    $case = Invoke-QuitCase -KillOn 1
    if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.retried -or $case.result.reason -ne 'exited' -or
        $case.calls -ne 1 -or [string]$case.result.pid -ne $case.pid -or $case.result.clientDisposition -ne 'closed') {
        throw "quit (exits on first client.quit) gave an unexpected result: $($case.result | ConvertTo-Json -Compress)"
    }
    $case = Invoke-QuitCase -KillOn 2
    if ($case.code -ne 0 -or -not $case.result.exited -or -not $case.result.retried -or
        $case.result.reason -ne 'exited_after_retry' -or $case.calls -ne 2) {
        throw "quit (exits after retry) gave an unexpected result: $($case.result | ConvertTo-Json -Compress)"
    }
    # Stuck process whose bridge answers but never exits: retried once, reported, never killed.
    $case = Invoke-QuitCase -KillOn 99
    if ($case.code -ne 1 -or $case.result.exited -or -not $case.result.retried -or $case.calls -ne 2 -or
        $case.result.reason -ne 'still_running_after_retry' -or -not $case.alive -or
        $null -ne $case.result.PSObject.Properties['clientDisposition'] -or (Test-Path -LiteralPath $windowLog)) {
        throw "quit (stuck process) must retry once, report it and never kill it: $($case.result | ConvertTo-Json -Compress)"
    }
    # No bridge (client.quit throws): the confirmed game process gets a normal main-window close, nothing else.
    $env:CMA_TEST_WC_KILL = '1'
    $case = Invoke-QuitCase -KillOn 99 -Throw '1'
    if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.reason -ne 'window_closed_no_bridge' -or $case.calls -ne 1 -or
        $case.result.clientDisposition -ne 'closed' -or $case.result.bridge -ne 'unreachable' -or
        @(Get-Content -LiteralPath $windowLog).Count -ne 1 -or (Get-Content -LiteralPath $windowLog) -ne "close $($case.pid)") {
        throw "quit with no bridge must close the main window of the confirmed process: $($case.result | ConvertTo-Json -Compress)"
    }
    # Regression: on short timeouts (<= 3s), pre-close grace wait must leave post-window-close exit polling budget.
    # Uses a marker file watched by the stand-in game process so no extra process spawn eats the timed window.
    $markerPath = Join-Path $stubs 'windowclose-marker.txt'
    Remove-Item -LiteralPath $markerPath -ErrorAction SilentlyContinue
    $env:CMA_TEST_WC_KILL = '1'
    $env:CMA_TEST_WC_MARKER = $markerPath
    $env:CMA_TEST_WC_DELAY_MS = '300'
    try {
        $case = Invoke-QuitCase -KillOn 99 -Throw '1' -Timeout 3 -ExitMarker $markerPath -ExitDelayMs 300
        if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.reason -ne 'window_closed_no_bridge' -or $case.calls -ne 1 -or
            $case.result.clientDisposition -ne 'closed' -or $case.result.bridge -ne 'unreachable' -or
            @(Get-Content -LiteralPath $windowLog).Count -ne 1 -or (Get-Content -LiteralPath $windowLog) -ne "close $($case.pid)") {
            throw "quit with no bridge and delayed window close must wait for exit on short timeout: $($case.result | ConvertTo-Json -Compress)"
        }
    } finally {
        Remove-Item Env:CMA_TEST_WC_MARKER, Env:CMA_TEST_WC_DELAY_MS -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $markerPath -ErrorAction SilentlyContinue
    }
    # The window close is sent but the process stays: exit 1 and the PID is reported, still not killed.
    $env:CMA_TEST_WC_KILL = '0'
    $case = Invoke-QuitCase -KillOn 99 -Throw '1'
    if ($case.code -ne 1 -or $case.result.exited -or $case.result.reason -ne 'still_running_after_window_close' -or
        [string]$case.result.pid -ne $case.pid -or -not $case.alive -or $null -ne $case.result.PSObject.Properties['clientDisposition']) {
        throw "quit with no bridge and a window that stays open must exit 1 with the PID, never killing it: $($case.result | ConvertTo-Json -Compress)"
    }
    # No window to close (or no graceful close on this platform): exit 1 with the PID.
    $env:CMA_TEST_WC_REQUESTED = '0'
    $case = Invoke-QuitCase -KillOn 99 -Throw '1'
    if ($case.code -ne 1 -or $case.result.exited -or $case.result.reason -ne 'no_bridge_window_close_unavailable' -or
        [string]$case.result.pid -ne $case.pid -or -not $case.alive) {
        throw "quit with no bridge and no closable window must report the PID and exit 1: $($case.result | ConvertTo-Json -Compress)"
    }
    $env:CMA_TEST_WC_REQUESTED = '1'
    $case = Invoke-QuitCase -KillOn 1 -Running $false
    if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.reason -ne 'already_closed' -or
        $null -ne $case.result.pid -or $case.calls -ne 0) {
        throw "quit (not running) must report already_closed without sending anything: $($case.result | ConvertTo-Json -Compress)"
    }
    # Reused PID: a live process whose name is not the game's (default pattern) is not "the game running".
    $env:CMA_TEST_CALLS = $callLog
    New-Item -ItemType File -Path $callLog -Force | Out-Null
    $stand = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    try {
        $env:CMA_TEST_PID = [string]$stand.Id; $env:CMA_TEST_KILL_ON = '99'; $env:CMA_TEST_THROW = '0'
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime `
            -ResolveScript $resolveStub -AgentScript $agentStub
        $reused = $json | ConvertFrom-Json
        if ($LASTEXITCODE -ne 0 -or $reused.reason -ne 'already_closed' -or @(Get-Content -LiteralPath $callLog).Count -ne 0) {
            throw "quit must not treat a recycled PID of a non-game process as the game: $json"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }

    # Identity-bound quit: -ExpectedProcessId / -ExpectedProcessStartTimeUtc must refuse mismatched PID or start time,
    # refuse retrying against a replacement client, and quit cleanly when PID + start time match.
    $standA = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    $standB = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    try {
        Start-Sleep -Milliseconds 300
        $standAStartUtc = (Get-Process -Id $standA.Id).StartTime.ToUniversalTime().ToString('o')
        $standBStartUtc = (Get-Process -Id $standB.Id).StartTime.ToUniversalTime().ToString('o')

        # 1) Wrong ExpectedProcessId -> refuses client.quit and window close, exits 1
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $env:CMA_TEST_PID = [string]$standB.Id; $env:CMA_TEST_KILL_ON = '1'; $env:CMA_TEST_THROW = '0'
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 2 `
            -ExpectedProcessId $standA.Id -ExpectedProcessStartTimeUtc $standAStartUtc `
            -ResolveScript $resolveStub -AgentScript $agentStub -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $mismatch = $json | ConvertFrom-Json
        if ($code -ne 1 -or $mismatch.exited -or $mismatch.reason -ne 'process_identity_mismatch' -or
            @(Get-Content -LiteralPath $callLog).Count -ne 0 -or (Test-Path -LiteralPath $windowLog) -or
            -not (Get-Process -Id $standB.Id -ErrorAction SilentlyContinue)) {
            throw "quit must refuse mismatched ExpectedProcessId without sending client.quit: $json"
        }

        # 2) Same PID but wrong ExpectedProcessStartTimeUtc -> refuses client.quit, exits 1
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 2 `
            -ExpectedProcessId $standB.Id -ExpectedProcessStartTimeUtc '2020-01-01T00:00:00.0000000Z' `
            -ResolveScript $resolveStub -AgentScript $agentStub -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $startMismatch = $json | ConvertFrom-Json
        if ($code -ne 1 -or $startMismatch.exited -or $startMismatch.reason -ne 'process_identity_mismatch' -or
            @(Get-Content -LiteralPath $callLog).Count -ne 0 -or
            -not (Get-Process -Id $standB.Id -ErrorAction SilentlyContinue)) {
            throw "quit must refuse mismatched ExpectedProcessStartTimeUtc without sending client.quit: $json"
        }

        # 3) Replacement client appears before retry -> must NOT send retry client.quit to the replacement
        $pidFile = Join-Path $stubs 'current-pid.txt'
        Set-Content -LiteralPath $pidFile -Value ([string]$standA.Id) -Encoding utf8NoBOM
        $swapResolve = Join-Path $stubs 'resolve-swap.ps1'
        Set-Content -LiteralPath $swapResolve -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $Instance, $PrismRoot, $PrismLauncher)
$id = [int](Get-Content -LiteralPath $env:CMA_TEST_PIDFILE -Raw).Trim()
[ordered]@{ instance = [ordered]@{ name = 'Quit Test'; instanceId = 'quit-test'; running = ($id -gt 0); processId = $id } } | ConvertTo-Json
'@
        $swapAgent = Join-Path $stubs 'agent-swap.ps1'
        Set-Content -LiteralPath $swapAgent -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $InstanceName, $Action, $ArgumentsJson, $PrismRoot)
Add-Content -LiteralPath $env:CMA_TEST_CALLS -Value "$Operation $InstanceName $Action"
Set-Content -LiteralPath $env:CMA_TEST_PIDFILE -Value $env:CMA_TEST_NEXT_PID -Encoding utf8NoBOM
'{}'
'@
        $env:CMA_TEST_PIDFILE = $pidFile
        $env:CMA_TEST_NEXT_PID = [string]$standB.Id
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 1 `
            -ExpectedProcessId $standA.Id -ExpectedProcessStartTimeUtc $standAStartUtc `
            -ResolveScript $swapResolve -AgentScript $swapAgent -GameProcessPattern '^pwsh$'
        $code = $LASTEXITCODE
        $replaced = $json | ConvertFrom-Json
        if ($code -ne 1 -or $replaced.exited -or $replaced.retried -or $replaced.reason -ne 'process_replaced_before_retry' -or
            @(Get-Content -LiteralPath $callLog).Count -ne 1 -or
            -not (Get-Process -Id $standB.Id -ErrorAction SilentlyContinue)) {
            throw "quit must refuse retry when a replacement process appears before retry: $json"
        }

        # 4) Identity-aware agent script receives -ExpectedProcessId/-ExpectedProcessStartTimeUtc and a
        #    changed-session rejection stops quit WITHOUT falling back to window close.
        $idAgentLog = Join-Path $stubs 'id-agent.log'
        $idAgent = Join-Path $stubs 'agent-identity-guard.ps1'
        Set-Content -LiteralPath $idAgent -Encoding utf8NoBOM -Value @'
param(
    [Parameter(Position = 0)]$Operation,
    $InstanceName,
    $Action,
    $ArgumentsJson,
    $PrismRoot,
    [int]$ExpectedProcessId = 0,
    [string]$ExpectedProcessStartTimeUtc = ''
)
Set-Content -LiteralPath $env:CMA_TEST_ID_AGENT_LOG -Value "$ExpectedProcessId|$ExpectedProcessStartTimeUtc" -Encoding utf8NoBOM
throw "CMA client session changed before action '$Action' (registry PID=99999, expected PID=$ExpectedProcessId); refusing to dispatch to changed client session."
'@
        $env:CMA_TEST_ID_AGENT_LOG = $idAgentLog
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        $env:CMA_TEST_PID = [string]$standB.Id; $env:CMA_TEST_KILL_ON = '1'; $env:CMA_TEST_THROW = '0'
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 2 `
            -ExpectedProcessId $standB.Id -ExpectedProcessStartTimeUtc $standBStartUtc `
            -ResolveScript $resolveStub -AgentScript $idAgent -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $sessionChanged = $json | ConvertFrom-Json
        $capturedIdArgs = if (Test-Path -LiteralPath $idAgentLog -PathType Leaf) { (Get-Content -LiteralPath $idAgentLog -Raw).Trim() } else { '' }
        if ($code -ne 1 -or $sessionChanged.exited -or $sessionChanged.reason -ne 'process_identity_mismatch' -or
            (Test-Path -LiteralPath $windowLog) -or $capturedIdArgs -ne "$($standB.Id)|$standBStartUtc" -or
            -not (Get-Process -Id $standB.Id -ErrorAction SilentlyContinue)) {
            throw "quit must pass verified identity to cma-agent.ps1 and stop on changed-session error without closing windows: $json (args=$capturedIdArgs)"
        }

        # 5) Direct Resolve-CmaInstanceBridge and Assert-CmaExpectedBridgeSession guards reject changed client PIDs
        . (Join-Path $repository 'scripts/cma-instance-bridge.ps1')
        $savedRuntimeRoot = $env:CMA_RUNTIME_ROOT
        $savedPattern = $env:CMA_GAME_PROCESS_PATTERN
        $env:CMA_RUNTIME_ROOT = Join-Path $workspace 'isolated-bridge-runtime'
        $env:CMA_GAME_PROCESS_PATTERN = '^pwsh$'
        $bridgeGameRoot = Join-Path $instances 'cma-test-id/.minecraft'
        $regPathBridge = Get-CmaRuntimeRegistryPath -GameRoot $bridgeGameRoot
        New-Item -ItemType Directory -Path (Split-Path -Parent $regPathBridge) -Force | Out-Null
        @{
            gameRoot         = [System.IO.Path]::GetFullPath($bridgeGameRoot)
            processId        = $standB.Id
            processStartedAt = $standBStartUtc
            updatedAt        = [DateTime]::UtcNow.ToString('o')
            bridge           = @{ address = '127.0.0.1:49999' }
        } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $regPathBridge -Encoding utf8NoBOM
        $bridgeRejected = $false
        $bridgeErr = ''
        $assertRejected = $false
        try {
            # (5a) Wrong expected PID at Resolve-CmaInstanceBridge -> throws before returning URL/token
            try {
                $null = Resolve-CmaInstanceBridge -InstanceName 'cma-test-id' -PrismRoot $prismRoot `
                    -ExpectedProcessId $standA.Id -ExpectedProcessStartTimeUtc $standAStartUtc
            } catch {
                $bridgeErr = $_.Exception.Message
                if ($bridgeErr -match 'refusing to dispatch to changed client session') {
                    $bridgeRejected = $true
                }
            }
            # (5b) Matching resolve succeeds, then registry swaps to standA -> Assert-CmaExpectedBridgeSession rejects dispatch
            $resolvedBridge = Resolve-CmaInstanceBridge -InstanceName 'cma-test-id' -PrismRoot $prismRoot `
                -ExpectedProcessId $standB.Id -ExpectedProcessStartTimeUtc $standBStartUtc
            @{
                gameRoot         = [System.IO.Path]::GetFullPath($bridgeGameRoot)
                processId        = $standA.Id
                processStartedAt = $standAStartUtc
                updatedAt        = [DateTime]::UtcNow.ToString('o')
                bridge           = @{ address = '127.0.0.1:49999' }
            } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $regPathBridge -Encoding utf8NoBOM
            try {
                Assert-CmaExpectedBridgeSession -Bridge $resolvedBridge -ExpectedProcessId $standB.Id -ExpectedProcessStartTimeUtc $standBStartUtc -Context 'action client.quit'
            } catch {
                if ($_.Exception.Message -match 'refusing to dispatch to changed client session') {
                    $assertRejected = $true
                }
            }
        } finally {
            $env:CMA_GAME_PROCESS_PATTERN = $savedPattern
            $env:CMA_RUNTIME_ROOT = $savedRuntimeRoot
            Remove-Item -LiteralPath $regPathBridge -Force -ErrorAction SilentlyContinue
        }
        if (-not $bridgeRejected) {
            throw "Resolve-CmaInstanceBridge must reject a changed client session PID before returning bridge URL/token (err=$bridgeErr)."
        }
        if (-not $assertRejected) {
            throw 'Assert-CmaExpectedBridgeSession must reject dispatch when bridge-instance.json changes after resolution.'
        }

        # 6) Exact matching ExpectedProcessId + ExpectedProcessStartTimeUtc -> quits cleanly
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $env:CMA_TEST_PID = [string]$standB.Id; $env:CMA_TEST_KILL_ON = '1'; $env:CMA_TEST_THROW = '0'
        $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 5 `
            -ExpectedProcessId $standB.Id -ExpectedProcessStartTimeUtc $standBStartUtc `
            -ResolveScript $resolveStub -AgentScript $agentStub -GameProcessPattern '^pwsh$'
        $code = $LASTEXITCODE
        $matched = $json | ConvertFrom-Json
        if ($code -ne 0 -or -not $matched.exited -or $matched.reason -ne 'exited' -or @(Get-Content -LiteralPath $callLog).Count -ne 1) {
            throw "quit must succeed when ExpectedProcessId and ExpectedProcessStartTimeUtc match: $json"
        }
    } finally {
        Stop-Process -Id $standA.Id -Force -ErrorAction SilentlyContinue
        Stop-Process -Id $standB.Id -Force -ErrorAction SilentlyContinue
    }

    # Game identity by --gameDir: a client that crashed BEFORE the bridge started (resolver reports it not running because
    # the registry is old) is still the game when its command line names the instance's game root.
    $standIn = Join-Path $stubs 'standin.ps1'
    Set-Content -LiteralPath $standIn -Encoding utf8NoBOM -Value 'Start-Sleep 120'
    function Start-StandIn([string[]]$ExtraArguments) {
        return Start-Process -FilePath $hostExecutable -ArgumentList (@('-NoProfile', '-File', ('"' + $standIn + '"')) + $ExtraArguments) -PassThru @hidden
    }
    $roots = Join-Path $workspace 'roots'
    $resolveRoots = Join-Path $stubs 'resolve-roots.ps1'
    Set-Content -LiteralPath $resolveRoots -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $Instance, $PrismRoot, $PrismLauncher)
[ordered]@{ instance = [ordered]@{ name = $Instance; instanceId = "id-$Instance"; running = $false; processId = 0; gameRoot = (Join-Path $env:CMA_TEST_ROOTS $Instance)
    cmaRuntime = [ordered]@{ processId = 0; updatedAt = '2020-01-01T00:00:00Z' } } } | ConvertTo-Json -Depth 4
'@
    $crashRoot = Join-Path $roots 'CrashedClient'
    New-Item -ItemType Directory -Path (Join-Path $crashRoot 'mods') -Force | Out-Null
    $env:CMA_TEST_ROOTS = $roots
    $env:CMA_TEST_WC_KILL = '1'
    $stand = Start-StandIn @('--gameDir', ('"' + $crashRoot + '"'), '--username', 'Dev')
    try {
        Start-Sleep -Milliseconds 800
        $env:CMA_TEST_CALLS = $callLog; $env:CMA_TEST_THROW = '1'; $env:CMA_TEST_PID = [string]$stand.Id
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $json = & $script quit -Instance 'CrashedClient' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 5 `
            -ResolveScript $resolveRoots -AgentScript $agentStub -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $crashed = $json | ConvertFrom-Json
        if ($code -ne 0 -or $crashed.reason -ne 'window_closed_no_bridge' -or $crashed.processMatch -ne 'gameDir' -or [string]$crashed.pid -ne [string]$stand.Id) {
            throw "quit must find a no-bridge client by its --gameDir and close its window: $json"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }
    # The same stand-in is refused by install-mod while it runs, even though the resolver reported "not running".
    $env:CMA_TEST_WC_KILL = '0'
    $stand = Start-StandIn @('--gameDir', ('"' + $crashRoot + '"'))
    try {
        Start-Sleep -Milliseconds 800
        $env:CMA_TEST_RUNNING = ''
        $guardJar = Join-Path $workspace 'guard-mod-1.0.jar'
        Set-Content -LiteralPath $guardJar -Value 'guard'
        $json = & $script install-mod -Instance 'CrashedClient' -Jar $guardJar -PrismRoot $prismRoot -RuntimeDirectory $runtime `
            -ResolveScript $resolveRoots -AgentScript $agentStub -GameProcessPattern '^pwsh$'
        $refused = ($json -join "`n") | ConvertFrom-Json
        if ($LASTEXITCODE -ne 1 -or $refused.instances[0].error -notmatch 'is running' -or (Test-Path -LiteralPath (Join-Path $crashRoot 'mods/guard-mod-1.0.jar'))) {
            throw "install-mod must refuse a no-bridge client identified by --gameDir: $json"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }
    # Other programs that mention the folder (a Gradle test JVM) or another instance's --gameDir are not the game.
    $other = Join-Path $roots 'SomeoneElse'
    $stand = Start-StandIn @(('-Dtest.modsDir="' + (Join-Path $crashRoot 'mods') + '"'), '--gameDir', ('"' + $other + '"'))
    try {
        Start-Sleep -Milliseconds 800
        $json = & $script quit -Instance 'CrashedClient' -PrismRoot $prismRoot -RuntimeDirectory $runtime -TimeoutSec 5 `
            -ResolveScript $resolveRoots -AgentScript $agentStub -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        if ($LASTEXITCODE -ne 0 -or ($json | ConvertFrom-Json).reason -ne 'already_closed') {
            throw "A process that only mentions the mods folder or names another game root must not count as the game: $json"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }
    # Wedged TCP socket hang test: accept-without-reply using REAL cma-agent.ps1 and cma-cli.ps1 (no -AgentScript stub).
    $wedgedListener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $wedgedListener.Start()
    $wedgedPort = ([System.Net.IPEndPoint]$wedgedListener.LocalEndpoint).Port
    $wedgedRunspace = [powershell]::Create()
    $null = $wedgedRunspace.AddScript({
        param($Listener, $Sockets)
        while ($true) {
            try {
                $s = $Listener.AcceptSocket()
                $Sockets.Add($s)
            } catch { break }
        }
    }).AddArgument($wedgedListener).AddArgument(($wedgedSockets = [System.Collections.Generic.List[System.Net.Sockets.Socket]]::new()))
    $null = $wedgedRunspace.BeginInvoke()
    $wedgedInstDir = Join-Path $instances 'wedged-tcp-test'
    $wedgedGameRoot = Join-Path $wedgedInstDir '.minecraft'
    New-Item -ItemType Directory -Path (Join-Path $wedgedGameRoot 'config/cma') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $wedgedInstDir 'instance.cfg') -Value "[General]`nname=Wedged TCP Test`n" -Encoding utf8NoBOM
    Set-Content -LiteralPath (Join-Path $wedgedInstDir 'mmc-pack.json') -Value (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5) -Encoding utf8NoBOM
    Set-Content -LiteralPath (Join-Path $wedgedGameRoot 'config/cma/bridge-token.txt') -Value ('B' * 43) -NoNewline -Encoding utf8NoBOM
    $wedgedStand = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    $savedWedgedRuntimeRoot = $env:CMA_RUNTIME_ROOT
    $savedWedgedPattern = $env:CMA_GAME_PROCESS_PATTERN
    $savedWedgedCache = $env:CMA_CODEX_WORKSPACES_ROOT
    $wedgedRuntimeRoot = Join-Path $workspace 'wedged-runtime'
    $env:CMA_RUNTIME_ROOT = $wedgedRuntimeRoot
    $env:CMA_CODEX_WORKSPACES_ROOT = Join-Path $workspace 'wedged-workspaces'
    $env:CMA_GAME_PROCESS_PATTERN = '^pwsh$'
    try {
        Start-Sleep -Milliseconds 300
        . (Join-Path $repository 'scripts/cma-runtime-paths.ps1')
        $wedgedRegPath = Get-CmaRuntimeRegistryPath -GameRoot $wedgedGameRoot
        New-Item -ItemType Directory -Path (Split-Path -Parent $wedgedRegPath) -Force | Out-Null
        $wedgedStartUtc = (Get-Process -Id $wedgedStand.Id).StartTime.ToUniversalTime().ToString('o')
        @{
            gameRoot         = [System.IO.Path]::GetFullPath($wedgedGameRoot)
            processId        = $wedgedStand.Id
            processStartedAt = $wedgedStartUtc
            updatedAt        = [DateTime]::UtcNow.ToString('o')
            processActive    = $true
            lifecyclePhase   = 'in_world'
            windowFocused    = $false
            control          = @{ controlling = $false; activeAction = '' }
            bridge           = @{ address = "127.0.0.1:$wedgedPort" }
        } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $wedgedRegPath -Encoding utf8NoBOM
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $json = & $script quit -Instance 'wedged-tcp-test' -PrismRoot $prismRoot -RuntimeDirectory $runtime `
            -TimeoutSec 3 -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $sw.Stop()
        $wedgedResult = ($json -join "`n") | ConvertFrom-Json
        $wedgedAlive = $null -ne (Get-Process -Id $wedgedStand.Id -ErrorAction SilentlyContinue)
        if ($sw.Elapsed.TotalSeconds -ge 8.0) {
            throw "quit against wedged TCP socket exceeded 8s budget (elapsed=$($sw.Elapsed.TotalSeconds)s): $json"
        }
        if ($code -ne 1 -or $wedgedResult.exited -or [int]$wedgedResult.pid -ne $wedgedStand.Id -or -not $wedgedAlive) {
            throw "quit against wedged TCP socket must exit 1 with exited=false and leave stand-in alive (code=$code, alive=$wedgedAlive): $json"
        }
    } finally {
        $env:CMA_RUNTIME_ROOT = $savedWedgedRuntimeRoot
        $env:CMA_GAME_PROCESS_PATTERN = $savedWedgedPattern
        $env:CMA_CODEX_WORKSPACES_ROOT = $savedWedgedCache
        try { $wedgedListener.Stop() } catch { }
        foreach ($s in $wedgedSockets) { try { $s.Close(); $s.Dispose() } catch { } }
        try { $wedgedRunspace.Stop() } catch { }
        $wedgedRunspace.Dispose()
        Stop-Process -Id $wedgedStand.Id -Force -ErrorAction SilentlyContinue
    }
    # Heavy-pack client.quit (>5s world save) with -TimeoutSec 20: must NOT prematurely /cancel at 5s or fall back to WM_CLOSE.
    $slowPort = Get-Random -Minimum 49152 -Maximum 60000
    $slowState = [hashtable]::Synchronized(@{
        port = $slowPort; token = ('C' * 43); ready = $false; listener = $null
        cancelCount = 0; submitTicks = 0; submittedAt = $null; standPid = 0
    })
    $slowRunspace = [powershell]::Create()
    $null = $slowRunspace.AddScript({
        param($State)
        $listener = [System.Net.HttpListener]::new()
        $listener.Prefixes.Add("http://127.0.0.1:$($State.port)/")
        $listener.Start()
        $State.listener = $listener
        $State.ready = $true
        function Send-Json($ctx, [int]$status, $obj) {
            $bytes = [Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Depth 10 -Compress))
            $ctx.Response.StatusCode = $status
            $ctx.Response.ContentType = 'application/json'
            $ctx.Response.ContentLength64 = $bytes.Length
            $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
            $ctx.Response.Close()
        }
        while ($listener.IsListening) {
            try { $ctx = $listener.GetContext() } catch { break }
            $path = $ctx.Request.Url.AbsolutePath
            if ($ctx.Request.HttpMethod -eq 'POST' -and $path -eq '/v1/actions') {
                $reader = [IO.StreamReader]::new($ctx.Request.InputStream, [Text.Encoding]::UTF8)
                $body = $reader.ReadToEnd() | ConvertFrom-Json
                $State.submitTicks = [int]$body.timeoutTicks
                $State.submittedAt = [DateTimeOffset]::UtcNow
                Send-Json $ctx 200 @{ protocolVersion = 1; requestId = $body.requestId; status = 'QUEUED' }
            } elseif ($ctx.Request.HttpMethod -eq 'POST' -and $path -match '/cancel$') {
                $State.cancelCount++
                Send-Json $ctx 200 @{ cancelled = $true }
            } elseif ($ctx.Request.HttpMethod -eq 'GET' -and $path -match '^/v1/requests/([0-9a-fA-F-]+)$') {
                $elapsed = if ($null -ne $State.submittedAt) { ([DateTimeOffset]::UtcNow - $State.submittedAt).TotalSeconds } else { 0 }
                if ($elapsed -lt 6.0) {
                    $waitLeft = [int][Math]::Max(50, [Math]::Min(6100 - ($elapsed * 1000), 6100))
                    Start-Sleep -Milliseconds $waitLeft
                }
                if ($State.standPid -gt 0) {
                    Stop-Process -Id $State.standPid -Force -ErrorAction SilentlyContinue
                }
                Send-Json $ctx 200 @{ result = @{ status = 'SUCCEEDED'; message = 'saved'; data = @{} } }
            } else {
                Send-Json $ctx 404 @{ error = 'not found' }
            }
        }
    }).AddArgument($slowState)
    $null = $slowRunspace.BeginInvoke()
    $slowWaitDeadline = [DateTime]::UtcNow.AddSeconds(10)
    while (-not $slowState.ready -and [DateTime]::UtcNow -lt $slowWaitDeadline) { Start-Sleep -Milliseconds 50 }
    if (-not $slowState.ready) { throw 'Slow fake bridge did not start.' }
    $slowInstDir = Join-Path $instances 'slow-save-test'
    $slowGameRoot = Join-Path $slowInstDir '.minecraft'
    New-Item -ItemType Directory -Path (Join-Path $slowGameRoot 'config/cma') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $slowInstDir 'instance.cfg') -Value "[General]`nname=Slow Save Test`n" -Encoding utf8NoBOM
    Set-Content -LiteralPath (Join-Path $slowInstDir 'mmc-pack.json') -Value (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5) -Encoding utf8NoBOM
    Set-Content -LiteralPath (Join-Path $slowGameRoot 'config/cma/bridge-token.txt') -Value $slowState.token -NoNewline -Encoding utf8NoBOM
    $slowStand = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    $slowState.standPid = $slowStand.Id
    $env:CMA_RUNTIME_ROOT = Join-Path $workspace 'slow-runtime'
    $env:CMA_CODEX_WORKSPACES_ROOT = Join-Path $workspace 'slow-workspaces'
    $env:CMA_GAME_PROCESS_PATTERN = '^pwsh$'
    try {
        Start-Sleep -Milliseconds 300
        $slowRegPath = Get-CmaRuntimeRegistryPath -GameRoot $slowGameRoot
        New-Item -ItemType Directory -Path (Split-Path -Parent $slowRegPath) -Force | Out-Null
        $slowStartUtc = (Get-Process -Id $slowStand.Id).StartTime.ToUniversalTime().ToString('o')
        @{
            gameRoot         = [System.IO.Path]::GetFullPath($slowGameRoot)
            processId        = $slowStand.Id
            processStartedAt = $slowStartUtc
            updatedAt        = [DateTime]::UtcNow.ToString('o')
            processActive    = $true
            lifecyclePhase   = 'in_world'
            windowFocused    = $false
            control          = @{ controlling = $false; activeAction = '' }
            bridge           = @{ address = "127.0.0.1:$slowPort" }
        } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $slowRegPath -Encoding utf8NoBOM
        Remove-Item -LiteralPath $windowLog -ErrorAction SilentlyContinue
        $json = & $script quit -Instance 'slow-save-test' -PrismRoot $prismRoot -RuntimeDirectory $runtime `
            -TimeoutSec 20 -GameProcessPattern '^pwsh$' -WindowCloseScript $windowStub
        $code = $LASTEXITCODE
        $slowResult = ($json -join "`n") | ConvertFrom-Json
        if ($code -ne 0 -or -not $slowResult.exited -or $slowResult.reason -ne 'exited' -or
            $slowState.cancelCount -ne 0 -or $slowState.submitTicks -lt 200 -or (Test-Path -LiteralPath $windowLog)) {
            throw "quit (>5s world save) must succeed without /cancel or WM_CLOSE (code=$code, cancels=$($slowState.cancelCount), ticks=$($slowState.submitTicks)): $json"
        }
    } finally {
        $env:CMA_RUNTIME_ROOT = $savedWedgedRuntimeRoot
        $env:CMA_GAME_PROCESS_PATTERN = $savedWedgedPattern
        $env:CMA_CODEX_WORKSPACES_ROOT = $savedWedgedCache
        try { $slowState.listener.Stop(); $slowState.listener.Close() } catch { }
        try { $slowRunspace.Stop() } catch { }
        $slowRunspace.Dispose()
        Stop-Process -Id $slowStand.Id -Force -ErrorAction SilentlyContinue
    }
    Write-Output 'CMA instance quit tests passed.'

    # install-mod / restart: per-instance resolver stub over temp game roots; running state from CMA_TEST_RUNNING ("name=pid;...").
    $roots = Join-Path $workspace 'roots'
    $resolveMulti = Join-Path $stubs 'resolve-multi.ps1'
    Set-Content -LiteralPath $resolveMulti -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $Instance, $PrismRoot, $PrismLauncher)
$pidValue = 0
foreach ($pair in ($env:CMA_TEST_RUNNING -split ';')) { if ($pair -like "$Instance=*") { $pidValue = [int]($pair -split '=')[1] } }
[ordered]@{ instance = [ordered]@{ name = $Instance; instanceId = "id-$Instance"; running = ($pidValue -gt 0); processId = $pidValue; gameRoot = (Join-Path $env:CMA_TEST_ROOTS $Instance) } } | ConvertTo-Json
'@
    $fastStub = Join-Path $stubs 'fast.ps1'
    $fastLog = Join-Path $stubs 'fast.txt'
    Set-Content -LiteralPath $fastStub -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $InstanceName, $PrismRoot, $PrismLauncher, $LaunchTimeoutSeconds, $WorldName, $WorldFolderId, $WorldIndex)
Add-Content -LiteralPath $env:CMA_TEST_FASTLOG -Value "$Operation $InstanceName $WorldName"
Add-Content -LiteralPath ($env:CMA_TEST_FASTLOG + '.selectors') -Value "name=$WorldName;folder=$WorldFolderId;index=$WorldIndex"
if ($env:CMA_TEST_FASTFAIL -eq '1') { throw 'world did not load' }
if ($env:CMA_TEST_FASTFAIL -eq '2') { throw 'Expected one exact world named "My Display Name"; found 0.' }
'{"status":"SUCCEEDED"}'
'@
    $env:CMA_TEST_ROOTS = $roots
    $env:CMA_TEST_FASTLOG = $fastLog
    $env:CMA_TEST_CALLS = $callLog
    $env:CMA_TEST_THROW = '0'
    function New-ModsFolder([string]$Name, [string[]]$Files) {
        $mods = Join-Path $roots "$Name/mods"
        New-Item -ItemType Directory -Path $mods -Force | Out-Null
        foreach ($f in $Files) { Set-Content -LiteralPath (Join-Path $mods $f) -Value "old $Name $f" }
        return $mods
    }
    function Invoke-Mod {
        param([string[]]$ScriptArgs)
        $env:CMA_TEST_FASTFAIL = '0'
        # Array splatting would pass "-Name" as a positional string, so fold "-Name value" pairs into a hashtable.
        $named = @{}
        for ($i = 1; $i -lt $ScriptArgs.Count; $i++) {
            $isSwitch = ($i + 1 -ge $ScriptArgs.Count) -or $ScriptArgs[$i + 1].StartsWith('-')
            $key = $ScriptArgs[$i].TrimStart('-')
            if ($isSwitch) { $named[$key] = [switch]$true } else { $i++; $named[$key] = $ScriptArgs[$i] }
        }
        $json = & $script $ScriptArgs[0] @named -PrismRoot $prismRoot -RuntimeDirectory $runtime -ResolveScript $resolveMulti `
            -AgentScript $agentStub -FastSessionScript $fastStub -GameProcessPattern '^pwsh$'
        return [pscustomobject]@{ code = $LASTEXITCODE; result = if ($json) { ($json -join "`n") | ConvertFrom-Json } else { $null } }
    }
    $devJar = Join-Path $workspace 'example_render_mod.0.5.0-dev.jar'   # dev build, hash is in no allow-list
    Set-Content -LiteralPath $devJar -Value 'new dev build'
    $devHash = (Get-FileHash -LiteralPath $devJar -Algorithm SHA256).Hash.ToLowerInvariant()
    $env:CMA_TEST_RUNNING = ''
    $modsA = New-ModsFolder 'IA' @('example_render_mod.0.4.0.jar', 'example_render_mod-extra-1.0.jar', 'other-1.2.jar')
    $modsB = New-ModsFolder 'IB' @('example_render_mod.0.3.0.jar.disabled')
    $dry = Invoke-Mod @('install-mod', '-Instance', 'IA', '-Jar', $devJar, '-DryRun')
    if ($dry.code -ne 0 -or -not $dry.result.dryRun -or -not $dry.result.instances[0].dryRun -or
        @($dry.result.instances[0].replaced) -notcontains 'example_render_mod.0.4.0.jar' -or
        -not (Test-Path -LiteralPath (Join-Path $modsA 'example_render_mod.0.4.0.jar')) -or
        (Test-Path -LiteralPath (Join-Path $modsA (Split-Path $devJar -Leaf))) -or
        (Test-Path -LiteralPath (Join-Path $modsA '.cma-backups'))) {
        throw "install-mod -DryRun must report the plan without moving, copying or backing up anything: $($dry.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IA,IB', '-Jar', $devJar, '-Json')
    $ia = $run.result.instances[0]; $ib = $run.result.instances[1]
    if ($run.code -ne 0 -or -not $run.result.ok -or $ia.sha256 -ne $devHash -or $ib.sha256 -ne $devHash -or
        @($ia.replaced).Count -ne 1 -or $ia.replaced[0] -ne 'example_render_mod.0.4.0.jar' -or
        @($ib.replaced).Count -ne 1 -or $ib.replaced[0] -ne 'example_render_mod.0.3.0.jar.disabled') {
        throw "install-mod multi-instance/dev build gave an unexpected result: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    if ((Get-FileHash -LiteralPath (Join-Path $modsA (Split-Path $devJar -Leaf))).Hash.ToLowerInvariant() -ne $devHash -or
        -not (Test-Path -LiteralPath (Join-Path $ia.backup 'example_render_mod.0.4.0.jar')) -or
        (Test-Path -LiteralPath (Join-Path $modsA 'example_render_mod.0.4.0.jar')) -or
        -not (Test-Path -LiteralPath (Join-Path $modsA 'example_render_mod-extra-1.0.jar')) -or
        -not (Test-Path -LiteralPath (Join-Path $modsA 'other-1.2.jar')) -or
        -not (Test-Path -LiteralPath (Join-Path $ib.backup 'example_render_mod.0.3.0.jar.disabled'))) {
        throw 'install-mod must back up (not delete) the old jar, leave unrelated mods alone and install the new jar.'
    }
    # Refuses while the instance's game process is running (live stand-in); other instances still install.
    $modsC = New-ModsFolder 'IC' @('example_render_mod.0.1.0.jar')
    $modsD = New-ModsFolder 'ID' @('example_render_mod.0.1.0.jar')
    $stand = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    try {
        $env:CMA_TEST_RUNNING = "IC=$($stand.Id)"
        $run = Invoke-Mod @('install-mod', '-Instance', 'IC,ID', '-Jar', $devJar)
        if ($run.code -ne 1 -or $run.result.instances[0].ok -or $run.result.instances[0].error -notmatch 'running' -or -not $run.result.instances[1].ok -or
            -not (Test-Path -LiteralPath (Join-Path $modsC 'example_render_mod.0.1.0.jar')) -or
            (Test-Path -LiteralPath (Join-Path $modsC (Split-Path $devJar -Leaf)))) {
            throw "install-mod must refuse a running instance, untouched, with exit 1: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
        }
        # restart: quit cannot stop it (agent never kills it) -> exit 1, nothing installed or launched.
        Remove-Item -LiteralPath $fastLog -ErrorAction SilentlyContinue
        $env:CMA_TEST_PID = [string]$stand.Id; $env:CMA_TEST_KILL_ON = '99'
        $run = Invoke-Mod @('restart', '-Instance', 'IC', '-World', 'W1', '-Jar', $devJar, '-TimeoutSec', '1')
        if ($run.code -ne 1 -or $run.result.failedPhase -ne 'quit' -or $null -ne $run.result.phases.PSObject.Properties['install'] -or
            (Test-Path -LiteralPath $fastLog) -or (Test-Path -LiteralPath (Join-Path $modsC (Split-Path $devJar -Leaf)))) {
            throw "restart must stop at a failed quit without installing or launching: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }
    # Ambiguous -Match (two different mods) is refused and changes nothing.
    $env:CMA_TEST_RUNNING = ''
    $run = Invoke-Mod @('install-mod', '-Instance', 'IA', '-Jar', $devJar, '-Match', '*-*.jar')
    if ($run.code -ne 1 -or $run.result.instances[0].error -notmatch 'more than one mod' -or
        -not (Test-Path -LiteralPath (Join-Path $modsA 'other-1.2.jar'))) {
        throw "install-mod must refuse an ambiguous -Match: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # Bad input -> exit 2.
    $run = Invoke-Mod @('install-mod', '-Instance', 'IA', '-Jar', (Join-Path $workspace 'missing.jar'))
    if ($run.code -ne 2) { throw "install-mod with a missing jar must exit 2, got $($run.code)." }
    $run = Invoke-Mod @('restart', '-Instance', 'IA')
    if ($run.code -ne 2) { throw "restart without -World must exit 2, got $($run.code)." }
    # Idempotency (Issue #6):
    # 1) Exact SHA match at exact enabled destination -> no backup dir, no copy, unchanged mtime.
    $destA = Join-Path $modsA (Split-Path $devJar -Leaf)
    $backupsBefore = @(Get-ChildItem -LiteralPath (Join-Path $modsA '.cma-backups') -Directory -ErrorAction SilentlyContinue).Count
    $mtimeBefore = (Get-Item -LiteralPath $destA).LastWriteTimeUtc
    Start-Sleep -Milliseconds 30
    $noopRun = Invoke-Mod @('install-mod', '-Instance', 'IA', '-Jar', $devJar)
    $noopItem = $noopRun.result.instances[0]
    $backupsAfter = @(Get-ChildItem -LiteralPath (Join-Path $modsA '.cma-backups') -Directory -ErrorAction SilentlyContinue).Count
    $mtimeAfter = (Get-Item -LiteralPath $destA).LastWriteTimeUtc
    if ($noopRun.code -ne 0 -or -not $noopItem.ok -or -not $noopItem.alreadyInstalled -or $noopItem.backedUp -or
        $noopItem.backup -ne '' -or @($noopItem.replaced).Count -ne 0 -or $noopItem.sha256 -ne $devHash -or
        $backupsAfter -ne $backupsBefore -or $mtimeAfter -ne $mtimeBefore) {
        throw "install-mod repeat install must be a zero-backup, zero-copy no-op: $($noopRun.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # 2) Duplicate JARs (exact match + stale older jar) -> full backup & collapse to single enabled jar.
    $modsDup = New-ModsFolder 'IDUP' @()
    Copy-Item -LiteralPath $devJar -Destination (Join-Path $modsDup (Split-Path $devJar -Leaf)) -Force
    Set-Content -LiteralPath (Join-Path $modsDup 'example_render_mod.0.4.0.jar') -Value 'stale duplicate'
    $dupRun = Invoke-Mod @('install-mod', '-Instance', 'IDUP', '-Jar', $devJar)
    $dupItem = $dupRun.result.instances[0]
    $remainingDup = @(Get-ChildItem -LiteralPath $modsDup -File | Where-Object { $_.Name -match '\.jar(?:\.disabled)?$' })
    if ($dupRun.code -ne 0 -or -not $dupItem.ok -or $dupItem.alreadyInstalled -or -not $dupItem.backedUp -or
        @($dupItem.replaced).Count -ne 2 -or $remainingDup.Count -ne 1 -or $remainingDup[0].Name -ne (Split-Path $devJar -Leaf)) {
        throw "install-mod must back up and collapse duplicate JARs even when one matches SHA: $($dupRun.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # 3) Same SHA bytes under .jar.disabled -> backs up .disabled and installs enabled .jar.
    $modsDis = New-ModsFolder 'IDIS' @()
    $disabledName = (Split-Path $devJar -Leaf) + '.disabled'
    Copy-Item -LiteralPath $devJar -Destination (Join-Path $modsDis $disabledName) -Force
    $disRun = Invoke-Mod @('install-mod', '-Instance', 'IDIS', '-Jar', $devJar)
    $disItem = $disRun.result.instances[0]
    if ($disRun.code -ne 0 -or -not $disItem.ok -or $disItem.alreadyInstalled -or -not $disItem.backedUp -or
        (Test-Path -LiteralPath (Join-Path $modsDis $disabledName)) -or
        -not (Test-Path -LiteralPath (Join-Path $disItem.backup $disabledName)) -or
        -not (Test-Path -LiteralPath (Join-Path $modsDis (Split-Path $devJar -Leaf)))) {
        throw "install-mod must enable a .jar.disabled file even when SHA matches: $($disRun.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    Write-Output 'CMA instance install-mod tests passed.'

    # restart happy path with -Jar: already closed, installs, then fast-session ready -WorldName.
    $modsE = New-ModsFolder 'IE' @('example_render_mod.0.2.0.jar')
    Remove-Item -LiteralPath $fastLog -ErrorAction SilentlyContinue
    $run = Invoke-Mod @('restart', '-Instance', 'IE', '-World', 'My World', '-Jar', $devJar)
    if ($run.code -ne 0 -or -not $run.result.ok -or $run.result.phases.quit.reason -ne 'already_closed' -or
        $run.result.phases.install.sha256 -ne $devHash -or $run.result.phases.ready.status -ne 'SUCCEEDED' -or
        (Get-Content -LiteralPath $fastLog) -ne 'ready id-IE My World') {
        throw "restart (with -Jar) happy path failed: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # Without -Jar: no install phase. A failing ready is reported as the failed phase.
    Remove-Item -LiteralPath $fastLog -ErrorAction SilentlyContinue
    $run = Invoke-Mod @('restart', '-Instance', 'IE', '-World', 'W')
    if ($run.code -ne 0 -or $null -ne $run.result.phases.PSObject.Properties['install']) { throw 'restart without -Jar must skip install.' }
    $env:CMA_TEST_FASTFAIL = '1'
    $json = & $script restart -Instance IE -World W -PrismRoot $prismRoot -RuntimeDirectory $runtime -ResolveScript $resolveMulti `
        -AgentScript $agentStub -FastSessionScript $fastStub -GameProcessPattern '^pwsh$'
    $code = $LASTEXITCODE
    $failed = ($json -join "`n") | ConvertFrom-Json
    if ($code -ne 1 -or $failed.failedPhase -ne 'ready') { throw "restart must report a failed ready phase with exit 1: $json" }
    # restart world selectors: exactly one of -World, -WorldFolderId, -WorldIndex, passed through to fast-session ready.
    $selectorLog = $fastLog + '.selectors'
    foreach ($case in @(
            @{ args = @('-WorldFolderId', 'My_Folder_1'); expected = 'name=;folder=My_Folder_1;index=' },
            @{ args = @('-WorldIndex', '2'); expected = 'name=;folder=;index=2' },
            @{ args = @('-World', 'Named'); expected = 'name=Named;folder=;index=' })) {
        Remove-Item -LiteralPath $selectorLog -ErrorAction SilentlyContinue
        $run = Invoke-Mod (@('restart', '-Instance', 'IE') + $case.args)
        if ($run.code -ne 0 -or -not $run.result.ok -or (Get-Content -LiteralPath $selectorLog) -ne $case.expected) {
            throw "restart $($case.args -join ' ') must pass exactly that selector to ready: $($run.result | ConvertTo-Json -Depth 5 -Compress)"
        }
    }
    foreach ($bad in @(@('restart', '-Instance', 'IE'), @('restart', '-Instance', 'IE', '-World', 'A', '-WorldFolderId', 'B'),
            @('restart', '-Instance', 'IE', '-WorldFolderId', 'B', '-WorldIndex', '1'))) {
        $run = Invoke-Mod $bad
        if ($run.code -ne 2) { throw "restart ($($bad -join ' ')) needs exactly one world selector and must exit 2, got $($run.code)." }
    }
    $env:CMA_TEST_FASTFAIL = '2'
    $json = & $script restart -Instance IE -World 'My Display Name' -PrismRoot $prismRoot -RuntimeDirectory $runtime -ResolveScript $resolveMulti `
        -AgentScript $agentStub -FastSessionScript $fastStub -GameProcessPattern '^pwsh$'
    $code = $LASTEXITCODE
    $failed = ($json -join "`n") | ConvertFrom-Json
    if ($code -ne 1 -or $failed.phases.ready.error -notmatch 'Expected one exact world named' -or $failed.phases.ready.error -notmatch '-WorldFolderId') {
        throw "restart must hint at -WorldFolderId when the world name is not found: $json"
    }
    $env:CMA_TEST_FASTFAIL = '0'
    Write-Output 'CMA instance restart tests passed.'

    # install-mod by mod id (read from the jars, nothing extracted): an addon whose file name starts like another mod
    # is not that mod.
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    function New-ModJar([string]$Path, [hashtable]$Entries) {
        $zip = [System.IO.Compression.ZipFile]::Open($Path, [System.IO.Compression.ZipArchiveMode]::Create)
        try {
            foreach ($name in $Entries.Keys) {
                $entry = $zip.CreateEntry($name)
                $writer = [System.IO.StreamWriter]::new($entry.Open())
                try { $writer.Write([string]$Entries[$name]) } finally { $writer.Dispose() }
            }
        } finally { $zip.Dispose() }
    }
    function Get-ForgeToml([string]$Id) { return "modLoader=`"javafml`"`nloaderVersion=`"[40,)`"`n[[mods]]`nmodId=`"$Id`"`nversion=`"1.0`"`n[[dependencies.$Id]]`nmodId=`"forge`"`n" }
    $jarDir = Join-Path $workspace 'jars'
    New-Item -ItemType Directory -Path $jarDir -Force | Out-Null
    $modsM = New-ModsFolder 'IM' @()
    New-ModJar (Join-Path $modsM 'create-1.18.2-0.5.1.i.jar') @{ 'META-INF/mods.toml' = (Get-ForgeToml 'create') }
    New-ModJar (Join-Path $modsM 'Create-1.18.2-u5-addon.jar') @{ 'META-INF/mods.toml' = (Get-ForgeToml 'createaddon') }
    New-ModJar (Join-Path $modsM 'fabric-thing-1.0.jar') @{ 'fabric.mod.json' = '{"schemaVersion":1,"id":"fabricthing","version":"1.0"}' }
    New-ModJar (Join-Path $modsM 'neo-thing-1.0.jar') @{ 'META-INF/neoforge.mods.toml' = (Get-ForgeToml 'neothing') }
    Set-Content -LiteralPath (Join-Path $modsM 'noid-1.0.jar') -Value 'not a zip'
    $newAddon = Join-Path $jarDir 'Create-1.18.2-u6-addon.jar'
    New-ModJar $newAddon @{ 'META-INF/mods.toml' = (Get-ForgeToml 'createaddon') }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $newAddon)
    $item = $run.result.instances[0]
    if ($run.code -ne 0 -or $item.modId -ne 'createaddon' -or @($item.replaced).Count -ne 1 -or $item.replaced[0] -ne 'Create-1.18.2-u5-addon.jar' -or
        -not (Test-Path -LiteralPath (Join-Path $modsM 'create-1.18.2-0.5.1.i.jar')) -or
        -not (Test-Path -LiteralPath (Join-Path $modsM 'Create-1.18.2-u6-addon.jar'))) {
        throw "install-mod must replace only the jar with the same mod id, never Create itself: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # The other loaders' descriptors are read as well.
    $newFabric = Join-Path $jarDir 'fabric-thing-2.0.jar'
    New-ModJar $newFabric @{ 'fabric.mod.json' = '{"schemaVersion":1,"id":"fabricthing","version":"2.0"}' }
    $newNeo = Join-Path $jarDir 'neo-thing-2.0.jar'
    New-ModJar $newNeo @{ 'META-INF/neoforge.mods.toml' = (Get-ForgeToml 'neothing') }
    foreach ($pair in @(@($newFabric, 'fabric-thing-1.0.jar'), @($newNeo, 'neo-thing-1.0.jar'))) {
        $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $pair[0])
        if ($run.code -ne 0 -or @($run.result.instances[0].replaced)[0] -ne $pair[1]) {
            throw "install-mod must read the mod id of $(Split-Path $pair[0] -Leaf): $($run.result | ConvertTo-Json -Depth 6 -Compress)"
        }
    }
    # A new jar with no readable id falls back to the file-name prefix rule and says so.
    $plain = Join-Path $jarDir 'noid-2.0.jar'
    Set-Content -LiteralPath $plain -Value 'also not a zip'
    $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $plain)
    $item = $run.result.instances[0]
    if ($run.code -ne 0 -or @($item.replaced)[0] -ne 'noid-1.0.jar' -or @($item.warnings).Count -ne 1 -or $item.warnings[0] -notmatch 'no readable mod id') {
        throw "install-mod must fall back to the prefix rule with a warning when the new jar has no mod id: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # -Match that selects a jar with a different mod id is refused unless -AllowDifferentModId.
    $newCreate = Join-Path $jarDir 'create-1.18.2-0.5.2.jar'
    New-ModJar $newCreate @{ 'META-INF/mods.toml' = (Get-ForgeToml 'create') }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $newCreate, '-Match', 'Create-1.18.2-u6-addon.jar')
    if ($run.code -ne 1 -or $run.result.instances[0].error -notmatch "declares mod id 'create'" -or $run.result.instances[0].error -notmatch 'AllowDifferentModId' -or
        -not (Test-Path -LiteralPath (Join-Path $modsM 'Create-1.18.2-u6-addon.jar'))) {
        throw "install-mod -Match onto a different mod id must be refused untouched: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $newCreate, '-Match', 'Create-1.18.2-u6-addon.jar', '-AllowDifferentModId')
    if ($run.code -ne 0 -or @($run.result.instances[0].replaced)[0] -ne 'Create-1.18.2-u6-addon.jar') {
        throw "install-mod -AllowDifferentModId must allow the deliberate replacement: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    # A matching -Match for the same mod id is fine without the switch.
    $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $newCreate, '-Match', 'create-1.18.2-0.5.1.i.jar')
    if ($run.code -ne 0) { throw "install-mod -Match on the same mod id must work: $($run.result | ConvertTo-Json -Depth 6 -Compress)" }

    # Source commit and dirtiness when the jar sits inside a git work tree; absent outside one.
    $git = Get-Command -Name git -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $git) {
        $repoDir = Join-Path $workspace 'jar-repo'
        New-Item -ItemType Directory -Path $repoDir -Force | Out-Null
        & $git.Source -C $repoDir init -q 2>&1 | Out-Null
        $gitJar = Join-Path $repoDir 'git-mod-1.0.jar'
        Set-Content -LiteralPath $gitJar -Value 'git built'
        & $git.Source -C $repoDir add -A 2>&1 | Out-Null
        & $git.Source -C $repoDir -c user.name=test -c user.email=test@example.com commit -q -m 'jar' 2>&1 | Out-Null
        $head = (& $git.Source -C $repoDir rev-parse HEAD).Trim()
        $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $gitJar, '-DryRun')
        if ($run.result.sourceCommit -ne $head -or $run.result.sourceDirty -ne $false) {
            throw "install-mod must report the commit of a clean work tree: $($run.result | ConvertTo-Json -Depth 4 -Compress)"
        }
        Set-Content -LiteralPath (Join-Path $repoDir 'untracked.txt') -Value 'x'
        $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $gitJar, '-DryRun')
        if ($run.result.sourceCommit -ne $head -or $run.result.sourceDirty -ne $true) {
            throw "install-mod must report a dirty work tree: $($run.result | ConvertTo-Json -Depth 4 -Compress)"
        }
        $run = Invoke-Mod @('install-mod', '-Instance', 'IM', '-Jar', $newCreate, '-DryRun')
        if ($null -ne $run.result.PSObject.Properties['sourceCommit']) { throw 'install-mod must not report a commit for a jar outside a git work tree.' }
    }
    Write-Output 'CMA instance mod-id and source commit tests passed.'

    # restore (stub resolver): refuses while running, verifies hashes, wrong-instance and bad-input handling.
    $modsR = New-ModsFolder 'IR' @('example_render_mod.0.6.0.jar')
    $env:CMA_TEST_RUNNING = ''
    $installRun = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Jar', $devJar)
    $backupR = $installRun.result.instances[0].backup
    if (-not (Test-Path -LiteralPath (Join-Path $backupR 'restore.json') -PathType Leaf)) { throw 'install-mod must write restore.json into its backup folder.' }
    $stand = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 60' -PassThru @hidden
    try {
        $env:CMA_TEST_RUNNING = "IR=$($stand.Id)"
        $run = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Restore', $backupR)
        if ($run.code -ne 1 -or $run.result.instances[0].error -notmatch 'running' -or
            -not (Test-Path -LiteralPath (Join-Path $modsR (Split-Path $devJar -Leaf)))) {
            throw "install-mod -Restore must refuse a running instance, untouched: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
        }
    } finally { Stop-Process -Id $stand.Id -Force -ErrorAction SilentlyContinue }
    $env:CMA_TEST_RUNNING = ''
    $run = Invoke-Mod @('install-mod', '-Instance', 'IA', '-Restore', $backupR)
    if ($run.code -ne 1 -or $run.result.instances[0].error -notmatch 'belongs to') { throw "-Restore must refuse another instance's backup: $($run.result | ConvertTo-Json -Compress)" }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Restore', $backupR, '-Jar', $devJar)
    if ($run.code -ne 2) { throw "-Restore with -Jar must exit 2, got $($run.code)." }
    $run = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Restore', (Join-Path $workspace 'no-such-backup'))
    if ($run.code -ne 2) { throw "-Restore with a missing directory must exit 2, got $($run.code)." }
    # A tampered backup is refused before anything changes.
    $backedUp = Join-Path $backupR 'example_render_mod.0.6.0.jar'
    $original = Get-Content -LiteralPath $backedUp -Raw
    Set-Content -LiteralPath $backedUp -Value 'tampered'
    $run = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Restore', $backupR)
    if ($run.code -ne 1 -or $run.result.instances[0].error -notmatch 'SHA-256' -or
        -not (Test-Path -LiteralPath (Join-Path $modsR (Split-Path $devJar -Leaf))) -or
        (Test-Path -LiteralPath (Join-Path $modsR 'example_render_mod.0.6.0.jar'))) {
        throw "-Restore must refuse a backup whose hash no longer matches: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    Set-Content -LiteralPath $backedUp -Value $original -NoNewline
    $run = Invoke-Mod @('install-mod', '-Instance', 'IR', '-Restore', $backupR)
    $item = $run.result.instances[0]
    if ($run.code -ne 0 -or -not $run.result.ok -or @($item.restored).Count -ne 1 -or $item.movedAside[0] -ne (Split-Path $devJar -Leaf) -or
        (Test-Path -LiteralPath (Join-Path $modsR (Split-Path $devJar -Leaf))) -or
        -not (Test-Path -LiteralPath (Join-Path $item.movedAsideTo (Split-Path $devJar -Leaf))) -or
        (Get-Content -LiteralPath (Join-Path $modsR 'example_render_mod.0.6.0.jar') -Raw).Trim() -ne 'old IR example_render_mod.0.6.0.jar') {
        throw "-Restore did not put the old jar back and move the test jar aside: $($run.result | ConvertTo-Json -Depth 6 -Compress)"
    }
    Write-Output 'CMA instance restore tests passed.'

    # Display names, list and candidates: real resolver over the synthetic Prism root.
    function New-PrismInstance([string]$Folder, [string]$Display) {
        $dir = Join-Path $instances $Folder
        New-Item -ItemType Directory -Path (Join-Path $dir '.minecraft/mods') -Force | Out-Null
        [System.IO.File]::WriteAllText((Join-Path $dir 'instance.cfg'), "[General]`nname=$Display`n", [System.Text.UTF8Encoding]::new($false))
        return (Join-Path $dir '.minecraft/mods')
    }
    $modsAlpha = New-PrismInstance 'pack-alpha-folder' 'CMA Alpha'
    $null = New-PrismInstance 'Alpha' 'Alpha'
    $null = New-PrismInstance 'Dup One' 'Shared Name'
    $null = New-PrismInstance 'Dup Two' 'Shared Name'
    Set-Content -LiteralPath (Join-Path $modsAlpha 'mymod-1.0.jar') -Value 'old one'
    $jarTwo = Join-Path $workspace 'mymod-2.0.jar'
    Set-Content -LiteralPath $jarTwo -Value 'new two'
    $listed = (& $script list -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    $row = @($listed.instances | Where-Object { $_.instanceId -eq 'pack-alpha-folder' })
    if ($LASTEXITCODE -ne 0 -or $listed.operation -ne 'list' -or $row.Count -ne 1 -or $row[0].name -ne 'CMA Alpha' -or $row[0].running -ne $false -or
        @($listed.instances | Where-Object { $_.name -eq 'Shared Name' }).Count -ne 2) {
        throw "cma-instance list must show folder id, display name and running state: $($listed | ConvertTo-Json -Depth 5 -Compress)"
    }
    $json = & $script install-mod -Instance 'CMA Alpha' -Jar $jarTwo -PrismRoot $prismRoot -RuntimeDirectory $runtime
    $code = $LASTEXITCODE
    $byName = $json | ConvertFrom-Json
    if ($code -ne 0 -or -not $byName.ok -or -not (Test-Path -LiteralPath (Join-Path $modsAlpha 'mymod-2.0.jar')) -or
        (Test-Path -LiteralPath (Join-Path $modsAlpha 'mymod-1.0.jar')) -or -not (Test-Path -LiteralPath (Join-Path $byName.instances[0].backup 'mymod-1.0.jar'))) {
        throw "install-mod must accept a Prism display name that differs from the folder: $json"
    }
    # The same instance by folder id, then restore it through the display name.
    $restored = (& $script install-mod -Instance 'pack-alpha-folder' -Restore $byName.instances[0].backup -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or -not $restored.ok -or (Get-Content -LiteralPath (Join-Path $modsAlpha 'mymod-1.0.jar') -Raw).Trim() -ne 'old one' -or
        (Test-Path -LiteralPath (Join-Path $modsAlpha 'mymod-2.0.jar'))) {
        throw "install-mod -Restore did not revert a display-name install: $($restored | ConvertTo-Json -Depth 6 -Compress)"
    }
    # Ambiguous and unknown names list candidates and change nothing.
    $json = & $script install-mod -Instance 'Shared Name' -Jar $jarTwo -PrismRoot $prismRoot -RuntimeDirectory $runtime
    $ambiguous = $json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 1 -or $ambiguous.instances[0].error -notmatch 'ambiguous' -or $ambiguous.instances[0].error -notmatch 'Dup One') {
        throw "An ambiguous display name must be refused with the candidate folders: $json"
    }
    $json = & $script install-mod -Instance 'Alph' -Jar $jarTwo -PrismRoot $prismRoot -RuntimeDirectory $runtime
    $unknown = $json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 1 -or $unknown.instances[0].error -notmatch 'Close matches' -or $unknown.instances[0].error -notmatch 'CMA Alpha') {
        throw "An unknown name must be refused with close matches: $json"
    }
    Write-Output 'CMA instance display-name and list tests passed.'
} finally {
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
