[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$InstanceName,
    [string]$PrismRoot = '',
    [double]$Hours = 4,
    [int]$HistogramMinutes = 5,
    [int]$DumpMinutes = 60,
    [int]$MaxRooms = 0,
    [string]$OutputDirectory = '',
    [switch]$NoDumps,
    # Keep the vault clock paused for the whole run (vault.time.hold).
    [switch]$NoTimeHold,
    # Per room, before eating its cake: break the room's unlooted vault chests
    # (creative breaking generates their loot) and stand on its spawners so
    # the player's kill ability clears what they spawn.
    [switch]$Loot,
    [int]$ChestsPerRoom = 20,
    [int]$ChestDwellSeconds = 2,
    [int]$SpawnersPerRoom = 4,
    [int]$SpawnerDwellSeconds = 15,
    [int]$MinChestsBeforeSpawners = 2,
    # Seconds to wait for the next cake room to finish generating.
    [int]$GenerationTimeoutSeconds = 60,
    # The CMA checkout whose scripts drive the client (defaults to the enclosing CMA checkout).
    [string]$RepositoryRoot = ''
)
# Vault Hunters cake-vault soak test for long-session memory and lag.
#
# Uses CMA's vault.* integration: vault.cake gives the
# exact cake position (or "generating" while the next room is built),
# vault.teleport moves the player server-side, vault.room.scan lists the
# room's chests and spawners, and vault.time.hold keeps the clock paused.
# The player must already be inside a cake vault, in singleplayer. Each room:
# teleport onto the cake, optionally loot chests / visit spawners, eat the
# cake with a verified right-click, wait for the next cake. Class histograms
# every -HistogramMinutes, heap dumps every -DumpMinutes. Stops on crash,
# client exit, -Hours, -MaxRooms, or when the cake objective completes.
# Output goes under the CMA shadow workspace (logs\soak\<utc stamp>).
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3
if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
}
$repo = (Resolve-Path -LiteralPath $RepositoryRoot).Path
Set-Location -LiteralPath $repo
$agent = Join-Path $repo 'scripts\cma-agent.ps1'
. (Join-Path $repo 'scripts\agent\AgentLog.Common.ps1')
. (Join-Path $repo 'scripts\cma-platform.ps1')

$resolvedPrismRoot = if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot } else { Get-CmaDefaultPrismRoot }
$instanceRoot = Join-Path (Join-Path $resolvedPrismRoot 'instances') $InstanceName
$game = Join-Path $instanceRoot '.minecraft'
if (-not (Test-Path -LiteralPath $game)) { $game = Join-Path $instanceRoot 'minecraft' }
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path (Get-CmaShadowWorkspace) ('logs\soak\cake-' + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'))
}
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$events = Join-Path $OutputDirectory 'events.jsonl'
$jcmdCommand = Get-Command jcmd.exe -ErrorAction SilentlyContinue
if (-not $jcmdCommand) { $jcmdCommand = Get-Command jcmd -ErrorAction SilentlyContinue }
$jcmd = if ($jcmdCommand) {
    $jcmdCommand.Source
} elseif ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/jcmd.exe') -PathType Leaf)) {
    Join-Path $env:JAVA_HOME 'bin/jcmd.exe'
} elseif ($env:JAVA_HOME -and (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin/jcmd') -PathType Leaf)) {
    Join-Path $env:JAVA_HOME 'bin/jcmd'
} else {
    throw 'jcmd was not found on PATH or under JAVA_HOME/bin. Add a JDK bin directory to PATH before running a cake soak.'
}

$script:started = Get-Date
$script:rooms = 0
$script:chestsBroken = 0
$script:spawnerVisits = 0

function Write-SoakEvent([string]$kind, [hashtable]$data = @{}) {
    $data['kind'] = $kind
    $data['utc'] = (Get-Date).ToUniversalTime().ToString('o')
    $data['elapsedSeconds'] = [int]((Get-Date) - $script:started).TotalSeconds
    $data['rooms'] = $script:rooms
    Add-Content -LiteralPath $events -Value ($data | ConvertTo-Json -Compress -Depth 6)
    $extra = ($data.GetEnumerator() | Where-Object { $_.Key -notin 'kind', 'utc', 'elapsedSeconds', 'rooms' } | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '
    Write-Host ('[{0,6}s rooms={1}] {2} {3}' -f $data['elapsedSeconds'], $script:rooms, $kind, $extra)
}

function Get-GamePid {
    $p = Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" |
        Where-Object { $_.CommandLine -match [regex]::Escape($InstanceName) } | Select-Object -First 1
    if ($p) { $p.ProcessId } else { $null }
}

function Get-NewCrashes([datetime]$since) {
    foreach ($dir in @((Join-Path $game 'crash-reports'), $game, $instanceRoot)) {
        if (-not (Test-Path -LiteralPath $dir)) { continue }
        Get-ChildItem -LiteralPath $dir -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '^(crash-.*\.txt|hs_err_pid\d+\.log)$' -and $_.LastWriteTime -ge $since }
    }
}

function Invoke-Cma([string]$action, [hashtable]$arguments = @{}) {
    $json = $arguments | ConvertTo-Json -Compress
    $agentParams = @{
        InstanceName  = $InstanceName
        Action        = $action
        ArgumentsJson = $json
    }
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $agentParams['PrismRoot'] = $PrismRoot }
    $result = & $agent do @agentParams | ConvertFrom-Json
    if ($result.status -ne 'SUCCEEDED') { throw "$action failed: $($result.message)" }
    $result
}

