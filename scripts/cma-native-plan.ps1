[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('submit', 'run', 'status', 'wait', 'events', 'cancel', 'list')]
    [string]$Operation,
    [string]$PlanPath = '',
    [string]$PlanId = '',
    [string]$BaseUrl = $(if ($env:CMA_BASE_URL) { $env:CMA_BASE_URL } else { 'http://127.0.0.1:47653' }),
    [string]$TokenFile = $env:CMA_TOKEN_FILE,
    [ValidateRange(0, 60000)][int]$WaitMillis = 25000,
    [ValidateRange(0, [long]::MaxValue)][long]$AfterSequence = 0,
    [ValidateRange(1, 256)][int]$Limit = 64,
    [switch]$Compact
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$BaseUrl = $BaseUrl.TrimEnd('/')
if ([string]::IsNullOrWhiteSpace($TokenFile)) {
    throw 'Specify -TokenFile or set CMA_TOKEN_FILE.'
}
$resolvedToken = (Resolve-Path -LiteralPath $TokenFile).Path
$token = (Get-Content -LiteralPath $resolvedToken -Raw).Trim()
if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
    throw "Malformed CMA bridge token file: $resolvedToken"
}
$headers = @{ Authorization = "Bearer $token"; Accept = 'application/json' }

function Invoke-PlanRequest {
    param([string]$Method, [string]$Path, [string]$Body = '')
    $parameters = @{ Uri = $BaseUrl + $Path; Method = $Method; Headers = $headers }
    if ($Method -eq 'POST') {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body
    }
    try {
        return Invoke-RestMethod @parameters
    } catch {
        $detail = if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
            $_.ErrorDetails.Message
        } else {
            $_.Exception.Message
        }
        throw "CMA native plan request failed: $detail"
    }
}

function Assert-PlanId {
    if ($PlanId -notmatch '^[0-9a-fA-F-]{36}$') {
        throw 'PlanId must be a UUID returned by submit.'
    }
}

function Wait-PlanTerminal {
    do {
        $snapshot = Invoke-PlanRequest GET "/v1/plans/$PlanId`?waitMillis=$WaitMillis"
        $status = [string]$snapshot.plan.status
    } while ($status -notin @('SUCCEEDED', 'FAILED', 'CANCELLED', 'NEEDS_ATTENTION'))
    return $snapshot
}

switch ($Operation) {
    { $_ -in 'submit', 'run' } {
        if ([string]::IsNullOrWhiteSpace($PlanPath)) { throw "PlanPath is required for $Operation." }
        $resolvedPlan = (Resolve-Path -LiteralPath $PlanPath).Path
        $plan = Get-Content -LiteralPath $resolvedPlan -Raw | ConvertFrom-Json
        if ([string]::IsNullOrWhiteSpace($PlanId)) { $PlanId = [Guid]::NewGuid().ToString() }
        Assert-PlanId
        $body = [ordered]@{ protocolVersion = 1; planId = $PlanId; plan = $plan } |
            ConvertTo-Json -Depth 50 -Compress
        $result = Invoke-PlanRequest POST '/v1/plans' $body
        # run: one process submits and returns only the terminal snapshot (status, message, saved variables).
        if ($Operation -eq 'run') { $result = Wait-PlanTerminal }
    }
    'status' {
        Assert-PlanId
        $result = Invoke-PlanRequest GET "/v1/plans/$PlanId"
    }
    'wait' {
        Assert-PlanId
        $result = Wait-PlanTerminal
    }
    'events' {
        Assert-PlanId
        $result = Invoke-PlanRequest GET "/v1/plans/$PlanId/events?after=$AfterSequence&limit=$Limit&waitMillis=$WaitMillis"
    }
    'cancel' {
        Assert-PlanId
        $result = Invoke-PlanRequest POST "/v1/plans/$PlanId/cancel" '{}'
    }
    'list' {
        $result = Invoke-PlanRequest GET "/v1/plans?limit=$Limit"
    }
}

$depth = 50
if ($Compact) {
    $result | ConvertTo-Json -Depth $depth -Compress
} else {
    $result | ConvertTo-Json -Depth $depth
}
