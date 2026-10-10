[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('list', 'resolve', 'status', 'launch')]
    [string]$Operation,
    [string]$Instance = '',
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$Profile = '',
    [string]$OfflineName = '',
    [string]$Server = '',
    [ValidateRange(0, 1800)]
    [int]$WaitForGameSeconds = 0,
    [string]$RuntimeDirectory = '',
    # Image-name pattern a game process must match (test seam; stops a recycled PID of another program counting).
    [string]$GameProcessPattern = '',
    [switch]$ForceNew,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-game-process.ps1')
. (Join-Path $PSScriptRoot 'cma-prism-log.ps1')
if ([string]::IsNullOrWhiteSpace($GameProcessPattern)) { $GameProcessPattern = Get-CmaGameImagePattern }

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    $PrismRoot = Get-CmaDefaultPrismRoot
}
$PrismRoot = [System.IO.Path]::GetFullPath($PrismRoot)
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $RuntimeDirectory = Get-CmaOperationalDirectory -Name 'prism-runtime'
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$dateDirectory = Join-Path $RuntimeDirectory ([DateTime]::UtcNow.ToString('yyyy-MM-dd'))
$eventPath = Join-Path $dateDirectory 'events.jsonl'
New-Item -ItemType Directory -Path $dateDirectory -Force | Out-Null

function Write-PrismEvent {
    param([string]$Type, [string]$Message, $Data = $null)
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $eventPath -Value ($record | ConvertTo-Json -Depth 20 -Compress) -Encoding UTF8
}

function Read-KeyValueFile {
    param([string]$Path)
    $values = @{}
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        return $values
    }
    foreach ($line in Get-Content -LiteralPath $Path) {
        $trimmed = $line.Trim()
        if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith('[') -or
            $trimmed.StartsWith('#') -or $trimmed.StartsWith(';')) {
            continue
        }
        $separator = $line.IndexOf('=')
        if ($separator -le 0) {
            continue
        }
        $key = $line.Substring(0, $separator).Trim()
        $value = $line.Substring($separator + 1).Trim()
        $values[$key] = $value
    }
    return $values
}

function Resolve-PrismExecutable {
    if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) {
        $candidate = [System.IO.Path]::GetFullPath($PrismLauncher)
        if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            throw "Prism Launcher is not available: $candidate"
        }
        return $candidate
    }

    foreach ($candidate in @(Get-CmaPrismLauncherCandidates)) {
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return [System.IO.Path]::GetFullPath($candidate)
        }
    }
    throw 'Unable to locate Prism Launcher. Supply -PrismLauncher explicitly.'
}

function Get-InstancesDirectory {
    $configPath = Join-Path $PrismRoot 'prismlauncher.cfg'
    if (-not (Test-Path -LiteralPath $configPath -PathType Leaf)) {
        throw "Prism root does not contain prismlauncher.cfg: $PrismRoot"
    }
    $config = Read-KeyValueFile $configPath
    $configured = if ($config.ContainsKey('InstanceDir') -and
        -not [string]::IsNullOrWhiteSpace([string]$config['InstanceDir'])) {
        [string]$config['InstanceDir']
    } else {
        'instances'
    }
    $directory = if ([System.IO.Path]::IsPathRooted($configured)) {
        $configured
    } else {
        Join-Path $PrismRoot $configured
    }
    $directory = [System.IO.Path]::GetFullPath($directory)
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) {
        throw "Prism instances directory is not available: $directory"
    }
    return $directory
}

function Get-RunningJavaProcesses {
    return @(Get-CmaJavaProcesses)
}

function Get-InstanceVersion {
    param([string]$InstancePath)
    $packPath = Join-Path $InstancePath 'mmc-pack.json'
    if (-not (Test-Path -LiteralPath $packPath -PathType Leaf)) {
        return [ordered]@{ minecraft = ''; loader = ''; loaderVersion = '' }
    }
    try {
        $pack = Get-Content -LiteralPath $packPath -Raw | ConvertFrom-Json
        $components = @($pack.components)
        $minecraft = $components | Where-Object uid -eq 'net.minecraft' | Select-Object -First 1
        $loader = $components | Where-Object { $_.uid -in @('net.minecraftforge', 'net.neoforged', 'net.fabricmc.fabric-loader', 'org.quiltmc.quilt-loader') } | Select-Object -First 1
        return [ordered]@{
            minecraft = if ($null -eq $minecraft) { '' } else { [string]$minecraft.version }
            loader = if ($null -eq $loader) { '' } else { [string]$loader.uid }
            loaderVersion = if ($null -eq $loader) { '' } else { [string]$loader.version }
        }
    } catch {
        return [ordered]@{ minecraft = ''; loader = ''; loaderVersion = '' }
    }
}

