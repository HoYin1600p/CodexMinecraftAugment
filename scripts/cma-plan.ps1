[CmdletBinding()]
param(
    [Parameter(Position = 0, Mandatory = $true)]
    [ValidateSet('validate', 'start', 'resume', 'status', 'pause', 'continue', 'cancel', 'resolve')]
    [string]$Operation,
    [string]$PlanPath = '',
    [string]$RunId = '',
    [ValidateSet('resubmit', 'succeeded', 'failed')]
    [string]$Resolution = 'failed',
    [string]$TokenFile = $env:CMA_TOKEN_FILE,
    [string]$BaseUrl = $(if ($env:CMA_BASE_URL) { $env:CMA_BASE_URL } else { 'http://127.0.0.1:47653' }),
    [string]$Workspace = '',
    [ValidateRange(100, 10000)]
    [int]$PollMillis = 500,
    [string]$ParentStopPath = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')
$planFields = @('schemaVersion', 'name', 'description', 'defaults', 'steps', 'cleanup')
$defaultFields = @(
    'timeoutTicks', 'completionTimeoutSeconds', 'maxAttempts', 'retryDelayMillis',
    'retryStatuses', 'observe', 'onFailure'
)
$stepFields = @(
    'id', 'action', 'arguments', 'timeoutTicks', 'completionTimeoutSeconds',
    'retry', 'observe', 'onFailure', 'resumePolicy'
)
$retryFields = @('maxAttempts', 'delayMillis', 'statuses', 'allowMutating')

if ([string]::IsNullOrWhiteSpace($Workspace)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $Workspace = Get-CmaOperationalDirectory -Name 'orchestrator-runtime'
}
$Workspace = [System.IO.Path]::GetFullPath($Workspace)
$BaseUrl = $BaseUrl.TrimEnd('/')
$runsDirectory = Join-Path $Workspace 'runs'
New-Item -ItemType Directory -Path $runsDirectory -Force | Out-Null

function Get-PropertyValue {
    param($Object, [string]$Name, $Default = $null)

    if ($null -eq $Object) {
        return $Default
    }
    $property = $Object.PSObject.Properties[$Name]
    return $(if ($null -eq $property) { $Default } else { $property.Value })
}

function Set-PropertyValue {
    param($Object, [string]$Name, $Value)

    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) {
        $Object | Add-Member -NotePropertyName $Name -NotePropertyValue $Value
    } else {
        $property.Value = $Value
    }
}

function Assert-KnownProperties {
    param($Object, [string[]]$Allowed, [string]$Context)

    if ($null -eq $Object) {
        return
    }
    foreach ($property in $Object.PSObject.Properties) {
        if ($property.Name -notin $Allowed) {
            throw "$Context contains unknown property '$($property.Name)'."
        }
    }
}

function Assert-SafeId {
    param([string]$Value, [string]$Context)

    if ($Value -notmatch '^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$') {
        throw "$Context must contain 1 through 64 letters, numbers, dots, dashes, or underscores."
    }
}

function ConvertTo-JsonText {
    param($Value)
    return $Value | ConvertTo-Json -Depth 50
}

function Write-AtomicJson {
    param([string]$Path, $Value)

    $directory = Split-Path -Parent $Path
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    $temporary = "$Path.$([Guid]::NewGuid().ToString('N')).tmp"
    [System.IO.File]::WriteAllText(
        $temporary,
        (ConvertTo-JsonText $Value),
        [System.Text.UTF8Encoding]::new($false)
    )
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

function Write-RunLog {
    param(
        [string]$RunDirectory,
        [string]$Type,
        [string]$Message,
        $Data = $null
    )

    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    $path = Join-Path $RunDirectory 'events.jsonl'
    $line = $record | ConvertTo-Json -Depth 50 -Compress
    for ($attempt = 1; $attempt -le 20; $attempt++) {
        try {
            Add-Content -LiteralPath $path -Value $line -Encoding UTF8
            return
        } catch {
            if ($attempt -eq 20) {
                throw
            }
            Start-Sleep -Milliseconds 25
        }
    }
}

function Get-RunDirectory {
    param([string]$RequestedRunId)
    Assert-SafeId -Value $RequestedRunId -Context 'Run ID'
    return Join-Path $runsDirectory $RequestedRunId
}

function Get-RunState {
    param([string]$RunDirectory)

    $path = Join-Path $RunDirectory 'state.json'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Run state does not exist: $path"
    }
    for ($attempt = 1; $attempt -le 20; $attempt++) {
        try {
            return Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        } catch {
            if ($attempt -eq 20) {
                throw
            }
            Start-Sleep -Milliseconds 25
        }
    }
}

function Save-RunState {
    param([string]$RunDirectory, $State)

    Set-PropertyValue -Object $State -Name 'updatedAt' -Value ([DateTimeOffset]::UtcNow.ToString('o'))
    Write-AtomicJson -Path (Join-Path $RunDirectory 'state.json') -Value $State
}

function Open-RunLock {
    param([string]$RunDirectory)

    New-Item -ItemType Directory -Path $RunDirectory -Force | Out-Null
    try {
        return [System.IO.File]::Open(
            (Join-Path $RunDirectory 'run.lock'),
            [System.IO.FileMode]::OpenOrCreate,
            [System.IO.FileAccess]::ReadWrite,
            [System.IO.FileShare]::None
        )
    } catch {
        throw "Run '$RunId' is already owned by another orchestrator process."
    }
}

