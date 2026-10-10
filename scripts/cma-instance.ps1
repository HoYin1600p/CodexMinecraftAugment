[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('status', 'build', 'deploy', 'launch', 'ready', 'stop', 'quit', 'install-mod', 'restart', 'list', 'configure-bridge')]
    [string]$Operation,
    # Prism display name or folder id (resolved by prism-codex.ps1). Required for every operation except list.
    [Alias('Instance')]
    [string]$InstanceName = '',
    # install-mod: comma-separated instance names/ids. restart: the one instance to restart.
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$RuntimeDirectory = '',
    [Alias('World')]
    [string]$WorldName = '',
    # install-mod / restart: the mod jar to install (any build, including dev builds; no hash allow-list).
    [Alias('Jar')]
    [string]$ModJar = '',
    # install-mod: glob for existing jars to replace. Default: derived from the new jar's name (see Get-JarModPrefix).
    [string]$Match = '',
    # install-mod only: a backup directory printed by an earlier install-mod (mods\.cma-backups\<UTC>). Puts the jars
    # it replaced back and moves the installed test jar aside. Needs one -Instance and no -Jar; refuses while running.
    [string]$Restore = '',
    # configure-bridge only: loopback port, and 'true'/'false' to change autoArmOnStart or allowMultiplayerControl (left
    # unchanged when omitted). -DisableBridge turns the bridge off instead of on.
    [ValidateRange(0, 65535)]
    [int]$BridgePort = 0,
    [ValidateSet('', 'true', 'false')]
    [string]$AutoArmOnStart = '',
    [ValidateSet('', 'true', 'false')]
    [string]$AllowMultiplayerControl = '',
    [switch]$DisableBridge,
    # install-mod / restart: accepted for symmetry; these operations always print JSON.
    [switch]$Json,
    [ValidateRange(-1, 2147483647)]
    [int]$WorldIndex = -1,
    [ValidateRange(30, 1800)]
    [int]$TimeoutSeconds = 900,
    [ValidateRange(0, 600)]
    [int]$ForceAfterShutdownSeconds = 0,
    # quit only: seconds to wait for the game process to exit after each client.quit (sent twice at most).
    [Alias('TimeoutSec')]
    [ValidateRange(1, 600)]
    [int]$QuitTimeoutSeconds = 60,
    # quit only: test seams for the instance resolver and the CMA action submitter. Defaults are the real scripts.
    [string]$ResolveScript = '',
    [string]$AgentScript = '',
    [string]$FastSessionScript = '',
    # Process-name pattern a live game process must match (stops a recycled PID of another program counting).
    [string]$GameProcessPattern = '^javaw?$',
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-shutdown.ps1')
. (Join-Path $PSScriptRoot 'CmaBridgeConfig.Common.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$prism = Join-Path $PSScriptRoot 'prism-codex.ps1'
if (-not [string]::IsNullOrWhiteSpace($ResolveScript)) { $prism = $ResolveScript }
$agentScript = if ([string]::IsNullOrWhiteSpace($AgentScript)) { Join-Path $PSScriptRoot 'cma-agent.ps1' } else { $AgentScript }
$fastSession = if ([string]::IsNullOrWhiteSpace($FastSessionScript)) { Join-Path $PSScriptRoot 'cma-fast-session.ps1' } else { $FastSessionScript }
if ([string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot = Get-CmaDefaultPrismRoot }
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $RuntimeDirectory = Get-CmaOperationalDirectory -Name 'instance-runtime'
}
$dateDirectory = Join-Path ([System.IO.Path]::GetFullPath($RuntimeDirectory)) ([DateTime]::UtcNow.ToString('yyyy-MM-dd'))
$eventPath = Join-Path $dateDirectory 'events.jsonl'
New-Item -ItemType Directory -Path $dateDirectory -Force | Out-Null

function Write-Event {
    param([string]$Type, [string]$Message, $Data = $null)
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $eventPath -Value ($record | ConvertTo-Json -Depth 30 -Compress) -Encoding UTF8
}

function Resolve-Instance {
    param([string]$Name = $InstanceName)
    $arguments = @{ Instance = $Name; PrismRoot = $PrismRoot }
    if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) { $arguments.PrismLauncher = $PrismLauncher }
    return (& $prism resolve @arguments) | ConvertFrom-Json
}

