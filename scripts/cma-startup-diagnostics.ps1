[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$GameRoot,
    [string]$InstancePath = '',
    # Start of a launch attempt this caller made. Without it crash reports and latest.log are not assessed,
    # because nothing proves they belong to a current attempt.
    [string]$AttemptStartedUtc = '',
    # Result of -CaptureLogBaseline taken just before the launch; it dates latest.log content reliably.
    [object]$LogBaseline = $null,
    [switch]$CaptureLogBaseline,
    [ValidateSet('Json', 'Object')]
    [string]$Format = 'Json',
    # Test seams: a fixed process table (ProcessId, ParentProcessId, Name, CommandLine, CreationDate) and
    # window titles keyed by process id. Live use reads Win32_Process (Get-Process off Windows) without changing them.
    [object[]]$ProcessSnapshot = $null,
    [hashtable]$WindowTitles = $null,
    [ValidateRange(1, 8)]
    [int]$ParentChainDepth = 4,
    # Game JVM this attempt already observed running (a readiness loop passes it back). When it is gone and the
    # bridge never came up, the client exited during startup, for example after a Mixin apply failure that writes
    # no crash report.
    [ValidateRange(0, [int]::MaxValue)]
    [int]$ObservedGameProcessId = 0,
    # Test seam: updater window content keyed by process id ({title, texts, buttons[{name, enabled}], hasProgressBar}),
    # used instead of reading the live window with UI Automation.
    [hashtable]$UpdaterWindowContent = $null
)

# Read-only startup diagnostics for one selected instance. This script never accepts, dismisses, focuses,
# closes or signals a window or process, and never writes configuration, tokens or game files.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-updater-window.ps1')

$maxCrashReportBytes = 16384
$maxLogTailBytes = 65536
$maxConfigBytes = 65536
$maxFreshCrashReports = 3
$maxListedCrashReports = 50
$maxLogMatches = 5
$unsupPattern = '(?i)unsup[^\\/"\s;=]*\.jar|com\.unascribed\.sup'
$gameJvmPattern = '(?i)org\.(prismlauncher|multimc)\.EntryPoint|--gameDir\b|cpw\.mods\.|net\.minecraft\.client\.main'

$GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
if (-not [string]::IsNullOrWhiteSpace($InstancePath)) {
    $InstancePath = [System.IO.Path]::GetFullPath($InstancePath)
}
$attemptStarted = if ([string]::IsNullOrWhiteSpace($AttemptStartedUtc)) { $null } else {
    [DateTimeOffset]::Parse(
        $AttemptStartedUtc,
        [System.Globalization.CultureInfo]::InvariantCulture,
        [System.Globalization.DateTimeStyles]::AssumeUniversal
    ).ToUniversalTime()
}
$logHeadBytes = 512
$forgeLogTimestamp = '^\[(\d{2}[A-Za-z]{3}\d{4} \d{2}:\d{2}:\d{2}\.\d{3})\]'
$instancePaths = @($GameRoot) + @($InstancePath | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })

function Get-PropertyValue {
    param($Object, [string]$Name)
    if ($null -eq $Object) { return $null }
    if ($Object -is [System.Collections.IDictionary]) {
        if ($Object.Contains($Name)) { return $Object[$Name] }
        return $null
    }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    return $property.Value
}

