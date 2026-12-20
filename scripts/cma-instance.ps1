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
    # install-mod with -Match: allow replacing a jar whose mod id differs from the new jar's (default: refused).
    [switch]$AllowDifferentModId,
    # install-mod only: install the CMA jar that matches each named instance's Minecraft version and loader, taken from the
    # package manifest (updates/manifest.json mod.editions, hash-verified). Replaces -Jar.
    [switch]$Auto,
    # install-mod / restart: install even when the jar's loader or Minecraft range does not match the instance.
    [switch]$Force,
    # install-mod only: a backup directory printed by an earlier install-mod (mods\.cma-backups\<UTC>). Puts the jars
    # it replaced back and moves the installed test jar aside. Needs one -Instance and no -Jar; refuses while running.
    [string]$Restore = '',
    # configure-bridge only: loopback port, and 'true'/'false' to change autoArmOnStart, allowMultiplayerControl, or
    # suppressMouseGrab (left unchanged when omitted). -DisableBridge turns the bridge off instead of on.
    [ValidateRange(0, 65535)]
    [int]$BridgePort = 0,
    [ValidateSet('', 'true', 'false')]
    [string]$AutoArmOnStart = '',
    [ValidateSet('', 'true', 'false')]
    [string]$AllowMultiplayerControl = '',
    [ValidateSet('', 'true', 'false')]
    [string]$SuppressMouseGrab = '',
    [switch]$DisableBridge,
    # install-mod / restart: accepted for symmetry; these operations always print JSON.
    [switch]$Json,
    # restart / ready: exactly one world selector (-World name, -WorldFolderId, or -WorldIndex).
    [string]$WorldFolderId = '',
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
    # quit only: bind quit, window-close fallback, and retry strictly to this process identity (PID + UTC start time).
    [ValidateRange(0, 2147483647)]
    [int]$ExpectedProcessId = 0,
    [string]$ExpectedProcessStartTimeUtc = '',
    # quit only: test seams for the instance resolver and the CMA action submitter. Defaults are the real scripts.
    [string]$ResolveScript = '',
    [string]$AgentScript = '',
    [string]$FastSessionScript = '',
    # quit only: test seam for the graceful main-window close (script taking -ProcessId, printing JSON {requested, reason}).
    [string]$WindowCloseScript = '',
    # Process-name pattern a live game process must match (stops a recycled PID of another program counting).
    [string]$GameProcessPattern = '',
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-game-process.ps1')
if ([string]::IsNullOrWhiteSpace($GameProcessPattern)) { $GameProcessPattern = Get-CmaGameImagePattern }
. (Join-Path $PSScriptRoot 'cma-shutdown.ps1')
. (Join-Path $PSScriptRoot 'CmaBridgeConfig.Common.ps1')
. (Join-Path $PSScriptRoot 'package/CmaEditionJars.Common.ps1')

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
    . (Join-Path $PSScriptRoot 'CmaBuildVersion.Common.ps1')
    $properties = Get-Content -LiteralPath (Join-Path $repositoryRoot 'gradle.properties')
    $versionLine = $properties | Where-Object { $_ -match '^mod_version=' } | Select-Object -First 1
    if ($null -eq $versionLine) { throw 'mod_version is missing from gradle.properties.' }
    $baseVersion = $versionLine.Substring($versionLine.IndexOf('=') + 1).Trim()
    $mcLine = $properties | Where-Object { $_ -match '^minecraft_version=' } | Select-Object -First 1
    $mcVersion = if ($null -ne $mcLine) { $mcLine.Substring($mcLine.IndexOf('=') + 1).Trim() } else { '1.18.2' }
    $resolvedVersion = Format-CmaModVersion -BaseVersion $baseVersion -RepositoryRoot $repositoryRoot
    $candidates = @(
        (Join-Path $repositoryRoot "build/libs/CodexMinecraftAugment-forge-$mcVersion-$resolvedVersion.jar"),
        (Join-Path $repositoryRoot "build/libs/CodexMinecraftAugment-$resolvedVersion.jar"),
        (Join-Path $repositoryRoot "build/libs/CodexMinecraftAugment-$baseVersion.jar")
    ) | Select-Object -Unique
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return Get-Item -LiteralPath $candidate
        }
    }
    throw "Complete CMA jar was not produced: $($candidates[0])"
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

# Rows of cma-edition-build.ps1 -List (edition, minecraftVersion, loader, modVersion, jarName, jarPath, jarExists).
function Get-EditionBuildRows {
    return @((& (Join-Path $PSScriptRoot 'cma-edition-build.ps1') -RepositoryRoot $repositoryRoot -List) | ConvertFrom-Json)
}

