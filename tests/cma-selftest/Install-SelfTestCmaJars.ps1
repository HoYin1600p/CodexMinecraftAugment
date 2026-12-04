<#
.SYNOPSIS
    Installs freshly built CMA complete JARs into CMA* Prism test instances.
.DESCRIPTION
    Reads targets.json (or targets.template.json), verifies every target instance name
    begins with 'CMA', resolves each target's built complete JAR dynamically (strict
    explicit non-wildcard cmaJar overrides, exact current-HEAD Git-stamped builds first
    via CmaBuildVersion.Common.ps1 / cma-edition-build.ps1 -List, then newest complete
    JAR fallback ranked by LastWriteTimeUtc across both stamped and unstamped naming
    schemes while excluding -slim/-sources/-javadoc), logs the selected artifact and
    SHA-256 for every target, and installs it using scripts/cma-instance.ps1 install-mod.
    Exits 1 if any requested target JAR is missing unless -AllowMissing is specified.
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory = $true)]
    [string]$Config,
    [string[]]$Targets = @(),
    [string]$PrismRoot = '',
    [switch]$DryRun,
    [switch]$AllowMissing
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$cmaInstance = Join-Path $repoRoot 'scripts/cma-instance.ps1'
$editionBuildScript = Join-Path $repoRoot 'scripts/cma-edition-build.ps1'
$versionCommonScript = Join-Path $repoRoot 'scripts/CmaBuildVersion.Common.ps1'

if (Test-Path -LiteralPath $versionCommonScript -PathType Leaf) {
    . $versionCommonScript
}

