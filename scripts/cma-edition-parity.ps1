[CmdletBinding()]
param(
    [string]$CommitRange = '',
    [string]$RepositoryRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaEditionParity.Common.ps1')

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
}
Get-CmaEditionParityReport -RepositoryRoot $RepositoryRoot -CommitRange $CommitRange | ConvertTo-Json -Depth 12
