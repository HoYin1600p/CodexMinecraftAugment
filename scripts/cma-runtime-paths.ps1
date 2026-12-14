Set-StrictMode -Version Latest

function Get-CmaRuntimeRoot {
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_RUNTIME_ROOT)) {
        return [System.IO.Path]::GetFullPath($env:CMA_RUNTIME_ROOT)
    }
    if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        return [System.IO.Path]::GetFullPath((Join-Path $env:LOCALAPPDATA 'CodexMinecraftAugment/runtime'))
    }
    if (-not [string]::IsNullOrWhiteSpace($env:XDG_STATE_HOME)) {
        return [System.IO.Path]::GetFullPath((Join-Path $env:XDG_STATE_HOME 'codex-minecraft-augment'))
    }
    return [System.IO.Path]::GetFullPath((Join-Path $HOME '.local/state/codex-minecraft-augment'))
}

function Get-CmaInstanceRuntimeDirectory {
    param([Parameter(Mandatory = $true)][string]$GameRoot)

    $identity = [System.IO.Path]::GetFullPath($GameRoot).TrimEnd(
        [System.IO.Path]::DirectorySeparatorChar,
        [System.IO.Path]::AltDirectorySeparatorChar
    ).Replace('\', '/')
    if ($env:OS -eq 'Windows_NT') {
        $identity = $identity.ToLowerInvariant()
    }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($identity)
        $key = ([System.BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
    } finally {
        $sha.Dispose()
    }
    $runtimeRoot = Get-CmaRuntimeRoot
    $pointer = Join-Path $GameRoot 'config/cma/shadow-runtime-root.txt'
    if ((Test-Path -LiteralPath $pointer -PathType Leaf) -and (Get-Item -LiteralPath $pointer).Length -le 16384) {
        . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
        $expected = Get-CmaOperationalDirectory -Name 'client-runtime'
        $configured = (Get-Content -LiteralPath $pointer -Raw).Trim()
        if ([IO.Path]::GetFullPath($configured) -eq [IO.Path]::GetFullPath($expected)) {
            $legacyRegistry = Join-Path (Join-Path (Join-Path $runtimeRoot 'instances') $key) 'runtime/bridge-instance.json'
            $legacyRunning = $false
            if (Test-Path -LiteralPath $legacyRegistry -PathType Leaf) {
                try {
                    $legacy = Get-Content -LiteralPath $legacyRegistry -Raw | ConvertFrom-Json
                    $legacyRunning = $legacy.gameRoot -eq [IO.Path]::GetFullPath($GameRoot) -and
                        $null -ne (Get-Process -Id ([int]$legacy.processId) -ErrorAction SilentlyContinue)
                } catch { $legacyRunning = $false }
            }
            if (-not $legacyRunning) { $runtimeRoot = $expected }
        }
    }
    return Join-Path (Join-Path $runtimeRoot 'instances') $key
}

function Get-CmaRuntimeRegistryPath {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    return Join-Path (Get-CmaInstanceRuntimeDirectory -GameRoot $GameRoot) 'runtime/bridge-instance.json'
}

# Prism starts Java with forward-slash paths (for example instances/<id>/libraries), so compare with
# normalized separators and require a path boundary so "<id>" does not match "<id> 2".
function Test-CmaCommandLineUsesPath {
    param([string]$CommandLine, [string]$Path)
    if ([string]::IsNullOrWhiteSpace($CommandLine) -or [string]::IsNullOrWhiteSpace($Path)) {
        return $false
    }
    $line = $CommandLine.Replace('/', '\')
    $target = [System.IO.Path]::GetFullPath($Path).Replace('/', '\').TrimEnd('\')
    # Java arguments reference files inside the instance, so the directory is followed by a separator, a
    # closing quote or a classpath separator. Whitespace is not a boundary: "<id>" must not match "<id> 2".
    if ([System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT) {
        return [regex]::IsMatch($line, '(?i)' + [regex]::Escape($target) + '(?=[\\";]|$)')
    }
    # POSIX paths are case-sensitive and separate classpath entries with ':'.
    return [regex]::IsMatch($line, [regex]::Escape($target) + '(?=[\\":]|$)')
}
