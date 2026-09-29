[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$script = Join-Path $repository 'scripts/cma-instance.ps1'
$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-instance-test-" + [Guid]::NewGuid().ToString('N'))
$prismRoot = Join-Path $workspace 'PrismLauncher'
$instances = Join-Path $prismRoot 'instances'
$runtime = Join-Path $workspace 'runtime'

try {
    New-Item -ItemType Directory -Path $instances -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $prismRoot 'prismlauncher.cfg'),
        "[General]`nInstanceDir=instances`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    $instance = Join-Path $instances 'cma-test-id'
    New-Item -ItemType Directory -Path (Join-Path $instance '.minecraft/mods') -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $instance 'instance.cfg'),
        "[General]`nname=CMA Pipeline Test`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    [System.IO.File]::WriteAllText(
        (Join-Path $instance 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5),
        [System.Text.UTF8Encoding]::new($false)
    )

    $hostExecutable = (Get-Process -Id $PID).Path
    $result = (& $script ready `
        -InstanceName 'CMA Pipeline Test' `
        -PrismRoot $prismRoot `
        -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime `
        -DryRun) | ConvertFrom-Json
    if ($result.operation -ne 'ready' -or -not $result.deploy.dryRun -or -not $result.launch.dryRun) {
        throw 'CMA instance pipeline did not complete its dry-run lifecycle.'
    }
    if (-not (Test-Path -LiteralPath $result.eventPath -PathType Leaf)) {
        throw 'CMA instance pipeline did not retain its event log.'
    }
    if (@(Get-ChildItem -LiteralPath (Join-Path $instance '.minecraft/mods') -File).Count -ne 0) {
        throw 'CMA instance pipeline modified the synthetic instance during dry-run.'
    }
    . (Join-Path $repository 'scripts/cma-shutdown.ps1')
    $singleplayer = @(
        '[00:20:41] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Stopping server',
        '[00:20:42] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ThreadedAnvilChunkStorage: All dimensions are saved',
        '[00:20:44] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Stopping!'
    )
    if (-not (Get-CmaShutdownEvidence -LogLines $singleplayer).complete) { throw 'A saved singleplayer shutdown was not recognized.' }
    if ((Get-CmaShutdownEvidence -LogLines $singleplayer[0, 2]).complete) { throw 'An unsaved singleplayer shutdown was treated as complete.' }
    if (-not (Get-CmaShutdownEvidence -LogLines $singleplayer[2]).complete) { throw 'A multiplayer client shutdown was not recognized.' }
    if ((Get-CmaShutdownEvidence -LogLines @()).complete) { throw 'Missing shutdown evidence was treated as complete.' }
    $complete = Get-CmaShutdownEvidence -LogLines $singleplayer
    $incomplete = Get-CmaShutdownEvidence -LogLines @()
    $cases = @(
        @{ alive = $false; evidence = $incomplete; seconds = 0; force = 0; expected = 'exited' },
        @{ alive = $true; evidence = $incomplete; seconds = 99; force = 5; expected = 'waiting' },
        @{ alive = $true; evidence = $complete; seconds = 99; force = 0; expected = 'stalled' },
        @{ alive = $true; evidence = $complete; seconds = 2; force = 5; expected = 'waiting' },
        @{ alive = $true; evidence = $complete; seconds = 5; force = 5; expected = 'force' }
    )
    foreach ($case in $cases) {
        $decision = Get-CmaStopDecision -ProcessAlive $case.alive -Evidence $case.evidence -SecondsSinceEvidence $case.seconds `
            -ForceAfterShutdownSeconds $case.force
        if ($decision -ne $case.expected) { throw "Stop decision was '$decision', expected '$($case.expected)'." }
    }
    $stop = (& $script stop -InstanceName 'CMA Pipeline Test' -PrismRoot $prismRoot -PrismLauncher $hostExecutable `
        -RuntimeDirectory $runtime -DryRun) | ConvertFrom-Json
    if ($stop.operation -ne 'stop' -or $stop.stop.state -ne 'not-running') { throw 'Stop did not report a stopped synthetic instance.' }
    Write-Output 'CMA instance lifecycle dry-run test passed.'
} finally {
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
