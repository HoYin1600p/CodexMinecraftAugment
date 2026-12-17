[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')

# Killed wrappers, interrupted-command reconciliation at close, stale-session detection and owner-approved
# stale close. Runs only against a private fixture shadow root; the caller's live session is never touched.
$repository = Get-CmaRepositoryRoot
$agentRoot = Join-Path $repository 'scripts\agent'
$powerShell = (Get-Process -Id $PID).Path
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\interrupted-commands-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$saved = @{}
foreach ($name in 'CMA_CODEX_WORKSPACES_ROOT', 'CMA_SESSION_CONTEXT', 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
}
$script:checks = 0
function Assert-Interrupted([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
    $script:checks++
}
function Assert-Throws([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-Interrupted $rejected $Message
}
function Use-Context([string]$Context) { $env:CMA_SESSION_CONTEXT = $Context }
function Start-Wrapper([string]$Command) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $powerShell
    $info.Arguments = "-NoLogo -NoProfile -NonInteractive -File `"$(Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1')`" -Command `"$Command`""
    $info.WorkingDirectory = $repository
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    return [Diagnostics.Process]::Start($info)
}
function Wait-OpenCommand($Session, [int]$Count) {
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    while (@(Get-CmaOpenCommands -Session $Session).Count -lt $Count) {
        if ([DateTime]::UtcNow -gt $deadline) { throw 'Timed out waiting for command.start.' }
        Start-Sleep -Milliseconds 200
    }
}
function Set-EventsAge($Session, [int]$Hours) {
    $path = Join-Path $Session.sessionDirectory 'events.jsonl'
    $lines = @(Get-Content -LiteralPath $path | ForEach-Object {
        $eventRecord = $_ | ConvertFrom-Json
        $eventRecord.timestampUtc = (ConvertTo-CmaInstant $eventRecord.timestampUtc).AddHours(-$Hours).ToString('o')
        $eventRecord | ConvertTo-Json -Depth 20 -Compress
    })
    Write-CmaUtf8Text -Path $path -Text (($lines -join [Environment]::NewLine) + [Environment]::NewLine)
}
function Get-ArchivedEvents([string]$SessionId) {
    $root = Join-Path (Get-CmaShadowWorkspace) 'artifacts\agent-archives'
    $record = @(Get-Content -LiteralPath (Join-Path $root 'index.jsonl') | ForEach-Object { $_ | ConvertFrom-Json } | Where-Object { $_.sessionId -eq $SessionId })
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead((Join-Path $root $record[0].archive))
    try {
        $reader = New-Object IO.StreamReader(($zip.Entries | Where-Object { $_.FullName -eq 'events.jsonl' }).Open())
        try { return @($reader.ReadToEnd() -split "`r?`n" | Where-Object { $_ } | ForEach-Object { $_ | ConvertFrom-Json }) } finally { $reader.Dispose() }
    } finally { $zip.Dispose() }
}

$running = @()
try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    foreach ($name in 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') { [Environment]::SetEnvironmentVariable($name, $null) }
    $null = Get-CmaShadowWorkspace

    # A completed command records its wrapper identity and ends normally.
    Use-Context 'ctx-a'
    & (Join-Path $agentRoot 'Start-CmaAgentSession.ps1') -Agent 'fixture-a' -Purpose 'interrupted commands' | Out-Null
    $sessionA = Get-CmaActiveSession
    & (Join-Path $agentRoot 'Invoke-CmaLoggedCommand.ps1') -Command "'done'" | Out-Null
    $start = @(Read-CmaSessionEvents -Session $sessionA | Where-Object type -eq 'command.start')[-1]
    Assert-Interrupted ($start.data.wrapperProcessId -gt 0 -and $start.data.wrapperStartedUtc) 'command.start records the wrapper identity'
    Assert-Interrupted (@(Get-CmaOpenCommands -Session $sessionA).Count -eq 0) 'a completed command is not open'

    # A killed wrapper leaves an open command whose wrapper is detectably gone.
    $killed = Start-Wrapper 'Start-Sleep -Seconds 120'
    Wait-OpenCommand $sessionA 1
    $killed.Kill($true); $killed.WaitForExit(); $killed.Dispose()
    $open = @(Get-CmaOpenCommands -Session $sessionA)
    Assert-Interrupted ($open.Count -eq 1 -and $open[0].alive -eq $false) 'killed wrapper is reported dead'
    # A pre-identity record cannot be proven alive or dead.
    Write-CmaAgentEventInternal -Type 'command.start' -Message 'legacy long command' -Data @{ commandId = 'legacy-1'; transcript = 'commands/legacy-1.log' }
    Assert-Interrupted (@(Get-CmaOpenCommands -Session $sessionA | Where-Object { $_.commandId -eq 'legacy-1' -and $null -eq $_.alive }).Count -eq 1) 'legacy start has unknown liveness'
    # A live wrapper stays open through close.
    $live = Start-Wrapper 'Start-Sleep -Seconds 120'; $running += $live
    Wait-OpenCommand $sessionA 3
    Assert-Interrupted (@(Get-CmaOpenCommands -Session $sessionA | Where-Object { $_.alive -eq $true }).Count -eq 1) 'live wrapper is reported alive'

    & (Join-Path $agentRoot 'Close-CmaAgentSession.ps1') -Summary 'fixture close' 2>$null | Out-Null
    Assert-Interrupted (-not (Test-Path -LiteralPath (Get-CmaContextSessionFile))) 'close released the pointer'
    $archived = Get-ArchivedEvents $sessionA.sessionId
    $ends = @($archived | Where-Object { $_.type -eq 'command.end' -and $_.data.PSObject.Properties['interrupted'] })
    Assert-Interrupted ($ends.Count -eq 2) "two interrupted command.end records were added (got $($ends.Count))"
    Assert-Interrupted (@($ends | Where-Object { $_.data.reason -eq 'wrapper_terminated' }).Count -eq 1 -and
        @($ends | Where-Object { $_.data.reason -eq 'wrapper_identity_unrecorded' }).Count -eq 1) 'interrupted reasons distinguish killed and unknown wrappers'
    Assert-Interrupted (@($ends | Where-Object { $_.data.succeeded -eq $false -and $null -eq $_.data.exitCode }).Count -eq 2) 'interrupted commands are not successes'
    $sessionEnd = @($archived | Where-Object type -eq 'session.end')[0]
    Assert-Interrupted (@($sessionEnd.data.interruptedCommands).Count -eq 2 -and @($sessionEnd.data.runningCommandsAtClose).Count -eq 1) 'session.end lists interrupted and running commands'
    $live.Kill($true); $live.WaitForExit()

    # Stale detection: another context, idle past the threshold, no live wrapper.
    Use-Context 'ctx-b'
    & (Join-Path $agentRoot 'Start-CmaAgentSession.ps1') -Agent 'fixture-b' -Purpose 'abandoned' | Out-Null
    $sessionB = Get-CmaActiveSession
    $dead = Start-Wrapper 'Start-Sleep -Seconds 120'
    Wait-OpenCommand $sessionB 1
    $dead.Kill($true); $dead.WaitForExit(); $dead.Dispose()
    Set-EventsAge $sessionB 3
    Use-Context 'ctx-d'
    & (Join-Path $agentRoot 'Start-CmaAgentSession.ps1') -Agent 'fixture-d' -Purpose 'busy but old' | Out-Null
    $sessionD = Get-CmaActiveSession
    $busy = Start-Wrapper 'Start-Sleep -Seconds 120'; $running += $busy
    Wait-OpenCommand $sessionD 1
    Set-EventsAge $sessionD 3

    Use-Context 'ctx-c'
    $stale = @(Get-CmaStaleSessions)
    Assert-Interrupted ($stale.Count -eq 1 -and $stale[0].sessionId -eq $sessionB.sessionId -and $stale[0].openCommands -eq 1) 'only the idle session without a live command is stale'
    & (Join-Path $agentRoot 'Start-CmaAgentSession.ps1') -Agent 'fixture-c' -Purpose 'observer' | Out-Null
    $report = & $powerShell -NoLogo -NoProfile -NonInteractive -File (Join-Path $agentRoot 'Get-CmaAgentSession.ps1') 2>&1 | Out-String
    Assert-Interrupted ($report.Contains($sessionB.sessionId) -and -not $report.Contains($sessionD.sessionId)) 'startup session report warns about the stale session only'
    Assert-Throws { & (Join-Path $agentRoot 'Close-CmaAgentSession.ps1') -Summary 'x' -SessionId $sessionB.sessionId } 'stale close requires owner approval'
    Assert-Throws { & (Join-Path $agentRoot 'Close-CmaAgentSession.ps1') -Summary 'x' -SessionId $sessionD.sessionId -OwnerApprovedStaleClose } 'a session with a live command is never closed as stale'
    $ownId = (Get-CmaActiveSession).sessionId
    Assert-Throws { & (Join-Path $agentRoot 'Close-CmaAgentSession.ps1') -Summary 'x' -SessionId $ownId -OwnerApprovedStaleClose } 'own session is not closed through the stale path'
    Assert-Interrupted (Test-Path -LiteralPath (Get-CmaContextSessionFile)) 'rejected stale closes left the caller session active'

    & (Join-Path $agentRoot 'Close-CmaAgentSession.ps1') -Summary 'owner-approved stale close' -Outcome partial -SessionId $sessionB.sessionId -OwnerApprovedStaleClose 2>$null | Out-Null
    $archivedB = Get-ArchivedEvents $sessionB.sessionId
    $endB = @($archivedB | Where-Object type -eq 'session.end')[0]
    Assert-Interrupted ($endB.data.staleClose.ownerApproved -eq $true -and @($endB.data.interruptedCommands).Count -eq 1) 'stale close records approval and the interrupted command'
    Assert-Interrupted (@(Get-ChildItem -LiteralPath (Join-Path (Get-CmaEvidenceRoot) 'active') -Filter '*.json' | Where-Object {
        (Get-Content $_.FullName -Raw | ConvertFrom-Json).sessionId -eq $sessionB.sessionId }).Count -eq 0) 'stale pointer released'
    Assert-Interrupted (Test-Path -LiteralPath (Get-CmaContextSessionFile)) 'caller session untouched by the stale close'
    Assert-Interrupted (@(Read-CmaSessionEvents -Session (Get-CmaActiveSession) | Where-Object type -eq 'session.end').Count -eq 0) 'no events leaked into the caller session'

    [pscustomobject]@{ valid = $true; checks = $script:checks; fixture = $fixture } | ConvertTo-Json
} finally {
    foreach ($process in $running) { try { if (-not $process.HasExited) { $process.Kill($true) } } catch {} }
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}
