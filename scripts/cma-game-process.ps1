Set-StrictMode -Version Latest

# One resolver for "which process is this instance's game". Dot-sourced by prism-codex.ps1, cma-instance.ps1,
# Install-CmaJar.ps1 and cma-instance-bridge.ps1 so they cannot disagree.
#
# A JVM is an instance's game only when
#   * it is java/javaw AND its command line's --gameDir argument resolves to exactly that game root; or
#   * it is the CMA runtime registry's PID AND its image is java/javaw AND, when the registry recorded a process
#     start time, the process start time matches it.
# Anything else that the registry points at is a STALE registry PID (recycled PID, wrong image, another
# instance's JVM): it is reported but never counted as running. Other programs that merely mention the folder
# (a Gradle test JVM with -D arguments naming the mods directory) are not the game.

. (Join-Path $PSScriptRoot 'cma-platform.ps1')

$script:CmaDefaultGameImagePattern = '^javaw?$'

# Image-name pattern of a game process. CMA_GAME_PROCESS_PATTERN overrides it so tests can stand in a disposable
# process for the game; production never sets it.
function Get-CmaGameImagePattern {
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_GAME_PROCESS_PATTERN)) { return $env:CMA_GAME_PROCESS_PATTERN }
    return $script:CmaDefaultGameImagePattern
}

