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

    $prism = Join-Path $fixture 'Prism Root'
    $lingerName = 'CMA Linger QA'
    $lingerLogs = Join-Path $prism "instances/$lingerName/minecraft/logs"
    [IO.Directory]::CreateDirectory($lingerLogs) | Out-Null
    $lingerLog = Join-Path $lingerLogs 'latest.log'
    [IO.File]::WriteAllText($lingerLog, "[20:41:51] [Render thread/INFO] [cma/bridge-http/]: CMA bridge listening`n")
    Write-CmaAgentEventInternal -Type 'command.start' -Message "pwsh -File scripts/cma-instance.ps1 quit -Instance '$lingerName'" -Data @{ commandId = 'c4' }
    $lingerJava = [pscustomobject]@{ ProcessId = 317762; CommandLine = "/usr/bin/java -Djava.library.path=$prism/instances/$lingerName/natives -cp x net.minecraft.client.main.Main" }
    $found = @(Get-CmaRunningInstanceClients -InstanceNames @($lingerName) -JavaProcesses @($lingerJava))
    Assert-Client ($found.Count -eq 1 -and $found[0].instanceRoot -eq "$prism/instances/$lingerName") "instance root parsed from a path with spaces (got '$($found[0].instanceRoot)')"
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -ClientNote 'PID 317762 reported to the owner' -Session $session -JavaProcesses @($lingerJava) } 'lingering is refused before the client logged its shutdown'
    [IO.File]::AppendAllText($lingerLog, "[20:53:02] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Stopping!`n")
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -Session $session -JavaProcesses @($lingerJava) } 'lingering needs a note'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -ClientNote 'reported PID 3177620 to the owner' -Session $session -JavaProcesses @($lingerJava) } 'lingering note must name the exact PID'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($lingerJava) } 'a lingering client still blocks closed'
    $linger = Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -ClientNote 'PID 317762 reported to the owner' -Session $session -JavaProcesses @($lingerJava)
    Assert-Client ($linger.runningClients.Count -eq 1 -and $linger.runningClients[0].processId -eq 317762) 'lingering records the PID'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -ClientNote 'PID 317762' -Session $session -JavaProcesses @() } 'lingering is refused when nothing runs'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition lingering-after-shutdown -ClientNote 'PID 317762, PID 21' -Session $session -JavaProcesses @($lingerJava, (New-Java 21 "CMA Owner's Pack")) } 'lingering is refused while another used client has not shut down'

    $relaunchName = 'CMA Shared QA'
    $now = [DateTime]::UtcNow
    function New-SharedJava([int]$ProcessId, [datetime]$StartedUtc) {
        [pscustomobject]@{ ProcessId = $ProcessId; StartTimeUtc = $StartedUtc; CommandLine = "/usr/bin/java -Djava.library.path=/p/instances/$relaunchName/natives -cp x net.minecraft.client.main.Main" }
    }
    $laterClient = New-SharedJava 4101 $now.AddMinutes(5)
    $earlierClient = New-SharedJava 4102 $now.AddHours(-1)
    Write-CmaAgentEventInternal -Type 'command.start' -Message "pwsh -File scripts/cma-instance.ps1 quit -Instance '$relaunchName' -TimeoutSec 90" -Data @{ commandId = 'q1' }
    Write-CmaAgentEventInternal -Type 'command.end' -Message 'quit' -Data @{ commandId = 'q1'; succeeded = $false; exitCode = 1 }
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($laterClient) } 'a failed quit does not excuse a later client'
    Write-CmaAgentEventInternal -Type 'command.start' -Message "pwsh -File scripts/cma-instance.ps1 quit -Instance '$relaunchName' -TimeoutSec 90" -Data @{ commandId = 'q2' }
    Write-CmaAgentEventInternal -Type 'command.end' -Message 'quit' -Data @{ commandId = 'q2'; succeeded = $true; exitCode = 0 }
    $afterQuit = Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($laterClient)
    Assert-Client ($afterQuit.runningClients.Count -eq 0 -and $afterQuit.startedAfterSessionQuit.Count -eq 1 -and $afterQuit.startedAfterSessionQuit[0].processId -eq 4101) 'a client started after the session quit the instance belongs to someone else and is listed, not blocking'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($earlierClient) } 'a client that started before the quit still blocks'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @(New-Java 4103 $relaunchName) } 'a client without a start time still blocks'
    Write-CmaAgentEventInternal -Type 'command.start' -Message "pwsh -File scripts/cma-agent.ps1 do -InstanceName '$relaunchName' -Action status" -Data @{ commandId = 'q3' }
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($laterClient) } 'using the instance again after the quit makes a running client the session''s again'

    # File-mode logged commands (Invoke-CmaLoggedCommand.ps1 -File / -ArgumentListJson) quote every argument.
    $fileModeName = 'CMA 26 FileMode'
    $fileModeClient = [pscustomobject]@{ ProcessId = 4201; StartTimeUtc = $now.AddMinutes(10); CommandLine = "/usr/bin/java -Djava.library.path=/p/instances/$fileModeName/natives -cp x net.minecraft.client.main.Main" }
    Write-CmaAgentEventInternal -Type 'command.start' -Message "& 'C:\Tools\Invoke-McCheck.ps1' '-Spec' 'batch.json' '-Instance' '$fileModeName'" -Data @{ commandId = 'fm1' }
    $fileModeInstances = @(Get-CmaSessionInstanceNames -Session $session)
    Assert-Client ($fileModeInstances -contains $fileModeName) "file-mode single-quoted -Instance is detected (got $($fileModeInstances -join '|'))"
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($fileModeClient) } 'a running client launched via file-mode logged command blocks closed'
    Write-CmaAgentEventInternal -Type 'command.start' -Message "& 'C:\Repo\scripts\cma-instance.ps1' 'quit' '-Instance' '$fileModeName' '-TimeoutSec' '90'" -Data @{ commandId = 'fm2' }
    Write-CmaAgentEventInternal -Type 'command.end' -Message 'quit' -Data @{ commandId = 'fm2'; succeeded = $true; exitCode = 0 }
    $fileModeAfterQuit = Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($fileModeClient)
    Assert-Client ($fileModeAfterQuit.runningClients.Count -eq 0 -and $fileModeAfterQuit.startedAfterSessionQuit.Count -eq 1 -and $fileModeAfterQuit.startedAfterSessionQuit[0].processId -eq 4201) 'file-mode single-quoted cma-instance.ps1 quit records a valid quit cutoff'

    # Unified cma CLI commands (--id, --ids, --instance, and `instance quit`).
    $cliPackName = 'CMA Cli Pack'
    $cliClient = [pscustomobject]@{ ProcessId = 4301; StartTimeUtc = $now.AddMinutes(15); CommandLine = "/usr/bin/java -Djava.library.path=/p/instances/$cliPackName/natives -cp x net.minecraft.client.main.Main" }
    Write-CmaAgentEventInternal -Type 'command.start' -Message "cma instance launch --id '$cliPackName'" -Data @{ commandId = 'cli1' }
    $cliInstances = @(Get-CmaSessionInstanceNames -Session $session)
    Assert-Client ($cliInstances -contains $cliPackName) "cma CLI --id is detected by Get-CmaSessionInstanceNames (got $($cliInstances -join '|'))"
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($cliClient) } 'a running client launched via cma CLI --id blocks closed'
    Write-CmaAgentEventInternal -Type 'command.start' -Message "cma --json instance quit --id '$cliPackName'" -Data @{ commandId = 'cli2' }
    Write-CmaAgentEventInternal -Type 'command.end' -Message 'quit' -Data @{ commandId = 'cli2'; succeeded = $true; exitCode = 0 }
    $cliCutoffs = Get-CmaSessionQuitCutoffs -Session $session
    Assert-Client ($cliCutoffs.ContainsKey($cliPackName.ToLowerInvariant())) 'cma --json instance quit --id records a quit cutoff'
    $cliAfterQuit = Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($cliClient)
    Assert-Client ($cliAfterQuit.runningClients.Count -eq 0 -and $cliAfterQuit.startedAfterSessionQuit.Count -eq 1 -and $cliAfterQuit.startedAfterSessionQuit[0].processId -eq 4301) 'cma --json instance quit excuses a client started after quit'
    Write-CmaAgentEventInternal -Type 'command.start' -Message ('python -B -m cma_cli instance status --instance "' + $cliPackName + '"') -Data @{ commandId = 'cli3' }
    $cliInstancesAfterStatus = @(Get-CmaSessionInstanceNames -Session $session)
    Assert-Client ($cliInstancesAfterStatus -contains $cliPackName) 'python -B -m cma_cli --instance is detected by Get-CmaSessionInstanceNames'
    $cliCutoffsAfterStatus = Get-CmaSessionQuitCutoffs -Session $session
    Assert-Client (-not $cliCutoffsAfterStatus.ContainsKey($cliPackName.ToLowerInvariant())) 'python -B -m cma_cli --instance after quit clears the quit cutoff'
    Assert-ClientThrows { Assert-CmaClientDisposition -ClientDisposition closed -Session $session -JavaProcesses @($cliClient) } 'using the instance via python -B -m cma_cli --instance after quit makes it blocking again'
    Write-CmaAgentEventInternal -Type 'command.start' -Message "python -B -m cma_cli instance quit --id='$cliPackName'" -Data @{ commandId = 'cli4' }
    Write-CmaAgentEventInternal -Type 'command.end' -Message 'quit' -Data @{ commandId = 'cli4'; succeeded = $true; exitCode = 0 }
    $cliCutoffsAfterPyQuit = Get-CmaSessionQuitCutoffs -Session $session
    Assert-Client ($cliCutoffsAfterPyQuit.ContainsKey($cliPackName.ToLowerInvariant())) 'python -B -m cma_cli instance quit --id= records a quit cutoff'
    $idsParsed = @(Get-CmaCommandInstanceNames -CommandText "cma instance status --ids 'CMA Alpha, CMA Beta' --ids=CMA-One,CMA-Two")
    Assert-Client ($idsParsed.Count -eq 4 -and $idsParsed -contains 'CMA Alpha' -and $idsParsed -contains 'CMA Beta' -and $idsParsed -contains 'CMA-One' -and $idsParsed -contains 'CMA-Two') "cma CLI --ids splits comma-separated names (got $($idsParsed -join '|'))"

    Assert-ClientThrows {
        & (Join-Path $repository '.agents\skills\cma-work\scripts\Finish-CmaWork.ps1') -RepositoryRoot $repository -Outcome complete -Summary test -GapReview no_gaps
    } 'finish rejects a missing client disposition'
    Assert-Client (Test-Path -LiteralPath (Get-CmaContextSessionFile)) 'rejected finish left the session active'

    [pscustomobject]@{ valid = $true; checks = $script:checks; fixture = $fixture } | ConvertTo-Json
} finally {
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}
