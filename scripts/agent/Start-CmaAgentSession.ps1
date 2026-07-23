[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Agent,
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Purpose
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$repository = Get-CmaRepositoryRoot
$evidenceRoot = Get-CmaEvidenceRoot
$activeFile = Get-CmaActiveSessionFile
if (Test-Path -LiteralPath $activeFile) {
    $active = Get-Content -LiteralPath $activeFile -Raw
    throw "A CMA evidence session is already active. Close it before starting another: $active"
}

$now = [DateTimeOffset]::UtcNow
$agentSafe = ConvertTo-CmaSafeName -Value $Agent -MaximumLength 32
$purposeSafe = ConvertTo-CmaSafeName -Value $Purpose -MaximumLength 48
$sessionId = $now.ToString('yyyy-MM-ddTHH-mm-ss.fffZ') + '-' + $agentSafe + '-' + $purposeSafe
$sessionDirectory = Join-Path $evidenceRoot (Join-Path 'work' $sessionId)
[System.IO.Directory]::CreateDirectory((Join-Path $sessionDirectory 'commands')) | Out-Null
[System.IO.Directory]::CreateDirectory((Join-Path $sessionDirectory 'artifacts')) | Out-Null

$branch = (& git -C $repository branch --show-current 2>&1 | Out-String).Trim()
$commit = (& git -C $repository rev-parse HEAD 2>&1 | Out-String).Trim()
$metadata = [ordered]@{
    schemaVersion = 1
    sessionId = $sessionId
    agent = $Agent
    purpose = $Purpose
    startedAtUtc = $now.ToString('o')
    startedAtLocal = [DateTimeOffset]::Now.ToString('o')
    timeZone = [TimeZoneInfo]::Local.Id
    repository = $repository
    branch = $branch
    startingCommit = $commit
    machine = $env:COMPUTERNAME
    user = $env:USERNAME
    processId = $PID
    powerShellVersion = $PSVersionTable.PSVersion.ToString()
}
Write-CmaUtf8Text -Path (Join-Path $sessionDirectory 'metadata.json') `
    -Text ($metadata | ConvertTo-Json -Depth 10)

$state = [ordered]@{
    schemaVersion = 1
    sessionId = $sessionId
    agent = $Agent
    purpose = $Purpose
    sessionDirectory = $sessionDirectory
    startedAtUtc = $now.ToString('o')
}
Write-CmaUtf8Text -Path $activeFile -Text ($state | ConvertTo-Json -Depth 10)

$startState = @(
    'COMMAND: git status --short --branch'
    (& git -C $repository status --short --branch 2>&1 | Out-String).TrimEnd()
    ''
    'COMMAND: git log -5 --oneline --decorate'
    (& git -C $repository log -5 --oneline --decorate 2>&1 | Out-String).TrimEnd()
    ''
    'COMMAND: git diff --stat'
    (& git -C $repository diff --stat 2>&1 | Out-String).TrimEnd()
) -join [Environment]::NewLine
Write-CmaUtf8Text -Path (Join-Path $sessionDirectory 'git-start.txt') -Text $startState

Write-CmaAgentEventInternal -Type 'session.start' -Message $Purpose -Data @{
    branch = $branch
    startingCommit = $commit
    bootstrapCommands = @('git status --short --branch', 'git log -5 --oneline --decorate', 'git diff --stat')
}

Write-Output "Started CMA agent evidence session: $sessionId"
Write-Output "Evidence directory: $sessionDirectory"
Write-Output 'Run repository commands through Invoke-CmaLoggedCommand.ps1.'
