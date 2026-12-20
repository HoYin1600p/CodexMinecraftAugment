<#
.SYNOPSIS
  Functions behind Invoke-McCheck.ps1: spec validation, variable substitution, step expansion, CMA call
  construction, JSON extraction, log grouping, world copy and reporting. Dot-source this file.

  No mod, version or loader is named here; everything specific lives in the spec.
#>

# ---------------------------------------------------------------------------------------------------------------
# Errors
# ---------------------------------------------------------------------------------------------------------------

# A bad spec, variable or argument. The runner turns this error id into exit code 2.
function Stop-McSpec {
    param([Parameter(Mandatory)][string]$Message)
    $record = [System.Management.Automation.ErrorRecord]::new(
        [System.Exception]::new($Message), 'McSpec', [System.Management.Automation.ErrorCategory]::InvalidData, $null)
    throw $record
}

# ---------------------------------------------------------------------------------------------------------------
# JSON extraction from mixed output
# ---------------------------------------------------------------------------------------------------------------

function Get-McBalancedObject {
    param([string]$Text, [int]$Start)
    $depth = 0
    $inString = $false
    $escape = $false
    for ($i = $Start; $i -lt $Text.Length; $i++) {
        $c = $Text[$i]
        if ($inString) {
            if ($escape) { $escape = $false }
            elseif ($c -eq [char]92) { $escape = $true }
            elseif ($c -eq [char]34) { $inString = $false }
            continue
        }
        if ($c -eq [char]34) { $inString = $true }
        elseif ($c -eq [char]123) { $depth++ }
        elseif ($c -eq [char]125) {
            $depth--
            if ($depth -eq 0) { return $Text.Substring($Start, $i - $Start + 1) }
        }
    }
    return $null
}

# The CMA scripts print log text before the JSON object. Parse the first '{' that starts a complete, valid object
# (text such as "{not json}" before it is skipped). Returns a hashtable, or $null when there is none.
function ConvertFrom-McMixedJson {
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $null }
    $position = $Text.IndexOf('{')
    while ($position -ge 0) {
        $candidate = Get-McBalancedObject -Text $Text -Start $position
        if ($candidate) {
            try { return (ConvertFrom-Json -InputObject $candidate -AsHashtable -ErrorAction Stop) } catch { $null = $_ }
        }
        $position = $Text.IndexOf('{', $position + 1)
    }
    return $null
}

# ---------------------------------------------------------------------------------------------------------------
# Variables: ${name}, ${a.b}, ${env:NAME}, ${a.b+2}, $${ for a literal ${
# ---------------------------------------------------------------------------------------------------------------

function Format-McScalar {
    param($Value)
    if ($null -eq $Value) { return '' }
    if ($Value -is [bool]) { return $Value.ToString().ToLowerInvariant() }
    if ($Value -is [System.Collections.IDictionary] -or ($Value -is [System.Collections.IEnumerable] -and $Value -isnot [string])) {
        throw 'the value is not a single text or number'
    }
    return [string]::Format([cultureinfo]::InvariantCulture, '{0}', $Value)
}

function Get-McVarValue {
    param([string]$Path, $Vars)
    $current = $Vars
    foreach ($part in $Path.Split('.')) {
        if ($current -is [System.Collections.IDictionary] -and $current.Contains($part)) { $current = $current[$part] }
        else { throw "undefined variable '$Path'" }
    }
    return $current
}

function Resolve-McExpression {
    param([string]$Expression, $Vars)
    if ($Expression -match '^env:(\w+)$') {
        $name = $Matches[1]
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($null -eq $value) { throw "environment variable '$name' is not set" }
        return $value
    }
    if ($Expression -match '^([A-Za-z_]\w*(?:\.\w+)*)\s*([+\-*])\s*(-?\d+(?:\.\d+)?)$') {
        $path = $Matches[1]; $operator = $Matches[2]; $right = [double]::Parse($Matches[3], [cultureinfo]::InvariantCulture)
        $text = Format-McScalar (Get-McVarValue -Path $path -Vars $Vars)
        $left = 0.0
        if (-not [double]::TryParse($text, [System.Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$left)) {
            throw "variable '$path' is not a number ('$text')"
        }
        $result = switch ($operator) { '+' { $left + $right } '-' { $left - $right } '*' { $left * $right } }
        return [string]::Format([cultureinfo]::InvariantCulture, '{0}', $result)
    }
    if ($Expression -match '^[A-Za-z_]\w*(?:\.\w+)*$') {
        return (Format-McScalar (Get-McVarValue -Path $Expression -Vars $Vars))
    }
    throw "cannot evaluate '`${$Expression}'"
}

function Expand-McString {
    param([string]$Text, $Vars)
    if ([string]::IsNullOrEmpty($Text) -or $Text.IndexOf('$') -lt 0) { return $Text }
    $problems = [System.Collections.Generic.List[string]]::new()
    $evaluator = [System.Text.RegularExpressions.MatchEvaluator] {
        param($match)
        if ($match.Value -eq '$${') { return '${' }
        $expression = $match.Groups[1].Value.Trim()
        try { return (Resolve-McExpression -Expression $expression -Vars $Vars) }
        catch { $problems.Add($_.Exception.Message); return $match.Value }
    }
    $result = [regex]::Replace($Text, '\$\$\{|\$\{([^}]*)\}', $evaluator)
    if ($problems.Count -gt 0) { Stop-McSpec ($problems -join '; ') }
    return $result
}

# Expands every string inside a value (string, list or object). Object keys are left alone. With -Typed, a string that
# is exactly one ${...} expression and resolves to a number becomes a number (for JSON action arguments).
# Keys named in -Skip are copied unexpanded (nested steps are expanded later, with their own variables).
function Expand-McValue {
    param($Value, $Vars, [switch]$Typed, [string[]]$Skip = @())
    if ($null -eq $Value) { return $null }
    if ($Value -is [string]) {
        $text = Expand-McString -Text $Value -Vars $Vars
        if ($Typed -and $Value -match '^\$\{[^}]*\}$' -and $text -match '^-?\d+(\.\d+)?$') { return (ConvertTo-McNumber $text 'value') }
        return $text
    }
    if ($Value -is [System.Collections.IDictionary]) {
        $copy = @{}
        foreach ($key in $Value.Keys) {
            if ($Skip -contains $key) { $copy[$key] = $Value[$key] }
            else { $copy[$key] = Expand-McValue -Value $Value[$key] -Vars $Vars -Typed:$Typed }
        }
        return $copy
    }
    if ($Value -is [System.Collections.IEnumerable]) {
        $list = [System.Collections.Generic.List[object]]::new()
        foreach ($item in $Value) { $list.Add((Expand-McValue -Value $item -Vars $Vars -Typed:$Typed)) }
        return , $list.ToArray()
    }
    return $Value
}

# -Var key=value (repeatable, or comma-joined: a=1,b=2) plus an optional JSON object. Returns a hashtable.
function ConvertTo-McVarMap {
    param([string[]]$Items, [string]$Json)
    $map = @{}
    foreach ($item in @($Items)) {
        if ([string]::IsNullOrWhiteSpace($item)) { continue }
        foreach ($part in [regex]::Split($item, ',(?=[A-Za-z_]\w*=)')) {
            $split = $part.IndexOf('=')
            if ($split -lt 1) { Stop-McSpec "-Var '$part' must look like key=value" }
            $key = $part.Substring(0, $split).Trim()
            if ($key -notmatch '^[A-Za-z_]\w*$') { Stop-McSpec "-Var name '$key' is not a valid variable name" }
            $map[$key] = $part.Substring($split + 1)
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($Json)) {
        try { $parsed = ConvertFrom-Json -InputObject $Json -AsHashtable -ErrorAction Stop }
        catch { Stop-McSpec "-VarJson is not valid JSON: $($_.Exception.Message)" }
        if ($parsed -isnot [System.Collections.IDictionary]) { Stop-McSpec '-VarJson must be a JSON object' }
        foreach ($key in $parsed.Keys) { $map[$key] = $parsed[$key] }
    }
    return $map
}

# ---------------------------------------------------------------------------------------------------------------
# Spec validation
# ---------------------------------------------------------------------------------------------------------------

$script:McTopKeys = @('$schema', 'description', 'instance', 'jar', 'jars', 'installMatch', 'vars', 'world', 'setup', 'steps',
    'log', 'collect', 'cleanBefore', 'copyBefore', 'ready', 'options')
$script:McStepKinds = [ordered]@{
    cmd       = @('cmd', 'ticks', 'required')
    tp        = @('tp', 'required')
    check     = @('check')
    checkData = @('checkData')
    use       = @('use')
    capture   = @('capture')
    sleepMs   = @('sleepMs')
    repeat    = @('repeat')
    forEach   = @('forEach')
    action    = @('action')
    clickWidget = @('clickWidget')
    clickText   = @('clickText')
    captureDiff = @('captureDiff')
    restart     = @('restart')
}
$script:McOptionKeys = @('settleMs', 'checkRetries', 'retryDelayMs', 'feedbackTicks', 'batchCommands', 'strictCommands', 'failFastOnDisconnect', 'quitTimeoutSec', 'chunk')
$script:McLogKeys = @('path', 'errorPatterns', 'mustMatch', 'ignorePatterns', 'showPatterns', 'maxGroups', 'maxShow', 'failOnErrors',
    'failOnCrash', 'groupBy', 'normalize', 'includeStackFrames')
$script:McGroupByNames = @('timestamp', 'uuid', 'hex', 'numbers', 'whitespace')

function Test-McIntLike {
    param($Value, [int]$Min = 0)
    if ($Value -is [string]) { return ($Value -match '\$\{') -or ($Value -match '^-?\d+$' -and [int64]$Value -ge $Min) }
    return ($Value -is [int] -or $Value -is [long]) -and $Value -ge $Min
}

function Test-McNumberLike {
    param($Value)
    if ($Value -is [string]) { return ($Value -match '\$\{') -or ($Value -match '^-?\d+(\.\d+)?$') }
    return $Value -is [int] -or $Value -is [long] -or $Value -is [double] -or $Value -is [decimal]
}

function Test-McStringList {
    param($Value, [bool]$AllowSingle = $false)
    if ($AllowSingle -and $Value -is [string]) { return $true }
    if ($Value -isnot [System.Collections.IEnumerable] -or $Value -is [string] -or $Value -is [System.Collections.IDictionary]) { return $false }
    foreach ($item in $Value) { if ($item -isnot [string]) { return $false } }
    return $true
}

function Test-McKeys {
    param($Object, [string[]]$Allowed, [string]$Where, $Errors)
    foreach ($key in $Object.Keys) {
        if ($Allowed -notcontains $key) { $Errors.Add("$Where`: unknown key '$key' (allowed: $($Allowed -join ', '))") }
    }
}

function Test-McStep {
    param($Step, [string]$Where, $Errors)
    if ($Step -isnot [System.Collections.IDictionary]) { $Errors.Add("$Where`: a step must be an object"); return }
    $kinds = @($script:McStepKinds.Keys | Where-Object { $Step.Contains($_) })
    if ($kinds.Count -ne 1) {
        $Errors.Add("$Where`: a step needs exactly one of $($script:McStepKinds.Keys -join ', ') (found: $(if ($kinds.Count) { $kinds -join ', ' } else { 'none' }))")
        return
    }
    $kind = $kinds[0]
    Test-McKeys -Object $Step -Allowed $script:McStepKinds[$kind] -Where $Where -Errors $Errors
    $body = $Step[$kind]
    $here = "$Where.$kind"
    switch ($kind) {
        'cmd' {
            if ($body -isnot [string] -or [string]::IsNullOrWhiteSpace($body)) { $Errors.Add("$here`: must be a non-empty command string") }
            if ($Step.Contains('ticks') -and -not (Test-McIntLike $Step.ticks 1)) { $Errors.Add("$here`: ticks must be a positive integer") }
            if ($Step.Contains('required') -and $Step.required -isnot [bool]) { $Errors.Add("$here`: required must be true or false") }
        }
        'tp' {
            if ($body -isnot [string] -or [string]::IsNullOrWhiteSpace($body)) { $Errors.Add("$here`: must be a string 'x y z [yaw pitch]'") }
            if ($Step.Contains('required') -and $Step.required -isnot [bool]) { $Errors.Add("$here`: required must be true or false") }
        }
        'check' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('name', 'execute', 'retries', 'retryDelayMs', 'onFail') -Where $here -Errors $Errors
            foreach ($required in 'name', 'execute') {
                if ($body[$required] -isnot [string] -or [string]::IsNullOrWhiteSpace($body[$required])) { $Errors.Add("$here`: '$required' must be a non-empty string") }
            }
            foreach ($number in 'retries', 'retryDelayMs') {
                if ($body.Contains($number) -and -not (Test-McIntLike $body[$number])) { $Errors.Add("$here`: $number must be an integer >= 0") }
            }
            Test-McOnFail -Body $body -Where $here -Errors $Errors
        }
        'checkData' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('name', 'command', 'expectContains', 'expectNotContains', 'expectMatches', 'retries', 'retryDelayMs', 'onFail') -Where $here -Errors $Errors
            foreach ($required in 'name', 'command') {
                if ($body[$required] -isnot [string] -or [string]::IsNullOrWhiteSpace($body[$required])) { $Errors.Add("$here`: '$required' must be a non-empty string") }
            }
            $hasExpectation = $false
            foreach ($expect in 'expectContains', 'expectNotContains', 'expectMatches') {
                if ($body.Contains($expect)) {
                    $hasExpectation = $true
                    if (-not (Test-McStringList $body[$expect] $true)) { $Errors.Add("$here`: $expect must be a string or a list of strings") }
                }
            }
            if (-not $hasExpectation) { $Errors.Add("$here`: needs expectContains, expectNotContains or expectMatches") }
            foreach ($number in 'retries', 'retryDelayMs') {
                if ($body.Contains($number) -and -not (Test-McIntLike $body[$number])) { $Errors.Add("$here`: $number must be an integer >= 0") }
            }
            Test-McOnFail -Body $body -Where $here -Errors $Errors
        }
        'use' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('item', 'aim', 'expectedId', 'name', 'settleMs') -Where $here -Errors $Errors
            $aim = $body['aim']
            if ($aim -isnot [System.Collections.IEnumerable] -or $aim -is [string] -or @($aim).Count -ne 3 -or @($aim | Where-Object { -not (Test-McNumberLike $_) }).Count) {
                $Errors.Add("$here`: aim must be a list of three numbers [x, y, z]")
            }
            foreach ($text in 'item', 'expectedId', 'name') {
                if ($body.Contains($text) -and ($body[$text] -isnot [string] -or [string]::IsNullOrWhiteSpace($body[$text]))) { $Errors.Add("$here`: $text must be a non-empty string") }
            }
            if ($body.Contains('settleMs') -and -not (Test-McIntLike $body.settleMs)) { $Errors.Add("$here`: settleMs must be an integer >= 0") }
        }
        'capture' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('name', 'reason') -Where $here -Errors $Errors
            if ($body['name'] -isnot [string] -or [string]::IsNullOrWhiteSpace($body['name'])) { $Errors.Add("$here`: name must be a non-empty string") }
            if ($body.Contains('reason') -and $body['reason'] -isnot [string]) { $Errors.Add("$here`: reason must be a string") }
        }
        'sleepMs' {
            if (-not (Test-McIntLike $body)) { $Errors.Add("$here`: must be an integer >= 0") }
        }
        'repeat' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('times', 'steps') -Where $here -Errors $Errors
            if (-not (Test-McIntLike $body['times'] 1)) { $Errors.Add("$here`: times must be an integer >= 1") }
            Test-McStepList -Steps $body['steps'] -Where "$here.steps" -Errors $Errors
        }
        'forEach' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('file', 'items', 'as', 'steps') -Where $here -Errors $Errors
            if ($body.Contains('file') -eq $body.Contains('items')) { $Errors.Add("$here`: give exactly one of file or items") }
            if ($body.Contains('file') -and ($body['file'] -isnot [string] -or [string]::IsNullOrWhiteSpace($body['file']))) { $Errors.Add("$here`: file must be a path string") }
            if ($body.Contains('items') -and ($body['items'] -isnot [System.Collections.IEnumerable] -or $body['items'] -is [string])) { $Errors.Add("$here`: items must be a list") }
            if ($body['as'] -isnot [string] -or $body['as'] -notmatch '^[A-Za-z_]\w*$') { $Errors.Add("$here`: as must be a variable name") }
            Test-McStepList -Steps $body['steps'] -Where "$here.steps" -Errors $Errors
        }
        'clickWidget' { Test-McClickBody -Body $body -Kind $kind -Where $here -Errors $Errors }
        'clickText' { Test-McClickBody -Body $body -Kind $kind -Where $here -Errors $Errors }
        'captureDiff' { Test-McCaptureDiffBody -Body $body -Where $here -Errors $Errors }
        'restart' { Test-McRestartBody -Body $body -Where $here -Errors $Errors }
        'action' {
            if ($body -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); return }
            Test-McKeys -Object $body -Allowed @('id', 'args', 'name', 'expect', 'scriptExpect', 'retries', 'retryDelayMs') -Where $here -Errors $Errors
            if ($body.Contains('scriptExpect') -and ($body['scriptExpect'] -isnot [string] -or [string]::IsNullOrWhiteSpace($body['scriptExpect']))) { $Errors.Add("$here`: scriptExpect must be a Python file path") }
            if ($body['id'] -isnot [string] -or [string]::IsNullOrWhiteSpace($body['id'])) { $Errors.Add("$here`: id must be the CMA action name") }
            if ($body.Contains('args') -and $body['args'] -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: args must be an object") }
            if ($body.Contains('name') -and ($body['name'] -isnot [string] -or [string]::IsNullOrWhiteSpace($body['name']))) { $Errors.Add("$here`: name must be a non-empty string") }
            foreach ($number in 'retries', 'retryDelayMs') {
                if ($body.Contains($number) -and -not (Test-McIntLike $body[$number])) { $Errors.Add("$here`: $number must be an integer >= 0") }
            }
            if ($body.Contains('expect')) { Test-McExpectList -Expect $body['expect'] -Where "$here.expect" -Errors $Errors }
        }
    }
}

