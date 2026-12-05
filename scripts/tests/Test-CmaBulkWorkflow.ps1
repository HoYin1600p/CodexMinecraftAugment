[CmdletBinding()]
param()

# Offline regression suite for CMA bulk runner, reporter, spec linter, and cma-new-world.ps1.
# Exercises BOTH .agents/ and .claude/ adapters in completely isolated temporary directories
# without touching any real Prism instance, shadow workspace, or Python __pycache__.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$scriptsRoot = Split-Path -Parent $PSScriptRoot
$repoRoot = (Resolve-Path -LiteralPath (Split-Path -Parent $scriptsRoot)).Path
$pwsh = (Get-Process -Id $PID).Path
$pythonCmd = Get-Command python -ErrorAction SilentlyContinue
if (-not $pythonCmd) { $pythonCmd = Get-Command python3 -ErrorAction SilentlyContinue }
if (-not $pythonCmd) { throw 'python (or python3) is required to run Test-CmaBulkWorkflow.ps1.' }
$pythonExe = $pythonCmd.Source

$sandbox = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-bulk-workflow-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $sandbox -Force | Out-Null

$failures = [System.Collections.Generic.List[string]]::new()
$passedChecks = 0

function Assert-True([bool]$Condition, [string]$Message) {
    if (-not $Condition) {
        $script:failures.Add($Message)
    } else {
        $script:passedChecks++
    }
}

function Invoke-IsolatedProcess {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @(),
        [string]$WorkingDirectory = $sandbox,
        [hashtable]$EnvOverrides = @{}
    )
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $FilePath
    foreach ($arg in $Arguments) { [void]$psi.ArgumentList.Add([string]$arg) }
    $psi.WorkingDirectory = $WorkingDirectory
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    foreach ($k in $EnvOverrides.Keys) {
        $val = $EnvOverrides[$k]
        if ($null -eq $val -or $val -eq '') {
            [void]$psi.Environment.Remove($k)
        } else {
            $psi.Environment[$k] = [string]$val
        }
    }
    $proc = [System.Diagnostics.Process]::new()
    $proc.StartInfo = $psi
    try {
        [void]$proc.Start()
        $stdoutTask = $proc.StandardOutput.ReadToEndAsync()
        $stderrTask = $proc.StandardError.ReadToEndAsync()
        $proc.WaitForExit()
        $stdout = $stdoutTask.GetAwaiter().GetResult()
        $stderr = $stderrTask.GetAwaiter().GetResult()
        return [pscustomobject]@{
            ExitCode = $proc.ExitCode
            Stdout   = $stdout
            Stderr   = $stderr
            Output   = ($stdout + "`n" + $stderr).Trim()
        }
    } finally {
        $proc.Dispose()
    }
}

