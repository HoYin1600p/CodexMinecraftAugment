[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('health', 'status', 'actions', 'submit', 'result', 'results', 'cancel', 'reset')]
    [string]$Operation,
    [string]$BaseUrl = '',
    [string]$TokenFile = '',
    [string]$Action = '',
    [string]$ArgumentsJson = '{}',
    [string]$RequestId = '',
    [ValidateRange(1, 1728000)][int]$TimeoutTicks = 1200,
    [ValidateRange(1, 256)][int]$Limit = 64
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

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
        [string]$Body = ''
    )

    $parameters = @{
        Uri = $BaseUrl + $Path
        Method = $Method
        Headers = $headers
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
        throw "CMA bridge request failed: $details"
    }
}

switch ($Operation) {
    'health' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/health'
    }
    'status' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/status'
    }
    'actions' {
        $result = Invoke-CmaBridgeRequest -Method GET -Path '/v1/actions'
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
}

$result | ConvertTo-Json -Depth 30
