Set-StrictMode -Version Latest

function Get-CmaRepositoryRoot {
    param([string]$RepositoryRoot = '')
    if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
        return (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
    }
    return (Resolve-Path $RepositoryRoot).Path
}

function Get-CmaPackageStateRoot {
    if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        $base = $env:LOCALAPPDATA
    } elseif (-not [string]::IsNullOrWhiteSpace($env:XDG_STATE_HOME)) {
        $base = $env:XDG_STATE_HOME
    } else {
        $userProfile = [Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)
        if ([string]::IsNullOrWhiteSpace($userProfile)) { throw 'Cannot resolve a user state directory.' }
        $base = Join-Path $userProfile '.local\state'
    }
    return Join-Path $base 'CodexMinecraftAugment\package'
}

function Read-CmaJson {
    param([Parameter(Mandatory = $true)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $null }
    return Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
}

function Write-CmaJsonAtomic {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)]$Value
    )
    $parent = Split-Path -Parent ([System.IO.Path]::GetFullPath($Path))
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = Join-Path $parent ('.' + [System.IO.Path]::GetFileName($Path) + '.' + [Guid]::NewGuid().ToString('N') + '.tmp')
    [System.IO.File]::WriteAllText(
        $temporary,
        (($Value | ConvertTo-Json -Depth 50) + [Environment]::NewLine),
        [System.Text.UTF8Encoding]::new($false)
    )
    Move-Item -LiteralPath $temporary -Destination $Path -Force
}

function Get-CmaTreeFingerprint {
    param([Parameter(Mandatory = $true)][string]$Path)
    $root = [System.IO.Path]::GetFullPath((Resolve-Path $Path).Path).TrimEnd('\', '/')
    $prefixLength = $root.Length + 1
    $records = @()
    $normalizedTextExtensions = @('.json', '.md', '.ps1', '.txt', '.yaml', '.yml')
    foreach ($file in @(Get-ChildItem -LiteralPath $root -File -Recurse | Sort-Object FullName)) {
        $relative = $file.FullName.Substring($prefixLength).Replace('\', '/')
        if ($normalizedTextExtensions -contains $file.Extension.ToLowerInvariant()) {
            $text = [System.IO.File]::ReadAllText($file.FullName, [System.Text.Encoding]::UTF8)
            $normalized = $text.Replace("`r`n", "`n").Replace("`r", "`n")
            $contentBytes = [System.Text.Encoding]::UTF8.GetBytes($normalized)
            $contentSha = [System.Security.Cryptography.SHA256]::Create()
            try {
                $hash = ([BitConverter]::ToString($contentSha.ComputeHash($contentBytes))).Replace('-', '').ToLowerInvariant()
            } finally {
                $contentSha.Dispose()
            }
        } else {
            $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        }
        $records += "$relative|$hash"
    }
    $payload = [string]::Join("`n", $records)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
    } finally {
        $sha.Dispose()
    }
}

function Get-CmaPackageManifest {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot)
    $path = Join-Path $RepositoryRoot 'updates\manifest.json'
    $manifest = Read-CmaJson -Path $path
    if ($null -eq $manifest) { throw "CMA package manifest is missing: $path" }
    return $manifest
}

function Get-CmaPackageConfig {
    $stateRoot = Get-CmaPackageStateRoot
    $path = Join-Path $stateRoot 'config.json'
    $config = Read-CmaJson -Path $path
    if ($null -eq $config) {
        return [pscustomobject]@{
            schemaVersion = 1
            updateChannel = 'stable'
            jarInstallPolicy = ''
            instances = @()
        }
    }
    return $config
}

function Save-CmaPackageConfig {
    param([Parameter(Mandatory = $true)]$Config)
    Write-CmaJsonAtomic -Path (Join-Path (Get-CmaPackageStateRoot) 'config.json') -Value $Config
}

function Get-CmaPackageState {
    $path = Join-Path (Get-CmaPackageStateRoot) 'state.json'
    $state = Read-CmaJson -Path $path
    if ($null -eq $state) {
        return [pscustomobject]@{
            schemaVersion = 1
            lastLearnedSequence = 0
            installedSkillVersion = ''
            installedSkillFingerprint = ''
            installedClaudeSkillVersion = ''
            installedClaudeSkillFingerprint = ''
            repositoryRoot = ''
            pendingPackageSequence = 0
            updatedAt = ''
        }
    }
    return $state
}

function Save-CmaPackageState {
    param([Parameter(Mandatory = $true)]$State)
    $State.updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
    Write-CmaJsonAtomic -Path (Join-Path (Get-CmaPackageStateRoot) 'state.json') -Value $State
}

function Get-CmaUserSkillRoot {
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_USER_SKILLS_ROOT)) {
        return [System.IO.Path]::GetFullPath($env:CMA_USER_SKILLS_ROOT)
    }
    $userProfile = [Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)
    if ([string]::IsNullOrWhiteSpace($userProfile)) { throw 'Cannot resolve the user profile for skill installation.' }
    return Join-Path $userProfile '.agents\skills'
}

function Get-CmaClaudeSkillRoot {
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_CLAUDE_SKILLS_ROOT)) {
        return [System.IO.Path]::GetFullPath($env:CMA_CLAUDE_SKILLS_ROOT)
    }
    $userProfile = [Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)
    if ([string]::IsNullOrWhiteSpace($userProfile)) { throw 'Cannot resolve the user profile for Claude skill installation.' }
    return Join-Path $userProfile '.claude\skills'
}

# True when the manifest binds a Claude Code skill copy (absent in older manifests).
function Test-CmaClaudeSkillBound {
    param([Parameter(Mandatory = $true)]$Manifest)
    return ($Manifest.PSObject.Properties.Name -contains 'claudeSkill') -and ($null -ne $Manifest.claudeSkill)
}

function ConvertTo-CmaRemoteIdentity {
    param([Parameter(Mandatory = $true)][string]$Remote)
    $normalized = $Remote.Trim().TrimEnd('/').ToLowerInvariant()
    if ($normalized.EndsWith('.git')) { $normalized = $normalized.Substring(0, $normalized.Length - 4) }
    return $normalized
}

function Test-CmaOfficialRemote {
    param(
        [Parameter(Mandatory = $true)][string]$RepositoryRoot,
        [Parameter(Mandatory = $true)]$Manifest
    )
    $remote = (& git -C $RepositoryRoot remote get-url origin 2>$null | Select-Object -First 1)
    if ([string]::IsNullOrWhiteSpace($remote)) { return $false }
    $normalized = ConvertTo-CmaRemoteIdentity -Remote ([string]$remote)
    foreach ($allowed in @($Manifest.officialRemotes)) {
        $normalizedAllowed = ConvertTo-CmaRemoteIdentity -Remote ([string]$allowed)
        if ($normalized -eq $normalizedAllowed) { return $true }
    }
    return $false
}

function Get-CmaFeedEntries {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [int]$AfterSequence = 0
    )
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return @() }
    $entries = @()
    foreach ($line in Get-Content -LiteralPath $Path) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $entry = $line | ConvertFrom-Json
        if ([int]$entry.sequence -gt $AfterSequence) { $entries += $entry }
    }
    return $entries
}
