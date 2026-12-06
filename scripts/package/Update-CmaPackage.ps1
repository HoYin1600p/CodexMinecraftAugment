[CmdletBinding()]
param(
    [ValidateSet('check', 'apply', 'auto')]
    [string]$Operation = 'check',
    [string]$RepositoryRoot = '',
    [switch]$ApproveJarInstall,
    [switch]$NoFetch,
    # Which managed user skill copies to refresh. 'all' keeps the Codex and Claude Code copies current.
    [ValidateSet('codex', 'claude', 'all')]
    [string]$SkillAgent = 'all',
    [switch]$AllowNonOfficialRemote
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
$statusScript = Join-Path $PSScriptRoot 'Get-CmaPackageStatus.ps1'
$statusArgs = @{ RepositoryRoot = $root }
if (-not $NoFetch) { $statusArgs.FetchRemote = $true }
$status = (& $statusScript @statusArgs) | ConvertFrom-Json

if ($Operation -eq 'check') {
    $status | ConvertTo-Json -Depth 30
    return
}

if ($status.remoteStatus -eq 'update_available') {
    $dirty = @(& git -C $root status --porcelain)
    if ($dirty.Count -gt 0) { throw 'Refusing to update a dirty CMA checkout.' }
    $config = Get-CmaPackageConfig
    if ([string]$config.updateChannel -eq 'development') {
        & git -C $root merge --ff-only ("origin/" + [string]$manifest.defaultBranch)
    } else {
        $tag = [string]$status.remoteReleaseTag
        if ($tag -notmatch '^[A-Za-z0-9][A-Za-z0-9._/-]*$') { throw 'Checked stable release tag is missing or invalid.' }
        & git -C $root fetch --quiet origin ('refs/tags/' + $tag + ':refs/tags/' + $tag)
        if ($LASTEXITCODE -ne 0) { throw 'Failed to fetch the latest stable CMA tag.' }
        $candidateJson = & git -C $root show ('refs/tags/' + $tag + ':updates/manifest.json')
        if ($LASTEXITCODE -ne 0) { throw 'Checked stable release has no tracked package manifest.' }
        $candidate = ($candidateJson -join "`n") | ConvertFrom-Json
        if ([int]$candidate.sequence -ne [int]$status.remoteSequence -or [string]$candidate.mod.sha256 -cne [string]$status.remoteModSha256) {
            throw 'Fetched stable tag does not match the checked release manifest.'
        }
        & git -C $root merge --ff-only ('refs/tags/' + $tag)
    }
    if ($LASTEXITCODE -ne 0) { throw 'CMA repository update did not fast-forward cleanly.' }
    $manifest = Get-CmaPackageManifest -RepositoryRoot $root
}

$verifyArgs = @{ RepositoryRoot = $root }
if ($AllowNonOfficialRemote) { $verifyArgs.AllowNonOfficialRemote = $true }
$validation = (& (Join-Path $PSScriptRoot 'Test-CmaPackage.ps1') @verifyArgs) | ConvertFrom-Json
# Verified refresh of the managed user skill copies; each is replaced only when its fingerprint differs
# from the manifest (backup first), exactly as the Codex copy always was. A manifest without a Claude
# skill binding (older package) refreshes only the Codex copy.
$installAgent = if ($SkillAgent -ne 'codex' -and -not (Test-CmaClaudeSkillBound -Manifest $manifest)) { 'codex' } else { $SkillAgent }
$skill = (& (Join-Path $PSScriptRoot 'Install-CmaSkill.ps1') -RepositoryRoot $root -Agent $installAgent) | ConvertFrom-Json
$config = Get-CmaPackageConfig
$jarResults = @()
$installJars = ([string]$config.jarInstallPolicy -eq 'automatic') -or $ApproveJarInstall
if ($installJars) {
    foreach ($instance in @($config.instances)) {
        try {
            $arguments = @{ InstanceName = [string]$instance.name; RepositoryRoot = $root }
            if (-not [string]::IsNullOrWhiteSpace([string]$instance.prismRoot)) { $arguments.PrismRoot = [string]$instance.prismRoot }
            # Install-CmaJar.ps1 picks the manifest edition that matches the instance's Minecraft version and loader and
            # reports {instance, minecraftVersion, loader, jar, result}. An instance with no matching build comes back as
            # result 'skipped' with a reason; it neither fails the update nor stays pending.
            $jarResults += ((& (Join-Path $PSScriptRoot 'Install-CmaJar.ps1') @arguments) | ConvertFrom-Json)
        } catch {
            $jarResults += [pscustomobject]@{ installed = $false; current = $false; result = 'failed'; instance = [string]$instance.name; pending = $true; reason = $_.Exception.Message }
        }
    }
}

$state = Get-CmaPackageState
$newEntries = @(Get-CmaFeedEntries -Path (Join-Path $root ([string]$manifest.feedPath)) -AfterSequence ([int]$state.lastLearnedSequence))
$state.lastLearnedSequence = [int]$manifest.sequence
$hasPendingJar = @($jarResults | Where-Object {
        $_.PSObject.Properties.Name -contains 'pending' -and $_.pending
    }).Count -gt 0
$state.pendingPackageSequence = if ($hasPendingJar) { [int]$manifest.sequence } else { 0 }
Save-CmaPackageState -State $state

[ordered]@{
    schemaVersion = 1
    operation = $Operation
    package = $validation
    skill = $skill
    jarInstallPolicy = [string]$config.jarInstallPolicy
    jarInstallPendingApproval = ([string]$config.jarInstallPolicy -eq 'ask' -and -not $ApproveJarInstall -and @($config.instances).Count -gt 0)
    onboardingQuestion = if ([string]::IsNullOrWhiteSpace([string]$config.jarInstallPolicy)) { 'When a verified CMA update is available, should Codex install the matching mod JAR automatically when Minecraft is closed, or ask you each time?' } else { '' }
    jarResults = $jarResults
    learnedEntries = $newEntries
    remoteStatus = [string]$status.remoteStatus
    remoteError = [string]$status.remoteError
} | ConvertTo-Json -Depth 40
