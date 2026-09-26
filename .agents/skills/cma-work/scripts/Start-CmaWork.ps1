[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$Agent,
    [Parameter(Mandatory = $true)]
    [string]$Purpose,
    [string]$RepositoryRoot = '',
    [switch]$SkipUpdateCheck,
    [switch]$ResolveRepositoryOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Test-CmaRepositoryRoot {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    return (Test-Path -LiteralPath (Join-Path $Path 'updates\manifest.json') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $Path 'scripts\agent\Start-CmaAgentSession.ps1') -PathType Leaf)
}

function Find-CmaRepositoryAncestor {
    param([string]$StartPath)
    if ([string]::IsNullOrWhiteSpace($StartPath)) { return '' }
    $candidate = [System.IO.DirectoryInfo]::new([System.IO.Path]::GetFullPath($StartPath))
    while ($null -ne $candidate) {
        if (Test-CmaRepositoryRoot -Path $candidate.FullName) { return $candidate.FullName }
        $candidate = $candidate.Parent
    }
    return ''
}

if (-not [string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = (Resolve-Path $RepositoryRoot).Path
} else {
    $RepositoryRoot = Find-CmaRepositoryAncestor -StartPath (Get-Location).Path
    if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
        $bundledCandidate = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\..'))
        if (Test-CmaRepositoryRoot -Path $bundledCandidate) { $RepositoryRoot = $bundledCandidate }
    }
    if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
        $stateBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
            $env:LOCALAPPDATA
        } elseif (-not [string]::IsNullOrWhiteSpace($env:XDG_STATE_HOME)) {
            $env:XDG_STATE_HOME
        } else {
            Join-Path ([Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)) '.local\state'
        }
        $statePath = Join-Path $stateBase 'CodexMinecraftAugment\package\state.json'
        if (Test-Path -LiteralPath $statePath -PathType Leaf) {
            $savedRoot = [string]((Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json).repositoryRoot)
            if (Test-CmaRepositoryRoot -Path $savedRoot) { $RepositoryRoot = [System.IO.Path]::GetFullPath($savedRoot) }
        }
    }
    if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
        throw 'Cannot locate the CMA repository. Open the repository as the project or pass -RepositoryRoot.'
    }
}

if ($ResolveRepositoryOnly) {
    $RepositoryRoot
    return
}

$agentRoot = Join-Path $RepositoryRoot 'scripts\agent'
. (Join-Path $agentRoot 'AgentLog.Common.ps1')
$activeSession = Get-CmaActiveSessionFile
if (-not (Test-Path -LiteralPath $activeSession -PathType Leaf)) {
    & (Join-Path $agentRoot 'Start-CmaAgentSession.ps1') -Agent $Agent -Purpose $Purpose
} else {
    # One active session per shadow workspace: never log into another agent's session (Codex vs Claude Code).
    $active = Get-Content -LiteralPath $activeSession -Raw | ConvertFrom-Json
    if (-not [string]::Equals([string]$active.agent, $Agent, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Another agent's CMA evidence session is active ($([string]$active.agent): $([string]$active.sessionId)). Wait until it finishes; do not reuse it."
    }
}

$wrapper = Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1'
if ($SkipUpdateCheck) {
    $command = ".\scripts\agent\Write-CmaAgentEvent.ps1 -Type note -Message 'User explicitly skipped the CMA package update check for this task.' -Reference 'Current user request' -Details 'No remote manifest/feed check, repository update, skill synchronization, or JAR replacement was attempted.'"
} else {
    $escapedRoot = $RepositoryRoot.Replace("'", "''")
    $command = ".\scripts\package\Update-CmaPackage.ps1 -Operation auto -RepositoryRoot '$escapedRoot'"
}
& $wrapper -Command $command -WorkingDirectory $RepositoryRoot
& $wrapper -Command '.\scripts\history\Sync-CmaLocalAuditHistory.ps1' -WorkingDirectory $RepositoryRoot
& $wrapper -Command 'git status --short --branch' -WorkingDirectory $RepositoryRoot
& $wrapper -Command '.\scripts\agent\Get-CmaAgentSession.ps1' -WorkingDirectory $RepositoryRoot
