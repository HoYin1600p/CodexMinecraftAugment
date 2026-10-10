[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][int]$Port,
    [Parameter(Mandatory = $true)][string]$Token,
    [Parameter(Mandatory = $true)][string]$StopPath,
    # Appends {action, arguments} as JSON lines for every submitted action (tests inspect what the client sent).
    [string]$ActionLogPath = '',
    # Start at the title screen: no player until screen.create_world or screen.enter_world succeeds.
    [switch]$StartAtTitle
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$listener = [System.Net.HttpListener]::new()
$listener.Prefixes.Add("http://127.0.0.1:$Port/")
$requests = @{}
$actionAttempts = @{}
$frameId = 0L
$playerPresent = -not $StartAtTitle
$imageBytes = [System.Text.Encoding]::ASCII.GetBytes('mock-cma-observation-image')
$imageHash = [Convert]::ToHexString(
    [System.Security.Cryptography.SHA256]::HashData($imageBytes)
)

function Send-Response {
    param(
        $Context,
        [int]$Status,
        [string]$ContentType,
        [byte[]]$Bytes,
        [hashtable]$Headers = @{}
    )

    $Context.Response.StatusCode = $Status
    $Context.Response.ContentType = $ContentType
    $Context.Response.ContentLength64 = $Bytes.Length
    foreach ($entry in $Headers.GetEnumerator()) {
        $Context.Response.Headers[$entry.Key] = [string]$entry.Value
    }
    $Context.Response.OutputStream.Write($Bytes, 0, $Bytes.Length)
    $Context.Response.Close()
}

function Send-Json {
    param($Context, [int]$Status, $Value)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes(
        ($Value | ConvertTo-Json -Depth 30 -Compress)
    )
    Send-Response $Context $Status 'application/json; charset=utf-8' $bytes
}

function New-Argument {
    param(
        [string]$Name,
        [string]$Type,
        [bool]$Required,
        $Default = $null
    )
    return [ordered]@{
        name = $Name
        type = $Type
        required = $Required
        defaultValue = $Default
        minimum = $null
        maximum = $null
        enumValues = @()
        description = 'Mock argument.'
    }
}

function New-Schema {
    param([string]$Name, [bool]$ReadOnly, [array]$Arguments = @(), [string]$FocusRequirement = 'none')
    return [ordered]@{
        name = $Name
        category = 'mock'
        readOnly = $ReadOnly
        summary = 'Mock schema.'
        arguments = $Arguments
        additionalArgumentsIgnored = $true
        focusRequirement = $FocusRequirement
    }
}

$schemas = @(
    New-Schema 'wait.world' $true @(
        New-Argument 'timeoutTicks' 'integer' $false 1200
    )
    New-Schema 'screen.enter_world' $false @(
        New-Argument 'name' 'string' $false ''
        New-Argument 'folderId' 'string' $false ''
        New-Argument 'index' 'integer' $false -1
    )
    New-Schema 'screen.create_world' $false @(
        New-Argument 'name' 'string' $true
        New-Argument 'gameMode' 'string' $false 'survival'
        New-Argument 'cheats' 'boolean' $false $false
        New-Argument 'worldType' 'string' $false 'default'
        New-Argument 'seed' 'string' $false ''
        New-Argument 'generateStructures' 'boolean' $false $true
    )
    New-Schema 'inventory.inspect' $true
    New-Schema 'input.catalog' $true
    New-Schema 'observe.capture' $true @(
        New-Argument 'reason' 'string' $false 'scenario'
    )
    New-Schema 'render.status' $true
    New-Schema 'assert.not_frozen' $true
    New-Schema 'diagnostics.snapshot' $true
    New-Schema 'assert.mod' $true @(
        New-Argument 'modId' 'string' $true
        New-Argument 'loaded' 'boolean' $false $true
    )
    New-Schema 'wait.stable_frames' $true @(
        New-Argument 'maximumMilliseconds' 'number' $false 50.0
        New-Argument 'consecutiveFrames' 'integer' $false 20
        New-Argument 'timeoutTicks' 'integer' $false 1200
    )
    New-Schema 'benchmark.status' $true
    New-Schema 'benchmark.configure' $false @(
        New-Argument 'speed' 'number' $false 12.0
        New-Argument 'preloadRuns' 'integer' $false 2
        New-Argument 'warmupTicks' 'integer' $false 200
        New-Argument 'maxTrialTicks' 'integer' $false 1200
        New-Argument 'compareCycles' 'integer' $false 3
        New-Argument 'frameCsv' 'boolean' $false $true
        New-Argument 'forceSpectator' 'boolean' $false $true
    )
    New-Schema 'benchmark.run' $false @(
        New-Argument 'mode' 'string' $true
        New-Argument 'profile' 'string' $true
        New-Argument 'count' 'integer' $false 1
        New-Argument 'routeFile' 'string' $false ''
        New-Argument 'timeoutTicks' 'integer' $false 144000
        New-Argument 'disableAfter' 'boolean' $false $true
    )
    New-Schema 'benchmark.abort' $false
    New-Schema 'key.release_all' $false
    New-Schema 'world.turn' $false @(
        New-Argument 'yawDelta' 'number' $true
        New-Argument 'pitchDelta' 'number' $false 0
    )
)

