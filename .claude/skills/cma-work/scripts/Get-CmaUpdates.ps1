#requires -Version 7
<#
.SYNOPSIS
  Prints every CMA update-feed entry this agent has not acknowledged yet, so the cma-work "read the updates first"
  step cannot be skipped by a filtered Start-CmaWork output.

.DESCRIPTION
  Reads <checkout>\updates\feed.jsonl and a last-seen sequence number kept in the CMA shadow workspace
  (logs\claude-feed-seen.txt). Shows each newer entry in full (sequence, date, versions, actions, summary) and
  flags entries whose actions include update_jar (client restart needed to load) or whose summary mentions
  bounds, redaction, close/quit or schema (these change how the GUI helpers must behave).
  -Acknowledge records the newest sequence as seen; run it only after reading and acting on the entries.
  The checkout is resolved like Start-CmaWork.ps1 (see CmaSkillCommon.ps1): -CmaRoot, CMA_ROOT, the current
  directory, this copy's repository, then the saved package state, so it works from the installed skill copy.

.EXAMPLE
  pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1"                 # unread entries
  pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1" -Acknowledge    # mark them read
#>
param(
    # Override the checkout (default: resolved as above; the CMA_ROOT environment variable also overrides).
    [string]$CmaRoot = '',
    # Override the seen-sequence file (default: <shadow workspace>\logs\claude-feed-seen.txt).
    [string]$SeenFile = '',
    [int]$Since = -1,
    [switch]$Acknowledge
)
Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'CmaSkillCommon.ps1')
$CmaRoot = Get-CmaCheckoutRoot -Explicit $CmaRoot
if ([string]::IsNullOrWhiteSpace($SeenFile)) {
    $SeenFile = Join-Path (Get-CmaCheckoutShadowWorkspace -Root $CmaRoot) 'logs\claude-feed-seen.txt'
}
$feed = Join-Path $CmaRoot 'updates\feed.jsonl'
if (-not (Test-Path -LiteralPath $feed)) { throw "No feed at $feed" }
$entries = @(Get-Content -LiteralPath $feed | Where-Object { $_.Trim() } | ForEach-Object { $_ | ConvertFrom-Json })
$last = if ($Since -ge 0) { $Since } elseif (Test-Path -LiteralPath $SeenFile) { [int](Get-Content -LiteralPath $SeenFile -Raw).Trim() } else { 0 }
$new = @($entries | Where-Object { [int]$_.sequence -gt $last } | Sort-Object { [int]$_.sequence })
$newest = ($entries | ForEach-Object { [int]$_.sequence } | Measure-Object -Maximum).Maximum
if ($Acknowledge) {
    New-Item -ItemType Directory -Force -Path (Split-Path $SeenFile) | Out-Null
    Set-Content -LiteralPath $SeenFile -Value $newest -Encoding utf8NoBOM
    "Acknowledged CMA feed up to sequence $newest."
    return
}
if ($new.Count -eq 0) { "CMA feed: nothing new since sequence $last (newest $newest)."; return }
"CMA feed: $($new.Count) unread entr$(if ($new.Count -eq 1) { 'y' } else { 'ies' }) since sequence $last (newest $newest). Read all of them before driving a client."
foreach ($e in $new) {
    ''
    "== #$($e.sequence)  $($e.publishedAt)  package $($e.packageVersion)  mod $($e.modVersion)  skill $($e.skillVersion)"
    "   actions: $(@($e.actions) -join ', ')"
    $flags = @()
    if (@($e.actions) -contains 'update_jar') { $flags += 'NEW JAR - restart running clients to load it' }
    if (@($e.actions) -contains 'update_skill') { $flags += 'skill changed - re-read cma-work SKILL.md' }
    if ([string]$e.summary -match '(?i)bounds|coordinates') { $flags += 'widget geometry changed - check CmaGuiHelpers click scaling' }
    if ([string]$e.summary -match '(?i)redact|masked|secret|token') { $flags += 'secret handling changed' }
    if ([string]$e.summary -match '(?i)close|quit|disposition|finish') { $flags += 'finish/close rules changed' }
    if ([string]$e.summary -match '(?i)schema|action') { $flags += 'actions changed - check the running bridge schema' }
    if ($flags.Count) { "   ATTENTION: $($flags -join '; ')" }
    "   $($e.summary)"
}
''
"After acting on these, run with -Acknowledge."
