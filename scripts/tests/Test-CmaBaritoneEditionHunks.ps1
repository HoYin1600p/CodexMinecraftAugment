[CmdletBinding()]
param(
    [string]$RepositoryRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
}

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

function Get-MethodBody {
    param(
        [Parameter(Mandatory = $true)][string]$SourceText,
        [Parameter(Mandatory = $true)][string]$SignaturePattern,
        [Parameter(Mandatory = $true)][string]$ContextLabel
    )
    $match = [regex]::Match($SourceText, $SignaturePattern)
    Assert-True $match.Success "Could not locate '$SignaturePattern' in $ContextLabel."
    $braceStart = $SourceText.IndexOf('{', $match.Index)
    Assert-True ($braceStart -ge 0) "Could not locate opening brace for '$SignaturePattern' in $ContextLabel."
    $depth = 0
    for ($i = $braceStart; $i -lt $SourceText.Length; $i++) {
        $ch = $SourceText[$i]
        if ($ch -eq '{') {
            $depth++
        } elseif ($ch -eq '}') {
            $depth--
            if ($depth -eq 0) {
                return $SourceText.Substring($braceStart, $i - $braceStart + 1)
            }
        }
    }
    throw "Unbalanced braces while parsing '$SignaturePattern' in $ContextLabel."
}

function Get-CommandLiterals {
    param([Parameter(Mandatory = $true)][string]$SourceText)
    return @([regex]::Matches($SourceText, 'literal\.apply\(\s*"([^"]+)"\s*\)') | ForEach-Object { $_.Groups[1].Value })
}

function Get-CommandArguments {
    param([Parameter(Mandatory = $true)][string]$SourceText)
    return @([regex]::Matches($SourceText, '\bargument\(\s*"([^"]+)"\s*,') | ForEach-Object { $_.Groups[1].Value })
}

function Get-GradleListEntries {
    param(
        [Parameter(Mandatory = $true)][string]$ScriptText,
        [Parameter(Mandatory = $true)][string]$ListName,
        [Parameter(Mandatory = $true)][string]$ContextLabel
    )
    $match = [regex]::Match($ScriptText, "(?s)(?:def\s+)?$([regex]::Escape($ListName))\s*=\s*\[(.*?)\]")
    Assert-True $match.Success "List '$ListName' not found in $ContextLabel."
    return @([regex]::Matches($match.Groups[1].Value, '[''"]([^''"]+)[''"]') | ForEach-Object { $_.Groups[1].Value })
}

$editions = @(
    'minecraft-1.18.2',
    'minecraft-1.19.2',
    'minecraft-1.20.1',
    'minecraft-1.20.4',
    'minecraft-1.20.6',
    'minecraft-1.21.1',
    'minecraft-1.21.4',
    'minecraft-1.21.8',
    'minecraft-1.21.9',
    'minecraft-26.1'
)