# clickWidget / clickText: select by text/contains/matches (and idPrefix for widgets), then click the centre.
function Test-McClickBody {
    param($Body, [string]$Kind, [string]$Where, $Errors)
    if ($Body -isnot [System.Collections.IDictionary]) { $Errors.Add("$Where`: must be an object"); return }
    $selectors = if ($Kind -eq 'clickWidget') { @('text', 'contains', 'matches', 'idPrefix') } else { @('text', 'contains', 'matches') }
    Test-McKeys -Object $Body -Allowed ($selectors + @('button', 'modifiers', 'index', 'name', 'retries', 'retryDelayMs', 'settleMs')) -Where $Where -Errors $Errors
    if (@($selectors | Where-Object { $Body.Contains($_) }).Count -eq 0) { $Errors.Add("$Where`: needs at least one of $($selectors -join ', ')") }
    foreach ($key in $selectors) {
        if ($Body.Contains($key) -and ($Body[$key] -isnot [string] -or [string]::IsNullOrEmpty($Body[$key]))) { $Errors.Add("$Where`: $key must be a non-empty string") }
    }
    if ($Body['matches'] -is [string] -and $Body['matches'] -notmatch '\$\{') { try { [void][regex]::new($Body['matches']) } catch { $Errors.Add("$Where`: matches '$($Body['matches'])' is not a valid regular expression") } }
    foreach ($row in @(@('button', 7), @('modifiers', 15), @('index', [int]::MaxValue), @('retries', [int]::MaxValue), @('retryDelayMs', [int]::MaxValue), @('settleMs', [int]::MaxValue))) {
        $key = $row[0]
        if (-not $Body.Contains($key)) { continue }
        if (-not (Test-McIntLike $Body[$key])) { $Errors.Add("$Where`: $key must be an integer >= 0"); continue }
        if ($Body[$key] -isnot [string] -and $Body[$key] -gt $row[1]) { $Errors.Add("$Where`: $key must be at most $($row[1])") }
    }
    if ($Body.Contains('name') -and ($Body['name'] -isnot [string] -or [string]::IsNullOrWhiteSpace($Body['name']))) { $Errors.Add("$Where`: name must be a non-empty string") }
}

function Test-McCaptureDiffBody {
    param($Body, [string]$Where, $Errors)
    if ($Body -isnot [System.Collections.IDictionary]) { $Errors.Add("$Where`: must be an object"); return }
    Test-McKeys -Object $Body -Allowed @('name', 'a', 'b', 'region', 'minChangedFraction', 'maxChangedFraction', 'threshold') -Where $Where -Errors $Errors
    foreach ($key in 'name', 'a', 'b') {
        if ($Body[$key] -isnot [string] -or [string]::IsNullOrWhiteSpace($Body[$key])) { $Errors.Add("$Where`: $key must be a non-empty string (a and b name capture steps)") }
    }
    if ($Body.Contains('region')) {
        $region = $Body['region']
        if ($region -isnot [System.Collections.IEnumerable] -or $region -is [string] -or $region -is [System.Collections.IDictionary] -or @($region).Count -ne 4) { $Errors.Add("$Where`: region must be a list [x, y, width, height] in image pixels") }
        else {
            $values = @($region)
            foreach ($i in 0..3) {
                if (-not (Test-McIntLike $values[$i] $(if ($i -ge 2) { 1 } else { 0 }))) { $Errors.Add("$Where`: region[$i] must be an integer >= $(if ($i -ge 2) { 1 } else { 0 })") }
            }
        }
    }
    $fractions = @('minChangedFraction', 'maxChangedFraction' | Where-Object { $Body.Contains($_) })
    if ($fractions.Count -eq 0) { $Errors.Add("$Where`: needs minChangedFraction and/or maxChangedFraction") }
    foreach ($key in $fractions) {
        $value = $Body[$key]
        if (-not (Test-McNumberLike $value)) { $Errors.Add("$Where`: $key must be a number between 0 and 1"); continue }
        if ($value -isnot [string] -and ($value -lt 0 -or $value -gt 1)) { $Errors.Add("$Where`: $key must be between 0 and 1") }
    }
    if ($Body.Contains('threshold')) {
        if (-not (Test-McIntLike $Body['threshold'])) { $Errors.Add("$Where`: threshold must be an integer 0..255") }
        elseif ($Body['threshold'] -isnot [string] -and $Body['threshold'] -gt 255) { $Errors.Add("$Where`: threshold must be an integer 0..255") }
    }
}

function Test-McRestartBody {
    param($Body, [string]$Where, $Errors)
    if ($Body -isnot [System.Collections.IDictionary]) { $Errors.Add("$Where`: must be an object"); return }
    Test-McKeys -Object $Body -Allowed @('world', 'files') -Where $Where -Errors $Errors
    if ($Body.Contains('world') -and ($Body['world'] -isnot [string] -or [string]::IsNullOrWhiteSpace($Body['world']))) { $Errors.Add("$Where`: world must be a non-empty world name") }
    if (-not $Body.Contains('files')) { return }
    $files = $Body['files']
    if ($files -isnot [System.Collections.IEnumerable] -or $files -is [string] -or $files -is [System.Collections.IDictionary]) { $Errors.Add("$Where`: files must be a list of {delete} / {copy} operations"); return }
    $index = 0
    foreach ($entry in $files) {
        $here = "$Where.files[$index]"; $index++
        if ($entry -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); continue }
        Test-McKeys -Object $entry -Allowed @('delete', 'copy') -Where $here -Errors $Errors
        $kinds = @('delete', 'copy' | Where-Object { $entry.Contains($_) })
        if ($kinds.Count -ne 1) { $Errors.Add("$here`: needs exactly one of delete, copy"); continue }
        if ($kinds[0] -eq 'delete') {
            if ($entry['delete'] -isnot [string] -or [string]::IsNullOrWhiteSpace($entry['delete'])) { $Errors.Add("$here`: delete must be a path inside the game folder") }
        }
        else { Test-McFromTo -Entry $entry['copy'] -Where "$here.copy" -Errors $Errors }
    }
}

# {from, to} pair (copyBefore entries and restart copy operations).
function Test-McFromTo {
    param($Entry, [string]$Where, $Errors)
    if ($Entry -isnot [System.Collections.IDictionary]) { $Errors.Add("$Where`: must be an object {from, to}"); return }
    Test-McKeys -Object $Entry -Allowed @('from', 'to') -Where $Where -Errors $Errors
    foreach ($key in 'from', 'to') { if ($Entry[$key] -isnot [string] -or [string]::IsNullOrWhiteSpace($Entry[$key])) { $Errors.Add("$Where`: $key must be a path string") } }
}

$script:McExpectOperators = @('equals', 'contains', 'matches', 'exists', 'gte', 'lte', 'count')

# Validates the 'expect' list of an action step: each entry has a path and exactly one operator.
function Test-McExpectList {
    param($Expect, [string]$Where, $Errors)
    if ($Expect -isnot [System.Collections.IEnumerable] -or $Expect -is [string] -or $Expect -is [System.Collections.IDictionary] -or @($Expect).Count -eq 0) {
        $Errors.Add("$Where`: must be a non-empty list of expectations"); return
    }
    $index = 0
    foreach ($entry in $Expect) {
        $here = "$Where[$index]"; $index++
        if ($entry -isnot [System.Collections.IDictionary]) { $Errors.Add("$here`: must be an object"); continue }
        Test-McKeys -Object $entry -Allowed (@('path') + $script:McExpectOperators) -Where $here -Errors $Errors
        if ($entry['path'] -isnot [string] -or [string]::IsNullOrWhiteSpace($entry['path'])) { $Errors.Add("$here`: path must be a non-empty string") }
        elseif ($entry['path'] -notmatch '\$\{' -and -not (Test-McPathSyntax $entry['path'])) {
            $Errors.Add("$here`: path '$($entry['path'])' is not valid (use dots, [0] and [*], e.g. data.widgets[0].text)")
        }
        $operators = @($script:McExpectOperators | Where-Object { $entry.Contains($_) })
        if ($operators.Count -ne 1) {
            $Errors.Add("$here`: needs exactly one of $($script:McExpectOperators -join ', ') (found: $(if ($operators.Count) { $operators -join ', ' } else { 'none' }))")
            continue
        }
        $operator = $operators[0]; $value = $entry[$operator]
        switch ($operator) {
            'equals' {
                if ($null -eq $value -or $value -is [System.Collections.IDictionary] -or ($value -is [System.Collections.IEnumerable] -and $value -isnot [string])) {
                    $Errors.Add("$here`: equals must be a string, number or true/false")
                }
            }
            'contains' { if ($value -isnot [string]) { $Errors.Add("$here`: contains must be a string") } }
            'matches' {
                if ($value -isnot [string]) { $Errors.Add("$here`: matches must be a regular expression string") }
                elseif ($value -notmatch '\$\{') { try { [void][regex]::new($value) } catch { $Errors.Add("$here`: matches '$value' is not a valid regular expression") } }
            }
            'exists' { if ($value -isnot [bool]) { $Errors.Add("$here`: exists must be true or false") } }
            { $_ -in 'gte', 'lte' } { if (-not (Test-McNumberLike $value)) { $Errors.Add("$here`: $operator must be a number") } }
            'count' {
                if ($value -isnot [System.Collections.IDictionary] -or $value.Count -eq 0) { $Errors.Add("$here`: count must be an object with gte, lte and/or equals"); break }
                Test-McKeys -Object $value -Allowed @('gte', 'lte', 'equals') -Where "$here.count" -Errors $Errors
                foreach ($key in $value.Keys) {
                    if ($key -in 'gte', 'lte', 'equals' -and -not (Test-McIntLike $value[$key])) { $Errors.Add("$here.count: $key must be an integer >= 0") }
                }
            }
        }
    }
}

function Test-McOnFail {
    param($Body, [string]$Where, $Errors)
    if (-not $Body.Contains('onFail')) { return }
    Test-McStepList -Steps $Body['onFail'] -Where "$Where.onFail" -Errors $Errors
    if ($Body['onFail'] -is [System.Collections.IEnumerable]) {
        foreach ($step in $Body['onFail']) {
            if ($step -is [System.Collections.IDictionary] -and -not ($step.Contains('cmd') -or $step.Contains('action'))) {
                $Errors.Add("$Where.onFail: only cmd and action steps are allowed")
            }
        }
    }
}

function Test-McStepList {
    param($Steps, [string]$Where, $Errors)
    if ($Steps -isnot [System.Collections.IEnumerable] -or $Steps -is [string] -or $Steps -is [System.Collections.IDictionary]) {
        $Errors.Add("$Where`: must be a list of steps")
        return
    }
    $index = 0
    foreach ($step in $Steps) { Test-McStep -Step $step -Where "$Where[$index]" -Errors $Errors; $index++ }
}

# Returns a list of problems (empty when the spec is well formed). Does not need variables to be defined.
function Test-McSpec {
    param($Spec)
    $errors = [System.Collections.Generic.List[string]]::new()
    if ($Spec -isnot [System.Collections.IDictionary]) { $errors.Add('spec: the top level must be a JSON object'); return , $errors.ToArray() }
    Test-McKeys -Object $Spec -Allowed $script:McTopKeys -Where 'spec' -Errors $errors
    foreach ($text in 'instance', 'jar', 'installMatch', 'description') {
        if ($Spec.Contains($text) -and $Spec[$text] -isnot [string]) { $errors.Add("spec.$text`: must be a string") }
    }
    if ($Spec.Contains('jars')) {
        if ($Spec.jars -isnot [System.Collections.IDictionary]) { $errors.Add('spec.jars: must be an object {instance name: jar path}') }
        else { foreach ($key in $Spec.jars.Keys) { if ($Spec.jars[$key] -isnot [string]) { $errors.Add("spec.jars.$key`: must be a path string") } } }
    }
    if ($Spec.Contains('vars')) {
        if ($Spec.vars -isnot [System.Collections.IDictionary]) { $errors.Add('spec.vars: must be an object') }
        else {
            foreach ($key in $Spec.vars.Keys) {
                if ($key -notmatch '^[A-Za-z_]\w*$') { $errors.Add("spec.vars: '$key' is not a valid variable name") }
                if ($Spec.vars[$key] -is [System.Collections.IDictionary] -or ($Spec.vars[$key] -is [System.Collections.IEnumerable] -and $Spec.vars[$key] -isnot [string])) {
                    $errors.Add("spec.vars.$key`: must be text, a number or true/false")
                }
            }
        }
    }
    if (-not $Spec.Contains('world')) { $errors.Add('spec.world: required') }
    elseif ($Spec.world -isnot [System.Collections.IDictionary]) { $errors.Add('spec.world: must be an object') }
    else {
        $world = $Spec.world
        Test-McKeys -Object $world -Allowed @('name', 'folder', 'copyFrom', 'renameLevel', 'marker') -Where 'spec.world' -Errors $errors
        if ($world['name'] -isnot [string] -or [string]::IsNullOrWhiteSpace($world['name'])) { $errors.Add('spec.world.name: required (the world display name)') }
        foreach ($text in 'folder', 'copyFrom', 'marker') {
            if ($world.Contains($text) -and ($world[$text] -isnot [string] -or [string]::IsNullOrWhiteSpace($world[$text]))) { $errors.Add("spec.world.$text`: must be a non-empty string") }
        }
        if ($world.Contains('renameLevel') -and $world.renameLevel -isnot [bool]) { $errors.Add('spec.world.renameLevel: must be true or false') }
        if (-not $world.Contains('copyFrom') -and ($world.Contains('renameLevel') -or $world.Contains('marker'))) { $errors.Add('spec.world: renameLevel and marker only apply together with copyFrom') }
    }
    if ($Spec.Contains('setup')) {
        if (-not (Test-McStringList $Spec.setup)) { $errors.Add('spec.setup: must be a list of command strings') }
    }
    if (-not $Spec.Contains('steps')) { $errors.Add('spec.steps: required') }
    else { Test-McStepList -Steps $Spec.steps -Where 'spec.steps' -Errors $errors }
    if ($Spec.Contains('options')) {
        if ($Spec.options -isnot [System.Collections.IDictionary]) { $errors.Add('spec.options: must be an object') }
        else {
            Test-McKeys -Object $Spec.options -Allowed $script:McOptionKeys -Where 'spec.options' -Errors $errors
            foreach ($key in $Spec.options.Keys) {
                if ($key -in 'batchCommands', 'strictCommands', 'failFastOnDisconnect') { if ($Spec.options[$key] -isnot [bool]) { $errors.Add("spec.options.$key`: must be true or false") } }
                elseif ($key -in $script:McOptionKeys -and -not (Test-McIntLike $Spec.options[$key])) { $errors.Add("spec.options.$key`: must be an integer >= 0") }
            }
        }
    }
    if ($Spec.Contains('ready')) {
        if ($Spec.ready -isnot [System.Collections.IDictionary]) { $errors.Add('spec.ready: must be an object') }
        else {
            Test-McKeys -Object $Spec.ready -Allowed @('launchTimeoutSeconds', 'worldTimeoutSeconds') -Where 'spec.ready' -Errors $errors
            foreach ($key in $Spec.ready.Keys) { if (-not (Test-McIntLike $Spec.ready[$key] 1)) { $errors.Add("spec.ready.$key`: must be a positive integer") } }
        }
    }
    if ($Spec.Contains('log')) {
        $log = $Spec.log
        if ($log -isnot [System.Collections.IDictionary]) { $errors.Add('spec.log: must be an object') }
        else {
            Test-McKeys -Object $log -Allowed $script:McLogKeys -Where 'spec.log' -Errors $errors
            if ($log.Contains('path') -and $log.path -isnot [string]) { $errors.Add('spec.log.path: must be a string') }
            foreach ($key in 'errorPatterns', 'ignorePatterns', 'showPatterns') {
                if ($log.Contains($key) -and -not (Test-McStringList $log[$key])) { $errors.Add("spec.log.$key`: must be a list of regular expressions") }
            }
            if ($log.Contains('mustMatch') -and -not (Test-McStringList $log.mustMatch $true)) { $errors.Add('spec.log.mustMatch: must be a string or a list of regular expressions') }
            foreach ($key in 'failOnErrors', 'failOnCrash', 'includeStackFrames') {
                if ($log.Contains($key) -and $log[$key] -isnot [bool]) { $errors.Add("spec.log.$key`: must be true or false") }
            }
            foreach ($key in 'maxGroups', 'maxShow') {
                if ($log.Contains($key) -and -not (Test-McIntLike $log[$key])) { $errors.Add("spec.log.$key`: must be an integer >= 0") }
            }
            if ($log.Contains('groupBy')) {
                if (-not (Test-McStringList $log.groupBy)) { $errors.Add('spec.log.groupBy: must be a list of names') }
                else { foreach ($name in $log.groupBy) { if ($script:McGroupByNames -notcontains $name) { $errors.Add("spec.log.groupBy: unknown normaliser '$name' (allowed: $($script:McGroupByNames -join ', '))") } } }
            }
            if ($log.Contains('normalize')) {
                if ($log.normalize -isnot [System.Collections.IEnumerable] -or $log.normalize -is [string]) { $errors.Add('spec.log.normalize: must be a list of {pattern, replacement}') }
                else {
                    foreach ($rule in $log.normalize) {
                        if ($rule -isnot [System.Collections.IDictionary] -or $rule['pattern'] -isnot [string] -or $rule['replacement'] -isnot [string]) { $errors.Add('spec.log.normalize: each rule needs string pattern and replacement') }
                    }
                }
            }
        }
    }
    if ($Spec.Contains('collect')) {
        if ($Spec.collect -isnot [System.Collections.IEnumerable] -or $Spec.collect -is [string]) { $errors.Add('spec.collect: must be a list') }
        else {
            $i = 0
            foreach ($entry in $Spec.collect) {
                $where = "spec.collect[$i]"; $i++
                if ($entry -isnot [System.Collections.IDictionary]) { $errors.Add("$where`: must be an object"); continue }
                Test-McKeys -Object $entry -Allowed @('from', 'to', 'required') -Where $where -Errors $errors
                foreach ($key in 'from', 'to') { if ($entry[$key] -isnot [string] -or [string]::IsNullOrWhiteSpace($entry[$key])) { $errors.Add("$where`: $key must be a path string") } }
                if ($entry.Contains('required') -and $entry.required -isnot [bool]) { $errors.Add("$where`: required must be true or false") }
            }
        }
    }
    if ($Spec.Contains('cleanBefore') -and -not (Test-McStringList $Spec.cleanBefore)) { $errors.Add('spec.cleanBefore: must be a list of file paths') }
    if ($Spec.Contains('copyBefore')) {
        if ($Spec.copyBefore -isnot [System.Collections.IEnumerable] -or $Spec.copyBefore -is [string] -or $Spec.copyBefore -is [System.Collections.IDictionary]) { $errors.Add('spec.copyBefore: must be a list of {from, to}') }
        else {
            $i = 0
            foreach ($entry in $Spec.copyBefore) { Test-McFromTo -Entry $entry -Where "spec.copyBefore[$i]" -Errors $errors; $i++ }
        }
    }
    return , $errors.ToArray()
}

