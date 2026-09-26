[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('complete', 'partial', 'blocked')]
    [string]$Outcome,
    [Parameter(Mandatory = $true)]
    [string]$Summary,
    [string]$RepositoryRoot = '',
    [string]$GapReview = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
} else {
    $RepositoryRoot = (Resolve-Path $RepositoryRoot).Path
}

. (Join-Path $RepositoryRoot 'scripts\limitations\CmaWorkflowGap.Common.ps1')
$review = Assert-CmaWorkflowGapReview -GapReview $GapReview
Write-CmaAgentEventInternal -Type 'finding' -Message 'Completed mandatory CMA workflow-gap review' -Data @{
    review=$review.review; reportIds=$review.reportIds
}

& (Join-Path $RepositoryRoot 'scripts\agent\Invoke-CmaLoggedCommand.ps1') `
    -Command '.\scripts\history\Sync-CmaLocalAuditHistory.ps1' `
    -WorkingDirectory $RepositoryRoot
& (Join-Path $RepositoryRoot 'scripts\agent\Close-CmaAgentSession.ps1') -Outcome $Outcome -Summary $Summary