# The instance's game process (shared resolver, see cma-game-process.ps1): a java/javaw JVM whose --gameDir is
# the game root, or the runtime registry's PID when its image and recorded start time check out.
function Resolve-InstanceGameProcess {
    param([string]$GameRoot, $JavaProcesses, $Registry)
    $arguments = @{ GameRoot = $GameRoot; JavaProcesses = @($JavaProcesses); ImagePattern = $GameProcessPattern }
    if ($null -ne $Registry -and $Registry.Contains('processId')) {
        $arguments.RegistryProcessId = [int]$Registry['processId']
        if ($Registry.Contains('processStartedAt')) { $arguments.RegistryProcessStartedAt = [string]$Registry['processStartedAt'] }
        if ($Registry.Contains('updatedAt')) { $arguments.RegistryUpdatedAt = [string]$Registry['updatedAt'] }
    }
    return Resolve-CmaGameProcess @arguments
}

function Get-CmaRuntimeRegistry {
    param([string]$GameRoot)
    $path = Get-CmaRuntimeRegistryPath -GameRoot $GameRoot
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        return $null
    }
    try {
        $registry = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
        $processId = [int]$registry.processId
        $startedProperty = $registry.PSObject.Properties['processStartedAt']
        return [ordered]@{
            path = $path
            processActive = $false
            processId = $processId
            processStartedAt = ConvertTo-CmaIsoTimestamp $(if ($null -eq $startedProperty) { $null } else { $startedProperty.Value })
            lifecyclePhase = [string]$registry.lifecyclePhase
            windowFocused = [bool]$registry.windowFocused
            controlling = [bool]$registry.control.controlling
            activeAction = [string]$registry.control.activeAction
            bridge = $registry.bridge
            updatedAt = ConvertTo-CmaIsoTimestamp $registry.updatedAt
        }
    } catch {
        return [ordered]@{ path = $path; processActive = $false; error = $_.Exception.Message }
    }
}

function Get-GameRootScore {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Container)) {
        return -1
    }

    $score = 1
    $markers = [ordered]@{
        'mods' = 100
        'config' = 50
        'options.txt' = 30
        'logs' = 20
        'saves' = 10
        'resourcepacks' = 5
        'shaderpacks' = 5
    }
    foreach ($marker in $markers.GetEnumerator()) {
        if (Test-Path -LiteralPath (Join-Path $Path $marker.Key)) {
            $score += [int]$marker.Value
        }
    }
    if (Test-Path -LiteralPath (Get-CmaRuntimeRegistryPath -GameRoot $Path) -PathType Leaf) {
        $score += 1000
    }
    return $score
}

function Resolve-InstanceGameRoot {
    param([string]$InstancePath)

    $candidates = @(
        [pscustomobject]@{ path = (Join-Path $InstancePath '.minecraft'); preference = 0 }
        [pscustomobject]@{ path = (Join-Path $InstancePath 'minecraft'); preference = 1 }
    )
    $ranked = @($candidates | ForEach-Object {
        [pscustomobject]@{
            path = [System.IO.Path]::GetFullPath($_.path)
            preference = $_.preference
            score = Get-GameRootScore $_.path
        }
    } | Sort-Object @{ Expression = 'score'; Descending = $true }, @{ Expression = 'preference'; Ascending = $true })

    if ($ranked.Count -eq 0 -or $ranked[0].score -lt 0) {
        return [System.IO.Path]::GetFullPath((Join-Path $InstancePath '.minecraft'))
    }
    return [string]$ranked[0].path
}