function Read-McSpec {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { Stop-McSpec "spec file not found: $Path" }
    try { $spec = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText((Resolve-Path -LiteralPath $Path).Path)) -AsHashtable -ErrorAction Stop }
    catch { Stop-McSpec "spec is not valid JSON: $($_.Exception.Message)" }
    return $spec
}

# ---------------------------------------------------------------------------------------------------------------
# Defaults and step expansion
# ---------------------------------------------------------------------------------------------------------------

function Get-McDefaultOptions {
    return @{ settleMs = 3000; checkRetries = 1; retryDelayMs = 1000; feedbackTicks = 4; batchCommands = $true
        strictCommands = $false; failFastOnDisconnect = $true; quitTimeoutSec = 120; chunk = 150 }
}

function Get-McDefaultLog {
    return @{ path = 'logs/latest.log'; errorPatterns = @('/ERROR\]', 'Exception'); mustMatch = @(); ignorePatterns = @()
        showPatterns = @(); maxGroups = 15; maxShow = 6; failOnErrors = $true; failOnCrash = $true
        groupBy = @('timestamp', 'uuid', 'numbers'); normalize = @(); includeStackFrames = $false }
}

function ConvertTo-McInt {
    param($Value, [string]$What)
    $number = 0L
    if ($Value -is [int] -or $Value -is [long]) { return [int]$Value }
    if (-not [int64]::TryParse([string]$Value, [ref]$number)) { Stop-McSpec "$What must be an integer (got '$Value')" }
    return [int]$number
}

function ConvertTo-McNumber {
    param($Value, [string]$What)
    if ($Value -is [int] -or $Value -is [long] -or $Value -is [double]) { return $Value }
    $number = 0.0
    if (-not [double]::TryParse([string]$Value, [System.Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$number)) { Stop-McSpec "$What must be a number (got '$Value')" }
    if ($number -eq [math]::Floor($number) -and [math]::Abs($number) -lt 2147483648) { return [int]$number }
    return $number
}

function Copy-McVars {
    param($Vars)
    $copy = @{}
    foreach ($key in $Vars.Keys) { $copy[$key] = $Vars[$key] }
    return $copy
}

function Get-McStepKind {
    param($Step)
    foreach ($kind in $script:McStepKinds.Keys) { if ($Step.Contains($kind)) { return $kind } }
    return $null
}

function Expand-McSteps {
    param($Steps, $Vars, [string]$BaseDir, $Options, [string]$Path = 'steps')
    $ops = [System.Collections.Generic.List[hashtable]]::new()
    $index = 0
    foreach ($step in @($Steps)) {
        $where = "$Path[$index]"
        $index++
        $kind = Get-McStepKind $step
        try {
            switch ($kind) {
                'cmd' {
                    $ticks = if ($step.Contains('ticks')) { ConvertTo-McInt (Expand-McValue $step.ticks $Vars) 'ticks' } else { [int]$Options.feedbackTicks }
                    $ops.Add(@{ kind = 'command'; command = (Expand-McString $step.cmd $Vars).Trim().TrimStart('/'); ticks = $ticks; required = ($step.required -eq $true); where = $where })
                }
                'tp' {
                    $position = (Expand-McString $step.tp $Vars).Trim()
                    if ($position -notmatch '^\S+\s+\S+\s+\S+(\s+\S+\s+\S+)?$') { Stop-McSpec "tp must be 'x y z' or 'x y z yaw pitch' (got '$position')" }
                    $ops.Add(@{ kind = 'command'; command = "tp @s $(($position -split '\s+') -join ' ')"; ticks = [int]$Options.feedbackTicks; required = ($step.required -eq $true); where = $where })
                }
                'check' {
                    $c = Expand-McValue $step.check $Vars -Skip 'onFail'
                    $ops.Add(@{ kind = 'check'; name = $c.name; command = "execute $($c.execute.Trim())"
                            retries = $(if ($c.Contains('retries')) { ConvertTo-McInt $c.retries 'retries' } else { [int]$Options.checkRetries })
                            retryDelayMs = $(if ($c.Contains('retryDelayMs')) { ConvertTo-McInt $c.retryDelayMs 'retryDelayMs' } else { [int]$Options.retryDelayMs })
                            ticks = [int]$Options.feedbackTicks
                            onFail = $(if ($c.Contains('onFail')) { Expand-McSteps $c.onFail $Vars $BaseDir $Options "$where.check.onFail" } else { @() }); where = $where })
                }
                'checkData' {
                    $c = Expand-McValue $step.checkData $Vars -Skip 'onFail'
                    $lists = @{}
                    foreach ($key in 'expectContains', 'expectNotContains', 'expectMatches') { $lists[$key] = @(if ($c.Contains($key)) { $c[$key] }) }
                    foreach ($pattern in $lists.expectMatches) { try { [void][regex]::new($pattern) } catch { Stop-McSpec "expectMatches '$pattern' is not a valid regular expression" } }
                    $ops.Add(@{ kind = 'checkData'; name = $c.name; command = $c.command.Trim().TrimStart('/')
                            expectContains = $lists.expectContains; expectNotContains = $lists.expectNotContains; expectMatches = $lists.expectMatches
                            retries = $(if ($c.Contains('retries')) { ConvertTo-McInt $c.retries 'retries' } else { [int]$Options.checkRetries })
                            retryDelayMs = $(if ($c.Contains('retryDelayMs')) { ConvertTo-McInt $c.retryDelayMs 'retryDelayMs' } else { [int]$Options.retryDelayMs })
                            ticks = [int]$Options.feedbackTicks
                            onFail = $(if ($c.Contains('onFail')) { Expand-McSteps $c.onFail $Vars $BaseDir $Options "$where.checkData.onFail" } else { @() }); where = $where })
                }
                'use' {
                    $u = Expand-McValue $step.use $Vars
                    $aim = @($u.aim | ForEach-Object { ConvertTo-McNumber $_ 'aim coordinate' })
                    $ops.Add(@{ kind = 'use'; name = $u.name; item = $u.item; aim = $aim; expectedId = $u.expectedId
                            settleMs = $(if ($u.Contains('settleMs')) { ConvertTo-McInt $u.settleMs 'settleMs' } else { 800 }); ticks = [int]$Options.feedbackTicks; where = $where })
                }
                'capture' {
                    $c = Expand-McValue $step.capture $Vars
                    $ops.Add(@{ kind = 'capture'; name = $c.name; reason = $(if ($c.Contains('reason') -and $c.reason) { $c.reason } else { $c.name }); where = $where })
                }
                'sleepMs' {
                    $ops.Add(@{ kind = 'sleep'; ms = (ConvertTo-McInt (Expand-McValue $step.sleepMs $Vars) 'sleepMs'); where = $where })
                }
                'action' {
                    $a = Expand-McValue $step.action $Vars -Typed
                    $expect = @(if ($a.Contains('expect')) { $a.expect })
                    foreach ($e in $expect) {
                        if ($e.Contains('matches')) { try { [void][regex]::new([string]$e.matches) } catch { Stop-McSpec "expect matches '$($e.matches)' is not a valid regular expression" } }
                        if (-not (Test-McPathSyntax ([string]$e.path))) { Stop-McSpec "expect path '$($e.path)' is not valid" }
                        if ($e.Contains('count')) { foreach ($key in @($e.count.Keys)) { $e.count[$key] = ConvertTo-McInt $e.count[$key] "expect count.$key" } }
                        foreach ($key in 'gte', 'lte') { if ($e.Contains($key)) { $e[$key] = ConvertTo-McNumber $e[$key] "expect $key" } }
                    }
                    $scriptPath = $null
                    if ($a.Contains('scriptExpect')) {
                        $scriptPath = [string]$a.scriptExpect
                        if (-not [IO.Path]::IsPathRooted($scriptPath)) { $scriptPath = Join-Path $BaseDir $scriptPath }
                        if (-not (Test-Path -LiteralPath $scriptPath -PathType Leaf)) { Stop-McSpec "scriptExpect file not found: $scriptPath" }
                    }
                    $ops.Add(@{ kind = 'action'; id = $a.id; args = $(if ($a.Contains('args')) { $a.args } else { @{} }); name = $a.name
                            expect = $expect; scriptExpect = $scriptPath
                            retries = $(if ($a.Contains('retries')) { ConvertTo-McInt $a.retries 'retries' } else { 0 })
                            retryDelayMs = $(if ($a.Contains('retryDelayMs')) { ConvertTo-McInt $a.retryDelayMs 'retryDelayMs' } else { [int]$Options.retryDelayMs })
                            where = $where })
                }
                { $_ -in 'clickWidget', 'clickText' } {
                    $c = Expand-McValue $step[$kind] $Vars
                    if ($c.Contains('matches')) { try { [void][regex]::new([string]$c.matches) } catch { Stop-McSpec "matches '$($c.matches)' is not a valid regular expression" } }
                    $ints = @{}
                    foreach ($key in 'button', 'modifiers', 'index') { $ints[$key] = $(if ($c.Contains($key)) { ConvertTo-McInt $c[$key] $key } else { $null }) }
                    if ($null -ne $ints.button -and ($ints.button -lt 0 -or $ints.button -gt 7)) { Stop-McSpec 'button must be 0..7' }
                    if ($null -ne $ints.modifiers -and ($ints.modifiers -lt 0 -or $ints.modifiers -gt 15)) { Stop-McSpec 'modifiers must be 0..15 (GLFW mask: Shift=1, Control=2, Alt=4, Super=8)' }
                    $ops.Add(@{ kind = $kind; name = $c['name']; text = $c['text']; contains = $c['contains']; matches = $c['matches']; idPrefix = $c['idPrefix']
                            button = $ints.button; modifiers = $ints.modifiers; index = $(if ($null -ne $ints.index) { $ints.index } else { 0 })
                            retries = $(if ($c.Contains('retries')) { ConvertTo-McInt $c.retries 'retries' } else { [int]$Options.checkRetries })
                            retryDelayMs = $(if ($c.Contains('retryDelayMs')) { ConvertTo-McInt $c.retryDelayMs 'retryDelayMs' } else { [int]$Options.retryDelayMs })
                            settleMs = $(if ($c.Contains('settleMs')) { ConvertTo-McInt $c.settleMs 'settleMs' } else { 400 }); where = $where })
                }
                'captureDiff' {
                    $c = Expand-McValue $step.captureDiff $Vars
                    $region = $null
                    if ($c.Contains('region')) { $region = @($c.region | ForEach-Object { ConvertTo-McInt $_ 'region value' }) }
                    $limits = @{}
                    foreach ($key in 'minChangedFraction', 'maxChangedFraction') {
                        $limits[$key] = $null
                        if ($c.Contains($key)) {
                            $limits[$key] = [double](ConvertTo-McNumber $c[$key] $key)
                            if ($limits[$key] -lt 0 -or $limits[$key] -gt 1) { Stop-McSpec "$key must be between 0 and 1" }
                        }
                    }
                    $threshold = if ($c.Contains('threshold')) { ConvertTo-McInt $c.threshold 'threshold' } else { 16 }
                    if ($threshold -lt 0 -or $threshold -gt 255) { Stop-McSpec 'threshold must be 0..255' }
                    $ops.Add(@{ kind = 'captureDiff'; name = $c.name; a = $c.a; b = $c.b; region = $region; minChangedFraction = $limits.minChangedFraction
                            maxChangedFraction = $limits.maxChangedFraction; threshold = $threshold; where = $where })
                }
                'restart' {
                    $c = Expand-McValue $step.restart $Vars
                    $files = [System.Collections.Generic.List[hashtable]]::new()
                    foreach ($f in @(if ($c.Contains('files')) { $c.files })) {
                        if ($f.Contains('delete')) { $files.Add(@{ op = 'delete'; path = [string]$f.delete }) }
                        else {
                            $from = [string]$f.copy.from
                            if (-not [IO.Path]::IsPathRooted($from)) { $from = Join-Path $BaseDir $from }
                            $files.Add(@{ op = 'copy'; from = $from; to = [string]$f.copy.to })
                        }
                    }
                    $ops.Add(@{ kind = 'restart'; world = $(if ($c.Contains('world')) { [string]$c.world } else { [string]$Vars['world'] }); files = $files.ToArray(); where = $where })
                }
                'repeat' {
                    $times = ConvertTo-McInt (Expand-McValue $step.repeat.times $Vars) 'repeat.times'
                    if ($times -lt 1) { Stop-McSpec 'repeat.times must be >= 1' }
                    for ($i = 0; $i -lt $times; $i++) {
                        $scope = Copy-McVars $Vars; $scope['i'] = $i; $scope['n'] = $i + 1
                        foreach ($op in (Expand-McSteps $step.repeat.steps $scope $BaseDir $Options "$where.repeat[$i]")) { $ops.Add($op) }
                    }
                }
                'forEach' {
                    $each = $step.forEach
                    if ($each.Contains('file')) {
                        $file = Expand-McString $each.file $Vars
                        if (-not [IO.Path]::IsPathRooted($file)) { $file = Join-Path $BaseDir $file }
                        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { Stop-McSpec "forEach file not found: $file" }
                        try { $items = ConvertFrom-Json -InputObject ([IO.File]::ReadAllText($file)) -AsHashtable -NoEnumerate -ErrorAction Stop }
                        catch { Stop-McSpec "forEach file is not valid JSON ($file): $($_.Exception.Message)" }
                        if ($items -isnot [System.Array]) { Stop-McSpec "forEach file must hold a JSON list ($file)" }
                    }
                    else { $items = Expand-McValue $each.items $Vars }
                    $i = 0
                    foreach ($item in $items) {
                        $scope = Copy-McVars $Vars; $scope[$each.as] = $item; $scope['i'] = $i; $scope['n'] = $i + 1
                        foreach ($op in (Expand-McSteps $each.steps $scope $BaseDir $Options "$where.forEach[$i]")) { $ops.Add($op) }
                        $i++
                    }
                }
                default { Stop-McSpec 'unrecognised step' }
            }
        }
        catch {
            if ($_.FullyQualifiedErrorId -eq 'McSpec') { Stop-McSpec "$where`: $($_.Exception.Message)" }
            throw
        }
    }
    return , $ops.ToArray()
}

# Adjacent command ops (cmd, tp) become one native-plan batch. A batch is only made for two or more commands.
function Merge-McCommandBatches {
    param($Ops, [int]$StartNumber = 1)
    $merged = [System.Collections.Generic.List[hashtable]]::new()
    $pending = [System.Collections.Generic.List[hashtable]]::new()
    $state = @{ number = $StartNumber }
    $flush = {
        if ($pending.Count -eq 1) { $merged.Add($pending[0]) }
        elseif ($pending.Count -gt 1) {
            $merged.Add(@{ kind = 'batch'; commands = $pending.ToArray(); file = ('batch-{0:D3}.txt' -f $state.number); where = $pending[0].where })
            $state.number++
        }
        $pending.Clear()
    }
    foreach ($op in $Ops) {
        if ($op.kind -eq 'command') { $pending.Add($op) }
        else { & $flush; $merged.Add($op) }
    }
    & $flush
    return , $merged.ToArray()
}

# ---------------------------------------------------------------------------------------------------------------
# Game directory, context
# ---------------------------------------------------------------------------------------------------------------

function Resolve-McGameDir {
    param([string]$Instance, [string]$PrismRoot, [string]$GameDir)
    if ($GameDir) { return @{ Path = $GameDir; Exists = (Test-Path -LiteralPath $GameDir -PathType Container); Source = 'parameter' } }
    $isWin = [System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT
    if (-not $PrismRoot) {
        if ($isWin -and $env:APPDATA) {
            $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
        } elseif (-not $isWin -and $HOME) {
            $macRoot = Join-Path (Join-Path (Join-Path $HOME 'Library') 'Application Support') 'PrismLauncher'
            $isMac = ($PSVersionTable.PSVersion.Major -ge 6 -and $IsMacOS) -or (Test-Path -LiteralPath $macRoot -PathType Container)
            if ($isMac) {
                $PrismRoot = $macRoot
            } else {
                $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path (Join-Path $HOME '.local') 'share' }
                $native = Join-Path $xdg 'PrismLauncher'
                $flatpak = Join-Path $HOME '.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher'
                $PrismRoot = if ((Test-Path -LiteralPath (Join-Path $native 'prismlauncher.cfg') -PathType Leaf) -or -not (Test-Path -LiteralPath (Join-Path $flatpak 'prismlauncher.cfg') -PathType Leaf)) { $native } else { $flatpak }
            }
        } else {
            Stop-McSpec 'cannot find Prism: APPDATA is not set; pass -PrismRoot or -GameDir'
        }
    }
    $instances = Join-Path $PrismRoot 'instances'
    $prismCfg = Join-Path $PrismRoot 'prismlauncher.cfg'
    if (Test-Path -LiteralPath $prismCfg -PathType Leaf) {
        $configuredDir = ''
        foreach ($line in Get-Content -LiteralPath $prismCfg -ErrorAction SilentlyContinue) {
            if ($line -match '^\s*InstanceDir\s*=\s*(.+)$') { $configuredDir = $Matches[1].Trim() }
        }
        if ($configuredDir) {
            $instances = if ([IO.Path]::IsPathRooted($configuredDir)) { $configuredDir } else { Join-Path $PrismRoot $configuredDir }
        }
    }
    foreach ($folder in @($Instance) + @(Get-ChildItem -LiteralPath $instances -Directory -ErrorAction SilentlyContinue | ForEach-Object {
                $cfg = Join-Path $_.FullName 'instance.cfg'
                if ((Test-Path -LiteralPath $cfg) -and (Select-String -LiteralPath $cfg -Pattern '^name=(.*)$' | Where-Object { $_.Matches[0].Groups[1].Value.Trim() -eq $Instance })) { $_.Name }
            })) {
        if (-not $folder) { continue }
        foreach ($sub in '.minecraft', 'minecraft') {
            $candidate = Join-Path (Join-Path $instances $folder) $sub
            if (Test-Path -LiteralPath $candidate -PathType Container) { return @{ Path = $candidate; Exists = $true; Source = 'prism' } }
        }
    }
    return @{ Path = (Join-Path (Join-Path (Join-Path $PrismRoot 'instances') $Instance) '.minecraft'); Exists = $false; Source = 'guess' }
}

function Resolve-McUnder {
    param([string]$Root, [string]$Path)
    if ([IO.Path]::IsPathRooted($Path)) { return [IO.Path]::GetFullPath($Path) }
    return [IO.Path]::GetFullPath((Join-Path $Root $Path))
}

function Test-McInside {
    param([string]$Root, [string]$Path)
    $rootFull = [IO.Path]::GetFullPath($Root).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    return [IO.Path]::GetFullPath($Path).StartsWith($rootFull, [StringComparison]::OrdinalIgnoreCase)
}

function New-McContext {
    param(
        $Spec, [string]$SpecPath, [string]$Instance, [string]$Jar, $Overrides = @{}, [string]$CmaRepo, [string]$GameDir,
        [string]$PrismRoot, [string]$WorkDir
    )
    $problems = Test-McSpec $Spec
    if ($problems.Count -gt 0) { Stop-McSpec ("invalid spec:`n  " + ($problems -join "`n  ")) }
    $specDir = Split-Path -Parent (Resolve-Path -LiteralPath $SpecPath).Path
    $specName = [IO.Path]::GetFileNameWithoutExtension($SpecPath) -replace '\.spec$', ''

    # Built-in specDir is available during user variable expansion; spec 'vars' next, -Var wins.
    $vars = @{ 'specDir' = $specDir }
    if ($Spec.Contains('vars')) { foreach ($key in $Spec.vars.Keys) { $vars[$key] = $Spec.vars[$key] } }
    foreach ($key in $Overrides.Keys) { $vars[$key] = $Overrides[$key] }
    for ($pass = 0; $pass -lt 6; $pass++) {
        $pending = 0
        foreach ($key in @($vars.Keys)) {
            if ($vars[$key] -is [string] -and $vars[$key].Contains('${')) {
                try { $vars[$key] = Expand-McString $vars[$key] $vars }
                catch { if ($pass -eq 5) { Stop-McSpec "variable '$key': $($_.Exception.Message)" }; $pending++ }
            }
        }
        if ($pending -eq 0) { break }
    }

    $instanceName = if ($Instance) { $Instance } elseif ($Spec.Contains('instance')) { Expand-McString $Spec.instance $vars } else { '' }
    if ([string]::IsNullOrWhiteSpace($instanceName)) { Stop-McSpec 'no instance: set spec.instance or pass -Instance' }
    $vars['instance'] = $instanceName

    $worldName = Expand-McString $Spec.world.name $vars
    $vars['world'] = $worldName
    $worldFolder = if ($Spec.world.Contains('folder')) { Expand-McString $Spec.world.folder $vars } else { $worldName }
    if ($worldFolder.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -ge 0 -or $worldFolder -in '.', '..') { Stop-McSpec "world folder '$worldFolder' is not a valid folder name" }

    if (-not $CmaRepo) {
        $enclosingCmaRepo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
        if ($enclosingCmaRepo -and (Test-Path -LiteralPath (Join-Path $enclosingCmaRepo 'scripts/cma-instance.ps1') -PathType Leaf)) {
            $CmaRepo = $enclosingCmaRepo
        } elseif ($env:CMA_ROOT) {
            $CmaRepo = $env:CMA_ROOT
        } else {
            Stop-McSpec 'cannot find the CMA repository: pass -CmaRepo, set CMA_ROOT, or run from inside a CMA checkout'
        }
    }
    $game = Resolve-McGameDir -Instance $instanceName -PrismRoot $PrismRoot -GameDir $GameDir
    $vars['gameDir'] = $game.Path

    if (-not $WorkDir) {
        $wsRoot = if ($env:CMA_SHADOW_ROOT) {
            $env:CMA_SHADOW_ROOT
        } elseif ($env:CMA_CODEX_WORKSPACES_ROOT) {
            $env:CMA_CODEX_WORKSPACES_ROOT
        } elseif ([System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT) {
            if ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA 'codex-workspaces' } else { '' }
        } else {
            $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path (Join-Path $HOME '.local') 'share' }
            Join-Path $xdg 'codex-workspaces'
        }
        if (-not $wsRoot) { Stop-McSpec 'cannot find the shadow workspace: set CMA_CODEX_WORKSPACES_ROOT or pass -WorkDir' }
        $WorkDir = Join-Path $wsRoot "CodexMinecraftAugment/scratch/mc-check/$specName"
    }
    $vars['workDir'] = $WorkDir
    $vars['specDir'] = $specDir

    $jarPath = ''
    if ($Jar) { $jarPath = $Jar }
    elseif ($Spec.Contains('jars') -and $Spec.jars.Contains($instanceName)) { $jarPath = Expand-McString $Spec.jars[$instanceName] $vars }
    elseif ($Spec.Contains('jar')) { $jarPath = Expand-McString $Spec.jar $vars }
    $vars['jar'] = $jarPath

    $options = Get-McDefaultOptions
    if ($Spec.Contains('options')) { foreach ($key in $Spec.options.Keys) { if ($key -in 'batchCommands', 'strictCommands', 'failFastOnDisconnect') { $options[$key] = $Spec.options[$key] } else { $options[$key] = ConvertTo-McInt (Expand-McValue $Spec.options[$key] $vars) $key } } }

    $log = Get-McDefaultLog
    if ($Spec.Contains('log')) {
        foreach ($key in $Spec.log.Keys) {
            $value = Expand-McValue $Spec.log[$key] $vars
            if ($key -in 'mustMatch') { $value = @($value) }
            if ($key -in 'maxGroups', 'maxShow') { $value = ConvertTo-McInt $value $key }
            $log[$key] = $value
        }
    }

    $world = @{ name = $worldName; folder = $worldFolder; copyFrom = ''; renameLevel = $false; marker = 'mc-check-copy.txt' }
    if ($Spec.world.Contains('copyFrom')) {
        $world.copyFrom = Resolve-McUnder (Join-Path $game.Path 'saves') (Expand-McString $Spec.world.copyFrom $vars)
        $world.renameLevel = if ($Spec.world.Contains('renameLevel')) { $Spec.world.renameLevel } else { $true }
        if ($Spec.world.Contains('marker')) { $world.marker = Expand-McString $Spec.world.marker $vars }
    }

    $ready = @{}
    if ($Spec.Contains('ready')) { foreach ($key in $Spec.ready.Keys) { $ready[$key] = ConvertTo-McInt (Expand-McValue $Spec.ready[$key] $vars) $key } }

    $collect = @()
    if ($Spec.Contains('collect')) {
        $collect = @($Spec.collect | ForEach-Object {
                @{ from = Resolve-McUnder $game.Path (Expand-McString $_.from $vars); to = Resolve-McUnder $WorkDir (Expand-McString $_.to $vars); required = ($_.required -eq $true) }
            })
    }
    $cleanBefore = @()
    if ($Spec.Contains('cleanBefore')) { $cleanBefore = @($Spec.cleanBefore | ForEach-Object { Resolve-McUnder $game.Path (Expand-McString $_ $vars) }) }
    # copyBefore: from is absolute or relative to the spec's folder; to is absolute or relative to the game folder and
    # must stay inside it (like cleanBefore). It runs after the world copy, so it can reach into saves/<world>.
    $copyBefore = @()
    if ($Spec.Contains('copyBefore')) {
        $copyBefore = @($Spec.copyBefore | ForEach-Object {
                @{ op = 'copy'; from = (Resolve-McUnder $specDir (Expand-McString $_.from $vars)); to = (Resolve-McUnder $game.Path (Expand-McString $_.to $vars)) }
            })
        foreach ($entry in $copyBefore) { if (-not (Test-McInside $game.Path $entry.to)) { Stop-McSpec "spec.copyBefore: target is outside the game folder: $($entry.to)" } }
    }

    $setupOps = @()
    if ($Spec.Contains('setup')) {
        $setupOps = Expand-McSteps -Steps @($Spec.setup | ForEach-Object { @{ cmd = $_ } }) -Vars $vars -BaseDir $specDir -Options $options -Path 'setup'
    }
    $stepOps = Expand-McSteps -Steps $Spec.steps -Vars $vars -BaseDir $specDir -Options $options -Path 'steps'
    if ($options.batchCommands) {
        $setupOps = Merge-McCommandBatches -Ops $setupOps -StartNumber 1
        $stepOps = Merge-McCommandBatches -Ops $stepOps -StartNumber (1 + @($setupOps | Where-Object { $_.kind -eq 'batch' }).Count)
    }
    Test-McCaptureReferences -Ops $stepOps
    Assert-McFileOpsInside -Ops $stepOps -GameDir $game.Path

    return @{
        SpecPath = (Resolve-Path -LiteralPath $SpecPath).Path; SpecName = $specName; Description = $Spec['description']
        Instance = $instanceName; Jar = $jarPath; InstallMatch = $(if ($Spec.Contains('installMatch')) { Expand-McString $Spec.installMatch $vars } else { '' })
        CmaRepo = $CmaRepo; GameDir = $game.Path; GameDirExists = $game.Exists; WorkDir = $WorkDir; Vars = $vars
        World = $world; Ready = $ready; Options = $options; Log = $log; Collect = $collect; CleanBefore = $cleanBefore; CopyBefore = $copyBefore
        SetupOps = $setupOps; Ops = $stepOps
    }
}

