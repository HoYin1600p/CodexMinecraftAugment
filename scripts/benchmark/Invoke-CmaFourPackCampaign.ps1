[CmdletBinding()]
param(
    [ValidateSet('Full', 'PreGenerate', 'Benchmark')]
    [string]$Stage = 'Full',
    [string]$RuntimeDirectory = '',
    [string[]]$InstanceKeys = @(),
    [ValidateRange(1, 20)][int]$TrialsPerCondition = 5,
    [switch]$VroEnabledOnly,
    [switch]$ShadersEnabled,
    [switch]$ValidateOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'The four-pack benchmark campaign is Windows-only; it depends on Win32 window, process or companion APIs.' }
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
# Under pwsh -File "a,b" arrives as one string.
$InstanceKeys = @(Split-CmaListParameter $InstanceKeys)
. (Join-Path $PSScriptRoot '..\cma-runtime-paths.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    . (Join-Path $PSScriptRoot '../cma-shadow-paths.ps1')
    $RuntimeDirectory = Join-Path (Get-CmaOperationalDirectory -Name 'campaign-runtime') 'four-pack-vro-20260802-hardened'
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$statePath = Join-Path $RuntimeDirectory 'state.json'
$eventPath = Join-Path $RuntimeDirectory 'events.jsonl'
$prismLauncher = Join-Path $env:LOCALAPPDATA 'Programs\PrismLauncher\prismlauncher.exe'
$prismInstances = Join-Path $env:APPDATA 'PrismLauncher\instances'
$cmaJar = Join-Path $repositoryRoot 'libs/CodexMinecraftAugment-0.14.0.jar'
$benchmarkJar = "E:\Git Repo's\vh-benchmark\libs\vh-benchmark-0.2.3.jar"
$expectedCmaHash = $(if (Test-Path -LiteralPath $cmaJar) {
    (Get-FileHash -LiteralPath $cmaJar -Algorithm SHA256).Hash
} else { '' })
$expectedBenchmarkHash = $(if (Test-Path -LiteralPath $benchmarkJar) {
    (Get-FileHash -LiteralPath $benchmarkJar -Algorithm SHA256).Hash
} else { '' })
$generationChunks = 16641
$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')

$instances = @(
    [ordered]@{
        key = 'asgard'
        name = 'Asgard'
        launchName = 'CMA Asgard'
        gameRoot = Join-Path $prismInstances 'CMA Asgard\minecraft'
        worldDirectory = 'CMA Test'
        port = 47660
        spawn = @(0, 84, 0)
    },
    [ordered]@{
        key = 'remastered'
        name = 'Remastered'
        launchName = 'Buildscape 4 test'
        gameRoot = Join-Path $prismInstances 'Buildscape 4 test\.minecraft'
        worldDirectory = 'CMA Test'
        port = 47661
        spawn = @(256, 111, 176)
    },
    [ordered]@{
        key = 'third-edition'
        name = 'Third Edition'
        launchName = 'Vault Hunters Third Edition'
        gameRoot = Join-Path $prismInstances 'Vault Hunters Third Edition\minecraft'
        worldDirectory = 'New World'
        port = 47662
        spawn = @(0, 84, 0)
    },
    [ordered]@{
        key = 'wolds'
        name = 'Wolds'
        launchName = 'Wolds-Vaults-0.32.2'
        gameRoot = Join-Path $prismInstances 'Wolds-Vaults-0.32.2\minecraft'
        worldDirectory = 'CMA Test'
        port = 47663
        spawn = @(0, 84, 0)
    },
    [ordered]@{
        key = 'wolds-033'
        name = 'Wolds 0.33.0'
        launchName = 'Wolds-Vaults-0.33.0'
        gameRoot = Join-Path $prismInstances 'Wolds-Vaults-0.33.0\minecraft'
        worldDirectory = 'New WorldCMA Test'
        port = 47664
        spawn = @(0, 71, 0)
    },
    [ordered]@{
        key = 'vaultcrafters'
        name = 'VaultCrafters'
        launchName = 'vaultcrafters-bootstrap-1.0.0'
        gameRoot = Join-Path $prismInstances 'vaultcrafters-bootstrap-1.0.0\.minecraft'
        worldDirectory = 'CMA JVM Test'
        port = 47665
        spawn = @(0, 84, 0)
    }
)

if ($InstanceKeys.Count -gt 0) {
    $unknownKeys = @($InstanceKeys | Where-Object { $_ -notin $instances.key })
    if ($unknownKeys.Count -gt 0) {
        throw "Unknown campaign instance key(s): $($unknownKeys -join ', ')"
    }
    $instances = @($instances | Where-Object { $_.key -in $InstanceKeys })
}

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class CmaCampaignWindow {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
}
"@

function Write-AtomicJson {
    param([string]$Path, $Value)
    $parent = Split-Path -Parent $Path
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$Path.$([Guid]::NewGuid().ToString('N')).tmp"
    [System.IO.File]::WriteAllText(
        $temporary,
        ($Value | ConvertTo-Json -Depth 50),
        [System.Text.UTF8Encoding]::new($false)
    )
    Move-Item -LiteralPath $temporary -Destination $Path -Force
}

function Write-CampaignEvent {
    param([string]$Type, [string]$Message, $Data = $null)
    New-Item -ItemType Directory -Path $RuntimeDirectory -Force | Out-Null
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $eventPath -Value ($record | ConvertTo-Json -Depth 50 -Compress) -Encoding UTF8
    Write-Host "[$($record.timestamp)] $Type $Message"
}

function New-CampaignState {
    $instanceState = [ordered]@{}
    foreach ($instance in $instances) {
        $instanceState[$instance.key] = [ordered]@{
            preGeneration = 'existing-world-cache'
            preGenerationProgress = 0
            benchmark = 'pending'
            benchmarkResult = ''
            focusCorrections = 0
        }
    }
    return [ordered]@{
        schemaVersion = 1
        createdAt = [DateTimeOffset]::UtcNow.ToString('o')
        updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        stackDeployed = $false
        stage = $Stage
        status = 'running'
        instances = $instanceState
    }
}

function Get-CampaignState {
    if (-not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
        return New-CampaignState
    }
    return Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json -AsHashtable
}

function Save-CampaignState {
    param($State)
    $State.updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
    Write-AtomicJson -Path $statePath -Value $State
}

function Assert-FileHash {
    param([string]$Path, [string]$Expected)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Required file is missing: $Path"
    }
    $actual = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
    if ($actual -ne $Expected) {
        throw "Unexpected SHA-256 for $Path. Expected $Expected, found $actual."
    }
}

