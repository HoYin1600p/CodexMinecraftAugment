[CmdletBinding()]
param(
    [ValidateSet('automatic', 'ask')]
    [string]$JarInstallPolicy = 'automatic',
    [ValidateSet('stable', 'development')]
    [string]$UpdateChannel = 'stable',
    [string[]]$InstanceName = @(),
    [string]$PrismRoot = '',
    [switch]$ReplaceInstances
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
# Under pwsh -File "A,B" arrives as one string.
$InstanceName = @(Split-CmaListParameter $InstanceName)

$config = Get-CmaPackageConfig
$config.jarInstallPolicy = $JarInstallPolicy
$config.updateChannel = $UpdateChannel

$instances = @()
if (-not $ReplaceInstances) { $instances = @($config.instances) }
foreach ($name in $InstanceName) {
    if ([string]::IsNullOrWhiteSpace($name)) { continue }
    $instances = @($instances | Where-Object { [string]$_.name -ne $name })
    $instances += [pscustomobject]@{
        name = $name
        prismRoot = $PrismRoot
    }
}
$config.instances = @($instances)
Save-CmaPackageConfig -Config $config
$config | ConvertTo-Json -Depth 20
