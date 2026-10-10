[CmdletBinding()]
param()

if ($PSVersionTable.PSEdition -ne 'Core') {
    $pwsh = Get-Command pwsh -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -eq $pwsh) { throw 'Test-CmaAutomationConfig requires PowerShell 7 (pwsh) on PATH; it was not found.' }
    & $pwsh.Source -NoProfile -ExecutionPolicy Bypass -File $PSCommandPath
    exit $LASTEXITCODE
}

# Fixture-only test: every file lives in a temporary game root; no installed instance is touched.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repository = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$script = Join-Path $repository 'scripts/package/Set-CmaAutomationConfig.ps1'
function Get-ShadowTempDirectory {
    # Function scope: AgentLog.Common.ps1 must not replace this script's variables or resolvers.
    . (Join-Path $repository 'scripts/agent/AgentLog.Common.ps1')
    return Join-Path (Get-CmaShadowWorkspace -RepositoryRoot $repository) 'temp'
}
$workspace = Join-Path (Get-ShadowTempDirectory) ("cma-automation-test-" + [Guid]::NewGuid().ToString('N'))
$gameRoot = Join-Path $workspace 'minecraft'
$configPath = Join-Path $gameRoot 'config/cma/cma-client.toml'
$optionsPath = Join-Path $gameRoot 'options.txt'

function Assert-That { param([bool]$Condition, [string]$Message) if (-not $Condition) { throw $Message } }
function Assert-Refused {
    param([scriptblock]$Action, [string]$Pattern, [string]$Message)
    try { & $Action | Out-Null } catch {
        if ($_.Exception.Message -match $Pattern) { return }
        throw "$Message (unexpected error: $($_.Exception.Message))"
    }
    throw $Message
}
function New-Fixture {
    param([string]$Name, [string]$Toml)
    $root = Join-Path (Join-Path $workspace $Name) 'minecraft'
    $path = Join-Path $root 'config/cma/cma-client.toml'
    New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force | Out-Null
    if ($null -ne $Toml) { [System.IO.File]::WriteAllText($path, $Toml, [System.Text.UTF8Encoding]::new($false)) }
    return $root
}
$sleeper = $null
# Keep every runtime registry path inside the fixture; never resolve the real client runtime.
$previousCmaRuntimeRoot = $env:CMA_RUNTIME_ROOT
$env:CMA_RUNTIME_ROOT = Join-Path $workspace 'cma-client-runtime'
. (Join-Path $repository 'scripts/cma-runtime-paths.ps1')

