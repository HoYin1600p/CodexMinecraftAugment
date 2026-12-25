[CmdletBinding()]
param(
    # Build profile in editions/*/versions/<version>.properties.
    [string]$MinecraftVersion = '26.2',
    [ValidateSet('all', 'fabric', 'forge', 'neoforge')]
    [string]$Loader = 'all',
    # Directory to copy the built jars into (in addition to <loader>/build/libs). Default:
    # <repository>/build/editions/<minecraft version>, which a later build of another version never cleans.
    [string]$OutputDirectory = '',
    [ValidateRange(1, 64)]
    [int]$MaxWorkers = 8,
    # Use the machine's shared ~/.gradle instead of the CMA-only Gradle home.
    [switch]$SharedGradleHome,
    [switch]$DryRun,
    [switch]$List,
    [string]$RepositoryRoot = ''
)

# Builds a discovered edition profile using its declared loaders and Java toolchain.
# Prints JSON with the jar paths and SHA-256 values. Exit 0 on success.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'agent/AgentLog.Common.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'CmaBuildVersion.Common.ps1')

function ConvertTo-CmaVersionSortKey {
    param([string]$Version)
    return (@($Version -split '\.' | ForEach-Object { if ($_ -match '^\d+$') { $_.PadLeft(6, '0') } else { $_ } }) -join '.')
}

function Test-CmaDeclaredMinecraftMatch {
    param(
        [Parameter(Mandatory = $true)][string]$MinecraftVersion,
        [Parameter(Mandatory = $true)][string]$Declared
    )
    $versionPattern = '(?<![0-9.])' + [regex]::Escape($MinecraftVersion) + '(?![0-9.])'
    return ($Declared -match $versionPattern)
}

function Get-CmaEditionProfiles {
    param([string]$Root)
    $editionsRoot = Join-Path $Root 'editions'
    if (-not (Test-Path -LiteralPath $editionsRoot)) { return }
    foreach ($directory in @(Get-ChildItem -LiteralPath $editionsRoot -Directory | Sort-Object Name)) {
        $versionsRoot = Join-Path $directory.FullName 'versions'
        if (-not (Test-Path -LiteralPath $versionsRoot)) { continue }
        foreach ($file in @(Get-ChildItem -LiteralPath $versionsRoot -Filter '*.properties' -File | Sort-Object { ConvertTo-CmaVersionSortKey $_.BaseName })) {
            $values = [ordered]@{}
            foreach ($line in Get-Content -LiteralPath $file.FullName) {
                if ($line -match '^\s*([A-Za-z0-9_.]+)\s*=\s*(.*?)\s*$') { $values[$Matches[1]] = $Matches[2] }
            }
            $major = if ($values.Contains('java_version')) { [int]$values['java_version'] } else { 25 }
            if ($major -notin 17, 21, 25) { throw "Unsupported java_version in $($file.FullName): $major" }
            $names = @(if ($values.Contains('loaders')) { $values['loaders'] -split ',' | ForEach-Object { $_.Trim() } } else { 'fabric', 'neoforge' })
            if (@($names).Count -eq 0 -or @($names | Where-Object { $_ -notin 'fabric', 'forge', 'neoforge' }).Count -gt 0 -or @($names | Sort-Object -Unique).Count -ne @($names).Count) {
                throw "Invalid loaders in $($file.FullName): $($names -join ',')"
            }
            [pscustomobject]@{ edition = $directory.Name; directory = $directory.FullName; profile = $file.FullName; minecraftVersion = $file.BaseName; javaVersion = $major; loaders = $names; properties = $values }
        }
    }
}

# Stable per-version jar folder. Each build runs "clean", and versions that share one edition project (26.1.2, 26.2 and
# 26.3) share its build/libs, so the jars are copied here to survive the next version's clean. It sits outside the
# edition projects (their "clean" removes their own build folders); build/ is git-ignored.
function Get-CmaEditionOutputDirectory {
    param([string]$Root, [string]$Version)
    return Join-Path $Root "build/editions/$Version"
}

function Resolve-CmaEditionProfile {
    param([object[]]$Profiles, [string]$Version)
    $candidates = @($Profiles | Where-Object { $_.minecraftVersion -eq $Version })
    if (@($candidates).Count -ne 1) {
        $paths = if (@($candidates).Count) { @($candidates | ForEach-Object profile) } else { @($Profiles | ForEach-Object profile) }
        throw "Expected exactly one edition profile for Minecraft $Version; found $(@($candidates).Count). Candidates: $($paths -join ', ')"
    }
    return $candidates[0]
}

function Get-CmaProfileLoaders {
    param($Profile, [string]$RequestedLoader)
    if ($RequestedLoader -eq 'all') { return $Profile.loaders }
    if ($RequestedLoader -notin $Profile.loaders) { throw "Loader $RequestedLoader is not supported by $($Profile.edition) / $($Profile.minecraftVersion); supported: $($Profile.loaders -join ', ')" }
    return @($RequestedLoader)
}

