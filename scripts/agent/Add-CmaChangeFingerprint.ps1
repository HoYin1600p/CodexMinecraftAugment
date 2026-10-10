[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Purpose,
    [string]$Commit = '',
    [string]$Agent = 'Claude Code',
    [string]$EvidenceSession = '',
    [string]$RepositoryRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) { $RepositoryRoot = Get-CmaRepositoryRoot }
$fingerprintPath = Join-Path $RepositoryRoot 'docs/agent/CHANGE_FINGERPRINTS.md'
if (-not (Test-Path -LiteralPath $fingerprintPath -PathType Leaf)) { throw "Change fingerprint file not found: $fingerprintPath" }

if ([string]::IsNullOrWhiteSpace($EvidenceSession)) {
    $session = Get-CmaActiveSession
    if ($null -eq $session) { throw 'No active CMA evidence session; start one or pass -EvidenceSession.' }
    $EvidenceSession = [string]$session.sessionId
}
if ([string]::IsNullOrWhiteSpace($Commit)) {
    $branch = (& git -C $RepositoryRoot branch --show-current).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($branch)) { throw 'Cannot determine the current branch; pass -Commit.' }
    $Commit = "This commit (branch ``$branch``)"
}

function ConvertTo-CmaTableCell([string]$Value) {
    return ($Value -replace '\r?\n', ' ').Replace('|', '\|').Trim()
}

$text = [System.IO.File]::ReadAllText($fingerprintPath)
$newline = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
$header = "| UTC time | Agent | Purpose/change | Evidence session | Commit |$newline| --- | --- | --- | --- | --- |$newline"
$headerCount = ([regex]::Matches($text, [regex]::Escape($header))).Count
if ($headerCount -ne 1) { throw "Expected exactly one fingerprint table header in $fingerprintPath, found $headerCount." }

$timestamp = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
$row = '| {0} | {1} | {2} | `{3}` | {4} |' -f $timestamp, (ConvertTo-CmaTableCell $Agent), (ConvertTo-CmaTableCell $Purpose),
    (ConvertTo-CmaTableCell $EvidenceSession), (ConvertTo-CmaTableCell $Commit)
$updated = $text.Replace($header, $header + $row + $newline)
[System.IO.File]::WriteAllText($fingerprintPath, $updated, [System.Text.UTF8Encoding]::new($false))
[ordered]@{ path = $fingerprintPath; row = $row } | ConvertTo-Json