# The jar to deploy into one instance. The repository root builds Forge 1.18.2 (also used when the instance's version or
# loader cannot be read, as before); any other Minecraft version and loader needs the matching edition build, which is
# built with cma-edition-build.ps1 (its own Java toolchain) and taken from build/editions/<mc> (the row's jarPath).
function Build-DeployJar {
    param($Instance)
    $target = Get-CmaInstanceTarget -Instance $Instance
    $unknown = [string]::IsNullOrWhiteSpace($target.minecraftVersion) -or [string]::IsNullOrWhiteSpace($target.loader)
    if ($unknown -or ($target.minecraftVersion -ceq '1.18.2' -and $target.loader -eq 'forge')) { return Build-Cma }
    $rows = Get-EditionBuildRows
    $pick = { param($all) @($all | Where-Object { $_.minecraftVersion -ceq $target.minecraftVersion -and $_.loader -eq $target.loader }) | Select-Object -First 1 }
    $row = & $pick $rows
    if ($null -eq $row) {
        $buildable = @('forge 1.18.2 (repository root)') + @($rows | ForEach-Object { "$($_.loader) $($_.minecraftVersion)" })
        throw "No CMA build exists for Minecraft $($target.minecraftVersion) with $($target.loader). Buildable: $($buildable -join '; ')."
    }
    Write-Event 'build.start' 'Starting CMA edition build.' @{ edition = $row.edition; minecraftVersion = $row.minecraftVersion; loader = $row.loader }
    if ($DryRun) {
        Write-Event 'build.complete' 'CMA edition build planned (dry run).' @{ jar = $row.jarPath }
        return [pscustomobject]@{ Name = [string]$row.jarName; FullName = [string]$row.jarPath }
    }
    $host_ = (Get-Process -Id $PID).Path
    & $host_ -NoProfile -NonInteractive -File (Join-Path $PSScriptRoot 'cma-edition-build.ps1') -RepositoryRoot $repositoryRoot `
        -MinecraftVersion $row.minecraftVersion -Loader $row.loader 2>&1 | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw "CMA edition build failed with exit code $LASTEXITCODE." }
    $built = & $pick (Get-EditionBuildRows)
    if ($null -eq $built -or -not $built.jarExists) { throw "The $($row.loader) $($row.minecraftVersion) edition jar was not produced: $($row.jarPath)" }
    Write-Event 'build.complete' 'CMA edition build completed.' @{ jar = $built.jarPath }
    return Get-Item -LiteralPath $built.jarPath
}

function Deploy-Cma {
    param($Instance, $Jar)
    $game = Get-InstanceGameProcess -Instance $Instance
    if ($game.running) {
        throw "Refusing to replace CMA while '$($Instance.name)' is running (PID $($game.processId))."
    }
    $mods = Join-Path ([string]$Instance.gameRoot) 'mods'
    $destination = [System.IO.Path]::GetFullPath((Join-Path $mods $Jar.Name))
    $existing = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$' })
    $backup = Join-Path (Join-Path $mods '.cma-backups') ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
    $warnings = @()
    if ((Get-CmaInstanceTarget -Instance $Instance).loader -eq 'fabric') {
        $warnings = @(Get-CmaMissingRequirements -ModsDirectory $mods -Edition ([pscustomobject]@{ loader = 'fabric'; requires = @([pscustomobject]@{ modId = 'fabric-api' }) }))
        foreach ($warning in $warnings) { Write-Warning $warning }
    }
    if (-not $DryRun -and (Test-Path -LiteralPath $Jar.FullName -PathType Leaf)) {
        $sourceHash = (Get-FileHash -LiteralPath $Jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        $isExactCurrent = (
            $existing.Count -eq 1 -and
            [string]::Equals([System.IO.Path]::GetFullPath($existing[0].FullName), $destination, [System.StringComparison]::OrdinalIgnoreCase) -and
            (Test-Path -LiteralPath $destination -PathType Leaf) -and
            ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sourceHash)
        )
        if ($isExactCurrent) {
            Write-Event 'deploy.current' 'CMA deployment already up to date (SHA-256 match).' @{
                instance = $Instance.name; source = $Jar.FullName; destination = $destination; sha256 = $sourceHash
            }
            return [ordered]@{ destination = $destination; backup = ''; alreadyInstalled = $true; backedUp = $false; dryRun = $false; warnings = $warnings }
        }
    }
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
    return [ordered]@{ destination = $destination; backup = $backup; alreadyInstalled = $false; backedUp = (-not [bool]$DryRun); dryRun = [bool]$DryRun; warnings = $warnings }
}

function Stop-CmaClient {
    param($Instance)
    $game = Get-InstanceGameProcess -Instance $Instance
    if (-not $game.running) {
        Write-Event 'stop.not-running' 'Client was not running.' @{ instance = $Instance.name; staleRegistryPid = $game.staleRegistryPid; staleReason = $game.staleReason }
        $notRunning = [ordered]@{ state = 'not-running'; forced = $false }
        if ($game.staleRegistryPid -gt 0) { $notRunning.staleRegistryPid = $game.staleRegistryPid; $notRunning.staleReason = $game.staleReason }
        return $notRunning
    }
    $processId = [int]$game.processId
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
        try {
            $quit = (& $agentScript do -InstanceName ([string]$Instance.instanceId) `
                -Action client.quit -ArgumentsJson '{}' -PrismRoot $PrismRoot) | ConvertFrom-Json
        } catch {
            throw "client.quit could not reach the bridge of process ${processId}: $($_.Exception.Message) If the client never started its bridge (loading-error or crash screen), use the quit operation, which closes the main window."
        }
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

