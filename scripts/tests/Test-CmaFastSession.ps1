[CmdletBinding()]
param()

# The mock bridge and fast-session script need PowerShell 7 APIs (SHA256.HashData, Convert.ToHexString).
if ($PSVersionTable.PSEdition -ne 'Core') {
    $pwsh = Get-Command pwsh -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $pwsh) { throw 'Test-CmaFastSession requires PowerShell 7 (pwsh) on PATH; it was not found.' }
    & $pwsh.Source -NoProfile -ExecutionPolicy Bypass -File $PSCommandPath
    exit $LASTEXITCODE
}

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-platform.ps1')

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$fastScript = Join-Path $repository 'scripts/cma-fast-session.ps1'
$serverScript = Join-Path $PSScriptRoot 'cma-plan-mock-server.ps1'
$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-fast-test-" + [Guid]::NewGuid().ToString('N'))
$gameRoot = Join-Path $workspace 'minecraft'
$token = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'
$tokenPath = Join-Path $gameRoot 'config/cma/bridge-token.txt'
$stopPath = Join-Path $workspace 'stop-server'
$sequencePath = Join-Path $workspace 'sequence.json'
$runtimePath = Join-Path $workspace 'runtime'
$port = Get-Random -Minimum 49152 -Maximum 60000
$server = $null

try {
    New-Item -ItemType Directory -Path (Split-Path -Parent $tokenPath) -Force | Out-Null
    [System.IO.File]::WriteAllText($tokenPath, $token, [System.Text.UTF8Encoding]::new($false))
    [System.IO.File]::WriteAllText(
        $sequencePath,
        (@{
            steps = @(
                @{ id = 'wait'; action = 'wait.world'; arguments = @{ timeoutTicks = 20 } }
                @{ id = 'inventory'; action = 'inventory.inspect'; arguments = @{} }
                @{ id = 'retry'; action = 'diagnostics.snapshot'; arguments = @{}; retryCount = 1; retryDelayMilliseconds = 1 }
                @{ id = 'conditional'; action = 'render.status'; arguments = @{}; when = @{ path = 'steps.retry.result.status'; equals = 'SUCCEEDED' } }
                @{ id = 'skipped'; action = 'render.status'; arguments = @{}; when = @{ path = 'steps.retry.result.status'; equals = 'FAILED' } }
            )
        } | ConvertTo-Json -Depth 10),
        [System.Text.UTF8Encoding]::new($false)
    )

    $hostExecutable = (Get-Process -Id $PID).Path
    $serverArguments = @(
        '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$serverScript`"",
        '-Port', $port, '-Token', $token, '-StopPath', "`"$stopPath`""
    ) -join ' '
    $hidden = Get-CmaHiddenWindowParameters
    $server = Start-Process -FilePath $hostExecutable -ArgumentList $serverArguments -PassThru @hidden

    $headers = @{ Authorization = "Bearer $token" }
    $ready = $false
    for ($attempt = 1; $attempt -le 50; $attempt++) {
        try {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/v1/health" -Headers $headers
            if ($health.status -eq 'ok') {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Milliseconds 100
        }
    }
    if (-not $ready) {
        throw 'Mock CMA bridge did not become ready.'
    }

    $output = & $fastScript run `
        -InstanceName 'Mock CMA' `
        -GameRoot $gameRoot `
        -Port $port `
        -SequencePath $sequencePath `
        -RuntimeDirectory $runtimePath `
        -EnterOnlyWorld $false `
        -KeepForeground $false
    $report = $output | ConvertFrom-Json
    if ($report.status -ne 'SUCCEEDED') {
        throw "Fast session did not succeed: $($report.status)"
    }
    if ($report.launched) {
        throw 'Fast session unexpectedly attempted to launch Prism.'
    }
    if ($report.sequenceResults.Count -ne 5) {
        throw "Expected five sequence results, found $($report.sequenceResults.Count)."
    }
    if ($report.sequenceResults[2].attempts -ne 2 -or $report.sequenceResults[2].result.status -ne 'SUCCEEDED') {
        throw 'Fast sequence retry did not recover the intentional first failure.'
    }
    if ($report.sequenceResults[3].result.status -ne 'SUCCEEDED' -or
            $report.sequenceResults[4].result.status -ne 'SKIPPED') {
        throw 'Fast sequence conditions did not select the expected steps.'
    }
    if ($null -eq $report.hotkeys) {
        throw 'Fast session did not retain the per-instance hotkey inventory.'
    }
    if (-not (Test-Path -LiteralPath $report.logPath -PathType Leaf)) {
        throw "Fast session did not retain its JSONL event log: $($report.logPath)"
    }

    $menuReport = (& $fastScript ready `
        -InstanceName 'Mock CMA' `
        -GameRoot $gameRoot `
        -Port $port `
        -RuntimeDirectory $runtimePath `
        -MenuOnly) | ConvertFrom-Json
    if ($menuReport.status -ne 'SUCCEEDED' -or -not $menuReport.menuOnly -or $menuReport.launched) {
        throw 'MenuOnly readiness did not succeed at the current menu.'
    }
    $menuSession = Get-Content -LiteralPath $menuReport.logPath | ForEach-Object { $_ | ConvertFrom-Json }
    if (@($menuSession | Where-Object { $_.type -eq 'action.submit' -and $_.message -in @('screen.enter_world', 'wait.world') }).Count -ne 0) {
        throw 'MenuOnly attempted to enter a world.'
    }
    foreach ($conflict in @(@{ WorldName = 'World' }, @{ WorldIndex = 0 }, @{ WorldFolderId = 'world' }, @{ EnterOnlyWorld = $true })) {
        $rejected = $false
        try {
            & $fastScript ready -InstanceName 'Mock CMA' -GameRoot $gameRoot -Port $port -RuntimeDirectory $runtimePath -MenuOnly @conflict | Out-Null
        } catch {
            $rejected = $_.Exception.Message -match 'MenuOnly cannot be combined'
        }
        if (-not $rejected) { throw "MenuOnly accepted a conflicting world selector: $($conflict.Keys -join ',')" }
    }
    Write-Output "CMA fast-session mock test passed: $($report.sessionId)"
} finally {
    New-Item -ItemType File -Path $stopPath -Force -ErrorAction SilentlyContinue | Out-Null
    if ($null -ne $server) {
        if (-not $server.WaitForExit(5000)) {
            Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue
        }
        $server.Dispose()
    }
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
