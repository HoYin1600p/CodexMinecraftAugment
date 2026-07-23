[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('finding', 'source', 'decision', 'change', 'test', 'note', 'handoff')]
    [string]$Type,
    [Parameter(Mandatory = $true)][ValidateNotNullOrEmpty()][string]$Message,
    [string]$Reference = '',
    [string]$Details = ''
)

. (Join-Path $PSScriptRoot 'AgentLog.Common.ps1')

Write-CmaAgentEventInternal -Type $Type -Message $Message -Data @{
    reference = $Reference
    details = $Details
}
Write-Output "Recorded CMA agent event: $Type"
