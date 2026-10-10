Set-StrictMode -Version Latest

# Reads Prism's own launcher log (<Prism root>/logs/PrismLauncher-0.log) so a launch request can fail fast with the
# reason Prism gave (for example component metadata that could not be downloaded) instead of waiting for a game
# process that will never start. Dot-sourced by prism-codex.ps1.

function Get-CmaPrismLogPath {
    param([Parameter(Mandatory = $true)][string]$PrismRoot)
    return Join-Path (Join-Path $PrismRoot 'logs') 'PrismLauncher-0.log'
}

# Current length of the log in bytes (0 when it does not exist), used as the offset before a launch request.
function Get-CmaPrismLogOffset {
    param([Parameter(Mandatory = $true)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return [long]0 }
    return [long](Get-Item -LiteralPath $Path).Length
}

# Text appended to the log after Offset. Prism keeps the file open, so it is read with shared access.
function Read-CmaPrismLogSince {
    param([Parameter(Mandatory = $true)][string]$Path, [long]$Offset = 0)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return '' }
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read,
        [System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete)
    try {
        if ($Offset -gt $stream.Length) { $Offset = 0 }  # rotated or truncated
        $null = $stream.Seek($Offset, [System.IO.SeekOrigin]::Begin)
        $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8)
        return $reader.ReadToEnd()
    } finally {
        $stream.Dispose()
    }
}

# The first launch-blocking error Prism logged for one instance in Text, or $null. Prism quotes the instance's
# display name ("<name>" | ...) on instance lines.
function Find-CmaPrismLaunchFailure {
    param([string]$Text, [string[]]$InstanceNames)
    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    $names = @($InstanceNames | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | ForEach-Object { [regex]::Escape($_) })
    if ($names.Count -eq 0) { return $null }
    $instance = '"(?:' + ($names -join '|') + ')"'
    $patterns = @(
        ($instance + '\s*\|\s*Component list update/resolve task failed\.\s*Reason:\s*"?(?<reason>.+)$'),
        ($instance + '.*?(?<reason>(?:Launch|Instance launch) (?:failed|aborted).*)$')
    )
    foreach ($line in ($Text -split "`r?`n")) {
        foreach ($pattern in $patterns) {
            $m = [regex]::Match($line, $pattern, [System.Text.RegularExpressions.RegexOptions]::IgnoreCase)
            if ($m.Success) {
                $reason = $m.Groups['reason'].Value.Trim().TrimEnd('"').Replace('\n', ' ')
                $reason = ($reason -replace '\s*\(unknown:0\)\s*$', '').Trim().TrimEnd('"')
                return [pscustomobject]@{ reason = $reason; line = $line.Trim() }
            }
        }
    }
    return $null
}
