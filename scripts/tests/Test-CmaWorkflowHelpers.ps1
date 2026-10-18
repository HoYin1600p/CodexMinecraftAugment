[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../agent/AgentLog.Common.ps1')
. (Join-Path $PSScriptRoot '../CmaBridgeConfig.Common.ps1')

$repository = Get-CmaRepositoryRoot
$script:checks = 0
function Assert-HelperTest([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw $Message }
    $script:checks++
}
function Assert-HelperThrows([scriptblock]$Action, [string]$Message) {
    $rejected = $false
    try { & $Action | Out-Null } catch { $rejected = $true }
    Assert-HelperTest $rejected $Message
}

$fixture = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-workflow-helpers-' + [Guid]::NewGuid().ToString('N'))
$savedBase = $env:CMA_CODEX_WORKSPACES_ROOT
try {
    [System.IO.Directory]::CreateDirectory($fixture) | Out-Null

    $emptyRoot = Join-Path $fixture 'game-empty'
    Assert-HelperTest (-not (Get-CmaBridgeConfig -GameRoot $emptyRoot).configured) 'A missing config must report configured=false.'
    $created = Set-CmaBridgeConfig -GameRoot $emptyRoot -Values ([ordered]@{ enabled = $true; port = 47999 })
    Assert-HelperTest ($created.configured -and $created.enabled -and $created.port -eq 47999 -and -not $created.autoArmOnStart) 'A new config must hold the requested bridge keys only.'

    $forgeRoot = Join-Path $fixture 'game-forge'
    $forgeConfig = Get-CmaBridgeConfigPath -GameRoot $forgeRoot
    [System.IO.Directory]::CreateDirectory((Split-Path -Parent $forgeConfig)) | Out-Null
    [System.IO.File]::WriteAllText($forgeConfig, "[control]`n`tauditLogEnabled = true`n`n[bridge]`n`t# Start the bridge.`n`tenabled = false`n`tport = 47653 # default`n`n[other]`n`tport = 1`n")
    $updated = Set-CmaBridgeConfig -GameRoot $forgeRoot -Values ([ordered]@{ enabled = $true; port = 47700; autoArmOnStart = $true })
    $text = [System.IO.File]::ReadAllText($forgeConfig)
    Assert-HelperTest ($updated.enabled -and $updated.port -eq 47700 -and $updated.autoArmOnStart) 'Existing bridge keys must be updated and missing ones added.'
    Assert-HelperTest ($text.Contains("# Start the bridge.") -and $text.Contains("[other]`n`tport = 1") -and $text.Contains('auditLogEnabled = true')) 'Comments and other sections must be preserved.'
    Assert-HelperTest ($text.IndexOf('autoArmOnStart') -lt $text.IndexOf('[other]')) 'New bridge keys must be inserted inside the [bridge] section.'
    Assert-HelperThrows { Set-CmaBridgeConfig -GameRoot $forgeRoot -Values @{ token = 'x' } } 'Unsupported bridge keys must be refused.'

    $fingerprintRoot = Join-Path $fixture 'repository'
    [System.IO.Directory]::CreateDirectory((Join-Path $fingerprintRoot 'docs/agent')) | Out-Null
    $fingerprintFile = Join-Path $fingerprintRoot 'docs/agent/CHANGE_FINGERPRINTS.md'
    [System.IO.File]::WriteAllText($fingerprintFile, "# Fingerprints`n`n| UTC time | Agent | Purpose/change | Evidence session | Commit |`n| --- | --- | --- | --- | --- |`n| old | x | y | z | w |`n")
    $added = & (Join-Path $repository 'scripts/agent/Add-CmaChangeFingerprint.ps1') -RepositoryRoot $fingerprintRoot -Purpose "Pipe | and`nnewline" -Commit 'abc1234' -EvidenceSession 'session-1' | ConvertFrom-Json
    $lines = [System.IO.File]::ReadAllLines($fingerprintFile)
    Assert-HelperTest ($lines[4] -eq $added.row -and $lines[5] -eq '| old | x | y | z | w |') 'The new fingerprint row must be the first table row.'
    Assert-HelperTest ($added.row -match '^\| \d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ \| HoY \| Pipe \\\| and newline \| `Private verification retained externally` \| abc1234 \|$') 'Fingerprint cells must be escaped, single-line and free of private session identifiers.'
    Assert-HelperTest ($added.evidenceSession -eq 'session-1' -and -not $added.row.Contains('session-1')) 'Private evidence linkage must remain outside the public table.'
    Assert-HelperThrows { & (Join-Path $repository 'scripts/agent/Add-CmaChangeFingerprint.ps1') -RepositoryRoot $fingerprintRoot -Purpose 'Refused attribution' -Agent 'OpenAI Codex' -EvidenceSession 'session-1' } 'Public fingerprints must refuse tool attribution.'

    $bindingRoot = Join-Path $fixture 'binding'
    foreach ($relative in 'updates/manifest.json', '.claude/skills/cma-work') {
        $destination = Join-Path $bindingRoot $relative
        [System.IO.Directory]::CreateDirectory((Split-Path -Parent $destination)) | Out-Null
        Copy-Item -LiteralPath (Join-Path $repository $relative) -Destination $destination -Recurse
    }
    $previous = ((Get-Content -LiteralPath (Join-Path $bindingRoot 'updates/manifest.json') -Raw) | ConvertFrom-Json).claudeSkill.version
    $binding = & (Join-Path $repository 'scripts/package/Set-CmaClaudeSkillBinding.ps1') -RepositoryRoot $bindingRoot | ConvertFrom-Json
    $manifest = (Get-Content -LiteralPath (Join-Path $bindingRoot 'updates/manifest.json') -Raw) | ConvertFrom-Json
    . (Join-Path $repository 'scripts/package/CmaPackage.Common.ps1')
    Assert-HelperTest ($binding.previousVersion -eq $previous -and $binding.version -ne $previous -and $manifest.claudeSkill.version -eq $binding.version) 'The version must be incremented in the manifest.'
    Assert-HelperTest ($manifest.claudeSkill.sha256 -eq (Get-CmaTreeFingerprint -Path (Join-Path $bindingRoot '.claude/skills/cma-work'))) 'The manifest fingerprint must match the rebound skill tree.'
    Assert-HelperTest ((Get-Content -LiteralPath (Join-Path $bindingRoot '.claude/skills/cma-work/SKILL.md') -Raw).Contains("skill-version: `"$($binding.version)`"")) 'SKILL.md must carry the new version.'
    Assert-HelperThrows { & (Join-Path $repository 'scripts/package/Set-CmaClaudeSkillBinding.ps1') -RepositoryRoot $bindingRoot -Version 'bad version' } 'An invalid version must be refused.'

    $env:CMA_CODEX_WORKSPACES_ROOT = [System.IO.Directory]::CreateDirectory((Join-Path $fixture 'shadow')).FullName
    & (Join-Path $repository 'scripts/agent/Start-CmaAgentSession.ps1') -Agent 'regression' -Purpose 'workflow helper fixture' | Out-Null
    $original = & (Join-Path $repository 'scripts/limitations/Report-CmaWorkflowGap.ps1') -Task 'Original task' -Phase 'agent-workflow' -Category 'local-setup' `
        -Expected 'Tool present' -Actual 'Tool missing' -AttemptedRoutes @('first route', 'second route') -CmaVersion 'test' -UpdateStatus 'skipped' `
        -Workaround 'git log' | ConvertFrom-Json
    $repeat = & (Join-Path $repository 'scripts/limitations/Report-CmaWorkflowGapRepeat.ps1') -RepeatOf $original.id -Note 'still missing' | ConvertFrom-Json
    $repeatReport = Get-Content -LiteralPath $repeat.path -Raw | ConvertFrom-Json
    Assert-HelperTest ($repeat.filed -and $repeatReport.relatedReportId -eq $original.id) 'A repeat must link the original report.'
    Assert-HelperTest ($repeatReport.task -eq 'Original task' -and @($repeatReport.attemptedRoutes).Count -eq 2 -and $repeatReport.actual -like 'Recurred on *: still missing') 'A repeat must copy the original fields and carry the note.'
    Assert-HelperThrows { & (Join-Path $repository 'scripts/limitations/Report-CmaWorkflowGapRepeat.ps1') -RepeatOf ([Guid]::NewGuid()) -Note 'x' } 'An unknown report id must be refused.'

    $shim = Join-Path $repository 'scripts/agent/cma'
    if (-not [OperatingSystem]::IsWindows()) {
        $help = (& bash $shim help) -join "`n"
        Assert-HelperTest ($LASTEXITCODE -eq 0 -and $help.Contains('cma run') -and -not $help.Contains('set -euo')) 'cma help must list the subcommands.'
        & bash $shim no-such-command 2>$null | Out-Null
        Assert-HelperTest ($LASTEXITCODE -eq 2) 'An unknown cma subcommand must exit 2.'
        & bash $shim event 2>$null | Out-Null
        Assert-HelperTest ($LASTEXITCODE -eq 2) 'cma event without arguments must exit 2.'
    }
    [ordered]@{ valid = $true; checks = $script:checks } | ConvertTo-Json
} finally {
    $env:CMA_CODEX_WORKSPACES_ROOT = $savedBase
    if (Test-Path -LiteralPath $fixture) { [System.IO.Directory]::Delete($fixture, $true) }
}
