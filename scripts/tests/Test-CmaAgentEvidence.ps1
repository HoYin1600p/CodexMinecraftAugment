[CmdletBinding()]
param()
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')

$repository = Get-CmaRepositoryRoot
$shadow = Get-CmaShadowWorkspace
$evidence = Get-CmaEvidenceRoot
if (-not $evidence.StartsWith($shadow + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
    $evidence.StartsWith($repository + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Agent evidence must be external and inside its verified shadow workspace.'
}
$savedBase = $env:CMA_CODEX_WORKSPACES_ROOT
$fixture = Join-Path $shadow ('temp\agent-evidence-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $fixture -Force | Out-Null
try {
    $env:CMA_CODEX_WORKSPACES_ROOT = $fixture
    $isolated = Get-CmaShadowWorkspace
    $markerPath = Join-Path $isolated 'workspace-identity.json'
    $markerText = Get-Content -LiteralPath $markerPath -Raw
    if ($markerText.Contains($repository) -or $markerText.Contains($repository.Replace('\', '/'))) {
        throw 'Identity marker leaks the raw Git root.'
    }
    $marker = $markerText | ConvertFrom-Json
    $marker.remoteIdentity = 'https://example.invalid/different-repository'
    Write-CmaUtf8Text -Path $markerPath -Text ($marker | ConvertTo-Json)
    $rejected = $false
    try { $null = Get-CmaShadowWorkspace } catch { $rejected = $true }
    if (-not $rejected) { throw 'Shadow workspace identity collision was accepted.' }
    Write-CmaUtf8Text -Path $markerPath -Text $markerText
    Write-CmaUtf8Text -Path (Get-CmaActiveSessionFile) -Text (@{
        sessionId='test'; sessionDirectory=$fixture
    } | ConvertTo-Json)
    $rejected = $false
    try { $null = Get-CmaActiveSession } catch { $rejected = $true }
    if (-not $rejected) { throw 'Out-of-scope evidence session path was accepted.' }
    [ordered]@{ valid=$true; checks=3; fixture=$fixture } | ConvertTo-Json
} finally {
    $env:CMA_CODEX_WORKSPACES_ROOT = $savedBase
}
