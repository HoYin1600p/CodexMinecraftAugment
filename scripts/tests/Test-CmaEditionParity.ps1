[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../CmaEditionParity.Common.ps1')

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

function Assert-Throws {
    param([scriptblock]$Action, [string]$Message)
    $threw = $false
    try { & $Action | Out-Null } catch { $threw = $true }
    Assert-True $threw $Message
}

function Write-FixtureFile {
    param([string]$Root, [string]$RelativePath, [string]$Content)
    $path = Join-Path $Root $RelativePath
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $path) | Out-Null
    [System.IO.File]::WriteAllText($path, $Content, [System.Text.UTF8Encoding]::new($false))
}

function Invoke-FixtureGit {
    param([string]$Root, [string[]]$Arguments)
    $output = & git -C $Root @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Fixture git $($Arguments -join ' ') failed: $output" }
}

$forgeSchemas = @'
add(values, "state.chat", "state", true, "Read chat.",
add(values,
    "key.raw", "input", false,
add(values, "client.quit", "client", false, "Quit.",
'@
$forgeActions = Get-CmaForgeActions -SchemaSourceText $forgeSchemas
Assert-True ((@($forgeActions.Name) -join ',') -eq 'client.quit,key.raw,state.chat') 'Forge schema declarations, including multi-line ones, must be read.'
Assert-Throws { Get-CmaForgeActions -SchemaSourceText 'nothing here' } 'A schema file without declarations must fail instead of reporting zero actions.'

$editionActions = Get-CmaEditionActions -SourceTexts @('builder.add("state.chat", "state", true,', 'builder.add("wait.chunks", "wait", true,', 'builder.add("client.quit", "client", false,')
Assert-True ((@($editionActions.Name) -join ',') -eq 'client.quit,state.chat,wait.chunks') 'Edition builder.add declarations must be read across files.'
Assert-Throws { Get-CmaEditionActions -SourceTexts @('class Empty {}') } 'Edition sources without declarations must fail.'

$comparison = Compare-CmaEditionActions -ForgeActions $forgeActions -EditionActions $editionActions
Assert-True ((@($comparison.shared) -join ',') -eq 'client.quit,state.chat') 'Shared actions must be listed.'
Assert-True ((@($comparison.forgeOnlyByCategory['input']) -join ',') -eq 'key.raw' -and $comparison.forgeOnlyCount -eq 1) 'Forge-only actions must be grouped by category.'
Assert-True ((@($comparison.editionOnly) -join ',') -eq 'wait.chunks') 'Edition-only actions must be listed.'

$sharedSources = Get-CmaEditionSharedSources -BuildScriptText "def sharedProtocolSources = [`n    `"com/hoyin1600p/cma/api/ActionStatus.java`",`n]"
Assert-True ($sharedSources -contains 'src/main/java/com/hoyin1600p/cma/api/ActionStatus.java') 'Shared sources must resolve to repository paths.'
Assert-Throws { Get-CmaEditionSharedSources -BuildScriptText 'plugins {}' } 'A build script without the shared source list must fail.'

Assert-True ((Get-CmaCommitPortVerdict -ChangedFiles @('src/main/java/a/Shared.java') -SharedSources @('src/main/java/a/Shared.java') -TouchedActions @([ordered]@{ name = 'state.chat'; inEdition = $true })) -eq 'automatic') 'Changes limited to shared sources reach the edition automatically.'
Assert-True ((Get-CmaCommitPortVerdict -ChangedFiles @('src/main/java/a/Other.java') -SharedSources @() -TouchedActions @([ordered]@{ name = 'key.raw'; inEdition = $false })) -eq 'forge-only') 'Changes to Forge-only actions must be forge-only.'
Assert-True ((Get-CmaCommitPortVerdict -ChangedFiles @('src/main/java/a/Other.java') -SharedSources @() -TouchedActions @()) -eq 'review') 'Changes without a recognised action need review.'

$repository = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-edition-parity-' + [Guid]::NewGuid().ToString('N'))
try {
    New-Item -ItemType Directory -Path $repository | Out-Null
    Invoke-FixtureGit $repository @('init', '-q')
    Invoke-FixtureGit $repository @('config', 'user.email', 'parity-test@example.invalid')
    Invoke-FixtureGit $repository @('config', 'user.name', 'Parity Test')
    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/transport/BridgeActionSchemas.java' $forgeSchemas
    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/api/ActionStatus.java' 'enum ActionStatus { A }'
    Write-FixtureFile $repository 'editions/minecraft-26.1/build.gradle' "def sharedProtocolSources = [`n    `"com/hoyin1600p/cma/api/ActionStatus.java`",`n]"
    Write-FixtureFile $repository 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/actions/StateActions.java' 'builder.add("state.chat", "state", true,'
    Write-FixtureFile $repository 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/actions/ClientActions.java' 'builder.add("client.quit", "client", false,'
    Write-FixtureFile $repository 'editions/minecraft-1.21.1/build.gradle' @'
def sharedProtocolSources = ["com/hoyin1600p/cma/api/ActionStatus.java"]
def sharedEditionSources = [
    "com/hoyin1600p/cma/edition/actions/StateActions.java",
    "com/hoyin1600p/cma/edition/actions/ClientActions.java",
]
'@
    Write-FixtureFile $repository 'editions/minecraft-1.21.1/common/src/main/java/Extra.java' 'builder.add("wait.chunks", "wait", true,'
    Write-FixtureFile $repository 'editions/minecraft-1.18.2/build.gradle' 'def sharedEditionSources = ["com/hoyin1600p/cma/edition/actions/**"]'
    Write-FixtureFile $repository 'editions/minecraft-1.18.2/fabric/src/main/java/Loader.java' 'class Loader {}'
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Baseline')

    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/state/ChatCapture.java' 'class ChatCapture { }'
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Capture client-side text in state.chat')
    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/control/RawKeys.java' 'class RawKeys { String name = "key.raw"; }'
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Add raw keys')
    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/api/ActionStatus.java' 'enum ActionStatus { A, B }'
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Extend shared status')
    Write-FixtureFile $repository 'src/main/java/com/hoyin1600p/cma/world/Internal.java' 'class Internal { }'
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Refactor internals')

    $report = Get-CmaEditionParityReport -RepositoryRoot $repository -CommitRange 'HEAD~4..HEAD'
    $verdicts = @($report.commits | ForEach-Object { "$($_.subject)=$($_.verdict)" })
    Assert-True ($report.forgeActionCount -eq 3 -and $report.editionActionCount -eq 2) 'The report must count both action sets.'
    Assert-True (@($report.sharedSources | Where-Object { -not $_.present }).Count -eq 0) 'Present shared sources must be reported as present.'
    Assert-True ($verdicts[0] -eq 'Capture client-side text in state.chat=port-candidate') "An action named only in the commit message must still make a port candidate, first in the list: $($verdicts -join '; ')"
    Assert-True ('Add raw keys=forge-only' -in $verdicts) 'A Forge-only action literal must be classified forge-only.'
    Assert-True ('Extend shared status=automatic' -in $verdicts) 'A shared-source change must be automatic.'
    Assert-True ('Refactor internals=review' -in $verdicts) 'An unrecognised change must need review.'
    Assert-True (-not $report.Contains('commits') -or $report.commitRange -eq 'HEAD~4..HEAD') 'The commit range must be echoed.'
    Assert-True (-not (Get-CmaEditionParityReport -RepositoryRoot $repository).Contains('commits')) 'Without a range the report must not analyse commits.'
    Assert-Throws { Get-CmaEditionParityReport -RepositoryRoot $repository -CommitRange 'no-such-ref..HEAD' } 'An invalid commit range must fail.'

    Assert-True ($report.editions.Count -eq 3) 'Every edition directory must have a parity result.'
    $modern = @($report.editions | Where-Object { $_.edition -eq 'minecraft-1.21.1' })[0]
    Assert-True ($modern.editionActionCount -eq 3) 'Edition actions must include locally declared and shared edition actions.'
    Assert-True ((@($modern.missingActions) -join ',') -eq 'key.raw') 'Missing actions must be reported per edition.'
    Assert-True ((@($modern.extraActions) -join ',') -eq 'wait.chunks') 'Extra actions must be reported per edition.'
    $older = @($report.editions | Where-Object { $_.edition -eq 'minecraft-1.18.2' })[0]
    Assert-True ($older.editionActionCount -eq 2) 'Ant glob includes must resolve shared actions.'

    Write-FixtureFile $repository 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/actions/StateActions.java' "builder.add(`"state.chat`", `"state`", true,`n// Changed shared implementation"
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Fix shared state.chat')
    Write-FixtureFile $repository 'editions/minecraft-1.21.1/common/src/main/java/Extra.java' "builder.add(`"wait.chunks`", `"wait`", true,`n// Changed edition implementation"
    Invoke-FixtureGit $repository @('add', '-A')
    Invoke-FixtureGit $repository @('commit', '-q', '-m', 'Fix wait.chunks')
    $editionReport = Get-CmaEditionParityReport -RepositoryRoot $repository -CommitRange 'HEAD~2..HEAD'
    foreach ($editionResult in $editionReport.editions) {
        $sharedCommit = @($editionResult.commits | Where-Object { $_.subject -eq 'Fix shared state.chat' })
        Assert-True ($sharedCommit.Count -eq 1 -and $sharedCommit[0].verdict -eq 'automatic') 'Shared 26.1 common fixes must reach every including edition automatically.'
    }
    Assert-True (@($editionReport.commits | Where-Object { $_.subject -eq 'Fix wait.chunks' }).Count -eq 1) 'Commit discovery must include other edition source changes.'
    $modern = @($editionReport.editions | Where-Object { $_.edition -eq 'minecraft-1.21.1' })[0]
    Assert-True (@($modern.commits | Where-Object { $_.subject -eq 'Fix wait.chunks' -and $_.verdict -eq 'automatic' }).Count -eq 1) 'An edition already contains its own source changes.'
} finally {
    if (Test-Path -LiteralPath $repository) {
        Get-ChildItem -LiteralPath $repository -Recurse -Force -File | ForEach-Object { $_.Attributes = 'Normal' }
        [System.IO.Directory]::Delete($repository, $true)
    }
}

# Real-tree assertion: once shared Baritone Java is merged, all 6 Baritone actions must be shared across every edition.
$realRepoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$sharedBaritoneJava = Join-Path $realRepoRoot 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/actions/BaritoneActions.java'
if (Test-Path -LiteralPath $sharedBaritoneJava -PathType Leaf) {
    $realReport = Get-CmaEditionParityReport -RepositoryRoot $realRepoRoot
    $expectedSharedBaritone = @(
        'baritone.goto',
        'baritone.stop',
        'baritone.policy',
        'baritone.status',
        'world.checkpoint.return',
        'world.harvest.tree'
    )
    foreach ($ed in $realReport.editions) {
        foreach ($actName in $expectedSharedBaritone) {
            Assert-True ($ed.actions.shared -contains $actName) "Real-tree parity: edition '$($ed.edition)' must share '$actName'."
        }
    }
} else {
    Write-Output 'Skipping real-tree Baritone shared-action parity check (shared BaritoneActions.java not yet merged in this worktree).'
}

Write-Output 'CMA edition parity tests passed.'