function Get-BridgeHeaders {
    if ([string]::IsNullOrWhiteSpace($TokenFile)) {
        throw 'TokenFile is required for validate, start, and resume.'
    }
    $resolved = (Resolve-Path -LiteralPath $TokenFile).Path
    $token = (Get-Content -LiteralPath $resolved -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed CMA bridge token file: $resolved"
    }
    return @{
        Authorization = "Bearer $token"
        Accept = 'application/json'
    }
}

function Invoke-BridgeJson {
    param(
        [string]$Method,
        [string]$Path,
        $Body = $null,
        [int]$TimeoutSeconds = 30
    )

    $parameters = @{
        Uri = $BaseUrl + $Path
        Method = $Method
        Headers = Get-BridgeHeaders
        TimeoutSec = [Math]::Max(1, $TimeoutSeconds)
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body | ConvertTo-Json -Depth 50 -Compress
    }
    return Invoke-RestMethod @parameters
}

function Get-HttpStatusCode {
    param($ErrorRecord)

    $response = $ErrorRecord.Exception.Response
    if ($null -eq $response) {
        return 0
    }
    try {
        return [int]$response.StatusCode
    } catch {
        return 0
    }
}

function Get-LiveContracts {
    $actions = Invoke-BridgeJson -Method GET -Path '/v1/actions'
    $status = Invoke-BridgeJson -Method GET -Path '/v1/status'
    $byName = @{}
    foreach ($schema in @($actions.schemas)) {
        $byName[[string]$schema.name] = $schema
    }
    return [pscustomobject]@{
        schemas = $byName
        status = $status
    }
}

function Test-IntegerValue {
    param($Value)

    if ($Value -is [byte] -or $Value -is [int16] -or $Value -is [int32] -or
            $Value -is [int64] -or $Value -is [uint16] -or $Value -is [uint32]) {
        return $true
    }
    if ($Value -is [double] -or $Value -is [decimal] -or $Value -is [single]) {
        return [Math]::Floor([double]$Value) -eq [double]$Value
    }
    return $false
}

function Test-NumberValue {
    param($Value)
    return $Value -is [byte] -or $Value -is [int16] -or $Value -is [int32] -or
        $Value -is [int64] -or $Value -is [uint16] -or $Value -is [uint32] -or
        $Value -is [single] -or $Value -is [double] -or $Value -is [decimal]
}

function Assert-ActionArguments {
    param($Step, $Schema, [string]$Context)

    $arguments = Get-PropertyValue -Object $Step -Name 'arguments' -Default ([pscustomobject]@{})
    if ($null -eq $arguments -or
            ($arguments -isnot [pscustomobject] -and
                $arguments -isnot [System.Collections.IDictionary])) {
        throw "$Context arguments must be an object."
    }
    $knownArguments = @($Schema.arguments | ForEach-Object { [string]$_.name })
    foreach ($property in $arguments.PSObject.Properties) {
        if ($property.Name -notin $knownArguments) {
            throw "$Context contains unknown action argument '$($property.Name)'."
        }
    }
    foreach ($argumentSchema in @($Schema.arguments)) {
        $name = [string]$argumentSchema.name
        $property = $arguments.PSObject.Properties[$name]
        if ([bool]$argumentSchema.required -and ($null -eq $property -or $null -eq $property.Value)) {
            throw "$Context is missing required argument '$name'."
        }
        if ($null -eq $property -or $null -eq $property.Value) {
            continue
        }
        $value = $property.Value
        $valid = switch ([string]$argumentSchema.type) {
            'string' { $value -is [string] }
            'boolean' { $value -is [bool] }
            'integer' { Test-IntegerValue $value }
            'number' { Test-NumberValue $value }
            'uuid' {
                $parsed = [Guid]::Empty
                $value -is [string] -and [Guid]::TryParse($value, [ref]$parsed)
            }
            default { $false }
        }
        if (-not $valid) {
            throw "$Context argument '$name' must be $($argumentSchema.type)."
        }
        if ((Test-NumberValue $value) -and $null -ne $argumentSchema.minimum -and
                [double]$value -lt [double]$argumentSchema.minimum) {
            throw "$Context argument '$name' must be at least $($argumentSchema.minimum)."
        }
        if ((Test-NumberValue $value) -and $null -ne $argumentSchema.maximum -and
                [double]$value -gt [double]$argumentSchema.maximum) {
            throw "$Context argument '$name' must be at most $($argumentSchema.maximum)."
        }
        $enumValues = @($argumentSchema.enumValues)
        if ($enumValues.Count -gt 0 -and [string]$value -notin $enumValues) {
            throw "$Context argument '$name' must be one of: $($enumValues -join ', ')."
        }
    }
    if ([string]$Schema.name -eq 'world.use.block') {
        $coordinateCount = @('x', 'y', 'z').Where({
            $null -ne $arguments.PSObject.Properties[$_]
        }).Count
        if ($coordinateCount -ne 0 -and $coordinateCount -ne 3) {
            throw "$Context must provide all of x, y, and z together."
        }
    }
}

function Get-StepSetting {
    param($Step, $Defaults, [string]$Name, $Fallback)

    $stepValue = Get-PropertyValue -Object $Step -Name $Name -Default $null
    if ($null -ne $stepValue) {
        return $stepValue
    }
    return Get-PropertyValue -Object $Defaults -Name $Name -Default $Fallback
}

