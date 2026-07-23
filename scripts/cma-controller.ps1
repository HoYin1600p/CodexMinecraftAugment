[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$TokenFile,
    [string]$BaseUrl = 'http://127.0.0.1:47653',
    [string]$Workspace = '',
    [ValidateRange(100, 25000)][int]$EventWaitMillis = 1000,
    [ValidateRange(1, 60)][int]$ReconnectDelaySeconds = 2,
    [bool]$DownloadObservations = $true
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($Workspace)) {
    $Workspace = Join-Path (Split-Path -Parent $PSScriptRoot) 'controller-runtime'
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

@(
    $Workspace,
    $inboxDirectory,
    $processedDirectory,
    $failedDirectory,
    $observationDirectory,
    $logDirectory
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
    Move-Item -LiteralPath $temporary -Destination $Path -Force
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
        [string]$Body = ''
    )

    $parameters = @{
        Uri = $BaseUrl + $Path
        Method = $Method
        Headers = Get-BridgeHeaders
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
        [Parameter(Mandatory = $true)][string]$Destination
    )

    $temporary = "$Destination.tmp"
    $response = Invoke-WebRequest -Uri ($BaseUrl + $Path) -Headers (Get-BridgeHeaders) `
        -OutFile $temporary -UseBasicParsing
    Move-Item -LiteralPath $temporary -Destination $Destination -Force
    return $response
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
            $download = Save-BridgeFile -Path '/v1/observations/latest/image' -Destination $imagePath
            $actualHash = (Get-FileHash -LiteralPath $imagePath -Algorithm SHA256).Hash
            $expectedHash = [string]$response.observation.image.sha256
            $downloadedFrameId = [long]$download.Headers['X-CMA-Frame-ID']
            if ($downloadedFrameId -eq $frameId -and $actualHash -eq $expectedHash) {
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

$state = Read-ControllerState
$afterSequence = [long]$state.afterSequence
Write-ControllerLog -Type 'controller.started' -Message 'CMA persistent controller started.' `
    -Data @{
        baseUrl = $BaseUrl
        workspace = $Workspace
        afterSequence = $afterSequence
        downloadObservations = $DownloadObservations
    }

try {
    while (-not (Test-Path -LiteralPath $stopPath -PathType Leaf)) {
        Process-Inbox
        try {
            $eventResponse = Invoke-BridgeJson -Method GET -Path (
                "/v1/events?after=$afterSequence&limit=256&waitMillis=$EventWaitMillis"
            )
            if ($eventResponse.truncated) {
                Write-ControllerLog -Type 'events.truncated' `
                    -Message 'The requested event cursor was older than retained bridge history.' `
                    -Data @{
                        requestedAfter = $afterSequence
                        oldestSequence = $eventResponse.oldestSequence
                    }
            }
            foreach ($event in @($eventResponse.events)) {
                Write-ControllerLog -Type 'bridge.event' -Message ([string]$event.type) -Data $event
                $afterSequence = [long]$event.sequence
                if ($DownloadObservations -and $event.type -eq 'observation.completed') {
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