function ConvertTo-PathPattern {
    param([string]$Path)
    $parts = $Path.TrimEnd('\', '/') -split '[\\/]+'
    return '(?i)' + (($parts | ForEach-Object { [regex]::Escape($_) }) -join '[\\/]+')
}

# Every string returned from files or window titles passes through here: instance paths, user names,
# credentials, e-mail addresses and identifiers are replaced and the text is truncated.
function Protect-DiagnosticText {
    param([string]$Text, [int]$MaxLength = 240)
    if ([string]::IsNullOrEmpty($Text)) { return '' }
    $value = $Text -replace '[\r\n\t]+', ' '
    $value = [regex]::Replace($value, (ConvertTo-PathPattern $GameRoot), '<gameRoot>')
    if (-not [string]::IsNullOrWhiteSpace($InstancePath)) {
        $value = [regex]::Replace($value, (ConvertTo-PathPattern $InstancePath), '<instance>')
    }
    $value = $value -replace '(?i)(--(accessToken|session|uuid|xuid|clientId|username)\s+)\S+', '$1<redacted>'
    $value = $value -replace '(?i)\bbearer\s+\S+', 'Bearer <redacted>'
    $value = $value -replace '(?i)\b(access_?token|refresh_?token|token|password|passwd|secret|authorization|session_?id)(["'']?\s*[:=]\s*)\S+', '$1$2<redacted>'
    $value = $value -replace 'eyJ[\w-]+\.[\w-]+\.[\w-]*', '<redacted-jwt>'
    $value = $value -replace '\b[A-Za-z0-9_-]{43}\b', '<redacted-token>'
    $value = $value -replace '(?i)\b[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}\b', '<redacted-id>'
    $value = $value -replace '(?i)\b[\w.+-]+@[\w-]+(\.[\w-]+)+\b', '<redacted-email>'
    $value = $value -replace '(?i)([A-Z]:[\\/]+Users[\\/]+)[^\\/\s"'':;]+', '$1<user>'
    $value = $value -replace '(?i)(/(home|Users)/)[^/\s"'':;]+', '$1<user>'
    $value = $value -replace '(?i)(Setting user:\s*)\S+', '$1<redacted>'
    $value = $value.Trim()
    if ($value.Length -gt $MaxLength) { $value = $value.Substring(0, $MaxLength) + '...' }
    return $value
}

function Open-SharedRead {
    param([string]$Path)
    $share = [System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete
    return [System.IO.FileStream]::new($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, $share)
}

function Get-HeadSha256 {
    param([string]$Path, [int]$Count)
    $stream = Open-SharedRead $Path
    try {
        $buffer = [byte[]]::new($Count)
        $read = 0
        while ($read -lt $Count) {
            $chunk = $stream.Read($buffer, $read, $Count - $read)
            if ($chunk -le 0) { break }
            $read += $chunk
        }
        if ($read -lt $Count) { return '' }
        $sha = [System.Security.Cryptography.SHA256]::Create()
        try {
            return ([System.BitConverter]::ToString($sha.ComputeHash($buffer, 0, $read))).Replace('-', '')
        } finally {
            $sha.Dispose()
        }
    } finally {
        $stream.Dispose()
    }
}

# -Tail reads the last MaxBytes, never before MinOffset (the first byte that belongs to this attempt).
function Read-BoundedText {
    param([string]$Path, [int]$MaxBytes, [switch]$Tail, [long]$MinOffset = 0)
    $stream = Open-SharedRead $Path
    try {
        $length = $stream.Length
        $available = [Math]::Max([long]0, $length - $MinOffset)
        $count = [int][Math]::Min([long]$MaxBytes, $(if ($Tail) { $available } else { $length }))
        $offset = if ($Tail) { $length - $count } else { 0 }
        [void]$stream.Seek($offset, [System.IO.SeekOrigin]::Begin)
        $buffer = [byte[]]::new($count)
        $read = 0
        while ($read -lt $count) {
            $chunk = $stream.Read($buffer, $read, $count - $read)
            if ($chunk -le 0) { break }
            $read += $chunk
        }
        $text = [System.Text.Encoding]::UTF8.GetString($buffer, 0, $read)
        if ($Tail -and $offset -gt $MinOffset) {
            # The first line of a tail window is usually partial.
            $newline = $text.IndexOf("`n")
            $text = if ($newline -ge 0) { $text.Substring($newline + 1) } else { '' }
        }
        return [ordered]@{ text = $text; bytesRead = $read; truncated = $read -lt $(if ($Tail) { $available } else { $length }) }
    } finally {
        $stream.Dispose()
    }
}

function Test-UsesInstancePath {
    param([string]$CommandLine)
    foreach ($path in $instancePaths) {
        if (Test-CmaCommandLineUsesPath -CommandLine $CommandLine -Path $path) { return $true }
    }
    return $false
}

function Get-CreationUtc {
    param($Process)
    $value = Get-PropertyValue $Process 'CreationDate'
    if ($null -eq $value) { return $null }
    if ($value -is [DateTime]) { return ([DateTime]$value).ToUniversalTime() }
    if ($value -is [DateTimeOffset]) { return ([DateTimeOffset]$value).UtcDateTime }
    return $null
}

# Ownership is proved only by the process's own command line naming this instance's path, or by a bounded
# parent chain whose Java ancestor names it. Each ancestor must predate its child so a reused parent id
# cannot attach an unrelated process. Anything else stays unattributed.
function Get-ProcessOwnership {
    param($Process, [hashtable]$ById)
    if (Test-UsesInstancePath ([string](Get-PropertyValue $Process 'CommandLine'))) {
        return [ordered]@{ kind = 'command_line_path'; depth = 0 }
    }
    $child = $Process
    for ($depth = 1; $depth -le $ParentChainDepth; $depth++) {
        $childId = [int](Get-PropertyValue $child 'ProcessId')
        $parentId = [int](Get-PropertyValue $child 'ParentProcessId')
        if ($parentId -le 0 -or $parentId -eq $childId -or -not $ById.ContainsKey($parentId)) { return $null }
        $parent = $ById[$parentId]
        $childCreated = Get-CreationUtc $child
        $parentCreated = Get-CreationUtc $parent
        if ($null -eq $childCreated -or $null -eq $parentCreated -or $parentCreated -gt $childCreated) { return $null }
        $parentName = [string](Get-PropertyValue $parent 'Name')
        if ($parentName -match '(?i)^javaw?(\.exe)?$' -and
                (Test-UsesInstancePath ([string](Get-PropertyValue $parent 'CommandLine')))) {
            return [ordered]@{ kind = 'parent_chain'; depth = $depth }
        }
        $child = $parent
    }
    return $null
}

function Get-WindowTitle {
    param([int]$ProcessId)
    if ($null -ne $WindowTitles) {
        if ($WindowTitles.ContainsKey($ProcessId)) { return [string]$WindowTitles[$ProcessId] }
        return ''
    }
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return '' }
    return [string]$process.MainWindowTitle
}

# What the blocking updater window shows, read-only (cma-updater-window.ps1: UI Automation enumeration only, no
# pattern invoked, no focus, no input). Anything unreadable, and every non-Windows host, is reported as unknown.
function Get-PrelaunchUpdaterWindow {
    param([int]$ProcessId)
    $out = [ordered]@{
        processId = $ProcessId; source = 'uia'; readable = $false; classification = 'unknown'
        windowTitle = ''; text = ''; buttons = @(); hasProgressBar = $false; error = ''; readOnly = $true
    }
    $raw = $null
    try {
        if ($null -ne $UpdaterWindowContent) {
            $out.source = 'test_snapshot'
            if ($UpdaterWindowContent.ContainsKey($ProcessId)) { $raw = $UpdaterWindowContent[$ProcessId] }
            else { $out.error = 'No window content for this process.' }
        } elseif (-not [OperatingSystem]::IsWindows()) {
            $out.source = 'skipped'
            $out.error = 'UI Automation is Windows-only; the window was not read.'
        } else {
            $raw = Read-CmaWindowUiaContent -ProcessId $ProcessId
        }
    } catch {
        $out.error = "Window could not be read ($($_.Exception.GetType().Name)): $(Protect-DiagnosticText $_.Exception.Message 160)"
    }
    if ($null -eq $raw) { return $out }
    $texts = @(@(Get-PropertyValue $raw 'texts') | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) } | ForEach-Object { [string]$_ })
    $buttons = @(@(Get-PropertyValue $raw 'buttons') | Where-Object { $null -ne $_ } | Select-Object -First 12 | ForEach-Object {
        [ordered]@{ name = Protect-DiagnosticText ([string](Get-PropertyValue $_ 'name')) 60; enabled = [bool](Get-PropertyValue $_ 'enabled') }
    })
    $progress = Get-PropertyValue $raw 'hasProgressBar'
    $out.readable = $true
    $out.windowTitle = Protect-DiagnosticText ([string](Get-PropertyValue $raw 'title')) 120
    $out.text = Protect-DiagnosticText ($texts -join ' | ') 1000
    $out.buttons = $buttons
    $out.hasProgressBar = ($null -ne $progress) -and [bool]$progress
    $out.classification = Get-CmaUpdaterWindowClassification -Content ([pscustomobject]@{
        title = [string](Get-PropertyValue $raw 'title'); texts = $texts
        buttons = @(@(Get-PropertyValue $raw 'buttons') | Where-Object { $null -ne $_ } | ForEach-Object {
            [pscustomobject]@{ name = [string](Get-PropertyValue $_ 'name'); enabled = [bool](Get-PropertyValue $_ 'enabled') } })
        hasProgressBar = $out.hasProgressBar
    })
    return $out
}

