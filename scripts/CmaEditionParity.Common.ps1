Set-StrictMode -Version Latest

$script:CmaForgeSchemaRelativePath = 'src/main/java/com/hoyin1600p/cma/transport/BridgeActionSchemas.java'
$script:CmaForgeSourceRoot = 'src/main/java'
$script:CmaEditionRoot = 'editions/minecraft-26.1'
$script:CmaEditionActionSourceRoot = 'editions/minecraft-26.1/common/src/main/java'
$script:CmaActionNameLiteralPattern = '"([a-z][a-z0-9_]*(?:\.[a-z0-9_]+)+)"'
$script:CmaActionNameWordPattern = '(?<![\w.])([a-z][a-z0-9_]*(?:\.[a-z0-9_]+)+)(?![\w(])'

function ConvertTo-CmaActionDeclarations {
    param(
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$SourceText,
        [Parameter(Mandatory = $true)][string]$DeclarationPattern
    )
    foreach ($match in [regex]::Matches($SourceText, $DeclarationPattern)) {
        [pscustomobject]@{ Name = $match.Groups[1].Value; Category = $match.Groups[2].Value }
    }
}

function Get-CmaForgeActions {
    param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$SchemaSourceText)
    $actions = @(ConvertTo-CmaActionDeclarations -SourceText $SchemaSourceText `
        -DeclarationPattern '\badd\(\s*values\s*,\s*"([^"]+)"\s*,\s*"([^"]+)"')
    if ($actions.Count -eq 0) {
        throw "No Forge action schemas found; the add(values, ""name"", ""category"", ...) declaration pattern in $script:CmaForgeSchemaRelativePath no longer matches."
    }
    return @($actions | Sort-Object Name -Unique)
}

function Get-CmaEditionActions {
    param([Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$SourceTexts)
    $actions = @(foreach ($text in $SourceTexts) {
        ConvertTo-CmaActionDeclarations -SourceText $text -DeclarationPattern '\bbuilder\.add\(\s*"([^"]+)"\s*,\s*"([^"]+)"'
    })
    if ($actions.Count -eq 0) {
        throw "No edition actions found; the builder.add(""name"", ""category"", ...) declaration pattern under $script:CmaEditionActionSourceRoot no longer matches."
    }
    return @($actions | Sort-Object Name -Unique)
}

function Get-CmaEditionSharedSources {
    param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$BuildScriptText)
    $block = [regex]::Match($BuildScriptText, '(?s)def\s+sharedProtocolSources\s*=\s*\[(.*?)\]')
    if (-not $block.Success) {
        throw "The edition build script no longer declares 'def sharedProtocolSources = [...]'."
    }
    $paths = @([regex]::Matches($block.Groups[1].Value, '"([^"]+\.java)"') | ForEach-Object { "$script:CmaForgeSourceRoot/$($_.Groups[1].Value)" })
    if ($paths.Count -eq 0) { throw 'The edition sharedProtocolSources list is empty.' }
    return $paths
}

function Compare-CmaEditionActions {
    param(
        [Parameter(Mandatory = $true)][object[]]$ForgeActions,
        [Parameter(Mandatory = $true)][object[]]$EditionActions
    )
    $forgeNames = [Collections.Generic.HashSet[string]]::new([string[]]@($ForgeActions.Name))
    $editionNames = [Collections.Generic.HashSet[string]]::new([string[]]@($EditionActions.Name))
    $forgeOnlyByCategory = [ordered]@{}
    foreach ($group in @($ForgeActions | Where-Object { -not $editionNames.Contains($_.Name) } | Group-Object Category | Sort-Object Name)) {
        $forgeOnlyByCategory[$group.Name] = @($group.Group.Name | Sort-Object)
    }
    return [ordered]@{
        shared = @($ForgeActions.Name | Where-Object { $editionNames.Contains($_) } | Sort-Object)
        forgeOnlyCount = @($ForgeActions | Where-Object { -not $editionNames.Contains($_.Name) }).Count
        forgeOnlyByCategory = $forgeOnlyByCategory
        editionOnly = @($EditionActions.Name | Where-Object { -not $forgeNames.Contains($_) } | Sort-Object)
    }
}

function Get-CmaCommitPortVerdict {
    param(
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$ChangedFiles,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$SharedSources,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$TouchedActions
    )
    $unsharedFiles = @($ChangedFiles | Where-Object { $_ -notin $SharedSources })
    if ($unsharedFiles.Count -eq 0) { return 'automatic' }
    if (@($TouchedActions | Where-Object { $_.inEdition }).Count -gt 0) { return 'port-candidate' }
    if (@($TouchedActions).Count -gt 0) { return 'forge-only' }
    return 'review'
}

function Invoke-CmaGit {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot, [Parameter(Mandatory = $true)][string[]]$Arguments)
    $output = & git -C $RepositoryRoot @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "git $($Arguments -join ' ') failed: $($output -join [Environment]::NewLine)" }
    return @($output | ForEach-Object { [string]$_ })
}

function Get-CmaCommitPortReview {
    param(
        [Parameter(Mandatory = $true)][string]$RepositoryRoot,
        [Parameter(Mandatory = $true)][string]$CommitRange,
        [Parameter(Mandatory = $true)][object[]]$ForgeActions,
        [Parameter(Mandatory = $true)][object[]]$EditionActions,
        [Parameter(Mandatory = $true)][string[]]$SharedSources
    )
    $knownActions = [Collections.Generic.HashSet[string]]::new([string[]]@($ForgeActions.Name + $EditionActions.Name))
    $editionNames = [Collections.Generic.HashSet[string]]::new([string[]]@($EditionActions.Name))
    $commits = Invoke-CmaGit -RepositoryRoot $RepositoryRoot -Arguments @('log', '--no-merges', '--reverse', '--format=%H%x1f%s', $CommitRange, '--', $script:CmaForgeSourceRoot)
    $verdictOrder = @{ 'port-candidate' = 0; 'review' = 1; 'forge-only' = 2; 'automatic' = 3 }
    $reviews = foreach ($line in @($commits | Where-Object { $_ })) {
        $sha, $subject = $line -split [char]0x1f, 2
        $changedFiles = @(Invoke-CmaGit -RepositoryRoot $RepositoryRoot -Arguments @('diff-tree', '--no-commit-id', '--name-only', '-r', $sha, '--', $script:CmaForgeSourceRoot) | Where-Object { $_ })
        $diffLines = Invoke-CmaGit -RepositoryRoot $RepositoryRoot -Arguments @('show', '--format=', '--unified=0', $sha, '--', $script:CmaForgeSourceRoot)
        $changedText = ($diffLines | Where-Object { $_ -match '^[+-]' -and $_ -notmatch '^(\+\+\+|---) ' }) -join "`n"
        $commitMessage = (Invoke-CmaGit -RepositoryRoot $RepositoryRoot -Arguments @('log', '-1', '--format=%B', $sha)) -join "`n"
        $diffActionNames = @([regex]::Matches($changedText, $script:CmaActionNameLiteralPattern) | ForEach-Object { $_.Groups[1].Value })
        $messageActionNames = @([regex]::Matches($commitMessage, $script:CmaActionNameWordPattern) | ForEach-Object { $_.Groups[1].Value })
        $touchedActions = @(@($diffActionNames + $messageActionNames) |
            Where-Object { $knownActions.Contains($_) } | Sort-Object -Unique |
            ForEach-Object { [ordered]@{ name = $_; inEdition = $editionNames.Contains($_) } })
        $verdict = Get-CmaCommitPortVerdict -ChangedFiles $changedFiles -SharedSources $SharedSources -TouchedActions $touchedActions
        [ordered]@{
            commit = $sha.Substring(0, 12)
            subject = $subject
            verdict = $verdict
            actions = $touchedActions
            sharedSourceFiles = @($changedFiles | Where-Object { $_ -in $SharedSources })
            otherFiles = @($changedFiles | Where-Object { $_ -notin $SharedSources })
        }
    }
    return @($reviews | Sort-Object { $verdictOrder[$_.verdict] })
}

