# CMA Multi-Version Automated Self-Test Suite

End-to-end automated in-game verification suite for **Codex Minecraft Augment (CMA)** covering a **17-target self-test subset** from `1.18.2` through `26.3` (`1.18.2`, `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.2`, and `26.3` across Fabric, Forge, and NeoForge). The three `26.1.2` edition profiles (`cma targets list`) (`26.1.2-fabric`, `26.1.2-forge`, and `26.1.2-neoforge`) are omitted from `targets.template.json` and are not part of this 17-target subset.

Built directly on the repository's self-contained bulk-testing skill suite (`.agents/skills/cma-bulk-*` for Codex; `.claude/skills/cma-bulk-*` for Claude Code) and bundled [`tools/mc-check/Invoke-McCheck.ps1`](../../tools/mc-check/Invoke-McCheck.ps1). All generated specs, run logs, screenshots, and reports are written to the shadow workspace (`<CMA_CODEX_WORKSPACES_ROOT>/CodexMinecraftAugment/harness/cma-selftest/`, defaulting to `%LOCALAPPDATA%/codex-workspaces` on Windows or `$XDG_DATA_HOME/codex-workspaces` on Linux/macOS, or `--out-dir`), keeping the repository spotless.

## What Is Tested (4 Persistent-Client Batches Per Target)

| Batch | Coverage |
| --- | --- |
| `01-core-safety-client.json` | `agent.context`, `state.full` (all 11 `PlayerSafety` fields), `state.chat`, `state.players`, `message`/`chat`/`command`, `assert.mod`/`dimension`/`not_frozen`, `diagnostics.snapshot` (window vs framebuffer alignment), `render.status`, `diagnostics.threads`/`marker`, `client.hud`/`gui_scale`/`render_distance`/`video_settings`, `teleport`, `teleport.safe` (solid floor + 64-block open drop warning), `look`/`world.look`/`world.turn`, `move` (arrival), `screen.respawn` (`alreadyAlive` + live `/kill` death/respawn), plus Root-only `clipboard.set`/`get`, `world.inspect.box`, `replay.status`, `jei.status` |
| `02-world-inventory-observe.json` | `world.inspect.block` (blockstate + `data.blockEntity` SNBT), `checkData` server chest `Items`, `world.inspect.blocks`, `world.aim.block`/`point`, `world.inspect.crosshair`/`entities`/`ticks`, `world.find.nearest`/`connected`, `world.use.block` (real `interactionResult` enum/record + powered state), `world.mine.block`, `world.pick_block` (async server settle), `world.attack.entity`, `world.walk.forward`/`cardinal`, `world.checkpoint.save`/`list`/`delete`/`clear`, `inventory.select`/`inspect`/`tooltip` (normal + Shift), `recipe.search`/`plan`, `observe.capture` (world + window), `observe.status`, `observe.sounds`, `observe.particles`, `screenshot`, `task.begin`/`status`/`complete`/`abort` |
| `03-screens-gui-input.json` | `screen.open_pause_menu`, `wait.screen`, `assert.screen`, `screen.inspect` (`includeText=true`, `screenEpoch`, null-safe title, widgets + drawn text), `observe.click_text`, `screen.close`, `screen.creative_tab`, chest `observe.hover_capture` (Shift virtual cursor), `ui.scroll`, `key.press`/`release`/`tap`/`release_all`, `key.raw` (standard + `cursorX`/`cursorY`), `input.apply`/`pulse`/`bindings`/`catalog`/`conflicts`/`trace`/`recent`, `mouse.scroll`, `window.pointer`/`release`, `wait`/`wait.stable_frames`/`wait.chunks`, plus 26.x `ui.hover` |
| `04-baritone-navigation.json` | Embedded pure-Java Baritone: `assert.mod` (`baritone`/`baritoe`), `baritone.status` (provenance + lockdown + defaults), `baritone.policy`, `#cma-prefix-probe` non-swallow check, reachable `baritone.goto`, `baritone.stop`, non-destructive glass box (`98` unchanged via `world.inspect.box` on root / `world.inspect.blocks` with `centerX/Y/Z` on editions), non-placing 6-high stone pillar `top+1` (`before == after` sentinel dirt count + `64` dirt in inventory), `world.checkpoint.return`, and `world.harvest.tree` (mid-run tool-swap negative is unit-tested). Note: non-waiting `cma plan run --no-wait` + `cma plan cancel` and `cma reset --confirm` interruption checks run via manual `cma` CLI steps outside `mc-check`. |

