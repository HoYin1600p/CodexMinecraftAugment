. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')

function Get-CmaWorkflowGapDirectory {
    param([Parameter(Mandatory=$true)]$Session)
    if ([string]$Session.sessionId -notmatch '^[A-Za-z0-9._-]+$') { throw 'Invalid evidence session ID.' }
    $shadow = Get-CmaShadowWorkspace
    $directory = Join-Path $shadow ('logs\workflow-gaps\' + $Session.sessionId)
    for ($path = $directory; $path -ne $shadow; $path = Split-Path -Parent $path) {
        if ((Test-Path -LiteralPath $path) -and ((Get-Item -LiteralPath $path -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Private workflow report paths must not be symlinks or junctions.'
        }
    }
    return $directory
}

function Get-CmaSessionWorkflowReports {
    param([Parameter(Mandatory=$true)]$Session)
    $directory = Get-CmaWorkflowGapDirectory -Session $Session
    if (-not (Test-Path -LiteralPath $directory)) { return }
    foreach ($file in Get-ChildItem -LiteralPath $directory -File -Filter '*.json') {
        if (($file.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $file.Length -gt 131072) {
            throw 'Unsafe or oversized private workflow report.'
        }
        $record = Get-Content -LiteralPath $file.FullName -Raw | ConvertFrom-Json
        $parsedId = [Guid]::Empty
        if (-not [Guid]::TryParse([string]$record.id, [ref]$parsedId) -or
            $file.BaseName -ne $parsedId.ToString() -or $record.schemaVersion -ne 1 -or
            $record.type -ne 'workflow_gap' -or $record.evidenceSession -cne $Session.sessionId -or
            [string]::IsNullOrWhiteSpace([string]$record.expected) -or
            [string]::IsNullOrWhiteSpace([string]$record.actual) -or @($record.attemptedRoutes).Count -eq 0) {
            throw 'Private workflow report failed verification.'
        }
        $record
    }
}

function Assert-CmaWorkflowGapReview {
    param([string]$GapReview = '')
    if ($GapReview -notin @('no_gaps', 'reported')) {
        throw 'Finish requires -GapReview no_gaps or reported. File encountered CMA limitations first; a chat mention is not a report.'
    }
    $session = Get-CmaActiveSession
    $reports = @(Get-CmaSessionWorkflowReports -Session $session)
    if ($GapReview -eq 'reported' -and $reports.Count -eq 0) {
        throw 'No verified private workflow reports exist for this evidence session. Use Report-CmaWorkflowGap.ps1 first.'
    }
    if ($GapReview -eq 'no_gaps' -and $reports.Count -gt 0) {
        throw 'This evidence session contains workflow reports; finish with -GapReview reported.'
    }
    [pscustomobject]@{ review=$GapReview; reportIds=@($reports | ForEach-Object { $_.id }); evidenceSession=$session.sessionId }
}