function Save-Histogram([string]$label) {
    $gamePid = Get-GamePid; if (-not $gamePid) { throw 'Client is not running' }
    $file = Join-Path $OutputDirectory ("histo-{0:D6}s-{1}.txt" -f [int]((Get-Date) - $script:started).TotalSeconds, $label)
    & $jcmd $gamePid GC.class_histogram | Set-Content -LiteralPath $file
    $total = ((Get-Content -LiteralPath $file -Tail 1) -replace '\s+', ' ').Trim()
    $proc = Get-Process -Id $gamePid
    Write-SoakEvent 'histogram' @{ file = (Split-Path -Leaf $file); total = $total; privateMB = [int]($proc.PrivateMemorySize64 / 1MB) }
}

function Save-HeapDump([string]$label) {
    $gamePid = Get-GamePid; if (-not $gamePid) { throw 'Client is not running' }
    $name = "heap-{0:D6}s-{1}.hprof" -f [int]((Get-Date) - $script:started).TotalSeconds, $label
    # jcmd splits arguments at spaces, so dump to a space-free path first.
    $temp = Join-Path ([System.IO.Path]::GetTempPath()) $name
    if ($temp -match ' ') { throw "Temp path has spaces: $temp" }
    & $jcmd $gamePid GC.heap_dump $temp | Out-Null
    $target = Join-Path $OutputDirectory $name
    Move-Item -LiteralPath $temp -Destination $target -Force
    Write-SoakEvent 'heap-dump' @{ file = $name; megabytes = [int]((Get-Item -LiteralPath $target).Length / 1MB) }
}

function Teleport-OnTop($block) {
    Invoke-Cma 'vault.teleport' @{ target = 'pos'; x = $block.x + 0.5; y = $block.y + 1; z = $block.z + 0.5 } | Out-Null
    Start-Sleep -Milliseconds 250
}

function Wait-ReadyCake {
    $deadline = (Get-Date).AddSeconds($GenerationTimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $cake = (Invoke-Cma 'vault.cake').data
        switch ($cake.state) {
            'ready' {
                if ($cake.PSObject.Properties['blockPresent'] -and $cake.blockPresent) { return $cake }
                if ($cake.PSObject.Properties['chunkLoaded'] -and -not $cake.chunkLoaded) {
                    # Far away: teleporting there loads the chunk so the block can be verified.
                    Invoke-Cma 'vault.teleport' @{ target = 'cake' } | Out-Null
                }
            }
            'complete' { return $cake }
            'none' { return $cake }
        }
        Start-Sleep -Seconds 1
    }
    $null
}

