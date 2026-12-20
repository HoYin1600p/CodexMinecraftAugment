[CmdletBinding()]
param(
    [string]$TokenFile = '',
    [string]$BaseUrl = '',
    [string]$InstanceName = '',
    [string]$GameRoot = '',
    [string]$PrismRoot = '',
    [string]$Workspace = '',
    [ValidateRange(100, 25000)][int]$EventWaitMillis = 1000,
    [ValidateRange(1, 60)][int]$ReconnectDelaySeconds = 2,
    # true/false/1/0 (also $true/$false). [object] so the value binds under pwsh -File, where it arrives as a string.
    [object]$DownloadObservations = $true
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$DownloadObservations = ConvertTo-CmaBool -Value $DownloadObservations -Name 'DownloadObservations'
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')

if (-not [string]::IsNullOrWhiteSpace($InstanceName)) {
    $prismScript = Join-Path $PSScriptRoot 'prism-codex.ps1'
    $resolveArguments = @{ Instance = $InstanceName }
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $resolveArguments.PrismRoot = $PrismRoot }
    $resolved = (& $prismScript resolve @resolveArguments) | ConvertFrom-Json
    $GameRoot = [string]$resolved.instance.gameRoot
}
if (-not [string]::IsNullOrWhiteSpace($GameRoot)) {
    $GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
    if ([string]::IsNullOrWhiteSpace($TokenFile)) {
        $TokenFile = Join-Path $GameRoot 'config/cma/bridge-token.txt'
    }
    if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
        $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
        if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
            $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
            $registryProcess = Get-Process -Id ([int]$registry.processId) -ErrorAction SilentlyContinue
            $address = [string]$registry.bridge.address
            if ($null -ne $registryProcess -and $address -match '^127\.0\.0\.1:\d+$') {
                $BaseUrl = 'http://' + $address
            }
        }
    }
}
if ([string]::IsNullOrWhiteSpace($TokenFile)) {
    throw 'Supply -InstanceName, -GameRoot, or -TokenFile.'
}
if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
    $BaseUrl = 'http://127.0.0.1:47653'
}

if ([string]::IsNullOrWhiteSpace($Workspace)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $Workspace = Get-CmaOperationalDirectory -Name 'controller-runtime'
}
$Workspace = [System.IO.Path]::GetFullPath($Workspace)
$BaseUrl = $BaseUrl.TrimEnd('/')
$TokenFile = (Resolve-Path -LiteralPath $TokenFile).Path

$inboxDirectory = Join-Path $Workspace 'inbox'
$processedDirectory = Join-Path $Workspace 'processed'
$failedDirectory = Join-Path $Workspace 'failed'
$observationDirectory = Join-Path $Workspace 'observations'
$logDirectory = Join-Path $Workspace 'logs'
$statePath = Join-Path $Workspace 'state.json'
$stopPath = Join-Path $Workspace 'stop'
$planWorkspace = Join-Path $Workspace 'plans'
$planInboxDirectory = Join-Path $planWorkspace 'inbox'
$planProcessedDirectory = Join-Path $planWorkspace 'processed'
$planFailedDirectory = Join-Path $planWorkspace 'failed'
$planLogDirectory = Join-Path $planWorkspace 'process-logs'
$planScript = Join-Path $PSScriptRoot 'cma-plan.ps1'

@(
    $Workspace,
    $inboxDirectory,
    $processedDirectory,
    $failedDirectory,
    $observationDirectory,
    $logDirectory,
    $planWorkspace,
    $planInboxDirectory,
    $planProcessedDirectory,
    $planFailedDirectory,
    $planLogDirectory
) | ForEach-Object {
    New-Item -ItemType Directory -Path $_ -Force | Out-Null
}

