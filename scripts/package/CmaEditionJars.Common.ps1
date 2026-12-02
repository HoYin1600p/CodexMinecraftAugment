Set-StrictMode -Version Latest

# Edition-aware CMA jar selection, shared by Install-CmaJar.ps1, Update-CmaPackage.ps1, cma-instance.ps1 and
# Publish-CmaEditionJars.ps1.
#
# updates/manifest.json keeps `mod` (the Forge 1.18.2 jar, backward compatible) and adds `mod.editions`: one entry per
# (minecraftVersion, loader) with its own jarPath/sha256/requires. A Prism instance is matched on the exact Minecraft
# version and the loader read from its mmc-pack.json.

. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

$script:CmaLoaderNames = @('forge', 'neoforge', 'fabric')
$script:CmaLoaderUidMap = @{
    'net.minecraftforge'         = 'forge'
    'net.neoforged'              = 'neoforge'
    'net.fabricmc.fabric-loader' = 'fabric'
    'org.quiltmc.quilt-loader'   = 'quilt'
}

# --- loader / instance ------------------------------------------------------------------------------------------

# Loader name (forge, neoforge, fabric, quilt) of a Prism component uid or of a name already in that form; '' if unknown.
function ConvertTo-CmaLoaderName {
    param([AllowEmptyString()][string]$Loader)
    if ([string]::IsNullOrWhiteSpace($Loader)) { return '' }
    $value = $Loader.Trim().ToLowerInvariant()
    if ($script:CmaLoaderUidMap.ContainsKey($value)) { return [string]$script:CmaLoaderUidMap[$value] }
    if ($value -in @('forge', 'neoforge', 'fabric', 'quilt')) { return $value }
    return ''
}

