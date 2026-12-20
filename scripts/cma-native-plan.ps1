[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('submit', 'run', 'status', 'wait', 'events', 'cancel', 'list', 'commands')]
    [string]$Operation,
    # -InstanceName resolves the live bridge URL and token like cma-agent.ps1. Explicit -BaseUrl/-TokenFile win.
    [string]$InstanceName = '',
    [string]$PrismRoot = '',
    [string]$PlanPath = '',
    [string]$PlanId = '',
    [string]$BaseUrl = $(if ($env:CMA_BASE_URL) { $env:CMA_BASE_URL } else { 'http://127.0.0.1:47653' }),
    [string]$TokenFile = $env:CMA_TOKEN_FILE,
    [ValidateRange(0, 60000)][int]$WaitMillis = 25000,
    [ValidateRange(0, [long]::MaxValue)][long]$AfterSequence = 0,
    [ValidateRange(1, 256)][int]$Limit = 64,
    [switch]$Compact,
    # commands: a text file with one slash command per line (blank lines and # comments are skipped).
    [string]$File = '',
    [ValidateRange(1, 500)][int]$Chunk = 150,
    [ValidateRange(1, 1200)][int]$FeedbackTicks = 3,
    [ValidateSet('continue', 'stop')][string]$OnFailure = 'continue',
    [switch]$Json,
    [ValidateRange(30, 7200)][int]$ChunkTimeoutSeconds = 600,
    [ValidateRange(1, 600)][int]$RequestTimeoutSeconds = 30,
    # Wait between retries of an HTTP 429 when the bridge sends no Retry-After header.
    [ValidateRange(0.01, 60)][double]$RateLimitDelaySeconds = 5
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# The 'commands' operation reports bad input or an unreachable bridge as exit 2; the other operations keep
# throwing (exit 1) as before.
function Stop-Setup([string]$Message) {
    if ($Operation -eq 'commands') {
        [Console]::Error.WriteLine($Message)
        exit 2
    }
    throw $Message
}

try {
    if (-not [string]::IsNullOrWhiteSpace($InstanceName) -and
        (-not $PSBoundParameters.ContainsKey('BaseUrl') -or -not $PSBoundParameters.ContainsKey('TokenFile'))) {
        . (Join-Path $PSScriptRoot 'cma-instance-bridge.ps1')
        $bridge = Resolve-CmaInstanceBridge -InstanceName $InstanceName -PrismRoot $PrismRoot
        if (-not $PSBoundParameters.ContainsKey('BaseUrl')) { $BaseUrl = $bridge.BaseUrl }
        if (-not $PSBoundParameters.ContainsKey('TokenFile')) { $TokenFile = $bridge.TokenFile }
    }
    $BaseUrl = $BaseUrl.TrimEnd('/')
    if ([string]::IsNullOrWhiteSpace($TokenFile)) {
        throw 'Specify -InstanceName, -TokenFile, or set CMA_TOKEN_FILE.'
    }
    $resolvedToken = (Resolve-Path -LiteralPath $TokenFile).Path
    $token = (Get-Content -LiteralPath $resolvedToken -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed CMA bridge token file: $resolvedToken"
    }
} catch {
    Stop-Setup $_.Exception.Message
}
$headers = @{ Authorization = "Bearer $token"; Accept = 'application/json' }

# The bridge allows requestsPerMinute POSTs per fixed 60 s window (default 240); GET polling is outside that budget.
# Stay below it by waiting before a POST when this process already sent this many in the last 60 s.
$script:postBudgetPerMinute = 200
$script:postTimes = [System.Collections.Generic.Queue[DateTimeOffset]]::new()
$script:rateLimitWindowSeconds = 75

function Wait-PostBudget {
    while ($true) {
        $now = [DateTimeOffset]::UtcNow
        while ($script:postTimes.Count -gt 0 -and ($now - $script:postTimes.Peek()).TotalSeconds -ge 60) {
            [void]$script:postTimes.Dequeue()
        }
        if ($script:postTimes.Count -lt $script:postBudgetPerMinute) { break }
        $sleep = 60 - ($now - $script:postTimes.Peek()).TotalSeconds
        Start-Sleep -Milliseconds ([int][Math]::Max(50, $sleep * 1000))
    }
    $script:postTimes.Enqueue([DateTimeOffset]::UtcNow)
}