# Case/separator-insensitive (Windows) comparison form of a directory path.
function ConvertTo-CmaComparableDirectory {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { return '' }
    $value = $Path.Trim().Trim('"')
    try { $value = [System.IO.Path]::GetFullPath($value) } catch { }
    if (Test-CmaWindowsPlatform) {
        return $value.Replace('/', '\').TrimEnd('\').ToLowerInvariant()
    }
    return $value.TrimEnd('/')
}

# The value of the --gameDir argument (quoted or unquoted), or $null. For an unquoted value the rest of the
# command line is returned so a path containing spaces can still be compared; use Test-CmaCommandLineGameDir.
function Get-CmaCommandLineGameDirValues {
    param([string]$CommandLine)
    $results = @()
    if ([string]::IsNullOrWhiteSpace($CommandLine)) { return $results }
    foreach ($m in [regex]::Matches($CommandLine, '(?:^|\s)--gameDir(?:\s+|=)')) {
        $rest = $CommandLine.Substring($m.Index + $m.Length)
        if ($rest.StartsWith('"')) {
            $close = $rest.IndexOf('"', 1)
            if ($close -gt 0) { $results += [pscustomobject]@{ quoted = $true; value = $rest.Substring(1, $close - 1) } }
        } else {
            $results += [pscustomobject]@{ quoted = $false; value = $rest }
        }
    }
    return $results
}

function Test-CmaCommandLineGameDir {
    param([string]$CommandLine, [string]$GameRoot)
    if ([string]::IsNullOrWhiteSpace($CommandLine) -or [string]::IsNullOrWhiteSpace($GameRoot)) { return $false }
    $target = ConvertTo-CmaComparableDirectory $GameRoot
    if (-not $target) { return $false }
    foreach ($entry in @(Get-CmaCommandLineGameDirValues -CommandLine $CommandLine)) {
        $value = [string]$entry.value
        if ($entry.quoted) {
            if ((ConvertTo-CmaComparableDirectory $value) -eq $target) { return $true }
            continue
        }
        # Unquoted: either the whole token or the root followed by the next option (path with spaces).
        $normalized = if (Test-CmaWindowsPlatform) { $value.Replace('/', '\').ToLowerInvariant() } else { $value }
        if ($normalized.StartsWith($target, [StringComparison]::Ordinal)) {
            $rest = $normalized.Substring($target.Length)
            # Exactly the root: nothing follows, or whitespace and then the next option. A longer path
            # ("...\.minecraft2", "...\.minecraft\mods") is a different directory.
            if ($rest -match '^\s*$' -or $rest -match '^\s+-') { return $true }
        }
    }
    return $false
}

function Get-CmaImageBaseName {
    param([string]$Name)
    if ([string]::IsNullOrWhiteSpace($Name)) { return '' }
    return ($Name -replace '\.exe$', '')
}

# Process enumeration with command line, image name and start time. The default pattern is the game's JVM; a
# different pattern (test seam) enumerates every process and filters by image.
function Get-CmaGameCandidateProcesses {
    param([string]$ImagePattern = (Get-CmaGameImagePattern))
    if ($ImagePattern -eq $script:CmaDefaultGameImagePattern) { return @(Get-CmaJavaProcesses) }
    $found = if (Test-CmaWindowsPlatform) {
        @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | ForEach-Object {
            [pscustomobject]@{
                ProcessId = [int]$_.ProcessId; CommandLine = [string]$_.CommandLine
                Name = (Get-CmaImageBaseName ([string]$_.Name)); StartTimeUtc = $_.CreationDate
            }
        })
    } else {
        @(Get-Process -ErrorAction SilentlyContinue | ForEach-Object {
            [pscustomobject]@{ ProcessId = [int]$_.Id; CommandLine = [string]$_.CommandLine; Name = [string]$_.ProcessName; StartTimeUtc = $null }
        })
    }
    return @($found | Where-Object { $_.Name -match $ImagePattern -and -not [string]::IsNullOrWhiteSpace($_.CommandLine) })
}

function Get-CmaLivePidInfo {
    param([int]$ProcessId)
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $null }
    $start = $null
    try { $start = $process.StartTime.ToUniversalTime() } catch { }
    return [pscustomobject]@{ Name = (Get-CmaImageBaseName ([string]$process.ProcessName)); StartTimeUtc = $start }
}

# Resolves the game process of one game root. -JavaProcesses and -ProcessLookup are test seams (snapshot of
# {ProcessId, CommandLine, Name?, StartTimeUtc?} and a scriptblock taking a PID and returning {Name, StartTimeUtc} or $null).
function Resolve-CmaGameProcess {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$GameRoot,
        $JavaProcesses = $null,
        [int]$RegistryProcessId = 0,
        [string]$RegistryProcessStartedAt = '',
        [string]$RegistryUpdatedAt = '',
        [string]$ImagePattern = (Get-CmaGameImagePattern),
        [scriptblock]$ProcessLookup = $null
    )
    $result = [ordered]@{
        running = $false; processId = 0; method = 'none'; imageName = ''
        staleRegistryPid = 0; staleReason = ''
    }
    $processes = if ($null -ne $JavaProcesses) { @($JavaProcesses) } else { @(Get-CmaGameCandidateProcesses -ImagePattern $ImagePattern) }
    $matched = @($processes | Where-Object {
        $nameProperty = $_.PSObject.Properties['Name']
        $nameOk = ($null -eq $nameProperty) -or [string]::IsNullOrWhiteSpace([string]$nameProperty.Value) -or
            ((Get-CmaImageBaseName ([string]$nameProperty.Value)) -match $ImagePattern)
        $nameOk -and (Test-CmaCommandLineGameDir -CommandLine ([string]$_.CommandLine) -GameRoot $GameRoot)
    })
    if ($matched.Count -gt 0) {
        $chosen = @($matched | Where-Object { [int]$_.ProcessId -eq $RegistryProcessId }) | Select-Object -First 1
        if ($null -eq $chosen) { $chosen = $matched[0] }
        $result.running = $true; $result.processId = [int]$chosen.ProcessId; $result.method = 'gameDir'
        $nameProperty = $chosen.PSObject.Properties['Name']
        if ($null -ne $nameProperty) { $result.imageName = Get-CmaImageBaseName ([string]$nameProperty.Value) }
        if ($RegistryProcessId -gt 0 -and $RegistryProcessId -ne $result.processId) {
            $result.staleRegistryPid = $RegistryProcessId; $result.staleReason = 'registry_pid_differs_from_game_dir_match'
        }
        return [pscustomobject]$result
    }
    if ($RegistryProcessId -le 0) { return [pscustomobject]$result }

    $lookup = if ($null -ne $ProcessLookup) { & $ProcessLookup $RegistryProcessId } else { Get-CmaLivePidInfo -ProcessId $RegistryProcessId }
    $stale = ''
    if ($null -eq $lookup) {
        $stale = 'process_not_found'
    } elseif (-not [string]::IsNullOrWhiteSpace($ImagePattern) -and (Get-CmaImageBaseName ([string]$lookup.Name)) -notmatch $ImagePattern) {
        $stale = "image_mismatch:$($lookup.Name)"
    } else {
        # A JVM that names a different game root is another instance's game (or another project's JVM).
        $own = @($processes | Where-Object { [int]$_.ProcessId -eq $RegistryProcessId }) | Select-Object -First 1
        if ($null -ne $own -and @(Get-CmaCommandLineGameDirValues -CommandLine ([string]$own.CommandLine)).Count -gt 0) {
            $stale = 'game_dir_mismatch'
        }
    }
    $actualStart = if ($null -ne $lookup -and $null -ne $lookup.PSObject.Properties['StartTimeUtc']) { $lookup.StartTimeUtc } else { $null }
    if (-not $stale -and $null -ne $actualStart) {
        $recorded = [DateTimeOffset]::MinValue
        if (-not [string]::IsNullOrWhiteSpace($RegistryProcessStartedAt) -and
            [DateTimeOffset]::TryParse($RegistryProcessStartedAt, [ref]$recorded)) {
            if ([Math]::Abs(([DateTimeOffset]$actualStart).ToUniversalTime().Subtract($recorded.ToUniversalTime()).TotalSeconds) -gt 3) {
                $stale = 'start_time_mismatch'
            }
        } elseif (-not [string]::IsNullOrWhiteSpace($RegistryUpdatedAt)) {
            # Registry written by a CMA that did not record the start time: a process that started well after the
            # last registry write cannot be the one that wrote it.
            $updated = [DateTimeOffset]::MinValue
            if ([DateTimeOffset]::TryParse($RegistryUpdatedAt, [ref]$updated) -and
                ([DateTimeOffset]$actualStart).ToUniversalTime() -gt $updated.ToUniversalTime().AddSeconds(5)) {
                $stale = 'started_after_registry_update'
            }
        }
    }
    if ($stale) {
        $result.staleRegistryPid = $RegistryProcessId; $result.staleReason = $stale
        return [pscustomobject]$result
    }
    $result.running = $true; $result.processId = $RegistryProcessId; $result.method = 'registry'
    $result.imageName = Get-CmaImageBaseName ([string]$lookup.Name)
    return [pscustomobject]$result
}

