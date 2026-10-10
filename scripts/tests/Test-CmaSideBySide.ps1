[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../CmaSideBySide.Common.ps1')

function Assert-True {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}

function Get-ComparedFields {
    param([string]$Json, [string[]]$Ignore = $script:CmaSideBySideDefaultIgnore)
    $value = ConvertTo-CmaComparable -Value ($Json | ConvertFrom-Json -Depth 32)
    Remove-CmaIgnoredFields -Fields (Get-CmaFlattenedFields -Value $value -Prefix 'data') -Ignore $Ignore
}

$client = ConvertFrom-CmaSideBySideClient -Specification 'fabric|/tmp/token.txt|http://127.0.0.1:47661'
Assert-True ($client.Label -eq 'fabric' -and $client.BaseUrl -eq 'http://127.0.0.1:47661') 'A valid client specification must parse.'
foreach ($invalid in 'fabric|token', 'bad label|t|http://127.0.0.1:1', 'fabric|t|http://192.168.1.2:47661') {
    $rejected = $false
    try { ConvertFrom-CmaSideBySideClient -Specification $invalid | Out-Null } catch { $rejected = $true }
    Assert-True $rejected "Client specification must be rejected: $invalid"
}

$fabric = Get-ComparedFields '{"block":{"id":"tilled_trails:sand_layer","properties":{"layers":"2"}},"sha256":"aa","player":{"name":"Player1","yaw":-180.00004}}'
$neoforge = Get-ComparedFields '{"player":{"yaw":-180.0,"name":"Player2"},"sha256":"bb","block":{"properties":{"layers":"2"},"id":"tilled_trails:sand_layer"}}'
$same = Compare-CmaClientFields -FieldsByClient ([ordered]@{ fabric = $fabric; neoforge = $neoforge })
Assert-True (@($same).Count -eq 0) 'Key order, rounding noise, hashes and player names must not count as differences.'
Assert-True ($fabric.Contains('data.block.id')) 'Nested fields must flatten to dotted paths.'

$neoforgeDiffers = Get-ComparedFields '{"block":{"id":"tilled_trails:sand_layer","properties":{"layers":"3"}},"extra":[1,2]}'
$different = Compare-CmaClientFields -FieldsByClient ([ordered]@{ fabric = $fabric; neoforge = $neoforgeDiffers })
$fields = @($different | ForEach-Object { $_.Field })
Assert-True ('data.block.properties.layers' -in $fields) 'A different property value must be reported.'
Assert-True ('data.extra[0]' -in $fields) 'A field present on only one client must be reported.'
Assert-True ((@($different | Where-Object Field -eq 'data.extra[0]')[0].Values.fabric) -eq '<missing>') 'Missing fields must be labelled.'

$selected = Select-CmaComparedFields -Fields $fabric -Paths @('data.block')
Assert-True ($selected.Contains('data.block.id') -and -not $selected.Contains('data.player.yaw')) 'Field selection must keep only the listed subtrees.'

$stepsPath = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-side-by-side-' + [Guid]::NewGuid().ToString('N') + '.json')
try {
    Set-Content -LiteralPath $stepsPath -Value '{"steps":[{"action":"wait","arguments":{"ticks":1},"compare":"status"},{"action":"world.inspect.block","compare":["id"]}]}'
    Assert-True (@(Read-CmaSideBySideSteps -Path $stepsPath).Count -eq 2) 'A valid step file must load.'
    Set-Content -LiteralPath $stepsPath -Value '{"steps":[{"action":"wait","compare":"everything"}]}'
    $rejected = $false
    try { Read-CmaSideBySideSteps -Path $stepsPath | Out-Null } catch { $rejected = $true }
    Assert-True $rejected 'An unknown compare mode must be rejected.'
} finally {
    if (Test-Path -LiteralPath $stepsPath) { [System.IO.File]::Delete($stepsPath) }
}

Write-Output 'CMA side-by-side comparison tests passed.'
