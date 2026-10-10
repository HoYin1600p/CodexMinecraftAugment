[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$InstanceConfig,

    [Parameter(Mandatory = $true)]
    [string]$JavaPath,

    [Parameter(Mandatory = $true)]
    [string[]]$JvmArgument,

    [Parameter(Mandatory = $true)]
    [string]$Label,

    [Parameter(Mandatory = $true)]
    [string]$EvidenceDirectory
)

$ErrorActionPreference = 'Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'Set-PrismJavaProfile is Windows-only; it depends on Win32 window, process or companion APIs.' }

function Invoke-JavaVersion {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Executable,

        [Parameter(Mandatory = $true)]
        [string[]]$Arguments
    )

    $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $Executable
    $startInfo.UseShellExecute = $false
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    foreach ($argument in $Arguments) {
        $startInfo.ArgumentList.Add($argument)
    }
    $startInfo.ArgumentList.Add('-version')

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    $null = $process.Start()
    $standardOutput = $process.StandardOutput.ReadToEnd()
    $standardError = $process.StandardError.ReadToEnd()
    $process.WaitForExit()
    $combinedOutput = @($standardOutput.Trim(), $standardError.Trim()) |
        Where-Object { $_ } |
        Join-String -Separator "`n"

    if ($process.ExitCode -ne 0) {
        throw "Java rejected profile '$Label' with exit code $($process.ExitCode):`n$combinedOutput"
    }

    return $combinedOutput
}

$minecraftProcesses = @(Get-Process -Name java, javaw -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowTitle -like 'Minecraft*' })
if ($minecraftProcesses.Count -gt 0) {
    throw "Refusing to change Prism Java while Minecraft is running (PID $($minecraftProcesses[0].Id))."
}

$prismProcesses = @(Get-Process -Name prismlauncher -ErrorAction SilentlyContinue)
if ($prismProcesses.Count -gt 0) {
    throw "Refusing to change Prism Java while Prism Launcher is running (PID $($prismProcesses[0].Id)). Close Prism first so its cached instance settings cannot overwrite this profile."
}

$resolvedConfig = (Resolve-Path -LiteralPath $InstanceConfig).Path
$resolvedJava = (Resolve-Path -LiteralPath $JavaPath).Path
$javaExecutable = Join-Path (Split-Path -Parent $resolvedJava) 'java.exe'
if (-not (Test-Path -LiteralPath $javaExecutable -PathType Leaf)) {
    throw "java.exe was not found beside $resolvedJava"
}

$javaVersion = Invoke-JavaVersion -Executable $javaExecutable -Arguments $JvmArgument
$lines = [System.IO.File]::ReadAllLines($resolvedConfig)
if (@($lines | Where-Object { $_ -like 'JavaPath=*' }).Count -ne 1) {
    throw 'Expected exactly one JavaPath entry in the Prism instance configuration.'
}
if (@($lines | Where-Object { $_ -like 'JvmArgs=*' }).Count -ne 1) {
    throw 'Expected exactly one JvmArgs entry in the Prism instance configuration.'
}

$timestamp = [DateTimeOffset]::Now.ToString('yyyyMMdd-HHmmss-fff')
$resolvedEvidence = [System.IO.Path]::GetFullPath($EvidenceDirectory)
New-Item -ItemType Directory -Path $resolvedEvidence -Force | Out-Null
$backupPath = Join-Path $resolvedEvidence "$timestamp-$Label-instance.cfg"
Copy-Item -LiteralPath $resolvedConfig -Destination $backupPath

$normalizedJavaPath = $resolvedJava.Replace('\', '/')
$joinedArguments = $JvmArgument -join ' '
$updatedLines = foreach ($line in $lines) {
    if ($line -like 'JavaPath=*') {
        "JavaPath=$normalizedJavaPath"
    } elseif ($line -like 'JvmArgs=*') {
        "JvmArgs=`"$joinedArguments`""
    } else {
        $line
    }
}

[System.IO.File]::WriteAllLines(
    $resolvedConfig,
    $updatedLines,
    [System.Text.UTF8Encoding]::new($false)
)

$manifest = [ordered]@{
    timestamp = [DateTimeOffset]::Now.ToString('o')
    label = $Label
    instanceConfig = $resolvedConfig
    priorConfigBackup = $backupPath
    javaPath = $normalizedJavaPath
    javaExecutableSha256 = (Get-FileHash -LiteralPath $javaExecutable -Algorithm SHA256).Hash
    javaVersion = $javaVersion
    jvmArguments = @($JvmArgument)
    instanceConfigSha256 = (Get-FileHash -LiteralPath $resolvedConfig -Algorithm SHA256).Hash
}
$manifestPath = Join-Path $resolvedEvidence "$timestamp-$Label-profile.json"
$manifest | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $manifestPath -Encoding utf8NoBOM

[pscustomobject]@{
    Label = $Label
    JavaPath = $normalizedJavaPath
    JavaVersion = $javaVersion
    JvmArguments = $joinedArguments
    Manifest = $manifestPath
}