# ---------------------------------------------------------------------------------------------------------------
# CMA calls (what is run; nothing here starts a process)
# ---------------------------------------------------------------------------------------------------------------

function New-McCall {
    param([string]$Script, [string[]]$ArgumentList, [string]$Label)
    return [pscustomobject]@{ Label = $Label; Script = $Script; Args = @($ArgumentList) }
}

function Get-McCmaScript {
    param($Ctx, [string]$Name)
    return (Join-Path (Join-Path $Ctx.CmaRepo 'scripts') $Name)
}

function Get-McQuitCall {
    param(
        $Ctx,
        [int]$ExpectedProcessId = 0,
        [string]$ExpectedProcessStartTimeUtc = ''
    )
    $quitArgs = @('quit', '-Instance', $Ctx.Instance, '-TimeoutSec', [string]$Ctx.Options.quitTimeoutSec)
    if ($ExpectedProcessId -gt 0) {
        $quitArgs += @('-ExpectedProcessId', [string]$ExpectedProcessId)
        if (-not [string]::IsNullOrWhiteSpace($ExpectedProcessStartTimeUtc)) {
            $quitArgs += @('-ExpectedProcessStartTimeUtc', $ExpectedProcessStartTimeUtc)
        }
    }
    return New-McCall (Get-McCmaScript $Ctx 'cma-instance.ps1') $quitArgs 'quit'
}

function Get-McInstallCall {
    param($Ctx)
    $arguments = @('install-mod', '-Instance', $Ctx.Instance, '-Jar', $Ctx.Jar)
    if ($Ctx.InstallMatch) { $arguments += @('-Match', $Ctx.InstallMatch) }
    return New-McCall (Get-McCmaScript $Ctx 'cma-instance.ps1') $arguments 'install-mod'
}

# -World names another world to enter (restart step); the spec's own world, or none, keeps the world/folder settings.
function Get-McReadyCall {
    param($Ctx, [string]$World = '')
    $arguments = @('ready', '-InstanceName', $Ctx.Instance, '-WorldName', $Ctx.World.name)
    if ($World -and $World -ne $Ctx.World.name -and $World -ne $Ctx.World.folder) { $arguments = @('ready', '-InstanceName', $Ctx.Instance, '-WorldName', $World) }
    elseif ($Ctx.World.folder -ne $Ctx.World.name) { $arguments = @('ready', '-InstanceName', $Ctx.Instance, '-WorldFolderId', $Ctx.World.folder) }
    if ($Ctx.Ready.Contains('launchTimeoutSeconds')) { $arguments += @('-LaunchTimeoutSeconds', [string]$Ctx.Ready.launchTimeoutSeconds) }
    # Default 75 s (not CMA's 900 s): a world that has not loaded by then is usually blocked by a dialog such as the
    # Experimental Settings warning, which the ready guard can only answer after this wait gives up.
    $worldTimeout = if ($Ctx.Ready.Contains('worldTimeoutSeconds')) { [string]$Ctx.Ready.worldTimeoutSeconds } else { '75' }
    $arguments += @('-WorldTimeoutSeconds', $worldTimeout)
    return New-McCall (Get-McCmaScript $Ctx 'cma-fast-session.ps1') $arguments 'ready'
}

# The value of -ArgumentsJson is a single argument; the process is started with an argument list, never a joined string.
function Get-McActionCall {
    param($Ctx, [string]$Action, $Arguments = @{}, [string]$Label)
    $json = ConvertTo-Json -InputObject $Arguments -Compress -Depth 8
    if (-not $Label) { $Label = $Action }
    return New-McCall (Get-McCmaScript $Ctx 'cma-agent.ps1') @('do', '-InstanceName', $Ctx.Instance, '-Action', $Action, '-ArgumentsJson', $json) $Label
}

function Get-McCommandCall {
    param($Ctx, [string]$Command, [int]$Ticks, [string]$Label)
    return Get-McActionCall -Ctx $Ctx -Action 'command' -Arguments ([ordered]@{ command = $Command; feedbackTicks = $Ticks }) -Label $(if ($Label) { $Label } else { "command: $Command" })
}

function Get-McBatchCall {
    param($Ctx, [string]$File)
    return New-McCall (Get-McCmaScript $Ctx 'cma-native-plan.ps1') @('commands', '-InstanceName', $Ctx.Instance, '-File', $File,
        '-Chunk', [string]$Ctx.Options.chunk, '-FeedbackTicks', [string]$Ctx.Options.feedbackTicks, '-OnFailure', 'continue', '-Json') "commands: $([IO.Path]::GetFileName($File))"
}

function Get-McBatchFile {
    param($Ctx, $Op)
    return (Join-Path $Ctx.WorkDir $Op.file)
}

# All calls one op makes, in order (a check retried makes its call again; it is listed once).
function Get-McOpCalls {
    param($Ctx, $Op)
    switch ($Op.kind) {
        'command' { return , @(Get-McCommandCall $Ctx $Op.command $Op.ticks) }
        'batch' { return , @(Get-McBatchCall $Ctx (Get-McBatchFile $Ctx $Op)) }
        'check' { return , @(Get-McCommandCall $Ctx $Op.command $Op.ticks "check: $($Op.name)") }
        'checkData' { return , @(Get-McCommandCall $Ctx $Op.command $Op.ticks "checkData: $($Op.name)") }
        'capture' { return , @(Get-McActionCall $Ctx 'observe.capture' ([ordered]@{ reason = $Op.reason }) "capture: $($Op.name)") }
        'action' { return , @(Get-McActionCall $Ctx $Op.id $Op.args) }
        'clickWidget' { return , @(Get-McActionCall $Ctx 'screen.inspect' @{ includeText = $true } "$($Op.kind): find $(Get-McSelectorText $Op)") }
        'clickText' { return , @(Get-McActionCall $Ctx 'screen.inspect' @{ includeText = $true } "$($Op.kind): find $(Get-McSelectorText $Op)") }
        'restart' {
            $quit = New-McCall (Get-McCmaScript $Ctx 'cma-instance.ps1') @('quit', '-Instance', $Ctx.Instance, '-TimeoutSec', [string]$Ctx.Options.quitTimeoutSec) 'restart: quit'
            $ready = Get-McReadyCall $Ctx $Op.world
            return , @($quit, (New-McCall $ready.Script $ready.Args 'restart: ready'))
        }
        'use' {
            $calls = @()
            if ($Op.item) { $calls += Get-McCommandCall $Ctx "item replace entity @s weapon.mainhand with $($Op.item)" $Op.ticks 'use: hold item' }
            $target = [ordered]@{ x = $Op.aim[0]; y = $Op.aim[1]; z = $Op.aim[2] }
            $calls += Get-McActionCall $Ctx 'world.aim.block' $target 'use: aim'
            $useArgs = [ordered]@{ x = $Op.aim[0]; y = $Op.aim[1]; z = $Op.aim[2] }
            if ($Op.expectedId) { $useArgs['expectedId'] = $Op.expectedId }
            $calls += Get-McActionCall $Ctx 'world.use.block' $useArgs 'use: click'
            return , $calls
        }
        default { return , @() }
    }
}

