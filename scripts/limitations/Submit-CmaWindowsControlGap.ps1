[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$GapId,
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

$outbox = if ([string]::IsNullOrWhiteSpace($OutboxRoot)) {
    Join-Path (Get-CmaPackageStateRoot) 'gap-outbox'
} else {
    [System.IO.Path]::GetFullPath($OutboxRoot)
}
New-Item -ItemType Directory -Path $outbox -Force | Out-Null
$bodyPath = Join-Path $outbox ($GapId + '.md')
$routes = (@($record.attemptedRoutes) | ForEach-Object { '- ' + [string]$_ }) -join [Environment]::NewLine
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

The submitting agent reports that the latest stable CMA package was checked. Machine paths, credentials, bridge tokens, and raw private evidence are intentionally omitted.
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