function Get-StepRuntime {
    param($Step, $Defaults, $Schema, [int]$MaximumTimeoutTicks)

    $retry = Get-PropertyValue -Object $Step -Name 'retry' -Default ([pscustomobject]@{})
    $timeoutTicks = [int](Get-StepSetting $Step $Defaults 'timeoutTicks' 1200)
    $completionTimeoutSeconds = [int](Get-StepSetting $Step $Defaults 'completionTimeoutSeconds' 120)
    $maxAttempts = [int](Get-PropertyValue $retry 'maxAttempts' (
        Get-PropertyValue $Defaults 'maxAttempts' 1
    ))
    $delayMillis = [int](Get-PropertyValue $retry 'delayMillis' (
        Get-PropertyValue $Defaults 'retryDelayMillis' 1000
    ))
    $statuses = @(
        Get-PropertyValue $retry 'statuses' (
            Get-PropertyValue $Defaults 'retryStatuses' @('FAILED', 'TIMED_OUT', 'ORCHESTRATOR_TIMEOUT')
        )
    ) | ForEach-Object { [string]$_ }
    $observe = [string](Get-StepSetting $Step $Defaults 'observe' 'none')
    $onFailure = [string](Get-StepSetting $Step $Defaults 'onFailure' 'stop')
    $resumePolicy = [string](Get-PropertyValue $Step 'resumePolicy' 'manual')
    $allowMutating = [bool](Get-PropertyValue $retry 'allowMutating' $false)

    if ($timeoutTicks -lt 1 -or $timeoutTicks -gt $MaximumTimeoutTicks) {
        throw "timeoutTicks must be between 1 and $MaximumTimeoutTicks."
    }
    if ($completionTimeoutSeconds -lt 1 -or $completionTimeoutSeconds -gt 86400) {
        throw 'completionTimeoutSeconds must be between 1 and 86400.'
    }
    if ($maxAttempts -lt 1 -or $maxAttempts -gt 10) {
        throw 'maxAttempts must be between 1 and 10.'
    }
    if ($delayMillis -lt 0 -or $delayMillis -gt 60000) {
        throw 'retry delayMillis must be between 0 and 60000.'
    }
    foreach ($status in $statuses) {
        if ($status -notin @('FAILED', 'CANCELLED', 'TIMED_OUT', 'ORCHESTRATOR_TIMEOUT', 'UNKNOWN')) {
            throw "Unsupported retry status '$status'."
        }
    }
    if ($observe -notin @('none', 'before', 'after', 'both', 'on_failure')) {
        throw "observe must be none, before, after, both, or on_failure."
    }
    if ($onFailure -notin @('stop', 'continue')) {
        throw 'onFailure must be stop or continue.'
    }
    if ($resumePolicy -notin @('manual', 'resubmit')) {
        throw 'resumePolicy must be manual or resubmit.'
    }
    if (-not [bool]$Schema.readOnly -and $maxAttempts -gt 1 -and -not $allowMutating) {
        throw 'Retries for a state-changing action require retry.allowMutating=true.'
    }
    return [pscustomobject]@{
        timeoutTicks = $timeoutTicks
        completionTimeoutSeconds = $completionTimeoutSeconds
        maxAttempts = $maxAttempts
        delayMillis = $delayMillis
        retryStatuses = $statuses
        observe = $observe
        onFailure = $onFailure
        resumePolicy = $resumePolicy
        readOnly = [bool]$Schema.readOnly
    }
}

function Assert-Plan {
    param($Plan, $Contracts)

    Assert-KnownProperties $Plan $planFields 'Plan'
    if ([int](Get-PropertyValue $Plan 'schemaVersion' 0) -ne 1) {
        throw 'Plan schemaVersion must be 1.'
    }
    $name = [string](Get-PropertyValue $Plan 'name' '')
    if ([string]::IsNullOrWhiteSpace($name) -or $name.Length -gt 128) {
        throw 'Plan name must contain 1 through 128 characters.'
    }
    $defaults = Get-PropertyValue $Plan 'defaults' ([pscustomobject]@{})
    Assert-KnownProperties $defaults $defaultFields 'Plan defaults'
    $steps = @(Get-PropertyValue $Plan 'steps' @())
    $cleanup = @(Get-PropertyValue $Plan 'cleanup' @())
    if ($steps.Count -lt 1) {
        throw 'Plan must contain at least one step.'
    }
    if ($steps.Count + $cleanup.Count -gt 512) {
        throw 'Plan steps and cleanup may contain at most 512 entries.'
    }
    $ids = @{}
    $all = @(
        for ($index = 0; $index -lt $steps.Count; $index++) {
            [pscustomobject]@{ step = $steps[$index]; context = "Step $index"; cleanup = $false }
        }
        for ($index = 0; $index -lt $cleanup.Count; $index++) {
            [pscustomobject]@{ step = $cleanup[$index]; context = "Cleanup $index"; cleanup = $true }
        }
    )
    foreach ($entry in $all) {
        $step = $entry.step
        Assert-KnownProperties $step $stepFields $entry.context
        $id = [string](Get-PropertyValue $step 'id' '')
        Assert-SafeId $id "$($entry.context) ID"
        if ($ids.ContainsKey($id)) {
            throw "Duplicate step ID '$id'."
        }
        $ids[$id] = $true
        $action = [string](Get-PropertyValue $step 'action' '')
        if (-not $Contracts.schemas.ContainsKey($action)) {
            throw "$($entry.context) references unknown action '$action'."
        }
        $schema = $Contracts.schemas[$action]
        Assert-ActionArguments $step $schema $entry.context
        $retry = Get-PropertyValue $step 'retry' ([pscustomobject]@{})
        Assert-KnownProperties $retry $retryFields "$($entry.context) retry"
        $null = Get-StepRuntime $step $defaults $schema ([int]$Contracts.status.maxTimeoutTicks)
    }
}

