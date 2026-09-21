[CmdletBinding()]
param([switch]$Apply)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../agent/AgentLog.Common.ps1')
$repo = Get-CmaRepositoryRoot
$shadow = Get-CmaShadowWorkspace
$repoPrefix = [IO.Path]::GetFullPath($repo).TrimEnd('/','\') + [IO.Path]::DirectorySeparatorChar
$shadowPrefix = [IO.Path]::GetFullPath($shadow).TrimEnd('/','\') + [IO.Path]::DirectorySeparatorChar
if ($shadowPrefix.StartsWith($repoPrefix, [StringComparison]::OrdinalIgnoreCase)) { throw 'Shadow workspace must be external.' }
$mapping = [ordered]@{
    '.cma-local-history'='logs/client-runtime'
    '.cma-agent-evidence'='logs/agent-evidence/legacy-repository-evidence'
    'agent-archives'='artifacts/agent-archives/legacy-repository-archives'
    '.identity-scan'='identity-scan'
    'reports'='reports'
    'logs'='logs/legacy-repository-logs'
    'campaign-runtime'='logs/campaign-runtime/legacy-repository'
    'fast-session-runtime'='logs/fast-session-runtime/legacy-repository'
    'instance-runtime'='logs/instance-runtime/legacy-repository'
    'prism-runtime'='logs/prism-runtime/legacy-repository'
    'controller-runtime'='logs/controller-runtime/legacy-repository'
    'orchestrator-runtime'='logs/orchestrator-runtime/legacy-repository'
}
$entries = [Collections.Generic.List[object]]::new()
$directories = [Collections.Generic.List[object]]::new()
foreach ($sourceName in $mapping.Keys) {
    $source = [IO.Path]::GetFullPath((Join-Path $repo $sourceName))
    $destination = [IO.Path]::GetFullPath((Join-Path $shadow $mapping[$sourceName]))
    if (-not $source.StartsWith($repoPrefix, [StringComparison]::OrdinalIgnoreCase) -or
        -not $destination.StartsWith($shadowPrefix, [StringComparison]::OrdinalIgnoreCase)) { throw 'Migration target escaped its approved root.' }
    if (-not (Test-Path -LiteralPath $source)) { continue }
    $items = @((Get-Item -LiteralPath $source)) + @(Get-ChildItem -LiteralPath $source -Recurse -Force)
    if (@($items | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }).Count) { throw 'Migration refuses source symlinks/junctions.' }
    foreach ($item in $items) {
        # Keep the tracked archive policy document in source; generated archives/index move.
        if ($sourceName -eq 'agent-archives' -and $item.FullName -eq (Join-Path $source 'README.md')) { continue }
        $relative = $item.FullName.Substring($source.Length).TrimStart('/','\')
        $target = if ($relative) { Join-Path $destination $relative } else { $destination }
        for ($ancestor = $target; $ancestor -and $ancestor.StartsWith($shadowPrefix, [StringComparison]::OrdinalIgnoreCase); $ancestor = Split-Path -Parent $ancestor) {
            if ((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                throw 'Migration refuses destination symlinks/junctions.'
            }
        }
        $record = [pscustomobject]@{ source=$item.FullName; destination=$target; creationUtc=$item.CreationTimeUtc; modifiedUtc=$item.LastWriteTimeUtc; attributes=[int]$item.Attributes }
        if ($item.PSIsContainer) { $directories.Add($record); continue }
        $record | Add-Member -NotePropertyName bytes -NotePropertyValue $item.Length
        $entries.Add($record)
    }
}
if (-not $Apply) {
    $totalBytes = if ($entries.Count -eq 0) { 0L } else { ($entries | Measure-Object bytes -Sum).Sum }
    [pscustomobject]@{ dryRun=$true; files=$entries.Count; bytes=$totalBytes; shadow=$shadow; targets=$mapping } | ConvertTo-Json -Depth 5
    return
}
# No client is stopped by this script. A live Java process requires operator review.
if (@(Get-Process java,javaw -ErrorAction SilentlyContinue).Count) { throw 'Java is running; inspect producers before migrating runtime data.' }
$ledgerRoot = Join-Path $shadow 'logs/migrations'
[IO.Directory]::CreateDirectory($ledgerRoot) | Out-Null
$ledger = Join-Path $ledgerRoot ('support-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmss') + '-' + [Guid]::NewGuid().ToString('N') + '.jsonl')
foreach ($entry in $entries) {
    $hash = (Get-FileHash -LiteralPath $entry.source -Algorithm SHA256).Hash
    [IO.Directory]::CreateDirectory((Split-Path -Parent $entry.destination)) | Out-Null
    if (Test-Path -LiteralPath $entry.destination) {
        if ((Get-FileHash -LiteralPath $entry.destination -Algorithm SHA256).Hash -ne $hash) { throw 'Migration destination conflict; originals remain recoverable.' }
    } else {
        Copy-Item -LiteralPath $entry.source -Destination $entry.destination
        [IO.File]::SetCreationTimeUtc($entry.destination, $entry.creationUtc)
        [IO.File]::SetLastWriteTimeUtc($entry.destination, $entry.modifiedUtc)
        [IO.File]::SetAttributes($entry.destination, [IO.FileAttributes]$entry.attributes)
    }
    $copy = Get-Item -LiteralPath $entry.destination -Force
    if ($copy.Length -ne $entry.bytes -or $copy.CreationTimeUtc -ne $entry.creationUtc -or
        $copy.LastWriteTimeUtc -ne $entry.modifiedUtc -or [int]$copy.Attributes -ne $entry.attributes -or
        (Get-FileHash -LiteralPath $entry.destination -Algorithm SHA256).Hash -ne $hash -or
        (Get-FileHash -LiteralPath $entry.source -Algorithm SHA256).Hash -ne $hash) { throw 'Migration verification failed; originals are not removed.' }
    $entry | Add-Member -NotePropertyName sha256 -NotePropertyValue $hash
    Add-CmaUtf8Line -Path $ledger -Line ((@{ phase='copied_verified'; file=$entry } | ConvertTo-Json -Depth 8 -Compress))
}
# Entire copy set was verified. Delete only exact files still matching the recorded originals.
foreach ($entry in $entries) {
    $original = Get-Item -LiteralPath $entry.source -Force
    if ($original.Length -ne $entry.bytes -or $original.LastWriteTimeUtc -ne $entry.modifiedUtc -or
        (Get-FileHash -LiteralPath $entry.source -Algorithm SHA256).Hash -ne $entry.sha256) { throw 'An original changed during migration; removal stopped.' }
    Remove-Item -LiteralPath $entry.source -Force
    Add-CmaUtf8Line -Path $ledger -Line ((@{ phase='original_removed'; source=$entry.source; destination=$entry.destination; sha256=$entry.sha256 } | ConvertTo-Json -Compress))
}
foreach ($directory in $directories | Sort-Object { $_.source.Length } -Descending) {
    [IO.Directory]::CreateDirectory($directory.destination) | Out-Null
    # New child operations change directory timestamps; restore them after copying descendants.
    [IO.Directory]::SetCreationTimeUtc($directory.destination, $directory.creationUtc)
    [IO.Directory]::SetLastWriteTimeUtc($directory.destination, $directory.modifiedUtc)
    if ((Test-Path -LiteralPath $directory.source) -and @(Get-ChildItem -LiteralPath $directory.source -Force).Count -eq 0) {
        Remove-Item -LiteralPath $directory.source -Force
    }
}
[pscustomobject]@{ migrated=$true; files=$entries.Count; bytes=($entries | Measure-Object bytes -Sum).Sum; ledger=$ledger; originalsRecoverableInShadow=$true } | ConvertTo-Json
