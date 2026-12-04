Set-StrictMode -Version Latest

$script:CmaBridgeBooleanKeys = @('enabled', 'autoArmOnStart', 'allowMultiplayerControl', 'suppressMouseGrab')

function Get-CmaBridgeConfigPath {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    return Join-Path $GameRoot 'config/cma/cma-client.toml'
}

function Get-CmaBridgeSectionRange {
    param([Parameter(Mandatory = $true)][AllowEmptyCollection()][AllowEmptyString()][string[]]$Lines)
    $start = -1
    for ($index = 0; $index -lt $Lines.Count; $index++) {
        $trimmed = $Lines[$index].Trim()
        if ($trimmed -eq '[bridge]') { $start = $index; continue }
        if ($start -ge 0 -and $trimmed -match '^\[[^\]]+\]$') { return [pscustomobject]@{ Start = $start; End = $index } }
    }
    if ($start -lt 0) { return $null }
    return [pscustomobject]@{ Start = $start; End = $Lines.Count }
}

function Get-CmaBridgeConfig {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    $path = Get-CmaBridgeConfigPath -GameRoot $GameRoot
    $result = [ordered]@{ configured = $false; enabled = $false; port = 0; autoArmOnStart = $false; allowMultiplayerControl = $false; suppressMouseGrab = $false }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return $result }
    $lines = @([System.IO.File]::ReadAllLines($path))
    $range = Get-CmaBridgeSectionRange -Lines $lines
    if ($null -eq $range) { return $result }
    $result.configured = $true
    for ($index = $range.Start + 1; $index -lt $range.End; $index++) {
        if ($lines[$index] -notmatch '^\s*([A-Za-z]+)\s*=\s*([^#]+?)\s*(#.*)?$') { continue }
        $key = $Matches[1]
        $value = $Matches[2].Trim('"', ' ')
        if ($key -eq 'port') { $result.port = [int]$value }
        elseif ($key -in $script:CmaBridgeBooleanKeys) { $result[$key] = ($value -eq 'true') }
    }
    return $result
}

function Set-CmaBridgeConfig {
    param(
        [Parameter(Mandatory = $true)][string]$GameRoot,
        [Parameter(Mandatory = $true)][System.Collections.IDictionary]$Values
    )
    foreach ($key in $Values.Keys) {
        if ($key -ne 'port' -and $key -notin $script:CmaBridgeBooleanKeys) { throw "Unsupported bridge key '$key'." }
    }
    $path = Get-CmaBridgeConfigPath -GameRoot $GameRoot
    $lines = [System.Collections.Generic.List[string]]::new()
    if (Test-Path -LiteralPath $path -PathType Leaf) { $lines.AddRange([string[]]@([System.IO.File]::ReadAllLines($path))) }
    $range = Get-CmaBridgeSectionRange -Lines $lines.ToArray()
    if ($null -eq $range) {
        if ($lines.Count -gt 0 -and $lines[$lines.Count - 1].Trim() -ne '') { $lines.Add('') }
        $lines.Add('[bridge]')
        $range = [pscustomobject]@{ Start = $lines.Count - 1; End = $lines.Count }
    }
    $remaining = [ordered]@{}
    foreach ($key in $Values.Keys) { $remaining[$key] = $Values[$key] }
    for ($index = $range.Start + 1; $index -lt $range.End; $index++) {
        if ($lines[$index] -notmatch '^(\s*)([A-Za-z]+)(\s*=\s*)') { continue }
        $key = $Matches[2]
        if (-not $remaining.Contains($key)) { continue }
        $lines[$index] = $Matches[1] + $key + $Matches[3] + (ConvertTo-CmaTomlValue $remaining[$key])
        $remaining.Remove($key)
    }
    $insertAt = $range.End
    while ($insertAt -gt $range.Start + 1 -and $lines[$insertAt - 1].Trim() -eq '') { $insertAt-- }
    foreach ($key in $remaining.Keys) {
        $lines.Insert($insertAt, "`t$key = $(ConvertTo-CmaTomlValue $remaining[$key])")
        $insertAt++
    }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $path) | Out-Null
    [System.IO.File]::WriteAllText($path, (($lines -join "`n") + "`n"), [System.Text.UTF8Encoding]::new($false))
    return Get-CmaBridgeConfig -GameRoot $GameRoot
}

function ConvertTo-CmaTomlValue {
    param([Parameter(Mandatory = $true)]$Value)
    if ($Value -is [bool]) { return $Value.ToString().ToLowerInvariant() }
    return [string]$Value
}

function Get-CmaInstalledJars {
    param([Parameter(Mandatory = $true)][string]$GameRoot)
    $mods = Join-Path $GameRoot 'mods'
    return @(Get-ChildItem -LiteralPath $mods -File -Filter 'CodexMinecraftAugment*.jar' -ErrorAction SilentlyContinue | Sort-Object Name | ForEach-Object Name)
}
