[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$')][string]$GapId,
    [string]$RepositoryRoot = '',
    [string]$Repository = 'HoYin1600p/CodexMinecraftAugment',
    [string]$LogPath = '',
    [string]$OutboxRoot = '',
    [switch]$Submit,
    [switch]$UserApproved
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\package\CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot 'CmaGapPrivacy.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$logPath = if ([string]::IsNullOrWhiteSpace($LogPath)) {
    Join-Path $root 'limitations\windows-control-gaps.jsonl'
} else {
    [System.IO.Path]::GetFullPath($LogPath)
}
$record = $null
foreach ($line in Get-Content -LiteralPath $logPath -ErrorAction Stop) {
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    $candidate = $line | ConvertFrom-Json
    if ([string]$candidate.id -eq $GapId -and [string]$candidate.type -eq 'gap') { $record = $candidate }
}
if ($null -eq $record) { throw "Windows-control gap was not found: $GapId" }
if ($record.latestStableChecked -isnot [bool]) { throw 'latestStableChecked must be an explicit boolean.' }
foreach ($field in @('task','cmaVersion','skillVersion','phase','windowsAction','outcome','suggestedCapability')) {
    if (-not $record.PSObject.Properties[$field] -or $record.$field -isnot [string]) { throw "Invalid gap field: $field" }
    $record.$field = ConvertTo-CmaPublicGapText -Text ([string]$record.$field)
}
if (@($record.attemptedRoutes).Count -gt 32) { throw 'Too many attempted routes.' }
$record.attemptedRoutes = @($record.attemptedRoutes | ForEach-Object { ConvertTo-CmaPublicGapText -Text ([string]$_) })

$outbox = if ([string]::IsNullOrWhiteSpace($OutboxRoot)) {
    . (Join-Path $PSScriptRoot '../cma-shadow-paths.ps1')
    Get-CmaOperationalDirectory -Name 'gap-outbox'
} else {
    [System.IO.Path]::GetFullPath($OutboxRoot)
}
New-Item -ItemType Directory -Path $outbox -Force | Out-Null
$bodyPath = Join-Path $outbox ($GapId + '.md')
$routes = (@($record.attemptedRoutes) | ForEach-Object { '- ' + [string]$_ }) -join [Environment]::NewLine
$verification = if ($record.latestStableChecked -eq $true) {
    'The reporting agent recorded a latest-stable check.'
} else {
    'Latest stable was not established. This is a provisional local report, not a confirmed latest-stable limitation.'
}
$body = @"
## CMA Windows-control gap

**Gap ID:** $GapId
**CMA version:** ``$($record.cmaVersion)``
**Skill version:** ``$($record.skillVersion)``
**Phase:** ``$($record.phase)``

### Intended task

$($record.task)

### Structured routes attempted

$routes

### Windows control required

$($record.windowsAction)

### Outcome

$($record.outcome)

### Suggested CMA capability

$($record.suggestedCapability)

$verification Review all supplied text for machine paths, credentials, bridge tokens, and private evidence before approving submission.
"@
[System.IO.File]::WriteAllText($bodyPath, $body, [System.Text.UTF8Encoding]::new($false))

if (-not $Submit) {
    [ordered]@{ submitted = $false; requiresApproval = $true; gapId = $GapId; bodyPath = $bodyPath } | ConvertTo-Json -Depth 10
    return
}
if (-not $UserApproved) { throw 'GitHub submission requires explicit user approval and -UserApproved.' }
$title = '[CMA gap] ' + ([string]$record.task).Substring(0, [Math]::Min(100, ([string]$record.task).Length))
$url = & gh issue create --repo $Repository --title $title --body-file $bodyPath
if ($LASTEXITCODE -ne 0) { throw 'GitHub issue submission failed.' }
[ordered]@{ submitted = $true; gapId = $GapId; url = ([string]$url).Trim(); bodyPath = $bodyPath } | ConvertTo-Json -Depth 10
