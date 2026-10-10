[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$directoryLinkType = if ([OperatingSystem]::IsWindows()) { 'Junction' } else { 'SymbolicLink' }
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Runs only against a private fixture shadow root; the caller's live evidence session is never read or closed.
$repository = Get-CmaRepositoryRoot
$agentRoot = Join-Path $repository 'scripts\agent'
$powerShell = (Get-Process -Id $PID).Path
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\evidence-concurrency-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$savedEnvironment = @{}
foreach ($name in 'CMA_CODEX_WORKSPACES_ROOT', 'CMA_SESSION_CONTEXT', 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') {
    $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name)
}
$script:checks = 0
function Assert-ConcurrencyTest([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
    $script:checks++
}
function Assert-ConcurrencyThrows([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-ConcurrencyTest $rejected $Message
}
function Use-EvidenceContext([string]$Context) {
    [Environment]::SetEnvironmentVariable('CMA_SESSION_CONTEXT', $(if ($Context) { $Context } else { $null }))
}
function Get-EventsText([string]$Directory) {
    return Get-Content -LiteralPath (Join-Path $Directory 'events.jsonl') -Raw
}
function Get-ArchiveEventsText([string]$SessionId) {
    $archiveRoot = Join-Path (Get-CmaShadowWorkspace) 'artifacts\agent-archives'
    $record = @(Get-Content -LiteralPath (Join-Path $archiveRoot 'index.jsonl') | ForEach-Object { $_ | ConvertFrom-Json } |
        Where-Object { $_.sessionId -eq $SessionId })
    if ($record.Count -ne 1) { throw "Expected one archive record for $SessionId." }
    $zip = [IO.Compression.ZipFile]::OpenRead((Join-Path $archiveRoot $record[0].archive))
    try {
        $entries = @{}
        foreach ($entry in $zip.Entries) { $entries[$entry.FullName.Replace('\', '/')] = $entry }
        $readEntry = {
            param($Entry)
            $reader = New-Object IO.StreamReader($Entry.Open())
            try { $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
        # Every manifest entry must hash-match its archived file; the manifest never lists itself.
        $manifest = (& $readEntry $entries['manifest.json']) | ConvertFrom-Json
        $manifestValid = @($manifest.files).Count -gt 0
        foreach ($file in @($manifest.files)) {
            $entry = $entries[[string]$file.path]
            if ($null -eq $entry -or [string]$file.path -eq 'manifest.json') { $manifestValid = $false; continue }
            $sha = [Security.Cryptography.SHA256]::Create(); $stream = $entry.Open()
            try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '') } finally { $stream.Dispose(); $sha.Dispose() }
            if ($hash -ne [string]$file.sha256) { $manifestValid = $false }
        }
        return [pscustomobject]@{ record = $record[0]; events = (& $readEntry $entries['events.jsonl']); manifestValid = $manifestValid }
    } finally { $zip.Dispose() }
}
function Get-FileHashOrNull([string]$Path) {
    if (Test-Path -LiteralPath $Path) { return (Get-FileHash -LiteralPath $Path).Hash }
    return $null
}
function Start-EvidenceProcess([string]$Script, [string]$Arguments, [string]$Context) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $powerShell
    $info.Arguments = "-NoLogo -NoProfile -NonInteractive -File `"$Script`" $Arguments"
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    if ($Context) { $info.EnvironmentVariables['CMA_SESSION_CONTEXT'] = $Context }
    $process = [Diagnostics.Process]::Start($info)
    return [pscustomobject]@{ process = $process; stdout = $process.StandardOutput.ReadToEndAsync(); stderr = $process.StandardError.ReadToEndAsync() }
}
function Wait-EvidenceProcess($Started) {
    $Started.process.WaitForExit()
    $result = [pscustomobject]@{
        exitCode = $Started.process.ExitCode
        stdout = $Started.stdout.GetAwaiter().GetResult()
        stderr = $Started.stderr.GetAwaiter().GetResult()
    }
    $Started.process.Dispose()
    return $result
}

try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    [Environment]::SetEnvironmentVariable('CODEX_THREAD_ID', $null)
    [Environment]::SetEnvironmentVariable('CLAUDE_CODE_SESSION_ID', $null)
    [Environment]::SetEnvironmentVariable('CMA_LEGACY_SESSION_ID', $null)
    Use-EvidenceContext ''
    $null = Get-CmaShadowWorkspace
    $evidence = Get-CmaEvidenceRoot
    $start = Join-Path $agentRoot 'Start-CmaAgentSession.ps1'
    $close = Join-Path $agentRoot 'Close-CmaAgentSession.ps1'
    $writeEvent = Join-Path $agentRoot 'Write-CmaAgentEvent.ps1'
    $otherCheckout = Join-Path $fixture 'other-worktree'

    # Startup must reject redirected parents before writing even a pointer or metadata.
    foreach ($redirectedParent in 'work', 'active') {
        $startupBase = Join-Path $fixture ('startup-junction-' + $redirectedParent)
        [IO.Directory]::CreateDirectory($startupBase) | Out-Null
        $env:CMA_CODEX_WORKSPACES_ROOT = $startupBase
        try {
            $startupEvidence = Get-CmaEvidenceRoot
            [IO.Directory]::CreateDirectory($startupEvidence) | Out-Null
            $startupOutside = Join-Path $startupBase 'outside'
            [IO.Directory]::CreateDirectory($startupOutside) | Out-Null
            $sentinel = Join-Path $startupOutside 'sentinel.txt'
            Write-CmaUtf8Text -Path $sentinel -Text 'untouched'
            $sentinelHash = Get-FileHashOrNull $sentinel
            $startupJunction = Join-Path $startupEvidence $redirectedParent
            New-Item -ItemType $directoryLinkType -Path $startupJunction -Target $startupOutside | Out-Null
            try {
                Assert-ConcurrencyThrows { & $start -Agent 'redirected' -Purpose 'must not write' } "Startup accepted junctioned $redirectedParent."
                Assert-ConcurrencyTest ((Get-FileHashOrNull $sentinel) -eq $sentinelHash -and
                    @(Get-ChildItem -LiteralPath $startupOutside -Force).Count -eq 1) "Startup wrote through junctioned $redirectedParent."
                Assert-ConcurrencyTest (-not (Test-Path -LiteralPath (Get-CmaContextSessionFile))) "Rejected startup left a context pointer for $redirectedParent."
            } finally {
                [IO.Directory]::Delete($startupJunction)
            }
        } finally {
            $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
        }
    }

    # Selector precedence, hashing, bounds and worktree isolation.
    $checkoutContext = Get-CmaSessionContext
    $env:CLAUDE_CODE_SESSION_ID = 'claude-conversation-1'
    $claudeContext = Get-CmaSessionContext
    $env:CLAUDE_CODE_SESSION_ID = 'claude-conversation-2'
    $otherClaudeContext = Get-CmaSessionContext
    $env:CODEX_THREAD_ID = 'thread-1'
    $threadContext = Get-CmaSessionContext
    Use-EvidenceContext 'agent-x'
    $explicitContext = Get-CmaSessionContext
    [Environment]::SetEnvironmentVariable('CODEX_THREAD_ID', $null)
    [Environment]::SetEnvironmentVariable('CLAUDE_CODE_SESSION_ID', $null)
    Assert-ConcurrencyTest ($checkoutContext.kind -eq 'checkout' -and $claudeContext.kind -eq 'claude-session' -and
        $threadContext.kind -eq 'codex-thread' -and $explicitContext.kind -eq 'explicit') 'Context selector precedence is wrong.'
    Assert-ConcurrencyTest (@($checkoutContext.key, $claudeContext.key, $otherClaudeContext.key, $threadContext.key, $explicitContext.key |
        Select-Object -Unique).Count -eq 5) 'Distinct contexts share a key.'
    Assert-ConcurrencyTest ((Get-CmaSessionContext -RepositoryRoot $otherCheckout).key -ne $explicitContext.key) 'Worktrees share a context key.'
    Assert-ConcurrencyTest (-not (Get-CmaContextSessionFile).Contains('agent-x')) 'Raw selector leaked into the pointer path.'
    foreach ($invalid in @(('x' * 257), "bad`nvalue", '   ')) {
        Use-EvidenceContext $invalid
        Assert-ConcurrencyThrows { Get-CmaSessionContext } 'Unbounded or unprintable selector accepted.'
    }

    # Distinct contexts start, log, report and close independently.
    Use-EvidenceContext 'agent-a'
    & $start -Agent 'agent-a' -Purpose 'concurrency a' | Out-Null
    $a = Get-CmaActiveSession
    $pointerA = Get-CmaActiveSessionFile
    Use-EvidenceContext 'agent-b'
    & $start -Agent 'agent-b' -Purpose 'concurrency b' | Out-Null
    $b = Get-CmaActiveSession
    $pointerB = Get-CmaActiveSessionFile
    Assert-ConcurrencyTest ($a.sessionId -ne $b.sessionId -and $pointerA -ne $pointerB -and
        $b.contextKey -eq (Get-CmaSessionContext).key) 'Distinct contexts shared a session.'
    Assert-ConcurrencyTest ((& (Join-Path $agentRoot 'Get-CmaAgentSession.ps1')).SessionId -eq $b.sessionId) 'Report resolved the wrong session.'

    # A logged child command inherits the selector and writes only into its own session.
    $probe = "`$env:CMA_SESSION_CONTEXT; & .\scripts\agent\Write-CmaAgentEvent.ps1 -Type note -Message 'child-b-marker' | Out-Null"
    $output = & $powerShell -NoProfile -File (Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1') -Command $probe -WorkingDirectory $repository 2>$null
    Assert-ConcurrencyTest ($LASTEXITCODE -eq 0 -and (@($output) -join "`n").Contains('agent-b')) 'Logged child did not inherit the context selector.'
    Use-EvidenceContext 'agent-a'
    & $writeEvent -Type note -Message 'direct-a-marker' | Out-Null
    Assert-ConcurrencyTest ((& (Join-Path $agentRoot 'Get-CmaAgentSession.ps1')).SessionId -eq $a.sessionId) 'Report resolved the wrong session.'
    $eventsA = Get-EventsText $a.sessionDirectory
    $eventsB = Get-EventsText $b.sessionDirectory
    Assert-ConcurrencyTest ($eventsB.Contains('child-b-marker') -and $eventsB.Contains('command.start') -and -not $eventsB.Contains('direct-a-marker')) 'Session B received foreign or missing events.'
    Assert-ConcurrencyTest ($eventsA.Contains('direct-a-marker') -and -not $eventsA.Contains('child-b-marker')) 'Session A received foreign or missing events.'

    # A context without its own session never falls back to another active one.
    Use-EvidenceContext 'agent-missing'
    Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'orphan' } 'Missing context fell back to another session.'

    # Racing same-context starts: exactly one claim wins and losers write no evidence.
    Use-EvidenceContext 'race'
    $racers = foreach ($index in 1..6) { Start-EvidenceProcess $start "-Agent racer$index -Purpose race" 'race' }
    $winners = @(foreach ($racer in $racers) {
        $result = Wait-EvidenceProcess $racer
        if ($result.exitCode -eq 0) { $result.stdout }
    })
    $race = Get-CmaActiveSession
    $raceDirectories = @(Get-ChildItem -LiteralPath (Join-Path $evidence 'work') -Directory | Where-Object { $_.Name -like '*-racer*' })
    Assert-ConcurrencyTest ($winners.Count -eq 1 -and $winners[0].Contains($race.sessionId) -and
        $raceDirectories.Count -eq 1 -and $raceDirectories[0].Name -eq $race.sessionId) 'Racing starts did not yield exactly one clean session.'
    $raceHash = Get-FileHashOrNull (Get-CmaActiveSessionFile)
    Assert-ConcurrencyThrows { & $start -Agent 'late' -Purpose 'race' } 'Same-context start replaced an active session.'
    Assert-ConcurrencyTest ((Get-FileHashOrNull (Get-CmaActiveSessionFile)) -eq $raceHash) 'Rejected start altered the active pointer.'

    # Malformed and mismatched pointers fail closed.
    Use-EvidenceContext 'broken'
    $brokenPointer = Get-CmaContextSessionFile
    Write-CmaUtf8Text -Path $brokenPointer -Text '{broken'
    Assert-ConcurrencyThrows { Get-CmaActiveSession } 'Malformed pointer accepted.'
    Assert-ConcurrencyThrows { & $start -Agent 'broken' -Purpose 'overwrite' } 'Start overwrote a malformed pointer.'
    Assert-ConcurrencyTest ((Get-Content -LiteralPath $brokenPointer -Raw) -eq '{broken') 'Malformed pointer was overwritten.'
    Write-CmaUtf8Text -Path $brokenPointer -Text (Get-Content -LiteralPath $pointerA -Raw)
    Assert-ConcurrencyThrows { Get-CmaActiveSession } 'Pointer copied from another context accepted.'
    Remove-Item -LiteralPath $brokenPointer -Force

    # Missing context fields, a copied legacy-shaped pointer or rebound metadata fail before any write or close.
    Use-EvidenceContext 'fields'
    & $start -Agent 'fields' -Purpose 'required fields' | Out-Null
    $fields = Get-CmaActiveSession
    $fieldsPointer = Get-CmaActiveSessionFile
    $fieldsText = Get-Content -LiteralPath $fieldsPointer -Raw
    $fieldsEvents = Get-EventsText $fields.sessionDirectory
    foreach ($name in 'schemaVersion', 'contextKind', 'contextKey', 'checkoutSha256') {
        $partial = $fieldsText | ConvertFrom-Json
        $partial.PSObject.Properties.Remove($name)
        Write-CmaUtf8Text -Path $fieldsPointer -Text ($partial | ConvertTo-Json)
        Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'partial' } "Pointer without $name accepted."
        Assert-ConcurrencyThrows { & $close -Summary 'partial' } "Close accepted a pointer without $name."
    }
    Write-CmaUtf8Text -Path $fieldsPointer -Text ([ordered]@{
        schemaVersion = 1; sessionId = $fields.sessionId; agent = 'fields'; purpose = 'copied legacy'
        sessionDirectory = $fields.sessionDirectory; startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    } | ConvertTo-Json)
    Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'copied' } 'Copied legacy-shaped pointer accepted.'
    Assert-ConcurrencyThrows { & $close -Summary 'copied' } 'Close accepted a copied legacy-shaped pointer.'
    Write-CmaUtf8Text -Path $fieldsPointer -Text $fieldsText
    $metadataPath = Join-Path $fields.sessionDirectory 'metadata.json'
    $metadataText = Get-Content -LiteralPath $metadataPath -Raw
    $rebound = $metadataText | ConvertFrom-Json
    $rebound.sessionContext.key = '0' * 32
    Write-CmaUtf8Text -Path $metadataPath -Text ($rebound | ConvertTo-Json -Depth 10)
    Assert-ConcurrencyThrows { Get-CmaActiveSession } 'Metadata bound to another context accepted.'
    Write-CmaUtf8Text -Path $metadataPath -Text $metadataText

    # Dot-only IDs and junctions (session directory or evidence child) are rejected without writing outside.
    foreach ($badId in '.', '..') {
        $traversal = $fieldsText | ConvertFrom-Json
        $traversal.sessionId = $badId
        $traversal.sessionDirectory = Join-Path (Join-Path $evidence 'work') $badId
        Write-CmaUtf8Text -Path $fieldsPointer -Text ($traversal | ConvertTo-Json)
        Assert-ConcurrencyThrows { Get-CmaActiveSession } "Session ID '$badId' accepted."
    }
    $outside = Join-Path $fixture 'outside-target'
    [IO.Directory]::CreateDirectory($outside) | Out-Null
    $junction = Join-Path $evidence 'work\junction-session'
    New-Item -ItemType $directoryLinkType -Path $junction -Target $outside | Out-Null
    $redirect = $fieldsText | ConvertFrom-Json
    $redirect.sessionId = 'junction-session'; $redirect.sessionDirectory = $junction
    Write-CmaUtf8Text -Path $fieldsPointer -Text ($redirect | ConvertTo-Json)
    Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'redirected' } 'Junctioned session directory accepted.'
    Assert-ConcurrencyThrows { & $close -Summary 'redirected' } 'Close accepted a junctioned session directory.'
    [IO.Directory]::Delete($junction)
    Write-CmaUtf8Text -Path $fieldsPointer -Text $fieldsText
    $childJunction = Join-Path $fields.sessionDirectory 'commands'
    [IO.Directory]::Delete($childJunction)
    New-Item -ItemType $directoryLinkType -Path $childJunction -Target $outside | Out-Null
    Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'redirected' } 'Junctioned evidence child accepted.'
    Assert-ConcurrencyThrows { & $close -Summary 'redirected' } 'Close accepted a junctioned evidence child.'
    [IO.Directory]::Delete($childJunction)
    [IO.Directory]::CreateDirectory($childJunction) | Out-Null
    Assert-ConcurrencyTest (@(Get-ChildItem -LiteralPath $outside -Force).Count -eq 0 -and
        (Get-EventsText $fields.sessionDirectory) -eq $fieldsEvents) 'Rejected pointers wrote evidence.'
    & $close -Summary 'fields done' | Out-Null
    Assert-ConcurrencyTest (Get-ArchiveEventsText $fields.sessionId).manifestValid 'Fields archive manifest is invalid.'

    # A close that fails after archiving keeps the session; the retry writes a new, valid archive.
    Use-EvidenceContext 'agent-a'
    $archiveRoot = Join-Path (Get-CmaShadowWorkspace) 'artifacts\agent-archives'
    $placeholders = foreach ($day in 0, 1) {
        $path = Join-Path (Join-Path $archiveRoot ([DateTimeOffset]::UtcNow.AddDays($day).ToString('yyyy-MM-dd'))) ($a.sessionId + '.zip')
        Write-CmaUtf8Text -Path $path -Text 'placeholder'
        $path
    }
    $indexPath = Join-Path $archiveRoot 'index.jsonl'
    Add-CmaUtf8Line -Path $indexPath -Line '{"schemaVersion":1,"sessionId":"seed"}'
    $hashB = Get-FileHashOrNull $pointerB
    $lock = [IO.File]::Open($indexPath, 'Open', 'ReadWrite', 'None')
    try { Assert-ConcurrencyThrows { & $close -Summary 'locked' } 'Close succeeded while the archive index was locked.' } finally { $lock.Dispose() }
    Assert-ConcurrencyTest ((Test-Path -LiteralPath $pointerA) -and (Test-Path -LiteralPath (Join-Path $a.sessionDirectory 'manifest.json'))) 'Failed close lost the session.'
    & $close -Summary 'retry' | Out-Null
    Assert-ConcurrencyTest (@($placeholders | Where-Object { (Get-Content -LiteralPath $_ -Raw) -ne 'placeholder' }).Count -eq 0) 'Retry overwrote an existing archive.'
    Assert-ConcurrencyTest (-not (Test-Path -LiteralPath $pointerA) -and
        (Get-EventsText $a.sessionDirectory).Contains('direct-a-marker')) 'Retry did not close session A or lost its retained evidence.'
    $archivedA = Get-ArchiveEventsText $a.sessionId
    Assert-ConcurrencyTest ($archivedA.record.archive -notlike ('*/' + $a.sessionId + '.zip') -and $archivedA.manifestValid -and
        $archivedA.events.Contains('direct-a-marker') -and -not $archivedA.events.Contains('child-b-marker')) 'Archive A is misnamed, has an invalid manifest or is contaminated.'
    Assert-ConcurrencyTest ((Get-FileHashOrNull $pointerB) -eq $hashB -and (Get-EventsText $b.sessionDirectory) -eq $eventsB) 'Closing A touched session B.'

    Use-EvidenceContext 'agent-b'
    & $close -Summary 'b done' | Out-Null
    $archivedB = Get-ArchiveEventsText $b.sessionId
    Assert-ConcurrencyTest ($archivedB.events.Contains('child-b-marker') -and -not $archivedB.events.Contains('direct-a-marker')) 'Archive B is contaminated.'
    Use-EvidenceContext 'race'
    Assert-ConcurrencyTest ((Get-CmaActiveSession).sessionId -eq $race.sessionId) 'Closing other contexts removed the race session.'

    # Legacy active-session.json: no context adopts it unless its exact session is pinned by its owning checkout.
    Use-EvidenceContext ''
    $legacyFile = Get-CmaLegacySessionFile
    $legacyDirectory = Join-Path $evidence 'work\legacy-owned'
    foreach ($child in 'commands', 'artifacts') { [IO.Directory]::CreateDirectory((Join-Path $legacyDirectory $child)) | Out-Null }
    Write-CmaUtf8Text -Path (Join-Path $legacyDirectory 'events.jsonl') -Text ''
    Write-CmaUtf8Text -Path (Join-Path $legacyDirectory 'metadata.json') -Text (@{ repository = $repository } | ConvertTo-Json)
    Write-CmaUtf8Text -Path $legacyFile -Text ([ordered]@{
        schemaVersion = 1; sessionId = 'legacy-owned'; agent = 'legacy'; purpose = 'legacy'
        sessionDirectory = $legacyDirectory; startedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
    } | ConvertTo-Json)
    $legacyHash = Get-FileHashOrNull $legacyFile
    foreach ($selector in @(@{ explicit = ''; thread = '' }, @{ explicit = 'other-agent'; thread = '' }, @{ explicit = ''; thread = 'thread-2' })) {
        Use-EvidenceContext $selector.explicit
        [Environment]::SetEnvironmentVariable('CODEX_THREAD_ID', $(if ($selector.thread) { $selector.thread } else { $null }))
        Assert-ConcurrencyTest ((Get-CmaActiveSessionFile) -ne $legacyFile) 'Unpinned context adopted the legacy session.'
        Assert-ConcurrencyThrows { & $writeEvent -Type note -Message 'unpinned' } 'Unpinned context wrote to the legacy session.'
        Assert-ConcurrencyThrows { & $close -Summary 'unpinned' } 'Unpinned context closed the legacy session.'
    }
    [Environment]::SetEnvironmentVariable('CODEX_THREAD_ID', $null)
    Use-EvidenceContext 'other-agent'
    & $start -Agent 'other-agent' -Purpose 'beside legacy' | Out-Null
    & $close -Summary 'other done' | Out-Null
    $legacyEventsFile = Join-Path $legacyDirectory 'events.jsonl'
    $legacyHashNow = Get-FileHashOrNull $legacyFile
    $legacyEventBytes = if (Test-Path -LiteralPath $legacyEventsFile) { (Get-Item -LiteralPath $legacyEventsFile).Length } else { -1 }
    Assert-ConcurrencyTest ($legacyHashNow -eq $legacyHash) "Unpinned contexts modified the legacy session pointer (hash $legacyHash -> $legacyHashNow)."
    Assert-ConcurrencyTest ($legacyEventBytes -eq 0) "Unpinned contexts modified the legacy session evidence (events.jsonl bytes: $legacyEventBytes)."

    Use-EvidenceContext ''
    $env:CMA_LEGACY_SESSION_ID = 'legacy-owned'
    Assert-ConcurrencyTest ((Get-CmaActiveSessionFile) -eq $legacyFile -and (Get-CmaActiveSession).sessionId -eq 'legacy-owned') 'Pinned owning checkout lost its legacy session.'
    Assert-ConcurrencyThrows { Get-CmaActiveSessionFile -RepositoryRoot $otherCheckout } 'Another worktree resolved the pinned legacy session.'
    Assert-ConcurrencyThrows { & $start -Agent 'default' -Purpose 'replace legacy' } 'Start replaced a pinned legacy session.'
    $probe = "& .\scripts\agent\Write-CmaAgentEvent.ps1 -Type note -Message 'legacy-child-marker' | Out-Null"
    & $powerShell -NoProfile -File (Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1') -Command $probe -WorkingDirectory $repository 2>$null | Out-Null
    Assert-ConcurrencyTest ($LASTEXITCODE -eq 0 -and (Get-EventsText $legacyDirectory).Contains('legacy-child-marker')) 'Logged child did not inherit the legacy pin.'
    $env:CMA_LEGACY_SESSION_ID = 'legacy-other'
    Assert-ConcurrencyThrows { Get-CmaActiveSession } 'Mismatched legacy pin accepted.'
    $env:CMA_LEGACY_SESSION_ID = 'legacy-owned'
    Write-CmaUtf8Text -Path (Join-Path $legacyDirectory 'metadata.json') -Text (@{ repository = $otherCheckout } | ConvertTo-Json)
    Assert-ConcurrencyThrows { Get-CmaActiveSession } 'Pinned legacy session owned by another checkout accepted.'
    Write-CmaUtf8Text -Path (Join-Path $legacyDirectory 'metadata.json') -Text (@{ repository = $repository } | ConvertTo-Json)
    & $close -Summary 'legacy done' | Out-Null
    $archivedLegacy = Get-ArchiveEventsText 'legacy-owned'
    Assert-ConcurrencyTest (-not (Test-Path -LiteralPath $legacyFile) -and $archivedLegacy.manifestValid -and
        $archivedLegacy.events.Contains('legacy-child-marker')) 'Pinned legacy session did not close cleanly.'
    [Environment]::SetEnvironmentVariable('CMA_LEGACY_SESSION_ID', $null)
    Use-EvidenceContext 'race'
    Assert-ConcurrencyTest ((Get-CmaActiveSession).sessionId -eq $race.sessionId) 'Legacy close removed another context.'
    & $close -Summary 'race done' | Out-Null

    # Distinct contexts close concurrently; the shared index keeps exactly one whole line per session.
    $closers = foreach ($name in 'close-1', 'close-2', 'close-3', 'close-4') {
        Use-EvidenceContext $name
        & $start -Agent $name -Purpose 'concurrent close' | Out-Null
        [pscustomobject]@{ context = $name; sessionId = (Get-CmaActiveSession).sessionId }
    }
    $running = @(foreach ($closer in $closers) { Start-EvidenceProcess $close '-Summary concurrent' $closer.context })
    $failed = @($running | ForEach-Object { Wait-EvidenceProcess $_ } | Where-Object { $_.exitCode -ne 0 })
    Assert-ConcurrencyTest ($failed.Count -eq 0) "A concurrent close failed: $(@($failed | ForEach-Object { $_.stderr }) -join ' ')"
    $indexRecords = @(Get-Content -LiteralPath $indexPath | ForEach-Object { $_ | ConvertFrom-Json })
    foreach ($closer in $closers) {
        Assert-ConcurrencyTest (@($indexRecords | Where-Object { $_.sessionId -eq $closer.sessionId }).Count -eq 1 -and
            (Get-ArchiveEventsText $closer.sessionId).manifestValid) "Concurrent close index or archive for $($closer.context) is wrong."
    }

    [ordered]@{ valid = $true; checks = $script:checks; fixture = $fixture } | ConvertTo-Json
} finally {
    foreach ($name in $savedEnvironment.Keys) { [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name]) }
    # Remove fixture junctions as links first so recursive cleanup never follows them.
    Get-ChildItem -LiteralPath $fixture -Recurse -Force -Attributes ReparsePoint -ErrorAction SilentlyContinue |
        ForEach-Object { [IO.Directory]::Delete($_.FullName) }
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
