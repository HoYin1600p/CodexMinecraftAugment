Set-StrictMode -Version Latest

function Get-CmaShutdownEvidence {
    param([AllowEmptyCollection()][string[]]$LogLines)
    $clientStopping = $false
    $serverStopping = $false
    $worldSaved = $false
    foreach ($line in $LogLines) {
        if ($line -match '(?:\[net\.minecraft\.server\.MinecraftServer/\]|\[minecraft/MinecraftServer\]|\[Server thread/INFO\](?:\s*\([^)]+\))?):\s*Stopping server') { $serverStopping = $true }
        elseif ($line -match 'All dimensions are saved') { $worldSaved = $true }
        elseif ($line -match '\[(?:net\.minecraft\.client\.Minecraft/|Render thread/INFO|minecraft/Minecraft)\]:\s*Stopping!') { $clientStopping = $true }
    }
    return [ordered]@{
        clientStopping = $clientStopping
        serverStopping = $serverStopping
        worldSaved = $worldSaved
        complete = $clientStopping -and (-not $serverStopping -or $worldSaved)
    }
}

function Get-CmaStopDecision {
    param(
        [bool]$ProcessAlive,
        $Evidence,
        [double]$SecondsSinceEvidence,
        [int]$ForceAfterShutdownSeconds
    )
    if (-not $ProcessAlive) { return 'exited' }
    if (-not $Evidence.complete) { return 'waiting' }
    if ($ForceAfterShutdownSeconds -le 0) { return 'stalled' }
    if ($SecondsSinceEvidence -ge $ForceAfterShutdownSeconds) { return 'force' }
    return 'waiting'
}

function Read-CmaLogLinesFrom {
    param([string]$Path, [long]$Offset)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return @() }
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
    try {
        if ($stream.Length -lt $Offset) { $Offset = 0 }
        [void]$stream.Seek($Offset, [System.IO.SeekOrigin]::Begin)
        $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8)
        $text = $reader.ReadToEnd()
    } finally {
        $stream.Dispose()
    }
    return @($text -split "`r?`n" | Where-Object { $_ -ne '' })
}