function Get-PosixProcessSnapshot {
    return @(Get-Process -ErrorAction Stop | ForEach-Object {
        $created = try { $_.StartTime } catch { $null }
        [pscustomobject]@{
            ProcessId = $_.Id
            ParentProcessId = if ($null -ne $_.Parent) { $_.Parent.Id } else { 0 }
            Name = $_.ProcessName
            CommandLine = [string]$_.CommandLine
            CreationDate = $created
        }
    })
}

function Get-ProcessAssessment {
    $result = [ordered]@{
        state = 'not_detected'
        updatePromptConfirmed = $false
        ownedProcesses = @()
        unattributedUnsupProcessCount = 0
        gameProcess = [ordered]@{ state = 'not_identified'; processId = 0 }
        observedGameProcess = [ordered]@{ processId = $ObservedGameProcessId; state = 'not_requested' }
        automaticActionTaken = 'none'
        error = ''
    }
    try {
        $processes = if ($null -ne $ProcessSnapshot) {
            @($ProcessSnapshot)
        } elseif ([OperatingSystem]::IsWindows()) {
            @(Get-CimInstance Win32_Process -Property ProcessId, ParentProcessId, Name, CommandLine, CreationDate -ErrorAction Stop)
        } else {
            Get-PosixProcessSnapshot
        }
    } catch {
        $result.state = 'unknown'
        $result.error = "Process table unavailable: $($_.Exception.GetType().Name)"
        return $result
    }
    $byId = @{}
    foreach ($process in $processes) { $byId[[int](Get-PropertyValue $process 'ProcessId')] = $process }

    $owned = [System.Collections.Generic.List[object]]::new()
    foreach ($process in $processes) {
        $commandLine = [string](Get-PropertyValue $process 'CommandLine')
        if ([string]::IsNullOrWhiteSpace($commandLine)) { continue }
        $processId = [int](Get-PropertyValue $process 'ProcessId')
        $isGameJvm = $commandLine -match $gameJvmPattern
        if ($isGameJvm -and $result.gameProcess.processId -eq 0 -and (Test-UsesInstancePath $commandLine)) {
            $result.gameProcess = [ordered]@{ state = 'running'; processId = $processId }
        }
        if ($commandLine -notmatch $unsupPattern) { continue }
        $ownership = Get-ProcessOwnership $process $byId
        if ($null -eq $ownership) {
            $result.unattributedUnsupProcessCount++
            continue
        }
        $title = Get-WindowTitle $processId
        $windowPresent = -not [string]::IsNullOrWhiteSpace($title)
        # A separate unsup process only exists for the updater, so any visible window of it is updater UI. A game
        # JVM that loaded the agent also shows Forge early-loading and branded game windows, so only an explicit
        # unsup title counts; other titles stay uncertain and never stop the wait.
        $windowEvidence = if (-not $windowPresent) {
            'none'
        } elseif (-not $isGameJvm) {
            'separate_unsup_process_window'
        } elseif ($title -match '(?i)\bunsup\b') {
            'unsup_title'
        } else {
            'game_window_title_uncertain'
        }
        $blocksBridge = $windowEvidence -in @('separate_unsup_process_window', 'unsup_title')
        $owned.Add([ordered]@{
            processId = $processId
            processName = Protect-DiagnosticText ([string](Get-PropertyValue $process 'Name')) 40
            role = if ($isGameJvm) { 'game_jvm_with_unsup_agent' } else { 'unsup_process' }
            ownership = $ownership.kind
            parentDepth = $ownership.depth
            windowPresent = $windowPresent
            windowTitle = Protect-DiagnosticText $title 80
            windowEvidence = $windowEvidence
            blocksBridge = $blocksBridge
        })
    }
    $result.ownedProcesses = @($owned)
    if ($ObservedGameProcessId -gt 0) {
        # A restart (for example after an unsup update) replaces the JVM; only no game JVM at all means it exited.
        $result.observedGameProcess.state = if ($byId.ContainsKey($ObservedGameProcessId)) { 'running' }
            elseif ($result.gameProcess.processId -gt 0) { 'replaced' } else { 'exited' }
    }
    if (@($owned | Where-Object { $_.blocksBridge }).Count -gt 0) {
        $result.state = 'prelaunch_updater_active'
    } elseif (@($owned | Where-Object { $_.role -eq 'unsup_process' }).Count -gt 0) {
        $result.state = 'prelaunch_updater_running'
    } elseif ($owned.Count -gt 0) {
        $result.state = 'unsup_agent_loaded'
    } elseif ($result.unattributedUnsupProcessCount -gt 0) {
        $result.state = 'unknown'
    }
    return $result
}