function Invoke-PlanRequest {
    param([string]$Method, [string]$Path, [string]$Body = '', [int]$TimeoutSeconds = 0)
    $effectiveTimeout = if ($TimeoutSeconds -gt 0) {
        [Math]::Max(1, $TimeoutSeconds)
    } else {
        [Math]::Max(1, $RequestTimeoutSeconds)
    }
    $parameters = @{ Uri = $BaseUrl + $Path; Method = $Method; Headers = $headers; TimeoutSec = $effectiveTimeout }
    if ($Method -eq 'POST') {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body
        Wait-PostBudget
    }
    $rateLimitDeadline = [DateTimeOffset]::UtcNow.AddSeconds($script:rateLimitWindowSeconds)
    while ($true) {
        try {
            return Invoke-RestMethod @parameters
        } catch {
            $response = $_.Exception.PSObject.Properties['Response']
            $status = if ($null -ne $response -and $null -ne $response.Value) { [int]$response.Value.StatusCode } else { 0 }
            if ($status -eq 429 -and [DateTimeOffset]::UtcNow -lt $rateLimitDeadline) {
                $delay = $RateLimitDelaySeconds
                try {
                    $retryAfter = $response.Value.Headers.RetryAfter
                    if ($null -ne $retryAfter -and $null -ne $retryAfter.Delta) {
                        $delay = [Math]::Min(60, [Math]::Max(1, $retryAfter.Delta.TotalSeconds))
                    }
                } catch { }
                Start-Sleep -Milliseconds ([int]($delay * 1000))
                continue
            }
            $detail = if ($_.ErrorDetails -and $_.ErrorDetails.Message) {
                $_.ErrorDetails.Message
            } else {
                $_.Exception.Message
            }
            if ($status -eq 0 -and $null -ne (Get-Variable -Name CmaLastBridgeGameRoot -Scope Script -ErrorAction SilentlyContinue)) {
                # Connection-level failure for an instance resolved by name: a pre-launch updater window may be holding startup.
                Assert-CmaNoPrelaunchUpdater -GameRoot $script:CmaLastBridgeGameRoot
            }
            $failure = [System.Exception]::new("CMA native plan request failed: $detail")
            $failure.Data['status'] = $status
            throw $failure
        }
    }
}

# The bridge rejects waitMillis above its configured maxEventWaitMillis (default 25000) with HTTP 400.
function Get-EffectiveWaitMillis {
    if ($null -eq $script:effectiveWaitMillis) {
        $limit = 25000
        try { $limit = [int](Invoke-PlanRequest GET '/v1/status').maxEventWaitMillis } catch {}
        $script:effectiveWaitMillis = [Math]::Min($WaitMillis, $limit)
    }
    return $script:effectiveWaitMillis
}
$script:effectiveWaitMillis = $null

function Assert-PlanId {
    if ($PlanId -notmatch '^[0-9a-fA-F-]{36}$') {
        throw 'PlanId must be a UUID returned by submit.'
    }
}

$script:terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'NEEDS_ATTENTION')

function Wait-PlanTerminal {
    param([string]$Id = $PlanId, [DateTimeOffset]$Deadline = [DateTimeOffset]::MaxValue)
    do {
        $effectiveWait = Get-EffectiveWaitMillis
        $pollTimeout = [Math]::Max(5, [int][Math]::Ceiling($effectiveWait / 1000.0) + 10)
        if ($Deadline -lt [DateTimeOffset]::MaxValue) {
            $remainingMs = ($Deadline - [DateTimeOffset]::UtcNow).TotalMilliseconds
            if ($remainingMs -le 0) { return $null }
            $effectiveWait = [Math]::Min($effectiveWait, [Math]::Max(250, [int]($remainingMs - 500)))
            $remainingSeconds = [Math]::Max(1, [int][Math]::Ceiling($remainingMs / 1000.0))
            $pollTimeout = [Math]::Max(1, [Math]::Min($remainingSeconds, [int][Math]::Ceiling($effectiveWait / 1000.0) + 10))
        }
        $snapshot = Invoke-PlanRequest GET "/v1/plans/$Id`?waitMillis=$effectiveWait" -TimeoutSeconds $pollTimeout
        $status = [string]$snapshot.plan.status
        if ($status -in $script:terminalStatuses) { break }
        if ([DateTimeOffset]::UtcNow -ge $Deadline) { return $null }
    } while ($true)
    return $snapshot
}

