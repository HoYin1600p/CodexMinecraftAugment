[CmdletBinding()]
param(
    # JSON manifest describing the campaign instances (key, name, launchName, gameRoot or gameSubdir, worldDirectory, port, spawn)
    # and optional campaign settings (campaignId, profilePrefix, cmaJar, benchmarkJar, benchmarkJarPattern, requiredModPatterns, setupCommands).
    [Parameter(Mandatory = $true)]
    [string]$ManifestPath,
    [ValidateSet('Full', 'PreGenerate', 'Benchmark')]
    [string]$Stage = 'Full',
    [string]$RuntimeDirectory = '',
    [string]$CampaignId = '',
    [string]$PrismRoot = '',
    [string]$PrismLauncherPath = '',
    [string]$CmaJar = '',
    [string]$BenchmarkJar = '',
    [string[]]$InstanceKeys = @(),
    [ValidateRange(1, 20)][int]$TrialsPerCondition = 5,
    [Alias('EnabledOnly')]
    [switch]$FlightOnly,
    [switch]$ShadersEnabled,
    [switch]$ValidateOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'This benchmark campaign runner is Windows-only; it depends on Win32 window, process or companion APIs.' }
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
# Under pwsh -File "a,b" arrives as one string.
$InstanceKeys = @(Split-CmaListParameter $InstanceKeys)
. (Join-Path $PSScriptRoot '..\cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot '..\cma-platform.ps1')

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (-not (Test-Path -LiteralPath $ManifestPath -PathType Leaf)) {
    throw "Campaign manifest not found: $ManifestPath"
}
$manifest = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json -AsHashtable
if ($null -eq $manifest -or -not $manifest.ContainsKey('instances') -or @($manifest.instances).Count -eq 0) {
    throw "Campaign manifest must define a non-empty 'instances' array: $ManifestPath"
}

function Assert-SafeCampaignIdentifier {
    param(
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Value,
        [Parameter(Mandatory = $true)][string]$Label
    )
    if ([string]::IsNullOrWhiteSpace($Value) -or
            $Value -notmatch '\A[A-Za-z0-9][A-Za-z0-9._-]{0,127}\z' -or
            $Value.Contains('..') -or
            $Value.EndsWith('.')) {
        throw "$Label '$Value' must be a filename-safe single identifier (letters, digits, '.', '_', '-', no trailing '.', path separators, or '..')."
    }
    $baseName = ($Value -split '\.', 2)[0]
    if ($baseName -match '\A(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])\z') {
        throw "$Label '$Value' uses a reserved Windows device name ('$baseName')."
    }
    return $Value
}

function Assert-NoReparsePointUnderRoot {
    param(
        [Parameter(Mandatory = $true)][string]$ParentFull,
        [Parameter(Mandatory = $true)][string]$CandidateFull,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $parentItem = Get-Item -LiteralPath $ParentFull -Force -ErrorAction SilentlyContinue
    if ($null -ne $parentItem -and (($parentItem.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw "$Label parent directory '$ParentFull' is a reparse point (junction or symlink), which is not allowed."
    }
    $relative = $CandidateFull.Substring($ParentFull.Length).TrimStart('\', '/')
    if ([string]::IsNullOrWhiteSpace($relative)) { return }
    $current = $ParentFull
    foreach ($segment in ($relative -split '[\\/]')) {
        if ([string]::IsNullOrWhiteSpace($segment)) { continue }
        $current = Join-Path $current $segment
        $item = Get-Item -LiteralPath $current -Force -ErrorAction SilentlyContinue
        if ($null -ne $item -and (($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) -ne 0)) {
            throw "$Label path '$current' traverses a reparse point (junction or symlink), which is not allowed."
        }
    }
}

function Assert-PathUnderRoot {
    param(
        [Parameter(Mandatory = $true)][string]$ParentRoot,
        [Parameter(Mandatory = $true)][string]$CandidatePath,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $parentFull = [System.IO.Path]::GetFullPath($ParentRoot).TrimEnd('\', '/')
    $candidateFull = [System.IO.Path]::GetFullPath($CandidatePath)
    $prefix = $parentFull + [System.IO.Path]::DirectorySeparatorChar
    if (-not $candidateFull.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$Label path '$candidateFull' escapes its parent directory '$parentFull'."
    }
    Assert-NoReparsePointUnderRoot -ParentFull $parentFull -CandidateFull $candidateFull -Label $Label
    return $candidateFull
}

function Resolve-CampaignDefaultRuntimeDirectory {
    param([Parameter(Mandatory = $true)][string]$CampaignRunId)
    $remote = (& git -C $repositoryRoot remote get-url origin 2>$null | Out-String).Trim()
    $identity = $remote -replace '\.git$', ''
    if ($identity -match '^git@([^:]+):(.+)$') { $identity = 'https://' + $Matches[1] + '/' + $Matches[2] }
    if ($identity -match '^https?://') {
        $uri = [UriBuilder]::new($identity)
        $uri.UserName = ''; $uri.Password = ''; $uri.Query = ''; $uri.Fragment = ''
        $identity = $uri.Uri.AbsoluteUri.TrimEnd('/')
    }
    $repoName = if ($remote) { ($identity -split '/')[-1] } else { Split-Path $repositoryRoot -Leaf }
    if ($repoName -notmatch '\A[A-Za-z0-9._-]+\z') { throw 'Remote repository name cannot safely name a shadow workspace.' }
    $base = if (-not [string]::IsNullOrWhiteSpace($env:CMA_CODEX_WORKSPACES_ROOT)) {
        $env:CMA_CODEX_WORKSPACES_ROOT
    } elseif (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
        Join-Path $env:LOCALAPPDATA 'codex-workspaces'
    } else {
        throw 'LOCALAPPDATA is not set; set CMA_CODEX_WORKSPACES_ROOT or pass -RuntimeDirectory.'
    }
    $workspace = Join-Path $base $repoName
    for ($ancestor = [System.IO.Path]::GetFullPath($workspace); $ancestor; $ancestor = Split-Path -Parent $ancestor) {
        if (Test-Path -LiteralPath (Join-Path $ancestor '.git')) { throw 'A shadow workspace cannot live inside a Git repository.' }
        if ((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
            throw 'Shadow workspace ancestors must not be symlinks or junctions.'
        }
    }
    $markerPath = Join-Path $workspace 'workspace-identity.json'
    if (Test-Path -LiteralPath $markerPath -PathType Leaf) {
        $marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json
        if ($marker.repositoryName -cne $repoName -or $marker.remoteIdentity -cne $identity) {
            throw 'Shadow workspace identity collision; choose a distinct external workspace.'
        }
    } elseif (Test-Path -LiteralPath $workspace) {
        throw 'Existing shadow workspace has no identity marker; verify it before use.'
    }
    $operationalRoot = Join-Path $workspace 'logs\campaign-runtime'
    $candidate = Join-Path $operationalRoot $CampaignRunId
    return (Assert-PathUnderRoot -ParentRoot $operationalRoot -CandidatePath $candidate -Label 'Default runtime directory')
}

$runId = Assert-SafeCampaignIdentifier -Label 'CampaignId' -Value $(if (-not [string]::IsNullOrWhiteSpace($CampaignId)) {
    $CampaignId.Trim()
} elseif ($manifest.ContainsKey('campaignId') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.campaignId)) {
    ([string]$manifest.campaignId).Trim()
} else {
    "benchmark-campaign-$([DateTimeOffset]::UtcNow.ToString('yyyyMMdd'))"
})
$profilePrefix = if ($manifest.ContainsKey('profilePrefix') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.profilePrefix)) {
    ([string]$manifest.profilePrefix).Trim()
} else {
    'campaign'
}
$manifestSetupCommands = if ($manifest.ContainsKey('setupCommands') -and $null -ne $manifest.setupCommands) {
    @($manifest.setupCommands | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
} else {
    @()
}
$requiredModPatterns = if ($manifest.ContainsKey('requiredModPatterns') -and $null -ne $manifest.requiredModPatterns) {
    @($manifest.requiredModPatterns | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
} else {
    @()
}
$benchmarkJarPattern = if ($manifest.ContainsKey('benchmarkJarPattern') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.benchmarkJarPattern)) {
    ([string]$manifest.benchmarkJarPattern).Trim()
} else {
    ''
}

$useDefaultRuntimeDirectory = [string]::IsNullOrWhiteSpace($RuntimeDirectory)
if ($useDefaultRuntimeDirectory) {
    $RuntimeDirectory = Resolve-CampaignDefaultRuntimeDirectory -CampaignRunId $runId
}
$RuntimeDirectory = [System.IO.Path]::GetFullPath($RuntimeDirectory)
$statePath = Join-Path $RuntimeDirectory 'state.json'
$eventPath = Join-Path $RuntimeDirectory 'events.jsonl'
$resolvedPrismRoot = [System.IO.Path]::GetFullPath($(if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) {
    $PrismRoot
} else {
    Get-CmaDefaultPrismRoot
}))
$prismInstances = Join-Path $resolvedPrismRoot 'instances'
$prismLauncher = if (-not [string]::IsNullOrWhiteSpace($PrismLauncherPath)) {
    $PrismLauncherPath
} else {
    @(Get-CmaPrismLauncherCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf }) | Select-Object -First 1
}
if ([string]::IsNullOrWhiteSpace($prismLauncher) -or -not (Test-Path -LiteralPath $prismLauncher -PathType Leaf)) {
    throw 'Prism Launcher executable not found; supply -PrismLauncherPath explicitly.'
}

function Resolve-CampaignArtifactPath {
    param([string]$RawPath)
    if ([string]::IsNullOrWhiteSpace($RawPath)) { return '' }
    if ([System.IO.Path]::IsPathRooted($RawPath)) { return [System.IO.Path]::GetFullPath($RawPath) }
    return [System.IO.Path]::GetFullPath((Join-Path $repositoryRoot $RawPath))
}

$expectedCmaHash = ''
if (-not [string]::IsNullOrWhiteSpace($CmaJar)) {
    $resolvedCmaJar = Resolve-CampaignArtifactPath $CmaJar
    if (-not (Test-Path -LiteralPath $resolvedCmaJar -PathType Leaf)) {
        throw "Specified -CmaJar does not exist: $resolvedCmaJar"
    }
    $expectedCmaHash = (Get-FileHash -LiteralPath $resolvedCmaJar -Algorithm SHA256).Hash.ToUpperInvariant()
} elseif ($manifest.ContainsKey('cmaJar') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.cmaJar)) {
    $resolvedCmaJar = Resolve-CampaignArtifactPath ([string]$manifest.cmaJar)
    if (-not (Test-Path -LiteralPath $resolvedCmaJar -PathType Leaf)) {
        throw "Manifest cmaJar does not exist: $resolvedCmaJar"
    }
    $expectedCmaHash = if ($manifest.ContainsKey('cmaSha256') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.cmaSha256)) {
        ([string]$manifest.cmaSha256).Trim().ToUpperInvariant()
    } else {
        (Get-FileHash -LiteralPath $resolvedCmaJar -Algorithm SHA256).Hash.ToUpperInvariant()
    }
} else {
    $packageManifestPath = Join-Path $repositoryRoot 'updates/manifest.json'
    if (-not (Test-Path -LiteralPath $packageManifestPath -PathType Leaf)) {
        throw 'No -CmaJar or manifest cmaJar specified and updates/manifest.json is unavailable; pass -CmaJar explicitly.'
    }
    $packageManifest = Get-Content -LiteralPath $packageManifestPath -Raw | ConvertFrom-Json -AsHashtable
    if ($null -eq $packageManifest -or -not $packageManifest.ContainsKey('mod') -or
            [string]::IsNullOrWhiteSpace([string]$packageManifest.mod.jarPath) -or
            [string]::IsNullOrWhiteSpace([string]$packageManifest.mod.sha256)) {
        throw 'updates/manifest.json does not define a pinned mod.jarPath and mod.sha256; pass -CmaJar explicitly.'
    }
    $resolvedCmaJar = Resolve-CampaignArtifactPath ([string]$packageManifest.mod.jarPath)
    $expectedCmaHash = ([string]$packageManifest.mod.sha256).Trim().ToUpperInvariant()
}

$expectedBenchmarkHash = ''
if (-not [string]::IsNullOrWhiteSpace($BenchmarkJar)) {
    $resolvedBenchmarkJar = Resolve-CampaignArtifactPath $BenchmarkJar
    if (-not (Test-Path -LiteralPath $resolvedBenchmarkJar -PathType Leaf)) {
        throw "Specified -BenchmarkJar does not exist: $resolvedBenchmarkJar"
    }
    $expectedBenchmarkHash = (Get-FileHash -LiteralPath $resolvedBenchmarkJar -Algorithm SHA256).Hash.ToUpperInvariant()
} elseif ($manifest.ContainsKey('benchmarkJar') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.benchmarkJar)) {
    $resolvedBenchmarkJar = Resolve-CampaignArtifactPath ([string]$manifest.benchmarkJar)
    if (-not (Test-Path -LiteralPath $resolvedBenchmarkJar -PathType Leaf)) {
        throw "Manifest benchmarkJar does not exist: $resolvedBenchmarkJar"
    }
    $expectedBenchmarkHash = if ($manifest.ContainsKey('benchmarkSha256') -and -not [string]::IsNullOrWhiteSpace([string]$manifest.benchmarkSha256)) {
        ([string]$manifest.benchmarkSha256).Trim().ToUpperInvariant()
    } else {
        (Get-FileHash -LiteralPath $resolvedBenchmarkJar -Algorithm SHA256).Hash.ToUpperInvariant()
    }
} else {
    $resolvedBenchmarkJar = ''
}
$generationChunks = if ($manifest.ContainsKey('generationChunks') -and [int]$manifest.generationChunks -gt 0) {
    [int]$manifest.generationChunks
} else {
    16641
}
$terminalStatuses = @('SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')

function Get-CampaignLaunchArguments {
    param(
        [Parameter(Mandatory = $true)][string]$PrismDataRoot,
        [Parameter(Mandatory = $true)][string]$LaunchName
    )
    return @('--dir', $PrismDataRoot, '--launch', $LaunchName)
}

function New-CampaignLaunchStartInfo {
    param(
        [Parameter(Mandatory = $true)][string]$LauncherPath,
        [Parameter(Mandatory = $true)][string]$PrismDataRoot,
        [Parameter(Mandatory = $true)][string]$LaunchName
    )
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $LauncherPath
    $psi.UseShellExecute = $false
    $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
    $psi.CreateNoWindow = $true
    foreach ($arg in @(Get-CampaignLaunchArguments -PrismDataRoot $PrismDataRoot -LaunchName $LaunchName)) {
        [void]$psi.ArgumentList.Add($arg)
    }
    return $psi
}

$seenInstanceKeys = @{}
$instances = @(foreach ($entry in @($manifest.instances)) {
    if ($null -eq $entry -or -not ($entry -is [System.Collections.IDictionary])) {
        throw 'Each manifest instance entry must be a JSON object.'
    }
    $entryKey = if ($entry.Contains('key') -and $null -ne $entry['key']) { ([string]$entry['key']).Trim() } else { '' }
    $entryName = if ($entry.Contains('name') -and -not [string]::IsNullOrWhiteSpace([string]$entry['name'])) { ([string]$entry['name']).Trim() } else { $entryKey }
    $entryLaunchName = if ($entry.Contains('launchName') -and $null -ne $entry['launchName']) { ([string]$entry['launchName']).Trim() } else { '' }
    if ([string]::IsNullOrWhiteSpace($entryKey) -or [string]::IsNullOrWhiteSpace($entryLaunchName)) {
        throw "Each manifest instance entry must specify non-empty 'key' and 'launchName'."
    }
    $entryKey = Assert-SafeCampaignIdentifier -Label 'Instance key' -Value $entryKey
    $normalizedKey = $entryKey.ToLowerInvariant()
    if ($seenInstanceKeys.ContainsKey($normalizedKey)) {
        throw "Duplicate campaign instance key in manifest: '$entryKey'."
    }
    $seenInstanceKeys[$normalizedKey] = $true

    $entryWorldDir = if ($entry.Contains('worldDirectory') -and $null -ne $entry['worldDirectory']) { ([string]$entry['worldDirectory']).Trim() } else { '' }
    if ([string]::IsNullOrWhiteSpace($entryWorldDir) -or $entryWorldDir -match '[/\\]' -or $entryWorldDir -in '.', '..') {
        throw "Campaign instance '$entryKey' must specify a valid single-folder 'worldDirectory'."
    }

    if (-not $entry.Contains('port') -or $null -eq $entry['port'] -or [string]::IsNullOrWhiteSpace([string]$entry['port'])) {
        throw "Campaign instance '$entryKey' is missing required 'port' (1-65535)."
    }
    $parsedPort = 0
    if (-not [int]::TryParse(([string]$entry['port']).Trim(), [ref]$parsedPort) -or $parsedPort -lt 1 -or $parsedPort -gt 65535) {
        throw "Campaign instance '$entryKey' has invalid port '$($entry['port'])'; expected integer 1-65535."
    }

    if (-not $entry.Contains('spawn') -or $null -eq $entry['spawn']) {
        throw "Campaign instance '$entryKey' is missing required 'spawn' array [x, y, z]."
    }
    $rawSpawn = @($entry['spawn'])
    if ($rawSpawn.Count -ne 3) {
        throw "Campaign instance '$entryKey' 'spawn' must contain exactly 3 integer coordinates [x, y, z] (got $($rawSpawn.Count))."
    }
    $parsedSpawn = @(foreach ($coord in $rawSpawn) {
        $coordInt = 0
        if ($null -eq $coord -or -not [int]::TryParse(([string]$coord).Trim(), [ref]$coordInt)) {
            throw "Campaign instance '$entryKey' 'spawn' contains non-integer coordinate '$coord'."
        }
        $coordInt
    })

    $entryGameRoot = if ($entry.Contains('gameRoot') -and -not [string]::IsNullOrWhiteSpace([string]$entry['gameRoot'])) {
        $rawRoot = [string]$entry['gameRoot']
        if ([System.IO.Path]::IsPathRooted($rawRoot)) { [System.IO.Path]::GetFullPath($rawRoot) } else { [System.IO.Path]::GetFullPath((Join-Path $prismInstances $rawRoot)) }
    } else {
        $instanceDir = Join-Path $prismInstances $entryLaunchName
        $subdir = if ($entry.Contains('gameSubdir') -and -not [string]::IsNullOrWhiteSpace([string]$entry['gameSubdir'])) {
            [string]$entry['gameSubdir']
        } elseif (Test-Path -LiteralPath (Join-Path $instanceDir 'minecraft') -PathType Container) {
            'minecraft'
        } else {
            '.minecraft'
        }
        [System.IO.Path]::GetFullPath((Join-Path $instanceDir $subdir))
    }
    [ordered]@{
        key = $entryKey
        name = $entryName
        launchName = $entryLaunchName
        gameRoot = $entryGameRoot
        worldDirectory = $entryWorldDir
        port = $parsedPort
        spawn = $parsedSpawn
        launchArguments = @(Get-CampaignLaunchArguments -PrismDataRoot $resolvedPrismRoot -LaunchName $entryLaunchName)
        setupCommands = if ($entry.Contains('setupCommands') -and $null -ne $entry['setupCommands']) {
            @($entry['setupCommands'] | ForEach-Object { [string]$_ } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        } else {
            @()
        }
    }
})

if ($InstanceKeys.Count -gt 0) {
    $unknownKeys = @($InstanceKeys | Where-Object { $_ -notin $instances.key })
    if ($unknownKeys.Count -gt 0) {
        throw "Unknown campaign instance key(s): $($unknownKeys -join ', ')"
    }
    $instances = @($instances | Where-Object { $_.key -in $InstanceKeys })
}

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public static class CmaCampaignWindow {
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
}
"@

function Move-FileAtomicReplace {
    param(
        [Parameter(Mandatory = $true)][string]$SourcePath,
        [Parameter(Mandatory = $true)][string]$DestinationPath
    )
    # .NET File.Move(..., overwrite: true) invokes Win32 MoveFileExW(MOVEFILE_REPLACE_EXISTING)
    # directly without PowerShell's Move-Item -Force Delete()-then-MoveTo() window.
    [System.IO.File]::Move($SourcePath, $DestinationPath, $true)
}

function Write-AtomicJson {
    param([string]$Path, $Value)
    $parent = Split-Path -Parent $Path
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$Path.$([Guid]::NewGuid().ToString('N')).tmp"
    try {
        [System.IO.File]::WriteAllText(
            $temporary,
            ($Value | ConvertTo-Json -Depth 50),
            [System.Text.UTF8Encoding]::new($false)
        )
        Move-FileAtomicReplace -SourcePath $temporary -DestinationPath $Path
    } catch {
        Remove-Item -LiteralPath $temporary -Force -ErrorAction SilentlyContinue
        throw
    }
}

function Write-CampaignEvent {
    param([string]$Type, [string]$Message, $Data = $null)
    $checkedEventPath = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $eventPath -Label 'Campaign event log'
    New-Item -ItemType Directory -Path (Split-Path -Parent $checkedEventPath) -Force | Out-Null
    $record = [ordered]@{
        timestamp = [DateTimeOffset]::UtcNow.ToString('o')
        type = $Type
        message = $Message
        data = $Data
    }
    Add-Content -LiteralPath $checkedEventPath -Value ($record | ConvertTo-Json -Depth 50 -Compress) -Encoding UTF8
    Write-Host "[$($record.timestamp)] $Type $Message"
}

function Get-CampaignResumeContext {
    $manifestSha256 = (Get-FileHash -LiteralPath $ManifestPath -Algorithm SHA256).Hash.ToUpperInvariant()
    $targetDescriptors = @($instances | Sort-Object { $_.key } | ForEach-Object {
        [ordered]@{
            key = $_.key
            launchName = $_.launchName
            gameRoot = $_.gameRoot
            worldDirectory = $_.worldDirectory
            port = $_.port
            spawn = @($_.spawn)
        }
    })
    $inputs = [ordered]@{
        manifestSha256 = $manifestSha256
        prismRoot = $resolvedPrismRoot
        cmaSha256 = $expectedCmaHash
        benchmarkSha256 = $expectedBenchmarkHash
        flightOnly = [bool]$FlightOnly
        shadersEnabled = [bool]$ShadersEnabled
        trialsPerCondition = $TrialsPerCondition
        targets = $targetDescriptors
    }
    $canonical = $inputs | ConvertTo-Json -Depth 15 -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($canonical)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $fingerprint = ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToUpperInvariant()
    } finally {
        $sha.Dispose()
    }
    return [ordered]@{
        fingerprint = $fingerprint
        inputs = $inputs
    }
}

function New-CampaignState {
    param($ResumeContext)
    $instanceState = [ordered]@{}
    foreach ($instance in $instances) {
        $instanceState[$instance.key] = [ordered]@{
            preGeneration = 'existing-world-cache'
            preGenerationProgress = 0
            benchmark = 'pending'
            benchmarkResult = ''
            focusCorrections = 0
        }
    }
    return [ordered]@{
        schemaVersion = 2
        createdAt = [DateTimeOffset]::UtcNow.ToString('o')
        updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        resumeFingerprint = $ResumeContext.fingerprint
        inputs = $ResumeContext.inputs
        stackDeployed = $false
        stage = $Stage
        status = 'running'
        instances = $instanceState
    }
}

function Assert-MatchingCleanupAttemptId {
    param(
        [Parameter(Mandatory = $true)]$TargetState,
        [Parameter(Mandatory = $true)]$CleanupRecord,
        [Parameter(Mandatory = $true)][string]$ContextLabel
    )
    if (-not $CleanupRecord.Contains('attemptId') -or -not ($CleanupRecord['attemptId'] -is [string])) {
        throw "$ContextLabel pendingCleanup is missing string 'attemptId'."
    }
    if (-not $TargetState.Contains('benchmarkAttemptId') -or -not ($TargetState['benchmarkAttemptId'] -is [string])) {
        throw "$ContextLabel is missing string 'benchmarkAttemptId'."
    }
    $rawCleanupId = [string]$CleanupRecord['attemptId']
    $rawTargetId = [string]$TargetState['benchmarkAttemptId']
    $null = Assert-SafeCampaignIdentifier -Value $rawCleanupId -Label "$ContextLabel pendingCleanup.attemptId"
    $null = Assert-SafeCampaignIdentifier -Value $rawTargetId -Label "$ContextLabel benchmarkAttemptId"
    if (-not [string]::Equals($rawTargetId, $rawCleanupId, [System.StringComparison]::Ordinal)) {
        throw "$ContextLabel has mismatched benchmarkAttemptId ('$rawTargetId') and pendingCleanup.attemptId ('$rawCleanupId')."
    }
    return $rawCleanupId
}

function Assert-ValidCampaignState {
    param($State, $ResumeContext)
    if ($null -eq $State -or -not ($State -is [System.Collections.IDictionary])) {
        throw "Existing campaign state at '$statePath' is not a JSON object."
    }
    $schemaVer = 0
    if (-not $State.Contains('schemaVersion') -or -not [int]::TryParse([string]$State['schemaVersion'], [ref]$schemaVer) -or $schemaVer -ne 2) {
        throw "Existing campaign state at '$statePath' has unsupported schemaVersion '$($State['schemaVersion'])' (expected 2). Supply a distinct -RuntimeDirectory or -CampaignId."
    }
    $existingFingerprint = if ($State.Contains('resumeFingerprint')) { [string]$State['resumeFingerprint'] } else { '' }
    if ($existingFingerprint -ne $ResumeContext.fingerprint) {
        throw "Existing campaign state at '$statePath' does not match the current manifest, selected targets, Prism root, or artifact hashes (stored=$existingFingerprint, current=$($ResumeContext.fingerprint)). Supply a distinct -RuntimeDirectory or -CampaignId."
    }
    if (-not $State.Contains('stackDeployed') -or -not ($State['stackDeployed'] -is [bool])) {
        throw "Existing campaign state at '$statePath' is missing boolean 'stackDeployed'."
    }
    if (-not $State.Contains('instances') -or -not ($State['instances'] -is [System.Collections.IDictionary])) {
        throw "Existing campaign state at '$statePath' is missing 'instances' object."
    }
    $validPreGen = @('existing-world-cache', 'running', 'complete')
    $validBench = @('pending', 'running', 'cleanup_pending', 'complete')
    foreach ($instance in $instances) {
        if (-not $State['instances'].Contains($instance.key)) {
            throw "Existing campaign state at '$statePath' is missing state entry for selected target '$($instance.key)'."
        }
        $targetState = $State['instances'][$instance.key]
        if ($null -eq $targetState -or -not ($targetState -is [System.Collections.IDictionary])) {
            throw "Existing campaign state at '$statePath' has invalid target record for '$($instance.key)'."
        }
        if (-not $targetState.Contains('preGeneration') -or ([string]$targetState['preGeneration']) -notin $validPreGen) {
            throw "Existing campaign state at '$statePath' has invalid preGeneration status for '$($instance.key)'."
        }
        $preGenProg = -1
        if (-not $targetState.Contains('preGenerationProgress') -or -not [int]::TryParse([string]$targetState['preGenerationProgress'], [ref]$preGenProg) -or $preGenProg -lt 0) {
            throw "Existing campaign state at '$statePath' has invalid preGenerationProgress for '$($instance.key)'."
        }
        $benchStatus = if ($targetState.Contains('benchmark')) { [string]$targetState['benchmark'] } else { '' }
        if ($benchStatus -notin $validBench) {
            throw "Existing campaign state at '$statePath' has invalid benchmark status for '$($instance.key)'."
        }
        if (-not $targetState.Contains('benchmarkResult') -or $null -eq $targetState['benchmarkResult']) {
            throw "Existing campaign state at '$statePath' is missing benchmarkResult for '$($instance.key)'."
        }
        if ($benchStatus -in @('complete', 'cleanup_pending')) {
            $retainedPath = ([string]$targetState['benchmarkResult']).Trim()
            if ([string]::IsNullOrWhiteSpace($retainedPath)) {
                throw "Existing campaign state at '$statePath' marks '$($instance.key)' as '$benchStatus' without a retained benchmarkResult path."
            }
            $retainedFull = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $retainedPath -Label "Retained benchmarkResult for '$($instance.key)'"
            if (-not (Test-Path -LiteralPath $retainedFull -PathType Leaf) -or (Get-Item -LiteralPath $retainedFull).Length -le 0) {
                throw "Existing campaign state at '$statePath' marks '$($instance.key)' as '$benchStatus', but retained benchmarkResult is missing or empty: '$retainedFull'."
            }
        }
        if ($benchStatus -eq 'cleanup_pending') {
            if (-not $targetState.Contains('pendingCleanup') -or $null -eq $targetState['pendingCleanup'] -or -not ($targetState['pendingCleanup'] -is [System.Collections.IDictionary])) {
                throw "Existing campaign state at '$statePath' marks '$($instance.key)' as 'cleanup_pending' without a valid pendingCleanup record."
            }
            $cleanupRec = $targetState['pendingCleanup']
            $cleanupDir = if ($cleanupRec.Contains('resultDirectory')) { [string]$cleanupRec['resultDirectory'] } else { '' }
            if ([string]::IsNullOrWhiteSpace($cleanupDir)) {
                throw "Existing campaign state at '$statePath' pendingCleanup for '$($instance.key)' is missing resultDirectory."
            }
            $checkedCleanupDir = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $cleanupDir -Label "Pending cleanup resultDirectory for '$($instance.key)'"
            $cleanupAttemptId = Assert-MatchingCleanupAttemptId -TargetState $targetState -CleanupRecord $cleanupRec -ContextLabel "Existing campaign state at '$statePath' for '$($instance.key)'"
            if (-not $cleanupRec.Contains('restoreDistantHorizons') -or -not ($cleanupRec['restoreDistantHorizons'] -is [bool])) {
                throw "Existing campaign state at '$statePath' pendingCleanup for '$($instance.key)' is missing boolean 'restoreDistantHorizons'."
            }
            if (-not $cleanupRec.Contains('restoreShaders') -or -not ($cleanupRec['restoreShaders'] -is [bool])) {
                throw "Existing campaign state at '$statePath' pendingCleanup for '$($instance.key)' is missing boolean 'restoreShaders'."
            }
            if ([bool]$cleanupRec['restoreShaders'] -and (-not $cleanupRec.Contains('initialShadersEnabled') -or -not ($cleanupRec['initialShadersEnabled'] -is [bool]))) {
                throw "Existing campaign state at '$statePath' pendingCleanup for '$($instance.key)' requests shader restoration without boolean 'initialShadersEnabled'."
            }
            if (-not $cleanupRec.Contains('logRetained') -or -not ($cleanupRec['logRetained'] -is [bool])) {
                throw "Existing campaign state at '$statePath' pendingCleanup for '$($instance.key)' is missing boolean 'logRetained'."
            }
            if ([bool]$cleanupRec['logRetained']) {
                $checkedLog = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $checkedCleanupDir "latest-$cleanupAttemptId.log") -Label "Retained attempt log for '$($instance.key)'"
                if (-not (Test-Path -LiteralPath $checkedLog -PathType Leaf) -or (Get-Item -LiteralPath $checkedLog).Length -le 0) {
                    throw "Existing campaign state at '$statePath' marks attempt log retained for '$($instance.key)', but file is missing or empty: '$checkedLog'."
                }
            }
        }
        $focusCorr = -1
        if (-not $targetState.Contains('focusCorrections') -or -not [int]::TryParse([string]$targetState['focusCorrections'], [ref]$focusCorr) -or $focusCorr -lt 0) {
            throw "Existing campaign state at '$statePath' has invalid focusCorrections for '$($instance.key)'."
        }
    }
}

function Get-CampaignState {
    param($ResumeContext)
    if (-not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
        return New-CampaignState -ResumeContext $ResumeContext
    }
    $existing = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json -AsHashtable
    Assert-ValidCampaignState -State $existing -ResumeContext $ResumeContext
    return $existing
}

function Save-CampaignState {
    param($State)
    $State.updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
    $checkedStatePath = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $statePath -Label 'Campaign state'
    Write-AtomicJson -Path $checkedStatePath -Value $State
}

function Assert-FileHash {
    param([string]$Path, [string]$Expected)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Required file is missing: $Path"
    }
    $actual = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
    if ($actual -ne $Expected) {
        throw "Unexpected SHA-256 for $Path. Expected $Expected, found $actual."
    }
}

