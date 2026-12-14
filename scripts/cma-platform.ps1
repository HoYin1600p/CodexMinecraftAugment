Set-StrictMode -Version Latest

# Windows keeps its original APPDATA/CIM/user32 behavior; these helpers add the equivalent Linux and macOS routes.

function Test-CmaWindowsPlatform {
    return [System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT
}

function Test-CmaMacOSPlatform {
    if (Test-Path -LiteralPath Variable:IsMacOS) {
        return [bool]$IsMacOS
    }
    try {
        return [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([System.Runtime.InteropServices.OSPlatform]::OSX)
    } catch {
        return $false
    }
}

function Get-CmaEphemeralPortRange {
    param([string]$LinuxRangePath = '/proc/sys/net/ipv4/ip_local_port_range')
    if (Test-CmaWindowsPlatform) {
        return [pscustomobject]@{ first = 49152; last = 65535; source = 'windows-default' }
    }
    if (-not (Test-Path -LiteralPath $LinuxRangePath -PathType Leaf)) { return $null }
    $parts = @((Get-Content -LiteralPath $LinuxRangePath -Raw).Trim() -split '\s+')
    if ($parts.Count -ne 2) { throw "Unexpected ephemeral port range in ${LinuxRangePath}: $($parts -join ' ')" }
    return [pscustomobject]@{ first = [int]$parts[0]; last = [int]$parts[1]; source = $LinuxRangePath }
}

function Get-CmaBridgePortWarnings {
    param([int]$Port, $EphemeralRange)
    if ($null -eq $EphemeralRange -or $Port -lt $EphemeralRange.first -or $Port -gt $EphemeralRange.last) { return @() }
    return @("Bridge port $Port is inside the operating system's ephemeral port range $($EphemeralRange.first)-$($EphemeralRange.last) ($($EphemeralRange.source)). An outbound connection, such as a local game server's backend socket, can hold it and stop the bridge from binding. Prefer a port below $($EphemeralRange.first).")
}

function Get-CmaXdgDataHome {
    if (-not [string]::IsNullOrWhiteSpace($env:XDG_DATA_HOME)) {
        return [System.IO.Path]::GetFullPath($env:XDG_DATA_HOME)
    }
    return [System.IO.Path]::GetFullPath((Join-Path $HOME '.local/share'))
}

function Get-CmaDefaultPrismRoot {
    if (Test-CmaWindowsPlatform) {
        if ([string]::IsNullOrWhiteSpace($env:APPDATA)) {
            throw 'APPDATA is not set; supply -PrismRoot explicitly.'
        }
        return Join-Path $env:APPDATA 'PrismLauncher'
    }
    if (Test-CmaMacOSPlatform) {
        $macRoot = Join-Path $HOME 'Library/Application Support/PrismLauncher'
        if (Test-Path -LiteralPath (Join-Path $macRoot 'prismlauncher.cfg') -PathType Leaf) {
            return $macRoot
        }
        if (-not [string]::IsNullOrWhiteSpace($env:XDG_DATA_HOME)) {
            $xdgNative = Join-Path (Get-CmaXdgDataHome) 'PrismLauncher'
            if (Test-Path -LiteralPath (Join-Path $xdgNative 'prismlauncher.cfg') -PathType Leaf) {
                return $xdgNative
            }
        }
        return $macRoot
    }
    $native = Join-Path (Get-CmaXdgDataHome) 'PrismLauncher'
    $flatpak = Join-Path $HOME '.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher'
    foreach ($candidate in @($native, $flatpak)) {
        if (Test-Path -LiteralPath (Join-Path $candidate 'prismlauncher.cfg') -PathType Leaf) {
            return $candidate
        }
    }
    return $native
}

function Get-CmaPrismLauncherCandidates {
    if (Test-CmaWindowsPlatform) {
        $candidates = @()
        if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
            $candidates += Join-Path $env:LOCALAPPDATA 'Programs\PrismLauncher\prismlauncher.exe'
        }
        if (-not [string]::IsNullOrWhiteSpace($env:ProgramFiles)) {
            $candidates += Join-Path $env:ProgramFiles 'PrismLauncher\prismlauncher.exe'
        }
        if (-not [string]::IsNullOrWhiteSpace(${env:ProgramFiles(x86)})) {
            $candidates += Join-Path ${env:ProgramFiles(x86)} 'PrismLauncher\prismlauncher.exe'
        }
        return $candidates
    }
    $candidates = @()
    $onPath = Get-Command -Name 'prismlauncher' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $onPath) { $candidates += [string]$onPath.Source }
    if (Test-CmaMacOSPlatform) {
        $candidates += '/Applications/Prism Launcher.app/Contents/MacOS/prismlauncher'
        if (-not [string]::IsNullOrWhiteSpace($HOME)) {
            $candidates += Join-Path $HOME 'Applications/Prism Launcher.app/Contents/MacOS/prismlauncher'
        }
        $candidates += '/opt/homebrew/bin/prismlauncher', '/usr/local/bin/prismlauncher'
        return $candidates
    }
    $candidates += '/usr/bin/prismlauncher', '/usr/local/bin/prismlauncher'
    return $candidates
}

