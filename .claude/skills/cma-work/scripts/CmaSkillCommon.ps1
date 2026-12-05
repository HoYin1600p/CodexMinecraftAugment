# Shared by Get-CmaUpdates.ps1 and CmaGuiHelpers.ps1 (dot-source it). Resolves the canonical CMA checkout the same way
# Start-CmaWork.ps1 does, so these helpers work from the installed copy (~\.claude\skills\cma-work) as well as from
# the repository.
Set-StrictMode -Version Latest

function Test-CmaCheckoutRoot {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    return (Test-Path -LiteralPath (Join-Path $Path 'updates\manifest.json') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $Path 'scripts\agent\Start-CmaAgentSession.ps1') -PathType Leaf)
}

# Resolve a worktree remembered by the shared installer to the main checkout. Explicit roots remain explicit.
function Get-CmaCanonicalCheckoutRoot {
    param([Parameter(Mandatory = $true)][string]$Path)
    $common = & git -C $Path rev-parse --path-format=absolute --git-common-dir 2>$null
    if ($LASTEXITCODE -eq 0 -and $common) {
        $main = [System.IO.Path]::GetDirectoryName(([string]$common).TrimEnd('/', '\'))
        if (Test-CmaCheckoutRoot -Path $main) { return $main }
    }
    return [System.IO.Path]::GetFullPath($Path)
}

# Order: explicit path, CMA_ROOT, a checkout containing the current directory, the checkout holding this skill copy
# (repository use), then the repository path saved by the package installer (installed-copy use).
function Get-CmaCheckoutRoot {
    param([string]$Explicit = '')
    foreach ($label in @('explicit', 'CMA_ROOT')) {
        $value = if ($label -eq 'explicit') { $Explicit } else { $env:CMA_ROOT }
        if (-not [string]::IsNullOrWhiteSpace($value)) {
            if (-not (Test-CmaCheckoutRoot -Path $value)) { throw "Not a CMA checkout ($label): $value" }
            return [System.IO.Path]::GetFullPath($value)
        }
    }
    $candidate = [System.IO.DirectoryInfo]::new([System.IO.Path]::GetFullPath((Get-Location).Path))
    while ($null -ne $candidate) {
        if (Test-CmaCheckoutRoot -Path $candidate.FullName) { return $candidate.FullName }
        $candidate = $candidate.Parent
    }
    $bundled = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\..'))
    if (Test-CmaCheckoutRoot -Path $bundled) { return $bundled }
    $stateBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { $env:LOCALAPPDATA }
        elseif (-not [string]::IsNullOrWhiteSpace($env:XDG_STATE_HOME)) { $env:XDG_STATE_HOME }
        else { Join-Path ([Environment]::GetFolderPath([Environment+SpecialFolder]::UserProfile)) '.local\state' }
    $statePath = Join-Path $stateBase 'CodexMinecraftAugment\package\state.json'
    if (Test-Path -LiteralPath $statePath -PathType Leaf) {
        $saved = [string](Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json).repositoryRoot
        if (Test-CmaCheckoutRoot -Path $saved) { return Get-CmaCanonicalCheckoutRoot -Path $saved }
    }
    throw 'Cannot locate the CMA checkout. Run from inside it, set CMA_ROOT, or pass -CmaRoot / -RepositoryRoot.'
}

# The checkout's shadow workspace (verified identity marker), using the repository's own resolver.
function Get-CmaCheckoutShadowWorkspace {
    param([Parameter(Mandatory = $true)][string]$Root)
    . (Join-Path $Root 'scripts\agent\AgentLog.Common.ps1')
    return Get-CmaShadowWorkspace -RepositoryRoot $Root
}
