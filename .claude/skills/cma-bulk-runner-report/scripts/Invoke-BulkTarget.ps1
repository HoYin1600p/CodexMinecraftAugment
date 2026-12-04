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

function Expand-ConfigPath([string]$PathValue) {
    if ([string]::IsNullOrWhiteSpace($PathValue)) { return '' }
    $expanded = [regex]::Replace($PathValue, '\$\{env:([A-Za-z_][A-Za-z0-9_]*)\}', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '\$env:([A-Za-z_][A-Za-z0-9_]*)', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '\$\{([A-Za-z_][A-Za-z0-9_]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)', {
        param($m)
        $name = if ($m.Groups[1].Success) { $m.Groups[1].Value } else { $m.Groups[2].Value }
        $val = [Environment]::GetEnvironmentVariable($name)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '%([A-Za-z_][A-Za-z0-9_]*)%', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    return $expanded
}

function Resolve-PrismGameDir([string]$InstanceDir) {
    foreach ($sub in @('minecraft', '.minecraft')) {
        $candidate = Join-Path $InstanceDir $sub
        if (Test-Path -LiteralPath $candidate -PathType Container) {
            return $candidate
        }
    }
    return (Join-Path $InstanceDir '.minecraft')
}

if ([string]::IsNullOrWhiteSpace($CmaRepo)) {
    $bundledCandidate = Join-Path (Join-Path (Join-Path (Join-Path $PSScriptRoot '..') '..') '..') '..'
    if (Test-Path -LiteralPath (Join-Path $bundledCandidate 'scripts/cma-instance.ps1') -PathType Leaf) {
        $CmaRepo = (Resolve-Path -LiteralPath $bundledCandidate).Path
    } elseif (-not [string]::IsNullOrWhiteSpace($env:REPOS)) {
        $CmaRepo = Join-Path $env:REPOS 'CodexMinecraftAugment-claude'
    } else {
        $CmaRepo = (Resolve-Path -LiteralPath $bundledCandidate).Path
    }
}
if ([string]::IsNullOrWhiteSpace($McCheckScript)) {
    $reposBase = if (-not [string]::IsNullOrWhiteSpace($env:REPOS)) { $env:REPOS } else { Split-Path -Parent $CmaRepo }
    $McCheckScript = Join-Path (Join-Path (Join-Path (Join-Path $reposBase 'claude-skills') 'tools') 'mc-check') 'Invoke-McCheck.ps1'
}
$prismRootExplicit = -not [string]::IsNullOrWhiteSpace($PrismRoot)
if (-not $prismRootExplicit) {
    if ($IsLinux -or $IsMacOS) {
        $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path (Join-Path $HOME '.local') 'share' }
        $native = Join-Path $xdg 'PrismLauncher'
        $flatpak = Join-Path (Join-Path (Join-Path (Join-Path (Join-Path $HOME '.var') 'app') 'org.prismlauncher.PrismLauncher') 'data') 'PrismLauncher'
        $PrismRoot = $native
        $found = $false
        foreach ($candidate in @($native, $flatpak)) {
            if (Test-Path -LiteralPath (Join-Path $candidate 'prismlauncher.cfg') -PathType Leaf) {
                $PrismRoot = $candidate
                $found = $true
                break
            }
        }
        if (-not $found) {
            foreach ($candidate in @($native, $flatpak)) {
                if (Test-Path -LiteralPath (Join-Path $candidate 'instances') -PathType Container) {
                    $PrismRoot = $candidate
                    break
                }
            }
        }
    } else {
        $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
    }
}

$specsDir = if ($cfg.PSObject.Properties['specsDir'] -and $cfg.specsDir) {
    Join-Path (Expand-ConfigPath ([string]$cfg.specsDir)) $Target
} else {
    Join-Path (Join-Path $harnessRoot 'specs') $Target
}
$runsBase = if ($cfg.PSObject.Properties['runsDir'] -and $cfg.runsDir) {
    Expand-ConfigPath ([string]$cfg.runsDir)
} else {
    Join-Path $harnessRoot 'runs'
}
$runRoot = Join-Path $runsBase $Target
$instanceDir = Join-Path (Join-Path $PrismRoot 'instances') $instance
$gameDir = Resolve-PrismGameDir $instanceDir
$templateWorld = if ($cfg.PSObject.Properties['templateWorld'] -and $cfg.templateWorld) {
    [string]$cfg.templateWorld
} else {
    ''
}

New-Item -ItemType Directory -Force -Path $runRoot | Out-Null

function Get-RunningMinecraftJvms {
    $mcRegex = 'PrismLauncher|org\.prismlauncher|net\.minecraft|fabricmc|neoforged|minecraftforge'
    if ($IsLinux -or $IsMacOS) {
        $results = [System.Collections.ArrayList]::new()
        if ($IsLinux -and (Test-Path -LiteralPath '/proc' -PathType Container)) {
            foreach ($procDir in Get-ChildItem -LiteralPath '/proc' -Directory -ErrorAction SilentlyContinue) {
                if ($procDir.Name -notmatch '^\d+$') { continue }
                $cmdlineFile = Join-Path $procDir.FullName 'cmdline'
                if (-not (Test-Path -LiteralPath $cmdlineFile -PathType Leaf)) { continue }
                try {
                    $rawBytes = [System.IO.File]::ReadAllBytes($cmdlineFile)
                    if ($rawBytes.Length -eq 0) { continue }
                    $parts = [System.Text.Encoding]::UTF8.GetString($rawBytes).TrimEnd([char]0) -split [char]0
                    if ($parts.Count -eq 0) { continue }
                    $exe = [System.IO.Path]::GetFileName($parts[0])
                    if ($exe -notmatch '^java(\.exe)?$') { continue }
                    $cmd = $parts -join ' '
                    if ($cmd -match $mcRegex) {
                        $null = $results.Add([pscustomobject]@{
                            ProcessId   = [int]$procDir.Name
                            CommandLine = $cmd
                        })
                    }
                } catch { }
            }
            return @($results)
        }
        $psOut = & ps -eo pid=,args= 2>$null
        foreach ($line in @($psOut)) {
            if ($line -match '^\s*(\d+)\s+(.+)$') {
                $procId = [int]$Matches[1]
                $cmd = $Matches[2]
                $firstToken = ($cmd -split '\s+', 2)[0]
                $exe = [System.IO.Path]::GetFileName($firstToken)
                if ($exe -match '^java$' -and $cmd -match $mcRegex) {
                    $null = $results.Add([pscustomobject]@{
                        ProcessId   = $procId
                        CommandLine = $cmd
                    })
                }
            }
        }
        return @($results)
    }
    return @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match $mcRegex } |
        ForEach-Object {
            [pscustomobject]@{
                ProcessId   = [int]$_.ProcessId
                CommandLine = [string]$_.CommandLine
            }
        })
}