function Get-CompleteJar {
    $properties = Get-Content -LiteralPath (Join-Path $repositoryRoot 'gradle.properties')
    $versionLine = $properties | Where-Object { $_ -match '^mod_version=' } | Select-Object -First 1
    if ($null -eq $versionLine) { throw 'mod_version is missing from gradle.properties.' }
    $version = $versionLine.Substring($versionLine.IndexOf('=') + 1).Trim()
    $path = Join-Path $repositoryRoot "build/libs/CodexMinecraftAugment-$version.jar"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Complete CMA jar was not produced: $path"
    }
    return Get-Item -LiteralPath $path
}

function Build-Cma {
    Write-Event 'build.start' 'Starting clean CMA build.' @{ repository = $repositoryRoot }
    if (-not $DryRun) {
        & (Get-CmaGradleWrapper -RepositoryRoot $repositoryRoot) clean build --no-daemon 2>&1 |
            ForEach-Object { Write-Host $_ }
        if ($LASTEXITCODE -ne 0) { throw "CMA build failed with exit code $LASTEXITCODE." }
    }
    $jar = if ($DryRun) { $null } else { Get-CompleteJar }
    Write-Event 'build.complete' 'CMA build completed.' @{ jar = if ($null -eq $jar) { '' } else { $jar.FullName } }
    return $jar
}

function Deploy-Cma {
    param($Instance, $Jar)
    if (Test-InstanceGameRunning -Instance $Instance) {
        throw "Refusing to replace CMA while '$($Instance.name)' is running (PID $($Instance.processId))."
    }
    $mods = Join-Path ([string]$Instance.gameRoot) 'mods'
    $destination = Join-Path $mods $Jar.Name
    $existing = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$' })
    $backup = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
    Write-Event 'deploy.plan' 'Prepared CMA deployment.' @{
        instance = $Instance.name; source = $Jar.FullName; destination = $destination
        existing = @($existing | ForEach-Object { $_.FullName }); backup = $backup; dryRun = [bool]$DryRun
    }
    if (-not $DryRun) {
        New-Item -ItemType Directory -Path $backup -Force | Out-Null
        foreach ($file in $existing) { Move-Item -LiteralPath $file.FullName -Destination $backup -Force }
        Copy-Item -LiteralPath $Jar.FullName -Destination $destination -Force
        $sourceHash = (Get-FileHash -LiteralPath $Jar.FullName -Algorithm SHA256).Hash
        $destinationHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
        if ($sourceHash -ne $destinationHash) { throw 'Deployed CMA jar hash does not match the build artifact.' }
        $enabled = @(Get-ChildItem -LiteralPath $mods -Filter 'CodexMinecraftAugment-*.jar' -File)
        if ($enabled.Count -ne 1) { throw "Expected one enabled CMA jar after deployment, found $($enabled.Count)." }
    }
    Write-Event 'deploy.complete' 'CMA deployment completed.' @{ destination = $destination; backup = $backup }
    return [ordered]@{ destination = $destination; backup = $backup; dryRun = [bool]$DryRun }
}

