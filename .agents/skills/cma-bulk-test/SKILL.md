---
name: cma-bulk-test
description: Orchestrate modular, high-speed bulk in-game Minecraft testing across multiple versions and mod loaders using CMA and mc-check. Covers persistent-client batching, Prism instance preflight, pre-flight spec auditing, sequential vs multi-lane pool execution, and sanitized multi-version reporting.
---

# CMA Bulk Testing Suite (Orchestrator)

Use this skill when testing a Minecraft mod, modpack, or multi-version port against a large checklist or behaviour suite (dozens to hundreds of checks across one or more Minecraft versions and loaders).

Instead of driving a client one action per model turn (15–30 s/action) or writing fragile one-off test harnesses from scratch, this suite splits bulk testing into **four modular, independently expandable skills** under `.agents/skills/`:

| Module | Skill | Owns | Reusable Assets |
| --- | --- | --- | --- |
| **1. Orchestrate & Preflight** | `cma-bulk-test` *(this skill)* | End-to-end workflow, execution mode selection, Prism preflight, template world strategy | `scripts/Test-BulkInstances.ps1`, `references/audit-buildscape-vs-prismcraft.md` |
| **2. Author Specs** | `cma-bulk-spec-author` | Mod-agnostic `targets.json` + batch spec builders, cross-version MC 1.18.2–26.3 rules, CMA contract helpers | `scripts/cma_check_common.py`, `references/mc-version-matrix.md`, `references/cma-contracts-and-pitfalls.md` |
| **3. Audit Gate** | `cma-bulk-audit-gate` | Mandatory zero-client-time static lint, `-WhatIf` dry run, validator self-test, independent reviewer pass | `scripts/lint_mc_check_specs.py` |
| **4. Run, Triage & Report** | `cma-bulk-runner-report` | Persistent-client runner (`-KeepClient`/`-NoLaunch`), crash/flake recovery, triage, sanitized reports & A/B diffs | `scripts/Invoke-BulkTarget.ps1`, `scripts/report_lib.py` |

Every module reads/writes plain JSON and Markdown files in the **shadow workspace** (`$env:WORKSPACES/<project>/harness/`), never inside the mod or CMA repositories.

---

## Workflow Overview

```
1. Inventory & Preflight       -> targets.json + Test-BulkInstances.ps1 (-Fix)
2. Author Modular Specs        -> cma-bulk-spec-author (builders + cma_check_common.py)
3. Pre-Flight Audit Gate       -> cma-bulk-audit-gate (lint_mc_check_specs.py + -WhatIf + reviewer)
4. Execute on Persistent Client -> cma-bulk-runner-report (Invoke-BulkTarget.ps1)
5. Visual & Root-Cause Triage  -> inspect failed shots, latest.log, mod JAR bytecode -> re-run fixed specs with -Batches
6. Sanitized Multi-Version Report -> report_lib.py -> per-target report.md + SUMMARY.md (+ optional baseline diff)
```

---

## Step 1: Choose an Execution Mode

Pick the mode before launching any client:

| Mode | When to use | Concurrency | Runner flags |
| --- | --- | --- | --- |
| **Strict Sequential** *(default)* | Host PC is busy, testing many distinct MC versions/loaders, or owner requested 1 client at a time | **1 Minecraft JVM total** (hard-enforced) | `Invoke-BulkTarget.ps1` (single-client guard is ON by default; `-AllowMultiClient` opts out) |
| **Multi-Lane Pool** | Host has ample RAM/CPU (3–6 GB per light client, 8–10 GB per modpack) and many specs target the same version/loader | `N` separate Prism instance copies with distinct bridge ports | `Invoke-BulkTarget.ps1 -AllowMultiClient` per lane with disjoint `-Batches` or claim queue |
| **Targeted Re-Run** | Fixing a harness bug or re-testing after a mod fix | 1 client on affected target(s) | `Invoke-BulkTarget.ps1 -Batches 02-blocks,04-items` (merges into `target_summary.json`) |

---

## Step 2: Preflight Prism Instances (Zero Client Time)

Before building or running specs, verify every Prism test instance without launching Minecraft:

```powershell
pwsh -NoProfile -File .agents/skills/cma-bulk-test/scripts/Test-BulkInstances.ps1 `
  -Config "$env:WORKSPACES/<project>/harness/targets.json" -Fix
