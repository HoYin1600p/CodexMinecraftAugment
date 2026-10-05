[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('status', 'build', 'deploy', 'launch', 'ready', 'quit')]
    [string]$Operation,
    [Parameter(Mandatory = $true)]
    [Alias('Instance')]
    [string]$InstanceName,
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$RuntimeDirectory = '',
    [string]$WorldName = '',
    [ValidateRange(-1, 2147483647)]
    [int]$WorldIndex = -1,
    [ValidateRange(30, 1800)]
    [int]$TimeoutSeconds = 900,
    # quit only: seconds to wait for the game process to exit after each client.quit (sent twice at most).
    [Alias('TimeoutSec')]
    [ValidateRange(1, 600)]
    [int]$QuitTimeoutSeconds = 60,
    # quit only: test seams for the instance resolver and the CMA action submitter. Defaults are the real scripts.
    [string]$ResolveScript = '',
    [string]$AgentScript = '',
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$prism = Join-Path $PSScriptRoot 'prism-codex.ps1'
if (-not [string]::IsNullOrWhiteSpace($ResolveScript)) { $prism = $ResolveScript }
$agentScript = if ([string]::IsNullOrWhiteSpace($AgentScript)) { Join-Path $PSScriptRoot 'cma-agent.ps1' } else { $AgentScript }
$fastSession = Join-Path $PSScriptRoot 'cma-fast-session.ps1'
if ([string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher' }
if ([string]::IsNullOrWhiteSpace($RuntimeDirectory)) {
    . (Join-Path $PSScriptRoot 'cma-shadow-paths.ps1')
    $RuntimeDirectory = Get-CmaOperationalDirectory -Name 'instance-runtime'
}
$dateDirectory = Join-Path ([System.IO.Path]::GetFullPath($RuntimeDirectory)) ([DateTime]::UtcNow.ToString('yyyy-MM-dd'))
$eventPath = Join-Path $dateDirectory 'events.jsonl'
New-Item -ItemType Directory -Path $dateDirectory -Force | Out-Null

function Write-Event {
    param([string]$Type, [string]$Message, $Data = $null)
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $eventPath -Value ($record | ConvertTo-Json -Depth 30 -Compress) -Encoding UTF8
}

function Resolve-Instance {
    $arguments = @{ Instance = $InstanceName; PrismRoot = $PrismRoot }
    if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) { $arguments.PrismLauncher = $PrismLauncher }
    return (& $prism resolve @arguments) | ConvertFrom-Json
}

function Get-CompleteJar {
    $properties = Get-Content -LiteralPath (Join-Path $repositoryRoot 'gradle.properties')
    $versionLine = $properties | Where-Object { $_ -match '^mod_version=' } | Select-Object -First 1
    if ($null -eq $versionLine) { throw 'mod_version is missing from gradle.properties.' }
    $version = $versionLine.Substring($versionLine.IndexOf('=') + 1).Trim()
    $path = Join-Path $repositoryRoot "build/libs/CodexMinecraftAugment-$version.jar"
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Complete CMA jar was not produced: $path"
    }
    return Get-Item -LiteralPath $path
}

function Build-Cma {
    Write-Event 'build.start' 'Starting clean CMA build.' @{ repository = $repositoryRoot }
    if (-not $DryRun) {
        & (Join-Path $repositoryRoot 'gradlew.bat') clean build --no-daemon 2>&1 |
            ForEach-Object { Write-Host $_ }
        if ($LASTEXITCODE -ne 0) { throw "CMA build failed with exit code $LASTEXITCODE." }
    }
    $jar = if ($DryRun) { $null } else { Get-CompleteJar }
    Write-Event 'build.complete' 'CMA build completed.' @{ jar = if ($null -eq $jar) { '' } else { $jar.FullName } }
    return $jar
}

function Deploy-Cma {
    param($Instance, $Jar)
    if ($Instance.running) {
        throw "Refusing to replace CMA while '$($Instance.name)' is running (PID $($Instance.processId))."
    }
    $mods = Join-Path ([string]$Instance.gameRoot) 'mods'
    $destination = Join-Path $mods $Jar.Name
    $existing = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$' })
    $backup = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
    Write-Event 'deploy.plan' 'Prepared CMA deployment.' @{
        instance = $Instance.name; source = $Jar.FullName; destination = $destination
        existing = @($existing | ForEach-Object { $_.FullName }); backup = $backup; dryRun = [bool]$DryRun
    }
    if (-not $DryRun) {
        New-Item -ItemType Directory -Path $backup -Force | Out-Null
        foreach ($file in $existing) { Move-Item -LiteralPath $file.FullName -Destination $backup -Force }
        Copy-Item -LiteralPath $Jar.FullName -Destination $destination -Force
        $sourceHash = (Get-FileHash -LiteralPath $Jar.FullName -Algorithm SHA256).Hash
        $destinationHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash
        if ($sourceHash -ne $destinationHash) { throw 'Deployed CMA jar hash does not match the build artifact.' }
        $enabled = @(Get-ChildItem -LiteralPath $mods -Filter 'CodexMinecraftAugment-*.jar' -File)
        if ($enabled.Count -ne 1) { throw "Expected one enabled CMA jar after deployment, found $($enabled.Count)." }
    }
    Write-Event 'deploy.complete' 'CMA deployment completed.' @{ destination = $destination; backup = $backup }
    return [ordered]@{ destination = $destination; backup = $backup; dryRun = [bool]$DryRun }
}

