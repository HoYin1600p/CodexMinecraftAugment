<#
.SYNOPSIS
    Offline-safe installer for the zero-dependency CMA CLI (`cma`).

.DESCRIPTION
    Compatible with both Windows PowerShell 5.1 and PowerShell 7+.
    Locates a real Python 3.10+ interpreter (explicitly rejecting Microsoft Store
    WindowsApps python stubs), then runs `python -B -m cma_cli self-install` to
    persist config, write the user-site `.pth` file, create `~/.local/bin/cma.cmd`
    and `~/.local/bin/cma`, and register `%USERPROFILE%\.local\bin` in the user
    PATH (preserving REG_EXPAND_SZ, never calling `setx`).
#>
[CmdletBinding()]
param(
    [string]$PrismRoot = '',
    [string]$ShadowRoot = '',
    [string]$PythonExe = '',
    [switch]$SkipPip,
    [switch]$Json
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Invoke-NativeCommand {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$ArgumentList = @(),
        [switch]$SuppressStderr,
        [switch]$CaptureStdout
    )
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $global:LASTEXITCODE = 0
        if ($CaptureStdout) {
            if ($SuppressStderr) {
                $out = @(& $FilePath @ArgumentList 2>$null)
            } else {
                $out = @(& $FilePath @ArgumentList)
            }
            $code = $LASTEXITCODE
            return [pscustomobject]@{ ExitCode = $code; Output = $out }
        } else {
            if ($SuppressStderr) {
                & $FilePath @ArgumentList 2>$null
            } else {
                & $FilePath @ArgumentList
            }
            $code = $LASTEXITCODE
            return [pscustomobject]@{ ExitCode = $code; Output = @() }
        }
    } finally {
        $ErrorActionPreference = $prevEap
    }
}

function Test-IsWindowsAppsStub {
    param([string]$Candidate)
    if ([string]::IsNullOrWhiteSpace($Candidate)) { return $true }
    return ($Candidate -match '(?i)(?:^|[\\/])Microsoft[\\/]WindowsApps[\\/]python[^\\/]*$')
}

function Resolve-RealPython {
    param([string]$CandidatePath)
    if ([string]::IsNullOrWhiteSpace($CandidatePath)) { return $null }
    if (Test-IsWindowsAppsStub -Candidate $CandidatePath) { return $null }
    if (-not (Test-Path -LiteralPath $CandidatePath -PathType Leaf)) { return $null }

    $probeCode = 'import sys; print(sys.executable); print(str(sys.version_info[0]) + chr(46) + str(sys.version_info[1]))'
    try {
        $res = Invoke-NativeCommand -FilePath $CandidatePath -ArgumentList @('-B', '-c', $probeCode) -SuppressStderr -CaptureStdout
        $output = @($res.Output)
        if ($res.ExitCode -ne 0 -or $output.Count -lt 2) { return $null }
        $exe = ([string]$output[0]).Trim()
        $ver = ([string]$output[1]).Trim()
        if (Test-IsWindowsAppsStub -Candidate $exe) { return $null }
        if ($ver -match '^(\d+)\.(\d+)$') {
            $major = [int]$Matches[1]
            $minor = [int]$Matches[2]
            if ($major -gt 3 -or ($major -eq 3 -and $minor -ge 10)) {
                return [pscustomobject]@{
                    Executable = $exe
                    Version    = $ver
                }
            }
        }
    } catch {
        return $null
    }
    return $null
}

