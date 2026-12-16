[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    # Build every edition profile first (cma-edition-build.ps1 -Loader all). Without it the existing build outputs are used.
    [switch]$Build,
    # Print the plan (jars, destinations, hashes, the mod.editions block) and change nothing.
    [switch]$DryRun,
    # Publish only the editions whose jar exists; the rest are left out of mod.editions and reported.
    [switch]$SkipMissing,
    # Restrict to one Minecraft version (profile name). The mod.editions block is rewritten whole, so editions of
    # other versions drop out of it: leave this unset for a release.
    [string]$MinecraftVersion = ''
)

# Release helper: copies the built edition jars to libs/editions/<minecraftVersion>/<loader>/<jar name>, hashes them
# and writes the mod.editions array of updates/manifest.json. Only the "mod" block changes (version, jarPath and
# sha256 of the Forge 1.18.2 root jar stay as they are and become the first edition); sequence, feed and every other
# field are untouched, so the existing rebind and release tooling keeps working.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot 'CmaEditionJars.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifestPath = Join-Path $root 'updates/manifest.json'
$manifestText = [System.IO.File]::ReadAllText($manifestPath)
$manifest = $manifestText | ConvertFrom-Json
$buildScript = Join-Path $PSScriptRoot '..\cma-edition-build.ps1'

function Get-ProfileRows {
    return @((& $buildScript -RepositoryRoot $root -List) | ConvertFrom-Json)
}

$rows = @(Get-ProfileRows)
if ($MinecraftVersion) { $rows = @($rows | Where-Object { $_.minecraftVersion -ceq $MinecraftVersion }) }
if ($rows.Count -eq 0) { throw 'No edition profile matches; nothing to publish.' }

$built = @()
if ($Build -and -not $DryRun) {
    $hostPath = (Get-Process -Id $PID).Path
    foreach ($version in @($rows | ForEach-Object { $_.minecraftVersion } | Select-Object -Unique)) {
        & $hostPath -NoProfile -NonInteractive -File $buildScript -RepositoryRoot $root -MinecraftVersion $version -Loader all 2>&1 |
            ForEach-Object { Write-Host $_ }
        if ($LASTEXITCODE -ne 0) { throw "Edition build for Minecraft $version failed (exit $LASTEXITCODE)." }
        $built += $version
    }
    $rows = @(Get-ProfileRows)
    if ($MinecraftVersion) { $rows = @($rows | Where-Object { $_.minecraftVersion -ceq $MinecraftVersion }) }
}

$plan = @()
$missing = @()
foreach ($row in @($rows | Sort-Object { $_.minecraftVersion }, { $_.loader })) {
    $source = [string]$row.jarPath
    $entry = [ordered]@{
        minecraftVersion = [string]$row.minecraftVersion; loader = [string]$row.loader; modVersion = [string]$row.modVersion
        jarPath = "libs/editions/$($row.minecraftVersion)/$($row.loader)/$($row.jarName)"; sha256 = ''
        requires = @(if ($row.loader -eq 'fabric') { [ordered]@{ modId = 'fabric-api' } })
    }
    if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
        $missing += "$($row.loader) $($row.minecraftVersion): $source"
        $plan += [pscustomobject]@{ entry = $entry; source = $source; present = $false }
        continue
    }
    if ($row.jarName -match '-slim\.jar$') { throw "Refusing to publish a slim JAR: $source" }
    # The jar must be what its manifest entry claims: right loader file, Minecraft range containing the version.
    $metadata = Get-CmaJarMetadata -Path $source
    $fit = Test-CmaJarFitsInstance -Metadata $metadata -Target ([pscustomobject]@{ loader = [string]$row.loader; minecraftVersion = [string]$row.minecraftVersion })
    if (-not $metadata.readable -or $metadata.modId -ine 'cma' -or -not $fit.ok) {
        $why = if (-not $metadata.readable) { 'no readable loader metadata' } elseif ($metadata.modId -ine 'cma') { "mod id '$($metadata.modId)'" } else { $fit.reason }
        throw "$($row.jarName) is not a valid $($row.loader) $($row.minecraftVersion) CMA jar: $why."
    }
    $nestedBaritone = Get-CmaJarNestedBaritone -Path $source -MinecraftVersion ([string]$row.minecraftVersion) -Loader ([string]$row.loader) -RepositoryRoot $root
    if (-not $nestedBaritone.ok) {
        throw "$($row.jarName) failed nested Baritone verification ($($nestedBaritone.code)): $($nestedBaritone.reason)"
    }
    $entry.sha256 = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.ToLowerInvariant()
    $plan += [pscustomobject]@{ entry = $entry; source = $source; present = $true }
}
if ($missing.Count -gt 0 -and -not $SkipMissing -and -not $DryRun) {
    throw "Edition jars are missing (build them with -Build or pass -SkipMissing): $($missing -join '; ')"
}