# Identity of the exact game process: PID plus start time, so a recycled PID is never mistaken for it.
function Get-GameProcessStart {
    param([int]$ProcessId)
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $null }
    try { return $process.StartTime.ToUniversalTime().Ticks } catch { return 0 }
}

function Test-GameProcessAlive {
    param([int]$ProcessId, $StartTicks)
    $current = Get-GameProcessStart -ProcessId $ProcessId
    return ($null -ne $current -and $current -eq $StartTicks)
}

function Wait-GameProcessExit {
    param([int]$ProcessId, $StartTicks, [int]$Seconds)
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        if (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks)) { return $true }
        Start-Sleep -Milliseconds 500
    }
    return (-not (Test-GameProcessAlive -ProcessId $ProcessId -StartTicks $StartTicks))
}

# Sends the standalone client.quit action through cma-agent.ps1. The result is only an acknowledgement; the
# caller verifies the process exit. Never force-kills.
function Send-ClientQuit {
    param($Instance)
    try {
        & $agentScript do -InstanceName ([string]$Instance.instanceId) -Action 'client.quit' -ArgumentsJson '{}' `
            -PrismRoot $PrismRoot 2>&1 | Out-Null
        return ''
    } catch {
        return $_.Exception.Message
    }
}

function Invoke-QuitOperation {
    param($Instance)
    $pid_ = if ($Instance.running) { [int]$Instance.processId } else { 0 }
    $startTicks = if ($pid_ -gt 0) { Get-GameProcessStart -ProcessId $pid_ } else { $null }
    $out = [ordered]@{ instance = [string]$Instance.name; pid = $null; exited = $true; retried = $false; reason = 'already_closed' }
    if ($pid_ -le 0 -or $null -eq $startTicks) {
        $out.clientDisposition = 'closed'
        return $out
    }
    $out.pid = $pid_
    $errors = @()
    $err = Send-ClientQuit -Instance $Instance
    if ($err) { $errors += $err }
    $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $QuitTimeoutSeconds
    if ($exited) {
        $out.reason = 'exited'
    } else {
        $out.retried = $true
        $err = Send-ClientQuit -Instance $Instance
        if ($err) { $errors += $err }
        $exited = Wait-GameProcessExit -ProcessId $pid_ -StartTicks $startTicks -Seconds $QuitTimeoutSeconds
        $out.reason = if ($exited) { 'exited_after_retry' } else { 'still_running_after_retry' }
    }
    $out.exited = [bool]$exited
    if ($errors.Count -gt 0) { $out.quitErrors = @($errors | Select-Object -Unique) }
    # Value for Finish-CmaWork.ps1 -ClientDisposition; absent while the client is still running.
    if ($exited) { $out.clientDisposition = 'closed' }
    return $out
}

try {
    Write-Event 'request' $Operation @{ instance = $InstanceName; dryRun = [bool]$DryRun }
    $resolved = Resolve-Instance
    $instance = $resolved.instance
    if ($Operation -eq 'quit') {
        $quit = Invoke-QuitOperation -Instance $instance
        Write-Event 'result' "quit completed." $quit
        $quit | ConvertTo-Json -Depth 10
        if (-not $quit.exited) { exit 1 }
        exit 0
    }
    $result = [ordered]@{ schemaVersion = 1; operation = $Operation; instance = $instance; eventPath = $eventPath }
    if ($Operation -eq 'build' -or $Operation -eq 'deploy' -or $Operation -eq 'ready') {
        $jar = Build-Cma
        $result['jar'] = if ($null -eq $jar) { '' } else { $jar.FullName }
    }
    if ($Operation -eq 'deploy' -or $Operation -eq 'ready') {
        if ($DryRun -and $null -eq $jar) {
            $jar = [pscustomobject]@{ Name = 'CodexMinecraftAugment-dry-run.jar'; FullName = '<dry-run>' }
        }
        $result['deploy'] = Deploy-Cma -Instance $instance -Jar $jar
    }
    if ($Operation -eq 'launch' -or ($Operation -eq 'ready' -and $DryRun)) {
        $launchArgs = @{
            Instance = [string]$instance.instanceId; PrismRoot = $PrismRoot
            WaitForGameSeconds = $TimeoutSeconds; DryRun = $DryRun
        }
        if (-not [string]::IsNullOrWhiteSpace($PrismLauncher)) { $launchArgs.PrismLauncher = $PrismLauncher }
        $result['launch'] = (& $prism launch @launchArgs) | ConvertFrom-Json
    }
    if ($Operation -eq 'ready' -and -not $DryRun) {
        $result['ready'] = (& $fastSession ready -InstanceName ([string]$instance.instanceId) `
            -PrismRoot $PrismRoot -PrismLauncher $PrismLauncher -LaunchTimeoutSeconds $TimeoutSeconds `
            -WorldName $WorldName -WorldIndex $WorldIndex) | ConvertFrom-Json
    }
    Write-Event 'result' "$Operation completed." $result
    $result | ConvertTo-Json -Depth 50
} catch {
    Write-Event 'failure' $_.Exception.Message @{ operation = $Operation; instance = $InstanceName }
    throw
}