function Get-BridgeHeaders {
    param($Instance)
    $tokenPath = Join-Path $Instance.gameRoot 'config/cma/bridge-token.txt'
    $token = (Get-Content -LiteralPath $tokenPath -Raw).Trim()
    if ($token -notmatch '\A[A-Za-z0-9_-]{43}\z') {
        throw "Malformed bridge token: $tokenPath"
    }
    return @{ Authorization = "Bearer $token"; Accept = 'application/json' }
}

function Invoke-Bridge {
    param($Instance, [string]$Method, [string]$Path, $Body = $null)
    $parameters = @{
        Uri = "http://127.0.0.1:$($Instance.port)$Path"
        Method = $Method
        Headers = Get-BridgeHeaders $Instance
        TimeoutSec = 30
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = $Body | ConvertTo-Json -Depth 50 -Compress
    }
    return Invoke-RestMethod @parameters
}

function Wait-Bridge {
    param($Instance, [int]$TimeoutSeconds = 600)
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        try {
            $status = Invoke-Bridge $Instance GET '/v1/status'
            if ($status.running) { return $status }
        } catch {
            Start-Sleep -Seconds 2
        }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out waiting for the CMA bridge in $($Instance.name)."
}

function Invoke-CmaAction {
    param(
        $Instance,
        [string]$Action,
        $Arguments = ([ordered]@{}),
        [int]$TimeoutTicks = 1200,
        [int]$WallTimeoutSeconds = 600,
        [switch]$MaintainFocus
    )
    $requestId = [Guid]::NewGuid().ToString()
    $body = [ordered]@{
        protocolVersion = 1
        requestId = $requestId
        action = $Action
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $null = Invoke-Bridge $Instance POST '/v1/actions' $body
    Write-CampaignEvent 'action.submit' "$($Instance.name): $Action" @{
        requestId = $requestId
        arguments = $Arguments
        timeoutTicks = $TimeoutTicks
    }
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($WallTimeoutSeconds)
    do {
        if ($MaintainFocus) {
            $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
        }
        $snapshot = Invoke-Bridge $Instance GET "/v1/requests/$requestId"
        if ($null -ne $snapshot.result -and $snapshot.result.status -in $terminalStatuses) {
            Write-CampaignEvent 'action.complete' "$($Instance.name): $Action -> $($snapshot.result.status)" @{
                requestId = $requestId
                result = $snapshot.result
            }
            if ($snapshot.result.status -ne 'SUCCEEDED') {
                throw "$($Instance.name) action $Action failed: $($snapshot.result.message)"
            }
            return $snapshot.result
        }
        Start-Sleep -Seconds $(if ($MaintainFocus) { 1 } else { 2 })
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    try { $null = Invoke-Bridge $Instance POST "/v1/requests/$requestId/cancel" ([ordered]@{}) } catch {}
    throw "$($Instance.name) action $Action exceeded its wall-clock timeout."
}

function Get-MinecraftProcess {
    $matchedProcesses = @(Get-Process -Name java,javaw -ErrorAction SilentlyContinue |
        Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle -like 'Minecraft*1.18.2*' })
    if ($matchedProcesses.Count -gt 1) {
        throw 'More than one Minecraft 1.18.2 window is open; the campaign refuses ambiguous focus control.'
    }
    return $matchedProcesses | Select-Object -First 1
}

function Get-ForegroundProcessId {
    $processId = [uint32]0
    [void][CmaCampaignWindow]::GetWindowThreadProcessId(
        [CmaCampaignWindow]::GetForegroundWindow(),
        [ref]$processId
    )
    return [int]$processId
}

function Set-MinecraftForeground {
    param($Instance, [switch]$AllowCorrection)
    $process = Get-MinecraftProcess
    if ($null -eq $process) {
        throw "No Minecraft window is available for $($Instance.name)."
    }
    if ((Get-ForegroundProcessId) -eq $process.Id) { return $false }
    if (-not $AllowCorrection) {
        throw "$($Instance.name) is not the foreground window."
    }
    for ($attempt = 1; $attempt -le 10; $attempt++) {
        [void][CmaCampaignWindow]::ShowWindowAsync($process.MainWindowHandle, 9)
        [void][CmaCampaignWindow]::SetForegroundWindow($process.MainWindowHandle)
        Start-Sleep -Milliseconds 200
        if ((Get-ForegroundProcessId) -eq $process.Id) {
            Write-CampaignEvent 'focus.restored' "$($Instance.name) restored to foreground." @{
                processId = $process.Id
                attempt = $attempt
            }
            return $true
        }
    }
    throw "Unable to place $($Instance.name) in the foreground."
}

function Start-Instance {
    param($Instance)
    if ($null -ne (Get-MinecraftProcess)) {
        throw 'A Minecraft client is already open; the campaign runs instances sequentially.'
    }
    $launchArgs = @(Get-CampaignLaunchArguments -PrismDataRoot $resolvedPrismRoot -LaunchName $Instance.launchName)
    Write-CampaignEvent 'instance.launch' "Launching $($Instance.name) through Prism." @{
        prismRoot = $resolvedPrismRoot
        launchName = $Instance.launchName
        launchArguments = $launchArgs
    }
    $psi = New-CampaignLaunchStartInfo -LauncherPath $prismLauncher -PrismDataRoot $resolvedPrismRoot -LaunchName $Instance.launchName
    $null = [System.Diagnostics.Process]::Start($psi)
    $null = Wait-Bridge $Instance 900
    $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
}

function Get-Observation {
    param($Instance, [string]$Reason)
    $null = Invoke-CmaAction $Instance 'observe.capture' ([ordered]@{ reason = $Reason }) 1200 180
    return (Invoke-Bridge $Instance GET '/v1/observations/latest').observation
}

function Click-WidgetText {
    param($Instance, $Observation, [string]$Text)
    $widget = @($Observation.widgets | Where-Object {
        $_.text -eq $Text -and $_.visible -and $_.active -and $null -ne $_.x
    }) | Select-Object -First 1
    if ($null -eq $widget) {
        throw "Unable to find active '$Text' widget on $($Instance.name) screen $($Observation.screen.className)."
    }
    return Invoke-CmaAction $Instance 'ui.click' ([ordered]@{
        x = [double]$widget.x + [double]$widget.width / 2.0
        y = [double]$widget.y + [double]$widget.height / 2.0
        button = 0
    }) 1200 180
}

function Test-SaveSessionLock {
    param([Parameter(Mandatory = $true)][string]$LockPath)
    $stream = $null
    try {
        # Minecraft's DirectoryLock opens session.lock with shared read/write/delete and holds a Win32 byte-range lock
        # (FileChannel.tryLock -> LockFileEx -> ERROR_LOCK_VIOLATION, Win32 code 33). Opening with Read + full sharing
        # and probing Lock(0, 1) distinguishes a genuine Minecraft lock from ordinary shared readers and missing files.
        $share = [System.IO.FileShare]::ReadWrite -bor [System.IO.FileShare]::Delete
        $stream = [System.IO.File]::Open($LockPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, $share)
        $stream.Lock(0, 1)
        $stream.Unlock(0, 1)
        return 'unlocked'
    } catch [System.IO.FileNotFoundException] {
        return 'missing'
    } catch [System.IO.DirectoryNotFoundException] {
        return 'missing'
    } catch [System.IO.IOException] {
        $win32Error = ($_.Exception.HResult -band 0xFFFF)
        if ($win32Error -eq 33) { return 'locked' }
        return 'indeterminate'
    } catch [System.UnauthorizedAccessException] {
        return 'indeterminate'
    } finally {
        if ($null -ne $stream) { $stream.Dispose() }
    }
}

function Get-ActiveSaveFolderProbe {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    $savesRoot = Join-Path $GameRoot 'saves'
    $locked = [System.Collections.Generic.List[string]]::new()
    $indeterminate = [System.Collections.Generic.List[string]]::new()
    if (-not (Test-Path -LiteralPath $savesRoot -PathType Container)) {
        return [ordered]@{ locked = @(); indeterminate = @() }
    }
    foreach ($dir in @(Get-ChildItem -LiteralPath $savesRoot -Directory -ErrorAction SilentlyContinue)) {
        $lockFile = Join-Path $dir.FullName 'session.lock'
        if (-not (Test-Path -LiteralPath $lockFile -PathType Leaf)) { continue }
        $probeState = Test-SaveSessionLock -LockPath $lockFile
        if ($probeState -eq 'locked') {
            [void]$locked.Add($dir.Name)
        } elseif ($probeState -eq 'indeterminate') {
            [void]$indeterminate.Add($dir.Name)
        }
    }
    return [ordered]@{
        locked = @($locked)
        indeterminate = @($indeterminate)
    }
}

function Assert-ActiveWorldFolder {
    param(
        $Instance,
        $Status = $null,
        $Observation = $null
    )
    if ($null -ne $Status) {
        if (-not [bool]$Status.armed -or [bool]$Status.multiplayerConnected) {
            throw "$($Instance.name) is in an unsafe bridge state (armed=$($Status.armed), multiplayerConnected=$($Status.multiplayerConnected))."
        }
    }
    $bridgeFolderId = ''
    foreach ($source in @($Status, $Observation)) {
        if ($null -eq $source) { continue }
        foreach ($propName in @('worldFolderId', 'folderId', 'levelId')) {
            if ($source.PSObject.Properties[$propName] -and -not [string]::IsNullOrWhiteSpace([string]$source.$propName)) {
                $bridgeFolderId = ([string]$source.$propName).Trim()
                break
            }
        }
        if ($bridgeFolderId) { break }
    }
    if ($bridgeFolderId -and -not [string]::Equals($bridgeFolderId, $Instance.worldDirectory, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$($Instance.name) active bridge world '$bridgeFolderId' does not match expected save folder '$($Instance.worldDirectory)'."
    }
    $probe = Get-ActiveSaveFolderProbe -GameRoot $Instance.gameRoot
    if ($probe.indeterminate.Count -gt 0) {
        throw "Cannot reliably establish the active singleplayer save for $($Instance.name): indeterminate session.lock probe on '$($probe.indeterminate -join ', ')'; refusing to continue."
    }
    $lockedSaves = @($probe.locked)
    if ($lockedSaves.Count -ne 1) {
        throw "Cannot uniquely identify the active singleplayer save for $($Instance.name) (expected '$($Instance.worldDirectory)', found $($lockedSaves.Count) locked session.lock folder(s): $($lockedSaves -join ', ')); refusing to reuse client."
    }
    if (-not [string]::Equals($lockedSaves[0], $Instance.worldDirectory, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$($Instance.name) has save folder '$($lockedSaves[0])' open instead of expected '$($Instance.worldDirectory)'; refusing to reuse client."
    }
    return $lockedSaves[0]
}

function Enter-OnlyWorld {
    param($Instance)
    $observation = Get-Observation $Instance 'campaign-world-entry'
    if ($observation.player.present) {
        $status = Invoke-Bridge $Instance GET '/v1/status'
        $activeFolder = Assert-ActiveWorldFolder -Instance $Instance -Status $status -Observation $observation
        Write-CampaignEvent 'world.verified' "$($Instance.name) verified active benchmark save '$activeFolder'." @{
            worldDirectory = $activeFolder
            dimension = $observation.player.dimension
        }
        return
    }
    $null = Click-WidgetText $Instance $observation 'Singleplayer'
    Start-Sleep -Seconds 3
    $observation = Get-Observation $Instance 'campaign-world-list'
    if ($observation.screen.className -notlike '*SelectWorldScreen*') {
        throw "Expected SelectWorldScreen in $($Instance.name), found $($observation.screen.className)."
    }
    $openResult = Invoke-CmaAction $Instance 'screen.open_world' ([ordered]@{
        folderId = $Instance.worldDirectory
    }) 1200 180
    if ($null -ne $openResult -and $openResult.PSObject.Properties['data'] -and $null -ne $openResult.data -and
            $openResult.data.PSObject.Properties['folderId'] -and
            -not [string]::Equals([string]$openResult.data.folderId, $Instance.worldDirectory, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "$($Instance.name) screen.open_world selected folder '$($openResult.data.folderId)' instead of expected '$($Instance.worldDirectory)'."
    }
    $deadline = [DateTimeOffset]::UtcNow.AddMinutes(15)
    do {
        Start-Sleep -Seconds 3
        $observation = (Invoke-Bridge $Instance GET '/v1/observations/latest').observation
        if ($observation.player.present) {
            $status = Invoke-Bridge $Instance GET '/v1/status'
            $activeFolder = Assert-ActiveWorldFolder -Instance $Instance -Status $status -Observation $observation
            $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
            Write-CampaignEvent 'world.ready' "$($Instance.name) loaded its exact benchmark world." @{
                worldDirectory = $activeFolder
                dimension = $observation.player.dimension
            }
            return
        }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "Timed out loading the world in $($Instance.name)."
}

function Stop-Instance {
    param($Instance)
    $disconnected = $false
    try {
        $null = Invoke-CmaAction $Instance 'client.disconnect' ([ordered]@{}) 1200 180
        $disconnected = $true
    } catch {
        $disconnectError = $_.Exception.Message
        $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $Instance.gameRoot
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds(30)
        do {
            if ($null -eq (Get-MinecraftProcess)) {
                $disconnected = $true
                Write-CampaignEvent 'instance.disconnect-confirmed' `
                    "$($Instance.name) logout stopped the bridge and the client exited cleanly." @{
                        actionError = $disconnectError
                    }
                break
            }
            if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
                $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json
                $lifecyclePhase = [string]$registry.lifecyclePhase
                if (-not [bool]$registry.playerPresent -and
                        ($lifecyclePhase -in @('title_screen', 'stopped') -or
                            $lifecyclePhase -like 'screen:*DisconnectedScreen')) {
                    $disconnected = $true
                    Write-CampaignEvent 'instance.disconnect-confirmed' `
                        "$($Instance.name) logout action failed after leaving the world; registry confirmed a disconnected client state." @{
                            lifecyclePhase = $lifecyclePhase
                            actionError = $disconnectError
                        }
                    break
                }
            }
            Start-Sleep -Seconds 1
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
        if (-not $disconnected) {
            throw "$($Instance.name) failed its mandatory clean world disconnect: $disconnectError"
        }
    }
    Start-Sleep -Seconds 3
    $process = Get-MinecraftProcess
    if ($null -eq $process) { return }
    Write-CampaignEvent 'instance.close' "Closing $($Instance.name) cleanly." @{ processId = $process.Id }
    if (-not $process.CloseMainWindow()) {
        throw "Minecraft rejected the clean window-close request for $($Instance.name)."
    }
    if (-not $process.WaitForExit(180000)) {
        throw "$($Instance.name) did not close cleanly within three minutes."
    }
    Start-Sleep -Seconds 3
}

function Get-GenerationSnapshot {
    param($Instance)
    $generationChunksText = [string]::Format(
        [Globalization.CultureInfo]::InvariantCulture,
        '{0:N0}',
        $generationChunks
    )
    $generationChunksPattern = [regex]::Escape($generationChunksText)
    $logPath = Join-Path $Instance.gameRoot 'logs/latest.log'
    if (-not (Test-Path -LiteralPath $logPath -PathType Leaf)) {
        return [ordered]@{ started = $false; finished = $false; progress = 0; logPath = $logPath }
    }
    $lines = @(Get-Content -LiteralPath $logPath -Tail 20000)
    if ($lines.Count -eq 0) {
        return [ordered]@{ started = $false; finished = $false; progress = 0; logPath = $logPath }
    }
    $startIndices = for ($index = 0; $index -lt $lines.Count; $index++) {
        if ($lines[$index] -match "Starting to generate\s+$generationChunksPattern\s+chunks") { $index }
    }
    $lastStart = if (@($startIndices).Count -gt 0) { @($startIndices)[-1] } else { 0 }
    $afterStart = @($lines[$lastStart..($lines.Count - 1)])
    $progress = 0
    foreach ($line in $afterStart) {
        if ($line -match "Generation Progress:\s*([0-9,]+)/$generationChunksPattern") {
            $progress = [int](($Matches[1]) -replace ',', '')
        }
    }
    $finished = @($afterStart | Where-Object {
        $_ -match "Finished generating .*\(out of $generationChunksPattern\)"
    }).Count -gt 0
    $started = @($startIndices).Count -gt 0 -or $progress -gt 0 -or $finished
    return [ordered]@{
        started = $started
        finished = $finished
        progress = $(if ($finished) { $generationChunks } else { $progress })
        logPath = $logPath
    }
}

function Wait-Generation {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    $lastReported = -1
    while ($true) {
        $snapshot = Get-GenerationSnapshot $Instance
        $instanceState.preGenerationProgress = $snapshot.progress
        Save-CampaignState $State
        if ($snapshot.progress -ne $lastReported) {
            Write-CampaignEvent 'generation.progress' "$($Instance.name): $($snapshot.progress)/$generationChunks" $snapshot
            $lastReported = $snapshot.progress
        }
        if ($snapshot.finished) {
            $destination = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $RuntimeDirectory "pregeneration/$($Instance.key)-latest.log") -Label 'Pre-generation log'
            New-Item -ItemType Directory -Path (Split-Path -Parent $destination) -Force | Out-Null
            Copy-Item -LiteralPath $snapshot.logPath -Destination $destination -Force
            $instanceState.preGeneration = 'complete'
            Save-CampaignState $State
            Write-CampaignEvent 'generation.complete' "$($Instance.name) generated $generationChunks chunks." @{
                log = $destination
            }
            return
        }
        $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
        Start-Sleep -Seconds 30
    }
}

function Invoke-PreGeneration {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    if ($instanceState.preGeneration -eq 'complete') { return }
    if ($null -eq (Get-MinecraftProcess)) {
        Start-Instance $Instance
    } else {
        $status = Wait-Bridge $Instance 30
        if ($status.address -ne "127.0.0.1:$($Instance.port)") {
            throw "The open Minecraft client is not $($Instance.name)."
        }
        $null = Set-MinecraftForeground -Instance $Instance -AllowCorrection
    }
    Enter-OnlyWorld $Instance
    $null = Invoke-CmaAction $Instance 'client.render_distance' ([ordered]@{ chunks = 32 }) 1200 180
    $snapshot = Get-GenerationSnapshot $Instance
    if (-not $snapshot.started -or $snapshot.finished) {
        $x, $y, $z = $Instance.spawn
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{
            command = "/forge generate $x $y $z $generationChunks"
        }) 1200 180
        Write-CampaignEvent 'generation.started' "$($Instance.name) started Forge pre-generation." @{
            center = @($x, $y, $z)
            chunks = $generationChunks
        }
    } else {
        Write-CampaignEvent 'generation.attached' "$($Instance.name) attached to an existing Forge generation." $snapshot
    }
    $instanceState.preGeneration = 'running'
    Save-CampaignState $State
    Wait-Generation $Instance $State
    Stop-Instance $Instance
}

function Move-OldJar {
    param([System.IO.FileInfo]$File)
    $destination = Assert-PathUnderRoot -ParentRoot $File.DirectoryName -CandidatePath "$($File.FullName).disabled-cma-campaign-$runId" -Label 'Disabled JAR backup'
    if (Test-Path -LiteralPath $destination) {
        $destination = Assert-PathUnderRoot -ParentRoot $File.DirectoryName -CandidatePath "$destination-$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())" -Label 'Disabled JAR backup'
    }
    Move-Item -LiteralPath $File.FullName -Destination $destination
}

function Deploy-CampaignStack {
    param($State)
    if ($State.stackDeployed) { return }
    if ($null -ne (Get-MinecraftProcess)) {
        throw 'All Minecraft clients must be closed before campaign jar deployment.'
    }
    if (-not [string]::IsNullOrWhiteSpace($resolvedCmaJar)) {
        Assert-FileHash $resolvedCmaJar $expectedCmaHash
    }
    if (-not [string]::IsNullOrWhiteSpace($resolvedBenchmarkJar)) {
        Assert-FileHash $resolvedBenchmarkJar $expectedBenchmarkHash
    }
    foreach ($instance in $instances) {
        $mods = Join-Path $instance.gameRoot 'mods'
        if (-not [string]::IsNullOrWhiteSpace($resolvedCmaJar)) {
            $cmaFileName = Split-Path -Leaf $resolvedCmaJar
            Get-ChildItem -LiteralPath $mods -File -Filter 'CodexMinecraftAugment-*.jar' |
                Where-Object { (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash -ne $expectedCmaHash } |
                ForEach-Object { Move-OldJar $_ }
            Copy-Item -LiteralPath $resolvedCmaJar -Destination (Join-Path $mods $cmaFileName) -Force
            Assert-FileHash (Join-Path $mods $cmaFileName) $expectedCmaHash
        }
        if (-not [string]::IsNullOrWhiteSpace($resolvedBenchmarkJar)) {
            $benchFileName = Split-Path -Leaf $resolvedBenchmarkJar
            if (-not [string]::IsNullOrWhiteSpace($benchmarkJarPattern)) {
                Get-ChildItem -LiteralPath $mods -File -Filter $benchmarkJarPattern |
                    Where-Object { (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash -ne $expectedBenchmarkHash } |
                    ForEach-Object { Move-OldJar $_ }
            }
            Copy-Item -LiteralPath $resolvedBenchmarkJar -Destination (Join-Path $mods $benchFileName) -Force
            Assert-FileHash (Join-Path $mods $benchFileName) $expectedBenchmarkHash
        }
        $verifiedRequired = [ordered]@{}
        foreach ($pattern in $requiredModPatterns) {
            $matched = @(Get-ChildItem -LiteralPath $mods -File -Filter $pattern)
            if ($matched.Count -ne 1) {
                throw "$($instance.name) does not have exactly one active mod matching '$pattern' (found $($matched.Count))."
            }
            $verifiedRequired[$pattern] = (Get-FileHash -LiteralPath $matched[0].FullName -Algorithm SHA256).Hash
        }
        $modManifest = Get-ChildItem -LiteralPath $mods -File -Filter '*.jar' | Sort-Object Name | ForEach-Object {
            [ordered]@{ name = $_.Name; sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash }
        }
        Write-CampaignEvent 'stack.deployed' "$($instance.name) campaign stack verified." @{
            cma = $expectedCmaHash
            benchmark = $expectedBenchmarkHash
            requiredMods = $verifiedRequired
            activeModManifest = $modManifest
        }
    }
    $State.stackDeployed = $true
    Save-CampaignState $State
}

function Save-ObservationEvidence {
    param($Instance, [string]$Name)
    $observation = Get-Observation $Instance $Name
    $directory = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $RuntimeDirectory "observations/$($Instance.key)") -Label 'Observation evidence'
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    $jsonDestination = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $directory "$Name.json") -Label 'Observation JSON'
    Write-AtomicJson $jsonDestination $observation
    $source = Join-Path (Get-CmaInstanceRuntimeDirectory -GameRoot $Instance.gameRoot) 'observations/latest.jpg'
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        $imageDestination = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $directory "$Name.jpg") -Label 'Observation image'
        Copy-Item -LiteralPath $source -Destination $imageDestination -Force
    }
    return $observation
}

function Retain-BenchmarkLogSnapshot {
    param(
        $Instance,
        [Parameter(Mandatory = $true)][string]$ResultDirectory,
        [Parameter(Mandatory = $true)][string]$AttemptId
    )
    $safeAttemptId = Assert-SafeCampaignIdentifier -Value $AttemptId -Label 'Benchmark attemptId'
    $checkedDir = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $ResultDirectory -Label 'Benchmark log resultDirectory'
    $retainedLog = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $checkedDir "latest-$safeAttemptId.log") -Label 'Retained attempt latest.log'
    # Never overwrite an already-published non-empty snapshot for THIS attempt, even if a prior run died before
    # persisting logRetained=true. A rerun starts a new AttemptId and therefore cannot inherit a stale attempt's log.
    if ((Test-Path -LiteralPath $retainedLog -PathType Leaf) -and ((Get-Item -LiteralPath $retainedLog).Length -gt 0)) {
        return $retainedLog
    }
    if ($null -eq (Get-MinecraftProcess)) {
        throw "$($Instance.name) retained benchmark log for attempt '$safeAttemptId' is missing and the benchmark client is not running; cannot verify source session to capture logs/latest.log."
    }
    $status = Wait-Bridge $Instance 30
    if ($status.address -ne "127.0.0.1:$($Instance.port)") {
        throw "The open Minecraft client is not $($Instance.name); refusing to capture logs/latest.log."
    }
    $null = Assert-ActiveWorldFolder -Instance $Instance -Status $status
    $latestLog = Join-Path $Instance.gameRoot 'logs/latest.log'
    if (-not (Test-Path -LiteralPath $latestLog -PathType Leaf)) {
        throw "$($Instance.name) cleanup could not retain logs/latest.log (missing at '$latestLog')."
    }
    if ((Get-Item -LiteralPath $latestLog).Length -le 0) {
        throw "$($Instance.name) source logs/latest.log is empty; refusing to retain a zero-byte benchmark log."
    }
    New-Item -ItemType Directory -Path $checkedDir -Force | Out-Null
    $tempLog = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath "$retainedLog.$([Guid]::NewGuid().ToString('N')).tmp" -Label 'Temporary latest.log'
    try {
        Copy-Item -LiteralPath $latestLog -Destination $tempLog -Force
        if (-not (Test-Path -LiteralPath $tempLog -PathType Leaf) -or (Get-Item -LiteralPath $tempLog).Length -le 0) {
            throw "$($Instance.name) copied benchmark log snapshot is empty: '$latestLog'."
        }
        Move-FileAtomicReplace -SourcePath $tempLog -DestinationPath $retainedLog
    } catch {
        Remove-Item -LiteralPath $tempLog -Force -ErrorAction SilentlyContinue
        throw
    }
    return $retainedLog
}

