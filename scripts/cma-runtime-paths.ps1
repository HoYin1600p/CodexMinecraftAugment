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
    return Join-Path (Join-Path (Get-CmaRuntimeRoot) 'instances') $key
}

function Get-CmaRuntimeRegistryPath {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    return Join-Path (Get-CmaInstanceRuntimeDirectory -GameRoot $GameRoot) 'runtime/bridge-instance.json'
}
