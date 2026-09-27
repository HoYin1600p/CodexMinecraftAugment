[CmdletBinding()]
param(
    [string]$InstanceName = 'CMA Wolds 0.34.1',
    [double]$Hours = 4,
    [int]$HistogramMinutes = 5,
    [int]$DumpMinutes = 60,
    [int]$TimeTopUpMinutes = 10,
    [int]$TimeTopUpSeconds = 3600,
    [int]$CakeSearchRadius = 128,
    [int]$MaxRooms = 0,
    [string]$VaultUuid = '',
    [string]$OutputDirectory = '',
    [switch]$NoDumps,
    # Also kill the mobs around each room before eating its cake, so death,
    # drop and kill-tracking code runs as it does for a player clearing rooms.
    [switch]$KillMobs,
    [int]$KillRadius = 48
)
# Vault Hunters cake-vault soak test for long-session memory growth.
#
# The player must already stand inside a cake vault (objective "cake"). Each
# room: find the loaded cake block, teleport onto it, eat it with a real
# right-click (the normal BLOCK_USE path, so every mod reacts as for a
# player), wait for the next room of the spiral. Every -TimeTopUpMinutes the
# vault timer is extended with Vault's own admin command; every
# -HistogramMinutes a class histogram is captured, every -DumpMinutes a heap
# dump. Stops on crash, client exit, -Hours or -MaxRooms. Everything is
# written under the CMA shadow workspace (logs\soak\<utc stamp>), never in a
# repository. Analyse with analyze_cake_soak.py.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location -LiteralPath $repo
$agent = Join-Path $repo 'scripts\cma-agent.ps1'
. (Join-Path $repo 'scripts\agent\AgentLog.Common.ps1')

