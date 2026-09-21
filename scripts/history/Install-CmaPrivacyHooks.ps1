[CmdletBinding()]
param([string]$RepositoryRoot = '')
$ErrorActionPreference = 'Stop'
$root = if ($RepositoryRoot) { (Resolve-Path -LiteralPath $RepositoryRoot).Path } else { (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path }
$existing = (& git -C $root config --get core.hooksPath | Out-String).Trim()
if ($existing -and $existing -ne '.githooks') { throw 'Existing Git hooks are configured. Integrate the CMA privacy checks without replacing those hooks.' }
& git -C $root config --local core.hooksPath .githooks
if ($LASTEXITCODE -ne 0) { throw 'Privacy hook installation failed.' }
Write-Output 'Installed local pre-commit/pre-push private-history safeguards.'
