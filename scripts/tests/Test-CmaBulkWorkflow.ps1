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
        }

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