# mod block: keep the root Forge 1.18.2 fields exactly, then the editions (the root jar first).
$modBlock = [ordered]@{}
foreach ($property in $manifest.mod.PSObject.Properties) {
    if ($property.Name -ne 'editions') { $modBlock[$property.Name] = $property.Value }
}
$editions = @([ordered]@{
        minecraftVersion = '1.18.2'; loader = 'forge'; modVersion = [string]$manifest.mod.version
        jarPath = [string]$manifest.mod.jarPath; sha256 = ([string]$manifest.mod.sha256).ToLowerInvariant(); requires = @()
    })
foreach ($item in @($plan | Where-Object { $_.present })) { $editions += $item.entry }
$modBlock['editions'] = $editions

$json = ($modBlock | ConvertTo-Json -Depth 10).Replace("`r`n", "`n")
$indented = ($json -split "`n" | ForEach-Object -Begin { $first = $true } -Process {
        if ($first) { $first = $false; $_ } else { '  ' + $_ }
    }) -join "`n"
$blockMatch = [regex]::Match($manifestText, '(?s)"mod":\s*\{.*?\r?\n  \}')
if (-not $blockMatch.Success) { throw 'Cannot locate the mod block in updates/manifest.json.' }
$newline = if ($manifestText.Contains("`r`n")) { "`r`n" } else { "`n" }
$replacement = '"mod": ' + $indented.Replace("`n", $newline)
$newText = $manifestText.Substring(0, $blockMatch.Index) + $replacement + $manifestText.Substring($blockMatch.Index + $blockMatch.Length)
$null = $newText | ConvertFrom-Json
$changed = ($newText -cne $manifestText)

$copies = @()
foreach ($item in @($plan | Where-Object { $_.present })) {
    $destination = Join-Path $root ($item.entry.jarPath.Replace('/', [System.IO.Path]::DirectorySeparatorChar))
    $already = (Test-Path -LiteralPath $destination -PathType Leaf) -and
        ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -eq $item.entry.sha256)
    $copies += [ordered]@{
        minecraftVersion = $item.entry.minecraftVersion; loader = $item.entry.loader; source = $item.source
        destination = $destination; sha256 = $item.entry.sha256; alreadyPublished = [bool]$already
    }
    if (-not $DryRun -and -not $already) {
        New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
        Copy-Item -LiteralPath $item.source -Destination $destination -Force
        if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -ne $item.entry.sha256) {
            throw "Copied jar hash mismatch: $destination"
        }
    }
}
if (-not $DryRun -and $changed) { [System.IO.File]::WriteAllText($manifestPath, $newText, [System.Text.UTF8Encoding]::new($false)) }

[ordered]@{
    schemaVersion = 1
    dryRun = [bool]$DryRun
    manifest = $manifestPath
    manifestChanged = $changed
    built = @($built)
    wouldBuild = @(if ($Build -and $DryRun) { $rows | ForEach-Object { $_.minecraftVersion } | Select-Object -Unique })
    missing = @($missing)
    jars = @($copies)
    editions = @($editions)
} | ConvertTo-Json -Depth 12
