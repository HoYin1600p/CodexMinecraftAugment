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
    [string]$PrismRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')

if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
}
$prism = Join-Path $PSScriptRoot 'prism-codex.ps1'
$cli = Join-Path $PSScriptRoot 'cma-cli.ps1'
$resolved = (& $prism resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
$gameRoot = [string]$resolved.instance.gameRoot
$tokenFile = Join-Path $gameRoot 'config/cma/bridge-token.txt'
$registryFile = Get-CmaRuntimeRegistryPath -GameRoot $gameRoot
if (-not (Test-Path -LiteralPath $registryFile -PathType Leaf)) {
    throw "CMA runtime registry is unavailable for '$InstanceName'. Launch the instance first."
}
$registry = Get-Content -LiteralPath $registryFile -Raw | ConvertFrom-Json
$process = Get-Process -Id ([int]$registry.processId) -ErrorAction SilentlyContinue
if ($null -eq $process) {
    throw "The CMA runtime registry for '$InstanceName' is stale. Launch the instance first."
}
$baseUrl = "http://$([string]$registry.bridge.address)"

switch ($Operation) {
    'context' {
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'agent.context' `
            -ArgumentsJson '{}' -TimeoutTicks 200 -WallTimeoutSeconds 30 -Compact
    }
    'state' {
        $arguments = [ordered]@{
            afterSequence = $AfterSequence
            chatLimit = $Limit
        } | ConvertTo-Json -Compress
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.full' `
            -ArgumentsJson $arguments -TimeoutTicks 200 -WallTimeoutSeconds 30 -Compact
    }
    'chat' {
        $arguments = [ordered]@{
            afterSequence = $AfterSequence
            limit = $Limit
        } | ConvertTo-Json -Compress
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.chat' `
            -ArgumentsJson $arguments -TimeoutTicks 200 -WallTimeoutSeconds 30 -Compact
    }
    'players' {
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action 'state.players' `
            -ArgumentsJson '{}' -TimeoutTicks 200 -WallTimeoutSeconds 30 -Compact
    }
    'do' {
        if ([string]::IsNullOrWhiteSpace($Action)) {
            throw 'The do operation requires -Action.'
        }
        & $cli invoke -BaseUrl $baseUrl -TokenFile $tokenFile -Action $Action `
            -ArgumentsJson $ArgumentsJson -TimeoutTicks $TimeoutTicks `
            -WallTimeoutSeconds $WallTimeoutSeconds -Compact
    }
    'guide' {
        $catalog = (& $cli actions -BaseUrl $baseUrl -TokenFile $tokenFile) | ConvertFrom-Json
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