function Stop-CmaClient {
    param($Instance)
    if (-not $Instance.running) {
        Write-Event 'stop.not-running' 'Client was not running.' @{ instance = $Instance.name }
        return [ordered]@{ state = 'not-running'; forced = $false }
    }
    $processId = [int]$Instance.processId
    $logPath = Join-Path ([string]$Instance.gameRoot) 'logs/latest.log'
    $offset = if (Test-Path -LiteralPath $logPath -PathType Leaf) { (Get-Item -LiteralPath $logPath).Length } else { 0 }
    Write-Event 'stop.plan' 'Requesting a normal client shutdown.' @{
        instance = $Instance.name; processId = $processId; log = $logPath
        forceAfterShutdownSeconds = $ForceAfterShutdownSeconds; dryRun = [bool]$DryRun
    }
    if ($DryRun) {
        return [ordered]@{ state = 'dry-run'; processId = $processId; forced = $false }
    }
    if ((Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset 0)).complete) {
        Write-Event 'stop.already-shut-down' 'The running client already logged a complete shutdown; not sending client.quit.' @{ processId = $processId }
        $offset = 0
    } else {
        $quit = (& $agentScript do -InstanceName ([string]$Instance.instanceId) `
            -Action client.quit -ArgumentsJson '{}' -PrismRoot $PrismRoot) | ConvertFrom-Json
        Write-Event 'stop.quit' 'client.quit acknowledged.' @{ status = $quit.status; message = $quit.message }
        if ($quit.status -ne 'SUCCEEDED') { throw "client.quit was not accepted: $($quit.message)" }
    }
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $evidenceSince = $null
    while ([DateTime]::UtcNow -lt $deadline) {
        $alive = $null -ne (Get-Process -Id $processId -ErrorAction SilentlyContinue)
        $evidence = Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset $offset)
        if ($evidence.complete -and $null -eq $evidenceSince) { $evidenceSince = [DateTime]::UtcNow }
        $seconds = if ($null -eq $evidenceSince) { 0 } else { ([DateTime]::UtcNow - $evidenceSince).TotalSeconds }
        $decision = Get-CmaStopDecision -ProcessAlive $alive -Evidence $evidence -SecondsSinceEvidence $seconds `
            -ForceAfterShutdownSeconds $ForceAfterShutdownSeconds
        if ($decision -eq 'exited') {
            Write-Event 'stop.exited' 'Client process exited.' @{ processId = $processId; evidence = $evidence }
            return [ordered]@{ state = 'exited'; processId = $processId; forced = $false; evidence = $evidence }
        }
        if ($decision -eq 'force') {
            Write-Event 'stop.forced' 'Client stalled after a completed shutdown; ending the exact process.' @{
                processId = $processId; evidence = $evidence; secondsAfterShutdown = [int]$seconds
            }
            Stop-Process -Id $processId -Force
            Wait-Process -Id $processId -Timeout 30 -ErrorAction SilentlyContinue
            return [ordered]@{ state = 'forced-after-shutdown'; processId = $processId; forced = $true; evidence = $evidence }
        }
        if ($decision -eq 'stalled' -and $seconds -ge 20) {
            Write-Event 'stop.stalled' 'Client stalled after a completed shutdown; not forcing.' @{ processId = $processId; evidence = $evidence }
            throw "Client process $processId stalled after a completed shutdown. Report the PID to the owner; only on the owner's explicit instruction rerun stop with -ForceAfterShutdownSeconds."
        }
        Start-Sleep -Milliseconds 1000
    }
    $evidence = Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset $offset)
    if ($evidence.complete) {
        throw "Client process $processId stalled after a completed shutdown. Report the PID to the owner; only on the owner's explicit instruction rerun stop with -ForceAfterShutdownSeconds."
    }
    throw "Client process $processId did not complete shutdown within $TimeoutSeconds seconds; not forcing."
}

# Identity of the exact game process: PID plus start time, so a recycled PID is never mistaken for it.
function Get-GameProcessStart {
    param([int]$ProcessId)
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $null }
    try { return $process.StartTime.ToUniversalTime().Ticks } catch { return 0 }
}

function Test-GameProcessAlive {
    param([int]$ProcessId, $StartTicks)
    $current = Get-GameProcessStart -ProcessId $ProcessId
    return ($null -ne $current -and $current -eq $StartTicks)
}

# Shared "is the game running" check. The resolver's running flag can be stale: its PID may have been recycled by
# an unrelated program, or (CMA runtime registry) belong to a process that started after the registry was last
# written. A PID counts only when the process exists, matches the game process name, and did not start after the
# registry's updatedAt (when present).
function Test-InstanceGameRunning {
    param($Instance)
    if (-not [bool]$Instance.running) { return $false }
    $processId = [int]$Instance.processId
    if ($processId -le 0) { return $false }
    $process = Get-Process -Id $processId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $false }
    if (-not [string]::IsNullOrWhiteSpace($GameProcessPattern) -and $process.ProcessName -notmatch $GameProcessPattern) { return $false }
    $runtime = $Instance.PSObject.Properties['cmaRuntime']
    if ($null -ne $runtime -and $null -ne $runtime.Value -and -not [string]::IsNullOrWhiteSpace([string]$runtime.Value.updatedAt)) {
        $updated = [DateTimeOffset]::MinValue
        if ([DateTimeOffset]::TryParse([string]$runtime.Value.updatedAt, [ref]$updated)) {
            try { if ($process.StartTime.ToUniversalTime() -gt $updated.UtcDateTime.AddSeconds(5)) { return $false } } catch { }
        }
    }
    return $true
}

function Wait-GameProcessExit {
    param([int]$ProcessId, $StartTicks, [int]$Seconds)
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        if (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks)) { return $true }
        Start-Sleep -Milliseconds 500
    }
    return (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks))
}

