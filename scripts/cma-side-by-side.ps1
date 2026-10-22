[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string[]]$Client,
    [Parameter(Mandatory = $true)][string]$StepsPath,
    [string]$OutputDirectory = '',
    [switch]$ContinueOnMismatch
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaSideBySide.Common.ps1')
. (Join-Path $PSScriptRoot 'cma-parameters.ps1')
# Under pwsh -File "a|tokenA|urlA,b|tokenB|urlB" arrives as one string.
$Client = @(Split-CmaListParameter $Client)

$cli = Join-Path $PSScriptRoot 'cma-cli.ps1'
$clients = @($Client | ForEach-Object { ConvertFrom-CmaSideBySideClient -Specification $_ })
if ($clients.Count -lt 2) { throw 'Side-by-side comparison needs at least two clients.' }
if (@($clients.Label | Select-Object -Unique).Count -ne $clients.Count) { throw 'Client labels must be unique.' }
$steps = Read-CmaSideBySideSteps -Path $StepsPath
if ($OutputDirectory) { New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null }

function Invoke-CmaClientStep {
    param($Target, $Step)

    $arguments = if ($null -ne $Step.PSObject.Properties['arguments']) { $Step.arguments | ConvertTo-Json -Depth 32 -Compress } else { '{}' }
    $timeout = if ($null -ne $Step.PSObject.Properties['timeoutTicks']) { [int]$Step.timeoutTicks } else { 2400 }
    $raw = & $cli invoke -Action $Step.action -ArgumentsJson $arguments -TimeoutTicks $timeout -BaseUrl $Target.BaseUrl -TokenFile $Target.TokenFile -Compact
    $raw | ConvertFrom-Json -Depth 64
}

function Save-CmaClientScreenshot {
    param($Target, [string]$Filename, [string]$Destination)

    $listing = & $cli artifacts -Category screenshots -Limit 64 -BaseUrl $Target.BaseUrl -TokenFile $Target.TokenFile | ConvertFrom-Json -Depth 16
    $artifact = @($listing.artifacts) | Where-Object relativePath -eq $Filename | Select-Object -First 1
    if ($null -eq $artifact) { throw "Screenshot $Filename is not listed by client $($Target.Label)" }
    & $cli artifact -ArtifactId $artifact.id -OutputPath $Destination -BaseUrl $Target.BaseUrl -TokenFile $Target.TokenFile | Out-Null
    $Destination
}

$report = [System.Collections.Generic.List[object]]::new()
$stepNumber = 0
foreach ($step in $steps) {
    $stepNumber++
    $name = if ($null -ne $step.PSObject.Properties['name']) { [string]$step.name } else { "$($step.action)" }
    $compare = 'data'
    if ($null -ne $step.PSObject.Properties['compare']) { $compare = $step.compare }
    $mode = if ($compare -is [array]) { 'fields' } else { [string]$compare }
    $ignore = @($script:CmaSideBySideDefaultIgnore)
    if ($null -ne $step.PSObject.Properties['ignore']) { $ignore += @($step.ignore) }

    $results = [ordered]@{}
    $fieldsByClient = [ordered]@{}
    $screenshots = [ordered]@{}
    foreach ($target in $clients) {
        $result = Invoke-CmaClientStep -Target $target -Step $step
        $data = if ($null -ne $result.PSObject.Properties['data']) { $result.data } else { $null }
        $results[$target.Label] = [ordered]@{ status = [string]$result.status; message = [string]$result.message }
        $fields = [ordered]@{ status = [string]$result.status }
        if ($mode -eq 'data' -or $mode -eq 'fields') {
            $flattened = Remove-CmaIgnoredFields -Fields (Get-CmaFlattenedFields -Value (ConvertTo-CmaComparable -Value $data) -Prefix 'data') -Ignore $ignore
            if ($mode -eq 'fields') { $flattened = Select-CmaComparedFields -Fields $flattened -Paths @($compare | ForEach-Object { "data.$_" }) }
            foreach ($entry in $flattened.GetEnumerator()) { $fields[$entry.Key] = $entry.Value }
        }
        $fieldsByClient[$target.Label] = $fields
        if ($step.action -eq 'screenshot' -and $OutputDirectory -and $result.status -eq 'SUCCEEDED') {
            $destination = Join-Path $OutputDirectory ('{0:D2}-{1}-{2}.png' -f $stepNumber, ($name -replace '[^A-Za-z0-9_-]', '_'), $target.Label)
            $screenshots[$target.Label] = Save-CmaClientScreenshot -Target $target -Filename $result.data.filename -Destination $destination
        }
    }

    $differences = if ($mode -eq 'none') { @() } else { Compare-CmaClientFields -FieldsByClient $fieldsByClient }
    $entry = [ordered]@{
        step = $stepNumber
        name = $name
        action = [string]$step.action
        match = (@($differences).Count -eq 0)
        results = $results
        differences = @($differences)
    }
    if ($screenshots.Count -gt 0) { $entry['screenshots'] = $screenshots }
    $report.Add([pscustomobject]$entry)
    if (-not $entry.match -and -not $ContinueOnMismatch) { break }
}

$mismatched = @($report | Where-Object { -not $_.match }).Count
[ordered]@{
    schemaVersion = 1
    clients = @($clients.Label)
    stepsRun = $report.Count
    stepsDeclared = @($steps).Count
    mismatched = $mismatched
    steps = $report.ToArray()
} | ConvertTo-Json -Depth 32
if ($mismatched -gt 0) { exit 2 }
