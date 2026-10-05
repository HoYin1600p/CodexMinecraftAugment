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
    Write-Output 'CMA instance lifecycle dry-run test passed.'

    # quit: stubbed resolver and CMA action submitter, a disposable pwsh process stands in for the game.
    $stubs = Join-Path $workspace 'stubs'
    New-Item -ItemType Directory -Path $stubs -Force | Out-Null
    $resolveStub = Join-Path $stubs 'resolve.ps1'
    $agentStub = Join-Path $stubs 'agent.ps1'
    $callLog = Join-Path $stubs 'calls.txt'
    Set-Content -LiteralPath $resolveStub -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $Instance, $PrismRoot, $PrismLauncher)
$id = [int]$env:CMA_TEST_PID
[ordered]@{ instance = [ordered]@{ name = 'Quit Test'; instanceId = 'quit-test'; running = ($id -gt 0); processId = $id } } | ConvertTo-Json
'@
    # Kills the stand-in process on call number $env:CMA_TEST_KILL_ON (never called by the script under test).
    Set-Content -LiteralPath $agentStub -Encoding utf8NoBOM -Value @'
param([Parameter(Position = 0)]$Operation, $InstanceName, $Action, $ArgumentsJson, $PrismRoot)
Add-Content -LiteralPath $env:CMA_TEST_CALLS -Value "$Operation $InstanceName $Action"
$count = @(Get-Content -LiteralPath $env:CMA_TEST_CALLS).Count
if ($env:CMA_TEST_THROW -eq '1') { throw 'bridge unavailable' }
if ($count -ge [int]$env:CMA_TEST_KILL_ON) { Stop-Process -Id ([int]$env:CMA_TEST_PID) -Force }
'{}'
'@
    function Invoke-QuitCase {
        param([int]$KillOn, [bool]$Running = $true, [string]$Throw = '0', [int]$Timeout = 2)
        $env:CMA_TEST_CALLS = $callLog
        Remove-Item -LiteralPath $callLog -ErrorAction SilentlyContinue
        New-Item -ItemType File -Path $callLog -Force | Out-Null
        $proc = $null
        if ($Running) { $proc = Start-Process -FilePath $hostExecutable -ArgumentList '-NoProfile', '-Command', 'Start-Sleep 120' -PassThru -WindowStyle Hidden }
        $env:CMA_TEST_PID = if ($Running) { [string]$proc.Id } else { '0' }
        $env:CMA_TEST_KILL_ON = [string]$KillOn
        $env:CMA_TEST_THROW = $Throw
        try {
            $json = & $script quit -Instance 'Quit Test' -PrismRoot $prismRoot -RuntimeDirectory $runtime `
                -TimeoutSec $Timeout -ResolveScript $resolveStub -AgentScript $agentStub
            $code = $LASTEXITCODE
            return [pscustomobject]@{
                result = ($json | ConvertFrom-Json); code = $code; pid = $env:CMA_TEST_PID
                calls = @(Get-Content -LiteralPath $callLog).Count
                alive = ($null -ne $proc -and $null -ne (Get-Process -Id $proc.Id -ErrorAction SilentlyContinue))
            }
        } finally {
            if ($null -ne $proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
        }
    }
    $case = Invoke-QuitCase -KillOn 1
    if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.retried -or $case.result.reason -ne 'exited' -or
        $case.calls -ne 1 -or [string]$case.result.pid -ne $case.pid -or $case.result.clientDisposition -ne 'closed') {
        throw "quit (exits on first client.quit) gave an unexpected result: $($case.result | ConvertTo-Json -Compress)"
    }
    $case = Invoke-QuitCase -KillOn 2
    if ($case.code -ne 0 -or -not $case.result.exited -or -not $case.result.retried -or
        $case.result.reason -ne 'exited_after_retry' -or $case.calls -ne 2) {
        throw "quit (exits after retry) gave an unexpected result: $($case.result | ConvertTo-Json -Compress)"
    }
    $case = Invoke-QuitCase -KillOn 99 -Throw '1'
    if ($case.code -ne 1 -or $case.result.exited -or -not $case.result.retried -or $case.calls -ne 2 -or
        $case.result.reason -ne 'still_running_after_retry' -or -not $case.alive -or
        $null -ne $case.result.PSObject.Properties['clientDisposition'] -or @($case.result.quitErrors).Count -ne 1) {
        throw "quit (stuck process) must retry once, report it and never kill it: $($case.result | ConvertTo-Json -Compress)"
    }
    $case = Invoke-QuitCase -KillOn 1 -Running $false
    if ($case.code -ne 0 -or -not $case.result.exited -or $case.result.reason -ne 'already_closed' -or
        $null -ne $case.result.pid -or $case.calls -ne 0) {
        throw "quit (not running) must report already_closed without sending anything: $($case.result | ConvertTo-Json -Compress)"
    }
    Write-Output 'CMA instance quit tests passed.'
} finally {
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