foreach ($edition in $editions) {
    $editionBase = Join-Path $RepositoryRoot "editions/$edition/common/src/main/java/com/hoyin1600p/cma/edition"

    # 1. CheckpointActions: world.checkpoint.return hook
    $checkpointPath = Join-Path $editionBase 'actions/CheckpointActions.java'
    Assert-True (Test-Path -LiteralPath $checkpointPath) "Missing $checkpointPath"
    $checkpointText = Get-Content -LiteralPath $checkpointPath -Raw
    Assert-True ($checkpointText.Contains('BaritoneWorldActions.registerCheckpointReturn(builder, store);')) `
        "$edition CheckpointActions.java must call BaritoneWorldActions.registerCheckpointReturn(builder, store)."

    # 2. PlanService: 3 client-thread stop hooks, zero HTTP-thread calls
    $planPath = Join-Path $editionBase 'plan/PlanService.java'
    Assert-True (Test-Path -LiteralPath $planPath) "Missing $planPath"
    $planText = Get-Content -LiteralPath $planPath -Raw
    Assert-True ($planText.Contains('import com.hoyin1600p.cma.edition.baritone.BaritoneService;')) `
        "$edition PlanService.java must import BaritoneService."

    $stopCallCount = ([regex]::Matches($planText, [regex]::Escape('BaritoneService.get().stopIfPresent();'))).Count
    Assert-True ($stopCallCount -eq 3) `
        "$edition PlanService.java must have exactly 3 BaritoneService.get().stopIfPresent() calls (found $stopCallCount)."

    $httpCancelBody = Get-MethodBody -SourceText $planText -SignaturePattern 'public synchronized boolean cancel\(UUID planId\)' -ContextLabel "$edition PlanService.java"
    Assert-True (-not $httpCancelBody.Contains('BaritoneService')) `
        "$edition PlanService.java HTTP-thread cancel(UUID) must NOT call BaritoneService."

    $tickBody = Get-MethodBody -SourceText $planText -SignaturePattern 'public ActionOutcome tick\(ActionContext context\)' -ContextLabel "$edition PlanService.java"
    Assert-True ($tickBody -match '(?s)catch\s*\(\s*RuntimeException\s+exception\s*\).*?BaritoneService\.get\(\)\.stopIfPresent\(\);') `
        "$edition PlanService.java engine-failure catch in tick(ActionContext) must call BaritoneService.get().stopIfPresent()."

    $clientCancelBody = Get-MethodBody -SourceText $planText -SignaturePattern 'public void cancel\(ActionContext context\)' -ContextLabel "$edition PlanService.java"
    Assert-True ($clientCancelBody.Contains('BaritoneService.get().stopIfPresent();')) `
        "$edition PlanService.java client-thread cancel(ActionContext) must call BaritoneService.get().stopIfPresent()."

    $recoverBody = Get-MethodBody -SourceText $planText -SignaturePattern 'private void recover\(ActionContext context, PlanDefinition\.Step failedStep\)' -ContextLabel "$edition PlanService.java"
    Assert-True ($recoverBody.Contains('BaritoneService.get().stopIfPresent();')) `
        "$edition PlanService.java recover() must call BaritoneService.get().stopIfPresent()."
    foreach ($prefix in @('"baritone."', '"world.walk"', '"world.harvest"', '"world.checkpoint.return"')) {
        Assert-True ($recoverBody.Contains($prefix)) `
            "$edition PlanService.java recover() must cover $prefix."
    }

    # 3. WorldActions: TreeHarvestAction retry message contract
    $worldActionsPath = Join-Path $editionBase 'actions/WorldActions.java'
    Assert-True (Test-Path -LiteralPath $worldActionsPath) "Missing $worldActionsPath"
    $worldActionsText = Get-Content -LiteralPath $worldActionsPath -Raw
    Assert-True ($worldActionsText.Contains('"No visible face of "')) `
        "$edition WorldActions.java must contain `"No visible face of `" for TreeHarvestAction retry logic."
}

# 4. 1.18.2 command copies parity (BaritoneCommands & BridgeCommands)
$baritone1182Path = Join-Path $RepositoryRoot 'editions/minecraft-1.18.2/common/src/main/java/com/hoyin1600p/cma/edition/client/BaritoneCommands.java'
Assert-True (Test-Path -LiteralPath $baritone1182Path) "Missing $baritone1182Path"
$baritone1182Text = Get-Content -LiteralPath $baritone1182Path -Raw
Assert-True ($baritone1182Text.Contains('public LiteralArgumentBuilder<S> branch()')) '1.18.2 BaritoneCommands.java must define branch().'
Assert-True ($baritone1182Text.Contains('new TextComponent(')) '1.18.2 BaritoneCommands.java must use new TextComponent(...).'
Assert-True (-not $baritone1182Text.Contains('Component.literal(')) '1.18.2 BaritoneCommands.java must not use Component.literal(...).'