function Get-CrashReportSummary {
    param([System.IO.FileInfo]$File)
    $entry = [ordered]@{
        source = 'crash-reports/' + (Protect-DiagnosticText $File.Name 120)
        lastWriteUtc = $File.LastWriteTimeUtc.ToString('o')
        state = 'read'
        description = ''
        exception = ''
        bytesRead = 0
        truncated = $false
    }
    try {
        $read = Read-BoundedText $File.FullName $maxCrashReportBytes
    } catch {
        $entry.state = 'unreadable'
        $entry.description = "Unreadable: $($_.Exception.GetType().Name)"
        return $entry
    }
    $entry.bytesRead = $read.bytesRead
    $entry.truncated = $read.truncated
    $lines = $read.text -split "\r?\n"
    for ($index = 0; $index -lt $lines.Count; $index++) {
        $descriptionMatch = [regex]::Match($lines[$index], '^Description:\s*(.+)$')
        if (-not $descriptionMatch.Success) { continue }
        $entry.description = Protect-DiagnosticText $descriptionMatch.Groups[1].Value 160
        for ($next = $index + 1; $next -lt [Math]::Min($lines.Count, $index + 20); $next++) {
            $candidate = $lines[$next].Trim()
            if ($candidate -eq '') { continue }
            if ($candidate -match '^[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)+(:|$)') {
                $entry.exception = Protect-DiagnosticText $candidate 240
            }
            break
        }
        break
    }
    if ([string]::IsNullOrEmpty($entry.description)) { $entry.state = 'unrecognized_format' }
    return $entry
}