function Publish-CanonicalBenchmarkLog {
    param(
        [Parameter(Mandatory = $true)][string]$ResultDirectory,
        [Parameter(Mandatory = $true)][string]$AttemptLogPath
    )
    $checkedSource = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath $AttemptLogPath -Label 'Attempt benchmark log'
    if (-not (Test-Path -LiteralPath $checkedSource -PathType Leaf) -or (Get-Item -LiteralPath $checkedSource).Length -le 0) {
        throw "Cannot publish canonical latest.log because attempt snapshot is missing or empty: $checkedSource"
    }
    $canonicalLog = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $ResultDirectory 'latest.log') -Label 'Canonical latest.log'
    $tempCanonical = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath "$canonicalLog.$([Guid]::NewGuid().ToString('N')).tmp" -Label 'Temporary canonical latest.log'
    try {
        Copy-Item -LiteralPath $checkedSource -Destination $tempCanonical -Force
        if (-not (Test-Path -LiteralPath $tempCanonical -PathType Leaf) -or (Get-Item -LiteralPath $tempCanonical).Length -le 0) {
            throw "Canonical latest.log publish produced an empty file from '$checkedSource'."
        }
        Move-FileAtomicReplace -SourcePath $tempCanonical -DestinationPath $canonicalLog
    } catch {
        Remove-Item -LiteralPath $tempCanonical -Force -ErrorAction SilentlyContinue
        throw
    }
    return $canonicalLog
}