# Minecraft version + loader of a Prism instance. Accepts the record printed by `prism-codex.ps1 resolve|list`
# (minecraftVersion / loader / loaderVersion) and falls back to the instance's own mmc-pack.json (the parent of the
# game root, or instancePath) when the record lacks them.
function Get-CmaInstanceTarget {
    param([Parameter(Mandatory = $true)]$Instance)
    function Get-Prop($Object, [string]$Name) {
        $property = $Object.PSObject.Properties[$Name]
        if ($null -eq $property -or $null -eq $property.Value) { return '' }
        return [string]$property.Value
    }
    $minecraft = Get-Prop $Instance 'minecraftVersion'
    $loaderUid = Get-Prop $Instance 'loader'
    $loaderVersion = Get-Prop $Instance 'loaderVersion'
    if ([string]::IsNullOrWhiteSpace($minecraft) -or [string]::IsNullOrWhiteSpace($loaderUid)) {
        $candidates = @()
        $instancePath = Get-Prop $Instance 'instancePath'
        if ($instancePath) { $candidates += $instancePath }
        $gameRoot = Get-Prop $Instance 'gameRoot'
        if ($gameRoot) { $candidates += (Split-Path -Parent ($gameRoot.TrimEnd('\', '/'))) }
        foreach ($directory in $candidates) {
            $packPath = Join-Path $directory 'mmc-pack.json'
            if (-not (Test-Path -LiteralPath $packPath -PathType Leaf)) { continue }
            try {
                $components = @((Get-Content -LiteralPath $packPath -Raw | ConvertFrom-Json).components)
                $mc = $components | Where-Object uid -eq 'net.minecraft' | Select-Object -First 1
                $ld = $components | Where-Object { $script:CmaLoaderUidMap.ContainsKey([string]$_.uid) } | Select-Object -First 1
                if ([string]::IsNullOrWhiteSpace($minecraft) -and $null -ne $mc) { $minecraft = [string]$mc.version }
                if ([string]::IsNullOrWhiteSpace($loaderUid) -and $null -ne $ld) { $loaderUid = [string]$ld.uid; $loaderVersion = [string]$ld.version }
            } catch { }
            break
        }
    }
    return [pscustomobject]@{
        minecraftVersion = $minecraft
        loader           = (ConvertTo-CmaLoaderName $loaderUid)
        loaderUid        = $loaderUid
        loaderVersion    = $loaderVersion
    }
}

# Resolves a Prism instance by name or folder id through prism-codex.ps1 and returns { instance, target }.
function Resolve-CmaPrismInstanceTarget {
    param([Parameter(Mandatory = $true)][string]$InstanceName, [string]$PrismRoot = '', [string]$ResolveScript = '')
    if ([string]::IsNullOrWhiteSpace($ResolveScript)) { $ResolveScript = Join-Path (Join-Path $PSScriptRoot '..') 'prism-codex.ps1' }
    $arguments = @{ Instance = $InstanceName }
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $arguments.PrismRoot = $PrismRoot }
    $instance = ((& $ResolveScript resolve @arguments) | ConvertFrom-Json).instance
    return [pscustomobject]@{ instance = $instance; target = (Get-CmaInstanceTarget -Instance $instance) }
}

# --- manifest editions ------------------------------------------------------------------------------------------

function Get-CmaOptionalText {
    param($Object, [string]$Name)
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property -or $null -eq $property.Value) { return '' }
    return [string]$property.Value
}

# Normalized edition entries of a manifest. A manifest without `mod.editions` (older package) yields the single
# Forge 1.18.2 entry described by mod.jarPath / mod.sha256, which is all such a package ever shipped.
function Get-CmaManifestEditions {
    param([Parameter(Mandatory = $true)]$Manifest)
    $mod = $Manifest.mod
    $editionsProperty = $mod.PSObject.Properties['editions']
    $entries = @()
    if ($null -ne $editionsProperty -and $null -ne $editionsProperty.Value) {
        foreach ($edition in @($editionsProperty.Value)) {
            $requires = @()
            $requiresProperty = $edition.PSObject.Properties['requires']
            if ($null -ne $requiresProperty -and $null -ne $requiresProperty.Value) { $requires = @($requiresProperty.Value) }
            $entries += [pscustomobject]@{
                minecraftVersion = (Get-CmaOptionalText $edition 'minecraftVersion')
                loader           = (ConvertTo-CmaLoaderName (Get-CmaOptionalText $edition 'loader'))
                modVersion       = (Get-CmaOptionalText $edition 'modVersion')
                jarPath          = (Get-CmaOptionalText $edition 'jarPath')
                sha256           = (Get-CmaOptionalText $edition 'sha256').ToLowerInvariant()
                requires         = $requires
            }
        }
    } else {
        $entries += [pscustomobject]@{
            minecraftVersion = '1.18.2'
            loader           = 'forge'
            modVersion       = [string]$mod.version
            jarPath          = [string]$mod.jarPath
            sha256           = ([string]$mod.sha256).ToLowerInvariant()
            requires         = @()
        }
    }
    return $entries
}

function Get-CmaEditionLabel {
    param($Edition)
    return "$($Edition.loader) $($Edition.minecraftVersion) ($($Edition.modVersion))"
}

# The edition for one exact Minecraft version and loader, or $null.
function Find-CmaEdition {
    param([Parameter(Mandatory = $true)]$Manifest, [string]$MinecraftVersion, [string]$Loader)
    $loaderName = ConvertTo-CmaLoaderName $Loader
    if ([string]::IsNullOrWhiteSpace($MinecraftVersion) -or [string]::IsNullOrWhiteSpace($loaderName)) { return $null }
    $match = @(Get-CmaManifestEditions -Manifest $Manifest | Where-Object {
            $_.minecraftVersion -ceq $MinecraftVersion.Trim() -and $_.loader -eq $loaderName
        })
    if ($match.Count -eq 0) { return $null }
    return $match[0]
}

# Human-readable reason an instance has no matching build, naming every available build.
function Get-CmaNoEditionReason {
    param([Parameter(Mandatory = $true)]$Manifest, $Target)
    $available = @(Get-CmaManifestEditions -Manifest $Manifest | ForEach-Object { Get-CmaEditionLabel $_ })
    $mc = [string]$Target.minecraftVersion
    $loaderName = [string]$Target.loader
    if ([string]::IsNullOrWhiteSpace($mc) -or [string]::IsNullOrWhiteSpace($loaderName)) {
        $what = "the instance's Minecraft version ('$mc') or mod loader ('$($Target.loaderUid)') could not be read from mmc-pack.json (Quilt and vanilla instances have no CMA build)"
    } else {
        $what = "no CMA build exists for Minecraft $mc with $loaderName"
    }
    return "$what. Available builds: $($available -join '; ')."
}

# Edition for an instance target; throws the reason above when none matches.
function Select-CmaEdition {
    param([Parameter(Mandatory = $true)]$Manifest, [Parameter(Mandatory = $true)]$Target)
    $edition = Find-CmaEdition -Manifest $Manifest -MinecraftVersion ([string]$Target.minecraftVersion) -Loader ([string]$Target.loader)
    if ($null -eq $edition) { throw (Get-CmaNoEditionReason -Manifest $Manifest -Target $Target) }
    return $edition
}

# Absolute jar path of an edition entry, verified against its manifest hash.
function Get-CmaEditionJar {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot, [Parameter(Mandatory = $true)]$Edition)
    $path = Join-Path $RepositoryRoot ([string]$Edition.jarPath)
    if ([System.IO.Path]::GetFileName($path) -match '-slim\.jar$') { throw 'Refusing to install the slim CMA JAR.' }
    $jar = Get-Item -LiteralPath $path -ErrorAction Stop
    $hash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -ne ([string]$Edition.sha256).ToLowerInvariant()) {
        throw "CMA JAR $($jar.Name) hash does not match the package manifest."
    }
    return $jar
}

