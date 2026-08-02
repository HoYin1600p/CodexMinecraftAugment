[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('ready', 'run')]
    [string]$Operation,
    [Parameter(Mandatory = $true)]
    [string]$InstanceName,
    [string]$GameRoot = '',
    [ValidateRange(1, 65535)]
    [int]$Port = 47653,
    [string]$SequencePath = '',
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$RuntimeDirectory = '',
    [ValidateRange(30, 1800)]
    [int]$LaunchTimeoutSeconds = 900,
    [ValidateRange(30, 1800)]
    [int]$WorldTimeoutSeconds = 900,
    [bool]$EnterOnlyWorld = $true,
    [bool]$KeepForeground = $true
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$prismControl = Join-Path $PSScriptRoot 'prism-codex.ps1'
if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
}
$PrismRoot = [System.IO.Path]::GetFullPath($PrismRoot)
if ([string]::IsNullOrWhiteSpace($GameRoot)) {
    $resolved = (& $prismControl resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
    $GameRoot = [string]$resolved.instance.gameRoot
    $resolvedInstanceId = [string]$resolved.instance.instanceId
} else {
    $resolvedInstanceId = $InstanceName
}
$GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) {
    $PrismLauncher = [System.IO.Path]::GetFullPath($PrismLauncher)
}
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    $RuntimeDirectory = Join-Path $repositoryRoot 'fast-session-runtime'
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$sessionId = "{0}-{1}" -f [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'), ([Guid]::NewGuid().ToString('N'))
$sessionDirectory = Join-Path $RuntimeDirectory $sessionId
$logPath = Join-Path $sessionDirectory 'events.jsonl'
$resultPath = Join-Path $sessionDirectory 'result.json'
$tokenPath = Join-Path $GameRoot 'config/cma/bridge-token.txt'
$baseUrl = "http://127.0.0.1:$Port"
$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')
$script:bridgeToken = ''

New-Item -ItemType Directory -Path $sessionDirectory -Force | Out-Null

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class CmaFastSessionWindow {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
}
"@

function Write-SessionEvent {
    param([string]$Type, [string]$Message, $Data = $null)
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $logPath -Value ($record | ConvertTo-Json -Depth 50 -Compress) -Encoding UTF8
}

function Write-AtomicJson {
    param([string]$Path, $Value)
    $temporary = "$Path.$([Guid]::NewGuid().ToString('N')).tmp"
    [System.IO.File]::WriteAllText(
        $temporary,
        ($Value | ConvertTo-Json -Depth 50),
        [System.Text.UTF8Encoding]::new($false)
    )
    Move-Item -LiteralPath $temporary -Destination $Path -Force
}

function Get-Token {
    if (-not [string]::IsNullOrWhiteSpace($script:bridgeToken)) {
        return $script:bridgeToken
    }
    if (-not (Test-Path -LiteralPath $tokenPath -PathType Leaf)) {
        throw "CMA bridge token is not available: $tokenPath"
    }
    $token = (Get-Content -LiteralPath $tokenPath -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed CMA bridge token file: $tokenPath"
    }
    $script:bridgeToken = $token
    return $script:bridgeToken
}

function Invoke-Bridge {
    param([string]$Method, [string]$Path, $Body = $null, [int]$TimeoutSeconds = 30)
    $parameters = @{
        Uri = $baseUrl + $Path
        Method = $Method
        Headers = @{ Authorization = "Bearer $(Get-Token)"; Accept = 'application/json' }
        TimeoutSec = $TimeoutSeconds
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body | ConvertTo-Json -Depth 50 -Compress
    }
    return Invoke-RestMethod @parameters
}

function Test-BridgeReady {
    try {
        $status = Invoke-Bridge GET '/v1/status' $null 2
        return $status.running
    } catch {
        return $false
    }
}

function Wait-Bridge {
    param([int]$TimeoutSeconds)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    $delay = 50
    do {
        if (Test-BridgeReady) {
            return Invoke-Bridge GET '/v1/status'
        }
        Start-Sleep -Milliseconds $delay
        $delay = [Math]::Min(1000, [Math]::Max(100, $delay * 2))
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out waiting for CMA bridge at $baseUrl"
}

function Get-MinecraftProcess {
    $gameRootNeedle = $GameRoot.Replace('\', '\\')
    $candidates = @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and ($_.CommandLine -like "*$GameRoot*" -or $_.CommandLine -like "*$gameRootNeedle*") })
    if ($candidates.Count -eq 0) {
        $visible = @(Get-Process -Name java, javaw -ErrorAction SilentlyContinue |
            Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle -like 'Minecraft*1.18.2*' })
        if ($visible.Count -eq 1) {
            return $visible[0]
        }
        return $null
    }
    $process = Get-Process -Id $candidates[0].ProcessId -ErrorAction SilentlyContinue
    return $process
}

