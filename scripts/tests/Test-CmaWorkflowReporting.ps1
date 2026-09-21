[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\limitations\CmaWorkflowGap.Common.ps1')
$repository = Get-CmaRepositoryRoot
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\workflow-report-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$savedBase = $env:CMA_CODEX_WORKSPACES_ROOT
$script:checks = 0
function Assert-ReportTest([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
    $script:checks++
}
function Assert-ReportThrows([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-ReportTest $rejected $Message
}
try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    $isolated = Get-CmaShadowWorkspace
    $session = @{sessionId='workflow-test'; agent='regression'; sessionDirectory=(Join-Path (Get-CmaEvidenceRoot) 'work\workflow-test')}
    [IO.Directory]::CreateDirectory($session.sessionDirectory) | Out-Null
    Write-CmaUtf8Text -Path (Get-CmaActiveSessionFile) -Text ($session | ConvertTo-Json)
    Assert-ReportThrows { Assert-CmaWorkflowGapReview } 'Missing review was accepted.'
    Assert-ReportThrows { Assert-CmaWorkflowGapReview -GapReview reported } 'Missing reports were accepted.'
    Assert-ReportThrows { Assert-CmaWorkflowGapReview -GapReview typo } 'Unknown review value was accepted.'
    Assert-ReportTest ((Assert-CmaWorkflowGapReview -GapReview no_gaps).reportIds.Count -eq 0) 'No-gap review failed.'
    Assert-ReportThrows {
        & (Join-Path $repository '.agents\skills\cma-work\scripts\Finish-CmaWork.ps1') -RepositoryRoot $repository -Outcome complete -Summary test
    } 'Finish bypassed the mandatory gap review.'
    Assert-ReportTest (Test-Path -LiteralPath (Get-CmaActiveSessionFile)) 'Rejected finish removed the session.'

    $reporter = Join-Path $repository 'scripts\limitations\Report-CmaWorkflowGap.ps1'
    $arguments = @{
        Task='Verify tooltip'; Phase='in-client'; Expected='Expanded tooltip captured'; Actual='Required visual proof unavailable'
        AttemptedRoutes=@('live schema inspected','capture checked'); CmaVersion='unknown'; UpdateStatus='no_stable_release'
        Category='verification'; WindowsControl='not-used'
    }
    $first = (& $reporter @arguments) | ConvertFrom-Json
    Assert-ReportTest ($first.filed -and $first.private -and (Test-Path -LiteralPath $first.path)) 'Private report was not verified.'
    Assert-ReportTest ($first.path.StartsWith($isolated + [IO.Path]::DirectorySeparatorChar) -and
        -not $first.path.StartsWith($repository + [IO.Path]::DirectorySeparatorChar)) 'Report escaped external shadow storage.'
    $firstHash = (Get-FileHash -LiteralPath $first.path).Hash
    $record = Get-Content -LiteralPath $first.path -Raw | ConvertFrom-Json
    Assert-ReportTest ($record.updateStatus -eq 'no_stable_release' -and $record.windowsControl -eq 'not-used' -and
        $record.upstreamClassification -eq 'not-established') 'Private report incorrectly required stable coverage or Windows input.'
    Assert-ReportTest ((Assert-CmaWorkflowGapReview -GapReview reported).reportIds[0] -eq $first.id) 'Report review lost the ID.'
    Assert-ReportThrows { Assert-CmaWorkflowGapReview -GapReview no_gaps } 'Contradictory no-gap review accepted.'

    $arguments.UpdateStatus='skipped_by_user'; $arguments.WindowsControl='failed'
    $second = (& $reporter @arguments -RelatedReportId $first.id -Workaround 'Continued unrelated safe work') | ConvertFrom-Json
    Assert-ReportTest ($second.id -ne $first.id -and (Get-FileHash -LiteralPath $first.path).Hash -eq $firstHash) 'Follow-up overwrote an earlier report.'
    Assert-ReportTest ((Assert-CmaWorkflowGapReview -GapReview reported).reportIds.Count -eq 2) 'Skipped-check / failed-fallback follow-up was not accepted.'
    $secondText = Get-Content -LiteralPath $second.path -Raw
    Write-CmaUtf8Text -Path $second.path -Text '{broken'
    Assert-ReportThrows { Assert-CmaWorkflowGapReview -GapReview reported } 'Malformed report accepted.'
    Write-CmaUtf8Text -Path $second.path -Text $secondText
    $altered = $secondText | ConvertFrom-Json; $altered.evidenceSession='other-session'
    Write-CmaUtf8Text -Path $second.path -Text ($altered | ConvertTo-Json -Depth 12)
    Assert-ReportThrows { Assert-CmaWorkflowGapReview -GapReview reported } 'Other-session report accepted.'
    Write-CmaUtf8Text -Path $second.path -Text $secondText
    Assert-ReportThrows { & $reporter @arguments -RelatedReportId '../escape' } 'Unsafe related ID accepted.'
    $arguments.Actual='Bearer fake-secret-value'
    Assert-ReportThrows { & $reporter @arguments } 'Obvious credential accepted.'
    $arguments.Actual=' '
    Assert-ReportThrows { & $reporter @arguments } 'Blank required field accepted.'
    Assert-ReportTest ((Assert-CmaWorkflowGapReview -GapReview reported).reportIds.Count -eq 2) 'Rejected input created extra reports.'
    Assert-ReportThrows { Get-CmaWorkflowGapDirectory -Session @{sessionId='../escape'} } 'Unsafe session ID accepted.'
    [ordered]@{valid=$true; checks=$script:checks; fixture=$fixture} | ConvertTo-Json
} finally { $env:CMA_CODEX_WORKSPACES_ROOT = $savedBase }
