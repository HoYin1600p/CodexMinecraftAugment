[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$GameRoot,
    [switch]$DryRun,
    # Extra image names searched in addition to the mandatory java.exe/javaw.exe (tests add a fixture host).
    # Off Windows the .exe suffix is dropped and processes are matched by name (java, javaw).
    # Comma-joined names ("a,b", what pwsh -File delivers) are split and each name is validated below.
    [ValidatePattern('^[A-Za-z0-9_.,-]+$')][string[]]$AdditionalProcessNames = @()
)

# Explicit opt-in preparation of one stopped, isolated automation instance: enables the loopback bridge,
# bridge.autoArmOnStart and options.txt pauseOnLostFocus:false. Unrelated fields are preserved, repeated runs
# are no-ops, changed files are backed up first, and a dry run writes nothing. Authentication is unchanged:
# the bridge token is never created here; CMA generates it on the next launch with the bridge enabled.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\cma-runtime-paths.ps1')
. (Join-Path $PSScriptRoot '../cma-parameters.ps1')
$AdditionalProcessNames = @(Split-CmaListParameter $AdditionalProcessNames)
foreach ($processName in $AdditionalProcessNames) {
    if ($processName -notmatch '^[A-Za-z0-9_.-]+$') { throw "Invalid process name '$processName'." }
}

$GameRoot = [System.IO.Path]::GetFullPath($GameRoot)
if (-not (Test-Path -LiteralPath $GameRoot -PathType Container)) { throw "Game root does not exist: $GameRoot" }


function Get-CmaClientProcessCandidates {
    param([string[]]$Names)
    if ([OperatingSystem]::IsWindows()) {
        $filter = (@($Names | ForEach-Object { "Name='$_'" }) -join ' OR ')
        return @(Get-CimInstance Win32_Process -Filter $filter -ErrorAction Stop | ForEach-Object {
            [pscustomobject]@{ Name = [string]$_.Name; ProcessId = [int]$_.ProcessId; CommandLine = [string]$_.CommandLine } })
    }
    $processNames = @($Names | ForEach-Object { $_ -replace '\.exe$', '' } | Select-Object -Unique)
    return @(Get-Process -Name $processNames -ErrorAction SilentlyContinue | ForEach-Object {
        [pscustomobject]@{ Name = $_.ProcessName; ProcessId = $_.Id; CommandLine = [string]$_.CommandLine } })
}