function Complete-BenchmarkCleanup {
    param($Instance, $State, $InstanceState)
    $cleanup = $InstanceState['pendingCleanup']
    $attemptId = Assert-MatchingCleanupAttemptId -TargetState $InstanceState -CleanupRecord $cleanup -ContextLabel "$($Instance.name) cleanup"
    $resultDirectory = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath ([string]$cleanup['resultDirectory']) -Label 'Benchmark cleanup resultDirectory'
    $retainedResult = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath ([string]$InstanceState['benchmarkResult']) -Label 'Retained benchmarkResult'
    if (-not (Test-Path -LiteralPath $retainedResult -PathType Leaf) -or (Get-Item -LiteralPath $retainedResult).Length -le 0) {
        throw "$($Instance.name) cannot complete cleanup because retained benchmarkResult is missing or empty: $retainedResult"
    }

    # Recognize an existing non-empty attempt snapshot without overwriting it, or atomically capture from a verified
    # live session BEFORE any recovery launch.
    $attemptLog = Retain-BenchmarkLogSnapshot -Instance $Instance -ResultDirectory $resultDirectory -AttemptId $attemptId
    if (-not [bool]$cleanup['logRetained']) {
        $cleanup['logRetained'] = $true
        Save-CampaignState $State
    }

    $needsClientRestore = ([bool]$cleanup['restoreDistantHorizons'] -or [bool]$cleanup['restoreShaders'])
    if ($needsClientRestore) {
        if ($null -eq (Get-MinecraftProcess)) {
            Start-Instance $Instance
            Enter-OnlyWorld $Instance
        } else {
            $status = Wait-Bridge $Instance 30
            if ($status.address -ne "127.0.0.1:$($Instance.port)") {
                throw "The open Minecraft client is not $($Instance.name)."
            }
            Enter-OnlyWorld $Instance
        }
        if ([bool]$cleanup['restoreDistantHorizons']) {
            $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $true }) 1200 600
            $cleanup['restoreDistantHorizons'] = $false
            Save-CampaignState $State
        }
        if ([bool]$cleanup['restoreShaders']) {
            $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = [bool]$cleanup['initialShadersEnabled'] }) 1200 600
            $cleanup['restoreShaders'] = $false
            Save-CampaignState $State
        }
    }

    if ($null -ne (Get-MinecraftProcess)) {
        $status = Wait-Bridge $Instance 30
        if ($status.address -ne "127.0.0.1:$($Instance.port)") {
            throw "The open Minecraft client is not $($Instance.name)."
        }
        # Always verify the exact active save before disconnecting/closing, independent of graphics restoration.
        $null = Assert-ActiveWorldFolder -Instance $Instance -Status $status
        Stop-Instance $Instance
    }
    $canonicalLog = Publish-CanonicalBenchmarkLog -ResultDirectory $resultDirectory -AttemptLogPath $attemptLog
    $InstanceState['benchmark'] = 'complete'
    $InstanceState['benchmarkAttemptId'] = $attemptId
    $InstanceState['benchmarkLog'] = $canonicalLog
    $InstanceState.Remove('pendingCleanup')
    Save-CampaignState $State
    $completionMessage = $(if ($FlightOnly) {
        "$($Instance.name) completed $TrialsPerCondition single-mode benchmark trial(s)."
    } else {
        "$($Instance.name) completed exact $TrialsPerCondition+$TrialsPerCondition comparison."
    })
    Write-CampaignEvent 'benchmark.complete' $completionMessage @{
        attemptId = $attemptId
        source = [string]$cleanup['sourceResult']
        retained = $retainedResult
        log = $canonicalLog
        attemptLog = $attemptLog
        comparison = $cleanup['comparison']
        flightOnly = [bool]$FlightOnly
        shadersEnabled = [bool]$ShadersEnabled
        shaderPack = [string]$cleanup['measuredShaderPack']
    }
}