function Set-MinecraftForeground {
    if (-not $KeepForeground) {
        return
    }
    $process = Get-MinecraftProcess
    if ($null -eq $process -or $process.MainWindowHandle -eq 0) {
        throw "Unable to identify the Minecraft window for $InstanceName"
    }
    [void][CmaFastSessionWindow]::ShowWindowAsync($process.MainWindowHandle, 9)
    [void][CmaFastSessionWindow]::SetForegroundWindow($process.MainWindowHandle)
}

function Invoke-CmaAction {
    param(
        [string]$Action,
        $Arguments = ([ordered]@{}),
        [int]$TimeoutTicks = 1200,
        [int]$WallTimeoutSeconds = 180
    )
    $requestId = [Guid]::NewGuid().ToString()
    $body = [ordered]@{
        protocolVersion = 1
        requestId = $requestId
        action = $Action
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $started = [System.Diagnostics.Stopwatch]::StartNew()
    $null = Invoke-Bridge POST '/v1/actions' $body
    Write-SessionEvent 'action.submit' $Action @{
        requestId = $requestId
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }

    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WallTimeoutSeconds)
    $delay = 25
    do {
        $response = Invoke-Bridge GET "/v1/requests/$requestId"
        if ($null -ne $response.result -and $response.result.status -in $terminalStatuses) {
            $started.Stop()
            Write-SessionEvent 'action.complete' "$Action -> $($response.result.status)" @{
                requestId = $requestId
                elapsedMilliseconds = $started.Elapsed.TotalMilliseconds
                result = $response.result
            }
            return $response.result
        }
        Start-Sleep -Milliseconds $delay
        $delay = [Math]::Min(150, $delay + 25)
    } while ([DateTimeOffset]::UtcNow -lt $deadline)

    try { $null = Invoke-Bridge POST "/v1/requests/$requestId/cancel" ([ordered]@{}) } catch {}
    throw "CMA action $Action exceeded its wall-clock timeout"
}

function Get-FreshObservation {
    param([string]$Reason)
    $capture = Invoke-CmaAction 'observe.capture' ([ordered]@{ reason = $Reason }) 1200 180
    if ($capture.status -ne 'SUCCEEDED') {
        throw "Observation failed: $($capture.message)"
    }
    return (Invoke-Bridge GET '/v1/observations/latest').observation
}

function Find-Widget {
    param($Observation, [string]$Text)
    return @($Observation.widgets | Where-Object {
        $_.text -eq $Text -and $_.visible -and $_.active -and $_.actionable
    }) | Select-Object -First 1
}

function Click-CurrentWidget {
    param($Observation, [string]$Text)
    $widget = Find-Widget $Observation $Text
    if ($null -eq $widget) {
        throw "Unable to find active '$Text' on $($Observation.screen.className)"
    }
    $result = Invoke-CmaAction 'observe.click_current' ([ordered]@{
        elementId = [string]$widget.id
        button = 0
    }) 1200 180
    if ($result.status -ne 'SUCCEEDED') {
        throw "Unable to click '$Text': $($result.message)"
    }
}

