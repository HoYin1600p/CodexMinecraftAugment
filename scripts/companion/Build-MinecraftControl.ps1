[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$DotnetPath,[switch]$SkipTests)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
$repo=Get-CmaRepositoryRoot
$shadow=Get-CmaShadowWorkspace
$env:DOTNET_CLI_HOME=Join-Path $shadow 'temp\dotnet-home'
$env:NUGET_PACKAGES=Join-Path $shadow 'temp\nuget'
$env:DOTNET_CLI_TELEMETRY_OPTOUT='1'
$env:DOTNET_SKIP_FIRST_TIME_EXPERIENCE='1'
$env:DOTNET_GENERATE_ASPNET_CERTIFICATE='false'
foreach($path in @($env:DOTNET_CLI_HOME,$env:NUGET_PACKAGES)){New-Item -ItemType Directory -Force -Path $path | Out-Null}
if(-not $SkipTests) {
    & $DotnetPath run --project (Join-Path $repo 'companion\MinecraftControl.Tests') -c Release -- (Join-Path $shadow 'temp')
    if($LASTEXITCODE -ne 0){throw 'Companion contract checks failed.'}
}
$output=Join-Path $repo 'companion\build\win-x64'
# Keep PublishDir relative: MSBuild item transforms misparse apostrophes in absolute output paths.
& $DotnetPath publish (Join-Path $repo 'companion\MinecraftControl\MinecraftControl.csproj') -c Release -r win-x64 --self-contained true '-p:PublishDir=../build/win-x64/' -p:PublishSingleFile=false
if($LASTEXITCODE -ne 0){throw 'Companion publish failed.'}
Copy-Item -LiteralPath (Join-Path $repo 'LICENSE') -Destination (Join-Path $output 'CMA-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $repo 'companion\THIRD_PARTY_NOTICES.md') -Destination $output
$licenses=Join-Path $output 'licenses'
New-Item -ItemType Directory -Force -Path $licenses | Out-Null
Copy-Item -Path (Join-Path $repo 'companion\licenses\*') -Destination $licenses
# Retain the actual restored packages' notices, including runtime packs that do
# not copy their redistribution terms into the normal publish directory.
$assets=Get-Content -LiteralPath (Join-Path $repo 'companion\MinecraftControl\obj\project.assets.json') -Raw | ConvertFrom-Json
foreach($library in $assets.libraries.PSObject.Properties){
    if($library.Value.type -ne 'package'){continue}
    $package=Join-Path $env:NUGET_PACKAGES $library.Value.path
    foreach($notice in Get-ChildItem -LiteralPath $package -File | Where-Object {$_.Name -match '(?i)license|notice'}){
        Copy-Item -LiteralPath $notice.FullName -Destination (Join-Path $licenses (($library.Name -replace '/','-')+'-'+$notice.Name))
    }
}
$version=([xml](Get-Content -LiteralPath (Join-Path $repo 'companion\MinecraftControl\MinecraftControl.csproj') -Raw)).Project.PropertyGroup.Version
$archive=Join-Path $repo ('companion\build\MinecraftControl-'+$version+'-win-x64.zip')
Compress-Archive -Path (Join-Path $output '*') -DestinationPath $archive -Force
[ordered]@{version=$version;platform='win-x64';archive=$archive;sha256=(Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant();signed=$false} | ConvertTo-Json
