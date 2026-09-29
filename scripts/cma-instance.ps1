[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('status', 'build', 'deploy', 'launch', 'ready', 'stop')]
    [string]$Operation,
    [Parameter(Mandatory = $true)]
    [string]$InstanceName,
    [string]$PrismRoot = '',
    [string]$PrismLauncher = '',
    [string]$RuntimeDirectory = '',
    [string]$WorldName = '',
    [ValidateRange(-1, 2147483647)]
    [int]$WorldIndex = -1,
    [ValidateRange(30, 1800)]
    [int]$TimeoutSeconds = 900,
    [ValidateRange(0, 600)]
    [int]$ForceAfterShutdownSeconds = 0,
    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

. (Join-Path $PSScriptRoot 'cma-platform.ps1')
. (Join-Path $PSScriptRoot 'cma-shutdown.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$prism = Join-Path $PSScriptRoot 'prism-codex.ps1'
$fastSession = Join-Path $PSScriptRoot 'cma-fast-session.ps1'
if ([string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot = Get-CmaDefaultPrismRoot }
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
        & (Get-CmaGradleWrapper -RepositoryRoot $repositoryRoot) clean build --no-daemon 2>&1 |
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

function Stop-CmaClient {
    param($Instance)
    if (-not $Instance.running) {
        Write-Event 'stop.not-running' 'Client was not running.' @{ instance = $Instance.name }
        return [ordered]@{ state = 'not-running'; forced = $false }
    }
    $processId = [int]$Instance.processId
    $logPath = Join-Path ([string]$Instance.gameRoot) 'logs/latest.log'
    $offset = if (Test-Path -LiteralPath $logPath -PathType Leaf) { (Get-Item -LiteralPath $logPath).Length } else { 0 }
    Write-Event 'stop.plan' 'Requesting a normal client shutdown.' @{
        instance = $Instance.name; processId = $processId; log = $logPath
        forceAfterShutdownSeconds = $ForceAfterShutdownSeconds; dryRun = [bool]$DryRun
    }
    if ($DryRun) {
        return [ordered]@{ state = 'dry-run'; processId = $processId; forced = $false }
    }
    if ((Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset 0)).complete) {
        Write-Event 'stop.already-shut-down' 'The running client already logged a complete shutdown; not sending client.quit.' @{ processId = $processId }
        $offset = 0
    } else {
        $quit = (& (Join-Path $PSScriptRoot 'cma-agent.ps1') do -InstanceName ([string]$Instance.instanceId) `
            -Action client.quit -ArgumentsJson '{}' -PrismRoot $PrismRoot) | ConvertFrom-Json
        Write-Event 'stop.quit' 'client.quit acknowledged.' @{ status = $quit.status; message = $quit.message }
        if ($quit.status -ne 'SUCCEEDED') { throw "client.quit was not accepted: $($quit.message)" }
    }
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $evidenceSince = $null
    while ([DateTime]::UtcNow -lt $deadline) {
        $alive = $null -ne (Get-Process -Id $processId -ErrorAction SilentlyContinue)
        $evidence = Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset $offset)
        if ($evidence.complete -and $null -eq $evidenceSince) { $evidenceSince = [DateTime]::UtcNow }
        $seconds = if ($null -eq $evidenceSince) { 0 } else { ([DateTime]::UtcNow - $evidenceSince).TotalSeconds }
        $decision = Get-CmaStopDecision -ProcessAlive $alive -Evidence $evidence -SecondsSinceEvidence $seconds `
            -ForceAfterShutdownSeconds $ForceAfterShutdownSeconds
        if ($decision -eq 'exited') {
            Write-Event 'stop.exited' 'Client process exited.' @{ processId = $processId; evidence = $evidence }
            return [ordered]@{ state = 'exited'; processId = $processId; forced = $false; evidence = $evidence }
        }
        if ($decision -eq 'force') {
            Write-Event 'stop.forced' 'Client stalled after a completed shutdown; ending the exact process.' @{
                processId = $processId; evidence = $evidence; secondsAfterShutdown = [int]$seconds
            }
            Stop-Process -Id $processId -Force
            Wait-Process -Id $processId -Timeout 30 -ErrorAction SilentlyContinue
            return [ordered]@{ state = 'forced-after-shutdown'; processId = $processId; forced = $true; evidence = $evidence }
        }
        if ($decision -eq 'stalled' -and $seconds -ge 20) {
            Write-Event 'stop.stalled' 'Client stalled after a completed shutdown; not forcing.' @{ processId = $processId; evidence = $evidence }
            throw "Client process $processId stalled after a completed shutdown. Rerun stop with -ForceAfterShutdownSeconds to end it."
        }
        Start-Sleep -Milliseconds 1000
    }
    $evidence = Get-CmaShutdownEvidence -LogLines (Read-CmaLogLinesFrom -Path $logPath -Offset $offset)
    if ($evidence.complete) {
        throw "Client process $processId stalled after a completed shutdown. Rerun stop with -ForceAfterShutdownSeconds to end it."
    }
    throw "Client process $processId did not complete shutdown within $TimeoutSeconds seconds; not forcing."
}

try {
    Write-Event 'request' $Operation @{ instance = $InstanceName; dryRun = [bool]$DryRun }
    $resolved = Resolve-Instance
    $instance = $resolved.instance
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
    if ($Operation -eq 'stop') {
        $result['stop'] = Stop-CmaClient -Instance $instance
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
