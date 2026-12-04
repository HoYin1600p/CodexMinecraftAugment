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
$defaultFallbackRepoName = 'CodexMinecraftAugment'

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
if ([string]::IsNullOrWhiteSpace($instance)) {
    throw "Target '$Target' in $configFull is missing an 'instance' value."
}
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

function Test-ValidCmaRepo([string]$Candidate) {
    if ([string]::IsNullOrWhiteSpace($Candidate)) { return $false }
    return (Test-Path -LiteralPath (Join-Path $Candidate 'scripts/cma-instance.ps1') -PathType Leaf)
}

function Resolve-ValidatedCmaRepo([string]$ExplicitRepo, [string]$FallbackName) {
    # (a) Explicit -CmaRepo
    if (-not [string]::IsNullOrWhiteSpace($ExplicitRepo)) {
        if (-not (Test-ValidCmaRepo $ExplicitRepo)) {
            throw "Invalid -CmaRepo '$ExplicitRepo': missing scripts/cma-instance.ps1. Pass -CmaRepo <path-to-CMA-checkout>."
        }
        return (Resolve-Path -LiteralPath $ExplicitRepo).Path
    }

    # (b) Bundled checkout ($PSScriptRoot/../../../..)
    $bundledCandidate = Join-Path (Join-Path (Join-Path (Join-Path $PSScriptRoot '..') '..') '..') '..'
    if (Test-ValidCmaRepo $bundledCandidate) {
        return (Resolve-Path -LiteralPath $bundledCandidate).Path
    }

    # (c) Saved package state (%LOCALAPPDATA%\CodexMinecraftAugment\package\state.json or XDG_STATE_HOME)
    $stateBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        $env:LOCALAPPDATA
    } elseif (-not [string]::IsNullOrWhiteSpace($env:XDG_STATE_HOME)) {
        $env:XDG_STATE_HOME
    } else {
        Join-Path ([Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)) '.local/state'
    }
    $statePath = Join-Path (Join-Path (Join-Path $stateBase 'CodexMinecraftAugment') 'package') 'state.json'
    if (Test-Path -LiteralPath $statePath -PathType Leaf) {
        try {
            $stateObj = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
            if ($stateObj -and $stateObj.PSObject.Properties['repositoryRoot']) {
                $savedRoot = [string]$stateObj.repositoryRoot
                if (Test-ValidCmaRepo $savedRoot) {
                    $common = & git -C $savedRoot rev-parse --path-format=absolute --git-common-dir 2>$null
                    if ($LASTEXITCODE -eq 0 -and $common) {
                        $canonical = [System.IO.Path]::GetDirectoryName(([string]$common).TrimEnd('/', '\'))
                        if (Test-ValidCmaRepo $canonical) {
                            return (Resolve-Path -LiteralPath $canonical).Path
                        }
                    }
                    return (Resolve-Path -LiteralPath $savedRoot).Path
                }
            }
        } catch { }
    }

    # (d) $env:REPOS/<FallbackName>
    if (-not [string]::IsNullOrWhiteSpace($env:REPOS)) {
        $reposCandidate = Join-Path $env:REPOS $FallbackName
        if (Test-ValidCmaRepo $reposCandidate) {
            return (Resolve-Path -LiteralPath $reposCandidate).Path
        }
    }

    throw "Cannot locate a valid CMA checkout (missing scripts/cma-instance.ps1). Pass -CmaRepo <path> to specify your CMA repository root."
}

function Resolve-PrismInstanceDir([string]$PrismRootPath, [string]$InstanceIdentifier) {
    $instancesRoot = Join-Path $PrismRootPath 'instances'
    $direct = Join-Path $instancesRoot $InstanceIdentifier
    if (Test-Path -LiteralPath $direct -PathType Container) {
        return $direct
    }
    if (Test-Path -LiteralPath $instancesRoot -PathType Container) {
        foreach ($dir in Get-ChildItem -LiteralPath $instancesRoot -Directory -ErrorAction SilentlyContinue) {
            $cfgFile = Join-Path $dir.FullName 'instance.cfg'
            if (-not (Test-Path -LiteralPath $cfgFile -PathType Leaf)) { continue }
            foreach ($line in Get-Content -LiteralPath $cfgFile -ErrorAction SilentlyContinue) {
                if ($line -match '^\s*name\s*=\s*(.+)$') {
                    if ($Matches[1].Trim() -eq $InstanceIdentifier) {
                        return $dir.FullName
                    }
                    break
                }
            }
        }
    }
    return $direct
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

function Test-IsReparsePoint([string]$PathValue) {
    if (-not (Test-Path -LiteralPath $PathValue)) { return $false }
    $item = Get-Item -LiteralPath $PathValue -Force
    return (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)
}

function Assert-ValidTemplateWorldName([string]$WorldName) {
    if ([string]::IsNullOrWhiteSpace($WorldName)) {
        throw 'Template world name must not be empty.'
    }
    if ($WorldName.Trim() -ne $WorldName) {
        throw "Refusing unsafe templateWorld '$WorldName': leading or trailing whitespace is not allowed."
    }
    if ($WorldName -eq '.' -or $WorldName -eq '..' -or $WorldName.Contains('..') -or
        $WorldName.Contains('/') -or $WorldName.Contains('\') -or $WorldName.Contains(':')) {
        throw "Refusing unsafe templateWorld '$WorldName': path traversal and path separators are forbidden."
    }
    if ($WorldName -notmatch '^[A-Za-z0-9 ._()\-]+$') {
        throw "Refusing unsafe templateWorld '$WorldName': must match ^[A-Za-z0-9 ._()\-]+$."
    }
}

function Resolve-SafeTemplatePaths([string]$GameDirPath, [string]$WorldName) {
    Assert-ValidTemplateWorldName $WorldName
    $gameFull = [System.IO.Path]::GetFullPath($GameDirPath).TrimEnd('\', '/')
    $savesFull = [System.IO.Path]::GetFullPath((Join-Path $gameFull 'saves')).TrimEnd('\', '/')
    $tplFull = [System.IO.Path]::GetFullPath((Join-Path $savesFull $WorldName)).TrimEnd('\', '/')
    $tplParent = [System.IO.Path]::GetFullPath((Split-Path -Parent $tplFull)).TrimEnd('\', '/')
    $cmp = if ($IsLinux -or $IsMacOS) { [System.StringComparison]::Ordinal } else { [System.StringComparison]::OrdinalIgnoreCase }
    if (-not [string]::Equals($tplParent, $savesFull, $cmp)) {
        throw "Refusing templateWorld '$WorldName': resolved path '$tplFull' escapes saves directory '$savesFull'."
    }
    return [pscustomobject]@{
        GameDirFull  = $gameFull
        SavesDirFull = $savesFull
        TemplateFull = $tplFull
    }
}

# Resolve & validate CMA checkout BEFORE any directory, mod, or client mutation
$CmaRepo = Resolve-ValidatedCmaRepo -ExplicitRepo $CmaRepo -FallbackName $defaultFallbackRepoName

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
$instanceDir = Resolve-PrismInstanceDir -PrismRootPath $PrismRoot -InstanceIdentifier $instance
$instanceDirFull = [System.IO.Path]::GetFullPath($instanceDir).TrimEnd('\', '/')
$gameDir = Resolve-PrismGameDir $instanceDirFull
$gameDirFull = [System.IO.Path]::GetFullPath($gameDir).TrimEnd('\', '/')
$templateWorld = if ($cfg.PSObject.Properties['templateWorld'] -and $cfg.templateWorld) {
    [string]$cfg.templateWorld
} else {
    ''
}

# Pre-flight validate templateWorld boundary before mutating run dirs, mods/, or launching
if (-not [string]::IsNullOrWhiteSpace($templateWorld)) {
    $null = Resolve-SafeTemplatePaths -GameDirPath $gameDirFull -WorldName $templateWorld
}

# Strict Codex / CMA evidence session validation BEFORE any run-dir, mod, or client mutation
if (-not [string]::IsNullOrWhiteSpace($CmaSessionContext)) {
    $env:CMA_SESSION_CONTEXT = $CmaSessionContext
}
$hasSessionContext = (
    -not [string]::IsNullOrWhiteSpace($CmaSessionContext) -or
    -not [string]::IsNullOrWhiteSpace($env:CMA_SESSION_CONTEXT) -or
    -not [string]::IsNullOrWhiteSpace($env:CODEX_THREAD_ID)
)
$loggedWrapper = Join-Path $CmaRepo 'scripts/agent/Invoke-CmaLoggedCommand.ps1'
$getSessionScript = Join-Path $CmaRepo 'scripts/agent/Get-CmaAgentSession.ps1'

if ($hasSessionContext) {
    if (-not (Test-Path -LiteralPath $loggedWrapper -PathType Leaf)) {
        throw "CMA evidence context is active, but logged command wrapper was not found at '$loggedWrapper'. Refusing unlogged fallback; pass a valid -CmaRepo."
    }
    if (-not (Test-Path -LiteralPath $getSessionScript -PathType Leaf)) {
        throw "CMA evidence context is active, but session verifier was not found at '$getSessionScript'. Refusing unlogged fallback; pass a valid -CmaRepo."
    }
    Push-Location -LiteralPath $CmaRepo
    try {
        $sessionCheckOut = & pwsh -NoProfile -NonInteractive -File $getSessionScript 2>&1
        $sessionCheckRc = [int]$LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($sessionCheckRc -ne 0) {
        $detail = (($sessionCheckOut | ForEach-Object { "$_" }) -join ' ').Trim()
        throw "CMA evidence context is active, but no active CMA agent session was verified via Get-CmaAgentSession.ps1 (exit $sessionCheckRc): $detail"
    }
}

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

function ConvertTo-PathMatchPattern([string]$FullPath) {
    $normalized = [System.IO.Path]::GetFullPath($FullPath).TrimEnd('\', '/')
    $escaped = [regex]::Escape($normalized)
    $sepFlexible = $escaped -replace '(\\\\|/)', '[\\/]+'
    $prefix = if ($IsLinux -or $IsMacOS) { '' } else { '(?i)' }
    return "${prefix}(?:^|[\s""'=;:])${sepFlexible}(?:[\\/]|[\s""';:]|$)"
}

function Get-TargetInstanceJvms([string]$InstanceDirPath, [string]$GameDirPath) {
    $patterns = [System.Collections.Generic.List[string]]::new()
    if (-not [string]::IsNullOrWhiteSpace($InstanceDirPath)) {
        $patterns.Add((ConvertTo-PathMatchPattern $InstanceDirPath))
    }
    if (-not [string]::IsNullOrWhiteSpace($GameDirPath)) {
        $gp = ConvertTo-PathMatchPattern $GameDirPath
        if (-not $patterns.Contains($gp)) { $patterns.Add($gp) }
    }
    $jvms = @(Get-RunningMinecraftJvms)
    return @($jvms | Where-Object {
        $cmd = $_.CommandLine
        $matched = $false
        foreach ($pat in $patterns) {
            if ($cmd -match $pat) { $matched = $true; break }
        }
        $matched
    })
}

function Test-TargetInstanceJvmRunning {
    return (@(Get-TargetInstanceJvms -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull).Count -gt 0)
}

# 1. Target instance ownership guard (ALWAYS active, even with -AllowMultiClient)
$targetExisting = @(Get-TargetInstanceJvms -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull)
if ($targetExisting.Count -gt 0) {
    $pids = ($targetExisting | ForEach-Object { $_.ProcessId }) -join ', '
    throw "Refusing to run target '$Target' ('$instanceDirFull'): target Prism instance already has a running Minecraft client (PIDs: $pids). Quit it first; this run will not hijack or mutate an occupied instance."
}

# Strict 1-client-at-a-time guard (default ON unless -AllowMultiClient)
if (-not $AllowMultiClient) {
    $existing = @(Get-RunningMinecraftJvms)
    if ($existing.Count -gt 0) {
        $pids = ($existing | ForEach-Object { $_.ProcessId }) -join ', '
        throw "Refusing to launch '$instance': another Minecraft client is already running (PIDs: $pids). Pass -AllowMultiClient only for parallel pool lanes."
    }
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

function Invoke-StepScript([string]$ScriptFile, [string[]]$ScriptArgs) {
    if ($hasSessionContext) {
        if (-not (Test-Path -LiteralPath $loggedWrapper -PathType Leaf)) {
            throw "CMA evidence context is active, but logged command wrapper is missing: $loggedWrapper"
        }
        $argJson = ConvertTo-Json -Compress -InputObject @($ScriptArgs)
        Push-Location -LiteralPath $CmaRepo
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

function Stop-OwnedClient([int]$WaitSeconds = 15) {
    $quitArgs = @('quit', '-InstanceName', $instance)
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
        $quitArgs += @('-PrismRoot', $PrismRoot)
    }
    $quitRc = Invoke-StepScript (Join-Path (Join-Path $CmaRepo 'scripts') 'cma-instance.ps1') $quitArgs
    $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
    $stillRunning = Test-TargetInstanceJvmRunning
    while ($stillRunning -and [DateTime]::UtcNow -lt $deadline) {
        Start-Sleep -Seconds 1
        $stillRunning = Test-TargetInstanceJvmRunning
    }
    return [pscustomobject]@{
        ExitCode     = $quitRc
        StillRunning = $stillRunning
        Succeeded    = ($quitRc -eq 0 -and -not $stillRunning)
    }
}

# Create run root only after all pre-flight guards have passed
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null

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
        $modsDir = Join-Path $gameDirFull 'mods'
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

# Preserve existing batch entries when doing a partial -Batches re-run
$summaryPath = Join-Path $runRoot 'target_summary.json'
$prevByBatch = [ordered]@{}
if ($batchFilter.Count -gt 0 -and (Test-Path -LiteralPath $summaryPath)) {
    $prev = Get-Content -LiteralPath $summaryPath -Raw | ConvertFrom-Json
    foreach ($pb in ($prev.batches | Where-Object { $_ })) {
        $prevByBatch[[string]$pb.batch] = $pb
    }
}

$clientOwnedByRun = $false
$clientRunning = $false
$sinceLaunch = 0
$hadFailure = $false
$teardownFailed = $false
$runError = ''
$runStartUtc = [DateTime]::UtcNow
$runStartedAt = Get-Date
$summary = [ordered]@{
    target          = $Target
    instance        = $instance
    mc              = $mcVersion
    loader          = $loader
    jar             = $jarName
    startedAt       = $runStartedAt.ToString('o')
    startedAtUtc    = $runStartUtc.ToString('o')
    finishedAt      = ''
    expectedBatches = @($allBatches | ForEach-Object { [System.IO.Path]::GetFileNameWithoutExtension($_) })
    selectedBatches = @($batchesToRun | ForEach-Object { [System.IO.Path]::GetFileNameWithoutExtension($_) })
    hadFailure      = $false
    teardownFailed  = $false
    batches         = @()
    capturedFiles   = @()
    crashReports    = @()
}

try {
    # 3. Optional template world creation (keeps client open for Batch 1!)
    if (-not [string]::IsNullOrWhiteSpace($templateWorld)) {
        $tplInfo = Resolve-SafeTemplatePaths -GameDirPath $gameDirFull -WorldName $templateWorld
        $savesDirFull = $tplInfo.SavesDirFull
        $tplPathFull = $tplInfo.TemplateFull

        if ($FreshTemplate) {
            if (Test-Path -LiteralPath $savesDirFull) {
                if (-not (Test-Path -LiteralPath $savesDirFull -PathType Container)) {
                    throw "Refusing -FreshTemplate: saves path '$savesDirFull' is not a directory."
                }
                if (Test-IsReparsePoint $savesDirFull) {
                    throw "Refusing -FreshTemplate: saves directory '$savesDirFull' is a reparse point/symlink."
                }
                if (Test-IsReparsePoint $gameDirFull) {
                    throw "Refusing -FreshTemplate: game directory '$gameDirFull' is a reparse point/symlink."
                }
                if (Test-Path -LiteralPath $tplPathFull) {
                    if (Test-IsReparsePoint $tplPathFull) {
                        throw "Refusing -FreshTemplate: template directory '$tplPathFull' is a reparse point/symlink."
                    }
                    if (-not (Test-Path -LiteralPath $tplPathFull -PathType Container)) {
                        throw "Refusing -FreshTemplate: template path '$tplPathFull' is not a directory."
                    }
                    Remove-Item -LiteralPath $tplPathFull -Recurse -Force
                }
            }
        }

        if (-not (Test-Path -LiteralPath $tplPathFull -PathType Container)) {
            Write-Host "[$Target] Creating template world '$templateWorld'..."
            $newWorldArgs = @($templateWorld, '-Instance', $instance, '-TimeoutSeconds', '900')
            if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
                $newWorldArgs += @('-PrismRoot', $PrismRoot)
            }
            $clientOwnedByRun = $true
            $rc = Invoke-StepScript (Join-Path $CmaRepo 'scripts/cma-new-world.ps1') $newWorldArgs
            if ($rc -ne 0) {
                throw "cma-new-world.ps1 failed for $Target (exit $rc)"
            }
            # Re-resolve gameDir in case Prism created 'minecraft' vs '.minecraft' on launch
            $gameDir = Resolve-PrismGameDir $instanceDirFull
            $gameDirFull = [System.IO.Path]::GetFullPath($gameDir).TrimEnd('\', '/')
            $tplInfoAfter = Resolve-SafeTemplatePaths -GameDirPath $gameDirFull -WorldName $templateWorld
            if (-not (Test-Path -LiteralPath $tplInfoAfter.TemplateFull -PathType Container)) {
                throw "Template world '$templateWorld' was not found under expected saves directory '$($tplInfoAfter.SavesDirFull)' after cma-new-world.ps1 completed."
            }
            $clientRunning = Test-TargetInstanceJvmRunning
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
            if (-not (Test-TargetInstanceJvmRunning)) {
                Write-Warning "[$Target] Client exited unexpectedly before $batchSlug; launching fresh."
                $clientRunning = $false
                $sinceLaunch = 0
            } elseif ($FreshClient) {
                Write-Host "[$Target] FreshClient requested while client is already running; quitting cleanly before $batchSlug..."
                $stopRes = Stop-OwnedClient
                if (-not $stopRes.Succeeded) {
                    $teardownFailed = $true
                    $hadFailure = $true
                    throw "Failed to quit target '$Target' client before batch '$batchSlug' (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning)); refusing to relaunch."
                }
                $clientRunning = $false
                $clientOwnedByRun = $false
                $sinceLaunch = 0
            } elseif ($RelaunchEvery -gt 0 -and $sinceLaunch -ge $RelaunchEvery) {
                Write-Host "[$Target] Reached RelaunchEvery=$RelaunchEvery; cycling client cleanly before $batchSlug..."
                $stopRes = Stop-OwnedClient
                if (-not $stopRes.Succeeded) {
                    $teardownFailed = $true
                    $hadFailure = $true
                    throw "Failed to quit target '$Target' client before relaunching for '$batchSlug' (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning)); refusing to relaunch."
                }
                $clientRunning = $false
                $clientOwnedByRun = $false
                $sinceLaunch = 0
            }
        }

        $mcArgs = @('-Spec', $specPath, '-Instance', $instance, '-CmaRepo', $CmaRepo, '-WorkDir', $workDir)
        if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
            $mcArgs += @('-PrismRoot', $PrismRoot)
        }
        if (-not $FreshClient) {
            $mcArgs += '-KeepClient'
            if ($clientRunning) { $mcArgs += '-NoLaunch' }
        }

        $lastRunPath = Join-Path $workDir 'last-run.json'
        $hadPriorResult = Test-Path -LiteralPath $lastRunPath -PathType Leaf
        $priorResultMtimeUtc = if ($hadPriorResult) { (Get-Item -LiteralPath $lastRunPath).LastWriteTimeUtc } else { [DateTime]::MinValue }

        Write-Host "[$Target] Running batch $batchSlug (NoLaunch=$($clientRunning -and -not $FreshClient))..."
        $batchStartUtc = [DateTime]::UtcNow
        $bStart = Get-Date
        $clientOwnedByRun = $true
        $rc = Invoke-StepScript $McCheckScript $mcArgs
        $bEnd = Get-Date
        $batchEndUtc = [DateTime]::UtcNow

        $clientRunning = Test-TargetInstanceJvmRunning
        if (-not $clientRunning) {
            $clientOwnedByRun = $false
        }
        $sinceLaunch++

        $missingResult = $false
        $staleResult = $false
        $unreadableResult = $false
        $resultUpdatedUtc = ''

        if (-not (Test-Path -LiteralPath $lastRunPath -PathType Leaf)) {
            $missingResult = $true
        } else {
            $lrItem = Get-Item -LiteralPath $lastRunPath
            $mtimeUtc = $lrItem.LastWriteTimeUtc
            $resultUpdatedUtc = $mtimeUtc.ToString('o')
            if ($mtimeUtc -lt $batchStartUtc -or ($hadPriorResult -and $mtimeUtc -eq $priorResultMtimeUtc)) {
                $staleResult = $true
            }
            try {
                $parsedResult = Get-Content -LiteralPath $lastRunPath -Raw | ConvertFrom-Json
                if ($null -eq $parsedResult -or $parsedResult -is [string] -or $parsedResult -is [System.Array]) {
                    $unreadableResult = $true
                } elseif ($parsedResult.PSObject.Properties['startedAt'] -and -not [string]::IsNullOrWhiteSpace([string]$parsedResult.startedAt)) {
                    try {
                        $parsedStartUtc = [DateTimeOffset]::Parse([string]$parsedResult.startedAt).UtcDateTime
                        if ($parsedStartUtc -lt $batchStartUtc.AddSeconds(-2)) {
                            $staleResult = $true
                        }
                    } catch { }
                }
            } catch {
                $unreadableResult = $true
            }
        }

        if ($rc -ne 0 -or $missingResult -or $staleResult -or $unreadableResult) {
            $hadFailure = $true
        }

        $entry = [ordered]@{
            batch            = $batchSlug
            spec             = $specPath
            workDir          = $workDir
            startedAtUtc     = $batchStartUtc.ToString('o')
            finishedAtUtc    = $batchEndUtc.ToString('o')
            exitCode         = $rc
            durationSec      = [math]::Round(($bEnd - $bStart).TotalSeconds, 1)
            clientAliveAfter = $clientRunning
            missingResult    = $missingResult
            staleResult      = $staleResult
            unreadableResult = $unreadableResult
            resultUpdatedUtc = $resultUpdatedUtc
        }
        $prevByBatch[$batchSlug] = $entry
        Write-Host "[$Target] Batch $batchSlug finished (exit=$rc, missing=$missingResult, stale=$staleResult, unreadable=$unreadableResult, $($entry.durationSec)s)"
    }
}
catch {
    $hadFailure = $true
    $runError = $_.Exception.Message
    throw
}
finally {
    # 5. Capture latest.log, configured files, and new crash reports
    $logSrc = Join-Path $gameDirFull 'logs/latest.log'
    if (Test-Path -LiteralPath $logSrc) {
        Copy-Item -LiteralPath $logSrc -Destination (Join-Path $runRoot 'latest.log') -Force
    }
    if ($cfg.PSObject.Properties['captureConfigs'] -and $cfg.captureConfigs) {
        foreach ($rel in $cfg.captureConfigs) {
            $srcCfg = Join-Path $gameDirFull ([string]$rel)
            if (Test-Path -LiteralPath $srcCfg) {
                $leaf = Split-Path -Leaf $srcCfg
                Copy-Item -LiteralPath $srcCfg -Destination (Join-Path $runRoot $leaf) -Force
                $summary.capturedFiles += [string]$rel
            }
        }
    }
    $crashDir = Join-Path $gameDirFull 'crash-reports'
    if (Test-Path -LiteralPath $crashDir) {
        $crashes = Get-ChildItem -LiteralPath $crashDir -Filter '*.txt' -ErrorAction SilentlyContinue |
            Where-Object { $_.LastWriteTime -ge $runStartedAt }
        foreach ($cr in $crashes) {
            Copy-Item -LiteralPath $cr.FullName -Destination (Join-Path $runRoot $cr.Name) -Force
            $summary.crashReports += $cr.Name
        }
    }

    # 6. Only quit the client if THIS run launched/owns it, check quit status, and verify exit
    if ($clientOwnedByRun -and (Test-TargetInstanceJvmRunning)) {
        Write-Host "[$Target] Quitting owned Minecraft client cleanly..."
        $stopRes = Stop-OwnedClient
        if (Test-Path -LiteralPath $logSrc) {
            Copy-Item -LiteralPath $logSrc -Destination (Join-Path $runRoot 'latest.log') -Force
        }
        if (-not $stopRes.Succeeded) {
            $teardownFailed = $true
            Write-Warning "[$Target] Teardown quit failed (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning)); investigate before next run."
        } else {
            $clientOwnedByRun = $false
        }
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
    $summary.hadFailure = [bool]$hadFailure
    $summary.teardownFailed = [bool]$teardownFailed
    if (-not [string]::IsNullOrWhiteSpace($runError)) {
        $summary.error = $runError
    }
    $summary.finishedAt = (Get-Date).ToString('o')
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $summaryPath -Encoding utf8
    Write-Host "[$Target] Summary written to $summaryPath"
}

if ($hadFailure -or $teardownFailed) {
    exit 1
}
