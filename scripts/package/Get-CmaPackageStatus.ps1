[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    [switch]$FetchRemote
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot 'CmaRelease.Common.ps1')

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
                $releasePackage = Get-CmaStableReleasePackage -ManifestAsset ([string]$manifest.releaseManifestAsset)
                $remoteManifest = $releasePackage.manifest
                $remoteStatus = $releasePackage.status
                $remoteError = $releasePackage.error
            }
            if ($null -ne $remoteManifest) {
                $remoteStatus = if ([int]$remoteManifest.sequence -gt [int]$manifest.sequence) { 'update_available' } else { 'current' }
            }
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
$claudeBound = Test-CmaClaudeSkillBound -Manifest $manifest
$claudeSkillDestination = if ($claudeBound) { Join-Path (Get-CmaClaudeSkillRoot) ([string]$manifest.claudeSkill.name) } else { '' }
$installedClaudeSkillHash = ''
if ($claudeBound -and (Test-Path -LiteralPath $claudeSkillDestination -PathType Container)) {
    $installedClaudeSkillHash = Get-CmaTreeFingerprint -Path $claudeSkillDestination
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
    claudeSkillVersion = if ($claudeBound) { [string]$manifest.claudeSkill.version } else { '' }
    installedClaudeSkillPath = $claudeSkillDestination
    installedClaudeSkillCurrent = ($claudeBound -and $installedClaudeSkillHash -eq ([string]$manifest.claudeSkill.sha256).ToLowerInvariant())
    updateChannel = [string]$config.updateChannel
    jarInstallPolicy = [string]$config.jarInstallPolicy
    configuredInstances = @($config.instances)
    remoteStatus = $remoteStatus
    remoteSequence = if ($null -eq $remoteManifest) { 0 } else { [int]$remoteManifest.sequence }
    remoteError = $remoteError
    remoteReleaseTag = if ($null -ne $remoteManifest -and $remoteManifest.PSObject.Properties['releaseTag']) { [string]$remoteManifest.releaseTag } else { '' }
    remoteModSha256 = if ($null -ne $remoteManifest) { [string]$remoteManifest.mod.sha256 } else { '' }
    newEntries = $newEntries
    onboardingQuestion = if ([string]::IsNullOrWhiteSpace([string]$config.jarInstallPolicy)) { 'When a verified CMA update is available, should Codex install the matching mod JAR automatically when Minecraft is closed, or ask you each time?' } else { '' }
} | ConvertTo-Json -Depth 30
