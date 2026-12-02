<#
.SYNOPSIS
    Zero-launch Prism instance preflight for CMA bulk-testing suites.
.DESCRIPTION
    Checks every configured Prism instance without launching Minecraft:
      - instance folder, instance.cfg, and .minecraft/mods exist
      - non-empty CodexMinecraftAugment-*.jar installed in mods/
      - config/cma/cma-client.toml has [bridge] enabled = true and a valid port
      - bridge port is unique across ALL Prism instances on this machine
      - no unrelated process is listening on that bridge port
      - running Prism Launcher has discovered the instance (-Fix nudges a rescan)
      - optional target mod JAR path exists on disk
    Exit code 0 when all instances pass; 1 when any instance fails.
.EXAMPLE
    pwsh -NoProfile -File Test-BulkInstances.ps1 -Config "$env:WORKSPACES/MyMod/harness/targets.json" -Fix
.EXAMPLE
    pwsh -NoProfile -File Test-BulkInstances.ps1 -Instances "CMA Test 1.20.1 - Fabric","CMA Test 1.21.1 - NeoForge"
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$Config = '',
    [string[]]$Targets = @(),
    [string[]]$Instances = @(),
    [switch]$Fix,
    [string]$Jar = '',
    [string]$PrismRoot = '',
    [switch]$Json
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    if ($IsLinux -or $IsMacOS) {
        $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path $HOME '.local/share' }
        $PrismRoot = Join-Path $xdg 'PrismLauncher'
    } else {
        $PrismRoot = Join-Path $env:APPDATA 'PrismLauncher'
    }
}

$instRoot = Join-Path $PrismRoot 'instances'

# Build list of @{ Target; Instance; Jar } entries from -Config and/or -Instances
$entries = [System.Collections.ArrayList]::new()
if (-not [string]::IsNullOrWhiteSpace($Config)) {
    if (-not (Test-Path -LiteralPath $Config)) {
        throw "Config file not found: $Config"
    }
    $cfg = Get-Content -LiteralPath $Config -Raw | ConvertFrom-Json
    $jarBase = ''
    if ($cfg.PSObject.Properties['jarDir'] -and $cfg.jarDir) {
        $jarBase = [Environment]::ExpandEnvironmentVariables([string]$cfg.jarDir)
    }
    $targetFilter = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    foreach ($prop in $cfg.targets.PSObject.Properties) {
        $tid = $prop.Name
        if ($targetFilter.Count -gt 0 -and ($targetFilter -notcontains $tid)) { continue }
        $t = $prop.Value
        $jarPath = ''
        if ($t.PSObject.Properties['jarPath'] -and $t.jarPath) {
            $jarPath = [Environment]::ExpandEnvironmentVariables([string]$t.jarPath)
        } elseif ($t.PSObject.Properties['jar'] -and $t.jar) {
            $jarPath = if ($jarBase) { Join-Path $jarBase ([string]$t.jar) } else { [string]$t.jar }
        }
        $null = $entries.Add([pscustomobject]@{
            Target   = $tid
            Instance = [string]$t.instance
            Jar      = $jarPath
        })
    }
}