function Invoke-Benchmark {
    param($Instance, $State)
    $instanceState = $State.instances[$Instance.key]
    if ($instanceState.benchmark -eq 'complete') { return }
    if ($instanceState.benchmark -eq 'cleanup_pending') {
        Complete-BenchmarkCleanup -Instance $Instance -State $State -InstanceState $instanceState
        return
    }
    if ($null -eq (Get-MinecraftProcess)) {
        Start-Instance $Instance
    } else {
        $status = Wait-Bridge $Instance 30
        if ($status.address -ne "127.0.0.1:$($Instance.port)") {
            throw "The open Minecraft client is not $($Instance.name)."
        }
    }
    Enter-OnlyWorld $Instance
    $focusCorrected = Set-MinecraftForeground -Instance $Instance -AllowCorrection
    if ((Get-ForegroundProcessId) -ne (Get-MinecraftProcess).Id) {
        throw "$($Instance.name) failed the mandatory foreground check before benchmark setup."
    }
    $null = Invoke-CmaAction $Instance 'client.render_distance' ([ordered]@{ chunks = 32 }) 1200 180
    $null = Invoke-CmaAction $Instance 'client.video_settings' ([ordered]@{
        vsync = $false
        frameLimit = 260
    }) 1200 180
    $renderStatus = Invoke-CmaAction $Instance 'render.status' ([ordered]@{}) 1200 180
    $shadersAvailable = [bool]$renderStatus.data.shaders.available
    $initialShadersEnabled = $shadersAvailable -and [bool]$renderStatus.data.shaders.enabled
    $restoreDistantHorizons = [bool]$renderStatus.data.distantHorizons.available -and
        [bool]$renderStatus.data.distantHorizons.renderingEnabled
    if ($ShadersEnabled -and -not $shadersAvailable) {
        throw "$($Instance.name) requires shaders for this campaign, but Oculus is unavailable."
    }
    if ($shadersAvailable -and $initialShadersEnabled -ne [bool]$ShadersEnabled) {
        $null = Invoke-CmaAction $Instance 'shader.set' ([ordered]@{ enabled = [bool]$ShadersEnabled }) 1200 600
        $renderStatus = Invoke-CmaAction $Instance 'render.status' ([ordered]@{}) 1200 180
    }
    if ($ShadersEnabled -and -not [bool]$renderStatus.data.shaders.enabled) {
        throw "$($Instance.name) failed to enable shaders before benchmark preflight."
    }
    if ([bool]$renderStatus.data.distantHorizons.available -and
            [bool]$renderStatus.data.distantHorizons.renderingEnabled) {
        $null = Invoke-CmaAction $Instance 'dh.set' ([ordered]@{ enabled = $false }) 1200 600
    }
    $x, $y, $z = $Instance.spawn
    $setupCommands = @(
        '/gamemode spectator',
        '/gamerule doDaylightCycle false',
        '/time set noon',
        '/weather clear 1000000'
    ) + $manifestSetupCommands + @($Instance.setupCommands) + @(
        "/tp @s $x $($y + 100) $z 0 15"
    ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    foreach ($command in $setupCommands) {
        $null = Invoke-CmaAction $Instance 'command' ([ordered]@{ command = $command }) 1200 180
    }
    $guard = [ordered]@{
        expectedDimension = 'minecraft:overworld'
        expectedRenderDistance = 32
        expectedTimeOfDay = 6000
        timeTolerance = 20
        requireDaylightCycleOff = $true
        requireClearWeather = $true
        requireVsyncOff = $true
        minimumFrameLimit = 260
        requireFocused = $true
        requireSpectator = $true
        requireShadersDisabled = -not [bool]$ShadersEnabled
        requireDistantHorizonsDisabled = $true
        focusGraceTicks = 40
        maximumStallTicks = 2400
    }
    Start-Sleep -Seconds 2
    $preflight = Invoke-CmaAction $Instance 'benchmark.preflight' $guard 1200 180 -MaintainFocus
    Write-CampaignEvent 'benchmark.preflight' "$($Instance.name) deterministic preflight passed." $preflight.data
    $statusResult = Invoke-CmaAction $Instance 'benchmark.status' ([ordered]@{}) 1200 180
    if (-not [bool]$statusResult.data.native -or [int]$statusResult.data.apiVersion -lt 3) {
        throw "$($Instance.name) does not expose the native CMA benchmark API 3."
    }
    $null = Invoke-CmaAction $Instance 'benchmark.configure' ([ordered]@{
        speed = 12.0
        preloadRuns = 2
        warmupTicks = 200
        maxTrialTicks = 1200
        frameCsv = $true
        forceSpectator = $true
    }) 1200 180
    $null = Save-ObservationEvidence $Instance 'before-benchmark'
    $null = Invoke-CmaAction $Instance 'wait.stable_frames' ([ordered]@{
        maximumMilliseconds = 50.0
        consecutiveFrames = 40
        timeoutTicks = 2400
    }) 2400 600 -MaintainFocus
    $benchmarkProfile = "${profilePrefix}_$($Instance.key)_$([DateTimeOffset]::Now.ToString('yyyyMMdd'))"
    $attemptId = "attempt-$([DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))-$([Guid]::NewGuid().ToString('N').Substring(0,8))"
    $instanceState.benchmark = 'running'
    $instanceState['benchmarkAttemptId'] = $attemptId
    Save-CampaignState $State
    $runArguments = [ordered]@{
        mode = $(if ($FlightOnly) { 'flight' } else { 'compare-exact' })
        profile = $benchmarkProfile
        count = $TrialsPerCondition
        routeFile = ''
        timeoutTicks = 144000
        disableAfter = $true
    }
    foreach ($key in $guard.Keys) { $runArguments[$key] = $guard[$key] }
    $result = Invoke-CmaAction $Instance 'benchmark.run' $runArguments 144000 10800 -MaintainFocus
    $sourceResult = [string]$result.data.lastResultPath
    if (-not (Test-Path -LiteralPath $sourceResult -PathType Leaf)) {
        throw "$($Instance.name) benchmark result does not exist: $sourceResult"
    }
    $parsed = Get-Content -LiteralPath $sourceResult -Raw | ConvertFrom-Json -AsHashtable
    if (-not $FlightOnly -and
            ([int]$parsed.comparison.enabledTrials -ne $TrialsPerCondition -or
            [int]$parsed.comparison.disabledTrials -ne $TrialsPerCondition)) {
        throw "$($Instance.name) did not produce exactly $TrialsPerCondition trials per condition."
    }
    $expectedTrialCount = $(if ($FlightOnly) { $TrialsPerCondition } else { $TrialsPerCondition * 2 })
    if (@($parsed.trials).Count -ne $expectedTrialCount) {
        throw "$($Instance.name) result contains $(@($parsed.trials).Count) trials instead of $expectedTrialCount."
    }
    $invalidTrials = @($parsed.trials | Where-Object {
        -not [bool]$_.completedRoute -or [int64]$_.frameIntervals.frames -le 0 -or
        [int64]$_.clientCpu.frames -le 0 -or $_.startContext.dimension -ne 'minecraft:overworld' -or
        $_.endContext.dimension -ne 'minecraft:overworld'
    })
    if ($invalidTrials.Count -gt 0) {
        throw "$($Instance.name) produced $($invalidTrials.Count) incomplete or contaminated trial(s)."
    }
    if ([bool]$parsed.metadata.vsync -or [int]$parsed.metadata.framerateLimit -lt 260 -or
            [int]$parsed.metadata.renderDistance -ne 32 -or -not [bool]$parsed.metadata.windowActive) {
        throw "$($Instance.name) result metadata violated deterministic video/focus conditions."
    }
    $measuredShaderPack = [string]$parsed.metadata.shader.shaderPack
    if ($ShadersEnabled -and $measuredShaderPack -in @('', '(off)', 'unknown')) {
        throw "$($Instance.name) result did not record an active shader pack."
    }
    $resultDirectory = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $RuntimeDirectory "results/$($Instance.key)") -Label 'Benchmark results'
    New-Item -ItemType Directory -Path $resultDirectory -Force | Out-Null
    $baseName = [System.IO.Path]::GetFileNameWithoutExtension($sourceResult)
    foreach ($artifact in @(Get-ChildItem -LiteralPath (Split-Path -Parent $sourceResult) -File |
            Where-Object { $_.BaseName -like "$baseName*" -or $_.Name -like "$baseName*" })) {
        $artifactDest = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $resultDirectory $artifact.Name) -Label 'Benchmark result artifact'
        Copy-Item -LiteralPath $artifact.FullName -Destination $artifactDest -Force
    }
    $retainedResult = Assert-PathUnderRoot -ParentRoot $RuntimeDirectory -CandidatePath (Join-Path $resultDirectory (Split-Path $sourceResult -Leaf)) -Label 'Retained benchmarkResult'
    Copy-Item -LiteralPath $sourceResult -Destination $retainedResult -Force
    $livenessBefore = Save-ObservationEvidence $Instance 'after-benchmark'
    $null = Invoke-CmaAction $Instance 'world.turn' ([ordered]@{ yawDelta = 30.0; pitchDelta = 0.0 }) 1200 180
    $null = Invoke-CmaAction $Instance 'wait' ([ordered]@{ ticks = 20 }) 1200 180
    $livenessAfter = Save-ObservationEvidence $Instance 'after-liveness-turn'
    if ($livenessBefore.image.sceneSha256 -eq $livenessAfter.image.sceneSha256) {
        throw "$($Instance.name) failed post-run visual liveness: scene did not change after a 30-degree turn."
    }
    $null = Invoke-CmaAction $Instance 'assert.not_frozen' ([ordered]@{}) 1200 180
    $null = Retain-BenchmarkLogSnapshot -Instance $Instance -ResultDirectory $resultDirectory -AttemptId $attemptId
    $instanceState.benchmarkResult = $retainedResult
    $instanceState.focusCorrections += $(if ($focusCorrected) { 1 } else { 0 })
    $instanceState.benchmark = 'cleanup_pending'
    $instanceState['pendingCleanup'] = [ordered]@{
        attemptId = $attemptId
        restoreDistantHorizons = [bool]$restoreDistantHorizons
        restoreShaders = [bool]($shadersAvailable -and $initialShadersEnabled -ne [bool]$ShadersEnabled)
        initialShadersEnabled = [bool]$initialShadersEnabled
        logRetained = $true
        resultDirectory = $resultDirectory
        sourceResult = $sourceResult
        comparison = $(if ($parsed.ContainsKey('comparison')) { $parsed.comparison } else { $null })
        measuredShaderPack = $measuredShaderPack
    }
    Save-CampaignState $State
    Complete-BenchmarkCleanup -Instance $Instance -State $State -InstanceState $instanceState
}