function Test-InstanceJvmRunning([string]$InstanceName) {
    $pattern = '(?i)[\\/]instances[\\/]+' + [regex]::Escape($InstanceName) + '[\\/]'
    $hits = @(Get-RunningMinecraftJvms | Where-Object { $_.CommandLine -match $pattern })
    return ($hits.Count -gt 0)
}

# 1. Strict 1-client-at-a-time guard (default ON unless -AllowMultiClient)
if (-not $AllowMultiClient) {
    $existing = @(Get-RunningMinecraftJvms)
    if ($existing.Count -gt 0) {
        $pids = ($existing | ForEach-Object { $_.ProcessId }) -join ', '
        throw "Refusing to launch '$instance': another Minecraft client is already running (PIDs: $pids). Pass -AllowMultiClient only for parallel pool lanes."
    }
}

# 2. Optional target mod JAR sync into mods/ (compare SHA-256 so rebuilt JARs always update)
if (-not $SkipJarSync) {
    $jarSrc = ''
    if ($tInfo.PSObject.Properties['jarPath'] -and $tInfo.jarPath) {
        $jarSrc = Expand-ConfigPath ([string]$tInfo.jarPath)
    } elseif ($jarName -and $cfg.PSObject.Properties['jarDir'] -and $cfg.jarDir) {
        $jarSrc = Join-Path (Expand-ConfigPath ([string]$cfg.jarDir)) (Expand-ConfigPath $jarName)
    }
    if ($jarSrc) {
        if (-not (Test-Path -LiteralPath $jarSrc)) {
            throw "Configured mod JAR not found: $jarSrc"
        }
        $modsDir = Join-Path $gameDir 'mods'
        if (-not (Test-Path -LiteralPath $modsDir -PathType Container)) {
            New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
        }
        $dstJar = Join-Path $modsDir (Split-Path -Leaf $jarSrc)
        $needsCopy = $true
        if (Test-Path -LiteralPath $dstJar -PathType Leaf) {
            $srcHash = (Get-FileHash -LiteralPath $jarSrc -Algorithm SHA256).Hash
            $dstHash = (Get-FileHash -LiteralPath $dstJar -Algorithm SHA256).Hash
            $needsCopy = ($srcHash -ne $dstHash)
        }
        if ($needsCopy) {
            Write-Host "[$Target] Syncing mod JAR -> $dstJar"
            Copy-Item -LiteralPath $jarSrc -Destination $dstJar -Force
        }
    }
}

