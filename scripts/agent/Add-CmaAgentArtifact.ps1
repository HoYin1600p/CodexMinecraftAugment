[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Path,
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Description
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

$session = Get-CmaActiveSession
$source = (Resolve-Path -LiteralPath $Path).Path
$stamp = [DateTimeOffset]::UtcNow.ToString('yyyy-MM-ddTHH-mm-ss.fffZ')
$leaf = ConvertTo-CmaSafeName -Value (Split-Path -Leaf $source) -MaximumLength 100
$destination = Join-Path $session.sessionDirectory (Join-Path 'artifacts' ($stamp + '-' + $leaf))

if (Test-Path -LiteralPath $source -PathType Container) {
    Copy-Item -LiteralPath $source -Destination $destination -Recurse
    $files = Get-ChildItem -LiteralPath $destination -File -Recurse | ForEach-Object {
        [ordered]@{
            path = Get-CmaRelativePath -BasePath $destination -Path $_.FullName
            bytes = $_.Length
            sha256 = Get-CmaFileSha256 -Path $_.FullName
        }
    }
    $artifactData = @{
        sourcePath = $source
        archivePath = 'artifacts/' + (Split-Path -Leaf $destination)
        directory = $true
        files = @($files)
    }
} else {
    Copy-Item -LiteralPath $source -Destination $destination
    $item = Get-Item -LiteralPath $destination
    $artifactData = @{
        sourcePath = $source
        archivePath = 'artifacts/' + (Split-Path -Leaf $destination)
        directory = $false
        bytes = $item.Length
        sha256 = Get-CmaFileSha256 -Path $destination
    }
}

Write-CmaAgentEventInternal -Type 'artifact' -Message $Description -Data $artifactData
Write-Output "Retained artifact: $destination"
