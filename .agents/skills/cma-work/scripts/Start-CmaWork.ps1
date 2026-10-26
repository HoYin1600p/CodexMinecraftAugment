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

. (Join-Path $PSScriptRoot 'CmaSkillCommon.ps1')
$RepositoryRoot = Get-CmaCheckoutRoot -Explicit $RepositoryRoot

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
    # Validate ownership before reusing this context's session.
    $active = Get-CmaActiveSession
    if (-not [string]::Equals([string]$active.agent, $Agent, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Another agent's CMA evidence session is active ($([string]$active.agent): $([string]$active.sessionId)). Wait until it finishes; do not reuse it."
    }
}

$wrapper = Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1'
if ($SkipUpdateCheck) {
    $command = ".\scripts\agent\Write-CmaAgentEvent.ps1 -Type note -Message 'User explicitly skipped the CMA package update check for this task.' -Reference 'Current user request' -Details 'No remote manifest/feed check, repository update, skill synchronization, or JAR replacement was attempted.'"
} else {
    $escapedRoot = $RepositoryRoot.Replace("'", "''")
    $command = ".\scripts\package\Update-CmaPackage.ps1 -Operation auto -SkillAgent codex -RepositoryRoot '$escapedRoot'"
}
& $wrapper -Command $command -WorkingDirectory $RepositoryRoot
& $wrapper -Command '.\scripts\history\Sync-CmaLocalAuditHistory.ps1' -WorkingDirectory $RepositoryRoot
& $wrapper -Command 'git status --short --branch' -WorkingDirectory $RepositoryRoot
& $wrapper -Command '.\scripts\agent\Get-CmaAgentSession.ps1' -WorkingDirectory $RepositoryRoot