function Get-CrashAssessment {
    $result = [ordered]@{
        state = 'none_for_attempt'
        freshReports = @()
        latestPriorReport = $null
        error = ''
    }
    if ($null -eq $attemptStarted) {
        $result.state = 'not_assessed_no_launch_attempt'
        return $result
    }
    $directory = Join-Path $GameRoot 'crash-reports'
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) {
        $result.state = 'no_crash_directory'
        return $result
    }
    try {
        $files = @(Get-ChildItem -LiteralPath $directory -File -Filter 'crash-*.txt' -ErrorAction Stop |
            Sort-Object LastWriteTimeUtc -Descending | Select-Object -First $maxListedCrashReports)
    } catch {
        $result.state = 'unknown'
        $result.error = "crash-reports unreadable: $($_.Exception.GetType().Name)"
        return $result
    }
    $threshold = $attemptStarted.UtcDateTime
    $fresh = @($files | Where-Object { $_.LastWriteTimeUtc -ge $threshold } | Select-Object -First $maxFreshCrashReports)
    $prior = @($files | Where-Object { $_.LastWriteTimeUtc -lt $threshold } | Select-Object -First 1)
    if ($prior.Count -gt 0) {
        $result.latestPriorReport = [ordered]@{
            source = 'crash-reports/' + (Protect-DiagnosticText $prior[0].Name 120)
            lastWriteUtc = $prior[0].LastWriteTimeUtc.ToString('o')
            attribution = 'prior_attempt_not_this_attempt'
        }
    }
    if ($fresh.Count -gt 0) {
        $result.freshReports = @($fresh | ForEach-Object { Get-CrashReportSummary $_ })
        $result.state = 'crashed'
    }
    return $result
}

function Get-LogBaseline {
    $path = Join-Path $GameRoot 'logs/latest.log'
    $baseline = [ordered]@{ schemaVersion = 1; exists = $false; length = 0; headBytes = 0; headSha256 = '' }
    if (Test-Path -LiteralPath $path -PathType Leaf) {
        $length = (Get-Item -LiteralPath $path).Length
        $headBytes = [int][Math]::Min([long]$logHeadBytes, $length)
        $baseline.exists = $true
        $baseline.length = $length
        $baseline.headBytes = $headBytes
        $baseline.headSha256 = if ($headBytes -gt 0) { Get-HeadSha256 $path $headBytes } else { '' }
    }
    return $baseline
}

# Returns the first byte of latest.log written after the baseline, or -1 when no baseline was supplied.
# Minecraft replaces latest.log on each launch: a changed head means a new file, all of it after the baseline.
function Get-LogAttemptOffset {
    param([System.IO.FileInfo]$Item)
    if ($null -eq $LogBaseline) { return -1 }
    if (-not [bool](Get-PropertyValue $LogBaseline 'exists')) { return 0 }
    $baseLength = [long](Get-PropertyValue $LogBaseline 'length')
    $headBytes = [int](Get-PropertyValue $LogBaseline 'headBytes')
    $headHash = [string](Get-PropertyValue $LogBaseline 'headSha256')
    if ($headBytes -gt 0 -and $Item.Length -ge $baseLength -and (Get-HeadSha256 $Item.FullName $headBytes) -eq $headHash) {
        return $baseLength
    }
    return 0
}