## Usage

Set `$SkillsRoot` to `.agents/skills` in Codex or `.claude/skills` in Claude Code:

```powershell
# Use '.agents/skills' in Codex or '.claude/skills' in Claude Code
$SkillsRoot = '.agents/skills'

# Resolve the shadow harness root once (matches build_selftest_specs.py fallback when CMA_CODEX_WORKSPACES_ROOT is unset)
$WorkspacesRoot = if (-not [string]::IsNullOrWhiteSpace($env:CMA_CODEX_WORKSPACES_ROOT)) {
    $env:CMA_CODEX_WORKSPACES_ROOT
} elseif ([OperatingSystem]::IsWindows()) {
    Join-Path $env:LOCALAPPDATA 'codex-workspaces'
} else {
    $xdg = if (-not [string]::IsNullOrWhiteSpace($env:XDG_DATA_HOME)) { $env:XDG_DATA_HOME } else { Join-Path $HOME '.local/share' }
    Join-Path $xdg 'codex-workspaces'
}
$HarnessDir = Join-Path $WorkspacesRoot 'CodexMinecraftAugment/harness/cma-selftest'

# 1. Generate specs & resolved targets.json in shadow workspace
python -B tests/cma-selftest/build_selftest_specs.py --out-dir $HarnessDir

# 2. Run mandatory zero-client-time audit gate (static lint + -WhatIf)
python -B "$SkillsRoot/cma-bulk-audit-gate/scripts/lint_mc_check_specs.py" `
  --specs-dir (Join-Path $HarnessDir 'specs') `
  --whatif

# 3. Preflight CMA Prism instances (zero client time)
pwsh -NoProfile -File "$SkillsRoot/cma-bulk-test/scripts/Test-BulkInstances.ps1" `
  -Config (Join-Path $HarnessDir 'targets.json') -Fix

# 4. Install freshly built CMA JARs into CMA* test instances (optional; supports -DryRun, -Targets, and -AllowMissing)
#    Prioritizes exact current-HEAD Git-stamped builds (+<count>.<sha> / .<count>.<sha>); if absent, falls back
#    to the newest complete JAR by LastWriteTimeUtc across both stamped and unstamped naming schemes with a warning
#    and SHA-256 logging (explicit non-wildcard cmaJar overrides remain strict with no fallback).
#    Exits 1 by default if any requested target JAR is missing; pass -AllowMissing to warn and exit 0 on partial builds.
pwsh -NoProfile -File tests/cma-selftest/Install-SelfTestCmaJars.ps1 `
  -Config (Join-Path $HarnessDir 'targets.json') -DryRun

# 5. Run a target on one persistent client (strict 1-client guard enabled by default)
#    In Codex sessions, CODEX_THREAD_ID is inherited automatically so -CmaSessionContext is optional.
#    In Claude Code (or detached shells), pass: -CmaSessionContext "<active-cma-session-context>"
pwsh -NoProfile -File "$SkillsRoot/cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1" `
  -Config (Join-Path $HarnessDir 'targets.json') `
  -Target "1.21.9-neoforge" `
  -SkipJarSync

# 6. Generate privacy-sanitized multi-version report & SUMMARY.md
python -B "$SkillsRoot/cma-bulk-runner-report/scripts/report_lib.py" `
  --runs-dir (Join-Path $HarnessDir 'runs') `
  --out-dir (Join-Path $HarnessDir 'reports') `
  --targets-json (Join-Path $HarnessDir 'targets.json')
```