# ---- commands operation -------------------------------------------------------------------------------------------

# The bridge accepts a body up to maxRequestBytes (64 KiB by default). Keep chunks under this many bytes of steps.
$script:maxChunkStepBytes = 60000

function Read-CommandFile {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { throw 'The commands operation requires -File <commands.txt>.' }
    $resolved = (Resolve-Path -LiteralPath $Path -ErrorAction Stop).Path
    $entries = [System.Collections.Generic.List[object]]::new()
    $lineNumber = 0
    foreach ($raw in [System.IO.File]::ReadAllLines($resolved, [System.Text.UTF8Encoding]::new($false))) {
        $lineNumber++
        $text = $raw.Trim().TrimStart([char]0xFEFF)
        if ($text -eq '' -or $text.StartsWith('#')) { continue }
        $entries.Add([pscustomobject]@{ line = $lineNumber; command = $text })
    }
    if ($entries.Count -eq 0) { throw "No commands in $resolved (blank lines and # comments are skipped)." }
    return , $entries.ToArray()
}

# Greedy chunks of at most $Count commands whose compact step JSON stays under the byte budget. A chunk's steps are
# {id = "L<line>", action = command, onFailure}, so a step id names the line in the file.
function New-CommandChunks {
    param([object[]]$Entries, [int]$Count, [int]$Ticks, [string]$FailureMode)
    $chunks = [System.Collections.Generic.List[object]]::new()
    $steps = [System.Collections.Generic.List[object]]::new()
    $lines = [System.Collections.Generic.List[object]]::new()
    $bytes = 0
    foreach ($entry in $Entries) {
        $step = [ordered]@{
            id = "L$($entry.line)"
            action = 'command'
            arguments = [ordered]@{ command = $entry.command; feedbackTicks = $Ticks }
            onFailure = $FailureMode
        }
        $size = [System.Text.Encoding]::UTF8.GetByteCount(($step | ConvertTo-Json -Depth 5 -Compress)) + 1
        if ($size -gt $script:maxChunkStepBytes) {
            throw "Line $($entry.line) is too long for one plan step ($size bytes)."
        }
        if ($steps.Count -gt 0 -and ($steps.Count -ge $Count -or $bytes + $size -gt $script:maxChunkStepBytes)) {
            $chunks.Add([pscustomobject]@{ steps = $steps.ToArray(); entries = $lines.ToArray() })
            $steps = [System.Collections.Generic.List[object]]::new()
            $lines = [System.Collections.Generic.List[object]]::new()
            $bytes = 0
        }
        $steps.Add($step)
        $lines.Add($entry)
        $bytes += $size
    }
    if ($steps.Count -gt 0) {
        $chunks.Add([pscustomobject]@{ steps = $steps.ToArray(); entries = $lines.ToArray() })
    }
    return , $chunks.ToArray()
}

# Step results are only in the plan's event journal: step.failed / step.stalled name the step, step.succeeded the rest.
function Get-PlanStepOutcome {
    param([string]$Id)
    $failed = [System.Collections.Generic.List[object]]::new()
    $succeeded = 0
    $complete = $true
    $after = 0L
    while ($true) {
        $batch = Invoke-PlanRequest GET "/v1/plans/$Id/events?after=$after&limit=512&waitMillis=0"
        if ([bool]$batch.truncated) { $complete = $false }
        $events = @($batch.events)
        foreach ($planEvent in $events) {
            switch ([string]$planEvent.type) {
                'step.succeeded' { $succeeded++ }
                { $_ -in 'step.failed', 'step.stalled' } {
                    $failed.Add([pscustomobject]@{ stepId = [string]$planEvent.data.stepId; reason = [string]$planEvent.data.reason })
                }
            }
            $after = [long]$planEvent.sequence
        }
        if ($events.Count -lt 512 -or $after -ge [long]$batch.latestSequence) { break }
    }
    return [pscustomobject]@{ failed = $failed.ToArray(); succeeded = $succeeded; complete = $complete }
}

