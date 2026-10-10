Set-StrictMode -Version Latest

# Parameter helpers for entry scripts that are documented to run as "pwsh -File script.ps1 -Name value".
# Under -File every value is a string: a [bool] parameter cannot bind, and a [string[]] parameter receives one
# comma-joined string. Entry scripts type such parameters as [object] / accept the comma form and convert here.

# $true/$false, 'true'/'false', '1'/'0', '$true'/'$false' (any case), 1/0 and [switch] values; anything else is an error.
function ConvertTo-CmaBool {
    param([AllowNull()]$Value, [string]$Name = 'value')
    if ($Value -is [bool]) { return [bool]$Value }
    if ($Value -is [System.Management.Automation.SwitchParameter]) { return [bool]$Value }
    if ($Value -is [int] -or $Value -is [long]) {
        if ($Value -eq 1) { return $true }
        if ($Value -eq 0) { return $false }
    }
    if ($Value -is [string]) {
        switch -Regex ($Value.Trim()) {
            '^\$?(true|1)$' { return $true }
            '^\$?(false|0)$' { return $false }
        }
    }
    throw "-$Name must be true, false, 1 or 0 (also `$true or `$false); got '$Value'."
}

# Splits comma-joined values ("a,b" arrives as one string under -File) into trimmed, non-empty entries.
function Split-CmaListParameter {
    param([AllowNull()][string[]]$Value)
    $items = [System.Collections.Generic.List[string]]::new()
    foreach ($entry in @($Value)) {
        if ($null -eq $entry) { continue }
        foreach ($part in ([string]$entry -split ',')) {
            $trimmed = $part.Trim()
            if ($trimmed) { $items.Add($trimmed) }
        }
    }
    return @($items)
}

# Parses a JSON array of strings given as a string parameter (the -File alternative to a [string[]] parameter).
function ConvertFrom-CmaJsonStringArray {
    param([string]$Json, [string]$Name = 'value')
    try { $parsed = ConvertFrom-Json -InputObject $Json -NoEnumerate } catch { throw "-$Name must be a JSON array of strings: $($_.Exception.Message)" }
    if ($parsed -isnot [System.Array]) { throw "-$Name must be a JSON array of strings, for example '[""route one"",""route two""]'." }
    foreach ($item in $parsed) {
        if ($item -isnot [string]) { throw "-$Name must contain only strings." }
    }
    return @($parsed | ForEach-Object { [string]$_ })
}