# Shared "is the game running" check: the one resolver in cma-game-process.ps1 (the same one prism-codex.ps1 and
# Install-CmaJar.ps1 use). A JVM is the game when its --gameDir is the instance's game root, or it is the registry
# PID with a java/javaw image and a matching start time. A registry PID that fails those checks is stale.
function Get-InstanceGameProcess {
    param($Instance)
    return Get-CmaPrismRecordGameProcess -Instance $Instance -ImagePattern $GameProcessPattern
}

function Test-InstanceGameRunning {
    param($Instance)
    return [bool](Get-InstanceGameProcess -Instance $Instance).running
}

function Wait-GameProcessExit {
    param([int]$ProcessId, $StartTicks, [double]$Seconds)
    if ($Seconds -le 0) {
        return (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks))
    }
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        if (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks)) { return $true }
        $leftMs = ($deadline - [DateTime]::UtcNow).TotalMilliseconds
        if ($leftMs -le 0) { break }
        Start-Sleep -Milliseconds ([int][Math]::Max(50, [Math]::Min(500, $leftMs)))
    }
    return (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks))
}

# Sends the standalone client.quit action through cma-agent.ps1, bound to the verified client process identity
# so a replacement client registered between check and dispatch cannot receive the quit. Never force-kills.
function Send-ClientQuit {
    param(
        $Instance,
        [int]$ExpectedPid = 0,
        [string]$ExpectedStartUtc = '',
        [int]$BudgetSeconds = 5
    )
    try {
        $agentParams = @{
            InstanceName  = [string]$Instance.instanceId
            Action        = 'client.quit'
            ArgumentsJson = '{}'
            PrismRoot     = $PrismRoot
        }
        $isDefaultAgent = [string]::IsNullOrWhiteSpace($AgentScript)
        $cmdInfo = $null
        if (-not $isDefaultAgent) {
            try {
                $cmdInfo = Get-Command -Name $agentScript -ErrorAction SilentlyContinue
            } catch {
                $cmdInfo = $null
            }
        }
        $supportsIdentityGuard = $isDefaultAgent -or ($null -ne $cmdInfo -and $cmdInfo.Parameters.ContainsKey('ExpectedProcessId'))
        if ($supportsIdentityGuard -and $ExpectedPid -gt 0) {
            $agentParams['ExpectedProcessId'] = $ExpectedPid
            if (-not [string]::IsNullOrWhiteSpace($ExpectedStartUtc)) {
                $agentParams['ExpectedProcessStartTimeUtc'] = $ExpectedStartUtc
            }
        }
        $clampedBudget = [Math]::Max(1, [Math]::Min(30, $BudgetSeconds))
        if ($isDefaultAgent -or ($null -ne $cmdInfo -and $cmdInfo.Parameters.ContainsKey('TimeoutTicks'))) {
            $agentParams['TimeoutTicks'] = if ($clampedBudget -lt 5) {
                [Math]::Max(20, $clampedBudget * 20)
            } else {
                [Math]::Max(200, $clampedBudget * 20)
            }
        }
        if ($isDefaultAgent -or ($null -ne $cmdInfo -and $cmdInfo.Parameters.ContainsKey('WallTimeoutSeconds'))) {
            $agentParams['WallTimeoutSeconds'] = $clampedBudget
        }
        if ($isDefaultAgent -or ($null -ne $cmdInfo -and $cmdInfo.Parameters.ContainsKey('RequestTimeoutSeconds'))) {
            $agentParams['RequestTimeoutSeconds'] = [Math]::Max(1, [Math]::Min(5, $clampedBudget))
        }
        & $agentScript 'do' @agentParams 2>&1 | Out-Null
        return ''
    } catch {
        return $_.Exception.Message
    }
}

function Test-IsIdentityMismatchError([string]$ErrorMessage) {
    if ([string]::IsNullOrWhiteSpace($ErrorMessage)) { return $false }
    return ($ErrorMessage -match 'changed client session|changed before|refusing to dispatch|process_identity_mismatch')
}

# Normal main-window close (the same as clicking X); never kills. The seam script stands in for the Win32 call.
function Request-GameWindowClose {
    param([int]$ProcessId)
    if (-not [string]::IsNullOrWhiteSpace($WindowCloseScript)) {
        return (& $WindowCloseScript -ProcessId $ProcessId) | ConvertFrom-Json
    }
    return Invoke-CmaMainWindowClose -ProcessId $ProcessId
}