function Invoke-CommandChunk {
    param($Batch, [int]$Index, [int]$Total, [string]$Name)
    $first = $Batch.entries[0].line
    $last = $Batch.entries[$Batch.entries.Count - 1].line
    $result = [ordered]@{
        chunk = $Index; of = $Total; firstLine = $first; lastLine = $last
        steps = $Batch.steps.Count; ok = 0; failed = 0; status = 'NOT_RUN'; planId = ''; message = ''
        outcomeComplete = $true; failures = @()
    }
    $id = [Guid]::NewGuid().ToString()
    $result.planId = $id
    $plan = [ordered]@{
        schemaVersion = 1
        name = "$Name-$Index"
        defaults = [ordered]@{ timeoutTicks = 200; maxAttempts = 1 }
        steps = @($Batch.steps)
    }
    $body = [ordered]@{ protocolVersion = 1; planId = $id; plan = $plan } | ConvertTo-Json -Depth 10 -Compress
    try {
        $null = Invoke-PlanRequest POST '/v1/plans' $body
        $snapshot = Wait-PlanTerminal -Id $id -Deadline ([DateTimeOffset]::UtcNow.AddSeconds($ChunkTimeoutSeconds))
        if ($null -eq $snapshot) {
            try { $null = Invoke-PlanRequest POST "/v1/plans/$id/cancel" '{}' -TimeoutSeconds ([Math]::Max(1, [Math]::Min(3, $RequestTimeoutSeconds))) } catch { }
            $result.status = 'TIMED_OUT'
            $result.message = "Chunk did not finish within $ChunkTimeoutSeconds s; cancel requested."
            $result.failed = $Batch.steps.Count
            return $result
        }
        $result.status = [string]$snapshot.plan.status
        $result.message = [string]$snapshot.plan.message
        $outcome = Get-PlanStepOutcome -Id $id
        $byLine = @{}
        foreach ($entry in $Batch.entries) { $byLine["L$($entry.line)"] = $entry }
        $failures = [System.Collections.Generic.List[object]]::new()
        foreach ($failure in $outcome.failed) {
            $entry = $byLine[$failure.stepId]
            $failures.Add([ordered]@{
                line = if ($null -ne $entry) { $entry.line } else { 0 }
                command = if ($null -ne $entry) { $entry.command } else { '' }
                reason = $failure.reason
            })
        }
        $result.failures = $failures.ToArray()
        $result.failed = $result.failures.Count
        $result.ok = [Math]::Max(0, $Batch.steps.Count - $result.failed)
        $result.outcomeComplete = $outcome.complete
        if ($result.status -ne 'SUCCEEDED' -and $result.failed -eq 0) {
            # The plan failed without a step failure being journaled (or the journal was truncated).
            $result.failed = $Batch.steps.Count - $outcome.succeeded
            $result.ok = $outcome.succeeded
        }
    } catch {
        $result.status = 'REQUEST_FAILED'
        $result.message = $_.Exception.Message
        $result.failed = $Batch.steps.Count
        $result.ok = 0
        $result['httpStatus'] = if ($_.Exception.Data.Contains('status')) { [int]$_.Exception.Data['status'] } else { 0 }
    }
    return $result
}

