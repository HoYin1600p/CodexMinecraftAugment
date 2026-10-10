[CmdletBinding()]
param(
    # Build profile in editions/minecraft-26.1/versions/<version>.properties.
    [string]$MinecraftVersion = '26.2',
    [ValidateSet('all', 'fabric', 'neoforge')]
    [string]$Loader = 'all',
    # Directory to copy the built jars into (in addition to <loader>/build/libs).
    [string]$OutputDirectory = '',
    [ValidateRange(1, 64)]
    [int]$MaxWorkers = 8,
    # Use the machine's shared ~/.gradle instead of the CMA-only Gradle home.
    [switch]$SharedGradleHome,
    [switch]$DryRun
)

# Builds the CMA 26.x edition (editions/minecraft-26.1) for one Minecraft version and loader set.
#  * Version profile: every loader/API version comes from versions/<MinecraftVersion>.properties, so one switch
#    selects 26.1.2 or 26.2 for both loaders (Gradle configures both subprojects even for a one-loader build).
#  * Java: Minecraft 26 needs Java 25. Uses $env:JAVA_HOME_25, else a JDK 25 found under the usual install roots.
#  * Gradle home: an isolated home in the CMA shadow workspace by default, because another project's idle Gradle
#    daemon of a different version can hold the shared journal lock and time this build out.
# Prints JSON with the jar paths and SHA-256 values. Exit 0 on success.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'agent/AgentLog.Common.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')

$repository = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$edition = Join-Path $repository 'editions/minecraft-26.1'
$profilePath = Join-Path $edition "versions/$MinecraftVersion.properties"
if (-not (Test-Path -LiteralPath $profilePath -PathType Leaf)) {
    $known = @(Get-ChildItem -LiteralPath (Join-Path $edition 'versions') -Filter '*.properties' | ForEach-Object { $_.BaseName }) -join ', '
    throw "No build profile for Minecraft $MinecraftVersion (known: $known). Add editions/minecraft-26.1/versions/$MinecraftVersion.properties."
}
$properties = [ordered]@{}
foreach ($line in Get-Content -LiteralPath $profilePath) {
    if ($line -match '^\s*([A-Za-z0-9_.]+)\s*=\s*(.*?)\s*$') { $properties[$Matches[1]] = $Matches[2] }
}

function Find-Java25Home {
    $candidates = @()
    if ($env:JAVA_HOME_25) { $candidates += $env:JAVA_HOME_25 }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $roots = if (Test-CmaWindowsPlatform) {
        @("$env:ProgramFiles\Java", "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Zulu", "$env:USERPROFILE\.jdks")
    } else { @('/usr/lib/jvm', "$HOME/.jdks", "$HOME/.sdkman/candidates/java") }
    foreach ($root in $roots) {
        if (Test-Path -LiteralPath $root) { $candidates += @(Get-ChildItem -LiteralPath $root -Directory -ErrorAction SilentlyContinue | ForEach-Object FullName) }
    }
    $javaName = if (Test-CmaWindowsPlatform) { 'java.exe' } else { 'java' }
    foreach ($candidateHome in $candidates) {
        $java = Join-Path $candidateHome "bin/$javaName"
        if (-not (Test-Path -LiteralPath $java)) { continue }
        $release = Join-Path $candidateHome 'release'
        $version = if (Test-Path -LiteralPath $release) {
            (Select-String -LiteralPath $release -Pattern '^JAVA_VERSION="([^"]+)"' | Select-Object -First 1).Matches.Groups[1].Value
        } else { '' }
        if ($version -match '^(\d+)' -and [int]$Matches[1] -ge 25) { return $candidateHome }
    }
    throw 'Minecraft 26 needs Java 25: install a JDK 25 or set JAVA_HOME_25 to one.'
}

$tasks = switch ($Loader) {
    'all' { @(':fabric:clean', ':fabric:build', ':neoforge:clean', ':neoforge:build') }
    'fabric' { @(':fabric:clean', ':fabric:build') }
    'neoforge' { @(':neoforge:clean', ':neoforge:build') }
}
$gradleArguments = @($tasks) + @($properties.Keys | ForEach-Object { "-P$_=$($properties[$_])" }) +
    @("--max-workers=$MaxWorkers", '--console=plain')
$javaHome = Find-Java25Home
$gradleHome = if ($SharedGradleHome) { '' } else { Join-Path (Get-CmaShadowWorkspace) 'temp/gradle-home-26' }
$plan = [ordered]@{
    minecraftVersion = $MinecraftVersion; loader = $Loader; profile = $profilePath; javaHome = $javaHome
    gradleUserHome = $(if ($gradleHome) { $gradleHome } else { '(shared ~/.gradle)' }); arguments = $gradleArguments
}
if ($DryRun) { [ordered]@{ dryRun = $true; plan = $plan } | ConvertTo-Json -Depth 5; exit 0 }

$wrapper = if (Test-CmaWindowsPlatform) { Join-Path $edition 'gradlew.bat' } else { Join-Path $edition 'gradlew' }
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

$loaders = if ($Loader -eq 'all') { @('fabric', 'neoforge') } else { @($Loader) }
$jars = foreach ($name in $loaders) {
    $jar = Get-ChildItem -LiteralPath (Join-Path $edition "$name/build/libs") -Filter "*-$MinecraftVersion-*.jar" |
        Where-Object { $_.Name -notmatch '-(sources|dev|slim)\.jar$' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($null -eq $jar) { throw "No $name jar for $MinecraftVersion found in $name/build/libs." }
    # The jar must declare the targeted Minecraft version (a hard-coded range made NeoForge refuse 26.2).
    $metadataEntry = if ($name -eq 'fabric') { 'fabric.mod.json' } else { 'META-INF/neoforge.mods.toml' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jar.FullName)
    try {
        $entry = $zip.GetEntry($metadataEntry)
        if ($null -eq $entry) { throw "$($jar.Name) has no $metadataEntry." }
        $reader = [System.IO.StreamReader]::new($entry.Open())
        try { $metadata = $reader.ReadToEnd() } finally { $reader.Dispose() }
    } finally { $zip.Dispose() }
    if ($metadata -match '\$\{') { throw "$($jar.Name): $metadataEntry still contains unexpanded placeholders." }
    $versionPattern = '(?<![0-9.])' + [regex]::Escape($MinecraftVersion) + '(?![0-9])'
    $minecraftLine = @($metadata -split "`r?`n" | Where-Object { $_ -match '"minecraft"\s*:' })
    $dependencyBlock = [regex]::Match($metadata, '(?s)modId\s*=\s*"minecraft".*?versionRange\s*=\s*"([^"]*)"')
    $declared = if ($name -eq 'fabric') { $minecraftLine -join ' ' } elseif ($dependencyBlock.Success) { $dependencyBlock.Groups[1].Value } else { '' }
    if ($declared -notmatch $versionPattern) {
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