function Get-CmaPrismExecutable {
    foreach ($candidate in @(Get-CmaPrismLauncherCandidates)) {
        if (-not [string]::IsNullOrWhiteSpace($candidate) -and (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            return $candidate
        }
    }
    return $null
}

function Get-CmaJavaProcesses {
    $processes = if (Test-CmaWindowsPlatform) {
        @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
            ForEach-Object {
                $started = if ($null -ne $_.CreationDate) { ([datetime]$_.CreationDate).ToUniversalTime() } else { $null }
                [pscustomobject]@{
                    ProcessId = [int]$_.ProcessId; CommandLine = [string]$_.CommandLine
                    Name = ([string]$_.Name -replace '\.exe$', ''); StartTimeUtc = $started
                }
            })
    } else {
        @(Get-Process -Name 'java' -ErrorAction SilentlyContinue |
            ForEach-Object {
                $started = $null
                try { $started = $_.StartTime.ToUniversalTime() } catch { }
                [pscustomobject]@{ ProcessId = [int]$_.Id; CommandLine = [string]$_.CommandLine; Name = [string]$_.ProcessName; StartTimeUtc = $started }
            })
    }
    return @($processes | Where-Object { -not [string]::IsNullOrWhiteSpace($_.CommandLine) })
}

function Get-CmaHiddenWindowParameters {
    if (Test-CmaWindowsPlatform) {
        return @{ WindowStyle = 'Hidden' }
    }
    return @{}
}

