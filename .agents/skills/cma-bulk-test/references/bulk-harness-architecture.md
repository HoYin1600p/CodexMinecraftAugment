# Bulk Harness Architecture: Data-Driven Catalog vs Feature-Batch Matrix

This reference summarizes the design rationale, recurring failure modes, and architectural lessons behind CMA's modular bulk-testing skill suite across two primary harness patterns:

1. **Pattern A: Data-Driven Catalog** (`<shadow-workspace>/<project>/harness/`): multi-lane behaviour parity testing driven from a catalog of granular checks across target Minecraft versions (`1.18.2` / `1.21.1` / `26.x`).
2. **Pattern B: Feature-Batch Matrix** (`<shadow-workspace>/<project>/harness/`): hundreds of structured feature checks executed sequentially across a wide version/loader matrix (`1.18.2-forge`, `1.20.1-fabric/forge`, `1.21.1-fabric/neoforge`, `1.21.8-fabric/neoforge`, `1.21.9-fabric/neoforge`, `26.x-fabric/neoforge`), even when testing compiled JARs without source code.

---

## 1. Core Capabilities from Pattern A (Adopted & Modularized)

| Capability | Data-Driven Pattern | How It Was Generalized |
| --- | --- | --- |
| **Persistent-client batching** | Runs specs with `Invoke-McCheck.ps1 -KeepClient` / `-NoLaunch`, quitting once at the end or every `-RelaunchEvery` specs | Built into `cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1` |
| **Zero-launch Prism preflight** | Checks folder, CMA jar, `cma-client.toml` bridge port uniqueness, live port conflicts, and Prism discovery (`-Fix` rescan nudge) | Generalized into `cma-bulk-test/scripts/Test-BulkInstances.ps1` (config-driven via `targets.json`, no hardcoded workspace paths) |
| **Pre-flight static linter** | Checks 256-char chat cap, schema validity, `Invoke-McCheck -WhatIf`, and registry IDs before launching any client | Generalized into `cma-bulk-audit-gate/scripts/lint_mc_check_specs.py` (adds CMA root-vs-edition contract linting and `scriptExpect` syntax validation) |
| **Data-driven catalog + per-test scene resets** | `steps.json` catalog builder combines clean-up fills (< 32,768 blocks per fill) and separates `solo`/`restart` tests | Documented in `cma-bulk-spec-author/SKILL.md` |
| **Crash/flake awareness & A/B baseline diffs** | Separates client crashes and flakes from real regressions via saved baselines | Integrated into `cma-bulk-runner-report` (`Invoke-BulkTarget.ps1` crash relaunch + `report_lib.py --baseline`) |

---

## 2. Common Pitfalls in Ad-Hoc Pipelines (Solved Here)

1. **Mod & workspace hardcoding:** Ad-hoc pipelines often hardcode project workspace paths, mod namespaces (`mymod:`), fixed superflat `y=-60` coordinates, and output directories. Reusing them for another mod requires copying and editing dozens of paths.
   - **Fix:** All runner, preflight, lint, and report scripts take explicit `-Config targets.json` / CLI arguments and have zero mod-specific names.
2. **Script sprawl in one flat directory:** Active pipeline scripts sitting beside retired one-off diagnostic scripts make it hard to know which script is authoritative.
   - **Fix:** Split into 4 focused skills (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`) with one authoritative script per phase.
3. **No strict single-client host-protection guard:** Pool-oriented runners that assume multiple parallel slots (e.g., 6 concurrent clients) can cause CPU/RAM thrashing and flaky timeouts on a busy workstation or sequential multi-version run if a second client launches accidentally.
   - **Fix:** `Invoke-BulkTarget.ps1` defaults to a single-client guard (refuses launch if any Minecraft JVM is active) while still allowing explicit `-AllowMultiClient` for isolated pool lanes.
4. **No cross-edition CMA schema abstraction:** Checks written for a single edition assume one response layout. Across `1.18.2` Forge (root) vs `1.18.2` Fabric / `1.20.1+` editions, subtle schema differences repeatedly break batches.
   - **Fix:** Created `cma-bulk-spec-author/scripts/cma_check_common.py` (single normalized Python helper library for root + all editions) AND static detection of schema traps in `lint_mc_check_specs.py`.
5. **No built-in privacy path sanitization:** Raw `mc-check` failure details (especially `onFail` `observe.capture` paths) embed `%USERPROFILE%` / `Path.home()`. Sharing reports directly risks leaking local usernames.
   - **Fix:** `report_lib.py` automatically redacts `Path.home()` and custom patterns into `<USER_HOME>` across Markdown and JSON outputs.

---

## 3. Battle-Tested Practices from Pattern B (Multi-Version Matrix, 1.18.2–26.x)

1. **CMA Root vs Edition response divergences documented & normalized:**
   - `screen.inspect`: `data.screen.className`/`data.screen.title` (root 1.18.2) vs `data.class`/`data.title` (editions).
   - `inventory.inspect`: `data.inventory.slots[*].stack.{itemId,count}` (root) vs `data.slots[*].{item,count}` (editions).
   - `world.inspect.block`: block entity SNBT string lives in `data.blockEntity` on both (NOT `data.blockEntitySnbt`).
   - `world.inspect.blocks`: `data.matchesFound` (root) vs `data.matched` (editions) -> always assert `data.blocks` with `count: {gte: N}`.
   - `observe.capture`: saves `.jpg` files (`shots/000-<name>.jpg`), never assume `.png`.
2. **Cross-version MC 1.18.2–26.x command & NBT rules codified** in `references/mc-version-matrix.md` (26.x gamerule renames + `time pause`, 1.21.5+ `equipment.offhand`, 1.20.1 `Count:Nb` vs 1.21+ `count:N`, `recipes/` vs `recipe/`, `tags/blocks/` vs `tags/block/`).
3. **Selective `-Batches` partial re-runs with summary merge:** When fixing 1 batch of a multi-batch target, re-run only that batch on a single launch and merge cleanly into `target_summary.json` without losing earlier batch metrics.
4. **Mandatory read-only audit gate before client time:** Running static linting, `-WhatIf`, validator self-tests, and an independent read-only review catches spec/schema bugs before burning a single minute of client launch time.
