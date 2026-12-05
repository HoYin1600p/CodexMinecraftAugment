[CmdletBinding()]
param([string]$RepositoryRoot = '')

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
} else {
    (Resolve-Path -LiteralPath $RepositoryRoot).Path
}
. (Join-Path $root 'scripts\package\CmaPackage.Common.ps1')

$script:checks = 0
function Assert-True {
    param([bool]$Condition, [string]$Message)
    $script:checks++
    if (-not $Condition) { throw $Message }
}

$pwsh = (Get-Command pwsh -ErrorAction Stop).Source
$tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-hygiene-reg-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot -Force | Out-Null

function Invoke-PwshScript {
    param(
        [string]$ScriptPath,
        [string[]]$Arguments,
        [hashtable]$EnvOverrides = @{}
    )
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $pwsh
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    foreach ($arg in @('-NoProfile', '-NonInteractive', '-File', $ScriptPath) + $Arguments) {
        [void]$psi.ArgumentList.Add($arg)
    }
    foreach ($k in $EnvOverrides.Keys) {
        $psi.Environment[$k] = [string]$EnvOverrides[$k]
    }
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [pscustomobject]@{ ExitCode = $proc.ExitCode; StdOut = $stdout; StdErr = $stderr; Output = ($stdout + "`n" + $stderr) }
}