$baritone1182Literals = Get-CommandLiterals -SourceText $baritone1182Text
$baritone1182Args = Get-CommandArguments -SourceText $baritone1182Text
Assert-True (($baritone1182Literals -join ',') -eq 'baritone,status,stop,policy,goto') `
    "1.18.2 BaritoneCommands.java literal tree mismatch: $($baritone1182Literals -join ',')"
Assert-True (($baritone1182Args -join ',') -eq 'z,radius,x,y') `
    "1.18.2 BaritoneCommands.java argument tree mismatch: $($baritone1182Args -join ',')"

$baritone261Path = Join-Path $RepositoryRoot 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/client/BaritoneCommands.java'
if (Test-Path -LiteralPath $baritone261Path) {
    $baritone261Text = Get-Content -LiteralPath $baritone261Path -Raw
    $baritone261Literals = Get-CommandLiterals -SourceText $baritone261Text
    $baritone261Args = Get-CommandArguments -SourceText $baritone261Text
    Assert-True (($baritone1182Literals -join ',') -eq ($baritone261Literals -join ',')) `
        "1.18.2 and 26.1 BaritoneCommands.java literal trees drifted: $($baritone1182Literals -join ',') vs $($baritone261Literals -join ',')"
    Assert-True (($baritone1182Args -join ',') -eq ($baritone261Args -join ',')) `
        "1.18.2 and 26.1 BaritoneCommands.java argument trees drifted: $($baritone1182Args -join ',') vs $($baritone261Args -join ',')"
}

$bridge1182Path = Join-Path $RepositoryRoot 'editions/minecraft-1.18.2/common/src/main/java/com/hoyin1600p/cma/edition/client/BridgeCommands.java'
$bridge261Path = Join-Path $RepositoryRoot 'editions/minecraft-26.1/common/src/main/java/com/hoyin1600p/cma/edition/client/BridgeCommands.java'
Assert-True (Test-Path -LiteralPath $bridge1182Path) "Missing $bridge1182Path"
Assert-True (Test-Path -LiteralPath $bridge261Path) "Missing $bridge261Path"
$bridge1182Text = Get-Content -LiteralPath $bridge1182Path -Raw
$bridge261Text = Get-Content -LiteralPath $bridge261Path -Raw
Assert-True ($bridge1182Text.Contains('public LiteralArgumentBuilder<S> branch()')) '1.18.2 BridgeCommands.java must define branch().'
Assert-True (-not $bridge1182Text.Contains('Component.literal(')) '1.18.2 BridgeCommands.java must not use Component.literal(...).'

$bridge1182BranchLiterals = @((Get-CommandLiterals -SourceText $bridge1182Text) | Where-Object { $_ -ne 'cma' })
$bridge261BranchLiterals = @((Get-CommandLiterals -SourceText $bridge261Text) | Where-Object { $_ -ne 'cma' })
Assert-True (($bridge1182BranchLiterals -join ',') -eq 'bridge,status,start,stop,arm,disarm,token,rotate') `
    "1.18.2 BridgeCommands.java branch literal tree mismatch: $($bridge1182BranchLiterals -join ',')"
Assert-True (($bridge1182BranchLiterals -join ',') -eq ($bridge261BranchLiterals -join ',')) `
    "1.18.2 and 26.1 BridgeCommands.java branch literal trees drifted: $($bridge1182BranchLiterals -join ',') vs $($bridge261BranchLiterals -join ',')"