function Find-CmaPython {
    param([string]$ExplicitPython)

    if (-not [string]::IsNullOrWhiteSpace($ExplicitPython)) {
        if (Test-IsWindowsAppsStub -Candidate $ExplicitPython) {
            throw "Refusing Microsoft Store Python stub: $ExplicitPython. Provide a real Python 3.10+ executable."
        }
        $found = Resolve-RealPython -CandidatePath $ExplicitPython
        if ($null -eq $found) {
            throw "Explicit -PythonExe is not a working Python 3.10+ interpreter: $ExplicitPython"
        }
        return $found
    }

    $candidates = New-Object System.Collections.Generic.List[string]

    # 1. Windows Python Launcher (`py -3`)
    $pyLauncher = Get-Command py -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $pyLauncher) {
        try {
            $pyRes = Invoke-NativeCommand -FilePath $pyLauncher.Source -ArgumentList @('-3', '-B', '-c', 'import sys; print(sys.executable)') -SuppressStderr -CaptureStdout
            $pyOut = @($pyRes.Output)
            if ($pyRes.ExitCode -eq 0 -and $pyOut.Count -ge 1) {
                $p = ([string]$pyOut[0]).Trim()
                if (-not [string]::IsNullOrWhiteSpace($p)) { [void]$candidates.Add($p) }
            }
        } catch {}
    }

    # 2. `python` and `python3` on PATH (skipping WindowsApps Store stubs)
    foreach ($cmdName in @('python', 'python3')) {
        $cmds = @(Get-Command $cmdName -All -ErrorAction SilentlyContinue)
        foreach ($cmd in $cmds) {
            if ($cmd.CommandType -eq 'Application' -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
                if (-not (Test-IsWindowsAppsStub -Candidate $cmd.Source)) {
                    [void]$candidates.Add($cmd.Source)
                }
            }
        }
    }

    # 3. Standard Windows Python 3.x installation folders (newest minor version first)
    $searchGlobs = @()
    if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        $searchGlobs += (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python3*\python.exe')
    }
    if (-not [string]::IsNullOrWhiteSpace($env:ProgramFiles)) {
        $searchGlobs += (Join-Path $env:ProgramFiles 'Python3*\python.exe')
    }
    $searchGlobs += 'C:\Python3*\python.exe'

    foreach ($glob in $searchGlobs) {
        $foundPaths = @(Get-Item -Path $glob -ErrorAction SilentlyContinue | Sort-Object FullName -Descending)
        foreach ($item in $foundPaths) {
            [void]$candidates.Add($item.FullName)
        }
    }

    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($cand in $candidates) {
        if (-not $seen.Add($cand)) { continue }
        $resolved = Resolve-RealPython -CandidatePath $cand
        if ($null -ne $resolved) {
            return $resolved
        }
    }

    return $null
}

$repoRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
$python = Find-CmaPython -ExplicitPython $PythonExe
if ($null -eq $python) {
    Write-Error (
        "No real Python 3.10+ interpreter was found (Microsoft Store WindowsApps stubs are rejected).`n" +
        "Install Python 3.10+ from https://www.python.org/downloads/ or run: winget install Python.Python.3.12`n" +
        "Then re-run: powershell -NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    )
    exit 1
}

$cliArgs = New-Object System.Collections.Generic.List[string]
[void]$cliArgs.Add('-B')
[void]$cliArgs.Add('-m')
[void]$cliArgs.Add('cma_cli')
[void]$cliArgs.Add('self-install')
[void]$cliArgs.Add('--repo')
[void]$cliArgs.Add($repoRoot)
if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
    [void]$cliArgs.Add('--prism')
    [void]$cliArgs.Add($PrismRoot)
}
if (-not [string]::IsNullOrWhiteSpace($ShadowRoot)) {
    [void]$cliArgs.Add('--shadow')
    [void]$cliArgs.Add($ShadowRoot)
}
if ($SkipPip) {
    [void]$cliArgs.Add('--skip-pip')
}
if ($Json) {
    [void]$cliArgs.Add('--json')
}

$previousPythonPath = $env:PYTHONPATH
try {
    if ([string]::IsNullOrWhiteSpace($previousPythonPath)) {
        $env:PYTHONPATH = $repoRoot
    } else {
        $env:PYTHONPATH = "$repoRoot$([System.IO.Path]::PathSeparator)$previousPythonPath"
    }
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $global:LASTEXITCODE = 0
        & $python.Executable @($cliArgs.ToArray())
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEap
    }
} finally {
    $env:PYTHONPATH = $previousPythonPath
}

if ($exitCode -ne 0) {
    exit $exitCode
}

if (-not $Json) {
    $isWin = ($env:OS -eq 'Windows_NT')
    $binDir = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.local/bin'
    Write-Host ''
    Write-Host "Installed with Python $($python.Version) ($($python.Executable))."
    if ($isWin) {
        $shimPath = Join-Path $binDir 'cma.cmd'
        Write-Host 'Next step: open a new terminal so the updated user PATH takes effect, then run: cma doctor'
        Write-Host "In already-open PowerShell terminals, invoke immediately: & `"$shimPath`" doctor"
    } else {
        $shimPath = Join-Path $binDir 'cma'
        Write-Host "Ensure `"$binDir`" is on your shell PATH, then run: cma doctor"
        Write-Host "Or invoke immediately in sh/bash/zsh: `"$shimPath`" doctor (in pwsh: & `"$shimPath`" doctor)"
    }
}

exit 0