function Find-CmaJavaHomes {
    param([string]$ShadowWorkspace = '')
    $candidates = @()
    foreach ($major in 17, 21, 25) {
        $configured = [Environment]::GetEnvironmentVariable("JAVA_HOME_$major")
        if ($configured) { $candidates += $configured }
    }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $roots = if (Test-CmaWindowsPlatform) {
        @("$env:ProgramFiles\Java", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Zulu", "$env:USERPROFILE\.jdks")
    } else { @('/usr/lib/jvm', "$HOME/.jdks", "$HOME/.sdkman/candidates/java") }
    $gradleUserHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path ([Environment]::GetFolderPath('UserProfile')) '.gradle' }
    $roots += Join-Path $gradleUserHome 'jdks'
    if (-not [string]::IsNullOrWhiteSpace($ShadowWorkspace)) {
        $roots += Join-Path (Join-Path (Join-Path $ShadowWorkspace 'temp') 'gradle-home-editions') 'jdks'
    }
    foreach ($root in $roots) {
        if (Test-Path -LiteralPath $root) { $candidates += @(Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName) }
    }
    $javaName = if (Test-CmaWindowsPlatform) { 'java.exe' } else { 'java' }
    $javacName = if (Test-CmaWindowsPlatform) { 'javac.exe' } else { 'javac' }
    foreach ($candidateHome in @($candidates | Select-Object -Unique)) {
        $java = Join-Path (Join-Path $candidateHome 'bin') $javaName
        $javac = Join-Path (Join-Path $candidateHome 'bin') $javacName
        if (-not (Test-Path -LiteralPath $java) -or -not (Test-Path -LiteralPath $javac)) { continue }
        $release = Join-Path $candidateHome 'release'
        $releaseText = if (Test-Path -LiteralPath $release -PathType Leaf) { Get-Content -LiteralPath $release -Raw -ErrorAction SilentlyContinue } else { $null }
        $version = if (-not [string]::IsNullOrEmpty($releaseText)) { [regex]::Match($releaseText, '(?m)^JAVA_VERSION="([^"]+)"').Groups[1].Value } else { '' }
        if ($version -match '^(\d+)') { [pscustomobject]@{ major = [int]$Matches[1]; home = $candidateHome } }
    }
}

$repository = if ($RepositoryRoot) { (Resolve-Path -LiteralPath $RepositoryRoot).Path } else { (Resolve-Path (Join-Path $PSScriptRoot '..')).Path }
$profiles = @(Get-CmaEditionProfiles -Root $repository)
if ($List) {
    $matrix = @(foreach ($item in $profiles) {
        foreach ($name in $item.loaders) {
            $baseModVersion = if ($item.properties.Contains('mod_version')) { [string]$item.properties['mod_version'] } else { '' }
            $modVersion = if ($baseModVersion) { Format-CmaModVersion -BaseVersion $baseModVersion -RepositoryRoot $repository } else { '' }
            $jarName = "CodexMinecraftAugment-$name-$($item.minecraftVersion)-$modVersion.jar"
            $outputPath = Join-Path (Get-CmaEditionOutputDirectory -Root $repository -Version $item.minecraftVersion) $jarName
            $libsPath = Join-Path $item.directory "$name/build/libs/$jarName"
            # jarPath is the per-version copy that survives later builds; a jar built before that folder existed
            # is still found in build/libs (its file name carries the Minecraft version, so it is the right one).
            $jarPath = if (-not (Test-Path -LiteralPath $outputPath -PathType Leaf) -and (Test-Path -LiteralPath $libsPath -PathType Leaf)) { $libsPath } else { $outputPath }
            [ordered]@{
                edition = $item.edition; minecraftVersion = $item.minecraftVersion; javaVersion = $item.javaVersion; loader = $name
                modVersion = $modVersion; jarName = $jarName; jarPath = $jarPath
                jarExists = (Test-Path -LiteralPath $jarPath -PathType Leaf)
                outputPath = $outputPath; libsPath = $libsPath
            }
        }
    })
    ConvertTo-Json -InputObject $matrix -Depth 5
    return
}
$selected = Resolve-CmaEditionProfile -Profiles $profiles -Version $MinecraftVersion
$edition = $selected.directory; $profilePath = $selected.profile; $properties = $selected.properties
$loaders = @(Get-CmaProfileLoaders -Profile $selected -RequestedLoader $Loader)
$shadow = ''
try { $shadow = Get-CmaShadowWorkspace -RepositoryRoot $repository } catch { $shadow = '' }
$homes = @(Find-CmaJavaHomes -ShadowWorkspace $shadow)
$toolchain = $homes | Where-Object { $_.major -eq $selected.javaVersion } | Select-Object -First 1
if ($null -eq $toolchain) { throw "Install JDK $($selected.javaVersion) or set JAVA_HOME_$($selected.javaVersion)." }
$runtime = if ($selected.javaVersion -ge 21) { $toolchain } else { $homes | Where-Object { $_.major -eq 21 } | Select-Object -First 1 }
if ($null -eq $runtime) { throw 'Gradle 8.x Java 17 editions require exact JDK 21 to run Gradle; install JDK 21 or set JAVA_HOME_21.' }
$javaHome = $runtime.home
$hasNestedForge = Test-Path -LiteralPath (Join-Path $edition 'forge/settings.gradle') -PathType Leaf
$extraProps = @()
$tasks = if ($Loader -eq 'all') {
    @('clean', 'buildAll')
} elseif ($Loader -eq 'forge' -and $hasNestedForge) {
    $extraProps = @('-Pcma.forgeClean=true')
    @('buildForge')
} else {
    @(":${Loader}:clean", ":${Loader}:build")
}
$gradleArguments = @($tasks) + @($properties.Keys | ForEach-Object { "-P$_=$($properties[$_])" }) + $extraProps +
    @("-Dorg.gradle.java.installations.paths=$(@($homes.home) -join ',')", '--no-daemon', '--parallel', "--max-workers=$MaxWorkers", '--console=plain')