function Write-ControllerJson {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)]$Value
    )

    $json = $Value | ConvertTo-Json -Depth 40
    $temporary = "$Path.tmp"
    [System.IO.File]::WriteAllText($temporary, $json, [System.Text.UTF8Encoding]::new($false))
    $backup = "$Path.$([Guid]::NewGuid().ToString('N')).bak"
    for ($attempt = 1; $attempt -le 20; $attempt++) {
        try {
            if ([System.IO.File]::Exists($Path)) {
                [System.IO.File]::Replace($temporary, $Path, $backup, $true)
                Remove-Item -LiteralPath $backup -Force -ErrorAction SilentlyContinue
            } else {
                [System.IO.File]::Move($temporary, $Path)
            }
            return
        } catch {
            Remove-Item -LiteralPath $backup -Force -ErrorAction SilentlyContinue
            if ($attempt -eq 20) {
                throw
            }
            Start-Sleep -Milliseconds 25
        }
    }
}

function Write-ControllerLog {
    param(
        [Parameter(Mandatory = $true)][string]$Type,
        [Parameter(Mandatory = $true)][string]$Message,
        $Data = $null
    )

    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    $path = Join-Path $logDirectory ("controller-{0}.jsonl" -f [DateTime]::UtcNow.ToString('yyyy-MM-dd'))
    Add-Content -LiteralPath $path -Value ($record | ConvertTo-Json -Depth 40 -Compress) -Encoding UTF8
}

function Get-BridgeHeaders {
    $token = (Get-Content -LiteralPath $TokenFile -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed CMA bridge token file: $TokenFile"
    }
    return @{
        Authorization = "Bearer $token"
        Accept = 'application/json'
    }
}

function Invoke-BridgeJson {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$Body = '',
        [int]$TimeoutSeconds = 30
    )

    $parameters = @{
        Uri = $BaseUrl + $Path
        Method = $Method
        Headers = Get-BridgeHeaders
        TimeoutSec = [Math]::Max(1, $TimeoutSeconds)
    }
    if ($Method -eq 'POST') {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body
    }
    return Invoke-RestMethod @parameters
}

function Save-BridgeFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Destination,
        [int]$TimeoutSeconds = 30
    )

    $temporary = "$Destination.tmp"
    Invoke-WebRequest -Uri ($BaseUrl + $Path) -Headers (Get-BridgeHeaders) `
        -OutFile $temporary -UseBasicParsing -TimeoutSec ([Math]::Max(1, $TimeoutSeconds))
    Move-Item -LiteralPath $temporary -Destination $Destination -Force
}

function Read-ControllerState {
    if (-not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
        return [ordered]@{
            schemaVersion = 1
            afterSequence = 0
            updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        }
    }
    try {
        $state = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
        if ($null -eq $state.afterSequence -or [long]$state.afterSequence -lt 0) {
            throw 'Invalid event cursor.'
        }
        return $state
    } catch {
        $backup = "$statePath.invalid-$([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))"
        Copy-Item -LiteralPath $statePath -Destination $backup
        Write-ControllerLog -Type 'state.invalid' -Message 'Controller state was invalid; cursor reset.' `
            -Data @{ backup = $backup; error = $_.Exception.Message }
        return [ordered]@{
            schemaVersion = 1
            afterSequence = 0
            updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        }
    }
}

function Save-ControllerState {
    param([Parameter(Mandatory = $true)][long]$AfterSequence)

    Write-ControllerJson -Path $statePath -Value ([ordered]@{
        schemaVersion = 1
        afterSequence = $AfterSequence
        updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        baseUrl = $BaseUrl
    })
}

