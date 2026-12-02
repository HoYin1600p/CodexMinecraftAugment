<#
.SYNOPSIS
    Config-driven persistent-client runner for CMA mc-check bulk test suites.
.DESCRIPTION
    Runs all (or selected) mc-check batch specs for a target defined in targets.json
    on ONE persistent Minecraft client launch (-KeepClient / -NoLaunch), captures
    logs/configs/crash-reports in finally, and cleanly quits the client.
.EXAMPLE
    pwsh -NoProfile -File Invoke-BulkTarget.ps1 -Config "$env:WORKSPACES/MyMod/harness/targets.json" -Target "1.21.1-neoforge"
.EXAMPLE
    pwsh -NoProfile -File Invoke-BulkTarget.ps1 -Config "$env:WORKSPACES/MyMod/harness/targets.json" -Target "1.21.1-neoforge" -Batches 02-blocks
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory = $true)]
    [string]$Config,
    [Parameter(Mandatory = $true)]
    [string]$Target,
    [string]$CmaRepo = '',
    [string]$McCheckScript = '',
    [string]$CmaSessionContext = '',
    [string]$PrismRoot = '',
    [string[]]$Batches = @(),
    [int]$RelaunchEvery = 10,
    [switch]$FreshTemplate,
    [switch]$FreshClient,
    [switch]$AllowMultiClient,
    [switch]$SkipJarSync
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Config)) {
    throw "Config file not found: $Config"
}

$configFull = (Resolve-Path -LiteralPath $Config).Path
$harnessRoot = Split-Path -Parent $configFull
$cfg = Get-Content -LiteralPath $configFull -Raw | ConvertFrom-Json

if (-not ($cfg.targets.PSObject.Properties.Name -contains $Target)) {
    $valid = ($cfg.targets.PSObject.Properties.Name | Sort-Object) -join ', '
    throw "Unknown target '$Target' in $configFull. Valid: $valid"
}

$tInfo = $cfg.targets.$Target
$instance = [string]$tInfo.instance
$mcVersion = if ($tInfo.PSObject.Properties['mc']) { [string]$tInfo.mc } else { '' }
$loader = if ($tInfo.PSObject.Properties['loader']) { [string]$tInfo.loader } else { '' }
$jarName = if ($tInfo.PSObject.Properties['jar']) { [string]$tInfo.jar } else { '' }

if ([string]::IsNullOrWhiteSpace($CmaRepo)) {
    $CmaRepo = Join-Path $env:REPOS 'CodexMinecraftAugment-claude'
}
if ([string]::IsNullOrWhiteSpace($McCheckScript)) {
    $McCheckScript = Join-Path $env:REPOS 'claude-skills/tools/mc-check/Invoke-McCheck.ps1'
}
if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    if ($IsLinux -or $IsMacOS) {
        $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path $HOME '.local/share' }
        $PrismRoot = Join-Path $xdg 'PrismLauncher'
    } else {
        $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
    }
}

$specsDir = if ($cfg.PSObject.Properties['specsDir'] -and $cfg.specsDir) {
    Join-Path ([Environment]::ExpandEnvironmentVariables([string]$cfg.specsDir)) $Target
} else {
    Join-Path $harnessRoot "specs/$Target"
}
$runsBase = if ($cfg.PSObject.Properties['runsDir'] -and $cfg.runsDir) {
    [Environment]::ExpandEnvironmentVariables([string]$cfg.runsDir)
} else {
    Join-Path $harnessRoot 'runs'
}
$runRoot = Join-Path $runsBase $Target
$gameDir = Join-Path $PrismRoot "instances/$instance/.minecraft"
$templateWorld = if ($cfg.PSObject.Properties['templateWorld'] -and $cfg.templateWorld) {
    [string]$cfg.templateWorld
} else {
    ''
}

New-Item -ItemType Directory -Force -Path $runRoot | Out-Null

function Get-RunningMinecraftJvms {
    if ($IsLinux -or $IsMacOS) {
        return @(Get-Process -Name 'java' -ErrorAction SilentlyContinue)
    }
    return @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {
        $_.Name -match '^javaw?\.exe$' -and $_.CommandLine -match 'PrismLauncher|net\.minecraft|fabricmc|neoforged|minecraftforge|org\.prismlauncher'
    })
}

function Test-InstanceJvmRunning([string]$InstanceName) {
    if ($IsLinux -or $IsMacOS) {
        return (@(Get-RunningMinecraftJvms).Count -gt 0)
    }
    $hits = @(Get-RunningMinecraftJvms | Where-Object { $_.CommandLine -like "*$InstanceName*" })
    return ($hits.Count -gt 0)
}

# 1. Strict 1-client-at-a-time guard (default ON unless -AllowMultiClient)
if (-not $AllowMultiClient) {
    $existing = @(Get-RunningMinecraftJvms)
    if ($existing.Count -gt 0) {
        $pids = ($existing | ForEach-Object { if ($_.PSObject.Properties['ProcessId']) { $_.ProcessId } else { $_.Id } }) -join ', '
        throw "Refusing to launch '$instance': another Minecraft client is already running (PIDs: $pids). Pass -AllowMultiClient only for parallel pool lanes."
    }
}