try {
    # Commented [bridge] header: updated in place, no duplicate table.
    $commentedRoot = New-Fixture 'commented' "[bridge] # loopback bridge`n`tenabled = false # off`n`tport = 47653`n"
    $null = & $script -GameRoot $commentedRoot
    $commented =[System.IO.File]::ReadAllText((Join-Path $commentedRoot 'config/cma/cma-client.toml'))
    Assert-That (([regex]::Matches($commented, '\[bridge\]')).Count -eq 1) 'A commented [bridge] header produced a duplicate table.'
    Assert-That ($commented -match 'enabled = true # off' -and $commented -match 'autoArmOnStart = true' -and $commented -match 'port = 47653') 'Commented header section was not updated in place.'

    # Duplicate target table or key: refused, file untouched.
    foreach ($case in @(
            @{ name = 'duplicate-table'; toml = "[bridge]`n`tenabled = false`n[bridge]`n`tport = 1`n" },
            @{ name = 'duplicate-key'; toml = "[bridge]`n`tenabled = false`n`tenabled = true`n" },
            @{ name = 'dotted-key'; toml = "bridge.enabled = false`n[general]`n`tx = 1`n" },
            @{ name = 'malformed-key'; toml = "[bridge]`n`tautoArmOnStart`n" })) {
        $root = New-Fixture $case.name $case.toml
        Assert-Refused { & $script -GameRoot $root } 'Ambiguous TOML|Malformed TOML' "Ambiguous $($case.name) configuration was accepted."
        Assert-That ([System.IO.File]::ReadAllText((Join-Path $root 'config/cma/cma-client.toml')) -eq $case.toml) "Refused $($case.name) configuration was modified."
        Assert-That (-not (Test-Path -LiteralPath (Join-Path $root 'options.txt'))) "Refused $($case.name) run wrote options.txt."
    }

    # Real registry schema (processId/processStartedAt/gameRoot, no processActive) naming a live PID: refused.
    $liveRoot = New-Fixture 'registered-live' "[bridge]`n`tenabled = false`n"
    $registryPath = Get-CmaRuntimeRegistryPath -GameRoot $liveRoot
    Assert-That ([System.IO.Path]::GetFullPath($registryPath).StartsWith($workspace, [StringComparison]::OrdinalIgnoreCase)) "Registry path escapes the fixture: $registryPath"
    New-Item -ItemType Directory -Path (Split-Path -Parent $registryPath) -Force | Out-Null
    $self = Get-Process -Id $PID
    [System.IO.File]::WriteAllText($registryPath, ([ordered]@{
        schemaVersion = 1; processId = $PID; processStartedAt = $self.StartTime.ToUniversalTime().ToString('o'); gameRoot = $liveRoot
    } | ConvertTo-Json), [System.Text.UTF8Encoding]::new($false))
    Assert-Refused { & $script -GameRoot $liveRoot } 'instance is running' 'A live registered PID was not refused.'

    # Running client that has not written a registry yet: found by its command line naming the game root.
    $earlyRoot = New-Fixture 'pre-registry' "[bridge]`n`tenabled = false`n"
    $hostExecutable = (Get-Process -Id $PID).Path
    $hiddenWindow = if ([OperatingSystem]::IsWindows()) { @{ WindowStyle = 'Hidden' } } else { @{} }
    $sleeper = Start-Process -FilePath $hostExecutable @hiddenWindow -PassThru `
        -ArgumentList "-NoProfile -Command `"Start-Sleep -Seconds 60 # $earlyRoot`""
    Start-Sleep -Milliseconds 500
    $hostName = [System.IO.Path]::GetFileName($hostExecutable)
    Assert-Refused { & $script -GameRoot $earlyRoot -AdditionalProcessNames $hostName } 'client for this instance is running|cannot establish whether' 'A running pre-registry client was not refused.'
    Assert-That ([System.IO.File]::ReadAllText((Join-Path $earlyRoot 'config/cma/cma-client.toml')) -eq "[bridge]`n`tenabled = false`n") 'A refused running instance was modified.'

    # Prefix siblings of the running client (instance 'pre' vs 'pre-registry', game root 'mine' vs 'minecraft') are not it.
    foreach ($sibling in @(
            (New-Fixture 'pre' "[bridge]`n`tenabled = false`n"),
            (Join-Path (Split-Path -Parent $earlyRoot) 'mine'))) {
        New-Item -ItemType Directory -Path $sibling -Force | Out-Null
        $siblingResult = (& $script -GameRoot $sibling -AdditionalProcessNames $hostName) | ConvertFrom-Json
        Assert-That $siblingResult.changed "A prefix sibling of a running instance was wrongly refused: $sibling"
    }
    # Stop only this test's own fixture sleeper before the config-only flow.
    Stop-Process -Id $sleeper.Id -Force -ErrorAction SilentlyContinue
    $null = $sleeper.WaitForExit(5000)

    New-Item -ItemType Directory -Path (Split-Path -Parent $configPath) -Force | Out-Null
    $toml = "[general]`r`n`tenabled = true`r`n`r`n[bridge]`r`n`t#Start the bridge.`r`n`tenabled = false`r`n`tport = 47653`r`n`tautoArmOnStart = false`r`n`r`n[observations]`r`n`tenabled = true`r`n"
    $options = "version:2975`r`nfov:0.0`r`npauseOnLostFocus:true`r`nkey_key.jump:key.keyboard.space`r`n"
    [System.IO.File]::WriteAllText($configPath, $toml, [System.Text.UTF8Encoding]::new($false))
    [System.IO.File]::WriteAllText($optionsPath, $options, [System.Text.UTF8Encoding]::new($false))

    $preview = (& $script -GameRoot $gameRoot -DryRun) | ConvertFrom-Json
    Assert-That $preview.dryRun 'Dry run was not reported.'
    Assert-That (-not $preview.changed) 'Dry run reported a change.'
    Assert-That (@($preview.pending).Count -eq 2) 'Dry run did not list both pending files.'
    Assert-That ([System.IO.File]::ReadAllText($configPath) -eq $toml) 'Dry run modified the TOML config.'
    Assert-That ([System.IO.File]::ReadAllText($optionsPath) -eq $options) 'Dry run modified options.txt.'
    Assert-That (-not (Test-Path -LiteralPath (Join-Path $gameRoot '.cma-backups'))) 'Dry run created a backup.'
    Assert-That (-not $preview.tokenPresent) 'Fixture unexpectedly has a token.'
    Assert-That ([string]$preview.guidance -match 'Launch the instance once') 'Missing-token guidance is not actionable.'

    $applied = (& $script -GameRoot $gameRoot) | ConvertFrom-Json
    Assert-That $applied.changed 'Preparation did not apply changes.'
    Assert-That (@($applied.backups).Count -eq 2) 'Changed files were not backed up.'
    Assert-That ([System.IO.File]::ReadAllText((@($applied.backups) | Where-Object { $_ -like '*options.txt' })) -eq $options) 'options.txt backup differs from the original.'
    $newToml = [System.IO.File]::ReadAllText($configPath)
    Assert-That ($newToml -match '(?ms)\[bridge\].*?enabled = true.*?autoArmOnStart = true.*?\[observations\]') 'Bridge keys were not enabled in their section.'
    Assert-That ($newToml -match '(?ms)\[general\]\s*enabled = true') 'An unrelated section changed.'
    Assert-That ($newToml -match 'port = 47653' -and $newToml -match '#Start the bridge\.') 'Unrelated bridge fields or comments were lost.'
    Assert-That ($newToml -match '(?ms)\[observations\]\s*enabled = true') 'The observations section changed.'
    Assert-That ($newToml.Contains("`r`n")) 'CRLF line endings were not preserved.'
    $newOptions = [System.IO.File]::ReadAllText($optionsPath)
    Assert-That ($newOptions -eq $options.Replace('pauseOnLostFocus:true', 'pauseOnLostFocus:false')) 'options.txt changed beyond pauseOnLostFocus.'
    Assert-That (-not (Test-Path -LiteralPath (Join-Path $gameRoot 'config/cma/bridge-token.txt'))) 'Preparation fabricated a bridge token.'

    $again = (& $script -GameRoot $gameRoot) | ConvertFrom-Json
    Assert-That (-not $again.changed -and @($again.pending).Count -eq 0 -and @($again.backups).Count -eq 0) 'Preparation is not idempotent.'
    Assert-That ([System.IO.File]::ReadAllText($configPath) -eq $newToml) 'A repeated run rewrote the TOML config.'

    $fresh = Join-Path $workspace 'fresh'
    New-Item -ItemType Directory -Path $fresh -Force | Out-Null
    $created = (& $script -GameRoot $fresh) | ConvertFrom-Json
    Assert-That $created.changed 'Missing config files were not created.'
    Assert-That ([System.IO.File]::ReadAllText((Join-Path $fresh 'config/cma/cma-client.toml')) -match '(?ms)\[bridge\]\s*enabled = true\s*autoArmOnStart = true') 'A new bridge section was not written.'
    Assert-That ([System.IO.File]::ReadAllText((Join-Path $fresh 'options.txt')).Trim() -eq 'pauseOnLostFocus:false') 'A new options.txt was not written.'

    Write-Output 'CMA automation config test passed.'
} finally {
    if ($null -ne $sleeper) {
        # Only the fixture sleeper this test started; never a real client.
        if (-not $sleeper.HasExited) { Stop-Process -Id $sleeper.Id -Force -ErrorAction SilentlyContinue }
        $sleeper.Dispose()
    }
    if ($null -eq $previousCmaRuntimeRoot) {
        Remove-Item Env:CMA_RUNTIME_ROOT -ErrorAction SilentlyContinue
    } else {
        $env:CMA_RUNTIME_ROOT = $previousCmaRuntimeRoot
    }
    Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
}