function Get-BridgeHeaders {
    param($Instance)
    $tokenPath = Join-Path $Instance.gameRoot 'config/cma/bridge-token.txt'
    $token = (Get-Content -LiteralPath $tokenPath -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed bridge token: $tokenPath"
    }
    return @{ Authorization = "Bearer $token"; Accept = 'application/json' }
}

function Invoke-Bridge {
    param($Instance, [string]$Method, [string]$Path, $Body = $null)
    $parameters = @{
        Uri = "http://127.0.0.1:$($Instance.port)$Path"
        Method = $Method
        Headers = Get-BridgeHeaders $Instance
        TimeoutSec = 30
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body | ConvertTo-Json -Depth 50 -Compress
    }
    return Invoke-RestMethod @parameters
}

function Wait-Bridge {
    param($Instance, [int]$TimeoutSeconds = 600)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            $status = Invoke-Bridge $Instance GET '/v1/status'
            if ($status.running) { return $status }
        } catch {
            Start-Sleep -Seconds 2
        }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out waiting for the CMA bridge in $($Instance.name)."
}

function Invoke-CmaAction {
    param(
        $Instance,
        [string]$Action,
        $Arguments = ([ordered]@{}),
        [int]$TimeoutTicks = 1200,
        [int]$WallTimeoutSeconds = 600,
        [switch]$MaintainFocus
    )
    $requestId = [Guid]::NewGuid().ToString()
    $body = [ordered]@{
        protocolVersion = 1
        requestId = $requestId
        action = $Action
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $null = Invoke-Bridge $Instance POST '/v1/actions' $body
    Write-CampaignEvent 'action.submit' "$($Instance.name): $Action" @{
        requestId = $requestId
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WallTimeoutSeconds)
    do {
        if ($MaintainFocus) {
            $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
        }
        $snapshot = Invoke-Bridge $Instance GET "/v1/requests/$requestId"
        if ($null -ne $snapshot.result -and $snapshot.result.status -in $terminalStatuses) {
            Write-CampaignEvent 'action.complete' "$($Instance.name): $Action -> $($snapshot.result.status)" @{
                requestId = $requestId
                result = $snapshot.result
            }
            if ($snapshot.result.status -ne 'SUCCEEDED') {
                throw "$($Instance.name) action $Action failed: $($snapshot.result.message)"
            }
            return $snapshot.result
        }
        Start-Sleep -Seconds $(if ($MaintainFocus) { 1 } else { 2 })
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    try { $null = Invoke-Bridge $Instance POST "/v1/requests/$requestId/cancel" ([ordered]@{}) } catch {}
    throw "$($Instance.name) action $Action exceeded its wall-clock timeout."
}

function Get-MinecraftProcess {
    $matches = @(Get-Process -Name java,javaw -ErrorAction SilentlyContinue |
        Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle -like 'Minecraft*1.18.2*' })
    if ($matches.Count -gt 1) {
        throw 'More than one Minecraft 1.18.2 window is open; the campaign refuses ambiguous focus control.'
    }
    return $matches | Select-Object -First 1
}

function Get-ForegroundProcessId {
    $processId = [uint32]0
    [void][CmaCampaignWindow]::GetWindowThreadProcessId(
        [CmaCampaignWindow]::GetForegroundWindow(),
        [ref]$processId
    )
    return [int]$processId
}

function Set-MinecraftForeground {
    param($Instance, [switch]$AllowCorrection)
    $process = Get-MinecraftProcess
    if ($null -eq $process) {
        throw "No Minecraft window is available for $($Instance.name)."
    }
    if ((Get-ForegroundProcessId) -eq $process.Id) { return $false }
    if (-not $AllowCorrection) {
        throw "$($Instance.name) is not the foreground window."
    }
    for ($attempt = 1; $attempt -le 10; $attempt++) {
        [void][CmaCampaignWindow]::ShowWindowAsync($process.MainWindowHandle, 9)
        [void][CmaCampaignWindow]::SetForegroundWindow($process.MainWindowHandle)
        Start-Sleep -Milliseconds 200
        if ((Get-ForegroundProcessId) -eq $process.Id) {
            Write-CampaignEvent 'focus.restored' "$($Instance.name) restored to foreground." @{
                processId = $process.Id
                attempt = $attempt
            }
            return $true
        }
    }
    throw "Unable to place $($Instance.name) in the foreground."
}

function Start-Instance {
    param($Instance)
    if ($null -ne (Get-MinecraftProcess)) {
        throw 'A Minecraft client is already open; the campaign runs instances sequentially.'
    }
    Write-CampaignEvent 'instance.launch' "Launching $($Instance.name) through Prism." @{
        launchName = $Instance.launchName
    }
    Start-Process -FilePath $prismLauncher `
        -ArgumentList @('--launch', ('"{0}"' -f $Instance.launchName)) `
        -WindowStyle Hidden
    $null = Wait-Bridge $Instance 900
    $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
}

function Get-Observation {
    param($Instance, [string]$Reason)
    $null = Invoke-CmaAction $Instance 'observe.capture' ([ordered]@{ reason = $Reason }) 1200 180
    return (Invoke-Bridge $Instance GET '/v1/observations/latest').observation
}

function Click-WidgetText {
    param($Instance, $Observation, [string]$Text)
    $widget = @($Observation.widgets | Where-Object {
        $_.text -eq $Text -and $_.visible -and $_.active -and $null -ne $_.x
    }) | Select-Object -First 1
    if ($null -eq $widget) {
        throw "Unable to find active '$Text' widget on $($Instance.name) screen $($Observation.screen.className)."
    }
    return Invoke-CmaAction $Instance 'ui.click' ([ordered]@{
        x = [double]$widget.x + [double]$widget.width / 2.0
        y = [double]$widget.y + [double]$widget.height / 2.0
        button = 0
    }) 1200 180
}

function Enter-OnlyWorld {
    param($Instance)
    $observation = Get-Observation $Instance 'campaign-world-entry'
    if ($observation.player.present) { return }
    $null = Click-WidgetText $Instance $observation 'Singleplayer'
    Start-Sleep -Seconds 3
    $observation = Get-Observation $Instance 'campaign-world-list'
    if ($observation.screen.className -notlike '*SelectWorldScreen*') {
        throw "Expected SelectWorldScreen in $($Instance.name), found $($observation.screen.className)."
    }
    $null = Invoke-CmaAction $Instance 'screen.open_world' ([ordered]@{
        name = $Instance.worldDirectory
    }) 1200 180
    $deadline = [DateTimeOffset]::UtcNow.AddMinutes(15)
    do {
        Start-Sleep -Seconds 3
        $observation = (Invoke-Bridge $Instance GET '/v1/observations/latest').observation
        if ($observation.player.present) {
            $status = Invoke-Bridge $Instance GET '/v1/status'
            if (-not $status.armed -or $status.multiplayerConnected) {
                throw "$($Instance.name) entered an unsafe bridge state after world load."
            }
            $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
            Write-CampaignEvent 'world.ready' "$($Instance.name) loaded its exact benchmark world." @{
                worldDirectory = $Instance.worldDirectory
                dimension = $observation.player.dimension
            }
            return
        }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out loading the world in $($Instance.name)."
}

function Stop-Instance {
    param($Instance)
    $disconnected = $false
    try {
        $null = Invoke-CmaAction $Instance 'client.disconnect' ([ordered]@{}) 1200 180
        $disconnected = $true
    } catch {
        $disconnectError = $_.Exception.Message
        $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $Instance.gameRoot
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds(30)
        do {
            if ($null -eq (Get-MinecraftProcess)) {
                $disconnected = $true
                Write-CampaignEvent 'instance.disconnect-confirmed' `
                    "$($Instance.name) logout stopped the bridge and the client exited cleanly." @{
                        actionError = $disconnectError
                    }
                break
            }
            if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
                $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
                $lifecyclePhase = [string]$registry.lifecyclePhase
                if (-not [bool]$registry.playerPresent -and
                        ($lifecyclePhase -in @('title_screen', 'stopped') -or
                            $lifecyclePhase -like 'screen:*DisconnectedScreen')) {
                    $disconnected = $true
                    Write-CampaignEvent 'instance.disconnect-confirmed' `
                        "$($Instance.name) logout action failed after leaving the world; registry confirmed a disconnected client state." @{
                            lifecyclePhase = $lifecyclePhase
                            actionError = $disconnectError
                        }
                    break
                }
            }
            Start-Sleep -Seconds 1
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
        if (-not $disconnected) {
            throw "$($Instance.name) failed its mandatory clean world disconnect: $disconnectError"
        }
    }
    Start-Sleep -Seconds 3
    $process = Get-MinecraftProcess
    if ($null -eq $process) { return }
    Write-CampaignEvent 'instance.close' "Closing $($Instance.name) cleanly." @{ processId = $process.Id }
    if (-not $process.CloseMainWindow()) {
        throw "Minecraft rejected the clean window-close request for $($Instance.name)."
    }
    if (-not $process.WaitForExit(180000)) {
        throw "$($Instance.name) did not close cleanly within three minutes."
    }
    Start-Sleep -Seconds 3
}

function Get-GenerationSnapshot {
    param($Instance)
    $generationChunksText = [string]::Format(
        [Globalization.CultureInfo]::InvariantCulture,
        '{0:N0}',
        $generationChunks
    )
    $generationChunksPattern = [regex]::Escape($generationChunksText)
    $logPath = Join-Path $Instance.gameRoot 'logs/latest.log'
    if (-not (Test-Path -LiteralPath $logPath -PathType Leaf)) {
        return [ordered]@{ started = $false; finished = $false; progress = 0; logPath = $logPath }
    }
    $lines = @(Get-Content -LiteralPath $logPath -Tail 20000)
    if ($lines.Count -eq 0) {
        return [ordered]@{ started = $false; finished = $false; progress = 0; logPath = $logPath }
    }
    $startIndices = for ($index = 0; $index -lt $lines.Count; $index++) {
        if ($lines[$index] -match "Starting to generate\s+$generationChunksPattern\s+chunks") { $index }
    }
    $lastStart = if (@($startIndices).Count -gt 0) { @($startIndices)[-1] } else { 0 }
    $afterStart = @($lines[$lastStart..($lines.Count - 1)])
    $progress = 0
    foreach ($line in $afterStart) {
        if ($line -match "Generation Progress:\s*([0-9,]+)/$generationChunksPattern") {
            $progress = [int](($Matches[1]) -replace ',', '')
        }
    }
    $finished = @($afterStart | Where-Object {
        $_ -match "Finished generating .*\(out of $generationChunksPattern\)"
    }).Count -gt 0
    $started = @($startIndices).Count -gt 0 -or $progress -gt 0 -or $finished
    return [ordered]@{
        started = $started
        finished = $finished
        progress = $(if ($finished) { $generationChunks } else { $progress })
        logPath = $logPath
    }
}

function Wait-Generation {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    $lastReported = -1
    while ($true) {
        $snapshot = Get-GenerationSnapshot $Instance
        $instanceState.preGenerationProgress = $snapshot.progress
        Save-CampaignState $State
        if ($snapshot.progress -ne $lastReported) {
            Write-CampaignEvent 'generation.progress' "$($Instance.name): $($snapshot.progress)/$generationChunks" $snapshot
            $lastReported = $snapshot.progress
        }
        if ($snapshot.finished) {
            $destination = Join-Path $RuntimeDirectory "pregeneration/$($Instance.key)-latest.log"
            New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
            Copy-Item -LiteralPath $snapshot.logPath -Destination $destination -Force
            $instanceState.preGeneration = 'complete'
            Save-CampaignState $State
            Write-CampaignEvent 'generation.complete' "$($Instance.name) generated $generationChunks chunks." @{
                log = $destination
            }
            return
        }
        $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
        Start-Sleep -Seconds 30
    }
}

function Invoke-PreGeneration {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    if ($instanceState.preGeneration -eq 'complete') { return }
    if ($null -eq (Get-MinecraftProcess)) {
        Start-Instance $Instance
        Enter-OnlyWorld $Instance
    } else {
        $status = Wait-Bridge $Instance 30
        if ($status.address -ne "127.0.0.1:$($Instance.port)") {
            throw "The open Minecraft client is not $($Instance.name)."
        }
        $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
    }
    $null = Invoke-CmaAction $Instance 'client.render_distance' ([ordered]@{ chunks = 32 }) 1200 180
    $snapshot = Get-GenerationSnapshot $Instance
    if (-not $snapshot.started -or $snapshot.finished) {
        $x, $y, $z = $Instance.spawn
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{
            command = "/forge generate $x $y $z $generationChunks"
        }) 1200 180
        Write-CampaignEvent 'generation.started' "$($Instance.name) started Forge pre-generation." @{
            center = @($x, $y, $z)
            chunks = $generationChunks
        }
    } else {
        Write-CampaignEvent 'generation.attached' "$($Instance.name) attached to an existing Forge generation." $snapshot
    }
    $instanceState.preGeneration = 'running'
    Save-CampaignState $State
    Wait-Generation $Instance $State
    Stop-Instance $Instance
}

function Move-OldJar {
    param([System.IO.FileInfo]$File)
    $destination = "$($File.FullName).disabled-cma-campaign-20260802"
    if (Test-Path -LiteralPath $destination) {
        $destination = "$destination-$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())"
    }
    Move-Item -LiteralPath $File.FullName -Destination $destination
}

function Deploy-CampaignStack {
    param($State)
    if ($State.stackDeployed) { return }
    if ($null -ne (Get-MinecraftProcess)) {
        throw 'All Minecraft clients must be closed before campaign jar deployment.'
    }
    Assert-FileHash $cmaJar $expectedCmaHash
    Assert-FileHash $benchmarkJar $expectedBenchmarkHash
    foreach ($instance in $instances) {
        $mods = Join-Path $instance.gameRoot 'mods'
        Get-ChildItem -LiteralPath $mods -File -Filter 'CodexMinecraftAugment-*.jar' |
            Where-Object { (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash -ne $expectedCmaHash } |
            ForEach-Object { Move-OldJar $_ }
        Get-ChildItem -LiteralPath $mods -File -Filter 'vh-benchmark-*.jar' |
            Where-Object { (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash -ne $expectedBenchmarkHash } |
            ForEach-Object { Move-OldJar $_ }
        Copy-Item -LiteralPath $cmaJar -Destination (Join-Path $mods 'CodexMinecraftAugment-0.12.0.jar') -Force
        Copy-Item -LiteralPath $benchmarkJar -Destination (Join-Path $mods 'vh-benchmark-0.2.3.jar') -Force
        Assert-FileHash (Join-Path $mods 'CodexMinecraftAugment-0.12.0.jar') $expectedCmaHash
        Assert-FileHash (Join-Path $mods 'vh-benchmark-0.2.3.jar') $expectedBenchmarkHash
        $vro = @(Get-ChildItem -LiteralPath $mods -File -Filter 'vault_render_optimization*.jar')
        $vha = @(Get-ChildItem -LiteralPath $mods -File -Filter 'VH-Accelerator-*.jar')
        if ($vro.Count -ne 1) {
            throw "$($instance.name) does not have exactly one active VRO jar."
        }
        if ($vha.Count -ne 1) {
            throw "$($instance.name) does not have exactly one active VHA jar."
        }
        $manifest = Get-ChildItem -LiteralPath $mods -File -Filter '*.jar' | Sort-Object Name | ForEach-Object {
            [ordered]@{ name = $_.Name; sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash }
        }
        Write-CampaignEvent 'stack.deployed' "$($instance.name) campaign stack verified." @{
            cma = $expectedCmaHash
            vhBenchmark = $expectedBenchmarkHash
            vro = (Get-FileHash -LiteralPath $vro[0].FullName -Algorithm SHA256).Hash
            vha = (Get-FileHash -LiteralPath $vha[0].FullName -Algorithm SHA256).Hash
            activeModManifest = $manifest
        }
    }
    $State.stackDeployed = $true
    Save-CampaignState $State
}

function Save-ObservationEvidence {
    param($Instance, [string]$Name)
    $observation = Get-Observation $Instance $Name
    $directory = Join-Path $RuntimeDirectory "observations/$($Instance.key)"
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    Write-AtomicJson (Join-Path $directory "$Name.json") $observation
    $source = Join-Path (Get-CmaInstanceRuntimeDirectory -GameRoot $Instance.gameRoot) 'observations/latest.jpg'
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Copy-Item -LiteralPath $source -Destination (Join-Path $directory "$Name.jpg") -Force
    }
    return $observation
}

function Invoke-Benchmark {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    if ($instanceState.benchmark -eq 'complete') { return }
    if ($null -eq (Get-MinecraftProcess)) {
        Start-Instance $Instance
    } else {
        $status = Wait-Bridge $Instance 30
        if ($status.address -ne "127.0.0.1:$($Instance.port)") {
            throw "The open Minecraft client is not $($Instance.name)."
        }
    }
    Enter-OnlyWorld $Instance
    $focusCorrected = Set-MinecraftForeground -Instance $Instance -AllowCorrection
    if ((Get-ForegroundProcessId) -ne (Get-MinecraftProcess).Id) {
        throw "$($Instance.name) failed the mandatory foreground check before benchmark setup."
    }
    $null = Invoke-CmaAction $Instance 'client.render_distance' ([ordered]@{ chunks = 32 }) 1200 180
    $null = Invoke-CmaAction $Instance 'client.video_settings' ([ordered]@{
        vsync = $false
        frameLimit = 260
    }) 1200 180
    $renderStatus = Invoke-CmaAction $Instance 'render.status' ([ordered]@{}) 1200 180
    $shadersAvailable = [bool]$renderStatus.data.shaders.available
    $initialShadersEnabled = $shadersAvailable -and [bool]$renderStatus.data.shaders.enabled
    $restoreDistantHorizons = [bool]$renderStatus.data.distantHorizons.available -and
        [bool]$renderStatus.data.distantHorizons.renderingEnabled
    if ($ShadersEnabled -and -not $shadersAvailable) {
        throw "$($Instance.name) requires shaders for this campaign, but Oculus is unavailable."
    }
    if ($shadersAvailable -and $initialShadersEnabled -ne [bool]$ShadersEnabled) {
        $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = [bool]$ShadersEnabled }) 1200 600
        $renderStatus = Invoke-CmaAction $Instance 'render.status' ([ordered]@{}) 1200 180
    }
    if ($ShadersEnabled -and -not [bool]$renderStatus.data.shaders.enabled) {
        throw "$($Instance.name) failed to enable shaders before benchmark preflight."
    }
    if ([bool]$renderStatus.data.distantHorizons.available -and
            [bool]$renderStatus.data.distantHorizons.renderingEnabled) {
        $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $false }) 1200 600
    }
    $x, $y, $z = $Instance.spawn
    $setupCommands = @(
        '/gamemode spectator',
        '/gamerule doDaylightCycle false',
        '/time set noon',
        '/weather clear 1000000',
        $(if ($VroEnabledOnly) { '/vro compare off' } else { $null }),
        "/tp @s $x $($y + 100) $z 0 15"
    ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    foreach ($command in $setupCommands) {
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{ command = $command }) 1200 180
    }
    $guard = [ordered]@{
        expectedDimension = 'minecraft:overworld'
        expectedRenderDistance = 32
        expectedTimeOfDay = 6000
        timeTolerance = 20
        requireDaylightCycleOff = $true
        requireClearWeather = $true
        requireVsyncOff = $true
        minimumFrameLimit = 260
        requireFocused = $true
        requireSpectator = $true
        requireShadersDisabled = -not [bool]$ShadersEnabled
        requireDistantHorizonsDisabled = $true
        focusGraceTicks = 40
        maximumStallTicks = 2400
    }
    Start-Sleep -Seconds 2
    $preflight = Invoke-CmaAction $Instance 'benchmark.preflight' $guard 1200 180 -MaintainFocus
    Write-CampaignEvent 'benchmark.preflight' "$($Instance.name) deterministic preflight passed." $preflight.data
    $statusResult = Invoke-CmaAction $Instance 'benchmark.status' ([ordered]@{}) 1200 180
    if (-not [bool]$statusResult.data.native -or [int]$statusResult.data.apiVersion -lt 3) {
        throw "$($Instance.name) does not expose the native CMA benchmark API 3."
    }
    $null = Invoke-CmaAction $Instance 'benchmark.configure' ([ordered]@{
        speed = 12.0
        preloadRuns = 2
        warmupTicks = 200
        maxTrialTicks = 1200
        frameCsv = $true
        forceSpectator = $true
    }) 1200 180
    $null = Save-ObservationEvidence $Instance 'before-benchmark'
    $null = Invoke-CmaAction $Instance 'wait.stable_frames' ([ordered]@{
        maximumMilliseconds = 50.0
        consecutiveFrames = 40
        timeoutTicks = 2400
    }) 2400 600 -MaintainFocus
    $profile = "vro_$($Instance.key)_$([DateTimeOffset]::Now.ToString('yyyyMMdd'))_hardened"
    $instanceState.benchmark = 'running'
    Save-CampaignState $State
    $runArguments = [ordered]@{
        mode = $(if ($VroEnabledOnly) { 'flight' } else { 'compare-exact' })
        profile = $profile
        count = $TrialsPerCondition
        routeFile = ''
        timeoutTicks = 144000
        disableAfter = $true
    }
    foreach ($key in $guard.Keys) { $runArguments[$key] = $guard[$key] }
    $result = Invoke-CmaAction $Instance 'benchmark.run' $runArguments 144000 10800 -MaintainFocus
    $sourceResult = [string]$result.data.lastResultPath
    if (-not (Test-Path -LiteralPath $sourceResult -PathType Leaf)) {
        throw "$($Instance.name) benchmark result does not exist: $sourceResult"
    }
    $parsed = Get-Content -LiteralPath $sourceResult -Raw | ConvertFrom-Json -AsHashtable
    if (-not $VroEnabledOnly -and
            ([int]$parsed.comparison.enabledTrials -ne $TrialsPerCondition -or
            [int]$parsed.comparison.disabledTrials -ne $TrialsPerCondition)) {
        throw "$($Instance.name) did not produce exactly $TrialsPerCondition trials per condition."
    }
    $expectedTrialCount = $(if ($VroEnabledOnly) { $TrialsPerCondition } else { $TrialsPerCondition * 2 })
    if (@($parsed.trials).Count -ne $expectedTrialCount) {
        throw "$($Instance.name) result contains $(@($parsed.trials).Count) trials instead of $expectedTrialCount."
    }
    $invalidTrials = @($parsed.trials | Where-Object {
        -not [bool]$_.completedRoute -or [int64]$_.frameIntervals.frames -le 0 -or
        [int64]$_.clientCpu.frames -le 0 -or $_.startContext.dimension -ne 'minecraft:overworld' -or
        $_.endContext.dimension -ne 'minecraft:overworld'
    })
    if ($invalidTrials.Count -gt 0) {
        throw "$($Instance.name) produced $($invalidTrials.Count) incomplete or contaminated trial(s)."
    }
    if ($VroEnabledOnly) {
        $disabledTrials = @($parsed.trials | Where-Object { -not [bool]$_.vroOptimizationsEnabled })
        if ($disabledTrials.Count -gt 0) {
            throw "$($Instance.name) enabled-only result contains $($disabledTrials.Count) VRO-disabled trial(s)."
        }
    }
    if ([bool]$parsed.metadata.vsync -or [int]$parsed.metadata.framerateLimit -lt 260 -or
            [int]$parsed.metadata.renderDistance -ne 32 -or -not [bool]$parsed.metadata.windowActive) {
        throw "$($Instance.name) result metadata violated deterministic video/focus conditions."
    }
    $measuredShaderPack = [string]$parsed.metadata.shader.shaderPack
    if ($ShadersEnabled -and $measuredShaderPack -in @('', '(off)', 'unknown')) {
        throw "$($Instance.name) result did not record an active shader pack."
    }
    $resultDirectory = Join-Path $RuntimeDirectory "results/$($Instance.key)"
    New-Item -ItemType Directory -Path $resultDirectory -Force | Out-Null
    $baseName = [System.IO.Path]::GetFileNameWithoutExtension($sourceResult)
    Get-ChildItem -LiteralPath (Split-Path -Parent $sourceResult) -File |
        Where-Object { $_.BaseName -like "$baseName*" -or $_.Name -like "$baseName*" } |
        Copy-Item -Destination $resultDirectory -Force
    Copy-Item -LiteralPath $sourceResult -Destination $resultDirectory -Force
    $livenessBefore = Save-ObservationEvidence $Instance 'after-benchmark'
    $null = Invoke-CmaAction $Instance 'world.turn' ([ordered]@{ yawDelta = 30.0; pitchDelta = 0.0 }) 1200 180
    $null = Invoke-CmaAction $Instance 'wait' ([ordered]@{ ticks = 20 }) 1200 180
    $livenessAfter = Save-ObservationEvidence $Instance 'after-liveness-turn'
    if ($livenessBefore.image.sceneSha256 -eq $livenessAfter.image.sceneSha256) {
        throw "$($Instance.name) failed post-run visual liveness: scene did not change after a 30-degree turn."
    }
    $null = Invoke-CmaAction $Instance 'assert.not_frozen' ([ordered]@{}) 1200 180
    $instanceState.benchmark = 'complete'
    $instanceState.benchmarkResult = Join-Path $resultDirectory (Split-Path $sourceResult -Leaf)
    $instanceState.focusCorrections += $(if ($focusCorrected) { 1 } else { 0 })
    Save-CampaignState $State
    $completionMessage = $(if ($VroEnabledOnly) {
        "$($Instance.name) completed $TrialsPerCondition VRO-enabled JVM tuning trial(s)."
    } else {
        "$($Instance.name) completed exact $TrialsPerCondition+$TrialsPerCondition VRO comparison."
    })
    Write-CampaignEvent 'benchmark.complete' $completionMessage @{
        source = $sourceResult
        retained = $instanceState.benchmarkResult
        comparison = $(if ($parsed.ContainsKey('comparison')) { $parsed.comparison } else { $null })
        vroEnabledOnly = [bool]$VroEnabledOnly
        shadersEnabled = [bool]$ShadersEnabled
        shaderPack = $measuredShaderPack
    }
    if ($restoreDistantHorizons) {
        $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $true }) 1200 600
    }
    if ($shadersAvailable -and $initialShadersEnabled -ne [bool]$ShadersEnabled) {
        $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = $initialShadersEnabled }) 1200 600
    }
    $latestLog = Join-Path $Instance.gameRoot 'logs/latest.log'
    Copy-Item -LiteralPath $latestLog -Destination (Join-Path $resultDirectory 'latest.log') -Force
    Stop-Instance $Instance
}