try {
    $listener.Start()
    while (-not (Test-Path -LiteralPath $StopPath -PathType Leaf)) {
        $async = $listener.BeginGetContext($null, $null)
        while (-not $async.AsyncWaitHandle.WaitOne(100)) {
            if (Test-Path -LiteralPath $StopPath -PathType Leaf) {
                break
            }
        }
        if (-not $async.IsCompleted) {
            continue
        }
        $context = $listener.EndGetContext($async)
        try {
            if ($context.Request.Headers['Authorization'] -ne "Bearer $Token") {
                Send-Json $context 401 @{ error = 'unauthorized' }
                continue
            }
            $method = $context.Request.HttpMethod
            $path = $context.Request.Url.AbsolutePath
            if ($method -eq 'GET' -and $path -eq '/v1/health') {
                Send-Json $context 200 @{ protocolVersion = 1; status = 'ok' }
                continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/status') {
                Send-Json $context 200 @{
                    protocolVersion = 1
                    running = $true
                    armed = $true
                    maxTimeoutTicks = 144000
                }
                continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/actions') {
                Send-Json $context 200 @{
                    protocolVersion = 1
                    actions = @($schemas.name)
                    readOnlyActions = @($schemas | Where-Object readOnly | ForEach-Object name)
                    schemas = $schemas
                }
                continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/events') {
                Send-Json $context 200 @{
                    protocolVersion = 1
                    oldestSequence = 1
                    latestSequence = 0
                    truncated = $false
                    events = @()
                }
                continue
            }
            if ($method -eq 'POST' -and $path -eq '/v1/actions') {
                $reader = [System.IO.StreamReader]::new(
                    $context.Request.InputStream,
                    $context.Request.ContentEncoding
                )
                $body = $reader.ReadToEnd() | ConvertFrom-Json
                $reader.Dispose()
                $requestId = [string]$body.requestId
                $action = [string]$body.action
                if (-not $actionAttempts.ContainsKey($action)) {
                    $actionAttempts[$action] = 0
                }
                $actionAttempts[$action]++
                $status = if ($action -eq 'diagnostics.snapshot' -and
                        $actionAttempts[$action] -eq 1) {
                    'FAILED'
                } else {
                    'SUCCEEDED'
                }
                if ($action -eq 'observe.capture') {
                    $frameId++
                }
                $resultData = @{}
                if ($ActionLogPath) {
                    Add-Content -LiteralPath $ActionLogPath -Encoding utf8NoBOM -Value (
                        [ordered]@{ action = $action; arguments = $body.arguments } | ConvertTo-Json -Depth 10 -Compress)
                }
                if ($action -eq 'screen.create_world') {
                    $worldArguments = $body.arguments
                    $property = { param($Name, $Default) if ($null -ne $worldArguments.PSObject.Properties[$Name]) { $worldArguments.$Name } else { $Default } }
                    $resultData = [ordered]@{
                        name = [string]$worldArguments.name
                        folderId = ([string]$worldArguments.name -replace '[^A-Za-z0-9_-]', '_')
                        worldType = [string](& $property 'worldType' 'default')
                        gameMode = [string](& $property 'gameMode' 'survival')
                        cheats = [bool](& $property 'cheats' $false)
                    }
                    $playerPresent = $true
                }
                if ($action -eq 'screen.enter_world') {
                    $playerPresent = $true
                }
                $requests[$requestId] = [ordered]@{
                    requestId = $requestId
                    action = $action
                    status = $status
                    message = "Mock $action $status"
                    data = $resultData
                }
                Send-Json $context 202 @{
                    protocolVersion = 1
                    requestId = $requestId
                    accepted = $true
                    action = $action
                }
                continue
            }
            if ($path -match '^/v1/requests/([^/]+)(/cancel)?$') {
                $requestId = $Matches[1]
                if ($method -eq 'POST' -and $Matches[2] -eq '/cancel') {
                    Send-Json $context 200 @{
                        protocolVersion = 1
                        requestId = $requestId
                        cancellationAccepted = $true
                    }
                    continue
                }
                if (-not $requests.ContainsKey($requestId)) {
                    Send-Json $context 404 @{ error = 'missing' }
                    continue
                }
                $request = $requests[$requestId]
                if ($request.action -eq 'world.turn') {
                    Send-Json $context 404 @{ error = 'uncertain mock mutation' }
                    continue
                }
                Send-Json $context 200 @{
                    protocolVersion = 1
                    requestId = $requestId
                    result = @{
                        id = [Guid]::NewGuid().ToString()
                        source = "bridge:$requestId"
                        actionType = $request.action
                        description = $request.action
                        status = $request.status
                        submittedAt = [DateTimeOffset]::UtcNow.ToString('o')
                        startedAt = [DateTimeOffset]::UtcNow.ToString('o')
                        finishedAt = [DateTimeOffset]::UtcNow.ToString('o')
                        message = $request.message
                        data = $request.data
                    }
                }
                continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/observations/latest') {
                Send-Json $context 200 @{
                    protocolVersion = 1
                    observation = @{
                        schemaVersion = 4
                        frameId = $frameId
                        capturedAt = [DateTimeOffset]::UtcNow.ToString('o')
                        player = @{
                            present = $playerPresent
                            dimension = 'minecraft:overworld'
                        }
                        screen = @{
                            className = if ($playerPresent) { 'none' } else { 'net.minecraft.client.gui.screens.TitleScreen' }
                            title = ''
                        }
                        widgets = @()
                        image = @{
                            filename = 'latest.jpg'
                            sha256 = $imageHash
                            width = 1
                            height = 1
                        }
                    }
                }
                continue
            }
            if ($method -eq 'GET' -and $path -eq '/v1/observations/latest/image') {
                Send-Response $context 200 'image/jpeg' $imageBytes @{
                    'X-CMA-Frame-ID' = $frameId
                    'X-CMA-Image-SHA256' = $imageHash
                }
                continue
            }
            Send-Json $context 404 @{ error = 'unknown endpoint' }
        } catch {
            if ($context.Response.OutputStream.CanWrite) {
                Send-Json $context 500 @{ error = $_.Exception.Message }
            }
        }
    }
} finally {
    $listener.Stop()
    $listener.Close()
}