function Assert-CmaInstanceStopped {
    # Fails closed: any live registered PID, any client process naming this root, or an unreadable candidate refuses.
    param([string]$Root, [string[]]$Names)
    $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $Root
    if (Test-Path -LiteralPath $registryPath -PathType Leaf) {
        try { $registry = Get-Content -LiteralPath $registryPath -Raw | ConvertFrom-Json }
        catch { throw "Cannot read the CMA runtime registry ($registryPath) to confirm the instance is stopped: $($_.Exception.Message)" }
        $pidProperty = $registry.PSObject.Properties['processId']
        $registryPid = if ($null -ne $pidProperty) { [int]$pidProperty.Value } else { 0 }
        $live = if ($registryPid -gt 0) { Get-Process -Id $registryPid -ErrorAction SilentlyContinue } else { $null }
        if ($null -ne $live) {
            $reused = $false
            $startedProperty = $registry.PSObject.Properties['processStartedAt']
            if ($null -ne $startedProperty -and -not [string]::IsNullOrWhiteSpace([string]$startedProperty.Value)) {
                try {
                    # ConvertFrom-Json in PowerShell 7 already turns ISO timestamps into DateTime values.
                    $recorded = if ($startedProperty.Value -is [DateTime]) { [DateTimeOffset]$startedProperty.Value } else {
                        [DateTimeOffset]::Parse([string]$startedProperty.Value, [Globalization.CultureInfo]::InvariantCulture) }
                    $actual = [DateTimeOffset]$live.StartTime
                    $reused = [Math]::Abs(($actual - $recorded).TotalSeconds) -gt 5
                } catch { $reused = $false }
            }
            if (-not $reused) { throw "Refusing to change automation settings while the instance is running (registered PID $registryPid)." }
        }
    }
    $normalized = $Root.TrimEnd('\', '/')
    $targets = @($normalized)
    $leaf = Split-Path -Leaf $normalized
    if ($leaf -eq '.minecraft' -or $leaf -eq 'minecraft') { $targets += Split-Path -Parent $normalized }
    try { $candidates = @(Get-CmaClientProcessCandidates -Names $Names) }
    catch { throw "Cannot enumerate client processes to confirm the instance is stopped: $($_.Exception.Message)" }
    foreach ($candidate in $candidates) {
        if ([string]::IsNullOrEmpty([string]$candidate.CommandLine)) {
            throw "Refusing: cannot establish whether this instance is running because the command line of $($candidate.Name) PID $($candidate.ProcessId) is unreadable. Ask the user to establish the target instance state; do not stop unrelated processes."
        }
        foreach ($target in $targets) {
            # Exact path boundary (separator, quote or ';'), with '/' normalized: a prefix sibling does not match.
            if (Test-CmaCommandLineUsesPath -CommandLine ([string]$candidate.CommandLine) -Path $target) {
                throw "Refusing to change automation settings while a client for this instance is running (PID $($candidate.ProcessId))."
            }
        }
    }
}

function Read-TextFile {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return [ordered]@{ exists = $false; lines = @(); newline = "`r`n" } }
    $text = [System.IO.File]::ReadAllText($Path)
    $newline = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $lines = @($text -split '\r?\n')
    if ($lines.Count -gt 0 -and $lines[-1] -eq '') {
        $lines = if ($lines.Count -eq 1) { @() } else { @($lines[0..($lines.Count - 2)]) }
    }
    return [ordered]@{ exists = $true; lines = $lines; newline = $newline }
}

function Set-TomlValue {
    param([string[]]$Lines, [string]$Section, [string]$Key, [string]$Value)
    $list = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $Lines) { $list.Add($line) }
    $quoted = '"?' + [regex]::Escape($Section) + '"?'
    $headerPattern = '^\s*\[\s*' + $quoted + '\s*\]\s*(#.*)?$'
    $headers = @(for ($i = 0; $i -lt $list.Count; $i++) { if ($list[$i] -match $headerPattern) { $i } })
    if ($headers.Count -gt 1) { throw "Ambiguous TOML: [$Section] is declared $($headers.Count) times; fix the file by hand before preparing automation." }
    $dotted = '^\s*' + $quoted + '\s*\.\s*"?' + [regex]::Escape($Key) + '"?\s*='
    foreach ($line in $list) {
        if ($line -match $dotted) { throw "Ambiguous TOML: $Section.$Key is set with a dotted key; fix the file by hand before preparing automation." }
    }
    $start = if ($headers.Count -eq 1) { [int]$headers[0] } else { -1 }
    if ($start -lt 0) {
        if ($list.Count -gt 0 -and $list[$list.Count - 1].Trim() -ne '') { $list.Add('') }
        $list.Add("[$Section]"); $list.Add("`t$Key = $Value")
        return @($list)
    }
    $end = $list.Count
    for ($i = $start + 1; $i -lt $list.Count; $i++) { if ($list[$i] -match '^\s*\[') { $end = $i; break } }
    $pattern = '^(\s*)("?)' + [regex]::Escape($Key) + '\2\s*=\s*([^#]*?)(\s*#.*)?$'
    $mentions = '^\s*"?' + [regex]::Escape($Key) + '"?(\s|=|$)'
    $matched = -1
    for ($i = $start + 1; $i -lt $end; $i++) {
        if ($list[$i] -notmatch $mentions) { continue }
        if (-not [regex]::IsMatch($list[$i], $pattern)) { throw "Malformed TOML: cannot parse '$($list[$i].Trim())' in [$Section]; fix it by hand." }
        if ($matched -ge 0) { throw "Ambiguous TOML: $Key is set more than once in [$Section]; fix the file by hand before preparing automation." }
        $matched = $i
    }
    if ($matched -ge 0) {
        $match = [regex]::Match($list[$matched], $pattern)
        if ($match.Groups[3].Value.Trim() -ne $Value) {
            $list[$matched] = $match.Groups[1].Value + $match.Groups[2].Value + $Key + $match.Groups[2].Value + " = $Value" + $match.Groups[4].Value
        }
        return @($list)
    }
    $insert = $end
    while ($insert -gt $start + 1 -and $list[$insert - 1].Trim() -eq '') { $insert-- }
    $list.Insert($insert, "`t$Key = $Value")
    return @($list)
}

