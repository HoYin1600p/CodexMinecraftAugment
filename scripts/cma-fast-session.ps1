[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('ready', 'run')]
    [string]$Operation,
    [Parameter(Mandatory = $true)]
    [string]$InstanceName,
    [string]$GameRoot = '',
    [ValidateRange(0, 65535)]
    [int]$Port = 0,
    [string]$SequencePath = '',
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$RuntimeDirectory = '',
    [ValidateRange(30, 1800)]
    [int]$LaunchTimeoutSeconds = 900,
    [ValidateRange(30, 1800)]
    [int]$WorldTimeoutSeconds = 900,
    [string]$WorldName = '',
    [string]$WorldFolderId = '',
    [ValidateRange(-1, 2147483647)]
    [int]$WorldIndex = -1,
    # ready: create a new world with screen.create_world instead of entering a saved one. Mutually exclusive with
    # -WorldName / -WorldFolderId / -WorldIndex / -MenuOnly. Options (JSON object): gameMode survival|creative|adventure|spectator,
    # cheats bool, worldType default|flat|large_biomes|amplified|debug, seed string, generateStructures bool.
    [string]$CreateWorldName = '',
    [string]$CreateWorldOptionsJson = '',
    # true/false/1/0 (also $true/$false). [object] so the value binds under pwsh -File, where it arrives as a string.
    [object]$EnterOnlyWorld = $true,
    [object]$KeepForeground = $false,
    # Stay at the current menu (for example the title screen) without entering a world.
    [switch]$MenuOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$EnterOnlyWorld = ConvertTo-CmaBool -Value $EnterOnlyWorld -Name 'EnterOnlyWorld'