# The whole run as a flat list of phases and calls, for -WhatIf and tests.
function Get-McCallPlan {
    param($Ctx)
    $plan = [System.Collections.Generic.List[object]]::new()
    $add = { param($phase, $calls) foreach ($call in @($calls)) { $plan.Add([pscustomobject]@{ Phase = $phase; Label = $call.Label; Script = $call.Script; Args = $call.Args }) } }
    & $add 'quit-before' (Get-McQuitCall $Ctx)
    if ($Ctx.Jar) { & $add 'install' (Get-McInstallCall $Ctx) }
    & $add 'ready' (Get-McReadyCall $Ctx)
    foreach ($op in $Ctx.SetupOps) { & $add 'setup' (Get-McOpCalls $Ctx $op) }
    foreach ($op in $Ctx.Ops) { & $add 'steps' (Get-McOpCalls $Ctx $op) }
    & $add 'quit-after' (Get-McQuitCall $Ctx)
    return , $plan.ToArray()
}

# ---------------------------------------------------------------------------------------------------------------
# Running a call and judging answers
# ---------------------------------------------------------------------------------------------------------------

function Invoke-McProcess {
    param([string]$Script, [string[]]$ArgumentList = @(), [string]$WorkingDirectory, [int]$TimeoutSec = 1800)
    $start = [System.Diagnostics.ProcessStartInfo]::new((Get-Process -Id $PID).Path)
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in (@('-NoProfile', '-NonInteractive', '-File', $Script) + @($ArgumentList))) { $start.ArgumentList.Add($argument) }
    if ($WorkingDirectory -and (Test-Path -LiteralPath $WorkingDirectory -PathType Container)) { $start.WorkingDirectory = $WorkingDirectory }
    $process = [System.Diagnostics.Process]::Start($start)
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    $timedOut = -not $process.WaitForExit($TimeoutSec * 1000)
    if ($timedOut) { try { $process.Kill($true) } catch { $null = $_ } }
    $process.WaitForExit()
    $text = $stdout.Result + $stderr.Result
    $result = @{ ExitCode = $(if ($timedOut) { -1 } else { $process.ExitCode }); TimedOut = $timedOut; Text = $text; Json = (ConvertFrom-McMixedJson $text) }
    $process.Dispose()
    return $result
}

# ---------------------------------------------------------------------------------------------------------------
# HTTP transport: the same calls as cma-agent.ps1 'do' and cma-native-plan.ps1 'commands', made in this process.
# Every cma-agent/cma-native-plan process re-resolves the Prism instance and bridge before one HTTP call (about 0.9 s);
# here the bridge URL is resolved once (cma-instance-bridge.ps1, CMA's own logic) and the token file is re-read per
# request because it rotates when the client restarts. Results have the shape Invoke-McProcess returns
# (ExitCode, TimedOut, Text, Json), so every caller and parse function is unchanged. Launch, install and quit calls
# (cma-instance.ps1, cma-fast-session.ps1) always run as processes; running one forgets the resolved bridge.
# ---------------------------------------------------------------------------------------------------------------

$script:McTransport = 'process'
$script:McBridge = $null            # resolved @{ BaseUrl; TokenFile } for the current client
$script:McBridgeOverride = $null    # tests: a fixed @{ BaseUrl; TokenFile }
$script:McPostTimes = [System.Collections.Generic.Queue[DateTimeOffset]]::new()
$script:McPostBudgetPerMinute = 200 # the bridge allows 240 POSTs per fixed 60 s window
$script:McRateLimitDelaySeconds = 5 # wait after an HTTP 429 that carries no Retry-After header
$script:McPollScheduleMs = @(25, 25, 50, 75, 100, 150) # CMA's adaptive result polling: 25 ms growing to 150 ms
$script:McActionWallSeconds = 180   # cma-agent.ps1 do default (-WallTimeoutSeconds)
$script:McActionTimeoutTicks = 1200 # cma-agent.ps1 do default (-TimeoutTicks)
$script:McChunkTimeoutSeconds = 600 # cma-native-plan.ps1 commands default (-ChunkTimeoutSeconds)
$script:McMaxChunkStepBytes = 60000 # the bridge accepts a 64 KiB body

function Set-McTransport {
    param([ValidateSet('http', 'process')][string]$Transport, $Bridge = $null)
    $script:McTransport = $Transport
    $script:McBridge = $null
    $script:McBridgeOverride = $Bridge
}

# 'action' for cma-agent.ps1 do, 'commands' for cma-native-plan.ps1 commands, $null for anything else (stays a process).
function Get-McHttpCallKind {
    param($Call)
    $leaf = [IO.Path]::GetFileName([string]$Call.Script)
    $first = if (@($Call.Args).Count -gt 0) { [string]$Call.Args[0] } else { '' }
    if ($leaf -eq 'cma-agent.ps1' -and $first -eq 'do') { return 'action' }
    if ($leaf -eq 'cma-native-plan.ps1' -and $first -eq 'commands') { return 'commands' }
    return $null
}

function Get-McCallArg {
    param($Call, [string]$Name, [string]$Default = '')
    $items = @($Call.Args)
    for ($i = 0; $i -lt $items.Count - 1; $i++) { if ([string]$items[$i] -eq $Name) { return [string]$items[$i + 1] } }
    return $Default
}

function Resolve-McBridge {
    param($Ctx, [switch]$Refresh)
    if ($script:McBridgeOverride) { return $script:McBridgeOverride }
    if ($script:McBridge -and -not $Refresh) { return $script:McBridge }
    $bridgeScript = Get-McCmaScript $Ctx 'cma-instance-bridge.ps1'
    if (-not (Test-Path -LiteralPath $bridgeScript -PathType Leaf)) { throw "CMA script not found: $bridgeScript (the HTTP transport needs it; use -Transport process)" }
    # Dot-sourced inside this function so its strict mode and helper functions stay out of the caller's scope.
    . $bridgeScript
    $found = Resolve-CmaInstanceBridge -InstanceName $Ctx.Instance -PrismRoot ''
    $script:McBridge = @{ BaseUrl = [string]$found.BaseUrl; TokenFile = [string]$found.TokenFile }
    return $script:McBridge
}

function Read-McBridgeToken {
    param([string]$TokenFile)
    if ([string]::IsNullOrWhiteSpace($TokenFile) -or -not (Test-Path -LiteralPath $TokenFile -PathType Leaf)) { throw "CMA bridge token file not found: $TokenFile" }
    $token = (Get-Content -LiteralPath $TokenFile -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') { throw "Malformed CMA bridge token file: $TokenFile" }
    return $token
}

function Wait-McPostBudget {
    while ($true) {
        $now = [DateTimeOffset]::UtcNow
        while ($script:McPostTimes.Count -gt 0 -and ($now - $script:McPostTimes.Peek()).TotalSeconds -ge 60) { [void]$script:McPostTimes.Dequeue() }
        if ($script:McPostTimes.Count -lt $script:McPostBudgetPerMinute) { break }
        $sleep = 60 - ($now - $script:McPostTimes.Peek()).TotalSeconds
        Start-Sleep -Milliseconds ([int][Math]::Max(50, $sleep * 1000))
    }
    $script:McPostTimes.Enqueue([DateTimeOffset]::UtcNow)
}

# One request. Retries an HTTP 429 until the window passes, and a connection failure once after resolving the bridge
# again (the client may have restarted on another port). A failure throws with Data['status'] set (0 = no HTTP answer).
function Invoke-McBridgeRequest {
    param($Ctx, [string]$Method, [string]$Path, [string]$Body = '', [int]$RateLimitWindowSeconds = 75, [string]$ErrorPrefix = 'CMA bridge request failed', [int]$TimeoutSec = 15)
    $refreshed = $false
    $rateLimitDeadline = [DateTimeOffset]::UtcNow.AddSeconds($RateLimitWindowSeconds)
    $counted = $false
    while ($true) {
        $bridge = Resolve-McBridge $Ctx
        $parameters = @{
            Uri = $bridge.BaseUrl.TrimEnd('/') + $Path; Method = $Method
            Headers = @{ Authorization = "Bearer $(Read-McBridgeToken $bridge.TokenFile)"; Accept = 'application/json' }
            TimeoutSec = [Math]::Max(1, $TimeoutSec)
        }
        if ($Method -eq 'POST') {
            $parameters.ContentType = 'application/json; charset=utf-8'
            $parameters.Body = $Body
            if (-not $counted) { Wait-McPostBudget; $counted = $true }
        }
        try {
            return Invoke-RestMethod @parameters
        } catch {
            $response = $_.Exception.PSObject.Properties['Response']
            $status = if ($null -ne $response -and $null -ne $response.Value) { [int]$response.Value.StatusCode } else { 0 }
            if ($status -eq 429 -and [DateTimeOffset]::UtcNow -lt $rateLimitDeadline) {
                $delay = $script:McRateLimitDelaySeconds
                try {
                    $retryAfter = $response.Value.Headers.RetryAfter
                    if ($null -ne $retryAfter -and $null -ne $retryAfter.Delta) { $delay = [Math]::Min(60, [Math]::Max(1, $retryAfter.Delta.TotalSeconds)) }
                } catch { $null = $_ }
                Start-Sleep -Milliseconds ([int]($delay * 1000))
                continue
            }
            $isTimeout = ($_.Exception -is [System.Threading.Tasks.TaskCanceledException]) -or ($_.Exception -is [TimeoutException]) -or (($status -eq 0) -and ($_.Exception.Message -match '(?i)(timed?\s*out|HttpClient\.Timeout)'))
            if ($status -eq 0 -and -not $isTimeout -and -not $refreshed -and -not $script:McBridgeOverride) {
                $refreshed = $true
                $script:McBridge = $null
                try { $null = Resolve-McBridge $Ctx -Refresh; continue } catch { $null = $_ }
            }
            $detail = if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $_.ErrorDetails.Message } else { $_.Exception.Message }
            $failure = [System.Exception]::new("${ErrorPrefix}: $detail")
            $failure.Data['status'] = $status
            $failure.Data['timedOut'] = [bool]$isTimeout
            throw $failure
        }
    }
}

function New-McHttpResult {
    param([int]$ExitCode, [string]$Text, [bool]$TimedOut = $false)
    return @{ ExitCode = $ExitCode; TimedOut = $TimedOut; Text = $Text; Json = (ConvertFrom-McMixedJson $Text) }
}

# cma-agent.ps1 do -> cma-cli.ps1 invoke -Compact: submit, poll until terminal, print requestId/action/status/message/data.
function Invoke-McHttpAction {
    param($Ctx, $Call, [int]$TimeoutSec = 600)
    $action = Get-McCallArg $Call '-Action'
    try {
        if ([string]::IsNullOrWhiteSpace($action)) { throw 'The do operation requires -Action.' }
        try { $arguments = (Get-McCallArg $Call '-ArgumentsJson' '{}') | ConvertFrom-Json } catch { throw '-ArgumentsJson must contain one valid JSON object.' }
        if ($null -eq $arguments -or $arguments -is [Array] -or $arguments -is [ValueType] -or $arguments -is [string]) { throw '-ArgumentsJson must contain one JSON object.' }
        $requestId = [Guid]::NewGuid().ToString()
        $body = [ordered]@{ protocolVersion = 1; requestId = $requestId; action = $action; arguments = $arguments; timeoutTicks = $script:McActionTimeoutTicks } |
            ConvertTo-Json -Depth 30 -Compress
        $started = [DateTimeOffset]::UtcNow
        $wallDeadline = $started.AddSeconds($script:McActionWallSeconds)
        $callerDeadline = $started.AddSeconds([Math]::Max(1, $TimeoutSec))
        $effectiveDeadline = if ($callerDeadline -lt $wallDeadline) { $callerDeadline } else { $wallDeadline }
        $submitTimeout = [Math]::Max(1, [Math]::Min(15, [int][Math]::Ceiling(($effectiveDeadline - [DateTimeOffset]::UtcNow).TotalSeconds)))
        $null = Invoke-McBridgeRequest -Ctx $Ctx -Method POST -Path '/v1/actions' -Body $body -TimeoutSec $submitTimeout
        $final = $null
        $poll = 0
        while ($true) {
            $rem = [Math]::Max(1, [int][Math]::Ceiling(($effectiveDeadline - [DateTimeOffset]::UtcNow).TotalSeconds))
            $response = Invoke-McBridgeRequest -Ctx $Ctx -Method GET -Path "/v1/requests/${requestId}?waitMillis=0" -TimeoutSec ([Math]::Min(15, $rem))
            $result = $response.PSObject.Properties['result']
            if ($null -ne $result -and $null -ne $result.Value -and [string]$result.Value.status -notin @('QUEUED', 'RUNNING')) { $final = $result.Value; break }
            $now = [DateTimeOffset]::UtcNow
            if ($now -ge $callerDeadline -or $now -ge $wallDeadline) { break }
            Start-Sleep -Milliseconds $script:McPollScheduleMs[[Math]::Min($poll, $script:McPollScheduleMs.Count - 1)]
            $poll++
        }
        if ($null -eq $final) {
            try { $null = Invoke-McBridgeRequest -Ctx $Ctx -Method POST -Path "/v1/requests/$requestId/cancel" -Body '{}' -TimeoutSec 3 -RateLimitWindowSeconds 3 } catch { $null = $_ }
            if ([DateTimeOffset]::UtcNow -ge $wallDeadline) { throw "CMA action $action exceeded its $($script:McActionWallSeconds) second wall-clock timeout." }
            return (New-McHttpResult -ExitCode -1 -Text "" -TimedOut $true)
        }
        $text = [ordered]@{ requestId = $requestId; action = $action; status = $final.status; message = $final.message; data = $final.data } | ConvertTo-Json -Depth 30
        return (New-McHttpResult 0 $text)
    } catch {
        $isTimedOut = ($_.Exception.Data -and $_.Exception.Data.Contains('timedOut') -and [bool]$_.Exception.Data['timedOut']) -or ($_.Exception -is [System.Threading.Tasks.TaskCanceledException]) -or ($_.Exception -is [TimeoutException])
        if ($isTimedOut) {
            return (New-McHttpResult -ExitCode -1 -Text $_.Exception.Message -TimedOut $true)
        }
        return (New-McHttpResult 1 $_.Exception.Message)
    }
}

# ---- commands over POST /v1/plans (mirrors cma-native-plan.ps1 commands) --------------------------------------------

function Read-McPlanCommandFile {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { throw 'The commands operation requires -File <commands.txt>.' }
    $resolved = (Resolve-Path -LiteralPath $Path -ErrorAction Stop).Path
    $entries = [System.Collections.Generic.List[object]]::new()
    $lineNumber = 0
    foreach ($raw in [System.IO.File]::ReadAllLines($resolved, [System.Text.UTF8Encoding]::new($false))) {
        $lineNumber++
        $text = $raw.Trim().TrimStart([char]0xFEFF)
        if ($text -eq '' -or $text.StartsWith('#')) { continue }
        $entries.Add([pscustomobject]@{ line = $lineNumber; command = $text })
    }
    if ($entries.Count -eq 0) { throw "No commands in $resolved (blank lines and # comments are skipped)." }
    return , $entries.ToArray()
}

function New-McPlanChunks {
    param([object[]]$Entries, [int]$Count, [int]$Ticks, [string]$FailureMode)
    $chunks = [System.Collections.Generic.List[object]]::new()
    $steps = [System.Collections.Generic.List[object]]::new()
    $lines = [System.Collections.Generic.List[object]]::new()
    $bytes = 0
    foreach ($entry in $Entries) {
        $step = [ordered]@{ id = "L$($entry.line)"; action = 'command'; arguments = [ordered]@{ command = $entry.command; feedbackTicks = $Ticks }; onFailure = $FailureMode }
        $size = [System.Text.Encoding]::UTF8.GetByteCount(($step | ConvertTo-Json -Depth 5 -Compress)) + 1
        if ($size -gt $script:McMaxChunkStepBytes) { throw "Line $($entry.line) is too long for one plan step ($size bytes)." }
        if ($steps.Count -gt 0 -and ($steps.Count -ge $Count -or $bytes + $size -gt $script:McMaxChunkStepBytes)) {
            $chunks.Add([pscustomobject]@{ steps = $steps.ToArray(); entries = $lines.ToArray() })
            $steps = [System.Collections.Generic.List[object]]::new()
            $lines = [System.Collections.Generic.List[object]]::new()
            $bytes = 0
        }
        $steps.Add($step); $lines.Add($entry); $bytes += $size
    }
    if ($steps.Count -gt 0) { $chunks.Add([pscustomobject]@{ steps = $steps.ToArray(); entries = $lines.ToArray() }) }
    return , $chunks.ToArray()
}

function Get-McPlanStepOutcome {
    param($Ctx, [string]$Id, [int]$TimeoutSec = 15)
    $failed = [System.Collections.Generic.List[object]]::new()
    $succeeded = 0
    $complete = $true
    $after = 0L
    while ($true) {
        $batch = Invoke-McBridgeRequest -Ctx $Ctx -Method GET -Path "/v1/plans/$Id/events?after=$after&limit=512&waitMillis=0" -RateLimitWindowSeconds 180 -ErrorPrefix 'CMA native plan request failed' -TimeoutSec ([Math]::Max(1, [Math]::Min(15, $TimeoutSec)))
        if ([bool]$batch.truncated) { $complete = $false }
        $events = @($batch.events)
        foreach ($planEvent in $events) {
            switch ([string]$planEvent.type) {
                'step.succeeded' { $succeeded++ }
                { $_ -in 'step.failed', 'step.stalled' } { $failed.Add([pscustomobject]@{ stepId = [string]$planEvent.data.stepId; reason = [string]$planEvent.data.reason }) }
            }
            $after = [long]$planEvent.sequence
        }
        if ($events.Count -lt 512 -or $after -ge [long]$batch.latestSequence) { break }
    }
    return [pscustomobject]@{ failed = $failed.ToArray(); succeeded = $succeeded; complete = $complete }
}

