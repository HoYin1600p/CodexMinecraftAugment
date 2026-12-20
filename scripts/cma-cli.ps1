[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet(
        'ready', 'health', 'status', 'actions', 'schema', 'submit', 'invoke', 'result', 'results',
        'cancel', 'reset', 'arm', 'disarm', 'events', 'observation', 'image', 'artifacts', 'artifact'
    )]
    [string]$Operation,
    # -InstanceName resolves the live bridge URL and token like cma-agent.ps1; explicit -BaseUrl/-TokenFile win.
    [string]$InstanceName = '',
    [string]$PrismRoot = '',
    [string]$BaseUrl = '',
    [string]$TokenFile = '',
    [string]$Action = '',
    [string]$ArgumentsJson = '{}',
    [string]$RequestId = '',
    [long]$AfterSequence = 0,
    [ValidateRange(0, 60000)][int]$WaitMillis = 0,
    [string]$Category = '',
    [string]$ArtifactId = '',
    [string]$OutputPath = '',
    [ValidateRange(1, 1728000)][int]$TimeoutTicks = 1200,
    [ValidateRange(1, 3600)][int]$WallTimeoutSeconds = 180,
    [ValidateRange(1, 3600)][int]$RequestTimeoutSeconds = 15,
    [switch]$Compact,
    [ValidateRange(1, 256)][int]$Limit = 64
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not [string]::IsNullOrWhiteSpace($InstanceName) -and ([string]::IsNullOrWhiteSpace($BaseUrl) -or [string]::IsNullOrWhiteSpace($TokenFile))) {
    . (Join-Path $PSScriptRoot 'cma-instance-bridge.ps1')
    $bridge = Resolve-CmaInstanceBridge -InstanceName $InstanceName -PrismRoot $PrismRoot
    if ([string]::IsNullOrWhiteSpace($BaseUrl)) { $BaseUrl = $bridge.BaseUrl }
    if ([string]::IsNullOrWhiteSpace($TokenFile)) { $TokenFile = $bridge.TokenFile }
}

if ([string]::IsNullOrWhiteSpace($BaseUrl)) {
    $BaseUrl = if ($env:CMA_BASE_URL) { $env:CMA_BASE_URL } else { 'http://127.0.0.1:47653' }
}
$BaseUrl = $BaseUrl.TrimEnd('/')

if ([string]::IsNullOrWhiteSpace($TokenFile)) {
    $TokenFile = $env:CMA_TOKEN_FILE
}
if ([string]::IsNullOrWhiteSpace($TokenFile)) {
    throw 'Specify -TokenFile or set CMA_TOKEN_FILE to the instance config/cma/bridge-token.txt path.'
}
$resolvedTokenFile = (Resolve-Path -LiteralPath $TokenFile).Path
$token = (Get-Content -LiteralPath $resolvedTokenFile -Raw).Trim()
if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
    throw "Malformed CMA bridge token file: $resolvedTokenFile"
}

$headers = @{
    Authorization = "Bearer $token"
    Accept = 'application/json'
}

function Invoke-CmaBridgeRequest {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$Body = '',
        [int]$TimeoutSeconds = 0
    )

    $effectiveTimeout = if ($TimeoutSeconds -gt 0) {
        [Math]::Max(1, $TimeoutSeconds)
    } elseif ($Path -match '(?:[?&])waitMillis=(\d+)') {
        [Math]::Max(2, [int][Math]::Ceiling([int]$Matches[1] / 1000.0) + 5)
    } else {
        [Math]::Max(1, $RequestTimeoutSeconds)
    }
    $parameters = @{
        Uri = $BaseUrl + $Path
        Method = $Method
        Headers = $headers
        TimeoutSec = $effectiveTimeout
    }
    if ($Method -eq 'POST') {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body
    }
    try {
        return Invoke-RestMethod @parameters
    } catch {
        $details = if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
            $_.ErrorDetails.Message
        } else {
            $_.Exception.Message
        }
        if (-not ($_.Exception.PSObject.Properties['Response'] -and $null -ne $_.Exception.Response) -and
                $null -ne (Get-Variable -Name CmaLastBridgeGameRoot -Scope Script -ErrorAction SilentlyContinue)) {
            # Connection-level failure for an instance resolved by name: a pre-launch updater window may be holding startup.
            Assert-CmaNoPrelaunchUpdater -GameRoot $script:CmaLastBridgeGameRoot
        }
        throw "CMA bridge request failed: $details"
    }
}

