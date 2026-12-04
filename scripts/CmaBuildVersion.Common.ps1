# Shared Git build-version helper matching gradle/cma-version.gradle:
#   <mod_version>+<commitCount>.<shortSha>   (when mod_version has no '+' metadata yet)
#   <mod_version>.<commitCount>.<shortSha>   (when mod_version already has '+<mc>')
# Never appends a '.dirty' suffix; skips stamping outside a Git checkout.

function Get-CmaGitStamp {
    param([string]$RepositoryRoot)
    if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) { return '' }
    $gitMarker = Join-Path $RepositoryRoot '.git'
    if (-not (Test-Path -LiteralPath $gitMarker)) { return '' }
    try {
        $count = (& git -C $RepositoryRoot rev-list --count HEAD 2>$null)
        if ($LASTEXITCODE -ne 0) { return '' }
        $sha = (& git -C $RepositoryRoot rev-parse --short=7 HEAD 2>$null)
        if ($LASTEXITCODE -ne 0) { return '' }
        $countText = ([string]$count).Trim()
        $shaText = ([string]$sha).Trim()
        if ($countText -match '^\d+$' -and $shaText -match '^[0-9a-fA-F]{7,}$') {
            return "$countText.$shaText"
        }
    } catch {}
    return ''
}

function Format-CmaModVersion {
    param(
        [Parameter(Mandatory = $true)]
        [string]$BaseVersion,
        [string]$RepositoryRoot = '',
        [string]$Stamp = ''
    )
    $resolvedStamp = if (-not [string]::IsNullOrWhiteSpace($Stamp)) {
        if ($Stamp.Trim() -eq 'none') { '' } else { $Stamp.Trim() }
    } else {
        Get-CmaGitStamp -RepositoryRoot $RepositoryRoot
    }
    if ([string]::IsNullOrWhiteSpace($resolvedStamp)) {
        return $BaseVersion
    }
    if ($BaseVersion.EndsWith("+$resolvedStamp") -or $BaseVersion.EndsWith(".$resolvedStamp")) {
        return $BaseVersion
    }
    if ($BaseVersion.Contains('+')) {
        return "$BaseVersion.$resolvedStamp"
    }
    return "$BaseVersion+$resolvedStamp"
}