function Get-PrismInstances {
    $instancesDirectory = Get-InstancesDirectory
    $javaProcesses = Get-RunningJavaProcesses
    $records = [System.Collections.Generic.List[object]]::new()
    foreach ($directory in Get-ChildItem -LiteralPath $instancesDirectory -Directory | Sort-Object Name) {
        $instanceConfig = Read-KeyValueFile (Join-Path $directory.FullName 'instance.cfg')
        if ($instanceConfig.Count -eq 0) {
            continue
        }
        $displayName = if ($instanceConfig.ContainsKey('name') -and
            -not [string]::IsNullOrWhiteSpace([string]$instanceConfig['name'])) {
            [string]$instanceConfig['name']
        } else {
            $directory.Name
        }
        $gameRoot = Resolve-InstanceGameRoot $directory.FullName
        $version = Get-InstanceVersion $directory.FullName
        $cmaRuntime = Get-CmaRuntimeRegistry $gameRoot
        $game = Resolve-InstanceGameProcess -GameRoot $gameRoot -JavaProcesses $javaProcesses -Registry $cmaRuntime
        $processId = [int]$game.processId
        if ($null -ne $cmaRuntime -and $cmaRuntime.Contains('processId')) {
            # processActive now means "the registry PID is this game", not "some process has that PID".
            $cmaRuntime['processActive'] = $game.running -and $game.processId -eq [int]$cmaRuntime['processId']
            $cmaRuntime['staleProcessId'] = [int]$game.staleRegistryPid
            $cmaRuntime['staleReason'] = [string]$game.staleReason
        }
        $records.Add([ordered]@{
            instanceId = $directory.Name
            name = $displayName
            instancePath = $directory.FullName
            gameRoot = $gameRoot
            minecraftVersion = $version.minecraft
            loader = $version.loader
            loaderVersion = $version.loaderVersion
            overrideJava = $instanceConfig.ContainsKey('OverrideJavaLocation') -and $instanceConfig['OverrideJavaLocation'] -eq 'true'
            overrideJavaArguments = $instanceConfig.ContainsKey('OverrideJavaArgs') -and $instanceConfig['OverrideJavaArgs'] -eq 'true'
            running = $processId -ne 0
            processId = $processId
            processMatch = [string]$game.method
            staleRegistryPid = [int]$game.staleRegistryPid
            staleRegistryReason = [string]$game.staleReason
            cmaRuntime = $cmaRuntime
        })
    }
    return @($records)
}

function Resolve-InstanceRecord {
    param([string]$Selector)
    if ([string]::IsNullOrWhiteSpace($Selector)) {
        throw "Operation '$Operation' requires -Instance."
    }
    $instances = @(Get-PrismInstances)
    $idMatches = @($instances | Where-Object { $_.instanceId -ieq $Selector })
    if ($idMatches.Count -eq 1) {
        return $idMatches[0]
    }
    $nameMatches = @($instances | Where-Object { $_.name -ieq $Selector })
    if ($nameMatches.Count -eq 1) {
        return $nameMatches[0]
    }
    if ($nameMatches.Count -gt 1) {
        $ids = ($nameMatches | ForEach-Object instanceId) -join ', '
        throw "Display name '$Selector' is ambiguous. Use one of these instance IDs: $ids"
    }
    $near = @($instances | Where-Object {
        $_.name.IndexOf($Selector, [StringComparison]::OrdinalIgnoreCase) -ge 0 -or
        $_.instanceId.IndexOf($Selector, [StringComparison]::OrdinalIgnoreCase) -ge 0 })
    $candidates = if ($near.Count -gt 0) {
        " Close matches: " + (($near | ForEach-Object { "'$($_.name)' (id '$($_.instanceId)')" }) -join ', ') + '.'
    } else { '' }
    throw "No Prism instance has the exact ID or display name '$Selector'.$candidates Run the list operation first."
}

