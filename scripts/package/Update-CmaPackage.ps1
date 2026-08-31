[CmdletBinding()]
param(
    [ValidateSet('check', 'apply', 'auto')]
    [string]$Operation = 'check',
    [string]$RepositoryRoot = '',
    [switch]$ApproveJarInstall,
    [switch]$NoFetch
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
        $headers = @{ 'User-Agent' = 'CodexMinecraftAugment-Package-Updater' }
        $release = Invoke-RestMethod -Uri 'https://api.github.com/repos/HoYin1600p/CodexMinecraftAugment/releases/latest' -Headers $headers
        & git -C $root fetch --quiet origin tag ([string]$release.tag_name)
        if ($LASTEXITCODE -ne 0) { throw 'Failed to fetch the latest stable CMA tag.' }
        & git -C $root merge --ff-only ([string]$release.tag_name)
    }
    if ($LASTEXITCODE -ne 0) { throw 'CMA repository update did not fast-forward cleanly.' }
    $manifest = Get-CmaPackageManifest -RepositoryRoot $root
}

$validation = (& (Join-Path $PSScriptRoot 'Test-CmaPackage.ps1') -RepositoryRoot $root) | ConvertFrom-Json
$skill = (& (Join-Path $PSScriptRoot 'Install-CmaSkill.ps1') -RepositoryRoot $root) | ConvertFrom-Json
$config = Get-CmaPackageConfig
$jarResults = @()
$installJars = ([string]$config.jarInstallPolicy -eq 'automatic') -or $ApproveJarInstall
if ($installJars) {
    foreach ($instance in @($config.instances)) {
        try {
            $arguments = @{ InstanceName = [string]$instance.name; RepositoryRoot = $root }
            if (-not [string]::IsNullOrWhiteSpace([string]$instance.prismRoot)) { $arguments.PrismRoot = [string]$instance.prismRoot }
            $jarResults += ((& (Join-Path $PSScriptRoot 'Install-CmaJar.ps1') @arguments) | ConvertFrom-Json)
        } catch {
            $jarResults += [pscustomobject]@{ installed = $false; current = $false; instance = [string]$instance.name; pending = $true; reason = $_.Exception.Message }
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