$flatInstances = @($Instances | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
foreach ($instName in $flatInstances) {
    $null = $entries.Add([pscustomobject]@{
        Target   = $instName
        Instance = $instName
        Jar      = $Jar
    })
}

if ($entries.Count -eq 0) {
    throw 'Provide -Config <targets.json> and/or -Instances <name1,name2>.'
}

function Get-BridgeInfo([string]$TomlPath) {
    $info = @{ Enabled = $false; Port = 0 }
    if (-not (Test-Path -LiteralPath $TomlPath)) { return $info }
    $section = ''
    foreach ($line in Get-Content -LiteralPath $TomlPath) {
        if ($line -match '^\s*\[(.+)\]') { $section = $Matches[1].Trim(); continue }
        if ($section -ne 'bridge') { continue }
        if ($line -match '^\s*enabled\s*=\s*(true|false)') { $info.Enabled = ($Matches[1] -eq 'true') }
        elseif ($line -match '^\s*port\s*=\s*(\d+)') { $info.Port = [int]$Matches[1] }
    }
    return $info
}

function Get-AllPrismPorts([string]$Root) {
    $map = @{}
    if (-not (Test-Path -LiteralPath $Root)) { return $map }
    foreach ($d in Get-ChildItem -LiteralPath $Root -Directory -ErrorAction SilentlyContinue) {
        $b = Get-BridgeInfo (Join-Path $d.FullName '.minecraft/config/cma/cma-client.toml')
        if ($b.Port -gt 0) {
            if (-not $map.ContainsKey($b.Port)) { $map[$b.Port] = @() }
            $map[$b.Port] += $d.Name
        }
    }
    return $map
}

function Test-PrismDiscovered([string]$Name) {
    if (-not (Get-Process -Name 'prismlauncher' -ErrorAction SilentlyContinue)) { return $true }
    $log = Join-Path $PrismRoot 'logs/PrismLauncher-0.log'
    if (-not (Test-Path -LiteralPath $log)) { return $true }
    $fs = [System.IO.File]::Open($log, 'Open', 'Read', 'ReadWrite, Delete')
    try { $text = [System.IO.StreamReader]::new($fs).ReadToEnd() } finally { $fs.Dispose() }
    return ($text.Contains("Found instance ID `"$Name`"") -or $text.Contains("Loaded instance `"$Name`""))
}

function Test-PortInUseByOther([int]$Port, [string]$InstanceName) {
    if ($IsLinux -or $IsMacOS) {
        try {
            $client = [System.Net.Sockets.TcpClient]::new()
            $iar = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
            $connected = $iar.AsyncWaitHandle.WaitOne(150) -and $client.Connected
            $client.Close()
            if (-not $connected) { return $null }
            return "port $Port is already accepting connections"
        } catch { return $null }
    }
    $listening = @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
    if ($listening.Count -eq 0) { return $null }
    $running = [bool](Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*$InstanceName*" })
    if (-not $running) {
        return "port $Port is in use by PID $($listening[0].OwningProcess) while instance is not running"
    }
    return $null
}

$allPorts = Get-AllPrismPorts $instRoot
$failed = 0
$results = [System.Collections.ArrayList]::new()

foreach ($entry in $entries) {
    $name = $entry.Instance
    $dir = Join-Path $instRoot $name
    $problems = [System.Collections.ArrayList]::new()
    $notes = [System.Collections.ArrayList]::new()

    if (-not (Test-Path -LiteralPath (Join-Path $dir 'instance.cfg'))) {
        $null = $problems.Add('missing instance.cfg')
    }
    $modsDir = Join-Path $dir '.minecraft/mods'
    if (-not (Test-Path -LiteralPath $modsDir)) {
        $null = $problems.Add('missing .minecraft/mods')
    } else {
        $cma = @(Get-ChildItem -LiteralPath $modsDir -Filter 'CodexMinecraftAugment-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Length -gt 0 })
        if ($cma.Count -eq 0) {
            $null = $problems.Add('CMA jar missing in mods/')
        } else {
            $null = $notes.Add($cma[0].Name)
        }
    }

    $b = Get-BridgeInfo (Join-Path $dir '.minecraft/config/cma/cma-client.toml')
    if (-not $b.Enabled) { $null = $problems.Add('bridge not enabled in cma-client.toml') }
    if ($b.Port -le 0) {
        $null = $problems.Add('no bridge port in cma-client.toml')
    } else {
        $others = @($allPorts[$b.Port] | Where-Object { $_ -ne $name })
        if ($others.Count -gt 0) {
            $null = $problems.Add("bridge port $($b.Port) collides with: $($others -join ', ')")
        } else {
            $null = $notes.Add("port $($b.Port)")
        }
        $portErr = Test-PortInUseByOther -Port $b.Port -InstanceName $name
        if ($portErr) { $null = $problems.Add($portErr) }
    }

    if (-not (Test-PrismDiscovered $name)) {
        if ($Fix -and (Test-Path -LiteralPath $instRoot)) {
            $marker = Join-Path $instRoot ".prism-rescan-$PID"
            New-Item -ItemType Directory -Force -Path $marker | Out-Null
            Start-Sleep -Seconds 1
            Remove-Item -LiteralPath $marker -Force -Recurse -ErrorAction SilentlyContinue
            for ($i = 0; $i -lt 10 -and -not (Test-PrismDiscovered $name); $i++) {
                Start-Sleep -Milliseconds 500
            }
        }
        if (Test-PrismDiscovered $name) {
            $null = $notes.Add('prism rescanned')
        } else {
            $null = $problems.Add('running Prism Launcher has not discovered this instance (rerun with -Fix or restart Prism)')
        }
    }

    if ($entry.Jar -and -not (Test-Path -LiteralPath $entry.Jar)) {
        $null = $problems.Add("target jar not found: $($entry.Jar)")
    }

    $status = if ($problems.Count -gt 0) { 'FAIL' } else { 'OK' }
    if ($problems.Count -gt 0) { $failed++ }

    $null = $results.Add([ordered]@{
        target   = $entry.Target
        instance = $name
        status   = $status
        port     = $b.Port
        notes    = @($notes)
        problems = @($problems)
    })

    if (-not $Json) {
        $probText = if ($problems.Count -gt 0) { ' | ' + ($problems -join ' | ') } else { '' }
        Write-Host ("preflight: {0,-4} {1} ({2})  {3}{4}" -f $status, $entry.Target, $name, ($notes -join '; '), $probText)
    }
}

if ($Json) {
    [ordered]@{
        ok      = ($failed -eq 0)
        total   = $results.Count
        failed  = $failed
        results = @($results)
    } | ConvertTo-Json -Depth 6
} else {
    if ($failed -gt 0) {
        Write-Host "preflight: $failed of $($results.Count) instance(s) failed"
    } else {
        Write-Host "preflight: all $($results.Count) instance(s) OK"
    }
}

if ($failed -gt 0) { exit 1 }
exit 0
