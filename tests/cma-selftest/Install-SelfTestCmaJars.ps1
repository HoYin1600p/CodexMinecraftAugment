<#
.SYNOPSIS
    Installs freshly built CMA complete JARs into CMA* Prism test instances.
.DESCRIPTION
    Reads targets.json, verifies every target instance name begins with 'CMA'
    and that each built CMA JAR exists (and is not a -slim JAR), then installs
    it using scripts/cma-instance.ps1 install-mod.
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory = $true)]
    [string]$Config,
    [string[]]$Targets = @(),
    [string]$PrismRoot = '',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$cmaInstance = Join-Path $repoRoot 'scripts/cma-instance.ps1'

function Expand-PathVars([string]$Value) {
    if ([string]::IsNullOrWhiteSpace($Value)) { return '' }
    $out = [regex]::Replace($Value, '\$\{env:([A-Za-z_][A-Za-z0-9_]*)\}', {
        param($m) [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
    })
    return [Environment]::ExpandEnvironmentVariables($out)
}

$cfg = Get-Content -LiteralPath $Config -Raw | ConvertFrom-Json
$filter = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

foreach ($prop in $cfg.targets.PSObject.Properties) {
    $tid = $prop.Name
    if ($filter.Count -gt 0 -and ($filter -notcontains $tid)) { continue }
    $t = $prop.Value
    $inst = [string]$t.instance
    if ($inst -notlike 'CMA*') {
        throw "Refusing to modify non-CMA instance '$inst' for target '$tid'."
    }
    $jar = Expand-PathVars ([string]$t.cmaJar)
    if ([string]::IsNullOrWhiteSpace($jar) -or -not (Test-Path -LiteralPath $jar)) {
        Write-Warning "[$tid] Built CMA JAR missing, skipping: $jar"
        continue
    }
    if ((Split-Path -Leaf $jar) -like '*-slim.jar') {
        throw "Refusing to install slim JAR: $jar"
    }
    if ($DryRun) {
        Write-Host "[$tid] DRY-RUN install $jar -> '$inst'"
        continue
    }
    Write-Host "[$tid] Installing $(Split-Path -Leaf $jar) -> '$inst'..."
    $argsList = @('install-mod', '-InstanceName', $inst, '-Jar', $jar, '-Match', 'CodexMinecraftAugment-*.jar')
    if (-not [string]::IsNullOrWhiteSpace($PrismRoot)) { $argsList += @('-PrismRoot', $PrismRoot) }
    & pwsh -NoProfile -File $cmaInstance @argsList | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "[$tid] cma-instance.ps1 install-mod failed (exit $LASTEXITCODE)"
    }
}
Write-Host "Install-SelfTestCmaJars complete."