if (-not [string]::IsNullOrWhiteSpace($resolvedCmaJar)) {
    Assert-FileHash $resolvedCmaJar $expectedCmaHash
}
if (-not [string]::IsNullOrWhiteSpace($resolvedBenchmarkJar)) {
    Assert-FileHash $resolvedBenchmarkJar $expectedBenchmarkHash
}
foreach ($instance in $instances) {
    if (-not (Test-Path -LiteralPath (Join-Path $instance.gameRoot "saves/$($instance.worldDirectory)/level.dat"))) {
        throw "$($instance.name) test world is missing: $($instance.worldDirectory)"
    }
}

$resumeContext = Get-CampaignResumeContext
if (Test-Path -LiteralPath $statePath -PathType Leaf) {
    $null = Get-CampaignState -ResumeContext $resumeContext
}

if ($ValidateOnly) {
    [ordered]@{
        valid = $true
        stage = $Stage
        runtimeDirectory = $RuntimeDirectory
        prismRoot = $resolvedPrismRoot
        prismLauncher = $prismLauncher
        cmaJar = $resolvedCmaJar
        cmaSha256 = $expectedCmaHash
        benchmarkJar = $resolvedBenchmarkJar
        benchmarkSha256 = $expectedBenchmarkHash
        resumeFingerprint = $resumeContext.fingerprint
        instances = $instances
    } | ConvertTo-Json -Depth 20
    exit 0
}

