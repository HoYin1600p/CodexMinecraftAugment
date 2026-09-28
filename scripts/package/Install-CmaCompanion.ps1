[CmdletBinding()]
param([string]$ArchivePath='',[switch]$DryRun)
$ErrorActionPreference='Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'The Minecraft Control companion installer is Windows-only; it depends on Win32 window, process or companion APIs.' }
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
$root=Get-CmaRepositoryRoot
$manifest=Get-CmaPackageManifest -RepositoryRoot $root
$shadow=Get-CmaShadowWorkspace
if(-not $ArchivePath){$ArchivePath=Join-Path $root $manifest.companion.artifactPath}
$archive=Get-Item -LiteralPath $ArchivePath
$hash=(Get-FileHash -LiteralPath $archive.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
if($hash -cne $manifest.companion.sha256){throw 'Companion archive hash does not match the package manifest.'}
$version=[string]$manifest.companion.version
if($version -notmatch '^\d+\.\d+\.\d+$' -or $manifest.companion.platform -ne 'win-x64'){throw 'Unsupported companion package identity.'}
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
