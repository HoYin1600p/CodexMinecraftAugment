[CmdletBinding()]
param()

# Unit tests of the Prism launcher-log reader (scripts/cma-prism-log.ps1) with lines Prism 10 wrote when it could not
# resolve an instance's components.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-prism-log.ps1')

function Assert-That([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
}

$resolveFailed = '1334772.643 Debug: [launcher.instance.profile] "Test Fabric Instance" | Component list update/resolve task failed. Reason: "Component metadata update task failed while downloading from remote server:\nCould not download metadata for net.minecraft 26.2. Please check your internet connection." (unknown:0)'
$other = '1334772.700 Debug: [launcher.instance.profile] "Test NeoForge Instance" | Component list update/resolve task failed. Reason: "x" (unknown:0)'
$noise = @(
    '1334771.940 Debug: [launcher.instance.profile.resolve] "Test Fabric Instance" | Remote loading is being run for "net.minecraft" (unknown:0)',
    '1334772.557 Warning: Checksum mismatch for URL: "https://meta.prismlauncher.org/v1/net.minecraft/26.2.json" (unknown:0)'
) -join "`n"

$hit = Find-CmaPrismLaunchFailure -Text ($noise + "`n" + $resolveFailed) -InstanceNames @('Test Fabric Instance', 'Test Fabric Instance')
Assert-That ($null -ne $hit) 'a component resolve failure for the instance is found'
Assert-That ($hit.reason -like 'Component metadata update task failed*net.minecraft 26.2*') "the reason carries Prism's message: $($hit.reason)"
Assert-That ($hit.reason -notmatch '\(unknown:0\)') 'the Qt source suffix is removed'
Assert-That ($null -eq (Find-CmaPrismLaunchFailure -Text ($noise + "`n" + $other) -InstanceNames @('Test Fabric Instance'))) 'another instance''s failure is ignored'
Assert-That ($null -eq (Find-CmaPrismLaunchFailure -Text $noise -InstanceNames @('Test Fabric Instance'))) 'progress lines and warnings alone are not a failure'
$aborted = '1.0 Info: "Test Fabric Instance" | Launch aborted by the user (unknown:0)'
Assert-That ((Find-CmaPrismLaunchFailure -Text $aborted -InstanceNames @('Test Fabric Instance')).reason -like 'Launch aborted*') 'an aborted launch is reported'

# Offset reads only what was appended after the launch request, with shared access.
$dir = Join-Path ([System.IO.Path]::GetTempPath()) ("cma-prism-log-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path (Join-Path $dir 'logs') | Out-Null
try {
    $log = Get-CmaPrismLogPath -PrismRoot $dir
    Assert-That ((Get-CmaPrismLogOffset -Path $log) -eq 0) 'a missing log has offset 0'
    [System.IO.File]::WriteAllText($log, $other + "`n")
    $offset = Get-CmaPrismLogOffset -Path $log
    $share = [System.IO.File]::Open($log, [System.IO.FileMode]::Append, [System.IO.FileAccess]::Write, [System.IO.FileShare]::ReadWrite)
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($resolveFailed + "`n")
        $share.Write($bytes, 0, $bytes.Length); $share.Flush()
        $since = Read-CmaPrismLogSince -Path $log -Offset $offset
        Assert-That ($since -like '*Test Fabric Instance*' -and $since -notlike '*Test NeoForge Instance*') 'only lines after the offset are read while Prism holds the file open'
    } finally { $share.Dispose() }
    Assert-That ((Read-CmaPrismLogSince -Path $log -Offset 999999) -like '*Test NeoForge Instance*') 'an offset past the end (rotated log) rereads from the start'
} finally {
    [System.IO.Directory]::Delete($dir, $true)
}
Write-Output 'CMA Prism launcher log test passed.'
exit 0
