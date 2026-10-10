[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][ValidateNotNullOrEmpty()][string]$Task,
    [Parameter(Mandatory=$true)][ValidateSet('pre-launch','launcher','client-startup','in-client','shutdown','agent-workflow')][string]$Phase,
    [Parameter(Mandatory=$true)][ValidateNotNullOrEmpty()][string]$Expected,
    [Parameter(Mandatory=$true)][ValidateNotNullOrEmpty()][string]$Actual,
    # One entry per route. Under pwsh -File only one -AttemptedRoutes value binds; pass several as -AttemptedRoutesJson.
    [string[]]$AttemptedRoutes=@(),
    # JSON array of strings, for example '["route one","route two"]' (the pwsh -File form).
    [string]$AttemptedRoutesJson='',
    [Parameter(Mandatory=$true)][ValidateNotNullOrEmpty()][string]$CmaVersion,
    [Parameter(Mandatory=$true)][ValidateNotNullOrEmpty()][string]$UpdateStatus,
    [ValidateSet('capability','failure','verification','fallback','known-exemption','local-setup')][string]$Category='capability',
    [ValidateSet('not-used','required','used','failed')][string]$WindowsControl='not-used',
    [string]$Workaround='',
    [string]$SuggestedCapability='',
    [string]$RelatedReportId='',
    [string[]]$EvidenceReferences=@(),
    # JSON array of strings (the pwsh -File form of -EvidenceReferences).
    [string]$EvidenceReferencesJson=''
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
if (-not [string]::IsNullOrWhiteSpace($AttemptedRoutesJson)) {
    $AttemptedRoutes = @($AttemptedRoutes) + @(ConvertFrom-CmaJsonStringArray -Json $AttemptedRoutesJson -Name 'AttemptedRoutesJson')
}
if (-not [string]::IsNullOrWhiteSpace($EvidenceReferencesJson)) {
    $EvidenceReferences = @($EvidenceReferences) + @(ConvertFrom-CmaJsonStringArray -Json $EvidenceReferencesJson -Name 'EvidenceReferencesJson')
}
$AttemptedRoutes = @(@($AttemptedRoutes) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
if ($AttemptedRoutes.Count -eq 0) { throw 'At least one attempted route is required (-AttemptedRoutes or -AttemptedRoutesJson).' }
. (Join-Path $PSScriptRoot 'CmaWorkflowGap.Common.ps1')

$session = Get-CmaActiveSession
$manifest = Get-Content -LiteralPath (Join-Path (Get-CmaRepositoryRoot) 'updates\manifest.json') -Raw | ConvertFrom-Json
foreach ($value in @($Task,$Expected,$Actual,$CmaVersion,$UpdateStatus) + @($AttemptedRoutes)) {
    if ([string]::IsNullOrWhiteSpace($value)) { throw 'Required report fields must not be blank.' }
}
$parsedRelatedId = [Guid]::Empty
if ($RelatedReportId -and -not [Guid]::TryParse($RelatedReportId, [ref]$parsedRelatedId)) {
    throw 'RelatedReportId must be a report UUID; reference older free-form reports in EvidenceReferences.'
}
$record = [ordered]@{
    schemaVersion=1; id=[Guid]::NewGuid().ToString(); type='workflow_gap'
    timestamp=[DateTimeOffset]::UtcNow.ToString('o'); status='unreviewed'; private=$true
    evidenceSession=$session.sessionId; agent=$session.agent; task=$Task; phase=$Phase
    category=$Category; expected=$Expected; actual=$Actual; attemptedRoutes=@($AttemptedRoutes)
    cmaVersion=$CmaVersion; repositorySkillVersion=$manifest.skill.version; updateStatus=$UpdateStatus
    windowsControl=$WindowsControl; workaround=$Workaround; suggestedCapability=$SuggestedCapability
    relatedReportId=$RelatedReportId; evidenceReferences=@($EvidenceReferences)
    upstreamClassification='not-established'
}
$json = $record | ConvertTo-Json -Depth 12
if ($json.Length -gt 60000) { throw 'Keep the report compact; reference private evidence files instead of embedding logs.' }
if ($json -match '(?i)(bearer\s+[a-z0-9._-]+|(?:password|bridge-token|credential)\s*[=:]\s*\S+)') {
    throw 'Do not include credentials, even in a private report. Reference the evidence session instead.'
}
$directory = Get-CmaWorkflowGapDirectory -Session $session
[IO.Directory]::CreateDirectory($directory) | Out-Null
$path = Join-Path $directory ($record.id + '.json')
$bytes = [Text.UTF8Encoding]::new($false).GetBytes($json)
if ($bytes.Length -gt 120000) { throw 'Encoded report is too large; reference evidence files instead.' }
$stream = [IO.File]::Open($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
try { $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
$verified = @(Get-CmaSessionWorkflowReports -Session $session | Where-Object { $_.id -eq $record.id })
if ($verified.Count -ne 1) { throw 'Private report read-back verification failed.' }
Write-CmaAgentEventInternal -Type 'finding' -Message 'Filed private CMA workflow gap' -Data @{
    reportId=$record.id; reportPath=$path; category=$Category; updateStatus=$UpdateStatus
}
[ordered]@{ filed=$true; id=$record.id; path=$path; private=$true; upstreamClassification='not-established' } | ConvertTo-Json
