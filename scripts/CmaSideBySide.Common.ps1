Set-StrictMode -Version Latest

# Leaf field names, or exact dotted paths, that legitimately differ between two clients.
$script:CmaSideBySideDefaultIgnore = @('sha256', 'elapsedTicks', 'settleTicks', 'ticks', 'receivedAt', 'filename', 'nextSequence', 'latestChatSequence', 'uuid', 'player.name', 'edition')

function ConvertFrom-CmaSideBySideClient {
    param([Parameter(Mandatory = $true)][string]$Specification)

    $parts = $Specification.Split('|')
    if ($parts.Count -ne 3 -or ($parts | Where-Object { [string]::IsNullOrWhiteSpace($_) })) {
        throw "Client must be 'label|tokenFile|baseUrl', got: $Specification"
    }
    if ($parts[0] -notmatch '^[A-Za-z0-9_-]{1,32}$') {
        throw "Client label must be 1-32 letters, digits, dash or underscore: $($parts[0])"
    }
    if ($parts[2] -notmatch '^http://127\.0\.0\.1:\d{1,5}$') {
        throw "Client base URL must be http://127.0.0.1:<port>: $($parts[2])"
    }
    [pscustomobject]@{ Label = $parts[0]; TokenFile = $parts[1]; BaseUrl = $parts[2] }
}

function Read-CmaSideBySideSteps {
    param([Parameter(Mandatory = $true)][string]$Path)

    $document = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json -Depth 64
    if ($null -eq $document.PSObject.Properties['steps'] -or @($document.steps).Count -eq 0) {
        throw "Step file has no steps: $Path"
    }
    $index = 0
    foreach ($step in @($document.steps)) {
        $index++
        if ([string]::IsNullOrWhiteSpace([string]$step.action)) { throw "Step $index has no action." }
        $compare = 'data'
        if ($null -ne $step.PSObject.Properties['compare']) { $compare = $step.compare }
        $validMode = ($compare -is [string] -and $compare -in @('data', 'status', 'none')) -or ($compare -is [array] -and @($compare).Count -gt 0)
        if (-not $validMode) { throw "Step $index compare must be data, status, none or a list of field paths." }
    }
    @($document.steps)
}

function ConvertTo-CmaComparable {
    param($Value)

    if ($null -eq $Value) { return $null }
    if ($Value -is [System.Management.Automation.PSCustomObject] -or $Value -is [System.Collections.IDictionary]) {
        $pairs = if ($Value -is [System.Collections.IDictionary]) {
            $Value.GetEnumerator() | ForEach-Object { [pscustomobject]@{ Name = [string]$_.Key; Value = $_.Value } }
        } else {
            $Value.PSObject.Properties | ForEach-Object { [pscustomobject]@{ Name = $_.Name; Value = $_.Value } }
        }
        $ordered = [ordered]@{}
        foreach ($pair in ($pairs | Sort-Object Name)) {
            $ordered[$pair.Name] = ConvertTo-CmaComparable -Value $pair.Value
        }
        return $ordered
    }
    if ($Value -is [string]) { return $Value }
    if ($Value -is [System.Collections.IEnumerable]) {
        return ,@($Value | ForEach-Object { ConvertTo-CmaComparable -Value $_ })
    }
    if ($Value -is [double] -or $Value -is [single] -or $Value -is [decimal]) {
        return [Math]::Round([double]$Value, 3)
    }
    $Value
}

function Get-CmaFlattenedFields {
    param($Value, [string]$Prefix = '')

    $fields = [ordered]@{}
    if ($Value -is [System.Collections.IDictionary]) {
        foreach ($key in $Value.Keys) {
            $path = if ($Prefix) { "$Prefix.$key" } else { [string]$key }
            foreach ($entry in (Get-CmaFlattenedFields -Value $Value[$key] -Prefix $path).GetEnumerator()) {
                $fields[$entry.Key] = $entry.Value
            }
        }
    } elseif ($Value -is [array]) {
        for ($index = 0; $index -lt $Value.Count; $index++) {
            foreach ($entry in (Get-CmaFlattenedFields -Value $Value[$index] -Prefix "$Prefix[$index]").GetEnumerator()) {
                $fields[$entry.Key] = $entry.Value
            }
        }
        if ($Value.Count -eq 0) { $fields[$Prefix] = '[]' }
    } else {
        $fields[$Prefix] = if ($null -eq $Value) { 'null' } else { [string]$Value }
    }
    $fields
}

function Remove-CmaIgnoredFields {
    param([System.Collections.IDictionary]$Fields, [string[]]$Ignore)

    $kept = [ordered]@{}
    foreach ($key in $Fields.Keys) {
        $leaf = ($key -split '[.\[\]]' | Where-Object { $_ -ne '' -and $_ -notmatch '^\d+$' } | Select-Object -Last 1)
        $relative = $key -replace '^data\.', ''
        $ignored = $false
        foreach ($pattern in $Ignore) {
            if ($leaf -eq $pattern -or $relative -eq $pattern -or $relative.StartsWith("$pattern.") -or $relative.StartsWith("$pattern[")) {
                $ignored = $true
                break
            }
        }
        if (-not $ignored) { $kept[$key] = $Fields[$key] }
    }
    $kept
}

function Select-CmaComparedFields {
    param([System.Collections.IDictionary]$Fields, [string[]]$Paths)

    $selected = [ordered]@{}
    foreach ($key in $Fields.Keys) {
        foreach ($path in $Paths) {
            if ($key -eq $path -or $key.StartsWith("$path.") -or $key.StartsWith("$path[")) {
                $selected[$key] = $Fields[$key]
                break
            }
        }
    }
    $selected
}

function Compare-CmaClientFields {
    param([Parameter(Mandatory = $true)][System.Collections.IDictionary]$FieldsByClient)

    $labels = @($FieldsByClient.Keys)
    $allKeys = [System.Collections.Generic.SortedSet[string]]::new([StringComparer]::Ordinal)
    foreach ($label in $labels) { foreach ($key in $FieldsByClient[$label].Keys) { [void]$allKeys.Add([string]$key) } }
    $differences = [System.Collections.Generic.List[object]]::new()
    foreach ($key in $allKeys) {
        $values = [ordered]@{}
        foreach ($label in $labels) {
            $fields = $FieldsByClient[$label]
            $values[$label] = if ($fields.Contains($key)) { $fields[$key] } else { '<missing>' }
        }
        if (@($values.Values | Select-Object -Unique).Count -gt 1) {
            $differences.Add([pscustomobject]@{ Field = $key; Values = $values })
        }
    }
    ,$differences.ToArray()
}
