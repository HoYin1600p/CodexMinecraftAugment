[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
. (Join-Path $root 'scripts/package/CmaRelease.Common.ps1')
. (Join-Path $root 'scripts/limitations/CmaGapPrivacy.Common.ps1')
. (Join-Path $root 'scripts/cma-shadow-paths.ps1')
function Assert-Result([bool]$Condition, [string]$Message) { if (-not $Condition) { throw $Message } }

$script:releaseCase = 'stable'
function Invoke-CmaGitHubRead {
    param([string]$Endpoint, [switch]$Asset)
    if ($script:releaseCase -eq 'inaccessible') { throw 'inaccessible' }
    if ($Endpoint.EndsWith('?per_page=1')) {
        if ($script:releaseCase -eq 'latest-failed') { return @([pscustomobject]@{draft=$false; prerelease=$false}) }
        return @()
    }
    if ($script:releaseCase -eq 'latest-failed') { throw 'latest unavailable' }
    if ($script:releaseCase -eq 'no-stable') { throw 'no stable' }
    if ($Asset) { return [pscustomobject]@{ sequence=7; mod=@{sha256='hash'} } }
    $assets = if ($script:releaseCase -eq 'missing-asset') { @() } else { @([pscustomobject]@{ name='cma-package-manifest.json'; id=42 }) }
    return [pscustomobject]@{ tag_name='v0.18.0'; assets=$assets }
}
$stable = Get-CmaStableReleasePackage -ManifestAsset 'cma-package-manifest.json'
Assert-Result ($stable.status -eq 'available' -and $stable.manifest.releaseTag -eq 'v0.18.0') 'Stable manifest/tag resolution failed.'
$script:releaseCase = 'no-stable'
Assert-Result ((Get-CmaStableReleasePackage -ManifestAsset 'cma-package-manifest.json').status -eq 'no_stable_release') 'Missing stable release is not distinguished.'
$script:releaseCase = 'inaccessible'
Assert-Result ((Get-CmaStableReleasePackage -ManifestAsset 'cma-package-manifest.json').status -eq 'unavailable') 'Inaccessible repository was confused with no stable release.'
$script:releaseCase = 'missing-asset'
Assert-Result ((Get-CmaStableReleasePackage -ManifestAsset 'cma-package-manifest.json').status -eq 'missing_manifest_asset') 'Missing release asset is not distinguished.'
$script:releaseCase = 'latest-failed'
Assert-Result ((Get-CmaStableReleasePackage -ManifestAsset 'cma-package-manifest.json').status -eq 'unavailable') 'Transient stable lookup failure was reported as no stable release.'

$sanitized = ConvertTo-CmaPublicGapText -Text "Opened C:\Users\PrivateAccount\secret.txt`nBearer super-private-value`npassword=hidden"
Assert-Result (-not $sanitized.Contains('PrivateAccount') -and -not $sanitized.Contains('super-private-value') -and -not $sanitized.Contains('hidden')) 'Gap sanitizer leaked private data.'
$rejected = $false
try { ConvertTo-CmaPublicGapText -Text 'Attached .cma-local-history/audit.jsonl' | Out-Null } catch { $rejected=$true }
Assert-Result $rejected 'Private evidence reference was accepted.'
$operational = Get-CmaOperationalDirectory -Name 'audit-tests'
Assert-Result (-not $operational.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) 'Default operational output is still repository-local.'

$fixture = Join-Path ([IO.Path]::GetTempPath()) ('cma-privacy-regression-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
& git -C $fixture init --quiet
[IO.File]::WriteAllText((Join-Path $fixture '.gitignore'), ".cma-local-history/`n")
$null = & (Join-Path $root 'scripts/history/Test-CmaPrivatePaths.ps1') -RepositoryRoot $fixture
[IO.Directory]::CreateDirectory((Join-Path $fixture '.cma-local-history')) | Out-Null
[IO.File]::WriteAllText((Join-Path $fixture '.cma-local-history/audit.jsonl'), '{}')
& git -C $fixture add -f -- .cma-local-history/audit.jsonl
$rejected = $false
try { & (Join-Path $root 'scripts/history/Test-CmaPrivatePaths.ps1') -RepositoryRoot $fixture | Out-Null } catch { $rejected=$true }
Assert-Result $rejected 'Force-staged private audit was not blocked.'
# Retain this isolated diagnostic fixture in the external task temp directory.
[pscustomobject]@{ valid=$true; stableReleaseCases=5; privacyCases=3; fixture=$fixture } | ConvertTo-Json