try {
    # Shared stub mc-check scripts inside sandbox
    $failStub = Join-Path $sandbox 'stub-exit7.ps1'
    Set-Content -LiteralPath $failStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
Write-Output "stub-exit7 root=$CmaRepo prism=$PrismRoot"
exit 7
'@

    $noopStub = Join-Path $sandbox 'stub-stale-noop.ps1'
    Set-Content -LiteralPath $noopStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
Write-Output "stub-stale-noop (does not update last-run.json)"
exit 0
'@

    $passStub = Join-Path $sandbox 'stub-pass.ps1'
    Set-Content -LiteralPath $passStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
$report = [ordered]@{
    spec      = (Split-Path -Leaf $Spec)
    instance  = $Instance
    startedAt = (Get-Date).ToString('o')
    ok        = $true
    results   = @(
        [ordered]@{ name = 'synthetic check'; status = 'PASS'; detail = 'ok' }
    )
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
exit 0
'@

    $emptyZeroCheckStub = Join-Path $sandbox 'stub-empty-zero-checks.ps1'
    Set-Content -LiteralPath $emptyZeroCheckStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
$report = [ordered]@{
    spec      = (Split-Path -Leaf $Spec)
    instance  = $Instance
    startedAt = (Get-Date).ToString('o')
    ok        = $true
    checks    = @()
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
exit 0
'@

    $failCheckZeroExitStub = Join-Path $sandbox 'stub-fail-check-zero-exit.ps1'
    Set-Content -LiteralPath $failCheckZeroExitStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
$report = [ordered]@{
    spec      = (Split-Path -Leaf $Spec)
    instance  = $Instance
    startedAt = (Get-Date).ToString('o')
    ok        = $true
    checks    = @(
        [ordered]@{ name = 'failing check'; status = 'FAIL'; detail = 'mismatch' }
    )
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
exit 0
'@

    $slowLockStub = Join-Path $sandbox 'stub-slow-lock.ps1'
    Set-Content -LiteralPath $slowLockStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
if ($env:CMA_TEST_LOCK_READY_FILE) {
    Set-Content -LiteralPath $env:CMA_TEST_LOCK_READY_FILE -Value 'ready' -Encoding utf8
}
$deadline = [DateTime]::UtcNow.AddSeconds(12)
while ($env:CMA_TEST_LOCK_RELEASE_FILE -and -not (Test-Path -LiteralPath $env:CMA_TEST_LOCK_RELEASE_FILE) -and [DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Milliseconds 100
}
$report = [ordered]@{
    spec      = (Split-Path -Leaf $Spec)
    instance  = $Instance
    startedAt = (Get-Date).ToString('o')
    ok        = $true
    results   = @(
        [ordered]@{ name = 'lock holder check'; status = 'PASS'; detail = 'ok' }
    )
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
exit 0
'@

    $jvmLifecycleStub = Join-Path $sandbox 'stub-jvm-lifecycle.ps1'
    Set-Content -LiteralPath $jvmLifecycleStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch)
New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
$specName = Split-Path -Leaf $Spec
$probeFile = $env:CMA_BULK_JVM_PROBE_FILE
$cmdLine = $env:CMA_TEST_JVM_CMDLINE
$mode = $env:CMA_TEST_JVM_MODE
$t1 = $env:CMA_TEST_JVM_T1
$t2 = $env:CMA_TEST_JVM_T2

if ($probeFile -and $cmdLine) {
    if ($specName -eq '01-first.json') {
        @([ordered]@{ ProcessId = 41001; StartTimeUtc = $t1; CommandLine = $cmdLine }) |
            ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $probeFile -Encoding utf8
    } elseif ($specName -eq '02-second.json') {
        if ($mode -eq 'replace-pid') {
            @([ordered]@{ ProcessId = 41002; StartTimeUtc = $t2; CommandLine = $cmdLine }) |
                ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $probeFile -Encoding utf8
        } elseif ($mode -eq 'replace-starttime') {
            @([ordered]@{ ProcessId = 41001; StartTimeUtc = $t2; CommandLine = $cmdLine }) |
                ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $probeFile -Encoding utf8
        }
    }
}

$report = [ordered]@{
    spec      = $specName
    instance  = $Instance
    startedAt = (Get-Date).ToString('o')
    ok        = $true
    results   = @(
        [ordered]@{ name = "check-$specName"; status = 'PASS'; detail = 'ok' }
    )
}
if ($specName -eq '01-first.json' -and $mode -in @('owned', 'replace-pid', 'replace-starttime')) {
    $report.launched = $true
    $report.launchedProcess = [ordered]@{ processId = 41001; startTimeUtc = $t1 }
} elseif ($mode -eq 'reused') {
    $report.launched = $false
    $report.launchedProcess = $null
}
if ($mode -eq 'failed-launch') {
    $report.ok = $false
    $report.launched = $false
    $report.launchedProcess = $null
    $report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
    exit 7
}
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
exit 0
'@

    $whatIfCaptureStub = Join-Path $sandbox 'stub-whatif-capture.ps1'
    Set-Content -LiteralPath $whatIfCaptureStub -Encoding utf8 -Value @'
param($Spec, $CmaRepo, $Instance, [switch]$WhatIf)
$outFile = $env:CMA_TEST_WHATIF_CAPTURE
if ($outFile) {
    [ordered]@{ spec = $Spec; cmaRepo = $CmaRepo; whatIf = [bool]$WhatIf } | ConvertTo-Json -Compress | Set-Content -LiteralPath $outFile -Encoding utf8
}
exit 0
'@

    $cleanSessionEnv = @{
        CMA_SESSION_CONTEXT       = ''
        CODEX_THREAD_ID           = ''
        CLAUDE_CODE_SESSION_ID    = ''
        CMA_LEGACY_SESSION_ID     = ''
        CMA_CODEX_WORKSPACES_ROOT = (Join-Path $sandbox 'isolated-workspaces')
        CMA_BULK_LOCK_DIR         = (Join-Path $sandbox 'isolated-locks')
        CMA_BULK_JVM_PROBE_FILE   = ''
    }

    foreach ($adapter in @('.agents', '.claude')) {
        $runnerPath = Join-Path $repoRoot "$adapter/skills/cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1"
        $reporterPath = Join-Path $repoRoot "$adapter/skills/cma-bulk-runner-report/scripts/report_lib.py"
        $linterPath = Join-Path $repoRoot "$adapter/skills/cma-bulk-audit-gate/scripts/lint_mc_check_specs.py"

        Assert-True (Test-Path -LiteralPath $runnerPath -PathType Leaf) "[$adapter] Missing runner: $runnerPath"
        Assert-True (Test-Path -LiteralPath $reporterPath -PathType Leaf) "[$adapter] Missing reporter: $reporterPath"
        Assert-True (Test-Path -LiteralPath $linterPath -PathType Leaf) "[$adapter] Missing linter: $linterPath"

        $adapterDir = Join-Path $sandbox ($adapter.TrimStart('.'))
        New-Item -ItemType Directory -Path $adapterDir -Force | Out-Null

        # ------------------------------------------------------------------
        # (a) Stub mc-check returning exit 7 -> runner exits non-zero AND
        #     report_lib.py reports failure/incomplete (NOT "None - all checks passed.")
        # ------------------------------------------------------------------
        $caseA = Join-Path $adapterDir 'case-a-exit7'
        New-Item -ItemType Directory -Path (Join-Path $caseA 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseA 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgA = Join-Path $caseA 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-Exit7'; mc = '1.21.1'; loader = 'neoforge' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgA -Encoding utf8

        $resA = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseA -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgA, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseA 'prism'),
            '-McCheckScript', $failStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resA.ExitCode -ne 0) "[$adapter][a] Runner should exit non-zero on exit-7 stub, got $($resA.ExitCode). Output: $($resA.Output)"

        $summaryAFile = Join-Path $caseA 'runs/probe/target_summary.json'
        Assert-True (Test-Path -LiteralPath $summaryAFile -PathType Leaf) "[$adapter][a] target_summary.json should still be written in finally"
        if (Test-Path -LiteralPath $summaryAFile -PathType Leaf) {
            $sumA = Get-Content -LiteralPath $summaryAFile -Raw | ConvertFrom-Json
            Assert-True ($sumA.hadFailure -eq $true) "[$adapter][a] target_summary.json hadFailure should be true"
            Assert-True ($sumA.batches.Count -eq 1 -and $sumA.batches[0].exitCode -eq 7) "[$adapter][a] target_summary.json should record exitCode=7"
            Assert-True ($sumA.batches[0].missingResult -eq $true) "[$adapter][a] target_summary.json should record missingResult=true"
        }

        $repA = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $caseA -EnvOverrides $cleanSessionEnv -Arguments @(
            '-B', $reporterPath,
            '--runs-dir', (Join-Path $caseA 'runs'),
            '--out-dir', (Join-Path $caseA 'results')
        )
        Assert-True ($repA.ExitCode -eq 0) "[$adapter][a] report_lib.py should succeed: $($repA.Output)"
        $reportMdA = Get-Content -LiteralPath (Join-Path $caseA 'results/probe/report.md') -Raw
        $resultsDataA = Get-Content -LiteralPath (Join-Path $caseA 'results/probe/results_data.json') -Raw | ConvertFrom-Json
        $summaryMdA = Get-Content -LiteralPath (Join-Path $caseA 'results/SUMMARY.md') -Raw
        Assert-True ($reportMdA -notmatch 'None\s*[—-]\s*all checks passed') "[$adapter][a] report.md must NOT print 'None — all checks passed.' on failed batch"
        Assert-True ($reportMdA -match 'INFRA') "[$adapter][a] report.md should emit an explicit INFRA failure entry"
        Assert-True ($resultsDataA.failed -ge 1 -and $resultsDataA.incomplete -eq $true) "[$adapter][a] results_data.json should record failed>=1 and incomplete=true"
        Assert-True ($summaryMdA -match 'Infrastructure / Incomplete Runs') "[$adapter][a] SUMMARY.md should flag incomplete/infra runs"

        # ------------------------------------------------------------------
        # (a2) Stale last-run.json (stub returns 0 without refreshing old file)
        # ------------------------------------------------------------------
        $caseStale = Join-Path $adapterDir 'case-a2-stale'
        New-Item -ItemType Directory -Path (Join-Path $caseStale 'specs/probe') -Force | Out-Null
        New-Item -ItemType Directory -Path (Join-Path $caseStale 'runs/probe/sample') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseStale 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgStale = Join-Path $caseStale 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-Stale'; mc = '1.21.1'; loader = 'neoforge' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgStale -Encoding utf8
        $oldTime = [DateTime]::UtcNow.AddMinutes(-10)
        $staleLastRun = Join-Path $caseStale 'runs/probe/sample/last-run.json'
        @{ startedAt = $oldTime.ToString('o'); ok = $true; results = @(@{ name = 'old pass'; status = 'PASS'; detail = 'stale' }) } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $staleLastRun -Encoding utf8
        (Get-Item -LiteralPath $staleLastRun).LastWriteTimeUtc = $oldTime

        $resStale = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseStale -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgStale, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseStale 'prism'),
            '-McCheckScript', $noopStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resStale.ExitCode -ne 0) "[$adapter][a2] Runner should exit non-zero on stale last-run.json, got $($resStale.ExitCode)"
        $sumStale = Get-Content -LiteralPath (Join-Path $caseStale 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
        Assert-True ($sumStale.batches[0].staleResult -eq $true) "[$adapter][a2] target_summary.json should flag staleResult=true"
        $null = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $caseStale -EnvOverrides $cleanSessionEnv -Arguments @(
            '-B', $reporterPath, '--runs-dir', (Join-Path $caseStale 'runs'), '--out-dir', (Join-Path $caseStale 'results')
        )
        $reportMdStale = Get-Content -LiteralPath (Join-Path $caseStale 'results/probe/report.md') -Raw
        Assert-True ($reportMdStale -notmatch 'None\s*[—-]\s*all checks passed' -and $reportMdStale -match 'stale') "[$adapter][a2] report.md must flag stale last-run.json"

        # ------------------------------------------------------------------
        # (a3) Passing batch (fresh valid last-run.json + exit 0) -> exit 0 & all-clear
        # ------------------------------------------------------------------
        $casePass = Join-Path $adapterDir 'case-a3-pass'
        New-Item -ItemType Directory -Path (Join-Path $casePass 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $casePass 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgPass = Join-Path $casePass 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-Pass'; mc = '1.21.1'; loader = 'neoforge' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgPass -Encoding utf8

        $resPass = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $casePass -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgPass, '-Target', 'probe',
            '-PrismRoot', (Join-Path $casePass 'prism'),
            '-McCheckScript', $passStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resPass.ExitCode -eq 0) "[$adapter][a3] Runner should exit 0 on fresh passing batch, got $($resPass.ExitCode). Output: $($resPass.Output)"
        $null = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $casePass -EnvOverrides $cleanSessionEnv -Arguments @(
            '-B', $reporterPath, '--runs-dir', (Join-Path $casePass 'runs'), '--out-dir', (Join-Path $casePass 'results')
        )
        $reportMdPass = Get-Content -LiteralPath (Join-Path $casePass 'results/probe/report.md') -Raw
        Assert-True ($reportMdPass -match 'None\s*[—-]\s*all checks passed') "[$adapter][a3] Passing report.md should confirm all checks passed"

        # ------------------------------------------------------------------
        # (b) -FreshTemplate path traversal ('../evil', 'a/b') and junction guard
        # ------------------------------------------------------------------
        $caseB = Join-Path $adapterDir 'case-b-traversal'
        $prismB = Join-Path $caseB 'prism'
        $gameDirB = Join-Path $prismB 'instances/CMA-Test-Tpl/.minecraft'
        $savesDirB = Join-Path $gameDirB 'saves'
        $evilDir = Join-Path $gameDirB 'evil'
        $nestedDir = Join-Path $savesDirB 'a/b'
        New-Item -ItemType Directory -Path (Join-Path $caseB 'specs/probe') -Force | Out-Null
        New-Item -ItemType Directory -Path $evilDir -Force | Out-Null
        New-Item -ItemType Directory -Path $nestedDir -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseB 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $evilSentinel = Join-Path $evilDir 'keep.txt'
        $nestedSentinel = Join-Path $nestedDir 'keep.txt'
        Set-Content -LiteralPath $evilSentinel -Value 'must-not-delete' -Encoding utf8
        Set-Content -LiteralPath $nestedSentinel -Value 'must-not-delete' -Encoding utf8

        foreach ($badWorld in @('../evil', 'a/b')) {
            $cfgB = Join-Path $caseB ('targets-' + ($badWorld -replace '[^A-Za-z0-9]', '_') + '.json')
            @{
                templateWorld = $badWorld
                targets       = @{ probe = @{ instance = 'CMA-Test-Tpl' } }
                batches       = @('sample.json')
            } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgB -Encoding utf8

            $resB = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseB -EnvOverrides $cleanSessionEnv -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgB, '-Target', 'probe',
                '-PrismRoot', $prismB,
                '-McCheckScript', $passStub,
                '-FreshTemplate', '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resB.ExitCode -ne 0) "[$adapter][b] -FreshTemplate must reject '$badWorld' (got exit $($resB.ExitCode))"
            Assert-True ($resB.Output -match 'unsafe templateWorld|path traversal|separators') "[$adapter][b] Expected clear rejection for '$badWorld', got: $($resB.Output)"
        }
        Assert-True (Test-Path -LiteralPath $evilSentinel -PathType Leaf) "[$adapter][b] ../evil sentinel must remain intact"
        Assert-True (Test-Path -LiteralPath $nestedSentinel -PathType Leaf) "[$adapter][b] a/b sentinel must remain intact"

        if ($IsWindows) {
            $outsideTarget = Join-Path $caseB 'outside-junction-target'
            New-Item -ItemType Directory -Path $outsideTarget -Force | Out-Null
            $outsideSentinel = Join-Path $outsideTarget 'keep.txt'
            Set-Content -LiteralPath $outsideSentinel -Value 'must-not-delete' -Encoding utf8
            $junctionPath = Join-Path $savesDirB 'link_tpl'
            New-Item -ItemType Junction -Path $junctionPath -Target $outsideTarget | Out-Null
            $cfgJunction = Join-Path $caseB 'targets-junction.json'
            @{
                templateWorld = 'link_tpl'
                targets       = @{ probe = @{ instance = 'CMA-Test-Tpl' } }
                batches       = @('sample.json')
            } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgJunction -Encoding utf8

            $resJ = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseB -EnvOverrides $cleanSessionEnv -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgJunction, '-Target', 'probe',
                '-PrismRoot', $prismB,
                '-McCheckScript', $passStub,
                '-FreshTemplate', '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resJ.ExitCode -ne 0 -and $resJ.Output -match 'reparse point|symlink') "[$adapter][b] -FreshTemplate must reject junction/symlink template dir: $($resJ.Output)"
            Assert-True (Test-Path -LiteralPath $outsideSentinel -PathType Leaf) "[$adapter][b] Junction target sentinel must remain intact"
            # Remove junction directory entry cleanly before outer sandbox cleanup
            [System.IO.Directory]::Delete($junctionPath)

            # ------------------------------------------------------------------
            # (b2) -FreshTemplate must also reject junction/redirection ABOVE
            #      the game directory (e.g., at PrismRoot/instances/<Instance>)
            # ------------------------------------------------------------------
            $caseB2 = Join-Path $adapterDir 'case-b2-instance-junction'
            $prismB2 = Join-Path $caseB2 'prism'
            $instancesB2 = Join-Path $prismB2 'instances'
            New-Item -ItemType Directory -Path $instancesB2 -Force | Out-Null
            New-Item -ItemType Directory -Path (Join-Path $caseB2 'specs/probe') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $caseB2 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8

            $redirectedInstanceTarget = Join-Path $caseB2 'external-instance-target'
            $redirectedTpl = Join-Path $redirectedInstanceTarget '.minecraft/saves/tpl_above'
            New-Item -ItemType Directory -Path $redirectedTpl -Force | Out-Null
            $redirectedSentinel = Join-Path $redirectedTpl 'keep.txt'
            Set-Content -LiteralPath $redirectedSentinel -Value 'must-not-delete-above-game' -Encoding utf8

            $instanceJunctionPath = Join-Path $instancesB2 'CMA-Test-Above'
            New-Item -ItemType Junction -Path $instanceJunctionPath -Target $redirectedInstanceTarget | Out-Null
            $cfgB2 = Join-Path $caseB2 'targets-above.json'
            @{
                templateWorld = 'tpl_above'
                targets       = @{ probe = @{ instance = 'CMA-Test-Above' } }
                batches       = @('sample.json')
            } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgB2 -Encoding utf8

            $resB2 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseB2 -EnvOverrides $cleanSessionEnv -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgB2, '-Target', 'probe',
                '-PrismRoot', $prismB2,
                '-McCheckScript', $passStub,
                '-FreshTemplate', '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resB2.ExitCode -ne 0 -and $resB2.Output -match 'instance directory|reparse point|symlink|escapes') "[$adapter][b2] -FreshTemplate must reject junctioned instance directory above gameDir: $($resB2.Output)"
            Assert-True (Test-Path -LiteralPath $redirectedSentinel -PathType Leaf) "[$adapter][b2] Redirected instance template sentinel must remain intact"
            [System.IO.Directory]::Delete($instanceJunctionPath)
        }

        # ------------------------------------------------------------------
        # (a3) Fresh valid last-run.json with 0 checks while stub exits 0
        #      -> runner MUST exit non-zero & agree with report_lib.py
        # ------------------------------------------------------------------
        $caseA3 = Join-Path $adapterDir 'case-a3-zero-checks'
        New-Item -ItemType Directory -Path (Join-Path $caseA3 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseA3 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgA3 = Join-Path $caseA3 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-ZeroChecks'; mc = '1.21.1'; loader = 'neoforge' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgA3 -Encoding utf8

        $resA3 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseA3 -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgA3, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseA3 'prism'),
            '-McCheckScript', $emptyZeroCheckStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resA3.ExitCode -ne 0) "[$adapter][a3] Runner must exit non-zero when fresh last-run.json has 0 checks (got $($resA3.ExitCode))"
        $sumA3 = Get-Content -LiteralPath (Join-Path $caseA3 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
        Assert-True ($sumA3.hadFailure -eq $true) "[$adapter][a3] target_summary.json hadFailure must be true on 0-check batch"
        Assert-True ($sumA3.batches[0].emptyResult -eq $true -and $sumA3.batches[0].checksCount -eq 0) "[$adapter][a3] target_summary.json must record emptyResult=true and checksCount=0"
        $repA3 = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $caseA3 -EnvOverrides $cleanSessionEnv -Arguments @(
            '-B', $reporterPath,
            '--runs-dir', (Join-Path $caseA3 'runs'),
            '--out-dir', (Join-Path $caseA3 'results')
        )
        Assert-True ($repA3.ExitCode -eq 0) "[$adapter][a3] report_lib.py should succeed: $($repA3.Output)"
        $resultsDataA3 = Get-Content -LiteralPath (Join-Path $caseA3 'results/probe/results_data.json') -Raw | ConvertFrom-Json
        Assert-True ($resultsDataA3.failed -eq 1 -and $resultsDataA3.incomplete -eq $true) "[$adapter][a3] report_lib.py must agree with runner (failed=1, incomplete=true)"

        # ------------------------------------------------------------------
        # (a4) Fresh valid last-run.json with FAIL check while stub exits 0
        #      -> runner MUST exit non-zero
        # ------------------------------------------------------------------
        $caseA4 = Join-Path $adapterDir 'case-a4-fail-check-zero-exit'
        New-Item -ItemType Directory -Path (Join-Path $caseA4 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseA4 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgA4 = Join-Path $caseA4 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-FailCheck' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgA4 -Encoding utf8
        $resA4 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseA4 -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgA4, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseA4 'prism'),
            '-McCheckScript', $failCheckZeroExitStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resA4.ExitCode -ne 0) "[$adapter][a4] Runner must exit non-zero when last-run.json contains a FAIL check even if stub exited 0"
        $sumA4 = Get-Content -LiteralPath (Join-Path $caseA4 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
        Assert-True ($sumA4.hadFailure -eq $true -and $sumA4.batches[0].failedChecksCount -eq 1) "[$adapter][a4] target_summary.json must record hadFailure=true and failedChecksCount=1"

        # ------------------------------------------------------------------
        # (c) Copied runner with no valid checkout ($env:REPOS=$null, isolated LOCALAPPDATA)
        #     -> throws clear -CmaRepo error instead of unlogged $HOME fallback
        # ------------------------------------------------------------------
        $caseC = Join-Path $adapterDir 'case-c-copied-no-checkout'
        $copiedDir = Join-Path $caseC "profile/$adapter/skills/cma-bulk-runner-report/scripts"
        New-Item -ItemType Directory -Path $copiedDir -Force | Out-Null
        New-Item -ItemType Directory -Path (Join-Path $caseC 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseC 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $copiedRunner = Join-Path $copiedDir 'Invoke-BulkTarget.ps1'
        Copy-Item -LiteralPath $runnerPath -Destination $copiedRunner -Force
        $cfgC = Join-Path $caseC 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-NoRepo' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgC -Encoding utf8

        $isolatedEnvC = @{
            REPOS                     = ''
            LOCALAPPDATA              = (Join-Path $caseC 'empty-localappdata')
            XDG_STATE_HOME            = (Join-Path $caseC 'empty-xdg-state')
            CMA_SESSION_CONTEXT       = ''
            CODEX_THREAD_ID           = ''
            CLAUDE_CODE_SESSION_ID    = ''
            CMA_LEGACY_SESSION_ID     = ''
            CMA_CODEX_WORKSPACES_ROOT = (Join-Path $caseC 'empty-workspaces')
        }
        $resC = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseC -EnvOverrides $isolatedEnvC -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $copiedRunner,
            '-Config', $cfgC, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseC 'prism'),
            '-McCheckScript', $passStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resC.ExitCode -ne 0) "[$adapter][c] Copied runner without valid checkout must exit non-zero"
        Assert-True ($resC.Output -match '-CmaRepo') "[$adapter][c] Copied runner error should instruct caller to pass -CmaRepo, got: $($resC.Output)"
        Assert-True (-not (Test-Path -LiteralPath (Join-Path $caseC 'runs/probe'))) "[$adapter][c] Must fail before creating runs/probe"

        # ------------------------------------------------------------------
        # (c2) Strict evidence check: CODEX_THREAD_ID present without active session -> fail fast
        # ------------------------------------------------------------------
        $caseC2 = Join-Path $adapterDir 'case-c2-missing-session'
        New-Item -ItemType Directory -Path (Join-Path $caseC2 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseC2 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgC2 = Join-Path $caseC2 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-NoSess' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgC2 -Encoding utf8
        $noSessEnv = @{
            CMA_SESSION_CONTEXT       = ''
            CODEX_THREAD_ID           = 'offline-test-thread-without-session'
            CMA_CODEX_WORKSPACES_ROOT = (Join-Path $caseC2 'empty-workspaces')
        }
        $resC2 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseC2 -EnvOverrides $noSessEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgC2, '-Target', 'probe',
            '-PrismRoot', (Join-Path $caseC2 'prism'),
            '-McCheckScript', $passStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resC2.ExitCode -ne 0) "[$adapter][c2] Runner with CODEX_THREAD_ID and no active session must fail fast"
        Assert-True ($resC2.Output -match 'Get-CmaAgentSession|active CMA agent session') "[$adapter][c2] Error should mention session verification: $($resC2.Output)"
        Assert-True (-not (Test-Path -LiteralPath (Join-Path $caseC2 'runs/probe'))) "[$adapter][c2] Must fail before creating runs/probe"

        # ------------------------------------------------------------------
        # (d) lint_mc_check_specs.py resolves explicit -CmaRepo to main (auto + explicit)
        # ------------------------------------------------------------------
        $caseD = Join-Path $adapterDir 'case-d-linter-cma-repo'
        New-Item -ItemType Directory -Path (Join-Path $caseD 'specs') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseD 'specs/01-sample.json') -Encoding utf8 -Value '{"steps":[{"cmd":"say hi"}]}'

        foreach ($mode in @('auto', 'explicit')) {
            $captureFile = Join-Path $caseD "capture-$mode.json"
            $lintArgs = @(
                '-B', $linterPath,
                '--specs-dir', (Join-Path $caseD 'specs'),
                '--whatif',
                '--mc-check', $whatIfCaptureStub
            )
            if ($mode -eq 'explicit') {
                $lintArgs += @('--cma-repo', $repoRoot)
            }
            $lintEnv = @{ CMA_TEST_WHATIF_CAPTURE = $captureFile }
            $resD = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $caseD -EnvOverrides $lintEnv -Arguments $lintArgs
            Assert-True ($resD.ExitCode -eq 0) "[$adapter][d-$mode] lint_mc_check_specs.py --whatif should exit 0: $($resD.Output)"
            Assert-True (Test-Path -LiteralPath $captureFile -PathType Leaf) "[$adapter][d-$mode] stub should have been invoked"
            if (Test-Path -LiteralPath $captureFile -PathType Leaf) {
                $cap = Get-Content -LiteralPath $captureFile -Raw | ConvertFrom-Json
                $expectedNorm = [System.IO.Path]::GetFullPath($repoRoot).TrimEnd('\', '/')
                $actualNorm = if ($cap.cmaRepo) { [System.IO.Path]::GetFullPath([string]$cap.cmaRepo).TrimEnd('\', '/') } else { '' }
                $cmp = if ($IsLinux -or $IsMacOS) { [System.StringComparison]::Ordinal } else { [System.StringComparison]::OrdinalIgnoreCase }
                Assert-True ([string]::Equals($actualNorm, $expectedNorm, $cmp)) "[$adapter][d-$mode] Expected -CmaRepo '$expectedNorm', got '$actualNorm'"
            }
        }

        # ------------------------------------------------------------------
        # (d2) Standalone copied linter with --whatif and no resolvable CMA repo
        #      -> fails fast with exit 2 instead of omitting -CmaRepo
        # ------------------------------------------------------------------
        $caseD2 = Join-Path $adapterDir 'case-d2-standalone-linter'
        New-Item -ItemType Directory -Path (Join-Path $caseD2 'specs') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseD2 'specs/01-sample.json') -Encoding utf8 -Value '{"steps":[{"cmd":"say hi"}]}'
        $copiedLinter = Join-Path $caseD2 'lint_mc_check_specs.py'
        Copy-Item -LiteralPath $linterPath -Destination $copiedLinter -Force
        $captureD2 = Join-Path $caseD2 'should-not-exist.json'
        $resD2 = Invoke-IsolatedProcess -FilePath $pythonExe -WorkingDirectory $caseD2 -EnvOverrides @{
            CMA_TEST_WHATIF_CAPTURE = $captureD2
            REPOS                   = ''
        } -Arguments @(
            '-B', $copiedLinter,
            '--specs-dir', (Join-Path $caseD2 'specs'),
            '--whatif',
            '--mc-check', $whatIfCaptureStub
        )
        Assert-True ($resD2.ExitCode -eq 2 -and $resD2.Output -match '--cma-repo') "[$adapter][d2] Standalone linter --whatif without CMA repo must fail fast (exit 2): $($resD2.Output)"
        Assert-True (-not (Test-Path -LiteralPath $captureD2)) "[$adapter][d2] Standalone linter must not invoke mc-check without resolved -CmaRepo"

        # ------------------------------------------------------------------
        # (f) Atomic per-instance reservation lock blocks overlapping runners
        #     even with -AllowMultiClient
        # ------------------------------------------------------------------
        $caseF = Join-Path $adapterDir 'case-f-overlap-lock'
        $prismF = Join-Path $caseF 'prism'
        New-Item -ItemType Directory -Path (Join-Path $prismF 'instances/CMA-Test-Lock/.minecraft') -Force | Out-Null
        New-Item -ItemType Directory -Path (Join-Path $caseF 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseF 'specs/probe/sample.json') -Value '{"steps":[]}' -Encoding utf8
        $cfgF = Join-Path $caseF 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-Lock' } }; batches = @('sample.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgF -Encoding utf8

        $readySignal = Join-Path $caseF 'holder-ready.flag'
        $releaseSignal = Join-Path $caseF 'holder-release.flag'
        $psi1 = [System.Diagnostics.ProcessStartInfo]::new()
        $psi1.FileName = $pwsh
        $psi1.WorkingDirectory = $caseF
        $psi1.UseShellExecute = $false
        $psi1.RedirectStandardOutput = $true
        $psi1.RedirectStandardError = $true
        foreach ($arg in @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgF, '-Target', 'probe',
            '-PrismRoot', $prismF,
            '-McCheckScript', $slowLockStub,
            '-SkipJarSync', '-AllowMultiClient'
        )) { [void]$psi1.ArgumentList.Add($arg) }
        foreach ($k in $cleanSessionEnv.Keys) { $psi1.Environment[$k] = [string]$cleanSessionEnv[$k] }
        $psi1.Environment['CMA_TEST_LOCK_READY_FILE'] = $readySignal
        $psi1.Environment['CMA_TEST_LOCK_RELEASE_FILE'] = $releaseSignal
        $p1 = [System.Diagnostics.Process]::Start($psi1)
        try {
            $waitStart = [DateTime]::UtcNow.AddSeconds(10)
            while (-not (Test-Path -LiteralPath $readySignal) -and -not $p1.HasExited -and [DateTime]::UtcNow -lt $waitStart) {
                Start-Sleep -Milliseconds 100
            }
            Assert-True (Test-Path -LiteralPath $readySignal) "[$adapter][f] Lock-holder runner should have entered batch execution"

            $resF2 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseF -EnvOverrides $cleanSessionEnv -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgF, '-Target', 'probe',
                '-PrismRoot', $prismF,
                '-McCheckScript', $passStub,
                '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resF2.ExitCode -ne 0 -and $resF2.Output -match 'already reserved') "[$adapter][f] Overlapping runner must be blocked by atomic instance lock: $($resF2.Output)"
        } finally {
            Set-Content -LiteralPath $releaseSignal -Value 'go' -Encoding utf8
            $null = $p1.WaitForExit(15000)
            if (-not $p1.HasExited) { $p1.Kill() }
        }
        $p1Out = $p1.StandardOutput.ReadToEnd() + "`n" + $p1.StandardError.ReadToEnd()
        Assert-True ($p1.ExitCode -eq 0) "[$adapter][f] First lock-holding runner should finish cleanly (exit $($p1.ExitCode)): $p1Out"
        # Lock file must be retained on release (no unlink race on POSIX) AND be immediately re-acquirable
        $lockFilesF = @(Get-ChildItem -LiteralPath $cleanSessionEnv['CMA_BULK_LOCK_DIR'] -Filter '*.lock' -File -ErrorAction SilentlyContinue)
        Assert-True ($lockFilesF.Count -ge 1) "[$adapter][f] Lock file must remain on disk after handle release (no unlink race)"
        $resF3 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseF -EnvOverrides $cleanSessionEnv -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgF, '-Target', 'probe',
            '-PrismRoot', $prismF,
            '-McCheckScript', $passStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resF3.ExitCode -eq 0) "[$adapter][f] Subsequent runner must cleanly re-acquire retained lock file: $($resF3.Output)"

        # ------------------------------------------------------------------
        # (g) Acquired JVM identity binding (PID + StartTimeUtc):
        #     g1: owned JVM -> legitimately quit via cma-instance.ps1 quit
        #     g2: replacement JVM (different PID) -> refuse quit, fail run
        #     g3: replacement JVM (same PID, new StartTimeUtc) -> refuse quit, fail run
        # ------------------------------------------------------------------
        foreach ($jvmMode in @('owned', 'replace-pid', 'replace-starttime')) {
            $caseG = Join-Path $adapterDir "case-g-$jvmMode"
            $fakeRepoG = Join-Path $caseG 'fake-cma'
            $fakeScriptsG = Join-Path $fakeRepoG 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsG -Force | Out-Null
            $quitSentinel = Join-Path $caseG 'quit-called.flag'
            $probeFileG = Join-Path $caseG 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileG -Value '[]' -Encoding utf8

            Set-Content -LiteralPath (Join-Path $fakeScriptsG 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_SENTINEL) {
    Set-Content -LiteralPath $env:CMA_TEST_QUIT_SENTINEL -Value ($Rest -join ' ') -Encoding utf8
}
if ($env:CMA_BULK_JVM_PROBE_FILE) {
    Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Value '[]' -Encoding utf8
}
exit 0
'@

            $prismG = Join-Path $caseG 'prism'
            $instDirG = Join-Path $prismG 'instances/CMA-Test-Jvm'
            New-Item -ItemType Directory -Path (Join-Path $instDirG '.minecraft') -Force | Out-Null
            New-Item -ItemType Directory -Path (Join-Path $caseG 'specs/probe') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $caseG 'specs/probe/01-first.json') -Value '{"steps":[]}' -Encoding utf8
            Set-Content -LiteralPath (Join-Path $caseG 'specs/probe/02-second.json') -Value '{"steps":[]}' -Encoding utf8

            $cfgG = Join-Path $caseG 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-Jvm' } }; batches = @('01-first.json', '02-second.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgG -Encoding utf8

            $t1Utc = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $t2Utc = [DateTime]::UtcNow.AddSeconds(3).ToString('o')
            $envG = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envG[$k] = $cleanSessionEnv[$k] }
            $envG['CMA_BULK_JVM_PROBE_FILE'] = $probeFileG
            $envG['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirG"" net.minecraft.client.main.Main"
            $envG['CMA_TEST_JVM_MODE'] = $jvmMode
            $envG['CMA_TEST_JVM_T1'] = $t1Utc
            $envG['CMA_TEST_JVM_T2'] = $t2Utc
            $envG['CMA_TEST_QUIT_SENTINEL'] = $quitSentinel

            $resG = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseG -EnvOverrides $envG -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgG, '-Target', 'probe',
                '-CmaRepo', $fakeRepoG,
                '-PrismRoot', $prismG,
                '-McCheckScript', $jvmLifecycleStub,
                '-SkipJarSync', '-AllowMultiClient'
            )
            $sumG = Get-Content -LiteralPath (Join-Path $caseG 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
            if ($jvmMode -eq 'owned') {
                Assert-True ($resG.ExitCode -eq 0) "[$adapter][g-$jvmMode] Owned JVM lifecycle should exit 0: $($resG.Output)"
                Assert-True (Test-Path -LiteralPath $quitSentinel -PathType Leaf) "[$adapter][g-$jvmMode] Owned JVM must be quit during teardown"
                if (Test-Path -LiteralPath $quitSentinel -PathType Leaf) {
                    $quitArgsText = Get-Content -LiteralPath $quitSentinel -Raw
                    Assert-True ($quitArgsText -match '-ExpectedProcessId\s+41001' -and $quitArgsText -match [regex]::Escape($t1Utc)) "[$adapter][g-$jvmMode] Stop-OwnedClient must forward -ExpectedProcessId and -ExpectedProcessStartTimeUtc to cma-instance.ps1 quit; got: $quitArgsText"
                }
                Assert-True ($sumG.hadFailure -eq $false -and $sumG.teardownFailed -eq $false) "[$adapter][g-$jvmMode] Summary must be clean"
            } else {
                Assert-True ($resG.ExitCode -ne 0) "[$adapter][g-$jvmMode] Replacement JVM must cause non-zero runner exit"
                Assert-True (-not (Test-Path -LiteralPath $quitSentinel)) "[$adapter][g-$jvmMode] Runner must REFUSE to invoke cma-instance.ps1 quit on replacement JVM"
                Assert-True ($sumG.hadFailure -eq $true -and $sumG.teardownFailed -eq $true) "[$adapter][g-$jvmMode] Summary must record hadFailure=true and teardownFailed=true"
            }
        }

        # ------------------------------------------------------------------
        # (g4) Foreign JVM appearing AFTER preflight but BEFORE first launch:
        #      even with -FreshClient and fresh StartTimeUtc, runner must NOT
        #      adopt, reuse, or quit the foreign client.
        # ------------------------------------------------------------------
        $caseG4 = Join-Path $adapterDir 'case-g4-prelaunch-foreign'
        $fakeRepoG4 = Join-Path $caseG4 'fake-cma'
        $fakeScriptsG4 = Join-Path $fakeRepoG4 'scripts'
        New-Item -ItemType Directory -Path $fakeScriptsG4 -Force | Out-Null
        $quitSentinelG4 = Join-Path $caseG4 'quit-called.flag'
        $probeFileG4 = Join-Path $caseG4 'jvm-probe.json'
        $prismG4 = Join-Path $caseG4 'prism'
        $instDirG4 = Join-Path $prismG4 'instances/CMA-Test-PrelaunchForeign'
        New-Item -ItemType Directory -Path (Join-Path $instDirG4 '.minecraft') -Force | Out-Null
        New-Item -ItemType Directory -Path (Join-Path $caseG4 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseG4 'specs/probe/01-first.json') -Value '{"steps":[]}' -Encoding utf8
        Set-Content -LiteralPath (Join-Path $fakeScriptsG4 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_SENTINEL) {
    Set-Content -LiteralPath $env:CMA_TEST_QUIT_SENTINEL -Value ($Rest -join ' ') -Encoding utf8
}
exit 0
'@
        $foreignNowUtc = [DateTime]::UtcNow.ToString('o')
        $foreignCmdG4 = "javaw.exe -Dorg.prismlauncher.instance=""$instDirG4"" net.minecraft.client.main.Main"
        @{
            snapshots = @(
                @(),
                @([ordered]@{ ProcessId = 49999; StartTimeUtc = $foreignNowUtc; CommandLine = $foreignCmdG4 })
            )
        } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $probeFileG4 -Encoding utf8

        $cfgG4 = Join-Path $caseG4 'targets.json'
        @{ targets = @{ probe = @{ instance = 'CMA-Test-PrelaunchForeign' } }; batches = @('01-first.json') } |
            ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgG4 -Encoding utf8

        $envG4 = @{}
        foreach ($k in $cleanSessionEnv.Keys) { $envG4[$k] = $cleanSessionEnv[$k] }
        $envG4['CMA_BULK_JVM_PROBE_FILE'] = $probeFileG4
        $envG4['CMA_TEST_QUIT_SENTINEL'] = $quitSentinelG4

        $resG4 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseG4 -EnvOverrides $envG4 -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgG4, '-Target', 'probe',
            '-CmaRepo', $fakeRepoG4,
            '-PrismRoot', $prismG4,
            '-McCheckScript', $passStub,
            '-FreshClient', '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resG4.ExitCode -ne 0) "[$adapter][g4] Foreign JVM appearing before first launch must cause non-zero exit"
        Assert-True (-not (Test-Path -LiteralPath $quitSentinelG4)) "[$adapter][g4] Runner must NOT quit a foreign JVM that appeared before first launch (even with -FreshClient)"
        Assert-True (-not (Test-Path -LiteralPath (Join-Path $caseG4 'runs/probe/01-first/last-run.json'))) "[$adapter][g4] Runner must NOT invoke mc-check when foreign JVM appeared before first launch"
        $sumG4 = Get-Content -LiteralPath (Join-Path $caseG4 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
        Assert-True ($sumG4.hadFailure -eq $true -and $sumG4.teardownFailed -eq $true) "[$adapter][g4] Summary must record hadFailure=true and teardownFailed=true"

        # ------------------------------------------------------------------
        # (g5/g6) Reused (launched=false) or failed-launch (exit 7) batch with
        #         a recent matching JVM -> runner must leave client unowned and
        #         NEVER invoke cma-instance.ps1 quit at teardown.
        # ------------------------------------------------------------------
        foreach ($unownedMode in @('reused', 'failed-launch')) {
            $caseGU = Join-Path $adapterDir "case-g-$unownedMode"
            $fakeRepoGU = Join-Path $caseGU 'fake-cma'
            $fakeScriptsGU = Join-Path $fakeRepoGU 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsGU -Force | Out-Null
            $quitSentinelGU = Join-Path $caseGU 'quit-called.flag'
            $probeFileGU = Join-Path $caseGU 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileGU -Value '[]' -Encoding utf8
            Set-Content -LiteralPath (Join-Path $fakeScriptsGU 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_SENTINEL) {
    Set-Content -LiteralPath $env:CMA_TEST_QUIT_SENTINEL -Value ($Rest -join ' ') -Encoding utf8
}
exit 0
'@
            $prismGU = Join-Path $caseGU 'prism'
            $instDirGU = Join-Path $prismGU 'instances/CMA-Test-Unowned'
            New-Item -ItemType Directory -Path (Join-Path $instDirGU '.minecraft') -Force | Out-Null
            New-Item -ItemType Directory -Path (Join-Path $caseGU 'specs/probe') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $caseGU 'specs/probe/01-first.json') -Value '{"steps":[]}' -Encoding utf8
            $cfgGU = Join-Path $caseGU 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-Unowned' } }; batches = @('01-first.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgGU -Encoding utf8

            $envGU = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envGU[$k] = $cleanSessionEnv[$k] }
            $envGU['CMA_BULK_JVM_PROBE_FILE'] = $probeFileGU
            $envGU['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirGU"" net.minecraft.client.main.Main"
            $envGU['CMA_TEST_JVM_MODE'] = $unownedMode
            $envGU['CMA_TEST_JVM_T1'] = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $envGU['CMA_TEST_JVM_T2'] = [DateTime]::UtcNow.AddSeconds(2).ToString('o')
            $envGU['CMA_TEST_QUIT_SENTINEL'] = $quitSentinelGU

            $resGU = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseGU -EnvOverrides $envGU -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgGU, '-Target', 'probe',
                '-CmaRepo', $fakeRepoGU,
                '-PrismRoot', $prismGU,
                '-McCheckScript', $jvmLifecycleStub,
                '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True (-not (Test-Path -LiteralPath $quitSentinelGU)) "[$adapter][g-$unownedMode] Teardown must NOT quit a reused or unconfirmed JVM"
            if ($unownedMode -eq 'failed-launch') {
                Assert-True ($resGU.ExitCode -ne 0) "[$adapter][g-$unownedMode] Failed launch must exit non-zero"
            }
        }

        # ------------------------------------------------------------------
        # (g7) cma-new-world.ps1 fails (exit 1) while a recent matching JVM
        #      appears -> runner must NOT adopt or quit that JVM in teardown.
        # ------------------------------------------------------------------
        $caseG7 = Join-Path $adapterDir 'case-g7-newworld-fail'
        $fakeRepoG7 = Join-Path $caseG7 'fake-cma'
        $fakeScriptsG7 = Join-Path $fakeRepoG7 'scripts'
        New-Item -ItemType Directory -Path $fakeScriptsG7 -Force | Out-Null
        $quitSentinelG7 = Join-Path $caseG7 'quit-called.flag'
        $probeFileG7 = Join-Path $caseG7 'jvm-probe.json'
        Set-Content -LiteralPath $probeFileG7 -Value '[]' -Encoding utf8
        $prismG7 = Join-Path $caseG7 'prism'
        $instDirG7 = Join-Path $prismG7 'instances/CMA-Test-NewWorldFail'
        New-Item -ItemType Directory -Path (Join-Path $instDirG7 '.minecraft/saves') -Force | Out-Null
        New-Item -ItemType Directory -Path (Join-Path $caseG7 'specs/probe') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $caseG7 'specs/probe/01-first.json') -Value '{"steps":[]}' -Encoding utf8
        Set-Content -LiteralPath (Join-Path $fakeScriptsG7 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_SENTINEL) {
    Set-Content -LiteralPath $env:CMA_TEST_QUIT_SENTINEL -Value ($Rest -join ' ') -Encoding utf8
}
exit 0
'@
        Set-Content -LiteralPath (Join-Path $fakeScriptsG7 'cma-new-world.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
@([ordered]@{ ProcessId = 48888; StartTimeUtc = ([DateTime]::UtcNow.ToString('o')); CommandLine = $env:CMA_TEST_JVM_CMDLINE }) |
    ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Encoding utf8
exit 1
'@
        $cfgG7 = Join-Path $caseG7 'targets.json'
        @{
            templateWorld = 'missing_tpl'
            targets       = @{ probe = @{ instance = 'CMA-Test-NewWorldFail' } }
            batches       = @('01-first.json')
        } | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgG7 -Encoding utf8

        $envG7 = @{}
        foreach ($k in $cleanSessionEnv.Keys) { $envG7[$k] = $cleanSessionEnv[$k] }
        $envG7['CMA_BULK_JVM_PROBE_FILE'] = $probeFileG7
        $envG7['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirG7"" net.minecraft.client.main.Main"
        $envG7['CMA_TEST_QUIT_SENTINEL'] = $quitSentinelG7

        $resG7 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseG7 -EnvOverrides $envG7 -Arguments @(
            '-NoProfile', '-NonInteractive', '-File', $runnerPath,
            '-Config', $cfgG7, '-Target', 'probe',
            '-CmaRepo', $fakeRepoG7,
            '-PrismRoot', $prismG7,
            '-McCheckScript', $passStub,
            '-SkipJarSync', '-AllowMultiClient'
        )
        Assert-True ($resG7.ExitCode -ne 0) "[$adapter][g7] Failed cma-new-world.ps1 must exit non-zero"
        Assert-True (-not (Test-Path -LiteralPath $quitSentinelG7)) "[$adapter][g7] Teardown must NOT quit an unconfirmed JVM after cma-new-world.ps1 failed"

        # ------------------------------------------------------------------
        # (h) Real 2-batch offline test through claude-skills/tools/mc-check/Invoke-McCheck.ps1:
        #     Batch 1 launches via stub cma-fast-session.ps1 -> real Invoke-McCheck.ps1 preserves
        #     launched + launchedProcess in last-run.json -> runner acquires identity -> Batch 2
        #     reuses owned client with -NoLaunch -> teardown quits with -ExpectedProcessId/StartTimeUtc.
        # ------------------------------------------------------------------
        $realMcCheck = if (-not [string]::IsNullOrWhiteSpace($env:REPOS)) {
            Join-Path $env:REPOS 'claude-skills/tools/mc-check/Invoke-McCheck.ps1'
        } else {
            Join-Path (Split-Path -Parent $repoRoot) 'claude-skills/tools/mc-check/Invoke-McCheck.ps1'
        }
        if (Test-Path -LiteralPath $realMcCheck -PathType Leaf) {
            $caseH = Join-Path $adapterDir 'case-h-real-mccheck-2batch'
            $fakeRepoH = Join-Path $caseH 'fake-cma'
            $fakeScriptsH = Join-Path $fakeRepoH 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsH -Force | Out-Null
            $prismH = Join-Path $caseH 'prism'
            $instDirH = Join-Path $prismH 'instances/CMA-Test-Real2Batch'
            $gameDirH = Join-Path $instDirH '.minecraft'
            New-Item -ItemType Directory -Path (Join-Path $gameDirH 'logs') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $gameDirH 'logs/latest.log') -Value '[00:00:01] [main/INFO]: Ready' -Encoding utf8
            New-Item -ItemType Directory -Path (Join-Path $caseH 'specs/probe') -Force | Out-Null

            $specTemplate = @{
                world   = @{ name = 'TestWorld' }
                options = @{ settleMs = 0; quitTimeoutSec = 5 }
                steps   = @(
                    @{ action = @{ id = 'state.full'; args = @{} } }
                )
            } | ConvertTo-Json -Depth 6
            Set-Content -LiteralPath (Join-Path $caseH 'specs/probe/01-first.json') -Value $specTemplate -Encoding utf8
            Set-Content -LiteralPath (Join-Path $caseH 'specs/probe/02-second.json') -Value $specTemplate -Encoding utf8

            $quitLogH = Join-Path $caseH 'quit-calls.log'
            $probeFileH = Join-Path $caseH 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileH -Value '[]' -Encoding utf8

            Set-Content -LiteralPath (Join-Path $fakeScriptsH 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_LOG) {
    Add-Content -LiteralPath $env:CMA_TEST_QUIT_LOG -Value ($Rest -join ' ') -Encoding utf8
}
if ($env:CMA_BULK_JVM_PROBE_FILE) {
    Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Value '[]' -Encoding utf8
}
'{"exited":true,"reason":"exited"}'
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH 'cma-fast-session.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
$isMenuOnly = ($Rest -contains '-MenuOnly')
if ($isMenuOnly -and $env:CMA_BULK_JVM_PROBE_FILE -and $env:CMA_TEST_JVM_CMDLINE) {
    @([ordered]@{ ProcessId = 42001; StartTimeUtc = $env:CMA_TEST_JVM_T1; CommandLine = $env:CMA_TEST_JVM_CMDLINE }) |
        ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Encoding utf8
}
[ordered]@{
    status          = 'SUCCEEDED'
    launched        = $isMenuOnly
    launchedProcess = $(if ($isMenuOnly) { [ordered]@{ processId = 42001; startTimeUtc = $env:CMA_TEST_JVM_T1 } } else { $null })
} | ConvertTo-Json -Compress -Depth 5
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH 'cma-agent.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
'{"status":"SUCCEEDED","data":{"ok":true}}'
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH 'cma-native-plan.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
'{"status":"SUCCEEDED"}'
exit 0
'@

            $cfgH = Join-Path $caseH 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-Real2Batch' } }; batches = @('01-first.json', '02-second.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgH -Encoding utf8

            $t1H = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $envH = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envH[$k] = $cleanSessionEnv[$k] }
            $envH['MCCHECK_TRANSPORT'] = 'process'
            $envH['CMA_BULK_JVM_PROBE_FILE'] = $probeFileH
            $envH['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirH"" net.minecraft.client.main.Main"
            $envH['CMA_TEST_JVM_T1'] = $t1H
            $envH['CMA_TEST_QUIT_LOG'] = $quitLogH

            $resH = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH -EnvOverrides $envH -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgH, '-Target', 'probe',
                '-CmaRepo', $fakeRepoH,
                '-PrismRoot', $prismH,
                '-McCheckScript', $realMcCheck,
                '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resH.ExitCode -eq 0) "[$adapter][h] Real 2-batch Invoke-McCheck run must succeed (exit $($resH.ExitCode)): $($resH.Output)"
            $lr1PathH = Join-Path $caseH 'runs/probe/01-first/last-run.json'
            $lr2PathH = Join-Path $caseH 'runs/probe/02-second/last-run.json'
            $sumPathH = Join-Path $caseH 'runs/probe/target_summary.json'
            Assert-True (Test-Path -LiteralPath $lr1PathH -PathType Leaf) "[$adapter][h] Batch 1 last-run.json must exist"
            Assert-True (Test-Path -LiteralPath $lr2PathH -PathType Leaf) "[$adapter][h] Batch 2 last-run.json must exist"
            if (Test-Path -LiteralPath $lr1PathH -PathType Leaf) {
                $lr1H = Get-Content -LiteralPath $lr1PathH -Raw | ConvertFrom-Json
                Assert-True ($lr1H.launched -eq $true -and [int]$lr1H.launchedProcess.processId -eq 42001) "[$adapter][h] Batch 1 last-run.json must carry launched=true and launchedProcess.processId=42001"
            }
            if (Test-Path -LiteralPath $lr2PathH -PathType Leaf) {
                $lr2H = Get-Content -LiteralPath $lr2PathH -Raw | ConvertFrom-Json
                Assert-True ($lr2H.noLaunch -eq $true -and $lr2H.ok -eq $true) "[$adapter][h] Batch 2 must reuse owned client with -NoLaunch and pass"
            }
            if (Test-Path -LiteralPath $sumPathH -PathType Leaf) {
                $sumH = Get-Content -LiteralPath $sumPathH -Raw | ConvertFrom-Json
                Assert-True ($sumH.hadFailure -eq $false -and $sumH.teardownFailed -eq $false) "[$adapter][h] Summary must be clean"
            }
            $quitLinesH = @(if (Test-Path -LiteralPath $quitLogH -PathType Leaf) { Get-Content -LiteralPath $quitLogH })
            Assert-True ($quitLinesH.Count -eq 1) "[$adapter][h] cma-instance.ps1 quit must run exactly once (teardown only, no unguarded pre-quit); got $($quitLinesH.Count): $($quitLinesH -join '; ')"
            if ($quitLinesH.Count -ge 1) {
                Assert-True ($quitLinesH[0] -match '-ExpectedProcessId\s+42001' -and $quitLinesH[0] -match [regex]::Escape($t1H)) "[$adapter][h] Teardown quit must pass -ExpectedProcessId 42001 and startTimeUtc; got: $($quitLinesH[0])"
            }

            # ------------------------------------------------------------------
            # (h2) Real 2-batch Invoke-McCheck with a restart step in Batch 2:
            #      Batch 1 launches PID 42001 (T1) -> Batch 2 (-NoLaunch) passes
            #      owned 42001|T1 to restart quit -> relaunches PID 42002 (T2) ->
            #      runner transfers ownership to 42002|T2 -> teardown quits 42002|T2.
            # ------------------------------------------------------------------
            $caseH2 = Join-Path $adapterDir 'case-h2-real-mccheck-restart'
            $fakeRepoH2 = Join-Path $caseH2 'fake-cma'
            $fakeScriptsH2 = Join-Path $fakeRepoH2 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsH2 -Force | Out-Null
            $prismH2 = Join-Path $caseH2 'prism'
            $instDirH2 = Join-Path $prismH2 'instances/CMA-Test-RealRestart'
            $gameDirH2 = Join-Path $instDirH2 '.minecraft'
            New-Item -ItemType Directory -Path (Join-Path $gameDirH2 'logs') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $gameDirH2 'logs/latest.log') -Value '[00:00:01] [main/INFO]: Ready' -Encoding utf8
            New-Item -ItemType Directory -Path (Join-Path $caseH2 'specs/probe') -Force | Out-Null

            Set-Content -LiteralPath (Join-Path $caseH2 'specs/probe/01-first.json') -Value $specTemplate -Encoding utf8
            $restartSpec = @{
                world   = @{ name = 'TestWorld' }
                options = @{ settleMs = 0; quitTimeoutSec = 5 }
                steps   = @(
                    @{ restart = @{ world = 'TestWorld' } }
                    @{ action = @{ id = 'state.full'; args = @{} } }
                )
            } | ConvertTo-Json -Depth 6
            Set-Content -LiteralPath (Join-Path $caseH2 'specs/probe/02-second.json') -Value $restartSpec -Encoding utf8

            $quitLogH2 = Join-Path $caseH2 'quit-calls.log'
            $launchCounterH2 = Join-Path $caseH2 'launch-count.txt'
            Set-Content -LiteralPath $launchCounterH2 -Value '0' -Encoding utf8
            $probeFileH2 = Join-Path $caseH2 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileH2 -Value '[]' -Encoding utf8

            Set-Content -LiteralPath (Join-Path $fakeScriptsH2 'cma-instance.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
if ($env:CMA_TEST_QUIT_LOG) {
    Add-Content -LiteralPath $env:CMA_TEST_QUIT_LOG -Value ($Rest -join ' ') -Encoding utf8
}
if ($env:CMA_BULK_JVM_PROBE_FILE) {
    Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Value '[]' -Encoding utf8
}
'{"exited":true,"reason":"exited"}'
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH2 'cma-fast-session.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
$isMenuOnly = ($Rest -contains '-MenuOnly')
$launchedPid = 0
$launchedStart = ''
if ($isMenuOnly) {
    $n = [int](Get-Content -LiteralPath $env:CMA_TEST_LAUNCH_COUNTER -Raw).Trim() + 1
    Set-Content -LiteralPath $env:CMA_TEST_LAUNCH_COUNTER -Value ([string]$n) -Encoding utf8
    $launchedPid = if ($n -eq 1) { 42001 } else { 42002 }
    $launchedStart = if ($n -eq 1) { $env:CMA_TEST_JVM_T1 } else { $env:CMA_TEST_JVM_T2 }
    if ($env:CMA_BULK_JVM_PROBE_FILE -and $env:CMA_TEST_JVM_CMDLINE) {
        @([ordered]@{ ProcessId = $launchedPid; StartTimeUtc = $launchedStart; CommandLine = $env:CMA_TEST_JVM_CMDLINE }) |
            ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Encoding utf8
    }
}
[ordered]@{
    status          = 'SUCCEEDED'
    launched        = $isMenuOnly
    launchedProcess = $(if ($isMenuOnly) { [ordered]@{ processId = $launchedPid; startTimeUtc = $launchedStart } } else { $null })
} | ConvertTo-Json -Compress -Depth 5
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH2 'cma-agent.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
'{"status":"SUCCEEDED","data":{"ok":true}}'
exit 0
'@
            Set-Content -LiteralPath (Join-Path $fakeScriptsH2 'cma-native-plan.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
'{"status":"SUCCEEDED"}'
exit 0
'@

            $cfgH2 = Join-Path $caseH2 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-RealRestart' } }; batches = @('01-first.json', '02-second.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgH2 -Encoding utf8

            $t1H2 = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $t2H2 = [DateTime]::UtcNow.AddSeconds(3).ToString('o')
            $envH2 = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envH2[$k] = $cleanSessionEnv[$k] }
            $envH2['MCCHECK_TRANSPORT'] = 'process'
            $envH2['CMA_BULK_JVM_PROBE_FILE'] = $probeFileH2
            $envH2['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirH2"" net.minecraft.client.main.Main"
            $envH2['CMA_TEST_JVM_T1'] = $t1H2
            $envH2['CMA_TEST_JVM_T2'] = $t2H2
            $envH2['CMA_TEST_QUIT_LOG'] = $quitLogH2
            $envH2['CMA_TEST_LAUNCH_COUNTER'] = $launchCounterH2

            $resH2 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH2 -EnvOverrides $envH2 -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgH2, '-Target', 'probe',
                '-CmaRepo', $fakeRepoH2,
                '-PrismRoot', $prismH2,
                '-McCheckScript', $realMcCheck,
                '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resH2.ExitCode -eq 0) "[$adapter][h2] Real 2-batch Invoke-McCheck with restart step must succeed (exit $($resH2.ExitCode)): $($resH2.Output)"
            $lr2PathH2 = Join-Path $caseH2 'runs/probe/02-second/last-run.json'
            $sumPathH2 = Join-Path $caseH2 'runs/probe/target_summary.json'
            if (Test-Path -LiteralPath $lr2PathH2 -PathType Leaf) {
                $lr2H2 = Get-Content -LiteralPath $lr2PathH2 -Raw | ConvertFrom-Json
                Assert-True ($lr2H2.restarted -eq $true -and $lr2H2.launched -eq $true -and [int]$lr2H2.launchedProcess.processId -eq 42002) "[$adapter][h2] Batch 2 last-run.json must report restarted=true and successor PID 42002"
            }
            if (Test-Path -LiteralPath $sumPathH2 -PathType Leaf) {
                $sumH2 = Get-Content -LiteralPath $sumPathH2 -Raw | ConvertFrom-Json
                Assert-True ($sumH2.hadFailure -eq $false -and $sumH2.teardownFailed -eq $false) "[$adapter][h2] Summary must be clean after restart ownership transfer"
            }
            $quitLinesH2 = @(if (Test-Path -LiteralPath $quitLogH2 -PathType Leaf) { Get-Content -LiteralPath $quitLogH2 })
            Assert-True ($quitLinesH2.Count -eq 2) "[$adapter][h2] Expected exactly 2 identity-guarded quits (restart of 42001 + teardown of 42002); got $($quitLinesH2.Count): $($quitLinesH2 -join '; ')"
            if ($quitLinesH2.Count -ge 2) {
                Assert-True ($quitLinesH2[0] -match '-ExpectedProcessId\s+42001' -and $quitLinesH2[0] -match [regex]::Escape($t1H2)) "[$adapter][h2] Restart quit must guard original PID 42001; got: $($quitLinesH2[0])"
                Assert-True ($quitLinesH2[1] -match '-ExpectedProcessId\s+42002' -and $quitLinesH2[1] -match [regex]::Escape($t2H2)) "[$adapter][h2] Teardown quit must guard successor PID 42002; got: $($quitLinesH2[1])"
            }

            # ------------------------------------------------------------------
            # (h3) Post-restart failed assertion (exit 1): runner must preserve
            #      hadFailure=true AND still transfer ownership to confirmed
            #      successor 42002 so teardown cleanly quits it (teardownFailed=false).
            # ------------------------------------------------------------------
            $caseH3 = Join-Path $adapterDir 'case-h3-restart-then-fail-assert'
            $fakeRepoH3 = Join-Path $caseH3 'fake-cma'
            $fakeScriptsH3 = Join-Path $fakeRepoH3 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsH3 -Force | Out-Null
            $prismH3 = Join-Path $caseH3 'prism'
            $instDirH3 = Join-Path $prismH3 'instances/CMA-Test-RestartFailAssert'
            $gameDirH3 = Join-Path $instDirH3 '.minecraft'
            New-Item -ItemType Directory -Path (Join-Path $gameDirH3 'logs') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $gameDirH3 'logs/latest.log') -Value '[00:00:01] [main/INFO]: Ready' -Encoding utf8
            New-Item -ItemType Directory -Path (Join-Path $caseH3 'specs/probe') -Force | Out-Null

            Set-Content -LiteralPath (Join-Path $caseH3 'specs/probe/01-first.json') -Value $specTemplate -Encoding utf8
            $restartThenFailSpec = @{
                world   = @{ name = 'TestWorld' }
                options = @{ settleMs = 0; quitTimeoutSec = 5; checkRetries = 0 }
                steps   = @(
                    @{ restart = @{ world = 'TestWorld' } }
                    @{ action = @{ name = 'post-restart check fails'; id = 'state.full'; args = @{}; expect = @(@{ path = 'data.ok'; equals = $false }) } }
                )
            } | ConvertTo-Json -Depth 6
            Set-Content -LiteralPath (Join-Path $caseH3 'specs/probe/02-second.json') -Value $restartThenFailSpec -Encoding utf8

            $quitLogH3 = Join-Path $caseH3 'quit-calls.log'
            $launchCounterH3 = Join-Path $caseH3 'launch-count.txt'
            Set-Content -LiteralPath $launchCounterH3 -Value '0' -Encoding utf8
            $probeFileH3 = Join-Path $caseH3 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileH3 -Value '[]' -Encoding utf8
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-instance.ps1') -Destination (Join-Path $fakeScriptsH3 'cma-instance.ps1') -Force
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-fast-session.ps1') -Destination (Join-Path $fakeScriptsH3 'cma-fast-session.ps1') -Force
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-agent.ps1') -Destination (Join-Path $fakeScriptsH3 'cma-agent.ps1') -Force
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-native-plan.ps1') -Destination (Join-Path $fakeScriptsH3 'cma-native-plan.ps1') -Force

            $cfgH3 = Join-Path $caseH3 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-RestartFailAssert' } }; batches = @('01-first.json', '02-second.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgH3 -Encoding utf8

            $t1H3 = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $t2H3 = [DateTime]::UtcNow.AddSeconds(3).ToString('o')
            $envH3 = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envH3[$k] = $cleanSessionEnv[$k] }
            $envH3['MCCHECK_TRANSPORT'] = 'process'
            $envH3['CMA_BULK_JVM_PROBE_FILE'] = $probeFileH3
            $envH3['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirH3"" net.minecraft.client.main.Main"
            $envH3['CMA_TEST_JVM_T1'] = $t1H3
            $envH3['CMA_TEST_JVM_T2'] = $t2H3
            $envH3['CMA_TEST_QUIT_LOG'] = $quitLogH3
            $envH3['CMA_TEST_LAUNCH_COUNTER'] = $launchCounterH3

            $resH3 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH3 -EnvOverrides $envH3 -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgH3, '-Target', 'probe',
                '-CmaRepo', $fakeRepoH3,
                '-PrismRoot', $prismH3,
                '-McCheckScript', $realMcCheck,
                '-SkipJarSync', '-AllowMultiClient'
            )
            Assert-True ($resH3.ExitCode -ne 0) "[$adapter][h3] Runner must still exit non-zero when post-restart assertion fails"
            $sumH3 = Get-Content -LiteralPath (Join-Path $caseH3 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
            Assert-True ($sumH3.hadFailure -eq $true -and $sumH3.teardownFailed -eq $false) "[$adapter][h3] Summary must record hadFailure=true and clean teardownFailed=false after quitting successor 42002"
            $quitLinesH3 = @(if (Test-Path -LiteralPath $quitLogH3 -PathType Leaf) { Get-Content -LiteralPath $quitLogH3 })
            Assert-True ($quitLinesH3.Count -eq 2) "[$adapter][h3] Expected 2 identity-guarded quits (42001 at restart + 42002 at teardown); got $($quitLinesH3.Count): $($quitLinesH3 -join '; ')"
            if ($quitLinesH3.Count -ge 2) {
                Assert-True ($quitLinesH3[0] -match '-ExpectedProcessId\s+42001' -and $quitLinesH3[0] -match [regex]::Escape($t1H3)) "[$adapter][h3] Restart quit must guard 42001"
                Assert-True ($quitLinesH3[1] -match '-ExpectedProcessId\s+42002' -and $quitLinesH3[1] -match [regex]::Escape($t2H3)) "[$adapter][h3] Teardown quit must guard successor 42002"
            }

            # ------------------------------------------------------------------
            # (h4) Missing/null previousProcess on restarted=true -> runner MUST
            #      reject ownership transfer and NEVER quit the unverified JVM.
            # ------------------------------------------------------------------
            $caseH4 = Join-Path $adapterDir 'case-h4-missing-predecessor'
            $fakeRepoH4 = Join-Path $caseH4 'fake-cma'
            $fakeScriptsH4 = Join-Path $fakeRepoH4 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsH4 -Force | Out-Null
            $prismH4 = Join-Path $caseH4 'prism'
            $instDirH4 = Join-Path $prismH4 'instances/CMA-Test-MissingPred'
            New-Item -ItemType Directory -Path (Join-Path $instDirH4 '.minecraft') -Force | Out-Null
            New-Item -ItemType Directory -Path (Join-Path $caseH4 'specs/probe') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $caseH4 'specs/probe/01-first.json') -Value '{"steps":[]}' -Encoding utf8
            Set-Content -LiteralPath (Join-Path $caseH4 'specs/probe/02-second.json') -Value '{"steps":[]}' -Encoding utf8

            $quitLogH4 = Join-Path $caseH4 'quit-calls.log'
            $probeFileH4 = Join-Path $caseH4 'jvm-probe.json'
            Set-Content -LiteralPath $probeFileH4 -Value '[]' -Encoding utf8
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-instance.ps1') -Destination (Join-Path $fakeScriptsH4 'cma-instance.ps1') -Force

            $missingPredStub = Join-Path $caseH4 'stub-missing-pred.ps1'
            Set-Content -LiteralPath $missingPredStub -Encoding utf8 -Value @'
param($Spec, $Instance, $CmaRepo, $WorkDir, $PrismRoot, [switch]$KeepClient, [switch]$NoLaunch, [switch]$NoPreQuit, [int]$ExpectedProcessId = 0, [string]$ExpectedProcessStartTimeUtc = '')
New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
$sn = Split-Path -Leaf $Spec
if ($sn -eq '01-first.json') {
    @([ordered]@{ ProcessId = 43001; StartTimeUtc = $env:CMA_TEST_JVM_T1; CommandLine = $env:CMA_TEST_JVM_CMDLINE }) |
        ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Encoding utf8
    @{ spec = $sn; startedAt = (Get-Date).ToString('o'); ok = $true; launched = $true; launchedProcess = @{ processId = 43001; startTimeUtc = $env:CMA_TEST_JVM_T1 }; results = @(@{ name = 'ok'; status = 'PASS'; detail = 'ok' }) } |
        ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
} else {
    @([ordered]@{ ProcessId = 43002; StartTimeUtc = $env:CMA_TEST_JVM_T2; CommandLine = $env:CMA_TEST_JVM_CMDLINE }) |
        ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $env:CMA_BULK_JVM_PROBE_FILE -Encoding utf8
    @{ spec = $sn; startedAt = (Get-Date).ToString('o'); ok = $true; restarted = $true; previousProcess = $null; launched = $true; launchedProcess = @{ processId = 43002; startTimeUtc = $env:CMA_TEST_JVM_T2 }; results = @(@{ name = 'ok'; status = 'PASS'; detail = 'ok' }) } |
        ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $WorkDir 'last-run.json') -Encoding utf8
}
exit 0
'@
            $cfgH4 = Join-Path $caseH4 'targets.json'
            @{ targets = @{ probe = @{ instance = 'CMA-Test-MissingPred' } }; batches = @('01-first.json', '02-second.json') } |
                ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $cfgH4 -Encoding utf8

            $envH4 = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envH4[$k] = $cleanSessionEnv[$k] }
            $envH4['CMA_BULK_JVM_PROBE_FILE'] = $probeFileH4
            $envH4['CMA_TEST_JVM_CMDLINE'] = "javaw.exe -Dorg.prismlauncher.instance=""$instDirH4"" net.minecraft.client.main.Main"
            $envH4['CMA_TEST_JVM_T1'] = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $envH4['CMA_TEST_JVM_T2'] = [DateTime]::UtcNow.AddSeconds(3).ToString('o')
            $envH4['CMA_TEST_QUIT_LOG'] = $quitLogH4

            $resH4 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH4 -EnvOverrides $envH4 -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $runnerPath,
                '-Config', $cfgH4, '-Target', 'probe',
                '-CmaRepo', $fakeRepoH4,
                '-PrismRoot', $prismH4,
                '-McCheckScript', $missingPredStub,
                '-SkipJarSync', '-AllowMultiClient'
            )
            $sumH4 = Get-Content -LiteralPath (Join-Path $caseH4 'runs/probe/target_summary.json') -Raw | ConvertFrom-Json
            Assert-True ($resH4.ExitCode -ne 0 -and $sumH4.teardownFailed -eq $true) "[$adapter][h4] Missing previousProcess on restart must be rejected"
            Assert-True (-not (Test-Path -LiteralPath $quitLogH4)) "[$adapter][h4] Runner must NOT quit 43002 when previousProcess was missing"

            # ------------------------------------------------------------------
            # (h5) Ownership-guarded Invoke-McCheck (-NoPreQuit) when ready
            #      reused a client (launched=false, no owned identity): restart
            #      step MUST refuse BEFORE issuing any unguarded quit.
            # ------------------------------------------------------------------
            $caseH5 = Join-Path $adapterDir 'case-h5-restart-no-identity'
            $fakeRepoH5 = Join-Path $caseH5 'fake-cma'
            $fakeScriptsH5 = Join-Path $fakeRepoH5 'scripts'
            New-Item -ItemType Directory -Path $fakeScriptsH5 -Force | Out-Null
            $prismH5 = Join-Path $caseH5 'prism'
            $instDirH5 = Join-Path $prismH5 'instances/CMA-Test-RestartNoId'
            $gameDirH5 = Join-Path $instDirH5 '.minecraft'
            New-Item -ItemType Directory -Path (Join-Path $gameDirH5 'logs') -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $gameDirH5 'logs/latest.log') -Value '[00:00:01] [main/INFO]: Ready' -Encoding utf8
            $quitLogH5 = Join-Path $caseH5 'quit-calls.log'
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-instance.ps1') -Destination (Join-Path $fakeScriptsH5 'cma-instance.ps1') -Force
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-agent.ps1') -Destination (Join-Path $fakeScriptsH5 'cma-agent.ps1') -Force
            Copy-Item -LiteralPath (Join-Path $fakeScriptsH2 'cma-native-plan.ps1') -Destination (Join-Path $fakeScriptsH5 'cma-native-plan.ps1') -Force
            Set-Content -LiteralPath (Join-Path $fakeScriptsH5 'cma-fast-session.ps1') -Encoding utf8 -Value @'
