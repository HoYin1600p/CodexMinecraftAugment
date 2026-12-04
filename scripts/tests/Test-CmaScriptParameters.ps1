[CmdletBinding()]
param()

# Entry scripts are documented to run as "pwsh -NoProfile -File <script> -Name value". Under -File every value arrives
# as a string, so a [bool]-typed parameter cannot bind and a [string[]] parameter receives one comma-joined string.
# This test parses every script under scripts/ that has a script-level param block (AST, nothing is run) and fails on
# a [bool] parameter, or on a [string[]] parameter that has no documented -File strategy in the allowlist below.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$scriptsRoot = Split-Path -Parent $PSScriptRoot
$repository = Split-Path -Parent $scriptsRoot

# "<path relative to scripts/>:<parameter>" -> the documented -File strategy. Keep these in step with
# .claude/skills/cma-work/references/script-parameters.md.
$allowedStringArrays = @{
    'benchmark/Invoke-CmaFourPackCampaign.ps1:InstanceKeys' = 'comma-joined single value is split (Split-CmaListParameter)'
    'package/Set-CmaPackagePreference.ps1:InstanceName' = 'comma-joined single value is split (Split-CmaListParameter)'
    'package/Set-CmaAutomationConfig.ps1:AdditionalProcessNames' = 'comma-joined single value is split (Split-CmaListParameter)'
    'limitations/Report-CmaWorkflowGap.ps1:AttemptedRoutes' = 'use -AttemptedRoutesJson (JSON array string) under -File'
    'limitations/Report-CmaWorkflowGap.ps1:EvidenceReferences' = 'use -EvidenceReferencesJson (JSON array string) under -File'
    'limitations/Report-CmaWindowsControlGap.ps1:AttemptedRoutes' = 'use -AttemptedRoutesJson (JSON array string) under -File'
    'cma-edition-validate.ps1:MinecraftVersion' = 'comma-joined single value is split (Split-CmaListParameter)'
    'cma-side-by-side.ps1:Client' = 'comma-joined single value is split (Split-CmaListParameter); specs are label|tokenFile|baseUrl'
    'cma-join.ps1:InstanceName' = 'comma-joined single value is split (Split-CmaListParameter); Prism instance names'
    'agent/Invoke-CmaLoggedCommand.ps1:ArgumentList' = 'pass the script''s own arguments last with no keyword; they are collected in -ScriptArguments'
    'agent/Invoke-CmaLoggedCommand.ps1:ScriptArguments' = 'ValueFromRemainingArguments: every unmatched token is collected in order'
    'benchmark/Set-PrismJavaProfile.ps1:JvmArgument' = 'JVM flags start with "-", so no list syntax is safe; pass one flag per call or use the in-process form (documented)'
}

