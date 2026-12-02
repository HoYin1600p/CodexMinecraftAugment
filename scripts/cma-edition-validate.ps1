[CmdletBinding()]
param(
    # Empty means every discovered edition profile.
    [string[]]$MinecraftVersion = @(),
    # Gradle workers for each parallel group (one group per edition directory). 0 = automatic: half the logical
    # processors in total (at least 2), split evenly across the groups, at least 2 per group.
    [ValidateRange(0, 64)]
    [int]$MaxWorkers = 0,
    # Where the per-version logs and the summary go. Default: <shadow workspace>/logs/edition-validate/<UTC time>.
    [string]$LogDirectory = '',
    # Print the groups and worker split without building.
    [switch]$DryRun,
    # Internal: run the listed versions one after another in this process (one group).
    [switch]$GroupWorker,
    [string]$RepositoryRoot = ''
)

# Builds every listed Minecraft version and its profile's loader set. Edition directories (separate Gradle projects)
# build in parallel; versions that share one directory (26.1.2, 26.2, 26.3 in editions/minecraft-26.1) build one
# after another inside that directory. Each version's jars are kept in build/editions/<version>/ (see
# cma-edition-build.ps1). Exit 0 only when every build passes.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$build = Join-Path $PSScriptRoot 'cma-edition-build.ps1'
$repository = if ($RepositoryRoot) { (Resolve-Path -LiteralPath $RepositoryRoot).Path } else { (Resolve-Path (Join-Path $PSScriptRoot '..')).Path }
$hostPath = (Get-Process -Id $PID).Path

$matrix = @(& $build -RepositoryRoot $repository -List | ConvertFrom-Json)
$requested = @(Split-CmaListParameter $MinecraftVersion)
$versions = @(if ($requested.Count) { $requested } else { $matrix | ForEach-Object minecraftVersion | Sort-Object -Unique })
if ($versions.Count -eq 0) { throw 'No edition profiles were found to validate.' }
foreach ($version in $versions) {
    if (-not ($matrix | Where-Object { $_.minecraftVersion -ceq $version })) { throw "No edition profile for Minecraft $version." }
}

function Get-TailText {
    param([string]$Path, [int]$Lines = 60)
    if (-not (Test-Path -LiteralPath $Path)) { return '(no log)' }
    return (Get-Content -LiteralPath $Path -Tail $Lines) -join [Environment]::NewLine
}

if ($GroupWorker) {
    # One group: its versions in order, a log and a result file per version. Stops at the first failure.
    New-Item -ItemType Directory -Force -Path $LogDirectory | Out-Null
    foreach ($version in $versions) {
        $log = Join-Path $LogDirectory "$version.log"
        $started = [DateTime]::UtcNow
        Write-Host "== building Minecraft $version (all profile loaders), workers $MaxWorkers"
        & $hostPath -NoProfile -NonInteractive -File $build -RepositoryRoot $repository -MinecraftVersion $version -Loader all -MaxWorkers $MaxWorkers *> $log
        $code = $LASTEXITCODE
        $seconds = [math]::Round(([DateTime]::UtcNow - $started).TotalSeconds)
        [ordered]@{ version = $version; ok = ($code -eq 0); exitCode = $code; seconds = $seconds; log = $log } |
            ConvertTo-Json | Set-Content -LiteralPath (Join-Path $LogDirectory "$version.result.json") -Encoding utf8
        if ($code -ne 0) { Write-Host "FAILED: edition build for $version (exit $code)"; exit 1 }
        Write-Host "ok: $version in ${seconds}s"
    }
    exit 0
}

