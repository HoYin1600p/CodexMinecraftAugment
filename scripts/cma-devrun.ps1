[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('status', 'install', 'launch', 'quit', 'create-world', 'screenshot', 'invoke')]
    [string]$Operation,
    # Gradle mod project whose <loader>/run directory is the game directory (for example a Fabric/NeoForge multi-loader mod).
    [Parameter(Mandatory = $true)]
    [string]$Project,
    [Parameter(Mandatory = $true)]
    [ValidateSet('fabric', 'neoforge', 'forge')]
    [string]$Loader,
    # install: the complete CMA jar for this loader, and the loopback bridge port for this dev run.
    [string]$Jar = '',
    [ValidateRange(0, 65535)]
    [int]$BridgePort = 0,
    # invoke: action name and JSON arguments, passed to cma-cli.ps1 invoke.
    [string]$Action = '',
    [string]$ArgumentsJson = '{}',
    # screenshot: capture name and the local PNG path to download it to.
    [string]$Name = '',
    [string]$OutputPath = '',
    # create-world: values the Create World screen cycles to.
    [ValidateSet('Survival', 'Creative', 'Hardcore')]
    [string]$GameMode = 'Creative',
    [ValidateSet('Default', 'Superflat', 'Large Biomes', 'AMPLIFIED', 'Single Biome')]
    [string]$WorldType = 'Superflat',
    [ValidateRange(10, 1800)]
    [int]$TimeoutSeconds = 180,
    # install: Prism root whose instances must not already use -BridgePort (default: the user's Prism Launcher).
    [string]$PrismRoot = '',
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'CmaBridgeConfig.Common.ps1')

$cliScript = Join-Path $PSScriptRoot 'cma-cli.ps1'
$projectRoot = (Resolve-Path -LiteralPath $Project).Path
$runDirectory = Join-Path (Join-Path $projectRoot $Loader) 'run'
$tokenFile = Join-Path $runDirectory 'config/cma/bridge-token.txt'

function Get-DevRunGamePids {
    if (Test-CmaWindowsPlatform) {
        throw 'cma-devrun.ps1 identifies dev-run clients by their working directory, which is only readable on Linux.'
    }
    $target = [System.IO.Path]::GetFullPath($runDirectory).TrimEnd('/')
    return @(Get-CmaJavaProcesses | Where-Object {
        try { (Get-Item -LiteralPath "/proc/$($_.ProcessId)/cwd" -ErrorAction Stop).Target.TrimEnd('/') -eq $target } catch { $false }
    } | ForEach-Object { $_.ProcessId })
}

function Get-DevRunPortConflicts([int]$Port) {
    $root = if ([string]::IsNullOrWhiteSpace($PrismRoot)) { Get-CmaDefaultPrismRoot } else { $PrismRoot }
    if (-not (Test-Path -LiteralPath (Join-Path $root 'instances') -PathType Container)) { return @() }
    $listed = (& (Join-Path $PSScriptRoot 'prism-codex.ps1') list -PrismRoot $root) | ConvertFrom-Json
    return @(foreach ($instance in @($listed.instances)) {
        $bridge = Get-CmaBridgeConfig -GameRoot ([string]$instance.gameRoot)
        if ($bridge.enabled -and $bridge.port -eq $Port) { "$($instance.instanceId) ($($instance.name))" }
    })
}

function Get-DevRunBaseUrl {
    $config = Get-CmaBridgeConfig -GameRoot $runDirectory
    if (-not $config.configured -or -not $config.enabled -or $config.port -le 0) {
        throw "The CMA bridge is not enabled in $(Get-CmaBridgeConfigPath -GameRoot $runDirectory). Run the install operation first."
    }
    return "http://127.0.0.1:$($config.port)"
}