function Set-OptionValue {
    param([string[]]$Lines, [string]$Key, [string]$Value)
    $list = [System.Collections.Generic.List[string]]::new()
    $found = $false
    foreach ($line in $Lines) {
        if ($line -match ('^' + [regex]::Escape($Key) + ':')) { $list.Add("${Key}:$Value"); $found = $true } else { $list.Add($line) }
    }
    if (-not $found) { $list.Add("${Key}:$Value") }
    return @($list)
}

Assert-CmaInstanceStopped -Root $GameRoot -Names (@('java.exe', 'javaw.exe') + @($AdditionalProcessNames) | Select-Object -Unique)

$configPath = Join-Path $GameRoot 'config\cma\cma-client.toml'
$optionsPath = Join-Path $GameRoot 'options.txt'
$tokenPath = Join-Path $GameRoot 'config\cma\bridge-token.txt'
$toml = Read-TextFile $configPath
$tomlLines = Set-TomlValue $toml.lines 'bridge' 'enabled' 'true'
$tomlLines = Set-TomlValue $tomlLines 'bridge' 'autoArmOnStart' 'true'
$options = Read-TextFile $optionsPath
$optionLines = Set-OptionValue $options.lines 'pauseOnLostFocus' 'false'

$plans = @(
    [ordered]@{ path = $configPath; before = $toml; after = $tomlLines; settings = @('bridge.enabled = true', 'bridge.autoArmOnStart = true') },
    [ordered]@{ path = $optionsPath; before = $options; after = $optionLines; settings = @('pauseOnLostFocus:false') }
)
$changes = @($plans | Where-Object { -not $_.before.exists -or (($_.before.lines -join "`n") -ne ($_.after -join "`n")) })
$backup = Join-Path $GameRoot ('.cma-backups\automation-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
$backedUp = @()
if (-not $DryRun -and $changes.Count -gt 0) {
    foreach ($change in $changes) {
        if ($change.before.exists) {
            New-Item -ItemType Directory -Path $backup -Force | Out-Null
            $target = Join-Path $backup (Split-Path -Leaf $change.path)
            Copy-Item -LiteralPath $change.path -Destination $target -Force
            $backedUp += $target
        }
    }
    foreach ($change in $changes) {
        New-Item -ItemType Directory -Path (Split-Path -Parent $change.path) -Force | Out-Null
        $temporary = "$($change.path).$([Guid]::NewGuid().ToString('N')).tmp"
        [System.IO.File]::WriteAllText($temporary, (($change.after -join $change.before.newline) + $change.before.newline), [System.Text.UTF8Encoding]::new($false))
        Move-Item -LiteralPath $temporary -Destination $change.path -Force
    }
}

$tokenPresent = Test-Path -LiteralPath $tokenPath -PathType Leaf
[ordered]@{
    gameRoot = $GameRoot
    dryRun = [bool]$DryRun
    changed = (-not $DryRun -and $changes.Count -gt 0)
    pending = @($changes | ForEach-Object { [ordered]@{ path = $_.path; settings = $_.settings; created = (-not $_.before.exists) } })
    backup = if ($backedUp.Count -gt 0) { $backup } else { $null }
    backups = $backedUp
    tokenPresent = $tokenPresent
    tokenPath = $tokenPath
    guidance = if ($tokenPresent) { 'Bridge token present; the bridge stays loopback-only and bearer-authenticated.' } else {
        "No bridge token yet. Launch the instance once with the bridge enabled; CMA generates $tokenPath on start. Do not create or copy a token by hand." }
} | ConvertTo-Json -Depth 10