# --- jar metadata -----------------------------------------------------------------------------------------------

# Reads a Fabric/Forge/NeoForge/Quilt jar's own metadata in place (nothing is extracted). Returns
#   { readable; loaders[]; loader; modId; minecraftRange; rangeStyle ('maven'|'semver'|''); dependencies[]; }
# `loaders` lists every loader whose metadata file the jar carries (a multi-loader jar has several).
function Get-CmaJarMetadata {
    param([Parameter(Mandatory = $true)][string]$Path)
    $result = [ordered]@{ readable = $false; loaders = @(); loader = ''; modId = ''; minecraftRange = ''; rangeStyle = ''; dependencies = @() }
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return [pscustomobject]$result }
    Add-Type -AssemblyName System.IO.Compression
    $stream = $null; $zip = $null
    try {
        $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        $zip = [System.IO.Compression.ZipArchive]::new($stream, [System.IO.Compression.ZipArchiveMode]::Read)
        $read = {
            param([string]$EntryName)
            $entry = $zip.GetEntry($EntryName)
            if ($null -eq $entry) { return $null }
            $reader = [System.IO.StreamReader]::new($entry.Open(), [System.Text.UTF8Encoding]::new($false))
            try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
        }
        $loaders = @()
        $dependencies = @()
        # Forge / NeoForge: modId of the first [[mods]] table; the minecraft dependency's versionRange.
        foreach ($tomlName in @('META-INF/neoforge.mods.toml', 'META-INF/mods.toml')) {
            $toml = & $read $tomlName
            if ($null -eq $toml) { continue }
            $inMods = $false; $modsDone = $false; $inDependency = $false; $dependencyId = ''; $dependencyRange = ''
            $dependencyIds = [System.Collections.Generic.List[string]]::new()
            $closeDependency = {
                if ($inDependency -and $dependencyId) {
                    $dependencyIds.Add($dependencyId)
                    if ($dependencyId -eq 'minecraft' -and -not $result.minecraftRange) {
                        $result.minecraftRange = $dependencyRange; $result.rangeStyle = 'maven'
                    }
                }
            }
            foreach ($line in ($toml -split "`r?`n")) {
                $trimmed = $line.Trim()
                if ($trimmed -match '^\[\[\s*mods\s*\]\]') { & $closeDependency; $inDependency = $false; if (-not $modsDone) { $inMods = $true }; continue }
                if ($trimmed -match '^\[\[\s*dependencies\.') { & $closeDependency; $inDependency = $true; $dependencyId = ''; $dependencyRange = ''; $inMods = $false; continue }
                if ($trimmed -match '^\[\[?') { & $closeDependency; $inDependency = $false; if ($inMods) { $modsDone = $true; $inMods = $false }; continue }
                if ($inMods -and -not $result.modId -and $trimmed -match '^modId\s*=\s*["'']([^"'']+)["'']') { $result.modId = $Matches[1]; $modsDone = $true; continue }
                if ($inDependency -and $trimmed -match '^modId\s*=\s*["'']([^"'']+)["'']') { $dependencyId = $Matches[1]; continue }
                if ($inDependency -and $trimmed -match '^versionRange\s*=\s*["'']([^"'']*)["'']') { $dependencyRange = $Matches[1]; continue }
            }
            & $closeDependency
            $isNeo = ($tomlName -eq 'META-INF/neoforge.mods.toml') -or (($dependencyIds -contains 'neoforge') -and ($dependencyIds -notcontains 'forge'))
            $loaders += $(if ($isNeo) { 'neoforge' } else { 'forge' })
            $dependencies += $dependencyIds
        }
        $fabric = & $read 'fabric.mod.json'
        if ($null -ne $fabric) {
            $loaders += 'fabric'
            $json = $fabric | ConvertFrom-Json
            if (-not $result.modId -and $json.PSObject.Properties['id']) { $result.modId = [string]$json.id }
            $depends = $json.PSObject.Properties['depends']
            if ($null -ne $depends -and $null -ne $depends.Value) {
                $dependencies += @($depends.Value.PSObject.Properties.Name)
                $minecraft = $depends.Value.PSObject.Properties['minecraft']
                if ($null -ne $minecraft -and -not $result.minecraftRange) {
                    $result.minecraftRange = (@($minecraft.Value) | ForEach-Object { [string]$_ }) -join ' || '
                    $result.rangeStyle = 'semver'
                }
            }
        }
        $quilt = & $read 'quilt.mod.json'
        if ($null -ne $quilt) {
            $loaders += 'quilt'
            $json = $quilt | ConvertFrom-Json
            if (-not $result.modId -and $json.PSObject.Properties['quilt_loader'] -and $json.quilt_loader.PSObject.Properties['id']) {
                $result.modId = [string]$json.quilt_loader.id
            }
        }
        $result.loaders = @($loaders | Select-Object -Unique)
        $result.loader = if ($result.loaders.Count -gt 0) { [string]$result.loaders[0] } else { '' }
        $result.dependencies = @($dependencies | Select-Object -Unique)
        $result.readable = ($result.loaders.Count -gt 0)
    } catch {
        $result.readable = $false
    } finally {
        if ($null -ne $zip) { $zip.Dispose() }
        if ($null -ne $stream) { $stream.Dispose() }
    }
    return [pscustomobject]$result
}