function Save-CmaBridgeFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Destination,
        [int]$TimeoutSeconds = 0
    )

    $effectiveTimeout = if ($TimeoutSeconds -gt 0) { [Math]::Max(1, $TimeoutSeconds) } else { [Math]::Max(1, $RequestTimeoutSeconds) }
    $resolvedDestination = [System.IO.Path]::GetFullPath($Destination)
    $parent = Split-Path -Parent $resolvedDestination
    if (-not [string]::IsNullOrWhiteSpace($parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    try {
        Invoke-WebRequest -Uri ($BaseUrl + $Path) -Headers $headers -OutFile $resolvedDestination -UseBasicParsing -TimeoutSec $effectiveTimeout
    } catch {
        $details = if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
            $_.ErrorDetails.Message
        } else {
            $_.Exception.Message
        }
        throw "CMA bridge download failed: $details"
    }
    return [ordered]@{
        path = $resolvedDestination
        bytes = (Get-Item -LiteralPath $resolvedDestination).Length
        sha256 = (Get-FileHash -LiteralPath $resolvedDestination -Algorithm SHA256).Hash
    }
}

switch ($Operation) {
    'ready' {
        $health = Invoke-CmaBridgeRequest -Method GET -Path '/v1/health'
        $status = Invoke-CmaBridgeRequest -Method GET -Path '/v1/status'
        $phase = if ($status.PSObject.Properties.Name -contains 'lifecyclePhase') {
            [string]$status.lifecyclePhase
        } else {
            ''
        }
        if ([string]::IsNullOrWhiteSpace($phase)) {
            $bridgeVar = Get-Variable -Name bridge -ErrorAction SilentlyContinue
            $fallbackGameRoot = if ($null -ne $bridgeVar -and $null -ne $bridgeVar.Value -and $bridgeVar.Value.PSObject.Properties['GameRoot']) {
                [string]$bridgeVar.Value.GameRoot
            } else {
                $lastRootVar = Get-Variable -Name CmaLastBridgeGameRoot -Scope Script -ErrorAction SilentlyContinue
                if ($null -ne $lastRootVar) { [string]$lastRootVar.Value } else { '' }
            }
            if (-not [string]::IsNullOrWhiteSpace($fallbackGameRoot)) {
                try {
                    if (-not (Get-Command -Name Get-CmaRuntimeRegistryPath -ErrorAction SilentlyContinue)) {
                        . (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
                    }
                    $regPath = Get-CmaRuntimeRegistryPath -GameRoot $fallbackGameRoot
                    if (Test-Path -LiteralPath $regPath -PathType Leaf) {
                        $reg = Get-Content -LiteralPath $regPath -Raw | ConvertFrom-Json
                        if ($null -ne $reg.PSObject.Properties['lifecyclePhase']) {
                            $phase = [string]$reg.lifecyclePhase
                        }
                    }
                } catch { }
            }
        }
        $result = [ordered]@{
            ready = [bool]$health.running -and [bool]$status.running -and [bool]$status.armed
            authenticated = $true
            protocolVersion = $health.protocolVersion
            endpoint = $BaseUrl
            lifecyclePhase = $phase
            running = [bool]$status.running
            armed = [bool]$status.armed
            multiplayerConnected = [bool]$status.multiplayerConnected
            queueDepth = [int]$status.queueDepth
            tokenFile = $resolvedTokenFile
            guidance = if (-not [bool]$status.armed) {
                'Bridge is authenticated and running but disarmed. Use /cma bridge arm locally, or enable autoArmOnStart only in an isolated automation instance.'
            } else {
                'Bridge is authenticated, running, and armed.'
            }
        }
    }
    'health' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/health'
    }
    'status' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/status'
    }
    'actions' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/actions'
    }
    'schema' {
        if ([string]::IsNullOrWhiteSpace($Action)) {
            throw 'The schema operation requires -Action.'
        }
        $encodedAction = [Uri]::EscapeDataString($Action)
        $result = Invoke-CmaBridgeRequest -Method GET -Path "/v1/actions/$encodedAction"
    }
    'submit' {
        if ([string]::IsNullOrWhiteSpace($Action)) {
            throw 'The submit operation requires -Action.'
        }
        try {
            $arguments = $ArgumentsJson | ConvertFrom-Json
        } catch {
            throw '-ArgumentsJson must contain one valid JSON object.'
        }
        if ($null -eq $arguments -or $arguments -is [Array] -or $arguments -is [ValueType] -or $arguments -is [string]) {
            throw '-ArgumentsJson must contain one JSON object.'
        }
        if ([string]::IsNullOrWhiteSpace($RequestId)) {
            $RequestId = [Guid]::NewGuid().ToString()
        } else {
            $RequestId = ([Guid]$RequestId).ToString()
        }
        $body = [ordered]@{
            protocolVersion = 1
            requestId = $RequestId
            action = $Action
            arguments = $arguments
            timeoutTicks = $TimeoutTicks
        } | ConvertTo-Json -Depth 30 -Compress
        $result = Invoke-CmaBridgeRequest -Method POST -Path '/v1/actions' -Body $body
    }
    'invoke' {
        if ([string]::IsNullOrWhiteSpace($Action)) {
            throw 'The invoke operation requires -Action.'
        }
        try {
            $arguments = $ArgumentsJson | ConvertFrom-Json
        } catch {
            throw '-ArgumentsJson must contain one valid JSON object.'
        }
        if ($null -eq $arguments -or $arguments -is [Array] -or $arguments -is [ValueType] -or $arguments -is [string]) {
            throw '-ArgumentsJson must contain one JSON object.'
        }
        $requestUuid = if ([string]::IsNullOrWhiteSpace($RequestId)) {
            [Guid]::NewGuid().ToString()
        } else {
            ([Guid]$RequestId).ToString()
        }
        $body = [ordered]@{
            protocolVersion = 1
            requestId = $requestUuid
            action = $Action
            arguments = $arguments
            timeoutTicks = $TimeoutTicks
        } | ConvertTo-Json -Depth 30 -Compress
        $submitTimeout = [Math]::Max(1, [Math]::Min($RequestTimeoutSeconds, $WallTimeoutSeconds))
        $null = Invoke-CmaBridgeRequest -Method POST -Path '/v1/actions' -Body $body -TimeoutSeconds $submitTimeout

        $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WallTimeoutSeconds)
        $result = $null
        do {
            $remainingMs = ($deadline - [DateTimeOffset]::UtcNow).TotalMilliseconds
            if ($remainingMs -le 0) { break }
            $pollMillis = [Math]::Min(10000, [Math]::Max(250, [int]($remainingMs - 500)))
            $remainingWallSeconds = [Math]::Max(1, [int][Math]::Ceiling($remainingMs / 1000.0))
            $pollTimeout = [Math]::Max(2, [Math]::Min($remainingWallSeconds, [int][Math]::Ceiling($pollMillis / 1000.0) + 5))
            $response = Invoke-CmaBridgeRequest -Method GET -Path "/v1/requests/${requestUuid}?waitMillis=$pollMillis" -TimeoutSeconds $pollTimeout
            if ($null -ne $response.result -and $response.result.status -notin @('QUEUED', 'RUNNING')) {
                $result = if ($Compact) {
                    $compactResult = [ordered]@{
                        requestId = $requestUuid
                        action = $Action
                        status = $response.result.status
                        message = $response.result.message
                        data = $response.result.data
                    }
                    # what happened to the player since the last finished result (falls, deaths, screens)
                    if ($null -ne $response.result.PSObject.Properties['incidents']) {
                        $compactResult.incidents = $response.result.incidents
                    }
                    $compactResult
                } else {
                    $response.result
                }
                break
            }
        } while ([DateTimeOffset]::UtcNow -lt $deadline)

        if ($null -eq $result) {
            $cancelTimeout = [Math]::Max(1, [Math]::Min(3, $RequestTimeoutSeconds))
            try { $null = Invoke-CmaBridgeRequest -Method POST -Path "/v1/requests/$requestUuid/cancel" -Body '{}' -TimeoutSeconds $cancelTimeout } catch {}
            throw "CMA action $Action exceeded its $WallTimeoutSeconds second wall-clock timeout."
        }
    }
    'result' {
        if ([string]::IsNullOrWhiteSpace($RequestId)) {
            throw 'The result operation requires -RequestId.'
        }
        $requestUuid = ([Guid]$RequestId).ToString()
        $result = Invoke-CmaBridgeRequest -Method GET -Path "/v1/requests/$requestUuid"
    }
    'results' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path "/v1/results?limit=$Limit"
    }
    'cancel' {
        if ([string]::IsNullOrWhiteSpace($RequestId)) {
            throw 'The cancel operation requires -RequestId.'
        }
        $requestUuid = ([Guid]$RequestId).ToString()
        $result = Invoke-CmaBridgeRequest -Method POST -Path "/v1/requests/$requestUuid/cancel" -Body '{}'
    }
    'reset' {
        $result = Invoke-CmaBridgeRequest -Method POST -Path '/v1/reset' -Body '{}'
    }
    'arm' {
        $result = Invoke-CmaBridgeRequest -Method POST -Path '/v1/auth/arm' -Body '{}'
    }
    'disarm' {
        $result = Invoke-CmaBridgeRequest -Method POST -Path '/v1/auth/disarm' -Body '{}'
    }
    'events' {
        if ($AfterSequence -lt 0) {
            throw '-AfterSequence must not be negative.'
        }
        $eventsTimeout = if ($WaitMillis -gt 0) {
            [Math]::Max(2, [int][Math]::Ceiling($WaitMillis / 1000.0) + 5)
        } else {
            [Math]::Max(1, $RequestTimeoutSeconds)
        }
        $result = Invoke-CmaBridgeRequest -Method GET -Path (
            "/v1/events?after=$AfterSequence&limit=$Limit&waitMillis=$WaitMillis"
        ) -TimeoutSeconds $eventsTimeout
    }
    'observation' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/observations/latest'
    }
    'image' {
        if ([string]::IsNullOrWhiteSpace($OutputPath)) {
            throw 'The image operation requires -OutputPath.'
        }
        $result = Save-CmaBridgeFile -Path '/v1/observations/latest/image' -Destination $OutputPath
    }
    'artifacts' {
        if ([string]::IsNullOrWhiteSpace($Category)) {
            $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/artifacts'
        } else {
            $encodedCategory = [Uri]::EscapeDataString($Category)
            $result = Invoke-CmaBridgeRequest -Method GET -Path "/v1/artifacts?category=$encodedCategory&limit=$Limit"
        }
    }
    'artifact' {
        if ($ArtifactId -notmatch '^[A-Fa-f0-9]{64}$') {
            throw 'The artifact operation requires a 64-character -ArtifactId.'
        }
        if ([string]::IsNullOrWhiteSpace($OutputPath)) {
            throw 'The artifact operation requires -OutputPath.'
        }
        $result = Save-CmaBridgeFile -Path "/v1/artifacts/$($ArtifactId.ToUpperInvariant())" `
            -Destination $OutputPath
    }
}

$result | ConvertTo-Json -Depth 30