try {
    # ------------------------------------------------------------------
    # 1. Cake soak runner binds named arguments against real cma-agent.ps1
    #    param block both with and without -PrismRoot (do + state calls).
    # ------------------------------------------------------------------
    $agentPath = Join-Path $root 'scripts\cma-agent.ps1'
    $agentTokens = $null; $agentErrors = $null
    $agentAst = [System.Management.Automation.Language.Parser]::ParseFile($agentPath, [ref]$agentTokens, [ref]$agentErrors)
    Assert-True ($agentErrors.Count -eq 0) 'cma-agent.ps1 must parse cleanly'
    $agentParamText = $agentAst.ParamBlock.Extent.Text
    $agentStub = Join-Path $tempRoot 'agent-param-probe.ps1'
    Set-Content -LiteralPath $agentStub -Encoding utf8NoBOM -Value ($agentParamText + "`n" + @'
[ordered]@{
    status = 'SUCCEEDED'
    message = 'ok'
    data = [ordered]@{
        operation = $Operation
        instanceName = $InstanceName
        action = $Action
        argumentsJson = $ArgumentsJson
        prismRoot = $PrismRoot
        compactInventory = [bool]$CompactInventory
    }
} | ConvertTo-Json -Compress
'@)

    $cakePath = Join-Path $root 'tools\cma-cake-soak\Invoke-CmaVaultCakeSoak.ps1'
    $cakeTokens = $null; $cakeErrors = $null
    $cakeAst = [System.Management.Automation.Language.Parser]::ParseFile($cakePath, [ref]$cakeTokens, [ref]$cakeErrors)
    Assert-True ($cakeErrors.Count -eq 0) 'Invoke-CmaVaultCakeSoak.ps1 must parse cleanly'
    $invokeCmaDef = $cakeAst.Find({ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq 'Invoke-Cma' }, $true)
    Assert-True ($null -ne $invokeCmaDef) 'Invoke-Cma function must exist in Invoke-CmaVaultCakeSoak.ps1'
    $cakeSource = Get-Content -LiteralPath $cakePath -Raw
    Assert-True ($cakeSource -notmatch '\$agentArgs\s*=\s*@') 'Invoke-CmaVaultCakeSoak.ps1 must not array-splat named flags'
    Assert-True ($cakeSource -match '& \$agent do @agentParams') 'Invoke-Cma must splat hashtable @agentParams'
    Assert-True ($cakeSource -match '& \$agent state @stateParams') 'Room activity state probe must splat hashtable @stateParams'

    foreach ($prismValue in @('', (Join-Path $tempRoot 'custom-prism'))) {
        $probeScript = @"
`$agent = '$($agentStub -replace "'", "''")'
`$InstanceName = 'ProbeInstance'
`$PrismRoot = '$($prismValue -replace "'", "''")'
$($invokeCmaDef.Extent.Text)
`$r1 = Invoke-Cma 'vault.status' @{ check = 1 }
`$stateParams = @{ InstanceName = `$InstanceName; CompactInventory = `$true }
if (-not [string]::IsNullOrWhiteSpace(`$PrismRoot)) { `$stateParams['PrismRoot'] = `$PrismRoot }
`$r2 = (& `$agent state @stateParams) | ConvertFrom-Json
[ordered]@{ doCall = `$r1.data; stateCall = `$r2.data } | ConvertTo-Json -Compress
"@
        $probeFile = Join-Path $tempRoot ("cake-probe-" + $(if ($prismValue) { 'with-prism' } else { 'no-prism' }) + ".ps1")
        Set-Content -LiteralPath $probeFile -Encoding utf8NoBOM -Value $probeScript
        $res = Invoke-PwshScript -ScriptPath $probeFile -Arguments @()
        Assert-True ($res.ExitCode -eq 0) "Cake soak cma-agent binding failed (prism='$prismValue'): $($res.Output)"
        $parsed = $res.StdOut | ConvertFrom-Json
        Assert-True ($parsed.doCall.operation -eq 'do' -and $parsed.doCall.instanceName -eq 'ProbeInstance' -and $parsed.doCall.action -eq 'vault.status' -and $parsed.doCall.prismRoot -eq $prismValue) "Unexpected Invoke-Cma bound params: $($res.StdOut)"
        Assert-True ($parsed.stateCall.operation -eq 'state' -and $parsed.stateCall.instanceName -eq 'ProbeInstance' -and $parsed.stateCall.compactInventory -and $parsed.stateCall.prismRoot -eq $prismValue) "Unexpected state call bound params: $($res.StdOut)"
    }

    # ------------------------------------------------------------------
    # 2. Invoke-CmaFourPackCampaign.ps1 (Windows-only script)
    # ------------------------------------------------------------------
    if ([OperatingSystem]::IsWindows()) {
        $campaignScript = Join-Path $root 'scripts\benchmark\Invoke-CmaFourPackCampaign.ps1'
        $campTokens = $null; $campErrors = $null
        $campAst = [System.Management.Automation.Language.Parser]::ParseFile($campaignScript, [ref]$campTokens, [ref]$campErrors)
        Assert-True ($campErrors.Count -eq 0) 'Invoke-CmaFourPackCampaign.ps1 must parse cleanly'

        function Get-CampaignFunctionText([string]$FnName) {
            $def = $campAst.Find({ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -eq $FnName }, $true)
            Assert-True ($null -ne $def) "Expected function '$FnName' in Invoke-CmaFourPackCampaign.ps1"
            return $def.Extent.Text
        }

        $fakeLauncher = Join-Path $tempRoot 'prismlauncher-stub.exe'
        Set-Content -LiteralPath $fakeLauncher -Value 'stub' -Encoding ascii

        # Two synthetic Prism roots containing the exact same instance ID
        $prismA = Join-Path $tempRoot 'prism-root-a'
        $prismB = Join-Path $tempRoot 'prism-root-b'
        foreach ($pr in @($prismA, $prismB)) {
            $worldSave = Join-Path $pr 'instances\SharedId\.minecraft\saves\BenchWorld'
            New-Item -ItemType Directory -Path $worldSave -Force | Out-Null
            Set-Content -LiteralPath (Join-Path $worldSave 'level.dat') -Value 'stub' -Encoding ascii
        }

        $validManifestPath = Join-Path $tempRoot 'valid-manifest.json'
        $validManifest = [ordered]@{
            campaignId = 'reg-campaign'
            instances  = @(
                [ordered]@{
                    key            = 'pack-a'
                    name           = 'Pack A'
                    launchName     = 'SharedId'
                    worldDirectory = 'BenchWorld'
                    port           = 47621
                    spawn          = @(0, 64, 0)
                }
            )
        }
        Set-Content -LiteralPath $validManifestPath -Encoding utf8NoBOM -Value ($validManifest | ConvertTo-Json -Depth 10)

        $pkgManifest = Get-CmaPackageManifest -RepositoryRoot $root
        $expectedPinnedSha = ([string]$pkgManifest.mod.sha256).ToUpperInvariant()
        $expectedPinnedJar = [System.IO.Path]::GetFullPath((Join-Path $root ([string]$pkgManifest.mod.jarPath)))

        # 2a. Default -RuntimeDirectory omitted under -ValidateOnly must NOT create workspace or identity file
        $freshWsRoot = Join-Path $tempRoot 'fresh-shadow-root'
        $valDefault = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-ValidateOnly'
        ) -EnvOverrides @{ CMA_CODEX_WORKSPACES_ROOT = $freshWsRoot }
        Assert-True ($valDefault.ExitCode -eq 0) "Default-runtime -ValidateOnly failed: $($valDefault.Output)"
        Assert-True (-not (Test-Path -LiteralPath $freshWsRoot)) 'Default -ValidateOnly must not create shadow workspace directory or identity marker'
        $jsonDefault = $valDefault.StdOut | ConvertFrom-Json
        Assert-True ($jsonDefault.runtimeDirectory.StartsWith([System.IO.Path]::GetFullPath($freshWsRoot), [System.StringComparison]::OrdinalIgnoreCase)) "Default runtimeDirectory should resolve under CMA_CODEX_WORKSPACES_ROOT: $($jsonDefault.runtimeDirectory)"

        # 2b. Two synthetic roots with identical instance ID resolve distinct targets & --dir args
        $rtA = Join-Path $tempRoot 'rt-validate-a'
        $rtB = Join-Path $tempRoot 'rt-validate-b'
        $valA = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtA, '-ValidateOnly'
        )
        Assert-True ($valA.ExitCode -eq 0) "ValidateOnly on root A failed: $($valA.Output)"
        $jsonA = $valA.StdOut | ConvertFrom-Json
        Assert-True (-not (Test-Path -LiteralPath $rtA)) '-ValidateOnly must not create RuntimeDirectory'
        Assert-True ($jsonA.prismRoot -eq [System.IO.Path]::GetFullPath($prismA)) 'prismRoot A mismatch'
        Assert-True ($jsonA.cmaJar -eq $expectedPinnedJar -and $jsonA.cmaSha256 -eq $expectedPinnedSha) 'Default CMA JAR must resolve updates/manifest.json pinned JAR and SHA-256'
        Assert-True (($jsonA.instances[0].launchArguments -join '|') -eq "--dir|$([System.IO.Path]::GetFullPath($prismA))|--launch|SharedId") "Launch arguments for root A must pass --dir: $($jsonA.instances[0].launchArguments -join ' ')"

        $valB = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismB, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtB, '-ValidateOnly'
        )
        Assert-True ($valB.ExitCode -eq 0) "ValidateOnly on root B failed: $($valB.Output)"
        $jsonB = $valB.StdOut | ConvertFrom-Json
        Assert-True (($jsonB.instances[0].launchArguments -join '|') -eq "--dir|$([System.IO.Path]::GetFullPath($prismB))|--launch|SharedId") "Launch arguments for root B must pass --dir: $($jsonB.instances[0].launchArguments -join ' ')"
        Assert-True ($jsonA.instances[0].gameRoot -ne $jsonB.instances[0].gameRoot) 'Synthetic roots A and B must resolve distinct gameRoot paths'
        Assert-True ($jsonA.resumeFingerprint -ne $jsonB.resumeFingerprint) 'Distinct Prism roots must yield distinct resumeFingerprint'

        # 2c. Real Windows argv serialization via New-CampaignLaunchStartInfo (spaced, trailing backslash, drive root)
        $pythonExe = (Get-Command python -ErrorAction Stop).Source
        $echoPy = Join-Path $tempRoot 'echo_argv.py'
        Set-Content -LiteralPath $echoPy -Encoding utf8NoBOM -Value "import json, sys`nprint(json.dumps(sys.argv[1:]))`n"
        $launchProbeFile = Join-Path $tempRoot 'launch-argv-probe.ps1'
        Set-Content -LiteralPath $launchProbeFile -Encoding utf8NoBOM -Value (@(
            (Get-CampaignFunctionText 'Get-CampaignLaunchArguments'),
            (Get-CampaignFunctionText 'New-CampaignLaunchStartInfo'),
            @"
`$py = '$($pythonExe -replace "'", "''")'
`$echo = '$($echoPy -replace "'", "''")'
`$roots = @('C:\Temp\My Prism Root', 'C:\Temp\My Prism Root\', 'C:\')
`$results = @()
foreach (`$r in `$roots) {
    `$psi = New-CampaignLaunchStartInfo -LauncherPath `$py -PrismDataRoot `$r -LaunchName 'Shared Instance'
    `$psi.ArgumentList.Insert(0, `$echo)
    `$psi.ArgumentList.Insert(0, '-B')
    `$psi.RedirectStandardOutput = `$true
    `$psi.RedirectStandardError = `$true
    `$p = [System.Diagnostics.Process]::Start(`$psi)
    `$out = `$p.StandardOutput.ReadToEnd()
    `$p.WaitForExit()
    `$results += [ordered]@{ root = `$r; exitCode = `$p.ExitCode; argv = (`$out | ConvertFrom-Json) }
}
`$results | ConvertTo-Json -Depth 10 -Compress
"@
        ) -join "`n")
        $launchRes = Invoke-PwshScript -ScriptPath $launchProbeFile -Arguments @()
        Assert-True ($launchRes.ExitCode -eq 0) "Launch argv serialization probe failed: $($launchRes.Output)"
        $launchCases = $launchRes.StdOut | ConvertFrom-Json
        foreach ($lc in $launchCases) {
            Assert-True ($lc.exitCode -eq 0) "Echo child failed for root '$($lc.root)'"
            Assert-True ($lc.argv.Count -eq 4 -and $lc.argv[0] -eq '--dir' -and $lc.argv[1] -eq $lc.root -and $lc.argv[2] -eq '--launch' -and $lc.argv[3] -eq 'Shared Instance') "Windows argv round-trip broke for root '$($lc.root)': $($lc.argv -join ' | ')"
        }

        # 2d. Invalid manifests (including path-traversal campaignId & instance key) rejected BEFORE creating output
        $badCases = @(
            @{ name = 'duplicate-key'; instances = @(
                @{ key = 'dup'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) },
                @{ key = 'DUP'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47622; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'missing-port'; instances = @(
                @{ key = 'p1'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'zero-port'; instances = @(
                @{ key = 'p2'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 0; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'high-port'; instances = @(
                @{ key = 'p3'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 70000; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'bad-spawn-len'; instances = @(
                @{ key = 's1'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64) }
            ) },
            @{ name = 'bad-spawn-type'; instances = @(
                @{ key = 's2'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 'abc', 0) }
            ) },
            @{ name = 'traversal-key-dotdot'; instances = @(
                @{ key = '../escape'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'traversal-key-slash'; instances = @(
                @{ key = 'sub\key'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'traversal-campaign-id'; campaignId = '..\escape'; instances = @(
                @{ key = 'pack-a'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'reserved-key-con'; instances = @(
                @{ key = 'CON'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'reserved-key-nul-ext'; instances = @(
                @{ key = 'NUL.txt'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'trailing-dot-key'; instances = @(
                @{ key = 'pack.'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'reserved-campaign-com1'; campaignId = 'COM1.run'; instances = @(
                @{ key = 'pack-a'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) },
            @{ name = 'trailing-dot-campaign'; campaignId = 'camp.'; instances = @(
                @{ key = 'pack-a'; launchName = 'SharedId'; worldDirectory = 'BenchWorld'; port = 47621; spawn = @(0, 64, 0) }
            ) }
        )
        foreach ($bc in $badCases) {
            $badManifest = Join-Path $tempRoot ("bad-" + $bc.name + ".json")
            $badWs = Join-Path $tempRoot ("ws-bad-" + $bc.name)
            $payload = @{ instances = $bc.instances }
            if ($bc.ContainsKey('campaignId')) { $payload['campaignId'] = $bc.campaignId }
            Set-Content -LiteralPath $badManifest -Encoding utf8NoBOM -Value ($payload | ConvertTo-Json -Depth 10)
            $resBad = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
                '-ManifestPath', $badManifest, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
                '-ValidateOnly'
            ) -EnvOverrides @{ CMA_CODEX_WORKSPACES_ROOT = $badWs }
            Assert-True ($resBad.ExitCode -ne 0) "Invalid manifest '$($bc.name)' must be rejected"
            Assert-True (-not (Test-Path -LiteralPath $badWs)) "Rejected manifest '$($bc.name)' must not create default workspace directory"
        }

        # 2d-junction. Directory junctions AND redirected final leaf output paths (events.jsonl, observation jpg,
        #              result artifact) must be rejected before writing/copying.
        $junctionRt = Join-Path $tempRoot 'rt-junction-test'
        $externalTarget = Join-Path $tempRoot 'external-redirect-target'
        New-Item -ItemType Directory -Path (Join-Path $junctionRt 'observations'), (Join-Path $junctionRt 'results'), $externalTarget -Force | Out-Null
        $obsJunction = Join-Path $junctionRt 'observations\pack-a'
        $resJunction = Join-Path $junctionRt 'results\pack-a'
        $null = New-Item -ItemType Junction -Path $obsJunction -Target $externalTarget
        $null = New-Item -ItemType Junction -Path $resJunction -Target $externalTarget

        # Separate runtime root with normal directories, but reparse points placed on the exact final output leaf names
        $leafRt = Join-Path $tempRoot 'rt-leaf-reparse-test'
        $leafObsDir = Join-Path $leafRt 'observations\pack-a'
        $leafResDir = Join-Path $leafRt 'results\pack-a'
        $leafGameRoot = Join-Path $tempRoot 'leaf-obs-game'
        $leafObsSrcDir = Join-Path $tempRoot 'leaf-obs-runtime\observations'
        New-Item -ItemType Directory -Path $leafObsDir, $leafResDir, $leafGameRoot, $leafObsSrcDir -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $leafObsSrcDir 'latest.jpg') -Value 'fakejpg' -Encoding ascii
        $null = New-Item -ItemType Junction -Path (Join-Path $leafRt 'events.jsonl') -Target $externalTarget
        $null = New-Item -ItemType Junction -Path (Join-Path $leafObsDir 'after-benchmark.jpg') -Target $externalTarget
        $null = New-Item -ItemType Junction -Path (Join-Path $leafResDir 'artifact.json') -Target $externalTarget

        $benchFnText = Get-CampaignFunctionText 'Invoke-Benchmark'
        Assert-True ($benchFnText -match 'Assert-PathUnderRoot[^\r\n]+artifact\.Name') 'Invoke-Benchmark must guard every copied result artifact with Assert-PathUnderRoot'
        Assert-True ($benchFnText -match '(?s)Retain-BenchmarkLogSnapshot.*\$instanceState\.benchmark\s*=\s*''cleanup_pending''') 'Invoke-Benchmark must capture the benchmark log snapshot before publishing cleanup_pending'

        $junctionProbeFile = Join-Path $tempRoot 'junction-probe.ps1'
        Set-Content -LiteralPath $junctionProbeFile -Encoding utf8NoBOM -Value (@(
            (Get-CampaignFunctionText 'Assert-NoReparsePointUnderRoot'),
            (Get-CampaignFunctionText 'Assert-PathUnderRoot'),
            (Get-CampaignFunctionText 'Move-FileAtomicReplace'),
            (Get-CampaignFunctionText 'Write-AtomicJson'),
            (Get-CampaignFunctionText 'Write-CampaignEvent'),
            (Get-CampaignFunctionText 'Save-ObservationEvidence'),
            @"
`$rt = '$($junctionRt -replace "'", "''")'
foreach (`$sub in @('observations\pack-a\shot.json', 'results\pack-a\out.json')) {
    `$rejected = `$false
    try {
        `$null = Assert-PathUnderRoot -ParentRoot `$rt -CandidatePath (Join-Path `$rt `$sub) -Label 'Test output'
    } catch {
        if (`$_.Exception.Message -match 'reparse point') { `$rejected = `$true } else { throw }
    }
    if (-not `$rejected) { throw "Junction path '`$sub' was not rejected" }
}

# Leaf reparse-point checks through production Write-CampaignEvent, Save-ObservationEvidence, and Assert-PathUnderRoot
`$RuntimeDirectory = '$($leafRt -replace "'", "''")'
`$eventPath = Join-Path `$RuntimeDirectory 'events.jsonl'
`$evRejected = `$false
try { Write-CampaignEvent 'test.ev' 'msg' @{} } catch { if (`$_.Exception.Message -match 'reparse point') { `$evRejected = `$true } else { throw } }
if (-not `$evRejected) { throw 'Write-CampaignEvent must reject redirected events.jsonl' }

function Get-Observation(`$Inst, [string]`$Reason) { return [pscustomobject]@{ reason = `$Reason } }
function Get-CmaInstanceRuntimeDirectory([string]`$GameRoot) { return '$((Split-Path -Parent $leafObsSrcDir) -replace "'", "''")' }
`$obsRejected = `$false
try { `$null = Save-ObservationEvidence ([ordered]@{ key = 'pack-a'; gameRoot = '$($leafGameRoot -replace "'", "''")' }) 'after-benchmark' } catch { if (`$_.Exception.Message -match 'reparse point') { `$obsRejected = `$true } else { throw } }
if (-not `$obsRejected) { throw 'Save-ObservationEvidence must reject redirected leaf image file' }

`$artRejected = `$false
try { `$null = Assert-PathUnderRoot -ParentRoot `$RuntimeDirectory -CandidatePath (Join-Path `$RuntimeDirectory 'results\pack-a\artifact.json') -Label 'Benchmark result artifact' } catch { if (`$_.Exception.Message -match 'reparse point') { `$artRejected = `$true } else { throw } }
if (-not `$artRejected) { throw 'Assert-PathUnderRoot must reject redirected leaf result artifact' }

Write-Output 'JUNCTION_REJECTED_OK'
"@
        ) -join "`n")
        $juncRes = Invoke-PwshScript -ScriptPath $junctionProbeFile -Arguments @()
        Assert-True ($juncRes.ExitCode -eq 0 -and $juncRes.StdOut -match 'JUNCTION_REJECTED_OK') "Junction / redirected-file check failed: $($juncRes.Output)"

        # 2e. Resume state validation: mismatched fingerprint rejected, incomplete schema rejected,
        #     complete without retained result rejected, cleanup_pending validated & resumable, New-CampaignState accepted
        $rtResume = Join-Path $tempRoot 'rt-resume-check'
        New-Item -ItemType Directory -Path $rtResume -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value (@{
            schemaVersion     = 2
            resumeFingerprint = '0000000000000000000000000000000000000000000000000000000000000000'
            stackDeployed     = $true
            instances         = @{}
        } | ConvertTo-Json -Depth 5)
        $resMismatch = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resMismatch.ExitCode -ne 0 -and $resMismatch.Output -match 'does not match') "Mismatched resume state must be rejected: $($resMismatch.Output)"

        # Matching fingerprint with empty instances map MUST be rejected
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value (@{
            schemaVersion     = 2
            resumeFingerprint = $jsonA.resumeFingerprint
            stackDeployed     = $true
            instances         = @{}
        } | ConvertTo-Json -Depth 5)
        $resEmptyInstances = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resEmptyInstances.ExitCode -ne 0 -and $resEmptyInstances.Output -match 'missing state entry') "Matching fingerprint with empty instances map must be rejected: $($resEmptyInstances.Output)"

        # Positive resume fixture generated using the production New-CampaignState function
        $genStateProbe = Join-Path $tempRoot 'gen-valid-state.ps1'
        Set-Content -LiteralPath $genStateProbe -Encoding utf8NoBOM -Value (@(
            (Get-CampaignFunctionText 'New-CampaignState'),
            @"
`$Stage = 'Full'
`$instances = @([ordered]@{ key = 'pack-a' })
`$state = New-CampaignState -ResumeContext ([ordered]@{ fingerprint = '$($jsonA.resumeFingerprint)'; inputs = @{} })
`$state.stackDeployed = `$true
`$state | ConvertTo-Json -Depth 10
"@
        ) -join "`n")
        $genStateRes = Invoke-PwshScript -ScriptPath $genStateProbe -Arguments @()
        Assert-True ($genStateRes.ExitCode -eq 0) "New-CampaignState generator failed: $($genStateRes.Output)"
        $baseValidState = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value $genStateRes.StdOut
        $resMatch = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resMatch.ExitCode -eq 0) "Valid New-CampaignState resume fixture should validate cleanly: $($resMatch.Output)"

        # Complete target with empty benchmarkResult MUST be rejected
        $badCompleteEmpty = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCompleteEmpty['instances']['pack-a']['benchmark'] = 'complete'
        $badCompleteEmpty['instances']['pack-a']['benchmarkResult'] = ''
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCompleteEmpty | ConvertTo-Json -Depth 10)
        $resCompleteEmpty = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resCompleteEmpty.ExitCode -ne 0 -and $resCompleteEmpty.Output -match 'without a retained benchmarkResult') "Complete target with empty benchmarkResult must be rejected: $($resCompleteEmpty.Output)"

        # Complete target with missing benchmarkResult file MUST be rejected
        $retainedResDir = Join-Path $rtResume 'results\pack-a'
        $retainedResFile = Join-Path $retainedResDir 'result.json'
        $badCompleteMissing = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCompleteMissing['instances']['pack-a']['benchmark'] = 'complete'
        $badCompleteMissing['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCompleteMissing | ConvertTo-Json -Depth 10)
        $resCompleteMissing = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resCompleteMissing.ExitCode -ne 0 -and $resCompleteMissing.Output -match 'missing or empty') "Complete target with missing benchmarkResult file must be rejected: $($resCompleteMissing.Output)"

        # Complete target WITH real non-empty retained benchmarkResult file passes
        New-Item -ItemType Directory -Path $retainedResDir -Force | Out-Null
        Set-Content -LiteralPath $retainedResFile -Encoding utf8NoBOM -Value '{"trials":[1]}'
        $resCompleteValid = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resCompleteValid.ExitCode -eq 0) "Complete target with existing non-empty retained result should validate cleanly: $($resCompleteValid.Output)"

        # Incomplete pendingCleanup records MUST be rejected before acting
        $badCleanupOnlyDir = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCleanupOnlyDir['instances']['pack-a']['benchmark'] = 'cleanup_pending'
        $badCleanupOnlyDir['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        $badCleanupOnlyDir['instances']['pack-a']['pendingCleanup'] = @{ resultDirectory = $retainedResDir }
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCleanupOnlyDir | ConvertTo-Json -Depth 10)
        $resBadCleanup0 = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resBadCleanup0.ExitCode -ne 0 -and $resBadCleanup0.Output -match 'attemptId') "pendingCleanup missing attemptId must be rejected: $($resBadCleanup0.Output)"

        $badCleanupNoFlags = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCleanupNoFlags['instances']['pack-a']['benchmark'] = 'cleanup_pending'
        $badCleanupNoFlags['instances']['pack-a']['benchmarkAttemptId'] = 'attempt-1'
        $badCleanupNoFlags['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        $badCleanupNoFlags['instances']['pack-a']['pendingCleanup'] = @{ resultDirectory = $retainedResDir; attemptId = 'attempt-1' }
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCleanupNoFlags | ConvertTo-Json -Depth 10)
        $resBadCleanup1 = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resBadCleanup1.ExitCode -ne 0 -and $resBadCleanup1.Output -match 'restoreDistantHorizons') "pendingCleanup missing boolean restore flags must be rejected: $($resBadCleanup1.Output)"

        $badCleanupNoShaderState = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCleanupNoShaderState['instances']['pack-a']['benchmark'] = 'cleanup_pending'
        $badCleanupNoShaderState['instances']['pack-a']['benchmarkAttemptId'] = 'attempt-1'
        $badCleanupNoShaderState['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        $badCleanupNoShaderState['instances']['pack-a']['pendingCleanup'] = @{
            attemptId              = 'attempt-1'
            resultDirectory        = $retainedResDir
            restoreDistantHorizons = $false
            restoreShaders         = $true
            logRetained            = $false
        }
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCleanupNoShaderState | ConvertTo-Json -Depth 10)
        $resBadCleanup2 = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resBadCleanup2.ExitCode -ne 0 -and $resBadCleanup2.Output -match 'initialShadersEnabled') "pendingCleanup with restoreShaders=true and missing initialShadersEnabled must be rejected: $($resBadCleanup2.Output)"

        # Missing target benchmarkAttemptId OR conflicting target vs pendingCleanup attemptId MUST be rejected
        $badCleanupMissingTargetId = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCleanupMissingTargetId['instances']['pack-a']['benchmark'] = 'cleanup_pending'
        $badCleanupMissingTargetId['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        $badCleanupMissingTargetId['instances']['pack-a']['pendingCleanup'] = @{
            attemptId              = 'attempt-one'
            resultDirectory        = $retainedResDir
            restoreDistantHorizons = $false
            restoreShaders         = $false
            initialShadersEnabled  = $false
            logRetained            = $false
        }
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCleanupMissingTargetId | ConvertTo-Json -Depth 10)
        $resBadCleanup3 = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resBadCleanup3.ExitCode -ne 0 -and $resBadCleanup3.Output -match 'benchmarkAttemptId') "cleanup_pending without target benchmarkAttemptId must be rejected: $($resBadCleanup3.Output)"

        $badCleanupMismatchId = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
        $badCleanupMismatchId['instances']['pack-a']['benchmark'] = 'cleanup_pending'
        $badCleanupMismatchId['instances']['pack-a']['benchmarkAttemptId'] = 'attempt-two'
        $badCleanupMismatchId['instances']['pack-a']['benchmarkResult'] = $retainedResFile
        $badCleanupMismatchId['instances']['pack-a']['pendingCleanup'] = @{
            attemptId              = 'attempt-one'
            resultDirectory        = $retainedResDir
            restoreDistantHorizons = $false
            restoreShaders         = $false
            initialShadersEnabled  = $false
            logRetained            = $false
        }
        Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badCleanupMismatchId | ConvertTo-Json -Depth 10)
        $resBadCleanup4 = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
            '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
            '-RuntimeDirectory', $rtResume, '-ValidateOnly'
        )
        Assert-True ($resBadCleanup4.ExitCode -ne 0 -and $resBadCleanup4.Output -match 'mismatched benchmarkAttemptId') "cleanup_pending with mismatched attempt IDs must be rejected: $($resBadCleanup4.Output)"

        # Whitespace-padded and LF-terminated stored attempt IDs must be rejected identically by preflight validation
        foreach ($wsPair in @(
            @{ name = 'trailing-space-pending'; target = 'attempt-one'; pending = 'attempt-one ' },
            @{ name = 'leading-space-target'; target = ' attempt-one'; pending = 'attempt-one' },
            @{ name = 'trailing-lf-both'; target = "attempt-one`n"; pending = "attempt-one`n" }
        )) {
            $badWsState = $genStateRes.StdOut | ConvertFrom-Json -AsHashtable
            $badWsState['instances']['pack-a']['benchmark'] = 'cleanup_pending'
            $badWsState['instances']['pack-a']['benchmarkAttemptId'] = $wsPair.target
            $badWsState['instances']['pack-a']['benchmarkResult'] = $retainedResFile
            $badWsState['instances']['pack-a']['pendingCleanup'] = @{
                attemptId              = $wsPair.pending
                resultDirectory        = $retainedResDir
                restoreDistantHorizons = $false
                restoreShaders         = $false
                initialShadersEnabled  = $false
                logRetained            = $false
            }
            Set-Content -LiteralPath (Join-Path $rtResume 'state.json') -Encoding utf8NoBOM -Value ($badWsState | ConvertTo-Json -Depth 10)
            $resBadWs = Invoke-PwshScript -ScriptPath $campaignScript -Arguments @(
                '-ManifestPath', $validManifestPath, '-PrismRoot', $prismA, '-PrismLauncherPath', $fakeLauncher,
                '-RuntimeDirectory', $rtResume, '-ValidateOnly'
            )
            Assert-True ($resBadWs.ExitCode -ne 0 -and $resBadWs.Output -match 'filename-safe') "cleanup_pending whitespace case '$($wsPair.name)' must be rejected by -ValidateOnly: $($resBadWs.Output)"
        }

        $pubFnText = Get-CampaignFunctionText 'Publish-CanonicalBenchmarkLog'
        $atomicFnText = Get-CampaignFunctionText 'Move-FileAtomicReplace'
        Assert-True ($pubFnText -notmatch '\bMove-Item\b' -and $pubFnText -match 'Move-FileAtomicReplace' -and $atomicFnText -match '\[System\.IO\.File\]::Move\(') 'Publish-CanonicalBenchmarkLog must use true atomic Move-FileAtomicReplace ([System.IO.File]::Move overwrite)'

        # Interruption after result retention:
        #   (A) Normal cleanup_pending with live matching save restores DH/shaders, retains log, stops client -> complete
        #   (B) Both restore flags false + live client open in WRONG save on expected port -> refuses Stop-Instance & stays cleanup_pending
        #   (C) Interruption between Stop-Instance / recovery launch and final save -> preserves ORIGINAL retained latest.log
        $cleanupGameRoot = Join-Path $tempRoot 'cleanup-resume-game'
        $cleanupTargetSave = Join-Path $cleanupGameRoot 'saves\BenchWorld'
        $cleanupWrongSave = Join-Path $cleanupGameRoot 'saves\OtherWorld'
        New-Item -ItemType Directory -Path (Join-Path $cleanupGameRoot 'logs'), $cleanupTargetSave, $cleanupWrongSave -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $cleanupTargetSave 'session.lock') -Value 'lock' -Encoding ascii
        Set-Content -LiteralPath (Join-Path $cleanupWrongSave 'session.lock') -Value 'lock' -Encoding ascii
        Set-Content -LiteralPath (Join-Path $cleanupGameRoot 'logs\latest.log') -Value 'ORIGINAL BENCHMARK LOG' -Encoding ascii
        $cleanupProbeFile = Join-Path $tempRoot 'cleanup-resume-probe.ps1'
        Set-Content -LiteralPath $cleanupProbeFile -Encoding utf8NoBOM -Value (@(
            (Get-CampaignFunctionText 'Assert-SafeCampaignIdentifier'),
            (Get-CampaignFunctionText 'Assert-MatchingCleanupAttemptId'),
            (Get-CampaignFunctionText 'Assert-NoReparsePointUnderRoot'),
            (Get-CampaignFunctionText 'Assert-PathUnderRoot'),
            (Get-CampaignFunctionText 'Move-FileAtomicReplace'),
            (Get-CampaignFunctionText 'Test-SaveSessionLock'),
            (Get-CampaignFunctionText 'Get-ActiveSaveFolderProbe'),
            (Get-CampaignFunctionText 'Assert-ActiveWorldFolder'),
            (Get-CampaignFunctionText 'Retain-BenchmarkLogSnapshot'),
            (Get-CampaignFunctionText 'Publish-CanonicalBenchmarkLog'),
            (Get-CampaignFunctionText 'Complete-BenchmarkCleanup'),
            (Get-CampaignFunctionText 'Invoke-Benchmark'),
            @"
`$RuntimeDirectory = '$($rtResume -replace "'", "''")'
`$FlightOnly = `$true
`$ShadersEnabled = `$false
`$TrialsPerCondition = 1
`$profilePrefix = 'campaign'
`$manifestSetupCommands = @()
`$script:actions = [System.Collections.Generic.List[string]]::new()
`$script:stopped = `$false
`$script:clientOpen = `$true
`$script:launchWritesLog = `$false
`$script:failOnCleanupPendingSave = `$false
`$script:lastPersistedJson = ''
`$script:runNumber = 0
`$script:obsCounter = 0
function Open-McLock([string]`$Path) {
    `$share = [System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete
    `$fs = [System.IO.File]::Open(`$Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, `$share)
    `$fs.Lock(0, [long]::MaxValue)
    return `$fs
}
function Close-McLock(`$Fs) { if (`$null -ne `$Fs) { try { `$Fs.Unlock(0, [long]::MaxValue) } catch { }; `$Fs.Dispose() } }
function Save-CampaignState(`$S) {
    if (`$script:failOnCleanupPendingSave -and `$S['instances']['pack-a']['benchmark'] -eq 'cleanup_pending') {
        throw 'INJECTED_CRASH_AT_CLEANUP_PENDING_SAVE'
    }
    `$script:lastPersistedJson = (`$S | ConvertTo-Json -Depth 15)
}
function Write-CampaignEvent([string]`$t, [string]`$m, `$d = `$null) { [void]`$script:actions.Add("event:`$t") }
function Get-MinecraftProcess { if (`$script:clientOpen) { return [pscustomobject]@{ Id = 1234 } } else { return `$null } }
function Get-ForegroundProcessId { return 1234 }
function Set-MinecraftForeground(`$Inst, [switch]`$AllowCorrection) { return `$false }
function Save-ObservationEvidence(`$Inst, [string]`$Name) {
    `$script:obsCounter++
    return [pscustomobject]@{ image = [pscustomobject]@{ sceneSha256 = "scene-`$(`$script:obsCounter)" } }
}
function Start-Instance(`$Inst) {
    `$script:clientOpen = `$true
    [void]`$script:actions.Add('start-instance')
    if (`$script:launchWritesLog) {
        Set-Content -LiteralPath (Join-Path `$Inst.gameRoot 'logs\latest.log') -Value 'RECOVERY SESSION LOG' -Encoding ascii
    }
}
function Wait-Bridge(`$Inst, [int]`$Sec) { return [pscustomobject]@{ address = "127.0.0.1:`$(`$Inst.port)"; armed = `$true; multiplayerConnected = `$false } }
function Enter-OnlyWorld(`$Inst) { [void]`$script:actions.Add('enter-world') }
function Invoke-CmaAction(`$Inst, [string]`$Action, `$ActionArgs, [int]`$Ticks, [int]`$Timeout, [switch]`$MaintainFocus) {
    if (`$Action -eq 'render.status') {
        return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{
            shaders = [pscustomobject]@{ available = `$false; enabled = `$false }
            distantHorizons = [pscustomobject]@{ available = `$false; renderingEnabled = `$false }
        } }
    }
    if (`$Action -eq 'benchmark.status') {
        return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{ native = `$true; apiVersion = 3 } }
    }
    if (`$Action -eq 'benchmark.run') {
        if (`$script:runNumber -eq 0) { throw 'benchmark.run must NOT rerun during cleanup_pending resume' }
        `$resFile = Join-Path '$($tempRoot -replace "'", "''")' ("src-result-" + `$script:runNumber + ".json")
        Set-Content -LiteralPath `$resFile -Encoding utf8NoBOM -Value (@{
            trials = @(@{
                completedRoute = `$true
                frameIntervals = @{ frames = 100 }
                clientCpu = @{ frames = 100 }
                startContext = @{ dimension = 'minecraft:overworld' }
                endContext = @{ dimension = 'minecraft:overworld' }
            })
            metadata = @{
                vsync = `$false; framerateLimit = 260; renderDistance = 32; windowActive = `$true
                shader = @{ shaderPack = '(off)' }
            }
        } | ConvertTo-Json -Depth 10)
        return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{ lastResultPath = `$resFile } }
    }
    [void]`$script:actions.Add("`$Action=" + (`$ActionArgs | ConvertTo-Json -Compress))
    return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{} }
}
function Stop-Instance(`$Inst) { `$script:stopped = `$true; `$script:clientOpen = `$false; [void]`$script:actions.Add('stop-instance') }

`$inst = [ordered]@{ key = 'pack-a'; name = 'Pack A'; port = 47621; gameRoot = '$($cleanupGameRoot -replace "'", "''")'; worldDirectory = 'BenchWorld'; spawn = @(0, 64, 0); setupCommands = @() }
`$targetLock = Join-Path `$inst.gameRoot 'saves\BenchWorld\session.lock'
`$wrongLock = Join-Path `$inst.gameRoot 'saves\OtherWorld\session.lock'
`$canonicalLogFile = Join-Path '$($retainedResDir -replace "'", "''")' 'latest.log'
`$attemptALog = Join-Path '$($retainedResDir -replace "'", "''")' 'latest-attempt-a.log'

# Case A: Full cleanup_pending with matching active save completes cleanly and publishes original benchmark log
`$hBench = Open-McLock `$targetLock
try {
    `$stA = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = 'attempt-a'
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = 'attempt-a'
                    restoreDistantHorizons = `$true
                    restoreShaders = `$true
                    initialShadersEnabled = `$true
                    logRetained = `$false
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    Invoke-Benchmark -Instance `$inst -State `$stA
    if (`$stA['instances']['pack-a']['benchmark'] -ne 'complete') { throw 'Case A: cleanup_pending must transition to complete' }
    if (`$stA['instances']['pack-a'].Contains('pendingCleanup')) { throw 'Case A: pendingCleanup must be cleared' }
    if (-not `$script:stopped) { throw 'Case A: Stop-Instance must run' }
    if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'ORIGINAL BENCHMARK LOG') { throw 'Case A: canonical benchmark log not published' }
    if ((Get-Content -LiteralPath `$attemptALog -Raw).Trim() -ne 'ORIGINAL BENCHMARK LOG') { throw 'Case A: attempt benchmark log not retained' }
    if (`$script:actions -notcontains 'dh.set={"enabled":true}' -or `$script:actions -notcontains 'shader.set={"enabled":true}') {
        throw "Case A: Expected DH and shader restores; got: `$(`$script:actions -join ', ')"
    }
} finally {
    Close-McLock `$hBench
}

# Case B: Both restore flags FALSE, live client on expected port, WRONG save locked -> MUST NOT stop and MUST stay cleanup_pending
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$true
`$hWrong = Open-McLock `$wrongLock
try {
    `$stB = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = 'attempt-a'
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = 'attempt-a'
                    restoreDistantHorizons = `$false
                    restoreShaders = `$false
                    initialShadersEnabled = `$false
                    logRetained = `$true
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    `$wrongStopBlocked = `$false
    try { Invoke-Benchmark -Instance `$inst -State `$stB } catch { if (`$_.Exception.Message -match 'OtherWorld') { `$wrongStopBlocked = `$true } else { throw } }
    if (-not `$wrongStopBlocked) { throw 'Case B: wrong active save must block Stop-Instance when restore flags are false' }
    if (`$script:stopped) { throw 'Case B: Stop-Instance must NOT be called for a different active save' }
    if (`$stB['instances']['pack-a']['benchmark'] -ne 'cleanup_pending') { throw 'Case B: benchmark must remain cleanup_pending on mismatch' }
} finally {
    Close-McLock `$hWrong
}

# Case C: Interruption after logRetained=true & client stopped (with restoreShaders=true triggering recovery launch that overwrites gameRoot/logs/latest.log)
#         -> retained benchmark log MUST remain ORIGINAL BENCHMARK LOG!
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$false; `$script:launchWritesLog = `$true
Set-Content -LiteralPath `$attemptALog -Value 'ORIGINAL BENCHMARK LOG' -Encoding ascii
`$hBench2 = Open-McLock `$targetLock
try {
    `$stC = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = 'attempt-a'
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = 'attempt-a'
                    restoreDistantHorizons = `$false
                    restoreShaders = `$true
                    initialShadersEnabled = `$true
                    logRetained = `$true
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    Invoke-Benchmark -Instance `$inst -State `$stC
    if (`$stC['instances']['pack-a']['benchmark'] -ne 'complete') { throw 'Case C: recovery cleanup must finish complete' }
    if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'ORIGINAL BENCHMARK LOG') {
        throw "Case C: recovery relaunch overwrote retained benchmark log with: `$(Get-Content -LiteralPath `$canonicalLogFile -Raw)"
    }
} finally {
    Close-McLock `$hBench2
}

# Case D: Interruption between Stop-Instance and final save (logRetained=true, restore flags false, client already closed, later session overwrote gameRoot latest.log)
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$false; `$script:launchWritesLog = `$false
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'LATER UNRELATED SESSION LOG' -Encoding ascii
`$stD = [ordered]@{
    instances = [ordered]@{
        'pack-a' = [ordered]@{
            benchmark = 'cleanup_pending'
            benchmarkAttemptId = 'attempt-a'
            benchmarkResult = '$($retainedResFile -replace "'", "''")'
            focusCorrections = 0
            pendingCleanup = [ordered]@{
                attemptId = 'attempt-a'
                restoreDistantHorizons = `$false
                restoreShaders = `$false
                initialShadersEnabled = `$false
                logRetained = `$true
                resultDirectory = '$($retainedResDir -replace "'", "''")'
                sourceResult = 'src.json'
                comparison = `$null
                measuredShaderPack = '(off)'
            }
        }
    }
}
Invoke-Benchmark -Instance `$inst -State `$stD
if (`$stD['instances']['pack-a']['benchmark'] -ne 'complete') { throw 'Case D: post-stop retry must finish complete' }
if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'ORIGINAL BENCHMARK LOG') {
    throw 'Case D: post-stop retry overwrote retained benchmark log'
}
if (`$script:actions -contains 'start-instance') { throw 'Case D: post-stop retry with restore flags false must not relaunch client' }

# Case E: Interruption AFTER atomic copy of attempt snapshot, BEFORE logRetained=true was persisted, and later session replaced source log
#         -> retry MUST recognize already-published non-empty attempt snapshot without overwriting it!
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$false; `$script:launchWritesLog = `$false
Set-Content -LiteralPath `$attemptALog -Value 'ORIGINAL BENCHMARK LOG' -Encoding ascii
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'LATER SESSION LOG THAT MUST NOT OVERWRITE' -Encoding ascii
`$stE = [ordered]@{
    instances = [ordered]@{
        'pack-a' = [ordered]@{
            benchmark = 'cleanup_pending'
            benchmarkAttemptId = 'attempt-a'
            benchmarkResult = '$($retainedResFile -replace "'", "''")'
            focusCorrections = 0
            pendingCleanup = [ordered]@{
                attemptId = 'attempt-a'
                restoreDistantHorizons = `$false
                restoreShaders = `$false
                initialShadersEnabled = `$false
                logRetained = `$false
                resultDirectory = '$($retainedResDir -replace "'", "''")'
                sourceResult = 'src.json'
                comparison = `$null
                measuredShaderPack = '(off)'
            }
        }
    }
}
Invoke-Benchmark -Instance `$inst -State `$stE
if (`$stE['instances']['pack-a']['benchmark'] -ne 'complete') { throw 'Case E: interrupted-flag retry must finish complete' }
if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'ORIGINAL BENCHMARK LOG') {
    throw 'Case E: retry overwrote already-published benchmark log when logRetained was false'
}

# Case F: Snapshot missing for attempt-f + wrong save open on expected port with logRetained=false -> MUST refuse BEFORE copying any bytes
`$attemptFLog = Join-Path '$($retainedResDir -replace "'", "''")' 'latest-attempt-f.log'
Remove-Item -LiteralPath `$attemptFLog -Force -ErrorAction SilentlyContinue
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'WRONG SAVE SESSION LOG' -Encoding ascii
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$true
`$hWrongF = Open-McLock `$wrongLock
try {
    `$stF = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = 'attempt-f'
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = 'attempt-f'
                    restoreDistantHorizons = `$false
                    restoreShaders = `$false
                    initialShadersEnabled = `$false
                    logRetained = `$false
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    `$caseFRejected = `$false
    try { Invoke-Benchmark -Instance `$inst -State `$stF } catch { if (`$_.Exception.Message -match 'OtherWorld') { `$caseFRejected = `$true } else { throw } }
    if (-not `$caseFRejected) { throw 'Case F: wrong save must be rejected before log copy' }
    if (Test-Path -LiteralPath `$attemptFLog) { throw 'Case F: wrong save log must NOT be copied to attempt log' }
    if (`$stF['instances']['pack-a']['pendingCleanup']['logRetained']) { throw 'Case F: logRetained must stay false' }
    if (`$script:stopped) { throw 'Case F: Stop-Instance must NOT run' }
    if (`$stF['instances']['pack-a']['benchmark'] -ne 'cleanup_pending') { throw 'Case F: benchmark must remain cleanup_pending' }
} finally {
    Close-McLock `$hWrongF
}

# Case G: Snapshot missing for attempt-g + empty (0-byte) source log on verified live client -> MUST reject and stay cleanup_pending
`$attemptGLog = Join-Path '$($retainedResDir -replace "'", "''")' 'latest-attempt-g.log'
Remove-Item -LiteralPath `$attemptGLog -Force -ErrorAction SilentlyContinue
[System.IO.File]::WriteAllBytes((Join-Path `$inst.gameRoot 'logs\latest.log'), [byte[]]@())
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$true
`$hBenchG = Open-McLock `$targetLock
try {
    `$stG = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = 'attempt-g'
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = 'attempt-g'
                    restoreDistantHorizons = `$false
                    restoreShaders = `$false
                    initialShadersEnabled = `$false
                    logRetained = `$false
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    `$caseGRejected = `$false
    try { Invoke-Benchmark -Instance `$inst -State `$stG } catch { if (`$_.Exception.Message -match 'empty|zero-byte') { `$caseGRejected = `$true } else { throw } }
    if (-not `$caseGRejected) { throw 'Case G: empty source latest.log must be rejected' }
    if (Test-Path -LiteralPath `$attemptGLog) { throw 'Case G: zero-byte log must NOT be published to attempt log' }
    if (`$stG['instances']['pack-a']['pendingCleanup']['logRetained']) { throw 'Case G: logRetained must stay false for empty source log' }
    if (`$stG['instances']['pack-a']['benchmark'] -ne 'cleanup_pending') { throw 'Case G: benchmark must remain cleanup_pending' }
} finally {
    Close-McLock `$hBenchG
}

# Case H: Snapshot missing for attempt-h + closed client (unverifiable source session) -> MUST leave cleanup_pending without copying
`$attemptHLog = Join-Path '$($retainedResDir -replace "'", "''")' 'latest-attempt-h.log'
Remove-Item -LiteralPath `$attemptHLog -Force -ErrorAction SilentlyContinue
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'UNVERIFIED CLOSED CLIENT LOG' -Encoding ascii
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$false
`$stH = [ordered]@{
    instances = [ordered]@{
        'pack-a' = [ordered]@{
            benchmark = 'cleanup_pending'
            benchmarkAttemptId = 'attempt-h'
            benchmarkResult = '$($retainedResFile -replace "'", "''")'
            focusCorrections = 0
            pendingCleanup = [ordered]@{
                attemptId = 'attempt-h'
                restoreDistantHorizons = `$false
                restoreShaders = `$false
                initialShadersEnabled = `$false
                logRetained = `$false
                resultDirectory = '$($retainedResDir -replace "'", "''")'
                sourceResult = 'src.json'
                comparison = `$null
                measuredShaderPack = '(off)'
            }
        }
    }
}
`$caseHRejected = `$false
try { Invoke-Benchmark -Instance `$inst -State `$stH } catch { if (`$_.Exception.Message -match 'cannot verify source session') { `$caseHRejected = `$true } else { throw } }
if (-not `$caseHRejected) { throw 'Case H: missing snapshot with closed client must be rejected' }
if (Test-Path -LiteralPath `$attemptHLog) { throw 'Case H: unverified closed-client log must NOT be copied' }
if (`$stH['instances']['pack-a']['benchmark'] -ne 'cleanup_pending') { throw 'Case H: benchmark must remain cleanup_pending' }

# Case I (Round 6): Interruption AFTER Attempt 1 publishes its attempt log and BEFORE cleanup_pending is persisted.
#                   Resume starts from persisted 'running' state with a fresh Attempt 2 (SESSION 2 LOG + src-result-2.json).
#                   Attempt 2 MUST pair src-result-2.json with SESSION 2 LOG and MUST NOT inherit Attempt 1's log!
Remove-Item -LiteralPath `$canonicalLogFile -Force -ErrorAction SilentlyContinue
`$script:actions.Clear(); `$script:stopped = `$false; `$script:clientOpen = `$true; `$script:launchWritesLog = `$false
`$script:runNumber = 1; `$script:failOnCleanupPendingSave = `$true; `$script:lastPersistedJson = ''
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'SESSION 1 LOG' -Encoding ascii
`$hBenchI1 = Open-McLock `$targetLock
try {
    `$stI1 = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'pending'
                benchmarkResult = ''
                focusCorrections = 0
            }
        }
    }
    `$crashedAtCleanupSave = `$false
    try { Invoke-Benchmark -Instance `$inst -State `$stI1 } catch { if (`$_.Exception.Message -match 'INJECTED_CRASH_AT_CLEANUP_PENDING_SAVE') { `$crashedAtCleanupSave = `$true } else { throw } }
    if (-not `$crashedAtCleanupSave) { throw 'Case I: expected injected crash at cleanup_pending save' }
} finally {
    Close-McLock `$hBenchI1
}
`$persistedAfterCrash = `$script:lastPersistedJson | ConvertFrom-Json -AsHashtable
if (`$persistedAfterCrash['instances']['pack-a']['benchmark'] -ne 'running') { throw 'Case I: last persisted state after crash must be running' }
`$attempt1Id = [string]`$persistedAfterCrash['instances']['pack-a']['benchmarkAttemptId']
`$attempt1LogPath = Join-Path '$($retainedResDir -replace "'", "''")' "latest-`$attempt1Id.log"
if (-not (Test-Path -LiteralPath `$attempt1LogPath -PathType Leaf) -or (Get-Content -LiteralPath `$attempt1LogPath -Raw).Trim() -ne 'SESSION 1 LOG') {
    throw 'Case I: Attempt 1 snapshot should have been published before injected crash'
}

# Resume Attempt 2 from the persisted 'running' state with Session 2's log
`$script:clientOpen = `$true; `$script:runNumber = 2; `$script:failOnCleanupPendingSave = `$false; `$script:stopped = `$false
Set-Content -LiteralPath (Join-Path `$inst.gameRoot 'logs\latest.log') -Value 'SESSION 2 LOG' -Encoding ascii
`$hBenchI2 = Open-McLock `$targetLock
try {
    Invoke-Benchmark -Instance `$inst -State `$persistedAfterCrash
} finally {
    Close-McLock `$hBenchI2
}
`$finalTarget = `$persistedAfterCrash['instances']['pack-a']
if (`$finalTarget['benchmark'] -ne 'complete') { throw 'Case I: Attempt 2 resume must finish complete' }
`$attempt2Id = [string]`$finalTarget['benchmarkAttemptId']
if (-not `$attempt2Id -or `$attempt2Id -eq `$attempt1Id) { throw 'Case I: Attempt 2 must allocate a new attemptId distinct from Attempt 1' }
if (`$finalTarget['benchmarkResult'] -notlike '*src-result-2.json') { throw "Case I: expected src-result-2.json, got `$(`$finalTarget['benchmarkResult'])" }
if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'SESSION 2 LOG') {
    throw "Case I: Attempt 2 mixed Attempt 1 log into canonical latest.log (got: `$(Get-Content -LiteralPath `$canonicalLogFile -Raw))"
}
`$attempt2LogPath = Join-Path '$($retainedResDir -replace "'", "''")' "latest-`$attempt2Id.log"
if ((Get-Content -LiteralPath `$attempt2LogPath -Raw).Trim() -ne 'SESSION 2 LOG') {
    throw 'Case I: Attempt 2 attempt-scoped log does not contain SESSION 2 LOG'
}

# Case J (Round 7 & Round 8): Direct Complete-BenchmarkCleanup rejects conflicting OR whitespace-padded attempt IDs identically to preflight
Set-Content -LiteralPath `$canonicalLogFile -Value 'UNMODIFIED CANONICAL' -Encoding ascii
Set-Content -LiteralPath `$attemptALog -Value 'ATTEMPT A LOG' -Encoding ascii
foreach (`$pair in @(
    @{ label = 'mismatch'; target = 'attempt-two'; pending = 'attempt-a'; pattern = 'mismatched benchmarkAttemptId' },
    @{ label = 'trailing-space-pending'; target = 'attempt-a'; pending = 'attempt-a '; pattern = 'filename-safe' },
    @{ label = 'leading-space-target'; target = ' attempt-a'; pending = 'attempt-a'; pattern = 'filename-safe' },
    @{ label = 'trailing-lf-both'; target = "attempt-a``n"; pending = "attempt-a``n"; pattern = 'filename-safe' }
)) {
    `$stJ = [ordered]@{
        instances = [ordered]@{
            'pack-a' = [ordered]@{
                benchmark = 'cleanup_pending'
                benchmarkAttemptId = `$pair.target
                benchmarkResult = '$($retainedResFile -replace "'", "''")'
                focusCorrections = 0
                pendingCleanup = [ordered]@{
                    attemptId = `$pair.pending
                    restoreDistantHorizons = `$false
                    restoreShaders = `$false
                    initialShadersEnabled = `$false
                    logRetained = `$true
                    resultDirectory = '$($retainedResDir -replace "'", "''")'
                    sourceResult = 'src.json'
                    comparison = `$null
                    measuredShaderPack = '(off)'
                }
            }
        }
    }
    `$caseJRejected = `$false
    try { Invoke-Benchmark -Instance `$inst -State `$stJ } catch { if (`$_.Exception.Message -match `$pair.pattern) { `$caseJRejected = `$true } else { throw } }
    if (-not `$caseJRejected) { throw "Case J (`$(`$pair.label)): invalid attemptId pair must be rejected before acting" }
    if (`$stJ['instances']['pack-a']['benchmark'] -ne 'cleanup_pending') { throw "Case J (`$(`$pair.label)): state must remain cleanup_pending" }
    if ((Get-Content -LiteralPath `$canonicalLogFile -Raw).Trim() -ne 'UNMODIFIED CANONICAL') { throw "Case J (`$(`$pair.label)): canonical log must remain untouched" }
}

# Case K (Round 7): Publish-CanonicalBenchmarkLog atomically replaces an ALREADY-EXISTING canonical latest.log with zero .tmp leftovers
Set-Content -LiteralPath `$canonicalLogFile -Value 'OLD CANONICAL LOG' -Encoding ascii
`$attemptKLog = Join-Path '$($retainedResDir -replace "'", "''")' 'latest-attempt-k.log'
Set-Content -LiteralPath `$attemptKLog -Value 'NEW ATTEMPT K LOG' -Encoding ascii
`$publishedPath = Publish-CanonicalBenchmarkLog -ResultDirectory '$($retainedResDir -replace "'", "''")' -AttemptLogPath `$attemptKLog
if ((Get-Content -LiteralPath `$publishedPath -Raw).Trim() -ne 'NEW ATTEMPT K LOG') { throw 'Case K: existing canonical latest.log was not replaced with attempt K log' }
`$leftoverTmps = @(Get-ChildItem -LiteralPath '$($retainedResDir -replace "'", "''")' -File -Filter '*.tmp')
if (`$leftoverTmps.Count -ne 0) { throw "Case K: leftover .tmp files found after atomic replace: `$(`$leftoverTmps.Name -join ', ')" }

Write-Output 'CLEANUP_RESUME_OK'
"@
        ) -join "`n")
        $cleanupRes = Invoke-PwshScript -ScriptPath $cleanupProbeFile -Arguments @()
        Assert-True ($cleanupRes.ExitCode -eq 0 -and $cleanupRes.StdOut -match 'CLEANUP_RESUME_OK') "cleanup_pending resume test failed: $($cleanupRes.Output)"

        # 2f. World selection uses exact folderId (not display name), distinguishes genuine Win32 byte-range
        #     locks from shared readers / disappearing files / indeterminate handles, and rejects wrong worlds.
        $preGenText = Get-CampaignFunctionText 'Invoke-PreGeneration'
        Assert-True ($preGenText -match '(?s)\}\s*Enter-OnlyWorld \$Instance') 'Invoke-PreGeneration must run Enter-OnlyWorld even when reusing an open client'

        $worldGameRoot = Join-Path $tempRoot 'world-verify-game'
        $saveTarget = Join-Path $worldGameRoot 'saves\bench_folder'
        $saveDecoy = Join-Path $worldGameRoot 'saves\other_folder'
        New-Item -ItemType Directory -Path $saveTarget, $saveDecoy -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $saveTarget 'level.dat') -Value 'target' -Encoding ascii
        Set-Content -LiteralPath (Join-Path $saveTarget 'session.lock') -Value 'lock' -Encoding ascii
        Set-Content -LiteralPath (Join-Path $saveDecoy 'level.dat') -Value 'decoy' -Encoding ascii
        Set-Content -LiteralPath (Join-Path $saveDecoy 'session.lock') -Value 'lock' -Encoding ascii

        $worldProbeFile = Join-Path $tempRoot 'world-verify-probe.ps1'
        Set-Content -LiteralPath $worldProbeFile -Encoding utf8NoBOM -Value (@(
            (Get-CampaignFunctionText 'Test-SaveSessionLock'),
            (Get-CampaignFunctionText 'Get-ActiveSaveFolderProbe'),
            (Get-CampaignFunctionText 'Assert-ActiveWorldFolder'),
            (Get-CampaignFunctionText 'Enter-OnlyWorld'),
            @"
`$script:openArgs = `$null
`$script:lockHolder = `$null
`$script:mode = ''
function Open-MinecraftStyleLock([string]`$Path) {
    `$share = [System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete
    `$fs = [System.IO.File]::Open(`$Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, `$share)
    `$fs.Lock(0, [long]::MaxValue)
    return `$fs
}
function Close-MinecraftStyleLock(`$Fs) {
    if (`$null -ne `$Fs) {
        try { `$Fs.Unlock(0, [long]::MaxValue) } catch { }
        `$Fs.Dispose()
    }
}
function Write-CampaignEvent([string]`$t, [string]`$m, `$d = `$null) { }
function Set-MinecraftForeground(`$Instance, [switch]`$AllowCorrection) { `$true }
function Click-WidgetText(`$Instance, `$Observation, [string]`$Text) { @{} }
function Invoke-Bridge(`$Instance, [string]`$Method, [string]`$Path) {
    if (`$Path -eq '/v1/status') { return [pscustomobject]@{ armed = `$true; multiplayerConnected = `$false } }
    if (`$Path -eq '/v1/observations/latest') { return [pscustomobject]@{ observation = [pscustomobject]@{ player = [pscustomobject]@{ present = `$true; dimension = 'minecraft:overworld' } } } }
    throw "Unexpected bridge path `$Path"
}
function Get-Observation(`$Instance, [string]`$Reason) {
    if (`$script:mode -eq 'fresh') {
        if (`$Reason -eq 'campaign-world-entry') { return [pscustomobject]@{ player = [pscustomobject]@{ present = `$false }; screen = [pscustomobject]@{ className = 'TitleScreen' } } }
        return [pscustomobject]@{ player = [pscustomobject]@{ present = `$false }; screen = [pscustomobject]@{ className = 'SelectWorldScreen' } }
    }
    return [pscustomobject]@{ player = [pscustomobject]@{ present = `$true; dimension = 'minecraft:overworld' } }
}
function Invoke-CmaAction(`$Instance, [string]`$Action, `$Arguments, [int]`$Ticks, [int]`$Timeout) {
    if (`$Action -eq 'screen.open_world') {
        `$script:openArgs = `$Arguments
        `$lockPath = Join-Path `$Instance.gameRoot ("saves\" + `$Arguments.folderId + "\session.lock")
        `$script:lockHolder = Open-MinecraftStyleLock `$lockPath
        return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{ name = 'Renamed Display Name'; folderId = `$Arguments.folderId } }
    }
    return [pscustomobject]@{ status = 'SUCCEEDED'; data = [pscustomobject]@{} }
}
`$inst = [ordered]@{ key = 'pack-a'; name = 'Pack A'; gameRoot = '$($worldGameRoot -replace "'", "''")'; worldDirectory = 'bench_folder' }
`$targetLock = Join-Path `$inst.gameRoot 'saves\bench_folder\session.lock'
`$decoyLock = Join-Path `$inst.gameRoot 'saves\other_folder\session.lock'

# Case 1: Fresh entry uses exact folderId (not display name) and succeeds with genuine byte-range lock
`$script:mode = 'fresh'
try {
    Enter-OnlyWorld `$inst
    if (`$null -eq `$script:openArgs -or `$script:openArgs.Contains('name') -or `$script:openArgs['folderId'] -ne 'bench_folder') {
        throw "screen.open_world must send folderId='bench_folder' without name"
    }
} finally {
    Close-MinecraftStyleLock `$script:lockHolder; `$script:lockHolder = `$null
}

# Case 2: Already-open correct save with shared reader on inactive decoy save still uniquely succeeds
`$script:mode = 'already-open'
`$hCorrect = Open-MinecraftStyleLock `$targetLock
`$hDecoyReader = [System.IO.File]::Open(`$decoyLock, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
try {
    Enter-OnlyWorld `$inst
} finally {
    `$hDecoyReader.Dispose()
    Close-MinecraftStyleLock `$hCorrect
}

# Case 3: Ordinary shared reader on expected save (NO byte-range lock) MUST be rejected
`$hSharedOnly = [System.IO.File]::Open(`$targetLock, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
`$sharedRejected = `$false
try {
    try { Enter-OnlyWorld `$inst } catch { if (`$_.Exception.Message -match 'Cannot uniquely identify') { `$sharedRejected = `$true } else { throw } }
} finally {
    `$hSharedOnly.Dispose()
}
if (-not `$sharedRejected) { throw 'Ordinary shared reader must NOT be mistaken for a Minecraft world lock' }

# Case 4: Disappearing session.lock returns missing (never locked) and fails active-save verification
if ((Test-SaveSessionLock -LockPath (Join-Path `$inst.gameRoot 'saves\bench_folder\disappeared.lock')) -ne 'missing') {
    throw 'Disappeared lock file must report missing, never locked'
}
`$savedBytes = [System.IO.File]::ReadAllBytes(`$targetLock)
Remove-Item -LiteralPath `$targetLock
`$missingRejected = `$false
try {
    try { Enter-OnlyWorld `$inst } catch { if (`$_.Exception.Message -match 'Cannot uniquely identify') { `$missingRejected = `$true } else { throw } }
} finally {
    [System.IO.File]::WriteAllBytes(`$targetLock, `$savedBytes)
}
if (-not `$missingRejected) { throw 'Missing session.lock must NOT pass active-save verification' }

# Case 5: Non-lock exclusive handle (FileShare.None -> ERROR_SHARING_VIOLATION) reports indeterminate and stops
`$hExcl = [System.IO.File]::Open(`$targetLock, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
`$indetRejected = `$false
try {
    if ((Test-SaveSessionLock -LockPath `$targetLock) -ne 'indeterminate') { throw 'FileShare.None handle must report indeterminate' }
    try { Enter-OnlyWorld `$inst } catch { if (`$_.Exception.Message -match 'indeterminate') { `$indetRejected = `$true } else { throw } }
} finally {
    `$hExcl.Dispose()
}
if (-not `$indetRejected) { throw 'Indeterminate lock probe must refuse to continue' }

# Case 6: Already-open WRONG save (decoy folder genuinely byte-range locked) MUST be rejected
`$hWrong = Open-MinecraftStyleLock `$decoyLock
`$wrongRejected = `$false
try {
    try { Enter-OnlyWorld `$inst } catch { if (`$_.Exception.Message -match 'other_folder') { `$wrongRejected = `$true } else { throw } }
} finally {
    Close-MinecraftStyleLock `$hWrong
}
if (-not `$wrongRejected) { throw 'Already-open wrong save must be rejected' }

# Case 7: Already-open with NO locked save MUST be rejected
`$unidentRejected = `$false
try { Enter-OnlyWorld `$inst } catch { if (`$_.Exception.Message -match 'Cannot uniquely identify') { `$unidentRejected = `$true } else { throw } }
if (-not `$unidentRejected) { throw 'Unidentifiable active save must be rejected' }

Write-Output 'WORLD_VERIFY_OK'
"@
        ) -join "`n")
        $worldRes = Invoke-PwshScript -ScriptPath $worldProbeFile -Arguments @()
        Assert-True ($worldRes.ExitCode -eq 0 -and $worldRes.StdOut -match 'WORLD_VERIFY_OK') "World folderId / active-save verification failed: $($worldRes.Output)"
    }

    # ------------------------------------------------------------------
    # 3. Package update discovery from base sequence 28 -> current sequence
    # ------------------------------------------------------------------
    $currentManifest = Get-CmaPackageManifest -RepositoryRoot $root
    Assert-True ([int]$currentManifest.sequence -gt 28) "Current package sequence must advance beyond base sequence 28 (found $($currentManifest.sequence))"
    $baseManifest = [pscustomobject]@{ sequence = 28; packageVersion = '0.18.3-dev+skill.28' }
    $discoveredStatus = if ([int]$currentManifest.sequence -gt [int]$baseManifest.sequence) { 'update_available' } else { 'current' }
    Assert-True ($discoveredStatus -eq 'update_available') 'Base sequence 28 client must discover update_available'
    $feedPath = Join-Path $root ([string]$currentManifest.feedPath)
    $newFeed = @(Get-CmaFeedEntries -Path $feedPath -AfterSequence 28)
    Assert-True ($newFeed.Count -ge 1 -and [int]$newFeed[-1].sequence -eq [int]$currentManifest.sequence) 'Feed must publish a new entry beyond sequence 28 matching manifest sequence'

    [ordered]@{ valid = $true; checks = $script:checks } | ConvertTo-Json -Compress
} finally {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
}
