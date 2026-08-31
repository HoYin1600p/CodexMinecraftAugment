[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    [switch]$FetchRemote
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
$config = Get-CmaPackageConfig
$state = Get-CmaPackageState
$officialRemote = Test-CmaOfficialRemote -RepositoryRoot $root -Manifest $manifest
$remoteStatus = 'not_checked'
$remoteManifest = $null
$remoteError = ''

if ($FetchRemote) {
    if (-not $officialRemote) {
        $remoteStatus = 'untrusted_remote'
    } else {
        try {
            if ([string]$config.updateChannel -eq 'development') {
                & git -C $root fetch --quiet origin ([string]$manifest.defaultBranch)
                if ($LASTEXITCODE -ne 0) { throw "git fetch failed with exit code $LASTEXITCODE." }
                $remoteJson = & git -C $root show ("origin/" + [string]$manifest.defaultBranch + ':updates/manifest.json')
                if ($LASTEXITCODE -ne 0) { throw 'Remote development manifest is unavailable.' }
                $remoteManifest = ($remoteJson -join "`n") | ConvertFrom-Json
            } else {
                $headers = @{ 'User-Agent' = 'CodexMinecraftAugment-Package-Updater' }
                $release = Invoke-RestMethod -Uri 'https://api.github.com/repos/HoYin1600p/CodexMinecraftAugment/releases/latest' -Headers $headers
                $asset = @($release.assets | Where-Object { $_.name -eq [string]$manifest.releaseManifestAsset }) | Select-Object -First 1
                if ($null -eq $asset) { throw 'Latest stable release does not include the CMA package manifest asset.' }
                $remoteManifest = Invoke-RestMethod -Uri ([string]$asset.browser_download_url) -Headers $headers
                if (-not $remoteManifest.PSObject.Properties['releaseTag']) {
                    $remoteManifest | Add-Member -NotePropertyName releaseTag -NotePropertyValue ([string]$release.tag_name)
                }
            }
            $remoteStatus = if ([int]$remoteManifest.sequence -gt [int]$manifest.sequence) { 'update_available' } else { 'current' }
        } catch {
            $remoteStatus = 'unavailable'
            $remoteError = $_.Exception.Message
        }
    }
}

$skillDestination = Join-Path (Get-CmaUserSkillRoot) ([string]$manifest.skill.name)
$installedSkillHash = ''
if (Test-Path -LiteralPath $skillDestination -PathType Container) {
    $installedSkillHash = Get-CmaTreeFingerprint -Path $skillDestination
}
$newEntries = @(Get-CmaFeedEntries -Path (Join-Path $root ([string]$manifest.feedPath)) -AfterSequence ([int]$state.lastLearnedSequence))

[ordered]@{
    schemaVersion = 1
    repository = $root
    officialRemote = $officialRemote
    packageVersion = [string]$manifest.packageVersion
    sequence = [int]$manifest.sequence
    modVersion = [string]$manifest.mod.version
    skillVersion = [string]$manifest.skill.version
    installedSkillPath = $skillDestination
    installedSkillCurrent = ($installedSkillHash -eq ([string]$manifest.skill.sha256).ToLowerInvariant())
    updateChannel = [string]$config.updateChannel
    jarInstallPolicy = [string]$config.jarInstallPolicy
    configuredInstances = @($config.instances)
    remoteStatus = $remoteStatus
    remoteSequence = if ($null -eq $remoteManifest) { 0 } else { [int]$remoteManifest.sequence }
    remoteError = $remoteError
    newEntries = $newEntries
    onboardingQuestion = if ([string]::IsNullOrWhiteSpace([string]$config.jarInstallPolicy)) { 'When a verified CMA update is available, should Codex install the matching mod JAR automatically when Minecraft is closed, or ask you each time?' } else { '' }
} | ConvertTo-Json -Depth 30
