[CmdletBinding()]
param(
    # New Claude skill version. Default: increment the last numeric segment of the current version (…-linux.4 -> …-linux.5).
    [string]$Version = '',
    [string]$RepositoryRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) { $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path }
$manifestPath = Join-Path $RepositoryRoot 'updates/manifest.json'
$manifestText = [System.IO.File]::ReadAllText($manifestPath)
$manifest = $manifestText | ConvertFrom-Json
if (-not (Test-CmaClaudeSkillBound -Manifest $manifest)) { throw 'updates/manifest.json does not bind a claudeSkill entry.' }
$skillRoot = Join-Path $RepositoryRoot ([string]$manifest.claudeSkill.path)
$skillFile = Join-Path $skillRoot 'SKILL.md'
$skillText = [System.IO.File]::ReadAllText($skillFile)

$versionPattern = '(?m)^(  skill-version: ")([^"]+)(")'
$current = [regex]::Match($skillText, $versionPattern)
if (-not $current.Success) { throw "No skill-version line found in $skillFile." }
if ([string]::IsNullOrWhiteSpace($Version)) {
    $trailingNumber = [regex]::Match($current.Groups[2].Value, '^(.*?)(\d+)$')
    if (-not $trailingNumber.Success) { throw "Cannot increment version '$($current.Groups[2].Value)'; pass -Version." }
    $Version = $trailingNumber.Groups[1].Value + ([int]$trailingNumber.Groups[2].Value + 1)
}
if ($Version -notmatch '^[0-9A-Za-z.+-]+$') { throw "Invalid skill version '$Version'." }

$skillText = [regex]::Replace($skillText, $versionPattern, { param($match) $match.Groups[1].Value + $Version + $match.Groups[3].Value })
[System.IO.File]::WriteAllText($skillFile, $skillText, [System.Text.UTF8Encoding]::new($false))
$fingerprint = Get-CmaTreeFingerprint -Path $skillRoot

$blockMatch = [regex]::Match($manifestText, '(?s)"claudeSkill":\s*\{.*?\}')
if (-not $blockMatch.Success) { throw 'Cannot locate the claudeSkill block in updates/manifest.json.' }
$block = $blockMatch.Value
$block = [regex]::Replace($block, '("version":\s*")[^"]+(")', { param($match) $match.Groups[1].Value + $Version + $match.Groups[2].Value })
$block = [regex]::Replace($block, '("sha256":\s*")[0-9a-fA-F]+(")', { param($match) $match.Groups[1].Value + $fingerprint + $match.Groups[2].Value })
$manifestText = $manifestText.Substring(0, $blockMatch.Index) + $block + $manifestText.Substring($blockMatch.Index + $blockMatch.Length)
$null = $manifestText | ConvertFrom-Json
[System.IO.File]::WriteAllText($manifestPath, $manifestText, [System.Text.UTF8Encoding]::new($false))

[ordered]@{ previousVersion = $current.Groups[2].Value; version = $Version; sha256 = $fingerprint } | ConvertTo-Json