function Invoke-McPlanChunk {
    param($Ctx, $Batch, [int]$Index, [int]$Total, [string]$Name, [int]$WaitMillis, [DateTimeOffset]$OverallDeadline = [DateTimeOffset]::UtcNow.AddSeconds($script:McChunkTimeoutSeconds))
    $result = [ordered]@{
        chunk = $Index; of = $Total; firstLine = $Batch.entries[0].line; lastLine = $Batch.entries[$Batch.entries.Count - 1].line
        steps = $Batch.steps.Count; ok = 0; failed = 0; status = 'NOT_RUN'; planId = ''; message = ''; outcomeComplete = $true; failures = @()
    }
    $id = [Guid]::NewGuid().ToString()
    $result.planId = $id
    $plan = [ordered]@{ schemaVersion = 1; name = "$Name-$Index"; defaults = [ordered]@{ timeoutTicks = 200; maxAttempts = 1 }; steps = @($Batch.steps) }
    $body = [ordered]@{ protocolVersion = 1; planId = $id; plan = $plan } | ConvertTo-Json -Depth 10 -Compress
    $prefix = 'CMA native plan request failed'
    $chunkStarted = [DateTimeOffset]::UtcNow
    $chunkDeadline = $chunkStarted.AddSeconds($script:McChunkTimeoutSeconds)
    $overallBinds = $OverallDeadline -lt $chunkDeadline
    $deadline = if ($overallBinds) { $OverallDeadline } else { $chunkDeadline }
    $bindingLabel = if ($overallBinds) { 'overall batch' } else { 'chunk' }
    $bindingSec = if ($overallBinds) { [Math]::Max(1, [int][Math]::Ceiling(($OverallDeadline - $chunkStarted).TotalSeconds)) } else { $script:McChunkTimeoutSeconds }
    try {
        $submitTimeout = [Math]::Max(1, [Math]::Min(15, [int][Math]::Ceiling(($deadline - [DateTimeOffset]::UtcNow).TotalSeconds)))
        $null = Invoke-McBridgeRequest -Ctx $Ctx -Method POST -Path '/v1/plans' -Body $body -RateLimitWindowSeconds 180 -ErrorPrefix $prefix -TimeoutSec $submitTimeout
        $snapshot = $null
        while ([DateTimeOffset]::UtcNow -lt $deadline) {
            $remainingMs = ($deadline - [DateTimeOffset]::UtcNow).TotalMilliseconds
            if ($remainingMs -le 0) { break }
            $effectiveWait = [Math]::Min($WaitMillis, [Math]::Max(250, [int]($remainingMs - 500)))
            $remSec = [Math]::Max(1, [int][Math]::Ceiling($remainingMs / 1000.0))
            $pollTimeout = [Math]::Max(1, [Math]::Min($remSec, [int][Math]::Ceiling($effectiveWait / 1000.0) + 5))
            $current = Invoke-McBridgeRequest -Ctx $Ctx -Method GET -Path "/v1/plans/${id}?waitMillis=$effectiveWait" -RateLimitWindowSeconds 180 -ErrorPrefix $prefix -TimeoutSec $pollTimeout
            if ([string]$current.plan.status -in @('SUCCEEDED', 'FAILED', 'CANCELLED', 'NEEDS_ATTENTION')) { $snapshot = $current; break }
        }
        if ($null -eq $snapshot) {
            try { $null = Invoke-McBridgeRequest -Ctx $Ctx -Method POST -Path "/v1/plans/$id/cancel" -Body '{}' -RateLimitWindowSeconds 3 -ErrorPrefix $prefix -TimeoutSec 3 } catch { $null = $_ }
            $result.status = 'TIMED_OUT'
            $result.message = "Chunk did not finish within $bindingSec s ($bindingLabel timeout); cancel requested."
            $result.failed = $Batch.steps.Count
            return $result
        }
        $result.status = [string]$snapshot.plan.status
        $result.message = [string]$snapshot.plan.message
        $outcomeTimeout = [Math]::Max(1, [Math]::Min(15, [int][Math]::Ceiling(($deadline - [DateTimeOffset]::UtcNow).TotalSeconds)))
        $outcome = Get-McPlanStepOutcome -Ctx $Ctx -Id $id -TimeoutSec $outcomeTimeout
        $byLine = @{}
        foreach ($entry in $Batch.entries) { $byLine["L$($entry.line)"] = $entry }
        $failures = [System.Collections.Generic.List[object]]::new()
        foreach ($failure in $outcome.failed) {
            $entry = $byLine[$failure.stepId]
            $failures.Add([ordered]@{ line = $(if ($null -ne $entry) { $entry.line } else { 0 }); command = $(if ($null -ne $entry) { $entry.command } else { '' }); reason = $failure.reason })
        }
        $result.failures = $failures.ToArray()
        $result.failed = $result.failures.Count
        $result.ok = [Math]::Max(0, $Batch.steps.Count - $result.failed)
        $result.outcomeComplete = $outcome.complete
        if ($result.status -ne 'SUCCEEDED' -and $result.failed -eq 0) {
            $result.failed = $Batch.steps.Count - $outcome.succeeded
            $result.ok = $outcome.succeeded
        }
    } catch {
        $isTimedOut = ($_.Exception.Data -and $_.Exception.Data.Contains('timedOut') -and [bool]$_.Exception.Data['timedOut']) -or ($_.Exception -is [System.Threading.Tasks.TaskCanceledException]) -or ($_.Exception -is [TimeoutException])
        if ($isTimedOut) {
            if ($id) {
                try { $null = Invoke-McBridgeRequest -Ctx $Ctx -Method POST -Path "/v1/plans/$id/cancel" -Body '{}' -RateLimitWindowSeconds 3 -ErrorPrefix $prefix -TimeoutSec 3 } catch { $null = $_ }
            }
            $result.status = 'TIMED_OUT'
            $result.message = "Chunk did not finish within $bindingSec s ($bindingLabel timeout); cancel requested."
            $result.failed = $Batch.steps.Count
            $result.ok = 0
            return $result
        }
        $result.status = 'REQUEST_FAILED'
        $result.message = $_.Exception.Message
        $result.failed = $Batch.steps.Count
        $result.ok = 0
        $result['httpStatus'] = if ($_.Exception.Data.Contains('status')) { [int]$_.Exception.Data['status'] } else { 0 }
    }
    return $result
}

# cma-native-plan.ps1 commands -Json: exit 0 all ok, 1 a step failed or a chunk did not run, 2 bad input or no bridge.
function Invoke-McHttpCommands {
    param($Ctx, $Call, [int]$TimeoutSec = 900)
    $file = Get-McCallArg $Call '-File'
    $chunkSize = [int](Get-McCallArg $Call '-Chunk' '150')
    $ticks = [int](Get-McCallArg $Call '-FeedbackTicks' '3')
    $onFailure = Get-McCallArg $Call '-OnFailure' 'continue'
    $prefix = 'CMA native plan request failed'
    $startedCommands = [DateTimeOffset]::UtcNow
    try {
        $entries = Read-McPlanCommandFile -Path $file
        $chunks = New-McPlanChunks -Entries $entries -Count $chunkSize -Ticks $ticks -FailureMode $onFailure
        $scaledTimeoutSec = [Math]::Max($TimeoutSec, $chunks.Count * $script:McChunkTimeoutSeconds)
        $overallDeadline = $startedCommands.AddSeconds([Math]::Max(1, $scaledTimeoutSec))
        $statusTimeout = [Math]::Max(1, [Math]::Min(15, [int][Math]::Ceiling(($overallDeadline - [DateTimeOffset]::UtcNow).TotalSeconds)))
        $bridgeStatus = Invoke-McBridgeRequest -Ctx $Ctx -Method GET -Path '/v1/status' -ErrorPrefix $prefix -TimeoutSec $statusTimeout
        $bridgeWait = 25000
        if ($bridgeStatus.PSObject.Properties['maxEventWaitMillis']) { $bridgeWait = [int]$bridgeStatus.maxEventWaitMillis }
        $waitMillis = [Math]::Min(25000, $bridgeWait)
    } catch {
        return (New-McHttpResult 2 $_.Exception.Message)
    }
    $summaries = [System.Collections.Generic.List[object]]::new()
    $halt = $false
    $haltMessage = 'Skipped after an earlier failure.'
    for ($index = 0; $index -lt $chunks.Count; $index++) {
        $chunkData = $chunks[$index]
        if ($halt) {
            $summaries.Add([ordered]@{
                chunk = $index + 1; of = $chunks.Count
                firstLine = $chunkData.entries[0].line; lastLine = $chunkData.entries[$chunkData.entries.Count - 1].line
                steps = $chunkData.steps.Count; ok = 0; failed = 0; status = 'NOT_RUN'; planId = ''
                message = $haltMessage; outcomeComplete = $true; failures = @()
            })
            continue
        }
        $summary = Invoke-McPlanChunk -Ctx $Ctx -Batch $chunkData -Index ($index + 1) -Total $chunks.Count -Name 'cma-commands' -WaitMillis $waitMillis -OverallDeadline $overallDeadline
        $summaries.Add($summary)
        $clientLostInChunk = $false
        if ($Ctx.ExpectInWorld -ne $false -and (-not $Ctx.Options -or $Ctx.Options.failFastOnDisconnect -ne $false)) {
            foreach ($f in @($summary.failures)) {
                if (Test-McClientLostText ([string]$f.reason)) { $clientLostInChunk = $true; break }
            }
        }
        $crashFoundInChunk = $false
        $failOnCrash = (-not $Ctx.Log) -or ($Ctx.Log.failOnCrash -ne $false)
        if ($failOnCrash -and $Ctx.GameDir -and $null -ne $Ctx.CrashSnapshot) {
            $newCrashesInChunk = @(Find-McNewCrashReports -GameDir $Ctx.GameDir -Baseline $Ctx.CrashSnapshot)
            if ($newCrashesInChunk.Count -gt 0) { $crashFoundInChunk = $true }
        }
        $chunkBroken = $summary.status -in @('REQUEST_FAILED', 'TIMED_OUT', 'CANCELLED', 'NEEDS_ATTENTION')
        if ($chunkBroken -or $clientLostInChunk -or $crashFoundInChunk -or ($summary.failed -gt 0 -and $onFailure -eq 'stop')) {
            $halt = $true
            if ($clientLostInChunk -or $crashFoundInChunk) {
                $haltMessage = 'Aborted remaining command chunks after client disconnect/crash.'
            }
        }
    }
    $okSteps = 0; $failedSteps = 0
    foreach ($entry in $summaries) { $okSteps += [int]$entry.ok; $failedSteps += [int]$entry.failed }
    $notRun = @($summaries | Where-Object { $_.status -eq 'NOT_RUN' }).Count
    $exit = if ($failedSteps -gt 0 -or $notRun -gt 0) { 1 } else { 0 }
    $text = [ordered]@{
        ok = ($exit -eq 0); exitCode = $exit; file = $file; commands = $entries.Count
        chunks = @($summaries); okSteps = $okSteps; failedSteps = $failedSteps; chunksNotRun = $notRun
    } | ConvertTo-Json -Depth 8
    return (New-McHttpResult $exit $text)
}

# The one entry point for a CMA call: HTTP for the bridge actions and command batches, a process for everything else.
function Invoke-McTransportCall {
    param($Ctx, $Call, [int]$TimeoutSec = 600)
    if ($script:McTransport -eq 'http') {
        $kind = Get-McHttpCallKind $Call
        if ($kind -eq 'action') { return Invoke-McHttpAction -Ctx $Ctx -Call $Call -TimeoutSec $TimeoutSec }
        if ($kind -eq 'commands') { return Invoke-McHttpCommands -Ctx $Ctx -Call $Call -TimeoutSec $TimeoutSec }
        # A launch, install or quit changes the client (and its bridge address and token): resolve again afterwards.
        $script:McBridge = $null
    }
    return Invoke-McProcess -Script $Call.Script -ArgumentList $Call.Args -WorkingDirectory $Ctx.CmaRepo -TimeoutSec $TimeoutSec
}

function Get-McFeedbackText {
    param($Json)
    if ($null -eq $Json -or $null -eq $Json['data']) { return '' }
    $feedback = $Json['data']['feedback']
    if ($null -eq $feedback) { return '' }
    # Some CMA editions return feedback entries as objects ({text, ...}) rather than strings.
    $parts = foreach ($entry in @($feedback)) {
        if ($entry -is [System.Collections.IDictionary]) {
            $text = @('text', 'message', 'feedback') | Where-Object { $entry.Contains($_) } | ForEach-Object { [string]$entry[$_] } | Select-Object -First 1
            if ($null -ne $text) { $text } else { ConvertTo-Json -InputObject $entry -Compress -Depth 4 }
        } else { [string]$entry }
    }
    return (@($parts) -join ' ')
}

function Limit-McText {
    param([string]$Text, [int]$Length = 240)
    if ($null -eq $Text) { return '' }
    $flat = ($Text -replace '\s+', ' ').Trim()
    if ($flat.Length -le $Length) { return $flat }
    return $flat.Substring(0, $Length) + '...'
}

# Benign idempotent vanilla command no-op rejections and silent unchanged-state commands.
# Never returns $true for syntax/argument/chunk/permission/disconnect errors.
function Test-McBenignCommandNoOp {
    param([string]$Command, [string]$Reason)
    if ([string]::IsNullOrWhiteSpace($Reason)) { return $false }
    $cmd = ([string]$Command).Trim().TrimStart('/').Trim()
    $reasonText = ([string]$Reason).Trim()

    # Explicit negative guard: real errors are NEVER benign.
    if ($reasonText -match '(?i)(Unknown or incomplete command|Incorrect argument|<--\[HERE\]|Invalid |Expected |not loaded|outside of the world|out of this world|Too many blocks|permission|No client player is loaded|No client world is loaded|No playable|Player disconnected before paced command could be sent)') {
        return $false
    }

    # Normalize optional status=... routing=... wrapper and vanilla Brigadier / Edition prefix.
    $core = $reasonText
    if ($core -match '\|') {
        $parts = $core -split '\|', 2
        if ($parts.Count -eq 2 -and $parts[0] -match '^status=\S+(?:\s+routing=\S+)?\s*$') { $core = $parts[1].Trim() }
    }
    if ($core -match '(?i)^(?:Minecraft rejected the command|Command rejected):\s*(.+)$') {
        $core = $Matches[1].Trim()
    }

    # Category A: anchored vanilla idempotent no-op rejections.
    if ($core -match '(?i)^(No blocks were filled\.?|Could not set the block\.?|No blocks were cloned\.?|Nothing changed\b|The difficulty did not change\b|Target has no effects to remove\.?|Unable to clear effects\b|Target doesn''t have the requested effect\.?|No items were found on player\b|Target either already has the tag or has too many tags\.?|Target does not have this tag\.?|The game mode .* is already\b|Nothing changed, the trigger\b|Chunk .* is not marked for force loading\b|No chunks were marked for force loading\b)') {
        return $true
    }
    if ($core -match '(?i)^(No entity was found\.?|No player was found\.?)$') {
        return ($cmd -match '(?i)^(kill|clear|effect\s+clear|tag\s+(?:@\w(?:\[[^\]]*\])?|\S+)\s+remove|team\s+leave)\b')
    }

    # Category B: silent unchanged-state / no-feedback commands only.
    if ($reasonText -match '(?i)(did not acknowledge it|produced no feedback within \d+ ticks)') {
        return ($cmd -match '(?i)^(gamemode|defaultgamemode|playsound|stopsound|particle|title|tellraw)\b')
    }

    return $false
}

function Test-McClientLostText {
    param([string]$Text)
    if ([string]::IsNullOrWhiteSpace($Text)) { return $false }
    return ($Text -match '(?i)(No client player is loaded|No client world is loaded|No playable world is loaded|No playable client world is loaded|Player disconnected before paced command could be sent)')
}

function Test-McBridgeAlive {
    param($Ctx, [int]$TimeoutSec = 2)
    try {
        $null = Invoke-McBridgeRequest -Ctx $Ctx -Method GET -Path '/v1/health' -TimeoutSec $TimeoutSec -RateLimitWindowSeconds 2
        return $true
    } catch {
        $status = if ($_.Exception.Data -and $_.Exception.Data.Contains('status')) { [int]$_.Exception.Data['status'] } else { 0 }
        # Any HTTP answer (even 404 on older stubs) confirms the loopback listener is alive.
        return ($status -gt 0)
    }
}

function Test-McBridgeLostResult {
    param($Ctx, $Result, [int]$ProbeTimeoutSec = 2)
    if ($null -eq $Result -or $Result.ExitCode -eq 0) { return $false }
    if ($script:McTransport -eq 'http') {
        $text = [string]$Result.Text
        $looksLost = ($Result.TimedOut -eq $true) -or ($text -match '(?i)CMA (?:bridge|native plan) request failed.*(?:refused|reset|actively refused|No connection|timed?\s*out|unable to connect|aborted|closed|socket|canceled|cancelled|timeout|ended prematurely|sending the request|broken pipe|\bEOF\b)')
        if (-not $looksLost) { return $false }
        return (-not (Test-McBridgeAlive -Ctx $Ctx -TimeoutSec $ProbeTimeoutSec))
    }
    if ($Result.ExitCode -eq 2 -and [string]$Result.Text -match '(?i)(bridge|unreachable|connection refused|no active|not running|no bridge)') {
        return $true
    }
    return $false
}

# A command check passes when the bridge ran it successfully, did not reject it, and the feedback holds no failure.
function Test-McCommandResponse {
    param($Json, [string]$Raw = '')
    if ($null -eq $Json) { return @{ Ok = $false; Detail = "no JSON answer: $(Limit-McText $Raw 160)" } }
    $routing = if ($Json['data']) { [string]$Json['data']['routing'] } else { '' }
    $feedback = Get-McFeedbackText $Json
    $ok = ($Json['status'] -eq 'SUCCEEDED') -and ($routing -ne 'rejected') -and ($feedback -notmatch 'failed')
    $detail = "status=$($Json['status'])"
    if ($routing) { $detail += " routing=$routing" }
    if ($feedback) { $detail += " | $(Limit-McText $feedback 200)" }
    return @{ Ok = $ok; Detail = $detail }
}