# --- Minecraft version ranges -----------------------------------------------------------------------------------

# Numeric parts of a dotted version ('1.21.1' -> 1,21,1), or $null when it holds anything but digits and dots.
function ConvertTo-CmaVersionParts {
    param([string]$Version)
    if ([string]::IsNullOrWhiteSpace($Version)) { return $null }
    $text = $Version.Trim()
    if ($text -notmatch '^\d+(\.\d+)*$') { return $null }
    return , @($text.Split('.') | ForEach-Object { [int]$_ })
}

function Compare-CmaVersionParts {
    param([int[]]$Left, [int[]]$Right)
    $length = [Math]::Max($Left.Count, $Right.Count)
    for ($i = 0; $i -lt $length; $i++) {
        $a = if ($i -lt $Left.Count) { $Left[$i] } else { 0 }
        $b = if ($i -lt $Right.Count) { $Right[$i] } else { 0 }
        if ($a -ne $b) { return [Math]::Sign($a - $b) }
    }
    return 0
}

# True/false when Version satisfies Range, $null when either side cannot be interpreted (snapshots, odd ranges).
# Style 'maven' is Forge/NeoForge ([1.18.2,1.19), [26.2], [1.21,)); 'semver' is Fabric (1.21.1, >=1.21 <1.22,
# ~1.21, ^1.21, 1.21.x, *, alternatives joined by ||).
function Test-CmaMinecraftVersionInRange {
    param([string]$Version, [string]$Range, [ValidateSet('maven', 'semver', '')][string]$Style = '')
    if ([string]::IsNullOrWhiteSpace($Range)) { return $true }
    $range = $Range.Trim()
    if ($range -eq '*') { return $true }
    $parts = ConvertTo-CmaVersionParts $Version
    if ($null -eq $parts) { return $null }
    if ($Style -eq '') { $Style = if ($range -match '^[\[\(]') { 'maven' } else { 'semver' } }

    if ($Style -eq 'maven' -and $range -match '^[\[\(]') {
        $verdict = $false
        foreach ($m in [regex]::Matches($range, '([\[\(])\s*([^,\]\)]*?)\s*(?:(,)\s*([^\]\)]*?))?\s*([\]\)])')) {
            $open = $m.Groups[1].Value; $low = $m.Groups[2].Value; $hasComma = $m.Groups[3].Success
            $high = $m.Groups[4].Value; $close = $m.Groups[5].Value
            if (-not $hasComma) {
                $exact = ConvertTo-CmaVersionParts $low
                if ($null -eq $exact) { return $null }
                if ((Compare-CmaVersionParts $parts $exact) -eq 0) { $verdict = $true }
                continue
            }
            $ok = $true
            if ($low) {
                $bound = ConvertTo-CmaVersionParts $low
                if ($null -eq $bound) { return $null }
                $c = Compare-CmaVersionParts $parts $bound
                if ($c -lt 0 -or ($c -eq 0 -and $open -eq '(')) { $ok = $false }
            }
            if ($ok -and $high) {
                $bound = ConvertTo-CmaVersionParts $high
                if ($null -eq $bound) { return $null }
                $c = Compare-CmaVersionParts $parts $bound
                if ($c -gt 0 -or ($c -eq 0 -and $close -eq ')')) { $ok = $false }
            }
            if ($ok) { $verdict = $true }
        }
        return $verdict
    }
    if ($Style -eq 'maven') {
        # A bare Forge version means "this version or newer".
        $bound = ConvertTo-CmaVersionParts $range
        if ($null -eq $bound) { return $null }
        return ((Compare-CmaVersionParts $parts $bound) -ge 0)
    }

    foreach ($alternative in ($range -split '\|\|')) {
        $allHold = $true
        foreach ($token in @($alternative.Trim() -split '\s+' | Where-Object { $_ })) {
            if ($token -eq '*') { continue }
            if ($token -notmatch '^(>=|<=|>|<|=|\^|~)?\s*(.+)$') { return $null }
            $operator = $Matches[1]; $text = $Matches[2]
            if ($text -match '^(\d+(?:\.\d+)*)\.[xX*]$') {
                $prefix = ConvertTo-CmaVersionParts $Matches[1]
                $head = @($parts | Select-Object -First $prefix.Count)
                if ($head.Count -lt $prefix.Count) { $head = $head + @(0) * ($prefix.Count - $head.Count) }
                if ((Compare-CmaVersionParts $head $prefix) -ne 0) { $allHold = $false }
                continue
            }
            $bound = ConvertTo-CmaVersionParts $text
            if ($null -eq $bound) { return $null }
            $c = Compare-CmaVersionParts $parts $bound
            $holds = switch ($operator) {
                '>=' { $c -ge 0 }
                '<=' { $c -le 0 }
                '>' { $c -gt 0 }
                '<' { $c -lt 0 }
                '~' {
                    $upper = @($bound | Select-Object -First ([Math]::Min(2, $bound.Count)))
                    $upper[$upper.Count - 1] = $upper[$upper.Count - 1] + 1
                    if ($bound.Count -eq 1) { $upper = @($bound[0] + 1) }
                    $c -ge 0 -and (Compare-CmaVersionParts $parts $upper) -lt 0
                }
                '^' { $c -ge 0 -and (Compare-CmaVersionParts $parts @($bound[0] + 1)) -lt 0 }
                default { $c -eq 0 }
            }
            if (-not $holds) { $allHold = $false }
        }
        if ($allHold) { return $true }
    }
    return $false
}

