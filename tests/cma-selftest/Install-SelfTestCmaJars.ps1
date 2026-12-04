<#
.SYNOPSIS
    Installs freshly built CMA complete JARs into CMA* Prism test instances.
.DESCRIPTION
    Reads targets.json (or targets.template.json), verifies every target instance name
    begins with 'CMA', resolves each target's built complete JAR dynamically (handling
    explicit cmaJar overrides, Git-stamped builds via cma-edition-build.ps1 -List and
    CmaBuildVersion.Common.ps1, and wildcard fallbacks while excluding -slim/-sources),
    then installs it using scripts/cma-instance.ps1 install-mod.
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory = $true)]
    [string]$Config,
    [string[]]$Targets = @(),
    [string]$PrismRoot = '',
    [switch]$DryRun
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

function Select-NewestCompleteJar {
    param(
        [string]$Directory,
        [string]$Pattern,
        [string[]]$ExcludePatterns = @()
    )
    if ([string]::IsNullOrWhiteSpace($Directory) -or -not (Test-Path -LiteralPath $Directory -PathType Container)) {
        return ''
    }
    $matches = @(Get-ChildItem -LiteralPath $Directory -Filter $Pattern -File -ErrorAction SilentlyContinue |
        Where-Object {
            if (-not (Test-IsCompleteCmaJar $_.FullName)) { return $false }
            foreach ($ex in $ExcludePatterns) {
                if ($_.Name -like $ex) { return $false }
            }
            return $true
        } |
        Sort-Object LastWriteTimeUtc -Descending)
    if ($matches.Count -gt 0) {
        return $matches[0].FullName
    }
    return ''
}

