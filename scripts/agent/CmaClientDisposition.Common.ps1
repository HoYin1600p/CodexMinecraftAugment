. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$script:CmaClientDispositions = @('none', 'closed', 'kept-open-owner-request', 'kept-open-owner-playing')

# Prism instance names referenced by this session's logged commands (-InstanceName/-Instance arguments and
# ...\instances\<name>\ paths such as bridge token files).
function Get-CmaSessionInstanceNames {
    param([Parameter(Mandatory = $true)]$Session)
    $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($event in Read-CmaSessionEvents -Session $Session) {
        if ($event.type -ne 'command.start') { continue }
        $text = [string]$event.message
        foreach ($match in [regex]::Matches($text, '(?i)-Instance(?:Name)?\s+(?:''((?:[^'']|'''')+)''|"([^"]+)"|([^\s''"`]+))')) {
            $value = @($match.Groups[1].Value.Replace("''", "'"), $match.Groups[2].Value, $match.Groups[3].Value) |
                Where-Object { $_ } | Select-Object -First 1
            if ($value -and $value -notmatch '^\$') { [void]$names.Add($value) }
        }
        foreach ($match in [regex]::Matches($text, '(?i)[\\/]instances[\\/]+([^\\/''"]+)[\\/]')) {
            [void]$names.Add($match.Groups[1].Value)
        }
    }
    return @($names | Sort-Object)
}

# Game processes whose command line runs from one of the named Prism instances.
function Get-CmaRunningInstanceClients {
    param([string[]]$InstanceNames = @(), $JavaProcesses = $null)
    if (@($InstanceNames).Count -eq 0) { return @() }
    if ($null -eq $JavaProcesses) {
        $JavaProcesses = @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
            Where-Object { -not [string]::IsNullOrWhiteSpace($_.CommandLine) })
    }
    $running = foreach ($name in $InstanceNames) {
        $pattern = '(?i)[\\/]instances[\\/]+' + [regex]::Escape($name) + '[\\/]'
        foreach ($process in @($JavaProcesses)) {
            if ([string]$process.CommandLine -match $pattern) {
                [pscustomobject]@{ instance = $name; processId = [int]$process.ProcessId }
            }
        }
    }
    return @($running)
}

# Agents must not leave a client running for the owner to find hours later. Finish refuses while a client of an
# instance this session touched is still running, unless the owner asked to keep it open or is playing on it.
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
    if ($keptOpen -and [string]::IsNullOrWhiteSpace($ClientNote)) {
        throw "-ClientDisposition $ClientDisposition requires -ClientNote naming the instance and the owner's instruction."
    }
    $instances = @(Get-CmaSessionInstanceNames -Session $Session)
    $running = @(Get-CmaRunningInstanceClients -InstanceNames $instances -JavaProcesses $JavaProcesses)
    if (-not $keptOpen -and $running.Count -gt 0) {
        $list = ($running | ForEach-Object { "$($_.instance) (PID $($_.processId))" }) -join ', '
        throw ("Minecraft is still running for an instance this session used: $list. Quit it with client.quit and verify " +
            'the process exited, retry once if it stays open, and report it to the owner if it still will not close. ' +
            'Use -ClientDisposition kept-open-owner-request or kept-open-owner-playing with -ClientNote only when the owner ' +
            'asked to keep it open or is playing on it.')
    }
    return @{
        disposition = $ClientDisposition
        note = $ClientNote
        instances = $instances
        runningClients = @($running | ForEach-Object { [ordered]@{ instance = $_.instance; processId = $_.processId } })
    }
}