function Test-McDataResponse {
    param($Json, $Op, [string]$Raw = '')
    $base = Test-McCommandResponse -Json $Json -Raw $Raw
    if (-not $base.Ok) { return $base }
    $feedback = Get-McFeedbackText $Json
    $missing = [System.Collections.Generic.List[string]]::new()
    foreach ($needle in @($Op.expectContains)) { if (-not $feedback.Contains($needle, [StringComparison]::Ordinal)) { $missing.Add("missing '$needle'") } }
    foreach ($needle in @($Op.expectNotContains)) { if ($feedback.Contains($needle, [StringComparison]::Ordinal)) { $missing.Add("unexpected '$needle'") } }
    foreach ($pattern in @($Op.expectMatches)) { if (-not [regex]::IsMatch($feedback, $pattern)) { $missing.Add("no match for /$pattern/") } }
    if ($missing.Count -gt 0) { return @{ Ok = $false; Detail = "$($missing -join '; ') | $(Limit-McText $feedback 200)" } }
    return @{ Ok = $true; Detail = Limit-McText $feedback 200 }
}

# ---------------------------------------------------------------------------------------------------------------
# Action response expectations (action step 'expect')
# ---------------------------------------------------------------------------------------------------------------

function Test-McPathSyntax {
    param([string]$Path)
    if ([string]::IsNullOrWhiteSpace($Path)) { return $false }
    foreach ($segment in $Path.Split('.')) {
        if ($segment -notmatch '^[^.\[\]]+(\[(\d+|\*)\])*$') { return $false }
    }
    return $true
}

# Walks a path such as data.widgets[0].text or data.sounds[*].id through parsed JSON (hashtables and arrays).
# Returns @{ Values = <list>; Wildcard = <bool> }. Without a wildcard Values holds 0 or 1 value (0 = path not found);
# with a wildcard it holds every value found, and a branch that lacks the key is skipped.
function Resolve-McResponsePath {
    param($Json, [string]$Path)
    if (-not (Test-McPathSyntax $Path)) { throw "invalid path '$Path'" }
    $current = [System.Collections.Generic.List[object]]::new()
    $current.Add($Json)
    $wildcard = $false
    foreach ($segment in $Path.Split('.')) {
        $null = $segment -match '^([^\[]+)((?:\[(?:\d+|\*)\])*)$'
        $name = $Matches[1]; $indexes = [regex]::Matches($Matches[2], '\[(\d+|\*)\]') | ForEach-Object { $_.Groups[1].Value }
        $steps = @(@{ key = $name }) + @($indexes | ForEach-Object { @{ index = $_ } })
        foreach ($step in $steps) {
            $next = [System.Collections.Generic.List[object]]::new()
            foreach ($node in $current) {
                if ($step.Contains('key')) {
                    if ($node -is [System.Collections.IDictionary] -and $node.Contains($step.key)) { $next.Add($node[$step.key]) }
                }
                elseif ($node -is [System.Collections.IList] -and $node -isnot [string]) {
                    if ($step.index -eq '*') { $wildcard = $true; foreach ($item in $node) { $next.Add($item) } }
                    elseif ([int]$step.index -lt $node.Count) { $next.Add($node[[int]$step.index]) }
                }
            }
            $current = $next
        }
    }
    return @{ Values = $current; Wildcard = $wildcard }
}

function Format-McActual {
    param($Value, [int]$Length = 200)
    $quote = $false
    if ($null -eq $Value) { $text = 'null' }
    elseif ($Value -is [string]) { $text = $Value; $quote = $true }
    elseif ($Value -is [bool]) { $text = $Value.ToString().ToLowerInvariant() }
    elseif ($Value -is [System.Collections.IDictionary] -or $Value -is [System.Collections.IEnumerable]) { $text = ConvertTo-Json -InputObject $Value -Compress -Depth 8 }
    else { $text = [string]::Format([cultureinfo]::InvariantCulture, '{0}', $Value) }
    if ($text.Length -gt $Length) { $text = $text.Substring(0, $Length) + '...' }
    if ($quote) { return "'$text'" }
    return $text
}

function ConvertTo-McValueText {
    param($Value)
    if ($null -eq $Value) { return '' }
    if ($Value -is [string]) { return $Value }
    if ($Value -is [bool]) { return $Value.ToString().ToLowerInvariant() }
    if ($Value -is [System.Collections.IDictionary] -or $Value -is [System.Collections.IEnumerable]) { return (ConvertTo-Json -InputObject $Value -Compress -Depth 8) }
    return [string]::Format([cultureinfo]::InvariantCulture, '{0}', $Value)
}

function ConvertTo-McDouble {
    param($Value, [ref]$Number)
    if ($Value -is [bool] -or $null -eq $Value) { return $false }
    if ($Value -is [int] -or $Value -is [long] -or $Value -is [double] -or $Value -is [decimal] -or $Value -is [single]) { $Number.Value = [double]$Value; return $true }
    if ($Value -is [string]) { return [double]::TryParse($Value, [System.Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, $Number) }
    return $false
}

# One value against one operator. Returns $true or $false.
function Test-McValueOperator {
    param($Value, [string]$Operator, $Expected)
    switch ($Operator) {
        'equals' {
            $a = 0.0; $b = 0.0
            if ($Expected -isnot [bool] -and $Expected -isnot [string] -and (ConvertTo-McDouble $Value ([ref]$a)) -and (ConvertTo-McDouble $Expected ([ref]$b))) { return $a -eq $b }
            return [string]::Equals((ConvertTo-McValueText $Value), (ConvertTo-McValueText $Expected), [StringComparison]::Ordinal)
        }
        'contains' {
            if ($Value -is [System.Collections.IList] -and $Value -isnot [string]) {
                foreach ($item in $Value) { if ((ConvertTo-McValueText $item).Contains([string]$Expected, [StringComparison]::Ordinal)) { return $true } }
                return $false
            }
            return (ConvertTo-McValueText $Value).Contains([string]$Expected, [StringComparison]::Ordinal)
        }
        'matches' { return [regex]::IsMatch((ConvertTo-McValueText $Value), [string]$Expected) }
        'gte' { $n = 0.0; $e = 0.0; return (ConvertTo-McDouble $Value ([ref]$n)) -and (ConvertTo-McDouble $Expected ([ref]$e)) -and $n -ge $e }
        'lte' { $n = 0.0; $e = 0.0; return (ConvertTo-McDouble $Value ([ref]$n)) -and (ConvertTo-McDouble $Expected ([ref]$e)) -and $n -le $e }
    }
    throw "unknown operator '$Operator'"
}

# Evaluates one expectation (path + one operator) against the response JSON. Returns @{ Ok; Detail } (Detail is '' when Ok).
function Test-McExpectation {
    param($Json, $Expectation)
    $path = [string]$Expectation.path
    $operator = @($script:McExpectOperators | Where-Object { $Expectation.Contains($_) })[0]
    $expected = $Expectation[$operator]
    $resolved = Resolve-McResponsePath -Json $Json -Path $path
    $values = $resolved.Values
    $found = $values.Count -gt 0
    $shown = if ($resolved.Wildcard) { Format-McActual @($values) } elseif ($found) { Format-McActual $values[0] } else { 'missing' }
    switch ($operator) {
        'exists' {
            if ($found -eq [bool]$expected) { return @{ Ok = $true; Detail = '' } }
            return @{ Ok = $false; Detail = "$path exists=$($expected.ToString().ToLowerInvariant()) but was $(if ($found) { 'present: ' + $shown } else { 'missing' })" }
        }
        'count' {
            if (-not $found) { return @{ Ok = $false; Detail = "$path count: path not found" } }
            $length = -1
            if ($resolved.Wildcard) { $length = $values.Count }
            elseif ($values[0] -is [System.Collections.IList] -and $values[0] -isnot [string]) { $length = $values[0].Count }
            if ($length -lt 0) { return @{ Ok = $false; Detail = "$path count: not an array (was $shown)" } }
            $problems = @()
            foreach ($key in @($expected.Keys)) {
                $limit = [int]$expected[$key]
                $good = switch ($key) { 'gte' { $length -ge $limit } 'lte' { $length -le $limit } 'equals' { $length -eq $limit } }
                if (-not $good) { $problems += "$key $limit" }
            }
            if ($problems.Count -eq 0) { return @{ Ok = $true; Detail = '' } }
            return @{ Ok = $false; Detail = "$path count $($problems -join ', ') but length was $length" }
        }
    }
    if (-not $found) { return @{ Ok = $false; Detail = "$path $operator $(Format-McActual $expected 80): path not found" } }
    foreach ($value in $values) { if (Test-McValueOperator -Value $value -Operator $operator -Expected $expected) { return @{ Ok = $true; Detail = '' } } }
    $wanted = if ($operator -in 'gte', 'lte') { [string]$expected } else { Format-McActual $expected 80 }
    return @{ Ok = $false; Detail = "$path $operator $wanted but was $shown" }
}

# All expectations must hold. Returns @{ Ok; Failures = <list of text> }.
function Test-McExpectations {
    param($Json, $Expect)
    $failures = [System.Collections.Generic.List[string]]::new()
    foreach ($expectation in @($Expect)) {
        $outcome = Test-McExpectation -Json $Json -Expectation $expectation
        if (-not $outcome.Ok) { $failures.Add($outcome.Detail) }
    }
    return @{ Ok = ($failures.Count -eq 0); Failures = $failures }
}

# An action step passes when the bridge answered SUCCEEDED and every expectation holds.
function Test-McActionResponse {
    param($Json, $Op, [string]$Raw = '')
    if ($null -eq $Json) { return @{ Ok = $false; Detail = "no JSON answer: $(Limit-McText $Raw 160)" } }
    $status = "status=$($Json['status'])"
    if ($Json['message']) { $status += " $($Json['message'])" }
    if ($Json['status'] -ne 'SUCCEEDED') { return @{ Ok = $false; Detail = $status } }
    $outcome = Test-McExpectations -Json $Json -Expect $Op.expect
    if (-not $outcome.Ok) { return @{ Ok = $false; Detail = "$status | $($outcome.Failures -join '; ')" } }
    if ($Op['scriptExpect']) {
        $scripted = Invoke-McScriptExpect -Script $Op['scriptExpect'] -Json $Json
        return @{ Ok = $scripted.Ok; Detail = "$status | $($scripted.Detail)" }
    }
    return @{ Ok = $true; Detail = $status }
}

# ---------------------------------------------------------------------------------------------------------------
# Python helpers: scriptExpect and captureDiff
# ---------------------------------------------------------------------------------------------------------------

# Runs python with an argument list (never a joined string); stdin is optional. Returns @{ ExitCode; Out; Err; TimedOut }.
function Invoke-McPython {
    param([string[]]$Arguments, [string]$StdIn = $null, [int]$TimeoutSec = 60)
    $python = Find-McPython
    if (-not $python) { return @{ ExitCode = -1; Out = ''; Err = 'python was not found on PATH'; TimedOut = $false } }
    $start = [System.Diagnostics.ProcessStartInfo]::new($python)
    $start.UseShellExecute = $false
    $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true; $start.RedirectStandardInput = $true
    $utf8 = [Text.UTF8Encoding]::new($false)
    $start.StandardOutputEncoding = $utf8; $start.StandardErrorEncoding = $utf8; $start.StandardInputEncoding = $utf8
    $start.Environment['PYTHONIOENCODING'] = 'utf-8'; $start.Environment['PYTHONUTF8'] = '1'
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $process = [System.Diagnostics.Process]::Start($start)
    $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
    try { if ($null -ne $StdIn) { $process.StandardInput.Write($StdIn) } } catch { $null = $_ }
    try { $process.StandardInput.Close() } catch { $null = $_ }
    $timedOut = -not $process.WaitForExit($TimeoutSec * 1000)
    if ($timedOut) { try { $process.Kill($true) } catch { $null = $_ } }
    $process.WaitForExit()
    $result = @{ ExitCode = $(if ($timedOut) { -1 } else { $process.ExitCode }); Out = $out.Result; Err = $err.Result; TimedOut = $timedOut }
    $process.Dispose()
    return $result
}

# scriptExpect: pipes the response JSON to `python -B <file>`. Exit 0 is a pass; stdout is the detail.
function Invoke-McScriptExpect {
    param([string]$Script, $Json)
    $run = Invoke-McPython -Arguments @('-B', $Script) -StdIn (ConvertTo-Json -InputObject $Json -Compress -Depth 50) -TimeoutSec 60
    $name = [IO.Path]::GetFileName($Script)
    $text = Limit-McText $run.Out 300
    if ($run.TimedOut) { return @{ Ok = $false; Detail = "scriptExpect $name timed out after 60 s" } }
    if ($run.ExitCode -eq 0) { return @{ Ok = $true; Detail = "scriptExpect $name$(if ($text) { ': ' + $text })" } }
    $stderr = if ($run.Err) { Limit-McText $run.Err 300 } else { '' }
    return @{ Ok = $false; Detail = "scriptExpect $name exit $($run.ExitCode)$(if ($text) { ': ' + $text })$(if ($stderr) { ' | stderr: ' + $stderr })" }
}

# captureDiff: compares two image files with capture_diff.py (Pillow). Returns @{ Ok; Detail; Changed; Total; Fraction }.
function Invoke-McCaptureDiff {
    param([string]$PathA, [string]$PathB, $Region = $null, [int]$Threshold = 16)
    $arguments = @('-B', (Join-Path $PSScriptRoot 'capture_diff.py'), $PathA, $PathB, '--threshold', [string]$Threshold)
    if ($Region) { $arguments += @('--region') + @($Region | ForEach-Object { [string]$_ }) }
    $run = Invoke-McPython -Arguments $arguments -TimeoutSec 120
    $parsed = $null
    if ($run.ExitCode -eq 0) { try { $parsed = ConvertFrom-Json -InputObject $run.Out -AsHashtable -ErrorAction Stop } catch { $null = $_ } }
    if ($null -eq $parsed) { return @{ Ok = $false; Detail = "image comparison failed (exit $($run.ExitCode)): $(Limit-McText "$($run.Err) $($run.Out)" 300)" } }
    return @{ Ok = $true; Detail = ''; Changed = [int64]$parsed['changed']; Total = [int64]$parsed['total']; Fraction = [double]$parsed['fraction']; Region = $parsed['region'] }
}

# Judges a comparison result against the step's min/max changed fraction.
function Test-McCaptureDiffResult {
    param($Result, $Op)
    $percent = { param($f) ([double]$f * 100).ToString('0.####', [cultureinfo]::InvariantCulture) + '%' }
    $shown = "changed $(& $percent $Result.Fraction) ($($Result.Changed)/$($Result.Total) px, threshold $($Op.threshold)) in region [$($Result.Region -join ', ')]"
    $problems = @()
    if ($null -ne $Op['minChangedFraction'] -and $Result.Fraction -lt [double]$Op['minChangedFraction']) { $problems += "wanted at least $(& $percent $Op['minChangedFraction'])" }
    if ($null -ne $Op['maxChangedFraction'] -and $Result.Fraction -gt [double]$Op['maxChangedFraction']) { $problems += "wanted at most $(& $percent $Op['maxChangedFraction'])" }
    if ($problems.Count -eq 0) { return @{ Ok = $true; Detail = $shown } }
    return @{ Ok = $false; Detail = "$shown, $($problems -join ' and ')" }
}

# Every captureDiff must name two capture steps that come earlier in the run (caught before anything starts).
function Test-McCaptureReferences {
    param($Ops)
    $seen = [System.Collections.Generic.List[string]]::new()
    foreach ($op in $Ops) {
        if ($op.kind -eq 'capture') { $seen.Add([string]$op.name) }
        elseif ($op.kind -eq 'captureDiff') {
            foreach ($ref in 'a', 'b') {
                if ($seen -notcontains [string]$op[$ref]) {
                    Stop-McSpec "$($op.where): captureDiff $ref '$($op[$ref])' does not name an earlier capture step (captures so far: $(if ($seen.Count) { $seen -join ', ' } else { 'none' }))"
                }
            }
        }
    }
}

# ---------------------------------------------------------------------------------------------------------------
# Finding what to click (clickWidget / clickText) from a screen.inspect answer
# ---------------------------------------------------------------------------------------------------------------

# Normalises the editions' two screen.inspect shapes: 1.18.2/1.21.1 nest data.screen.{className,title} and give widgets
# 'actionable'; 26.x is flat (data.class, data.title) with widgets 'active' + 'visible'. Returns $null without data.
function ConvertTo-McScreenInfo {
    param($Data)
    if ($null -eq $Data) { return $null }
    $rawClass = if ($Data['class']) { [string]$Data['class'] } elseif ($Data['screen']) { [string]$Data['screen']['className'] } else { '' }
    $explicitClosed = ($Data.Contains('open') -and -not [bool]$Data['open']) -or ($rawClass -in @('', 'none', 'null'))
    $class = if ($explicitClosed) { '' } else { $rawClass }
    $title = if ($explicitClosed) { '' } elseif ($null -ne $Data['title'] -and '' -ne [string]$Data['title']) { [string]$Data['title'] } elseif ($Data['screen']) { [string]$Data['screen']['title'] } else { '' }
    $widgets = if ($Data['widgets']) { @($Data['widgets']) } else { @() }
    $text = if ($Data['text']) { @($Data['text']) } else { @() }
    return @{ Open = (-not $explicitClosed -and [bool]($class -or $title)); Class = $class; Title = $title; Widgets = $widgets; Text = $text; Bridge = $true }
}

function Test-McWidgetClickable {
    param($Widget)
    if ($null -eq $Widget) { return $false }
    if ($Widget.Contains('active') -and -not [bool]$Widget['active']) { return $false }
    if ($Widget.Contains('visible') -and -not [bool]$Widget['visible']) { return $false }
    if ($Widget.Contains('actionable')) { return [bool]$Widget['actionable'] }
    return [bool]($Widget['active'] -and $Widget['visible'])
}

function Get-McSelectorText {
    param($Op)
    $parts = foreach ($key in 'text', 'contains', 'matches', 'idPrefix') { if ($null -ne $Op[$key] -and $Op[$key] -ne '') { "$key '$($Op[$key])'" } }
    return (@($parts) -join ', ')
}

# All selectors the step gives must match (text exact ignoring case and edges, contains ignoring case, matches regex,
# idPrefix ignoring case).
function Test-McClickSelector {
    param([string]$Text, [string]$Id, $Op)
    if ($null -ne $Op['text'] -and $Op['text'] -ne '' -and $Text.Trim() -ine ([string]$Op['text']).Trim()) { return $false }
    if ($null -ne $Op['contains'] -and $Op['contains'] -ne '' -and $Text.IndexOf([string]$Op['contains'], [StringComparison]::OrdinalIgnoreCase) -lt 0) { return $false }
    if ($null -ne $Op['matches'] -and $Op['matches'] -ne '' -and -not [regex]::IsMatch($Text, [string]$Op['matches'])) { return $false }
    if ($null -ne $Op['idPrefix'] -and $Op['idPrefix'] -ne '' -and -not $Id.StartsWith([string]$Op['idPrefix'], [StringComparison]::OrdinalIgnoreCase)) { return $false }
    return $true
}

# Picks the click point for a clickWidget / clickText step from a screen.inspect 'data' object.
# Returns @{ Found; Args (ui.click arguments); Label; Detail; Count }.
#   clickWidget: data.widgets[*] that are clickable and have x, y, width, height; the click goes to the centre.
#   clickText:   data.text[*] (font and item entries, not tooltips) with x, y; the point is the centre of the text.
#                Entries without width/height (the 1.18.2 edition reports only x and y) use an estimate: 5.5 px per
#                character by 8 px for font text, 16 x 16 for an item icon.
function Find-McClickTarget {
    param($Data, $Op)
    $info = ConvertTo-McScreenInfo $Data
    if ($null -eq $info) { return @{ Found = $false; Count = 0; Detail = 'the screen.inspect answer had no data' } }
    $candidates = [System.Collections.Generic.List[hashtable]]::new()
    $notClickable = 0
    $number = { param($v) $n = 0.0; if (ConvertTo-McDouble $v ([ref]$n)) { return $n } else { return $null } }
    if ($Op.kind -eq 'clickWidget') {
        foreach ($w in $info.Widgets) {
            if ($w -isnot [System.Collections.IDictionary]) { continue }
            if (-not (Test-McClickSelector -Text ([string]$w['text']) -Id ([string]$w['id']) -Op $Op)) { continue }
            $x = & $number $w['x']; $y = & $number $w['y']; $width = & $number $w['width']; $height = & $number $w['height']
            if ($null -eq $x -or $null -eq $y -or $null -eq $width -or $null -eq $height) { continue }
            if (-not (Test-McWidgetClickable $w)) { $notClickable++; continue }
            $candidates.Add(@{ X = $x + $width / 2; Y = $y + $height / 2
                    Label = "widget '$(([string]$w['text']).Trim())'$(if ($w['id']) { " ($($w['id']))" }) at $x,$y ${width}x$height" })
        }
    }
    else {
        foreach ($t in $info.Text) {
            if ($t -isnot [System.Collections.IDictionary]) { continue }
            if ([string]$t['source'] -eq 'tooltip') { continue }
            if (-not (Test-McClickSelector -Text ([string]$t['text']) -Id '' -Op $Op)) { continue }
            $x = & $number $t['x']; $y = & $number $t['y']
            if ($null -eq $x -or $null -eq $y) { continue }
            $width = & $number $t['width']; $height = & $number $t['height']
            $item = [string]$t['source'] -eq 'item'
            if ($null -eq $width) { $width = if ($item) { 16.0 } else { [Math]::Max(1.0, ([string]$t['text']).Length * 5.5) } }
            if ($null -eq $height) { $height = if ($item) { 16.0 } else { 8.0 } }
            $candidates.Add(@{ X = $x + $width / 2; Y = $y + $height / 2; Label = "text '$([string]$t['text'])' at $x,$y" })
        }
    }
    $index = if ($null -ne $Op['index']) { [int]$Op['index'] } else { 0 }
    $what = if ($Op.kind -eq 'clickWidget') { 'clickable widget' } else { 'text' }
    if ($candidates.Count -le $index) {
        $detail = "no $what matching $(Get-McSelectorText $Op)$(if ($index -gt 0) { " at index $index" }) on screen $($info.Class) '$($info.Title)' ($($candidates.Count) matched, $(@($info.Widgets).Count) widget(s), $(@($info.Text).Count) text entries)"
        if ($notClickable -gt 0) { $detail += "; $notClickable matching widget(s) are disabled or hidden" }
        return @{ Found = $false; Count = $candidates.Count; Detail = $detail }
    }
    $pick = $candidates[$index]
    $clickArgs = [ordered]@{ x = [Math]::Round($pick.X, 2); y = [Math]::Round($pick.Y, 2) }
    if ($null -ne $Op['button']) { $clickArgs['button'] = [int]$Op['button'] }
    if ($null -ne $Op['modifiers']) { $clickArgs['modifiers'] = [int]$Op['modifiers'] }
    return @{ Found = $true; Count = $candidates.Count; Args = $clickArgs; Label = $pick.Label; Detail = "clicked $($pick.Label)" }
}

# ---------------------------------------------------------------------------------------------------------------
# File operations inside the game folder (copyBefore, restart)
# ---------------------------------------------------------------------------------------------------------------

# restart file operations must stay inside the game folder (checked before anything starts).
function Assert-McFileOpsInside {
    param($Ops, [string]$GameDir)
    foreach ($op in $Ops) {
        if ($op.kind -ne 'restart') { continue }
        foreach ($f in @($op.files)) {
            $target = if ($f.op -eq 'delete') { $f.path } else { $f.to }
            if (-not (Test-McInside $GameDir (Resolve-McUnder $GameDir $target))) { Stop-McSpec "$($op.where): restart $($f.op) path is outside the game folder: $target" }
        }
    }
}

# Applies @{ op = 'delete'; path } and @{ op = 'copy'; from; to } operations. Paths are relative to the game folder (or
# absolute); every target must be strictly inside it. Files and folders both work. Returns a list of notes.
function Invoke-McFileOperations {
    param([string]$GameDir, $Operations)
    $notes = [System.Collections.Generic.List[string]]::new()
    foreach ($o in @($Operations)) {
        if ($o.op -eq 'delete') {
            $path = Resolve-McUnder $GameDir $o.path
            if (-not (Test-McInside $GameDir $path)) { throw "refusing to delete outside the game folder: $path" }
            if (Test-Path -LiteralPath $path -PathType Leaf) { [IO.File]::Delete($path); $notes.Add("deleted $path") }
            elseif (Test-Path -LiteralPath $path -PathType Container) { [IO.Directory]::Delete($path, $true); $notes.Add("deleted folder $path") }
            else { $notes.Add("nothing to delete, not present: $path") }
            continue
        }
        $from = [IO.Path]::GetFullPath([string]$o.from)
        $to = Resolve-McUnder $GameDir $o.to
        if (-not (Test-McInside $GameDir $to)) { throw "refusing to copy outside the game folder: $to" }
        if (Test-Path -LiteralPath $from -PathType Leaf) {
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $to) | Out-Null
            Copy-Item -LiteralPath $from -Destination $to -Force
        }
        elseif (Test-Path -LiteralPath $from -PathType Container) {
            New-Item -ItemType Directory -Force -Path $to | Out-Null
            Get-ChildItem -LiteralPath $from -Force | Copy-Item -Destination $to -Recurse -Force
        }
        else { throw "copy source not found: $from" }
        $notes.Add("copied $from -> $to")
    }
    return , $notes.ToArray()
}