function Invoke-CommandsOperation {
    try {
        $entries = Read-CommandFile -Path $File
        $chunks = New-CommandChunks -Entries $entries -Count $Chunk -Ticks $FeedbackTicks -FailureMode $OnFailure
        # Connection check before anything runs: unreachable bridge or bad token is exit 2, not a failed chunk.
        $bridgeStatus = Invoke-PlanRequest GET '/v1/status'
        $bridgeWait = 25000
        if ($bridgeStatus.PSObject.Properties['maxEventWaitMillis']) { $bridgeWait = [int]$bridgeStatus.maxEventWaitMillis }
        $script:effectiveWaitMillis = [Math]::Min($WaitMillis, $bridgeWait)
    } catch {
        [Console]::Error.WriteLine($_.Exception.Message)
        $script:commandsExit = 2
        return
    }
    $script:rateLimitWindowSeconds = 180
    $name = 'cma-commands'
    $label = if ([string]::IsNullOrWhiteSpace($InstanceName)) { $BaseUrl } else { $InstanceName }
    $say = {
        param([string]$Text)
        if (-not $Json) { Write-Output $Text }
    }
    & $say "commands: $($entries.Count) command(s) from $File in $($chunks.Count) chunk(s) of up to $Chunk -> $label"
    $summaries = [System.Collections.Generic.List[object]]::new()
    $halt = $false
    for ($index = 0; $index -lt $chunks.Count; $index++) {
        $chunkData = $chunks[$index]
        if ($halt) {
            $skipped = [ordered]@{
                chunk = $index + 1; of = $chunks.Count
                firstLine = $chunkData.entries[0].line; lastLine = $chunkData.entries[$chunkData.entries.Count - 1].line
                steps = $chunkData.steps.Count; ok = 0; failed = 0; status = 'NOT_RUN'; planId = ''
                message = 'Skipped after an earlier failure.'; outcomeComplete = $true; failures = @()
            }
            $summaries.Add($skipped)
            & $say "chunk $($index + 1)/$($chunks.Count) lines $($skipped.firstLine)-$($skipped.lastLine): not run"
            continue
        }
        $summary = Invoke-CommandChunk -Batch $chunkData -Index ($index + 1) -Total $chunks.Count -Name $name
        $summaries.Add($summary)
        $approx = if ($summary.outcomeComplete) { '' } else { ' (event journal truncated; counts approximate)' }
        & $say ("chunk $($summary.chunk)/$($summary.of) lines $($summary.firstLine)-$($summary.lastLine): " +
            "$($summary.steps) steps, $($summary.ok) ok, $($summary.failed) failed [$($summary.status)]$approx")
        if ($summary.status -notin @('SUCCEEDED') -and $summary.message) { & $say "  $($summary.message)" }
        foreach ($failure in @($summary.failures | Select-Object -First 5)) {
            & $say "  line $($failure.line): $($failure.command) -> $($failure.reason)"
        }
        if (@($summary.failures).Count -gt 5) { & $say "  ... $(@($summary.failures).Count - 5) more failed step(s)" }
        $chunkBroken = $summary.status -in @('REQUEST_FAILED', 'TIMED_OUT', 'CANCELLED', 'NEEDS_ATTENTION')
        if ($chunkBroken -or ($summary.failed -gt 0 -and $OnFailure -eq 'stop')) { $halt = $true }
    }
    $okSteps = 0; $failedSteps = 0
    foreach ($entry in $summaries) { $okSteps += [int]$entry.ok; $failedSteps += [int]$entry.failed }
    $notRun = @($summaries | Where-Object { $_.status -eq 'NOT_RUN' }).Count
    $exit = if ($failedSteps -gt 0 -or $notRun -gt 0) { 1 } else { 0 }
    & $say "total: $($entries.Count) commands, $okSteps ok, $failedSteps failed, $notRun chunk(s) not run"
    if ($Json) {
        [ordered]@{
            ok = ($exit -eq 0); exitCode = $exit; file = $File; commands = $entries.Count
            chunks = @($summaries); okSteps = $okSteps; failedSteps = $failedSteps; chunksNotRun = $notRun
        } | ConvertTo-Json -Depth 8
    }
    $script:commandsExit = $exit
}

if ($Operation -eq 'commands') {
    $script:commandsExit = 2
    Invoke-CommandsOperation
    exit $script:commandsExit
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
        $eventsWait = Get-EffectiveWaitMillis
        $eventsTimeout = [Math]::Max(5, [int][Math]::Ceiling($eventsWait / 1000.0) + 10)
        $result = Invoke-PlanRequest GET "/v1/plans/$PlanId/events?after=$AfterSequence&limit=$Limit&waitMillis=$eventsWait" -TimeoutSeconds $eventsTimeout
    }
    'cancel' {
        Assert-PlanId
        $result = Invoke-PlanRequest POST "/v1/plans/$PlanId/cancel" '{}' -TimeoutSeconds ([Math]::Max(1, [Math]::Min(3, $RequestTimeoutSeconds)))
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
