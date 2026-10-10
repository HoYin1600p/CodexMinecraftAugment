# Shared by cma-agent.ps1, cma-cli.ps1 and cma-native-plan.ps1 (dot-source it): resolves a Prism instance name to the
# live bridge base URL and token file, so agents pass -InstanceName instead of hand-built -BaseUrl/-TokenFile.
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-game-process.ps1')

function Resolve-CmaInstanceBridge {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$InstanceName,
        [string]$PrismRoot = ''
    )

    if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
        $PrismRoot = Get-CmaDefaultPrismRoot
    }
    $prism = Join-Path $PSScriptRoot 'prism-codex.ps1'

    # Resolving an instance scans every Prism instance and running Java process, so remember the game root per
    # instance name. A cached root is used only while its runtime registry names a live process; otherwise the
    # instance is resolved afresh before failing.
    $cachePath = Join-Path (Get-CmaOperationalDirectory -Name 'prism-runtime') 'agent-resolve-cache.json'
    $cacheKey = ($PrismRoot + '|' + $InstanceName).ToLowerInvariant()
    $cache = [ordered]@{}
    try {
        if (Test-Path -LiteralPath $cachePath -PathType Leaf) {
            (Get-Content -LiteralPath $cachePath -Raw | ConvertFrom-Json).PSObject.Properties |
                ForEach-Object { $cache[$_.Name] = [string]$_.Value }
        }
    } catch {
        $cache = [ordered]@{}
    }

    function Get-LiveRegistry([string]$root) {
        if ([string]::IsNullOrWhiteSpace($root)) { return $null }
        $file = Get-CmaRuntimeRegistryPath -GameRoot $root
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { return $null }
        $value = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json
        # The registry PID must still be this game (image java/javaw and the recorded start time), not a recycled PID.
        $startedProperty = $value.PSObject.Properties['processStartedAt']
        $updatedProperty = $value.PSObject.Properties['updatedAt']
        $game = Resolve-CmaGameProcess -GameRoot $root -JavaProcesses @() -RegistryProcessId ([int]$value.processId) `
            -RegistryProcessStartedAt $(if ($null -eq $startedProperty) { '' } else { [string]$startedProperty.Value }) `
            -RegistryUpdatedAt $(if ($null -eq $updatedProperty) { '' } else { [string]$updatedProperty.Value })
        if (-not $game.running) { return $null }
        return $value
    }

    $gameRoot = if ($cache.Contains($cacheKey)) { $cache[$cacheKey] } else { '' }
    $registry = Get-LiveRegistry $gameRoot
    if ($null -eq $registry) {
        $resolved = (& $prism resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
        $gameRoot = [string]$resolved.instance.gameRoot
        $registryFile = Get-CmaRuntimeRegistryPath -GameRoot $gameRoot
        if (-not (Test-Path -LiteralPath $registryFile -PathType Leaf)) {
            throw "CMA runtime registry is unavailable for '$InstanceName'. Launch the instance first."
        }
        $registry = Get-LiveRegistry $gameRoot
        if ($null -eq $registry) {
            throw "The CMA runtime registry for '$InstanceName' is stale. Launch the instance first."
        }
        $cache[$cacheKey] = $gameRoot
        try { $cache | ConvertTo-Json | Set-Content -LiteralPath $cachePath -Encoding utf8NoBOM } catch { }
    }
    return [pscustomobject]@{
        GameRoot = $gameRoot
        TokenFile = Join-Path $gameRoot 'config/cma/bridge-token.txt'
        BaseUrl = "http://$([string]$registry.bridge.address)"
    }
}