# Sends the standalone client.quit action through cma-agent.ps1. The result is only an acknowledgement; the
# caller verifies the process exit. Never force-kills.
function Send-ClientQuit {
    param($Instance)
    try {
        & $agentScript do -InstanceName ([string]$Instance.instanceId) -Action 'client.quit' -ArgumentsJson '{}' `
            -PrismRoot $PrismRoot 2>&1 | Out-Null
        return ''
    } catch {
        return $_.Exception.Message
    }
}

function Invoke-QuitOperation {
    param($Instance)
    $pid_ = if (Test-InstanceGameRunning -Instance $Instance) { [int]$Instance.processId } else { 0 }
    $startTicks = if ($pid_ -gt 0) { Get-GameProcessStart -ProcessId $pid_ } else { $null }
    $out = [ordered]@{ instance = [string]$Instance.name; pid = $null; exited = $true; retried = $false; reason = 'already_closed' }
    if ($pid_ -le 0 -or $null -eq $startTicks) {
        $out.clientDisposition = 'closed'
        return $out
    }
    $out.pid = $pid_
    $errors = @()
    $err = Send-ClientQuit -Instance $Instance
    if ($err) { $errors += $err }
    $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $QuitTimeoutSeconds
    if ($exited) {
        $out.reason = 'exited'
    } else {
        $out.retried = $true
        $err = Send-ClientQuit -Instance $Instance
        if ($err) { $errors += $err }
        $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $QuitTimeoutSeconds
        $out.reason = if ($exited) { 'exited_after_retry' } else { 'still_running_after_retry' }
    }
    $out.exited = [bool]$exited
    if ($errors.Count -gt 0) { $out.quitErrors = @($errors | Select-Object -Unique) }
    # Value for Finish-CmaWork.ps1 -ClientDisposition; absent while the client is still running.
    if ($exited) { $out.clientDisposition = 'closed' }
    return $out
}

# Mod name prefix of a jar file name: everything before the first "<separator>[v]<digit>" (version start).
# vault_render_optimization.0.5.0.jar -> vault_render_optimization; CodexMinecraftAugment-0.18.2-dev.jar -> CodexMinecraftAugment.
function Get-JarModPrefix {
    param([string]$FileName)
    $base = $FileName -replace '\.disabled$', '' -replace '\.jar$', ''
    if ($base -match '^(.+?)[-_.+ ]v?\d') { return $Matches[1] }
    return $base
}

# Installs one jar into one instance. Never deletes: replaced jars are moved to <mods>\.cma-backups\<utc stamp>
# (the same convention as the deploy operation). Returns an ordered result with ok/error.
function Install-ModIntoInstance {
    param([string]$Name, [System.IO.FileInfo]$SourceJar)
    $out = [ordered]@{ instance = $Name; ok = $false; replaced = @(); installed = ''; sha256 = ''; backup = '' }
    $moved = @()
    $destination = ''
    try {
        $resolvedInstance = (Resolve-Instance -Name $Name).instance
        $out.instance = [string]$resolvedInstance.name
        if (Test-InstanceGameRunning -Instance $resolvedInstance) {
            $out.error = "refused: '$($resolvedInstance.name)' is running (PID $($resolvedInstance.processId)); quit it first."
            return $out
        }
        $mods = Join-Path ([string]$resolvedInstance.gameRoot) 'mods'
        $destination = Join-Path $mods $SourceJar.Name
        $all = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '\.jar(?:\.disabled)?$' })
        $sourcePrefix = Get-JarModPrefix $SourceJar.Name
        if ([string]::IsNullOrWhiteSpace($Match)) {
            $existing = @($all | Where-Object { (Get-JarModPrefix $_.Name) -ieq $sourcePrefix })
        } else {
            $existing = @($all | Where-Object { $_.Name -like $Match })
            $prefixes = @($existing | ForEach-Object { (Get-JarModPrefix $_.Name).ToLowerInvariant() } | Select-Object -Unique)
            if ($prefixes.Count -gt 1) {
                $out.error = "refused: -Match '$Match' matches more than one mod ($($prefixes -join ', ')); narrow it."
                return $out
            }
        }
        # A same-named file that -Match missed would be overwritten, so it is backed up as well.
        if ((Test-Path -LiteralPath $destination -PathType Leaf) -and @($existing | Where-Object { $_.FullName -eq $destination }).Count -eq 0) {
            $existing += Get-Item -LiteralPath $destination
        }
        $backup = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
        $sourceHash = (Get-FileHash -LiteralPath $SourceJar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($DryRun) {
            $out.dryRun = $true
            $out.replaced = @($existing | ForEach-Object { $_.Name })
            $out.installed = $destination
            $out.sha256 = $sourceHash
            $out.ok = $true
            return $out
        }
        New-Item -ItemType Directory -Path $mods -Force | Out-Null
        if ($existing.Count -gt 0) {
            New-Item -ItemType Directory -Path $backup -Force | Out-Null
            $out.backup = $backup
            foreach ($file in $existing) {
                $target = Join-Path $backup $file.Name
                Move-Item -LiteralPath $file.FullName -Destination $target -Force
                $moved += [pscustomobject]@{ From = $file.FullName; To = $target }
            }
            $out.replaced = @($existing | ForEach-Object { $_.Name })
        }
        Copy-Item -LiteralPath $SourceJar.FullName -Destination $destination -Force
        $destinationHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($destinationHash -ne $sourceHash) { throw 'installed jar SHA-256 does not match the source jar.' }
        $out.installed = $destination
        $out.sha256 = $destinationHash
        # restore.json lets install-mod -Restore put the replaced jars back and move the installed jar aside.
        New-Item -ItemType Directory -Path $backup -Force | Out-Null
        $out.backup = $backup
        $replacedRecords = @($existing | ForEach-Object {
            [ordered]@{ name = $_.Name; sha256 = (Get-FileHash -LiteralPath (Join-Path $backup $_.Name) -Algorithm SHA256).Hash.ToLowerInvariant() }
        })
        [ordered]@{
            schemaVersion = 1; folder = [string]$resolvedInstance.instanceId; display = [string]$resolvedInstance.name
            createdUtc = [DateTime]::UtcNow.ToString('o'); installed = @($SourceJar.Name); installedSha256 = $destinationHash
            replaced = $replacedRecords
        } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $backup 'restore.json') -Encoding utf8NoBOM
        $out.ok = $true
    } catch {
        $out.error = "failed: $($_.Exception.Message)"
        # Roll back: drop a bad copy (only when the backups are about to be restored) and put the jars back.
        if ($destination -and @($moved).Count -gt 0 -and (Test-Path -LiteralPath $destination -PathType Leaf)) {
            [System.IO.File]::Delete($destination)
        }
        foreach ($m in $moved) {
            if (Test-Path -LiteralPath $m.To -PathType Leaf) { Move-Item -LiteralPath $m.To -Destination $m.From -Force -ErrorAction SilentlyContinue }
        }
        $out.replaced = @(); $out.installed = ''; $out.sha256 = ''
    }
    Write-Event 'install-mod' "install-mod $($out.instance)" $out
    return $out
}

# Reverts one install-mod using the backup directory it printed (needs its restore.json). Verifies every backed-up jar
# against the recorded SHA-256 before touching anything, moves (never deletes) the installed test jar aside to a new
# mods\.cma-backups\<UTC> folder, copies the old jars back and re-verifies them. Refuses while the game runs.
function Restore-ModIntoInstance {
    param([string]$Name, [string]$BackupDirectory)
    $out = [ordered]@{ instance = $Name; ok = $false; restored = @(); movedAside = @(); movedAsideTo = ''; error = '' }
    $moved = @(); $copied = @()
    try {
        $resolvedInstance = (Resolve-Instance -Name $Name).instance
        $out.instance = [string]$resolvedInstance.name
        if (Test-InstanceGameRunning -Instance $resolvedInstance) {
            $out.error = "refused: '$($resolvedInstance.name)' is running (PID $($resolvedInstance.processId)); quit it first."
            return $out
        }
        $manifestPath = Join-Path $BackupDirectory 'restore.json'
        if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
            $out.error = "refused: no restore.json in '$BackupDirectory' (only backups made by install-mod can be restored)."
            return $out
        }
        $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        if ([string]$manifest.folder -ine [string]$resolvedInstance.instanceId) {
            $out.error = "refused: that backup belongs to instance folder '$($manifest.folder)', not '$($resolvedInstance.instanceId)'."
            return $out
        }
        $mods = Join-Path ([string]$resolvedInstance.gameRoot) 'mods'
        $installedNames = @($manifest.installed | ForEach-Object { [string]$_ })
        $replaced = @($manifest.replaced)
        foreach ($r in $replaced) {
            $source = Join-Path $BackupDirectory ([string]$r.name)
            if (-not (Test-Path -LiteralPath $source -PathType Leaf) -or
                (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.ToLowerInvariant() -ne ([string]$r.sha256).ToLowerInvariant()) {
                $out.error = "refused: backed-up jar '$($r.name)' is missing or its SHA-256 no longer matches; nothing changed."
                return $out
            }
            if ((Test-Path -LiteralPath (Join-Path $mods ([string]$r.name)) -PathType Leaf) -and ($installedNames -notcontains [string]$r.name)) {
                $out.error = "refused: '$($r.name)' already exists in the instance and is not the installed test jar; nothing changed."
                return $out
            }
        }
        $aside = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-restore')
        foreach ($n in $installedNames) {
            $path = Join-Path $mods $n
            if (Test-Path -LiteralPath $path -PathType Leaf) {
                New-Item -ItemType Directory -Path $aside -Force | Out-Null
                $target = Join-Path $aside $n
                Move-Item -LiteralPath $path -Destination $target -Force
                $moved += [pscustomobject]@{ From = $path; To = $target }
            }
        }
        foreach ($r in $replaced) {
            $destination = Join-Path $mods ([string]$r.name)
            Copy-Item -LiteralPath (Join-Path $BackupDirectory ([string]$r.name)) -Destination $destination -Force
            $copied += $destination
            if ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -ne ([string]$r.sha256).ToLowerInvariant()) {
                throw "restored jar '$($r.name)' SHA-256 does not match the backup."
            }
        }
        $out.restored = @($replaced | ForEach-Object { [string]$_.name })
        $out.movedAside = @($moved | ForEach-Object { Split-Path -Leaf $_.From })
        if ($moved.Count -gt 0) { $out.movedAsideTo = $aside }
        $out.ok = $true
    } catch {
        $out.error = "failed: $($_.Exception.Message)"
        foreach ($c in $copied) { if (Test-Path -LiteralPath $c -PathType Leaf) { [System.IO.File]::Delete($c) } }
        foreach ($m in $moved) {
            if (Test-Path -LiteralPath $m.To -PathType Leaf) { Move-Item -LiteralPath $m.To -Destination $m.From -Force -ErrorAction SilentlyContinue }
        }
        $out.restored = @(); $out.movedAside = @(); $out.movedAsideTo = ''
    }
    Write-Event 'install-mod-restore' "install-mod -Restore $($out.instance)" $out
    return $out
}

function Get-BridgePortConflicts {
    param([int]$Port, [string]$ExcludeGameRoot)
    $listed = (& $prism list -PrismRoot $PrismRoot) | ConvertFrom-Json
    foreach ($other in @($listed.instances)) {
        $otherRoot = [string]$other.gameRoot
        if ([System.IO.Path]::GetFullPath($otherRoot) -eq [System.IO.Path]::GetFullPath($ExcludeGameRoot)) { continue }
        $otherBridge = Get-CmaBridgeConfig -GameRoot $otherRoot
        if ($otherBridge.enabled -and $otherBridge.port -eq $Port) { "$($other.instanceId) ($($other.name))" }
    }
}

function Set-CmaInstanceBridge {
    param($Instance)
    if (Test-InstanceGameRunning -Instance $Instance) {
        throw "Refusing to change the bridge config while '$($Instance.name)' is running (PID $($Instance.processId)); quit it first."
    }
    $gameRoot = [string]$Instance.gameRoot
    $before = Get-CmaBridgeConfig -GameRoot $gameRoot
    $values = [ordered]@{ enabled = -not [bool]$DisableBridge }
    $warnings = @()
    if (-not $DisableBridge) {
        $port = if ($BridgePort -gt 0) { $BridgePort } else { [int]$before.port }
        if ($port -lt 1024) { throw 'configure-bridge needs -BridgePort 1024-65535; the instance has no configured port.' }
        $conflicts = @(Get-BridgePortConflicts -Port $port -ExcludeGameRoot $gameRoot)
        if ($conflicts.Count -gt 0) { throw "Bridge port $port is already enabled for: $($conflicts -join ', '). Choose another -BridgePort." }
        $values.port = $port
        $warnings = @(Get-CmaBridgePortWarnings -Port $port -EphemeralRange (Get-CmaEphemeralPortRange))
        foreach ($warning in $warnings) { Write-Warning $warning }
    }
    if ($AutoArmOnStart) { $values.autoArmOnStart = ($AutoArmOnStart -eq 'true') }
    if ($AllowMultiplayerControl) { $values.allowMultiplayerControl = ($AllowMultiplayerControl -eq 'true') }
    $after = if ($DryRun) { $null } else { Set-CmaBridgeConfig -GameRoot $gameRoot -Values $values }
    return [ordered]@{
        schemaVersion = 1; operation = 'configure-bridge'; instance = [string]$Instance.name; instanceId = [string]$Instance.instanceId
        config = (Get-CmaBridgeConfigPath -GameRoot $gameRoot); requested = $values; before = $before; after = $after; dryRun = [bool]$DryRun
        warnings = $warnings
    }
}

function Get-SourceJar {
    if ([string]::IsNullOrWhiteSpace($ModJar) -or -not (Test-Path -LiteralPath $ModJar -PathType Leaf)) { return $null }
    return Get-Item -LiteralPath $ModJar
}

try {
    Write-Event 'request' $Operation @{ instance = $InstanceName; dryRun = [bool]$DryRun }
    if ($Operation -eq 'list') {
        # Prism folder id, display name and verified running state, so a display name is never guessed.
        $listed = (& $prism list -PrismRoot $PrismRoot) | ConvertFrom-Json
        $rows = @($listed.instances | ForEach-Object {
            [ordered]@{
                instanceId = [string]$_.instanceId; name = [string]$_.name; running = [bool](Test-InstanceGameRunning -Instance $_); processId = [int]$_.processId
                minecraftVersion = [string]$_.minecraftVersion; loader = [string]$_.loader; loaderVersion = [string]$_.loaderVersion
                cmaJars = @(Get-CmaInstalledJars -GameRoot ([string]$_.gameRoot)); bridge = Get-CmaBridgeConfig -GameRoot ([string]$_.gameRoot)
            }
        })
        [ordered]@{ schemaVersion = 1; operation = 'list'; count = $rows.Count; instances = $rows } | ConvertTo-Json -Depth 6
        exit 0
    }
    if ([string]::IsNullOrWhiteSpace($InstanceName)) {
        [Console]::Error.WriteLine("$Operation needs -Instance <Prism display name or folder id> (run 'list' to see them).")
        exit 2
    }
    if ($Operation -eq 'install-mod' -and -not [string]::IsNullOrWhiteSpace($Restore)) {
        if ($InstanceName -match ',' -or -not [string]::IsNullOrWhiteSpace($ModJar) -or -not (Test-Path -LiteralPath $Restore -PathType Container)) {
            [Console]::Error.WriteLine('install-mod -Restore needs exactly one -Instance, an existing backup directory, and no -Jar.')
            exit 2
        }
        $item = Restore-ModIntoInstance -Name $InstanceName.Trim() -BackupDirectory ((Resolve-Path -LiteralPath $Restore).Path)
        [ordered]@{ schemaVersion = 1; operation = 'install-mod'; restore = ((Resolve-Path -LiteralPath $Restore).Path); ok = [bool]$item.ok; instances = @($item) } |
            ConvertTo-Json -Depth 10
        if (-not $item.ok) { exit 1 }
        exit 0
    }
    if ($Operation -eq 'install-mod') {
        $names = @($InstanceName -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
        $source = Get-SourceJar
        if ($names.Count -eq 0 -or $null -eq $source) {
            [Console]::Error.WriteLine('install-mod needs -Instance <A,B,...> and -Jar <existing file>.')
            exit 2
        }
        $items = @($names | ForEach-Object { Install-ModIntoInstance -Name $_ -SourceJar $source })
        $allOk = (@($items | Where-Object { -not $_.ok }).Count -eq 0)
        [ordered]@{ schemaVersion = 1; operation = 'install-mod'; jar = $source.FullName; ok = $allOk; dryRun = [bool]$DryRun; instances = $items } |
            ConvertTo-Json -Depth 10
        if (-not $allOk) { exit 1 }
        exit 0
    }
    if ($Operation -eq 'restart') {
        $source = $null
        $badInput = ($InstanceName -match ',') -or [string]::IsNullOrWhiteSpace($WorldName)
        if (-not $badInput -and -not [string]::IsNullOrWhiteSpace($ModJar)) {
            $source = Get-SourceJar
            if ($null -eq $source) { $badInput = $true }
        }
        if ($badInput) {
            [Console]::Error.WriteLine('restart needs exactly one -Instance, a -World, and (if given) an existing -Jar.')
            exit 2
        }
        $report = [ordered]@{ schemaVersion = 1; operation = 'restart'; instance = $InstanceName; world = $WorldName; ok = $false; failedPhase = ''; phases = [ordered]@{} }
        $failedPhase = ''
        $quit = Invoke-QuitOperation -Instance (Resolve-Instance).instance
        $report.phases['quit'] = $quit
        if (-not $quit.exited) { $failedPhase = 'quit' }
        if (-not $failedPhase -and $null -ne $source) {
            $install = Install-ModIntoInstance -Name $InstanceName -SourceJar $source
            $report.phases['install'] = $install
            if (-not $install.ok) { $failedPhase = 'install' }
        }
        if (-not $failedPhase) {
            try {
                $global:LASTEXITCODE = 0
                $ready = (& $fastSession ready -InstanceName ([string](Resolve-Instance).instance.instanceId) `
                    -PrismRoot $PrismRoot -PrismLauncher $PrismLauncher -LaunchTimeoutSeconds $TimeoutSeconds `
                    -WorldName $WorldName) | ConvertFrom-Json
                if ($LASTEXITCODE -ne 0 -or ($null -ne $ready -and $null -ne $ready.PSObject.Properties['status'] -and $ready.status -ne 'SUCCEEDED')) {
                    throw "fast-session ready did not succeed (exit $LASTEXITCODE)."
                }
                $report.phases['ready'] = [ordered]@{ ok = $true; status = if ($null -ne $ready) { [string]$ready.status } else { '' } }
            } catch {
                $report.phases['ready'] = [ordered]@{ ok = $false; error = $_.Exception.Message }
                $failedPhase = 'ready'
            }
        }
        $report.failedPhase = $failedPhase
        $report.ok = -not $failedPhase
        Write-Event 'result' "restart finished (failedPhase='$failedPhase')." $report
        $report | ConvertTo-Json -Depth 12
        if ($failedPhase) { exit 1 }
        exit 0
    }
    $resolved = Resolve-Instance
    $instance = $resolved.instance
    if ($Operation -eq 'configure-bridge') {
        $configured = Set-CmaInstanceBridge -Instance $instance
        Write-Event 'result' 'configure-bridge completed.' $configured
        $configured | ConvertTo-Json -Depth 6
        exit 0
    }
    if ($Operation -eq 'quit') {
        $quit = Invoke-QuitOperation -Instance $instance
        Write-Event 'result' "quit completed." $quit
        $quit | ConvertTo-Json -Depth 10
        if (-not $quit.exited) { exit 1 }
        exit 0
    }
    $result = [ordered]@{ schemaVersion = 1; operation = $Operation; instance = $instance; eventPath = $eventPath }
    if ($Operation -eq 'build' -or $Operation -eq 'deploy' -or $Operation -eq 'ready') {
        $jar = Build-Cma
        $result['jar'] = if ($null -eq $jar) { '' } else { $jar.FullName }
    }
    if ($Operation -eq 'deploy' -or $Operation -eq 'ready') {
        if ($DryRun -and $null -eq $jar) {
            $jar = [pscustomobject]@{ Name = 'CodexMinecraftAugment-dry-run.jar'; FullName = '<dry-run>' }
        }
        $result['deploy'] = Deploy-Cma -Instance $instance -Jar $jar
    }
    if ($Operation -eq 'launch' -or ($Operation -eq 'ready' -and $DryRun)) {
        $launchArgs = @{
            Instance = [string]$instance.instanceId; PrismRoot = $PrismRoot
            WaitForGameSeconds = $TimeoutSeconds; DryRun = $DryRun
        }
        if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) { $launchArgs.PrismLauncher = $PrismLauncher }
        $result['launch'] = (& $prism launch @launchArgs) | ConvertFrom-Json
    }
    if ($Operation -eq 'stop') {
        $result['stop'] = Stop-CmaClient -Instance $instance
    }
    if ($Operation -eq 'ready' -and -not $DryRun) {
        $result['ready'] = (& $fastSession ready -InstanceName ([string]$instance.instanceId) `
            -PrismRoot $PrismRoot -PrismLauncher $PrismLauncher -LaunchTimeoutSeconds $TimeoutSeconds `
            -WorldName $WorldName -WorldIndex $WorldIndex) | ConvertFrom-Json
    }
    Write-Event 'result' "$Operation completed." $result
    $result | ConvertTo-Json -Depth 50
} catch {
    Write-Event 'failure' $_.Exception.Message @{ operation = $Operation; instance = $InstanceName }
    throw
}
