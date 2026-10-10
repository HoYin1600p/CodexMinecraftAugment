[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-platform.ps1')
. (Join-Path $PSScriptRoot '../cma-runtime-paths.ps1')

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

$workspace = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-platform-test-' + [Guid]::NewGuid().ToString('N'))
$previousDataHome = $env:XDG_DATA_HOME
try {
    $hidden = Get-CmaHiddenWindowParameters
    $gradle = Split-Path -Leaf (Get-CmaGradleWrapper -RepositoryRoot $workspace)
    if (Test-CmaWindowsPlatform) {
        Assert-True ($hidden.WindowStyle -eq 'Hidden') 'Windows must keep hidden helper windows.'
        Assert-True ($gradle -eq 'gradlew.bat') 'Windows must use gradlew.bat.'
    } else {
        Assert-True ($hidden.Count -eq 0) 'Non-Windows Start-Process must not receive -WindowStyle.'
        Assert-True ($gradle -eq 'gradlew') 'Non-Windows must use the POSIX Gradle wrapper.'
        New-Item -ItemType Directory -Path $workspace -Force | Out-Null
        $wrapper = Join-Path $workspace 'gradlew'
        [System.IO.File]::WriteAllText($wrapper, "#!/bin/sh`n", [System.Text.UTF8Encoding]::new($false))
        $rejected = $false
        try { Get-CmaGradleWrapper -RepositoryRoot $workspace | Out-Null } catch { $rejected = $true }
        Assert-True $rejected 'A non-executable Gradle wrapper must be rejected instead of opened as a document.'
        [System.IO.File]::SetUnixFileMode($wrapper, [System.IO.UnixFileMode]'UserRead, UserWrite, UserExecute')
        Assert-True ((Get-CmaGradleWrapper -RepositoryRoot $workspace) -eq $wrapper) 'An executable Gradle wrapper must be accepted.'
        $repositoryWrapper = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'gradlew'
        Assert-True ([bool]((Get-Item -LiteralPath $repositoryWrapper).UnixFileMode -band [System.IO.UnixFileMode]::UserExecute)) 'The repository gradlew must be executable.'
        $trueCommand = Get-Command -Name 'true' -CommandType Application | Select-Object -First 1
        $probe = Start-Process -FilePath $trueCommand.Source -Wait -PassThru @hidden
        Assert-True ($probe.ExitCode -eq 0) 'Start-Process must accept the non-Windows hidden-window splat.'

        $env:XDG_DATA_HOME = Join-Path $workspace 'data'
        $expected = [System.IO.Path]::GetFullPath((Join-Path $env:XDG_DATA_HOME 'PrismLauncher'))
        Assert-True ([System.IO.Path]::GetFullPath((Get-CmaDefaultPrismRoot)) -eq $expected) 'Prism root must follow XDG_DATA_HOME.'
        New-Item -ItemType Directory -Path $expected -Force | Out-Null
        [System.IO.File]::WriteAllText((Join-Path $expected 'prismlauncher.cfg'), "[General]`n", [System.Text.UTF8Encoding]::new($false))
        Assert-True ([System.IO.Path]::GetFullPath((Get-CmaDefaultPrismRoot)) -eq $expected) 'A configured native Prism root must win.'

        foreach ($candidate in @(Get-CmaPrismLauncherCandidates)) {
            Assert-True (-not $candidate.EndsWith('.exe')) "Non-Windows launcher candidate must not be a Windows executable: $candidate"
        }

        $instance = Join-Path $workspace 'instances/Cma QA'
        $line = "/usr/bin/java -Djava.library.path=$instance/natives -cp $instance/libraries/a.jar:/opt/b.jar net.minecraft.client.main.Main"
        Assert-True (Test-CmaCommandLineUsesPath -CommandLine $line -Path $instance) 'POSIX command line must match its instance path.'
        Assert-True (-not (Test-CmaCommandLineUsesPath -CommandLine $line.Replace('Cma QA', 'Cma QA Blue') -Path $instance)) 'A longer instance name must not match.'
        Assert-True (-not (Test-CmaCommandLineUsesPath -CommandLine $line.Replace('Cma QA', 'cma qa') -Path $instance)) 'POSIX instance matching must be case-sensitive.'
        $probeScript = Join-Path $workspace 'detached probe.sh'
        [System.IO.File]::WriteAllText($probeScript, "#!/bin/sh`nsleep 30`n", [System.Text.UTF8Encoding]::new($false))
        [System.IO.File]::SetUnixFileMode($probeScript, [System.IO.UnixFileMode]'UserRead, UserWrite, UserExecute')
        $detached = Start-CmaDetachedProcess -FilePath $probeScript -LogDirectory (Join-Path $workspace 'logs') -LogName 'probe'
        try {
            Start-Sleep -Milliseconds 300
            $statFields = { param([int]$ProcessId) $stat = [System.IO.File]::ReadAllText("/proc/$ProcessId/stat"); ($stat.Substring($stat.LastIndexOf(')') + 2)) -split ' ' }
            Assert-True ((& $statFields $detached.Id)[3] -ne (& $statFields $PID)[3]) 'A detached launch must run in its own session.'
            $stdout = (Get-Item -LiteralPath "/proc/$($detached.Id)/fd/1").LinkTarget
            Assert-True ($stdout.StartsWith((Join-Path $workspace 'logs'))) "A detached launch must not inherit the caller's stdout: $stdout"
        } finally {
            Stop-Process -Id $detached.Id -Force -ErrorAction SilentlyContinue
        }

        $classpathEnd = "/usr/bin/java -cp /opt/a.jar:$instance net.minecraft.client.main.Main"
        Assert-True (Test-CmaCommandLineUsesPath -CommandLine ($classpathEnd.Replace(' net.', ':/opt/c.jar net.')) -Path $instance) 'A POSIX classpath separator must end an instance path.'
    }

    foreach ($process in @(Get-CmaJavaProcesses)) {
        Assert-True ($process.ProcessId -gt 0 -and -not [string]::IsNullOrWhiteSpace($process.CommandLine)) 'Java processes must expose ProcessId and CommandLine.'
    }

    $guardFailed = $false
    try { Assert-CmaWindowsOnly -Operation 'Platform guard probe' } catch { $guardFailed = $true }
    Assert-True ($guardFailed -ne (Test-CmaWindowsPlatform)) 'Windows-only guard must reject exactly non-Windows platforms.'

    Write-Output 'CMA platform helper test passed.'
} finally {
    if ($null -eq $previousDataHome) {
        Remove-Item Env:XDG_DATA_HOME -ErrorAction SilentlyContinue
    } else {
        $env:XDG_DATA_HOME = $previousDataHome
    }
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