function Invoke-RoomActivity {
    $scan = (Invoke-Cma 'vault.room.scan' @{ kinds = 'chests,spawners'; limit = 256 }).data
    $blocks = @($scan.blocks)
    $chests = @($blocks | Where-Object { $_.kind -eq 'chests' -and -not $_.generated } | Select-Object -First $ChestsPerRoom)
    foreach ($chest in $chests) {
        $startedAt = Get-Date
        try {
            Teleport-OnTop $chest
            # Right-click opens the chest, which generates its loot for the player;
            # close the screen again as soon as the chest inventory is open.
            # Chests under low ceilings or against walls can't be aimed at from
            # on top: retry once, then from each side at the chest's own level.
            $aimed = $false
            $stands = @(@(0, 1, 0), @(0, 1, 0), @(1, 0, 0), @(-1, 0, 0), @(0, 0, 1), @(0, 0, -1))
            for ($i = 0; $i -lt $stands.Count -and -not $aimed; $i++) {
                if ($i -ge 2) {
                    $o = $stands[$i]
                    Invoke-Cma 'vault.teleport' @{ target = 'pos'; x = $chest.x + $o[0] + 0.5; y = $chest.y + $o[1]; z = $chest.z + $o[2] + 0.5 } | Out-Null
                    Start-Sleep -Milliseconds 250
                } elseif ($i -eq 1) {
                    Start-Sleep -Milliseconds 250
                }
                try {
                    Invoke-Cma 'world.aim.block' @{ x = $chest.x; y = $chest.y; z = $chest.z } | Out-Null
                    $aimed = $true
                } catch {
                    if ($i -eq $stands.Count - 1) { throw }
                }
            }
            Invoke-Cma 'world.use.block' @{ expectedId = $chest.id; x = $chest.x; y = $chest.y; z = $chest.z } | Out-Null
            $until = (Get-Date).AddSeconds(1.5)
            while ((Get-Date) -lt $until) {
                $stateParams = @{ InstanceName = $InstanceName; CompactInventory = $true }
                if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $stateParams['PrismRoot'] = $PrismRoot }
                $state = & $agent state @stateParams | Out-String
                $screen = [regex]::Match($state, '"screen"\s*:\s*"([^"]*)"').Groups[1].Value
                if ($screen -and $screen -ne 'none') { Invoke-Cma 'screen.close' | Out-Null; break }
                Start-Sleep -Milliseconds 100
            }
        } catch {
            Write-SoakEvent 'chest-failed' @{ id = $chest.id; x = $chest.x; y = $chest.y; z = $chest.z; error = "$($_.Exception.Message)" }
        }
        $left = $ChestDwellSeconds - ((Get-Date) - $startedAt).TotalSeconds
        if ($left -gt 0) { Start-Sleep -Milliseconds ([int]($left * 1000)) }
    }
    if ($chests.Count -gt 0) {
        $after = @((Invoke-Cma 'vault.room.scan' @{ kinds = 'chests'; limit = 256 }).data.blocks)
        foreach ($chest in $chests) {
            $still = $after | Where-Object { $_.x -eq $chest.x -and $_.y -eq $chest.y -and $_.z -eq $chest.z -and -not $_.generated }
            if (-not $still) { $script:chestsBroken++ }
        }
    }
    $spawners = @()
    if ($chests.Count -lt $MinChestsBeforeSpawners) {
        $spawners = @($blocks | Where-Object { $_.kind -eq 'spawners' } | Select-Object -First $SpawnersPerRoom)
        foreach ($spawner in $spawners) {
            try {
                Teleport-OnTop $spawner
                $script:spawnerVisits++
            } catch {
                Write-SoakEvent 'spawner-failed' @{ x = $spawner.x; y = $spawner.y; z = $spawner.z; error = "$($_.Exception.Message)" }
            }
            Start-Sleep -Seconds $SpawnerDwellSeconds
        }
    }
    Write-SoakEvent 'room-activity' @{ chests = $chests.Count; spawners = $spawners.Count; chestsFound = $scan.counts.chests; spawnersFound = $scan.counts.spawners; chestsBroken = $script:chestsBroken; spawnerVisits = $script:spawnerVisits }
}

