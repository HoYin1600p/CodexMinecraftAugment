[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$RepeatOf,
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Note,
    [string]$Task = '',
    [string]$CmaVersion = '',
    [string]$UpdateStatus = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../agent/AgentLog.Common.ps1')

$parsedId = [Guid]::Empty
if (-not [Guid]::TryParse($RepeatOf, [ref]$parsedId)) { throw "-RepeatOf must be a report id (GUID): $RepeatOf" }
$gapRoot = Join-Path (Get-CmaShadowWorkspace) 'logs/workflow-gaps'
$original = @(Get-ChildItem -LiteralPath $gapRoot -Recurse -File -Filter "$($parsedId.ToString()).json" -ErrorAction SilentlyContinue)
if ($original.Count -ne 1) { throw "Expected one workflow-gap report $RepeatOf under $gapRoot, found $($original.Count)." }
$report = Get-Content -LiteralPath $original[0].FullName -Raw | ConvertFrom-Json

$routes = @($report.attemptedRoutes | ForEach-Object { [string]$_ } | Where-Object { $_ })
if ($routes.Count -eq 0) { $routes = @('See the related report') }
$arguments = @{
    Task = if ($Task) { $Task } else { [string]$report.task }
    Phase = [string]$report.phase
    Category = [string]$report.category
    Expected = [string]$report.expected
    Actual = "Recurred on $([DateTime]::UtcNow.ToString('yyyy-MM-dd')): $Note"
    AttemptedRoutes = $routes
    CmaVersion = if ($CmaVersion) { $CmaVersion } else { [string]$report.cmaVersion }
    UpdateStatus = if ($UpdateStatus) { $UpdateStatus } else { "Repeat of $RepeatOf" }
    WindowsControl = [string]$report.windowsControl
    Workaround = [string]$report.workaround
    SuggestedCapability = [string]$report.suggestedCapability
    RelatedReportId = $parsedId.ToString()
}
& (Join-Path $PSScriptRoot 'Report-CmaWorkflowGap.ps1') @arguments
