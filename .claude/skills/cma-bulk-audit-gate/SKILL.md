---
name: cma-bulk-audit-gate
description: Mandatory zero-client-time pre-flight validation and independent review gate for CMA mc-check bulk test suites. Catches bad batches, CMA root-vs-edition schema traps, over-long commands, missing scriptExpect files, and invalid registry IDs before launching Minecraft.
---

# CMA Bulk Audit Gate (Pre-Flight Review Before Client Time)

**Hard rule:** Never launch a Minecraft client on a new, rebuilt, or edited bulk-test spec suite until it passes **all four layers** of this audit gate. Most bad CMA runs come from harness/spec mistakes (wrong response path, >256-char command, unverified block ID, or wrong MC version NBT), not mod bugs.

---

## Layer 1: Static Spec & Contract Lint (Python)

Run `scripts/lint_mc_check_specs.py` over the generated spec directory:

```powershell
python -B .claude/skills/cma-bulk-audit-gate/scripts/lint_mc_check_specs.py `
  --specs-dir "$env:WORKSPACES/<project>/harness/specs" `
  --namespace "<modid>" `
  --jar "<path-to-mod.jar>"
```

What the linter checks automatically:
1. **Valid JSON & top-level `steps` array** across every `.json` spec.
2. **Command length cap (`<= 240` chars)** on `setup`, `cmd`, `tp`, `check.execute`, and `checkData.command` (guards against Minecraft's 256-character silent truncation).
3. **CMA Root vs Edition schema & action-arg trap detection:**
   - Flags `data.blockEntitySnbt` (must be `data.blockEntity` or `scriptExpect` via `cma_check_common.get_block_entity_snbt`).
   - Flags `data.matchesFound` / `data.matched` (must assert `data.blocks` with `count: {gte: N}` or `scriptExpect`).
   - Flags raw `data.screen.className` / `data.class` / `data.inventory.slots` in multi-version specs (recommends `cma_check_common.py` normalization).
   - Flags forbidden action arguments (`world.use.block` `settleTicks`, `world.pick_block` `includeData`, `inventory.inspect` `compact` on CMA editions) and invalid `expect` operator `eq` (must be `equals`).
   - Flags `.png` hardcoded capture path assumptions (CMA writes `.jpg`).
4. **Cross-version command hazards:**
   - Flags 1.18–1.21 gamerule names (`doDaylightCycle`, `doMobSpawning`, `randomTickSpeed`, etc.) if the spec targets `26.x`.
   - Flags `Inventory[{Slot:-106b}]` if the spec targets `1.21.5+` or `26.x`.
5. **`scriptExpect` integrity:** verifies every referenced Python script exists relative to the spec and parses cleanly (`ast.parse`, without creating `__pycache__`).
6. **Optional Mod JAR registry-ID verification (`--jar` + `--namespace`):** scans `assets/<ns>/blockstates/*.json` and `assets/<ns>/models/item/*.json` (and `items/*.json` on 1.21.4+) to catch hallucinated block/item IDs.
7. **Duplicate check names** within the same spec (which make failure triage ambiguous).

---

## Layer 2: Validator Self-Test

Run `cma_check_common.py --self-test` plus synthetic stdin unit tests for any custom `scriptExpect` validator against **both** CMA Root (`1.18.2` Forge) and CMA Edition (`1.20.1+`) sample payloads.

```powershell
python -B .claude/skills/cma-bulk-spec-author/scripts/cma_check_common.py --self-test
```

---

## Layer 3: `mc-check` Dry Run (`-WhatIf`)

Run `Invoke-McCheck.ps1 -WhatIf` against every generated spec (either directly or via `--whatif` in `lint_mc_check_specs.py`). This validates the exact `mc-check.schema.json` contract, expands every `${variable}`, and builds command batches **without launching Minecraft**:

```powershell
python -B .claude/skills/cma-bulk-audit-gate/scripts/lint_mc_check_specs.py `
  --specs-dir "$env:WORKSPACES/<project>/harness/specs" `
  --whatif --mc-check "$env:REPOS/claude-skills/tools/mc-check/Invoke-McCheck.ps1"
```

Every spec must exit `0` under `-WhatIf`.

---

## Layer 4: Independent Read-Only Reasoning Review

Before running a multi-version matrix (e.g., 50+ checks or 3+ targets), have a separate read-only reviewer (subagent or swarm worker) inspect the spec builder + validator scripts against this defect checklist:

- [ ] **No false-positive tautologies:** Every check asserts real game state (not just command exit 0).
- [ ] **Negative coordinates:** Center of block `(x, y, z)` is `(x+0.5, y+0.5, z+0.5)`, even when `x < 0` or `z < 0`.
- [ ] **Arena isolation:** Each test resets its own footprint (`< 32,768` blocks per fill) and clears dropped items / stray mobs.
- [ ] **Physics & timing guards:** Slime/piston rigs elevated `Y+1`; `inventory.select` and `/tp` before `world.aim.block` followed by `250ms` settle; floor-block aims pass `"face": "up"` from ~1 block back; no `NoAI:1b` on step/pressure-plate tests; Piglin pens with golden boots + `900ms` settle; dropped-item checks stand 6+ blocks back; short redstone pulses latched.
- [ ] **Screen & input portability:** Nested menus unwind with `key.keyboard.escape` before `screen.close` (editions pop 1 screen per call); Forge `1.18.2` does not click `"Mods"` on `PauseScreen`; Fabric pre-`26.x` screen validators accept intermediary `class_490`/`class_481`/`class_476`; Forge/NeoForge mod middle-click hooks use `key.pickItem` (not `world.pick_block`); container `world.use.block` passes explicit `x,y,z` + retries to prevent `menuId` drift.
- [ ] **Version gates & compat JAR metadata:** Gamerules, offhand NBT, recipe/tag paths, item count keys (`Count:Nb` vs `count:N`), and `1.21.9+` `iron_chain` / `26.x` `anger_end_time` match the target MC version. If staging 3rd-party compat mod JARs, statically check every JAR's `fabric.mod.json` / `mods.toml` / `neoforge.mods.toml` against the instance's `mmc-pack.json` before launch (catching MC version-range mismatches such as `1.21.10`-only JARs on `1.21.9` before they stall on a mod-error screen; note NeoForge `1.21.1` `VersionSupportMatrix` maps `1.21.1` -> `1.21`).
- [ ] **Clean client teardown:** Runner always quits the client in `finally`, polls/asserts `javaw` exited before swapping/restoring `mods/`, and enforces 1-client guard when required.

Only after Layers 1–4 report **0 blockers** should you hand off to `cma-bulk-runner-report` to launch a client.
