[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$InstanceName,
    [string]$RepositoryRoot = '',
    [string]$PrismRoot = '',
    # Install this jar instead of the manifest build that matches the instance. It must still be a build the
    # manifest lists (hash check) and, unless -Force, fit the instance's loader and Minecraft version.
    [string]$JarPath = '',
    # With -JarPath: skip only the loader/Minecraft-version fit check (the manifest hash check always applies).
    [switch]$Force,
    [switch]$DryRun,
    # Explicit opt-in for an isolated automation instance; see Set-CmaAutomationConfig.ps1. Never implied.
    [switch]$PrepareAutomation
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaPackage.Common.ps1')
. (Join-Path $PSScriptRoot 'CmaEditionJars.Common.ps1')

$root = Get-CmaRepositoryRoot -RepositoryRoot $RepositoryRoot
$manifest = Get-CmaPackageManifest -RepositoryRoot $root
. (Join-Path $root 'scripts/cma-platform.ps1')
. (Join-Path $root 'scripts/cma-game-process.ps1')
if ([string]::IsNullOrWhiteSpace($PrismRoot)) { $PrismRoot = Get-CmaDefaultPrismRoot }

$resolved = (& (Join-Path $root 'scripts\prism-codex.ps1') resolve -Instance $InstanceName -PrismRoot $PrismRoot) | ConvertFrom-Json
$instance = $resolved.instance
$target = Get-CmaInstanceTarget -Instance $instance
$identity = [ordered]@{ minecraftVersion = [string]$target.minecraftVersion; loader = [string]$target.loader }

# The build for this instance: the manifest edition with the exact Minecraft version and loader, or the explicit jar.
if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $edition = Find-CmaEdition -Manifest $manifest -MinecraftVersion $target.minecraftVersion -Loader $target.loader
    if ($null -eq $edition) {
        # Not a failure: other instances still update. The reason names the builds that do exist.
        [ordered]@{
            installed = $false; current = $false; skipped = $true; result = 'skipped'; instance = $instance.name
            minecraftVersion = $identity.minecraftVersion; loader = $identity.loader; loaderUid = [string]$target.loaderUid
            reason = (Get-CmaNoEditionReason -Manifest $manifest -Target $target)
            available = @(Get-CmaManifestEditions -Manifest $manifest | ForEach-Object { Get-CmaEditionLabel $_ })
        } | ConvertTo-Json -Depth 20
        return
    }
    $jar = Get-CmaEditionJar -RepositoryRoot $root -Edition $edition
} else {
    $jar = Get-Item -LiteralPath $JarPath -ErrorAction Stop
    if ($jar.Name -match '-slim\.jar$') { throw 'Refusing to install the slim CMA JAR.' }
    $explicitHash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $edition = @(Get-CmaManifestEditions -Manifest $manifest | Where-Object { $_.sha256 -eq $explicitHash }) | Select-Object -First 1
    if ($null -eq $edition) { throw 'CMA JAR hash does not match the package manifest.' }
    if (-not $Force) {
        $fit = Test-CmaJarFitsInstance -Metadata (Get-CmaJarMetadata -Path $jar.FullName) -Target $target
        if (-not $fit.ok) { throw "Refusing to install $($jar.Name) into '$($instance.name)': $($fit.reason). Pass -Force to override." }
    }
}
$sourceHash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
$identity.jar = $jar.Name

# The shared resolver (cma-game-process.ps1), re-checked here so a stale or recycled registry PID never counts and a
# client that crashed before its bridge started (old registry, live JVM) is still refused.
$game = Get-CmaPrismRecordGameProcess -Instance $instance
if ($game.running) { throw "Refusing to replace CMA while '$($instance.name)' is running (PID $($game.processId))." }
$historyScript = Join-Path $root 'scripts\history\Register-CmaInstanceHistory.ps1'
function Invoke-AutomationPreparation {
    param([bool]$Preview)
    if (-not $PrepareAutomation) { return $null }
    return (& (Join-Path $PSScriptRoot 'Set-CmaAutomationConfig.ps1') -GameRoot ([string]$instance.gameRoot) -DryRun:$Preview) | ConvertFrom-Json
}
$mods = Join-Path ([string]$instance.gameRoot) 'mods'
# Any CMA jar of any edition is replaced: by file name, or by mod id "cma" for a renamed copy.
$existing = @(Get-ChildItem -LiteralPath $mods -File -ErrorAction SilentlyContinue | Where-Object {
        $_.Name -match '^CodexMinecraftAugment-.*\.jar(?:\.disabled)?$' -or
        ($_.Name -match '\.jar(?:\.disabled)?$' -and (Get-CmaJarMetadata -Path $_.FullName).modId -ieq 'cma')
    })