# Group the requested versions by edition directory, keeping their order.
$groups = [ordered]@{}
foreach ($version in $versions) {
    $edition = [string](@($matrix | Where-Object { $_.minecraftVersion -ceq $version })[0].edition)
    if (-not $groups.Contains($edition)) { $groups[$edition] = [System.Collections.Generic.List[string]]::new() }
    $groups[$edition].Add($version)
}
$perGroup = if ($MaxWorkers -gt 0) { $MaxWorkers } else {
    $total = [math]::Max(2, [int][math]::Floor([Environment]::ProcessorCount / 2))
    [math]::Max(2, [int][math]::Floor($total / $groups.Count))
}
if (-not $LogDirectory) {
    . (Join-Path $PSScriptRoot 'agent/AgentLog.Common.ps1')
    $LogDirectory = Join-Path (Get-CmaShadowWorkspace -RepositoryRoot $repository) ('logs/edition-validate/' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss'))
}
$plan = [ordered]@{ groups = @($groups.Keys | ForEach-Object { [ordered]@{ edition = $_; versions = @($groups[$_]) } }); workersPerGroup = $perGroup; logDirectory = $LogDirectory }
if ($DryRun) { $plan | ConvertTo-Json -Depth 5; exit 0 }

New-Item -ItemType Directory -Force -Path $LogDirectory | Out-Null
Write-Host "Validating $($versions -join ', ') in $($groups.Count) parallel group(s), $perGroup Gradle workers each. Logs: $LogDirectory"
$started = [DateTime]::UtcNow
$running = [System.Collections.Generic.List[object]]::new()
try {
    foreach ($edition in $groups.Keys) {
        $groupLog = Join-Path $LogDirectory "$edition.group.log"
        $groupErr = "$groupLog.err"
        $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
        $startInfo.FileName = $hostPath
        $startInfo.UseShellExecute = $false
        $startInfo.CreateNoWindow = $true
        $startInfo.RedirectStandardOutput = $true
        $startInfo.RedirectStandardError = $true
        foreach ($arg in @(
            '-NoProfile', '-NonInteractive', '-File', $PSCommandPath, '-GroupWorker',
            '-MinecraftVersion', (@($groups[$edition]) -join ','),
            '-MaxWorkers', [string]$perGroup,
            '-LogDirectory', $LogDirectory,
            '-RepositoryRoot', $repository
        )) {
            $startInfo.ArgumentList.Add([string]$arg)
        }
        $process = [System.Diagnostics.Process]::new()
        $process.StartInfo = $startInfo
        if (-not $process.Start()) {
            $process.Dispose()
            throw "Failed to start group worker for $edition."
        }
        $outStream = [System.IO.File]::Create($groupLog)
        $errStream = [System.IO.File]::Create($groupErr)
        $outTask = $process.StandardOutput.BaseStream.CopyToAsync($outStream)
        $errTask = $process.StandardError.BaseStream.CopyToAsync($errStream)
        $running.Add([pscustomobject]@{
            edition = $edition; process = $process; exitCode = $null; log = $groupLog; errLog = $groupErr
            outStream = $outStream; errStream = $errStream; outTask = $outTask; errTask = $errTask
        })
        Write-Host "started group $edition ($(@($groups[$edition]) -join ', ')), pid $($process.Id)"
    }
    foreach ($item in $running) {
        $item.process.WaitForExit()
        $item.exitCode = $item.process.ExitCode
        if (-not $item.outTask.Wait([TimeSpan]::FromSeconds(30))) {
            Write-Warning "Timed out waiting for group $($item.edition) stdout stream to close after exit."
        }
        if (-not $item.errTask.Wait([TimeSpan]::FromSeconds(30))) {
            Write-Warning "Timed out waiting for group $($item.edition) stderr stream to close after exit."
        }
    }
} finally {
    # Never leave a build behind (Ctrl-C, a thrown error): end every group's whole process tree.
    foreach ($item in $running) {
        if (-not $item.process.HasExited) { try { $item.process.Kill($true) } catch { } }
        try { $item.outTask.Wait(2000) | Out-Null } catch { }
        try { $item.errTask.Wait(2000) | Out-Null } catch { }
        try { $item.outStream.Dispose() } catch { }
        try { $item.errStream.Dispose() } catch { }
        try { $item.process.Dispose() } catch { }
    }
}

$elapsed = [math]::Round(([DateTime]::UtcNow - $started).TotalSeconds)
$rows = foreach ($edition in $groups.Keys) {
    foreach ($version in $groups[$edition]) {
        $resultPath = Join-Path $LogDirectory "$version.result.json"
        $result = if (Test-Path -LiteralPath $resultPath) { Get-Content -LiteralPath $resultPath -Raw | ConvertFrom-Json } else { $null }
        [pscustomobject]@{
            Edition = $edition; Version = $version
            Status = $(if ($null -eq $result) { 'not run' } elseif ($result.ok) { 'passed' } else { 'FAILED' })
            Seconds = $(if ($null -eq $result) { '' } else { $result.seconds })
            Log = Join-Path $LogDirectory "$version.log"
        }
    }
}
$summary = ($rows | Format-Table -AutoSize | Out-String).TrimEnd()
Write-Host $summary
Write-Host "Wall time: ${elapsed}s"
Set-Content -LiteralPath (Join-Path $LogDirectory 'summary.txt') -Value ($summary + [Environment]::NewLine + "Wall time: ${elapsed}s") -Encoding utf8

$failed = @($rows | Where-Object { $_.Status -ne 'passed' })
if ($failed.Count -gt 0) {
    foreach ($row in $failed) {
        Write-Host "---- $($row.Version) ($($row.Status)): tail of $($row.Log)"
        Write-Host (Get-TailText -Path $row.Log)
    }
    foreach ($item in $running) {
        if ($item.exitCode -ne 0) {
            Write-Host "---- group $($item.edition) output:"
            Write-Host (Get-TailText -Path $item.log -Lines 15)
            if ((Test-Path -LiteralPath $item.errLog -PathType Leaf) -and (Get-Item -LiteralPath $item.errLog).Length -gt 0) {
                Write-Host "---- group $($item.edition) stderr:"
                Write-Host (Get-TailText -Path $item.errLog -Lines 30)
            }
        }
    }
    Write-Host "FAILED: edition validation for $(@($failed | ForEach-Object Version) -join ', ')"
    exit 1
}
Write-Host "Edition validation passed for: $($versions -join ', ')"
exit 0
