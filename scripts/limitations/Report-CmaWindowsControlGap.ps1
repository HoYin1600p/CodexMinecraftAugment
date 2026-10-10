[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Task,
    [Parameter(Mandatory = $true)]
    [ValidateSet('pre-launch', 'launcher', 'client-startup', 'in-client', 'shutdown')]
    [string]$Phase,
    [Parameter(Mandatory = $true)][string]$CmaVersion,
    [Parameter(Mandatory = $true)][string]$SkillVersion,
    # One entry per route. Under pwsh -File only one -AttemptedRoutes value binds; pass several as -AttemptedRoutesJson.
    [string[]]$AttemptedRoutes = @(),
    # JSON array of strings, for example '["route one","route two"]' (the pwsh -File form).
    [string]$AttemptedRoutesJson = '',
    [Parameter(Mandatory = $true)][string]$WindowsAction,
    [Parameter(Mandatory = $true)][string]$Outcome,
    [Parameter(Mandatory = $true)][string]$EvidenceSession,
    [string]$SuggestedCapability = '',
    [string]$LogPath = '',
    [switch]$WindowsControlUsed,
    [switch]$LatestStableChecked
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
if (-not [string]::IsNullOrWhiteSpace($AttemptedRoutesJson)) {
    $AttemptedRoutes = @($AttemptedRoutes) + @(ConvertFrom-CmaJsonStringArray -Json $AttemptedRoutesJson -Name 'AttemptedRoutesJson')
}
$AttemptedRoutes = @(@($AttemptedRoutes) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not $WindowsControlUsed) { throw 'A gap may be recorded only after Windows control was actually used.' }
if (-not $LatestStableChecked) { throw 'A gap may be recorded only after checking the latest stable CMA package.' }
if ($AttemptedRoutes.Count -eq 0) { throw 'At least one structured CMA/script route must be recorded.' }
if ([string]::IsNullOrWhiteSpace($LogPath)) { $LogPath = Join-Path $repositoryRoot 'limitations\windows-control-gaps.jsonl' }

function Assert-SafeText {
    param([string]$Name, [string]$Value, [int]$Maximum)
    if ([string]::IsNullOrWhiteSpace($Value)) { throw "$Name is required." }
    if ($Value.Length -gt $Maximum) { throw "$Name exceeds $Maximum characters." }
    if ($Value -match '(?i)(bridge-token|bearer\s+[a-z0-9._-]+|password\s*[=:]|credential\s*[=:]|[a-z]:\\users\\|/home/[^/]+/)') {
        throw "$Name appears to contain a credential or private machine path. Sanitize it before reporting."
    }
}

Assert-SafeText -Name 'Task' -Value $Task -Maximum 500
Assert-SafeText -Name 'WindowsAction' -Value $WindowsAction -Maximum 1000
Assert-SafeText -Name 'Outcome' -Value $Outcome -Maximum 1000
Assert-SafeText -Name 'EvidenceSession' -Value $EvidenceSession -Maximum 300
foreach ($route in $AttemptedRoutes) { Assert-SafeText -Name 'AttemptedRoutes entry' -Value $route -Maximum 500 }

$record = [ordered]@{
    schemaVersion = 1
    id = [Guid]::NewGuid().ToString()
    type = 'gap'
    timestamp = [DateTimeOffset]::UtcNow.ToString('o')
    status = 'unreviewed'
    task = $Task.Trim()
    phase = $Phase
    cmaVersion = $CmaVersion.Trim()
    skillVersion = $SkillVersion.Trim()
    attemptedRoutes = @($AttemptedRoutes | ForEach-Object { $_.Trim() })
    windowsAction = $WindowsAction.Trim()
    outcome = $Outcome.Trim()
    evidenceSession = $EvidenceSession.Trim()
    suggestedCapability = $SuggestedCapability.Trim()
    latestStableChecked = $true
    sourceIssue = ''
    relatedId = ''
}

$parent = Split-Path -Parent ([System.IO.Path]::GetFullPath($LogPath))
New-Item -ItemType Directory -Path $parent -Force | Out-Null
[System.IO.File]::AppendAllText(
    [System.IO.Path]::GetFullPath($LogPath),
    (($record | ConvertTo-Json -Depth 20 -Compress) + [Environment]::NewLine),
    [System.Text.UTF8Encoding]::new($false)
)
$record | ConvertTo-Json -Depth 20
