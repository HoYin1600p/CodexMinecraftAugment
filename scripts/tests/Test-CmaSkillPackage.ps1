[CmdletBinding()]
param([string]$RepositoryRoot = '')

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
} else {
    (Resolve-Path $RepositoryRoot).Path
}
. (Join-Path $root 'scripts\package\CmaPackage.Common.ps1')

function Assert-CmaTest {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

$temporaryRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-skill-package-' + [Guid]::NewGuid().ToString('N'))
$oldLocalAppData = $env:LOCALAPPDATA
$oldSkillRoot = $env:CMA_USER_SKILLS_ROOT
$oldClaudeSkillRoot = $env:CMA_CLAUDE_SKILLS_ROOT
New-Item -ItemType Directory -Path $temporaryRoot -Force | Out-Null
try {
    $env:LOCALAPPDATA = Join-Path $temporaryRoot 'state'
    $env:CMA_USER_SKILLS_ROOT = Join-Path $temporaryRoot 'skills'
    $env:CMA_CLAUDE_SKILLS_ROOT = Join-Path $temporaryRoot 'claude-skills'

    Assert-CmaTest `
        ((ConvertTo-CmaRemoteIdentity 'https://github.com/HoYin1600p/CodexMinecraftAugment.git') -eq
            (ConvertTo-CmaRemoteIdentity 'https://github.com/HoYin1600p/CodexMinecraftAugment')) `
        'Official GitHub remote normalization treated the optional .git suffix as significant.'

    $lineEndingVariant = Join-Path $temporaryRoot 'line-ending-variant'
    Copy-Item -LiteralPath (Join-Path $root '.agents\skills\cma-work') -Destination $lineEndingVariant -Recurse
    foreach ($file in Get-ChildItem -LiteralPath $lineEndingVariant -File -Recurse | Where-Object {
            $_.Extension.ToLowerInvariant() -in '.json', '.md', '.ps1', '.txt', '.yaml', '.yml'
        }) {
        $text = [System.IO.File]::ReadAllText($file.FullName, [System.Text.Encoding]::UTF8)
        $crlf = $text.Replace("`r`n", "`n").Replace("`r", "`n").Replace("`n", "`r`n")
        [System.IO.File]::WriteAllText($file.FullName, $crlf, [System.Text.UTF8Encoding]::new($false))
    }
    Assert-CmaTest `
        ((Get-CmaTreeFingerprint -Path $lineEndingVariant) -eq (Get-CmaTreeFingerprint -Path (Join-Path $root '.agents\skills\cma-work'))) `
        'Skill fingerprint changed across LF/CRLF text variants.'

    $skillText = [System.IO.File]::ReadAllText((Join-Path $root '.agents\skills\cma-work\SKILL.md'))
    Assert-CmaTest (-not $skillText.Contains('with a Minecraft client running CMA')) `
        'The CMA skill still contains the broad incidental-client trigger.'
    Assert-CmaTest ($skillText.Contains('Vault Hunters work is not automatically CMA work')) `
        'The CMA skill does not explicitly reject Vault Hunters-wide routing.'
    Assert-CmaTest ($skillText.Contains('mixin merging, particles, textures, models')) `
        'The CMA skill does not document the required unrelated-mod exclusions.'

    $validation = (& (Join-Path $root 'scripts\package\Test-CmaPackage.ps1') -RepositoryRoot $root -AllowNonOfficialRemote) | ConvertFrom-Json
    Assert-CmaTest $validation.valid 'Package validation did not return valid=true.'

    # A non-official fork remote must still fail Test-CmaPackage.ps1 when -AllowNonOfficialRemote is omitted.
    $forkFixture = Join-Path $temporaryRoot 'fork-remote-fixture'
    New-Item -ItemType Directory -Force -Path (Join-Path $forkFixture 'updates') | Out-Null
    Copy-Item -LiteralPath (Join-Path $root 'updates\manifest.json') -Destination (Join-Path $forkFixture 'updates\manifest.json')
    & git -C $forkFixture init --quiet
    if ($LASTEXITCODE -ne 0) { throw 'Could not initialize the fork-remote fixture.' }
    & git -C $forkFixture remote add origin 'https://example.com/fork/CodexMinecraftAugment.git'
    if ($LASTEXITCODE -ne 0) { throw 'Could not add non-official origin to the fork-remote fixture.' }
    $forkRejected = $false
    $forkError = ''
    try {
        & (Join-Path $root 'scripts\package\Test-CmaPackage.ps1') -RepositoryRoot $forkFixture | Out-Null
    } catch {
        $forkRejected = $true
        $forkError = $_.Exception.Message
    }
    Assert-CmaTest ($forkRejected -and $forkError -match 'Repository origin does not match an official remote in the package manifest\.') `
        "Test-CmaPackage.ps1 did not reject a non-official fork remote without -AllowNonOfficialRemote (got: $forkError)."

    $firstInstall = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest $firstInstall.installed 'The first isolated skill installation did not install.'
    $savedState = Get-Content -LiteralPath (Join-Path $env:LOCALAPPDATA 'CodexMinecraftAugment\package\state.json') -Raw | ConvertFrom-Json
    Assert-CmaTest ([string]$savedState.repositoryRoot -eq $root) 'Skill installation did not retain the canonical repository path.'
    Push-Location $temporaryRoot
    try {
        $resolvedFromInstalledSkill = & (Join-Path $firstInstall.destination 'scripts\Start-CmaWork.ps1') `
            -Agent 'isolated test' -Purpose 'resolve repository' -ResolveRepositoryOnly
    } finally {
        Pop-Location
    }
    Assert-CmaTest ([string]$resolvedFromInstalledSkill -eq $root) `
        'The installed skill could not resolve its saved canonical repository path outside the checkout.'
    # Installed Codex helpers must work outside the repository without consuming the other adapter's feed state.
    foreach ($helper in 'CmaSkillCommon.ps1', 'Get-CmaUpdates.ps1', 'CmaGuiHelpers.ps1', 'Remove-SecretFromLogs.ps1') {
        $helperPath = Join-Path $firstInstall.destination "scripts\$helper"
        Assert-CmaTest (Test-Path -LiteralPath $helperPath -PathType Leaf) "Installed Codex copy lacks scripts\$helper."
        $parseErrors = $null
        [System.Management.Automation.Language.Parser]::ParseFile($helperPath, [ref]$null, [ref]$parseErrors) | Out-Null
        Assert-CmaTest ($parseErrors.Count -eq 0) "Installed Codex scripts\$helper does not parse."
    }
    $codexSeen = Join-Path $temporaryRoot 'codex-feed-seen.txt'
    Push-Location $temporaryRoot
    try {
        $codexFeed = Join-Path $firstInstall.destination 'scripts\Get-CmaUpdates.ps1'
        $unread = (& pwsh -NoProfile -NonInteractive -File $codexFeed -SeenFile $codexSeen) -join "`n"
        Assert-CmaTest ($unread -match "== #$($validation.sequence) ") 'Installed Codex helper did not resolve the saved repository/feed.'
        $null = & pwsh -NoProfile -NonInteractive -File $codexFeed -SeenFile $codexSeen -Acknowledge
        Assert-CmaTest ([int](Get-Content -LiteralPath $codexSeen -Raw) -eq [int]$validation.sequence) 'Codex feed acknowledgement was not retained.'
        $read = (& pwsh -NoProfile -NonInteractive -File $codexFeed -SeenFile $codexSeen) -join "`n"
        Assert-CmaTest ($read -match 'nothing new') 'Acknowledged Codex feed entries were returned again.'
    } finally { Pop-Location }

    # The shared package state can remember another worktree. Codex defaults must resolve back to its main checkout.
    $canonicalFixture = Join-Path $temporaryRoot 'canonical-checkout'
    $worktreeFixture = Join-Path $temporaryRoot 'saved-worktree'
    New-Item -ItemType Directory -Force -Path (Join-Path $canonicalFixture 'updates'), (Join-Path $canonicalFixture 'scripts/agent') | Out-Null
    [IO.File]::WriteAllText((Join-Path $canonicalFixture 'updates/manifest.json'), '{}')
    [IO.File]::WriteAllText((Join-Path $canonicalFixture 'scripts/agent/Start-CmaAgentSession.ps1'), '# fixture')
    & git -C $canonicalFixture init --quiet
    if ($LASTEXITCODE -ne 0) { throw 'Could not initialize the canonical-checkout fixture.' }
    & git -C $canonicalFixture add .
    & git -C $canonicalFixture -c user.name='CMA Test' -c user.email='cma-test@example.invalid' commit --quiet -m 'Add resolver fixture'
    if ($LASTEXITCODE -ne 0) { throw 'Could not commit the resolver fixture.' }
    & git -C $canonicalFixture worktree add --detach --quiet $worktreeFixture HEAD
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the saved worktree fixture.' }
    $fixtureStatePath = Join-Path $env:LOCALAPPDATA 'CodexMinecraftAugment/package/state.json'
    $originalFixtureState = [IO.File]::ReadAllText($fixtureStatePath)
    $worktreeState = $originalFixtureState | ConvertFrom-Json
    $worktreeState.repositoryRoot = $worktreeFixture
    [IO.File]::WriteAllText($fixtureStatePath, ($worktreeState | ConvertTo-Json -Depth 50))
    Push-Location $temporaryRoot
    try {
        $resolvedFromSavedWorktree = & (Join-Path $firstInstall.destination 'scripts/Start-CmaWork.ps1') -Agent 'isolated test' -Purpose 'resolve repository' -ResolveRepositoryOnly
        Assert-CmaTest ([IO.Path]::GetFullPath([string]$resolvedFromSavedWorktree) -eq [IO.Path]::GetFullPath($canonicalFixture)) 'Installed Codex startup resolved the saved worktree instead of the canonical checkout.'
    } finally {
        Pop-Location
        [IO.File]::WriteAllText($fixtureStatePath, $originalFixtureState)
    }

    $secondInstall = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest $secondInstall.current 'The second isolated skill installation was not a verified no-op.'

    $config = (& (Join-Path $root 'scripts\package\Set-CmaPackagePreference.ps1') `
        -JarInstallPolicy ask -UpdateChannel development -ReplaceInstances) | ConvertFrom-Json
    Assert-CmaTest ([string]$config.jarInstallPolicy -eq 'ask') 'JAR policy was not retained.'
    Assert-CmaTest ([string]$config.updateChannel -eq 'development') 'Update channel was not retained.'

    $status = (& (Join-Path $root 'scripts\package\Get-CmaPackageStatus.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest ([string]$status.remoteStatus -eq 'not_checked') 'A local-only status check unexpectedly used the network.'
    Assert-CmaTest $status.installedSkillCurrent 'The isolated installed skill was not recognized.'

    # --- Claude Code skill copy (temp roots only) ---
    $manifest = Get-CmaPackageManifest -RepositoryRoot $root
    Assert-CmaTest ((Test-CmaClaudeSkillBound -Manifest $manifest)) 'The manifest does not bind the Claude skill.'
    Assert-CmaTest ($validation.claudeSkillSha256 -eq $manifest.claudeSkill.sha256) 'Package validation did not report the Claude skill fingerprint.'
    $claudeDest = Join-Path $env:CMA_CLAUDE_SKILLS_ROOT ([string]$manifest.claudeSkill.name)
    Assert-CmaTest (-not (Test-Path -LiteralPath $env:CMA_CLAUDE_SKILLS_ROOT)) 'Default Codex-only installs touched the Claude skills root.'
    Assert-CmaTest (-not $status.installedClaudeSkillCurrent) 'Status reported a Claude copy that is not installed.'

    $dry = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent claude -DryRun) | ConvertFrom-Json
    Assert-CmaTest ($dry.dryRun -and $dry.wouldInstall -and -not $dry.installed) 'Claude dry run did not report a pending install.'
    Assert-CmaTest (-not (Test-Path -LiteralPath $env:CMA_CLAUDE_SKILLS_ROOT)) 'Claude dry run wrote to the skills root.'

    $claudeOnly = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent claude) | ConvertFrom-Json
    Assert-CmaTest ($claudeOnly.installed -and $claudeOnly.agent -eq 'claude' -and $claudeOnly.destination -eq $claudeDest) 'Claude-only install did not install to the Claude root.'
    Assert-CmaTest ((Get-CmaTreeFingerprint -Path $claudeDest) -eq [string]$manifest.claudeSkill.sha256) 'Installed Claude copy does not match the manifest fingerprint.'
    Assert-CmaTest (Test-Path -LiteralPath (Join-Path $claudeDest 'scripts\Start-CmaWork.ps1')) 'Installed Claude copy lacks its startup script.'
    $claudeAgain = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent claude) | ConvertFrom-Json
    Assert-CmaTest ($claudeAgain.current -and -not $claudeAgain.installed) 'Second Claude install was not a verified no-op.'
    # The installed copy's helpers resolve the checkout from the saved package state, outside the checkout.
    foreach ($helper in 'CmaSkillCommon.ps1', 'Get-CmaUpdates.ps1', 'CmaGuiHelpers.ps1') {
        Assert-CmaTest (Test-Path -LiteralPath (Join-Path $claudeDest "scripts\$helper") -PathType Leaf) "Installed Claude copy lacks scripts\$helper."
        $parseErrors = $null
        [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $claudeDest "scripts\$helper"), [ref]$null, [ref]$parseErrors) | Out-Null
        Assert-CmaTest ($parseErrors.Count -eq 0) "Installed scripts\$helper does not parse."
    }
    $seenFile = Join-Path $temporaryRoot 'feed-seen.txt'
    $newestSequence = [int]$manifest.sequence
    Push-Location $temporaryRoot
    try {
        $unread = (& pwsh -NoProfile -File (Join-Path $claudeDest 'scripts\Get-CmaUpdates.ps1') -SeenFile $seenFile) -join "`n"
        Assert-CmaTest ($unread -match "newest $newestSequence\)" -and $unread -match "== #$newestSequence ") 'Installed Get-CmaUpdates did not list the unread feed from outside the checkout.'
        $null = & pwsh -NoProfile -File (Join-Path $claudeDest 'scripts\Get-CmaUpdates.ps1') -SeenFile $seenFile -Acknowledge
        Assert-CmaTest ([int](Get-Content -LiteralPath $seenFile -Raw) -eq $newestSequence) 'Get-CmaUpdates -Acknowledge did not record the newest sequence.'
        $again = (& pwsh -NoProfile -File (Join-Path $claudeDest 'scripts\Get-CmaUpdates.ps1') -SeenFile $seenFile) -join "`n"
        Assert-CmaTest ($again -match 'nothing new') 'Get-CmaUpdates still listed acknowledged entries.'
    } finally {
        Pop-Location
    }
    $bothStatus = (& (Join-Path $root 'scripts\package\Get-CmaPackageStatus.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest ($bothStatus.installedSkillCurrent -and $bothStatus.installedClaudeSkillCurrent) 'Status did not report both skill copies current.'
    Assert-CmaTest ($bothStatus.installedClaudeSkillPath -eq $claudeDest) 'Status reported the wrong Claude skill path.'
    $claudeState = Get-Content -LiteralPath (Join-Path $env:LOCALAPPDATA 'CodexMinecraftAugment\package\state.json') -Raw | ConvertFrom-Json
    Assert-CmaTest ([string]$claudeState.installedClaudeSkillFingerprint -eq [string]$manifest.claudeSkill.sha256) 'State did not record the Claude skill fingerprint.'

    # A locally modified copy is backed up and restored (same convention as the Codex copy).
    [System.IO.File]::AppendAllText((Join-Path $claudeDest 'SKILL.md'), "`nlocal edit`n")
    $modifiedStatus = (& (Join-Path $root 'scripts\package\Get-CmaPackageStatus.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest (-not $modifiedStatus.installedClaudeSkillCurrent -and $modifiedStatus.installedSkillCurrent) 'Status did not isolate a modified Claude copy.'
    $dryModified = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent claude -DryRun) | ConvertFrom-Json
    Assert-CmaTest ($dryModified.wouldReplaceExisting -and -not $dryModified.installed) 'Dry run did not report the replacement.'
    Assert-CmaTest ((Get-Content -LiteralPath (Join-Path $claudeDest 'SKILL.md') -Raw).Contains('local edit')) 'Dry run changed the modified Claude copy.'
    # The automatic update path (no network) restores it and keeps the Codex copy current.
    $updated = (& (Join-Path $root 'scripts\package\Update-CmaPackage.ps1') -Operation auto -RepositoryRoot $root -NoFetch -AllowNonOfficialRemote) | ConvertFrom-Json
    Assert-CmaTest ($updated.skill.current -and $updated.skill.claude.installed -and $updated.skill.claude.backup) 'Automatic update did not refresh the modified Claude copy with a backup.'
    Assert-CmaTest ((Get-CmaTreeFingerprint -Path $claudeDest) -eq [string]$manifest.claudeSkill.sha256) 'Automatic update left a stale Claude copy.'
    Assert-CmaTest (Test-Path -LiteralPath $updated.skill.claude.backup) 'The Claude skill backup was not retained.'

    Push-Location $temporaryRoot
    try {
        $resolvedFromClaudeCopy = & (Join-Path $claudeDest 'scripts\Start-CmaWork.ps1') -Agent 'isolated test' -Purpose 'resolve repository' -ResolveRepositoryOnly
    } finally { Pop-Location }
    Assert-CmaTest ([string]$resolvedFromClaudeCopy -eq $root) 'The installed Claude copy could not resolve the canonical repository.'

    # All: fresh roots get both copies through one command.
    $allCodex = Join-Path $temporaryRoot 'all-codex'
    $allClaude = Join-Path $temporaryRoot 'all-claude'
    $all = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent all `
        -DestinationRoot $allCodex -ClaudeDestinationRoot $allClaude) | ConvertFrom-Json
    Assert-CmaTest ($all.installed -and $all.claude.installed) 'Install -Agent all did not install both copies.'
    Assert-CmaTest ((Get-CmaTreeFingerprint -Path (Join-Path $allCodex 'cma-work')) -eq [string]$manifest.skill.sha256) 'All: Codex copy mismatch.'
    Assert-CmaTest ((Get-CmaTreeFingerprint -Path (Join-Path $allClaude 'cma-work')) -eq [string]$manifest.claudeSkill.sha256) 'All: Claude copy mismatch.'
    $dryAll = Join-Path $temporaryRoot 'dry-all'
    $null = & (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root -Agent all -DryRun `
        -DestinationRoot (Join-Path $dryAll 'c') -ClaudeDestinationRoot (Join-Path $dryAll 'a')
    Assert-CmaTest (-not (Test-Path -LiteralPath $dryAll)) 'Dry run -Agent all created directories.'

    $prismRoot = Join-Path $temporaryRoot 'PrismLauncher'
    $instanceRoot = Join-Path $prismRoot 'instances\cma-package-test'
    New-Item -ItemType Directory -Path (Join-Path $instanceRoot '.minecraft') -Force | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $prismRoot 'prismlauncher.cfg'), "[General]`nInstanceDir=instances`n")
    [System.IO.File]::WriteAllText((Join-Path $instanceRoot 'instance.cfg'), "[General]`nname=CMA Package Test`n")
    [System.IO.File]::WriteAllText(
        (Join-Path $instanceRoot 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }, @{ uid = 'net.minecraftforge'; version = '40.2.0' }) } | ConvertTo-Json -Depth 5)
    )
    $jarDryRun = (& (Join-Path $root 'scripts\package\Install-CmaJar.ps1') `
        -InstanceName 'CMA Package Test' -RepositoryRoot $root -PrismRoot $prismRoot -DryRun) | ConvertFrom-Json
    Assert-CmaTest $jarDryRun.dryRun 'The isolated JAR installer did not report a dry run.'
    # The jar is chosen from the manifest by the instance's Minecraft version and loader (a manifest without
    # mod.editions still describes the Forge 1.18.2 jar, so both manifest shapes select it).
    Assert-CmaTest ($jarDryRun.result -eq 'dry-run' -and $jarDryRun.minecraftVersion -eq '1.18.2' -and $jarDryRun.loader -eq 'forge') `
        'The JAR installer did not report the instance version and loader.'
    Assert-CmaTest ([System.IO.Path]::GetFileName([string]$jarDryRun.source) -eq [System.IO.Path]::GetFileName([string]$manifest.mod.jarPath)) `
        'The Forge 1.18.2 instance did not get the Forge 1.18.2 manifest jar.'
    # An instance without a matching build is skipped with a reason; it does not fail the update.
    $unsupported = Join-Path $prismRoot 'instances\cma-package-unsupported'
    New-Item -ItemType Directory -Path (Join-Path $unsupported '.minecraft') -Force | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $unsupported 'instance.cfg'), "[General]`nname=CMA Package Unsupported`n")
    [System.IO.File]::WriteAllText(
        (Join-Path $unsupported 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.7.10' }, @{ uid = 'net.minecraftforge'; version = '10.13.4' }) } | ConvertTo-Json -Depth 5)
    )
    $jarSkipped = (& (Join-Path $root 'scripts\package\Install-CmaJar.ps1') `
        -InstanceName 'CMA Package Unsupported' -RepositoryRoot $root -PrismRoot $prismRoot) | ConvertFrom-Json
    Assert-CmaTest ($jarSkipped.skipped -and $jarSkipped.result -eq 'skipped' -and -not $jarSkipped.installed -and [string]$jarSkipped.reason -match 'Available builds:') `
        'An instance without a matching CMA build was not skipped with a reason.'
    Assert-CmaTest (-not (Test-Path -LiteralPath (Join-Path $unsupported '.minecraft\mods'))) 'A skipped instance was modified.'
    Assert-CmaTest (-not (Test-Path -LiteralPath (Join-Path $instanceRoot '.minecraft\mods'))) `
        'The JAR installer dry run created the mods directory.'
    Assert-CmaTest $jarDryRun.history.dryRun 'The JAR installer did not dry-run local-history registration.'
    . (Join-Path $root 'scripts/history/CmaHistoryPrivacy.Common.ps1')
    Assert-CmaTest `
        ([string]$jarDryRun.history.historyRoot -eq (Get-CmaHistoryRoot -RepositoryRoot $root)) `
        'The JAR installer did not target the external shadow runtime/history root.'
    Assert-CmaTest (-not (Test-Path -LiteralPath $jarDryRun.history.pointer -PathType Leaf)) `
        'The JAR installer dry run wrote a history pointer into the instance.'

    $gapLog = Join-Path $temporaryRoot 'windows-control-gaps.jsonl'
    $record = (& (Join-Path $root 'scripts\limitations\Report-CmaWindowsControlGap.ps1') `
        -Task 'Confirm a launcher-only interaction for test coverage.' `
        -Phase launcher `
        -CmaVersion '0.15.0-dev' `
        -SkillVersion '1.0.0' `
        -AttemptedRoutes @('Prism semantic status', 'CMA package status') `
        -WindowsAction 'Clicked an intentionally unsupported launcher control.' `
        -Outcome 'The test interaction completed.' `
        -EvidenceSession 'isolated-test-session' `
        -SuggestedCapability 'Expose this launcher control through the Prism helper.' `
        -LogPath $gapLog `
        -WindowsControlUsed `
        -LatestStableChecked) | ConvertFrom-Json
    Assert-CmaTest (Test-Path -LiteralPath $gapLog -PathType Leaf) 'The isolated gap log was not created.'

    $outbox = Join-Path $temporaryRoot 'outbox'
    $prepared = (& (Join-Path $root 'scripts\limitations\Submit-CmaWindowsControlGap.ps1') `
        -GapId $record.id -RepositoryRoot $root -LogPath $gapLog -OutboxRoot $outbox) | ConvertFrom-Json
    Assert-CmaTest (-not $prepared.submitted) 'Gap preparation submitted without approval.'
    $body = Get-Content -LiteralPath $prepared.bodyPath -Raw
    Assert-CmaTest ($body.Contains([string]$record.id)) 'Prepared gap issue omitted its identifier.'
    Assert-CmaTest (-not $body.Contains('$($record.')) 'Prepared gap issue contains an unexpanded expression.'

    $rejected = $false
    try {
        & (Join-Path $root 'scripts\limitations\Report-CmaWindowsControlGap.ps1') `
            -Task 'Rejected test' -Phase launcher -CmaVersion x -SkillVersion x `
            -AttemptedRoutes @('route') -WindowsAction action -Outcome outcome `
            -EvidenceSession test -LogPath $gapLog -LatestStableChecked | Out-Null
    } catch {
        $rejected = $true
    }
    Assert-CmaTest $rejected 'Gap reporter accepted a record when Windows control was not used.'

    [ordered]@{
        valid = $true
        packageVersion = $validation.packageVersion
        skillSha256 = $validation.skillSha256
        isolatedSkillInstall = $firstInstall.destination
        preparedGap = $prepared.bodyPath
    } | ConvertTo-Json -Depth 20
} finally {
    $env:LOCALAPPDATA = $oldLocalAppData
    $env:CMA_USER_SKILLS_ROOT = $oldSkillRoot
    $env:CMA_CLAUDE_SKILLS_ROOT = $oldClaudeSkillRoot
    $fullTemporaryRoot = [System.IO.Path]::GetFullPath($temporaryRoot)
    $systemTemporaryRoot = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
    if ($fullTemporaryRoot.StartsWith($systemTemporaryRoot, [StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $fullTemporaryRoot)) {
        Remove-Item -LiteralPath $fullTemporaryRoot -Recurse -Force
    }
}