function Invoke-DevRunAction([string]$ActionName, [string]$Arguments = '{}') {
    $output = & $cliScript invoke -BaseUrl (Get-DevRunBaseUrl) -TokenFile $tokenFile -Action $ActionName -ArgumentsJson $Arguments -Compact
    $result = ($output -join "`n") | ConvertFrom-Json
    if ($result.status -ne 'SUCCEEDED') {
        throw "$ActionName $($result.status): $($result.message)"
    }
    return $result
}

function Get-DevRunScreen {
    return (Invoke-DevRunAction 'screen.inspect').data
}

function Invoke-DevRunClickWidget([scriptblock]$Match, [string]$Description) {
    $screen = Get-DevRunScreen
    $widget = @($screen.widgets | Where-Object { $_.visible -and $_.active } | Where-Object $Match) | Select-Object -First 1
    if ($null -eq $widget) {
        throw "No active widget $Description on $($screen.class): $(@($screen.widgets | ForEach-Object { $_.text }) -join ' | ')"
    }
    $point = @{ x = $widget.x + [Math]::Min(10, $widget.width / 2); y = $widget.y + $widget.height / 2 } | ConvertTo-Json -Compress
    Invoke-DevRunAction 'ui.click' $point | Out-Null
}

function Wait-DevRunScreen([string]$ClassPattern, [int]$Seconds = 10) {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($Seconds)
    do {
        $screen = Get-DevRunScreen
        if ($screen.open -and $screen.class -match $ClassPattern) { return $screen }
        Start-Sleep -Milliseconds 500
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Screen matching '$ClassPattern' did not open; current screen is $($screen.class)"
}

function Set-DevRunCycleButton([string]$Prefix, [string]$Wanted) {
    for ($attempt = 0; $attempt -lt 8; $attempt++) {
        $current = @((Get-DevRunScreen).widgets | Where-Object { $_.text -like "$Prefix*" }) | Select-Object -First 1
        if ($null -eq $current) { throw "No '$Prefix' button on the current screen" }
        if ($current.text -eq "$Prefix$Wanted") { return }
        Invoke-DevRunClickWidget { $_.text -like "$Prefix*" } "'$Prefix'"
        Start-Sleep -Milliseconds 400
    }
    throw "'$Prefix' never reached '$Wanted'"
}

function Write-DevRunJson($Value) {
    $Value | ConvertTo-Json -Depth 8
}

switch ($Operation) {
    'status' {
        $config = Get-CmaBridgeConfig -GameRoot $runDirectory
        $gamePids = @(Get-DevRunGamePids)
        $listening = $false
        if ($config.enabled -and $config.port -gt 0) {
            $client = [System.Net.Sockets.TcpClient]::new()
            try { $listening = $client.ConnectAsync('127.0.0.1', $config.port).Wait(500) } catch { $listening = $false } finally { $client.Dispose() }
        }
        Write-DevRunJson ([ordered]@{
            runDirectory = $runDirectory; bridge = $config; running = $gamePids.Count -gt 0; pids = $gamePids
            bridgeListening = $listening; cmaJars = @(Get-CmaInstalledJars -GameRoot $runDirectory)
        })
    }
    'install' {
        if ([string]::IsNullOrWhiteSpace($Jar) -or $BridgePort -le 0) { throw 'install needs -Jar and -BridgePort.' }
        $jarFile = Get-Item -LiteralPath $Jar
        if ($jarFile.Name -notmatch '^CodexMinecraftAugment-.+\.jar$' -or $jarFile.Name -match 'slim') {
            throw "Install the complete CMA jar, not $($jarFile.Name)."
        }
        if (@(Get-DevRunGamePids).Count -gt 0) { throw "The $Loader dev client is running; quit it before installing." }
        $conflicts = @(Get-DevRunPortConflicts $BridgePort)
        if ($conflicts.Count -gt 0) { throw "Bridge port $BridgePort is already enabled for Prism instance(s): $($conflicts -join ', '). Choose another -BridgePort." }
        $modsDirectory = Join-Path $runDirectory 'mods'
        $backupDirectory = Join-Path $runDirectory 'mods-previous-cma'
        $previous = @(Get-ChildItem -LiteralPath $modsDirectory -Filter 'CodexMinecraftAugment-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -ne $jarFile.Name })
        if ($DryRun) {
            Write-DevRunJson ([ordered]@{ dryRun = $true; install = $jarFile.FullName; replace = @($previous | ForEach-Object Name); port = $BridgePort })
            break
        }
        [System.IO.Directory]::CreateDirectory($modsDirectory) | Out-Null
        foreach ($old in $previous) {
            [System.IO.Directory]::CreateDirectory($backupDirectory) | Out-Null
            Move-Item -LiteralPath $old.FullName -Destination (Join-Path $backupDirectory $old.Name) -Force
        }
        $installed = Join-Path $modsDirectory $jarFile.Name
        Copy-Item -LiteralPath $jarFile.FullName -Destination $installed -Force
        $hash = (Get-FileHash -LiteralPath $installed -Algorithm SHA256).Hash
        if ($hash -ne (Get-FileHash -LiteralPath $jarFile.FullName -Algorithm SHA256).Hash) { throw "Copied jar hash differs from $($jarFile.FullName)" }
        $config = Set-CmaBridgeConfig -GameRoot $runDirectory -Values ([ordered]@{
            enabled = $true; port = $BridgePort; autoArmOnStart = $true; allowMultiplayerControl = $false; suppressMouseGrab = $true
        })
        Write-DevRunJson ([ordered]@{ installed = $installed; sha256 = $hash; movedToBackup = @($previous | ForEach-Object Name); bridge = $config })
    }
    'launch' {
        if (@(Get-DevRunGamePids).Count -gt 0) { throw "The $Loader dev client is already running." }
        $baseUrl = Get-DevRunBaseUrl
        $wrapper = Get-CmaGradleWrapper -RepositoryRoot $projectRoot
        $arguments = @('-p', $projectRoot, ":${Loader}:runClient", '--no-daemon')
        if ($DryRun) {
            Write-DevRunJson ([ordered]@{ dryRun = $true; command = @($wrapper) + $arguments; bridge = $baseUrl })
            break
        }
        $process = Start-CmaDetachedProcess -FilePath $wrapper -Arguments $arguments `
            -LogDirectory (Join-Path $projectRoot 'build/cma-devrun') -LogName "$Loader-runClient"
        $port = [int]([Uri]$baseUrl).Port
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
        $listening = $false
        while (-not $listening -and [DateTimeOffset]::UtcNow -lt $deadline) {
            if ($process.HasExited) { throw "Gradle exited with code $($process.ExitCode) before the bridge opened; see $(Join-Path $projectRoot 'build/cma-devrun')." }
            $client = [System.Net.Sockets.TcpClient]::new()
            try { $listening = $client.ConnectAsync('127.0.0.1', $port).Wait(1000) } catch { $listening = $false } finally { $client.Dispose() }
            if (-not $listening) { Start-Sleep -Seconds 1 }
        }
        if (-not $listening) { throw "The CMA bridge on port $port did not open within $TimeoutSeconds seconds." }
        Write-DevRunJson ([ordered]@{ launcherPid = $process.Id; gamePids = @(Get-DevRunGamePids); bridge = $baseUrl })
    }
    'quit' {
        $gamePids = @(Get-DevRunGamePids)
        if ($gamePids.Count -eq 0) {
            Write-DevRunJson ([ordered]@{ exited = $true; alreadyClosed = $true; clientDisposition = 'closed' })
            break
        }
        Invoke-DevRunAction 'client.quit' | Out-Null
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
        while (@(Get-DevRunGamePids).Count -gt 0 -and [DateTimeOffset]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 500 }
        $remaining = @(Get-DevRunGamePids)
        Write-DevRunJson ([ordered]@{ exited = $remaining.Count -eq 0; pids = $gamePids; stillRunning = $remaining
            clientDisposition = $(if ($remaining.Count -eq 0) { 'closed' } else { 'running' }) })
        if ($remaining.Count -gt 0) { exit 1 }
    }
    'create-world' {
        $startScreens = 'AccessibilityOnboardingScreen|TitleScreen|SelectWorldScreen|CreateWorldScreen'
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
        $screen = Get-DevRunScreen
        while ($screen.class -notmatch $startScreens -and [DateTimeOffset]::UtcNow -lt $deadline) {
            Start-Sleep -Milliseconds 500
            $screen = Get-DevRunScreen
        }
        if ($screen.class -match 'AccessibilityOnboardingScreen') {
            Invoke-DevRunClickWidget { $_.text -eq 'Continue' } "'Continue'"
            $screen = Wait-DevRunScreen 'TitleScreen'
        }
        if ($screen.class -match 'TitleScreen') {
            Invoke-DevRunClickWidget { $_.text -eq 'Singleplayer' } "'Singleplayer'"
            $screen = Wait-DevRunScreen 'CreateWorldScreen|SelectWorldScreen'
        }
        if ($screen.class -match 'SelectWorldScreen') {
            Invoke-DevRunClickWidget { $_.text -eq 'Create New World' } "'Create New World'"
            $screen = Wait-DevRunScreen 'CreateWorldScreen'
        }
        if ($screen.class -notmatch 'CreateWorldScreen') { throw "create-world starts from the title screen; the client shows $($screen.class)." }
        Set-DevRunCycleButton 'Game Mode: ' $GameMode
        Invoke-DevRunClickWidget { $_.text -eq 'World' } "'World' tab"
        Start-Sleep -Milliseconds 500
        Set-DevRunCycleButton 'World Type: ' $WorldType
        Invoke-DevRunClickWidget { $_.text -eq 'Create New World' } "'Create New World'"
        $waitTicks = $TimeoutSeconds * 20
        $ready = Invoke-DevRunAction 'wait.world' (@{ timeoutTicks = $waitTicks } | ConvertTo-Json -Compress)
        Write-DevRunJson ([ordered]@{ gameMode = $GameMode; worldType = $WorldType; world = $ready.message })
    }
    'screenshot' {
        if ([string]::IsNullOrWhiteSpace($Name) -or [string]::IsNullOrWhiteSpace($OutputPath)) { throw 'screenshot needs -Name and -OutputPath.' }
        $capture = (Invoke-DevRunAction 'screenshot' (@{ name = $Name } | ConvertTo-Json -Compress)).data
        $listing = (& $cliScript artifacts -BaseUrl (Get-DevRunBaseUrl) -TokenFile $tokenFile -Category screenshots -Limit 256) -join "`n" | ConvertFrom-Json
        $artifact = @($listing.artifacts | Where-Object { $_.relativePath -eq $capture.filename }) | Select-Object -First 1
        if ($null -eq $artifact) { throw "Screenshot $($capture.filename) is not in the screenshots artifact listing." }
        & $cliScript artifact -BaseUrl (Get-DevRunBaseUrl) -TokenFile $tokenFile -Category screenshots -ArtifactId $artifact.id -OutputPath $OutputPath | Out-Null
        $downloaded = (Get-FileHash -LiteralPath $OutputPath -Algorithm SHA256).Hash
        if ($downloaded -ne $capture.sha256.ToUpperInvariant()) { throw "Downloaded $OutputPath does not match the captured SHA-256." }
        Write-DevRunJson ([ordered]@{ path = (Resolve-Path -LiteralPath $OutputPath).Path; width = $capture.width; height = $capture.height; sha256 = $downloaded })
    }
    'invoke' {
        if ([string]::IsNullOrWhiteSpace($Action)) { throw 'invoke needs -Action.' }
        Write-DevRunJson (Invoke-DevRunAction $Action $ArgumentsJson)
    }
}
