[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# cma-native-plan.ps1 commands (chunking, line numbers, 429 back-off, exit codes) and -InstanceName resolution for
# cma-native-plan.ps1 and cma-cli.ps1, against an in-process fake bridge (HttpListener in a runspace). No Minecraft
# client, Prism or live bridge is involved; the instance fixture lives under a private shadow-workspace temp folder.
$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$planScript = Join-Path $repository 'scripts/cma-native-plan.ps1'
$cliScript = Join-Path $repository 'scripts/cma-cli.ps1'
. (Join-Path $repository 'scripts/agent/AgentLog.Common.ps1')
$powerShell = (Get-Process -Id $PID).Path
$token = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\native-plan-commands-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$saved = @{}
foreach ($name in 'CMA_CODEX_WORKSPACES_ROOT', 'CMA_RUNTIME_ROOT', 'CMA_BASE_URL', 'CMA_TOKEN_FILE', 'CMA_GAME_PROCESS_PATTERN') {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
}
$script:checks = 0
function Assert-Native([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
    $script:checks++
}

$serverBlock = {
    param($State)
    $listener = [System.Net.HttpListener]::new()
    $listener.Prefixes.Add("http://127.0.0.1:$($State.port)/")
    $listener.Start()
    $State.listener = $listener
    $State.ready = $true
    function Send($context, [int]$status, $value, [hashtable]$headers = @{}) {
        $bytes = [Text.Encoding]::UTF8.GetBytes(($value | ConvertTo-Json -Depth 20 -Compress))
        $context.Response.StatusCode = $status
        $context.Response.ContentType = 'application/json'
        foreach ($entry in $headers.GetEnumerator()) { $context.Response.Headers[$entry.Key] = [string]$entry.Value }
        $context.Response.ContentLength64 = $bytes.Length
        $context.Response.OutputStream.Write($bytes, 0, $bytes.Length)
        $context.Response.Close()
    }
    while ($listener.IsListening) {
        try { $context = $listener.GetContext() } catch { break }
        try {
            $request = $context.Request
            $path = $request.Url.AbsolutePath
            $query = [Web.HttpUtility]::ParseQueryString($request.Url.Query)
            if ($request.Headers['Authorization'] -ne "Bearer $($State.token)") {
                Send $context 401 @{ error = 'unauthorized' }; continue
            }
            $State.seenAuth++
            if ($request.HttpMethod -eq 'GET' -and $path -eq '/v1/status') {
                Send $context 200 @{ running = $true; armed = $true; maxEventWaitMillis = 25000; multiplayerConnected = $false; queueDepth = 0 }; continue
            }
            if ($request.HttpMethod -eq 'GET' -and $path -eq '/v1/health') {
                Send $context 200 @{ running = $true; protocolVersion = 1; status = 'ok' }; continue
            }
            if ($request.HttpMethod -eq 'GET' -and $path -eq '/v1/plans') {
                Send $context 200 @{ plans = @() }; continue
            }
            if ($request.HttpMethod -eq 'POST' -and $path -eq '/v1/plans') {
                $State.postAttempts++
                if ($State.reject429 -gt 0) {
                    $State.reject429--
                    $headers = @{}
                    if ($State.reject429 -eq 0 -and $State.retryAfterOnLast) { $headers['Retry-After'] = '1' }
                    Send $context 429 @{ error = 'rate limited' } $headers; continue
                }
                $reader = [IO.StreamReader]::new($request.InputStream, [Text.Encoding]::UTF8)
                $body = $reader.ReadToEnd() | ConvertFrom-Json
                $State.plans[$body.planId] = $body.plan
                $State.order.Add($body.planId)
                Send $context 200 @{ protocolVersion = 1; plan = @{ planId = $body.planId; status = 'RUNNING' } }; continue
            }
            if ($request.HttpMethod -eq 'GET' -and $path -match '^/v1/plans/([0-9a-f-]{36})(/events)?$') {
                $plan = $State.plans[$Matches[1]]
                $failing = @($plan.steps | Where-Object { $_.arguments.command -like "*$($State.failMarker)*" })
                if ($Matches[2]) {
                    $events = [System.Collections.Generic.List[object]]::new()
                    $sequence = 0
                    foreach ($step in $plan.steps) {
                        $sequence++
                        if ($step.arguments.command -like "*$($State.failMarker)*") {
                            $events.Add(@{ sequence = $sequence; type = 'step.failed'; data = @{ stepId = $step.id; reason = 'Unknown command' } })
                        } else {
                            $events.Add(@{ sequence = $sequence; type = 'step.succeeded'; data = @{ stepId = $step.id } })
                        }
                    }
                    $after = [long]$query['after']
                    $limit = [int]$query['limit']
                    $selected = @($events | Where-Object { $_.sequence -gt $after } | Select-Object -First $limit)
                    Send $context 200 @{ planId = $Matches[1]; oldestSequence = 1; latestSequence = $sequence; truncated = $false; events = $selected }
                } else {
                    Send $context 200 @{ plan = @{
                        planId = $Matches[1]; status = $(if ($failing.Count -gt 0) { 'FAILED' } else { 'SUCCEEDED' })
                        message = $(if ($failing.Count -gt 0) { 'One or more steps failed' } else { 'done' })
                    } }
                }
                continue
            }
            Send $context 404 @{ error = 'not found' }
        } catch {
            try { Send $context 500 @{ error = $_.Exception.Message } } catch { }
        }
    }
}

function Start-FakeBridge {
    $state = [hashtable]::Synchronized(@{
        port = Get-Random -Minimum 49152 -Maximum 60000; token = $token; ready = $false; listener = $null
        reject429 = 0; retryAfterOnLast = $false; failMarker = 'NOPE-NEVER'
        plans = [hashtable]::Synchronized(@{})
        order = [System.Collections.Generic.List[string]]::new()
        postAttempts = 0; seenAuth = 0
    })
    $pipeline = [powershell]::Create()
    $null = $pipeline.AddScript($serverBlock).AddArgument($state)
    $handle = $pipeline.BeginInvoke()
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    while (-not $state.ready -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 50 }
    if (-not $state.ready) { throw 'Fake bridge did not start.' }
    return [pscustomobject]@{ state = $state; pipeline = $pipeline; handle = $handle; url = "http://127.0.0.1:$($state.port)" }
}

function Stop-FakeBridge($Server) {
    try { $Server.state.listener.Stop(); $Server.state.listener.Close() } catch { }
    try { $Server.pipeline.Stop() } catch { }
    $Server.pipeline.Dispose()
}

function Reset-FakeBridge($Server) {
    $Server.state.plans.Clear(); $Server.state.order.Clear()
    $Server.state.postAttempts = 0; $Server.state.reject429 = 0; $Server.state.retryAfterOnLast = $false
    $Server.state.failMarker = 'NOPE-NEVER'; $Server.state.seenAuth = 0
}

function Invoke-Script {
    param([string]$Script, [string[]]$Arguments)
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $powerShell
    foreach ($argument in @('-NoLogo', '-NoProfile', '-NonInteractive', '-File', $Script) + $Arguments) { $info.ArgumentList.Add($argument) }
    $info.WorkingDirectory = $repository
    $info.UseShellExecute = $false; $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true; $info.RedirectStandardError = $true
    $process = [Diagnostics.Process]::Start($info)
    $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
    if (-not $process.WaitForExit(120000)) { $process.Kill(); throw "Timed out: $Script $($Arguments -join ' ')" }
    return [pscustomobject]@{ exit = $process.ExitCode; out = $out.GetAwaiter().GetResult(); err = $err.GetAwaiter().GetResult() }
}

$server = $null
try {
    $tokenPath = Join-Path $fixture 'token.txt'
    [IO.File]::WriteAllText($tokenPath, $token, [Text.UTF8Encoding]::new($false))
    $server = Start-FakeBridge
    $state = $server.state
    $connection = @('-BaseUrl', $server.url, '-TokenFile', $tokenPath)

    # --- chunking, line numbers, plan shape ---
    $commandFile = Join-Path $fixture 'cmds.txt'
    $lines = @('# scene setup', '', '/time set noon', 'weather clear', '   ', '  # another comment', '/fill 0 60 0 5 60 5 stone',
        '/setblock 1 61 1 minecraft:chest', "/summon zombie 2 61 2 {CustomName:'\""Z\""'}", '/tp @p 0 70 0', 'say done')
    [IO.File]::WriteAllLines($commandFile, $lines, [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-Chunk', '3', '-FeedbackTicks', '4'))
    Assert-Native ($run.exit -eq 0) "commands exit 0 (got $($run.exit)): $($run.err) $($run.out)"
    Assert-Native ($state.order.Count -eq 3) "7 commands at -Chunk 3 submit 3 plans (got $($state.order.Count))"
    $first = $state.plans[$state.order[0]]
    Assert-Native ($first.schemaVersion -eq 1 -and $first.name -eq 'cma-commands-1') 'plan header and name'
    Assert-Native ($first.defaults.timeoutTicks -eq 200 -and $first.defaults.maxAttempts -eq 1) 'plan defaults'
    Assert-Native (@($first.steps).Count -eq 3) 'first chunk has 3 steps'
    Assert-Native ((@($first.steps) | ForEach-Object { $_.id }) -join ',' -eq 'L3,L4,L7') 'step ids carry file line numbers (comments and blanks skipped)'
    Assert-Native ($first.steps[0].action -eq 'command' -and $first.steps[0].onFailure -eq 'continue') 'step is a command with onFailure=continue'
    Assert-Native ($first.steps[0].arguments.command -eq '/time set noon' -and $first.steps[0].arguments.feedbackTicks -eq 4) 'step arguments carry the command and -FeedbackTicks'
    $lastChunk = $state.plans[$state.order[2]]
    Assert-Native ((@($lastChunk.steps) | ForEach-Object { $_.id }) -join ',' -eq 'L11') 'last chunk holds the remaining line'
    Assert-Native ($run.out -match 'chunk 1/3 lines 3-7: 3 steps, 3 ok, 0 failed \[SUCCEEDED\]') 'text summary per chunk'
    Assert-Native ($run.out -match 'chunk 3/3') 'text summary reaches chunk 3/3'
    Assert-Native ($run.out -match 'total: 7 commands, 7 ok, 0 failed') 'text summary total'

    # --- byte budget splits oversized chunks ---
    Reset-FakeBridge $server
    $big = 'say ' + ('x' * 20000)
    [IO.File]::WriteAllLines($commandFile, @($big, $big, $big, $big, 'say tail'), [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-Chunk', '500'))
    Assert-Native ($run.exit -eq 0) "oversized file exit 0: $($run.err)"
    Assert-Native ($state.order.Count -eq 2) "5 x 20 KB-ish commands split by the 60000-byte budget into 2 plans (got $($state.order.Count))"
    Assert-Native (@($state.plans[$state.order[0]].steps).Count -eq 2) 'first byte-budget chunk holds 2 steps'

    # --- failures: line numbers, JSON, exit 1, stop mode ---
    Reset-FakeBridge $server
    $state.failMarker = 'BADCMD'
    [IO.File]::WriteAllLines($commandFile, @('say one', 'BADCMD two', 'say three', 'say four', 'BADCMD five', 'say six'), [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-Chunk', '3', '-Json'))
    Assert-Native ($run.exit -eq 1) "failed steps exit 1 (got $($run.exit))"
    $report = $run.out | ConvertFrom-Json
    Assert-Native ($report.ok -eq $false -and $report.failedSteps -eq 2 -and $report.okSteps -eq 4) 'JSON totals count failed and ok steps'
    Assert-Native ($report.chunks[0].failures[0].line -eq 2 -and $report.chunks[0].failures[0].command -eq 'BADCMD two') 'JSON failure names its file line and command'
    Assert-Native ($report.chunks[1].failures[0].line -eq 5) 'second chunk failure line 5'
    Assert-Native ($state.order.Count -eq 2) 'continue mode still submits every chunk'
    Reset-FakeBridge $server
    $state.failMarker = 'BADCMD'
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-Chunk', '3', '-OnFailure', 'stop'))
    Assert-Native ($run.exit -eq 1) 'stop mode exit 1'
    Assert-Native ($state.order.Count -eq 1) 'stop mode halts after the failing chunk'
    Assert-Native ($state.plans[$state.order[0]].steps[0].onFailure -eq 'stop') 'stop mode sets step onFailure=stop'
    Assert-Native ($run.out -match 'line 2: BADCMD two' -and $run.out -match 'chunk 2/2 .*not run') 'text output lists the failing line and the skipped chunk'

    # --- HTTP 429 back-off ---
    Reset-FakeBridge $server
    $state.reject429 = 2; $state.retryAfterOnLast = $true
    [IO.File]::WriteAllLines($commandFile, @('say a', 'say b'), [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-RateLimitDelaySeconds', '0.05'))
    Assert-Native ($run.exit -eq 0) "429 is retried, not failed (exit $($run.exit)): $($run.err) $($run.out)"
    Assert-Native ($state.postAttempts -eq 3 -and $state.order.Count -eq 1) "two 429s then one accepted POST (attempts $($state.postAttempts))"

    # --- exit 2: bad input and connection ---
    Reset-FakeBridge $server
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', (Join-Path $fixture 'missing.txt')))
    Assert-Native ($run.exit -eq 2) 'missing command file exits 2'
    [IO.File]::WriteAllLines($commandFile, @('# only comments', ''), [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile))
    Assert-Native ($run.exit -eq 2) 'a file with no commands exits 2'
    [IO.File]::WriteAllLines($commandFile, @('say a'), [Text.UTF8Encoding]::new($false))
    $run = Invoke-Script $planScript @('commands', '-BaseUrl', 'http://127.0.0.1:1', '-TokenFile', $tokenPath, '-File', $commandFile)
    Assert-Native ($run.exit -eq 2) 'unreachable bridge exits 2'
    $run = Invoke-Script $planScript (@('commands') + $connection + @('-File', $commandFile, '-InstanceName', 'No-Such-Instance-xyz'))
    Assert-Native ($run.exit -eq 0) 'an explicit -BaseUrl and -TokenFile pair skips instance resolution entirely'

    # --- -InstanceName resolution (runtime registry fixture, resolve cache seeded like a previous resolve) ---
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    $env:CMA_RUNTIME_ROOT = Join-Path $fixture 'runtime'
    # The registry fixtures name this test host as the game process.
    $env:CMA_GAME_PROCESS_PATTERN = '^(pwsh|powershell)$'
    Remove-Item Env:CMA_BASE_URL, Env:CMA_TOKEN_FILE -ErrorAction SilentlyContinue
    . (Join-Path $repository 'scripts/cma-runtime-paths.ps1')
    . (Join-Path $repository 'scripts/cma-shadow-paths.ps1')
    $prismRoot = Join-Path $fixture 'prism'
    $cache = [ordered]@{}
    foreach ($entry in @(@('Live-Inst', $server.state.port), @('Dead-Inst', 1))) {
        $gameRoot = Join-Path $fixture "prism\instances\$($entry[0])\minecraft"
        New-Item -ItemType Directory -Path (Join-Path $gameRoot 'config\cma') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $gameRoot 'config\cma\bridge-token.txt'), $token, [Text.UTF8Encoding]::new($false))
        $registry = Get-CmaRuntimeRegistryPath -GameRoot $gameRoot
        New-Item -ItemType Directory -Path (Split-Path -Parent $registry) -Force | Out-Null
        [IO.File]::WriteAllText($registry, (@{ processId = $PID; processActive = $true; lifecyclePhase = 'title_screen'; screen = 'TitleScreen'; playerPresent = $false; instanceId = $entry[0]; bridge = @{ address = "127.0.0.1:$($entry[1])" } } | ConvertTo-Json))
        $cache[($prismRoot + '|' + $entry[0]).ToLowerInvariant()] = $gameRoot
    }
    $cachePath = Join-Path (Get-CmaOperationalDirectory -Name 'prism-runtime') 'agent-resolve-cache.json'
    [IO.File]::WriteAllText($cachePath, ($cache | ConvertTo-Json))

    Reset-FakeBridge $server
    $run = Invoke-Script $planScript @('commands', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot, '-File', $commandFile)
    Assert-Native ($run.exit -eq 0 -and $state.order.Count -eq 1) "native-plan commands -InstanceName resolves URL and token (exit $($run.exit)): $($run.err)"
    $run = Invoke-Script $planScript @('list', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -eq 0 -and $run.out -match 'plans') "native-plan list -InstanceName works (exit $($run.exit)): $($run.err)"
    $run = Invoke-Script $planScript @('list', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot, '-BaseUrl', $server.url)
    Assert-Native ($run.exit -eq 0) 'native-plan: explicit -BaseUrl wins over the instance address'
    $run = Invoke-Script $planScript @('list', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -ne 0) 'native-plan: the instance address is used without -BaseUrl (dead port fails)'
    # Unreachable bridge held by a pre-launch updater: the read-only probe's reason replaces the connection error.
    $stubDiagnostics = Join-Path $fixture 'stub-diagnostics.ps1'
    [IO.File]::WriteAllText($stubDiagnostics, @'
param([string]$GameRoot, [string]$InstancePath, [string]$Format)
[ordered]@{ state = $env:CMA_TEST_PROBE_STATE; reason = 'A prelaunch updater (unsup) window owned by this instance is holding startup.'; nextStep = 'Ask the user to review the unsup window.' }
'@, [Text.UTF8Encoding]::new($false))
    $env:CMA_STARTUP_DIAGNOSTICS_SCRIPT = $stubDiagnostics
    $env:CMA_TEST_PROBE_STATE = 'prelaunch_updater_active'
    $agentScript = Join-Path $repository 'scripts/cma-agent.ps1'
    foreach ($case in @(
            @{ name = 'native-plan'; script = $planScript; args = @('list', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot) },
            @{ name = 'cma-cli'; script = $cliScript; args = @('health', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot) },
            @{ name = 'cma-agent'; script = $agentScript; args = @('state', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot) })) {
        $run = Invoke-Script $case.script $case.args
        Assert-Native ($run.exit -ne 0 -and "$($run.err)$($run.out)" -match 'prelaunch_updater_active' -and "$($run.err)$($run.out)" -match 'prelaunch updater') "$($case.name) fails fast with the updater reason when the bridge is unreachable (exit $($run.exit)): $($run.err)"
    }
    $env:CMA_TEST_PROBE_STATE = 'unknown'
    foreach ($case in @(
            @{ name = 'native-plan'; script = $planScript; args = @('list', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot) },
            @{ name = 'cma-cli'; script = $cliScript; args = @('health', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot) })) {
        $run = Invoke-Script $case.script $case.args
        Assert-Native ($run.exit -ne 0 -and "$($run.err)$($run.out)" -notmatch 'prelaunch_updater_active') "$($case.name) keeps its connection error when no updater holds startup (exit $($run.exit))"
    }
    $run = Invoke-Script $planScript @('list', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -eq 0) 'a reachable bridge never runs the updater probe path'
    Remove-Item Env:CMA_STARTUP_DIAGNOSTICS_SCRIPT, Env:CMA_TEST_PROBE_STATE
    $env:CMA_BASE_URL = 'http://127.0.0.1:1'
    $run = Invoke-Script $planScript @('list', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -eq 0) 'native-plan: -InstanceName beats CMA_BASE_URL'
    Remove-Item Env:CMA_BASE_URL

    $run = Invoke-Script $cliScript @('health', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -eq 0 -and $run.out -match '"running"') "cma-cli health -InstanceName resolves URL and token (exit $($run.exit)): $($run.err)"
    $run = Invoke-Script $cliScript @('health', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot, '-BaseUrl', $server.url, '-TokenFile', $tokenPath)
    Assert-Native ($run.exit -eq 0) 'cma-cli: explicit -BaseUrl/-TokenFile win over -InstanceName'
    $run = Invoke-Script $cliScript @('health', '-InstanceName', 'Dead-Inst', '-PrismRoot', $prismRoot)
    Assert-Native ($run.exit -ne 0) 'cma-cli: the instance address is used when no -BaseUrl is given'
    $run = Invoke-Script $cliScript @('health', '-InstanceName', 'Live-Inst', '-PrismRoot', $prismRoot, '-TokenFile', (Join-Path $fixture 'missing-token.txt'))
    Assert-Native ($run.exit -ne 0) 'cma-cli: an explicit -TokenFile still wins (missing file fails)'

    # --- Issue #3: cma-bridge-ready.ps1 falls back to registry lifecyclePhase when /v1/status omits it ---
    $bridgeReadyScript = Join-Path $repository 'scripts/cma-bridge-ready.ps1'
    $liveGameRoot = Join-Path $fixture 'prism\instances\Live-Inst\minecraft'
    $run = Invoke-Script $bridgeReadyScript @('-GameRoot', $liveGameRoot)
    Assert-Native ($run.exit -eq 0) "cma-bridge-ready.ps1 exit 0 (got $($run.exit)): $($run.err)"
    $readyInfo = $run.out | ConvertFrom-Json
    Assert-Native ($readyInfo.lifecyclePhase -eq 'title_screen') "cma-bridge-ready.ps1 falls back to registry lifecyclePhase (got '$($readyInfo.lifecyclePhase)')"

    # --- Issue #1: unresponsive TcpListener honors -RequestTimeoutSeconds without hanging ---
    $wedgedListener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $wedgedListener.Start()
    $wedgedPort = ([System.Net.IPEndPoint]$wedgedListener.LocalEndpoint).Port
    $wedgedUrl = "http://127.0.0.1:$wedgedPort"
    $wedgedSockets = [System.Collections.Generic.List[System.Net.Sockets.Socket]]::new()
    $wedgedPipeline = [powershell]::Create()
    $null = $wedgedPipeline.AddScript({
        param($Listener, $Sockets)
        while ($true) {
            try { $Sockets.Add($Listener.AcceptSocket()) } catch { break }
        }
    }).AddArgument($wedgedListener).AddArgument($wedgedSockets)
    $null = $wedgedPipeline.BeginInvoke()
    try {
        foreach ($case in @(
                @{ name = 'cma-cli health'; script = $cliScript; args = @('health', '-BaseUrl', $wedgedUrl, '-TokenFile', $tokenPath, '-RequestTimeoutSeconds', '2') },
                @{ name = 'cma-native-plan list'; script = $planScript; args = @('list', '-BaseUrl', $wedgedUrl, '-TokenFile', $tokenPath, '-RequestTimeoutSeconds', '2') })) {
            $sw = [System.Diagnostics.Stopwatch]::StartNew()
            $run = Invoke-Script $case.script $case.args
            $sw.Stop()
            Assert-Native ($run.exit -ne 0) "$($case.name) fails on unresponsive TCP socket"
            Assert-Native ($sw.Elapsed.TotalSeconds -lt 6.0) "$($case.name) timed out within 6s (elapsed=$([Math]::Round($sw.Elapsed.TotalSeconds, 2))s)"
        }
    } finally {
        try { $wedgedListener.Stop() } catch { }
        foreach ($s in $wedgedSockets) { try { $s.Close(); $s.Dispose() } catch { } }
        try { $wedgedPipeline.Stop() } catch { }
        $wedgedPipeline.Dispose()
    }

    [ordered]@{ valid = $true; checks = $script:checks } | ConvertTo-Json
} finally {
    if ($null -ne $server) { Stop-FakeBridge $server }
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