# 5. Shared-source lists across all 10 editions
$expectedProtocolBaritone = @(
    'com/hoyin1600p/cma/baritone/BaritonePolicy.java',
    'com/hoyin1600p/cma/baritone/BaritoneRuntimeUrls.java',
    'com/hoyin1600p/cma/baritone/BaritoneSettingsMapper.java'
)
$expectedEditionBaritoneCommon = @(
    'com/hoyin1600p/cma/edition/actions/BaritoneActions.java',
    'com/hoyin1600p/cma/edition/actions/BaritoneNavigation.java',
    'com/hoyin1600p/cma/edition/actions/BaritoneWorldActions.java',
    'com/hoyin1600p/cma/edition/actions/HarvestGeometry.java',
    'com/hoyin1600p/cma/edition/actions/TreeHarvestAction.java',
    'com/hoyin1600p/cma/edition/baritone/BaritoneBackend.java',
    'com/hoyin1600p/cma/edition/baritone/BaritoneRuntimeInfo.java',
    'com/hoyin1600p/cma/edition/baritone/BaritoneService.java',
    'com/hoyin1600p/cma/edition/baritone/NavigationFallback.java'
)
$baritoneCommandsEntry = 'com/hoyin1600p/cma/edition/client/BaritoneCommands.java'
$expectedEditionBaritoneTests = @(
    'com/hoyin1600p/cma/edition/baritone/BaritoneActionSchemaTest.java',
    'com/hoyin1600p/cma/edition/baritone/BaritonePolicyTest.java',
    'com/hoyin1600p/cma/edition/baritone/BaritoneRootSchemaParityTest.java',
    'com/hoyin1600p/cma/edition/baritone/BaritoneServiceTest.java',
    'com/hoyin1600p/cma/edition/baritone/NavigationFallbackTest.java',
    'com/hoyin1600p/cma/edition/baritone/TreeHarvestLogicTest.java'
)

$gradleScripts = [ordered]@{
    'minecraft-1.18.2' = 'editions/minecraft-1.18.2/build.gradle'
    'minecraft-1.19.2' = 'editions/minecraft-1.19.2/shared-sources.gradle'
    'minecraft-1.20.1' = 'editions/minecraft-1.20.1/shared-sources.gradle'
    'minecraft-1.20.4' = 'editions/minecraft-1.20.4/shared-sources.gradle'
    'minecraft-1.20.6' = 'editions/minecraft-1.20.6/shared-sources.gradle'
    'minecraft-1.21.1' = 'editions/minecraft-1.21.1/shared-sources.gradle'
    'minecraft-1.21.4' = 'editions/minecraft-1.21.4/shared-sources.gradle'
    'minecraft-1.21.8' = 'editions/minecraft-1.21.8/shared-sources.gradle'
    'minecraft-1.21.9' = 'editions/minecraft-1.21.9/shared-sources.gradle'
    'minecraft-26.1'   = 'editions/minecraft-26.1/build.gradle'
}

foreach ($edition in $gradleScripts.Keys) {
    $relScript = $gradleScripts[$edition]
    $scriptPath = Join-Path $RepositoryRoot $relScript
    Assert-True (Test-Path -LiteralPath $scriptPath) "Missing $scriptPath"
    $scriptText = Get-Content -LiteralPath $scriptPath -Raw

    $protocolEntries = Get-GradleListEntries -ScriptText $scriptText -ListName 'sharedProtocolSources' -ContextLabel $relScript
    foreach ($entry in $expectedProtocolBaritone) {
        Assert-True ($entry -in $protocolEntries) "$relScript sharedProtocolSources missing $entry"
    }

    if ($edition -ne 'minecraft-26.1') {
        $editionEntries = Get-GradleListEntries -ScriptText $scriptText -ListName 'sharedEditionSources' -ContextLabel $relScript
        foreach ($entry in $expectedEditionBaritoneCommon) {
            Assert-True ($entry -in $editionEntries) "$relScript sharedEditionSources missing $entry"
        }
        if ($edition -eq 'minecraft-1.18.2') {
            Assert-True ($baritoneCommandsEntry -notin $editionEntries) `
                "$relScript sharedEditionSources must NOT include $baritoneCommandsEntry (1.18.2 uses its own TextComponent copy)."
        } else {
            Assert-True ($baritoneCommandsEntry -in $editionEntries) `
                "$relScript sharedEditionSources missing $baritoneCommandsEntry"
        }

        $testEntries = Get-GradleListEntries -ScriptText $scriptText -ListName 'sharedEditionTests' -ContextLabel $relScript
        foreach ($entry in $expectedEditionBaritoneTests) {
            Assert-True ($entry -in $testEntries) "$relScript sharedEditionTests missing $entry"
        }
    }
}

Write-Output 'CMA Baritone edition hunk checks passed.'
