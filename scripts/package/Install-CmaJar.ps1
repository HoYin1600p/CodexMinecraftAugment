[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$InstanceName,
    [string]$RepositoryRoot = '',
    [string]$PrismRoot = '',
    [string]$JarPath = '',
    [switch]$DryRun,
    # Explicit opt-in for an isolated automation instance; see Set-CmaAutomationConfig.ps1. Never implied.
    [switch]$PrepareAutomation
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
if ([string]::IsNullOrWhiteSpace($JarPath)) { $JarPath = Join-Path $root ([string]$manifest.mod.jarPath) }
$jar = Get-Item -LiteralPath $JarPath -ErrorAction Stop
if ($jar.Name -match '-slim\.jar$') { throw 'Refusing to install the slim CMA JAR.' }
$sourceHash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
if ($sourceHash -ne ([string]$manifest.mod.sha256).ToLowerInvariant()) { throw 'CMA JAR hash does not match the package manifest.' }
. (Join-Path $root 'scripts/cma-platform.ps1')
. (Join-Path $root 'scripts/cma-game-process.ps1')
if ([string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot = Get-CmaDefaultPrismRoot }

$resolved = (& (Join-Path $root 'scripts\prism-codex.ps1') resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
$instance = $resolved.instance
# The shared resolver (cma-game-process.ps1), re-checked here so a stale or recycled registry PID never counts and a
# client that crashed before its bridge started (old registry, live JVM) is still refused.
$game = Get-CmaPrismRecordGameProcess -Instance $instance
if ($game.running) { throw "Refusing to replace CMA while '$($instance.name)' is running (PID $($game.processId))." }
$historyScript = Join-Path $root 'scripts\history\Register-CmaInstanceHistory.ps1'
function Invoke-AutomationPreparation {
    param([bool]$Preview)
    if (-not $PrepareAutomation) { return $null }
    return (& (Join-Path $PSScriptRoot 'Set-CmaAutomationConfig.ps1') -GameRoot ([string]$instance.gameRoot) -DryRun:$Preview) | ConvertFrom-Json
}
$mods = Join-Path ([string]$instance.gameRoot) 'mods'
$existing = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$' })
$enabled = @($existing | Where-Object { $_.Name -match '\.jar$' -and $_.Name -notmatch '\.disabled$' })
if ($enabled.Count -eq 1 -and (Get-FileHash -LiteralPath $enabled[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sourceHash) {
    $history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root -DryRun:$DryRun) | ConvertFrom-Json
    $automation = Invoke-AutomationPreparation ([bool]$DryRun)
    [ordered]@{ installed = $false; dryRun = [bool]$DryRun; current = $true; instance = $instance.name; path = $enabled[0].FullName; sha256 = $sourceHash; history = $history; automation = $automation } |
        ConvertTo-Json -Depth 20
    return
}

$destination = Join-Path $mods $jar.Name
$backup = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
if ($DryRun) {
    $history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root -DryRun) | ConvertFrom-Json
    $automation = Invoke-AutomationPreparation $true
    [ordered]@{ installed = $false; dryRun = $true; current = $false; instance = $instance.name; source = $jar.FullName; destination = $destination; backup = $backup; existing = @($existing | ForEach-Object { $_.FullName }); history = $history; automation = $automation } |
        ConvertTo-Json -Depth 20
    return
}

$moved = @()
try {
    New-Item -ItemType Directory -Path $mods -Force | Out-Null
    New-Item -ItemType Directory -Path $backup -Force | Out-Null
    foreach ($file in $existing) {
        $target = Join-Path $backup $file.Name
        Move-Item -LiteralPath $file.FullName -Destination $target -Force
        $moved += $target
    }
    Copy-Item -LiteralPath $jar.FullName -Destination $destination -Force
    $destinationHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($destinationHash -ne $sourceHash) { throw 'Deployed CMA JAR hash mismatch.' }
    $active = @(Get-ChildItem -LiteralPath $mods -Filter 'CodexMinecraftAugment-*.jar' -File)
    if ($active.Count -ne 1) { throw "Expected exactly one active CMA JAR, found $($active.Count)." }
} catch {
    if (Test-Path -LiteralPath $destination -PathType Leaf) { Remove-Item -LiteralPath $destination -Force -ErrorAction SilentlyContinue }
    foreach ($file in $moved) {
        if (Test-Path -LiteralPath $file -PathType Leaf) { Move-Item -LiteralPath $file -Destination $mods -Force -ErrorAction SilentlyContinue }
    }
    throw
}

$history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root) | ConvertFrom-Json
$automation = Invoke-AutomationPreparation $false
[ordered]@{ installed = $true; current = $true; instance = $instance.name; path = $destination; backup = $backup; sha256 = $sourceHash; history = $history; automation = $automation } |
    ConvertTo-Json -Depth 20
