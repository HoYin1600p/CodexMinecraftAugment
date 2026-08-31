[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('complete', 'partial', 'blocked')]
    [string]$Outcome,
    [Parameter(Mandatory = $true)]
    [string]$Summary,
    [string]$RepositoryRoot = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
    $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
} else {
    $RepositoryRoot = (Resolve-Path $RepositoryRoot).Path
}

& (Join-Path $RepositoryRoot 'scripts\agent\Close-CmaAgentSession.ps1') -Outcome $Outcome -Summary $Summary