$crashWatermark = $script:started.AddSeconds(-5)
if (-not (Get-GamePid)) { throw "No running client for $InstanceName; join the world and enter a cake vault first." }
$status = (Invoke-Cma 'vault.status').data
if (-not $status.available -or -not $status.inVault) { throw "vault.* unavailable or not in a vault (available=$($status.available) inVault=$($status.inVault))" }
Write-SoakEvent 'start' @{ instance = $InstanceName; hours = $Hours; vaultId = $status.vaultId; loot = [bool]$Loot; output = $OutputDirectory }
if (-not $NoTimeHold) { Invoke-Cma 'vault.time.hold' @{ enabled = $true } | Out-Null; Write-SoakEvent 'time-hold' @{ enabled = $true } }

Save-Histogram 'baseline'
if (-not $NoDumps) { Save-HeapDump 'baseline' }
$nextHistogram = (Get-Date).AddMinutes($HistogramMinutes)
$nextDump = (Get-Date).AddMinutes($DumpMinutes)
$deadline = $script:started.AddHours($Hours)

try {
    while ((Get-Date) -lt $deadline) {
        $crashes = @(Get-NewCrashes $crashWatermark)
        if ($crashes.Count -gt 0) { Write-SoakEvent 'crash' @{ files = ($crashes.Name -join ',') }; break }
        if (-not (Get-GamePid)) { Write-SoakEvent 'client-exited'; break }
        if ($MaxRooms -gt 0 -and $script:rooms -ge $MaxRooms) { Write-SoakEvent 'max-rooms'; break }
        if ((Get-Date) -ge $nextHistogram) { Save-Histogram 'periodic'; $nextHistogram = (Get-Date).AddMinutes($HistogramMinutes) }
        if (-not $NoDumps -and (Get-Date) -ge $nextDump) { Save-HeapDump 'periodic'; $nextDump = (Get-Date).AddMinutes($DumpMinutes) }

        $cake = Wait-ReadyCake
        if ($null -eq $cake) { Write-SoakEvent 'stalled' @{ reason = 'cake not ready in time' }; break }
        if ($cake.state -in 'complete', 'none') { Write-SoakEvent 'objective-ended' @{ state = $cake.state }; break }
        try {
            Invoke-Cma 'vault.teleport' @{ target = 'cake' } | Out-Null
            Start-Sleep -Milliseconds 500
            if ($Loot) {
                Invoke-RoomActivity
                Invoke-Cma 'vault.teleport' @{ target = 'cake' } | Out-Null
                Start-Sleep -Milliseconds 500
            }
            $p = $cake.pos
            Invoke-Cma 'world.aim.block' @{ x = $p.x; y = $p.y; z = $p.z } | Out-Null
            Invoke-Cma 'world.use.block' @{ expectedId = $cake.blockId; x = $p.x; y = $p.y; z = $p.z } | Out-Null
            $script:rooms++
            Write-SoakEvent 'room' @{ x = $p.x; y = $p.y; z = $p.z; count = $cake.count }
        } catch {
            Write-SoakEvent 'eat-failed' @{ error = "$($_.Exception.Message)" }
            Start-Sleep -Seconds 2
        }
        # Let the server register the eat before polling for the next cake.
        Start-Sleep -Seconds 1
    }
} finally {
    if (Get-GamePid) {
        if (-not $NoTimeHold) { try { Invoke-Cma 'vault.time.hold' @{ enabled = $false } | Out-Null } catch { } }
        Save-Histogram 'final'
        if (-not $NoDumps) { Save-HeapDump 'final' }
    }
    Write-SoakEvent 'end' @{ chestsBroken = $script:chestsBroken; spawnerVisits = $script:spawnerVisits }
}