```

What `Test-BulkInstances.ps1` verifies per instance:
1. `<PrismRoot>/instances/<instance>/instance.cfg` and `.minecraft/mods` exist.
2. A non-empty `CodexMinecraftAugment-*.jar` is installed in `.minecraft/mods`.
3. `config/cma/cma-client.toml` has `[bridge] enabled = true`, a valid port, and `suppressMouseGrab = true` (set automatically under `-Fix` so hidden/headless test clients never trap or warp the user's OS mouse cursor).
4. That bridge port is **globally unique** across every Prism instance on the machine (no silent port collision).
5. Nothing unrelated is listening on that port.
6. A running Prism Launcher has actually discovered the instance (`Found instance ID` / `Loaded instance` in `PrismLauncher-0.log`). `-Fix` creates and removes a harmless marker directory under `instances/` to nudge Prism to rescan so `--launch` does not fail with `"resolves to nothing"`.
7. If `jar` is configured in `targets.json`, the source JAR exists on disk.

### Recommended Closed-Client Settings (for TeamViewer / Visual Review & Headless Safety)
Before launching a fresh Prism test instance:
- `instance.cfg`: `OverrideWindow=true`, `LaunchMaximized=true` (fallback `MinecraftWinWidth=1600`, `MinecraftWinHeight=900`).
- `.minecraft/options.txt`: `soundCategory_music:0.0`, `guiScale:3`, `pauseOnLostFocus:false`.
- `.minecraft/config/cma/cma-client.toml`: `[bridge] suppressMouseGrab = true` (via `cma-instance.ps1 configure-bridge -Instance <name> -SuppressMouseGrab true` or `Test-BulkInstances.ps1 -Fix`; or `-Dcma.suppressMouseGrab=true` for Gradle dev runs). This blocks native OS cursor clipping (`GLFW_CURSOR_DISABLED` / Win32 `ClipCursor` / SDL relative mouse mode) and cursor warping (`glfwSetCursorPos` / `SDL_WarpMouseInWindow`) so hidden background test clients never steal or trap the user's mouse.

---

## Step 3: Persistent Client & Template World Strategy

1. **Launch once per target (or per `RelaunchEvery` hygiene cap, default 10 specs):**
   - If the template save (`saves/<TemplateWorld>`) does not exist yet, create it once (`cma-new-world.ps1`), which leaves the client running.
   - Run Batch 1 with `-KeepClient` (and `-NoLaunch` if the client is already open from template creation).
   - Run Batches 2..N with `-NoLaunch -KeepClient`: `mc-check` disconnects to the title screen, copies a clean fresh world from the template, re-enters the world, and scans `latest.log` from the byte offset where the batch started.
   - Quit the client **once** in `finally` via `cma-instance.ps1 quit` and verify exit.
2. **Never overlap heavy Gradle builds or multiple CMA launches on the same instance.**
3. **Never touch non-CMA Prism instances** without explicit owner authorization.

---

## Step 4: Hand Off to the Modular Sub-Skills

- **Writing or expanding specs / targets?** Read `.agents/skills/cma-bulk-spec-author/SKILL.md`.
- **Auditing specs before client time?** Read `.agents/skills/cma-bulk-audit-gate/SKILL.md`.
- **Running batches, triaging failures, or generating reports?** Read `.agents/skills/cma-bulk-runner-report/SKILL.md`.
- **Want the full audit of lessons from BuildScape + PrismCraft?** Read `references/audit-buildscape-vs-prismcraft.md`.

---

## Mandatory CMA Rules Reminder

- Open a CMA evidence session (`.agents/skills/cma-work/scripts/Start-CmaWork.ps1`) before running live CMA client work, and close it cleanly (`.agents/skills/cma-work/scripts/Finish-CmaWork.ps1`) with all launched clients closed.
- In Codex sessions, `CODEX_THREAD_ID` is inherited automatically, so `Invoke-BulkTarget.ps1` auto-routes through `Invoke-CmaLoggedCommand.ps1` and `-CmaSessionContext` is optional unless invoking from a detached or child process without `CODEX_THREAD_ID`.
- Store all generated specs, logs, run outputs, and temporary artifacts in `$env:WORKSPACES/<project>/harness/`, never inside a Git repo.
- Run privacy sanitization (`report_lib.py` redacts `Path.home()`) before sharing or archiving any test report.
