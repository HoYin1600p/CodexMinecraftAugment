[CmdletBinding()]
param(
    [string]$RepositoryRoot = '',
    [string]$RuntimeRoot = '',
    [string]$GameRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$root = if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
} else {
    (Resolve-Path $RepositoryRoot).Path
}
if (-not (Test-Path -LiteralPath (Join-Path $root 'updates\manifest.json') -PathType Leaf)) {
    throw "Not a CMA repository: $root"
}

. (Join-Path $root 'scripts\cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot 'CmaHistoryPrivacy.Common.ps1')
Assert-CmaHistoryPrivacy -RepositoryRoot $root
if ([string]::IsNullOrWhiteSpace($RuntimeRoot)) {
    $RuntimeRoot = Get-CmaRuntimeRoot
} else {
    $RuntimeRoot = [System.IO.Path]::GetFullPath($RuntimeRoot)
}

function Test-CmaFilePrefix {
    param(
        [Parameter(Mandatory = $true)][string]$PrefixPath,
        [Parameter(Mandatory = $true)][string]$FullPath
    )
    $prefix = [System.IO.File]::Open($PrefixPath, 'Open', 'Read', 'ReadWrite')
    $full = [System.IO.File]::Open($FullPath, 'Open', 'Read', 'ReadWrite')
    try {
        if ($prefix.Length -gt $full.Length) { return $false }
        $prefixBuffer = New-Object byte[] 65536
        $fullBuffer = New-Object byte[] 65536
        while (($prefixRead = $prefix.Read($prefixBuffer, 0, $prefixBuffer.Length)) -gt 0) {
            $fullRead = $full.Read($fullBuffer, 0, $prefixRead)
            if ($fullRead -ne $prefixRead) { return $false }
            for ($index = 0; $index -lt $prefixRead; $index++) {
                if ($prefixBuffer[$index] -ne $fullBuffer[$index]) { return $false }
            }
        }
        return $true
    } finally {
        $prefix.Dispose()
        $full.Dispose()
    }
}

function Add-CmaFileSuffix {
    param(
        [Parameter(Mandatory = $true)][string]$SourcePath,
        [Parameter(Mandatory = $true)][string]$DestinationPath,
        [Parameter(Mandatory = $true)][long]$Offset
    )
    $source = [System.IO.File]::Open($SourcePath, 'Open', 'Read', 'ReadWrite')
    $destination = [System.IO.File]::Open($DestinationPath, 'Append', 'Write', 'Read')
    try {
        $null = $source.Seek($Offset, [System.IO.SeekOrigin]::Begin)
        $source.CopyTo($destination)
        $destination.Flush($true)
    } finally {
        $source.Dispose()
        $destination.Dispose()
    }
}

$historyRoot = Get-CmaHistoryRoot -RepositoryRoot $root
$destinationInstances = Join-Path $historyRoot 'instances'
[System.IO.Directory]::CreateDirectory($destinationInstances) | Out-Null

$sourceInstances = @()
if (-not [string]::IsNullOrWhiteSpace($GameRoot)) {
    $instanceKey = Split-Path -Leaf (Get-CmaInstanceRuntimeDirectory -GameRoot $GameRoot)
    $sourceInstances = @(Get-Item -LiteralPath (Join-Path (Join-Path $RuntimeRoot 'instances') $instanceKey) -ErrorAction SilentlyContinue)
} else {
    $sourceRoot = Join-Path $RuntimeRoot 'instances'
    if (Test-Path -LiteralPath $sourceRoot -PathType Container) {
        $sourceInstances = @(Get-ChildItem -LiteralPath $sourceRoot -Directory |
            Where-Object { $_.Name -match '^[0-9a-f]{64}$' })
    }
}

$results = @()
foreach ($sourceInstance in $sourceInstances) {
    $sourceAudit = Join-Path $sourceInstance.FullName 'audit.jsonl'
    if (-not (Test-Path -LiteralPath $sourceAudit -PathType Leaf)) { continue }

    $destinationDirectory = Join-Path $destinationInstances $sourceInstance.Name
    [System.IO.Directory]::CreateDirectory($destinationDirectory) | Out-Null
    $destinationAudit = Join-Path $destinationDirectory 'audit.jsonl'
    $sourceLength = (Get-Item -LiteralPath $sourceAudit).Length
    $operation = 'unchanged'

    if (-not (Test-Path -LiteralPath $destinationAudit -PathType Leaf)) {
        Copy-Item -LiteralPath $sourceAudit -Destination $destinationAudit
        $operation = 'copied'
    } else {
        $destinationLength = (Get-Item -LiteralPath $destinationAudit).Length
        if ($destinationLength -lt $sourceLength -and
                (Test-CmaFilePrefix -PrefixPath $destinationAudit -FullPath $sourceAudit)) {
            Add-CmaFileSuffix -SourcePath $sourceAudit -DestinationPath $destinationAudit -Offset $destinationLength
            $operation = 'extended'
        } elseif ($sourceLength -le $destinationLength -and
                (Test-CmaFilePrefix -PrefixPath $sourceAudit -FullPath $destinationAudit)) {
            $operation = 'already_retained'
        } else {
            $sourceHash = (Get-FileHash -LiteralPath $sourceAudit -Algorithm SHA256).Hash.ToLowerInvariant()
            $imports = Join-Path $destinationDirectory 'imports'
            [System.IO.Directory]::CreateDirectory($imports) | Out-Null
            $importPath = Join-Path $imports ($sourceHash + '-audit.jsonl')
            if (-not (Test-Path -LiteralPath $importPath -PathType Leaf)) {
                Copy-Item -LiteralPath $sourceAudit -Destination $importPath
                $operation = 'preserved_divergent_import'
            } else {
                $operation = 'divergent_import_already_retained'
            }
        }
    }

    $registryPath = Join-Path $sourceInstance.FullName 'runtime\bridge-instance.json'
    if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
        try {
            $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
            $metadata = [ordered]@{
                schemaVersion = 1
                instanceKey = $sourceInstance.Name
                instanceId = [string]$registry.instanceId
                gameRoot = [string]$registry.gameRoot
                synchronizedAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
            }
            [System.IO.File]::WriteAllText(
                (Join-Path $destinationDirectory 'instance.json'),
                (($metadata | ConvertTo-Json -Depth 10) + [Environment]::NewLine),
                [System.Text.UTF8Encoding]::new($false)
            )
        } catch {
            # An old or partially written registry must not prevent audit retention.
        }
    }

    $results += [ordered]@{
        instanceKey = $sourceInstance.Name
        operation = $operation
        sourceBytes = $sourceLength
        retainedBytes = (Get-Item -LiteralPath $destinationAudit).Length
        destination = $destinationAudit
    }
}

[ordered]@{
    schemaVersion = 1
    historyRoot = $historyRoot
    outsideRepository = $true
    synchronized = $results.Count
    instances = $results
} | ConvertTo-Json -Depth 20
