[CmdletBinding()]
param()

# Unit tests of the shared game-process resolver (scripts/cma-game-process.ps1) over process snapshots.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-game-process.ps1')

$windows = Test-CmaWindowsPlatform
$sep = [System.IO.Path]::DirectorySeparatorChar
$base = if ($windows) { 'C:\Users\Test\PrismLauncher\instances\Pack One' } else { '/home/test/PrismLauncher/instances/Pack One' }
$root = Join-Path $base '.minecraft'
$other = Join-Path (Join-Path (Split-Path -Parent $base) 'Pack Two') '.minecraft'

function Assert-That([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
}
function New-Proc([int]$Id, [string]$Line, [string]$Name = 'javaw', $Start = $null) {
    return [pscustomobject]@{ ProcessId = $Id; CommandLine = $Line; Name = $Name; StartTimeUtc = $Start }
}
function Resolve-Snapshot($Processes, [int]$RegistryPid = 0, [string]$StartedAt = '', [string]$UpdatedAt = '', $Lookup = $null) {
    $arguments = @{ GameRoot = $root; JavaProcesses = @($Processes); RegistryProcessId = $RegistryPid }
    if ($StartedAt) { $arguments.RegistryProcessStartedAt = $StartedAt }
    if ($UpdatedAt) { $arguments.RegistryUpdatedAt = $UpdatedAt }
    if ($null -ne $Lookup) { $arguments.ProcessLookup = $Lookup }
    return Resolve-CmaGameProcess @arguments
}

# --- --gameDir parsing ---
$quoted = "javaw -cp x.jar net.minecraftforge.bootstrap.ForgeBootstrap --username Dev --gameDir `"$root`" --width 854"
$unquoted = "java -cp x.jar Main --gameDir $($root.Replace(' ', '_')) --version 1"
Assert-That (Test-CmaCommandLineGameDir -CommandLine $quoted -GameRoot $root) 'a quoted --gameDir equal to the root matches'
Assert-That (Test-CmaCommandLineGameDir -CommandLine "java --gameDir=`"$root`"" -GameRoot $root) '--gameDir="root" (equals form) matches'
Assert-That (Test-CmaCommandLineGameDir -CommandLine $unquoted -GameRoot $root.Replace(' ', '_')) 'an unquoted --gameDir equal to the root matches'
Assert-That (Test-CmaCommandLineGameDir -CommandLine "java --gameDir $root --width 5" -GameRoot $root) 'an unquoted --gameDir with spaces followed by the next option matches'
Assert-That (Test-CmaCommandLineGameDir -CommandLine "java --gameDir $root" -GameRoot $root) 'an unquoted --gameDir at the end of the line matches'
Assert-That (-not (Test-CmaCommandLineGameDir -CommandLine "java --gameDir `"${root}2`"" -GameRoot $root)) 'a sibling with the same prefix does not match'
Assert-That (-not (Test-CmaCommandLineGameDir -CommandLine "java --gameDir `"$(Join-Path $root 'mods')`"" -GameRoot $root)) 'a subfolder does not match'
Assert-That (-not (Test-CmaCommandLineGameDir -CommandLine "java -Dx=`"$root`" -jar gradle.jar" -GameRoot $root)) 'a command line that only mentions the folder does not match'
Assert-That (-not (Test-CmaCommandLineGameDir -CommandLine "java --gameDir `"$other`"" -GameRoot $root)) 'another instance game root does not match'
if ($windows) {
    $mixed = $root.Replace('\', '/').ToUpperInvariant()
    Assert-That (Test-CmaCommandLineGameDir -CommandLine "javaw --gameDir `"$mixed`"" -GameRoot $root) 'Windows paths compare case- and separator-insensitively'
}

# --- identity by --gameDir ---
$game = Resolve-Snapshot @((New-Proc 100 $quoted))
Assert-That ($game.running -and $game.processId -eq 100 -and $game.method -eq 'gameDir') 'a javaw with the instance --gameDir is the game'
$gradle = New-Proc 200 "java -Dtest.mods=`"$(Join-Path $root 'mods')`" -cp gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain test" 'java'
$game = Resolve-Snapshot @($gradle)
Assert-That (-not $game.running -and $game.method -eq 'none') 'another project''s Gradle JVM that mentions the mods folder is not the game'
$notJava = New-Proc 300 $quoted 'notepad'
Assert-That (-not (Resolve-Snapshot @($notJava)).running) 'a process that is not java/javaw is never the game, even with a matching --gameDir'
$game = Resolve-Snapshot @((New-Proc 100 $quoted), (New-Proc 101 $quoted)) -RegistryPid 101
Assert-That ($game.processId -eq 101) 'when several JVMs match, the registry PID wins'
# Crashed before the bridge started: old registry PID, game started long after the registry's updatedAt -> still the game.
$game = Resolve-Snapshot @((New-Proc 400 $quoted 'javaw' ([DateTime]::UtcNow))) -RegistryPid 999 -UpdatedAt '2020-01-01T00:00:00Z'
Assert-That ($game.running -and $game.processId -eq 400 -and $game.method -eq 'gameDir' -and $game.staleRegistryPid -eq 999) `
    'a game that started long after the registry was written is identified by --gameDir; the registry PID is reported stale'

# --- identity of a Prism launch (NewLaunch reads --gameDir from stdin, so only the natives path names the instance) ---
$natives = (Join-Path $base 'natives').Replace('\', '/')
$prismLine = "`"C:/Java/bin/javaw.exe`" -Xmx8G `"-Djava.library.path=$natives`" -cp C:/Prism/jars/NewLaunch.jar;C:/Prism/libraries/lwjgl.jar org.prismlauncher.EntryPoint"
$game = Resolve-Snapshot @((New-Proc 800 $prismLine))
Assert-That ($game.running -and $game.processId -eq 800 -and $game.method -eq 'prismNatives') 'a Prism NewLaunch JVM with this instance''s natives path is the game'
$otherNatives = (Join-Path (Join-Path (Split-Path -Parent $base) 'Pack Two') 'natives').Replace('\', '/')
Assert-That (-not (Resolve-Snapshot @((New-Proc 801 $prismLine.Replace($natives, $otherNatives)))).running) 'a Prism JVM of another instance is not the game'
Assert-That (-not (Resolve-Snapshot @((New-Proc 802 "java `"-Djava.library.path=$natives`" -cp gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain" 'java'))).running) `
    'a non-Prism JVM that happens to use the natives folder is not the game'
$game = Resolve-Snapshot @((New-Proc 803 $prismLine 'javaw' ([DateTime]::UtcNow))) -RegistryPid 999 -UpdatedAt '2020-01-01T00:00:00Z'
Assert-That ($game.running -and $game.processId -eq 803 -and $game.staleRegistryPid -eq 999) `
    'a Prism client that crashed before the bridge started is found by its natives path; the old registry PID is stale'

# --- Prism launch with neither --gameDir nor the instance natives path (gap 6ef9ef65): the instance folder anywhere ---
$prismMarker = 'C:/Prism/jars/NewLaunch.jar;C:/Prism/libraries/lwjgl.jar org.prismlauncher.EntryPoint'
$logConfig = (Join-Path $base 'log4j2.xml').Replace('\', '/')
$dirLine = "`"C:/Java/bin/javaw.exe`" -Xmx8G `"-Djava.library.path=C:/Prism/natives-shared`" `"-Dlog4j.configurationFile=$logConfig`" -cp $prismMarker"
$game = Resolve-Snapshot @((New-Proc 810 $dirLine))
Assert-That ($game.running -and $game.processId -eq 810 -and $game.method -eq 'prismInstanceDir') 'a Prism JVM that names the instance folder (log config) is the game'
$siblingLine = $dirLine.Replace($logConfig, ((Join-Path (Join-Path (Split-Path -Parent $base) 'Pack One 2') 'log4j2.xml').Replace('\', '/')))
Assert-That (-not (Resolve-Snapshot @((New-Proc 811 $siblingLine))).running) 'a sibling instance whose folder starts with the same name is not the game'
Assert-That (-not (Resolve-Snapshot @((New-Proc 812 "java `"-Dlog4j.configurationFile=$logConfig`" -cp gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain" 'java'))).running) `
    'a non-Prism JVM that names the instance folder is not the game'
Assert-That (-not (Resolve-Snapshot @((New-Proc 813 "`"C:/Java/bin/javaw.exe`" -Xmx8G -cp $prismMarker"))).running) `
    'a Prism JVM that names no folder of this instance is not the game'
$quotedDir = "`"C:/Java/bin/javaw.exe`" `"-Dminecraft.instance=$($base.Replace('\', '/'))`" -cp $prismMarker"
Assert-That ((Resolve-Snapshot @((New-Proc 814 $quotedDir))).running) 'the instance folder as the whole quoted value of a property is the game'
$unquotedPrefix = "javaw -Dminecraft.instance=$($base.Replace('\', '/')) 2 -cp $prismMarker"
Assert-That (-not (Resolve-Snapshot @((New-Proc 815 $unquotedPrefix))).running) 'an instance folder followed by more name characters is another folder'
$game = Resolve-Snapshot @((New-Proc 816 $dirLine 'javaw' ([DateTime]::UtcNow))) -RegistryPid 999 -UpdatedAt '2020-01-01T00:00:00Z'
Assert-That ($game.running -and $game.processId -eq 816 -and $game.staleRegistryPid -eq 999) 'a Prism client found by its instance folder keeps the PID and reports the stale registry PID'

# --- registry PID route ---
$now = [DateTime]::UtcNow
function New-Lookup($Name, $Start) { return { param($ProcessId) [pscustomobject]@{ Name = $Name; StartTimeUtc = $Start } }.GetNewClosure() }
$game = Resolve-Snapshot @() -RegistryPid 500 -StartedAt $now.ToString('o') -Lookup (New-Lookup 'javaw' $now)
Assert-That ($game.running -and $game.processId -eq 500 -and $game.method -eq 'registry') 'registry PID with java image and matching start time is the game'
$game = Resolve-Snapshot @() -RegistryPid 500 -StartedAt $now.ToString('o') -Lookup (New-Lookup 'javaw' $now.AddMinutes(-30))
Assert-That (-not $game.running -and $game.staleRegistryPid -eq 500 -and $game.staleReason -eq 'start_time_mismatch') 'a recycled PID (start time differs from the registry) is stale'
$game = Resolve-Snapshot @() -RegistryPid 500 -StartedAt $now.ToString('o') -Lookup (New-Lookup 'svchost' $now)
Assert-That (-not $game.running -and $game.staleReason -like 'image_mismatch*') 'a registry PID owned by svchost is stale'
$game = Resolve-Snapshot @() -RegistryPid 500 -Lookup (New-Lookup 'cmd' $now)
Assert-That (-not $game.running -and $game.staleReason -like 'image_mismatch*') 'a registry PID owned by cmd is stale'
$game = Resolve-Snapshot @() -RegistryPid 500 -Lookup { param($ProcessId) $null }
Assert-That (-not $game.running -and $game.staleReason -eq 'process_not_found') 'a registry PID with no process is stale'
$game = Resolve-Snapshot @((New-Proc 500 "javaw --gameDir `"$other`"")) -RegistryPid 500 -StartedAt $now.ToString('o') -Lookup (New-Lookup 'javaw' $now)
Assert-That (-not $game.running -and $game.staleReason -eq 'game_dir_mismatch') 'a registry PID whose JVM runs another game root is not this instance'
$game = Resolve-Snapshot @() -RegistryPid 500 -UpdatedAt $now.AddHours(-1).ToString('o') -Lookup (New-Lookup 'javaw' $now)
Assert-That (-not $game.running -and $game.staleReason -eq 'started_after_registry_update') 'without a recorded start time, a process started well after the registry write is stale'
$game = Resolve-Snapshot @() -RegistryPid 500 -UpdatedAt $now.ToString('o') -Lookup (New-Lookup 'javaw' $now.AddSeconds(-30))
Assert-That ($game.running -and $game.method -eq 'registry') 'without a recorded start time, a process that started before the registry write is accepted'
Assert-That (-not (Resolve-Snapshot @()).running) 'no processes and no registry means not running'
Assert-That (-not (Resolve-CmaGameProcess -GameRoot $root -JavaProcesses @($null)).running) 'a process list of @($null) (no Java process, as on CI) is handled'
# The registry is read with ConvertFrom-Json, which turns ISO timestamps into DateTime values. They must keep their
# UTC meaning (a [string] round trip re-read them as local time and rejected a live PID as recycled).
$startUtc = [DateTime]::SpecifyKind([DateTime]::new(2026, 10, 10, 10, 2, 32, 653), [DateTimeKind]::Utc)
$fromJson = ('{"processId":500,"processStartedAt":"2026-10-10T10:02:32.653Z","updatedAt":"2026-10-10T10:04:47.05Z"}' | ConvertFrom-Json)
$game = Resolve-CmaGameProcess -GameRoot $root -JavaProcesses @() -RegistryProcessId 500 `
    -RegistryProcessStartedAt $fromJson.processStartedAt -RegistryUpdatedAt $fromJson.updatedAt -ProcessLookup (New-Lookup 'javaw' $startUtc.ToLocalTime())
Assert-That ($game.running -and $game.method -eq 'registry') 'a registry start time read through ConvertFrom-Json matches the live process start time'
Assert-That ((ConvertTo-CmaIsoTimestamp $fromJson.processStartedAt) -like '2026-10-10T10:02:32.653*Z') 'registry timestamps are re-emitted as ISO UTC'
Assert-That ((ConvertTo-CmaUtcTimestamp '2026-10-10 10:02:32').Hour -eq 10) 'a zone-less timestamp is taken as UTC'

# --- Prism record helper (used by cma-instance and Install-CmaJar) ---
$record = [pscustomobject]@{ running = $false; processId = 0; gameRoot = $root
    cmaRuntime = [pscustomobject]@{ processId = 777; processStartedAt = '2020-01-01T00:00:00Z'; updatedAt = '2020-01-01T00:00:00Z' } }
$game = Get-CmaPrismRecordGameProcess -Instance $record -JavaProcesses @((New-Proc 600 $quoted)) -ProcessLookup { param($ProcessId) $null }
Assert-That ($game.running -and $game.processId -eq 600 -and $game.staleRegistryPid -eq 777) 'a Prism record is re-resolved: the live --gameDir JVM wins and the old registry PID is reported stale'
$stub = [pscustomobject]@{ running = $true; processId = 700; gameRoot = $root }
$game = Get-CmaPrismRecordGameProcess -Instance $stub -JavaProcesses @() -ProcessLookup (New-Lookup 'javaw' $now)
Assert-That ($game.running -and $game.processId -eq 700) 'a record without registry data is identified by the PID it reports'
Assert-That (-not (Test-CmaPrismRecordRunning -Instance $stub -JavaProcesses @() -ProcessLookup (New-Lookup 'svchost' $now))) 'a record PID owned by svchost is not running'

# --- graceful close never kills ---
if (-not $windows) {
    $close = Invoke-CmaMainWindowClose -ProcessId 1
    Assert-That (-not $close.requested -and $close.reason -eq 'unsupported_platform') 'no graceful close on non-Windows platforms is reported, not faked'
}
Write-Output 'CMA game process resolver test passed.'
exit 0
