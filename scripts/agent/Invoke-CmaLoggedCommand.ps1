[CmdletBinding(DefaultParameterSetName = 'Command')]
param(
    [Parameter(Mandatory = $true, ParameterSetName = 'Command')][ValidateNotNullOrEmpty()][string]$Command,
    # Alternative to -Command: run a .ps1 file (with -ArgumentList) so a long script needs no quoting. The wrapper
    # records the path, byte count, SHA-256 and the full script text in command.start, and keeps a copy of the exact
    # bytes it ran at commands/<id>.script.ps1 in the evidence session.
    [Parameter(Mandatory = $true, ParameterSetName = 'File')][ValidateNotNullOrEmpty()][string]$File,
    # Arguments for the script. From PowerShell pass `-ArgumentList '-Name','x'`. From pwsh -File or Bash, where a value
    # starting with '-' cannot follow -ArgumentList, put the script's own arguments last with no keyword
    # (`-File x.ps1 -Name x`): every unmatched token is collected in order and passed on, after any -ArgumentList values.
    [Parameter(ParameterSetName = 'File')][string[]]$ArgumentList = @(),
    [Parameter(ParameterSetName = 'File', ValueFromRemainingArguments = $true)][string[]]$ScriptArguments = @(),
    # Unambiguous alternative to -ArgumentList for any invocation style: a JSON array of strings, for example
    # '["-Instance","CMA 26 Fabric"]'. Its values come first, then -ArgumentList, then the trailing arguments.
    [Parameter(ParameterSetName = 'File')][string]$ArgumentListJson = '',
    [string]$WorkingDirectory
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

# Under `pwsh -File` (and through some shells) a PowerShell-style list such as -ArgumentList '-Instance','CMA 26 Fabric'
# arrives as ONE literal string with its quotes and commas ('-Instance','CMA 26 Fabric'), or split on spaces into quoted
# fragments. Rebuild the intended list from that text. A real array (in-process call) is returned untouched. A single
# comma-joined value (a,b,c) is split; quote a value ('a,b') to keep its comma.
function ConvertFrom-CmaArgumentListText {
    param([string]$Text)
    $items = [System.Collections.Generic.List[string]]::new()
    $length = $Text.Length
    $index = 0
    while ($index -lt $length) {
        while ($index -lt $length -and ($Text[$index] -eq ',' -or [char]::IsWhiteSpace($Text[$index]))) { $index++ }
        if ($index -ge $length) { break }
        $builder = [System.Text.StringBuilder]::new()
        $quote = $Text[$index]
        if ($quote -eq "'" -or $quote -eq '"') {
            $index++
            while ($index -lt $length) {
                $character = $Text[$index]
                if ($character -eq $quote) {
                    if ($index + 1 -lt $length -and $Text[$index + 1] -eq $quote) { [void]$builder.Append($quote); $index += 2; continue }
                    $index++
                    break
                }
                [void]$builder.Append($character)
                $index++
            }
            # Lenient about stray text between a closing quote and the next comma.
            while ($index -lt $length -and $Text[$index] -ne ',') { [void]$builder.Append($Text[$index]); $index++ }
        } else {
            while ($index -lt $length -and $Text[$index] -ne ',') { [void]$builder.Append($Text[$index]); $index++ }
        }
        $items.Add($builder.ToString().Trim())
    }
    return @($items)
}

function Resolve-CmaArgumentList {
    param([string[]]$ListValues, [string[]]$TrailingValues)
    $listValues = @($ListValues | Where-Object { $null -ne $_ })
    $trailingValues = @($TrailingValues | Where-Object { $null -ne $_ })
    $startsQuoted = $listValues.Count -gt 0 -and ([string]$listValues[0]).TrimStart() -match '^[''"]'
    if ($startsQuoted) {
        $joined = (@($listValues) + @($trailingValues)) -join ' '
        if ($joined.Contains(',')) {
            return @(ConvertFrom-CmaArgumentListText -Text $joined)
        }
    }
    if ($listValues.Count -eq 1 -and ([string]$listValues[0]).Contains(',')) {
        return @(@(ConvertFrom-CmaArgumentListText -Text ([string]$listValues[0])) + $trailingValues)
    }
    return @($listValues + $trailingValues)
}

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

# -File mode: the logged command text is the invocation line plus the script text, so everything that reads
# command.start (instance-name detection at finish, audits) sees what the script does, like a -Command string.
$scriptInfo = $null
if ($PSCmdlet.ParameterSetName -eq 'File') {
    $resolvedFile = (Resolve-Path -LiteralPath $File -ErrorAction Stop).Path
    if (-not (Test-Path -LiteralPath $resolvedFile -PathType Leaf) -or [IO.Path]::GetExtension($resolvedFile) -ne '.ps1') {
        throw "-File must name an existing .ps1 script: $File"
    }
    $scriptBytes = [IO.File]::ReadAllBytes($resolvedFile)
    $scriptHash = ([BitConverter]::ToString([Security.Cryptography.SHA256]::HashData($scriptBytes))).Replace('-', '').ToLowerInvariant()
    $scriptCopyRelative = 'commands/' + $id + '.script.ps1'
    $scriptCopyPath = Join-Path $session.sessionDirectory $scriptCopyRelative
    [IO.Directory]::CreateDirectory((Split-Path -Parent $scriptCopyPath)) | Out-Null
    [IO.File]::WriteAllBytes($scriptCopyPath, $scriptBytes)
    $jsonArguments = @()
    if (-not [string]::IsNullOrWhiteSpace($ArgumentListJson)) {
        try { $parsedArguments = ConvertFrom-Json -InputObject $ArgumentListJson -NoEnumerate }
        catch { throw "-ArgumentListJson must be a JSON array of strings: $($_.Exception.Message)" }
        if ($parsedArguments -isnot [System.Array]) { throw '-ArgumentListJson must be a JSON array of strings.' }
        foreach ($item in $parsedArguments) {
            if ($item -isnot [string]) { throw '-ArgumentListJson must contain only strings.' }
        }
        $jsonArguments = @($parsedArguments | ForEach-Object { [string]$_ })
    }
    $ArgumentList = @(@($jsonArguments) + @(Resolve-CmaArgumentList -ListValues @($ArgumentList) -TrailingValues @($ScriptArguments)))
    $quotedArguments = @($ArgumentList | ForEach-Object { "'" + ([string]$_).Replace("'", "''") + "'" }) -join ' '
    $invocation = "& '" + $resolvedFile.Replace("'", "''") + "'" + $(if ($quotedArguments) { ' ' + $quotedArguments } else { '' })
    $scriptText = [Text.UTF8Encoding]::new($false).GetString($scriptBytes).TrimStart([char]0xFEFF)
    $Command = $invocation + [Environment]::NewLine + "# script sha256: $scriptHash bytes: $($scriptBytes.Length) copy: $scriptCopyRelative" +
        [Environment]::NewLine + $scriptText
    $scriptInfo = [ordered]@{
        path = $resolvedFile
        sha256 = $scriptHash
        bytes = $scriptBytes.Length
        copy = $scriptCopyRelative
        argumentList = @($ArgumentList)
    }
}

# If this wrapper is killed before command.end, close reconciles the command as interrupted by this identity.
$wrapperProcess = Get-Process -Id $PID
Write-CmaAgentEventInternal -Type 'command.start' -Message $Command -Data @{
    commandId = $id
    workingDirectory = $resolvedWorkingDirectory
    transcript = 'commands/' + (Split-Path -Leaf $transcriptPath)
    script = $scriptInfo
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
if ($null -ne $scriptInfo) {
    # Real -File semantics (named parameters bind, the script's exit code is the exit code); ArgumentList quotes safely.
    foreach ($argument in @('-NoLogo', '-NoProfile', '-NonInteractive', '-OutputFormat', 'Text', '-File', $scriptInfo.path) + @($ArgumentList)) {
        $startInfo.ArgumentList.Add([string]$argument)
    }
} else {
    $startInfo.Arguments = "-NoLogo -NoProfile -NonInteractive -OutputFormat Text -EncodedCommand $encodedCommand"
}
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
    script = $scriptInfo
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
