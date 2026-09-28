[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Command,
    [string]$WorkingDirectory
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$session = Get-CmaActiveSession
$repository = Get-CmaRepositoryRoot
if ([string]::IsNullOrWhiteSpace($WorkingDirectory)) {
    $WorkingDirectory = $repository
}
$resolvedWorkingDirectory = (Resolve-Path -LiteralPath $WorkingDirectory).Path
$startedUtc = [DateTimeOffset]::UtcNow
$startedLocal = [DateTimeOffset]::Now
$stamp = $startedUtc.ToString('yyyy-MM-ddTHH-mm-ss.fffZ')
$id = $stamp + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$transcriptPath = Join-Path $session.sessionDirectory (Join-Path 'commands' ($id + '.log'))

# If this wrapper is killed before command.end, close reconciles the command as interrupted by this identity.
$wrapperProcess = Get-Process -Id $PID
Write-CmaAgentEventInternal -Type 'command.start' -Message $Command -Data @{
    commandId = $id
    workingDirectory = $resolvedWorkingDirectory
    transcript = 'commands/' + (Split-Path -Leaf $transcriptPath)
    wrapperProcessId = $PID
    wrapperStartedUtc = $wrapperProcess.StartTime.ToUniversalTime().ToString('o')
}

$timer = [System.Diagnostics.Stopwatch]::StartNew()
$powerShellExecutable = $wrapperProcess.Path
$childScript = @"
`$ProgressPreference = 'SilentlyContinue'
if (Get-Variable -Name PSStyle -ErrorAction SilentlyContinue) {
    `$PSStyle.OutputRendering = 'PlainText'
}
`$global:LASTEXITCODE = 0
& {
$Command
}
`$cmaCommandSucceeded = `$?
`$cmaNativeExitCode = `$LASTEXITCODE
if (`$cmaNativeExitCode -is [int] -and `$cmaNativeExitCode -ne 0) {
    exit `$cmaNativeExitCode
}
if (-not `$cmaCommandSucceeded) {
    exit 1
}
"@
$encodedCommand = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($childScript))
$startInfo = New-Object System.Diagnostics.ProcessStartInfo
$startInfo.FileName = $powerShellExecutable
$startInfo.Arguments = "-NoLogo -NoProfile -NonInteractive -OutputFormat Text -EncodedCommand $encodedCommand"
$startInfo.WorkingDirectory = $resolvedWorkingDirectory
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
# Child commands resolve the same evidence context and shadow root as this wrapper.
foreach ($name in 'CMA_SESSION_CONTEXT', 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID', 'CMA_CODEX_WORKSPACES_ROOT') {
    $value = [Environment]::GetEnvironmentVariable($name)
    if (-not [string]::IsNullOrEmpty($value)) { $startInfo.EnvironmentVariables[$name] = $value }
}
$process = New-Object System.Diagnostics.Process
$process.StartInfo = $startInfo

try {
    if (-not $process.Start()) {
        throw 'Unable to start isolated PowerShell command process.'
    }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    $exitCode = $process.ExitCode
} catch {
    $stdout = ''
    $stderr = $_ | Out-String
    $exitCode = 1
} finally {
    $process.Dispose()
    $timer.Stop()
}

if (-not [string]::IsNullOrEmpty($stdout)) {
    Write-Output $stdout.TrimEnd("`r", "`n")
}
if (-not [string]::IsNullOrEmpty($stderr)) {
    [Console]::Error.Write($stderr)
}

# A command such as Finish-CmaWork can close and archive this session. Do not fail the
# command afterwards or write its end record into a different session.
$sessionStillActive = $false
try {
    $sessionStillActive = ([string](Get-CmaActiveSession).sessionId -eq [string]$session.sessionId)
} catch {
    $sessionStillActive = $false
}
if (-not $sessionStillActive) {
    [Console]::Error.WriteLine("CMA evidence session $($session.sessionId) closed during this command; its end record was not added to the archived session.")
    exit $exitCode
}

$header = [ordered]@{
    schemaVersion = 1
    commandId = $id
    sessionId = $session.sessionId
    startedAtUtc = $startedUtc.ToString('o')
    startedAtLocal = $startedLocal.ToString('o')
    workingDirectory = $resolvedWorkingDirectory
    command = $Command
    durationMilliseconds = $timer.ElapsedMilliseconds
    exitCode = $exitCode
    succeeded = ($exitCode -eq 0)
}
$transcript = @(
    ($header | ConvertTo-Json -Depth 10)
    '--- STDOUT ---'
    $stdout.TrimEnd("`r", "`n")
    '--- STDERR ---'
    $stderr.TrimEnd("`r", "`n")
) -join [Environment]::NewLine
Write-CmaUtf8Text -Path $transcriptPath -Text $transcript

Write-CmaAgentEventInternal -Type 'command.end' -Message $Command -Data @{
    commandId = $id
    durationMilliseconds = $timer.ElapsedMilliseconds
    exitCode = $exitCode
    succeeded = ($exitCode -eq 0)
    transcript = 'commands/' + (Split-Path -Leaf $transcriptPath)
}

if ($exitCode -ne 0) {
    exit $exitCode
}
