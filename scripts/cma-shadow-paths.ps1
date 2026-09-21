function Get-CmaOperationalDirectory {
    param([Parameter(Mandatory=$true)][ValidatePattern('^[a-z0-9-]+$')][string]$Name)
    # Load in function scope: do not replace a caller's package-root resolver.
    . (Join-Path $PSScriptRoot 'agent/AgentLog.Common.ps1')
    $directory = Join-Path (Get-CmaShadowWorkspace) ('logs/' + $Name)
    [IO.Directory]::CreateDirectory($directory) | Out-Null
    return $directory
}
