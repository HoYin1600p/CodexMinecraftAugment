[CmdletBinding()]
param()

# Edition-aware jar selection: version ranges, jar metadata, manifest resolver, Install-CmaJar, cma-instance install-mod
# (fit check, -Auto), deploy planning, running detection for Prism launches, and the Publish-CmaEditionJars helper.
# Everything runs against throw-away fixtures; no Minecraft client, Prism instance or real mods folder is touched.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
. (Join-Path $repository 'scripts/cma-platform.ps1')
. (Join-Path $repository 'scripts/package/CmaEditionJars.Common.ps1')
$hidden = Get-CmaHiddenWindowParameters
$hostExecutable = (Get-Process -Id $PID).Path

function Assert-True([bool]$Condition, [string]$Message) { if (-not $Condition) { throw "FAILED: $Message" } }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
function New-ZipBytes([hashtable]$Entries) {
    $ms = [System.IO.MemoryStream]::new()
    try {
        $zip = [System.IO.Compression.ZipArchive]::new($ms, [System.IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            foreach ($name in $Entries.Keys) {
                $entry = $zip.CreateEntry($name)
                $val = $Entries[$name]
                if ($val -is [byte[]]) {
                    $s = $entry.Open()
                    try { $s.Write($val, 0, $val.Length) } finally { $s.Dispose() }
                } else {
                    $writer = [System.IO.StreamWriter]::new($entry.Open(), [System.Text.UTF8Encoding]::new($false))
                    try { $writer.Write([string]$val) } finally { $writer.Dispose() }
                }
            }
        } finally { $zip.Dispose() }
        return , $ms.ToArray()
    } finally { $ms.Dispose() }
}
function New-ZipFile([string]$Path, [hashtable]$Entries) {
    New-Item -ItemType Directory -Path (Split-Path -Parent $Path) -Force | Out-Null
    $bytes = New-ZipBytes $Entries
    [System.IO.File]::WriteAllBytes($Path, $bytes)
}
function New-BaritoneInnerJarBytes([string]$Loader, [hashtable]$ExtraEntries = @{}, [string]$Marker = 'clean') {
    $entries = @{
        'baritone/api/BaritoneAPI.class' = "stub-$Loader-$Marker"
        'mixins.baritone.json'           = '{"package":"baritone.launch.mixins"}'
    }
    if ($Loader -eq 'fabric') {
        $entries['fabric.mod.json'] = (@{ schemaVersion = 1; id = 'baritone'; version = '1.8.6' } | ConvertTo-Json -Depth 4)
    } else {
        $tomlFile = if ($Loader -eq 'neoforge') { 'META-INF/neoforge.mods.toml' } else { 'META-INF/mods.toml' }
        $entries[$tomlFile] = "[[mods]]`nmodId=`"baritoe`"`nversion=`"1.8.6`"`n"
    }
    foreach ($k in $ExtraEntries.Keys) { $entries[$k] = $ExtraEntries[$k] }
    [byte[]]$zipBytes = New-ZipBytes $entries
    return , $zipBytes
}
# A jar with the metadata and nested pure-Java Baritone a CMA build of that loader and Minecraft range carries.
function New-CmaTestJar(
    [string]$Path,
    [string]$Loader,
    [string]$Range,
    [string]$Marker = 'a',
    [switch]$NoBaritone,
    [string]$BaritoneFileName = '',
    [string]$BaritoneArtifactVersion = '',
    [byte[]]$BaritoneBytes = $null,
    [switch]$DuplicateBaritone,
    [switch]$OmitBaritoneMetadata,
    [switch]$OmitManifestMixins,
    [switch]$OmitCmaLicense,
    [switch]$OmitBaritoneLicense
) {
    $entries = @{ 'marker.txt' = "$Loader $Range $Marker" }
    if (-not $OmitCmaLicense) { $entries['META-INF/licenses/cma-GPL-3.0.txt'] = "GNU GENERAL PUBLIC LICENSE Version 3`n" }
    if (-not $OmitBaritoneLicense) { $entries['META-INF/licenses/baritone-LGPL-3.0-or-later.txt'] = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n" }
    $barName = if ($BaritoneFileName) { $BaritoneFileName } else { "baritone-unoptimized-$Loader-1.8.6.jar" }
    $barArtVer = $BaritoneArtifactVersion
    if ([string]::IsNullOrWhiteSpace($barArtVer)) {
        if ($barName -match 'baritone-unoptimized-[^-]+-(.+)\.jar$') { $barArtVer = $Matches[1] } else { $barArtVer = '1.8.6' }
    }
    [byte[]]$barBytes = if ($null -ne $BaritoneBytes) { $BaritoneBytes } else { New-BaritoneInnerJarBytes -Loader $Loader -Marker $Marker }
    if ($Loader -eq 'fabric') {
        $nestedPath = "META-INF/jars/$barName"
        $fmod = [ordered]@{ schemaVersion = 1; id = 'cma'; version = '1.0'; depends = [ordered]@{ fabricloader = '>=0.16'; minecraft = $Range; 'fabric-api' = '*' } }
        if (-not $NoBaritone) {
            $entries[$nestedPath] = $barBytes
            $jarsDecl = @([ordered]@{ file = $nestedPath })
            if ($DuplicateBaritone) {
                $dupPath = "META-INF/jars/baritone-unoptimized-$Loader-dup.jar"
                $entries[$dupPath] = $barBytes
                $jarsDecl += [ordered]@{ file = $dupPath }
            }
            if (-not $OmitBaritoneMetadata) { $fmod['jars'] = $jarsDecl }
        }
        $entries['fabric.mod.json'] = ($fmod | ConvertTo-Json -Depth 6)
    } else {
        $file = if ($Loader -eq 'neoforge') { 'META-INF/neoforge.mods.toml' } else { 'META-INF/mods.toml' }
        $mixinsToml = if ($Loader -eq 'neoforge') { "[[mixins]]`nconfig=`"cma.mixins.json`"`n[[mixins]]`nconfig=`"cma.neoforge.mixins.json`"`n" } else { '' }
        $entries[$file] = "modLoader=`"javafml`"`nloaderVersion=`"[1,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"1.0`"`n" +
            $mixinsToml +
            "[[dependencies.cma]]`nmodId=`"$Loader`"`nmandatory=true`nversionRange=`"[1,)`"`n" +
            "[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"$Range`"`n"
        if ($Loader -eq 'forge' -and -not $OmitManifestMixins) {
            $entries['META-INF/MANIFEST.MF'] = "Manifest-Version: 1.0`nMixinConfigs: cma.mixins.json, cma.forge.mixins.json`n"
            if ($Range -match '1\.(18|19|20\.1|20\.4)') {
                $entries['cma.refmap.json'] = '{"mappings":{}}'
            }
        }
        if (-not $NoBaritone) {
            $nestedPath = "META-INF/jarjar/$barName"
            $entries[$nestedPath] = $barBytes
            $jarsDecl = @([ordered]@{
                identifier = [ordered]@{ group = 'baritone'; artifact = "baritone-unoptimized-$Loader" }
                version    = [ordered]@{ range = '[1.8.6,1.8.7)'; artifactVersion = $barArtVer }
                path       = $nestedPath
                isObfuscated = $false
            })
            if ($DuplicateBaritone) {
                $dupPath = "META-INF/jarjar/baritone-unoptimized-$Loader-dup.jar"
                $entries[$dupPath] = $barBytes
                $jarsDecl += [ordered]@{ path = $dupPath }
            }
            if (-not $OmitBaritoneMetadata) {
                $entries['META-INF/jarjar/metadata.json'] = ([ordered]@{ jars = $jarsDecl } | ConvertTo-Json -Depth 6)
            }
        }
    }
    New-ZipFile $Path $entries
}
function Get-Sha([string]$Path) { return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant() }

# --- Minecraft version ranges -----------------------------------------------------------------------------------
$rangeCases = @(
    @('1.18.2', '[1.18.2,1.19)', 'maven', $true), @('1.19', '[1.18.2,1.19)', 'maven', $false), @('1.18.9', '[1.18.2,1.19)', 'maven', $true),
    @('1.21.1', '[1.21.1]', 'maven', $true), @('1.21', '[1.21.1]', 'maven', $false), @('26.2', '[26.2]', 'maven', $true), @('26.3', '[26.2]', 'maven', $false),
    @('1.21.1', '[1.21,)', 'maven', $true), @('1.20.1', '[1.21,)', 'maven', $false), @('1.21', '(1.21,)', 'maven', $false),
    @('1.20.1', '[1.20.1],[1.21.1]', 'maven', $true), @('1.21.1', '[1.20.1],[1.21.1]', 'maven', $true), @('1.19', '[1.20.1],[1.21.1]', 'maven', $false),
    @('1.21.1', '1.21.1', 'semver', $true), @('1.21.2', '1.21.1', 'semver', $false), @('1.21.1', '>=1.21 <1.22', 'semver', $true),
    @('1.22', '>=1.21 <1.22', 'semver', $false), @('1.21.4', '~1.21.1', 'semver', $true), @('1.22.0', '~1.21.1', 'semver', $false),
    @('1.21.4', '1.21.x', 'semver', $true), @('1.20.4', '1.21.x', 'semver', $false), @('26.2', '1.21.1 || 26.2', 'semver', $true),
    @('1.18.2', '*', 'semver', $true), @('1.18.2', '', 'semver', $true), @('1.18.2', '1.18.2', '', $true), @('1.18.2', '[1.18.2,1.19)', '', $true)
)
foreach ($case in $rangeCases) {
    $verdict = Test-CmaMinecraftVersionInRange -Version $case[0] -Range $case[1] -Style $case[2]
    Assert-True ($verdict -eq $case[3]) "range '$($case[1])' ($($case[2])) for $($case[0]) must be $($case[3]) but was '$verdict'"
}
Assert-True ($null -eq (Test-CmaMinecraftVersionInRange -Version '24w14a' -Range '[1.20.5,)' -Style maven)) 'a snapshot version has no verdict'

# --- loader names and instance targets ----------------------------------------------------------------------------
Assert-True ((ConvertTo-CmaLoaderName 'net.minecraftforge') -eq 'forge') 'net.minecraftforge is forge'
Assert-True ((ConvertTo-CmaLoaderName 'net.neoforged') -eq 'neoforge') 'net.neoforged is neoforge'
Assert-True ((ConvertTo-CmaLoaderName 'net.fabricmc.fabric-loader') -eq 'fabric') 'the Fabric loader uid is fabric'
Assert-True ((ConvertTo-CmaLoaderName 'org.quiltmc.quilt-loader') -eq 'quilt') 'the Quilt loader uid is quilt'
Assert-True ((ConvertTo-CmaLoaderName 'Forge') -eq 'forge' -and (ConvertTo-CmaLoaderName '') -eq '' -and (ConvertTo-CmaLoaderName 'optifine') -eq '') 'names pass through and unknown loaders are empty'

$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-edition-jars-test-' + [Guid]::NewGuid().ToString('N'))
$standIns = @()
$previousShadowRoot = $env:CMA_CODEX_WORKSPACES_ROOT
try {
    New-Item -ItemType Directory -Path $workspace -Force | Out-Null
    # The fixture copy of the scripts derives its shadow workspace from the fixture folder name: keep it out of the real one.
    $env:CMA_CODEX_WORKSPACES_ROOT = Join-Path $workspace 'shadow'
    New-Item -ItemType Directory -Path $env:CMA_CODEX_WORKSPACES_ROOT -Force | Out-Null

    # --- jar metadata ---------------------------------------------------------------------------------------------
    $jars = Join-Path $workspace 'jars'
    $metaCases = @(
        @{ loader = 'forge'; range = '[1.18.2,1.19)'; style = 'maven' }, @{ loader = 'neoforge'; range = '[26.2]'; style = 'maven' },
        @{ loader = 'fabric'; range = '1.21.1'; style = 'semver' }
    )
    foreach ($case in $metaCases) {
        $path = Join-Path $jars "meta-$($case.loader).jar"
        New-CmaTestJar $path $case.loader $case.range
        $meta = Get-CmaJarMetadata -Path $path
        Assert-True ($meta.readable -and $meta.loader -eq $case.loader -and $meta.modId -eq 'cma') "$($case.loader) jar metadata: loader and mod id"
        Assert-True ($meta.minecraftRange -eq $case.range -and $meta.rangeStyle -eq $case.style) "$($case.loader) jar metadata: Minecraft range '$($meta.minecraftRange)'"
    }
    Assert-True ((Get-CmaJarMetadata -Path (Join-Path $jars 'meta-fabric.jar')).dependencies -contains 'fabric-api') 'a Fabric jar lists fabric-api among its dependencies'
    Set-Content -LiteralPath (Join-Path $jars 'not-a-zip.jar') -Value 'nope'
    Assert-True (-not (Get-CmaJarMetadata -Path (Join-Path $jars 'not-a-zip.jar')).readable) 'a file that is not a zip is unreadable, not an error'
    $fitForge = Get-CmaJarMetadata -Path (Join-Path $jars 'meta-forge.jar')
    Assert-True ((Test-CmaJarFitsInstance -Metadata $fitForge -Target ([pscustomobject]@{ loader = 'forge'; minecraftVersion = '1.18.2' })).ok) 'a Forge 1.18.2 jar fits a Forge 1.18.2 instance'
    $fit = Test-CmaJarFitsInstance -Metadata $fitForge -Target ([pscustomobject]@{ loader = 'fabric'; minecraftVersion = '1.18.2' })
    Assert-True (-not $fit.ok -and $fit.reason -match 'forge build but the instance uses fabric') 'a Forge jar does not fit a Fabric instance'
    $fit = Test-CmaJarFitsInstance -Metadata $fitForge -Target ([pscustomobject]@{ loader = 'forge'; minecraftVersion = '1.21.1' })
    Assert-True (-not $fit.ok -and $fit.reason -match "declares Minecraft '\[1\.18\.2,1\.19\)'") 'a 1.18.2 jar does not fit a 1.21.1 instance'
    Assert-True ((Test-CmaJarFitsInstance -Metadata (Get-CmaJarMetadata -Path (Join-Path $jars 'meta-fabric.jar')) -Target ([pscustomobject]@{ loader = 'quilt'; minecraftVersion = '1.21.1' })).ok) 'a Fabric jar fits a Quilt instance'
    Assert-True ((Test-CmaJarFitsInstance -Metadata (Get-CmaJarMetadata -Path (Join-Path $jars 'not-a-zip.jar')) -Target ([pscustomobject]@{ loader = 'forge'; minecraftVersion = '1.21.1' })).ok) 'an unreadable jar is not a definite mismatch'
    Assert-True ((Test-CmaJarFitsInstance -Metadata $fitForge -Target ([pscustomobject]@{ loader = ''; minecraftVersion = '' })).ok) 'an unreadable instance is not a definite mismatch'

    # --- fixture repository ------------------------------------------------------------------------------------------
    $fixture = Join-Path $workspace 'repo'
    New-Item -ItemType Directory -Path $fixture -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $repository 'scripts') -Destination (Join-Path $fixture 'scripts') -Recurse
    Remove-Item -LiteralPath (Join-Path $fixture 'scripts/tests') -Recurse -Force
    # Instance history registration writes into the shadow workspace; the install tests do not need it.
    Set-Content -LiteralPath (Join-Path $fixture 'scripts/history/Register-CmaInstanceHistory.ps1') -Encoding utf8NoBOM -Value @'
param([string]$GameRoot, [string]$RepositoryRoot, [string]$RuntimeRoot, [switch]$DryRun)
[ordered]@{ registered = $false; dryRun = [bool]$DryRun; stub = $true } | ConvertTo-Json
'@
    $builds = @(
        @{ mc = '1.18.2'; loader = 'forge'; range = '[1.18.2,1.19)'; version = '0.18.2-dev'; path = 'libs/CodexMinecraftAugment-0.18.2-dev.jar' },
        @{ mc = '1.18.2'; loader = 'fabric'; range = '1.18.2'; version = '0.2.4+1.18.2' },
        @{ mc = '1.21.1'; loader = 'fabric'; range = '1.21.1'; version = '0.2.4+1.21.1' },
        @{ mc = '1.21.1'; loader = 'forge'; range = '[1.21.1]'; version = '0.2.4+1.21.1' },
        @{ mc = '1.21.1'; loader = 'neoforge'; range = '[1.21.1]'; version = '0.2.4+1.21.1' },
        @{ mc = '26.2'; loader = 'neoforge'; range = '[26.2]'; version = '0.2.4+26.2' }
    )
    $entries = @()
    foreach ($build in $builds) {
        $relative = if ($build.ContainsKey('path')) { $build.path } else { "libs/editions/$($build.mc)/$($build.loader)/CodexMinecraftAugment-$($build.loader)-$($build.mc)-$($build.version).jar" }
        $absolute = Join-Path $fixture $relative
        New-CmaTestJar $absolute $build.loader $build.range "$($build.mc)-$($build.loader)"
        $build.jar = $absolute
        $entries += [ordered]@{
            minecraftVersion = $build.mc; loader = $build.loader; modVersion = $build.version; jarPath = $relative; sha256 = (Get-Sha $absolute)
            requires = @(if ($build.loader -eq 'fabric') { [ordered]@{ modId = 'fabric-api' } })
        }
    }
    $forgeRoot = $entries[0]
    New-Item -ItemType Directory -Path (Join-Path $fixture 'updates') -Force | Out-Null
    $fixtureManifest = [ordered]@{
        schemaVersion = 1; sequence = 1; packageVersion = 'test'; officialRemotes = @(); feedPath = 'updates/feed.jsonl'
        mod = [ordered]@{ version = $forgeRoot.modVersion; jarPath = $forgeRoot.jarPath; sha256 = $forgeRoot.sha256; editions = $entries }
    }
    $fixtureManifest | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $fixture 'updates/manifest.json') -Encoding utf8NoBOM
    $manifest = Get-Content -LiteralPath (Join-Path $fixture 'updates/manifest.json') -Raw | ConvertFrom-Json

    # --- resolver ----------------------------------------------------------------------------------------------------
    function New-Target([string]$Mc, [string]$LoaderUid) {
        return Get-CmaInstanceTarget -Instance ([pscustomobject]@{ minecraftVersion = $Mc; loader = $LoaderUid; loaderVersion = '1' })
    }
    $selectCases = @(
        @('1.18.2', 'net.minecraftforge', 'forge', '1.18.2'), @('1.18.2', 'net.fabricmc.fabric-loader', 'fabric', '1.18.2'),
        @('1.21.1', 'net.fabricmc.fabric-loader', 'fabric', '1.21.1'), @('1.21.1', 'net.minecraftforge', 'forge', '1.21.1'),
        @('1.21.1', 'net.neoforged', 'neoforge', '1.21.1'), @('26.2', 'net.neoforged', 'neoforge', '26.2')
    )
    foreach ($case in $selectCases) {
        $edition = Select-CmaEdition -Manifest $manifest -Target (New-Target $case[0] $case[1])
        Assert-True ($edition.loader -eq $case[2] -and $edition.minecraftVersion -eq $case[3]) "selection for $($case[0]) $($case[1])"
        $jar = Get-CmaEditionJar -RepositoryRoot $fixture -Edition $edition
        Assert-True ((Get-CmaJarMetadata -Path $jar.FullName).loader -eq $case[2]) "the selected jar for $($case[0]) $($case[1]) is a $($case[2]) build"
    }
    $noMatches = @(@('1.21', 'net.minecraftforge'), @('1.21.1.1', 'net.minecraftforge'), @('1.20.1', 'net.minecraftforge'), @('26.2', 'net.fabricmc.fabric-loader'),
        @('1.18.2', 'net.neoforged'), @('1.21.1', 'org.quiltmc.quilt-loader'), @('', 'net.minecraftforge'), @('1.21.1', ''))
    foreach ($case in $noMatches) {
        Assert-True ($null -eq (Find-CmaEdition -Manifest $manifest -MinecraftVersion $case[0] -Loader (New-Target $case[0] $case[1]).loader)) "no build for '$($case[0])' / '$($case[1])'"
        $message = ''
        try { $null = Select-CmaEdition -Manifest $manifest -Target (New-Target $case[0] $case[1]) } catch { $message = $_.Exception.Message }
        Assert-True ($message -match 'Available builds:' -and $message -match 'neoforge 26\.2' -and $message -match 'forge 1\.18\.2') "the no-match error lists the available builds: $message"
    }
    $legacy = [pscustomobject]@{ mod = [pscustomobject]@{ version = '0.18.2-dev'; jarPath = 'libs/x.jar'; sha256 = 'ABC' } }
    $legacyEditions = @(Get-CmaManifestEditions -Manifest $legacy)
    Assert-True ($legacyEditions.Count -eq 1 -and $legacyEditions[0].loader -eq 'forge' -and $legacyEditions[0].minecraftVersion -eq '1.18.2' -and $legacyEditions[0].sha256 -eq 'abc') `
        'a manifest without mod.editions is the single Forge 1.18.2 build'
    Assert-True ($null -ne (Find-CmaEdition -Manifest $legacy -MinecraftVersion '1.18.2' -Loader 'forge') -and $null -eq (Find-CmaEdition -Manifest $legacy -MinecraftVersion '1.18.2' -Loader 'fabric')) `
        'the legacy manifest matches only Forge 1.18.2'
    $realManifest = Get-Content -LiteralPath (Join-Path $repository 'updates/manifest.json') -Raw | ConvertFrom-Json
    Assert-True ($null -ne (Find-CmaEdition -Manifest $realManifest -MinecraftVersion '1.18.2' -Loader 'forge')) 'the repository manifest keeps its Forge 1.18.2 build'

    # --- Prism fixture + Install-CmaJar ------------------------------------------------------------------------------
    $prismRoot = Join-Path $workspace 'PrismLauncher'
    New-Item -ItemType Directory -Path (Join-Path $prismRoot 'instances') -Force | Out-Null
    Set-Content -LiteralPath (Join-Path $prismRoot 'prismlauncher.cfg') -Encoding utf8NoBOM -Value "[General]`nInstanceDir=instances`n"
    function New-PrismFixtureInstance([string]$Name, [string]$Mc, [string]$LoaderUid) {
        $instance = Join-Path $prismRoot "instances/$Name"
        New-Item -ItemType Directory -Path (Join-Path $instance '.minecraft/mods') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $instance 'instance.cfg') -Encoding utf8NoBOM -Value "[General]`nname=$Name`n"
        $components = @(@{ uid = 'net.minecraft'; version = $Mc })
        if ($LoaderUid) { $components += @{ uid = $LoaderUid; version = '1.0' } }
        (@{ components = $components } | ConvertTo-Json -Depth 5) | Set-Content -LiteralPath (Join-Path $instance 'mmc-pack.json') -Encoding utf8NoBOM
        return Join-Path $instance '.minecraft/mods'
    }
    $modsForge = New-PrismFixtureInstance 'forge1182' '1.18.2' 'net.minecraftforge'
    $modsFabric = New-PrismFixtureInstance 'fabric1211' '1.21.1' 'net.fabricmc.fabric-loader'
    $modsNeo = New-PrismFixtureInstance 'neo1211' '1.21.1' 'net.neoforged'
    $modsForge120 = New-PrismFixtureInstance 'forge1201' '1.20.1' 'net.minecraftforge'
    $modsQuilt = New-PrismFixtureInstance 'quilt1211' '1.21.1' 'org.quiltmc.quilt-loader'
    # Old CMA jars of other editions (by name, and renamed but with mod id cma) plus an unrelated mod.
    New-CmaTestJar (Join-Path $modsForge 'CodexMinecraftAugment-0.17.0.jar') 'forge' '[1.18.2,1.19)' 'old'
    Set-Content -LiteralPath (Join-Path $modsForge 'other-mod-1.0.jar') -Value 'other'
    New-CmaTestJar (Join-Path $modsFabric 'renamed-cma.jar') 'forge' '[1.21.1]' 'old-renamed'
    New-CmaTestJar (Join-Path $modsNeo 'CodexMinecraftAugment-fabric-1.21.1-old.jar') 'fabric' '1.21.1' 'old-fabric'
    $install = Join-Path $fixture 'scripts/package/Install-CmaJar.ps1'

    $forgeResult = (& $install -InstanceName 'forge1182' -RepositoryRoot $fixture -PrismRoot $prismRoot) | ConvertFrom-Json
    Assert-True ($forgeResult.installed -and $forgeResult.result -eq 'installed' -and $forgeResult.minecraftVersion -eq '1.18.2' -and $forgeResult.loader -eq 'forge' -and
        $forgeResult.jar -eq 'CodexMinecraftAugment-0.18.2-dev.jar') "forge 1.18.2 install: $($forgeResult | ConvertTo-Json -Compress -Depth 4)"
    Assert-True ((Get-Sha (Join-Path $modsForge 'CodexMinecraftAugment-0.18.2-dev.jar')) -eq $forgeResult.sha256 -and -not (Test-Path (Join-Path $modsForge 'CodexMinecraftAugment-0.17.0.jar')) -and
        (Test-Path (Join-Path $forgeResult.backup 'CodexMinecraftAugment-0.17.0.jar')) -and (Test-Path (Join-Path $modsForge 'other-mod-1.0.jar'))) 'the old CMA jar is backed up, the unrelated mod stays'

    $fabricResult = (& $install -InstanceName 'fabric1211' -RepositoryRoot $fixture -PrismRoot $prismRoot 3>$null) | ConvertFrom-Json
    Assert-True ($fabricResult.result -eq 'installed' -and $fabricResult.loader -eq 'fabric' -and $fabricResult.jar -eq 'CodexMinecraftAugment-fabric-1.21.1-0.2.4+1.21.1.jar') 'fabric 1.21.1 gets the fabric jar'
    Assert-True (@($fabricResult.replaced) -contains 'renamed-cma.jar' -and -not (Test-Path (Join-Path $modsFabric 'renamed-cma.jar'))) 'a renamed CMA jar (mod id cma) of another edition is replaced'
    Assert-True (@($fabricResult.warnings).Count -eq 1 -and $fabricResult.warnings[0] -match 'fabric-api') 'a Fabric instance without fabric-api gets a warning (nothing is downloaded)'
    Set-Content -LiteralPath (Join-Path $modsFabric 'fabric-api-0.116.7+1.21.1.jar') -Value 'api'
    $again = (& $install -InstanceName 'fabric1211' -RepositoryRoot $fixture -PrismRoot $prismRoot) | ConvertFrom-Json
    Assert-True ($again.result -eq 'current' -and -not $again.installed -and @($again.warnings).Count -eq 0) 'a second run is a no-op without the warning once fabric-api is present'

    $neoResult = (& $install -InstanceName 'neo1211' -RepositoryRoot $fixture -PrismRoot $prismRoot) | ConvertFrom-Json
    Assert-True ($neoResult.result -eq 'installed' -and $neoResult.jar -eq 'CodexMinecraftAugment-neoforge-1.21.1-0.2.4+1.21.1.jar' -and
        @($neoResult.replaced) -contains 'CodexMinecraftAugment-fabric-1.21.1-old.jar') 'neoforge 1.21.1 replaces the old Fabric build with the NeoForge build'

    foreach ($skipName in 'forge1201', 'quilt1211') {
        $skipped = (& $install -InstanceName $skipName -RepositoryRoot $fixture -PrismRoot $prismRoot) | ConvertFrom-Json
        Assert-True ($skipped.skipped -and $skipped.result -eq 'skipped' -and -not $skipped.installed -and $skipped.reason -match 'Available builds:' -and @($skipped.available).Count -eq 6) `
            "$skipName has no matching build and is skipped with a reason: $($skipped | ConvertTo-Json -Compress)"
    }
    Assert-True (@(Get-ChildItem -LiteralPath $modsForge120 -File).Count -eq 0 -and @(Get-ChildItem -LiteralPath $modsQuilt -File).Count -eq 0) 'skipped instances are left untouched'

    $dry = (& $install -InstanceName 'forge1201' -RepositoryRoot $fixture -PrismRoot $prismRoot -DryRun) | ConvertFrom-Json
    Assert-True ($dry.skipped) 'dry run of a skipped instance is skipped too'
    $fabricJar = $builds[2].jar
    $refused = ''
    try { $null = & $install -InstanceName 'forge1182' -RepositoryRoot $fixture -PrismRoot $prismRoot -JarPath $fabricJar } catch { $refused = $_.Exception.Message }
    Assert-True ($refused -match 'does not fit|Refusing to install' -and $refused -match 'fabric') "-JarPath with a jar of another loader is refused: $refused"
    $forced = (& $install -InstanceName 'forge1182' -RepositoryRoot $fixture -PrismRoot $prismRoot -JarPath $fabricJar -Force -DryRun 3>$null) | ConvertFrom-Json
    Assert-True ($forced.result -eq 'dry-run' -and $forced.jar -like '*fabric-1.21.1*') '-Force installs a listed jar of another loader (dry run)'
    $unlisted = Join-Path $workspace 'unlisted.jar'
    New-CmaTestJar $unlisted 'forge' '[1.18.2,1.19)' 'unlisted'
    $refused = ''
    try { $null = & $install -InstanceName 'forge1182' -RepositoryRoot $fixture -PrismRoot $prismRoot -JarPath $unlisted -Force } catch { $refused = $_.Exception.Message }
    Assert-True ($refused -match 'hash does not match') '-JarPath with a jar the manifest does not list is refused even with -Force'

    # --- cma-instance install-mod: fit check and -Auto -----------------------------------------------------------------
    $runtime = Join-Path $workspace 'runtime'
    $instanceScript = Join-Path $fixture 'scripts/cma-instance.ps1'
    function Invoke-Instance([string[]]$Arguments) {
        # A child process, so `exit` codes and thrown errors behave as they do for a user (stderr is kept apart from the JSON).
        $errorFile = Join-Path $workspace 'instance-stderr.txt'
        $lines = @(& $hostExecutable -NoProfile -NonInteractive -File $instanceScript @Arguments -PrismRoot $prismRoot -RuntimeDirectory $runtime 2>$errorFile)
        $code = $LASTEXITCODE
        $thrown = if (Test-Path -LiteralPath $errorFile) { (Get-Content -LiteralPath $errorFile -Raw) } else { '' }
        $out = (@($lines | Where-Object { $_ -notmatch '^WARNING:' }) -join "`n")
        $json = $null
        try { $json = $out | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ code = $code; text = "$out $thrown"; error = [string]$thrown; result = $json }
    }
    $modsFresh = New-PrismFixtureInstance 'forge1182b' '1.18.2' 'net.minecraftforge'
    $wrongLoader = Invoke-Instance @('install-mod', '-Instance', 'forge1182b', '-Jar', $builds[2].jar)
    Assert-True ($wrongLoader.code -eq 1 -and $wrongLoader.result.instances[0].error -match 'refused' -and $wrongLoader.result.instances[0].error -match 'fabric build but the instance uses forge') `
        "install-mod must refuse a Fabric jar for a Forge instance: $($wrongLoader.text)"
    $wrongMc = Invoke-Instance @('install-mod', '-Instance', 'forge1182b', '-Jar', $builds[3].jar)
    Assert-True ($wrongMc.code -eq 1 -and $wrongMc.result.instances[0].error -match "declares Minecraft '\[1\.21\.1\]'") "install-mod must refuse a 1.21.1 jar for a 1.18.2 instance: $($wrongMc.text)"
    Assert-True (@(Get-ChildItem -LiteralPath $modsFresh -File).Count -eq 0) 'a refused install-mod leaves the mods folder empty'
    $good = Invoke-Instance @('install-mod', '-Instance', 'forge1182b', '-Jar', $builds[0].jar)
    Assert-True ($good.code -eq 0 -and $good.result.instances[0].ok -and $good.result.instances[0].loader -eq 'forge' -and $good.result.instances[0].minecraftVersion -eq '1.18.2') "a matching jar installs: $($good.text)"
    $forcedMod = Invoke-Instance @('install-mod', '-Instance', 'forge1182b', '-Jar', $builds[3].jar, '-Force')
    Assert-True ($forcedMod.code -eq 0 -and $forcedMod.result.instances[0].ok -and @($forcedMod.result.instances[0].replaced).Count -eq 1) "-Force installs a mismatched jar and replaces the old CMA jar: $($forcedMod.text)"
    $autoBoth = Invoke-Instance @('install-mod', '-Instance', 'forge1182b,fabric1211,neo1211', '-Auto')
    Assert-True ($autoBoth.code -eq 0 -and $autoBoth.result.auto -and @($autoBoth.result.instances).Count -eq 3) "-Auto installs for every named instance: $($autoBoth.text)"
    Assert-True ($autoBoth.result.instances[0].edition -eq 'forge 1.18.2 (0.18.2-dev)' -and $autoBoth.result.instances[1].edition -like 'fabric 1.21.1*' -and $autoBoth.result.instances[2].edition -like 'neoforge 1.21.1*') '-Auto picks the edition per instance'
    Assert-True ((Test-Path (Join-Path $modsFresh 'CodexMinecraftAugment-0.18.2-dev.jar')) -and @(Get-ChildItem -LiteralPath $modsFresh -Filter 'CodexMinecraftAugment-*.jar').Count -eq 1) '-Auto replaced the forced 1.21.1 jar with the 1.18.2 Forge jar'
    $autoNone = Invoke-Instance @('install-mod', '-Instance', 'forge1201', '-Auto')
    Assert-True ($autoNone.code -eq 1 -and $autoNone.result.instances[0].skipped -and $autoNone.result.instances[0].error -match 'Available builds:') "-Auto reports an instance without a build: $($autoNone.text)"
    $autoBadArgs = Invoke-Instance @('install-mod', '-Instance', 'forge1182b', '-Auto', '-Jar', $builds[0].jar)
    Assert-True ($autoBadArgs.code -eq 2) '-Auto together with -Jar is a usage error'
    $autoDry = Invoke-Instance @('install-mod', '-Instance', 'quilt1211', '-Auto', '-DryRun')
    Assert-True ($autoDry.code -eq 1 -and $autoDry.result.instances[0].skipped) '-Auto -DryRun of a Quilt instance is skipped, not installed'

    # --- cma-instance deploy: the build that matches the instance --------------------------------------------------------
    foreach ($edition in @(@('minecraft-1.21.1', '1.21.1', 'fabric,forge,neoforge', '21'), @('minecraft-26.1', '26.2', 'neoforge', '25'))) {
        $versions = Join-Path $fixture "editions/$($edition[0])/versions"
        New-Item -ItemType Directory -Path $versions -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $versions "$($edition[1]).properties") -Encoding utf8NoBOM -Value "java_version=$($edition[3])`nloaders=$($edition[2])`nminecraft_version=$($edition[1])`nmod_version=0.2.4+$($edition[1])"
    }
    $deployFabric = Invoke-Instance @('deploy', '-Instance', 'fabric1211', '-DryRun')
    Assert-True ($deployFabric.code -eq 0 -and $deployFabric.result.jar -like '*build?editions?1.21.1?CodexMinecraftAugment-fabric-1.21.1-0.2.4+1.21.1.jar' -and
        $deployFabric.result.deployTarget.loader -eq 'fabric') "deploy picks the edition build for a Fabric 1.21.1 instance: $($deployFabric.text)"
    $deployNeo = Invoke-Instance @('deploy', '-Instance', 'neo1211', '-DryRun')
    Assert-True ($deployNeo.code -eq 0 -and $deployNeo.result.jar -like '*CodexMinecraftAugment-neoforge-1.21.1-*.jar') "deploy picks the NeoForge build: $($deployNeo.text)"
    $deployRoot = Invoke-Instance @('deploy', '-Instance', 'forge1182', '-DryRun')
    Assert-True ($deployRoot.code -eq 0 -and $deployRoot.result.deployTarget.minecraftVersion -eq '1.18.2' -and $deployRoot.result.jar -notlike '*editions*') "deploy keeps the repository-root build for Forge 1.18.2: $($deployRoot.text)"
    $deployNone = Invoke-Instance @('deploy', '-Instance', 'forge1201', '-DryRun')
    Assert-True ($deployNone.code -ne 0 -and $deployNone.error -match 'No CMA build exists for Minecraft 1\.20\.1 with forge' -and $deployNone.error -match 'neoforge 26\.2') `
        "deploy refuses an instance no CMA build exists for: $($deployNone.text)"
    Assert-True (@(Get-ChildItem -LiteralPath $modsForge120 -File).Count -eq 0) 'deploy -DryRun changed nothing'

    # --- running detection for a Prism launch without --gameDir (gap 6ef9ef65) ---------------------------------------------------
    $standInScript = Join-Path $workspace 'standin.ps1'
    Set-Content -LiteralPath $standInScript -Encoding utf8NoBOM -Value 'Start-Sleep 90'
    $fabricInstanceRoot = Join-Path $prismRoot 'instances/fabric1211'
    $stand = Start-Process -FilePath $hostExecutable -PassThru @hidden -ArgumentList @(
        '-NoProfile', '-File', ('"' + $standInScript + '"'), ('-Dlog4j.configurationFile="' + (Join-Path $fabricInstanceRoot 'log4j2.xml') + '"'),
        '-Djava.library.path=C:/elsewhere/natives', 'NewLaunch.jar', 'org.prismlauncher.EntryPoint')
    $standIns += $stand
    $decoy = Start-Process -FilePath $hostExecutable -PassThru @hidden -ArgumentList @(
        '-NoProfile', '-File', ('"' + $standInScript + '"'), ('-Dlog4j.configurationFile="' + (Join-Path $prismRoot 'instances/fabric1211 copy/log4j2.xml') + '"'), 'org.prismlauncher.EntryPoint')
    $standIns += $decoy
    Start-Sleep -Milliseconds 1200
    $listed = Invoke-Instance @('list', '-GameProcessPattern', '^pwsh$')
    Assert-True ($listed.code -eq 0) "list ran: $($listed.text)"
    $rows = @($listed.result.instances)
    $fabricRow = $rows | Where-Object { $_.instanceId -eq 'fabric1211' }
    Assert-True ($fabricRow.running -and $fabricRow.processId -eq $stand.Id -and $fabricRow.processMatch -eq 'prismInstanceDir') `
        "list must find a Prism client without --gameDir by its instance folder: $($fabricRow | ConvertTo-Json -Compress)"
    Assert-True (@($rows | Where-Object { $_.running }).Count -eq 1) 'only the instance whose folder the Prism JVM names is running (not the look-alike folder, not the others)'
    Assert-True ($fabricRow.packageBuild -like 'fabric 1.21.1*' -and ($rows | Where-Object { $_.instanceId -eq 'forge1201' }).packageBuild -eq '') 'list shows the matching package build per instance'
    $refusedRunning = Invoke-Instance @('install-mod', '-Instance', 'fabric1211', '-Auto', '-GameProcessPattern', '^pwsh$')
    Assert-True ($refusedRunning.code -eq 1 -and $refusedRunning.result.instances[0].error -match 'is running') "install-mod -Auto refuses the running client: $($refusedRunning.text)"
    Stop-Process -Id $stand.Id, $decoy.Id -Force -ErrorAction SilentlyContinue

    # --- Publish-CmaEditionJars ----------------------------------------------------------------------------------------------
    $pub = Join-Path $workspace 'pubrepo'
    foreach ($edition in @(@('ed-a', '1.21.1', 'fabric,forge', '9.9.9'), @('ed-b', '26.2', 'neoforge', '8.8.8'))) {
        $versions = Join-Path $pub "editions/$($edition[0])/versions"
        New-Item -ItemType Directory -Path $versions -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $versions "$($edition[1]).properties") -Encoding utf8NoBOM -Value "java_version=21`nloaders=$($edition[2])`nminecraft_version=$($edition[1])`nmod_version=$($edition[3])"
    }
    New-CmaTestJar (Join-Path $pub 'editions/ed-a/fabric/build/libs/CodexMinecraftAugment-fabric-1.21.1-9.9.9.jar') 'fabric' '1.21.1' 'pub'
    New-CmaTestJar (Join-Path $pub 'editions/ed-a/forge/build/libs/CodexMinecraftAugment-forge-1.21.1-9.9.9.jar') 'forge' '[1.21.1]' 'pub'
    New-Item -ItemType Directory -Path (Join-Path $pub 'libs') -Force | Out-Null
    Copy-Item -LiteralPath $builds[0].jar -Destination (Join-Path $pub 'libs/CodexMinecraftAugment-0.18.2-dev.jar')
    New-Item -ItemType Directory -Path (Join-Path $pub 'updates') -Force | Out-Null
    $pubManifestText = @"
{
  "schemaVersion": 1,
  "sequence": 7,
  "packageVersion": "test",
  "mod": {
    "version": "0.18.2-dev",
    "jarPath": "libs/CodexMinecraftAugment-0.18.2-dev.jar",
    "sha256": "$($forgeRoot.sha256)"
  },
  "skill": {
    "name": "cma-work",
    "sha256": "abc"
  }
}
"@
    $pubManifest = Join-Path $pub 'updates/manifest.json'
    [System.IO.File]::WriteAllText($pubManifest, $pubManifestText.Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))
    $publish = Join-Path $repository 'scripts/package/Publish-CmaEditionJars.ps1'
    $before = [System.IO.File]::ReadAllText($pubManifest)
    $plan = (& $publish -RepositoryRoot $pub -DryRun) | ConvertFrom-Json
    Assert-True ($plan.dryRun -and $plan.manifestChanged -and @($plan.missing).Count -eq 1 -and $plan.missing[0] -match 'neoforge 26\.2') "Publish -DryRun lists the missing neoforge 26.2 jar: $($plan | ConvertTo-Json -Compress -Depth 4)"
    Assert-True (@($plan.editions).Count -eq 3 -and $plan.editions[0].loader -eq 'forge' -and $plan.editions[1].loader -eq 'fabric' -and $plan.editions[1].requires[0].modId -eq 'fabric-api' -and
        $plan.editions[1].jarPath -eq 'libs/editions/1.21.1/fabric/CodexMinecraftAugment-fabric-1.21.1-9.9.9.jar') 'the plan has the root Forge build first, then the edition builds with Fabric requiring fabric-api'
    Assert-True (([System.IO.File]::ReadAllText($pubManifest)) -ceq $before -and -not (Test-Path (Join-Path $pub 'libs/editions'))) 'Publish -DryRun changes neither the manifest nor libs'
    $failedMissing = ''
    try { $null = & $publish -RepositoryRoot $pub } catch { $failedMissing = $_.Exception.Message }
    Assert-True ($failedMissing -match 'missing' -and ([System.IO.File]::ReadAllText($pubManifest)) -ceq $before) 'Publish refuses a missing jar unless -SkipMissing'
    New-CmaTestJar (Join-Path $pub 'editions/ed-b/neoforge/build/libs/CodexMinecraftAugment-neoforge-26.2-8.8.8.jar') 'neoforge' '[26.2]' 'pub'
    $published = (& $publish -RepositoryRoot $pub) | ConvertFrom-Json
    Assert-True ($published.manifestChanged -and @($published.editions).Count -eq 4 -and @($published.missing).Count -eq 0) "Publish writes four editions: $($published | ConvertTo-Json -Compress -Depth 4)"
    $after = [System.IO.File]::ReadAllText($pubManifest)
    $parsed = $after | ConvertFrom-Json
    Assert-True ($parsed.sequence -eq 7 -and $parsed.skill.sha256 -eq 'abc' -and $parsed.mod.jarPath -eq 'libs/CodexMinecraftAugment-0.18.2-dev.jar' -and @($parsed.mod.editions).Count -eq 4) 'Publish keeps every other manifest field'
    Assert-True ($after.Contains("  `"skill`": {`n    `"name`": `"cma-work`",`n    `"sha256`": `"abc`"`n  }`n}") -and -not $after.Contains("`r")) 'Publish keeps the formatting outside the mod block (LF)'
    foreach ($edition in @($parsed.mod.editions | Select-Object -Skip 1)) {
        $copy = Join-Path $pub $edition.jarPath
        Assert-True ((Test-Path -LiteralPath $copy) -and (Get-Sha $copy) -eq $edition.sha256) "the published jar $($edition.jarPath) exists with the manifest hash"
    }
    $secondRun = (& $publish -RepositoryRoot $pub) | ConvertFrom-Json
    Assert-True (-not $secondRun.manifestChanged -and @($secondRun.jars | Where-Object { -not $_.alreadyPublished }).Count -eq 0) 'a second Publish run changes nothing'
    $partial = (& $publish -RepositoryRoot $pub -MinecraftVersion '1.21.1' -DryRun) | ConvertFrom-Json
    Assert-True (@($partial.editions).Count -eq 3) 'Publish -MinecraftVersion plans only that version (plus the root build)'
    $parsedEditions = @(Get-CmaManifestEditions -Manifest $parsed)
    Assert-True ($parsedEditions.Count -eq 4 -and $null -ne (Find-CmaEdition -Manifest $parsed -MinecraftVersion '26.2' -Loader 'neoforge')) 'the resolver reads what Publish wrote'

    # --- Nested Baritone runtime verification & negative cases -------------------------------------------------------
    $barDir = Join-Path $workspace 'baritone-checks'
    New-Item -ItemType Directory -Path $barDir -Force | Out-Null
    $fabBarBytes = New-BaritoneInnerJarBytes -Loader 'fabric' -Marker 'pinned-fab'
    $neoBarBytes = New-BaritoneInnerJarBytes -Loader 'neoforge' -Marker 'pinned-neo'
    $fabBarSha = Get-CmaBytesSha256 -Bytes $fabBarBytes
    $neoBarSha = Get-CmaBytesSha256 -Bytes $neoBarBytes
    $testRuntimesPath = Join-Path $barDir 'runtimes.json'
    $testRuntimes = [ordered]@{
        schemaVersion = 1
        license       = 'LGPL-3.0-or-later'
        mavenGroup    = 'baritone'
        targets       = [ordered]@{
            '1.21.1/fabric'   = [ordered]@{ kind = 'source-build'; repo = 'cabaletta/baritone'; branch = '1.21.1'; commit = ('a' * 40); artifactId = 'baritone-unoptimized-fabric'; version = '1.11.0+cma.src.aaaaaaa'; file = 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar'; sha256 = $fabBarSha; buildRecipe = './gradlew build'; buildJdk = 21; patches = @() }
            '26.2/neoforge'   = [ordered]@{ kind = 'source-build'; repo = 'cabaletta/baritone'; branch = '26.2'; commit = ('b' * 40); artifactId = 'baritone-unoptimized-neoforge'; version = '1.15.0+cma.src.bbbbbbb'; file = 'baritone-unoptimized-neoforge-1.15.0+cma.src.bbbbbbb.jar'; sha256 = $neoBarSha; buildRecipe = './gradlew build'; buildJdk = 25; patches = @() }
            '26.4/forge'      = [ordered]@{ kind = 'not-embedded'; reason = 'Opted out for test' }
        }
    }
    [System.IO.File]::WriteAllText($testRuntimesPath, ($testRuntimes | ConvertTo-Json -Depth 10), [System.Text.UTF8Encoding]::new($false))

    # Positive: Fabric & NeoForge with exact pinned nested Baritone
    $goodFab = Join-Path $barDir 'good-fab.jar'
    New-CmaTestJar $goodFab 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $fabBarBytes
    $resGoodFab = Get-CmaJarNestedBaritone -Path $goodFab -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True ($resGoodFab.ok -and $resGoodFab.pinVerified -and $resGoodFab.nestedSha256 -eq $fabBarSha) "valid pinned Fabric nested Baritone passes: $($resGoodFab | ConvertTo-Json -Compress)"

    $goodNeo = Join-Path $barDir 'good-neo.jar'
    New-CmaTestJar $goodNeo 'neoforge' '[26.2]' -BaritoneFileName 'baritone-unoptimized-neoforge-1.15.0+cma.src.bbbbbbb.jar' -BaritoneBytes $neoBarBytes
    $resGoodNeo = Get-CmaJarNestedBaritone -Path $goodNeo -MinecraftVersion '26.2' -Loader 'neoforge' -RuntimesPath $testRuntimesPath
    Assert-True ($resGoodNeo.ok -and $resGoodNeo.pinVerified -and $resGoodNeo.nestedSha256 -eq $neoBarSha) "valid pinned NeoForge nested Baritone passes: $($resGoodNeo | ConvertTo-Json -Compress)"

    # Negative: missing nested Baritone
    $missJar = Join-Path $barDir 'missing-baritone.jar'
    New-CmaTestJar $missJar 'fabric' '1.21.1' -NoBaritone
    $resMiss = Get-CmaJarNestedBaritone -Path $missJar -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resMiss.ok -and $resMiss.code -eq 'missing_baritone_nested') "missing nested Baritone fails closed: $($resMiss.code)"

    # Negative: Publish-CmaEditionJars refuses an edition jar without nested Baritone
    New-CmaTestJar (Join-Path $pub 'editions/ed-b/neoforge/build/libs/CodexMinecraftAugment-neoforge-26.2-8.8.8.jar') 'neoforge' '[26.2]' -NoBaritone
    $refusedPub = ''
    try { $null = & $publish -RepositoryRoot $pub -DryRun } catch { $refusedPub = $_.Exception.Message }
    Assert-True ($refusedPub -match 'missing_baritone_nested') "Publish must refuse edition JAR missing nested Baritone: $refusedPub"

    # Negative: duplicate nested Baritone
    $dupJar = Join-Path $barDir 'dup-baritone.jar'
    New-CmaTestJar $dupJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $fabBarBytes -DuplicateBaritone
    $resDup = Get-CmaJarNestedBaritone -Path $dupJar -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resDup.ok -and $resDup.code -eq 'multiple_baritone_runtimes') "duplicate nested Baritone fails closed: $($resDup.code)"

    # Negative: hash mismatch
    $badHashBytes = New-BaritoneInnerJarBytes -Loader 'fabric' -Marker 'tampered'
    $badHashJar = Join-Path $barDir 'bad-hash.jar'
    New-CmaTestJar $badHashJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $badHashBytes
    $resBadHash = Get-CmaJarNestedBaritone -Path $badHashJar -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resBadHash.ok -and $resBadHash.code -eq 'baritone_runtime_mismatch') "SHA-256 mismatch fails closed: $($resBadHash.code)"

    # Negative: wrong flavor / renamed nested JAR
    $wrongFlavorJar = Join-Path $barDir 'wrong-flavor.jar'
    New-CmaTestJar $wrongFlavorJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-api-fabric-1.11.0.jar' -BaritoneBytes $fabBarBytes
    $resWrongFlavor = Get-CmaJarNestedBaritone -Path $wrongFlavorJar -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resWrongFlavor.ok -and $resWrongFlavor.code -eq 'baritone_runtime_mismatch') "wrong flavor nested JAR fails closed: $($resWrongFlavor.code)"

    $renamedJar = Join-Path $barDir 'renamed-nested.jar'
    New-CmaTestJar $renamedJar 'fabric' '1.21.1' -BaritoneFileName 'innocent-helper.jar' -BaritoneBytes $fabBarBytes
    $resRenamed = Get-CmaJarNestedBaritone -Path $renamedJar -MinecraftVersion '1.21.1' -Loader 'fabric'
    Assert-True (-not $resRenamed.ok -and $resRenamed.code -eq 'baritone_runtime_mismatch') "renamed nested Baritone fails closed even without runtimes.json: $($resRenamed.code)"

    # Negative: metadata jars[] omission
    $noMetaJar = Join-Path $barDir 'no-meta-decl.jar'
    New-CmaTestJar $noMetaJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $fabBarBytes -OmitBaritoneMetadata
    $resNoMeta = Get-CmaJarNestedBaritone -Path $noMetaJar -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resNoMeta.ok -and $resNoMeta.code -eq 'baritone_metadata_mismatch') "undeclared nested Baritone fails closed: $($resNoMeta.code)"

    # Negative: prohibited native (.dll), dev/babbaj class, and recursive JiJ inside Baritone
    $nativeBarBytes = New-BaritoneInnerJarBytes -Loader 'fabric' -ExtraEntries @{ 'natives/nether_pathfinder.dll' = 'binary' }
    $nativeJar = Join-Path $barDir 'native-baritone.jar'
    New-CmaTestJar $nativeJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $nativeBarBytes
    $resNative = Get-CmaJarNestedBaritone -Path $nativeJar -MinecraftVersion '1.21.1' -Loader 'fabric'
    Assert-True (-not $resNative.ok -and $resNative.code -eq 'prohibited_native_or_pathfinder') "prohibited native library fails closed: $($resNative.code)"

    $babbajBarBytes = New-BaritoneInnerJarBytes -Loader 'neoforge' -ExtraEntries @{ 'dev/babbaj/pathfinder/NetherPathfinder.class' = 'cls' }
    $babbajJar = Join-Path $barDir 'babbaj-baritone.jar'
    New-CmaTestJar $babbajJar 'neoforge' '[26.2]' -BaritoneFileName 'baritone-unoptimized-neoforge-1.15.0+cma.src.bbbbbbb.jar' -BaritoneBytes $babbajBarBytes
    $resBabbaj = Get-CmaJarNestedBaritone -Path $babbajJar -MinecraftVersion '26.2' -Loader 'neoforge'
    Assert-True (-not $resBabbaj.ok -and $resBabbaj.code -eq 'prohibited_native_or_pathfinder') "prohibited dev/babbaj class fails closed: $($resBabbaj.code)"

    $recJijBytes = New-BaritoneInnerJarBytes -Loader 'fabric' -ExtraEntries @{ 'META-INF/jars/inner-dep.jar' = 'zip' }
    $recJijJar = Join-Path $barDir 'recursive-jij.jar'
    New-CmaTestJar $recJijJar 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $recJijBytes
    $resRecJij = Get-CmaJarNestedBaritone -Path $recJijJar -MinecraftVersion '1.21.1' -Loader 'fabric'
    Assert-True (-not $resRecJij.ok -and $resRecJij.code -eq 'prohibited_native_or_pathfinder') "recursive JiJ inside Baritone fails closed: $($resRecJij.code)"

    # Negative: JarJar metadata artifactVersion mismatch against pinned version
    $badVerNeo = Join-Path $barDir 'bad-artver-neo.jar'
    New-CmaTestJar $badVerNeo 'neoforge' '[26.2]' -BaritoneFileName 'baritone-unoptimized-neoforge-1.15.0+cma.src.bbbbbbb.jar' -BaritoneArtifactVersion '9.9.9-wrong' -BaritoneBytes $neoBarBytes
    $resBadVerNeo = Get-CmaJarNestedBaritone -Path $badVerNeo -MinecraftVersion '26.2' -Loader 'neoforge' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resBadVerNeo.ok -and $resBadVerNeo.code -eq 'baritone_metadata_mismatch') "mismatched JarJar artifactVersion fails closed: $($resBadVerNeo.code)"

    # Negative: Forge JAR missing MANIFEST.MF MixinConfigs
    $noMfForge = Join-Path $barDir 'no-mf-forge.jar'
    New-CmaTestJar $noMfForge 'forge' '[26.2]' -OmitManifestMixins
    $resNoMfForge = Get-CmaJarNestedBaritone -Path $noMfForge -MinecraftVersion '26.2' -Loader 'forge'
    Assert-True (-not $resNoMfForge.ok -and $resNoMfForge.code -eq 'missing_mixin_packaging') "Forge JAR missing MANIFEST.MF MixinConfigs fails closed: $($resNoMfForge.code)"

    # Negative: missing CMA GPL-3.0 or Baritone LGPL-3.0 license file fails closed
    $noCmaLic = Join-Path $barDir 'no-cma-license.jar'
    New-CmaTestJar $noCmaLic 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $fabBarBytes -OmitCmaLicense
    $resNoCmaLic = Get-CmaJarNestedBaritone -Path $noCmaLic -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resNoCmaLic.ok -and $resNoCmaLic.code -eq 'missing_license_notice') "missing CMA GPL-3.0 license fails closed: $($resNoCmaLic.code)"

    $noBarLic = Join-Path $barDir 'no-baritone-license.jar'
    New-CmaTestJar $noBarLic 'fabric' '1.21.1' -BaritoneFileName 'baritone-unoptimized-fabric-1.11.0+cma.src.aaaaaaa.jar' -BaritoneBytes $fabBarBytes -OmitBaritoneLicense
    $resNoBarLic = Get-CmaJarNestedBaritone -Path $noBarLic -MinecraftVersion '1.21.1' -Loader 'fabric' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resNoBarLic.ok -and $resNoBarLic.code -eq 'missing_license_notice') "missing Baritone LGPL-3.0 license fails closed: $($resNoBarLic.code)"

    # Opt-out: kind == 'not-embedded' succeeds with zero nested Baritone, fails if one is embedded
    $notEmbOk = Join-Path $barDir 'not-emb-ok.jar'
    New-CmaTestJar $notEmbOk 'forge' '[26.4]' -NoBaritone
    $resNotEmbOk = Get-CmaJarNestedBaritone -Path $notEmbOk -MinecraftVersion '26.4' -Loader 'forge' -RuntimesPath $testRuntimesPath
    Assert-True ($resNotEmbOk.ok -and -not $resNotEmbOk.embedded -and $resNotEmbOk.kind -eq 'not-embedded') "not-embedded opt-out passes with zero nested Baritone"

    $notEmbBad = Join-Path $barDir 'not-emb-bad.jar'
    New-CmaTestJar $notEmbBad 'forge' '[26.4]'
    $resNotEmbBad = Get-CmaJarNestedBaritone -Path $notEmbBad -MinecraftVersion '26.4' -Loader 'forge' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resNotEmbBad.ok -and $resNotEmbBad.code -eq 'baritone_runtime_mismatch') "not-embedded opt-out fails if Baritone is unexpectedly embedded"

    # Legacy NeoForge classification (CMA-Loader: neoforge -> neoforge) vs third-party Forge [47.2,) -> forge
    $neoLegacyJar = Join-Path $barDir 'cma-legacy-neo-1.20.1.jar'
    New-ZipFile $neoLegacyJar @{
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[47,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.33`"`n[[dependencies.cma]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[47.1,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.20.1]`"`n"
        'META-INF/MANIFEST.MF' = "Manifest-Version: 1.0`nCMA-Loader: neoforge`nMixinConfigs: cma.mixins.json, cma.neoforge.mixins.json`n"
    }
    Assert-True ((Get-CmaJarMetadata -Path $neoLegacyJar).loader -eq 'neoforge') 'CMA legacy NeoForge 1.20.1 classifies as neoforge'

    $tpForgeJar = Join-Path $barDir 'third-party-forge-1.20.1.jar'
    New-ZipFile $tpForgeJar @{
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[47,)`"`n[[mods]]`nmodId=`"someothermod`"`nversion=`"1.0.0`"`n[[dependencies.someothermod]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[47.2,)`"`n[[dependencies.someothermod]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.20.1,1.21)`"`n"
    }
    Assert-True ((Get-CmaJarMetadata -Path $tpForgeJar).loader -eq 'forge') 'third-party Forge [47.2,) classifies as forge'

    # Negative: Mojmap NeoForge missing [[mixins]] fails closed
    $neoNoMixJar = Join-Path $barDir 'neo-nomix-26.2.jar'
    New-ZipFile $neoNoMixJar @{
        'META-INF/licenses/cma-GPL-3.0.txt' = "GNU GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/licenses/baritone-LGPL-3.0-or-later.txt' = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/neoforge.mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[1,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.33`"`n[[dependencies.cma]]`nmodId=`"neoforge`"`nmandatory=true`nversionRange=`"[1,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[26.2]`"`n"
    }
    $resNeoNoMix = Get-CmaJarNestedBaritone -Path $neoNoMixJar -MinecraftVersion '26.2' -Loader 'neoforge' -RuntimesPath $testRuntimesPath
    Assert-True (-not $resNeoNoMix.ok -and $resNeoNoMix.code -eq 'missing_mixin_packaging') "Mojmap NeoForge missing [[mixins]] fails closed: $($resNeoNoMix.code)"

    # Forge 1.20.6 Mixin 0.8.5 compatibilityLevel guards + Forge 1.19.2 flipFrame refmap guards
    $f1206BarBytes = New-BaritoneInnerJarBytes -Loader 'forge' -Marker 'pinned-f1206'
    $f1192BarBytes = New-BaritoneInnerJarBytes -Loader 'forge' -Marker 'pinned-f1192'
    $f1206BarSha = Get-CmaBytesSha256 -Bytes $f1206BarBytes
    $f1192BarSha = Get-CmaBytesSha256 -Bytes $f1192BarBytes
    $guardRuntimesPath = Join-Path $barDir 'runtimes-guards.json'
    $guardRuntimes = [ordered]@{
        schemaVersion = 1
        license       = 'LGPL-3.0-or-later'
        mavenGroup    = 'baritone'
        targets       = [ordered]@{
            '1.20.6/forge' = [ordered]@{ kind = 'source-build'; repo = 'cabaletta/baritone'; branch = '1.20.6'; commit = ('e' * 40); artifactId = 'baritone-unoptimized-forge'; version = '1.10.8+cma.src.eeeeeee'; file = 'baritone-unoptimized-forge-1.10.8+cma.src.eeeeeee.jar'; sha256 = $f1206BarSha; buildRecipe = './gradlew build'; buildJdk = 21; patches = @() }
            '1.19.2/forge' = [ordered]@{ kind = 'release'; repo = 'cabaletta/baritone'; branch = '1.19.2'; commit = ('f' * 40); tag = 'v1.9.4'; artifactId = 'baritone-unoptimized-forge'; version = '1.9.4'; file = 'baritone-unoptimized-forge-1.9.4.jar'; sha256 = $f1192BarSha; patches = @() }
        }
    }
    [System.IO.File]::WriteAllText($guardRuntimesPath, ($guardRuntimes | ConvertTo-Json -Depth 10), [System.Text.UTF8Encoding]::new($false))

    $f1206BadPath = 'META-INF/jarjar/baritone-unoptimized-forge-1.10.8+cma.src.eeeeeee.jar'
    $f1206Meta = (@{ jars = @(@{ path = $f1206BadPath; version = @{ range = '[1.10.8+cma.src.eeeeeee]'; artifactVersion = '1.10.8+cma.src.eeeeeee' } }) } | ConvertTo-Json -Depth 6)
    $f1206BadJar = Join-Path $barDir 'bad-compat-1.20.6.jar'
    New-ZipFile $f1206BadJar @{
        'META-INF/licenses/cma-GPL-3.0.txt' = "GNU GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/licenses/baritone-LGPL-3.0-or-later.txt' = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[50,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.34`"`n[[dependencies.cma]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[50.2,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.20.6]`"`n"
        'META-INF/MANIFEST.MF' = "Manifest-Version: 1.0`nMixinConfigs: cma.mixins.json, cma.forge.mixins.json`n"
        'cma.mixins.json' = '{"required":true,"compatibilityLevel":"JAVA_21"}'
        $f1206BadPath = $f1206BarBytes
        'META-INF/jarjar/metadata.json' = $f1206Meta
    }
    $resF1206Bad = Get-CmaJarNestedBaritone -Path $f1206BadJar -MinecraftVersion '1.20.6' -Loader 'forge' -RuntimesPath $guardRuntimesPath
    Assert-True (-not $resF1206Bad.ok -and $resF1206Bad.code -eq 'incompatible_mixin_level') "Forge 1.20.6 JAVA_21 fails closed: $($resF1206Bad.code)"

    $f1206GoodJar = Join-Path $barDir 'good-compat-1.20.6.jar'
    New-ZipFile $f1206GoodJar @{
        'META-INF/licenses/cma-GPL-3.0.txt' = "GNU GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/licenses/baritone-LGPL-3.0-or-later.txt' = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[50,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.34`"`n[[dependencies.cma]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[50.2,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.20.6]`"`n"
        'META-INF/MANIFEST.MF' = "Manifest-Version: 1.0`nMixinConfigs: cma.mixins.json, cma.forge.mixins.json`n"
        'cma.mixins.json' = '{"required":true,"compatibilityLevel":"JAVA_17"}'
        $f1206BadPath = $f1206BarBytes
        'META-INF/jarjar/metadata.json' = $f1206Meta
    }
    $resF1206Good = Get-CmaJarNestedBaritone -Path $f1206GoodJar -MinecraftVersion '1.20.6' -Loader 'forge' -RuntimesPath $guardRuntimesPath
    Assert-True ($resF1206Good.ok) "Forge 1.20.6 JAVA_17 passes: $($resF1206Good | ConvertTo-Json -Compress)"

    $f1192Path = 'META-INF/jarjar/baritone-unoptimized-forge-1.9.4.jar'
    $f1192Meta = (@{ jars = @(@{ path = $f1192Path; version = @{ range = '[1.9.4]'; artifactVersion = '1.9.4' } }) } | ConvertTo-Json -Depth 6)
    $f1192BadJar = Join-Path $barDir 'bad-refmap-1.19.2.jar'
    New-ZipFile $f1192BadJar @{
        'META-INF/licenses/cma-GPL-3.0.txt' = "GNU GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/licenses/baritone-LGPL-3.0-or-later.txt' = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[43,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.34`"`n[[dependencies.cma]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[43.2,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.19.2]`"`n"
        'META-INF/MANIFEST.MF' = "Manifest-Version: 1.0`nMixinConfigs: cma.mixins.json, cma.forge.mixins.json`n"
        'cma.observation.mixins.json' = '{"client":["WindowFramebufferCaptureMixin"]}'
        'cma.refmap.json' = '{"mappings":{}}'
        $f1192Path = $f1192BarBytes
        'META-INF/jarjar/metadata.json' = $f1192Meta
    }
    $resF1192Bad = Get-CmaJarNestedBaritone -Path $f1192BadJar -MinecraftVersion '1.19.2' -Loader 'forge' -RuntimesPath $guardRuntimesPath
    Assert-True (-not $resF1192Bad.ok -and $resF1192Bad.code -eq 'missing_mixin_packaging' -and $resF1192Bad.reason -like '*flipFrame -> m_69495_*') "Forge 1.19.2 missing flipFrame -> m_69495_ fails closed: $($resF1192Bad | ConvertTo-Json -Compress)"

    $f1192GoodJar = Join-Path $barDir 'good-refmap-1.19.2.jar'
    New-ZipFile $f1192GoodJar @{
        'META-INF/licenses/cma-GPL-3.0.txt' = "GNU GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/licenses/baritone-LGPL-3.0-or-later.txt' = "GNU LESSER GENERAL PUBLIC LICENSE Version 3`n"
        'META-INF/mods.toml' = "modLoader=`"javafml`"`nloaderVersion=`"[43,)`"`n[[mods]]`nmodId=`"cma`"`nversion=`"0.3.34`"`n[[dependencies.cma]]`nmodId=`"forge`"`nmandatory=true`nversionRange=`"[43.2,)`"`n[[dependencies.cma]]`nmodId=`"minecraft`"`nmandatory=true`nversionRange=`"[1.19.2]`"`n"
        'META-INF/MANIFEST.MF' = "Manifest-Version: 1.0`nMixinConfigs: cma.mixins.json, cma.forge.mixins.json`n"
        'cma.observation.mixins.json' = '{"client":["WindowFramebufferCaptureMixin"]}'
        'cma.refmap.json' = '{"mappings":{"com/hoyin1600p/cma/edition/mixin/observation/WindowFramebufferCaptureMixin":{"flipFrame":"m_69495_(J)V"}}}'
        $f1192Path = $f1192BarBytes
        'META-INF/jarjar/metadata.json' = $f1192Meta
    }
    $resF1192Good = Get-CmaJarNestedBaritone -Path $f1192GoodJar -MinecraftVersion '1.19.2' -Loader 'forge' -RuntimesPath $guardRuntimesPath
    Assert-True ($resF1192Good.ok) "Forge 1.19.2 valid flipFrame -> m_69495_(J)V passes: $($resF1192Good | ConvertTo-Json -Compress)"

    Write-Output 'CMA edition jar selection tests passed.'
} finally {
    $env:CMA_CODEX_WORKSPACES_ROOT = $previousShadowRoot
    foreach ($process in $standIns) { Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue }
    if (Test-Path -LiteralPath $workspace) { Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue }
}
