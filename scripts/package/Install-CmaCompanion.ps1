[CmdletBinding()]
param(
    [string]$ArchivePath = '',
    [string]$ExpectedSha256 = '',
    [switch]$DryRun
)
$ErrorActionPreference='Stop'
if ([System.Environment]::OSVersion.Platform -ne [System.PlatformID]::Win32NT) { throw 'The Minecraft Control companion installer is Windows-only; it depends on Win32 window, process or companion APIs.' }
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
$root=Get-CmaRepositoryRoot
$manifest=Get-CmaPackageManifest -RepositoryRoot $root
$shadow=Get-CmaShadowWorkspace
$companion=if($manifest.PSObject.Properties['companion']){$manifest.companion}else{$null}
$manifestArtifactPath=if($null -ne $companion -and $companion.PSObject.Properties['artifactPath']){[string]$companion.artifactPath}else{''}
$buildHint = 'Build the optional Windows .NET 10 companion locally with scripts/companion/Build-MinecraftControl.ps1 (which prints the archive path and sha256), then pass -ArchivePath <zip> -ExpectedSha256 <sha256>.'
if([string]::IsNullOrWhiteSpace($ArchivePath)){
    if([string]::IsNullOrWhiteSpace($manifestArtifactPath)){
        throw ('Companion archive is not bundled in this checkout (manifest.companion.artifactPath is empty). ' + $buildHint)
    }
    $ArchivePath=Join-Path $root $manifestArtifactPath
}
if(-not (Test-Path -LiteralPath $ArchivePath -PathType Leaf)){
    throw ("Companion archive not found at '$ArchivePath'. Companion build archives under companion/build/ are git-ignored and not bundled in fresh checkouts. " + $buildHint)
}
$archive=Get-Item -LiteralPath $ArchivePath
$hash=(Get-FileHash -LiteralPath $archive.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
$manifestSha256=if($null -ne $companion -and $companion.PSObject.Properties['sha256']){[string]$companion.sha256}else{''}
$availability=if($null -ne $companion -and $companion.PSObject.Properties['availability']){[string]$companion.availability}else{''}
$requiredSha256=''
if(-not [string]::IsNullOrWhiteSpace($manifestSha256)){
    $requiredSha256=$manifestSha256.Trim().ToLowerInvariant()
    if(-not [string]::IsNullOrWhiteSpace($ExpectedSha256) -and $ExpectedSha256.Trim().ToLowerInvariant() -cne $requiredSha256){
        throw 'Provided -ExpectedSha256 does not match the pinned manifest companion sha256.'
    }
} elseif($availability -eq 'build-from-source'){
    if([string]::IsNullOrWhiteSpace($ExpectedSha256) -or $ExpectedSha256.Trim() -notmatch '^[0-9a-fA-F]{64}$'){
        throw ('Companion is build-from-source with no pinned manifest sha256; pass a 64-hex -ExpectedSha256 printed by scripts/companion/Build-MinecraftControl.ps1.')
    }
    $requiredSha256=$ExpectedSha256.Trim().ToLowerInvariant()
}
if([string]::IsNullOrWhiteSpace($requiredSha256) -or $hash -cne $requiredSha256){throw 'Companion archive hash does not match the expected SHA-256.'}
$version=if($null -ne $companion -and $companion.PSObject.Properties['version']){[string]$companion.version}else{''}
$platform=if($null -ne $companion -and $companion.PSObject.Properties['platform']){[string]$companion.platform}else{''}
if($version -notmatch '^\d+\.\d+\.\d+$' -or $platform -ne 'win-x64'){throw 'Unsupported companion package identity.'}
$destination=Join-Path $shadow ('artifacts\minecraft-control\'+$version+'-'+$hash.Substring(0,12))
$ancestor=Split-Path -Parent $destination
while($ancestor){
    if((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)){throw 'Companion destination has a reparse-point ancestor.'}
    $ancestor=Split-Path -Parent $ancestor
}
$executable=Join-Path $destination 'MinecraftControl.exe'
if(Test-Path -LiteralPath $destination){throw 'This immutable package destination already exists; inspect it before reuse. Do not overwrite a running broker.'}
if(-not $DryRun){
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip=[IO.Compression.ZipFile]::OpenRead($archive.FullName)
    try {
        $seen=New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        [long]$total=0
        foreach($entry in $zip.Entries){
            $target=[IO.Path]::GetFullPath((Join-Path $destination $entry.FullName))
            if(-not $target.StartsWith($destination+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase) -or $entry.FullName.Contains('..') -or $entry.FullName.Contains(':')){throw 'Unsafe archive path.'}
            if($entry.Length -gt 536870912){throw 'Oversized archive entry.'}
            $total+=$entry.Length
            if($total -gt 2147483648 -or -not $seen.Add($target)){throw 'Oversized archive or duplicate destination.'}
        }
    } finally {$zip.Dispose()}
    [IO.Compression.ZipFile]::ExtractToDirectory($archive.FullName,$destination)
    if(-not (Test-Path -LiteralPath $executable -PathType Leaf)){throw 'Companion archive has no executable.'}
}
[ordered]@{
    installed=(-not $DryRun);executable=$executable;sha256=$hash;signed=$false;mcpConfigurationChanged=$false
    mcpCommand=$executable;mcpArguments=@('mcp','--shadow',$shadow)
    note='MCP registration needs separate user authorization. Existing adapters must finish before switching companion builds.'
}|ConvertTo-Json -Depth 10
