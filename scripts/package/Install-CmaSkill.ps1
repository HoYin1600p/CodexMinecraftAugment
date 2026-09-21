[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    [string]$DestinationRoot = '',
    [switch]$Force
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
$source = (Resolve-Path (Join-Path $root ([string]$manifest.skill.path))).Path
if ([string]::IsNullOrWhiteSpace($DestinationRoot)) { $DestinationRoot = Get-CmaUserSkillRoot }
$destinationRootFull = [System.IO.Path]::GetFullPath($DestinationRoot).TrimEnd('\', '/')
New-Item -ItemType Directory -Path $destinationRootFull -Force | Out-Null
$destination = Join-Path $destinationRootFull ([string]$manifest.skill.name)
$sourceHash = Get-CmaTreeFingerprint -Path $source
if ($sourceHash -ne ([string]$manifest.skill.sha256).ToLowerInvariant()) {
    throw 'Refusing to install a skill whose fingerprint does not match the package manifest.'
}

if ((Test-Path -LiteralPath $destination -PathType Container) -and -not $Force) {
    $existingHash = Get-CmaTreeFingerprint -Path $destination
    if ($existingHash -eq $sourceHash) {
        [ordered]@{ installed = $false; current = $true; destination = $destination; sha256 = $sourceHash } |
            ConvertTo-Json -Depth 10
        return
    }
}

$stage = Join-Path $destinationRootFull ('.cma-work-stage-' + [Guid]::NewGuid().ToString('N'))
$expectedPrefix = $destinationRootFull + [System.IO.Path]::DirectorySeparatorChar
if (-not ([System.IO.Path]::GetFullPath($stage).StartsWith($expectedPrefix, [StringComparison]::OrdinalIgnoreCase))) {
    throw 'Skill staging path escaped the intended destination root.'
}

. (Join-Path $PSScriptRoot '..\cma-shadow-paths.ps1')
$backup = Join-Path (Get-CmaOperationalDirectory -Name 'package-backups') ('skill-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-' + [Guid]::NewGuid().ToString('N'))
try {
    Copy-Item -LiteralPath $source -Destination $stage -Recurse
    if ((Get-CmaTreeFingerprint -Path $stage) -ne $sourceHash) { throw 'Staged skill fingerprint mismatch.' }
    if (Test-Path -LiteralPath $destination -PathType Container) {
        New-Item -ItemType Directory -Path (Split-Path -Parent $backup) -Force | Out-Null
        Copy-Item -LiteralPath $destination -Destination $backup -Recurse
        $resolvedDestination = [System.IO.Path]::GetFullPath($destination)
        if (-not $resolvedDestination.StartsWith($expectedPrefix, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'Skill destination escaped the intended destination root.'
        }
        Remove-Item -LiteralPath $resolvedDestination -Recurse -Force
    }
    Move-Item -LiteralPath $stage -Destination $destination
} catch {
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force -ErrorAction SilentlyContinue }
    if (-not (Test-Path -LiteralPath $destination) -and (Test-Path -LiteralPath $backup)) {
        Copy-Item -LiteralPath $backup -Destination $destination -Recurse -ErrorAction SilentlyContinue
    }
    throw
}

$state = Get-CmaPackageState
$state.installedSkillVersion = [string]$manifest.skill.version
$state.installedSkillFingerprint = $sourceHash
if ($state.PSObject.Properties.Name -contains 'repositoryRoot') {
    $state.repositoryRoot = $root
} else {
    $state | Add-Member -NotePropertyName repositoryRoot -NotePropertyValue $root
}
Save-CmaPackageState -State $state
[ordered]@{
    installed = $true
    current = $true
    version = [string]$manifest.skill.version
    destination = $destination
    backup = if (Test-Path -LiteralPath $backup) { $backup } else { '' }
    sha256 = $sourceHash
} | ConvertTo-Json -Depth 10
