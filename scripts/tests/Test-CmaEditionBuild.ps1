[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

function Assert-Throws {
    param([scriptblock]$Action, [string]$Expected)
    try { & $Action | Out-Null } catch {
        Assert-True ($_.Exception.Message -like "*$Expected*") "Unexpected error: $($_.Exception.Message)"
        return
    }
    throw "Expected an error containing: $Expected"
}

function Write-Profile {
    param([string]$Root, [string]$Edition, [string]$Version, [string]$Extra = '')
    $directory = Join-Path $Root "editions/$Edition"
    [IO.Directory]::CreateDirectory((Join-Path $directory 'versions')) | Out-Null
    [IO.File]::WriteAllText((Join-Path $directory 'gradlew.bat'), '@exit /b 99')
    [IO.File]::WriteAllText((Join-Path $directory 'gradlew'), "#!/bin/sh`nexit 99`n")
    [IO.File]::WriteAllText((Join-Path $directory "versions/$Version.properties"), "minecraft_version=$Version`nmod_version=1.0`n$Extra")
}

$previousJavaHome21 = $env:JAVA_HOME_21
$repository = Join-Path ([IO.Path]::GetTempPath()) ('cma-edition-build-' + [Guid]::NewGuid().ToString('N'))
try {
    Write-Profile $repository 'minecraft-1.18.2' '1.18.2' "java_version=17`nloaders=fabric"
    $singleJson = . (Join-Path $PSScriptRoot '../cma-edition-build.ps1') -RepositoryRoot $repository -List
    $singleMatrix = @($singleJson | ConvertFrom-Json)
    Assert-True (@($singleMatrix).Count -eq 1 -and $singleMatrix[0].loader -eq 'fabric') 'List must work for one edition with one loader.'
    $singleProfiles = @(Get-CmaEditionProfiles -Root $repository)
    $singleProfile = Resolve-CmaEditionProfile -Profiles $singleProfiles -Version '1.18.2'
    Assert-True (@(Get-CmaProfileLoaders -Profile $singleProfile -RequestedLoader 'all').Count -eq 1) 'A single-loader profile must resolve without scalar Count errors.'
    Write-Profile $repository 'minecraft-26.1' '26.2'
    Write-Profile $repository 'minecraft-26.1' '26.1.2'
    Write-Profile $repository 'minecraft-26.1' '26.3' "java_version=25`nloaders=fabric,forge,neoforge"
    Write-Profile $repository 'minecraft-26.1' '26.4' "java_version=25`nloaders=fabric,forge,neoforge"
    Write-Profile $repository 'minecraft-26.1' '26.4.1' "java_version=25`nloaders=fabric,forge,neoforge"
    Write-Profile $repository 'minecraft-1.21.1' '1.21.1' "java_version=21`nloaders=fabric, forge,neoforge"
    Write-Profile $repository 'minecraft-1.18.2' '1.18.2' "java_version=17`nloaders=fabric"
    $libs = Join-Path $repository 'editions/minecraft-1.21.1/forge/build/libs'
    [IO.Directory]::CreateDirectory($libs) | Out-Null
    [IO.File]::WriteAllText((Join-Path $libs 'CodexMinecraftAugment-forge-1.21.1-1.0.jar'), 'fixture')

    # List returns before Java discovery, shadow workspace resolution or any Gradle invocation.
    # Dot sourcing also exposes the same resolution and loader helpers used by a build.
    $json = . (Join-Path $PSScriptRoot '../cma-edition-build.ps1') -RepositoryRoot $repository -List
    $matrix = @($json | ConvertFrom-Json)
    Assert-True (@($matrix).Count -eq 17) 'List must contain a row for every edition/version/loader combination.'
    $forge = @($matrix | Where-Object { $_.minecraftVersion -eq '1.21.1' -and $_.loader -eq 'forge' })
    Assert-True (@($forge).Count -eq 1 -and $forge[0].javaVersion -eq 21 -and $forge[0].jarExists) 'Forge jar presence and Java version must be listed.'
    Assert-True (@($matrix | Where-Object { $_.jarExists }).Count -eq 1) 'Missing jars must be reported as absent.'
    Assert-True (@($matrix | Where-Object { $_.minecraftVersion -eq '26.2' -and $_.javaVersion -eq 25 }).Count -eq 2) 'Legacy profiles must default to Java 25 and two loaders.'
    Assert-True (@($matrix | Where-Object { $_.minecraftVersion -eq '26.4' -and $_.javaVersion -eq 25 }).Count -eq 3) '26.4 profile must resolve Java 25 across fabric, forge, neoforge.'
    Assert-True (@($matrix | Where-Object { $_.minecraftVersion -eq '26.4.1' -and $_.javaVersion -eq 25 }).Count -eq 3) '26.4.1 profile must resolve Java 25 across fabric, forge, neoforge.'
    # A jar only in build/libs (built before the per-version folder existed) is reported from there ...
    Assert-True ($forge[0].jarPath -eq $forge[0].libsPath) 'A legacy build/libs jar must be reported as the jar path.'
    # ... and once the per-version copy exists it wins, with 26.x versions in separate folders.
    $kept = Join-Path $repository 'build/editions/1.21.1'
    [IO.Directory]::CreateDirectory($kept) | Out-Null
    [IO.File]::WriteAllText((Join-Path $kept 'CodexMinecraftAugment-forge-1.21.1-1.0.jar'), 'fixture')
    $matrix = @((. (Join-Path $PSScriptRoot '../cma-edition-build.ps1') -RepositoryRoot $repository -List) | ConvertFrom-Json)
    $forge = @($matrix | Where-Object { $_.minecraftVersion -eq '1.21.1' -and $_.loader -eq 'forge' })
    Assert-True ($forge[0].jarPath -eq $forge[0].outputPath -and $forge[0].jarPath -like '*build?editions?1.21.1?CodexMinecraftAugment-forge-1.21.1-1.0.jar') 'The per-version copy must be the jar path.'
    $paths = @($matrix | Where-Object { $_.edition -eq 'minecraft-26.1' } | ForEach-Object { Split-Path -Parent $_.outputPath } | Sort-Object -Unique)
    Assert-True ($paths.Count -eq 5) 'Each version of a shared edition needs its own jar folder.'
    $dry = (pwsh -NoProfile -File (Join-Path $PSScriptRoot '../cma-edition-validate.ps1') -RepositoryRoot $repository -DryRun -LogDirectory (Join-Path $repository 'logs')) | ConvertFrom-Json
    Assert-True (@($dry.groups).Count -eq 3 -and $dry.workersPerGroup -ge 2) 'Validation must run one group per edition directory.'
    $shared = @($dry.groups | Where-Object { $_.edition -eq 'minecraft-26.1' })
    Assert-True ((@($shared[0].versions) -join ',') -eq '26.1.2,26.2,26.3,26.4,26.4.1') 'Versions sharing a directory must stay together, in order.'
    Assert-True (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '"minecraft": "26.4"') '26.4 must match exact Fabric 26.4.'
    Assert-True (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '[26.4]') '26.4 must match exact Forge/NeoForge [26.4].'
    Assert-True (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '[26.4,26.5)') '26.4 must match range starting at 26.4.'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '"minecraft": "26.4.1"')) '26.4 must reject Fabric 26.4.1.'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '[26.4.1]')) '26.4 must reject Forge/NeoForge [26.4.1].'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4' -Declared '[26.40]')) '26.4 must reject [26.40].'
    Assert-True (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4.1' -Declared '"minecraft": "26.4.1"') '26.4.1 must match exact Fabric 26.4.1.'
    Assert-True (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4.1' -Declared '[26.4.1]') '26.4.1 must match exact Forge/NeoForge [26.4.1].'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4.1' -Declared '"minecraft": "26.4"')) '26.4.1 must reject Fabric 26.4.'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4.1' -Declared '[26.4]')) '26.4.1 must reject Forge/NeoForge [26.4].'
    Assert-True (-not (Test-CmaDeclaredMinecraftMatch -MinecraftVersion '26.4.1' -Declared '')) 'Empty declared metadata must return false without parameter binding errors.'

    $profiles = @(Get-CmaEditionProfiles -Root $repository)
    $legacy = Resolve-CmaEditionProfile -Profiles $profiles -Version '26.2'
    Assert-True ($legacy.edition -eq 'minecraft-26.1') '26.2 must resolve to the existing edition.'
    $older = Resolve-CmaEditionProfile -Profiles $profiles -Version '1.18.2'
    Assert-True ($older.javaVersion -eq 17) 'Java 17 profiles must be supported.'
    Assert-True ((@(Get-CmaProfileLoaders -Profile $legacy -RequestedLoader 'all') -join ',') -eq 'fabric,neoforge') 'All must use the profile loader list.'
    $modern = Resolve-CmaEditionProfile -Profiles $profiles -Version '1.21.1'
    Assert-True ((@(Get-CmaProfileLoaders -Profile $modern -RequestedLoader 'forge') -join ',') -eq 'forge') 'A supported single loader must resolve.'
    [IO.Directory]::CreateDirectory((Join-Path $repository 'editions/minecraft-1.21.1/forge')) | Out-Null
    [IO.File]::WriteAllText((Join-Path $repository 'editions/minecraft-1.21.1/forge/settings.gradle'), "rootProject.name = 'forge'`n")
    # Provide a synthetic JDK 21 so this dry-run test stays portable on CI runners without JDK 21.
    $fakeJdk21 = Join-Path $repository 'fake-jdk-21'
    $fakeJdkBin = Join-Path $fakeJdk21 'bin'
    [IO.Directory]::CreateDirectory($fakeJdkBin) | Out-Null
    [IO.File]::WriteAllText((Join-Path $fakeJdk21 'release'), "JAVA_VERSION=`"21.0.0`"`n")
    foreach ($tool in @('java', 'java.exe', 'javac', 'javac.exe')) {
        [IO.File]::WriteAllText((Join-Path $fakeJdkBin $tool), '')
    }
    $env:JAVA_HOME_21 = $fakeJdk21
    $forgeDry = (pwsh -NoProfile -File (Join-Path $PSScriptRoot '../cma-edition-build.ps1') -RepositoryRoot $repository -MinecraftVersion '1.21.1' -Loader 'forge' -SharedGradleHome -DryRun) | ConvertFrom-Json
    $forgeArgs = @($forgeDry.plan.arguments)
    Assert-True ($forgeArgs[0] -eq 'buildForge' -and ($forgeArgs -notcontains 'clean') -and ($forgeArgs -contains '-Pcma.forgeClean=true')) `
        "Single-loader nested Forge build must run buildForge with -Pcma.forgeClean=true and without root clean (got: $($forgeArgs -join ' '))"
    Assert-Throws { Get-CmaProfileLoaders -Profile $older -RequestedLoader 'forge' } 'not supported'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles $profiles -Version 'missing' } 'Candidates:'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles @() -Version 'missing' } 'found 0'
    Write-Profile $repository 'duplicate' '26.2'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles @(Get-CmaEditionProfiles -Root $repository) -Version '26.2' } 'found 2'
    Write-Profile $repository 'invalid' 'invalid' 'loaders=fabric,unknown'
    Assert-Throws { Get-CmaEditionProfiles -Root $repository } 'Invalid loaders'
} finally {
    $env:JAVA_HOME_21 = $previousJavaHome21
    if (Test-Path -LiteralPath $repository) { [IO.Directory]::Delete($repository, $true) }
}
Write-Output 'CMA edition build tests passed.'
