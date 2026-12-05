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

function Assert-ValidSingleFolderName([string]$FolderName, [string]$Label) {
    if ([string]::IsNullOrWhiteSpace($FolderName)) {
        throw "$Label must not be empty."
    }
    if ($FolderName.Trim() -ne $FolderName) {
        throw "Refusing unsafe $Label '$FolderName': leading or trailing whitespace is not allowed."
    }
    if ($FolderName -eq '.' -or $FolderName -eq '..' -or $FolderName.Contains('..') -or
        $FolderName.Contains('/') -or $FolderName.Contains('\') -or $FolderName.Contains(':')) {
        throw "Refusing unsafe $Label '$FolderName': path traversal and path separators are forbidden."
    }
}

function Get-PathComparison {
    if ($IsLinux -or $IsMacOS) { return [System.StringComparison]::Ordinal }
    return [System.StringComparison]::OrdinalIgnoreCase
}

function Test-IsReparsePoint([string]$PathValue) {
    if ([string]::IsNullOrWhiteSpace($PathValue) -or -not (Test-Path -LiteralPath $PathValue)) { return $false }
    $item = Get-Item -LiteralPath $PathValue -Force
    if (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0) { return $true }
    if ($item.PSObject.Properties['LinkTarget'] -and -not [string]::IsNullOrWhiteSpace([string]$item.LinkTarget)) { return $true }
    return $false
}

function Resolve-PhysicalPath([string]$PathValue) {
    $full = [System.IO.Path]::GetFullPath($PathValue).TrimEnd('\', '/')
    $segments = [System.Collections.Generic.List[string]]::new()
    $probe = $full
    while ($probe -and -not (Test-Path -LiteralPath $probe)) {
        $parent = Split-Path -Parent $probe
        if ([string]::IsNullOrWhiteSpace($parent) -or $parent -eq $probe) { break }
        $segments.Add((Split-Path -Leaf $probe))
        $probe = $parent.TrimEnd('\', '/')
    }

    $resolved = $probe
    if ($probe -and (Test-Path -LiteralPath $probe)) {
        # Walk existing ancestors from root down so symlinks/junctions at any ancestor resolve physically
        $root = [System.IO.Path]::GetPathRoot($probe)
        $rest = $probe.Substring($root.Length).TrimStart('\', '/')
        $current = $root
        if (-not [string]::IsNullOrWhiteSpace($rest)) {
            foreach ($part in ($rest -split '[\\/]')) {
                if ([string]::IsNullOrWhiteSpace($part)) { continue }
                $next = Join-Path $current $part
                if (Test-Path -LiteralPath $next) {
                    $info = if (Test-Path -LiteralPath $next -PathType Container) {
                        [System.IO.DirectoryInfo]::new($next)
                    } else {
                        [System.IO.FileInfo]::new($next)
                    }
                    $target = $info.ResolveLinkTarget($true)
                    if ($null -ne $target) {
                        $current = [System.IO.Path]::GetFullPath($target.FullName)
                    } else {
                        $current = [System.IO.Path]::GetFullPath($next)
                    }
                } else {
                    $current = [System.IO.Path]::GetFullPath($next)
                }
            }
        }
        $resolved = $current.TrimEnd('\', '/')
    }

    for ($i = $segments.Count - 1; $i -ge 0; $i--) {
        $resolved = [System.IO.Path]::GetFullPath((Join-Path $resolved $segments[$i])).TrimEnd('\', '/')
    }
    return $resolved
}

function Resolve-PrismInstanceDir([string]$PrismRootPath, [string]$InstanceIdentifier) {
    $cmp = Get-PathComparison
    $instancesRootFull = [System.IO.Path]::GetFullPath((Join-Path $PrismRootPath 'instances')).TrimEnd('\', '/')
    $resolvedDir = $null

    $isSafeDirect = $true
    try { Assert-ValidSingleFolderName -FolderName $InstanceIdentifier -Label 'instance' } catch { $isSafeDirect = $false }

    if ($isSafeDirect) {
        $direct = [System.IO.Path]::GetFullPath((Join-Path $instancesRootFull $InstanceIdentifier)).TrimEnd('\', '/')
        if (Test-Path -LiteralPath $direct -PathType Container) {
            $resolvedDir = $direct
        }
    }

    if (-not $resolvedDir -and (Test-Path -LiteralPath $instancesRootFull -PathType Container)) {
        foreach ($dir in Get-ChildItem -LiteralPath $instancesRootFull -Directory -ErrorAction SilentlyContinue) {
            $cfgFile = Join-Path $dir.FullName 'instance.cfg'
            if (-not (Test-Path -LiteralPath $cfgFile -PathType Leaf)) { continue }
            foreach ($line in Get-Content -LiteralPath $cfgFile -ErrorAction SilentlyContinue) {
                if ($line -match '^\s*name\s*=\s*(.+)$') {
                    if ($Matches[1].Trim() -eq $InstanceIdentifier) {
                        $resolvedDir = [System.IO.Path]::GetFullPath($dir.FullName).TrimEnd('\', '/')
                        break
                    }
                    break
                }
            }
            if ($resolvedDir) { break }
        }
    }

    if (-not $resolvedDir) {
        Assert-ValidSingleFolderName -FolderName $InstanceIdentifier -Label 'instance'
        $resolvedDir = [System.IO.Path]::GetFullPath((Join-Path $instancesRootFull $InstanceIdentifier)).TrimEnd('\', '/')
    }

    $resolvedParent = [System.IO.Path]::GetFullPath((Split-Path -Parent $resolvedDir)).TrimEnd('\', '/')
    if (-not [string]::Equals($resolvedParent, $instancesRootFull, $cmp)) {
        throw "Refusing Prism instance '$InstanceIdentifier': resolved path '$resolvedDir' escapes Prism instances root '$instancesRootFull'."
    }
    return $resolvedDir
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

function Assert-ValidTemplateWorldName([string]$WorldName) {
    Assert-ValidSingleFolderName -FolderName $WorldName -Label 'templateWorld'
    if ($WorldName -notmatch '^[A-Za-z0-9 ._()\-]+$') {
        throw "Refusing unsafe templateWorld '$WorldName': must match ^[A-Za-z0-9 ._()\-]+$."
    }
}

function Resolve-SafeTemplatePaths([string]$PrismRootPath, [string]$InstanceDirPath, [string]$GameDirPath, [string]$WorldName) {
    Assert-ValidTemplateWorldName $WorldName
    $cmp = Get-PathComparison
    $prismFull = [System.IO.Path]::GetFullPath($PrismRootPath).TrimEnd('\', '/')
    $instancesRootFull = [System.IO.Path]::GetFullPath((Join-Path $prismFull 'instances')).TrimEnd('\', '/')
    $instanceFull = [System.IO.Path]::GetFullPath($InstanceDirPath).TrimEnd('\', '/')
    $gameFull = [System.IO.Path]::GetFullPath($GameDirPath).TrimEnd('\', '/')
    $savesFull = [System.IO.Path]::GetFullPath((Join-Path $gameFull 'saves')).TrimEnd('\', '/')
    $tplFull = [System.IO.Path]::GetFullPath((Join-Path $savesFull $WorldName)).TrimEnd('\', '/')

    $checks = @(
        @{ Child = $instancesRootFull; Parent = $prismFull;         Label = 'Prism instances root' }
        @{ Child = $instanceFull;      Parent = $instancesRootFull; Label = 'Prism instance directory' }
        @{ Child = $gameFull;          Parent = $instanceFull;      Label = 'instance game directory' }
        @{ Child = $savesFull;         Parent = $gameFull;          Label = 'saves directory' }
        @{ Child = $tplFull;           Parent = $savesFull;         Label = "templateWorld '$WorldName'" }
    )
    foreach ($pair in $checks) {
        $actualParent = [System.IO.Path]::GetFullPath((Split-Path -Parent $pair.Child)).TrimEnd('\', '/')
        if (-not [string]::Equals($actualParent, $pair.Parent, $cmp)) {
            throw "Refusing $($pair.Label): resolved path '$($pair.Child)' escapes expected parent '$($pair.Parent)'."
        }
    }

    return [pscustomobject]@{
        PrismRootFull     = $prismFull
        InstancesRootFull = $instancesRootFull
        InstanceDirFull   = $instanceFull
        GameDirFull       = $gameFull
        SavesDirFull      = $savesFull
        TemplateFull      = $tplFull
    }
}

function Assert-SafeTemplatePhysicalChain($TplInfo) {
    $cmp = Get-PathComparison
    $ordered = @(
        @{ Path = $TplInfo.PrismRootFull;     Label = 'Prism root' }
        @{ Path = $TplInfo.InstancesRootFull; Label = 'Prism instances root' }
        @{ Path = $TplInfo.InstanceDirFull;   Label = 'instance directory' }
        @{ Path = $TplInfo.GameDirFull;       Label = 'game directory' }
        @{ Path = $TplInfo.SavesDirFull;      Label = 'saves directory' }
        @{ Path = $TplInfo.TemplateFull;      Label = 'template directory' }
    )

    foreach ($node in $ordered) {
        if (-not (Test-Path -LiteralPath $node.Path)) { continue }
        if (Test-IsReparsePoint $node.Path) {
            throw "Refusing -FreshTemplate: $($node.Label) '$($node.Path)' is a symlink/junction/reparse point."
        }
        if (-not (Test-Path -LiteralPath $node.Path -PathType Container)) {
            throw "Refusing -FreshTemplate: $($node.Label) '$($node.Path)' is not a directory."
        }
    }

    $physInstances = Resolve-PhysicalPath $TplInfo.InstancesRootFull
    $physInstance  = Resolve-PhysicalPath $TplInfo.InstanceDirFull
    $physGame      = Resolve-PhysicalPath $TplInfo.GameDirFull
    $physSaves     = Resolve-PhysicalPath $TplInfo.SavesDirFull
    $physTpl       = Resolve-PhysicalPath $TplInfo.TemplateFull

    $physPairs = @(
        @{ Child = $physInstance; Parent = $physInstances; Label = 'instance directory' }
        @{ Child = $physGame;     Parent = $physInstance;  Label = 'game directory' }
        @{ Child = $physSaves;    Parent = $physGame;      Label = 'saves directory' }
        @{ Child = $physTpl;      Parent = $physSaves;     Label = 'template directory' }
    )
    foreach ($pair in $physPairs) {
        $actualParent = [System.IO.Path]::GetFullPath((Split-Path -Parent $pair.Child)).TrimEnd('\', '/')
        if (-not [string]::Equals($actualParent, $pair.Parent, $cmp)) {
            throw "Refusing -FreshTemplate: physical $($pair.Label) '$($pair.Child)' escapes physical parent '$($pair.Parent)'."
        }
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
    $preflightTplInfo = Resolve-SafeTemplatePaths -PrismRootPath $PrismRoot -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull -WorldName $templateWorld
    if ($FreshTemplate) {
        Assert-SafeTemplatePhysicalChain $preflightTplInfo
    }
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

function Get-ProcessStartUtcString([int]$ProcId, [string]$FallbackUtc = '') {
    try {
        $p = Get-Process -Id $ProcId -ErrorAction SilentlyContinue
        if ($null -ne $p) {
            return $p.StartTime.ToUniversalTime().ToString('o')
        }
    } catch { }
    return $FallbackUtc
}

$script:jvmProbeCursor = 0

function Get-RunningMinecraftJvms {
    $mcRegex = 'PrismLauncher|org\.prismlauncher|net\.minecraft|fabricmc|neoforged|minecraftforge'
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_BULK_JVM_PROBE_FILE) -and (Test-Path -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -PathType Leaf)) {
        $probeRaw = Get-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Raw
        if ([string]::IsNullOrWhiteSpace($probeRaw)) { return @() }
        $probeParsed = $probeRaw | ConvertFrom-Json
        if ($probeParsed -is [System.Management.Automation.PSCustomObject] -and $probeParsed.PSObject.Properties['snapshots']) {
            $snaps = @($probeParsed.snapshots)
            if ($snaps.Count -eq 0) { return @() }
            $idx = [Math]::Min($script:jvmProbeCursor, $snaps.Count - 1)
            $script:jvmProbeCursor++
            $probeItems = @($snaps[$idx])
        } else {
            $probeItems = @($probeParsed)
        }
        return @($probeItems | Where-Object {
            $null -ne $_ -and [string]$_.CommandLine -match $mcRegex
        } | ForEach-Object {
            $probeStart = if ($_.StartTimeUtc -is [DateTime]) {
                $_.StartTimeUtc.ToUniversalTime().ToString('o')
            } elseif ($_.StartTimeUtc -is [DateTimeOffset]) {
                $_.StartTimeUtc.UtcDateTime.ToString('o')
            } else {
                [string]$_.StartTimeUtc
            }
            [pscustomobject]@{
                ProcessId    = [int]$_.ProcessId
                StartTimeUtc = $probeStart
                CommandLine  = [string]$_.CommandLine
            }
        })
    }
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
                        $procId = [int]$procDir.Name
                        $startToken = Get-ProcessStartUtcString -ProcId $procId
                        if ([string]::IsNullOrWhiteSpace($startToken)) {
                            $statFile = Join-Path $procDir.FullName 'stat'
                            if (Test-Path -LiteralPath $statFile -PathType Leaf) {
                                $statText = [System.IO.File]::ReadAllText($statFile)
                                $closeParen = $statText.LastIndexOf(')')
                                if ($closeParen -ge 0) {
                                    $fields = $statText.Substring($closeParen + 1).Trim() -split '\s+'
                                    if ($fields.Count -ge 20) {
                                        $startToken = "ticks:$($fields[19])"
                                    }
                                }
                            }
                        }
                        $null = $results.Add([pscustomobject]@{
                            ProcessId    = $procId
                            StartTimeUtc = $startToken
                            CommandLine  = $cmd
                        })
                    }
                } catch { }
            }
            return @($results)
        }
        $psOut = & ps -eo pid=,lstart=,args= 2>$null
        foreach ($line in @($psOut)) {
            if ($line -match '^\s*(\d+)\s+([A-Z][a-z]{2}\s+[A-Z][a-z]{2}\s+\d+\s+\d{2}:\d{2}:\d{2}\s+\d{4})\s+(.+)$') {
                $procId = [int]$Matches[1]
                $lstart = $Matches[2].Trim()
                $cmd = $Matches[3]
                $firstToken = ($cmd -split '\s+', 2)[0]
                $exe = [System.IO.Path]::GetFileName($firstToken)
                if ($exe -match '^java$' -and $cmd -match $mcRegex) {
                    $fallbackUtc = $lstart
                    try { $fallbackUtc = [DateTime]::Parse($lstart).ToUniversalTime().ToString('o') } catch { }
                    $startUtc = Get-ProcessStartUtcString -ProcId $procId -FallbackUtc $fallbackUtc
                    $null = $results.Add([pscustomobject]@{
                        ProcessId    = $procId
                        StartTimeUtc = $startUtc
                        CommandLine  = $cmd
                    })
                }
            }
        }
        return @($results)
    }
    return @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match $mcRegex } |
        ForEach-Object {
            $procId = [int]$_.ProcessId
            $fallbackUtc = if ($_.CreationDate) { ([DateTime]$_.CreationDate).ToUniversalTime().ToString('o') } else { '' }
            $startUtc = Get-ProcessStartUtcString -ProcId $procId -FallbackUtc $fallbackUtc
            [pscustomobject]@{
                ProcessId    = $procId
                StartTimeUtc = $startUtc
                CommandLine  = [string]$_.CommandLine
            }
        })
}

function Get-JvmIdentityKey($Jvm) {
    if ($null -eq $Jvm) { return '' }
    return "$($Jvm.ProcessId)|$($Jvm.StartTimeUtc)"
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
    foreach ($candidatePath in @($InstanceDirPath, $GameDirPath)) {
        if ([string]::IsNullOrWhiteSpace($candidatePath)) { continue }
        foreach ($variant in @($candidatePath, (Resolve-PhysicalPath $candidatePath))) {
            if ([string]::IsNullOrWhiteSpace($variant)) { continue }
            $pat = ConvertTo-PathMatchPattern $variant
            if (-not $patterns.Contains($pat)) { $patterns.Add($pat) }
        }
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

function Get-TargetInstanceJvmSnapshot {
    return @(Get-TargetInstanceJvms -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull)
}

function Get-InstanceReservationLockPath([string]$PrismRootPath, [string]$InstanceDirPath) {
    $lockDir = if (-not [string]::IsNullOrWhiteSpace($env:CMA_BULK_LOCK_DIR)) {
        $env:CMA_BULK_LOCK_DIR
    } else {
        Join-Path ([System.IO.Path]::GetTempPath()) 'cma-bulk-instance-locks'
    }
    if (-not (Test-Path -LiteralPath $lockDir -PathType Container)) {
        New-Item -ItemType Directory -Force -Path $lockDir | Out-Null
    }
    $physInstances = Resolve-PhysicalPath (Join-Path $PrismRootPath 'instances')
    $physInstance = Resolve-PhysicalPath $InstanceDirPath
    $keyText = "$physInstances|$physInstance"
    if (-not ($IsLinux -or $IsMacOS)) {
        $keyText = $keyText.ToLowerInvariant()
    }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hashBytes = $sha.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($keyText))
        $hashHex = ([System.BitConverter]::ToString($hashBytes) -replace '-', '').ToLowerInvariant()
    } finally {
        $sha.Dispose()
    }
    return (Join-Path $lockDir "$hashHex.lock")
}

function Enter-InstanceReservationLock([string]$LockPath) {
    try {
        $stream = [System.IO.File]::Open(
            $LockPath,
            [System.IO.FileMode]::OpenOrCreate,
            [System.IO.FileAccess]::ReadWrite,
            [System.IO.FileShare]::None
        )
    } catch [System.IO.IOException] {
        throw "Refusing to run target '$Target' ('$instanceDirFull'): target Prism instance is already reserved by another active bulk run (lock: $LockPath)."
    }
    try {
        $metaJson = ([ordered]@{
            pid           = $PID
            target        = $Target
            instance      = $instance
            instanceDir   = $instanceDirFull
            acquiredAtUtc = [DateTime]::UtcNow.ToString('o')
        } | ConvertTo-Json -Compress)
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($metaJson)
        $stream.SetLength(0)
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush()
        return $stream
    } catch {
        $stream.Dispose()
        throw
    }
}

function Exit-InstanceReservationLock($LockStream, [string]$LockPath) {
    # Release only the OS lock handle; keep the lock file in place so POSIX flock cannot race across unlinked inodes.
    if ($null -ne $LockStream) {
        try { $LockStream.Dispose() } catch { }
    }
}

$script:acquiredJvm = $null
$script:ownershipViolation = $false
$script:ownershipReason = ''

function ConvertTo-IsoUtcString($Value) {
    if ($null -eq $Value) { return '' }
    if ($Value -is [DateTime]) { return $Value.ToUniversalTime().ToString('o') }
    if ($Value -is [DateTimeOffset]) { return $Value.UtcDateTime.ToString('o') }
    return [string]$Value
}

function ConvertFrom-LastJsonLine([string]$Text) {
    if ([string]::IsNullOrWhiteSpace($Text)) { return $null }
    $lines = @($Text -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_.Length -gt 0 })
    for ($i = $lines.Count - 1; $i -ge 0; $i--) {
        if ($lines[$i].StartsWith('{') -and $lines[$i].EndsWith('}')) {
            try { return ($lines[$i] | ConvertFrom-Json) } catch { }
        }
    }
    try { return ($Text | ConvertFrom-Json) } catch { return $null }
}

function Get-ConfirmedLaunchIdentity($ReportObj) {
    if ($null -eq $ReportObj -or $ReportObj -is [string] -or $ReportObj -is [System.Array]) {
        return $null
    }
    if (-not ($ReportObj.PSObject.Properties['launched'] -and [bool]$ReportObj.launched)) {
        return $null
    }
    if (-not ($ReportObj.PSObject.Properties['launchedProcess'] -and $null -ne $ReportObj.launchedProcess)) {
        return $null
    }
    $lp = $ReportObj.launchedProcess
    if (-not ($lp.PSObject.Properties['processId'] -and [int]$lp.processId -gt 0)) {
        return $null
    }
    $startUtc = if ($lp.PSObject.Properties['startTimeUtc']) {
        ConvertTo-IsoUtcString $lp.startTimeUtc
    } else {
        ''
    }
    if ([string]::IsNullOrWhiteSpace($startUtc)) {
        return $null
    }
    return [pscustomobject]@{
        ProcessId    = [int]$lp.processId
        StartTimeUtc = $startUtc
    }
}

function Sync-AcquiredJvm($ConfirmedLaunchIdentity = $null, [switch]$AllowRestartTransfer) {
    $live = @(Get-TargetInstanceJvmSnapshot)
    if ($live.Count -eq 0) {
        $script:acquiredJvm = $null
        return [pscustomobject]@{ State = 'none'; Live = @(); Reason = '' }
    }
    if ($live.Count -gt 1) {
        $pids = ($live | ForEach-Object { $_.ProcessId }) -join ', '
        return [pscustomobject]@{
            State  = 'ambiguous'
            Live   = $live
            Reason = "Multiple JVMs (PIDs: $pids) match target instance '$instanceDirFull'; refusing ambiguous client ownership."
        }
    }
    $cur = $live[0]
    if ($null -eq $script:acquiredJvm) {
        if ($null -eq $ConfirmedLaunchIdentity) {
            return [pscustomobject]@{
                State  = 'unowned'
                Live   = $live
                Reason = "Running JVM PID $($cur.ProcessId) (started $($cur.StartTimeUtc)) has no confirmed launch identity from this run; leaving unowned."
            }
        }
        if ((Get-JvmIdentityKey $cur) -ne (Get-JvmIdentityKey $ConfirmedLaunchIdentity)) {
            return [pscustomobject]@{
                State  = 'replaced'
                Live   = $live
                Reason = "Live JVM (PID $($cur.ProcessId), started $($cur.StartTimeUtc)) does not match helper-launched JVM (PID $($ConfirmedLaunchIdentity.ProcessId), started $($ConfirmedLaunchIdentity.StartTimeUtc)); leaving unowned."
            }
        }
        $script:acquiredJvm = [pscustomobject]@{
            ProcessId    = [int]$ConfirmedLaunchIdentity.ProcessId
            StartTimeUtc = [string]$ConfirmedLaunchIdentity.StartTimeUtc
        }
        return [pscustomobject]@{ State = 'owned'; Live = $live; Reason = '' }
    }

    if ((Get-JvmIdentityKey $cur) -eq (Get-JvmIdentityKey $script:acquiredJvm)) {
        return [pscustomobject]@{ State = 'owned'; Live = $live; Reason = '' }
    }
    if ($AllowRestartTransfer -and $null -ne $ConfirmedLaunchIdentity) {
        if ((Get-JvmIdentityKey $cur) -eq (Get-JvmIdentityKey $ConfirmedLaunchIdentity)) {
            $script:acquiredJvm = [pscustomobject]@{
                ProcessId    = [int]$ConfirmedLaunchIdentity.ProcessId
                StartTimeUtc = [string]$ConfirmedLaunchIdentity.StartTimeUtc
            }
            return [pscustomobject]@{ State = 'owned'; Live = $live; Reason = '' }
        }
    }
    return [pscustomobject]@{
        State  = 'replaced'
        Live   = $live
        Reason = "Running JVM (PID $($cur.ProcessId), started $($cur.StartTimeUtc)) does not match acquired JVM (PID $($script:acquiredJvm.ProcessId), started $($script:acquiredJvm.StartTimeUtc)); refusing to touch replacement client."
    }
}

# Resolve batch list (explicit in targets.json or sorted *.json in specs/<target>) BEFORE acquiring lock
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

function Invoke-StepScript([string]$ScriptFile, [string[]]$ScriptArgs, [switch]$CaptureOutput) {
    if ($hasSessionContext) {
        if (-not (Test-Path -LiteralPath $loggedWrapper -PathType Leaf)) {
            throw "CMA evidence context is active, but logged command wrapper is missing: $loggedWrapper"
        }
        $argJson = ConvertTo-Json -Compress -InputObject @($ScriptArgs)
        Push-Location -LiteralPath $CmaRepo
        try {
            if ($CaptureOutput) {
                $lines = @(& pwsh -NoProfile -File $loggedWrapper -File $ScriptFile -ArgumentListJson $argJson)
                $exitCode = [int]$LASTEXITCODE
                foreach ($line in $lines) { Write-Host $line }
                return [pscustomobject]@{ ExitCode = $exitCode; Output = ($lines -join "`n") }
            }
            & pwsh -NoProfile -File $loggedWrapper -File $ScriptFile -ArgumentListJson $argJson | Out-Host
            return [int]$LASTEXITCODE
        } finally {
            Pop-Location
        }
    }
    if ($CaptureOutput) {
        $lines = @(& pwsh -NoProfile -File $ScriptFile @ScriptArgs)
        $exitCode = [int]$LASTEXITCODE
        foreach ($line in $lines) { Write-Host $line }
        return [pscustomobject]@{ ExitCode = $exitCode; Output = ($lines -join "`n") }
    }
    & pwsh -NoProfile -File $ScriptFile @ScriptArgs | Out-Host
    return [int]$LASTEXITCODE
}

function Stop-OwnedClient([int]$WaitSeconds = 15) {
    $liveBefore = @(Get-TargetInstanceJvmSnapshot)
    if ($null -eq $script:acquiredJvm) {
        if ($liveBefore.Count -eq 0) {
            return [pscustomobject]@{
                ExitCode           = 0
                StillRunning       = $false
                OwnershipViolation = $false
                Reason             = ''
                Succeeded          = $true
            }
        }
        return [pscustomobject]@{
            ExitCode           = -1
            StillRunning       = $true
            OwnershipViolation = $true
            Reason             = "No acquired JVM is bound for '$instance'; refusing to quit unowned JVM(s)."
            Succeeded          = $false
        }
    }

    if ($liveBefore.Count -eq 0) {
        $script:acquiredJvm = $null
        return [pscustomobject]@{
            ExitCode           = 0
            StillRunning       = $false
            OwnershipViolation = $false
            Reason             = ''
            Succeeded          = $true
        }
    }

    $expectedKey = Get-JvmIdentityKey $script:acquiredJvm
    if ($liveBefore.Count -gt 1 -or (Get-JvmIdentityKey $liveBefore[0]) -ne $expectedKey) {
        $obs = ($liveBefore | ForEach-Object { "PID=$($_.ProcessId) start=$($_.StartTimeUtc)" }) -join '; '
        return [pscustomobject]@{
            ExitCode           = -1
            StillRunning       = $true
            OwnershipViolation = $true
            Reason             = "Refusing to quit: running JVM(s) [$obs] do not match acquired JVM (PID=$($script:acquiredJvm.ProcessId) start=$($script:acquiredJvm.StartTimeUtc))."
            Succeeded          = $false
        }
    }

    $quitArgs = @(
        'quit',
        '-InstanceName', $instance,
        '-ExpectedProcessId', [string]$script:acquiredJvm.ProcessId
    )
    if (-not [string]::IsNullOrWhiteSpace($script:acquiredJvm.StartTimeUtc)) {
        $quitArgs += @('-ExpectedProcessStartTimeUtc', [string]$script:acquiredJvm.StartTimeUtc)
    }
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
        $quitArgs += @('-PrismRoot', $PrismRoot)
    }
    $quitRc = Invoke-StepScript (Join-Path (Join-Path $CmaRepo 'scripts') 'cma-instance.ps1') $quitArgs

    $deadline = [DateTime]::UtcNow.AddSeconds($WaitSeconds)
    $liveAfter = @(Get-TargetInstanceJvmSnapshot)
    $acquiredStillRunning = (@($liveAfter | Where-Object { (Get-JvmIdentityKey $_) -eq $expectedKey }).Count -gt 0)
    while ($acquiredStillRunning -and [DateTime]::UtcNow -lt $deadline) {
        Start-Sleep -Seconds 1
        $liveAfter = @(Get-TargetInstanceJvmSnapshot)
        $acquiredStillRunning = (@($liveAfter | Where-Object { (Get-JvmIdentityKey $_) -eq $expectedKey }).Count -gt 0)
    }

    $foreignAfter = @($liveAfter | Where-Object { (Get-JvmIdentityKey $_) -ne $expectedKey })
    if (-not $acquiredStillRunning) {
        $script:acquiredJvm = $null
    }
    if ($foreignAfter.Count -gt 0) {
        $fObs = ($foreignAfter | ForEach-Object { "PID=$($_.ProcessId) start=$($_.StartTimeUtc)" }) -join '; '
        return [pscustomobject]@{
            ExitCode           = $quitRc
            StillRunning       = $true
            OwnershipViolation = $true
            Reason             = "Foreign/replacement JVM appeared during shutdown [$fObs]."
            Succeeded          = $false
        }
    }

    return [pscustomobject]@{
        ExitCode           = $quitRc
        StillRunning       = $acquiredStillRunning
        OwnershipViolation = $false
        Reason             = ''
        Succeeded          = ($quitRc -eq 0 -and -not $acquiredStillRunning)
    }
}

# 1. Atomically reserve the resolved Prism instance BEFORE pre-flight JVM check or any mutation
$instanceLockPath = Get-InstanceReservationLockPath -PrismRootPath $PrismRoot -InstanceDirPath $instanceDirFull
$instanceLockStream = Enter-InstanceReservationLock -LockPath $instanceLockPath

$hadFailure = $false
$teardownFailed = $false

try {
    # Target instance ownership guard (ALWAYS active, even with -AllowMultiClient, while holding lock)
    $targetExisting = @(Get-TargetInstanceJvmSnapshot)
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

    # Create run root only after lock + all pre-flight guards have passed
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

    $clientRunning = $false
    $sinceLaunch = 0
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
            $tplInfo = Resolve-SafeTemplatePaths -PrismRootPath $PrismRoot -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull -WorldName $templateWorld
            $tplPathFull = $tplInfo.TemplateFull

            if ($FreshTemplate) {
                Assert-SafeTemplatePhysicalChain $tplInfo
                if (Test-Path -LiteralPath $tplPathFull) {
                    Remove-Item -LiteralPath $tplPathFull -Recurse -Force
                }
            }

            if (-not (Test-Path -LiteralPath $tplPathFull -PathType Container)) {
                Write-Host "[$Target] Creating template world '$templateWorld'..."
                $newWorldArgs = @($templateWorld, '-Instance', $instance, '-TimeoutSeconds', '900')
                if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
                    $newWorldArgs += @('-PrismRoot', $PrismRoot)
                }
                $nwRes = Invoke-StepScript (Join-Path $CmaRepo 'scripts/cma-new-world.ps1') $newWorldArgs -CaptureOutput
                $rc = $nwRes.ExitCode
                if ($rc -ne 0) {
                    # Failed before or during world setup: never adopt an unconfirmed JVM
                    throw "cma-new-world.ps1 failed for $Target (exit $rc)"
                }
                $nwObj = ConvertFrom-LastJsonLine $nwRes.Output
                $confirmedNewJvm = Get-ConfirmedLaunchIdentity $nwObj
                $syncAfterNew = Sync-AcquiredJvm -ConfirmedLaunchIdentity $confirmedNewJvm
                if ($syncAfterNew.State -in @('replaced', 'ambiguous')) {
                    $script:ownershipViolation = $true
                    $script:ownershipReason = $syncAfterNew.Reason
                    throw $syncAfterNew.Reason
                }
                if ($syncAfterNew.State -eq 'unowned') {
                    Write-Warning "[$Target] cma-new-world.ps1 did not return a confirmed launched JVM identity (reused or unconfirmed client); leaving client unowned."
                }
                $clientRunning = ($syncAfterNew.State -eq 'owned')
                # Re-resolve gameDir in case Prism created 'minecraft' vs '.minecraft' on launch
                $gameDir = Resolve-PrismGameDir $instanceDirFull
                $gameDirFull = [System.IO.Path]::GetFullPath($gameDir).TrimEnd('\', '/')
                $tplInfoAfter = Resolve-SafeTemplatePaths -PrismRootPath $PrismRoot -InstanceDirPath $instanceDirFull -GameDirPath $gameDirFull -WorldName $templateWorld
                if (-not (Test-Path -LiteralPath $tplInfoAfter.TemplateFull -PathType Container)) {
                    throw "Template world '$templateWorld' was not found under expected saves directory '$($tplInfoAfter.SavesDirFull)' after cma-new-world.ps1 completed."
                }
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

            # Verify live JVM ownership before starting the next batch (never adopt unowned/foreign clients)
            $preBatchSync = Sync-AcquiredJvm
            if ($preBatchSync.State -in @('replaced', 'unowned', 'ambiguous')) {
                $script:ownershipViolation = $true
                $script:ownershipReason = $preBatchSync.Reason
                $teardownFailed = $true
                $hadFailure = $true
                throw $preBatchSync.Reason
            }
            if ($clientRunning -and $preBatchSync.State -eq 'none') {
                Write-Warning "[$Target] Owned client exited unexpectedly before $batchSlug; launching fresh."
                $clientRunning = $false
                $sinceLaunch = 0
            } elseif ($preBatchSync.State -eq 'owned') {
                $clientRunning = $true
                if ($FreshClient) {
                    Write-Host "[$Target] FreshClient requested while client is already running; quitting cleanly before $batchSlug..."
                    $stopRes = Stop-OwnedClient
                    if (-not $stopRes.Succeeded) {
                        if ($stopRes.OwnershipViolation) {
                            $script:ownershipViolation = $true
                            $script:ownershipReason = $stopRes.Reason
                        }
                        $teardownFailed = $true
                        $hadFailure = $true
                        throw "Failed to quit target '$Target' client before batch '$batchSlug' (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning), reason=$($stopRes.Reason)); refusing to relaunch."
                    }
                    $clientRunning = $false
                    $sinceLaunch = 0
                } elseif ($RelaunchEvery -gt 0 -and $sinceLaunch -ge $RelaunchEvery) {
                    Write-Host "[$Target] Reached RelaunchEvery=$RelaunchEvery; cycling client cleanly before $batchSlug..."
                    $stopRes = Stop-OwnedClient
                    if (-not $stopRes.Succeeded) {
                        if ($stopRes.OwnershipViolation) {
                            $script:ownershipViolation = $true
                            $script:ownershipReason = $stopRes.Reason
                        }
                        $teardownFailed = $true
                        $hadFailure = $true
                        throw "Failed to quit target '$Target' client before relaunching for '$batchSlug' (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning), reason=$($stopRes.Reason)); refusing to relaunch."
                    }
                    $clientRunning = $false
                    $sinceLaunch = 0
                }
            }

            $batchCanLaunch = (-not $clientRunning) -or [bool]$FreshClient
            $mcArgs = @('-Spec', $specPath, '-Instance', $instance, '-CmaRepo', $CmaRepo, '-WorkDir', $workDir)
            if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
                $mcArgs += @('-PrismRoot', $PrismRoot)
            }
            if (-not $FreshClient) {
                $mcArgs += '-KeepClient'
                if ($clientRunning) { $mcArgs += '-NoLaunch' }
            }
            $mcCmdInfo = $null
            try { $mcCmdInfo = Get-Command -Name $McCheckScript -ErrorAction SilentlyContinue } catch { }
            if ($batchCanLaunch) {
                if ($null -ne $mcCmdInfo -and $mcCmdInfo.Parameters.ContainsKey('NoPreQuit')) {
                    $mcArgs += '-NoPreQuit'
                }
            }
            if ($clientRunning -and $null -ne $script:acquiredJvm -and $null -ne $mcCmdInfo -and $mcCmdInfo.Parameters.ContainsKey('ExpectedProcessId')) {
                $mcArgs += @('-ExpectedProcessId', [string]$script:acquiredJvm.ProcessId)
                if (-not [string]::IsNullOrWhiteSpace($script:acquiredJvm.StartTimeUtc) -and $mcCmdInfo.Parameters.ContainsKey('ExpectedProcessStartTimeUtc')) {
                    $mcArgs += @('-ExpectedProcessStartTimeUtc', [string]$script:acquiredJvm.StartTimeUtc)
                }
            }

            $lastRunPath = Join-Path $workDir 'last-run.json'
            $hadPriorResult = Test-Path -LiteralPath $lastRunPath -PathType Leaf
            $priorResultMtimeUtc = if ($hadPriorResult) { (Get-Item -LiteralPath $lastRunPath).LastWriteTimeUtc } else { [DateTime]::MinValue }

            Write-Host "[$Target] Running batch $batchSlug (NoLaunch=$($clientRunning -and -not $FreshClient))..."
            $batchStartUtc = [DateTime]::UtcNow
            $bStart = Get-Date
            $rc = Invoke-StepScript $McCheckScript $mcArgs
            $bEnd = Get-Date
            $batchEndUtc = [DateTime]::UtcNow

            $missingResult = $false
            $staleResult = $false
            $unreadableResult = $false
            $emptyResult = $false
            $okFalseResult = $false
            $checksCount = 0
            $failedChecksCount = 0
            $resultUpdatedUtc = ''
            $parsedResult = $null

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
                        $parsedResult = $null
                    } else {
                        $rawStarted = ''
                        if ($parsedResult.PSObject.Properties['startedAt'] -and -not [string]::IsNullOrWhiteSpace([string]$parsedResult.startedAt)) {
                            $rawStarted = ConvertTo-IsoUtcString $parsedResult.startedAt
                        } elseif ($parsedResult.PSObject.Properties['startedAtUtc'] -and -not [string]::IsNullOrWhiteSpace([string]$parsedResult.startedAtUtc)) {
                            $rawStarted = ConvertTo-IsoUtcString $parsedResult.startedAtUtc
                        }
                        if (-not [string]::IsNullOrWhiteSpace($rawStarted)) {
                            try {
                                $parsedStartUtc = [DateTimeOffset]::Parse($rawStarted).UtcDateTime
                                if ($parsedStartUtc -lt $batchStartUtc.AddSeconds(-2)) {
                                    $staleResult = $true
                                }
                            } catch { }
                        }

                        # Mirror report_lib.py result-content validation so runner and reporter never disagree
                        $rawChecks = @()
                        if ($parsedResult.PSObject.Properties['checks'] -and $null -ne $parsedResult.checks) {
                            $rawChecks = @($parsedResult.checks)
                        } elseif ($parsedResult.PSObject.Properties['results'] -and $null -ne $parsedResult.results) {
                            $rawChecks = @($parsedResult.results)
                        }
                        $validChecks = @($rawChecks | Where-Object { $null -ne $_ -and $_ -is [System.Management.Automation.PSCustomObject] })
                        $checksCount = $validChecks.Count
                        $failedChecksCount = @($validChecks | Where-Object {
                            $st = ''
                            if ($_.PSObject.Properties['status'] -and $null -ne $_.status) {
                                $st = ([string]$_.status).ToUpperInvariant()
                            } elseif ($_.PSObject.Properties['Status'] -and $null -ne $_.Status) {
                                $st = ([string]$_.Status).ToUpperInvariant()
                            }
                            $st -eq 'FAIL'
                        }).Count
                        if ($checksCount -eq 0) {
                            $emptyResult = $true
                        }
                        if ($parsedResult.PSObject.Properties['ok'] -and $parsedResult.ok -is [bool] -and -not $parsedResult.ok) {
                            $okFalseResult = $true
                        }
                    }
                } catch {
                    $unreadableResult = $true
                    $parsedResult = $null
                }
            }

            # Only acquire a new JVM when the launch helper returned its exact launchedProcess identity (including when a
            # batch ran to completion with exit 1 on a failed test assertion), or transfer ownership when a batch
            # performed a confirmed restart carrying a complete predecessor matching the owned PID + start time.
            # Failed launches (exit != 0/1 or launched=false), reused clients, or unconfirmed clients remain unowned.
            $confirmedBatchJvm = $null
            $allowRestartTransfer = $false
            if (($rc -eq 0 -or $rc -eq 1) -and -not $missingResult -and -not $staleResult -and -not $unreadableResult -and $null -ne $parsedResult) {
                if ($batchCanLaunch -and $null -eq $script:acquiredJvm) {
                    $confirmedBatchJvm = Get-ConfirmedLaunchIdentity $parsedResult
                } elseif ($null -ne $script:acquiredJvm -and $parsedResult.PSObject.Properties['restarted'] -and [bool]$parsedResult.restarted) {
                    $prevMatches = $false
                    if ($parsedResult.PSObject.Properties['previousProcess'] -and $null -ne $parsedResult.previousProcess) {
                        $pp = $parsedResult.previousProcess
                        $ppPid = if ($pp.PSObject.Properties['processId']) { [int]$pp.processId } else { 0 }
                        $ppStart = if ($pp.PSObject.Properties['startTimeUtc']) { ConvertTo-IsoUtcString $pp.startTimeUtc } else { '' }
                        if ($ppPid -gt 0 -and -not [string]::IsNullOrWhiteSpace($ppStart)) {
                            $prevMatches = ("$ppPid|$ppStart" -eq (Get-JvmIdentityKey $script:acquiredJvm))
                        }
                    }
                    if ($prevMatches) {
                        $confirmedBatchJvm = Get-ConfirmedLaunchIdentity $parsedResult
                        if ($null -ne $confirmedBatchJvm) {
                            $allowRestartTransfer = $true
                        }
                    }
                }
            }
            $postBatchSync = Sync-AcquiredJvm -ConfirmedLaunchIdentity $confirmedBatchJvm -AllowRestartTransfer:$allowRestartTransfer
            if ($postBatchSync.State -in @('replaced', 'ambiguous')) {
                $script:ownershipViolation = $true
                $script:ownershipReason = $postBatchSync.Reason
                $teardownFailed = $true
                $hadFailure = $true
            } elseif ($postBatchSync.State -eq 'unowned') {
                Write-Warning "[$Target] Batch $batchSlug left a live JVM without a confirmed launch identity; leaving client unowned."
            }
            $clientRunning = ($postBatchSync.State -eq 'owned')
            $sinceLaunch++

            if ($rc -ne 0 -or $missingResult -or $staleResult -or $unreadableResult -or $emptyResult -or $failedChecksCount -gt 0 -or $okFalseResult) {
                $hadFailure = $true
            }

            $entry = [ordered]@{
                batch             = $batchSlug
                spec              = $specPath
                workDir           = $workDir
                startedAtUtc      = $batchStartUtc.ToString('o')
                finishedAtUtc     = $batchEndUtc.ToString('o')
                exitCode          = $rc
                durationSec       = [math]::Round(($bEnd - $bStart).TotalSeconds, 1)
                clientAliveAfter  = $clientRunning
                missingResult     = $missingResult
                staleResult       = $staleResult
                unreadableResult  = $unreadableResult
                emptyResult       = $emptyResult
                okFalseResult     = $okFalseResult
                checksCount       = $checksCount
                failedChecksCount = $failedChecksCount
                resultUpdatedUtc  = $resultUpdatedUtc
            }
            $prevByBatch[$batchSlug] = $entry
            Write-Host "[$Target] Batch $batchSlug finished (exit=$rc, checks=$checksCount, failed=$failedChecksCount, missing=$missingResult, stale=$staleResult, unreadable=$unreadableResult, empty=$emptyResult, $($entry.durationSec)s)"

            if ($script:ownershipViolation) {
                throw $script:ownershipReason
            }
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

        # 6. Only quit the client if THIS run owns its exact acquired JVM identity (PID + startTimeUtc)
        if ($null -ne $script:acquiredJvm -and -not $script:ownershipViolation) {
            $liveTeardown = @(Get-TargetInstanceJvmSnapshot)
            if ($liveTeardown.Count -gt 0) {
                Write-Host "[$Target] Quitting owned Minecraft client (PID=$($script:acquiredJvm.ProcessId)) cleanly..."
                $stopRes = Stop-OwnedClient
                if (Test-Path -LiteralPath $logSrc) {
                    Copy-Item -LiteralPath $logSrc -Destination (Join-Path $runRoot 'latest.log') -Force
                }
                if (-not $stopRes.Succeeded) {
                    $teardownFailed = $true
                    if ($stopRes.OwnershipViolation) {
                        $script:ownershipViolation = $true
                        if ([string]::IsNullOrWhiteSpace($runError)) { $runError = $stopRes.Reason }
                    }
                    Write-Warning "[$Target] Teardown quit failed (exit=$($stopRes.ExitCode), stillRunning=$($stopRes.StillRunning), reason=$($stopRes.Reason)); investigate before next run."
                }
            } else {
                $script:acquiredJvm = $null
            }
        } elseif ($script:ownershipViolation) {
            $teardownFailed = $true
            if ([string]::IsNullOrWhiteSpace($runError)) { $runError = $script:ownershipReason }
            Write-Warning "[$Target] Skipping client quit due to ownership violation: $($script:ownershipReason)"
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
}
finally {
    Exit-InstanceReservationLock -LockStream $instanceLockStream -LockPath $instanceLockPath
}

if ($hadFailure -or $teardownFailed) {
    exit 1
}