try {
    Write-PrismEvent 'request' $Operation @{ instance = $Instance; prismRoot = $PrismRoot }
    switch ($Operation) {
        'list' {
            $instances = @(Get-PrismInstances)
            $result = [ordered]@{
                schemaVersion = 1
                operation = 'list'
                prismRoot = $PrismRoot
                count = $instances.Count
                instances = $instances
                eventPath = $eventPath
            }
        }
        'resolve' {
            $record = Resolve-InstanceRecord $Instance
            $result = [ordered]@{
                schemaVersion = 1
                operation = 'resolve'
                prismRoot = $PrismRoot
                instance = $record
                eventPath = $eventPath
            }
        }
        'status' {
            $record = Resolve-InstanceRecord $Instance
            $result = [ordered]@{
                schemaVersion = 1
                operation = 'status'
                prismRoot = $PrismRoot
                instance = $record
                eventPath = $eventPath
            }
        }
        'launch' {
            if (-not [string]::IsNullOrWhiteSpace($OfflineName)) {
                if ($OfflineName -cnotmatch '^[A-Za-z0-9_]{3,16}$') {
                    throw "OfflineName must be a 3-16 character Minecraft username (letters, digits, underscore): $OfflineName"
                }
                if (-not [string]::IsNullOrWhiteSpace($Profile)) {
                    throw 'OfflineName and Profile are mutually exclusive: an offline launch does not use a Prism account.'
                }
            }
            $record = Resolve-InstanceRecord $Instance
            $launcher = Resolve-PrismExecutable
            $version = (Get-Item -LiteralPath $launcher).VersionInfo.ProductVersion
            $arguments = [System.Collections.Generic.List[string]]::new()
            $arguments.Add('--launch')
            $arguments.Add([string]$record.instanceId)
            if (-not [string]::IsNullOrWhiteSpace($Server)) {
                $arguments.Add('--server')
                $arguments.Add($Server)
            }
            if (-not [string]::IsNullOrWhiteSpace($Profile)) {
                $arguments.Add('--profile')
                $arguments.Add($Profile)
            }
            if (-not [string]::IsNullOrWhiteSpace($OfflineName)) {
                $arguments.Add('--offline')
                $arguments.Add($OfflineName)
            }

            $alreadyRunning = [bool]$record.running
            $requestProcessId = 0
            $submitted = $false
            $prismLog = Get-CmaPrismLogPath -PrismRoot $PrismRoot
            $prismLogOffset = Get-CmaPrismLogOffset -Path $prismLog
            $launchFailure = $null
            if (-not $alreadyRunning -or $ForceNew) {
                if (-not $DryRun) {
                    $requestProcess = Start-CmaDetachedProcess -FilePath $launcher -Arguments @($arguments) `
                        -LogDirectory $RuntimeDirectory -LogName 'prism-launch'
                    $requestProcessId = $requestProcess.Id
                    $submitted = $true
                }
            }

            $gameProcessId = [int]$record.processId
            if (-not $DryRun -and $WaitForGameSeconds -gt 0 -and ($submitted -or $alreadyRunning)) {
                $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WaitForGameSeconds)
                $delay = 50
                do {
                    $refreshed = Resolve-InstanceRecord ([string]$record.instanceId)
                    if ($refreshed.running) {
                        $gameProcessId = [int]$refreshed.processId
                        break
                    }
                    # Prism reports component and launch errors only in its own log (and a window); stop waiting then.
                    if ($submitted) {
                        $launchFailure = Find-CmaPrismLaunchFailure -Text (Read-CmaPrismLogSince -Path $prismLog -Offset $prismLogOffset) `
                            -InstanceNames @([string]$record.name, [string]$record.instanceId)
                        if ($null -ne $launchFailure) { break }
                    }
                    Start-Sleep -Milliseconds $delay
                    $delay = [Math]::Min(1000, [Math]::Max(100, $delay * 2))
                } while ([DateTimeOffset]::UtcNow -lt $deadline)
            }

            $result = [ordered]@{
                schemaVersion = 1
                operation = 'launch'
                prismRoot = $PrismRoot
                prismLauncher = $launcher
                prismVersion = $version
                instance = $record
                arguments = @($arguments)
                dryRun = [bool]$DryRun
                alreadyRunning = $alreadyRunning
                requestSubmitted = $submitted
                requestProcessId = $requestProcessId
                gameProcessId = $gameProcessId
                launchFailure = $launchFailure
                eventPath = $eventPath
            }
            if ($null -ne $launchFailure) {
                $result | ConvertTo-Json -Depth 8 | Write-Output
                throw "Prism could not launch '$($record.name)': $($launchFailure.reason) (from $prismLog). Fix the Prism-side problem; CMA did not change the instance."
            }
        }
    }
    Write-PrismEvent 'result' "$Operation succeeded" $result
    $result | ConvertTo-Json -Depth 20
} catch {
    Write-PrismEvent 'failure' $_.Exception.Message @{ operation = $Operation; instance = $Instance }
    throw
}
