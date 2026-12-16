[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    [switch]$AllowNonOfficialRemote
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot 'CmaEditionJars.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
if ([int]$manifest.schemaVersion -ne 1) { throw 'Unsupported CMA package manifest schema.' }
if ([int]$manifest.sequence -lt 1) { throw 'Package sequence must be positive.' }
$officialRemote = Test-CmaOfficialRemote -RepositoryRoot $root -Manifest $manifest
if (-not $officialRemote -and -not $AllowNonOfficialRemote) {
    throw 'Repository origin does not match an official remote in the package manifest.'
}

$null = & (Join-Path $root 'scripts/history/Test-CmaPrivatePaths.ps1') -RepositoryRoot $root

$jarPath = Join-Path $root ([string]$manifest.mod.jarPath)
if ([System.IO.Path]::GetFileName($jarPath) -match '-slim\.jar$') { throw 'Package manifest points to a slim JAR.' }
if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) { throw "Package JAR is missing: $jarPath" }
$jarHash = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()
if ($jarHash -ne ([string]$manifest.mod.sha256).ToLowerInvariant()) { throw 'Package JAR hash does not match manifest.' }

$runtimesPath = Join-Path $root 'third_party/baritone/runtimes.json'
$enforceNestedBaritone = Test-Path -LiteralPath $runtimesPath -PathType Leaf
if ($enforceNestedBaritone) {
    $rootBaritone = Get-CmaJarNestedBaritone -Path $jarPath -MinecraftVersion '1.18.2' -Loader 'forge' -IsRoot -RuntimesPath $runtimesPath
    if (-not $rootBaritone.ok) {
        throw "Root package JAR failed nested Baritone verification ($($rootBaritone.code)): $($rootBaritone.reason)"
    }
}

# mod.editions (optional; older manifests describe only the Forge 1.18.2 jar above): one jar per Minecraft
# version and loader, each present on disk with the recorded SHA-256.
$editionSummaries = @()
$editionsProperty = $manifest.mod.PSObject.Properties['editions']
if ($null -ne $editionsProperty -and $null -ne $editionsProperty.Value) {
    $seen = @{}
    foreach ($edition in @(Get-CmaManifestEditions -Manifest $manifest)) {
        $label = "mod.editions entry '$($edition.loader) $($edition.minecraftVersion)'"
        if ([string]::IsNullOrWhiteSpace($edition.minecraftVersion)) { throw "$label has no minecraftVersion." }
        if ($edition.loader -notin @('forge', 'neoforge', 'fabric')) { throw "$label has an unsupported loader." }
        if ([string]::IsNullOrWhiteSpace($edition.modVersion)) { throw "$label has no modVersion." }
        if ($edition.sha256 -notmatch '^[0-9a-f]{64}$') { throw "$label has no valid sha256." }
        $key = "$($edition.loader)|$($edition.minecraftVersion)"
        if ($seen.ContainsKey($key)) { throw "mod.editions lists $($edition.loader) $($edition.minecraftVersion) twice." }
        $seen[$key] = $true
        if ([System.IO.Path]::GetFileName($edition.jarPath) -match '-slim\.jar$') { throw "$label points to a slim JAR." }
        $editionJar = Join-Path $root $edition.jarPath
        if (-not (Test-Path -LiteralPath $editionJar -PathType Leaf)) { throw "$label JAR is missing: $editionJar" }
        if ((Get-FileHash -LiteralPath $editionJar -Algorithm SHA256).Hash.ToLowerInvariant() -ne $edition.sha256) {
            throw "$label JAR hash does not match manifest."
        }
        if ($enforceNestedBaritone) {
            $isRootEdition = ($edition.minecraftVersion -eq '1.18.2' -and $edition.loader -eq 'forge')
            $edBaritone = Get-CmaJarNestedBaritone -Path $editionJar -MinecraftVersion $edition.minecraftVersion -Loader $edition.loader -IsRoot:$isRootEdition -RuntimesPath $runtimesPath
            if (-not $edBaritone.ok) {
                throw "$label failed nested Baritone verification ($($edBaritone.code)): $($edBaritone.reason)"
            }
        }
        foreach ($requirement in @($edition.requires)) {
            if ($null -eq $requirement -or [string]::IsNullOrWhiteSpace([string]$requirement.modId)) { throw "$label has a requires entry without modId." }
        }
        $editionSummaries += [ordered]@{ minecraftVersion = $edition.minecraftVersion; loader = $edition.loader; modVersion = $edition.modVersion; jarPath = $edition.jarPath }
    }
    $legacy = Find-CmaEdition -Manifest $manifest -MinecraftVersion '1.18.2' -Loader 'forge'
    if ($null -eq $legacy) { throw 'mod.editions must include the Forge 1.18.2 build that mod.jarPath describes.' }
    if ($legacy.jarPath -ne [string]$manifest.mod.jarPath -or $legacy.sha256 -ne ([string]$manifest.mod.sha256).ToLowerInvariant()) {
        throw 'The Forge 1.18.2 mod.editions entry does not match mod.jarPath / mod.sha256.'
    }
}

