[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-platform.ps1')
$hidden = Get-CmaHiddenWindowParameters

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$planScript = Join-Path $repository 'scripts/cma-plan.ps1'
$serverScript = Join-Path $PSScriptRoot 'cma-plan-mock-server.ps1'
$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-plan-test-" + [Guid]::NewGuid().ToString('N'))
$token = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'
$tokenPath = Join-Path $workspace 'token.txt'
$stopPath = Join-Path $workspace 'stop-server'
$port = Get-Random -Minimum 49152 -Maximum 60000
$baseUrl = "http://127.0.0.1:$port"
$server = $null
$controller = $null

function Assert-Equal {
    param($Expected, $Actual, [string]$Message)
    if ($Expected -ne $Actual) {
        throw "$Message Expected '$Expected', got '$Actual'."
    }
}

function Read-JsonWithRetry {
    param([string]$Path)

    for ($attempt = 1; $attempt -le 20; $attempt++) {
        try {
            return Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
        } catch {
            if ($attempt -eq 20) {
                throw
            }
            Start-Sleep -Milliseconds 25
        }
    }
}

function Invoke-PlanCommand {
    param([string[]]$Arguments, [int[]]$ExpectedExitCodes)

    $hostExecutable = (Get-Process -Id $PID).Path
    $allArguments = @(
        '-NoProfile',
        '-ExecutionPolicy', 'Bypass',
        '-File', $planScript
    ) + $Arguments
    $argumentLine = ($allArguments | ForEach-Object {
        '"' + ([string]$_).Replace('"', '\"') + '"'
    }) -join ' '
    $stdout = Join-Path $workspace ([Guid]::NewGuid().ToString('N') + '.stdout.log')
    $stderr = Join-Path $workspace ([Guid]::NewGuid().ToString('N') + '.stderr.log')
    $process = Start-Process -FilePath $hostExecutable -ArgumentList $argumentLine `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr `
        -Wait -PassThru @hidden
    $exitCode = $process.ExitCode
    if ($exitCode -notin $ExpectedExitCodes) {
        $errorText = if (Test-Path -LiteralPath $stderr) {
            Get-Content -LiteralPath $stderr -Raw
        } else {
            ''
        }
        throw "cma-plan exited $exitCode; expected $($ExpectedExitCodes -join ', '). $errorText"
    }
    return $exitCode
}

try {
    New-Item -ItemType Directory -Path $workspace -Force | Out-Null
    [System.IO.File]::WriteAllText($tokenPath, $token, [System.Text.UTF8Encoding]::new($false))
    $hostExecutable = (Get-Process -Id $PID).Path
    $serverArguments = @(
        '-NoProfile',
        '-ExecutionPolicy', 'Bypass',
        '-File', "`"$serverScript`"",
        '-Port', $port,
        '-Token', $token,
        '-StopPath', "`"$stopPath`""
    ) -join ' '
    $server = Start-Process -FilePath $hostExecutable -ArgumentList $serverArguments `
        -PassThru @hidden

    $headers = @{ Authorization = "Bearer $token" }
    $ready = $false
    for ($attempt = 1; $attempt -le 50; $attempt++) {
        try {
            $health = Invoke-RestMethod -Uri "$baseUrl/v1/health" -Headers $headers
            if ($health.status -eq 'ok') {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Milliseconds 100
        }
    }
    if (-not $ready) {
        throw 'Mock bridge did not become ready.'
    }

    $smokePlan = Join-Path $repository 'examples/orchestration/observation-smoke-test.json'
    $null = Invoke-PlanCommand -Arguments @(
        'validate', '-PlanPath', $smokePlan, '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl, '-Workspace', $workspace
    ) -ExpectedExitCodes @(0)
    $benchmarkPlan = Join-Path $repository 'examples/orchestration/vro-benchmark-matrix.json'
    $null = Invoke-PlanCommand -Arguments @(
        'validate', '-PlanPath', $benchmarkPlan, '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl, '-Workspace', $workspace
    ) -ExpectedExitCodes @(0)
    $unsafePlanPath = Join-Path $workspace 'unsafe-plan.json'
    [System.IO.File]::WriteAllText(
        $unsafePlanPath,
        (@{
            schemaVersion = 1
            name = 'unsafe-retry'
            steps = @(
                @{
                    id = 'turn'
                    action = 'world.turn'
                    arguments = @{ yawDelta = 45; pitchDelta = 0; unknown = $true }
                    retry = @{ maxAttempts = 2 }
                }
            )
        } | ConvertTo-Json -Depth 20),
        [System.Text.UTF8Encoding]::new($false)
    )
    $null = Invoke-PlanCommand -Arguments @(
        'validate', '-PlanPath', $unsafePlanPath, '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl, '-Workspace', $workspace
    ) -ExpectedExitCodes @(1)
    $mutatingRetryPlanPath = Join-Path $workspace 'mutating-retry-plan.json'
    [System.IO.File]::WriteAllText(
        $mutatingRetryPlanPath,
        (@{
            schemaVersion = 1
            name = 'mutating-retry'
            steps = @(
                @{
                    id = 'turn'
                    action = 'world.turn'
                    arguments = @{ yawDelta = 45; pitchDelta = 0 }
                    retry = @{ maxAttempts = 2 }
                }
            )
        } | ConvertTo-Json -Depth 20),
        [System.Text.UTF8Encoding]::new($false)
    )
    $null = Invoke-PlanCommand -Arguments @(
        'validate', '-PlanPath', $mutatingRetryPlanPath, '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl, '-Workspace', $workspace
    ) -ExpectedExitCodes @(1)
    $smokeRun = 'smoke-run'
    $null = Invoke-PlanCommand -Arguments @(
        'start', '-PlanPath', $smokePlan, '-RunId', $smokeRun,
        '-TokenFile', $tokenPath, '-BaseUrl', $baseUrl, '-Workspace', $workspace,
        '-PollMillis', '100'
    ) -ExpectedExitCodes @(0)
    $smokeState = Read-JsonWithRetry (
        Join-Path $workspace "runs/$smokeRun/state.json"
    )
    Assert-Equal 'SUCCEEDED' $smokeState.status 'Smoke plan status mismatch.'
    Assert-Equal 2 @(
        $smokeState.attempts | Where-Object action -eq 'diagnostics.snapshot'
    ).Count 'Retry attempt count mismatch.'
    Assert-Equal 1 @(
        Get-ChildItem -LiteralPath (Join-Path $workspace "runs/$smokeRun/observations") `
            -Filter '*.jpg' -File
    ).Count 'Observation checkpoint count mismatch.'
    Assert-Equal 1 @(
        Get-ChildItem -LiteralPath (Join-Path $workspace "runs/$smokeRun/observations") `
            -Filter '*.json' -File
    ).Count 'Observation metadata checkpoint count mismatch.'

    $uncertainPlanPath = Join-Path $workspace 'uncertain-plan.json'
    [System.IO.File]::WriteAllText(
        $uncertainPlanPath,
        (@{
            schemaVersion = 1
            name = 'uncertain-mutation'
            steps = @(
                @{
                    id = 'turn'
                    action = 'world.turn'
                    arguments = @{ yawDelta = 45; pitchDelta = 0 }
                }
            )
            cleanup = @(
                @{ id = 'release'; action = 'key.release_all'; arguments = @{} }
            )
        } | ConvertTo-Json -Depth 20),
        [System.Text.UTF8Encoding]::new($false)
    )
    $uncertainRun = 'uncertain-run'
    $null = Invoke-PlanCommand -Arguments @(
        'start', '-PlanPath', $uncertainPlanPath, '-RunId', $uncertainRun,
        '-TokenFile', $tokenPath, '-BaseUrl', $baseUrl, '-Workspace', $workspace,
        '-PollMillis', '100'
    ) -ExpectedExitCodes @(3)
    $uncertainStatePath = Join-Path $workspace "runs/$uncertainRun/state.json"
    $uncertainState = Read-JsonWithRetry $uncertainStatePath
    Assert-Equal 'WAITING_OPERATOR' $uncertainState.status 'Uncertain action was not blocked.'
    $null = Invoke-PlanCommand -Arguments @(
        'resolve', '-RunId', $uncertainRun, '-Resolution', 'failed',
        '-Workspace', $workspace
    ) -ExpectedExitCodes @(0)
    $null = Invoke-PlanCommand -Arguments @(
        'resume', '-RunId', $uncertainRun, '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl, '-Workspace', $workspace, '-PollMillis', '100'
    ) -ExpectedExitCodes @(2)
    $uncertainState = Read-JsonWithRetry $uncertainStatePath
    Assert-Equal 'FAILED' $uncertainState.status 'Resolved uncertain run status mismatch.'
    Assert-Equal 1 $uncertainState.nextCleanupIndex 'Cleanup did not run after resolution.'

    $controllerScript = Join-Path $repository 'scripts/cma-controller.ps1'
    $controllerWorkspace = Join-Path $workspace 'controller'
    $controllerStop = Join-Path $controllerWorkspace 'stop'
    New-Item -ItemType Directory -Path (Join-Path $controllerWorkspace 'plans/inbox') -Force | Out-Null
    Copy-Item -LiteralPath $smokePlan `
        -Destination (Join-Path $controllerWorkspace 'plans/inbox/controller-smoke.json')
    $controllerArguments = @(
        '-NoProfile',
        '-ExecutionPolicy', 'Bypass',
        '-File', $controllerScript,
        '-TokenFile', $tokenPath,
        '-BaseUrl', $baseUrl,
        '-Workspace', $controllerWorkspace,
        '-EventWaitMillis', '100',
        '-ReconnectDelaySeconds', '1'
    )
    $controllerArgumentLine = ($controllerArguments | ForEach-Object {
        '"' + ([string]$_).Replace('"', '\"') + '"'
    }) -join ' '
    $controller = Start-Process -FilePath $hostExecutable -ArgumentList $controllerArgumentLine `
        -PassThru @hidden
    $controllerComplete = $false
    for ($attempt = 1; $attempt -le 200; $attempt++) {
        $runStates = @(
            Get-ChildItem -LiteralPath (Join-Path $controllerWorkspace 'plans/runs') `
                -Filter 'state.json' -File -Recurse -ErrorAction SilentlyContinue
        )
        if ($runStates.Count -eq 1) {
            $controllerState = Read-JsonWithRetry $runStates[0].FullName
            $processedPlans = @(
                Get-ChildItem -LiteralPath (Join-Path $controllerWorkspace 'plans/processed') `
                    -Filter '*.json' -File -ErrorAction SilentlyContinue
            )
            if ([string]$controllerState.status -eq 'SUCCEEDED' -and $processedPlans.Count -eq 1) {
                $controllerComplete = $true
                break
            }
        }
        if ($controller.HasExited) {
            throw "Controller exited early with code $($controller.ExitCode)."
        }
        Start-Sleep -Milliseconds 100
    }
    if (-not $controllerComplete) {
        $diagnosticText = @(
            Get-ChildItem -LiteralPath $controllerWorkspace -File -Recurse -ErrorAction SilentlyContinue |
                Where-Object { $_.Extension -in @('.log', '.jsonl', '.json') } |
                ForEach-Object {
                    "===== $($_.FullName) ====="
                    Get-Content -LiteralPath $_.FullName -Raw -ErrorAction SilentlyContinue
                }
        ) -join [Environment]::NewLine
        throw "Persistent controller did not complete its plan inbox run.`n$diagnosticText"
    }
    Assert-Equal 1 @(
        Get-ChildItem -LiteralPath (Join-Path $controllerWorkspace 'plans/processed') `
            -Filter '*.json' -File
    ).Count 'Controller did not retain the processed plan input.'
    New-Item -ItemType File -Path $controllerStop -Force | Out-Null
    $controller.WaitForExit(5000) | Out-Null
    if (-not $controller.HasExited) {
        $controller.Kill()
        throw 'Persistent controller did not stop after its stop file was created.'
    }

    Write-Output 'CMA plan acceptance tests passed.'
} finally {
    New-Item -ItemType File -Path $stopPath -Force -ErrorAction SilentlyContinue | Out-Null
    if ($null -ne $server -and -not $server.HasExited) {
        $server.WaitForExit(3000) | Out-Null
        if (-not $server.HasExited) {
            $server.Kill()
        }
    }
    if ($null -ne $controller -and -not $controller.HasExited) {
        $controller.Kill()
        $controller.WaitForExit(3000) | Out-Null
    }
    if (Test-Path -LiteralPath $workspace) {
        for ($attempt = 1; $attempt -le 20; $attempt++) {
            try {
                Remove-Item -LiteralPath $workspace -Recurse -Force
                break
            } catch {
                if ($attempt -eq 20) {
                    throw
                }
                Start-Sleep -Milliseconds 100
            }
        }
    }
}