$failures = [System.Collections.Generic.List[string]]::new()
$checked = 0
$used = [System.Collections.Generic.HashSet[string]]::new()
foreach ($file in Get-ChildItem -LiteralPath $scriptsRoot -Filter '*.ps1' -Recurse -File) {
    $relative = $file.FullName.Substring($scriptsRoot.Length + 1).Replace('\', '/')
    if ($relative -like 'tests/*') { continue }
    $tokens = $null; $errors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
    if ($errors.Count -gt 0) { $failures.Add("${relative}: parse error: $($errors[0].Message)"); continue }
    if ($null -eq $ast.ParamBlock) { continue }
    $checked++
    foreach ($parameter in $ast.ParamBlock.Parameters) {
        $name = $parameter.Name.VariablePath.UserPath
        $typeNames = @($parameter.Attributes | Where-Object { $_ -is [System.Management.Automation.Language.TypeConstraintAst] } |
            ForEach-Object { $_.TypeName.FullName.ToLowerInvariant() })
        if ($typeNames -contains 'bool' -or $typeNames -contains 'system.boolean') {
            $failures.Add("${relative}: -$name is [bool]; it cannot bind under pwsh -File. Use [object] with ConvertTo-CmaBool, or a [switch].")
        }
        if ($typeNames -contains 'string[]' -or $typeNames -contains 'system.string[]') {
            $key = "${relative}:$name"
            if ($allowedStringArrays.ContainsKey($key)) { [void]$used.Add($key) }
            else { $failures.Add("${relative}: -$name is [string[]] without a documented -File strategy (add it to the allowlist and to script-parameters.md).") }
        }
    }
}
foreach ($key in $allowedStringArrays.Keys) {
    if (-not $used.Contains($key)) { $failures.Add("Allowlist entry '$key' no longer matches a [string[]] parameter; remove or update it.") }
}

# The documented -File strategies are exercised by the owning scripts' tests; here only check both skill docs name them.
foreach ($docRel in @('.agents/skills/cma-work/references/script-parameters.md', '.claude/skills/cma-work/references/script-parameters.md')) {
    $doc = Get-Content -LiteralPath (Join-Path $repository $docRel) -Raw
    foreach ($needle in @('AttemptedRoutesJson', 'EvidenceReferencesJson', 'ConvertTo-CmaBool', 'JvmArgument')) {
        if ($doc -notmatch [regex]::Escape($needle)) { $failures.Add("$docRel does not mention $needle.") }
    }
}

# --- helper behavior ---
. (Join-Path $scriptsRoot 'cma-parameters.ps1')
foreach ($case in @(@($true, $true), @($false, $false), @('true', $true), @('FALSE', $false), @('1', $true), @('0', $false),
        @('$true', $true), @('$false', $false), @(1, $true), @(0, $false), @([switch]$true, $true))) {
    if ((ConvertTo-CmaBool -Value $case[0] -Name 'T') -ne $case[1]) { $failures.Add("ConvertTo-CmaBool '$($case[0])' should be $($case[1]).") }
}
foreach ($bad in @('maybe', '2', '', 'yes', $null)) {
    $threw = $false
    try { [void](ConvertTo-CmaBool -Value $bad -Name 'T') } catch { $threw = $_.Exception.Message -match '^-T must be true, false, 1 or 0' }
    if (-not $threw) { $failures.Add("ConvertTo-CmaBool accepted '$bad'.") }
}
$split = @(Split-CmaListParameter @('A, B', 'C', '', ' ,D'))
if (($split -join '|') -ne 'A|B|C|D') { $failures.Add("Split-CmaListParameter gave '$($split -join '|')'.") }
if (@(Split-CmaListParameter @()).Count -ne 0 -or @(Split-CmaListParameter $null).Count -ne 0) { $failures.Add('Split-CmaListParameter of nothing must be empty.') }
$routes = @(ConvertFrom-CmaJsonStringArray -Json '["route one","route, two"]' -Name 'R')
if ($routes.Count -ne 2 -or $routes[1] -ne 'route, two') { $failures.Add('ConvertFrom-CmaJsonStringArray must keep commas inside entries.') }
foreach ($badJson in @('not json', '{"a":1}', '[1,2]', '"text"')) {
    $threw = $false
    try { [void](ConvertFrom-CmaJsonStringArray -Json $badJson -Name 'R') } catch { $threw = $_.Exception.Message -match '^-R must' }
    if (-not $threw) { $failures.Add("ConvertFrom-CmaJsonStringArray accepted '$badJson'.") }
}

# --- the real entry scripts under pwsh -File (every value is a string) ---
$pwsh = (Get-Process -Id $PID).Path
$sandbox = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-params-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $sandbox -Force | Out-Null
$previousWorkspaces = $env:CMA_CODEX_WORKSPACES_ROOT
$env:CMA_CODEX_WORKSPACES_ROOT = $sandbox
try {
    function Invoke-FileScript([string]$Relative, [string[]]$Arguments) {
        $output = & $pwsh -NoProfile -NonInteractive -File (Join-Path $scriptsRoot $Relative) @Arguments 2>&1
        return [pscustomobject]@{ exit = $LASTEXITCODE; text = (($output | ForEach-Object { "$_" }) -join "`n") }
    }
    $missingPrism = Join-Path $sandbox 'no-prism'
    foreach ($value in @('true', 'false', '1', '0', '$true', '$false')) {
        $run = Invoke-FileScript 'cma-fast-session.ps1' @('ready', '-InstanceName', 'x', '-PrismRoot', $missingPrism, '-EnterOnlyWorld', $value, '-KeepForeground', $value)
        if ($run.text -match 'Cannot process argument transformation|Cannot convert|must be true, false' -or $run.text -notmatch 'prismlauncher\.cfg') {
            $failures.Add("cma-fast-session.ps1 -EnterOnlyWorld/-KeepForeground '$value' did not bind under -File: $($run.text)")
        }
    }
    $run = Invoke-FileScript 'cma-fast-session.ps1' @('ready', '-InstanceName', 'x', '-PrismRoot', $missingPrism, '-KeepForeground', 'maybe')
    if ($run.exit -eq 0 -or $run.text -notmatch '-KeepForeground must be true, false, 1 or 0') { $failures.Add("cma-fast-session.ps1 -KeepForeground maybe must be refused with a clear message: $($run.text)") }
    # In-process callers keep passing real booleans.
    $run = Invoke-FileScript 'cma-fast-session.ps1' @('ready', '-InstanceName', 'x', '-PrismRoot', $missingPrism, '-EnterOnlyWorld:$false')
    if ($run.text -match 'must be true' -or $run.text -notmatch 'prismlauncher\.cfg') { $failures.Add("-EnterOnlyWorld:`$false form regressed: $($run.text)") }
    $run = Invoke-FileScript 'limitations/Report-CmaWorkflowGap.ps1' @('-Task', 't', '-Phase', 'agent-workflow', '-Expected', 'e', '-Actual', 'a', '-CmaVersion', 'v', '-UpdateStatus', 'u', '-AttemptedRoutesJson', 'not json')
    if ($run.exit -eq 0 -or $run.text -notmatch '-AttemptedRoutesJson must be a JSON array') { $failures.Add("Report-CmaWorkflowGap.ps1 -AttemptedRoutesJson 'not json' must be refused: $($run.text)") }
    $run = Invoke-FileScript 'limitations/Report-CmaWorkflowGap.ps1' @('-Task', 't', '-Phase', 'agent-workflow', '-Expected', 'e', '-Actual', 'a', '-CmaVersion', 'v', '-UpdateStatus', 'u', '-AttemptedRoutesJson', '[]')
    if ($run.exit -eq 0 -or $run.text -notmatch 'At least one attempted route') { $failures.Add("Report-CmaWorkflowGap.ps1 with no routes must be refused: $($run.text)") }
    $run = Invoke-FileScript 'limitations/Report-CmaWorkflowGap.ps1' @('-Task', 't', '-Phase', 'agent-workflow', '-Expected', 'e', '-Actual', 'a', '-CmaVersion', 'v', '-UpdateStatus', 'u', '-AttemptedRoutesJson', '["a","b"]', '-EvidenceReferencesJson', '{"x":1}')
    if ($run.exit -eq 0 -or $run.text -notmatch '-EvidenceReferencesJson must be a JSON array') { $failures.Add("Report-CmaWorkflowGap.ps1 -EvidenceReferencesJson must be validated: $($run.text)") }
    $run = Invoke-FileScript 'limitations/Report-CmaWindowsControlGap.ps1' @('-Task', 't', '-Phase', 'in-client', '-CmaVersion', 'v', '-SkillVersion', 's', '-WindowsAction', 'w', '-Outcome', 'o', '-EvidenceSession', 'e', '-AttemptedRoutesJson', '{"x":1}', '-WindowsControlUsed', '-LatestStableChecked')
    if ($run.exit -eq 0 -or $run.text -notmatch '-AttemptedRoutesJson must be a JSON array') { $failures.Add("Report-CmaWindowsControlGap.ps1 -AttemptedRoutesJson must be validated: $($run.text)") }
} finally {
    if ($null -eq $previousWorkspaces) { Remove-Item Env:CMA_CODEX_WORKSPACES_ROOT -ErrorAction SilentlyContinue } else { $env:CMA_CODEX_WORKSPACES_ROOT = $previousWorkspaces }
    Remove-Item -LiteralPath $sandbox -Recurse -Force -ErrorAction SilentlyContinue
}

if ($failures.Count -gt 0) {
    $failures | ForEach-Object { Write-Error $_ -ErrorAction Continue }
    throw "$($failures.Count) script parameter problem(s) found."
}
Write-Output "CMA script parameter test passed ($checked entry scripts checked)."
# The negative pwsh -File cases leave a non-zero $LASTEXITCODE; a passing run must exit 0 (CI uses it).
exit 0
