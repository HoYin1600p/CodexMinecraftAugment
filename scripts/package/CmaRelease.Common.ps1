Set-StrictMode -Version Latest

function Invoke-CmaGitHubRead {
    param([Parameter(Mandatory=$true)][string]$Endpoint, [switch]$Asset)
    if ($Endpoint -notmatch '^repos/HoYin1600p/CodexMinecraftAugment/(releases(/latest|/assets/[0-9]+)?)(\?per_page=1)?$') {
        throw 'Unsupported package metadata endpoint.'
    }
    if (Get-Command gh -ErrorAction SilentlyContinue) {
        $accept = if ($Asset) { 'application/octet-stream' } else { 'application/vnd.github+json' }
        $payload = & gh api $Endpoint -H "Accept: $accept" 2>$null
        if ($LASTEXITCODE -eq 0) { return (($payload -join "`n") | ConvertFrom-Json) }
    }
    # Anonymous fallback supports public users; credentials are never printed or passed as arguments.
    $headers = @{ 'User-Agent'='CodexMinecraftAugment-Package-Updater'; Accept='application/vnd.github+json' }
    if ($Asset) { $headers.Accept = 'application/octet-stream' }
    return Invoke-RestMethod -Uri ('https://api.github.com/' + $Endpoint) -Headers $headers
}

function Get-CmaStableReleasePackage {
    param([Parameter(Mandatory=$true)][string]$ManifestAsset)
    $endpoint = 'repos/HoYin1600p/CodexMinecraftAugment/releases'
    try { $release = Invoke-CmaGitHubRead -Endpoint ($endpoint + '/latest') }
    catch {
        try { $releases = @(Invoke-CmaGitHubRead -Endpoint ($endpoint + '?per_page=1')) }
        catch { return @{ status='unavailable'; error='Release metadata is inaccessible; check network and GitHub repository access.'; manifest=$null } }
        if (@($releases | Where-Object { -not $_.draft -and -not $_.prerelease }).Count -gt 0) {
            return @{ status='unavailable'; error='A release exists, but the latest stable lookup failed; retry before updating.'; manifest=$null }
        }
        return @{ status='no_stable_release'; error='Repository is accessible, but no published stable release is available.'; manifest=$null }
    }
    $asset = @($release.assets | Where-Object { $_.name -ceq $ManifestAsset }) | Select-Object -First 1
    if ($null -eq $asset) {
        return @{ status='missing_manifest_asset'; error='Latest stable release is missing the package manifest asset.'; manifest=$null }
    }
    if ([string]$release.tag_name -notmatch '^[A-Za-z0-9][A-Za-z0-9._/-]*$') { throw 'Release tag is invalid.' }
    $manifest = Invoke-CmaGitHubRead -Endpoint ($endpoint + '/assets/' + [long]$asset.id) -Asset
    if ($manifest.PSObject.Properties['releaseTag'] -and [string]$manifest.releaseTag -cne [string]$release.tag_name) {
        throw 'Release manifest tag does not match the verified release.'
    }
    $manifest | Add-Member -NotePropertyName releaseTag -NotePropertyValue ([string]$release.tag_name) -Force
    return @{ status='available'; error=''; manifest=$manifest }
}
