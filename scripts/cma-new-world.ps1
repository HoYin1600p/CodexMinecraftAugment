[CmdletBinding()]
param(
    # Name of the new world. The save folder gets a unique name derived from it.
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$WorldName,
    # Prism display name or folder id. Defaults to $env:CMA_DEFAULT_INSTANCE when omitted.
    [Alias('InstanceName')]
    [string]$Instance = '',
    [ValidateRange(30, 7200)]
    [int]$TimeoutSeconds = 900,
    # Optional Prism Launcher data directory override (forwarded to cma-fast-session.ps1 and cma-agent.ps1).
    [string]$PrismRoot = '',
    # Skip the standard test-world rules (peaceful, no daylight or weather cycle, noon, clear weather).
    [switch]$NoWorldDefaults
)

# Creates and enters a new singleplayer test world: creative, cheats on, superflat. Launches the instance when it is
# not running (through cma-fast-session.ps1 ready), uses the title screen of a running client, and refuses while a
# world is already open. Other settings: use cma-fast-session.ps1 ready -CreateWorldName -CreateWorldOptionsJson.
# Then applies the standard test-world rules: difficulty peaceful, daylight and weather
# cycles off, time noon, clear weather. Minecraft 1.21.11+ renamed the cycle game rules (advance_time,
# advance_weather), so each rule tries the new name and falls back to the old one.
$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($Instance)) {
    if (-not [string]::IsNullOrWhiteSpace($env:CMA_DEFAULT_INSTANCE)) {
        $Instance = $env:CMA_DEFAULT_INSTANCE
    } else {
        throw 'Specify -Instance <name> or set CMA_DEFAULT_INSTANCE before running cma-new-world.ps1.'
    }
}
if ([string]::IsNullOrWhiteSpace($WorldName)) { throw 'WorldName must not be empty.' }

$options = '{"worldType":"flat","gameMode":"creative","cheats":true}'
$fastSessionArgs = @(
    'ready',
    '-InstanceName', $Instance,
    '-CreateWorldName', $WorldName.Trim(),
    '-CreateWorldOptionsJson', $options,
    '-LaunchTimeoutSeconds', "$TimeoutSeconds",
    '-WorldTimeoutSeconds', "$TimeoutSeconds"
)
if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
    $fastSessionArgs += @('-PrismRoot', $PrismRoot)
}
$fastSessionRaw = (& pwsh -NoProfile -File (Join-Path $PSScriptRoot 'cma-fast-session.ps1') @fastSessionArgs) | Out-String
$fastSessionExit = [int]$LASTEXITCODE
if (-not [string]::IsNullOrWhiteSpace($fastSessionRaw)) {
    Write-Host $fastSessionRaw.TrimEnd()
}
$launchedBySession = $false
$launchedProcess = $null
if ($fastSessionExit -eq 0 -and -not [string]::IsNullOrWhiteSpace($fastSessionRaw)) {
    try {
        $fsReport = $fastSessionRaw | ConvertFrom-Json
        if ($null -ne $fsReport -and $fsReport.PSObject.Properties['launched'] -and [bool]$fsReport.launched) {
            $launchedBySession = $true
            if ($fsReport.PSObject.Properties['launchedProcess'] -and $null -ne $fsReport.launchedProcess) {
                $lpStart = if ($fsReport.launchedProcess.startTimeUtc -is [DateTime]) {
                    $fsReport.launchedProcess.startTimeUtc.ToUniversalTime().ToString('o')
                } else {
                    [string]$fsReport.launchedProcess.startTimeUtc
                }
                $launchedProcess = [ordered]@{
                    processId    = [int]$fsReport.launchedProcess.processId
                    startTimeUtc = $lpStart
                }
            }
        }
    } catch { }
}
if ($fastSessionExit -ne 0) { exit $fastSessionExit }
if ($NoWorldDefaults) {
    $result = [ordered]@{
        worldDefaults   = 'skipped'
        failed          = @()
        launched        = $launchedBySession
        launchedProcess = $launchedProcess
    }
    $result | ConvertTo-Json -Compress -Depth 6
    exit 0
}

$agent = Join-Path $PSScriptRoot 'cma-agent.ps1'
function Invoke-WorldCommand([string]$Command) {
    $json = ConvertTo-Json -Compress -InputObject ([ordered]@{ command = $Command })
    $agentArgs = @(
        'do',
        '-InstanceName', $Instance,
        '-Action', 'command',
        '-ArgumentsJson', $json,
        '-WallTimeoutSeconds', '60'
    )
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
        $agentArgs += @('-PrismRoot', $PrismRoot)
    }
    $output = & pwsh -NoProfile -File $agent @agentArgs 2>&1 | Out-String
    return ($LASTEXITCODE -eq 0 -and $output -match '"status"\s*:\s*"SUCCEEDED"')
}
# Each entry lists alternatives; the first that succeeds wins. The world may still be loading right after ready.
$rules = @(
    @('difficulty peaceful'),
    @('gamerule advance_time false', 'gamerule doDaylightCycle false'),
    @('gamerule advance_weather false', 'gamerule doWeatherCycle false'),
    @('time set noon', 'time set 6000'),
    @('weather clear')
)
# 26.2+ world clocks also need /time pause; older versions have no such command, so it is optional.
$optional = @('time pause')
$failed = @()
foreach ($alternatives in $rules) {
    $applied = $false
    for ($attempt = 0; $attempt -lt 10 -and -not $applied; $attempt++) {
        foreach ($command in $alternatives) {
            if (Invoke-WorldCommand $command) { $applied = $true; break }
        }
        if (-not $applied) { Start-Sleep -Seconds 3 }
    }
    if (-not $applied) { $failed += $alternatives[0] }
}
# After time set noon, so the clock stops at noon.
foreach ($command in $optional) { $null = Invoke-WorldCommand $command }
$result = [ordered]@{
    worldDefaults   = $(if ($failed.Count) { 'partial' } else { 'applied' })
    failed          = $failed
    launched        = $launchedBySession
    launchedProcess = $launchedProcess
}
$result | ConvertTo-Json -Compress -Depth 6
exit $(if ($failed.Count) { 1 } else { 0 })