function Read-Plan {
    param([string]$Path)

    $resolved = (Resolve-Path -LiteralPath $Path).Path
    $file = Get-Item -LiteralPath $resolved
    if ($file.Length -gt 1MB) {
        throw 'Plan file exceeds the 1 MiB limit.'
    }
    return [pscustomobject]@{
        path = $resolved
        hash = (Get-FileHash -LiteralPath $resolved -Algorithm SHA256).Hash
        plan = Get-Content -LiteralPath $resolved -Raw | ConvertFrom-Json
    }
}

function Submit-Action {
    param([string]$RequestId, [string]$Action, $Arguments, [int]$TimeoutTicks)

    return Invoke-BridgeJson -Method POST -Path '/v1/actions' -Body ([ordered]@{
        protocolVersion = 1
        requestId = $RequestId
        action = $Action
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    })
}

function Get-RequestSnapshot {
    param([string]$RequestId)

    try {
        return [pscustomobject]@{
            kind = 'found'
            response = Invoke-BridgeJson -Method GET -Path "/v1/requests/$RequestId"
            error = ''
        }
    } catch {
        $status = Get-HttpStatusCode $_
        if ($status -eq 404) {
            return [pscustomobject]@{ kind = 'missing'; response = $null; error = $_.Exception.Message }
        }
        if ($status -eq 410) {
            return [pscustomobject]@{ kind = 'evicted'; response = $null; error = $_.Exception.Message }
        }
        return [pscustomobject]@{ kind = 'unavailable'; response = $null; error = $_.Exception.Message }
    }
}

function Test-CancelRequested {
    param([string]$RunDirectory)

    return (Test-Path -LiteralPath (Join-Path $RunDirectory 'cancel') -PathType Leaf) -or
        (-not [string]::IsNullOrWhiteSpace($ParentStopPath) -and
            (Test-Path -LiteralPath $ParentStopPath -PathType Leaf))
}

function Wait-WhilePaused {
    param([string]$RunDirectory, $State)

    $pausePath = Join-Path $RunDirectory 'pause'
    $logged = $false
    while (Test-Path -LiteralPath $pausePath -PathType Leaf) {
        if (Test-CancelRequested $RunDirectory) {
            return $false
        }
        if (-not $logged) {
            Set-PropertyValue $State 'status' 'PAUSED'
            Save-RunState $RunDirectory $State
            Write-RunLog $RunDirectory 'run.paused' 'Run paused before the next action.'
            $logged = $true
        }
        Start-Sleep -Milliseconds 250
    }
    if ($logged) {
        Set-PropertyValue $State 'status' 'RUNNING'
        Save-RunState $RunDirectory $State
        Write-RunLog $RunDirectory 'run.continued' 'Run continued.'
    }
    return $true
}

function Get-OperatorResolution {
    param($State)

    $resolution = Get-PropertyValue $State 'operatorResolution' $null
    if ($null -eq $resolution -or $null -eq $State.active) {
        return $null
    }
    if ([string]$resolution.requestId -ne [string]$State.active.requestId) {
        return $null
    }
    return [string]$resolution.decision
}

function Wait-Action {
    param(
        [string]$RunDirectory,
        $State,
        $Runtime,
        [bool]$IgnoreCancel,
        [bool]$PersistState = $true
    )

    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($Runtime.completionTimeoutSeconds)
    $resubmitted = $false
    $lastUnavailableLog = [DateTimeOffset]::MinValue
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        if (-not $IgnoreCancel -and (Test-CancelRequested $RunDirectory)) {
            try {
                $null = Invoke-BridgeJson -Method POST `
                    -Path "/v1/requests/$($State.active.requestId)/cancel" -Body ([ordered]@{}) -TimeoutSeconds 3
            } catch {
                Write-RunLog $RunDirectory 'control.cancel_error' `
                    'Unable to confirm active request cancellation.' @{ error = $_.Exception.Message }
            }
            return [pscustomobject]@{
                status = 'CANCELLED_BY_OPERATOR'
                result = $null
                message = 'Operator cancellation requested.'
            }
        }

        $snapshot = Get-RequestSnapshot $State.active.requestId
        if ($snapshot.kind -eq 'found') {
            $result = $snapshot.response.result
            if ([string]$result.status -in $terminalStatuses) {
                return [pscustomobject]@{
                    status = [string]$result.status
                    result = $result
                    message = [string]$result.message
                }
            }
        } elseif ($snapshot.kind -in @('missing', 'evicted')) {
            $decision = Get-OperatorResolution $State
            if ($decision -eq 'succeeded' -or $decision -eq 'failed') {
                Set-PropertyValue $State 'operatorResolution' $null
                if ($PersistState) {
                    Save-RunState $RunDirectory $State
                }
                return [pscustomobject]@{
                    status = $(if ($decision -eq 'succeeded') { 'SUCCEEDED' } else { 'FAILED' })
                    result = $null
                    message = "Operator resolved uncertain action as $decision."
                }
            }
            $canResubmit = $Runtime.readOnly -or $Runtime.resumePolicy -eq 'resubmit' -or
                $decision -eq 'resubmit'
            if ($canResubmit -and -not $resubmitted) {
                if ($snapshot.kind -eq 'evicted') {
                    Set-PropertyValue $State.active 'requestId' ([Guid]::NewGuid().ToString())
                }
                Set-PropertyValue $State 'operatorResolution' $null
                if ($PersistState) {
                    Save-RunState $RunDirectory $State
                }
                $null = Submit-Action $State.active.requestId $State.active.action `
                    $State.active.arguments $State.active.timeoutTicks
                Write-RunLog $RunDirectory 'action.resubmitted' `
                    'Resubmitted an uncertain action under the configured safety policy.' @{
                        requestId = $State.active.requestId
                        action = $State.active.action
                        readOnly = $Runtime.readOnly
                        resumePolicy = $Runtime.resumePolicy
                    }
                $resubmitted = $true
            } elseif (-not $canResubmit) {
                Set-PropertyValue $State 'status' 'WAITING_OPERATOR'
                Set-PropertyValue $State 'message' `
                    'A mutating action has an uncertain outcome. Resolve it before resuming.'
                if ($PersistState) {
                    Save-RunState $RunDirectory $State
                }
                Write-RunLog $RunDirectory 'action.uncertain' `
                    'Refused to replay an uncertain mutating action automatically.' @{
                        requestId = $State.active.requestId
                        action = $State.active.action
                        bridgeState = $snapshot.kind
                    }
                return [pscustomobject]@{
                    status = 'WAITING_OPERATOR'
                    result = $null
                    message = [string]$State.message
                }
            }
        } elseif ([DateTimeOffset]::UtcNow -ge $lastUnavailableLog.AddSeconds(5)) {
            Write-RunLog $RunDirectory 'bridge.retry' 'Bridge request unavailable; retrying.' @{
                error = $snapshot.error
                requestId = $State.active.requestId
            }
            $lastUnavailableLog = [DateTimeOffset]::UtcNow
        }
        Start-Sleep -Milliseconds $PollMillis
    }

    try {
        $null = Invoke-BridgeJson -Method POST `
            -Path "/v1/requests/$($State.active.requestId)/cancel" -Body ([ordered]@{}) -TimeoutSeconds 3
    } catch {
        Write-RunLog $RunDirectory 'control.timeout_cancel_error' `
            'Unable to confirm cancellation after orchestration timeout.' @{ error = $_.Exception.Message }
    }
    return [pscustomobject]@{
        status = 'ORCHESTRATOR_TIMEOUT'
        result = $null
        message = 'External completion timeout expired.'
    }
}