function Get-LogAssessment {
    $result = [ordered]@{
        source = 'logs/latest.log'
        state = 'missing'
        attribution = 'none'
        lastWriteUtc = ''
        bytesRead = 0
        truncated = $false
        matches = @()
        priorMatchCount = 0
        lastCurrentTerminalLine = ''
        lastCurrentFatalLine = ''
        error = ''
    }
    if ($null -eq $attemptStarted) {
        $result.state = 'not_assessed_no_launch_attempt'
        return $result
    }
    $path = Join-Path $GameRoot 'logs/latest.log'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $result }
    try {
        $item = Get-Item -LiteralPath $path -ErrorAction Stop
    } catch {
        $result.state = 'unreadable'
        $result.error = $_.Exception.GetType().Name
        return $result
    }
    $result.lastWriteUtc = $item.LastWriteTimeUtc.ToString('o')
    if ($item.LastWriteTimeUtc -lt $attemptStarted.UtcDateTime) {
        $result.state = 'stale_prior_attempt'
        return $result
    }
    # The modification time only shows that something was appended; each matching line still needs its own
    # attribution, from the launch baseline or else from the nearest preceding dated Forge log line.
    try {
        $attemptOffset = Get-LogAttemptOffset $item
        $read = Read-BoundedText $item.FullName $maxLogTailBytes -Tail -MinOffset ([Math]::Max([long]0, $attemptOffset))
    } catch {
        $result.state = 'unreadable'
        $result.error = $_.Exception.GetType().Name
        return $result
    }
    $result.attribution = if ($attemptOffset -ge 0) { 'launch_baseline' } else { 'line_timestamps' }
    $result.bytesRead = $read.bytesRead
    $result.truncated = $read.truncated
    $patterns = @(
        @{ kind = 'terminal'; pattern = '#@!@# Game crashed!|Crash report saved to' }
        @{ kind = 'fatal'; pattern = '/FATAL\]|Exception in thread "main"|Mod loading has failed|ModLoadingException|Missing or unsupported mandatory dependencies|Failed to create mod instance' }
    )
    $found = [System.Collections.Generic.List[object]]::new()
    $lineTime = $null
    foreach ($line in ($read.text -split "\r?\n")) {
        $stamp = [regex]::Match($line, $forgeLogTimestamp)
        if ($stamp.Success) {
            $parsed = [DateTime]::MinValue
            if ([DateTime]::TryParseExact($stamp.Groups[1].Value, 'ddMMMyyyy HH:mm:ss.fff',
                    [System.Globalization.CultureInfo]::InvariantCulture,
                    [System.Globalization.DateTimeStyles]::AssumeLocal, [ref]$parsed)) {
                $lineTime = $parsed.ToUniversalTime()
            }
        }
        foreach ($rule in $patterns) {
            if (-not [regex]::IsMatch($line, $rule.pattern)) { continue }
            $attribution = if ($attemptOffset -ge 0) {
                'current_attempt'
            } elseif ($null -eq $lineTime) {
                'uncertain'
            } elseif ($lineTime -ge $attemptStarted.UtcDateTime) {
                'current_attempt'
            } else {
                'prior'
            }
            if ($attribution -eq 'prior') {
                $result.priorMatchCount++
            } else {
                $found.Add([ordered]@{ kind = $rule.kind; attribution = $attribution; line = Protect-DiagnosticText $line 240 })
            }
            break
        }
    }
    $current = @($found | Where-Object { $_.attribution -eq 'current_attempt' })
    $terminal = @($current | Where-Object { $_.kind -eq 'terminal' })
    $fatal = @($current | Where-Object { $_.kind -eq 'fatal' })
    if ($terminal.Count -gt 0) { $result.lastCurrentTerminalLine = $terminal[-1].line }
    if ($fatal.Count -gt 0) { $result.lastCurrentFatalLine = $fatal[-1].line }
    $result.matches = @($found | Select-Object -Last $maxLogMatches)
    $result.state = if ($terminal.Count -gt 0) {
        'terminal_crash_marker'
    } elseif ($current.Count -gt 0) {
        'fatal_evidence'
    } elseif ($found.Count -gt 0) {
        'uncertain_attribution'
    } else {
        'no_fatal_evidence_for_attempt'
    }
    return $result
}

