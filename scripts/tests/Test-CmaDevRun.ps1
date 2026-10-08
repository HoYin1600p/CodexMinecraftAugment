[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-platform.ps1')
. (Join-Path $PSScriptRoot '../CmaBridgeConfig.Common.ps1')

if (Test-CmaWindowsPlatform) {
    Write-Output 'Test-CmaDevRun: skipped on Windows (dev-run clients are identified through /proc).'
    return
}

$devRun = Join-Path $PSScriptRoot '../cma-devrun.ps1'
$script:checks = 0
function Assert-DevRunTest([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
    $script:checks++
}
function Assert-DevRunThrows([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-DevRunTest $rejected $Message
}

$fixture = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-devrun-' + [Guid]::NewGuid().ToString('N'))
try {
    $project = Join-Path $fixture 'My Mod'
    $run = Join-Path $project 'fabric/run'
    [System.IO.Directory]::CreateDirectory((Join-Path $run 'mods')) | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $project 'gradlew'), "#!/bin/sh`nexit 0`n")
    & chmod +x (Join-Path $project 'gradlew')
    $oldJar = Join-Path $run 'mods/CodexMinecraftAugment-fabric-26.1.2-0.2.3+26.1.2.jar'
    [System.IO.File]::WriteAllText($oldJar, 'old')
    [System.IO.File]::WriteAllText((Join-Path $run 'mods/other-mod.jar'), 'other')
    $newJar = Join-Path $fixture 'CodexMinecraftAugment-fabric-26.1.2-0.2.4+26.1.2.jar'
    [System.IO.File]::WriteAllText($newJar, 'new')
    $slimJar = Join-Path $fixture 'CodexMinecraftAugment-fabric-26.1.2-0.2.4+26.1.2-slim.jar'
    [System.IO.File]::WriteAllText($slimJar, 'slim')

    $prismRoot = Join-Path $fixture 'prism'
    $prismInstance = Join-Path $prismRoot 'instances/port-holder'
    [System.IO.Directory]::CreateDirectory((Join-Path $prismInstance 'minecraft')) | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $prismRoot 'prismlauncher.cfg'), "[General]`nInstanceDir=instances`n")
    [System.IO.File]::WriteAllText((Join-Path $prismInstance 'instance.cfg'), "[General]`nname=Port Holder`n")
    [System.IO.File]::WriteAllText((Join-Path $prismInstance 'mmc-pack.json'), (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5))
    Set-CmaBridgeConfig -GameRoot (Join-Path $prismInstance 'minecraft') -Values ([ordered]@{ enabled = $true; port = 47991 }) | Out-Null

    $status = & $devRun status -Project $project -Loader fabric | ConvertFrom-Json
    Assert-DevRunTest (-not $status.running -and -not $status.bridge.configured -and -not $status.bridgeListening) 'A fresh dev run must report no client and no bridge config.'

    Assert-DevRunThrows { & $devRun launch -Project $project -Loader fabric -DryRun } 'launch must refuse a dev run without an enabled bridge.'
    Assert-DevRunThrows { & $devRun install -Project $project -Loader fabric -Jar $slimJar -BridgePort 47990 } 'install must refuse the slim jar.'
    Assert-DevRunThrows { & $devRun install -Project $project -Loader fabric -Jar $newJar } 'install must require a bridge port.'

    Assert-DevRunThrows { & $devRun install -Project $project -Loader fabric -Jar $newJar -BridgePort 47991 -PrismRoot $prismRoot } 'install must refuse a port a Prism instance already has enabled.'

    $planned = & $devRun install -Project $project -Loader fabric -Jar $newJar -BridgePort 47990 -PrismRoot $prismRoot -DryRun | ConvertFrom-Json
    Assert-DevRunTest ($planned.dryRun -and @($planned.replace) -contains (Split-Path -Leaf $oldJar) -and (Test-Path -LiteralPath $oldJar)) 'install -DryRun must list the replaced jar and change nothing.'

    $installed = & $devRun install -Project $project -Loader fabric -Jar $newJar -BridgePort 47990 -PrismRoot $prismRoot | ConvertFrom-Json
    Assert-DevRunTest ((Test-Path -LiteralPath $installed.installed) -and -not (Test-Path -LiteralPath $oldJar)) 'install must replace the previous CMA jar.'
    Assert-DevRunTest (Test-Path -LiteralPath (Join-Path $run 'mods-previous-cma/CodexMinecraftAugment-fabric-26.1.2-0.2.3+26.1.2.jar')) 'The previous CMA jar must be kept in mods-previous-cma.'
    Assert-DevRunTest (Test-Path -LiteralPath (Join-Path $run 'mods/other-mod.jar')) 'Other mods must stay in place.'
    $config = Get-CmaBridgeConfig -GameRoot $run
    Assert-DevRunTest ($config.enabled -and $config.port -eq 47990 -and $config.autoArmOnStart -and -not $config.allowMultiplayerControl) 'install must enable an auto-armed, single-player-only bridge on the given port.'

    $reinstalled = & $devRun install -Project $project -Loader fabric -Jar $newJar -BridgePort 47990 -PrismRoot $prismRoot | ConvertFrom-Json
    Assert-DevRunTest ((Test-Path -LiteralPath $reinstalled.installed) -and @($reinstalled.movedToBackup).Count -eq 0) 'Reinstalling the same jar must work and move nothing.'

    $launch = & $devRun launch -Project $project -Loader fabric -DryRun | ConvertFrom-Json
    $command = @($launch.command)
    Assert-DevRunTest ($command[0] -eq (Join-Path ((Resolve-Path $project).Path) 'gradlew')) 'launch must use the project wrapper by absolute path.'
    Assert-DevRunTest ($command[1] -eq '-p' -and $command[2] -eq (Resolve-Path $project).Path -and $command[3] -eq ':fabric:runClient') 'launch must pass the project directory explicitly so the caller directory cannot select another build.'
    Assert-DevRunTest ($launch.bridge -eq 'http://127.0.0.1:47990') 'launch must report the configured bridge URL.'

    $quit = & $devRun quit -Project $project -Loader fabric | ConvertFrom-Json
    Assert-DevRunTest ($quit.exited -and $quit.alreadyClosed -and $quit.clientDisposition -eq 'closed') 'quit on a closed client must report it as already closed.'

    $status = & $devRun status -Project $project -Loader fabric | ConvertFrom-Json
    Assert-DevRunTest ($status.bridge.port -eq 47990 -and @($status.cmaJars) -contains (Split-Path -Leaf $newJar)) 'status must show the bridge port and installed CMA jar.'
}
finally {
    if (Test-Path -LiteralPath $fixture) {
        [System.IO.Directory]::Delete($fixture, $true)
    }
}

Write-Output "Test-CmaDevRun: $script:checks checks passed."
