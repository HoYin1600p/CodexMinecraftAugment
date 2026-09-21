function Get-CmaHistoryRoot {
    param([Parameter(Mandatory=$true)][string]$RepositoryRoot)
    . (Join-Path $PSScriptRoot '../agent/AgentLog.Common.ps1')
    $shadow = Get-CmaShadowWorkspace -RepositoryRoot $RepositoryRoot
    return Join-Path $shadow 'logs/client-runtime'
}

function Assert-CmaHistoryPrivacy {
    param([Parameter(Mandatory=$true)][string]$RepositoryRoot)
    $null = & (Join-Path $PSScriptRoot 'Test-CmaPrivatePaths.ps1') -RepositoryRoot $RepositoryRoot
    $history = Get-CmaHistoryRoot -RepositoryRoot $RepositoryRoot
    $repoPrefix = [IO.Path]::GetFullPath($RepositoryRoot).TrimEnd('/','\') + [IO.Path]::DirectorySeparatorChar
    if ([IO.Path]::GetFullPath($history).StartsWith($repoPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'CMA runtime/history must be outside the source repository.'
    }
    for ($ancestor = $history; $ancestor; $ancestor = Split-Path -Parent $ancestor) {
        if ((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'CMA runtime/history may not contain symlinks or junctions.'
        }
    }
}
