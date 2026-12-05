# Helpers for running a spec against a client that stays open (Invoke-McCheck.ps1 -KeepClient / -NoLaunch).
# Kept apart from McCheck.Lib.ps1 on purpose: the library holds the spec model and the CMA call transport.

# Size in bytes of a file (0 when it does not exist). The game holds latest.log open, so read the length only.
function Get-McLogLength {
    param([string]$Path)
    if (-not $Path -or -not (Test-Path -LiteralPath $Path -PathType Leaf)) { return [long]0 }
    return [long](Get-Item -LiteralPath $Path).Length
}

# Lines of a log from a byte offset on. An offset past the end of the file means the log was rotated (a new client
# launch starts a new latest.log), so the whole file is read. Returns $null when the file does not exist.
function Read-McLogLinesFrom {
    param([string]$Path, [long]$Offset = 0)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $null }
    $stream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        if ($Offset -gt 0 -and $Offset -le $stream.Length) { $null = $stream.Seek($Offset, [IO.SeekOrigin]::Begin) }
        $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8)
        $lines = [System.Collections.Generic.List[string]]::new()
        while ($null -ne ($line = $reader.ReadLine())) { $lines.Add($line) }
        return $lines.ToArray()
    }
    finally { $stream.Dispose() }
}
