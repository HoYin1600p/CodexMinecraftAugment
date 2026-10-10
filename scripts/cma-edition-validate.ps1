[CmdletBinding()]
param(
    # Minecraft versions to build (profiles in editions/minecraft-26.1/versions).
    [string[]]$MinecraftVersion = @('26.2', '26.1.2'),
    [ValidateRange(1, 64)]
    [int]$MaxWorkers = 4
)

# Validation for 26.x edition changes: builds Fabric and NeoForge (with the unit tests, which run in the Fabric build)
# for every listed Minecraft version through cma-edition-build.ps1, and checks the action catalog still loads.
# Exit 0 only when every build passes.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$versions = @(Split-CmaListParameter $MinecraftVersion)
$build = Join-Path $PSScriptRoot 'cma-edition-build.ps1'
foreach ($version in $versions) {
    Write-Host "== building Minecraft $version (fabric + neoforge)"
    & pwsh -NoProfile -File $build -MinecraftVersion $version -MaxWorkers $MaxWorkers
    if ($LASTEXITCODE -ne 0) { Write-Host "FAILED: edition build for $version"; exit 1 }
}
Write-Host "Edition validation passed for: $($versions -join ', ')"
exit 0