function Invoke-AuxiliaryObservation {
    param([string]$RunDirectory, $State, [string]$StepId, [string]$Position)

    try {
    $requestId = [Guid]::NewGuid().ToString()
    $reason = "orchestrator:$($State.runId):${StepId}:$Position"
    $null = Submit-Action $requestId 'observe.capture' ([ordered]@{ reason = $reason }) 1200
    $active = [pscustomobject]@{
        requestId = $requestId
        action = 'observe.capture'
        arguments = [pscustomobject]@{ reason = $reason }
        timeoutTicks = 1200
    }
    $temporaryState = [pscustomobject]@{
        active = $active
        operatorResolution = $null
    }
    $runtime = [pscustomobject]@{
        completionTimeoutSeconds = 120
        readOnly = $true
        resumePolicy = 'resubmit'
    }
    $outcome = Wait-Action $RunDirectory $temporaryState $runtime $true $false
    if ($outcome.status -ne 'SUCCEEDED') {
        Write-RunLog $RunDirectory 'observation.capture_failed' `
            "Observation checkpoint failed for $StepId/$Position." @{
                status = $outcome.status
                message = $outcome.message
            }
        return
    }

    $observationDirectory = Join-Path $RunDirectory 'observations'
    New-Item -ItemType Directory -Path $observationDirectory -Force | Out-Null
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        $metadata = Invoke-BridgeJson -Method GET -Path '/v1/observations/latest'
        $frameId = [long]$metadata.observation.frameId
        $prefix = "{0:D12}-{1}-{2}" -f $frameId, $StepId, $Position
        $imagePath = Join-Path $observationDirectory "$prefix.jpg"
        $temporary = "$imagePath.tmp"
        Invoke-WebRequest -Uri ($BaseUrl + '/v1/observations/latest/image') `
            -Headers (Get-BridgeHeaders) -OutFile $temporary -UseBasicParsing -TimeoutSec 30
        Move-Item -LiteralPath $temporary -Destination $imagePath -Force
        $actualHash = (Get-FileHash -LiteralPath $imagePath -Algorithm SHA256).Hash
        $expectedHash = [string]$metadata.observation.image.sha256
        $confirmation = Invoke-BridgeJson -Method GET -Path '/v1/observations/latest'
        $confirmedFrame = [long]$confirmation.observation.frameId
        $confirmedHash = [string]$confirmation.observation.image.sha256
        if ($confirmedFrame -eq $frameId -and $confirmedHash -eq $expectedHash -and
                $actualHash -eq $expectedHash) {
            Write-AtomicJson -Path (Join-Path $observationDirectory "$prefix.json") `
                -Value $metadata.observation
            Write-RunLog $RunDirectory 'observation.saved' `
                "Saved $Position observation for step $StepId." @{
                    frameId = $frameId
                    image = $imagePath
                    sha256 = $actualHash
                    attempt = $attempt
                }
            return
        }
        Remove-Item -LiteralPath $imagePath -Force -ErrorAction SilentlyContinue
    }
    Write-RunLog $RunDirectory 'observation.transfer_failed' `
        "Observation changed during all transfers for $StepId/$Position."
    } catch {
        Write-RunLog $RunDirectory 'observation.error' `
            "Unable to retain $Position observation for step $StepId." @{
                error = $_.Exception.Message
            }
    }
}