# 2. Optional target mod JAR sync into mods/
if (-not $SkipJarSync) {
    $jarSrc = ''
    if ($tInfo.PSObject.Properties['jarPath'] -and $tInfo.jarPath) {
        $jarSrc = [Environment]::ExpandEnvironmentVariables([string]$tInfo.jarPath)
    } elseif ($jarName -and $cfg.PSObject.Properties['jarDir'] -and $cfg.jarDir) {
        $jarSrc = Join-Path ([Environment]::ExpandEnvironmentVariables([string]$cfg.jarDir)) $jarName
    }
    if ($jarSrc) {
        if (-not (Test-Path -LiteralPath $jarSrc)) {
            throw "Configured mod JAR not found: $jarSrc"
        }
        $dstJar = Join-Path $gameDir "mods/$(Split-Path -Leaf $jarSrc)"
        if (-not (Test-Path -LiteralPath $dstJar)) {
            Copy-Item -LiteralPath $jarSrc -Destination $dstJar -Force
        }
    }
}

if (-not [string]::IsNullOrWhiteSpace($CmaSessionContext)) {
    $env:CMA_SESSION_CONTEXT = $CmaSessionContext
}
$loggedWrapper = Join-Path $CmaRepo 'scripts/agent/Invoke-CmaLoggedCommand.ps1'

function Invoke-StepScript([string]$ScriptFile, [string[]]$ScriptArgs) {
    if (-not [string]::IsNullOrWhiteSpace($CmaSessionContext) -and (Test-Path -LiteralPath $loggedWrapper)) {
        $argJson = ConvertTo-Json -Compress -InputObject $ScriptArgs
        Push-Location $CmaRepo
        try {
            & pwsh -NoProfile -File $loggedWrapper -File $ScriptFile -ArgumentListJson $argJson | Out-Host
            return [int]$LASTEXITCODE
        } finally {
            Pop-Location
        }
    }
    & pwsh -NoProfile -File $ScriptFile @ScriptArgs | Out-Host
    return [int]$LASTEXITCODE
}