function Get-BridgeSetupAssessment {
    $result = [ordered]@{
        config = 'missing'
        configSource = 'config/cma/cma-client.toml'
        enabledKey = ''
        configuredPort = 0
        token = 'missing'
        tokenSource = 'config/cma/bridge-token.txt'
    }
    $configPath = Join-Path $GameRoot 'config/cma/cma-client.toml'
    if (Test-Path -LiteralPath $configPath -PathType Leaf) {
        try {
            $text = (Read-BoundedText $configPath $maxConfigBytes).text
            # CMA's Forge client spec (CmaConfig) pushes a "bridge" section holding enabled and port, so only
            # [bridge].enabled and [bridge].port are read; same-named keys in other sections are ignored.
            $result.config = 'enabled_unspecified'
            $section = ''
            foreach ($raw in ($text -split "\r?\n")) {
                $line = ($raw -replace '\s#.*$', '').Trim()
                if ($line.StartsWith('#')) { continue }
                if ($line.StartsWith('[')) {
                    $header = [regex]::Match($line, '^\[\s*"?([^\[\]"]+?)"?\s*\]$')
                    $section = if ($header.Success) { $header.Groups[1].Value } else { '<other>' }
                    continue
                }
                if ($section -ne 'bridge') { continue }
                $pair = [regex]::Match($line, '^(enabled|port)\s*=\s*(\S+)$')
                if (-not $pair.Success) { continue }
                $key = $pair.Groups[1].Value
                $value = $pair.Groups[2].Value
                if ($key -eq 'port') {
                    if ($value -match '^\d{1,5}$') { $result.configuredPort = [int]$value }
                    continue
                }
                $result.enabledKey = 'bridge.enabled'
                $result.config = switch ($value) {
                    'false' { 'disabled' }
                    'true' { 'enabled' }
                    default { 'enabled_unrecognized' }
                }
            }
        } catch {
            $result.config = 'unreadable'
        }
    }
    $tokenPath = Join-Path $GameRoot 'config/cma/bridge-token.txt'
    if (Test-Path -LiteralPath $tokenPath -PathType Leaf) {
        try {
            # Only the format verdict leaves this function; the token value is never returned or logged.
            $candidate = (Read-BoundedText $tokenPath 1024).text.Trim()
            $result.token = if ($candidate -match '^[A-Za-z0-9_-]{43}$') { 'present_valid_format' } else { 'malformed' }
            $candidate = $null
        } catch {
            $result.token = 'unreadable'
        }
    }
    return $result
}

if ($CaptureLogBaseline) {
    $baseline = Get-LogBaseline
    if ($Format -eq 'Object') { return $baseline }
    $baseline | ConvertTo-Json -Depth 5
    return
}

$processAssessment = Get-ProcessAssessment
$crashAssessment = Get-CrashAssessment
$logAssessment = Get-LogAssessment
$bridgeSetup = Get-BridgeSetupAssessment
$prelaunchUpdater = $null
if ($processAssessment.state -eq 'prelaunch_updater_active') {
    $prelaunchUpdater = Get-PrelaunchUpdaterWindow -ProcessId ([int]@($processAssessment.ownedProcesses | Where-Object { $_.blocksBridge })[0].processId)
}

$state = 'unknown'
$needsUserAttention = $false
$stopWaiting = $false
$reason = 'No decisive startup evidence was found for this attempt; the cause remains unknown.'
$source = ''
$nextStep = 'Inspect the Minecraft window and logs/latest.log manually or wait longer; do not relaunch while a client may still be starting.'

