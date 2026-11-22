<#
.SYNOPSIS
Checks that Prism instances carry the latest CMA build (the package-manifest edition for each instance's Minecraft
version and loader, the build install-mod -Auto installs) and, with -Install, updates the closed ones.

.DESCRIPTION
Run it before launching or driving any client in a CMA session (owner rule, 2026-11-22: an October jar in a QA instance
made screen.connect, world.inspect.block and cma-join fail with "Unknown argument/action"). Prints one JSON object per
instance: instance, running, installedSha256, latestSha256, current and action (none, installed, quit-first,
no-edition). Exit code 0 when every instance is current (or was just updated), 1 otherwise.
A running client is never touched: quit it with cma-instance.ps1 quit, then rerun with -Install.

.EXAMPLE
pwsh -NoProfile -File Test-CmaClientJar.ps1 -Instance 'MasuGUI QA,MasuGUI VH QA' -Install
#>
param(
    [Parameter(Mandatory = $true)][string[]]$Instance,
    [switch]$Install,
    [string]$RepositoryRoot = ''
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not $RepositoryRoot) {
    $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../../..')).Path
}
$instanceScript = Join-Path $RepositoryRoot 'scripts/cma-instance.ps1'
$manifestPath = Join-Path $RepositoryRoot 'updates/manifest.json'
foreach ($required in @($instanceScript, $manifestPath)) {
    if (-not (Test-Path -LiteralPath $required)) { throw "$required not found (pass -RepositoryRoot)" }
}
$editions = @((Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json).mod.editions)
$listed = pwsh -NoProfile -File $instanceScript list | Out-String | ConvertFrom-Json
$known = @($listed.instances)
$prismRoot = Join-Path $HOME '.local/share/PrismLauncher/instances'

$Instance = @($Instance | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$allCurrent = $true
foreach ($name in $Instance) {
    $entry = @($known | Where-Object { $_.name -eq $name -or $_.instanceId -eq $name }) | Select-Object -First 1
    if (-not $entry) { throw "no Prism instance named '$name'" }
    $loader = switch -Regex ([string]$entry.loader) {
        'neoforged' { 'neoforge'; break }
        'minecraftforge' { 'forge'; break }
        'fabric' { 'fabric'; break }
        default { [string]$entry.loader }
    }
    $edition = @($editions | Where-Object { $_.minecraftVersion -eq $entry.minecraftVersion -and $_.loader -eq $loader }) |
        Select-Object -First 1
    $latest = if ($edition) { [string]$edition.sha256 } else { '' }
    $modsFolder = Join-Path (Join-Path $prismRoot $entry.instanceId) 'minecraft/mods'
    $jars = @(Get-ChildItem -LiteralPath $modsFolder -Filter 'CodexMinecraftAugment-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'slim' })
    $installed = if ($jars.Count -eq 1) { (Get-FileHash -LiteralPath $jars[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant() } else { '' }
    $current = $latest -ne '' -and $installed -eq $latest
    $action = 'none'
    if (-not $edition) {
        $action = 'no-edition'
        $allCurrent = $false
    } elseif (-not $current) {
        if ($entry.running) {
            $action = 'quit-first'
            $allCurrent = $false
        } elseif ($Install) {
            $result = pwsh -NoProfile -File $instanceScript install-mod -Instance $entry.instanceId -Auto | Out-String | ConvertFrom-Json
            if (-not $result.ok) { throw "install-mod -Auto failed for '$name'" }
            $action = 'installed'
        } else {
            $allCurrent = $false
        }
    }
    [pscustomobject]@{ instance = $name; running = [bool]$entry.running; installedSha256 = $installed; latestSha256 = $latest
        jars = $jars.Count; current = $current; action = $action } | ConvertTo-Json -Compress
}
exit ($(if ($allCurrent) { 0 } else { 1 }))