function Get-RootForgeMetadata {
    $meta = @{ BaseVersion = ''; StampedVersion = ''; MinecraftVersion = '1.18.2' }
    $propsPath = Join-Path $repoRoot 'gradle.properties'
    if (Test-Path -LiteralPath $propsPath -PathType Leaf) {
        foreach ($line in Get-Content -LiteralPath $propsPath) {
            if ($line -match '^\s*mod_version\s*=\s*(.+?)\s*$') { $meta.BaseVersion = $Matches[1].Trim() }
            elseif ($line -match '^\s*minecraft_version\s*=\s*(.+?)\s*$') { $meta.MinecraftVersion = $Matches[1].Trim() }
        }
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

    # 1. Explicit non-wildcard cmaJar override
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
            return [pscustomobject]@{ Path = (Resolve-Path -LiteralPath $explicitPath).Path; Hint = $expectedHint }
        }
        return [pscustomobject]@{ Path = $null; Hint = "$explicitPath (explicit cmaJar override missing)" }
    }

    # 2. Dynamic resolution for Root Forge (1.18.2)
    if ($isRootForge) {
        $libsDir = Join-Path $repoRoot 'build/libs'
        $rootMc = if ($mc) { $mc } else { $rootMeta.MinecraftVersion }
        $candidates = @()
        if ($rootMeta.StampedVersion) {
            $candidates += (Join-Path $libsDir "CodexMinecraftAugment-forge-$rootMc-$($rootMeta.StampedVersion).jar")
            $candidates += (Join-Path $libsDir "CodexMinecraftAugment-$($rootMeta.StampedVersion).jar")
        }
        if ($rootMeta.BaseVersion) {
            $candidates += (Join-Path $libsDir "CodexMinecraftAugment-forge-$rootMc-$($rootMeta.BaseVersion).jar")
            $candidates += (Join-Path $libsDir "CodexMinecraftAugment-$($rootMeta.BaseVersion).jar")
        }
        if ($candidates.Count -gt 0) { $expectedHint = $candidates[0] }
        foreach ($cand in ($candidates | Select-Object -Unique)) {
            if ((Test-Path -LiteralPath $cand -PathType Leaf) -and (Test-IsCompleteCmaJar $cand)) {
                return [pscustomobject]@{ Path = (Resolve-Path -LiteralPath $cand).Path; Hint = $expectedHint }
            }
        }
        $found = Select-NewestCompleteJar -Directory $libsDir -Pattern "CodexMinecraftAugment-forge-$rootMc-*.jar"
        if (-not $found) {
            $found = Select-NewestCompleteJar -Directory $libsDir -Pattern 'CodexMinecraftAugment-*.jar' -ExcludePatterns @('*-fabric-*', '*-neoforge-*')
        }
        if ($found) {
            return [pscustomobject]@{ Path = $found; Hint = $expectedHint }
        }
    } else {
        # 3. Dynamic resolution for Edition targets (exact stamped path via cma-edition-build.ps1 -List first)
        $edKey = "$mc|$loader"
        $edEntry = if ($editionIndex.ContainsKey($edKey)) { $editionIndex[$edKey] } else { $null }
        if ($null -ne $edEntry) {
            $expectedHint = [string]$edEntry.outputPath
            if ($edEntry.jarExists -and (Test-Path -LiteralPath ([string]$edEntry.jarPath) -PathType Leaf) -and (Test-IsCompleteCmaJar ([string]$edEntry.jarPath))) {
                return [pscustomobject]@{ Path = (Resolve-Path -LiteralPath ([string]$edEntry.jarPath)).Path; Hint = $expectedHint }
            }
        }
        $edOutDir = Join-Path $repoRoot "build/editions/$mc"
        $found = Select-NewestCompleteJar -Directory $edOutDir -Pattern "CodexMinecraftAugment-$loader-$mc-*.jar"
        if ($found) {
            return [pscustomobject]@{ Path = $found; Hint = $expectedHint }
        }
        if ($null -ne $edEntry -and -not [string]::IsNullOrWhiteSpace([string]$edEntry.libsPath)) {
            $edLibsDir = Split-Path -Parent ([string]$edEntry.libsPath)
            $found = Select-NewestCompleteJar -Directory $edLibsDir -Pattern "CodexMinecraftAugment-$loader-$mc-*.jar"
            if ($found) {
                return [pscustomobject]@{ Path = $found; Hint = $expectedHint }
            }
        }
    }

    # 4. Wildcard cmaJar fallback (if a custom wildcard path was configured)
    if ($hasWildcard) {
        $patternFull = if ([System.IO.Path]::IsPathRooted($expandedJar)) {
            $expandedJar
        } else {
            Join-Path $repoRoot $expandedJar
        }
        $patDir = Split-Path -Parent $patternFull
        $patLeaf = Split-Path -Leaf $patternFull
        $exclude = if ($isRootForge) { @('*-fabric-*', '*-neoforge-*') } else { @() }
        $found = Select-NewestCompleteJar -Directory $patDir -Pattern $patLeaf -ExcludePatterns $exclude
        if ($found) {
            return [pscustomobject]@{ Path = $found; Hint = $expectedHint }
        }
    }

    return [pscustomobject]@{ Path = ''; Hint = $expectedHint }
}

$cfg = Get-Content -LiteralPath $Config -Raw | ConvertFrom-Json
$filter = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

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
        Write-Warning "[$tid] Built CMA JAR missing, skipping: $($resolved.Hint)"
        continue
    }
    if (-not (Test-IsCompleteCmaJar $jar)) {
        throw "Refusing to install slim/sources/javadoc JAR: $jar"
    }
    if ($DryRun) {
        Write-Host "[$tid] DRY-RUN install $jar -> '$inst'"
        continue
    }
    Write-Host "[$tid] Installing $(Split-Path -Leaf $jar) -> '$inst'..."
    $argsList = @('install-mod', '-InstanceName', $inst, '-Jar', $jar, '-Match', 'CodexMinecraftAugment-*.jar')
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $argsList += @('-PrismRoot', $PrismRoot) }
    & pwsh -NoProfile -File $cmaInstance @argsList | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "[$tid] cma-instance.ps1 install-mod failed (exit $LASTEXITCODE)"
    }
}
Write-Host "Install-SelfTestCmaJars complete."