New-Item -ItemType Directory -Path $RuntimeDirectory -Force | Out-Null
Assert-FileHash $cmaJar $expectedCmaHash
Assert-FileHash $benchmarkJar $expectedBenchmarkHash
foreach ($instance in $instances) {
    if (-not (Test-Path -LiteralPath (Join-Path $instance.gameRoot "saves/$($instance.worldDirectory)/level.dat"))) {
        throw "$($instance.name) test world is missing: $($instance.worldDirectory)"
    }
}

if ($ValidateOnly) {
    [ordered]@{
        valid = $true
        stage = $Stage
        runtimeDirectory = $RuntimeDirectory
        cmaSha256 = $expectedCmaHash
        benchmarkSha256 = $expectedBenchmarkHash
        instances = $instances
    } | ConvertTo-Json -Depth 20
    exit 0
}

$state = Get-CampaignState
Write-CampaignEvent 'campaign.start' "Starting/resuming selected CMA campaign stage $Stage." @{
    statePath = $statePath
    stackDeployed = $state.stackDeployed
}

if ($Stage -in @('Full', 'PreGenerate')) {
    foreach ($instance in $instances) {
        Invoke-PreGeneration $instance $state
        if (-not $state.stackDeployed) {
            Deploy-CampaignStack $state
        }
    }
}

if ($Stage -in @('Full', 'Benchmark')) {
    Deploy-CampaignStack $state
    foreach ($instance in $instances) {
        Invoke-Benchmark $instance $state
    }
}

$state.status = 'complete'
Save-CampaignState $state
Write-CampaignEvent 'campaign.complete' 'Selected CMA campaign completed.' @{ statePath = $statePath }