function Test-ExpectedGameProcessMatch {
    param([int]$ProcessId, $StartTicks)
    if ($ExpectedProcessId -le 0 -and [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        return $true
    }
    if ($ExpectedProcessId -gt 0 -and $ProcessId -ne $ExpectedProcessId) {
        return $false
    }
    if (-not [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
        if ($null -eq $StartTicks -or [long]$StartTicks -le 0) {
            return $false
        }
        $rawExpected = $ExpectedProcessStartTimeUtc.Trim()
        if ($rawExpected.StartsWith('ticks:')) {
            return $false
        }
        try {
            $expectedTicks = if ($rawExpected -match '^\d+$') {
                [long]$rawExpected
            } else {
                [DateTimeOffset]::Parse($rawExpected).UtcDateTime.Ticks
            }
        } catch {
            return $false
        }
        if ([math]::Abs([long]$StartTicks - [long]$expectedTicks) -gt [TimeSpan]::FromMilliseconds(10).Ticks) {
            return $false
        }
    }
    return $true
}

function Invoke-QuitOperation {
    param($Instance)
    $game = Get-InstanceGameProcess -Instance $Instance
    $pid_ = if ($game.running) { [int]$game.processId } else { 0 }
    $startTicks = if ($pid_ -gt 0) { Get-GameProcessStart -ProcessId $pid_ } else { $null }
    $out = [ordered]@{ instance = [string]$Instance.name; pid = $null; exited = $true; retried = $false; reason = 'already_closed' }
    if ($game.staleRegistryPid -gt 0) { $out.staleRegistryPid = [int]$game.staleRegistryPid; $out.staleRegistryReason = [string]$game.staleReason }
    if ($pid_ -le 0 -or $null -eq $startTicks) {
        $out.clientDisposition = 'closed'
        return $out
    }
    $out.pid = $pid_
    $out.processMatch = [string]$game.method
    if (-not (Test-ExpectedGameProcessMatch -ProcessId $pid_ -StartTicks $startTicks)) {
        $out.expectedPid = $ExpectedProcessId
        if (-not [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
            $out.expectedStartTimeUtc = $ExpectedProcessStartTimeUtc
        }
        $out.actualStartTimeUtc = if ([long]$startTicks -gt 0) { ([DateTime]::new([long]$startTicks, [DateTimeKind]::Utc)).ToString('o') } else { '' }
        $out.exited = $false
        $out.reason = 'process_identity_mismatch'
        return $out
    }
    $verifiedStartUtc = if ([long]$startTicks -gt 0) { ([DateTime]::new([long]$startTicks, [DateTimeKind]::Utc)).ToString('o') } else { '' }
    $errors = @()
    if (-not (Test-GameProcessAlive -ProcessId $pid_ -StartTicks $startTicks)) {
        $out.reason = 'already_closed'
        $out.clientDisposition = 'closed'
        return $out
    }
    # Single monotonic wall-clock deadline spanning attempt 1, wait, retry, and fallback window-close wait.
    $quitStopwatch = [System.Diagnostics.Stopwatch]::StartNew()
    function Get-QuitRemainingSeconds {
        return [Math]::Max(0.0, $QuitTimeoutSeconds - $quitStopwatch.Elapsed.TotalSeconds)
    }
    function Get-QuitAttemptBudgetSeconds {
        $rem = Get-QuitRemainingSeconds
        if ($rem -lt 5.0) {
            return [Math]::Max(1, [int][Math]::Ceiling($rem * 0.5))
        }
        return [Math]::Min([int][Math]::Floor($rem), [Math]::Min(30, [Math]::Max(5, [int][Math]::Ceiling($rem * 0.5))))
    }
    $attempt1Budget = Get-QuitAttemptBudgetSeconds
    $err = Send-ClientQuit -Instance $Instance -ExpectedPid $pid_ -ExpectedStartUtc $verifiedStartUtc -BudgetSeconds $attempt1Budget
    if ($err) {
        $errors += $err
        if (Test-IsIdentityMismatchError $err) {
            $out.exited = $false
            $out.reason = 'process_identity_mismatch'
            $out.quitErrors = @($errors | Select-Object -Unique)
            return $out
        }
        # No bridge (client crashed or is stuck on a loading-error screen before the bridge started): close the
        # confirmed game process's main window, exactly like clicking X. Never terminated.
        # A client that quit may drop the connection before answering; give it a moment before closing anything.
        # Cap pre-close grace at half the remaining budget (<= 3s) so post-window-close exit polling always gets time; unchanged for >= 6s timeouts.
        $preCloseWait = [Math]::Max(0.0, [Math]::Min(3.0, (Get-QuitRemainingSeconds) * 0.5))
        if (Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $preCloseWait) {
            $out.reason = 'exited'
            $out.quitErrors = @($errors | Select-Object -Unique)
            $out.clientDisposition = 'closed'
            return $out
        }
        if (-not (Test-GameProcessAlive -ProcessId $pid_ -StartTicks $startTicks) -or
            -not (Test-ExpectedGameProcessMatch -ProcessId $pid_ -StartTicks $startTicks)) {
            $out.exited = $false
            $out.reason = 'process_identity_mismatch'
            $out.quitErrors = @($errors | Select-Object -Unique)
            return $out
        }
        $out.bridge = 'unreachable'
        $close = Request-GameWindowClose -ProcessId $pid_
        $out.windowClose = [string]$close.reason
        $out.quitErrors = @($errors | Select-Object -Unique)
        if (-not [bool]$close.requested) {
            $noWinWait = [Math]::Max(0.0, [Math]::Min(1.0, (Get-QuitRemainingSeconds)))
            $out.exited = [bool](Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $noWinWait)
            $out.reason = if ($out.exited) { 'exited' } else { 'no_bridge_window_close_unavailable' }
            if ($out.exited) { $out.clientDisposition = 'closed' }
            return $out
        }
        $remainingCloseWait = [Math]::Max(0.0, (Get-QuitRemainingSeconds))
        $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $remainingCloseWait
        $out.exited = [bool]$exited
        $out.reason = if ($exited) { 'window_closed_no_bridge' } else { 'still_running_after_window_close' }
        if ($exited) { $out.clientDisposition = 'closed' }
        return $out
    }
    $firstWaitSec = [Math]::Max(0.0, (Get-QuitRemainingSeconds) * 0.5)
    $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $firstWaitSec
    if ($exited) {
        $out.reason = 'exited'
    } else {
        # Re-resolve the instance and game process before retrying client.quit so a replacement client cannot receive the retry
        $freshInstance = (Resolve-Instance).instance
        $recheck = Get-InstanceGameProcess -Instance $freshInstance
        $recheckPid = if ($recheck.running) { [int]$recheck.processId } else { 0 }
        $recheckStart = if ($recheckPid -gt 0) { Get-GameProcessStart -ProcessId $recheckPid } else { $null }
        if (-not (Test-GameProcessAlive -ProcessId $pid_ -StartTicks $startTicks)) {
            if ($recheckPid -gt 0 -and ($recheckPid -ne $pid_ -or $recheckStart -ne $startTicks)) {
                $out.exited = $false
                $out.reason = 'process_replaced_before_retry'
                if ($errors.Count -gt 0) { $out.quitErrors = @($errors | Select-Object -Unique) }
                return $out
            }
            $exited = $true
            $out.reason = 'exited'
        } elseif ($recheckPid -ne $pid_ -or $recheckStart -ne $startTicks -or -not (Test-ExpectedGameProcessMatch -ProcessId $recheckPid -StartTicks $recheckStart)) {
            $out.exited = $false
            $out.reason = 'process_replaced_before_retry'
            if ($errors.Count -gt 0) { $out.quitErrors = @($errors | Select-Object -Unique) }
            return $out
        } elseif ((Get-QuitRemainingSeconds) -le 0) {
            $exited = $false
            $out.reason = 'still_running_timeout'
        } else {
            $out.retried = $true
            $retryBudget = Get-QuitAttemptBudgetSeconds
            $err = Send-ClientQuit -Instance $freshInstance -ExpectedPid $pid_ -ExpectedStartUtc $verifiedStartUtc -BudgetSeconds $retryBudget
            if ($err) {
                $errors += $err
                if (Test-IsIdentityMismatchError $err) {
                    $out.exited = $false
                    $out.reason = 'process_replaced_before_retry'
                    $out.quitErrors = @($errors | Select-Object -Unique)
                    return $out
                }
            }
            $retryWaitSec = [Math]::Max(0.0, (Get-QuitRemainingSeconds))
            $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $retryWaitSec
            $out.reason = if ($exited) { 'exited_after_retry' } else { 'still_running_after_retry' }
        }
    }
    $out.exited = [bool]$exited
    if ($errors.Count -gt 0) { $out.quitErrors = @($errors | Select-Object -Unique) }
    # Value for Finish-CmaWork.ps1 -ClientDisposition; absent while the client is still running.
    if ($exited) { $out.clientDisposition = 'closed' }
    return $out
}

# Mod name prefix of a jar file name: everything before the first "<separator>[v]<digit>" (version start).
# example_render_mod.0.5.0.jar -> example_render_mod; CodexMinecraftAugment-0.18.2-dev.jar -> CodexMinecraftAugment.
function Get-JarModPrefix {
    param([string]$FileName)
    $base = $FileName -replace '\.disabled$', '' -replace '\.jar$', ''
    if ($base -match '^(.+?)[-_.+ ]v?\d') { return $Matches[1] }
    return $base
}

# Mod id declared inside a jar (read in place with System.IO.Compression, nothing is extracted): Forge
# META-INF/mods.toml and NeoForge META-INF/neoforge.mods.toml (modId of the first [[mods]] table), Fabric
# fabric.mod.json ("id") and Quilt quilt.mod.json (quilt_loader.id). Returns '' when the jar declares none or cannot be read.
function Get-JarModId {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return '' }
    $stream = $null; $zip = $null
    try {
        $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        $zip = [System.IO.Compression.ZipArchive]::new($stream, [System.IO.Compression.ZipArchiveMode]::Read)
        function Read-Entry([string]$EntryName) {
            $entry = $zip.GetEntry($EntryName)
            if ($null -eq $entry) { return $null }
            $reader = [System.IO.StreamReader]::new($entry.Open(), [System.Text.UTF8Encoding]::new($false))
            try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
        foreach ($tomlName in @('META-INF/mods.toml', 'META-INF/neoforge.mods.toml')) {
            $toml = Read-Entry $tomlName
            if ($null -eq $toml) { continue }
            $inMods = $false
            foreach ($line in ($toml -split "`r?`n")) {
                $trimmed = $line.Trim()
                if ($trimmed -match '^\[\[\s*mods\s*\]\]') { $inMods = $true; continue }
                if ($trimmed -match '^\[\[?') { if ($inMods) { break } else { continue } }
                if ($inMods -and $trimmed -match '^modId\s*=\s*["'']([^"'']+)["'']') { return $Matches[1] }
            }
        }
        $fabric = Read-Entry 'fabric.mod.json'
        if ($null -ne $fabric) {
            $id = [string](($fabric | ConvertFrom-Json).id)
            if ($id) { return $id }
        }
        $quilt = Read-Entry 'quilt.mod.json'
        if ($null -ne $quilt) {
            $id = [string](($quilt | ConvertFrom-Json).quilt_loader.id)
            if ($id) { return $id }
        }
    } catch {
        return ''
    } finally {
        if ($null -ne $zip) { $zip.Dispose() }
        if ($null -ne $stream) { $stream.Dispose() }
    }
    return ''
}

# Commit and dirtiness of the git work tree holding the jar (the build it came from), or $null outside one.
function Get-JarSourceGit {
    param([string]$Path)
    $git = Get-Command -Name 'git' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $git) { return $null }
    $directory = Split-Path -Parent $Path
    try {
        $inside = (& $git.Source -C $directory rev-parse --is-inside-work-tree 2>$null)
        if ($LASTEXITCODE -ne 0 -or [string]$inside -ne 'true') { return $null }
        $commit = [string](& $git.Source -C $directory rev-parse HEAD 2>$null)
        if ($LASTEXITCODE -ne 0 -or -not $commit) { return $null }
        $status = @(& $git.Source -C $directory status --porcelain 2>$null)
        return [pscustomobject]@{ commit = $commit.Trim(); dirty = ($status.Count -gt 0) }
    } catch {
        return $null
    }
}

# Installs one jar into one instance. Never deletes: replaced jars are moved to <mods>\.cma-backups\<utc stamp>
# (the same convention as the deploy operation). Returns an ordered result with ok/error.
function Install-ModIntoInstance {
    # -FromManifest (install-mod -Auto): SourceJar is chosen per instance from the package manifest's editions.
    param([string]$Name, [System.IO.FileInfo]$SourceJar = $null, [switch]$FromManifest)
    $out = [ordered]@{ instance = $Name; ok = $false; replaced = @(); installed = ''; sha256 = ''; backup = '' }
    $moved = @()
    $destination = ''
    try {
        $resolvedInstance = (Resolve-Instance -Name $Name).instance
        $out.instance = [string]$resolvedInstance.name
        $game = Get-InstanceGameProcess -Instance $resolvedInstance
        if ($game.running) {
            $out.error = "refused: '$($resolvedInstance.name)' is running (PID $($game.processId)); quit it first."
            return $out
        }
        $target = Get-CmaInstanceTarget -Instance $resolvedInstance
        $out.minecraftVersion = [string]$target.minecraftVersion
        $out.loader = [string]$target.loader
        if ($FromManifest) {
            $packageManifest = Get-CmaPackageManifest -RepositoryRoot $repositoryRoot
            $edition = Find-CmaEdition -Manifest $packageManifest -MinecraftVersion $target.minecraftVersion -Loader $target.loader
            if ($null -eq $edition) {
                $out.skipped = $true
                $out.error = 'refused: ' + (Get-CmaNoEditionReason -Manifest $packageManifest -Target $target)
                return $out
            }
            $SourceJar = Get-CmaEditionJar -RepositoryRoot $repositoryRoot -Edition $edition
            $out.edition = Get-CmaEditionLabel $edition
        }
        # The jar's own metadata (loader file and minecraft dependency) must fit the instance: a Fabric jar in a Forge
        # instance or a 1.21.1 jar in a 26.2 instance only fails at launch.
        $jarMetadata = Get-CmaJarMetadata -Path $SourceJar.FullName
        if ($jarMetadata.readable) {
            $out.jarLoader = @($jarMetadata.loaders) -join ','
            if ($jarMetadata.minecraftRange) { $out.jarMinecraft = [string]$jarMetadata.minecraftRange }
        }
        if (-not $Force) {
            $fit = Test-CmaJarFitsInstance -Metadata $jarMetadata -Target $target
            if (-not $fit.ok) {
                $out.error = "refused: $($SourceJar.Name) does not fit '$($resolvedInstance.name)' (Minecraft $($target.minecraftVersion), $($target.loader)): $($fit.reason). Pass -Force to install it anyway."
                return $out
            }
        }
        $mods = Join-Path ([string]$resolvedInstance.gameRoot) 'mods'
        $destination = [System.IO.Path]::GetFullPath((Join-Path $mods $SourceJar.Name))
        $all = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '\.jar(?:\.disabled)?$' })
        $sourcePrefix = Get-JarModPrefix $SourceJar.Name
        $sourceModId = Get-JarModId -Path $SourceJar.FullName
        $out.modId = if ($sourceModId) { $sourceModId } else { $null }
        $warnings = @()
        if ([string]::IsNullOrWhiteSpace($Match)) {
            if ($sourceModId) {
                # Same mod id only: an addon whose file name starts like another mod is a different mod.
                $existing = @($all | Where-Object { (Get-JarModId -Path $_.FullName) -ieq $sourceModId })
                $unreadablePrefix = @($all | Where-Object {
                    (Get-JarModPrefix $_.Name) -ieq $sourcePrefix -and -not (Get-JarModId -Path $_.FullName) })
                if ($unreadablePrefix.Count -gt 0) {
                    $warnings += "jars with a similar name but no readable mod id were left alone: $((@($unreadablePrefix | ForEach-Object { $_.Name })) -join ', ')"
                }
            } else {
                $warnings += "the new jar has no readable mod id (no mods.toml, neoforge.mods.toml or fabric.mod.json); replacing jars by file-name prefix '$sourcePrefix' instead."
                $existing = @($all | Where-Object { (Get-JarModPrefix $_.Name) -ieq $sourcePrefix })
            }
        } else {
            $existing = @($all | Where-Object { $_.Name -like $Match })
            $identities = @($existing | ForEach-Object {
                $id = Get-JarModId -Path $_.FullName
                if ($id) { $id.ToLowerInvariant() } else { (Get-JarModPrefix $_.Name).ToLowerInvariant() } } | Select-Object -Unique)
            if ($identities.Count -gt 1) {
                $out.error = "refused: -Match '$Match' matches more than one mod ($($identities -join ', ')); narrow it."
                return $out
            }
            if ($sourceModId -and -not $AllowDifferentModId) {
                $different = @($existing | Where-Object {
                    $id = Get-JarModId -Path $_.FullName
                    $id -and $id -ine $sourceModId })
                if ($different.Count -gt 0) {
                    $names = (@($different | ForEach-Object { "$($_.Name) (mod id '$(Get-JarModId -Path $_.FullName)')" })) -join ', '
                    $out.error = "refused: -Match '$Match' matches $names, but the new jar declares mod id '$sourceModId'. Pass -AllowDifferentModId to replace a different mod."
                    return $out
                }
            }
        }
        if ($warnings.Count -gt 0) { $out.warnings = $warnings }
        # A same-named file that -Match missed would be overwritten, so it is backed up as well.
        if ((Test-Path -LiteralPath $destination -PathType Leaf) -and @($existing | Where-Object { $_.FullName -eq $destination }).Count -eq 0) {
            $existing += Get-Item -LiteralPath $destination
        }
        $backup = Join-Path (Join-Path $mods '.cma-backups') ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
        $sourceHash = (Get-FileHash -LiteralPath $SourceJar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        $isExactCurrent = (
            $existing.Count -eq 1 -and
            [string]::Equals([System.IO.Path]::GetFullPath($existing[0].FullName), $destination, [System.StringComparison]::OrdinalIgnoreCase) -and
            (Test-Path -LiteralPath $destination -PathType Leaf) -and
            ((Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sourceHash)
        )
        if ($isExactCurrent) {
            $out.ok = $true
            $out.alreadyInstalled = $true
            $out.backedUp = $false
            $out.backup = ''
            $out.replaced = @()
            $out.installed = $destination
            $out.sha256 = $sourceHash
            if ($DryRun) { $out.dryRun = $true }
            if ($Force) { $out.forced = $true }
            Write-Event 'install-mod' "install-mod $($out.instance)" $out
            return $out
        }
        if ($DryRun) {
            $out.dryRun = $true
            $out.alreadyInstalled = $false
            $out.backedUp = $false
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
        $out.alreadyInstalled = $false
        $out.backedUp = $true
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
        $game = Get-InstanceGameProcess -Instance $resolvedInstance
        if ($game.running) {
            $out.error = "refused: '$($resolvedInstance.name)' is running (PID $($game.processId)); quit it first."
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
        $aside = Join-Path (Join-Path $mods '.cma-backups') ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ') + '-restore')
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
    $game = Get-InstanceGameProcess -Instance $Instance
    if ($game.running) {
        throw "Refusing to change the bridge config while '$($Instance.name)' is running (PID $($game.processId)); quit it first."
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
    if ($SuppressMouseGrab) { $values.suppressMouseGrab = ($SuppressMouseGrab -eq 'true') }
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
        $listManifest = Read-CmaJson -Path (Join-Path $repositoryRoot 'updates/manifest.json')
        $rows = @($listed.instances | ForEach-Object {
            $game = Get-InstanceGameProcess -Instance $_
            $listTarget = Get-CmaInstanceTarget -Instance $_
            $packageBuild = if ($null -eq $listManifest) { $null } else { Find-CmaEdition -Manifest $listManifest -MinecraftVersion $listTarget.minecraftVersion -Loader $listTarget.loader }
            [ordered]@{
                instanceId = [string]$_.instanceId; name = [string]$_.name; running = [bool]$game.running; processId = [int]$game.processId
                processMatch = [string]$game.method; staleRegistryPid = [int]$game.staleRegistryPid; staleRegistryReason = [string]$game.staleReason
                minecraftVersion = [string]$_.minecraftVersion; loader = [string]$_.loader; loaderVersion = [string]$_.loaderVersion
                packageBuild = if ($null -eq $packageBuild) { '' } else { Get-CmaEditionLabel $packageBuild }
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
        if ($Auto) {
            if ($names.Count -eq 0 -or -not [string]::IsNullOrWhiteSpace($ModJar)) {
                [Console]::Error.WriteLine('install-mod -Auto needs -Instance <A,B,...> and no -Jar (the jar comes from the package manifest).')
                exit 2
            }
            $items = @($names | ForEach-Object { Install-ModIntoInstance -Name $_ -FromManifest })
            $allOk = (@($items | Where-Object { -not $_.ok }).Count -eq 0)
            $packageManifest = Get-CmaPackageManifest -RepositoryRoot $repositoryRoot
            [ordered]@{
                schemaVersion = 1; operation = 'install-mod'; auto = $true; ok = $allOk; dryRun = [bool]$DryRun
                packageSequence = [int]$packageManifest.sequence; instances = $items
            } | ConvertTo-Json -Depth 10
            if (-not $allOk) { exit 1 }
            exit 0
        }
        $source = Get-SourceJar
        if ($names.Count -eq 0 -or $null -eq $source) {
            [Console]::Error.WriteLine('install-mod needs -Instance <A,B,...> and -Jar <existing file> (or -Auto to use the package manifest build).')
            exit 2
        }
        $items = @($names | ForEach-Object { Install-ModIntoInstance -Name $_ -SourceJar $source })
        $allOk = (@($items | Where-Object { -not $_.ok }).Count -eq 0)
        $sourceGit = Get-JarSourceGit -Path $source.FullName
        $installOut = [ordered]@{ schemaVersion = 1; operation = 'install-mod'; jar = $source.FullName; ok = $allOk; dryRun = [bool]$DryRun }
        if ($null -ne $sourceGit) { $installOut.sourceCommit = $sourceGit.commit; $installOut.sourceDirty = [bool]$sourceGit.dirty }
        $installOut.instances = $items
        $installOut | ConvertTo-Json -Depth 10
        if (-not $allOk) { exit 1 }
        exit 0
    }
    if ($Operation -eq 'restart') {
        $source = $null
        $selectorCount = @(@(-not [string]::IsNullOrWhiteSpace($WorldName), -not [string]::IsNullOrWhiteSpace($WorldFolderId), ($WorldIndex -ge 0)) | Where-Object { $_ }).Count
        $badInput = ($InstanceName -match ',') -or $selectorCount -ne 1
        if (-not $badInput -and -not [string]::IsNullOrWhiteSpace($ModJar)) {
            $source = Get-SourceJar
            if ($null -eq $source) { $badInput = $true }
        }
        if ($badInput) {
            [Console]::Error.WriteLine('restart needs exactly one -Instance, exactly one world selector (-World, -WorldFolderId or -WorldIndex), and (if given) an existing -Jar.')
            exit 2
        }
        $report = [ordered]@{ schemaVersion = 1; operation = 'restart'; instance = $InstanceName; world = $WorldName; ok = $false; failedPhase = ''; phases = [ordered]@{} }
        if ($WorldFolderId) { $report.worldFolderId = $WorldFolderId }
        if ($WorldIndex -ge 0) { $report.worldIndex = $WorldIndex }
        $worldSelector = [ordered]@{}
        if ($WorldFolderId) { $worldSelector.WorldFolderId = $WorldFolderId }
        elseif ($WorldName) { $worldSelector.WorldName = $WorldName }
        else { $worldSelector.WorldIndex = $WorldIndex }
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
                    @worldSelector) | ConvertFrom-Json
                if ($LASTEXITCODE -ne 0 -or ($null -ne $ready -and $null -ne $ready.PSObject.Properties['status'] -and $ready.status -ne 'SUCCEEDED')) {
                    throw "fast-session ready did not succeed (exit $LASTEXITCODE)."
                }
                $report.phases['ready'] = [ordered]@{ ok = $true; status = if ($null -ne $ready) { [string]$ready.status } else { '' } }
            } catch {
                $readyError = $_.Exception.Message
                if ($readyError -match 'Expected one exact world named' -and -not $WorldFolderId) {
                    $readyError += ' Hint: restart -World matches the displayed world name; use -WorldFolderId <save folder name> (or -WorldIndex) when the name differs from the folder.'
                }
                $report.phases['ready'] = [ordered]@{ ok = $false; error = $readyError }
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
    if ($Operation -eq 'build') {
        $jar = Build-Cma
        $result['jar'] = if ($null -eq $jar) { '' } else { $jar.FullName }
    }
    if ($Operation -eq 'deploy' -or $Operation -eq 'ready') {
        # The build that matches this instance's Minecraft version and loader: the root Forge 1.18.2 build, or the edition build.
        $jar = Build-DeployJar -Instance $instance
        $result['jar'] = if ($null -eq $jar) { '' } else { $jar.FullName }
        $deployTarget = Get-CmaInstanceTarget -Instance $instance
        $result['deployTarget'] = [ordered]@{ minecraftVersion = [string]$deployTarget.minecraftVersion; loader = [string]$deployTarget.loader }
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
            -WorldName $WorldName -WorldFolderId $WorldFolderId -WorldIndex $WorldIndex) | ConvertFrom-Json
    }
    Write-Event 'result' "$Operation completed." $result
    $result | ConvertTo-Json -Depth 50
} catch {
    Write-Event 'failure' $_.Exception.Message @{ operation = $Operation; instance = $InstanceName }
    throw
}
