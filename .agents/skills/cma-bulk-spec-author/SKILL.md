---
name: cma-bulk-spec-author
description: Author modular, cross-version mc-check bulk test specs and reusable scriptExpect validators for Minecraft 1.18.2 through 26.3 across Forge, Fabric, and NeoForge. Encodes CMA root-vs-edition response contracts, scene resets, polling settles, and battle-tested Minecraft command/NBT pitfalls.
---

# CMA Bulk Spec Authoring

Use this skill to design, generate, or extend `mc-check` bulk test specs for any Minecraft mod across multiple Minecraft versions and mod loaders.

## 1. Recommended Shadow-Workspace Layout

Never store generated specs, run logs, or temporary harnesses inside the mod or CMA repository. Put every project's harness in its shadow workspace:

```text
<shadow-workspace>/<project>/harness/
  targets.json             # declarative target matrix (instance, mc, loader, jar, port)
  build_specs.py           # modular spec generator (imports feature batch modules)
  batches/                 # one small Python module per feature area (easy to expand!)
    __init__.py
    batch_01_ui.py
    batch_02_blocks.py
    ...
  checks/                  # mc-check scriptExpect validators
    cma_check_common.py    # copied or imported from this skill's scripts/
    check_screen.py
    check_block_be.py
    ...
  specs/<target>/          # generated mc-check JSON specs (01-*.json, 02-*.json, ...)
  runs/<target>/           # raw runner output, latest.log, target_summary.json, shots/
```

### `targets.json` Schema (Mod-Agnostic)

```json
{
  "project": "MyMod",
  "namespace": "mymod",
  "templateWorld": "MyMod Template",
  "jarDir": "<path-to-mod-repo>/build/libs",
  "batches": [
    "01-core-ui.json",
    "02-blocks-mechanics.json"
  ],
  "targets": {
    "1.18.2-forge": {
      "instance": "CMA MyMod 1.18.2 - Forge",
      "mc": "1.18.2",
      "loader": "forge",
      "jar": "mymod-forge-1.18.2.jar"
    },
    "1.21.1-neoforge": {
      "instance": "CMA MyMod 1.21.1 - NeoForge",
      "mc": "1.21.1",
      "loader": "neoforge",
      "jar": "mymod-neoforge-1.21.1.jar"
    }
  }
}
```

## 2. Two Proven Spec Generation Patterns

Choose the pattern that matches your test suite:

| Pattern | Best for | How it works |
| --- | --- | --- |
| **A. Feature-Batch Python Builders** *(multi-version matrix)* | 100–300+ structured tracker checks across many MC versions (`1.18.2`–`26.x`) with rich GUI/block/entity interactions | One small Python module per feature batch emits `01-*.json`..`0N-*.json` per target, sharing a `TargetContext(mc, loader)` helper that abstracts version-specific commands & NBT. |
| **B. Data-Driven `steps.json` Catalog** *(parity / large catalog)* | 300–1,000+ granular single-behaviour checks that can be filtered, split into pool lanes, or diffed against a baseline JAR | Each test is one `{id, steps, checks, solo?, restart?, after?, limits?}` record in `steps.json`; a builder packs ~15 tests per spec with an automatic per-test arena reset. |

Both patterns share the same rules below and pass through the exact same `cma-bulk-audit-gate` linter and `cma-bulk-runner-report` runner.

## 3. Core Spec-Writing Rules

1. **Observe real state, never just command success:**
   Every check must verify actual block state, block entity NBT, entity state, inventory item/count, screen text/class, sound event, or pixel diff (`captureDiff`) — not merely that `/setblock` or `/give` returned success.
2. **Use `cma_check_common.py` for every cross-edition `scriptExpect`:**
   CMA Root (`1.18.2` Forge) and CMA Editions (`1.18.2` Fabric, `1.20.1+`) return different JSON shapes for `screen.inspect`, `inventory.inspect`, and `world.inspect.blocks`. Import `scripts/cma_check_common.py` so every validator works unchanged on every version.
3. **Keep every command under 240 characters:**
   Minecraft's chat/command buffer truncates at 256 characters. Split long NBT setups into multiple commands (`setblock` + `data merge block`, or `summon` + `data merge entity`).
4. **Reset the arena cleanly between tests:**
   Keep each `/fill` under **32,768 blocks** (split larger volumes), clear dropped items (`kill @e[type=minecraft:item,distance=..48]`), clear non-player test mobs, and reset player inventory/effects before each test group.
5. **Poll slow or random mechanics — never hardcode multi-second sleeps:**
   Raise random tick speed during growth/decay tests (using the version-appropriate gamerule!) and restore it right after. Use `retries` + `retryDelayMs` on read-only checks (`world.inspect.block`, `check`, `checkData`) instead of fixed multi-second `sleepMs`.
6. **Attach `onFail` screenshot capture to visual/interactive checks:**
   On `check` and `checkData` steps (note: `mc-check` does not allow `onFail` on `action` steps), add `"onFail": [{"action": {"id": "observe.capture", "args": {"reason": "<id>-fail", "source": "window"}}}]` so every failure automatically preserves visual evidence for triage.
7. **Isolate destructive or restart tests:**
   Put client-restart persistence tests, config-reload tests, and world-altering stress tests in their own final batch (or mark `restart: true`) so they never contaminate earlier checks.

## 4. Reference Guides (Read Before Coding Specs)

- **Cross-version MC 1.18.2–26.3 command/NBT/gamerule differences:** read `references/mc-version-matrix.md`.
- **CMA Root vs Edition response contracts & in-game pitfalls:** read `references/cma-contracts-and-pitfalls.md`.
- **Reusable Python validator library:** `scripts/cma_check_common.py` (run `python -B .agents/skills/cma-bulk-spec-author/scripts/cma_check_common.py --self-test` to verify).

## 5. Expanding to a New Minecraft Version or Mod

To add a new version (for example `26.3` or a new loader):
1. Add the version entry to `targets.json`.
2. Update your `TargetContext` version gates using `references/mc-version-matrix.md`.
3. Run `cma-bulk-audit-gate` (`lint_mc_check_specs.py --jar <mod.jar> --whatif`) before launching a client.