function Save-LatestObservation {
    try {
        for ($attempt = 1; $attempt -le 3; $attempt++) {
            $response = Invoke-BridgeJson -Method GET -Path '/v1/observations/latest'
            $frameId = [long]$response.observation.frameId
            $manifestPath = Join-Path $observationDirectory ("{0:D12}.json" -f $frameId)
            $imagePath = Join-Path $observationDirectory ("{0:D12}.jpg" -f $frameId)
            Save-BridgeFile -Path '/v1/observations/latest/image' -Destination $imagePath
            $actualHash = (Get-FileHash -LiteralPath $imagePath -Algorithm SHA256).Hash
            $expectedHash = [string]$response.observation.image.sha256
            $confirmation = Invoke-BridgeJson -Method GET -Path '/v1/observations/latest'
            $confirmedFrameId = [long]$confirmation.observation.frameId
            $confirmedHash = [string]$confirmation.observation.image.sha256
            if ($confirmedFrameId -eq $frameId -and $confirmedHash -eq $expectedHash -and
                    $actualHash -eq $expectedHash) {
                Write-ControllerJson -Path $manifestPath -Value $response.observation
                Write-ControllerLog -Type 'observation.saved' -Message "Saved observation frame $frameId." `
                    -Data @{
                        frameId = $frameId
                        manifest = $manifestPath
                        image = $imagePath
                        sha256 = $actualHash
                        attempt = $attempt
                    }
                return
            }
            Remove-Item -LiteralPath $imagePath -Force -ErrorAction SilentlyContinue
        }
        throw 'Observation changed during all three transfer attempts.'
    } catch {
        Write-ControllerLog -Type 'observation.error' -Message 'Unable to retain latest observation.' `
            -Data @{ error = $_.Exception.Message }
    }
}

function Process-Inbox {
    $requests = Get-ChildItem -LiteralPath $inboxDirectory -Filter '*.json' -File |
        Sort-Object Name
    foreach ($file in $requests) {
        $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ')
        $baseName = [System.IO.Path]::GetFileNameWithoutExtension($file.Name)
        try {
            $request = Get-Content -LiteralPath $file.FullName -Raw | ConvertFrom-Json
            $actionProperty = $request.PSObject.Properties['action']
            if ($null -eq $actionProperty -or [string]::IsNullOrWhiteSpace([string]$actionProperty.Value)) {
                throw 'Inbox request must contain action.'
            }
            $requestIdProperty = $request.PSObject.Properties['requestId']
            $requestId = if ($null -eq $requestIdProperty -or
                    [string]::IsNullOrWhiteSpace([string]$requestIdProperty.Value)) {
                [Guid]::NewGuid().ToString()
            } else {
                ([Guid]$requestIdProperty.Value).ToString()
            }
            $timeoutProperty = $request.PSObject.Properties['timeoutTicks']
            $timeoutTicks = if ($null -eq $timeoutProperty) { 1200 } else { [int]$timeoutProperty.Value }
            if ($timeoutTicks -lt 1 -or $timeoutTicks -gt 1728000) {
                throw 'timeoutTicks must be between 1 and 1728000.'
            }
            $argumentsProperty = $request.PSObject.Properties['arguments']
            $arguments = if ($null -eq $argumentsProperty -or $null -eq $argumentsProperty.Value) {
                [pscustomobject]@{}
            } else {
                $argumentsProperty.Value
            }
            $action = [string]$actionProperty.Value
            $body = [ordered]@{
                protocolVersion = 1
                requestId = $requestId
                action = $action
                arguments = $arguments
                timeoutTicks = $timeoutTicks
            } | ConvertTo-Json -Depth 40 -Compress

            Write-ControllerLog -Type 'command.submit' -Message "Submitting $action." `
                -Data @{ requestId = $requestId; action = $action; arguments = $arguments; timeoutTicks = $timeoutTicks }
            $response = Invoke-BridgeJson -Method POST -Path '/v1/actions' -Body $body
            $destination = Join-Path $processedDirectory "$stamp-$baseName.request.json"
            Move-Item -LiteralPath $file.FullName -Destination $destination
            Write-ControllerJson -Path (Join-Path $processedDirectory "$stamp-$baseName.response.json") `
                -Value $response
            Write-ControllerLog -Type 'command.accepted' -Message "Accepted $action." -Data $response
        } catch {
            $destination = Join-Path $failedDirectory "$stamp-$baseName.request.json"
            if (Test-Path -LiteralPath $file.FullName -PathType Leaf) {
                Move-Item -LiteralPath $file.FullName -Destination $destination -Force
            }
            Write-ControllerJson -Path (Join-Path $failedDirectory "$stamp-$baseName.error.json") `
                -Value ([ordered]@{
                    timestamp = [DateTimeOffset]::UtcNow.ToString('o')
                    error = $_.Exception.Message
                    source = $destination
                })
            Write-ControllerLog -Type 'command.failed' -Message "Failed inbox request $($file.Name)." `
                -Data @{ error = $_.Exception.Message; source = $destination }
        }
    }
}

function Quote-ProcessArgument {
    param([Parameter(Mandatory = $true)][string]$Value)
    return '"' + $Value.Replace('"', '\"') + '"'
}

function Invoke-PlanProcess {
    param(
        [Parameter(Mandatory = $true)][ValidateSet('start', 'resume')][string]$Operation,
        [Parameter(Mandatory = $true)][string]$RunId,
        [string]$PlanPath = ''
    )

    if (-not (Test-Path -LiteralPath $planScript -PathType Leaf)) {
        throw "CMA plan runner is missing: $planScript"
    }
    $hostExecutable = (Get-Process -Id $PID).Path
    $arguments = @(
        '-NoProfile',
        '-ExecutionPolicy', 'Bypass',
        '-File', $planScript,
        $Operation,
        '-RunId', $RunId,
        '-TokenFile', $TokenFile,
        '-BaseUrl', $BaseUrl,
        '-Workspace', $planWorkspace,
        '-ParentStopPath', $stopPath
    )
    if ($Operation -eq 'start') {
        $arguments += @('-PlanPath', $PlanPath)
    }
    $argumentLine = ($arguments | ForEach-Object { Quote-ProcessArgument ([string]$_) }) -join ' '
    $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ')
    $stdoutPath = Join-Path $planLogDirectory "$stamp-$RunId.stdout.log"
    $stderrPath = Join-Path $planLogDirectory "$stamp-$RunId.stderr.log"

    Write-ControllerLog -Type 'plan.process_start' -Message "Starting plan $Operation for $RunId." `
        -Data @{
            operation = $Operation
            runId = $RunId
            planPath = $PlanPath
            executable = $hostExecutable
            arguments = $arguments
            stdout = $stdoutPath
            stderr = $stderrPath
        }
    $hidden = Get-CmaHiddenWindowParameters
    $process = Start-Process -FilePath $hostExecutable -ArgumentList $argumentLine `
        -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath `
        -Wait -PassThru @hidden
    Write-ControllerLog -Type 'plan.process_exit' -Message "Plan $RunId exited with $($process.ExitCode)." `
        -Data @{
            operation = $Operation
            runId = $RunId
            exitCode = $process.ExitCode
            stdout = $stdoutPath
            stderr = $stderrPath
        }
    return $process.ExitCode
}

function Resume-UnfinishedPlanRuns {
    $runs = Join-Path $planWorkspace 'runs'
    if (-not (Test-Path -LiteralPath $runs -PathType Container)) {
        return
    }
    Get-ChildItem -LiteralPath $runs -Directory | Sort-Object Name | ForEach-Object {
        $statePath = Join-Path $_.FullName 'state.json'
        if (-not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
            return
        }
        try {
            $runState = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
            if ([string]$runState.status -in @('PENDING', 'RUNNING', 'PAUSED', 'CLEANUP')) {
                $null = Invoke-PlanProcess -Operation resume -RunId ([string]$runState.runId)
            }
        } catch {
            Write-ControllerLog -Type 'plan.resume_error' `
                -Message "Unable to resume plan state at $statePath." `
                -Data @{ error = $_.Exception.Message; statePath = $statePath }
        }
    }
}

function Process-PlanInbox {
    $file = Get-ChildItem -LiteralPath $planInboxDirectory -Filter '*.json' -File |
        Sort-Object Name |
        Select-Object -First 1
    if ($null -eq $file) {
        return
    }

    $stamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ')
    $baseName = [System.IO.Path]::GetFileNameWithoutExtension($file.Name)
    $runId = [Guid]::NewGuid().ToString()
    try {
        $exitCode = Invoke-PlanProcess -Operation start -RunId $runId -PlanPath $file.FullName
        $destinationDirectory = if ($exitCode -in @(0, 2, 3)) {
            $planProcessedDirectory
        } else {
            $planFailedDirectory
        }
        Move-Item -LiteralPath $file.FullName `
            -Destination (Join-Path $destinationDirectory "$stamp-$runId-$baseName.json") -Force
    } catch {
        if (Test-Path -LiteralPath $file.FullName -PathType Leaf) {
            Move-Item -LiteralPath $file.FullName `
                -Destination (Join-Path $planFailedDirectory "$stamp-$runId-$baseName.json") -Force
        }
        Write-ControllerLog -Type 'plan.failed' -Message "Unable to process plan $($file.Name)." `
            -Data @{ error = $_.Exception.Message; runId = $runId; source = $file.FullName }
    }
}

$state = Read-ControllerState
$afterSequence = [long]$state.afterSequence
Write-ControllerLog -Type 'controller.started' -Message 'CMA persistent controller started.' `
    -Data @{
        baseUrl = $BaseUrl
        workspace = $Workspace
        afterSequence = $afterSequence
        downloadObservations = $DownloadObservations
    }

Resume-UnfinishedPlanRuns

try {
    while (-not (Test-Path -LiteralPath $stopPath -PathType Leaf)) {
        Process-PlanInbox
        Process-Inbox
        try {
            $eventTimeout = [Math]::Max(15, [int][Math]::Ceiling($EventWaitMillis / 1000.0) + 10)
            $eventResponse = Invoke-BridgeJson -Method GET -Path (
                "/v1/events?after=$afterSequence&limit=256&waitMillis=$EventWaitMillis"
            ) -TimeoutSeconds $eventTimeout
            if ($eventResponse.truncated) {
                Write-ControllerLog -Type 'events.truncated' `
                    -Message 'The requested event cursor was older than retained bridge history.' `
                    -Data @{
                        requestedAfter = $afterSequence
                        oldestSequence = $eventResponse.oldestSequence
                    }
            }
            foreach ($bridgeEvent in @($eventResponse.events)) {
                Write-ControllerLog -Type 'bridge.event' -Message ([string]$bridgeEvent.type) -Data $bridgeEvent
                $afterSequence = [long]$bridgeEvent.sequence
                if ($DownloadObservations -and $bridgeEvent.type -eq 'observation.completed') {
                    Save-LatestObservation
                }
            }
            if ([long]$eventResponse.latestSequence -gt $afterSequence -and @($eventResponse.events).Count -eq 0) {
                $afterSequence = [long]$eventResponse.latestSequence
            }
            Save-ControllerState -AfterSequence $afterSequence
        } catch {
            Write-ControllerLog -Type 'bridge.unavailable' -Message 'Bridge request failed; retrying.' `
                -Data @{ error = $_.Exception.Message; delaySeconds = $ReconnectDelaySeconds }
            Start-Sleep -Seconds $ReconnectDelaySeconds
        }
    }
} finally {
    if (Test-Path -LiteralPath $stopPath -PathType Leaf) {
        Remove-Item -LiteralPath $stopPath -Force
    }
    Save-ControllerState -AfterSequence $afterSequence
    Write-ControllerLog -Type 'controller.stopped' -Message 'CMA persistent controller stopped.' `
        -Data @{ afterSequence = $afterSequence }
}