function Resolve-CmaPosixDetachedLaunch {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @(),
        [Parameter(Mandatory = $true)][string]$LogPath,
        [string]$SetsidCommand = '',
        [string]$PythonCommand = '',
        [string]$NohupCommand = ''
    )
    if (-not [string]::IsNullOrWhiteSpace($SetsidCommand)) {
        return [pscustomobject]@{
            Strategy = 'setsid'
            Shell = '/bin/sh'
            ArgumentList = @('-c', 'log="$1"; shift; exec setsid "$@" </dev/null >>"$log" 2>&1', 'cma-detached', $LogPath, $FilePath) + $Arguments
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($PythonCommand)) {
        # macOS and minimal POSIX environments lack util-linux setsid; use setsid(2) / start_new_session=True via Python.
        $pyCode = "import os, subprocess, sys`ncmd = sys.argv[1:]`ntry:`n    os.setsid()`n    os.execvp(cmd[0], cmd)`nexcept PermissionError:`n    subprocess.Popen(cmd, start_new_session=True, close_fds=True)"
        return [pscustomobject]@{
            Strategy = 'python3'
            Shell = '/bin/sh'
            ArgumentList = @('-c', 'log="$1"; py="$2"; code="$3"; shift 3; exec "$py" -B -c "$code" "$@" </dev/null >>"$log" 2>&1', 'cma-detached', $LogPath, $PythonCommand, $pyCode, $FilePath) + $Arguments
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($NohupCommand)) {
        return [pscustomobject]@{
            Strategy = 'nohup'
            Shell = '/bin/sh'
            ArgumentList = @('-c', 'log="$1"; shift; exec nohup "$@" </dev/null >>"$log" 2>&1', 'cma-detached', $LogPath, $FilePath) + $Arguments
        }
    }
    throw 'setsid (util-linux), python3, or nohup is required to launch Minecraft independently of the calling process.'
}

function Start-CmaDetachedProcess {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @(),
        [Parameter(Mandatory = $true)][string]$LogDirectory,
        [Parameter(Mandatory = $true)][string]$LogName
    )
    if (Test-CmaWindowsPlatform) {
        $start = @{}
        if ($Arguments.Count -gt 0) {
            $start.ArgumentList = ($Arguments | ForEach-Object { '"' + $_.Replace('"', '\"') + '"' }) -join ' '
        }
        return Start-Process -FilePath $FilePath -WindowStyle Hidden -PassThru @start
    }
    # Without a new session and private stdio, the launcher and game inherit the caller's pipes (so a logged
    # caller never completes) and its process group (so stopping the caller also stops Minecraft). Start-Process
    # redirection is not enough: it hands the child pipes that PowerShell itself must keep draining.
    $setsidCmd = Get-Command -Name 'setsid' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    $pythonCmd = Get-Command -Name 'python3' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    $nohupCmd = Get-Command -Name 'nohup' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    [System.IO.Directory]::CreateDirectory($LogDirectory) | Out-Null
    $log = Join-Path $LogDirectory ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + "-$LogName.log")
    $spec = Resolve-CmaPosixDetachedLaunch -FilePath $FilePath -Arguments $Arguments -LogPath $log `
        -SetsidCommand $(if ($null -ne $setsidCmd) { [string]$setsidCmd.Source } else { '' }) `
        -PythonCommand $(if ($null -ne $pythonCmd) { [string]$pythonCmd.Source } else { '' }) `
        -NohupCommand $(if ($null -ne $nohupCmd) { [string]$nohupCmd.Source } else { '' })
    $startInfo = [System.Diagnostics.ProcessStartInfo]::new($spec.Shell)
    $startInfo.UseShellExecute = $false
    foreach ($value in $spec.ArgumentList) {
        $startInfo.ArgumentList.Add($value)
    }
    return [System.Diagnostics.Process]::Start($startInfo)
}

function Get-CmaGradleWrapper {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot)
    if (Test-CmaWindowsPlatform) {
        return Join-Path $RepositoryRoot 'gradlew.bat'
    }
    $wrapper = Join-Path $RepositoryRoot 'gradlew'
    # PowerShell hands a non-executable file to the desktop opener and reports success instead of building.
    if ((Test-Path -LiteralPath $wrapper -PathType Leaf) -and
        -not ((Get-Item -LiteralPath $wrapper).UnixFileMode -band [System.IO.UnixFileMode]::UserExecute)) {
        throw "Gradle wrapper is not executable: $wrapper. Run 'chmod +x gradlew'."
    }
    return $wrapper
}

function Assert-CmaWindowsOnly {
    param([Parameter(Mandatory = $true)][string]$Operation)
    if (-not (Test-CmaWindowsPlatform)) {
        throw "$Operation is Windows-only; it depends on Win32 window, process or companion APIs that are unavailable on this platform."
    }
}

function Get-CmaKWinCommand {
    if ($env:XDG_CURRENT_DESKTOP -notmatch 'KDE') { return $null }
    foreach ($name in @('qdbus6', 'qdbus')) {
        $command = Get-Command -Name $name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($null -ne $command) { return [string]$command.Source }
    }
    return $null
}

function Invoke-CmaKWinWindowActivation {
    param(
        [Parameter(Mandatory = $true)][string]$Qdbus,
        [Parameter(Mandatory = $true)][int]$ProcessId
    )
    # KWin scripts may activate windows on Wayland, where ordinary clients cannot take focus.
    $script = @"
const target = $ProcessId;
const windows = workspace.windowList ? workspace.windowList() : workspace.clientList();
for (let index = 0; index < windows.length; index++) {
    const window = windows[index];
    if (window.pid === target && window.normalWindow) {
        if (window.minimized) { window.minimized = false; }
        if (workspace.windowList) { workspace.activeWindow = window; } else { workspace.activeClient = window; }
        break;
    }
}
"@
    $plugin = 'cma-activate-' + [Guid]::NewGuid().ToString('N')
    $path = Join-Path ([System.IO.Path]::GetTempPath()) ($plugin + '.js')
    [System.IO.File]::WriteAllText($path, $script, [System.Text.UTF8Encoding]::new($false))
    try {
        $loaded = & $Qdbus org.kde.KWin /Scripting org.kde.kwin.Scripting.loadScript $path $plugin 2>$null
        $scriptId = 0
        if ($LASTEXITCODE -ne 0 -or -not [int]::TryParse(([string]$loaded).Trim(), [ref]$scriptId) -or $scriptId -lt 0) {
            return $false
        }
        & $Qdbus org.kde.KWin "/Scripting/Script$scriptId" org.kde.kwin.Script.run 2>$null | Out-Null
        $ran = $LASTEXITCODE -eq 0
        Start-Sleep -Milliseconds 150
        return $ran
    } finally {
        & $Qdbus org.kde.KWin /Scripting org.kde.kwin.Scripting.unloadScript $plugin 2>$null | Out-Null
        [System.IO.File]::Delete($path)
    }
}

function Invoke-CmaDesktopWindowActivation {
    param([Parameter(Mandatory = $true)][int]$ProcessId)
    if (Test-CmaWindowsPlatform) {
        throw 'Invoke-CmaDesktopWindowActivation is the non-Windows route; Windows callers use user32 directly.'
    }
    $kwin = Get-CmaKWinCommand
    if ($null -ne $kwin -and (Invoke-CmaKWinWindowActivation -Qdbus $kwin -ProcessId $ProcessId)) {
        return 'kwin-script'
    }
    if (-not [string]::IsNullOrWhiteSpace($env:DISPLAY)) {
        $xdotool = Get-Command -Name 'xdotool' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($null -ne $xdotool) {
            & $xdotool.Source search --onlyvisible --pid $ProcessId windowactivate 2>$null | Out-Null
            if ($LASTEXITCODE -eq 0) { return 'xdotool' }
        }
        $wmctrl = Get-Command -Name 'wmctrl' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($null -ne $wmctrl) {
            $window = @(& $wmctrl.Source -lp 2>$null | Where-Object { ($_ -split '\s+')[2] -eq [string]$ProcessId }) | Select-Object -First 1
            if ($null -ne $window) {
                & $wmctrl.Source -ia (($window -split '\s+')[0]) 2>$null | Out-Null
                if ($LASTEXITCODE -eq 0) { return 'wmctrl' }
            }
        }
    }
    return ''
}
