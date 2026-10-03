[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\agent\CmaClientDisposition.Common.ps1')

# Finish must refuse while a client of an instance the session used is still running. Runs in a private fixture
# shadow root with synthetic process lists; no real game process is inspected or touched.
$repository = Get-CmaRepositoryRoot
$fixture = Join-Path (Get-CmaShadowWorkspace) ('temp\client-disposition-test-' + [Guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($fixture) | Out-Null
$saved = @{}
foreach ($name in 'CMA_CODEX_WORKSPACES_ROOT', 'CMA_SESSION_CONTEXT', 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name)
}
$script:checks = 0
function Assert-Client([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
    $script:checks++
}
function Assert-ClientThrows([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-Client $rejected $Message
}
function New-Java([int]$ProcessId, [string]$Instance) {
    [pscustomobject]@{ ProcessId = $ProcessId; CommandLine = "javaw.exe -Djava.library.path=C:\Prism\instances\$Instance\natives -cp x net.minecraft.client.main.Main --gameDir C:\Prism\instances\$Instance\.minecraft" }
}

try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    foreach ($name in 'CODEX_THREAD_ID', 'CLAUDE_CODE_SESSION_ID', 'CMA_LEGACY_SESSION_ID') { [Environment]::SetEnvironmentVariable($name, $null) }
    $env:CMA_SESSION_CONTEXT = 'client-disposition'
    & (Join-Path $repository 'scripts\agent\Start-CmaAgentSession.ps1') -Agent 'fixture' -Purpose 'client disposition' | Out-Null
    $session = Get-CmaActiveSession

    $none = Assert-CmaClientDisposition -ClientDisposition none -Session $session -JavaProcesses @(New-Java 10 'Other Pack')
    Assert-Client ($none.instances.Count -eq 0) 'a session without instance commands reports no instances'
    Assert-ClientThrows { Assert-CmaClientDisposition -Session $session -JavaProcesses @() } 'missing disposition is rejected'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition typo -Session $session -JavaProcesses @() } 'unknown disposition is rejected'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition kept-open-owner-request -Session $session -JavaProcesses @() } 'kept-open needs a note'

    Write-CmaAgentEventInternal -Type 'command.start' -Message ".\scripts\cma-fast-session.ps1 ready -InstanceName 'CMA Owner''s Pack' -WorldName 'CMA Test'" -Data @{ commandId = 'c1' }
    Write-CmaAgentEventInternal -Type 'command.start' -Message ".\scripts\cma-native-plan.ps1 submit -TokenFile 'C:\Prism\instances\CMA-Second\.minecraft\config\cma\bridge-token.txt'" -Data @{ commandId = 'c2' }
    Write-CmaAgentEventInternal -Type 'command.start' -Message '.\scripts\cma-agent.ps1 do -InstanceName $name -Action state' -Data @{ commandId = 'c3' }
    $instances = @(Get-CmaSessionInstanceNames -Session $session)
    Assert-Client ($instances.Count -eq 2 -and $instances -contains "CMA Owner's Pack" -and $instances -contains 'CMA-Second') "instances parsed from names and paths (got $($instances -join '|'))"

    $running = @((New-Java 21 "CMA Owner's Pack"), (New-Java 22 'Unrelated'))
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses $running } 'a still-running used client blocks closed'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition none -Session $session -JavaProcesses $running } 'a still-running used client blocks none'
    $kept = Assert-CmaClientDisposition -ClientDisposition kept-open-owner-request -ClientNote "Owner asked to keep CMA Owner's Pack open" -Session $session -JavaProcesses $running
    Assert-Client ($kept.runningClients.Count -eq 1 -and $kept.runningClients[0].processId -eq 21) 'kept-open records the running client'
    $closed = Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @(New-Java 22 'Unrelated')
    Assert-Client ($closed.runningClients.Count -eq 0) 'unrelated instances do not block finish'
    Assert-Client (@(Get-CmaRunningInstanceClients -InstanceNames @('CMA-Second') -JavaProcesses @(New-Java 23 'CMA-Second-Copy')).Count -eq 0) 'instance names match whole path segments only'

    Assert-ClientThrows {
        & (Join-Path $repository '.agents\skills\cma-work\scripts\Finish-CmaWork.ps1') -RepositoryRoot $repository -Outcome complete -Summary test -GapReview no_gaps
    } 'finish rejects a missing client disposition'
    Assert-Client (Test-Path -LiteralPath (Get-CmaContextSessionFile)) 'rejected finish left the session active'

    [pscustomobject]@{ valid = $true; checks = $script:checks; fixture = $fixture } | ConvertTo-Json
} finally {
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}
