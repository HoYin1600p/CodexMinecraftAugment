[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Summary,
    [ValidateSet('complete', 'partial', 'blocked')][string]$Outcome = 'complete'
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')
$ErrorActionPreference = 'Stop'

$activeFile = Get-CmaActiveSessionFile
$session = Get-CmaActiveSession
$linked = @(Get-ChildItem -LiteralPath $session.sessionDirectory -Recurse -Force |
    Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint })
if ($linked.Count -gt 0) {
    throw "Refusing to archive evidence containing a symlink or junction: $($linked[0].FullName)"
}
$repository = Get-CmaRepositoryRoot
$ended = [DateTimeOffset]::UtcNow

Write-CmaAgentEventInternal -Type 'session.end' -Message $Summary -Data @{ outcome = $Outcome }

$endState = @(
    'COMMAND: git status --short --branch'
    (& git -C $repository status --short --branch 2>&1 | Out-String).TrimEnd()
    ''
    'COMMAND: git log -5 --oneline --decorate'
    (& git -C $repository log -5 --oneline --decorate 2>&1 | Out-String).TrimEnd()
    ''
    'COMMAND: git diff --stat HEAD'
    (& git -C $repository diff --stat HEAD 2>&1 | Out-String).TrimEnd()
    ''
    'COMMAND: git diff --check'
    (& git -C $repository diff --check 2>&1 | Out-String).TrimEnd()
) -join [Environment]::NewLine
Write-CmaUtf8Text -Path (Join-Path $session.sessionDirectory 'git-end.txt') -Text $endState

$eventCount = @(Get-Content -LiteralPath (Join-Path $session.sessionDirectory 'events.jsonl')).Count
$commandCount = @(Get-ChildItem -LiteralPath (Join-Path $session.sessionDirectory 'commands') -File).Count
$artifactCount = @(Get-ChildItem -LiteralPath (Join-Path $session.sessionDirectory 'artifacts') -File -Recurse).Count
$summaryText = @(
    '# CMA Agent Evidence Session'
    ''
    "- Session: $($session.sessionId)"
    "- Agent: $($session.agent)"
    "- Purpose: $($session.purpose)"
    "- Started UTC: $(([DateTimeOffset]$session.startedAtUtc).ToUniversalTime().ToString('o'))"
    "- Ended UTC: $($ended.ToString('o'))"
    "- Outcome: $Outcome"
    "- Commands retained: $commandCount"
    "- Events retained: $eventCount"
    "- Artifact files retained: $artifactCount"
    ''
    '## Summary'
    ''
    $Summary
) -join [Environment]::NewLine
Write-CmaUtf8Text -Path (Join-Path $session.sessionDirectory 'summary.md') -Text $summaryText

$timelineLines = New-Object System.Collections.Generic.List[string]
$timelineLines.Add('# CMA Agent Session Timeline')
$timelineLines.Add('')
Get-Content -LiteralPath (Join-Path $session.sessionDirectory 'events.jsonl') | ForEach-Object {
    $event = $_ | ConvertFrom-Json
    $line = "- [$($event.timestampUtc)] $($event.type): $($event.message)"
    $transcriptProperty = if ($event.data) { $event.data.PSObject.Properties['transcript'] } else { $null }
    if ($null -ne $transcriptProperty -and -not [string]::IsNullOrWhiteSpace([string]$transcriptProperty.Value)) {
        $line += " (transcript: $($transcriptProperty.Value))"
    }
    $timelineLines.Add($line)
}
Write-CmaUtf8Text -Path (Join-Path $session.sessionDirectory 'timeline.md') `
    -Text ($timelineLines -join [Environment]::NewLine)

$manifestPath = Join-Path $session.sessionDirectory 'manifest.json'
# A retried close must not record the previous attempt's manifest.json inside the new one.
$manifestFiles = Get-ChildItem -LiteralPath $session.sessionDirectory -File -Recurse |
    Where-Object { $_.FullName -ne $manifestPath } | Sort-Object FullName | ForEach-Object {
    [ordered]@{
        path = Get-CmaRelativePath -BasePath $session.sessionDirectory -Path $_.FullName
        bytes = $_.Length
        sha256 = Get-CmaFileSha256 -Path $_.FullName
    }
}
$manifest = [ordered]@{
    schemaVersion = 1
    sessionId = $session.sessionId
    generatedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    files = @($manifestFiles)
}
Write-CmaUtf8Text -Path $manifestPath `
    -Text ($manifest | ConvertTo-Json -Depth 10)

$archiveRoot = Join-Path (Get-CmaShadowWorkspace) 'artifacts\agent-archives'
$dateDirectory = Join-Path $archiveRoot $ended.ToString('yyyy-MM-dd')
[System.IO.Directory]::CreateDirectory($dateDirectory) | Out-Null
$archivePath = Join-Path $dateDirectory ($session.sessionId + '.zip')
for ($attempt = 1; Test-Path -LiteralPath $archivePath; $attempt++) {
    # Keep any archive from an earlier failed close (or any other file) and retry under a new name.
    $archivePath = Join-Path $dateDirectory ($session.sessionId + '.retry-' + $attempt + '.zip')
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory(
    $session.sessionDirectory,
    $archivePath,
    [System.IO.Compression.CompressionLevel]::Optimal,
    $false
)

$zip = [System.IO.Compression.ZipFile]::OpenRead($archivePath)
try {
    if ($zip.Entries.Count -lt 5) {
        throw "Archive verification failed; too few entries: $($zip.Entries.Count)"
    }
    $entryCount = $zip.Entries.Count
} finally {
    $zip.Dispose()
}

$archiveHash = Get-CmaFileSha256 -Path $archivePath
$indexRecord = [ordered]@{
    schemaVersion = 1
    archivedAtUtc = $ended.ToString('o')
    sessionId = $session.sessionId
    agent = $session.agent
    purpose = $session.purpose
    outcome = $Outcome
    archive = Get-CmaRelativePath -BasePath $archiveRoot -Path $archivePath
    bytes = (Get-Item -LiteralPath $archivePath).Length
    sha256 = $archiveHash
    entries = $entryCount
}
Add-CmaUtf8Line -Path (Join-Path $archiveRoot 'index.jsonl') `
    -Line ($indexRecord | ConvertTo-Json -Depth 10 -Compress)

# Release only this context's pointer, and only while it still names the archived session.
if ([string](Read-CmaSessionPointer -Path $activeFile).sessionId -ne [string]$session.sessionId) {
    throw "Evidence pointer changed during close; leaving it and $($session.sessionDirectory) intact."
}
# Removing the pointer is the last step, so any earlier failure leaves a retryable session. The
# original evidence stays in its private work directory; nothing is deleted after archival.
Remove-Item -LiteralPath $activeFile -Force

Write-Output "Archived CMA agent evidence: $archivePath"
Write-Output "Original evidence retained: $($session.sessionDirectory)"
Write-Output "SHA256: $archiveHash"
Write-Output "Entries: $entryCount"