$KeepForeground = ConvertTo-CmaBool -Value $KeepForeground -Name 'KeepForeground'
if ($MenuOnly) {
    if (-not [string]::IsNullOrWhiteSpace($WorldName) -or -not [string]::IsNullOrWhiteSpace($WorldFolderId) -or $WorldIndex -ge 0) {
        throw 'MenuOnly cannot be combined with WorldName, WorldFolderId or WorldIndex.'
    }
    if ($PSBoundParameters.ContainsKey('EnterOnlyWorld') -and $EnterOnlyWorld) {
        throw 'MenuOnly cannot be combined with -EnterOnlyWorld $true.'
    }
}
$createWorld = -not [string]::IsNullOrWhiteSpace($CreateWorldName)
$createWorldArguments = [ordered]@{}
if ($createWorld) {
    if ($MenuOnly -or -not [string]::IsNullOrWhiteSpace($WorldName) -or -not [string]::IsNullOrWhiteSpace($WorldFolderId) -or $WorldIndex -ge 0) {
        throw 'CreateWorldName cannot be combined with WorldName, WorldFolderId, WorldIndex or MenuOnly: choose either an existing world or a new one.'
    }
    if ($PSBoundParameters.ContainsKey('EnterOnlyWorld') -and -not $EnterOnlyWorld) {
        throw 'CreateWorldName enters the new world; it cannot be combined with -EnterOnlyWorld false.'
    }
    if ($CreateWorldName -match '[\x00-\x1F]') { throw 'CreateWorldName must not contain control characters.' }
    $createWorldArguments.name = $CreateWorldName.Trim()
    if (-not [string]::IsNullOrWhiteSpace($CreateWorldOptionsJson)) {
        try { $createOptions = ConvertFrom-Json -InputObject $CreateWorldOptionsJson -AsHashtable } catch { throw "CreateWorldOptionsJson is not valid JSON: $($_.Exception.Message)" }
        if ($createOptions -isnot [System.Collections.IDictionary]) { throw 'CreateWorldOptionsJson must be a JSON object, for example {"gameMode":"creative","cheats":true}.' }
        $enumOptions = @{
            gameMode = @('survival', 'creative', 'adventure', 'spectator')
            worldType = @('default', 'flat', 'large_biomes', 'amplified', 'debug')
        }
        foreach ($key in @($createOptions.Keys | Sort-Object)) {
            $value = $createOptions[$key]
            switch ($key) {
                { $_ -in 'gameMode', 'worldType' } {
                    $text = ([string]$value).Trim().ToLowerInvariant()
                    if ($text -notin $enumOptions[$key]) { throw "CreateWorldOptionsJson $key must be one of: $($enumOptions[$key] -join ', ')." }
                    $createWorldArguments[$key] = $text
                }
                { $_ -in 'cheats', 'generateStructures' } { $createWorldArguments[$key] = ConvertTo-CmaBool -Value $value -Name "CreateWorldOptionsJson.$key" }
                'seed' {
                    if ($value -isnot [string] -and $value -isnot [int] -and $value -isnot [long]) { throw 'CreateWorldOptionsJson seed must be a string or an integer.' }
                    $createWorldArguments.seed = [string]$value
                }
                default { throw "CreateWorldOptionsJson has an unsupported option '$key'; supported: gameMode, cheats, worldType, seed, generateStructures." }
            }
        }
    }
} elseif (-not [string]::IsNullOrWhiteSpace($CreateWorldOptionsJson)) {
    throw 'CreateWorldOptionsJson needs -CreateWorldName.'
}
$script:createdWorld = $null
$enterWorld = $EnterOnlyWorld -and -not $MenuOnly -and -not $createWorld
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$prismControl = Join-Path $PSScriptRoot 'prism-codex.ps1'
# CMA_STARTUP_DIAGNOSTICS_SCRIPT replaces the diagnostics script (tests only).
$startupDiagnosticsScript = if ([string]::IsNullOrWhiteSpace($env:CMA_STARTUP_DIAGNOSTICS_SCRIPT)) {
    Join-Path $PSScriptRoot 'cma-startup-diagnostics.ps1'
} else { $env:CMA_STARTUP_DIAGNOSTICS_SCRIPT }
$resolvedInstancePath = ''
if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    $PrismRoot = Get-CmaDefaultPrismRoot
}
$PrismRoot = [System.IO.Path]::GetFullPath($PrismRoot)
if ([string]::IsNullOrWhiteSpace($GameRoot)) {
    $resolved = (& $prismControl resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
    $GameRoot = [string]$resolved.instance.gameRoot
    $resolvedInstanceId = [string]$resolved.instance.instanceId
    $resolvedInstancePath = [string]$resolved.instance.instancePath
} else {
    $resolvedInstanceId = $InstanceName
}
$GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
if ($Port -eq 0) {
    $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
    if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
        try {
            $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
            $registryPid = [int]$registry.processId
            if ($registryPid -gt 0 -and $null -ne (Get-Process -Id $registryPid -ErrorAction SilentlyContinue)) {
                $address = [string]$registry.bridge.address
                if ($address -match ':(\d+)$') {
                    $Port = [int]$Matches[1]
                }
            }
        } catch {}
    }
    if ($Port -eq 0) {
        $configPath = Join-Path $GameRoot 'config/cma/cma-client.toml'
        if (Test-Path -LiteralPath $configPath -PathType Leaf) {
            $match = Select-String -LiteralPath $configPath -Pattern '^\s*port\s*=\s*(\d+)\s*$' | Select-Object -First 1
            if ($null -ne $match) {
                $Port = [int]$match.Matches[0].Groups[1].Value
            }
        }
    }
    if ($Port -eq 0) { $Port = 47653 }
}
if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) {
    $PrismLauncher = [System.IO.Path]::GetFullPath($PrismLauncher)
}
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $RuntimeDirectory = Get-CmaOperationalDirectory -Name 'fast-session-runtime'
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$sessionId = "{0}-{1}" -f [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'), ([Guid]::NewGuid().ToString('N'))
$sessionDirectory = Join-Path $RuntimeDirectory $sessionId
$logPath = Join-Path $sessionDirectory 'events.jsonl'
$resultPath = Join-Path $sessionDirectory 'result.json'
$tokenPath = Join-Path $GameRoot 'config/cma/bridge-token.txt'
$baseUrl = "http://127.0.0.1:$Port"
$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')
$script:bridgeToken = ''
$script:focusRequirements = @{}
$script:attemptStartedUtc = $null
$script:logBaseline = $null
$script:observedGameProcessId = 0
$script:waitingForBridge = $false
$script:startupDiagnostics = $null

New-Item -ItemType Directory -Path $sessionDirectory -Force | Out-Null

if (Test-CmaWindowsPlatform) {
    Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class CmaFastSessionWindow {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
}
"@
}

function Write-SessionEvent {
    param([string]$Type, [string]$Message, $Data = $null)
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $logPath -Value ($record | ConvertTo-Json -Depth 50 -Compress) -Encoding UTF8
}

function Write-AtomicJson {
    param([string]$Path, $Value)
    $temporary = "$Path.$([Guid]::NewGuid().ToString('N')).tmp"
    [System.IO.File]::WriteAllText(
        $temporary,
        ($Value | ConvertTo-Json -Depth 50),
        [System.Text.UTF8Encoding]::new($false)
    )
    Move-Item -LiteralPath $temporary -Destination $Path -Force
}

function Get-Token {
    if (-not [string]::IsNullOrWhiteSpace($script:bridgeToken)) {
        return $script:bridgeToken
    }
    if (-not (Test-Path -LiteralPath $tokenPath -PathType Leaf)) {
        throw "CMA bridge token is not available: $tokenPath"
    }
    $token = (Get-Content -LiteralPath $tokenPath -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') {
        throw "Malformed CMA bridge token file: $tokenPath"
    }
    $script:bridgeToken = $token
    return $script:bridgeToken
}

function Invoke-Bridge {
    param([string]$Method, [string]$Path, $Body = $null, [int]$TimeoutSeconds = 30)
    $parameters = @{
        Uri = $baseUrl + $Path
        Method = $Method
        Headers = @{ Authorization = "Bearer $(Get-Token)"; Accept = 'application/json' }
        TimeoutSec = $TimeoutSeconds
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body | ConvertTo-Json -Depth 50 -Compress
    }
    # The bridge limits POSTs per fixed 60 s window (default 240) and sends no Retry-After. Long sequences wait for
    # the window to reset instead of failing part-way; resubmitting is safe because request IDs are idempotent.
    $rateLimitDeadline = [DateTimeOffset]::UtcNow.AddSeconds(75)
    while ($true) {
        try {
            return Invoke-RestMethod @parameters
        } catch {
            $response = $_.Exception.PSObject.Properties['Response']
            $status = if ($null -ne $response -and $null -ne $response.Value) { [int]$response.Value.StatusCode } else { 0 }
            if ($status -ne 429 -or [DateTimeOffset]::UtcNow -ge $rateLimitDeadline) { throw }
            Write-SessionEvent 'bridge.rate_limited' "$Method $Path" @{ retryInSeconds = 5 }
            Start-Sleep -Seconds 5
        }
    }
}

function Test-BridgeReady {
    try {
        $status = Invoke-Bridge GET '/v1/status' $null 2
        return $status.running
    } catch {
        return $false
    }
}

# Read-only: the diagnostics script never accepts, dismisses, closes or kills anything it reports. Crash and log
# evidence is assessed only for a launch this session submitted; an existing instance gets updater/setup checks.
function Get-StartupDiagnostics {
    $arguments = @{
        GameRoot = $GameRoot
        Format = 'Object'
    }
    if ($null -ne $script:attemptStartedUtc) {
        $arguments.AttemptStartedUtc = $script:attemptStartedUtc.ToString('o')
        if ($null -ne $script:logBaseline) { $arguments.LogBaseline = $script:logBaseline }
    }
    if (-not [string]::IsNullOrWhiteSpace($resolvedInstancePath)) {
        $arguments.InstancePath = $resolvedInstancePath
    }
    if ($script:observedGameProcessId -gt 0) {
        $arguments.ObservedGameProcessId = $script:observedGameProcessId
    }
    $result = & $startupDiagnosticsScript @arguments
    # Remember the game JVM of this attempt so a later probe can tell that it exited during startup.
    if ($null -ne $result -and $result.updater.gameProcess.state -eq 'running') {
        $script:observedGameProcessId = [int]$result.updater.gameProcess.processId
    }
    return $result
}

function Wait-Bridge {
    param([int]$TimeoutSeconds)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    $delay = 50
    $nextProbe = [DateTimeOffset]::UtcNow.AddSeconds(2)
    do {
        if (Test-BridgeReady) {
            return Invoke-Bridge GET '/v1/status'
        }
        if ([DateTimeOffset]::UtcNow -ge $nextProbe) {
            $nextProbe = [DateTimeOffset]::UtcNow.AddSeconds(3)
            $probe = $null
            try {
                $probe = Get-StartupDiagnostics
            } catch {
                Write-SessionEvent 'startup.diagnostics.error' "Startup diagnostics failed ($($_.Exception.GetType().Name))" $null
            }
            if ($null -ne $probe -and [bool]$probe.stopWaiting) {
                $script:startupDiagnostics = $probe
                Write-SessionEvent 'startup.diagnostics' ([string]$probe.state) $probe
                throw "Stopped waiting for CMA bridge at ${baseUrl}: $($probe.reason)"
            }
        }
        Start-Sleep -Milliseconds $delay
        $delay = [Math]::Min(1000, [Math]::Max(100, $delay * 2))
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out waiting for CMA bridge at $baseUrl"
}

function Get-MinecraftProcess {
    $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
    if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
        try {
            $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
            $registryPid = [int]$registry.processId
            if ([bool]$registry.processActive -and $registryPid -gt 0) {
                $registered = Get-Process -Id $registryPid -ErrorAction SilentlyContinue
                # Only Windows exposes a native window handle; elsewhere the live registered process is the window owner.
                if ($null -ne $registered -and (-not (Test-CmaWindowsPlatform) -or $registered.MainWindowHandle -ne 0)) {
                    return $registered
                }
            }
        } catch {}
    }
    $gameRootNeedle = $GameRoot.Replace('\', '\\')
    $candidates = @(Get-CmaJavaProcesses |
        Where-Object { $_.CommandLine -like "*$GameRoot*" -or $_.CommandLine -like "*$gameRootNeedle*" })
    if ($candidates.Count -eq 0) {
        if (-not (Test-CmaWindowsPlatform)) {
            return $null
        }
        $visible = @(Get-Process -Name java, javaw -ErrorAction SilentlyContinue |
            Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle -like 'Minecraft*1.18.2*' })
        if ($visible.Count -eq 1) {
            return $visible[0]
        }
        return $null
    }
    $process = Get-Process -Id $candidates[0].ProcessId -ErrorAction SilentlyContinue
    return $process
}

function Wait-MinecraftWindow {
    param([int]$TimeoutSeconds = 30)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        $process = Get-MinecraftProcess
        if ($null -ne $process -and (-not (Test-CmaWindowsPlatform) -or $process.MainWindowHandle -ne 0)) {
            return $process
        }
        Start-Sleep -Milliseconds 250
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    return $null
}

function Set-MinecraftForeground {
    param([switch]$Required)
    if (-not $KeepForeground -and -not $Required) {
        return
    }
    $process = Wait-MinecraftWindow
    if (-not (Test-CmaWindowsPlatform)) {
        Set-DesktopMinecraftForeground -Process $process -Required:$Required
        return
    }
    if ($null -eq $process -or $process.MainWindowHandle -eq 0) {
        throw "Unable to identify the Minecraft window for $InstanceName"
    }
    [void][CmaFastSessionWindow]::ShowWindowAsync($process.MainWindowHandle, 9)
    [void][CmaFastSessionWindow]::SetForegroundWindow($process.MainWindowHandle)
}

function Test-RegisteredWindowFocused {
    try {
        $registry = Get-Content -LiteralPath (Get-CmaRuntimeRegistryPath -GameRoot $GameRoot) -Raw | ConvertFrom-Json
        return [bool]$registry.windowFocused
    } catch {
        return $false
    }
}

function Set-DesktopMinecraftForeground {
    param($Process, [switch]$Required)
    if ($null -eq $Process) {
        throw "Unable to identify the Minecraft process for $InstanceName"
    }
    if (Test-RegisteredWindowFocused) {
        return
    }
    $route = Invoke-CmaDesktopWindowActivation -ProcessId $Process.Id
    # The CMA runtime registry republishes window focus once per second.
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(3)
    do {
        if (Test-RegisteredWindowFocused) {
            Write-SessionEvent 'focus.activated' "Focused the Minecraft window through $route." @{ route = $route; processId = $Process.Id }
            return
        }
        Start-Sleep -Milliseconds 250
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    $message = "The Minecraft window for $InstanceName is not focused" +
        $(if ([string]::IsNullOrWhiteSpace($route)) { ' and this desktop offers no supported activation route (KWin scripting, xdotool or wmctrl). ' } else { " after $route activation. " }) +
        'Focus it manually and retry.'
    if ($Required) {
        throw $message
    }
    Write-Warning $message
}

function Initialize-ActionMetadata {
    $metadata = Invoke-Bridge GET '/v1/actions'
    foreach ($schema in @($metadata.schemas)) {
        $script:focusRequirements[[string]$schema.name] = [string]$schema.focusRequirement
    }
}

function Assert-ActionFocus {
    param([string]$Action)
    $requirement = if ($script:focusRequirements.ContainsKey($Action)) {
        [string]$script:focusRequirements[$Action]
    } else { 'focused' }
    if ($requirement -eq 'focused') {
        Set-MinecraftForeground -Required
    }
}

function Invoke-CmaAction {
    param(
        [string]$Action,
        $Arguments = ([ordered]@{}),
        [int]$TimeoutTicks = 1200,
        [int]$WallTimeoutSeconds = 180
    )
    $requestId = [Guid]::NewGuid().ToString()
    $body = [ordered]@{
        protocolVersion = 1
        requestId = $requestId
        action = $Action
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $started = [System.Diagnostics.Stopwatch]::StartNew()
    $null = Invoke-Bridge POST '/v1/actions' $body
    Write-SessionEvent 'action.submit' $Action @{
        requestId = $requestId
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }

    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WallTimeoutSeconds)
    do {
        $remainingMillis = [Math]::Max(0, [int]([DateTimeOffset]::UtcNow.Subtract($deadline).Negate().TotalMilliseconds))
        $waitMillis = [Math]::Min(10000, $remainingMillis)
        $response = Invoke-Bridge GET "/v1/requests/${requestId}?waitMillis=$waitMillis" $null 15
        if ($null -ne $response.result -and $response.result.status -in $terminalStatuses) {
            $started.Stop()
            Write-SessionEvent 'action.complete' "$Action -> $($response.result.status)" @{
                requestId = $requestId
                elapsedMilliseconds = $started.Elapsed.TotalMilliseconds
                result = $response.result
            }
            return $response.result
        }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)

    try { $null = Invoke-Bridge POST "/v1/requests/$requestId/cancel" ([ordered]@{}) } catch {}
    throw "CMA action $Action exceeded its wall-clock timeout"
}

function Get-FreshObservation {
    param([string]$Reason)
    $capture = Invoke-CmaAction 'observe.capture' ([ordered]@{ reason = $Reason }) 1200 180
    if ($capture.status -ne 'SUCCEEDED') {
        throw "Observation failed: $($capture.message)"
    }
    return (Invoke-Bridge GET '/v1/observations/latest').observation
}

function Find-Widget {
    param($Observation, [string]$Text)
    return @($Observation.widgets | Where-Object {
        $_.text -eq $Text -and $_.visible -and $_.active -and $_.actionable
    }) | Select-Object -First 1
}

function Click-CurrentWidget {
    param($Observation, [string]$Text)
    $widget = Find-Widget $Observation $Text
    if ($null -eq $widget) {
        throw "Unable to find active '$Text' on $($Observation.screen.className)"
    }
    $result = Invoke-CmaAction 'observe.click_current' ([ordered]@{
        elementId = [string]$widget.id
        button = 0
    }) 1200 180
    if ($result.status -ne 'SUCCEEDED') {
        throw "Unable to click '$Text': $($result.message)"
    }
}

function Enter-OnlyWorld {
    $observation = Get-FreshObservation 'fast-session-entry'
    if ($observation.player.present) {
        return $observation
    }

    Assert-ActionFocus 'screen.enter_world'
    $worldSelector = [ordered]@{}
    if (-not [string]::IsNullOrWhiteSpace($WorldFolderId)) {
        if ($WorldName -or $WorldIndex -ge 0) { throw 'Choose WorldFolderId alone, not WorldName or WorldIndex.' }
        $worldSelector.folderId = $WorldFolderId
    } elseif (-not [string]::IsNullOrWhiteSpace($WorldName)) {
        $worldSelector.name = $WorldName
    } elseif ($WorldIndex -ge 0) {
        $worldSelector.index = $WorldIndex
    }
    $open = Invoke-CmaAction 'screen.enter_world' $worldSelector 1200 180
    if ($open.status -ne 'SUCCEEDED') {
        $selection = if ($worldSelector.Count -eq 0) { 'sole world' } else { 'selected world' }
        throw "Unable to open the ${selection}: $($open.message)"
    }

    $world = Wait-WorldAfterEntry
    if ($world.status -ne 'SUCCEEDED') {
        throw "World load failed: $($world.message)"
    }
    return Get-FreshObservation 'fast-session-world-ready'
}

# Waits for the player to be in a world after screen.enter_world / screen.create_world. Loading a level resets the
# controller (client logout), which cancels a wait.world that was still queued or running at that moment; such a
# cancellation is not a load failure, so the wait is submitted again (bounded).
function Wait-WorldAfterEntry {
    $timeoutTicks = [Math]::Min(144000, $WorldTimeoutSeconds * 20)
    for ($attempt = 1; $attempt -le 4; $attempt++) {
        $world = Invoke-CmaAction 'wait.world' ([ordered]@{ timeoutTicks = $timeoutTicks }) $timeoutTicks $WorldTimeoutSeconds
        if ($world.status -ne 'CANCELLED') { return $world }
        Write-SessionEvent 'world.wait_cancelled' "wait.world was cancelled by the level-load reset (attempt $attempt); waiting again" @{ message = [string]$world.message }
        Start-Sleep -Milliseconds 500
    }
    return $world
}

# Creates a new world from the title screen (screen.create_world). The action returns once the creation is requested;
# wait.world then waits for the player to be in it.
function New-CreatedWorld {
    $observation = Get-FreshObservation 'fast-session-create-world'
    if ($observation.player.present) {
        throw "Cannot create the world '$CreateWorldName': a world is already open. Quit to the title screen first."
    }
    Assert-ActionFocus 'screen.create_world'
    $timeoutTicks = [Math]::Min(144000, $WorldTimeoutSeconds * 20)
    $created = Invoke-CmaAction 'screen.create_world' $createWorldArguments $timeoutTicks $WorldTimeoutSeconds
    if ($created.status -ne 'SUCCEEDED') {
        throw "Unable to create the world '$CreateWorldName': $($created.message)"
    }
    $script:createdWorld = $created.data
    $world = Wait-WorldAfterEntry
    if ($world.status -ne 'SUCCEEDED') {
        throw "World load failed after creating '$CreateWorldName': $($world.message)"
    }
    return Get-FreshObservation 'fast-session-world-ready'
}

function Get-PathValue {
    param($Root, [string]$Path)
    $current = $Root
    foreach ($segment in $Path.Split('.', [System.StringSplitOptions]::RemoveEmptyEntries)) {
        if ($null -eq $current) { return $null }
        if ($current -is [System.Collections.IDictionary]) {
            if (-not $current.Contains($segment)) { return $null }
            $current = $current[$segment]
        } else {
            $property = $current.PSObject.Properties[$segment]
            if ($null -eq $property) { return $null }
            $current = $property.Value
        }
    }
    return $current
}

function Test-StepCondition {
    param($Condition, $Context)
    if ($null -eq $Condition) { return $true }
    $actual = Get-PathValue $Context ([string]$Condition.path)
    if ($null -ne $Condition.PSObject.Properties['exists']) {
        return (($null -ne $actual) -eq [bool]$Condition.exists)
    }
    if ($null -ne $Condition.PSObject.Properties['equals']) { return $actual -eq $Condition.equals }
    if ($null -ne $Condition.PSObject.Properties['notEquals']) { return $actual -ne $Condition.notEquals }
    if ($null -ne $Condition.PSObject.Properties['greaterThan']) { return [double]$actual -gt [double]$Condition.greaterThan }
    if ($null -ne $Condition.PSObject.Properties['lessThan']) { return [double]$actual -lt [double]$Condition.lessThan }
    throw 'A step condition requires exists, equals, notEquals, greaterThan, or lessThan.'
}

function Read-Sequence {
    if ([string]::IsNullOrWhiteSpace($SequencePath)) {
        throw 'The run operation requires -SequencePath.'
    }
    $resolved = (Resolve-Path -LiteralPath $SequencePath).Path
    $document = Get-Content -LiteralPath $resolved -Raw | ConvertFrom-Json
    $stepsProperty = if ($document -isnot [Array]) { $document.PSObject.Properties['steps'] } else { $null }
    $steps = if ($document -is [Array]) {
        @($document)
    } elseif ($null -ne $stepsProperty) {
        @($stepsProperty.Value)
    } else {
        @()
    }
    if ($steps.Count -eq 0 -or $steps.Count -gt 512) {
        throw 'A fast sequence must contain between 1 and 512 steps.'
    }
    return $steps
}

function Invoke-Sequence {
    param($Steps, $Ready)
    $results = [System.Collections.Generic.List[object]]::new()
    $context = [ordered]@{ ready = $Ready; steps = [ordered]@{}; last = $null }
    foreach ($step in $Steps) {
        $actionProperty = $step.PSObject.Properties['action']
        if ($null -eq $actionProperty -or [string]::IsNullOrWhiteSpace([string]$actionProperty.Value)) {
            throw 'Every fast-sequence step requires an action.'
        }
        $argumentsProperty = $step.PSObject.Properties['arguments']
        $timeoutProperty = $step.PSObject.Properties['timeoutTicks']
        $wallTimeoutProperty = $step.PSObject.Properties['wallTimeoutSeconds']
        $idProperty = $step.PSObject.Properties['id']
        $continueProperty = $step.PSObject.Properties['continueOnFailure']
        $whenProperty = $step.PSObject.Properties['when']
        $retryProperty = $step.PSObject.Properties['retryCount']
        $retryDelayProperty = $step.PSObject.Properties['retryDelayMilliseconds']
        $stepId = if ($null -eq $idProperty -or [string]::IsNullOrWhiteSpace([string]$idProperty.Value)) {
            "step-$($results.Count + 1)"
        } else { [string]$idProperty.Value }
        if ($null -ne $whenProperty -and -not (Test-StepCondition $whenProperty.Value $context)) {
            $skipped = [ordered]@{ status = 'SKIPPED'; message = 'Condition did not match'; data = @{} }
            $entry = [ordered]@{ id = $stepId; action = [string]$actionProperty.Value; result = $skipped }
            $results.Add($entry)
            $context.steps[$stepId] = $entry
            $context.last = $entry
            Write-SessionEvent 'action.skipped' ([string]$actionProperty.Value) @{ id = $stepId }
            continue
        }
        $arguments = if ($null -eq $argumentsProperty -or $null -eq $argumentsProperty.Value) {
            [ordered]@{}
        } else {
            $argumentsProperty.Value
        }
        $timeoutTicks = if ($null -eq $timeoutProperty) { 1200 } else { [int]$timeoutProperty.Value }
        $wallTimeout = if ($null -eq $wallTimeoutProperty) { 180 } else { [int]$wallTimeoutProperty.Value }
        $actionName = [string]$actionProperty.Value
        Assert-ActionFocus $actionName
        $retryCount = if ($null -eq $retryProperty) { 0 } else { [int]$retryProperty.Value }
        $retryDelay = if ($null -eq $retryDelayProperty) { 250 } else { [int]$retryDelayProperty.Value }
        $attempt = 0
        do {
            $attempt++
            $result = Invoke-CmaAction $actionName $arguments $timeoutTicks $wallTimeout
            if ($result.status -eq 'SUCCEEDED' -or $attempt -gt $retryCount) { break }
            Start-Sleep -Milliseconds $retryDelay
        } while ($true)
        $entry = [ordered]@{
            id = $stepId
            action = [string]$actionProperty.Value
            attempts = $attempt
            result = $result
        }
        $results.Add($entry)
        $context.steps[$stepId] = $entry
        $context.last = $entry
        $continue = $null -ne $continueProperty -and [bool]$continueProperty.Value
        if ($result.status -ne 'SUCCEEDED' -and -not $continue) {
            break
        }
    }
    return @($results)
}

$overall = [System.Diagnostics.Stopwatch]::StartNew()
$launched = $false
try {
    Write-SessionEvent 'session.start' "Preparing $InstanceName" @{
        operation = $Operation
        instanceId = $resolvedInstanceId
        gameRoot = $GameRoot
        baseUrl = $baseUrl
        enterOnlyWorld = $enterWorld
        menuOnly = [bool]$MenuOnly
        worldName = $WorldName
        worldIndex = $WorldIndex
        createWorld = $createWorldArguments
        keepForeground = $KeepForeground
    }
    if (-not (Test-BridgeReady)) {
        # The bridge is unreachable: one read-only diagnostics probe. A pack pre-launch updater (unsup) window holds
        # startup, so fail now with that reason instead of launching again or waiting for a bridge that cannot start.
        $preflight = $null
        try { $preflight = Get-StartupDiagnostics } catch {
            Write-SessionEvent 'startup.diagnostics.error' "Startup diagnostics failed ($($_.Exception.GetType().Name))" $null
        }
        if ($null -ne $preflight -and [string]$preflight.state -eq 'prelaunch_updater_active') {
            $script:startupDiagnostics = $preflight
            Write-SessionEvent 'startup.diagnostics' ([string]$preflight.state) $preflight
            throw "CMA bridge at $baseUrl is not reachable: $($preflight.reason)"
        }
        Write-SessionEvent 'instance.launch' "Launching $resolvedInstanceId through Prism" $null
        $launchArguments = @{
            Instance = $resolvedInstanceId
            PrismRoot = $PrismRoot
        }
        if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) {
            $launchArguments.PrismLauncher = $PrismLauncher
        }
        $launchStartedUtc = [DateTimeOffset]::UtcNow
        $logBaseline = $null
        try {
            $logBaseline = & $startupDiagnosticsScript -GameRoot $GameRoot -CaptureLogBaseline -Format Object
        } catch {
            Write-SessionEvent 'startup.diagnostics.error' "Log baseline unavailable ($($_.Exception.GetType().Name))" $null
        }
        $launch = (& $prismControl launch @launchArguments) | ConvertFrom-Json
        $launched = [bool]$launch.requestSubmitted
        if ($launched) {
            $script:attemptStartedUtc = $launchStartedUtc
            $script:logBaseline = $logBaseline
        }
        $resolvedInstanceId = [string]$launch.instance.instanceId
    }

    $script:waitingForBridge = $true
    $status = Wait-Bridge $LaunchTimeoutSeconds
    $script:waitingForBridge = $false

    # Capture the launched JVM identity immediately when the bridge becomes ready (before world setup or sequence
    # actions run) so a later same-instance replacement can never be misreported as the launched process.
    $launchedProcess = $null
    $launchedStartTicks = $null
    if ($launched) {
        $lp = $null
        $regPath = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
        if (Test-Path -LiteralPath $regPath -PathType Leaf) {
            try {
                $reg = Get-Content -LiteralPath $regPath -Raw | ConvertFrom-Json
                if ([int]$reg.processId -gt 0) {
                    $lp = Get-Process -Id ([int]$reg.processId) -ErrorAction SilentlyContinue
                }
            } catch { }
        }
        if ($null -eq $lp) {
            $lp = Get-MinecraftProcess
        }
        if ($null -ne $lp) {
            try {
                $lpStartUtc = $lp.StartTime.ToUniversalTime()
                if ($null -eq $script:attemptStartedUtc -or $lpStartUtc -ge $script:attemptStartedUtc.UtcDateTime.AddSeconds(-5)) {
                    $launchedStartTicks = $lpStartUtc.Ticks
                    $launchedProcess = [ordered]@{
                        processId    = [int]$lp.Id
                        startTimeUtc = $lpStartUtc.ToString('o')
                    }
                }
            } catch { }
        }
    }

    Initialize-ActionMetadata
    Set-MinecraftForeground
    $observation = if ($createWorld) { New-CreatedWorld } elseif ($enterWorld) { Enter-OnlyWorld } else { Get-FreshObservation 'fast-session-ready' }
    Set-MinecraftForeground
    $hotkeyResult = Invoke-CmaAction 'input.catalog' ([ordered]@{}) 1200 180

    $sequenceResults = @()
    if ($Operation -eq 'run') {
        $sequenceResults = Invoke-Sequence (Read-Sequence) $observation
    }

    # Verify the launched process captured at bridge startup is still the same process at completion;
    # if it exited or was replaced mid-session, clear launchedProcess rather than reporting a replacement.
    if ($null -ne $launchedProcess) {
        $stillSame = $false
        try {
            $checkProc = Get-Process -Id ([int]$launchedProcess.processId) -ErrorAction SilentlyContinue
            if ($null -ne $checkProc -and $checkProc.StartTime.ToUniversalTime().Ticks -eq $launchedStartTicks) {
                $stillSame = $true
            }
        } catch { }
        if (-not $stillSame) {
            $launchedProcess = $null
        }
    }

    $overall.Stop()
    $report = [ordered]@{
        schemaVersion = 1
        sessionId = $sessionId
        status = 'SUCCEEDED'
        operation = $Operation
        instanceName = $InstanceName
        instanceId = $resolvedInstanceId
        gameRoot = $GameRoot
        launched = $launched
        launchedProcess = $launchedProcess
        elapsedMilliseconds = $overall.Elapsed.TotalMilliseconds
        bridge = $status
        hotkeys = if ($hotkeyResult.status -eq 'SUCCEEDED') { $hotkeyResult.data } else { @{} }
        menuOnly = [bool]$MenuOnly
        ready = [ordered]@{
            playerPresent = [bool]$observation.player.present
            dimension = [string]$observation.player.dimension
            screen = [string]$observation.screen.className
            frameId = [long]$observation.frameId
        }
        sequenceResults = $sequenceResults
        logPath = $logPath
    }
    if ($null -ne $script:createdWorld) { $report.createdWorld = $script:createdWorld }
    Write-AtomicJson $resultPath $report
    Write-SessionEvent 'session.complete' "Fast session completed in $([Math]::Round($overall.Elapsed.TotalSeconds, 3)) seconds" @{
        resultPath = $resultPath
        launched = $launched
        steps = $sequenceResults.Count
    }
    # The complete key-mapping catalog (often >100 KB) stays in the result file; print a summary so agents do not
    # load every binding into context on each readiness check.
    $printed = [ordered]@{}
    foreach ($entry in $report.GetEnumerator()) { $printed[$entry.Key] = $entry.Value }
    $bindingCount = if ($hotkeyResult.status -eq 'SUCCEEDED' -and $hotkeyResult.data.PSObject.Properties['bindings']) { @($hotkeyResult.data.bindings).Count } else { 0 }
    $printed.hotkeys = [ordered]@{ bindings = $bindingCount; resultPath = $resultPath; detail = 'Full catalog is in resultPath (hotkeys.bindings) or via input.catalog / input.bindings.' }
    $printed | ConvertTo-Json -Depth 50
} catch {
    $originalError = $_
    $overall.Stop()
    $diagnostics = $script:startupDiagnostics
    if ($null -eq $diagnostics -and $script:waitingForBridge) {
        try {
            $diagnostics = Get-StartupDiagnostics
        } catch {
            $diagnostics = [ordered]@{
                state = 'unknown'
                reason = "Startup diagnostics failed ($($_.Exception.GetType().Name)); the startup cause is unknown."
            }
        }
    }
    $failure = [ordered]@{
        schemaVersion = 1
        sessionId = $sessionId
        status = 'FAILED'
        operation = $Operation
        instanceName = $InstanceName
        launched = $launched
        elapsedMilliseconds = $overall.Elapsed.TotalMilliseconds
        error = $originalError.Exception.Message
        logPath = $logPath
    }
    if ($null -ne $diagnostics) {
        $failure.startupDiagnostics = $diagnostics
    }
    Write-AtomicJson $resultPath $failure
    Write-SessionEvent 'session.failed' $originalError.Exception.Message @{ resultPath = $resultPath }
    if ($null -eq $diagnostics) {
        throw
    }
    # Keep the original cause first and add a concise diagnosis; the full record is in resultPath.
    $summary = "$($originalError.Exception.Message) | startup diagnostics: $($diagnostics.state): $($diagnostics.reason)"
    if ($diagnostics.Contains('nextStep')) { $summary += " Next: $($diagnostics.nextStep)" }
    throw [System.InvalidOperationException]::new("$summary Details: $resultPath", $originalError.Exception)
}
