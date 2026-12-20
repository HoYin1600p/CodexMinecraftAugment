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
            } catch {
                $null = $_ # Ignore unreadable optional mmc-pack.json metadata.
            }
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
            if (-not $isNeo -and $result.modId -eq 'cma') {
                if ($null -ne $zip.GetEntry('cma.neoforge.mixins.json')) {
                    $isNeo = $true
                } else {
                    $mfTxt = & $read 'META-INF/MANIFEST.MF'
                    if ($mfTxt -and $mfTxt -match '(?im)^CMA-Loader\s*:\s*neoforge\s*$') {
                        $isNeo = $true
                    } else {
                        foreach ($bpName in @('cma-baritone.properties', 'META-INF/cma-baritone.properties')) {
                            $bpTxt = & $read $bpName
                            if ($bpTxt -and $bpTxt -match '(?m)^\s*loader\s*=\s*neoforge\s*$') { $isNeo = $true; break }
                        }
                    }
                }
            }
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

# --- nested Baritone runtime verification -----------------------------------------------------------------------

function Get-CmaBytesSha256 {
    param([Parameter(Mandatory = $true)][byte[]]$Bytes)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hashBytes = $sha.ComputeHash($Bytes)
        return ([System.BitConverter]::ToString($hashBytes)).Replace('-', '').ToLowerInvariant()
    } finally {
        $sha.Dispose()
    }
}

function Read-CmaZipEntryBytes {
    param([Parameter(Mandatory = $true)][System.IO.Compression.ZipArchiveEntry]$Entry)
    $inStream = $Entry.Open()
    $ms = [System.IO.MemoryStream]::new()
    try {
        $inStream.CopyTo($ms)
        return , $ms.ToArray()
    } finally {
        $ms.Dispose()
        $inStream.Dispose()
    }
}

function Inspect-CmaBaritoneNestedBytes {
    param(
        [Parameter(Mandatory = $true)][byte[]]$Bytes,
        [Parameter(Mandatory = $true)][string]$EntryPath
    )
    $baseLower = [System.IO.Path]::GetFileName($EntryPath).ToLowerInvariant()
    $nameMatches = ($baseLower -like '*baritone*' -or $baseLower -like '*baritoe*')
    $natives = [System.Collections.Generic.List[string]]::new()
    $babbaj = [System.Collections.Generic.List[string]]::new()
    $innerJars = [System.Collections.Generic.List[string]]::new()
    $modIds = [System.Collections.Generic.List[string]]::new()
    $hasBaritoneClasses = $false
    $hasBaritoneMixins = $false
    $readableZip = $false

    $ms = [System.IO.MemoryStream]::new($Bytes)
    $innerZip = $null
    try {
        $innerZip = [System.IO.Compression.ZipArchive]::new($ms, [System.IO.Compression.ZipArchiveMode]::Read)
        $readableZip = $true
        foreach ($entry in $innerZip.Entries) {
            $norm = $entry.FullName.Replace('\', '/').TrimStart('/')
            if ([string]::IsNullOrEmpty($norm) -or $norm.EndsWith('/')) { continue }
            $low = $norm.ToLowerInvariant()

            if ($low -match '\.(dll|so|dylib|jnilib)$' -or $low -match '\.so(\.\d+)+$') {
                $natives.Add($norm)
            }
            if ($low.StartsWith('dev/babbaj/') -or $low.Contains('/dev/babbaj/')) {
                $babbaj.Add($norm)
            }
            if ($low.StartsWith('meta-inf/jars/') -or ($low.StartsWith('meta-inf/jarjar/') -and $low.EndsWith('.jar'))) {
                $innerJars.Add($norm)
            }
            if ($low.StartsWith('baritone/') -and $low.EndsWith('.class')) {
                $hasBaritoneClasses = $true
            }
            if ($low -eq 'mixins.baritone.json') {
                $hasBaritoneMixins = $true
            }
        }
        $fEntry = $innerZip.GetEntry('fabric.mod.json')
        if ($null -ne $fEntry) {
            $reader = [System.IO.StreamReader]::new($fEntry.Open(), [System.Text.UTF8Encoding]::new($false))
            try {
                $fJson = ($reader.ReadToEnd()) | ConvertFrom-Json
                if ($null -ne $fJson -and $fJson.PSObject.Properties['id'] -and -not [string]::IsNullOrWhiteSpace([string]$fJson.id)) {
                    $modIds.Add(([string]$fJson.id).Trim())
                }
            } catch {
                $null = $_ # Ignore malformed optional fabric.mod.json inside nested jar.
            } finally { $reader.Dispose() }
        }
        foreach ($tomlName in @('META-INF/mods.toml', 'META-INF/neoforge.mods.toml')) {
            $tEntry = $innerZip.GetEntry($tomlName)
            if ($null -eq $tEntry) { continue }
            $reader = [System.IO.StreamReader]::new($tEntry.Open(), [System.Text.UTF8Encoding]::new($false))
            try {
                $inMods = $false
                foreach ($line in (($reader.ReadToEnd()) -split "`r?`n")) {
                    $trimmed = $line.Trim()
                    if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith('#')) { continue }
                    if ($trimmed -match '^\[\[\s*mods\s*\]\]') { $inMods = $true; continue }
                    if ($trimmed -match '^\[\[?') { $inMods = $false; continue }
                    if ($inMods -and $trimmed -match '^modId\s*=\s*["'']([^"'']+)["'']') {
                        $modIds.Add($Matches[1].Trim())
                    }
                }
            } finally { $reader.Dispose() }
        }
    } catch {
        $readableZip = $false
    } finally {
        if ($null -ne $innerZip) { $innerZip.Dispose() }
        $ms.Dispose()
    }

    $lowerModIds = @($modIds | ForEach-Object { $_.ToLowerInvariant() })
    $contentMatches = $hasBaritoneClasses -or $hasBaritoneMixins -or ($lowerModIds -contains 'baritone') -or ($lowerModIds -contains 'baritoe')
    return [pscustomobject]@{
        readableZip     = $readableZip
        isBaritone      = ($nameMatches -or $contentMatches)
        natives         = @($natives | Sort-Object -Unique)
        babbajEntries   = @($babbaj | Sort-Object -Unique)
        innerNestedJars = @($innerJars | Sort-Object -Unique)
        modIds          = @($modIds | Sort-Object -Unique)
    }
}

