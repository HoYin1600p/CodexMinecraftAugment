. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')
. (Join-Path $PSScriptRoot '../cma-platform.ps1')

$script:CmaClientDispositions = @('none', 'closed', 'lingering-after-shutdown', 'kept-open-owner-request', 'kept-open-owner-playing')
$script:CmaClientShutdownMarkers = @(
    '[net.minecraft.client.Minecraft/]: Stopping!',
    '[Render thread/INFO]: Stopping!',
    '[minecraft/Minecraft]: Stopping!'
)
$script:CmaClientShutdownMarker = $script:CmaClientShutdownMarkers[0]

# Prism instance names referenced by this session's logged commands (-InstanceName/-Instance, cma CLI
# --id/--ids/--instance arguments, and ...\instances\<name>\ paths such as bridge token files).
function Get-CmaSessionInstanceNames {
    param([Parameter(Mandatory = $true)]$Session)
    $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($eventRecord in Read-CmaSessionEvents -Session $Session) {
        if ($eventRecord.type -ne 'command.start') { continue }
        foreach ($name in Get-CmaCommandInstanceNames -CommandText ([string]$eventRecord.message)) { [void]$names.Add($name) }
    }
    return @($names | Sort-Object)
}

function Get-CmaCommandInstanceNames {
    param([string]$CommandText = '')
    $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($match in [regex]::Matches($CommandText, '(?i)(?:^|[\s''"])-Instance(?:Name)?[''"]?\s+(?:''((?:[^'']|'''')+)''|"([^"]+)"|([^\s''"`]+))')) {
        $value = @($match.Groups[1].Value.Replace("''", "'"), $match.Groups[2].Value, $match.Groups[3].Value) |
            Where-Object { $_ } | Select-Object -First 1
        if ($value -and $value -notmatch '^\$') { [void]$names.Add($value) }
    }
    foreach ($match in [regex]::Matches($CommandText, '(?i)(?:^|\s)(?:''--(ids?|instance)=((?:[^'']|'''')+)''|"--(ids?|instance)=([^"]+)"|[''"]?--(ids?|instance)(?:[''"]?\s+|=)(?:''((?:[^'']|'''')+)''|"([^"]+)"|([^\s''"`]+)))')) {
        $flag = @($match.Groups[1].Value, $match.Groups[3].Value, $match.Groups[5].Value) |
            Where-Object { $_ } | Select-Object -First 1
        $raw = @($match.Groups[2].Value.Replace("''", "'"), $match.Groups[4].Value, $match.Groups[6].Value.Replace("''", "'"), $match.Groups[7].Value, $match.Groups[8].Value) |
            Where-Object { $_ } | Select-Object -First 1
        if (-not $raw) { continue }
        $values = if ($flag -ieq 'ids') { @($raw -split ',' | ForEach-Object { $_.Trim() }) } else { @($raw) }
        foreach ($value in $values) {
            if ($value -and $value -notmatch '^\$') { [void]$names.Add($value) }
        }
    }
    foreach ($match in [regex]::Matches($CommandText, '(?i)[\\/]instances[\\/]+([^\\/''"]+)[\\/]')) {
        [void]$names.Add($match.Groups[1].Value)
    }
    return @($names)
}

# Instances whose latest naming command in this session was a successful `cma-instance.ps1 quit` or
# `cma instance quit`, with the UTC time that quit ended. A client of such an instance that started later
# was launched by someone else (another agent session on a shared QA instance, or the owner), so it is not
# this session's to close.
function Get-CmaSessionQuitCutoffs {
    param([Parameter(Mandatory = $true)]$Session)
    $latestCommand = @{}
    $cutoffs = @{}
    foreach ($event in Read-CmaSessionEvents -Session $Session) {
        $data = if ($event.PSObject.Properties['data']) { $event.data } else { $null }
        $commandId = if ($data -and $data.PSObject.Properties['commandId']) { [string]$data.commandId } else { '' }
        if ($event.type -eq 'command.start') {
            $commandText = [string]$event.message
            $isQuit = ($commandText -match '(?i)cma-instance\.ps1[''"]?\s+[''"]?quit[''"]?(?:\s|$)') -or
                ($commandText -match '(?i)(?:^|[\s"''`\\/])(?:cma(?:\.cmd)?|python3?(?:\.exe)?[''"]?\s+(?:[''"]?-B[''"]?\s+)?[''"]?-m[''"]?\s+[''"]?cma_cli)\b.*?\binstance[''"]?\s+[''"]?quit\b')
            foreach ($name in Get-CmaCommandInstanceNames -CommandText $commandText) {
                $key = $name.ToLowerInvariant()
                $latestCommand[$key] = @{ commandId = $commandId; isQuit = $isQuit }
                $cutoffs.Remove($key)
            }
        } elseif ($event.type -eq 'command.end' -and $commandId) {
            $succeeded = $data.PSObject.Properties['succeeded'] -and [bool]$data.succeeded
            foreach ($key in @($latestCommand.Keys)) {
                $latest = $latestCommand[$key]
                if ($latest.commandId -eq $commandId -and $latest.isQuit -and $succeeded) {
                    $cutoffs[$key] = ([DateTimeOffset]::Parse([string]$event.timestampUtc, [Globalization.CultureInfo]::InvariantCulture)).UtcDateTime
                }
            }
        }
    }
    return $cutoffs
}

function Test-CmaClientStartedAfterQuit {
    param([Parameter(Mandatory = $true)]$Client, [hashtable]$QuitCutoffs = @{})
    $key = ([string]$Client.instance).ToLowerInvariant()
    if (-not $QuitCutoffs.ContainsKey($key) -or $null -eq $Client.startTimeUtc) { return $false }
    return $Client.startTimeUtc -gt $QuitCutoffs[$key]
}

# Game processes whose command line runs from one of the named Prism instances.
function Get-CmaRunningInstanceClients {
    param([string[]]$InstanceNames = @(), $JavaProcesses = $null)
    if (@($InstanceNames).Count -eq 0) { return @() }
    if ($null -eq $JavaProcesses) {
        $JavaProcesses = Get-CmaJavaProcesses
    }
    $running = foreach ($name in $InstanceNames) {
        $escaped = [regex]::Escape($name)
        $pattern = '(?i)[\\/]instances[\\/]+' + $escaped + '[\\/]'
        $rootPatterns = @(
            ('(?i)--gameDir\s+"([^"]+[\\/]instances[\\/]+' + $escaped + ')[\\/]'),
            ('(?i)--gameDir\s+''([^'']+[\\/]instances[\\/]+' + $escaped + ')[\\/]'),
            ('(?i)--gameDir\s+((?:(?!--|\s-[A-Za-z]).)+?[\\/]instances[\\/]+' + $escaped + ')[\\/]'),
            ('(?i)="([^"]+[\\/]instances[\\/]+' + $escaped + ')[\\/]'),
            ('(?i)=''([^'']+[\\/]instances[\\/]+' + $escaped + ')[\\/]'),
            ('(?i)=([^"=;]*?[\\/]instances[\\/]+' + $escaped + ')[\\/]')
        )
        foreach ($process in @($JavaProcesses)) {
            $commandLine = [string]$process.CommandLine
            if ($commandLine -match $pattern) {
                $instanceRoot = ''
                foreach ($rootPattern in $rootPatterns) {
                    $rootMatch = [regex]::Match($commandLine, $rootPattern)
                    if ($rootMatch.Success) {
                        $instanceRoot = $rootMatch.Groups[1].Value.Trim()
                        break
                    }
                }
                $started = if ($process.PSObject.Properties['StartTimeUtc'] -and $null -ne $process.StartTimeUtc) { ([datetime]$process.StartTimeUtc).ToUniversalTime() } else { $null }
                [pscustomobject]@{
                    instance = $name
                    processId = [int]$process.ProcessId
                    instanceRoot = $instanceRoot
                    startTimeUtc = $started
                }
            }
        }
    }
    return @($running)
}

# latest.log is rewritten at every launch, so a shutdown marker in it belongs to the newest launch of that instance.
function Test-CmaClientLoggedShutdown {
    param([string]$InstanceRoot = '')
    if ([string]::IsNullOrWhiteSpace($InstanceRoot)) { return $false }
    foreach ($gameDirectory in 'minecraft', '.minecraft') {
        $log = Join-Path (Join-Path (Join-Path $InstanceRoot $gameDirectory) 'logs') 'latest.log'
        if ((Test-Path -LiteralPath $log -PathType Leaf) -and
            (Select-String -LiteralPath $log -SimpleMatch -Pattern $script:CmaClientShutdownMarkers -Quiet)) {
            return $true
        }
    }
    return $false
}

# A client can finish shutting down and still leave its process alive (native exit handlers such as WaterMedia/libvlc).
# Ending it is the owner's call, so finish accepts it only when its own log proves the shutdown and the note hands every
# PID to the owner.
function Assert-CmaLingeringClients {
    param([object[]]$Running = @(), [string]$ClientNote = '')
    if (@($Running).Count -eq 0) {
        throw '-ClientDisposition lingering-after-shutdown needs a client that is still running; nothing lingers, so use closed.'
    }
    foreach ($client in @($Running)) {
        if (-not (Test-CmaClientLoggedShutdown -InstanceRoot $client.instanceRoot)) {
            throw ("$($client.instance) (PID $($client.processId)) has not logged a full shutdown ('Stopping!' in its latest.log). " +
                'Quit it with client.quit first; lingering-after-shutdown only covers a process that stays alive after shutting down.')
        }
        if ($ClientNote -notmatch ('(?<!\d)' + $client.processId + '(?!\d)')) {
            throw "-ClientNote must name the lingering PID $($client.processId) of $($client.instance) so the owner can end it."
        }
    }
}

# Agents must not leave a client running for the owner to find hours later. Finish refuses while a client of an
# instance this session touched is still running, unless the owner asked to keep it open or is playing on it. A client
# that started after the session's successful quit of that instance is listed but does not block.
function Assert-CmaClientDisposition {
    param(
        [string]$ClientDisposition = '',
        [string]$ClientNote = '',
        [Parameter(Mandatory = $true)]$Session,
        $JavaProcesses = $null
    )
    if ([string]::IsNullOrWhiteSpace($ClientDisposition)) {
        throw ('Finish requires -ClientDisposition (' + ($script:CmaClientDispositions -join ', ') +
            '). Quit every Minecraft client this task launched or used with client.quit and verify the process exited before finishing.')
    }
    if ($ClientDisposition -notin $script:CmaClientDispositions) {
        throw "Unknown -ClientDisposition '$ClientDisposition'. Use one of: $($script:CmaClientDispositions -join ', ')."
    }
    $keptOpen = $ClientDisposition -like 'kept-open-*'
    $lingering = $ClientDisposition -eq 'lingering-after-shutdown'
    if ($keptOpen -and [string]::IsNullOrWhiteSpace($ClientNote)) {
        throw "-ClientDisposition $ClientDisposition requires -ClientNote naming the instance and the owner's instruction."
    }
    if ($lingering -and [string]::IsNullOrWhiteSpace($ClientNote)) {
        throw '-ClientDisposition lingering-after-shutdown requires -ClientNote naming each lingering PID and that the owner was told.'
    }
    $instances = @(Get-CmaSessionInstanceNames -Session $Session)
    $quitCutoffs = Get-CmaSessionQuitCutoffs -Session $Session
    $allRunning = @(Get-CmaRunningInstanceClients -InstanceNames $instances -JavaProcesses $JavaProcesses)
    $relaunched = @($allRunning | Where-Object { Test-CmaClientStartedAfterQuit -Client $_ -QuitCutoffs $quitCutoffs })
    $running = @($allRunning | Where-Object { -not (Test-CmaClientStartedAfterQuit -Client $_ -QuitCutoffs $quitCutoffs) })
    if ($lingering) {
        Assert-CmaLingeringClients -Running $running -ClientNote $ClientNote
    } elseif (-not $keptOpen -and $running.Count -gt 0) {
        $list = ($running | ForEach-Object { "$($_.instance) (PID $($_.processId))" }) -join ', '
        throw ("Minecraft is still running for an instance this session used: $list. Quit it with client.quit and verify " +
            'the process exited, retry once if it stays open, and report it to the owner if it still will not close. ' +
            'When it logged a full shutdown but the process stays alive, report the PID to the owner and use ' +
            '-ClientDisposition lingering-after-shutdown with -ClientNote naming that PID. ' +
            'Use -ClientDisposition kept-open-owner-request or kept-open-owner-playing with -ClientNote only when the owner ' +
            'asked to keep it open or is playing on it.')
    }
    return @{
        disposition = $ClientDisposition
        note = $ClientNote
        instances = $instances
        runningClients = @($running | ForEach-Object { [ordered]@{ instance = $_.instance; processId = $_.processId } })
        startedAfterSessionQuit = @($relaunched | ForEach-Object { [ordered]@{ instance = $_.instance; processId = $_.processId; startTimeUtc = $_.startTimeUtc.ToString('o') } })
    }
}
