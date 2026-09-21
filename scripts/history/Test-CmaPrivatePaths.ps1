[CmdletBinding()]
param([string]$RepositoryRoot = '', [switch]$IncludeHistory)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = if ($RepositoryRoot) { (Resolve-Path -LiteralPath $RepositoryRoot).Path } else { (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path }
$privatePaths = @('.cma-local-history', '.cma-agent-evidence', '.identity-scan',
    'controller-runtime', 'orchestrator-runtime', 'campaign-runtime', 'fast-session-runtime',
    'prism-runtime', 'instance-runtime', 'agent-archives/*.zip', 'agent-archives/index.jsonl')
$tracked = @(& git -C $root ls-files --cached -- $privatePaths)
if ($LASTEXITCODE -ne 0) { throw 'Cannot verify tracked private paths.' }
if ($tracked.Count -gt 0) { throw 'Private CMA history/support material is staged or tracked. Publication is blocked.' }
if ($IncludeHistory) {
    $reachable = @(& git -C $root rev-list --all -- $privatePaths)
    if ($LASTEXITCODE -ne 0) { throw 'Cannot verify reachable private-history paths.' }
    if ($reachable.Count -gt 0) { throw 'Private CMA paths exist in reachable history. Publication is blocked; do not rewrite history without approval.' }
}
[pscustomobject]@{ privatePathsSafe=$true; historyChecked=[bool]$IncludeHistory } | ConvertTo-Json -Compress