function Add-AttemptResult {
    param([string]$RunDirectory, $State, $Record)

    $attempts = @(Get-PropertyValue $State 'attempts' @())
    Set-PropertyValue $State 'attempts' @($attempts + $Record)
    Save-RunState $RunDirectory $State
    $path = Join-Path $RunDirectory ('attempts/{0}-{1:D2}.json' -f $Record.stepId, $Record.attempt)
    Write-AtomicJson -Path $path -Value $Record
}

function Invoke-PlanStep {
    param(
        [string]$RunDirectory,
        $State,
        $Step,
        $Defaults,
        $Contracts,
        [string]$Phase,
        [bool]$IgnoreCancel
    )

    $stepId = [string]$Step.id
    $action = [string]$Step.action
    $schema = $Contracts.schemas[$action]
    $runtime = Get-StepRuntime $Step $Defaults $schema ([int]$Contracts.status.maxTimeoutTicks)
    $arguments = Get-PropertyValue $Step 'arguments' ([pscustomobject]@{})

    if ($runtime.observe -in @('before', 'both')) {
        Invoke-AuxiliaryObservation $RunDirectory $State $stepId 'before'
    }

    $existingActive = Get-PropertyValue $State 'active' $null
    $startingAttempt = if ($null -ne $existingActive -and [string]$existingActive.stepId -eq $stepId) {
        [int]$existingActive.attempt
    } else {
        1
    }

    for ($attempt = $startingAttempt; $attempt -le $runtime.maxAttempts; $attempt++) {
        $outcome = $null
        $active = Get-PropertyValue $State 'active' $null
        if ($null -eq $active -or [string]$active.stepId -ne $stepId -or [int]$active.attempt -ne $attempt) {
            $active = [pscustomobject]@{
                phase = $Phase
                stepId = $stepId
                action = $action
                attempt = $attempt
                requestId = [Guid]::NewGuid().ToString()
                arguments = $arguments
                timeoutTicks = $runtime.timeoutTicks
                startedAt = [DateTimeOffset]::UtcNow.ToString('o')
            }
            Set-PropertyValue $State 'active' $active
            Set-PropertyValue $State 'status' $(if ($Phase -eq 'cleanup') { 'CLEANUP' } else { 'RUNNING' })
            Save-RunState $RunDirectory $State
            Write-RunLog $RunDirectory 'action.submit' "Submitting $action." @{
                phase = $Phase
                stepId = $stepId
                attempt = $attempt
                requestId = $active.requestId
                arguments = $arguments
                timeoutTicks = $runtime.timeoutTicks
            }
            try {
                $null = Submit-Action $active.requestId $action $arguments $runtime.timeoutTicks
                $outcome = $null
            } catch {
                $outcome = [pscustomobject]@{
                    status = 'FAILED'
                    result = $null
                    message = "Bridge rejected or failed submission: $($_.Exception.Message)"
                }
            }
        } else {
            Write-RunLog $RunDirectory 'action.resume' "Resuming $action." @{
                phase = $Phase
                stepId = $stepId
                attempt = $attempt
                requestId = $active.requestId
            }
        }

        if ($null -eq $outcome) {
            $outcome = Wait-Action $RunDirectory $State $runtime $IgnoreCancel
        }
        if ($outcome.status -eq 'WAITING_OPERATOR') {
            return $outcome
        }

        $record = [pscustomobject][ordered]@{
            phase = $Phase
            stepId = $stepId
            action = $action
            attempt = $attempt
            requestId = [string]$State.active.requestId
            status = $outcome.status
            message = $outcome.message
            result = $outcome.result
            startedAt = [string]$State.active.startedAt
            finishedAt = [DateTimeOffset]::UtcNow.ToString('o')
        }
        Set-PropertyValue $State 'active' $null
        Add-AttemptResult $RunDirectory $State $record
        Write-RunLog $RunDirectory 'action.completed' "$action completed with $($outcome.status)." $record

        if ($outcome.status -eq 'SUCCEEDED') {
            if ($runtime.observe -in @('after', 'both')) {
                Invoke-AuxiliaryObservation $RunDirectory $State $stepId 'after'
            }
            return $outcome
        }
        if ($outcome.status -eq 'CANCELLED_BY_OPERATOR') {
            return $outcome
        }
        if ($runtime.observe -in @('after', 'both', 'on_failure')) {
            Invoke-AuxiliaryObservation $RunDirectory $State $stepId 'failure'
        }
        if ($attempt -lt $runtime.maxAttempts -and $outcome.status -in $runtime.retryStatuses) {
            Write-RunLog $RunDirectory 'action.retry' "Retrying $action." @{
                stepId = $stepId
                completedAttempt = $attempt
                nextAttempt = $attempt + 1
                status = $outcome.status
                delayMillis = $runtime.delayMillis
            }
            Start-Sleep -Milliseconds $runtime.delayMillis
            continue
        }
        return $outcome
    }
    throw "Step '$stepId' exhausted attempts without an outcome."
}

function Complete-Run {
    param([string]$RunDirectory, $State, [string]$Status, [string]$Message)

    Set-PropertyValue $State 'phase' 'done'
    Set-PropertyValue $State 'status' $Status
    Set-PropertyValue $State 'message' $Message
    Set-PropertyValue $State 'finishedAt' ([DateTimeOffset]::UtcNow.ToString('o'))
    Set-PropertyValue $State 'active' $null
    Save-RunState $RunDirectory $State
    Write-RunLog $RunDirectory 'run.completed' $Message @{ status = $Status }
}

