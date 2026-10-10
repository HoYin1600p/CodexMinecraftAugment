[CmdletBinding()]
param(
    # Name of the new world. The save folder gets a unique name derived from it.
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$WorldName,
    # Prism display name or folder id. Defaults to $env:CMA_DEFAULT_INSTANCE, then 'CMA Remastered'.
    [Alias('InstanceName')]
    [string]$Instance = '',
    [ValidateRange(30, 7200)]
    [int]$TimeoutSeconds = 900
)

# Creates and enters a new singleplayer test world: creative, cheats on, superflat. Launches the instance when it is
# not running (through cma-fast-session.ps1 ready), uses the title screen of a running client, and refuses while a
# world is already open. Other settings: use cma-fast-session.ps1 ready -CreateWorldName -CreateWorldOptionsJson.
$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($Instance)) {
    $Instance = if (-not [string]::IsNullOrWhiteSpace($env:CMA_DEFAULT_INSTANCE)) { $env:CMA_DEFAULT_INSTANCE } else { 'CMA Remastered' }
}
if ([string]::IsNullOrWhiteSpace($WorldName)) { throw 'WorldName must not be empty.' }

$options = '{"worldType":"flat","gameMode":"creative","cheats":true}'
& pwsh -NoProfile -File (Join-Path $PSScriptRoot 'cma-fast-session.ps1') ready -InstanceName $Instance `
    -CreateWorldName $WorldName.Trim() -CreateWorldOptionsJson $options `
    -LaunchTimeoutSeconds $TimeoutSeconds -WorldTimeoutSeconds $TimeoutSeconds
exit $LASTEXITCODE
