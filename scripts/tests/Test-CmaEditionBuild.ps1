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
    [IO.File]::WriteAllText((Join-Path $directory "versions/$Version.properties"), "minecraft_version=$Version`nmod_version=1.0`n$Extra")
}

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
    Write-Profile $repository 'minecraft-1.21.1' '1.21.1' "java_version=21`nloaders=fabric, forge,neoforge"
    Write-Profile $repository 'minecraft-1.18.2' '1.18.2' "java_version=17`nloaders=fabric"
    $libs = Join-Path $repository 'editions/minecraft-1.21.1/forge/build/libs'
    [IO.Directory]::CreateDirectory($libs) | Out-Null
    [IO.File]::WriteAllText((Join-Path $libs 'CodexMinecraftAugment-forge-1.21.1-1.0.jar'), 'fixture')

    # List returns before Java discovery, shadow workspace resolution or any Gradle invocation.
    # Dot sourcing also exposes the same resolution and loader helpers used by a build.
    $json = . (Join-Path $PSScriptRoot '../cma-edition-build.ps1') -RepositoryRoot $repository -List
    $matrix = @($json | ConvertFrom-Json)
    Assert-True (@($matrix).Count -eq 11) 'List must contain a row for every edition/version/loader combination.'
    $forge = @($matrix | Where-Object { $_.minecraftVersion -eq '1.21.1' -and $_.loader -eq 'forge' })
    Assert-True (@($forge).Count -eq 1 -and $forge[0].javaVersion -eq 21 -and $forge[0].jarExists) 'Forge jar presence and Java version must be listed.'
    Assert-True (@($matrix | Where-Object { $_.jarExists }).Count -eq 1) 'Missing jars must be reported as absent.'
    Assert-True (@($matrix | Where-Object { $_.minecraftVersion -eq '26.2' -and $_.javaVersion -eq 25 }).Count -eq 2) 'Legacy profiles must default to Java 25 and two loaders.'

    $profiles = @(Get-CmaEditionProfiles -Root $repository)
    $legacy = Resolve-CmaEditionProfile -Profiles $profiles -Version '26.2'
    Assert-True ($legacy.edition -eq 'minecraft-26.1') '26.2 must resolve to the existing edition.'
    $older = Resolve-CmaEditionProfile -Profiles $profiles -Version '1.18.2'
    Assert-True ($older.javaVersion -eq 17) 'Java 17 profiles must be supported.'
    Assert-True ((@(Get-CmaProfileLoaders -Profile $legacy -RequestedLoader 'all') -join ',') -eq 'fabric,neoforge') 'All must use the profile loader list.'
    $modern = Resolve-CmaEditionProfile -Profiles $profiles -Version '1.21.1'
    Assert-True ((@(Get-CmaProfileLoaders -Profile $modern -RequestedLoader 'forge') -join ',') -eq 'forge') 'A supported single loader must resolve.'
    Assert-Throws { Get-CmaProfileLoaders -Profile $older -RequestedLoader 'forge' } 'not supported'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles $profiles -Version 'missing' } 'Candidates:'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles @() -Version 'missing' } 'found 0'
    Write-Profile $repository 'duplicate' '26.2'
    Assert-Throws { Resolve-CmaEditionProfile -Profiles @(Get-CmaEditionProfiles -Root $repository) -Version '26.2' } 'found 2'
    Write-Profile $repository 'invalid' 'invalid' 'loaders=fabric,unknown'
    Assert-Throws { Get-CmaEditionProfiles -Root $repository } 'Invalid loaders'
} finally {
    if (Test-Path -LiteralPath $repository) { [IO.Directory]::Delete($repository, $true) }
}
Write-Output 'CMA edition build tests passed.'