function Expand-PathVars([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return '' }
    $out = [regex]::Replace($Value, '\$\{env:([A-Za-z_][A-Za-z0-9_]*)\}', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    return [Environment]::ExpandEnvironmentVariables($out)
}

function Test-IsCompleteCmaJar([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    $leaf = Split-Path -Leaf $Path
    if ($leaf -notlike '*.jar') { return $false }
    if ($leaf -like '*-slim.jar' -or $leaf -like '*-sources.jar' -or $leaf -like '*-javadoc.jar') {
        return $false
    }
    return $true
}

function Get-CmaJarStamp([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return 'none' }
    $leaf = Split-Path -Leaf $Path
    if ($leaf -match '[+\.](\d+\.[0-9a-fA-F]{7,})\.jar$') {
        return $Matches[1]
    }
    return 'unstamped'
}

function Get-CmaJarSha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Select-NewestCompleteJarFromSpecs {
    param(
        [hashtable[]]$SearchSpecs = @()
    )
    $byPath = @{}
    foreach ($spec in $SearchSpecs) {
        $dir = [string]$spec.Directory
        $pattern = [string]$spec.Pattern
        $excludePatterns = if ($spec.ContainsKey('ExcludePatterns') -and $null -ne $spec.ExcludePatterns) { @($spec.ExcludePatterns) } else { @() }
        $rootMcFilter = if ($spec.ContainsKey('RootMcFilter')) { [string]$spec.RootMcFilter } else { '' }
        $priority = if ($spec.ContainsKey('Priority')) { [int]$spec.Priority } else { 0 }
        if ([string]::IsNullOrWhiteSpace($dir) -or -not (Test-Path -LiteralPath $dir -PathType Container)) {
            continue
        }
        $items = @(Get-ChildItem -LiteralPath $dir -Filter $pattern -File -ErrorAction SilentlyContinue)
        foreach ($item in $items) {
            if (-not (Test-IsCompleteCmaJar $item.FullName)) { continue }
            $excluded = $false
            foreach ($ex in $excludePatterns) {
                if ($item.Name -like $ex) {
                    $excluded = $true
                    break
                }
            }
            if ($excluded) { continue }
            if (-not [string]::IsNullOrWhiteSpace($rootMcFilter)) {
                if ($item.Name -match '^CodexMinecraftAugment-forge-([^-]+)-' -and $Matches[1] -ne $rootMcFilter) {
                    continue
                }
            }
            $key = $item.FullName.ToLowerInvariant()
            if (-not $byPath.ContainsKey($key)) {
                $byPath[$key] = [pscustomobject]@{ Item = $item; Priority = $priority }
            } elseif ($priority -gt $byPath[$key].Priority) {
                $byPath[$key].Priority = $priority
            }
        }
    }
    if ($byPath.Count -eq 0) {
        return $null
    }
    $ranked = @($byPath.Values | Sort-Object `
        @{ Expression = { $_.Item.LastWriteTimeUtc }; Descending = $true }, `
        @{ Expression = { if ((Get-CmaJarStamp $_.Item.FullName) -ne 'unstamped') { 1 } else { 0 } }; Descending = $true }, `
        @{ Expression = { $_.Priority }; Descending = $true }, `
        @{ Expression = { $_.Item.Name }; Descending = $true })
    return $ranked[0].Item
}

function Get-RootForgeMetadata {
    $meta = @{ BaseVersion = ''; GitStamp = ''; StampedVersion = ''; MinecraftVersion = '1.18.2' }
    $propsPath = Join-Path $repoRoot 'gradle.properties'
    if (Test-Path -LiteralPath $propsPath -PathType Leaf) {
        foreach ($line in Get-Content -LiteralPath $propsPath) {
            if ($line -match '^\s*mod_version\s*=\s*(.+?)\s*$') { $meta.BaseVersion = $Matches[1].Trim() }
            elseif ($line -match '^\s*minecraft_version\s*=\s*(.+?)\s*$') { $meta.MinecraftVersion = $Matches[1].Trim() }
        }
    }
    if (Get-Command Get-CmaGitStamp -ErrorAction SilentlyContinue) {
        $meta.GitStamp = Get-CmaGitStamp -RepositoryRoot $repoRoot
    }
    if (-not [string]::IsNullOrWhiteSpace($meta.BaseVersion)) {
        if (Get-Command Format-CmaModVersion -ErrorAction SilentlyContinue) {
            $meta.StampedVersion = Format-CmaModVersion -BaseVersion $meta.BaseVersion -RepositoryRoot $repoRoot
        } else {
            $meta.StampedVersion = $meta.BaseVersion
        }
    }
    return $meta
}

function Get-EditionJarIndex {
    $index = @{}
    if (-not (Test-Path -LiteralPath $editionBuildScript -PathType Leaf)) {
        return $index
    }
    try {
        $jsonText = (& pwsh -NoProfile -NonInteractive -File $editionBuildScript -List -RepositoryRoot $repoRoot | Out-String)
        if ($LASTEXITCODE -eq 0 -and -not [string]::IsNullOrWhiteSpace($jsonText)) {
            $items = $jsonText | ConvertFrom-Json
            foreach ($item in @($items)) {
                $key = "$($item.minecraftVersion)|$($item.loader)"
                $index[$key] = $item
            }
        }
    } catch {
        Write-Warning "Failed to query cma-edition-build.ps1 -List; falling back to directory scan: $($_.Exception.Message)"
    }
    return $index
}

$rootMeta = Get-RootForgeMetadata
$editionIndex = Get-EditionJarIndex

function Resolve-TargetCmaJar {
    param(
        [string]$TargetId,
        $TargetObj
    )

    $mc = if ($TargetObj.PSObject.Properties['mc']) { [string]$TargetObj.mc } else { '' }
    $loader = if ($TargetObj.PSObject.Properties['loader']) { [string]$TargetObj.loader } else { '' }
    $isRootForge = ($TargetObj.PSObject.Properties['rootForge'] -and [bool]$TargetObj.rootForge)
    $rawJar = if ($TargetObj.PSObject.Properties['cmaJar']) { [string]$TargetObj.cmaJar } else { '' }
    $expandedJar = Expand-PathVars $rawJar
    $hasWildcard = (-not [string]::IsNullOrWhiteSpace($expandedJar)) -and ($expandedJar.Contains('*') -or $expandedJar.Contains('?'))
    $expectedHint = $expandedJar
    $expectedStamp = $rootMeta.GitStamp

    # 1. Explicit non-wildcard cmaJar override (strict: never falls back if missing)
    if (-not [string]::IsNullOrWhiteSpace($expandedJar) -and -not $hasWildcard) {
        $explicitPath = if ([System.IO.Path]::IsPathRooted($expandedJar)) {
            $expandedJar
        } else {
            Join-Path $repoRoot $expandedJar
        }
        $expectedHint = $explicitPath
        if (Test-Path -LiteralPath $explicitPath -PathType Leaf) {
            if (-not (Test-IsCompleteCmaJar $explicitPath)) {
                throw "Refusing to install slim/sources/javadoc JAR: $explicitPath"
            }
            return [pscustomobject]@{
                Path          = (Resolve-Path -LiteralPath $explicitPath).Path
                Hint          = $expectedHint
                Mode          = 'explicit'
                ExpectedStamp = ''
                IsFallback    = $false
                ExplicitError = ''
            }
        }
        return [pscustomobject]@{
            Path          = ''
            Hint          = "$explicitPath (explicit cmaJar override missing)"
            Mode          = 'explicit-missing'
            ExpectedStamp = ''
            IsFallback    = $false
            ExplicitError = "Explicit cmaJar override missing on disk: $explicitPath"
        }
    }

    $wildcardSpec = $null
    if ($hasWildcard) {
        $patternFull = if ([System.IO.Path]::IsPathRooted($expandedJar)) {
            $expandedJar
        } else {
            Join-Path $repoRoot $expandedJar
        }
        $wildcardSpec = @{
            Directory       = (Split-Path -Parent $patternFull)
            Pattern         = (Split-Path -Leaf $patternFull)
            ExcludePatterns = if ($isRootForge) { @('*-fabric-*', '*-neoforge-*') } else { @() }
            RootMcFilter    = if ($isRootForge) { if ($mc) { $mc } else { $rootMeta.MinecraftVersion } } else { '' }
        }
    }

    # 2. Dynamic resolution for Root Forge (1.18.2)
    if ($isRootForge) {
        $libsDir = Join-Path $repoRoot 'build/libs'
        $rootMc = if ($mc) { $mc } else { $rootMeta.MinecraftVersion }
        $exactCandidates = @()
        if (-not [string]::IsNullOrWhiteSpace($rootMeta.GitStamp) -and -not [string]::IsNullOrWhiteSpace($rootMeta.StampedVersion)) {
            $exactCandidates += (Join-Path $libsDir "CodexMinecraftAugment-forge-$rootMc-$($rootMeta.StampedVersion).jar")
            $exactCandidates += (Join-Path $libsDir "CodexMinecraftAugment-$($rootMeta.StampedVersion).jar")
        }
        if ($exactCandidates.Count -gt 0) {
            $expectedHint = $exactCandidates[0]
            foreach ($cand in ($exactCandidates | Select-Object -Unique)) {
                if ((Test-Path -LiteralPath $cand -PathType Leaf) -and (Test-IsCompleteCmaJar $cand)) {
                    return [pscustomobject]@{
                        Path          = (Resolve-Path -LiteralPath $cand).Path
                        Hint          = $expectedHint
                        Mode          = 'exact-head'
                        ExpectedStamp = $expectedStamp
                        IsFallback    = $false
                        ExplicitError = ''
                    }
                }
            }
        }

        # Fallback/compatibility mode: rank ALL eligible complete JARs across BOTH stamped and unstamped naming schemes by LastWriteTimeUtc
        $searchSpecs = @(
            @{
                Directory       = $libsDir
                Pattern         = "CodexMinecraftAugment-forge-$rootMc-*.jar"
                ExcludePatterns = @()
                RootMcFilter    = $rootMc
            },
            @{
                Directory       = $libsDir
                Pattern         = 'CodexMinecraftAugment-*.jar'
                ExcludePatterns = @('*-fabric-*', '*-neoforge-*')
                RootMcFilter    = $rootMc
            }
        )
        if ($null -ne $wildcardSpec) {
            $searchSpecs += $wildcardSpec
        }
        $fallbackItem = Select-NewestCompleteJarFromSpecs -SearchSpecs $searchSpecs
        if ($null -ne $fallbackItem) {
            return [pscustomobject]@{
                Path          = $fallbackItem.FullName
                Hint          = $expectedHint
                Mode          = 'fallback'
                ExpectedStamp = $expectedStamp
                IsFallback    = $true
                ExplicitError = ''
            }
        }
    } else {
        # 3. Dynamic resolution for Edition targets (exact current-HEAD stamped path via cma-edition-build.ps1 -List first)
        $edKey = "$mc|$loader"
        $edEntry = if ($editionIndex.ContainsKey($edKey)) { $editionIndex[$edKey] } else { $null }
        if ($null -ne $edEntry) {
            $expectedHint = [string]$edEntry.outputPath
            if ($edEntry.jarExists -and (Test-Path -LiteralPath ([string]$edEntry.jarPath) -PathType Leaf) -and (Test-IsCompleteCmaJar ([string]$edEntry.jarPath))) {
                $exactMode = if (-not [string]::IsNullOrWhiteSpace($expectedStamp)) { 'exact-head' } else { 'exact' }
                return [pscustomobject]@{
                    Path          = (Resolve-Path -LiteralPath ([string]$edEntry.jarPath)).Path
                    Hint          = $expectedHint
                    Mode          = $exactMode
                    ExpectedStamp = $expectedStamp
                    IsFallback    = $false
                    ExplicitError = ''
                }
            }
        }

        # Fallback/compatibility mode: rank ALL eligible complete JARs across BOTH stamped and unstamped naming schemes by LastWriteTimeUtc
        $searchSpecs = @(
            @{
                Directory       = (Join-Path $repoRoot "build/editions/$mc")
                Pattern         = "CodexMinecraftAugment-$loader-$mc-*.jar"
                ExcludePatterns = @()
                RootMcFilter    = ''
                Priority        = 2
            }
        )
        if ($null -ne $edEntry -and -not [string]::IsNullOrWhiteSpace([string]$edEntry.libsPath)) {
            $searchSpecs += @{
                Directory       = (Split-Path -Parent ([string]$edEntry.libsPath))
                Pattern         = "CodexMinecraftAugment-$loader-$mc-*.jar"
                ExcludePatterns = @()
                RootMcFilter    = ''
                Priority        = 1
            }
        }
        if ($null -ne $wildcardSpec) {
            $searchSpecs += $wildcardSpec
        }
        $fallbackItem = Select-NewestCompleteJarFromSpecs -SearchSpecs $searchSpecs
        if ($null -ne $fallbackItem) {
            return [pscustomobject]@{
                Path          = $fallbackItem.FullName
                Hint          = $expectedHint
                Mode          = 'fallback'
                ExpectedStamp = $expectedStamp
                IsFallback    = $true
                ExplicitError = ''
            }
        }
    }

    return [pscustomobject]@{
        Path          = ''
        Hint          = $expectedHint
        Mode          = 'missing'
        ExpectedStamp = $expectedStamp
        IsFallback    = $false
        ExplicitError = ''
    }
}

$cfg = Get-Content -LiteralPath $Config -Raw | ConvertFrom-Json
$filter = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

if ($filter.Count -gt 0) {
    $knownTargets = @($cfg.targets.PSObject.Properties.Name)
    $unknownTargets = @($filter | Where-Object { $knownTargets -notcontains $_ })
    if ($unknownTargets.Count -gt 0) {
        throw "Unknown target(s) specified in -Targets: $($unknownTargets -join ', ')"
    }
}

$selectedCount = 0
$installedCount = 0
$fallbackCount = 0
$missingTargets = @()

foreach ($prop in $cfg.targets.PSObject.Properties) {
    $tid = $prop.Name
    if ($filter.Count -gt 0 -and ($filter -notcontains $tid)) { continue }
    $t = $prop.Value
    $inst = [string]$t.instance
    if ($inst -notlike 'CMA*') {
        throw "Refusing to modify non-CMA instance '$inst' for target '$tid'."
    }
    $resolved = Resolve-TargetCmaJar -TargetId $tid -TargetObj $t
    $jar = $resolved.Path
    if ([string]::IsNullOrWhiteSpace($jar) -or -not (Test-Path -LiteralPath $jar -PathType Leaf)) {
        if (-not [string]::IsNullOrWhiteSpace($resolved.ExplicitError)) {
            Write-Warning "[$tid] $($resolved.ExplicitError)"
        } else {
            Write-Warning "[$tid] Built CMA JAR missing: $($resolved.Hint)"
        }
        $missingTargets += [pscustomobject]@{
            Target        = $tid
            Hint          = $resolved.Hint
            ExplicitError = $resolved.ExplicitError
        }
        continue
    }
    if (-not (Test-IsCompleteCmaJar $jar)) {
        throw "Refusing to install slim/sources/javadoc JAR: $jar"
    }

    $jarLeaf = Split-Path -Leaf $jar
    $jarStamp = Get-CmaJarStamp $jar
    $sha256 = Get-CmaJarSha256 $jar
    $mtimeUtc = (Get-Item -LiteralPath $jar).LastWriteTimeUtc.ToString('o')

    if ($resolved.IsFallback) {
        $fallbackCount++
        $expectedDesc = if (-not [string]::IsNullOrWhiteSpace($resolved.ExpectedStamp)) {
            "HEAD stamp $($resolved.ExpectedStamp)"
        } else {
            'exact expected build'
        }
        Write-Warning "[$tid] Exact $expectedDesc not found ($($resolved.Hint)); using fallback artifact '$jarLeaf' (stamp=$jarStamp, sha256=$sha256, mtime=$mtimeUtc)."
    }

    $selectedCount++
    if ($DryRun) {
        Write-Host "[$tid] DRY-RUN install $jar -> '$inst' [mode=$($resolved.Mode), stamp=$jarStamp, sha256=$sha256]"
        continue
    }
    Write-Host "[$tid] Installing $jarLeaf ($jar) -> '$inst' [mode=$($resolved.Mode), stamp=$jarStamp, sha256=$sha256]..."
    $argsList = @('install-mod', '-InstanceName', $inst, '-Jar', $jar, '-Match', 'CodexMinecraftAugment-*.jar')
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $argsList += @('-PrismRoot', $PrismRoot) }
    & pwsh -NoProfile -File $cmaInstance @argsList | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "[$tid] cma-instance.ps1 install-mod failed (exit $LASTEXITCODE)"
    }
    $installedCount++
}

Write-Host "Install-SelfTestCmaJars summary: selected=$selectedCount, installed=$installedCount, fallback=$fallbackCount, missing=$($missingTargets.Count)."
if ($missingTargets.Count -gt 0) {
    $missingList = ($missingTargets | ForEach-Object { "$($_.Target): $($_.Hint)" }) -join '; '
    if ($AllowMissing) {
        Write-Warning "Allowing $($missingTargets.Count) missing target(s) because -AllowMissing was specified: $missingList"
    } else {
        Write-Warning "Missing required CMA JAR(s) for $($missingTargets.Count) target(s) (pass -AllowMissing to permit partial installs): $missingList"
        exit 1
    }
}
Write-Host "Install-SelfTestCmaJars complete."