if (-not $OutputDirectory) { $OutputDirectory = Get-CmaEditionOutputDirectory -Root $repository -Version $MinecraftVersion }
$gradleHome = ''
if (-not $SharedGradleHome) {
    $gradleRoot = if ($shadow) { $shadow } else { Get-CmaShadowWorkspace -RepositoryRoot $repository }
    $gradleHome = Join-Path (Join-Path $gradleRoot 'temp') 'gradle-home-editions'
}
$plan = [ordered]@{
    minecraftVersion = $MinecraftVersion; loader = $Loader; profile = $profilePath; javaHome = $javaHome
    gradleUserHome = $(if ($gradleHome) { $gradleHome } else { '(shared ~/.gradle)' }); outputDirectory = $OutputDirectory; arguments = $gradleArguments
}
if ($DryRun) { [ordered]@{ dryRun = $true; plan = $plan } | ConvertTo-Json -Depth 5; exit 0 }

$wrapper = Get-CmaGradleWrapper -RepositoryRoot $edition
$previousJava = $env:JAVA_HOME; $previousGradle = $env:GRADLE_USER_HOME
try {
    $env:JAVA_HOME = $javaHome
    if ($gradleHome) { $env:GRADLE_USER_HOME = $gradleHome }
    Push-Location -LiteralPath $edition
    try { & $wrapper @gradleArguments | ForEach-Object { Write-Host $_ } } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { throw "Edition build failed (Gradle exit $LASTEXITCODE)." }
} finally {
    $env:JAVA_HOME = $previousJava; $env:GRADLE_USER_HOME = $previousGradle
}

$resolvedModVersion = Format-CmaModVersion -BaseVersion ([string]$properties['mod_version']) -RepositoryRoot $repository
$jars = foreach ($name in $loaders) {
    $jarPath = Join-Path $edition "$name/build/libs/CodexMinecraftAugment-$name-$MinecraftVersion-$resolvedModVersion.jar"
    $jar = if (Test-Path -LiteralPath $jarPath -PathType Leaf) { Get-Item -LiteralPath $jarPath } else { $null }
    if ($null -eq $jar) { throw "No complete $name jar for $MinecraftVersion found in $name/build/libs (refusing -slim/-all jars)." }
    # The jar must declare the targeted Minecraft version (a hard-coded range made NeoForge refuse 26.2).
    $metadataCandidates = switch ($name) {
        'fabric'   { @('fabric.mod.json') }
        'forge'    { @('META-INF/mods.toml') }
        'neoforge' { @('META-INF/neoforge.mods.toml', 'META-INF/mods.toml') }
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jar.FullName)
    $metadataEntry = ''
    try {
        $entry = $null
        foreach ($cand in $metadataCandidates) {
            $e = $zip.GetEntry($cand)
            if ($null -ne $e) { $entry = $e; $metadataEntry = $cand; break }
        }
        if ($null -eq $entry) { throw "$($jar.Name) has no $($metadataCandidates -join ' or ')." }
        $reader = [System.IO.StreamReader]::new($entry.Open())
        try { $metadata = $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $zip.Dispose() }
    if ($metadata -match '\$\{') { throw "$($jar.Name): $metadataEntry still contains unexpanded placeholders." }
    $minecraftLine = @($metadata -split "`r?`n" | Where-Object { $_ -match '"minecraft"\s*:' })
    $dependencyBlock = [regex]::Match($metadata, '(?s)modId\s*=\s*"minecraft".*?versionRange\s*=\s*"([^"]*)"')
    $declared = if ($name -eq 'fabric') { $minecraftLine -join ' ' } elseif ($dependencyBlock.Success) { $dependencyBlock.Groups[1].Value } else { '' }
    if (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion $MinecraftVersion -Declared $declared)) {
        throw "$($jar.Name): $metadataEntry declares Minecraft '$declared', not $MinecraftVersion; the loader would refuse it."
    }
    $path = $jar.FullName
    if ($OutputDirectory) {
        New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
        $path = Join-Path $OutputDirectory $jar.Name
        Copy-Item -LiteralPath $jar.FullName -Destination $path -Force
    }
    [ordered]@{ loader = $name; jar = $path; sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() }
}
[ordered]@{ ok = $true; plan = $plan; jars = @($jars) } | ConvertTo-Json -Depth 5
exit 0
