[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')

# Invoke-CmaLoggedCommand.ps1 -File: the script path, SHA-256, byte count, argument list and full text are logged in
# command.start, an exact copy is kept in the session, arguments bind like a real -File run, and the exit code
# propagates. Runs only against a private fixture shadow root; the caller's live session is never touched.
$repository = Get-CmaRepositoryRoot
$wrapper = Join-Path $repository 'scripts\agent\Invoke-CmaLoggedCommand.ps1'
$powerShell = (Get-Process -Id $PID).Path
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\logged-command-file-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$saved = @{}
foreach ($name in 'CMA_CODEX_WORKSPACES_ROOT', 'CMA_SESSION_CONTEXT', 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
}
$script:checks = 0
function Assert-File([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
    $script:checks++
}
function Invoke-Wrapper([string[]]$Arguments) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $powerShell
    foreach ($argument in @('-NoLogo', '-NoProfile', '-NonInteractive', '-File', $wrapper) + $Arguments) { $info.ArgumentList.Add($argument) }
    $info.WorkingDirectory = $repository
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($info)
    $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    return [pscustomobject]@{ exit = $process.ExitCode; out = $out.GetAwaiter().GetResult(); err = $err.GetAwaiter().GetResult() }
}

try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    $env:CMA_SESSION_CONTEXT = 'logged-command-file-test'
    & (Join-Path $repository 'scripts\agent\Start-CmaAgentSession.ps1') -Agent 'file-test' -Purpose 'wrapper -File logging' | Out-Null
    $session = Get-CmaActiveSession

    # A script with an apostrophe in its argument and a named parameter, so quoting and binding are exercised.
    $scriptPath = Join-Path $fixture 'probe script.ps1'
    $scriptText = @'
param([string]$Name = 'none', [string[]]$Rest = @(), [int]$ExitWith = 0)
Write-Output "name=$Name"
Write-Output ("rest=" + ($Rest -join '|'))
[Console]::Error.WriteLine('probe-stderr')
exit $ExitWith
'@
    [IO.File]::WriteAllText($scriptPath, $scriptText, [Text.UTF8Encoding]::new($false))
    $expectedHash = (Get-FileHash -LiteralPath $scriptPath -Algorithm SHA256).Hash.ToLowerInvariant()

    $run = Invoke-Wrapper @('-File', $scriptPath, '-Name', "it's here")
    Assert-File ($run.exit -eq 0) "-File run exits 0 (got $($run.exit)): $($run.err)"
    Assert-File ($run.out -match "name=it's here") 'named parameter and apostrophe argument reach the script'
    Assert-File ($run.err -match 'probe-stderr') 'script stderr is passed through'

    $events = @(Read-CmaSessionEvents -Session $session)
    $start = @($events | Where-Object { $_.type -eq 'command.start' })[-1]
    $end = @($events | Where-Object { $_.type -eq 'command.end' })[-1]
    Assert-File ($start.data.script.sha256 -eq $expectedHash) 'command.start records the script SHA-256'
    Assert-File ($start.data.script.path -eq (Resolve-Path -LiteralPath $scriptPath).Path) 'command.start records the resolved script path'
    Assert-File ($start.data.script.bytes -eq (Get-Item -LiteralPath $scriptPath).Length) 'command.start records the byte count'
    Assert-File (@($start.data.script.argumentList) -join ',' -eq "-Name,it's here") 'command.start records the argument list (trailing form)'
    Assert-File ($start.message.Contains('param([string]$Name') -and $start.message.Contains($expectedHash)) 'logged command text carries the script text and hash'
    Assert-File ($start.message.StartsWith("& '")) 'logged command text starts with the invocation line'
    $copy = Join-Path $session.sessionDirectory $start.data.script.copy
    Assert-File ((Test-Path -LiteralPath $copy) -and (Get-FileHash -LiteralPath $copy -Algorithm SHA256).Hash.ToLowerInvariant() -eq $expectedHash) 'the session keeps a byte-identical copy of the script'
    Assert-File ($end.data.exitCode -eq 0 -and $end.data.commandId -eq $start.data.commandId) 'command.end pairs with command.start'
    $transcript = Get-Content -LiteralPath (Join-Path $session.sessionDirectory $end.data.transcript) -Raw
    Assert-File ($transcript.Contains($expectedHash) -and $transcript.Contains('name=it')) 'transcript header names the script and holds stdout'

    $run = Invoke-Wrapper @('-File', $scriptPath, '-ArgumentList', 'plain value', '-ExitWith', '7')
    Assert-File ($run.exit -eq 7 -and $run.out -match 'name=plain value') "script exit code propagates and -ArgumentList plus trailing arguments combine (got $($run.exit)): $($run.out)"
    $end = @(Read-CmaSessionEvents -Session $session | Where-Object { $_.type -eq 'command.end' })[-1]
    Assert-File ($end.data.exitCode -eq 7 -and -not $end.data.succeeded) 'command.end records the failing exit code'

    # Argument styles from workflow-gap reports 303a7141 and ca6683a0: a PowerShell-style list given to `pwsh -File`
    # arrives as one literal string (or space-split quoted fragments); the wrapper must hand the script real arguments.
    $argsProbe = Join-Path $fixture 'args probe.ps1'
    [IO.File]::WriteAllText($argsProbe, 'Write-Output ("args=" + (ConvertTo-Json -Compress -InputObject @($args)))', [Text.UTF8Encoding]::new($false))
    function Get-ProbeArgs($run) {
        if ($run.out -notmatch 'args=(\[.*\])') { throw "FAILED: probe printed no arguments (exit $($run.exit)): $($run.out) $($run.err)" }
        return @(ConvertFrom-Json -InputObject $Matches[1] -NoEnumerate)
    }
    $expected = '-Instance|Test Fabric Instance|-Loader|fabric'
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentList', "'-Instance','Test Fabric Instance','-Loader','fabric'")
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq $expected) "single quoted list string becomes separate arguments (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentList', "'-Instance','Test", 'Fabric', "Instance','-Loader','fabric'")
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq $expected) "space-split quoted fragments are rejoined (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentList', 'a,b,c')
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq 'a|b|c') "comma-joined value is split (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentList', "'a,b'")
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq 'a,b') "a quoted value keeps its comma (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentList', 'one value with spaces')
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq 'one value with spaces') "a plain value with spaces stays one argument (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentListJson', '["-Instance","Test Fabric Instance","it''s"]', '-Loader', 'fabric')
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq "-Instance|Test Fabric Instance|it's|-Loader|fabric") "-ArgumentListJson comes first and trailing arguments follow (got $($run.out))"
    $run = Invoke-Wrapper @('-File', $argsProbe, '-ArgumentListJson', '{"a":1}')
    Assert-File ($run.exit -ne 0) 'a non-array -ArgumentListJson is rejected'
    # In-process call with a real array, as from a PowerShell prompt.
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $powerShell
    foreach ($argument in @('-NoLogo', '-NoProfile', '-NonInteractive', '-Command',
            "& '$($wrapper.Replace("'", "''"))' -File '$($argsProbe.Replace("'", "''"))' -ArgumentList '-Instance','Test Fabric Instance','-Loader','fabric'")) { $info.ArgumentList.Add($argument) }
    $info.WorkingDirectory = $repository; $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($info)
    $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $run = [pscustomobject]@{ exit = $process.ExitCode; out = $out.GetAwaiter().GetResult(); err = $err.GetAwaiter().GetResult() }
    Assert-File ((Get-ProbeArgs $run) -join '|' -eq $expected) "a real PowerShell array reaches the script intact (got $($run.out) $($run.err))"

    # -Command still works unchanged, and the two modes are exclusive.
    $run = Invoke-Wrapper @('-Command', 'Write-Output command-mode')
    Assert-File ($run.exit -eq 0 -and $run.out -match 'command-mode') '-Command still works'
    $run = Invoke-Wrapper @('-Command', 'Write-Output x', '-File', $scriptPath)
    Assert-File ($run.exit -ne 0) '-Command and -File together are rejected'
    $run = Invoke-Wrapper @('-File', (Join-Path $fixture 'missing.ps1'))
    Assert-File ($run.exit -ne 0) 'a missing script is rejected'
    $notScript = Join-Path $fixture 'notes.txt'
    [IO.File]::WriteAllText($notScript, 'x')
    $run = Invoke-Wrapper @('-File', $notScript)
    Assert-File ($run.exit -ne 0) 'a non-.ps1 file is rejected'

    [ordered]@{ valid = $true; checks = $script:checks } | ConvertTo-Json
} finally {
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