$enabled = @($existing | Where-Object { $_.Name -match '\.jar$' -and $_.Name -notmatch '\.disabled$' })
$warnings = @(Get-CmaMissingRequirements -ModsDirectory $mods -Edition $edition)
foreach ($warning in $warnings) { Write-Warning $warning }
if ($enabled.Count -eq 1 -and (Get-FileHash -LiteralPath $enabled[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sourceHash) {
    $history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root -DryRun:$DryRun) | ConvertFrom-Json
    $automation = Invoke-AutomationPreparation ([bool]$DryRun)
    $out = [ordered]@{ installed = $false; dryRun = [bool]$DryRun; current = $true; skipped = $false; result = 'current'; instance = $instance.name }
    foreach ($key in $identity.Keys) { $out[$key] = $identity[$key] }
    $out.path = $enabled[0].FullName; $out.sha256 = $sourceHash; $out.warnings = $warnings; $out.history = $history; $out.automation = $automation
    $out | ConvertTo-Json -Depth 20
    return
}

$destination = Join-Path $mods $jar.Name
$backup = Join-Path $mods ('.cma-backups\' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssfffZ'))
if ($DryRun) {
    $history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root -DryRun) | ConvertFrom-Json
    $automation = Invoke-AutomationPreparation $true
    $out = [ordered]@{ installed = $false; dryRun = $true; current = $false; skipped = $false; result = 'dry-run'; instance = $instance.name }
    foreach ($key in $identity.Keys) { $out[$key] = $identity[$key] }
    $out.source = $jar.FullName; $out.destination = $destination; $out.backup = $backup
    $out.existing = @($existing | ForEach-Object { $_.FullName }); $out.warnings = $warnings; $out.history = $history; $out.automation = $automation
    $out | ConvertTo-Json -Depth 20
    return
}

$moved = @()
try {
    New-Item -ItemType Directory -Path $mods -Force | Out-Null
    New-Item -ItemType Directory -Path $backup -Force | Out-Null
    foreach ($file in $existing) {
        $targetPath = Join-Path $backup $file.Name
        Move-Item -LiteralPath $file.FullName -Destination $targetPath -Force
        $moved += $targetPath
    }
    Copy-Item -LiteralPath $jar.FullName -Destination $destination -Force
    $destinationHash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($destinationHash -ne $sourceHash) { throw 'Deployed CMA JAR hash mismatch.' }
    $active = @(Get-ChildItem -LiteralPath $mods -Filter 'CodexMinecraftAugment-*.jar' -File)
    if ($active.Count -ne 1) { throw "Expected exactly one active CMA JAR, found $($active.Count)." }
} catch {
    if (Test-Path -LiteralPath $destination -PathType Leaf) { Remove-Item -LiteralPath $destination -Force -ErrorAction SilentlyContinue }
    foreach ($file in $moved) {
        if (Test-Path -LiteralPath $file -PathType Leaf) { Move-Item -LiteralPath $file -Destination $mods -Force -ErrorAction SilentlyContinue }
    }
    throw
}

$history = (& $historyScript -GameRoot ([string]$instance.gameRoot) -RepositoryRoot $root) | ConvertFrom-Json
$automation = Invoke-AutomationPreparation $false
$out = [ordered]@{ installed = $true; current = $true; skipped = $false; result = 'installed'; instance = $instance.name }
foreach ($key in $identity.Keys) { $out[$key] = $identity[$key] }
$out.path = $destination; $out.backup = $backup; $out.sha256 = $sourceHash; $out.replaced = @($existing | ForEach-Object { $_.Name })
$out.warnings = $warnings; $out.history = $history; $out.automation = $automation
$out | ConvertTo-Json -Depth 20