if ($processAssessment.state -eq 'prelaunch_updater_active') {
    $blocking = @($processAssessment.ownedProcesses | Where-Object { $_.blocksBridge })[0]
    $state = 'prelaunch_updater_active'
    $needsUserAttention = $true
    $stopWaiting = $true
    $reason = "A prelaunch updater (unsup) window owned by this instance is holding startup before the CMA bridge can run (window title '$($blocking.windowTitle)')."
    $reason += if ($prelaunchUpdater.readable) {
        " Read-only view of the window: $($prelaunchUpdater.classification)" + $(if ($prelaunchUpdater.text) { " - '$($prelaunchUpdater.text)'" } else { '' }) +
            $(if (@($prelaunchUpdater.buttons).Count -gt 0) { "; buttons: $((@($prelaunchUpdater.buttons) | ForEach-Object { if ($_.enabled) { $_.name } else { "$($_.name) (disabled)" } }) -join ', ')" } else { '' }) + '.' +
            $(if ($prelaunchUpdater.classification -eq 'unknown') { ' Whether it is an update prompt is not confirmed.' } else { '' })
    } else {
        ' Whether it is an update prompt is not confirmed (the window content could not be read).'
    }
    $source = "process:$($blocking.processId)"
    $nextStep = 'Ask the user to review the unsup window and decide. Agents must not accept, dismiss, focus-click or close it, or kill or relaunch the client. Re-run readiness after the user finishes.'
} elseif ($crashAssessment.state -eq 'crashed') {
    $report = $crashAssessment.freshReports[0]
    $state = 'crashed'
    $stopWaiting = $true
    $source = $report.source
    $reason = if ($report.state -eq 'read') {
        "Minecraft wrote a crash report during this attempt: $($report.description)" + $(if ($report.exception) { " - $($report.exception)" } else { '' })
    } else {
        "Minecraft wrote a crash report during this attempt, but its cause could not be extracted ($($report.state)); the cause is unknown."
    }
    $nextStep = "Read $source in the game root for the full report, fix the cause, then relaunch deliberately."
} elseif ($logAssessment.state -eq 'terminal_crash_marker') {
    $state = 'crashed'
    $stopWaiting = $true
    $source = $logAssessment.source
    $reason = "latest.log records a game crash during this attempt: $($logAssessment.lastCurrentTerminalLine)"
    $nextStep = 'Read logs/latest.log and the referenced crash report, fix the cause, then relaunch deliberately.'
} elseif ($processAssessment.observedGameProcess.state -eq 'exited') {
    # The game JVM seen earlier in this attempt is gone and the bridge never answered: nothing is still starting.
    $state = 'exited_during_startup'
    $stopWaiting = $true
    $source = if ($logAssessment.state -eq 'fatal_evidence') { $logAssessment.source } else { "process:$ObservedGameProcessId" }
    $reason = "The Minecraft process ($ObservedGameProcessId) exited during startup before the CMA bridge came up" + $(
        if ($logAssessment.state -eq 'fatal_evidence') { ": $($logAssessment.lastCurrentFatalLine)" } else { '; no crash report or dated fatal line was found.' })
    $nextStep = 'Read logs/latest.log from the reported line (for example a Mixin apply failure), fix the cause, then relaunch deliberately.'
} elseif ($logAssessment.state -eq 'fatal_evidence') {
    $state = 'fatal_log_evidence'
    $source = $logAssessment.source
    $reason = "latest.log contains fatal startup evidence for this attempt, but no crash was confirmed: $($logAssessment.lastCurrentFatalLine)"
    $nextStep = 'Review logs/latest.log around the reported line; confirm whether the client exited before relaunching.'
} elseif ($bridgeSetup.config -eq 'disabled') {
    $state = 'bridge_disabled'
    $needsUserAttention = $true
    $source = $bridgeSetup.configSource
    $reason = "The CMA bridge is disabled by '$($bridgeSetup.enabledKey)' in config/cma/cma-client.toml."
    $nextStep = 'Ask the user whether to enable the bridge in config/cma/cma-client.toml; diagnostics never change configuration.'
} elseif ($bridgeSetup.config -in @('missing', 'unreadable')) {
    $state = 'bridge_setup_missing'
    $source = $bridgeSetup.configSource
    $reason = "config/cma/cma-client.toml is $($bridgeSetup.config); CMA may be absent from this instance or has not finished loading."
    $nextStep = 'Confirm the full (non -slim) CMA jar built from matching source is in this instance''s mods folder and let the game finish loading. Do not create configuration or tokens by hand.'
} elseif ($bridgeSetup.token -ne 'present_valid_format') {
    $state = 'bridge_token_unavailable'
    $source = $bridgeSetup.tokenSource
    $reason = "The CMA bridge token is $($bridgeSetup.token); the bridge writes it when it starts."
    $nextStep = 'Let the client finish loading and check logs/latest.log for CMA bridge errors. Never fabricate or copy a token.'
} elseif ($logAssessment.state -eq 'uncertain_attribution') {
    $state = 'uncertain_log_evidence'
    $source = $logAssessment.source
    $reason = 'latest.log contains fatal or crash lines that cannot be dated to this attempt; they may be from an earlier run.'
    $nextStep = 'Treat the lines as unconfirmed; inspect logs/latest.log and the Minecraft window before deciding whether the client crashed.'
} elseif ($processAssessment.state -eq 'prelaunch_updater_running') {
    $state = 'prelaunch_updater_running'
    $source = "process:$(@($processAssessment.ownedProcesses | Where-Object { $_.role -eq 'unsup_process' })[0].processId)"
    $reason = 'An unsup process owned by this instance is running without a window; it may still be checking for updates.'
    $nextStep = 'Wait for it to finish; if a window appears, hand it to the user. Do not stop the process.'
}

$diagnostics = [ordered]@{
    schemaVersion = 1
    generatedAt = [DateTimeOffset]::UtcNow.ToString('o')
    attemptStartedUtc = if ($null -eq $attemptStarted) { '' } else { $attemptStarted.ToString('o') }
    readOnly = $true
    mutationsPerformed = @()
    state = $state
    needsUserAttention = $needsUserAttention
    stopWaiting = $stopWaiting
    reason = $reason
    source = $source
    nextStep = $nextStep
    updater = $processAssessment
    prelaunchUpdater = $prelaunchUpdater
    crash = $crashAssessment
    log = $logAssessment
    bridgeSetup = $bridgeSetup
}

if ($Format -eq 'Object') {
    return $diagnostics
}
$diagnostics | ConvertTo-Json -Depth 20
