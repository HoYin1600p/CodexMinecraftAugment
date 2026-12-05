# Shared by cma-agent.ps1, cma-cli.ps1 and cma-native-plan.ps1 (dot-source it): resolves a Prism instance name to the
# live bridge base URL and token file, so agents pass -InstanceName instead of hand-built -BaseUrl/-TokenFile.
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-game-process.ps1')

# Runs the read-only startup diagnostics once per process and stops with their reason when the instance is held by a
# pack pre-launch updater window (prelaunch_updater_active). Called only after the bridge proved unreachable, so
# agents get that reason instead of a DNS or stale-registry error. Nothing is accepted, dismissed or focused.
# CMA_STARTUP_DIAGNOSTICS_SCRIPT replaces the diagnostics script (tests only).
$script:CmaUpdaterProbeDone = $false
function Assert-CmaNoPrelaunchUpdater {
    param([string]$GameRoot, [string]$InstancePath = '')
    if ($script:CmaUpdaterProbeDone -or [string]::IsNullOrWhiteSpace($GameRoot)) { return }
    $script:CmaUpdaterProbeDone = $true
    $diagnostics = if ([string]::IsNullOrWhiteSpace($env:CMA_STARTUP_DIAGNOSTICS_SCRIPT)) {
        Join-Path $PSScriptRoot 'cma-startup-diagnostics.ps1'
    } else { $env:CMA_STARTUP_DIAGNOSTICS_SCRIPT }
    $arguments = @{ GameRoot = $GameRoot; Format = 'Object' }
    if (-not [string]::IsNullOrWhiteSpace($InstancePath)) { $arguments.InstancePath = $InstancePath }
    try { $probe = & $diagnostics @arguments } catch { return }
    if ($null -ne $probe -and [string]$probe.state -eq 'prelaunch_updater_active') {
        throw "The CMA bridge is not reachable: the instance is held by a pre-launch updater window (prelaunch_updater_active). $([string]$probe.reason) Next: $([string]$probe.nextStep)"
    }
}