function Invoke-PlanRun {
    param([string]$RunDirectory, $State, $Plan, $Contracts)

    $defaults = Get-PropertyValue $Plan 'defaults' ([pscustomobject]@{})
    $steps = @(Get-PropertyValue $Plan 'steps' @())
    $cleanup = @(Get-PropertyValue $Plan 'cleanup' @())

    if ([string]$State.phase -eq 'steps') {
        for ($index = [int]$State.nextStepIndex; $index -lt $steps.Count; $index++) {
            if (-not (Wait-WhilePaused $RunDirectory $State)) {
                Set-PropertyValue $State 'finalStatus' 'CANCELLED'
                Set-PropertyValue $State 'phase' 'cleanup'
                break
            }
            if (Test-CancelRequested $RunDirectory) {
                Set-PropertyValue $State 'finalStatus' 'CANCELLED'
                Set-PropertyValue $State 'phase' 'cleanup'
                break
            }
            $step = $steps[$index]
            $outcome = Invoke-PlanStep $RunDirectory $State $step $defaults $Contracts 'steps' $false
            if ($outcome.status -eq 'WAITING_OPERATOR') {
                return 3
            }
            Set-PropertyValue $State 'nextStepIndex' ($index + 1)
            Save-RunState $RunDirectory $State
            if ($outcome.status -eq 'CANCELLED_BY_OPERATOR') {
                Set-PropertyValue $State 'finalStatus' 'CANCELLED'
                Set-PropertyValue $State 'phase' 'cleanup'
                Save-RunState $RunDirectory $State
                break
            }
            if ($outcome.status -ne 'SUCCEEDED') {
                Set-PropertyValue $State 'failureCount' ([int]$State.failureCount + 1)
                $runtime = Get-StepRuntime $step $defaults $Contracts.schemas[[string]$step.action] `
                    ([int]$Contracts.status.maxTimeoutTicks)
                if ($runtime.onFailure -eq 'stop') {
                    Set-PropertyValue $State 'finalStatus' 'FAILED'
                    Set-PropertyValue $State 'phase' 'cleanup'
                    Save-RunState $RunDirectory $State
                    break
                }
            }
        }
        if ([string]$State.phase -eq 'steps') {
            Set-PropertyValue $State 'finalStatus' $(if ([int]$State.failureCount -gt 0) { 'FAILED' } else { 'SUCCEEDED' })
            Set-PropertyValue $State 'phase' 'cleanup'
            Save-RunState $RunDirectory $State
        }
    }

    if ([string]$State.phase -eq 'cleanup') {
        Set-PropertyValue $State 'status' 'CLEANUP'
        Save-RunState $RunDirectory $State
        for ($index = [int]$State.nextCleanupIndex; $index -lt $cleanup.Count; $index++) {
            $outcome = Invoke-PlanStep $RunDirectory $State $cleanup[$index] $defaults `
                $Contracts 'cleanup' $true
            if ($outcome.status -eq 'WAITING_OPERATOR') {
                return 3
            }
            Set-PropertyValue $State 'nextCleanupIndex' ($index + 1)
            if ($outcome.status -ne 'SUCCEEDED') {
                Set-PropertyValue $State 'cleanupFailureCount' ([int]$State.cleanupFailureCount + 1)
            }
            Save-RunState $RunDirectory $State
        }
    }

    $finalStatus = [string]$State.finalStatus
    if ([int]$State.cleanupFailureCount -gt 0 -and $finalStatus -eq 'SUCCEEDED') {
        $finalStatus = 'FAILED'
    }
    Complete-Run $RunDirectory $State $finalStatus `
        "Plan '$($State.planName)' completed with status $finalStatus."
    return $(if ($finalStatus -eq 'SUCCEEDED') { 0 } else { 2 })
}

function Write-OutputObject {
    param($Value)
    $Value | ConvertTo-Json -Depth 50
}

if ($Operation -in @('status', 'pause', 'continue', 'cancel', 'resolve')) {
    if ([string]::IsNullOrWhiteSpace($RunId)) {
        throw "RunId is required for $Operation."
    }
    $runDirectory = Get-RunDirectory $RunId
    $state = Get-RunState $runDirectory
    switch ($Operation) {
        'status' {
            Write-OutputObject $state
            exit 0
        }
        'pause' {
            New-Item -ItemType File -Path (Join-Path $runDirectory 'pause') -Force | Out-Null
            Write-RunLog $runDirectory 'control.pause_requested' 'Pause requested.'
        }
        'continue' {
            Remove-Item -LiteralPath (Join-Path $runDirectory 'pause') -Force -ErrorAction SilentlyContinue
            Write-RunLog $runDirectory 'control.continue_requested' 'Continue requested.'
        }
        'cancel' {
            New-Item -ItemType File -Path (Join-Path $runDirectory 'cancel') -Force | Out-Null
            Write-RunLog $runDirectory 'control.cancel_requested' 'Cancellation requested.'
        }
        'resolve' {
            if ([string]$state.status -ne 'WAITING_OPERATOR' -or $null -eq $state.active) {
                throw 'resolve requires a WAITING_OPERATOR run with an uncertain active action.'
            }
            Set-PropertyValue $state 'operatorResolution' ([pscustomobject]@{
                requestId = [string]$state.active.requestId
                decision = $Resolution
                resolvedAt = [DateTimeOffset]::UtcNow.ToString('o')
            })
            Save-RunState $runDirectory $state
            Write-RunLog $runDirectory 'control.uncertain_resolved' `
                "Operator resolved uncertain action as $Resolution." @{
                    requestId = $state.active.requestId
                    action = $state.active.action
                    decision = $Resolution
                }
        }
    }
    Write-OutputObject ([ordered]@{
        runId = $RunId
        operation = $Operation
        accepted = $true
        statePath = Join-Path $runDirectory 'state.json'
    })
    exit 0
}

