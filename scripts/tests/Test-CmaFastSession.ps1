[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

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
            )
        } | ConvertTo-Json -Depth 10),
        [System.Text.UTF8Encoding]::new($false)
    )

    $hostExecutable = (Get-Process -Id $PID).Path
    $serverArguments = @(
        '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$serverScript`"",
        '-Port', $port, '-Token', $token, '-StopPath', "`"$stopPath`""
    ) -join ' '
    $server = Start-Process -FilePath $hostExecutable -ArgumentList $serverArguments -WindowStyle Hidden -PassThru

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
    if ($report.sequenceResults.Count -ne 2) {
        throw "Expected two sequence results, found $($report.sequenceResults.Count)."
    }
    if (-not (Test-Path -LiteralPath $report.logPath -PathType Leaf)) {
        throw "Fast session did not retain its JSONL event log: $($report.logPath)"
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
