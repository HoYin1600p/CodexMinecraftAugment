[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$GameRoot,
    [string]$RepositoryRoot = '',
    [string]$RuntimeRoot = '',
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
} else {
    (Resolve-Path $RepositoryRoot).Path
}
. (Join-Path $PSScriptRoot 'CmaHistoryPrivacy.Common.ps1')
Assert-CmaHistoryPrivacy -RepositoryRoot $root
$game = [System.IO.Path]::GetFullPath($GameRoot)
if (-not (Test-Path -LiteralPath $game -PathType Container)) { throw "Minecraft game root is missing: $game" }
if (-not (Test-Path -LiteralPath (Join-Path $root 'updates\manifest.json') -PathType Leaf)) {
    throw "Not a CMA repository: $root"
}

. (Join-Path $root 'scripts\cma-runtime-paths.ps1')
$historyRoot = Get-CmaHistoryRoot -RepositoryRoot $root
$instanceKey = Split-Path -Leaf (Get-CmaInstanceRuntimeDirectory -GameRoot $game)
$pointer = Join-Path $game 'config\cma\repository-history-root.txt'
$runtimePointer = Join-Path $game 'config\cma\shadow-runtime-root.txt'
$audit = Join-Path (Join-Path (Join-Path $historyRoot 'instances') $instanceKey) 'audit.jsonl'

if ($DryRun) {
    [ordered]@{
        schemaVersion = 1
        registered = $false
        dryRun = $true
        pointer = $pointer
        runtimePointer = $runtimePointer
        historyRoot = $historyRoot
        audit = $audit
    } | ConvertTo-Json -Depth 10
    return
}

$sync = & (Join-Path $root 'scripts\history\Sync-CmaLocalAuditHistory.ps1') `
    -RepositoryRoot $root -RuntimeRoot $RuntimeRoot -GameRoot $game | ConvertFrom-Json
[System.IO.Directory]::CreateDirectory((Split-Path -Parent $pointer)) | Out-Null
$temporary = $pointer + '.' + [Guid]::NewGuid().ToString('N') + '.tmp'
[System.IO.File]::WriteAllText($temporary, $historyRoot + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))
Move-Item -LiteralPath $temporary -Destination $pointer -Force
$temporaryRuntime = $runtimePointer + '.' + [Guid]::NewGuid().ToString('N') + '.tmp'
[IO.File]::WriteAllText($temporaryRuntime, $historyRoot + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))
Move-Item -LiteralPath $temporaryRuntime -Destination $runtimePointer -Force

[ordered]@{
    schemaVersion = 1
    registered = $true
    dryRun = $false
    pointer = $pointer
    runtimePointer = $runtimePointer
    historyRoot = $historyRoot
    audit = $audit
    synchronized = $sync.synchronized
} | ConvertTo-Json -Depth 10