if (-not [string]::IsNullOrWhiteSpace($CmaSessionContext)) {
    $env:CMA_SESSION_CONTEXT = $CmaSessionContext
}
$loggedWrapper = Join-Path $CmaRepo 'scripts/agent/Invoke-CmaLoggedCommand.ps1'

function Invoke-StepScript([string]$ScriptFile, [string[]]$ScriptArgs) {
    $hasSessionContext = (
        -not [string]::IsNullOrWhiteSpace($CmaSessionContext) -or
        -not [string]::IsNullOrWhiteSpace($env:CMA_SESSION_CONTEXT) -or
        -not [string]::IsNullOrWhiteSpace($env:CODEX_THREAD_ID)
    )
    if ($hasSessionContext -and (Test-Path -LiteralPath $loggedWrapper)) {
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
            } elseif ($FreshClient) {
                Write-Host "[$Target] FreshClient requested while client is already running; quitting cleanly before $batchSlug..."
                $quitArgs = @('quit', '-InstanceName', $instance)
                if ($prismRootExplicit) { $quitArgs += @('-PrismRoot', $PrismRoot) }
                $null = Invoke-StepScript (Join-Path (Join-Path $CmaRepo 'scripts') 'cma-instance.ps1') $quitArgs
                Start-Sleep -Seconds 2
                $clientRunning = $false
                $sinceLaunch = 0
            } elseif ($RelaunchEvery -gt 0 -and $sinceLaunch -ge $RelaunchEvery) {
                Write-Host "[$Target] Reached RelaunchEvery=$RelaunchEvery; cycling client cleanly before $batchSlug..."
                $quitArgs = @('quit', '-InstanceName', $instance)
                if ($prismRootExplicit) { $quitArgs += @('-PrismRoot', $PrismRoot) }
                $null = Invoke-StepScript (Join-Path (Join-Path $CmaRepo 'scripts') 'cma-instance.ps1') $quitArgs
                Start-Sleep -Seconds 2
                $clientRunning = $false
                $sinceLaunch = 0
            }
        }

        $mcArgs = @('-Spec', $specPath, '-Instance', $instance, '-CmaRepo', $CmaRepo, '-WorkDir', $workDir)
        if ($prismRootExplicit) {
            $mcArgs += @('-PrismRoot', $PrismRoot)
        }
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
        $quitArgs = @('quit', '-InstanceName', $instance)
        if ($prismRootExplicit) { $quitArgs += @('-PrismRoot', $PrismRoot) }
        $null = Invoke-StepScript (Join-Path (Join-Path $CmaRepo 'scripts') 'cma-instance.ps1') $quitArgs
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