$contracts = Get-LiveContracts

if ($Operation -eq 'validate') {
    if ([string]::IsNullOrWhiteSpace($PlanPath)) {
        throw 'PlanPath is required for validate.'
    }
    $source = Read-Plan $PlanPath
    Assert-Plan $source.plan $contracts
    Write-OutputObject ([ordered]@{
        valid = $true
        name = $source.plan.name
        sha256 = $source.hash
        steps = @($source.plan.steps).Count
        cleanup = @(Get-PropertyValue $source.plan 'cleanup' @()).Count
        protocolVersion = 1
    })
    exit 0
}

if ($Operation -eq 'start') {
    if ([string]::IsNullOrWhiteSpace($PlanPath)) {
        throw 'PlanPath is required for start.'
    }
    if ([string]::IsNullOrWhiteSpace($RunId)) {
        $RunId = [Guid]::NewGuid().ToString()
    }
    $runDirectory = Get-RunDirectory $RunId
    if (Test-Path -LiteralPath (Join-Path $runDirectory 'state.json') -PathType Leaf) {
        throw "Run '$RunId' already exists. Use resume."
    }
    $source = Read-Plan $PlanPath
    Assert-Plan $source.plan $contracts
    New-Item -ItemType Directory -Path $runDirectory -Force | Out-Null
    Copy-Item -LiteralPath $source.path -Destination (Join-Path $runDirectory 'plan.json')
    $state = [pscustomobject][ordered]@{
        schemaVersion = 1
        runId = $RunId
        planName = [string]$source.plan.name
        planSha256 = $source.hash
        status = 'PENDING'
        phase = 'steps'
        nextStepIndex = 0
        nextCleanupIndex = 0
        finalStatus = 'SUCCEEDED'
        failureCount = 0
        cleanupFailureCount = 0
        active = $null
        operatorResolution = $null
        attempts = @()
        message = ''
        startedAt = [DateTimeOffset]::UtcNow.ToString('o')
        updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        finishedAt = ''
    }
    Save-RunState $runDirectory $state
    Write-RunLog $runDirectory 'run.created' "Created plan run '$RunId'." @{
        planName = $state.planName
        planSha256 = $state.planSha256
        source = $source.path
    }
} elseif ($Operation -eq 'resume') {
    if ([string]::IsNullOrWhiteSpace($RunId)) {
        throw 'RunId is required for resume.'
    }
    $runDirectory = Get-RunDirectory $RunId
    $state = Get-RunState $runDirectory
    if ([string]$state.status -in @('SUCCEEDED', 'FAILED', 'CANCELLED')) {
        Write-OutputObject $state
        exit $(if ([string]$state.status -eq 'SUCCEEDED') { 0 } else { 2 })
    }
    $source = Read-Plan (Join-Path $runDirectory 'plan.json')
    if ($source.hash -ne [string]$state.planSha256) {
        throw 'The retained plan copy no longer matches the run state hash.'
    }
    Assert-Plan $source.plan $contracts
    Write-RunLog $runDirectory 'run.resumed' "Resuming plan run '$RunId'." @{
        status = $state.status
        phase = $state.phase
        active = $state.active
    }
} else {
    throw "Unsupported operation: $Operation"
}

$runLock = $null
try {
    $runLock = Open-RunLock $runDirectory
    Set-PropertyValue $state 'status' 'RUNNING'
    Save-RunState $runDirectory $state
    $exitCode = Invoke-PlanRun $runDirectory $state $source.plan $contracts
    Write-OutputObject (Get-RunState $runDirectory)
    exit $exitCode
} catch {
    $primaryError = $_
    Write-RunLog $runDirectory 'run.error' 'Plan runner failed unexpectedly.' @{
        error = $primaryError.Exception.Message
        scriptStack = $primaryError.ScriptStackTrace
    }
    if ($null -ne $state -and [string](Get-PropertyValue $state 'status' '') -ne 'WAITING_OPERATOR') {
        $active = Get-PropertyValue $state 'active' $null
        if ($null -ne $active) {
            try {
                $null = Invoke-BridgeJson -Method POST `
                    -Path "/v1/requests/$($active.requestId)/cancel" -Body ([ordered]@{}) -TimeoutSeconds 3
            } catch {
                Write-RunLog $runDirectory 'run.recovery_cancel_error' `
                    'Unable to cancel the active request during runner recovery.' @{
                        requestId = $active.requestId
                        error = $_.Exception.Message
                    }
            }
        }
        Set-PropertyValue $state 'active' $null
        Set-PropertyValue $state 'finalStatus' 'FAILED'
        Set-PropertyValue $state 'phase' 'cleanup'
        Set-PropertyValue $state 'status' 'CLEANUP'
        Set-PropertyValue $state 'message' $primaryError.Exception.Message
        Save-RunState $runDirectory $state
        try {
            $null = Invoke-PlanRun $runDirectory $state $source.plan $contracts
        } catch {
            Write-RunLog $runDirectory 'run.recovery_cleanup_error' `
                'Cleanup also failed during runner recovery.' @{
                    error = $_.Exception.Message
                    scriptStack = $_.ScriptStackTrace
                }
            Set-PropertyValue $state 'phase' 'done'
            Set-PropertyValue $state 'status' 'FAILED'
            Set-PropertyValue $state 'finishedAt' ([DateTimeOffset]::UtcNow.ToString('o'))
            Save-RunState $runDirectory $state
        }
    }
    throw $primaryError
} finally {
    if ($null -ne $runLock) {
        $runLock.Dispose()
    }
}