# Resolve batch list (explicit in targets.json or sorted *.json in specs/<target>)
$allBatches = if ($cfg.PSObject.Properties['batches'] -and @($cfg.batches).Count -gt 0) {
    @($cfg.batches | ForEach-Object { [string]$_ })
} else {
    @(Get-ChildItem -LiteralPath $specsDir -Filter '*.json' | Sort-Object Name | ForEach-Object { $_.Name })
}
$batchFilter = @($Batches | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$batchesToRun = if ($batchFilter.Count -gt 0) {
    @($allBatches | Where-Object { $f = $_; ($batchFilter | Where-Object { $f -like "*$_*" }).Count -gt 0 })
} else {
    $allBatches
}
if ($batchesToRun.Count -eq 0) {
    throw "No batch specs matched in $specsDir (filter: $($batchFilter -join ','))"
}

# Preserve existing batch entries when doing a partial -Batches re-run
$summaryPath = Join-Path $runRoot 'target_summary.json'
$prevByBatch = [ordered]@{}
if ($batchFilter.Count -gt 0 -and (Test-Path -LiteralPath $summaryPath)) {
    $prev = Get-Content -LiteralPath $summaryPath -Raw | ConvertFrom-Json
    foreach ($pb in ($prev.batches | Where-Object { $_ })) {
        $prevByBatch[[string]$pb.batch] = $pb
    }
}

$clientRunning = $false
$sinceLaunch = 0
$runStartedAt = Get-Date
$summary = [ordered]@{
    target        = $Target
    instance      = $instance
    mc            = $mcVersion
    loader        = $loader
    jar           = $jarName
    startedAt     = $runStartedAt.ToString('o')
    finishedAt    = ''
    batches       = @()
    capturedFiles = @()
    crashReports  = @()
}

try {
    # 3. Optional template world creation (keeps client open for Batch 1!)
    if (-not [string]::IsNullOrWhiteSpace($templateWorld)) {
        $templateDir = Join-Path $gameDir "saves/$templateWorld"
        if ($FreshTemplate -and (Test-Path -LiteralPath $templateDir)) {
            Remove-Item -LiteralPath $templateDir -Recurse -Force
        }
        if (-not (Test-Path -LiteralPath $templateDir)) {
            Write-Host "[$Target] Creating template world '$templateWorld'..."
            $rc = Invoke-StepScript (Join-Path $CmaRepo 'scripts/cma-new-world.ps1') @($templateWorld, '-Instance', $instance, '-TimeoutSeconds', '900')
            if ($rc -ne 0) {
                throw "cma-new-world.ps1 failed for $Target (exit $rc)"
            }
            $clientRunning = $true
            $sinceLaunch = 0
            Start-Sleep -Seconds 2
        }
    }

    # 4. Run batches sequentially on the persistent client
    foreach ($bf in $batchesToRun) {
        $specPath = Join-Path $specsDir $bf
        if (-not (Test-Path -LiteralPath $specPath)) {
            throw "Missing spec: $specPath"
        }
        $batchSlug = [System.IO.Path]::GetFileNameWithoutExtension($bf)
        $workDir = Join-Path $runRoot $batchSlug
        New-Item -ItemType Directory -Force -Path $workDir | Out-Null

        if ($clientRunning) {
            if (-not (Test-InstanceJvmRunning $instance)) {
                Write-Warning "[$Target] Client exited unexpectedly before $batchSlug; launching fresh."
                $clientRunning = $false
                $sinceLaunch = 0
            } elseif (-not $FreshClient -and $RelaunchEvery -gt 0 -and $sinceLaunch -ge $RelaunchEvery) {
                Write-Host "[$Target] Reached RelaunchEvery=$RelaunchEvery; cycling client cleanly before $batchSlug..."
                $null = Invoke-StepScript (Join-Path $CmaRepo 'scripts/cma-instance.ps1') @('quit', '-InstanceName', $instance)
                Start-Sleep -Seconds 2
                $clientRunning = $false
                $sinceLaunch = 0
            }
        }

        $mcArgs = @('-Spec', $specPath, '-Instance', $instance, '-CmaRepo', $CmaRepo, '-WorkDir', $workDir)
        if (-not $FreshClient) {
            $mcArgs += '-KeepClient'
            if ($clientRunning) { $mcArgs += '-NoLaunch' }
        }

        Write-Host "[$Target] Running batch $batchSlug (NoLaunch=$($clientRunning -and -not $FreshClient))..."
        $bStart = Get-Date
        $rc = Invoke-StepScript $McCheckScript $mcArgs
        $bEnd = Get-Date

        $clientRunning = (Test-InstanceJvmRunning $instance)
        $sinceLaunch++

        $entry = [ordered]@{
            batch            = $batchSlug
            spec             = $specPath
            workDir          = $workDir
            exitCode         = $rc
            durationSec      = [math]::Round(($bEnd - $bStart).TotalSeconds, 1)
            clientAliveAfter = $clientRunning
        }
        $prevByBatch[$batchSlug] = $entry
        Write-Host "[$Target] Batch $batchSlug finished (exit=$rc, $($entry.durationSec)s)"
    }
}
finally {
    # 5. Capture latest.log, configured files, and new crash reports
    $logSrc = Join-Path $gameDir 'logs/latest.log'
    if (Test-Path -LiteralPath $logSrc) {
        Copy-Item -LiteralPath $logSrc -Destination (Join-Path $runRoot 'latest.log') -Force
    }
    if ($cfg.PSObject.Properties['captureConfigs'] -and $cfg.captureConfigs) {
        foreach ($rel in $cfg.captureConfigs) {
            $srcCfg = Join-Path $gameDir ([string]$rel)
            if (Test-Path -LiteralPath $srcCfg) {
                $leaf = Split-Path -Leaf $srcCfg
                Copy-Item -LiteralPath $srcCfg -Destination (Join-Path $runRoot $leaf) -Force
                $summary.capturedFiles += [string]$rel
            }
        }
    }
    $crashDir = Join-Path $gameDir 'crash-reports'
    if (Test-Path -LiteralPath $crashDir) {
        $crashes = Get-ChildItem -LiteralPath $crashDir -Filter '*.txt' -ErrorAction SilentlyContinue |
            Where-Object { $_.LastWriteTime -ge $runStartedAt }
        foreach ($cr in $crashes) {
            Copy-Item -LiteralPath $cr.FullName -Destination (Join-Path $runRoot $cr.Name) -Force
            $summary.crashReports += $cr.Name
        }
    }

    # 6. Always quit this target's client cleanly and verify exit
    if (Test-InstanceJvmRunning $instance) {
        Write-Host "[$Target] Quitting Minecraft client cleanly..."
        $null = Invoke-StepScript (Join-Path $CmaRepo 'scripts/cma-instance.ps1') @('quit', '-InstanceName', $instance)
        Start-Sleep -Seconds 2
        if (Test-Path -LiteralPath $logSrc) {
            Copy-Item -LiteralPath $logSrc -Destination (Join-Path $runRoot 'latest.log') -Force
        }
    }
    if (Test-InstanceJvmRunning $instance) {
        Write-Warning "[$Target] Client still running after quit attempt; investigate before next run."
    }

    # 7. Write merged target_summary.json in batch order
    $orderedBatches = @()
    foreach ($bf in $allBatches) {
        $slug = [System.IO.Path]::GetFileNameWithoutExtension($bf)
        if ($prevByBatch.Contains($slug)) {
            $orderedBatches += $prevByBatch[$slug]
        }
    }
    $summary.batches = $orderedBatches
    $summary.finishedAt = (Get-Date).ToString('o')
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $summaryPath -Encoding utf8
    Write-Host "[$Target] Summary written to $summaryPath"
}
