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

    Remove-Item -LiteralPath (Get-CmaActiveSessionFile) -Force
    & (Join-Path $repository 'scripts\agent\Start-CmaAgentSession.ps1') -Agent 'evidence-test' -Purpose 'wrapper survives session close' | Out-Null
    $metadata = Get-Content -LiteralPath (Join-Path (Get-CmaActiveSession).sessionDirectory 'metadata.json') -Raw | ConvertFrom-Json
    if ($metadata.PSObject.Properties.Name -contains 'user') { throw 'Session metadata records the local account name.' }
    $closer = "Remove-Item -LiteralPath '" + (Get-CmaActiveSessionFile).Replace("'", "''") + "' -Force"
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & (Get-Process -Id $PID).Path -NoProfile -File (Join-Path $repository 'scripts\agent\Invoke-CmaLoggedCommand.ps1') `
            -Command $closer -WorkingDirectory $repository 2>$null | Out-Null
    } finally {
        $ErrorActionPreference = $previousErrorAction
    }
    if ($LASTEXITCODE -ne 0) { throw "Logged command failed after its own session closed (exit $LASTEXITCODE)." }

    # PS 5.1 + PS 7 safe relative path helper (nested, self, sibling, and special characters).
    $relBase = Join-Path $fixture "rel base's"
    $relChildDir = Join-Path $relBase 'sub #1'
    $relSiblingDir = Join-Path $fixture 'sibling%20dir'
    New-Item -ItemType Directory -Path $relChildDir, $relSiblingDir -Force | Out-Null
    $relFile = Join-Path $relChildDir 'item.txt'
    $sibFile = Join-Path $relSiblingDir 'other.txt'
    Write-CmaUtf8Text -Path $relFile -Text 'a'
    Write-CmaUtf8Text -Path $sibFile -Text 'b'
    if ((Get-CmaRelativePath -BasePath $relBase -Path $relFile) -cne 'sub #1/item.txt') { throw 'Get-CmaRelativePath failed on nested child path.' }
    if ((Get-CmaRelativePath -BasePath $relBase -Path $relBase) -cne '.') { throw 'Get-CmaRelativePath failed on identical path.' }
    if ((Get-CmaRelativePath -BasePath $relBase -Path $sibFile) -cne '../sibling%20dir/other.txt') { throw 'Get-CmaRelativePath failed on sibling path.' }

    # Auto-create non-existent external shadow root safely, while refusing in-repo and reparse-point roots without creating them.
    $autoShadowBase = Join-Path $fixture 'auto-created\nested-root'
    $env:CMA_CODEX_WORKSPACES_ROOT = $autoShadowBase
    $autoWs = Get-CmaShadowWorkspace
    if (-not (Test-Path -LiteralPath $autoShadowBase -PathType Container) -or -not (Test-Path -LiteralPath (Join-Path $autoWs 'workspace-identity.json') -PathType Leaf)) {
        throw 'Get-CmaShadowWorkspace did not auto-create a safe missing shadow root.'
    }

    $inRepoBase = Join-Path $repository ('.cma-shadow-probe-' + [Guid]::NewGuid().ToString('N'))
    $env:CMA_CODEX_WORKSPACES_ROOT = $inRepoBase
    $rejected = $false
    try { $null = Get-CmaShadowWorkspace } catch { $rejected = $true }
    if (-not $rejected -or (Test-Path -LiteralPath $inRepoBase)) {
        throw 'Get-CmaShadowWorkspace allowed or created a shadow root inside a Git repository.'
    }

    $linkTarget = Join-Path $fixture 'junction-target'
    $linkPath = Join-Path $fixture 'junction-link'
    New-Item -ItemType Directory -Path $linkTarget -Force | Out-Null
    if (Test-CmaIsWindows) {
        $null = New-Item -ItemType Junction -Path $linkPath -Target $linkTarget
    } else {
        $null = New-Item -ItemType SymbolicLink -Path $linkPath -Target $linkTarget
    }
    $underLink = Join-Path $linkPath 'should-not-create'
    $env:CMA_CODEX_WORKSPACES_ROOT = $underLink
    $rejected = $false
    try { $null = Get-CmaShadowWorkspace } catch { $rejected = $true }
    if (-not $rejected -or (Test-Path -LiteralPath $underLink)) {
        throw 'Get-CmaShadowWorkspace allowed or created a shadow root under a symlink or junction.'
    }

    # Verify Get-CmaRelativePath handles 0-segment (drive root) and 1-segment paths under StrictMode.
    if (Test-CmaIsWindows) {
        $winDir = $env:SystemRoot
        if ($winDir -and (Test-Path -LiteralPath $winDir -PathType Container)) {
            $sys32 = Join-Path $winDir 'System32'
            $rootDrive = [System.IO.Path]::GetPathRoot($winDir)
            if ((Test-Path -LiteralPath $sys32 -PathType Container) -and $rootDrive) {
                $relFromRoot = Get-CmaRelativePath -BasePath $rootDrive -Path $winDir
                $expectedWin = [System.IO.Path]::GetFileName($winDir.TrimEnd('\'))
                if ($relFromRoot -ne $expectedWin) { throw "Get-CmaRelativePath drive-root failed: got '$relFromRoot', expected '$expectedWin'" }
                $relOneSeg = Get-CmaRelativePath -BasePath $winDir -Path $sys32
                if ($relOneSeg -ne 'System32') { throw "Get-CmaRelativePath 1-segment base failed: got '$relOneSeg', expected 'System32'" }
                $usersDir = Join-Path $rootDrive 'Users'
                if (Test-Path -LiteralPath $usersDir -PathType Container) {
                    $relSibling = Get-CmaRelativePath -BasePath $sys32 -Path $usersDir
                    if ($relSibling -ne '../../Users') { throw "Get-CmaRelativePath sibling failed: got '$relSibling', expected '../../Users'" }
                }
            }
        }
    }

    [ordered]@{ valid=$true; checks=10; fixture=$fixture } | ConvertTo-Json
} finally {
    $env:CMA_CODEX_WORKSPACES_ROOT = $savedBase
    Remove-Item -LiteralPath $fixture -Recurse -Force -ErrorAction SilentlyContinue
}