# ---------------------------------------------------------------------------------------------------------------
# Log grouping
# ---------------------------------------------------------------------------------------------------------------

function ConvertTo-McLogKey {
    param([string]$Line, [string[]]$GroupBy, $Custom = @())
    $key = $Line
    foreach ($rule in @($Custom)) { $key = [regex]::Replace($key, $rule.pattern, $rule.replacement) }
    if ($GroupBy -contains 'timestamp') {
        $key = [regex]::Replace($key, '^\s*\[\d{1,2}:\d{2}:\d{2}(?:\.\d+)?\]\s*', '')
        $key = [regex]::Replace($key, '^\s*\[\d{1,2}[A-Za-z]{3}\d{4} \d{2}:\d{2}:\d{2}\.\d+\]\s*', '')
    }
    if ($GroupBy -contains 'uuid') { $key = [regex]::Replace($key, '[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', '<uuid>') }
    if ($GroupBy -contains 'hex') { $key = [regex]::Replace($key, '0x[0-9a-fA-F]+|@[0-9a-f]{6,}', '<hex>') }
    if ($GroupBy -contains 'numbers') { $key = [regex]::Replace($key, '-?\d+(?:\.\d+)?', '#') }
    if ($GroupBy -contains 'whitespace') { $key = [regex]::Replace($key, '\s+', ' ') }
    return $key.Trim()
}

function Get-McLogReport {
    param([string[]]$Lines, $Log)
    $groups = [ordered]@{}
    $total = 0
    $shown = [System.Collections.Generic.List[string]]::new()
    $ignore = @($Log.ignorePatterns)
    if (-not $Log.includeStackFrames) { $ignore += @('^\s+at\s', '^\s+\.\.\. \d+ more') }
    $ci = [System.Text.RegularExpressions.RegexOptions]::IgnoreCase
    foreach ($line in $Lines) {
        if ($null -eq $line) { continue }
        foreach ($pattern in @($Log.showPatterns)) {
            if ($shown.Count -lt $Log.maxShow -and [regex]::IsMatch($line, $pattern, $ci)) { $shown.Add((Limit-McText $line 240)); break }
        }
        $isError = $false
        foreach ($pattern in @($Log.errorPatterns)) { if ([regex]::IsMatch($line, $pattern, $ci)) { $isError = $true; break } }
        if (-not $isError) { continue }
        $required = @($Log.mustMatch | Where-Object { $_ })
        if ($required.Count -gt 0 -and -not ($required | Where-Object { [regex]::IsMatch($line, $_, $ci) })) { continue }
        $skip = $false
        foreach ($pattern in $ignore) { if ([regex]::IsMatch($line, $pattern, $ci)) { $skip = $true; break } }
        if ($skip) { continue }
        $total++
        $key = ConvertTo-McLogKey -Line $line -GroupBy @($Log.groupBy) -Custom $Log.normalize
        if ($groups.Contains($key)) { $groups[$key].Count++ }
        else { $groups[$key] = @{ Count = 1; Key = $key; Sample = (Limit-McText $line 300) } }
    }
    $ordered = @($groups.Values | Sort-Object -Property @{ Expression = { $_.Count }; Descending = $true })
    return @{ Total = $total; Groups = $ordered; Shown = $shown.ToArray() }
}

function Read-McLogLines {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return $null }
    $stream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8)
        $lines = [System.Collections.Generic.List[string]]::new()
        while ($null -ne ($line = $reader.ReadLine())) { $lines.Add($line) }
        return $lines.ToArray()
    }
    finally { $stream.Dispose() }
}

function Get-McCrashSnapshot {
    param([string]$GameDir)
    $snap = @{}
    if ([string]::IsNullOrWhiteSpace($GameDir)) { return $snap }
    $directory = Join-Path $GameDir 'crash-reports'
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) { return $snap }
    foreach ($file in @(Get-ChildItem -LiteralPath $directory -File -ErrorAction SilentlyContinue)) {
        $snap[$file.FullName] = @{
            Length = [int64]$file.Length
            LastWriteUtc = [int64]$file.LastWriteTimeUtc.Ticks
        }
    }
    return $snap
}

function Find-McNewCrashReports {
    param([string]$GameDir, [hashtable]$Baseline = @{})
    if ([string]::IsNullOrWhiteSpace($GameDir)) { return @() }
    $directory = Join-Path $GameDir 'crash-reports'
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) { return @() }
    $found = [System.Collections.Generic.List[string]]::new()
    foreach ($file in @(Get-ChildItem -LiteralPath $directory -File -ErrorAction SilentlyContinue | Sort-Object -Property FullName)) {
        $prev = if ($null -ne $Baseline -and $Baseline.ContainsKey($file.FullName)) { $Baseline[$file.FullName] } else { $null }
        if ($null -eq $prev -or [int64]$prev.Length -ne [int64]$file.Length -or [int64]$prev.LastWriteUtc -ne [int64]$file.LastWriteTimeUtc.Ticks) {
            $found.Add($file.FullName)
        }
    }
    return $found.ToArray()
}

function Get-McNewCrashReports {
    param([string]$GameDir, [datetime]$Since)
    $directory = Join-Path $GameDir 'crash-reports'
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) { return @() }
    return @(Get-ChildItem -LiteralPath $directory -File | Where-Object { $_.LastWriteTime -gt $Since } | ForEach-Object { $_.FullName })
}

# ---------------------------------------------------------------------------------------------------------------
# World copy and file collection
# ---------------------------------------------------------------------------------------------------------------

function Copy-McWorld {
    param($Ctx, [string]$Python, [string]$Helper, [int]$Attempts = 8)
    $saves = Join-Path $Ctx.GameDir 'saves'
    $source = $Ctx.World.copyFrom
    $target = Join-Path $saves $Ctx.World.folder
    $marker = Join-Path $target $Ctx.World.marker
    if (-not (Test-McInside $saves $target)) { throw "refusing to write outside the saves folder: $target" }
    if (-not (Test-Path -LiteralPath $source -PathType Container)) { throw "world to copy not found: $source" }
    if ([IO.Path]::GetFullPath($source).TrimEnd('\', '/') -ieq [IO.Path]::GetFullPath($target).TrimEnd('\', '/')) { throw 'the world copy would replace its own source' }
    if ((Test-Path -LiteralPath $target) -and -not (Test-Path -LiteralPath $marker -PathType Leaf)) {
        throw "refusing to replace ${target}: it was not created by mc-check (no $($Ctx.World.marker))"
    }
    # The marker goes in FIRST, so a copy that stops half way (the game's integrated server can still be writing into the
    # old folder just after client.disconnect) leaves a folder mc-check still recognises as its own. Delete + copy are retried.
    for ($try = 1; $true; $try++) {
        try {
            if (Test-Path -LiteralPath $target) {
                [IO.Directory]::Delete($target, $true)
                if (Test-Path -LiteralPath $target) { [IO.Directory]::Delete($target, $true) }
            }
            New-Item -ItemType Directory -Path $target | Out-Null
            [IO.File]::WriteAllText($marker, "Copy made by mc-check for an automated test run; safe to delete.`n")
            Copy-Item -Path (Join-Path $source '*') -Destination $target -Recurse -Force
            break
        }
        catch {
            if ($try -ge $Attempts) { throw }
            Start-Sleep -Milliseconds 1500
        }
    }
    if ($Ctx.World.renameLevel) {
        $arguments = @('-B', $Helper, $target, $Ctx.World.name)
        $start = [System.Diagnostics.ProcessStartInfo]::new($Python)
        $start.UseShellExecute = $false; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
        foreach ($argument in $arguments) { $start.ArgumentList.Add($argument) }
        $process = [System.Diagnostics.Process]::Start($start)
        $out = $process.StandardOutput.ReadToEndAsync(); $err = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) { throw "renaming the world failed: $($err.Result)" }
    }
    return $target
}

function Find-McPython {
    foreach ($name in 'python', 'python3') {
        $command = Get-Command $name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($command) { return $command.Source }
    }
    return $null
}

# ---------------------------------------------------------------------------------------------------------------
# Report
# ---------------------------------------------------------------------------------------------------------------

function Format-McReport {
    param($Report)
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("mc-check: $($Report.spec)  instance=$($Report.instance)  world=$($Report.world)")
    if ($Report.jar) { $lines.Add("jar: $($Report.jar)") }
    foreach ($row in $Report.results) {
        $suffix = ''
        if ($row.attempts -gt 1) { $suffix = " [attempt $($row.attempts)]" }
        $text = "{0,-5} {1}{2}" -f $row.status, $row.name, $suffix
        if ($row.detail -and ($row.status -ne 'PASS')) { $text += "  ($($row.detail))" }
        $lines.Add($text)
    }
    foreach ($shot in $Report.screenshots) { $lines.Add("shot  $($shot.name): $($shot.path)") }
    if ($Report.log) {
        $lines.Add("log errors: $($Report.log.total) line(s) in $(@($Report.log.groups).Count) group(s)")
        foreach ($group in $Report.log.groups) { $lines.Add("  $($group.count)x $($group.sample)") }
        foreach ($shown in $Report.log.shown) { $lines.Add("  LOG $shown") }
    }
    $lines.Add("new crash reports: $(@($Report.crashes).Count)")
    foreach ($crash in $Report.crashes) { $lines.Add("  $crash") }
    foreach ($item in $Report.collected) { $lines.Add("collected: $($item.to)  $($item.sha256)") }
    $lines.Add("client exited: $($Report.clientExited)")
    $suppressedText = if ($Report.counts.Contains('suppressedWarnings') -and [int]$Report.counts.suppressedWarnings -gt 0) {
        ", $($Report.counts.suppressedWarnings) suppressed"
    } else { '' }
    $lines.Add("RESULT: $($Report.counts.pass) passed, $($Report.counts.fail) failed, $($Report.counts.warn) warning(s)${suppressedText} -> $(if ($Report.ok) { 'OK' } else { 'FAILED' })")
    return , $lines.ToArray()
}
