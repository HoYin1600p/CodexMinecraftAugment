[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Agent,
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Purpose
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$repository = Get-CmaRepositoryRoot
$evidenceRoot = Get-CmaEvidenceRoot
$context = Get-CmaSessionContext
$activeFile = Get-CmaActiveSessionFile
Assert-CmaNoReparsePoint -Path $activeFile
if (Test-Path -LiteralPath $activeFile) {
    $active = Get-Content -LiteralPath $activeFile -Raw
    throw "A CMA evidence session is already active for this context. Close it before starting another: $active"
}
$pointerFile = Get-CmaContextSessionFile

$now = [DateTimeOffset]::UtcNow
$agentSafe = ConvertTo-CmaSafeName -Value $Agent -MaximumLength 32
$purposeSafe = ConvertTo-CmaSafeName -Value $Purpose -MaximumLength 48
$sessionId = $now.ToString('yyyy-MM-ddTHH-mm-ss.fffZ') + '-' + $agentSafe + '-' + $purposeSafe + '-' +
    [Guid]::NewGuid().ToString('N').Substring(0, 8)
$sessionDirectory = Join-Path $evidenceRoot (Join-Path 'work' $sessionId)
# Reject redirected parents before claiming a context or creating any session files.
Assert-CmaNoReparsePoint -Path $pointerFile
Assert-CmaNoReparsePoint -Path $sessionDirectory
if (Test-Path -LiteralPath $sessionDirectory) {
    throw "Refusing to reuse an existing evidence directory: $sessionDirectory"
}

$state = [ordered]@{
    schemaVersion = 2
    sessionId = $sessionId
    agent = $Agent
    purpose = $Purpose
    sessionDirectory = $sessionDirectory
    startedAtUtc = $now.ToString('o')
    contextKind = $context.kind
    contextKey = $context.key
    checkoutSha256 = $context.checkoutSha256
}
# Claim the context before writing any evidence, so a losing concurrent start leaves nothing behind.
try {
    New-CmaUtf8TextFile -Path $pointerFile -Text ($state | ConvertTo-Json -Depth 10)
} catch {
    throw "A CMA evidence session is already active or starting for this context; this start wrote no evidence. $($_.Exception.Message)"
}

try {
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
        processId = $PID
        powerShellVersion = $PSVersionTable.PSVersion.ToString()
        sessionContext = [ordered]@{ kind = $context.kind; key = $context.key }
    }
    Write-CmaUtf8Text -Path (Join-Path $sessionDirectory 'metadata.json') `
        -Text ($metadata | ConvertTo-Json -Depth 10)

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
        contextKind = $context.kind
        bootstrapCommands = @('git status --short --branch', 'git log -5 --oneline --decorate', 'git diff --stat')
    }
} catch {
    # Release only the claim this start made; any partial evidence directory is retained.
    try {
        if ([string](Read-CmaSessionPointer -Path $pointerFile).sessionId -eq $sessionId) {
            Remove-Item -LiteralPath $pointerFile -Force
        }
    } catch { }
    throw
}

Write-Output "Started CMA agent evidence session: $sessionId"
Write-Output "Evidence directory: $sessionDirectory"
Write-Output 'Run repository commands through Invoke-CmaLoggedCommand.ps1.'
