[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Summary,
    [ValidateSet('complete', 'partial', 'blocked')][string]$Outcome = 'complete',
    # Close another context's abandoned session (its agent conversation is gone). Owner approval is required,
    # the session must be idle for at least StaleIdleMinutes, and none of its logged commands may still be running.
    [string]$SessionId = '',
    [switch]$OwnerApprovedStaleClose,
    [ValidateRange(1, 100000)][int]$StaleIdleMinutes = 120
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')
$ErrorActionPreference = 'Stop'

$staleClose = -not [string]::IsNullOrWhiteSpace($SessionId)
if ($staleClose) {
    if (-not $OwnerApprovedStaleClose) { throw 'Closing another session requires -OwnerApprovedStaleClose after the owner has approved it.' }
    $stale = @(Get-CmaStaleSessions -IdleMinutes $StaleIdleMinutes | Where-Object { $_.sessionId -ceq $SessionId })
    if ($stale.Count -ne 1) {
        throw "Session $SessionId is not an active stale session of another context (idle >= $StaleIdleMinutes min, no live command)."
    }
    $activeFile = @(Get-ChildItem -LiteralPath (Join-Path (Get-CmaEvidenceRoot) 'active') -Filter '*.json' -File | Where-Object {
        try { [string](Read-CmaSessionPointer -Path $_.FullName).sessionId -ceq $SessionId } catch { $false }
    })[0].FullName
    $session = Read-CmaSessionPointer -Path $activeFile
    $metadata = Get-Content -LiteralPath (Join-Path $session.sessionDirectory 'metadata.json') -Raw | ConvertFrom-Json
    if ([string]$metadata.sessionId -cne $SessionId -or [string]$metadata.sessionContext.key -cne [string]$session.contextKey) {
        throw 'Stale session metadata does not match its pointer; refusing to close it.'
    }
    $repository = if ($metadata.repository -and (Test-Path -LiteralPath ([string]$metadata.repository) -PathType Container)) { [string]$metadata.repository } else { Get-CmaRepositoryRoot }
} else {
    $activeFile = Get-CmaActiveSessionFile
    $session = Get-CmaActiveSession
    $repository = Get-CmaRepositoryRoot
}
$linked = @(Get-ChildItem -LiteralPath $session.sessionDirectory -Recurse -Force |
    Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint })
if ($linked.Count -gt 0) {
    throw "Refusing to archive evidence containing a symlink or junction: $($linked[0].FullName)"
}
$ended = [DateTimeOffset]::UtcNow

# Commands whose wrapper was killed never wrote command.end; record them as interrupted rather than leaving
# the archived session half-finished. A still-running command (for example the one running this close) stays open.
$reconciled = Complete-CmaInterruptedCommands -Session $session
if ($reconciled.interrupted.Count -gt 0) {
    [Console]::Error.WriteLine("Recorded $($reconciled.interrupted.Count) interrupted command(s) whose wrapper ended without command.end.")
}
$endData = @{ outcome = $Outcome; interruptedCommands = $reconciled.interrupted; runningCommandsAtClose = $reconciled.running }
if ($staleClose) {
    $endData.staleClose = [ordered]@{
        ownerApproved = $true
        closedByAgentContext = (Get-CmaSessionContext).kind
        idleHours = $stale[0].idleHours
    }
}
Write-CmaAgentEventInternal -Session $session -Type 'session.end' -Message $Summary -Data $endData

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
    "- Interrupted commands reconciled: $($reconciled.interrupted.Count)"
    "- Commands still running at close: $($reconciled.running.Count)"
    $(if ($staleClose) { '- Closed as an owner-approved stale session by another context' } else { $null })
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
    $eventRecord = $_ | ConvertFrom-Json
    $line = "- [$($eventRecord.timestampUtc)] $($eventRecord.type): $($eventRecord.message)"
    $transcriptProperty = if ($eventRecord.data) { $eventRecord.data.PSObject.Properties['transcript'] } else { $null }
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
