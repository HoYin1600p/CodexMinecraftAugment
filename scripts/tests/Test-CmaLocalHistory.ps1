[CmdletBinding()]
param([string]$RepositoryRoot = '')

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
} else {
    (Resolve-Path $RepositoryRoot).Path
}

function Assert-CmaHistoryTest {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

$temporaryRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-local-history-' + [Guid]::NewGuid().ToString('N'))
$gameRoot = Join-Path $temporaryRoot 'PrismLauncher\instances\test\.minecraft'
$runtimeRoot = Join-Path $temporaryRoot 'runtime'
. (Join-Path $root 'scripts/history/CmaHistoryPrivacy.Common.ps1')
$expectedHistory = Get-CmaHistoryRoot -RepositoryRoot $root
$historyInstances = Join-Path $expectedHistory 'instances'
$destinationInstance = ''
New-Item -ItemType Directory -Path $gameRoot -Force | Out-Null
try {
    . (Join-Path $root 'scripts\cma-runtime-paths.ps1')
    $instanceKey = Split-Path -Leaf (Get-CmaInstanceRuntimeDirectory -GameRoot $gameRoot)
    $sourceInstance = Join-Path (Join-Path $runtimeRoot 'instances') $instanceKey
    $destinationInstance = Join-Path $historyInstances $instanceKey
    New-Item -ItemType Directory -Path $sourceInstance -Force | Out-Null
    [System.IO.File]::WriteAllText(
        (Join-Path $sourceInstance 'audit.jsonl'),
        "{`"step`":1}`n",
        [System.Text.UTF8Encoding]::new($false)
    )

    $first = (& (Join-Path $root 'scripts\history\Sync-CmaLocalAuditHistory.ps1') `
        -RepositoryRoot $root -RuntimeRoot $runtimeRoot -GameRoot $gameRoot) | ConvertFrom-Json
    Assert-CmaHistoryTest ($first.synchronized -eq 1) 'Initial audit synchronization did not retain one instance.'
    Assert-CmaHistoryTest ([string]$first.instances[0].operation -eq 'copied') 'Initial audit was not copied.'

    [System.IO.File]::AppendAllText(
        (Join-Path $sourceInstance 'audit.jsonl'),
        "{`"step`":2}`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    $second = (& (Join-Path $root 'scripts\history\Sync-CmaLocalAuditHistory.ps1') `
        -RepositoryRoot $root -RuntimeRoot $runtimeRoot -GameRoot $gameRoot) | ConvertFrom-Json
    Assert-CmaHistoryTest ([string]$second.instances[0].operation -eq 'extended') 'A source suffix was not appended safely.'
    Assert-CmaHistoryTest (@(Get-Content -LiteralPath (Join-Path $destinationInstance 'audit.jsonl')).Count -eq 2) `
        'The retained audit does not contain both source records.'

    [System.IO.File]::WriteAllText(
        (Join-Path $sourceInstance 'audit.jsonl'),
        "{`"branch`":true}`n",
        [System.Text.UTF8Encoding]::new($false)
    )
    $third = (& (Join-Path $root 'scripts\history\Sync-CmaLocalAuditHistory.ps1') `
        -RepositoryRoot $root -RuntimeRoot $runtimeRoot -GameRoot $gameRoot) | ConvertFrom-Json
    Assert-CmaHistoryTest `
        ([string]$third.instances[0].operation -eq 'preserved_divergent_import') `
        'A divergent legacy audit was not preserved as a separate private import.'

    $registration = (& (Join-Path $root 'scripts\history\Register-CmaInstanceHistory.ps1') `
        -RepositoryRoot $root -RuntimeRoot $runtimeRoot -GameRoot $gameRoot) | ConvertFrom-Json
    $pointerText = (Get-Content -LiteralPath $registration.pointer -Raw).Trim()
    Assert-CmaHistoryTest $registration.registered 'Instance history registration did not complete.'
    Assert-CmaHistoryTest ($pointerText -eq $expectedHistory) `
        'The instance pointer did not target the verified external history root.'
    Assert-CmaHistoryTest ((Get-Content -LiteralPath $registration.runtimePointer -Raw).Trim() -eq $expectedHistory) `
        'The runtime pointer did not target the same external directory.'

    Assert-CmaHistoryTest (-not $expectedHistory.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) 'History is repository-local.'
    Assert-CmaHistoryTest (@(& git -C $root ls-files -- '.cma-local-history').Count -eq 0) `
        'Private CMA history is tracked by Git.'

    [ordered]@{
        valid = $true
        instanceKey = $instanceKey
        initialOperation = [string]$first.instances[0].operation
        extensionOperation = [string]$second.instances[0].operation
        divergenceOperation = [string]$third.instances[0].operation
        pointer = $registration.pointer
    } | ConvertTo-Json -Depth 10
} finally {
    $fullTemporary = [System.IO.Path]::GetFullPath($temporaryRoot)
    $systemTemporary = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
    if ($fullTemporary.StartsWith($systemTemporary, [StringComparison]::OrdinalIgnoreCase) -and
            (Test-Path -LiteralPath $fullTemporary)) {
        Remove-Item -LiteralPath $fullTemporary -Recurse -Force
    }
    if (-not [string]::IsNullOrWhiteSpace($destinationInstance)) {
        $expectedHistoryPrefix = [System.IO.Path]::GetFullPath($historyInstances).TrimEnd('\', '/') + [System.IO.Path]::DirectorySeparatorChar
        $fullDestination = [System.IO.Path]::GetFullPath($destinationInstance)
        if ($fullDestination.StartsWith($expectedHistoryPrefix, [StringComparison]::OrdinalIgnoreCase) -and
                (Test-Path -LiteralPath $fullDestination)) {
            Remove-Item -LiteralPath $fullDestination -Recurse -Force
        }
    }
}