function Get-CmaEditionParityReport {
    param([Parameter(Mandatory = $true)][string]$RepositoryRoot, [string]$CommitRange = '')
    $schemaPath = Join-Path $RepositoryRoot $script:CmaForgeSchemaRelativePath
    $buildScriptPath = Join-Path $RepositoryRoot "$script:CmaEditionRoot/build.gradle"
    $editionSourceRoot = Join-Path $RepositoryRoot $script:CmaEditionActionSourceRoot
    foreach ($required in $schemaPath, $buildScriptPath, $editionSourceRoot) {
        if (-not (Test-Path -LiteralPath $required)) { throw "Edition parity input is missing: $required" }
    }
    $forgeActions = Get-CmaForgeActions -SchemaSourceText (Get-Content -LiteralPath $schemaPath -Raw)
    $editionTexts = @(Get-ChildItem -LiteralPath $editionSourceRoot -Recurse -File -Filter '*.java' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw })
    $editionActions = Get-CmaEditionActions -SourceTexts $editionTexts
    $sharedSources = Get-CmaEditionSharedSources -BuildScriptText (Get-Content -LiteralPath $buildScriptPath -Raw)
    $report = [ordered]@{
        schemaVersion = 1
        forgeActionCount = $forgeActions.Count
        editionActionCount = $editionActions.Count
        actions = Compare-CmaEditionActions -ForgeActions $forgeActions -EditionActions $editionActions
        sharedSources = @($sharedSources | ForEach-Object { [ordered]@{ path = $_; present = (Test-Path -LiteralPath (Join-Path $RepositoryRoot $_) -PathType Leaf) } })
    }
    if (-not [string]::IsNullOrWhiteSpace($CommitRange)) {
        $report['commitRange'] = $CommitRange
        $report['commits'] = Get-CmaCommitPortReview -RepositoryRoot $RepositoryRoot -CommitRange $CommitRange `
            -ForgeActions $forgeActions -EditionActions $editionActions -SharedSources $sharedSources
    }
    return $report
}