function Test-CmaExpectedProcessIdentity {
    param(
        [int]$ActualProcessId,
        [int]$ExpectedProcessId = 0,
        [string]$ExpectedProcessStartTimeUtc = ''
    )
    if ($ExpectedProcessId -le 0 -and [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        return $true
    }
    if ($ActualProcessId -le 0) {
        return $false
    }
    if ($ExpectedProcessId -gt 0 -and $ActualProcessId -ne $ExpectedProcessId) {
        return $false
    }
    if (-not [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        $proc = Get-Process -Id $ActualProcessId -ErrorAction SilentlyContinue
        if ($null -eq $proc) { return $false }
        try {
            $actualTicks = $proc.StartTime.ToUniversalTime().Ticks
        } catch {
            return $false
        }
        $rawExpected = $ExpectedProcessStartTimeUtc.Trim()
        if ($rawExpected.StartsWith('ticks:')) { return $false }
        try {
            $expectedTicks = if ($rawExpected -match '^\d+$') {
                [long]$rawExpected
            } else {
                [DateTimeOffset]::Parse($rawExpected).UtcDateTime.Ticks
            }
        } catch {
            return $false
        }
        if ([math]::Abs([long]$actualTicks - [long]$expectedTicks) -gt [TimeSpan]::FromMilliseconds(10).Ticks) {
            return $false
        }
    }
    return $true
}

function Assert-CmaExpectedBridgeSession {
    param(
        [Parameter(Mandatory = $true)]$Bridge,
        [int]$ExpectedProcessId = 0,
        [string]$ExpectedProcessStartTimeUtc = '',
        [string]$Context = 'dispatch'
    )
    if ($ExpectedProcessId -le 0 -and [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        return
    }
    $regPath = if ($Bridge.PSObject.Properties['RegistryPath'] -and -not [string]::IsNullOrWhiteSpace([string]$Bridge.RegistryPath)) {
        [string]$Bridge.RegistryPath
    } else {
        Get-CmaRuntimeRegistryPath -GameRoot ([string]$Bridge.GameRoot)
    }
    if (-not (Test-Path -LiteralPath $regPath -PathType Leaf)) {
        throw "CMA client session changed before ${Context}: runtime registry disappeared ($regPath); refusing to dispatch."
    }
    $latest = Get-Content -LiteralPath $regPath -Raw | ConvertFrom-Json
    $latestPid = [int]$latest.processId
    if (-not (Test-CmaExpectedProcessIdentity -ActualProcessId $latestPid -ExpectedProcessId $ExpectedProcessId -ExpectedProcessStartTimeUtc $ExpectedProcessStartTimeUtc)) {
        throw "CMA client session changed before ${Context} (registry PID=$latestPid, expected PID=$ExpectedProcessId); refusing to dispatch to changed client session."
    }
    $latestAddr = if ($latest.bridge -and $latest.bridge.address) { [string]$latest.bridge.address } else { '' }
    $expectedAddr = if ($Bridge.PSObject.Properties['BridgeAddress']) { [string]$Bridge.BridgeAddress } else { '' }
    if (-not [string]::IsNullOrWhiteSpace($expectedAddr) -and $latestAddr -ne $expectedAddr) {
        throw "CMA client session changed before ${Context} (bridge address '$latestAddr' != '$expectedAddr'); refusing to dispatch to changed client session."
    }
}

function Resolve-CmaInstanceBridge {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$InstanceName,
        [string]$PrismRoot = '',
        [ValidateRange(0, 2147483647)][int]$ExpectedProcessId = 0,
        [string]$ExpectedProcessStartTimeUtc = ''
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
            -RegistryProcessStartedAt $(if ($null -eq $startedProperty) { '' } else { $startedProperty.Value }) `
            -RegistryUpdatedAt $(if ($null -eq $updatedProperty) { '' } else { $updatedProperty.Value })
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
            Assert-CmaNoPrelaunchUpdater -GameRoot $gameRoot -InstancePath ([string]$resolved.instance.instancePath)
            throw "CMA runtime registry is unavailable for '$InstanceName'. Launch the instance first."
        }
        $registry = Get-LiveRegistry $gameRoot
        if ($null -eq $registry) {
            Assert-CmaNoPrelaunchUpdater -GameRoot $gameRoot -InstancePath ([string]$resolved.instance.instancePath)
            throw "The CMA runtime registry for '$InstanceName' is stale. Launch the instance first."
        }
        $cache[$cacheKey] = $gameRoot
        try { $cache | ConvertTo-Json | Set-Content -LiteralPath $cachePath -Encoding utf8NoBOM } catch { }
    }
    $registryPid = [int]$registry.processId
    if (-not (Test-CmaExpectedProcessIdentity -ActualProcessId $registryPid -ExpectedProcessId $ExpectedProcessId -ExpectedProcessStartTimeUtc $ExpectedProcessStartTimeUtc)) {
        throw "CMA client session changed for '$InstanceName' (registry PID=$registryPid, expected PID=$ExpectedProcessId); refusing to dispatch to changed client session."
    }
    $script:CmaLastBridgeGameRoot = $gameRoot
    $bridgeAddr = [string]$registry.bridge.address
    return [pscustomobject]@{
        GameRoot         = $gameRoot
        TokenFile        = Join-Path $gameRoot 'config/cma/bridge-token.txt'
        BaseUrl          = "http://$bridgeAddr"
        BridgeAddress    = $bridgeAddr
        RegistryPath     = (Get-CmaRuntimeRegistryPath -GameRoot $gameRoot)
        ProcessId        = $registryPid
        ProcessStartedAt = if ($registry.PSObject.Properties['processStartedAt']) { [string]$registry.processStartedAt } else { '' }
    }
}