if ($useDefaultRuntimeDirectory) {
    . (Join-Path $PSScriptRoot '../cma-shadow-paths.ps1')
    $operationalDir = Get-CmaOperationalDirectory -Name 'campaign-runtime'
    $RuntimeDirectory = Assert-PathUnderRoot -ParentRoot $operationalDir -CandidatePath (Join-Path $operationalDir $runId) -Label 'Default runtime directory'
    $statePath = Join-Path $RuntimeDirectory 'state.json'
    $eventPath = Join-Path $RuntimeDirectory 'events.jsonl'
}
New-Item -ItemType Directory -Path $RuntimeDirectory -Force | Out-Null
$state = Get-CampaignState -ResumeContext $resumeContext
Save-CampaignState $state
Write-CampaignEvent 'campaign.start' "Starting/resuming selected CMA campaign stage $Stage." @{
    statePath = $statePath
    resumeFingerprint = $resumeContext.fingerprint
    stackDeployed = $state.stackDeployed
}

if ($Stage -in @('Full', 'PreGenerate')) {
    foreach ($instance in $instances) {
        Invoke-PreGeneration $instance $state
        if (-not $state.stackDeployed) {
            Deploy-CampaignStack $state
        }
    }
}

if ($Stage -in @('Full', 'Benchmark')) {
    Deploy-CampaignStack $state
    foreach ($instance in $instances) {
        Invoke-Benchmark $instance $state
    }
}

$state.status = 'complete'
Save-CampaignState $state
Write-CampaignEvent 'campaign.complete' 'Selected CMA campaign completed.' @{ statePath = $statePath }
