# Audit: BuildScape Parity Pipeline vs PrismCraft Multi-Version Pipeline

This audit documents the strengths, bugs, and gaps found across the two real-world CMA bulk-testing pipelines that informed this modular skill suite:

1. **BuildScape Parity Suite** (`$WORKSPACES/Buildscape-26/scratch/parity/`): multi-lane behaviour parity testing on a single mod codebase across 1.18.2 / 1.21.1 / 26.x.
2. **PrismCraft 11-Target Matrix** (`$WORKSPACES/PrismCraft/harness/`): 212 tracker checks executed sequentially across 11 JARs (`1.18.2-forge`, `1.20.1-fabric/forge`, `1.21.1-fabric/neoforge`, `1.21.8-fabric/neoforge`, `1.21.9-fabric/neoforge`, `26.2-fabric/neoforge`) without source code.

---

## 1. What BuildScape's Pipeline Got Right (Adopted & Modularized)

| Capability | BuildScape Implementation | How It Was Generalized |
| --- | --- | --- |
| **Persistent-client batching** | `run-behaviour.ps1` runs specs with `Invoke-McCheck.ps1 -KeepClient` / `-NoLaunch`, quitting once at the end or every `-RelaunchEvery` specs | Built into `cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1` |
| **Zero-launch Prism preflight** | `preflight-instances.ps1` checks folder, CMA jar, `cma-client.toml` bridge port uniqueness, live port conflicts, and Prism discovery (`-Fix` rescan nudge) | Generalized into `cma-bulk-test/scripts/Test-BulkInstances.ps1` (config-driven via `targets.json`, no hardcoded workspace paths) |
| **Pre-flight static linter** | `lint-specs.py` checks 256-char chat cap, schema validity, `Invoke-McCheck -WhatIf`, and registry IDs before launching any client | Generalized into `cma-bulk-audit-gate/scripts/lint_mc_check_specs.py` (adds CMA root-vs-edition contract linting and `scriptExpect` syntax validation) |
| **Data-driven catalog + per-test scene resets** | `steps.json` + `build-behaviour-specs.py` combines clean-up fills (< 32,768 blocks per fill) and separates `solo`/`restart` tests | Documented in `cma-bulk-spec-author/SKILL.md` |
| **Crash/flake awareness & A/B baseline diffs** | `behaviour-crash.py`, `save-baseline.py`, `compare-behaviour.py` separate crashes/flakes from real regressions | Integrated into `cma-bulk-runner-report` (`Invoke-BulkTarget.ps1` crash relaunch + `report_lib.py --baseline`) |

---

## 2. Gaps & Hardcoding Found in BuildScape's Scripts (Fixed Here)

1. **Mod & workspace hardcoding:** BuildScape's scripts hardcode `$env:WORKSPACES/Buildscape-26`, `buildscape:` block/item namespaces, fixed superflat `y=-60` coordinates, and `reports/behaviour-runs/`. Reusing them for another mod required copying and editing dozens of paths.
   - **Fix:** All runner, preflight, lint, and report scripts take explicit `-Config targets.json` / CLI arguments and have zero mod-specific names.
2. **Script sprawl (100+ files in one flat directory):** Active pipeline scripts sat beside retired one-offs (`diag-*.py`, `verify-*.ps1`, `fix-*.py`), making it hard for an agent to know which script was authoritative.
   - **Fix:** Split into 4 focused skills (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`) with one authoritative script per phase.
3. **No strict single-client host-protection guard:** BuildScape assumes a pool of parallel slots (`BUILDSCAPE_QUEUE_SLOTS`, default 6). On a busy PC or sequential multi-version run, accidentally launching a second client causes CPU/RAM thrashing and flaky timeouts.
   - **Fix:** `Invoke-BulkTarget.ps1` defaults to `-SingleClientGuard` (refuses launch if any Minecraft JVM is active) while still allowing explicit `-AllowMultiClient` for pool lanes.
4. **No cross-edition CMA schema abstraction:** BuildScape's checks were written per edition or assumed one response layout. Across `1.18.2` Forge (root) vs `1.18.2` Fabric / `1.20.1+` editions, subtle schema differences repeatedly broke batches.
   - **Fix:** Created `cma-bulk-spec-author/scripts/cma_check_common.py` (single normalized Python helper library for root + all editions) AND static detection of schema traps in `lint_mc_check_specs.py`.
5. **No built-in privacy path sanitization:** Raw `mc-check` failure details (especially `onFail` `observe.capture` paths) embed `%USERPROFILE%` / `Path.home()`. Sharing reports directly risked leaking local usernames.
   - **Fix:** `report_lib.py` automatically redacts `Path.home()` and custom patterns into `<USER_HOME>` across Markdown and JSON outputs.

---

## 3. Battle-Tested Improvements Captured from PrismCraft (11 Targets, 1.18.2–26.2)

1. **CMA Root vs Edition response divergences documented & normalized:**
   - `screen.inspect`: `data.screen.className`/`data.screen.title` (root 1.18.2) vs `data.class`/`data.title` (editions).
   - `inventory.inspect`: `data.inventory.slots[*].stack.{itemId,count}` (root) vs `data.slots[*].{item,count}` (editions).
   - `world.inspect.block`: block entity SNBT string lives in `data.blockEntity` on both (NOT `data.blockEntitySnbt`).
   - `world.inspect.blocks`: `data.matchesFound` (root) vs `data.matched` (editions) -> always assert `data.blocks` with `count: {gte: N}`.
   - `observe.capture`: saves `.jpg` files (`shots/000-<name>.jpg`), never assume `.png`.
2. **Cross-version MC 1.18.2–26.2 command & NBT rules codified** in `references/mc-version-matrix.md` (26.x gamerule renames + `time pause`, 1.21.5+ `equipment.offhand`, 1.20.1 `Count:Nb` vs 1.21+ `count:N`, `recipes/` vs `recipe/`, `tags/blocks/` vs `tags/block/`).
3. **Selective `-Batches` partial re-runs with summary merge:** When fixing 1 batch of a 4-batch target, re-run only that batch on a single launch and merge cleanly into `target_summary.json` without losing earlier batch metrics.
4. **Mandatory read-only audit gate before client time:** Running static linting, `-WhatIf`, validator self-tests, and an independent read-only review caught multiple spec/schema bugs before burning a single minute of client launch time.
