[CmdletBinding()]
param(
    # Empty means every discovered edition profile.
    [string[]]$MinecraftVersion = @(),
    [ValidateRange(1, 64)]
    [int]$MaxWorkers = 4
)

# Builds every listed Minecraft version and its profile's loader set.
# Exit 0 only when every build passes.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$build = Join-Path $PSScriptRoot 'cma-edition-build.ps1'
$versions = @(if ($MinecraftVersion.Count) { Split-CmaListParameter $MinecraftVersion } else {
    $matrix = @(& $build -List | ConvertFrom-Json)
    $matrix | ForEach-Object minecraftVersion | Sort-Object -Unique
})
if ($versions.Count -eq 0) { throw 'No edition profiles were found to validate.' }
foreach ($version in $versions) {
    Write-Host "== building Minecraft $version (all profile loaders)"
    & pwsh -NoProfile -File $build -MinecraftVersion $version -MaxWorkers $MaxWorkers
    if ($LASTEXITCODE -ne 0) { Write-Host "FAILED: edition build for $version"; exit 1 }
}
Write-Host "Edition validation passed for: $($versions -join ', ')"
exit 0
