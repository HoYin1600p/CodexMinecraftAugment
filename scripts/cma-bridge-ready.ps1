[CmdletBinding(DefaultParameterSetName = 'Instance')]
param(
    [Parameter(Mandatory = $true, ParameterSetName = 'Instance')]
    [string]$InstanceName,
    [Parameter(Mandatory = $true, ParameterSetName = 'GameRoot')]
    [string]$GameRoot,
    [string]$PrismRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if ($PSCmdlet.ParameterSetName -eq 'Instance') {
    if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
        $PrismRoot = Get-CmaDefaultPrismRoot
    }
    $resolved = (& (Join-Path $PSScriptRoot 'prism-codex.ps1') resolve `
        -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
    $GameRoot = [string]$resolved.instance.gameRoot
}

$GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
$registryPath = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
$tokenPath = Join-Path $GameRoot 'config/cma/bridge-token.txt'
if (-not (Test-Path -LiteralPath $registryPath -PathType Leaf)) {
    throw "CMA runtime registry is missing: $registryPath. Launch this instance with CMA installed and bridge.enabled=true."
}
if (-not (Test-Path -LiteralPath $tokenPath -PathType Leaf)) {
    throw "CMA bridge token is missing: $tokenPath. Wait for client setup or verify bridge.enabled=true."
}

$registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
if (-not [bool]$registry.processActive) {
    throw "CMA runtime registry reports that the client is stopped: $registryPath"
}
$processId = [int]$registry.processId
if ($processId -le 0 -or $null -eq (Get-Process -Id $processId -ErrorAction SilentlyContinue)) {
    throw "CMA runtime registry is stale; process $processId is not running: $registryPath"
}

$address = [string]$registry.bridge.address
if ($address -notmatch '^127\.0\.0\.1:(\d+)$') {
    throw "CMA runtime registry contains an invalid loopback bridge address: '$address'"
}
$baseUrl = "http://$address"
$readyJson = & (Join-Path $PSScriptRoot 'cma-cli.ps1') ready -BaseUrl $baseUrl -TokenFile $tokenPath
$ready = $readyJson | ConvertFrom-Json

$phase = if (-not [string]::IsNullOrWhiteSpace([string]$ready.lifecyclePhase)) {
    [string]$ready.lifecyclePhase
} elseif ($null -ne $registry.PSObject.Properties['lifecyclePhase']) {
    [string]$registry.lifecyclePhase
} else {
    ''
}

[ordered]@{
    ready = [bool]$ready.ready
    instance = if ($PSCmdlet.ParameterSetName -eq 'Instance') { $InstanceName } else { [string]$registry.instanceId }
    gameRoot = $GameRoot
    processId = $processId
    endpoint = $baseUrl
    authenticated = [bool]$ready.authenticated
    running = [bool]$ready.running
    armed = [bool]$ready.armed
    lifecyclePhase = $phase
    screen = [string]$registry.screen
    playerPresent = [bool]$registry.playerPresent
    guidance = [string]$ready.guidance
    next = if ([bool]$ready.armed -and -not [bool]$registry.playerPresent) {
        "Use cma-cli.ps1 invoke -Action screen.enter_world, or cma-fast-session.ps1 ready for launch plus sole-world entry."
    } elseif ([bool]$ready.armed) {
        "Use cma-cli.ps1 invoke or cma-agent.ps1 action."
    } else {
        "Arm locally with /cma bridge arm; authentication alone does not permit mutations."
    }
} | ConvertTo-Json -Depth 10
