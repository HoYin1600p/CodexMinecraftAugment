[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('context', 'state', 'chat', 'players', 'do', 'guide')]
    [string]$Operation,
    [Parameter(Mandatory = $true)]
    [string]$InstanceName,
    [string]$Action = '',
    [string]$ArgumentsJson = '{}',
    [string]$Goal = '',
    [ValidateRange(0, [long]::MaxValue)][long]$AfterSequence = 0,
    [ValidateRange(1, 100)][int]$Limit = 50,
    [ValidateRange(1, 1728000)][int]$TimeoutTicks = 1200,
    [ValidateRange(1, 3600)][int]$WallTimeoutSeconds = 180,
    [ValidateRange(1, 3600)][int]$RequestTimeoutSeconds = 15,
    [switch]$CompactInventory,
    [string]$PrismRoot = '',
    # Optional client-session identity guard: refuse dispatch if the resolved bridge belongs to another process.
    [ValidateRange(0, 2147483647)][int]$ExpectedProcessId = 0,
    [string]$ExpectedProcessStartTimeUtc = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-instance-bridge.ps1')

$cli = Join-Path $PSScriptRoot 'cma-cli.ps1'
$bridge = Resolve-CmaInstanceBridge -InstanceName $InstanceName -PrismRoot $PrismRoot `
    -ExpectedProcessId $ExpectedProcessId -ExpectedProcessStartTimeUtc $ExpectedProcessStartTimeUtc
$tokenFile = $bridge.TokenFile
$baseUrl = $bridge.BaseUrl

try {
switch ($Operation) {
    'context' {
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'agent.context' `
            -ArgumentsJson '{}' -TimeoutTicks 200 -WallTimeoutSeconds 30 -RequestTimeoutSeconds $RequestTimeoutSeconds -Compact
    }
    'state' {
        $arguments = [ordered]@{
            afterSequence = $AfterSequence
            chatLimit = $Limit
            compact = [bool]$CompactInventory
        } | ConvertTo-Json -Compress
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.full' `
            -ArgumentsJson $arguments -TimeoutTicks 200 -WallTimeoutSeconds 30 -RequestTimeoutSeconds $RequestTimeoutSeconds -Compact
    }
    'chat' {
        $arguments = [ordered]@{
            afterSequence = $AfterSequence
            limit = $Limit
        } | ConvertTo-Json -Compress
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.chat' `
            -ArgumentsJson $arguments -TimeoutTicks 200 -WallTimeoutSeconds 30 -RequestTimeoutSeconds $RequestTimeoutSeconds -Compact
    }
    'players' {
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.players' `
            -ArgumentsJson '{}' -TimeoutTicks 200 -WallTimeoutSeconds 30 -RequestTimeoutSeconds $RequestTimeoutSeconds -Compact
    }
    'do' {
        if ([string]::IsNullOrWhiteSpace($Action)) {
            throw 'The do operation requires -Action.'
        }
        Assert-CmaExpectedBridgeSession -Bridge $bridge -ExpectedProcessId $ExpectedProcessId `
            -ExpectedProcessStartTimeUtc $ExpectedProcessStartTimeUtc -Context "action '$Action'"
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action $Action `
            -ArgumentsJson $ArgumentsJson -TimeoutTicks $TimeoutTicks `
            -WallTimeoutSeconds $WallTimeoutSeconds -RequestTimeoutSeconds $RequestTimeoutSeconds -Compact
    }
    'guide' {
        $catalog = (& $cli actions -BaseUrl $baseUrl -TokenFile $tokenFile -RequestTimeoutSeconds $RequestTimeoutSeconds) | ConvertFrom-Json
        $schemas = @($catalog.schemas)
        if (-not [string]::IsNullOrWhiteSpace($Goal)) {
            $terms = @($Goal.ToLowerInvariant() -split '[^a-z0-9_.]+' | Where-Object { $_.Length -gt 2 })
            $schemas = @($schemas | Where-Object {
                $haystack = ("$($_.name) $($_.category) $($_.summary)").ToLowerInvariant()
                @($terms | Where-Object { $haystack.Contains($_) }).Count -gt 0
            })
        }
        [ordered]@{
            instance = $InstanceName
            goal = $Goal
            stateFirst = 'Run cma-agent.ps1 state before planning. Retain data.chat.nextSequence and pass it as -AfterSequence on later state/chat reads.'
            contextFallback = 'Use context only when compact player/crosshair/item totals are sufficient and chat, tab list, full slots, and controlled keys are unnecessary.'
            inputBatching = 'Use input.apply for simultaneous held keys, camera, and hotbar changes. Resolve translation keys from input.catalog and release CMA-owned input after movement.'
            imageEscalation = 'Use observe.capture only when semantic state cannot answer the question or visual rendering itself is under test.'
            execution = 'Run cma-agent.ps1 do once per semantic action; it submits, waits, and returns the terminal result.'
            actions = @($schemas | Sort-Object category, name | Select-Object name, category, readOnly, summary, focusRequirement, arguments)
        } | ConvertTo-Json -Depth 20
    }
}
} catch {
    # A bridge that cannot be reached may be held by a pack pre-launch updater window: report that reason (read-only probe).
    if ($_.Exception.Message -match 'CMA bridge request failed') { Assert-CmaNoPrelaunchUpdater -GameRoot $bridge.GameRoot }
    throw
}