param([Parameter(ValueFromRemainingArguments = $true)]$Rest)
'{"status":"SUCCEEDED","launched":false,"launchedProcess":null}'
exit 0
'@
            $specH5 = Join-Path $caseH5 'restart-no-id.json'
            Set-Content -LiteralPath $specH5 -Value $restartSpec -Encoding utf8
            $workH5 = Join-Path $caseH5 'work'
            $envH5 = @{}
            foreach ($k in $cleanSessionEnv.Keys) { $envH5[$k] = $cleanSessionEnv[$k] }
            $envH5['MCCHECK_TRANSPORT'] = 'process'
            $envH5['CMA_TEST_QUIT_LOG'] = $quitLogH5

            $resH5 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH5 -EnvOverrides $envH5 -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $realMcCheck,
                '-Spec', $specH5,
                '-Instance', 'CMA-Test-RestartNoId',
                '-CmaRepo', $fakeRepoH5,
                '-PrismRoot', $prismH5,
                '-WorkDir', $workH5,
                '-KeepClient', '-NoPreQuit'
            )
            Assert-True ($resH5.ExitCode -ne 0) "[$adapter][h5] Ownership-guarded mc-check restart without owned identity must fail"
            Assert-True (-not (Test-Path -LiteralPath $quitLogH5)) "[$adapter][h5] Ownership-guarded mc-check restart without owned identity must NOT invoke cma-instance.ps1 quit"

            # ------------------------------------------------------------------
            # (h6) Direct mc-check invocation with -ExpectedProcessId (without
            #      -NoPreQuit/-NoLaunch):
            #      (a) missing startTimeUtc -> exit 2 before any quit
            #      (b) complete identity + reused ready + restart -> pre-launch quit
            #          is identity-guarded, restart refuses, cleanup sends NO unguarded quit
            # ------------------------------------------------------------------
            $quitLogH6Bad = Join-Path $caseH5 'quit-calls-h6-bad.log'
            $envH6Bad = @{}
            foreach ($k in $envH5.Keys) { $envH6Bad[$k] = $envH5[$k] }
            $envH6Bad['CMA_TEST_QUIT_LOG'] = $quitLogH6Bad
            $resH6Bad = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH5 -EnvOverrides $envH6Bad -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $realMcCheck,
                '-Spec', $specH5,
                '-Instance', 'CMA-Test-RestartNoId',
                '-CmaRepo', $fakeRepoH5,
                '-PrismRoot', $prismH5,
                '-WorkDir', (Join-Path $caseH5 'work-h6-bad'),
                '-ExpectedProcessId', '44001'
            )
            Assert-True ($resH6Bad.ExitCode -eq 2 -and -not (Test-Path -LiteralPath $quitLogH6Bad)) "[$adapter][h6a] -ExpectedProcessId without -ExpectedProcessStartTimeUtc must exit 2 before any quit"

            $quitLogH6Zero = Join-Path $caseH5 'quit-calls-h6-zero.log'
            $envH6Zero = @{}
            foreach ($k in $envH5.Keys) { $envH6Zero[$k] = $envH5[$k] }
            $envH6Zero['CMA_TEST_QUIT_LOG'] = $quitLogH6Zero
            $resH6Zero = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH5 -EnvOverrides $envH6Zero -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $realMcCheck,
                '-Spec', $specH5,
                '-Instance', 'CMA-Test-RestartNoId',
                '-CmaRepo', $fakeRepoH5,
                '-PrismRoot', $prismH5,
                '-WorkDir', (Join-Path $caseH5 'work-h6-zero'),
                '-ExpectedProcessId', '0'
            )
            Assert-True ($resH6Zero.ExitCode -eq 2 -and -not (Test-Path -LiteralPath $quitLogH6Zero)) "[$adapter][h6c] Explicit -ExpectedProcessId 0 must exit 2 before any quit"

            $quitLogH6 = Join-Path $caseH5 'quit-calls-h6.log'
            $tH6 = [DateTime]::UtcNow.AddSeconds(1).ToString('o')
            $envH6 = @{}
            foreach ($k in $envH5.Keys) { $envH6[$k] = $envH5[$k] }
            $envH6['CMA_TEST_QUIT_LOG'] = $quitLogH6
            $resH6 = Invoke-IsolatedProcess -FilePath $pwsh -WorkingDirectory $caseH5 -EnvOverrides $envH6 -Arguments @(
                '-NoProfile', '-NonInteractive', '-File', $realMcCheck,
                '-Spec', $specH5,
                '-Instance', 'CMA-Test-RestartNoId',
                '-CmaRepo', $fakeRepoH5,
                '-PrismRoot', $prismH5,
                '-WorkDir', (Join-Path $caseH5 'work-h6'),
                '-ExpectedProcessId', '44001',
                '-ExpectedProcessStartTimeUtc', $tH6
            )
            Assert-True ($resH6.ExitCode -ne 0) "[$adapter][h6b] Direct -ExpectedProcessId run must fail when restart has no confirmed launched identity"
            $quitLinesH6 = @(if (Test-Path -LiteralPath $quitLogH6 -PathType Leaf) { Get-Content -LiteralPath $quitLogH6 })
            Assert-True ($quitLinesH6.Count -eq 1 -and $quitLinesH6[0] -match '-ExpectedProcessId\s+44001' -and $quitLinesH6[0] -match [regex]::Escape($tH6)) "[$adapter][h6b] Direct -ExpectedProcessId run must send ONLY the identity-guarded pre-launch quit (no unguarded restart or cleanup quit); got $($quitLinesH6.Count): $($quitLinesH6 -join '; ')"
        }
    }

    # ------------------------------------------------------------------
    # (e) Verify scripts/cma-new-world.ps1 exposes [string]$PrismRoot and forwards it
    # ------------------------------------------------------------------
    $newWorldPath = Join-Path $scriptsRoot 'cma-new-world.ps1'
    $tokens = $null; $parseErrors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($newWorldPath, [ref]$tokens, [ref]$parseErrors)
    Assert-True ($parseErrors.Count -eq 0) "cma-new-world.ps1 parse errors: $($parseErrors.Count)"
    $prismParam = $ast.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -eq 'PrismRoot' }
    Assert-True ($null -ne $prismParam) 'cma-new-world.ps1 must define -PrismRoot parameter'
    $newWorldText = Get-Content -LiteralPath $newWorldPath -Raw
    Assert-True ($newWorldText -match 'fastSessionArgs\s*\+=\s*@\(\x27-PrismRoot\x27,\s*\$PrismRoot\)') 'cma-new-world.ps1 must forward -PrismRoot to cma-fast-session.ps1'
    Assert-True ($newWorldText -match 'agentArgs\s*\+=\s*@\(\x27-PrismRoot\x27,\s*\$PrismRoot\)') 'cma-new-world.ps1 must forward -PrismRoot to cma-agent.ps1'
}
finally {
    Remove-Item -LiteralPath $sandbox -Recurse -Force -ErrorAction SilentlyContinue
}

if ($failures.Count -gt 0) {
    $failures | ForEach-Object { Write-Error $_ -ErrorAction Continue }
    throw "$($failures.Count) bulk workflow regression assertion(s) failed."
}
Write-Output "CMA bulk workflow regression test passed ($passedChecks assertions across .agents and .claude adapters)."
exit 0