function Enter-OnlyWorld {
    $observation = Get-FreshObservation 'fast-session-entry'
    if ($observation.player.present) {
        return $observation
    }

    if ($observation.screen.className -notlike '*SelectWorldScreen*') {
        Click-CurrentWidget $observation 'Singleplayer'
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds(30)
        do {
            $observation = Get-FreshObservation 'fast-session-world-list'
            if ($observation.screen.className -like '*SelectWorldScreen*') {
                break
            }
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
    }
    if ($observation.screen.className -notlike '*SelectWorldScreen*') {
        throw "Expected the singleplayer world list, found $($observation.screen.className)"
    }

    $play = Find-Widget $observation 'Play Selected World'
    if ($null -eq $play -or -not $play.active) {
        $select = Invoke-CmaAction 'ui.click' ([ordered]@{
            x = [double]$observation.screen.width / 2.0
            y = 70.0
            button = 0
        }) 1200 180
        if ($select.status -ne 'SUCCEEDED') {
            throw "Unable to select the sole world: $($select.message)"
        }
        $observation = Get-FreshObservation 'fast-session-world-selected'
    }
    Click-CurrentWidget $observation 'Play Selected World'

    $world = Invoke-CmaAction 'wait.world' ([ordered]@{
        timeoutTicks = [Math]::Min(144000, $WorldTimeoutSeconds * 20)
    }) ([Math]::Min(144000, $WorldTimeoutSeconds * 20)) $WorldTimeoutSeconds
    if ($world.status -ne 'SUCCEEDED') {
        throw "World load failed: $($world.message)"
    }
    return Get-FreshObservation 'fast-session-world-ready'
}

function Read-Sequence {
    if ([string]::IsNullOrWhiteSpace($SequencePath)) {
        throw 'The run operation requires -SequencePath.'
    }
    $resolved = (Resolve-Path -LiteralPath $SequencePath).Path
    $document = Get-Content -LiteralPath $resolved -Raw | ConvertFrom-Json
    $stepsProperty = if ($document -isnot [Array]) { $document.PSObject.Properties['steps'] } else { $null }
    $steps = if ($document -is [Array]) {
        @($document)
    } elseif ($null -ne $stepsProperty) {
        @($stepsProperty.Value)
    } else {
        @()
    }
    if ($steps.Count -eq 0 -or $steps.Count -gt 512) {
        throw 'A fast sequence must contain between 1 and 512 steps.'
    }
    return $steps
}

function Invoke-Sequence {
    param($Steps)
    $results = [System.Collections.Generic.List[object]]::new()
    foreach ($step in $Steps) {
        $actionProperty = $step.PSObject.Properties['action']
        if ($null -eq $actionProperty -or [string]::IsNullOrWhiteSpace([string]$actionProperty.Value)) {
            throw 'Every fast-sequence step requires an action.'
        }
        $argumentsProperty = $step.PSObject.Properties['arguments']
        $timeoutProperty = $step.PSObject.Properties['timeoutTicks']
        $wallTimeoutProperty = $step.PSObject.Properties['wallTimeoutSeconds']
        $idProperty = $step.PSObject.Properties['id']
        $continueProperty = $step.PSObject.Properties['continueOnFailure']
        $arguments = if ($null -eq $argumentsProperty -or $null -eq $argumentsProperty.Value) {
            [ordered]@{}
        } else {
            $argumentsProperty.Value
        }
        $timeoutTicks = if ($null -eq $timeoutProperty) { 1200 } else { [int]$timeoutProperty.Value }
        $wallTimeout = if ($null -eq $wallTimeoutProperty) { 180 } else { [int]$wallTimeoutProperty.Value }
        $result = Invoke-CmaAction ([string]$actionProperty.Value) $arguments $timeoutTicks $wallTimeout
        $results.Add([ordered]@{
            id = if ($null -eq $idProperty) { '' } else { [string]$idProperty.Value }
            action = [string]$actionProperty.Value
            result = $result
        })
        $continue = $null -ne $continueProperty -and [bool]$continueProperty.Value
        if ($result.status -ne 'SUCCEEDED' -and -not $continue) {
            break
        }
    }
    return @($results)
}

$overall = [System.Diagnostics.Stopwatch]::StartNew()
$launched = $false
try {
    Write-SessionEvent 'session.start' "Preparing $InstanceName" @{
        operation = $Operation
        instanceId = $resolvedInstanceId
        gameRoot = $GameRoot
        baseUrl = $baseUrl
        enterOnlyWorld = $EnterOnlyWorld
        keepForeground = $KeepForeground
    }
    if (-not (Test-BridgeReady)) {
        Write-SessionEvent 'instance.launch' "Launching $resolvedInstanceId through Prism" $null
        $launchArguments = @{
            Instance = $resolvedInstanceId
            PrismRoot = $PrismRoot
        }
        if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) {
            $launchArguments.PrismLauncher = $PrismLauncher
        }
        $launch = (& $prismControl launch @launchArguments) | ConvertFrom-Json
        $launched = [bool]$launch.requestSubmitted
        $resolvedInstanceId = [string]$launch.instance.instanceId
    }

    $status = Wait-Bridge $LaunchTimeoutSeconds
    Set-MinecraftForeground
    $observation = if ($EnterOnlyWorld) { Enter-OnlyWorld } else { Get-FreshObservation 'fast-session-ready' }
    Set-MinecraftForeground

    $sequenceResults = @()
    if ($Operation -eq 'run') {
        $sequenceResults = Invoke-Sequence (Read-Sequence)
    }

    $overall.Stop()
    $report = [ordered]@{
        schemaVersion = 1
        sessionId = $sessionId
        status = 'SUCCEEDED'
        operation = $Operation
        instanceName = $InstanceName
        instanceId = $resolvedInstanceId
        gameRoot = $GameRoot
        launched = $launched
        elapsedMilliseconds = $overall.Elapsed.TotalMilliseconds
        bridge = $status
        ready = [ordered]@{
            playerPresent = [bool]$observation.player.present
            dimension = [string]$observation.player.dimension
            screen = [string]$observation.screen.className
            frameId = [long]$observation.frameId
        }
        sequenceResults = $sequenceResults
        logPath = $logPath
    }
    Write-AtomicJson $resultPath $report
    Write-SessionEvent 'session.complete' "Fast session completed in $([Math]::Round($overall.Elapsed.TotalSeconds, 3)) seconds" @{
        resultPath = $resultPath
        launched = $launched
        steps = $sequenceResults.Count
    }
    $report | ConvertTo-Json -Depth 50
} catch {
    $overall.Stop()
    $failure = [ordered]@{
        schemaVersion = 1
        sessionId = $sessionId
        status = 'FAILED'
        operation = $Operation
        instanceName = $InstanceName
        launched = $launched
        elapsedMilliseconds = $overall.Elapsed.TotalMilliseconds
        error = $_.Exception.Message
        logPath = $logPath
    }
    Write-AtomicJson $resultPath $failure
    Write-SessionEvent 'session.failed' $_.Exception.Message @{ resultPath = $resultPath }
    throw
}