# Game process of a record returned by prism-codex.ps1 (resolve/list). The record already carries prism-codex's own
# resolution; this re-checks it against the live process table so every consumer agrees at the moment of use.
function Get-CmaPrismRecordGameProcess {
    param($Instance, [string]$ImagePattern = (Get-CmaGameImagePattern), $JavaProcesses = $null, [scriptblock]$ProcessLookup = $null)
    $registryPid = 0; $startedAt = ''; $updatedAt = ''
    $runtime = $Instance.PSObject.Properties['cmaRuntime']
    if ($null -ne $runtime -and $null -ne $runtime.Value) {
        $r = $runtime.Value
        if ($null -ne $r.PSObject.Properties['processId']) { $registryPid = [int]$r.processId }
        if ($null -ne $r.PSObject.Properties['processStartedAt']) { $startedAt = [string]$r.processStartedAt }
        if ($null -ne $r.PSObject.Properties['updatedAt']) { $updatedAt = [string]$r.updatedAt }
    }
    # A record without registry data (older resolver, test stub) is identified by the PID it reports as running.
    if ($registryPid -le 0 -and [bool]$Instance.running -and [int]$Instance.processId -gt 0) { $registryPid = [int]$Instance.processId }
    $gameRoot = if ($null -ne $Instance.PSObject.Properties['gameRoot']) { [string]$Instance.gameRoot } else { '' }
    if ([string]::IsNullOrWhiteSpace($gameRoot)) { $gameRoot = '<unknown-game-root>' }
    $arguments = @{
        GameRoot = $gameRoot; RegistryProcessId = $registryPid; RegistryProcessStartedAt = $startedAt
        RegistryUpdatedAt = $updatedAt; ImagePattern = $ImagePattern
    }
    if ($null -ne $JavaProcesses) { $arguments.JavaProcesses = $JavaProcesses }
    if ($null -ne $ProcessLookup) { $arguments.ProcessLookup = $ProcessLookup }
    return Resolve-CmaGameProcess @arguments
}

function Test-CmaPrismRecordRunning {
    param($Instance, [string]$ImagePattern = (Get-CmaGameImagePattern), $JavaProcesses = $null, [scriptblock]$ProcessLookup = $null)
    return [bool](Get-CmaPrismRecordGameProcess -Instance $Instance -ImagePattern $ImagePattern -JavaProcesses $JavaProcesses -ProcessLookup $ProcessLookup).running
}

# Graceful main-window close (the same as clicking X). Never terminates the process. Windows only; elsewhere the
# platform layer has no graceful close, so the caller reports the PID.
function Invoke-CmaMainWindowClose {
    param([Parameter(Mandatory = $true)][int]$ProcessId)
    if (-not (Test-CmaWindowsPlatform)) {
        return [pscustomobject]@{ requested = $false; reason = 'unsupported_platform' }
    }
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return [pscustomobject]@{ requested = $false; reason = 'process_not_found' } }
    try {
        $sent = [bool]$process.CloseMainWindow()
    } catch {
        return [pscustomobject]@{ requested = $false; reason = "close_failed: $($_.Exception.Message)" }
    }
    return [pscustomobject]@{ requested = $sent; reason = if ($sent) { 'close_main_window_sent' } else { 'no_main_window' } }
}
