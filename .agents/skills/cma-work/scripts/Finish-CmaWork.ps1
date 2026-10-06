[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('complete', 'partial', 'blocked')]
    [string]$Outcome,
    [Parameter(Mandatory = $true)]
    [string]$Summary,
    [string]$RepositoryRoot = '',
    [string]$GapReview = '',
    [string]$ClientDisposition = '',
    [string]$ClientNote = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    # Same resolver as startup: from the managed install (~/.agents/skills/cma-work) the bundled relative path
    # points at the user profile, not the repository.
    $RepositoryRoot = & (Join-Path $PSScriptRoot 'Start-CmaWork.ps1') -Agent 'finish' -Purpose 'resolve repository' -ResolveRepositoryOnly
} else {
    $RepositoryRoot = (Resolve-Path $RepositoryRoot).Path
}

. (Join-Path $RepositoryRoot 'scripts\limitations\CmaWorkflowGap.Common.ps1')
. (Join-Path $RepositoryRoot 'scripts\agent\CmaClientDisposition.Common.ps1')
$clients = Assert-CmaClientDisposition -ClientDisposition $ClientDisposition -ClientNote $ClientNote -Session (Get-CmaActiveSession)
$review = Assert-CmaWorkflowGapReview -GapReview $GapReview
Write-CmaAgentEventInternal -Type 'finding' -Message 'Completed mandatory CMA workflow-gap review' -Data @{
    review=$review.review; reportIds=$review.reportIds
}
Write-CmaAgentEventInternal -Type 'finding' -Message 'Completed mandatory Minecraft client disposition check' -Data $clients

& (Join-Path $RepositoryRoot 'scripts\agent\Invoke-CmaLoggedCommand.ps1') `
    -Command '.\scripts\history\Sync-CmaLocalAuditHistory.ps1' `
    -WorkingDirectory $RepositoryRoot
& (Join-Path $RepositoryRoot 'scripts\agent\Close-CmaAgentSession.ps1') -Outcome $Outcome -Summary $Summary