$skillPath = Join-Path $root ([string]$manifest.skill.path)
if (-not (Test-Path -LiteralPath (Join-Path $skillPath 'SKILL.md') -PathType Leaf)) { throw 'Package skill is missing SKILL.md.' }
$skillHash = Get-CmaTreeFingerprint -Path $skillPath
if ($skillHash -ne ([string]$manifest.skill.sha256).ToLowerInvariant()) { throw 'Package skill fingerprint does not match manifest.' }
$skillText = Get-Content -LiteralPath (Join-Path $skillPath 'SKILL.md') -Raw
if ($skillText -notmatch ('skill-version:\s*["'']?' + [regex]::Escape([string]$manifest.skill.version))) {
    throw 'SKILL.md version does not match the package manifest.'
}

$claudeSkillHash = ''
if (Test-CmaClaudeSkillBound -Manifest $manifest) {
    $claudeEntry = $manifest.claudeSkill
    if ([string]::IsNullOrWhiteSpace([string]$claudeEntry.name) -or [string]$claudeEntry.name -ne [string]$manifest.skill.name) {
        throw 'Package Claude skill must use the same skill name as the Codex skill.'
    }
    $claudePath = Join-Path $root ([string]$claudeEntry.path)
    if (-not (Test-Path -LiteralPath (Join-Path $claudePath 'SKILL.md') -PathType Leaf)) { throw 'Package Claude skill is missing SKILL.md.' }
    $claudeSkillHash = Get-CmaTreeFingerprint -Path $claudePath
    if ($claudeSkillHash -ne ([string]$claudeEntry.sha256).ToLowerInvariant()) { throw 'Package Claude skill fingerprint does not match manifest.' }
    $claudeText = Get-Content -LiteralPath (Join-Path $claudePath 'SKILL.md') -Raw
    if ($claudeText -notmatch ('skill-version:\s*["'']?' + [regex]::Escape([string]$claudeEntry.version) + '["'']?\s*(\r?\n|$)')) {
        throw 'Claude SKILL.md version does not match the package manifest.'
    }
}

$feedPath = Join-Path $root ([string]$manifest.feedPath)
$entries = @(Get-CmaFeedEntries -Path $feedPath)
if ($entries.Count -eq 0) { throw 'Update feed must contain at least one entry.' }
$previous = 0
foreach ($entry in $entries) {
    if ([int]$entry.sequence -le $previous) { throw 'Update feed sequences must be strictly increasing.' }
    $previous = [int]$entry.sequence
}
if ($previous -ne [int]$manifest.sequence) { throw 'Manifest sequence does not match the newest update-feed entry.' }

$gapPath = Join-Path $root 'limitations\windows-control-gaps.jsonl'
if (Test-Path -LiteralPath $gapPath -PathType Leaf) {
    foreach ($line in Get-Content -LiteralPath $gapPath) {
        if (-not [string]::IsNullOrWhiteSpace($line)) { $null = $line | ConvertFrom-Json }
    }
}

[ordered]@{
    schemaVersion = 1
    valid = $true
    officialRemote = $officialRemote
    packageVersion = [string]$manifest.packageVersion
    sequence = [int]$manifest.sequence
    modVersion = [string]$manifest.mod.version
    skillVersion = [string]$manifest.skill.version
    jarSha256 = $jarHash
    editions = @($editionSummaries)
    skillSha256 = $skillHash
    claudeSkillSha256 = $claudeSkillHash
} | ConvertTo-Json -Depth 10
