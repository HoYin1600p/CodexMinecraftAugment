#requires -Version 7
<#
.SYNOPSIS
  Redacts a secret (read from a JSON config file, never typed on the command line) from local log/evidence files.

.DESCRIPTION
  Use after any in-game check that showed a screen holding a token (CMA screen.inspect and observation
  snapshots record masked text-box values). Reads the secret from -ConfigFile at -JsonPath (dot path), then
  replaces it with [REDACTED-SECRET] in every file under -Roots modified within -SinceMinutes. Prints only counts
  and file names, never the secret. Locked files (e.g. a running game's latest.log) are skipped and reported.

.EXAMPLE
  pwsh -NoProfile -File Remove-SecretFromLogs.ps1 -ConfigFile "$env:APPDATA\PrismLauncher\instances\X\.minecraft\config\mymod\mymod.json" `
    -JsonPath twitch.accessToken -Roots "E:\Git Repo's\Codex Workspaces\CodexMinecraftAugment\logs" -SinceMinutes 120
#>
param(
    [Parameter(Mandatory = $true)][string]$ConfigFile,
    [Parameter(Mandatory = $true)][string]$JsonPath,
    [Parameter(Mandatory = $true)][string[]]$Roots,
    [int]$SinceMinutes = 120,
    [long]$MaxBytes = 314572800
)
Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
$node = Get-Content -LiteralPath $ConfigFile -Raw | ConvertFrom-Json
foreach ($part in ($JsonPath -split '\.')) { $node = $node.$part }
$secret = [string]$node
if ($secret.Length -lt 8) { throw "Secret at '$JsonPath' is missing or too short to redact safely." }
$cutoff = (Get-Date).AddMinutes(-$SinceMinutes)
$fixed = 0; $occurrences = 0; $locked = [System.Collections.Generic.List[string]]::new()
foreach ($root in $Roots) {
    if (-not (Test-Path -LiteralPath $root)) { continue }
    foreach ($f in Get-ChildItem -LiteralPath $root -Recurse -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $cutoff -and $_.Length -le $MaxBytes }) {
        try { $text = [IO.File]::ReadAllText($f.FullName) } catch { $locked.Add($f.FullName); continue }
        if (-not $text.Contains($secret)) { continue }
        $n = ([regex]::Matches($text, [regex]::Escape($secret))).Count
        try { [IO.File]::WriteAllText($f.FullName, $text.Replace($secret, '[REDACTED-SECRET]')) } catch { $locked.Add($f.FullName); continue }
        $fixed++; $occurrences += $n
        Write-Output "redacted $n in $($f.Name)"
    }
}
$secret = $null
Write-Output "Done: $occurrences occurrence(s) in $fixed file(s)."
if ($locked.Count) { Write-Output "Could not read/write (locked) - check after the game exits:"; $locked | Select-Object -First 10 | ForEach-Object { "  $_" } }
