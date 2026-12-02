[CmdletBinding()]
param(
    # Prism instance names (comma list under pwsh -File); each must already be running with its bridge up.
    [Parameter(Mandatory = $true)][string[]]$InstanceName,
    [Parameter(Mandatory = $true)][string]$Address,
    [string]$PrismRoot = '',
    # Proxies such as Velocity refuse a second login from the same address within a few seconds.
    [int]$StaggerSeconds = 15,
    [int]$TimeoutSeconds = 180,
    [switch]$Json
)

# Joins several clients to one local or private server one after the other: waits for each bridge, connects with
# screen.connect waitForWorld (fails at once with the server's reason on a disconnect) and waits StaggerSeconds before
# the next client. Exit code 0 when every client reached the world, 1 otherwise.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
$InstanceName = @(Split-CmaListParameter $InstanceName)
if ($InstanceName.Count -eq 0) { throw 'Give at least one instance name.' }
if ($StaggerSeconds -lt 0 -or $TimeoutSeconds -lt 10) { throw 'StaggerSeconds must be 0 or more and TimeoutSeconds at least 10.' }
$cli = Join-Path $PSScriptRoot 'cma-cli.ps1'
$prismArgs = if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { @{ PrismRoot = $PrismRoot } } else { @{} }

function Wait-CmaBridge([string]$Instance, [int]$Seconds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    do {
        try {
            & $cli -InstanceName $Instance @prismArgs status *> $null
            return $true
        } catch {
        }
        Start-Sleep -Seconds 3
    } while ((Get-Date) -lt $deadline)
    return $false
}

$results = @()
for ($index = 0; $index -lt $InstanceName.Count; $index++) {
    $instance = $InstanceName[$index]
    if ($index -gt 0 -and $StaggerSeconds -gt 0) { Start-Sleep -Seconds $StaggerSeconds }
    if (-not (Wait-CmaBridge $instance $TimeoutSeconds)) {
        $results += [pscustomobject]@{ instance = $instance; joined = $false; message = 'The CMA bridge did not answer'; disconnect = '' }
        continue
    }
    $timeoutTicks = $TimeoutSeconds * 20
    $arguments = @{ address = $Address; waitForWorld = $true; timeoutTicks = $timeoutTicks } | ConvertTo-Json -Compress
    $raw = ''
    $errorText = ''
    try {
        $raw = & $cli -InstanceName $instance @prismArgs invoke -Action screen.connect -ArgumentsJson $arguments -TimeoutTicks $timeoutTicks -WallTimeoutSeconds ($TimeoutSeconds + 30) 2>&1 | Out-String
    } catch {
        $errorText = $_.Exception.Message
    }
    $result = $null
    if (-not [string]::IsNullOrWhiteSpace($raw)) {
        try { $result = $raw | ConvertFrom-Json -Depth 64 } catch { }
    }
    $joined = $null -ne $result -and $null -ne $result.PSObject.Properties['status'] -and $result.status -eq 'SUCCEEDED'
    $disconnect = ''
    if ($null -ne $result -and $null -ne $result.PSObject.Properties['data'] -and $null -ne $result.data) {
        $wait = $result.data.PSObject.Properties['wait_world']
        if ($null -ne $wait -and $null -ne $wait.Value -and $null -ne $wait.Value.PSObject.Properties['disconnect'] -and $null -ne $wait.Value.disconnect) {
            $disconnect = [string]$wait.Value.disconnect
        }
    }
    $message = if ($null -ne $result -and $null -ne $result.PSObject.Properties['message']) {
        [string]$result.message
    } elseif (-not [string]::IsNullOrWhiteSpace($errorText)) {
        $errorText
    } else {
        ($raw.Trim() -split "`r?`n" | Select-Object -Last 1)
    }
    $results += [pscustomobject]@{ instance = $instance; joined = $joined; message = $message; disconnect = $disconnect }
}

if ($Json) { $results | ConvertTo-Json -Depth 8 -AsArray }
else { $results | Format-Table -AutoSize | Out-String | Write-Output }
if (@($results | Where-Object { -not $_.joined }).Count -gt 0) { exit 1 }
exit 0
