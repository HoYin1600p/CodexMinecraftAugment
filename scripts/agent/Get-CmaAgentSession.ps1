[CmdletBinding()]
param()

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$session = Get-CmaActiveSession
$events = Join-Path $session.sessionDirectory 'events.jsonl'
$commandDirectory = Join-Path $session.sessionDirectory 'commands'
$artifactDirectory = Join-Path $session.sessionDirectory 'artifacts'

[pscustomobject]@{
    SessionId = $session.sessionId
    Agent = $session.agent
    Purpose = $session.purpose
    StartedAtUtc = ([DateTimeOffset]$session.startedAtUtc).ToUniversalTime().ToString('o')
    Directory = $session.sessionDirectory
    EventCount = if (Test-Path $events) { @(Get-Content -LiteralPath $events).Count } else { 0 }
    CommandCount = if (Test-Path $commandDirectory) { @(Get-ChildItem -LiteralPath $commandDirectory -File).Count } else { 0 }
    ArtifactCount = if (Test-Path $artifactDirectory) { @(Get-ChildItem -LiteralPath $artifactDirectory -File -Recurse).Count } else { 0 }
}