# Whether a jar's own metadata fits an instance target. Returns { ok; reason; checked } where ok is $false only for a
# definite mismatch (a different loader, or a Minecraft version outside the jar's declared range); unreadable
# metadata or an unreadable instance is not a mismatch (checked lists what was actually compared).
function Test-CmaJarFitsInstance {
    param([Parameter(Mandatory = $true)]$Metadata, [Parameter(Mandatory = $true)]$Target)
    $checked = @()
    $targetLoader = [string]$Target.loader
    if ($Metadata.readable -and $Metadata.loaders.Count -gt 0 -and $targetLoader) {
        $accepted = @($targetLoader)
        if ($targetLoader -eq 'quilt') { $accepted += 'fabric' }
        $checked += 'loader'
        if (@($Metadata.loaders | Where-Object { $_ -in $accepted }).Count -eq 0) {
            return [pscustomobject]@{ ok = $false; checked = $checked
                reason = "the jar is a $($Metadata.loaders -join '/') build but the instance uses $targetLoader" }
        }
    }
    if ($Metadata.readable -and $Metadata.minecraftRange -and [string]$Target.minecraftVersion) {
        $verdict = Test-CmaMinecraftVersionInRange -Version ([string]$Target.minecraftVersion) -Range ([string]$Metadata.minecraftRange) -Style ([string]$Metadata.rangeStyle)
        if ($null -ne $verdict) {
            $checked += 'minecraft'
            if (-not $verdict) {
                return [pscustomobject]@{ ok = $false; checked = $checked
                    reason = "the jar declares Minecraft '$($Metadata.minecraftRange)' but the instance runs $($Target.minecraftVersion)" }
            }
        }
    }
    return [pscustomobject]@{ ok = $true; reason = ''; checked = $checked }
}

# --- required companions (Fabric API) ---------------------------------------------------------------------------

# Warnings for `requires` mod ids that no jar in a mods directory provides. Nothing is downloaded.
function Get-CmaMissingRequirements {
    param([string]$ModsDirectory, $Edition)
    $missing = @()
    $requires = @($Edition.requires | Where-Object { $null -ne $_ })
    if ($requires.Count -eq 0) { return @() }
    $jars = @(Get-ChildItem -LiteralPath $ModsDirectory -File -Filter '*.jar' -ErrorAction SilentlyContinue)
    foreach ($requirement in $requires) {
        $id = [string]$requirement.modId
        if (-not $id) { continue }
        $found = @($jars | Where-Object { $_.Name -like "$id*" }).Count -gt 0
        if (-not $found) {
            $found = @($jars | Where-Object { (Get-CmaJarMetadata -Path $_.FullName).modId -ieq $id }).Count -gt 0
        }
        if (-not $found) {
            $missing += "$id is not in $ModsDirectory; the $($Edition.loader) build of CMA needs it. Install it yourself (it is not downloaded)."
        }
    }
    return $missing
}
