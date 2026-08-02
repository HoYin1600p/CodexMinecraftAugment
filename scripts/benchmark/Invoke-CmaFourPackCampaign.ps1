[CmdletBinding()]
param(
    [ValidateSet('Full', 'PreGenerate', 'Benchmark')]
    [string]$Stage = 'Full',
    [string]$RuntimeDirectory = '',
    [switch]$ValidateOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    $RuntimeDirectory = Join-Path $repositoryRoot 'campaign-runtime/four-pack-vro-20260802'
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$statePath = Join-Path $RuntimeDirectory 'state.json'
$eventPath = Join-Path $RuntimeDirectory 'events.jsonl'
$prismLauncher = 'C:\Users\HoYin1600p\AppData\Local\Programs\PrismLauncher\prismlauncher.exe'
$cmaJar = Join-Path $repositoryRoot 'libs/CodexMinecraftAugment-0.9.3.jar'
$benchmarkJar = "E:\Git Repo's\vh-benchmark\libs\vh-benchmark-0.2.2.jar"
$expectedCmaHash = '8E1835631D1B8FE8B76AC5279AB0F505FEFE548376E33E2A4C228DCADA9E5BAF'
$expectedBenchmarkHash = '692407CF44E8EEAE009FEACA5BCDE3F590F6DC2A05C8FBEBA5D0499588F2FB61'
$generationChunks = 16641
$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')

$instances = @(
    [ordered]@{
        key = 'asgard'
        name = 'Asgard'
        launchName = 'CMA Asgard'
        gameRoot = 'C:\Users\HoYin1600p\AppData\Roaming\PrismLauncher\instances\CMA Asgard\minecraft'
        worldDirectory = 'CMA Test'
        port = 47660
        spawn = @(0, 84, 0)
    },
    [ordered]@{
        key = 'remastered'
        name = 'Remastered'
        launchName = 'Buildscape 4 test'
        gameRoot = 'C:\Users\HoYin1600p\AppData\Roaming\PrismLauncher\instances\Buildscape 4 test\.minecraft'
        worldDirectory = 'CMA Test'
        port = 47661
        spawn = @(256, 111, 176)
    },
    [ordered]@{
        key = 'third-edition'
        name = 'Third Edition'
        launchName = 'Vault Hunters Third Edition'
        gameRoot = 'C:\Users\HoYin1600p\AppData\Roaming\PrismLauncher\instances\Vault Hunters Third Edition\minecraft'
        worldDirectory = 'New World'
        port = 47662
        spawn = @(0, 84, 0)
    },
    [ordered]@{
        key = 'wolds'
        name = 'Wolds'
        launchName = 'Wolds-Vaults-0.32.2'
        gameRoot = 'C:\Users\HoYin1600p\AppData\Roaming\PrismLauncher\instances\Wolds-Vaults-0.32.2\minecraft'
        worldDirectory = 'CMA Test'
        port = 47663
        spawn = @(0, 84, 0)
    }
)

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
            preGeneration = 'pending'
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
    $play = @($observation.widgets | Where-Object { $_.text -eq 'Play Selected World' }) | Select-Object -First 1
    if ($null -eq $play -or -not $play.active) {
        $null = Invoke-CmaAction $Instance 'ui.click' ([ordered]@{
            x = [double]$observation.screen.width / 2.0
            y = 70.0
            button = 0
        }) 1200 180
        Start-Sleep -Seconds 1
        $observation = Get-Observation $Instance 'campaign-world-selected'
    }
    $null = Click-WidgetText $Instance $observation 'Play Selected World'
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
            Write-CampaignEvent 'world.ready' "$($Instance.name) loaded its only world." @{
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
    try {
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{ command = '/save-all flush' }) 1200 180
    } catch {
        Write-CampaignEvent 'instance.save-warning' "$($Instance.name) save command failed before close." @{
            error = $_.Exception.Message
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
            Where-Object { $_.Name -ne 'CodexMinecraftAugment-0.9.3.jar' } | ForEach-Object { Move-OldJar $_ }
        Get-ChildItem -LiteralPath $mods -File -Filter 'vh-benchmark-*.jar' |
            Where-Object { $_.Name -ne 'vh-benchmark-0.2.2.jar' } | ForEach-Object { Move-OldJar $_ }
        Copy-Item -LiteralPath $cmaJar -Destination (Join-Path $mods 'CodexMinecraftAugment-0.9.3.jar') -Force
        Copy-Item -LiteralPath $benchmarkJar -Destination (Join-Path $mods 'vh-benchmark-0.2.2.jar') -Force
        Assert-FileHash (Join-Path $mods 'CodexMinecraftAugment-0.9.3.jar') $expectedCmaHash
        Assert-FileHash (Join-Path $mods 'vh-benchmark-0.2.2.jar') $expectedBenchmarkHash
        $vro = @(Get-ChildItem -LiteralPath $mods -File -Filter 'vault_render_optimization*.jar')
        $vha = @(Get-ChildItem -LiteralPath $mods -File -Filter 'VH-Accelerator-*.jar')
        if ($vro.Count -ne 1 -or $vro[0].Name -ne 'vault_render_optimization.0.3-dev.jar') {
            throw "$($instance.name) does not have exactly one active VRO 0.3-dev jar."
        }
        if ($vha.Count -ne 1 -or $vha[0].Name -ne 'VH-Accelerator-1.0.8.jar') {
            throw "$($instance.name) does not have exactly one active VHA 1.0.8 jar."
        }
        Write-CampaignEvent 'stack.deployed' "$($instance.name) campaign stack verified." @{
            cma = $expectedCmaHash
            vhBenchmark = $expectedBenchmarkHash
            vro = (Get-FileHash -LiteralPath $vro[0].FullName -Algorithm SHA256).Hash
            vha = (Get-FileHash -LiteralPath $vha[0].FullName -Algorithm SHA256).Hash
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
    $source = Join-Path $Instance.gameRoot 'config/cma/observations/latest.jpg'
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Copy-Item -LiteralPath $source -Destination (Join-Path $directory "$Name.jpg") -Force
    }
}

function Invoke-Benchmark {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    if ($instanceState.benchmark -eq 'complete') { return }
    Start-Instance $Instance
    Enter-OnlyWorld $Instance
    $focusCorrected = Set-MinecraftForeground -Instance $Instance -AllowCorrection
    if ((Get-ForegroundProcessId) -ne (Get-MinecraftProcess).Id) {
        throw "$($Instance.name) failed the mandatory foreground check before benchmark setup."
    }
    $null = Invoke-CmaAction $Instance 'client.render_distance' ([ordered]@{ chunks = 32 }) 1200 180
    $renderStatus = Invoke-CmaAction $Instance 'render.status' ([ordered]@{}) 1200 180
    $restoreShaders = [bool]$renderStatus.data.shaders.available -and [bool]$renderStatus.data.shaders.enabled
    $restoreDistantHorizons = [bool]$renderStatus.data.distantHorizons.available -and
        [bool]$renderStatus.data.distantHorizons.renderingEnabled
    if ([bool]$renderStatus.data.shaders.available -and [bool]$renderStatus.data.shaders.enabled) {
        $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = $false }) 1200 600
    }
    if ([bool]$renderStatus.data.distantHorizons.available -and
            [bool]$renderStatus.data.distantHorizons.renderingEnabled) {
        $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $false }) 1200 600
    }
    $x, $y, $z = $Instance.spawn
    foreach ($command in @(
        '/gamemode spectator',
        '/gamerule doDaylightCycle false',
        '/time set noon',
        '/weather clear 1000000',
        "/tp @s $x $($y + 100) $z 0 15"
    )) {
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{ command = $command }) 1200 180
    }
    $statusResult = Invoke-CmaAction $Instance 'benchmark.status' ([ordered]@{}) 1200 180
    if ([int]$statusResult.data.apiVersion -lt 2) {
        throw "$($Instance.name) loaded VH Benchmark API $($statusResult.data.apiVersion), expected API 2."
    }
    $null = Invoke-CmaAction $Instance 'benchmark.configure' ([ordered]@{
        speed = 12.0
        preloadRuns = 2
        warmupTicks = 200
        maxTrialTicks = 1200
        frameCsv = $true
        forceSpectator = $true
    }) 1200 180
    Save-ObservationEvidence $Instance 'before-benchmark'
    $null = Invoke-CmaAction $Instance 'wait.stable_frames' ([ordered]@{
        maximumMilliseconds = 50.0
        consecutiveFrames = 40
        timeoutTicks = 2400
    }) 2400 600 -MaintainFocus
    $profile = "vro_$($Instance.key)_20260802"
    $instanceState.benchmark = 'running'
    Save-CampaignState $State
    $result = Invoke-CmaAction $Instance 'benchmark.run' ([ordered]@{
        mode = 'compare-exact'
        profile = $profile
        count = 5
        routeFile = ''
        timeoutTicks = 144000
        disableAfter = $true
    }) 144000 10800 -MaintainFocus
    $sourceResult = [string]$result.data.lastResultPath
    if (-not (Test-Path -LiteralPath $sourceResult -PathType Leaf)) {
        throw "$($Instance.name) benchmark result does not exist: $sourceResult"
    }
    $parsed = Get-Content -LiteralPath $sourceResult -Raw | ConvertFrom-Json -AsHashtable
    if ([int]$parsed.comparison.enabledTrials -ne 5 -or [int]$parsed.comparison.disabledTrials -ne 5) {
        throw "$($Instance.name) did not produce exactly five trials per condition."
    }
    $resultDirectory = Join-Path $RuntimeDirectory "results/$($Instance.key)"
    New-Item -ItemType Directory -Path $resultDirectory -Force | Out-Null
    $baseName = [System.IO.Path]::GetFileNameWithoutExtension($sourceResult)
    Get-ChildItem -LiteralPath (Split-Path -Parent $sourceResult) -File |
        Where-Object { $_.BaseName -like "$baseName*" -or $_.Name -like "$baseName*" } |
        Copy-Item -Destination $resultDirectory -Force
    Copy-Item -LiteralPath $sourceResult -Destination $resultDirectory -Force
    Save-ObservationEvidence $Instance 'after-benchmark'
    $instanceState.benchmark = 'complete'
    $instanceState.benchmarkResult = Join-Path $resultDirectory (Split-Path $sourceResult -Leaf)
    $instanceState.focusCorrections += $(if ($focusCorrected) { 1 } else { 0 })
    Save-CampaignState $State
    Write-CampaignEvent 'benchmark.complete' "$($Instance.name) completed exact 5+5 VRO comparison." @{
        source = $sourceResult
        retained = $instanceState.benchmarkResult
        comparison = $parsed.comparison
    }
    if ($restoreDistantHorizons) {
        $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $true }) 1200 600
    }
    if ($restoreShaders) {
        $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = $true }) 1200 600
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
Write-CampaignEvent 'campaign.start' "Starting/resuming four-pack campaign stage $Stage." @{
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
        if ($state.instances[$instance.key].preGeneration -ne 'complete') {
            throw "$($instance.name) pre-generation is incomplete; benchmark refused."
        }
        Invoke-Benchmark $instance $state
    }
}

$state.status = 'complete'
Save-CampaignState $state
Write-CampaignEvent 'campaign.complete' 'Four-pack campaign completed.' @{ statePath = $statePath }
