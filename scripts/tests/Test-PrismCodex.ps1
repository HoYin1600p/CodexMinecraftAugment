[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\cma-runtime-paths.ps1')

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$script = Join-Path $repository 'scripts/prism-codex.ps1'
$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-prism-test-" + [Guid]::NewGuid().ToString('N'))
$prismRoot = Join-Path $workspace 'PrismLauncher'
$instances = Join-Path $prismRoot 'custom-instances'
$runtime = Join-Path $workspace 'runtime'
$previousCmaRuntimeRoot = $env:CMA_RUNTIME_ROOT
$previousPattern = $env:CMA_GAME_PROCESS_PATTERN
$env:CMA_RUNTIME_ROOT = Join-Path $workspace 'cma-client-runtime'

try {
    New-Item -ItemType Directory -Path $instances -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $prismRoot 'prismlauncher.cfg'),
        "[General]`nInstanceDir=custom-instances`n",
        [System.Text.UTF8Encoding]::new($false)
    )

    $instancePath = Join-Path $instances 'cma-remastered-id'
    New-Item -ItemType Directory -Path (Join-Path $instancePath '.minecraft') -Force | Out-Null
    $gameRoot = Join-Path $instancePath '.minecraft'
    $registryDirectory = Split-Path -Parent (Get-CmaRuntimeRegistryPath -GameRoot $gameRoot)
    New-Item -ItemType Directory -Path $registryDirectory -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $registryDirectory 'bridge-instance.json'),
        (@{
            processId = $PID
            lifecyclePhase = 'world_ready'
            windowFocused = $false
            updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
            bridge = @{ address = '127.0.0.1:47777'; running = $true }
            control = @{ controlling = $false; activeAction = '' }
        } | ConvertTo-Json -Depth 5),
        [System.Text.UTF8Encoding]::new($false)
    )
    [System.IO.File]::WriteAllText(
        (Join-Path $instancePath 'instance.cfg'),
        "[General]`nname=CMA Remastered`nOverrideJavaLocation=true`nOverrideJavaArgs=true`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    [System.IO.File]::WriteAllText(
        (Join-Path $instancePath 'mmc-pack.json'),
        (@{
            components = @(
                @{ uid = 'net.minecraft'; version = '1.18.2' }
                @{ uid = 'net.minecraftforge'; version = '40.3.11' }
            )
        } | ConvertTo-Json -Depth 5),
        [System.Text.UTF8Encoding]::new($false)
    )

    # The registry names this test host (pwsh) as the game: a stand-in only when the image pattern says so.
    $env:CMA_GAME_PROCESS_PATTERN = '^pwsh$'
    $list = (& $script list -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    if ($list.count -ne 1 -or $list.instances[0].name -ne 'CMA Remastered') {
        throw 'Prism interface did not enumerate the synthetic instance.'
    }
    if (-not $list.instances[0].cmaRuntime.processActive -or
            $list.instances[0].cmaRuntime.lifecyclePhase -ne 'world_ready') {
        throw 'Prism interface did not expose the live CMA runtime registry.'
    }
    if (-not $list.instances[0].running -or $list.instances[0].processId -ne $PID -or $list.instances[0].processMatch -ne 'registry') {
        throw 'A registry PID with the game image was not reported as the running game.'
    }
    # Recycled PID: with the real java/javaw image rule the same registry PID belongs to a non-game process, so it is
    # stale: not running, reported as stale, and a launch is not skipped as already running.
    $env:CMA_GAME_PROCESS_PATTERN = ''
    $stale = (& $script list -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    $staleRow = $stale.instances[0]
    if ($staleRow.running -or $staleRow.processId -ne 0 -or $staleRow.staleRegistryPid -ne $PID -or
            $staleRow.staleRegistryReason -notmatch '^image_mismatch' -or $staleRow.cmaRuntime.processActive) {
        throw "A recycled registry PID must be reported stale, not running: $($staleRow | ConvertTo-Json -Depth 4 -Compress)"
    }
    $staleLaunch = (& $script launch -Instance 'CMA Remastered' -PrismRoot $prismRoot -PrismLauncher (Get-Process -Id $PID).Path `
        -RuntimeDirectory $runtime -DryRun) | ConvertFrom-Json
    if ($staleLaunch.alreadyRunning) { throw 'A stale registry PID made launch report alreadyRunning.' }
    $env:CMA_GAME_PROCESS_PATTERN = '^pwsh$'

    $byName = (& $script resolve -Instance 'CMA Remastered' -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    if ($byName.instance.instanceId -ne 'cma-remastered-id') {
        throw 'Prism interface did not resolve the display name to its folder ID.'
    }

    $byId = (& $script resolve -Instance 'cma-remastered-id' -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    if ($byId.instance.gameRoot -ne (Join-Path $instancePath '.minecraft')) {
        throw 'Prism interface returned the wrong game root.'
    }

    $alternateInstancePath = Join-Path $instances 'cma-asgard-id'
    New-Item -ItemType Directory -Path (Join-Path $alternateInstancePath '.minecraft') -Force | Out-Null
    New-Item -ItemType Directory -Path (Join-Path $alternateInstancePath 'minecraft/mods') -Force | Out-Null
    New-Item -ItemType Directory -Path (Join-Path $alternateInstancePath 'minecraft/config') -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $alternateInstancePath 'instance.cfg'),
        "[General]`nname=CMA Asgard`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    [System.IO.File]::WriteAllText(
        (Join-Path $alternateInstancePath 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5),
        [System.Text.UTF8Encoding]::new($false)
    )

    $alternate = (& $script resolve -Instance 'CMA Asgard' -PrismRoot $prismRoot -RuntimeDirectory $runtime) | ConvertFrom-Json
    if ($alternate.instance.gameRoot -ne (Join-Path $alternateInstancePath 'minecraft')) {
        throw 'Prism interface did not detect the populated minecraft game root.'
    }

    $hostExecutable = (Get-Process -Id $PID).Path
    $launch = (& $script launch `
        -Instance 'CMA Remastered' `
        -PrismRoot $prismRoot `
        -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime `
        -DryRun) | ConvertFrom-Json
    if ($launch.requestSubmitted -or -not $launch.dryRun) {
        throw 'Dry-run launch unexpectedly started a process.'
    }
    if ($launch.arguments[0] -ne '--launch' -or $launch.arguments[1] -ne 'cma-remastered-id') {
        throw 'Launch did not use the exact Prism instance folder ID.'
    }
    if (-not (Test-Path -LiteralPath $launch.eventPath -PathType Leaf)) {
        throw 'Prism interface did not retain its JSONL event log.'
    }

    $offline = (& $script launch `
        -Instance 'CMA Remastered' `
        -PrismRoot $prismRoot `
        -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime `
        -Server '127.0.0.1:25587' `
        -OfflineName 'Relic_Tester1' `
        -DryRun) | ConvertFrom-Json
    if ($offline.requestSubmitted -or (@($offline.arguments) -join ' ') -cne '--launch cma-remastered-id --server 127.0.0.1:25587 --offline Relic_Tester1') {
        throw 'Offline launch did not pass the exact Prism --offline player name.'
    }
    foreach ($invalidName in @('ab', 'NameLongerThan16c', 'Relic Tester', 'Relic-Tester', '--offline')) {
        $rejected = $false
        try {
            & $script launch -Instance 'CMA Remastered' -PrismRoot $prismRoot -PrismLauncher $hostExecutable `
                -RuntimeDirectory $runtime -OfflineName $invalidName -DryRun | Out-Null
        } catch {
            $rejected = $_.Exception.Message -like 'OfflineName must be*'
        }
        if (-not $rejected) { throw "Offline launch accepted an invalid Minecraft username: $invalidName" }
    }
    $conflictRejected = $false
    try {
        & $script launch -Instance 'CMA Remastered' -PrismRoot $prismRoot -PrismLauncher $hostExecutable `
            -RuntimeDirectory $runtime -OfflineName 'RelicTester' -Profile 'SomeAccount' -DryRun | Out-Null
    } catch {
        $conflictRejected = $_.Exception.Message -like 'OfflineName and Profile are mutually exclusive*'
    }
    if (-not $conflictRejected) { throw 'Offline launch accepted a Prism account profile at the same time.' }

    $prismStyleLine = 'C:/Java/bin/javaw.exe -cp "' + ($instancePath.Replace('\', '/')) + '/libraries/a.jar;x.jar" -javaagent:unsup.jar'
    if (-not (Test-CmaCommandLineUsesPath -CommandLine $prismStyleLine -Path $instancePath)) {
        throw 'Running-instance detection missed a forward-slash Prism command line.'
    }
    if (Test-CmaCommandLineUsesPath -CommandLine $prismStyleLine.Replace('cma-remastered-id', 'cma-remastered-id 2') -Path $instancePath) {
        throw 'Running-instance detection matched a different instance with the same name prefix.'
    }

    Write-Output 'CMA Prism interface test passed.'
} finally {
    if ($null -eq $previousPattern) {
        Remove-Item Env:CMA_GAME_PROCESS_PATTERN -ErrorAction SilentlyContinue
    } else {
        $env:CMA_GAME_PROCESS_PATTERN = $previousPattern
    }
    if ($null -eq $previousCmaRuntimeRoot) {
        Remove-Item Env:CMA_RUNTIME_ROOT -ErrorAction SilentlyContinue
    } else {
        $env:CMA_RUNTIME_ROOT = $previousCmaRuntimeRoot
    }
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