$instanceRoot = Join-Path $env:APPDATA "PrismLauncher\instances\$InstanceName"
$game = Join-Path $instanceRoot '.minecraft'
if (-not (Test-Path -LiteralPath $game)) { $game = Join-Path $instanceRoot 'minecraft' }
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path (Get-CmaShadowWorkspace) ('logs\soak\cake-' + (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'))
}
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$events = Join-Path $OutputDirectory 'events.jsonl'
$jcmdCommand = Get-Command jcmd.exe -ErrorAction SilentlyContinue
$jcmd = if ($jcmdCommand) { $jcmdCommand.Source } else { 'C:\Program Files\Java\graalvm-jdk-24.0.2+11.1\bin\jcmd.exe' }

function Write-SoakEvent([string]$kind, [hashtable]$data = @{}) {
    $data['kind'] = $kind
    $data['utc'] = (Get-Date).ToUniversalTime().ToString('o')
    $data['elapsedSeconds'] = [int]((Get-Date) - $script:started).TotalSeconds
    $data['rooms'] = $script:rooms
    Add-Content -LiteralPath $events -Value ($data | ConvertTo-Json -Compress -Depth 6)
    $line = '[{0,6}s rooms={1}] {2} {3}' -f $data['elapsedSeconds'], $script:rooms, $kind, (($data.GetEnumerator() | Where-Object { $_.Key -notin 'kind','utc','elapsedSeconds','rooms' } | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' ')
    Write-Host $line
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
    $raw = & $agent do -InstanceName $InstanceName -Action $action -ArgumentsJson $json
    $result = $raw | ConvertFrom-Json
    if ($result.status -ne 'SUCCEEDED') { throw "$action failed: $($result.message)" }
    $result
}

function Send-Chat([string[]]$commands) {
    foreach ($command in $commands) {
        Invoke-Cma 'key.tap' @{ key = 'key.chat' } | Out-Null
        Start-Sleep -Milliseconds 300
        Invoke-Cma 'ui.type' @{ text = $command } | Out-Null
        Invoke-Cma 'ui.key' @{ keyCode = 257 } | Out-Null
        Start-Sleep -Milliseconds 250
    }
    Start-Sleep -Milliseconds 400
    # Messages come oldest first; ask for the most CMA returns and keep the tail.
    $chat = & $agent chat -InstanceName $InstanceName -Limit 100 | ConvertFrom-Json
    @($chat.data.chat.messages | Select-Object -Last ([Math]::Min(20, 3 * $commands.Count)) | ForEach-Object { $_.text })
}

function Find-Cake {
    try {
        $r = Invoke-Cma 'world.find.nearest' @{ selector = 'the_vault:cake'; radius = $CakeSearchRadius }
    } catch {
        return $null
    }
    if (-not $r.data.PSObject.Properties['block'] -or $null -eq $r.data.block) { return $null }
    $b = $r.data.block
    [pscustomobject]@{ x = [int]$b.x; y = [int]$b.y; z = [int]$b.z }
}

function Resolve-VaultUuid {
    # A vault is its own dimension, the_vault:vault_<uuid>.
    $state = & $agent state -InstanceName $InstanceName | Out-String
    $m = [regex]::Match($state, '"dimension"\s*:\s*"the_vault:vault_([0-9a-fA-F-]{36})"')
    if ($m.Success) { return $m.Groups[1].Value }
    $null
}

function Save-Histogram([string]$label) {
    $gamePid = Get-GamePid; if (-not $gamePid) { throw 'Client is not running' }
    $file = Join-Path $OutputDirectory ("histo-{0:D6}s-{1}.txt" -f [int]((Get-Date) - $script:started).TotalSeconds, $label)
    & $jcmd $gamePid GC.class_histogram | Set-Content -LiteralPath $file
    $total = (Get-Content -LiteralPath $file -Tail 1) -replace '\s+', ' '
    Write-SoakEvent 'histogram' @{ file = (Split-Path -Leaf $file); total = $total.Trim() }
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

$script:started = Get-Date
$script:rooms = 0
$crashWatermark = $script:started.AddSeconds(-5)
if (-not (Get-GamePid)) { throw "No running client for $InstanceName; join the world and enter a cake vault first." }
Write-SoakEvent 'start' @{ instance = $InstanceName; hours = $Hours; output = $OutputDirectory }

if (-not $VaultUuid) { $VaultUuid = Resolve-VaultUuid }
Write-SoakEvent 'vault' @{ uuid = "$VaultUuid" }
if ($VaultUuid) { Send-Chat @("/the_vault vault addTime $VaultUuid $TimeTopUpSeconds") | Out-Null }

Save-Histogram 'baseline'
if (-not $NoDumps) { Save-HeapDump 'baseline' }
$nextHistogram = (Get-Date).AddMinutes($HistogramMinutes)
$nextDump = (Get-Date).AddMinutes($DumpMinutes)
$nextTopUp = (Get-Date).AddMinutes($TimeTopUpMinutes)
$deadline = $script:started.AddHours($Hours)
$misses = 0
$lastCake = $null

while ((Get-Date) -lt $deadline) {
    $crashes = @(Get-NewCrashes $crashWatermark)
    if ($crashes.Count -gt 0) { Write-SoakEvent 'crash' @{ files = ($crashes.Name -join ',') }; break }
    if (-not (Get-GamePid)) { Write-SoakEvent 'client-exited'; break }
    if ($MaxRooms -gt 0 -and $script:rooms -ge $MaxRooms) { Write-SoakEvent 'max-rooms'; break }

    if ((Get-Date) -ge $nextTopUp -and $VaultUuid) {
        Send-Chat @("/the_vault vault addTime $VaultUuid $TimeTopUpSeconds") | Out-Null
        Write-SoakEvent 'time-top-up' @{ seconds = $TimeTopUpSeconds }
        $nextTopUp = (Get-Date).AddMinutes($TimeTopUpMinutes)
    }
    if ((Get-Date) -ge $nextHistogram) { Save-Histogram 'periodic'; $nextHistogram = (Get-Date).AddMinutes($HistogramMinutes) }
    if (-not $NoDumps -and (Get-Date) -ge $nextDump) { Save-HeapDump 'periodic'; $nextDump = (Get-Date).AddMinutes($DumpMinutes) }

    $cake = Find-Cake
    if ($null -eq $cake -or ($lastCake -and $cake.x -eq $lastCake.x -and $cake.y -eq $lastCake.y -and $cake.z -eq $lastCake.z)) {
        $misses++
        if ($misses % 3 -eq 0 -and $lastCake) {
            # The next room is an adjacent grid cell, and its cake can be up to
            # about 140 blocks from the last one, beyond CMA's 128-block search.
            # Probe from the last cake spot and then 64 blocks along each axis.
            $probes = @(@(0, 0), @(64, 0), @(-64, 0), @(0, 64), @(0, -64))
            $probe = $probes[[int]($misses / 3) % $probes.Count]
            Send-Chat @("/tp @s $($lastCake.x + 0.5 + $probe[0]) $($lastCake.y + 1) $($lastCake.z + 0.5 + $probe[1])") | Out-Null
            Start-Sleep -Seconds 2
        }
        if ($misses % 15 -eq 0) { Write-SoakEvent 'cake-not-found' @{ misses = $misses } }
        if ($misses -ge 120) { Write-SoakEvent 'stalled' @{ misses = $misses }; break }
        Start-Sleep -Seconds 1
        continue
    }
    $misses = 0
    try {
        Send-Chat @("/tp @s $($cake.x + 0.5) $($cake.y + 1) $($cake.z + 0.5) ~ 90") | Out-Null
        Start-Sleep -Milliseconds 700
        if ($KillMobs) {
            # Hostile and passive mobs only; items, frames and other entities stay.
            Send-Chat @("/kill @e[type=!minecraft:player,type=!minecraft:item,type=!minecraft:experience_orb,type=!minecraft:item_frame,type=!minecraft:armor_stand,type=!minecraft:painting,distance=..$KillRadius]") | Out-Null
            Start-Sleep -Milliseconds 500
        }
        Invoke-Cma 'world.aim.block' @{ x = $cake.x; y = $cake.y; z = $cake.z } | Out-Null
        Invoke-Cma 'world.use.block' @{ expectedId = 'the_vault:cake'; x = $cake.x; y = $cake.y; z = $cake.z } | Out-Null
        $lastCake = $cake
        $script:rooms++
        if ($script:rooms % 10 -eq 0) { Write-SoakEvent 'rooms' @{ x = $cake.x; z = $cake.z } }
    } catch {
        Write-SoakEvent 'eat-failed' @{ x = $cake.x; y = $cake.y; z = $cake.z; error = "$($_.Exception.Message)" }
        Start-Sleep -Seconds 2
    }
    Start-Sleep -Seconds 2
}

if (Get-GamePid) {
    Save-Histogram 'final'
    if (-not $NoDumps) { Save-HeapDump 'final' }
}
Write-SoakEvent 'end'
