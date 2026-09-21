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
New-Item -ItemType Directory -Path $temporaryRoot -Force | Out-Null
try {
    $env:LOCALAPPDATA = Join-Path $temporaryRoot 'state'
    $env:CMA_USER_SKILLS_ROOT = Join-Path $temporaryRoot 'skills'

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

    $validation = (& (Join-Path $root 'scripts\package\Test-CmaPackage.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest $validation.valid 'Package validation did not return valid=true.'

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
    $secondInstall = (& (Join-Path $root 'scripts\package\Install-CmaSkill.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest $secondInstall.current 'The second isolated skill installation was not a verified no-op.'

    $config = (& (Join-Path $root 'scripts\package\Set-CmaPackagePreference.ps1') `
        -JarInstallPolicy ask -UpdateChannel development -ReplaceInstances) | ConvertFrom-Json
    Assert-CmaTest ([string]$config.jarInstallPolicy -eq 'ask') 'JAR policy was not retained.'
    Assert-CmaTest ([string]$config.updateChannel -eq 'development') 'Update channel was not retained.'

    $status = (& (Join-Path $root 'scripts\package\Get-CmaPackageStatus.ps1') -RepositoryRoot $root) | ConvertFrom-Json
    Assert-CmaTest ([string]$status.remoteStatus -eq 'not_checked') 'A local-only status check unexpectedly used the network.'
    Assert-CmaTest $status.installedSkillCurrent 'The isolated installed skill was not recognized.'

    $prismRoot = Join-Path $temporaryRoot 'PrismLauncher'
    $instanceRoot = Join-Path $prismRoot 'instances\cma-package-test'
    New-Item -ItemType Directory -Path (Join-Path $instanceRoot '.minecraft') -Force | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $prismRoot 'prismlauncher.cfg'), "[General]`nInstanceDir=instances`n")
    [System.IO.File]::WriteAllText((Join-Path $instanceRoot 'instance.cfg'), "[General]`nname=CMA Package Test`n")
    [System.IO.File]::WriteAllText(
        (Join-Path $instanceRoot 'mmc-pack.json'),
        (@{ components = @(@{ uid = 'net.minecraft'; version = '1.18.2' }) } | ConvertTo-Json -Depth 5)
    )
    $jarDryRun = (& (Join-Path $root 'scripts\package\Install-CmaJar.ps1') `
        -InstanceName 'CMA Package Test' -RepositoryRoot $root -PrismRoot $prismRoot -DryRun) | ConvertFrom-Json
    Assert-CmaTest $jarDryRun.dryRun 'The isolated JAR installer did not report a dry run.'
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
    $fullTemporaryRoot = [System.IO.Path]::GetFullPath($temporaryRoot)
    $systemTemporaryRoot = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
    if ($fullTemporaryRoot.StartsWith($systemTemporaryRoot, [StringComparison]::OrdinalIgnoreCase) -and
        (Test-Path -LiteralPath $fullTemporaryRoot)) {
        Remove-Item -LiteralPath $fullTemporaryRoot -Recurse -Force
    }
}
