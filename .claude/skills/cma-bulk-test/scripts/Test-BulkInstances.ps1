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
    pwsh -NoProfile -File Test-BulkInstances.ps1 -Config "<shadow-workspace>/MyMod/harness/targets.json" -Fix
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

function Expand-ConfigPath([string]$PathValue) {
    if ([string]::IsNullOrWhiteSpace($PathValue)) { return '' }
    $expanded = [regex]::Replace($PathValue, '\$\{env:([A-Za-z_][A-Za-z0-9_]*)\}', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '\$env:([A-Za-z_][A-Za-z0-9_]*)', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '\$\{([A-Za-z_][A-Za-z0-9_]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)', {
        param($m)
        $name = if ($m.Groups[1].Success) { $m.Groups[1].Value } else { $m.Groups[2].Value }
        $val = [Environment]::GetEnvironmentVariable($name)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    $expanded = [regex]::Replace($expanded, '%([A-Za-z_][A-Za-z0-9_]*)%', {
        param($m)
        $val = [Environment]::GetEnvironmentVariable($m.Groups[1].Value)
        if ($null -ne $val) { $val } else { $m.Value }
    })
    return $expanded
}

function Resolve-PrismGameDir([string]$InstanceDir) {
    foreach ($sub in @('minecraft', '.minecraft')) {
        $candidate = Join-Path $InstanceDir $sub
        if (Test-Path -LiteralPath $candidate -PathType Container) {
            return $candidate
        }
    }
    return (Join-Path $InstanceDir '.minecraft')
}

if ([string]::IsNullOrWhiteSpace($PrismRoot)) {
    if ($IsLinux -or $IsMacOS) {
        $xdg = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path (Join-Path $HOME '.local') 'share' }
        $native = Join-Path $xdg 'PrismLauncher'
        $flatpak = Join-Path (Join-Path (Join-Path (Join-Path (Join-Path $HOME '.var') 'app') 'org.prismlauncher.PrismLauncher') 'data') 'PrismLauncher'
        $PrismRoot = $native
        $found = $false
        foreach ($candidate in @($native, $flatpak)) {
            if (Test-Path -LiteralPath (Join-Path $candidate 'prismlauncher.cfg') -PathType Leaf) {
                $PrismRoot = $candidate
                $found = $true
                break
            }
        }
        if (-not $found) {
            foreach ($candidate in @($native, $flatpak)) {
                if (Test-Path -LiteralPath (Join-Path $candidate 'instances') -PathType Container) {
                    $PrismRoot = $candidate
                    break
                }
            }
        }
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
        $jarBase = Expand-ConfigPath ([string]$cfg.jarDir)
    }
    $targetFilter = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    foreach ($prop in $cfg.targets.PSObject.Properties) {
        $tid = $prop.Name
        if ($targetFilter.Count -gt 0 -and ($targetFilter -notcontains $tid)) { continue }
        $t = $prop.Value
        $jarPath = ''
        if ($t.PSObject.Properties['jarPath'] -and $t.jarPath) {
            $jarPath = Expand-ConfigPath ([string]$t.jarPath)
        } elseif ($t.PSObject.Properties['jar'] -and $t.jar) {
            $jarNameExpanded = Expand-ConfigPath ([string]$t.jar)
            $jarPath = if ($jarBase) { Join-Path $jarBase $jarNameExpanded } else { $jarNameExpanded }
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
    $info = @{ Enabled = $false; Port = 0; SuppressMouseGrab = $false }
    if (-not (Test-Path -LiteralPath $TomlPath)) { return $info }
    $section = ''
    foreach ($line in Get-Content -LiteralPath $TomlPath) {
        if ($line -match '^\s*\[(.+)\]') { $section = $Matches[1].Trim(); continue }
        if ($section -ne 'bridge') { continue }
        if ($line -match '^\s*enabled\s*=\s*(true|false)') { $info.Enabled = ($Matches[1] -eq 'true') }
        elseif ($line -match '^\s*port\s*=\s*(\d+)') { $info.Port = [int]$Matches[1] }
        elseif ($line -match '^\s*suppressMouseGrab\s*=\s*(true|false)') { $info.SuppressMouseGrab = ($Matches[1] -eq 'true') }
    }
    return $info
}

function Get-AllPrismPorts([string]$Root) {
    $map = @{}
    if (-not (Test-Path -LiteralPath $Root)) { return $map }
    foreach ($d in Get-ChildItem -LiteralPath $Root -Directory -ErrorAction SilentlyContinue) {
        $gdir = Resolve-PrismGameDir $d.FullName
        $b = Get-BridgeInfo (Join-Path (Join-Path (Join-Path $gdir 'config') 'cma') 'cma-client.toml')
        if ($b.Port -gt 0) {
            if (-not $map.ContainsKey($b.Port)) { $map[$b.Port] = @() }
            $map[$b.Port] += $d.Name
        }
    }
    return $map
}

function Test-PrismDiscovered([string]$Name) {
    if (-not (Get-Process -Name 'prismlauncher' -ErrorAction SilentlyContinue)) { return $true }
    $log = Join-Path (Join-Path $PrismRoot 'logs') 'PrismLauncher-0.log'
    if (-not (Test-Path -LiteralPath $log)) { return $true }
    $fs = [System.IO.File]::Open($log, 'Open', 'Read', 'ReadWrite, Delete')
    try { $text = [System.IO.StreamReader]::new($fs).ReadToEnd() } finally { $fs.Dispose() }
    return ($text.Contains("Found instance ID `"$Name`"") -or $text.Contains("Loaded instance `"$Name`""))
}

function Get-RunningMinecraftJvms {
    $mcRegex = 'PrismLauncher|org\.prismlauncher|net\.minecraft|fabricmc|neoforged|minecraftforge'
    if ($IsLinux -or $IsMacOS) {
        $results = [System.Collections.ArrayList]::new()
        if ($IsLinux -and (Test-Path -LiteralPath '/proc' -PathType Container)) {
            foreach ($procDir in Get-ChildItem -LiteralPath '/proc' -Directory -ErrorAction SilentlyContinue) {
                if ($procDir.Name -notmatch '^\d+$') { continue }
                $cmdlineFile = Join-Path $procDir.FullName 'cmdline'
                if (-not (Test-Path -LiteralPath $cmdlineFile -PathType Leaf)) { continue }
                try {
                    $rawBytes = [System.IO.File]::ReadAllBytes($cmdlineFile)
                    if ($rawBytes.Length -eq 0) { continue }
                    $parts = [System.Text.Encoding]::UTF8.GetString($rawBytes).TrimEnd([char]0) -split [char]0
                    if ($parts.Count -eq 0) { continue }
                    $exe = [System.IO.Path]::GetFileName($parts[0])
                    if ($exe -notmatch '^java(\.exe)?$') { continue }
                    $cmd = $parts -join ' '
                    if ($cmd -match $mcRegex) {
                        $null = $results.Add([pscustomobject]@{
                            ProcessId   = [int]$procDir.Name
                            CommandLine = $cmd
                        })
                    }
                } catch { }
            }
            return @($results)
        }
        $psOut = & ps -eo pid=,args= 2>$null
        foreach ($line in @($psOut)) {
            if ($line -match '^\s*(\d+)\s+(.+)$') {
                $procId = [int]$Matches[1]
                $cmd = $Matches[2]
                $firstToken = ($cmd -split '\s+', 2)[0]
                $exe = [System.IO.Path]::GetFileName($firstToken)
                if ($exe -match '^java$' -and $cmd -match $mcRegex) {
                    $null = $results.Add([pscustomobject]@{
                        ProcessId   = $procId
                        CommandLine = $cmd
                    })
                }
            }
        }
        return @($results)
    }
    return @(Get-CimInstance Win32_Process -Filter "Name='javaw.exe' OR Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match $mcRegex } |
        ForEach-Object {
            [pscustomobject]@{
                ProcessId   = [int]$_.ProcessId
                CommandLine = [string]$_.CommandLine
            }
        })
}

function Test-InstanceJvmRunning([string]$InstanceName) {
    $pattern = '(?i)[\\/]instances[\\/]+' + [regex]::Escape($InstanceName) + '[\\/]'
    $hits = @(Get-RunningMinecraftJvms | Where-Object { $_.CommandLine -match $pattern })
    return ($hits.Count -gt 0)
}

function Test-PortInUseByOther([int]$Port, [string]$InstanceName) {
    if ($IsLinux -or $IsMacOS) {
        try {
            $client = [System.Net.Sockets.TcpClient]::new()
            try {
                $iar = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
                $connected = $iar.AsyncWaitHandle.WaitOne(150) -and $client.Connected
            } finally {
                $client.Close()
            }
            if (-not $connected) { return $null }
            if (Test-InstanceJvmRunning $InstanceName) { return $null }
            return "port $Port is already accepting connections while instance '$InstanceName' is not running"
        } catch { return $null }
    }
    $listening = @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
    if ($listening.Count -eq 0) { return $null }
    if (-not (Test-InstanceJvmRunning $InstanceName)) {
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
    $gameDir = Resolve-PrismGameDir $dir
    $problems = [System.Collections.ArrayList]::new()
    $notes = [System.Collections.ArrayList]::new()

    if (-not (Test-Path -LiteralPath (Join-Path $dir 'instance.cfg'))) {
        $null = $problems.Add('missing instance.cfg')
    }
    $modsDir = Join-Path $gameDir 'mods'
    if (-not (Test-Path -LiteralPath $modsDir)) {
        $null = $problems.Add('missing mods directory (minecraft/mods or .minecraft/mods)')
    } else {
        $cma = @(Get-ChildItem -LiteralPath $modsDir -Filter 'CodexMinecraftAugment-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Length -gt 0 })
        if ($cma.Count -eq 0) {
            $null = $problems.Add('CMA jar missing in mods/')
        } else {
            $null = $notes.Add($cma[0].Name)
        }
    }

    $tomlPath = Join-Path (Join-Path (Join-Path $gameDir 'config') 'cma') 'cma-client.toml'
    $b = Get-BridgeInfo $tomlPath
    if (-not $b.Enabled) { $null = $problems.Add('bridge not enabled in cma-client.toml') }
    if ($b.Enabled -and -not $b.SuppressMouseGrab) {
        if ($Fix -and (Test-Path -LiteralPath $tomlPath -PathType Leaf) -and -not (Test-InstanceJvmRunning $name)) {
            $rawLines = [System.Collections.Generic.List[string]]::new()
            $rawLines.AddRange([string[]]@([System.IO.File]::ReadAllLines($tomlPath)))
            $inBridge = $false; $replaced = $false; $insertAt = $rawLines.Count
            for ($li = 0; $li -lt $rawLines.Count; $li++) {
                $tr = $rawLines[$li].Trim()
                if ($tr -match '^\[(.+)\]$') {
                    if ($inBridge) { $insertAt = $li; break }
                    $inBridge = ($Matches[1].Trim() -eq 'bridge')
                    continue
                }
                if ($inBridge -and $rawLines[$li] -match '^(\s*)suppressMouseGrab(\s*=\s*)') {
                    $rawLines[$li] = "$($Matches[1])suppressMouseGrab$($Matches[2])true"
                    $replaced = $true; break
                }
            }
            if (-not $replaced -and $inBridge) {
                while ($insertAt -gt 0 -and $rawLines[$insertAt - 1].Trim() -eq '') { $insertAt-- }
                $rawLines.Insert($insertAt, "`tsuppressMouseGrab = true")
            }
            [System.IO.File]::WriteAllText($tomlPath, (($rawLines -join "`n") + "`n"), [System.Text.UTF8Encoding]::new($false))
            $b = Get-BridgeInfo $tomlPath
            $null = $notes.Add('enabled suppressMouseGrab=true')
        } elseif (-not $b.SuppressMouseGrab) {
            $null = $notes.Add('WARN: suppressMouseGrab is false (pass -Fix or configure-bridge -SuppressMouseGrab true to prevent hidden-window mouse capture)')
        }
    }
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