# Verifies nested Baritone runtime presence, metadata consistency, SHA-256 against third_party/baritone/runtimes.json
# (when available), and rejects native libraries, dev/babbaj classes, and inner nested JARs. Honors kind == 'not-embedded'.
function Get-CmaJarNestedBaritone {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$MinecraftVersion = '',
        [string]$Loader = '',
        [switch]$IsRoot,
        [string]$RepositoryRoot = '',
        [string]$RuntimesPath = ''
    )

    function New-BaritoneCheckResult {
        param(
            [bool]$Ok,
            [string]$Code,
            [string]$Reason,
            [string]$TargetKey = '',
            [string]$Kind = '',
            [bool]$Embedded = $false,
            [string]$NestedEntry = '',
            [string]$NestedFile = '',
            [string]$NestedSha256 = '',
            [bool]$MetadataDeclared = $false,
            [bool]$PinVerified = $false,
            [string[]]$Natives = @(),
            [string[]]$BabbajEntries = @(),
            [string[]]$InnerNestedJars = @()
        )
        return [pscustomobject]@{
            ok               = $Ok
            code             = $Code
            reason           = $Reason
            targetKey        = $TargetKey
            kind             = $Kind
            embedded         = $Embedded
            nestedEntry      = $NestedEntry
            nestedFile       = $NestedFile
            nestedSha256     = $NestedSha256
            metadataDeclared = $MetadataDeclared
            pinVerified      = $PinVerified
            natives          = @($Natives)
            babbajEntries    = @($BabbajEntries)
            innerNestedJars  = @($InnerNestedJars)
        }
    }

    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        return (New-BaritoneCheckResult -Ok $false -Code 'jar_missing' -Reason "JAR file does not exist: $Path")
    }

    $loaderName = ConvertTo-CmaLoaderName $Loader
    if ([string]::IsNullOrWhiteSpace($loaderName)) {
        $metaProbe = Get-CmaJarMetadata -Path $Path
        $loaderName = [string]$metaProbe.loader
    }
    $mc = $MinecraftVersion.Trim()
    $rootFlag = [bool]$IsRoot
    if (-not $rootFlag -and $loaderName -eq 'forge' -and $mc -eq '1.18.2') {
        $jarLeaf = [System.IO.Path]::GetFileName($Path)
        if ($jarLeaf -match '^CodexMinecraftAugment-(?:forge-1\.18\.2-|\d+\.\d+)') {
            $rootFlag = $true
        }
    }
    $targetKey = if ($rootFlag) { 'root-1.18.2/forge' } elseif (-not [string]::IsNullOrWhiteSpace($mc) -and -not [string]::IsNullOrWhiteSpace($loaderName)) { "$mc/$loaderName" } else { '' }

    $pinnedEntry = $null
    $resolvedRuntimes = ''
    if (-not [string]::IsNullOrWhiteSpace($RuntimesPath)) {
        if (-not (Test-Path -LiteralPath $RuntimesPath -PathType Leaf)) {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtimes_missing' -Reason "Baritone runtimes manifest not found: $RuntimesPath" -TargetKey $targetKey)
        }
        $resolvedRuntimes = $RuntimesPath
    } elseif (-not [string]::IsNullOrWhiteSpace($RepositoryRoot)) {
        $cand = Join-Path $RepositoryRoot 'third_party/baritone/runtimes.json'
        if (Test-Path -LiteralPath $cand -PathType Leaf) {
            $resolvedRuntimes = $cand
        }
    }

    if (-not [string]::IsNullOrWhiteSpace($resolvedRuntimes)) {
        try {
            $runtimesDoc = (Get-Content -LiteralPath $resolvedRuntimes -Raw) | ConvertFrom-Json
        } catch {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtimes_invalid' -Reason "Failed to parse runtimes.json: $($_.Exception.Message)" -TargetKey $targetKey)
        }
        if ([string]::IsNullOrWhiteSpace($targetKey)) {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_target_ambiguous' -Reason "Cannot determine target key for $([System.IO.Path]::GetFileName($Path)).")
        }
        $targetProp = $null
        if ($null -ne $runtimesDoc -and $null -ne $runtimesDoc.targets) {
            $targetProp = $runtimesDoc.targets.PSObject.Properties[$targetKey]
        }
        if ($null -eq $targetProp -or $null -eq $targetProp.Value) {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_target_unknown' -Reason "Target '$targetKey' is not declared in runtimes.json." -TargetKey $targetKey)
        }
        $pinnedEntry = $targetProp.Value
    }

    Add-Type -AssemblyName System.IO.Compression
    $stream = $null; $zip = $null
    try {
        $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        $zip = [System.IO.Compression.ZipArchive]::new($stream, [System.IO.Compression.ZipArchiveMode]::Read)

        $entryMap = @{}
        foreach ($e in $zip.Entries) {
            $norm = $e.FullName.Replace('\', '/').TrimStart('/')
            if ([string]::IsNullOrEmpty($norm) -or $norm.EndsWith('/')) { continue }
            $entryMap[$norm] = $e
        }

        $metaPresent = $false
        $declaredPaths = [System.Collections.Generic.List[string]]::new()
        $declaredArtifactVersions = @{}
        if ($loaderName -eq 'fabric') {
            if ($entryMap.ContainsKey('fabric.mod.json')) {
                $metaPresent = $true
                $reader = [System.IO.StreamReader]::new($entryMap['fabric.mod.json'].Open(), [System.Text.UTF8Encoding]::new($false))
                try {
                    $fJson = ($reader.ReadToEnd()) | ConvertFrom-Json
                    $jarsProp = $fJson.PSObject.Properties['jars']
                    if ($null -ne $jarsProp -and $null -ne $jarsProp.Value) {
                        foreach ($item in @($jarsProp.Value)) {
                            if ($null -ne $item -and $item.PSObject.Properties['file'] -and -not [string]::IsNullOrWhiteSpace([string]$item.file)) {
                                $declaredPaths.Add(([string]$item.file).Trim().Replace('\', '/').TrimStart('/'))
                            }
                        }
                    }
                } finally { $reader.Dispose() }
            }
        } else {
            if ($entryMap.ContainsKey('META-INF/jarjar/metadata.json')) {
                $metaPresent = $true
                $reader = [System.IO.StreamReader]::new($entryMap['META-INF/jarjar/metadata.json'].Open(), [System.Text.UTF8Encoding]::new($false))
                try {
                    $jJson = ($reader.ReadToEnd()) | ConvertFrom-Json
                    $jarsProp = $jJson.PSObject.Properties['jars']
                    if ($null -ne $jarsProp -and $null -ne $jarsProp.Value) {
                        foreach ($item in @($jarsProp.Value)) {
                            if ($null -ne $item -and $item.PSObject.Properties['path'] -and -not [string]::IsNullOrWhiteSpace([string]$item.path)) {
                                $normP = ([string]$item.path).Trim().Replace('\', '/').TrimStart('/')
                                $declaredPaths.Add($normP)
                                if ($item.PSObject.Properties['version'] -and $null -ne $item.version -and $item.version.PSObject.Properties['artifactVersion']) {
                                    $av = [string]$item.version.artifactVersion
                                    if (-not [string]::IsNullOrWhiteSpace($av)) { $declaredArtifactVersions[$normP] = $av.Trim() }
                                }
                            }
                        }
                    }
                } catch {
                    return (New-BaritoneCheckResult -Ok $false -Code 'baritone_metadata_mismatch' -Reason "Invalid META-INF/jarjar/metadata.json: $($_.Exception.Message)" -TargetKey $targetKey)
                } finally { $reader.Dispose() }
            }
        }

        if ($loaderName -eq 'forge' -or ($loaderName -eq 'neoforge' -and $mc -eq '1.20.1')) {
            $manifestMixinConfigs = @()
            if ($entryMap.ContainsKey('META-INF/MANIFEST.MF')) {
                $mReader = [System.IO.StreamReader]::new($entryMap['META-INF/MANIFEST.MF'].Open(), [System.Text.UTF8Encoding]::new($false))
                try {
                    $rawMf = $mReader.ReadToEnd() -replace "`r`n", "`n" -replace "`r", "`n"
                    $unfolded = [System.Collections.Generic.List[string]]::new()
                    foreach ($ml in ($rawMf -split "`n")) {
                        if ($ml.StartsWith(' ') -and $unfolded.Count -gt 0) {
                            $unfolded[$unfolded.Count - 1] = $unfolded[$unfolded.Count - 1] + $ml.Substring(1)
                        } else {
                            $unfolded.Add($ml)
                        }
                    }
                    foreach ($ul in $unfolded) {
                        if ($ul -match '(?i)^MixinConfigs\s*:\s*(.+)$') {
                            $manifestMixinConfigs = @($Matches[1] -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
                        }
                    }
                } finally { $mReader.Dispose() }
            }
            $loaderMixin = if ($loaderName -eq 'neoforge') { 'cma.neoforge.mixins.json' } else { 'cma.forge.mixins.json' }
            $reqMixins = if ($rootFlag) { @('cma.mixins.json') } else { @('cma.mixins.json', $loaderMixin) }
            $missingMixins = @($reqMixins | Where-Object { $manifestMixinConfigs -notcontains $_ })
            if ($missingMixins.Count -gt 0) {
                return (New-BaritoneCheckResult -Ok $false -Code 'missing_mixin_packaging' `
                    -Reason "$loaderName JAR $([System.IO.Path]::GetFileName($Path)) MANIFEST.MF MixinConfigs is missing required config(s): $($missingMixins -join ', ')." `
                    -TargetKey $targetKey)
            }
            $srgMc = @('1.19.2', '1.20.1', '1.20.4')
            if ($rootFlag -and -not $entryMap.ContainsKey('cma.refmap.json')) {
                return (New-BaritoneCheckResult -Ok $false -Code 'missing_mixin_packaging' `
                    -Reason "Root Forge JAR $([System.IO.Path]::GetFileName($Path)) is missing required production refmap cma.refmap.json." `
                    -TargetKey $targetKey)
            }
            if (-not $rootFlag -and ($srgMc -contains $mc) -and -not $entryMap.ContainsKey('cma.refmap.json')) {
                return (New-BaritoneCheckResult -Ok $false -Code 'missing_mixin_packaging' `
                    -Reason "$loaderName $mc JAR $([System.IO.Path]::GetFileName($Path)) is missing required production refmap cma.refmap.json." `
                    -TargetKey $targetKey)
            }
            if (-not $rootFlag -and $loaderName -eq 'forge' -and $mc -eq '1.19.2' -and $entryMap.ContainsKey('cma.observation.mixins.json')) {
                $flipTarget = ''
                if ($entryMap.ContainsKey('cma.refmap.json')) {
                    $rmReader = [System.IO.StreamReader]::new($entryMap['cma.refmap.json'].Open(), [System.Text.UTF8Encoding]::new($false))
                    try {
                        $rmJson = $rmReader.ReadToEnd() | ConvertFrom-Json
                        if ($null -ne $rmJson -and $rmJson.PSObject.Properties['mappings'] -and $null -ne $rmJson.mappings) {
                            $wfcProp = $rmJson.mappings.PSObject.Properties['com/hoyin1600p/cma/edition/mixin/observation/WindowFramebufferCaptureMixin']
                            if ($null -ne $wfcProp -and $null -ne $wfcProp.Value) {
                                $flipProp = $wfcProp.Value.PSObject.Properties['flipFrame']
                                if ($null -ne $flipProp -and $null -ne $flipProp.Value) {
                                    $flipTarget = [string]$flipProp.Value
                                }
                            }
                        }
                    } catch {
                        $null = $_ # Malformed cma.refmap.json fails the flipFrame mapping check below.
                    } finally { $rmReader.Dispose() }
                }
                if ($flipTarget -notlike '*m_69495_*') {
                    return (New-BaritoneCheckResult -Ok $false -Code 'missing_mixin_packaging' `
                        -Reason "Forge 1.19.2 JAR $([System.IO.Path]::GetFileName($Path)) cma.refmap.json is missing WindowFramebufferCaptureMixin flipFrame -> m_69495_ mapping (found: '$flipTarget')." `
                        -TargetKey $targetKey)
                }
            }
            if (-not $rootFlag -and $loaderName -eq 'forge' -and $mc -eq '1.20.6') {
                $badCompat = @()
                foreach ($cfgEntryName in $entryMap.Keys) {
                    if ($cfgEntryName -match '^cma[^/]*\.mixins\.json$') {
                        $cfgReader = [System.IO.StreamReader]::new($entryMap[$cfgEntryName].Open(), [System.Text.UTF8Encoding]::new($false))
                        try {
                            $cfgJson = $cfgReader.ReadToEnd() | ConvertFrom-Json
                            if ($null -ne $cfgJson -and $cfgJson.PSObject.Properties['compatibilityLevel']) {
                                $lvl = [string]$cfgJson.compatibilityLevel
                                if ($lvl -match '^JAVA_(\d+)$' -and [int]$Matches[1] -gt 17) {
                                    $badCompat += "$cfgEntryName`:$lvl"
                                }
                            }
                        } catch {
                            $null = $_ # Ignore malformed optional mixin config JSON while scanning compatibilityLevel.
                        } finally { $cfgReader.Dispose() }
                    }
                }
                if ($badCompat.Count -gt 0) {
                    return (New-BaritoneCheckResult -Ok $false -Code 'incompatible_mixin_level' `
                        -Reason "Forge 1.20.6 JAR $([System.IO.Path]::GetFileName($Path)) declares Mixin compatibilityLevel above JAVA_17 (unsupported by Mixin 0.8.5): $($badCompat -join ', ')." `
                        -TargetKey $targetKey)
                }
            }
            if (-not $rootFlag -and ((@('1.20.6', '1.21.1', '1.21.4') -contains $mc) -or $mc.StartsWith('26.'))) {
                $danglingRefmaps = @()
                foreach ($cfgEntryName in $entryMap.Keys) {
                    if ($cfgEntryName -match '^cma[^/]*\.mixins\.json$') {
                        $cfgReader = [System.IO.StreamReader]::new($entryMap[$cfgEntryName].Open(), [System.Text.UTF8Encoding]::new($false))
                        try {
                            $cfgJson = $cfgReader.ReadToEnd() | ConvertFrom-Json
                            if ($cfgJson.PSObject.Properties['refmap'] -and -not [string]::IsNullOrWhiteSpace([string]$cfgJson.refmap)) {
                                $danglingRefmaps += "$cfgEntryName`:$($cfgJson.refmap)"
                            }
                        } catch {
                            $null = $_ # Ignore malformed optional mixin config JSON while scanning refmap keys.
                        } finally { $cfgReader.Dispose() }
                    }
                }
                if ($entryMap.ContainsKey('cma.refmap.json') -or $danglingRefmaps.Count -gt 0) {
                    return (New-BaritoneCheckResult -Ok $false -Code 'unexpected_refmap' `
                        -Reason "Mojmap $loaderName $mc JAR $([System.IO.Path]::GetFileName($Path)) must not ship cma.refmap.json or dangling refmap declarations." `
                        -TargetKey $targetKey)
                }
            }
        } elseif ($loaderName -eq 'neoforge' -and ((@('1.20.4', '1.20.6', '1.21.1', '1.21.4', '1.21.8', '1.21.9') -contains $mc) -or $mc.StartsWith('26.'))) {
            $tomlEntry = if ($entryMap.ContainsKey('META-INF/neoforge.mods.toml')) { $entryMap['META-INF/neoforge.mods.toml'] } elseif ($entryMap.ContainsKey('META-INF/mods.toml')) { $entryMap['META-INF/mods.toml'] } else { $null }
            $tomlMixinConfigs = @()
            if ($null -ne $tomlEntry) {
                $tReader = [System.IO.StreamReader]::new($tomlEntry.Open(), [System.Text.UTF8Encoding]::new($false))
                try {
                    $inMixins = $false
                    foreach ($rawLn in (($tReader.ReadToEnd() -replace "`r`n", "`n" -replace "`r", "`n") -split "`n")) {
                        $ln = $rawLn.Trim()
                        if ($ln -match '^\[\[\s*mixins\s*\]\]$') { $inMixins = $true; continue }
                        if ($ln.StartsWith('[')) { $inMixins = $false; continue }
                        if ($inMixins -and $ln -match '^config\s*=\s*["'']([^"'']+)["'']') {
                            $tomlMixinConfigs += $Matches[1].Trim()
                        }
                    }
                } finally { $tReader.Dispose() }
            }
            $missingTomlMixins = @(@('cma.mixins.json', 'cma.neoforge.mixins.json') | Where-Object { $tomlMixinConfigs -notcontains $_ })
            if ($missingTomlMixins.Count -gt 0) {
                return (New-BaritoneCheckResult -Ok $false -Code 'missing_mixin_packaging' `
                    -Reason "NeoForge $mc JAR $([System.IO.Path]::GetFileName($Path)) [[mixins]] is missing required config(s): $($missingTomlMixins -join ', ')." `
                    -TargetKey $targetKey)
            }
            $danglingRefmaps = @()
            foreach ($cfgEntryName in $entryMap.Keys) {
                if ($cfgEntryName -match '^cma[^/]*\.mixins\.json$') {
                    $cfgReader = [System.IO.StreamReader]::new($entryMap[$cfgEntryName].Open(), [System.Text.UTF8Encoding]::new($false))
                    try {
                        $cfgJson = $cfgReader.ReadToEnd() | ConvertFrom-Json
                        if ($cfgJson.PSObject.Properties['refmap'] -and -not [string]::IsNullOrWhiteSpace([string]$cfgJson.refmap)) {
                            $danglingRefmaps += "$cfgEntryName`:$($cfgJson.refmap)"
                        }
                    } catch {
                        $null = $_ # Ignore malformed optional mixin config JSON while scanning refmap keys.
                    } finally { $cfgReader.Dispose() }
                }
            }
            if ($entryMap.ContainsKey('cma.refmap.json') -or $danglingRefmaps.Count -gt 0) {
                return (New-BaritoneCheckResult -Ok $false -Code 'unexpected_refmap' `
                    -Reason "Mojmap neoforge $mc JAR $([System.IO.Path]::GetFileName($Path)) must not ship cma.refmap.json or dangling refmap declarations." `
                    -TargetKey $targetKey)
            }
        }

        $candidateSet = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::Ordinal)
        foreach ($norm in $entryMap.Keys) {
            $low = $norm.ToLowerInvariant()
            if ($low.EndsWith('.jar') -and ($low.StartsWith('meta-inf/jars/') -or $low.StartsWith('meta-inf/jarjar/'))) {
                $null = $candidateSet.Add($norm)
            }
        }
        foreach ($decl in $declaredPaths) {
            if ($entryMap.ContainsKey($decl)) {
                $null = $candidateSet.Add($decl)
            }
        }

        $baritoneMatches = @()
        foreach ($cand in @($candidateSet | Sort-Object)) {
            $bytes = Read-CmaZipEntryBytes -Entry $entryMap[$cand]
            $insp = Inspect-CmaBaritoneNestedBytes -Bytes $bytes -EntryPath $cand
            if ($insp.isBaritone) {
                $baritoneMatches += [pscustomobject]@{ path = $cand; bytes = $bytes; inspection = $insp }
            }
        }

        $dangling = @($declaredPaths | Where-Object { -not $entryMap.ContainsKey($_) -and ($_ -match '(?i)bariton|baritoe') })

        $pinnedKind = if ($null -ne $pinnedEntry) { Get-CmaOptionalText $pinnedEntry 'kind' } else { '' }
        if ($pinnedKind -eq 'not-embedded') {
            if ($baritoneMatches.Count -gt 0 -or $dangling.Count -gt 0) {
                $foundList = @($baritoneMatches | ForEach-Object { $_.path }) + $dangling
                return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtime_mismatch' `
                    -Reason "Target '$targetKey' is configured as kind='not-embedded' but embeds/declares Baritone JAR(s): $($foundList -join ', ')." `
                    -TargetKey $targetKey -Kind 'not-embedded' -PinVerified $true)
            }
            return (New-BaritoneCheckResult -Ok $true -Code '' -Reason (Get-CmaOptionalText $pinnedEntry 'reason') `
                -TargetKey $targetKey -Kind 'not-embedded' -Embedded $false -PinVerified $true)
        }

        if ($baritoneMatches.Count -eq 0) {
            $errCode = if ($rootFlag) { 'missing_baritone_jarjar' } else { 'missing_baritone_nested' }
            return (New-BaritoneCheckResult -Ok $false -Code $errCode `
                -Reason "CMA $loaderName JAR $([System.IO.Path]::GetFileName($Path)) ($targetKey) is missing a nested Baritone runtime JAR." `
                -TargetKey $targetKey -Kind $pinnedKind)
        }

        if ($baritoneMatches.Count -gt 1) {
            $pathsList = @($baritoneMatches | ForEach-Object { $_.path })
            return (New-BaritoneCheckResult -Ok $false -Code 'multiple_baritone_runtimes' `
                -Reason "Multiple nested Baritone runtimes found: $($pathsList -join ', ')." `
                -TargetKey $targetKey -Kind $pinnedKind)
        }

        $match = $baritoneMatches[0]
        $nestedEntry = [string]$match.path
        $nestedFile = [System.IO.Path]::GetFileName($nestedEntry)
        $nestedSha = Get-CmaBytesSha256 -Bytes $match.bytes
        $insp = $match.inspection

        if ($loaderName -ne 'fabric' -and -not $metaPresent) {
            $errCode = if ($rootFlag) { 'missing_baritone_jarjar' } else { 'baritone_metadata_mismatch' }
            return (New-BaritoneCheckResult -Ok $false -Code $errCode `
                -Reason "Nested Baritone $nestedEntry is present but META-INF/jarjar/metadata.json is missing." `
                -TargetKey $targetKey -Kind $pinnedKind -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha)
        }

        if (-not ($declaredPaths -contains $nestedEntry)) {
            $metaLabel = if ($loaderName -eq 'fabric') { 'fabric.mod.json jars[]' } else { 'META-INF/jarjar/metadata.json jars[]' }
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_metadata_mismatch' `
                -Reason "Nested Baritone entry '$nestedEntry' is not declared in $metaLabel." `
                -TargetKey $targetKey -Kind $pinnedKind -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha)
        }

        if ($dangling.Count -gt 0) {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_metadata_mismatch' `
                -Reason "Metadata declares missing Baritone entry(s): $($dangling -join ', ')." `
                -TargetKey $targetKey -Kind $pinnedKind -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha)
        }

        $requiredLicenses = @('META-INF/licenses/cma-GPL-3.0.txt', 'META-INF/licenses/baritone-LGPL-3.0-or-later.txt')
        $missingLicenses = @($requiredLicenses | Where-Object { -not $entryMap.ContainsKey($_) })
        if ($missingLicenses.Count -gt 0) {
            return (New-BaritoneCheckResult -Ok $false -Code 'missing_license_notice' `
                -Reason "CMA JAR $([System.IO.Path]::GetFileName($Path)) ($targetKey) is missing required license file(s): $($missingLicenses -join ', ')." `
                -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha -MetadataDeclared $true)
        }

        if (-not $insp.readableZip) {
            return (New-BaritoneCheckResult -Ok $false -Code 'invalid_jar' `
                -Reason "Nested Baritone JAR '$nestedEntry' is not a readable ZIP archive." `
                -TargetKey $targetKey -Kind $pinnedKind -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha)
        }

        $violations = @()
        if ($insp.natives.Count -gt 0) { $violations += "prohibited native libraries: $($insp.natives -join ', ')" }
        if ($insp.babbajEntries.Count -gt 0) { $violations += "prohibited dev/babbaj entries: $($insp.babbajEntries -join ', ')" }
        if ($insp.innerNestedJars.Count -gt 0) { $violations += "prohibited inner nested JARs: $($insp.innerNestedJars -join ', ')" }
        if ($violations.Count -gt 0) {
            return (New-BaritoneCheckResult -Ok $false -Code 'prohibited_native_or_pathfinder' `
                -Reason "Nested Baritone '$nestedEntry' failed content inspection: $($violations -join '; ')." `
                -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha `
                -MetadataDeclared $true -Natives $insp.natives -BabbajEntries $insp.babbajEntries -InnerNestedJars $insp.innerNestedJars)
        }

        if ($nestedFile.ToLowerInvariant() -notlike '*baritone*') {
            return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtime_mismatch' `
                -Reason "Nested Baritone JAR was renamed to '$nestedFile'." `
                -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha -MetadataDeclared $true)
        }

        $pinVerified = $false
        if ($null -ne $pinnedEntry) {
            $expectedFile = Get-CmaOptionalText $pinnedEntry 'file'
            if (-not [string]::IsNullOrWhiteSpace($expectedFile) -and ($nestedFile -cne $expectedFile)) {
                return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtime_mismatch' `
                    -Reason "Nested Baritone filename '$nestedFile' does not match pinned '$expectedFile'." `
                    -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha -MetadataDeclared $true)
            }
            $expectedSha = (Get-CmaOptionalText $pinnedEntry 'sha256').ToLowerInvariant()
            if (-not [string]::IsNullOrWhiteSpace($expectedSha) -and ($nestedSha -ne $expectedSha)) {
                return (New-BaritoneCheckResult -Ok $false -Code 'baritone_runtime_mismatch' `
                    -Reason "Nested Baritone SHA-256 '$nestedSha' does not match pinned '$expectedSha'." `
                    -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha -MetadataDeclared $true)
            }
            $expectedVer = Get-CmaOptionalText $pinnedEntry 'version'
            if ($loaderName -ne 'fabric' -and -not [string]::IsNullOrWhiteSpace($expectedVer)) {
                $actualMetaVer = if ($declaredArtifactVersions.ContainsKey($nestedEntry)) { [string]$declaredArtifactVersions[$nestedEntry] } else { '' }
                if ([string]::IsNullOrWhiteSpace($actualMetaVer) -or ($actualMetaVer -cne $expectedVer)) {
                    $shown = if ([string]::IsNullOrWhiteSpace($actualMetaVer)) { '<missing>' } else { $actualMetaVer }
                    return (New-BaritoneCheckResult -Ok $false -Code 'baritone_metadata_mismatch' `
                        -Reason "META-INF/jarjar/metadata.json declares artifactVersion '$shown', expected pinned '$expectedVer'." `
                        -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha -MetadataDeclared $true)
                }
            }
            $pinVerified = $true
        }

        return (New-BaritoneCheckResult -Ok $true -Code '' -Reason '' `
            -TargetKey $targetKey -Kind $pinnedKind -Embedded $true -NestedEntry $nestedEntry -NestedFile $nestedFile -NestedSha256 $nestedSha `
            -MetadataDeclared $true -PinVerified $pinVerified)
    } catch {
        return (New-BaritoneCheckResult -Ok $false -Code 'invalid_jar' -Reason "Failed to inspect JAR $([System.IO.Path]::GetFileName($Path)): $($_.Exception.Message)" -TargetKey $targetKey)
    } finally {
        if ($null -ne $zip) { $zip.Dispose() }
        if ($null -ne $stream) { $stream.Dispose() }
    }
}
