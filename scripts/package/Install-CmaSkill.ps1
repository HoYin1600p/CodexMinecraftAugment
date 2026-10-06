[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    # Codex user skills root (default %USERPROFILE%\.agents\skills or CMA_USER_SKILLS_ROOT).
    [string]$DestinationRoot = '',
    # Claude Code user skills root (default %USERPROFILE%\.claude\skills or CMA_CLAUDE_SKILLS_ROOT).
    [string]$ClaudeDestinationRoot = '',
    # Which user copy to install. 'codex' (default) keeps the historical behaviour.
    [ValidateSet('codex', 'claude', 'all')]
    [string]$Agent = 'codex',
    [switch]$Force,
    # Verify and report what would happen; write nothing (no copy, backup, state, or directories).
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
. (Join-Path $PSScriptRoot '..\cma-shadow-paths.ps1')

function Install-CmaSkillCopy {
    param(
        [Parameter(Mandatory = $true)][string]$AgentName,
        [Parameter(Mandatory = $true)]$SkillEntry,
        [Parameter(Mandatory = $true)][string]$DestinationRootPath
    )
    $source = (Resolve-Path (Join-Path $root ([string]$SkillEntry.path))).Path
    $destinationRootFull = [System.IO.Path]::GetFullPath($DestinationRootPath).TrimEnd('\', '/')
    $destination = Join-Path $destinationRootFull ([string]$SkillEntry.name)
    $sourceHash = Get-CmaTreeFingerprint -Path $source
    if ($sourceHash -ne ([string]$SkillEntry.sha256).ToLowerInvariant()) {
        throw "Refusing to install a $AgentName skill whose fingerprint does not match the package manifest."
    }

    $destinationExists = Test-Path -LiteralPath $destination -PathType Container
    if ($destinationExists -and -not $Force) {
        $existingHash = Get-CmaTreeFingerprint -Path $destination
        if ($existingHash -eq $sourceHash) {
            return [ordered]@{ agent = $AgentName; installed = $false; current = $true; dryRun = [bool]$DryRun; destination = $destination; sha256 = $sourceHash }
        }
    }
    if ($DryRun) {
        return [ordered]@{
            agent = $AgentName; installed = $false; current = $false; dryRun = $true
            wouldInstall = $true; wouldReplaceExisting = $destinationExists
            version = [string]$SkillEntry.version; destination = $destination; sha256 = $sourceHash
        }
    }

    New-Item -ItemType Directory -Path $destinationRootFull -Force | Out-Null
    $stage = Join-Path $destinationRootFull ('.cma-work-stage-' + [Guid]::NewGuid().ToString('N'))
    $expectedPrefix = $destinationRootFull + [System.IO.Path]::DirectorySeparatorChar
    if (-not ([System.IO.Path]::GetFullPath($stage).StartsWith($expectedPrefix, [StringComparison]::OrdinalIgnoreCase))) {
        throw 'Skill staging path escaped the intended destination root.'
    }
    $backupPrefix = if ($AgentName -eq 'codex') { 'skill-' } else { $AgentName + '-skill-' }
    $backup = Join-Path (Get-CmaOperationalDirectory -Name 'package-backups') ($backupPrefix + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-' + [Guid]::NewGuid().ToString('N'))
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
    return [ordered]@{
        agent = $AgentName
        installed = $true
        current = $true
        version = [string]$SkillEntry.version
        destination = $destination
        backup = if (Test-Path -LiteralPath $backup) { $backup } else { '' }
        sha256 = $sourceHash
    }
}

$wantCodex = $Agent -in 'codex', 'all'
$wantClaude = $Agent -in 'claude', 'all'
if ($wantClaude -and -not (Test-CmaClaudeSkillBound -Manifest $manifest)) {
    throw 'The package manifest does not bind a Claude skill (claudeSkill); cannot install it.'
}

$codexResult = $null
$claudeResult = $null
if ($wantCodex) {
    if ([string]::IsNullOrWhiteSpace($DestinationRoot)) { $DestinationRoot = Get-CmaUserSkillRoot }
    $codexResult = Install-CmaSkillCopy -AgentName 'codex' -SkillEntry $manifest.skill -DestinationRootPath $DestinationRoot
}
if ($wantClaude) {
    if ([string]::IsNullOrWhiteSpace($ClaudeDestinationRoot)) { $ClaudeDestinationRoot = Get-CmaClaudeSkillRoot }
    $claudeResult = Install-CmaSkillCopy -AgentName 'claude' -SkillEntry $manifest.claudeSkill -DestinationRootPath $ClaudeDestinationRoot
}

if (-not $DryRun) {
    $state = Get-CmaPackageState
    function Set-StateValue($Name, $Value) {
        if ($state.PSObject.Properties.Name -contains $Name) { $state.$Name = $Value }
        else { $state | Add-Member -NotePropertyName $Name -NotePropertyValue $Value }
    }
    if ($null -ne $codexResult) {
        Set-StateValue 'installedSkillVersion' ([string]$manifest.skill.version)
        Set-StateValue 'installedSkillFingerprint' ([string]$codexResult.sha256)
    }
    if ($null -ne $claudeResult) {
        Set-StateValue 'installedClaudeSkillVersion' ([string]$manifest.claudeSkill.version)
        Set-StateValue 'installedClaudeSkillFingerprint' ([string]$claudeResult.sha256)
    }
    Set-StateValue 'repositoryRoot' $root
    Save-CmaPackageState -State $state
}

# Codex-only keeps the historical output shape (agent field added); claude-only emits the
# Claude result; 'all' emits the Codex fields at top level plus a 'claude' sub-object.
if ($Agent -eq 'claude') { $claudeResult | ConvertTo-Json -Depth 10; return }
if ($Agent -eq 'codex') { $codexResult | ConvertTo-Json -Depth 10; return }
$codexResult['claude'] = $claudeResult
$codexResult['agent'] = 'all'
$codexResult | ConvertTo-Json -Depth 10
