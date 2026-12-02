---
name: cma-bulk-runner-report
description: Execute CMA mc-check bulk test batches on a single persistent Minecraft client per target, enforce single-client or pool concurrency guards, triage failures visually and via logs/bytecode, and generate privacy-sanitized multi-version Markdown reports and A/B baseline diffs.
---

# CMA Bulk Execution, Triage & Reporting

Use this skill after `cma-bulk-audit-gate` passes with **0 errors**.

---

## 1. Running a Target on One Persistent Client

`scripts/Invoke-BulkTarget.ps1` runs every batch spec for a configured target in `targets.json` on **one Minecraft launch** (`-KeepClient` -> `-NoLaunch -KeepClient` -> clean `client.quit` in `finally`):

```powershell
# Full target run (strict 1-client-at-a-time guard enabled by default)
pwsh -NoProfile -File .claude/skills/cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1 `
  -Config "$env:WORKSPACES/<project>/harness/targets.json" `
  -Target "1.21.1-neoforge" `
  -CmaSessionContext "<active-cma-session-context>"
```

### Key Features of `Invoke-BulkTarget.ps1`
- **Zero hardcoded mod paths:** reads target instance, JAR path, batches, template world name, and optional config capture paths from `targets.json`.
- **Single-client host protection (default ON):** aborts before launching if any Minecraft JVM (`javaw`/`java`) is already running. Pass `-AllowMultiClient` explicitly only when running parallel pool lanes on separate Prism instance copies.
- **Template world reuse:** creates `saves/<TemplateWorld>` once if missing (leaving the client open so Batch 1 immediately reuses it with `-NoLaunch`!). Pass `-FreshTemplate` to rebuild the template save.
- **Automatic crash recovery & relaunch hygiene:** checks whether the client is still alive before each `-NoLaunch` batch; if a batch crashed the client, the next batch launches fresh. Optional `-RelaunchEvery <N>` (default `10`) enforces a periodic clean JVM restart on very large suites.
- **Selective partial re-runs (`-Batches`):** re-run only specific batches (e.g. `-Batches 02-blocks,04-items`) after fixing a test or mod bug, automatically preserving previous batch metrics in `target_summary.json`.
- **Guaranteed teardown (`finally`):** always captures `latest.log`, configured mod config files, and new `crash-reports/*.txt`, then cleanly quits the client via `cma-instance.ps1 quit` and verifies exit.

---

## 2. Failure Triage Protocol (Separate Mod Bugs from Harness Bugs)

Never report a failure blindly without checking **why** it failed:

1. **Inspect failure details + `onFail` screenshot:** open the captured `.jpg` under `runs/<target>/<batch>/shots/` to verify what actually rendered on screen.
2. **Check `runs/<target>/latest.log` and `crash-reports/`:** look for stack traces, missing registry entries, Mixin warnings, or command rejections.
3. **Check whether the failure is a harness bug or a real mod bug:**
   - **Harness bug** (wrong coordinate, missing settle, wrong MC version gamerule/NBT, wrong CMA schema path): fix the spec builder, re-run `cma-bulk-audit-gate`, and re-run **only the affected batch** with `-Batches <slug>`.
   - **Real mod bug:** inspect the mod's JAR bytecode (`javap` / `decompile_mod_jar`) or source to identify the exact root cause (class, method, version regression) and document it clearly in the target's report.
4. **Never leave a test client running** after triage finishes.

---

## 3. Generating Sanitized Reports & Cross-Version Matrices

`scripts/report_lib.py` parses `runs/<target>/*/last-run.json` + `target_summary.json`, copies failure screenshots (preserving `.jpg`/`.png` extensions!), redacts `Path.home()` to `<USER_HOME>`, and emits:
- `<out-dir>/<target>/report.md` (detailed per-target report with linked failure screenshots and failure summaries)
- `<out-dir>/<target>/screenshots/` (copied shots for failed checks — or all shots with `--all-shots`)
- `<out-dir>/SUMMARY.md` (cross-version PASS/FAIL matrix across every target)
- Optional `--baseline <prev-summary.json>` A/B regression comparison (new failures, fixes, unchanged failures).

```powershell
python -B .claude/skills/cma-bulk-runner-report/scripts/report_lib.py `
  --runs-dir "$env:WORKSPACES/<project>/harness/runs" `
  --out-dir "$env:WORKSPACES/<project>/results" `
  --targets-json "$env:WORKSPACES/<project>/harness/targets.json"
```

### Privacy Verification Before Sharing
Before zipping, uploading, or pushing any report folder:
- Confirm `report_lib.py` redacted local home paths (`<USER_HOME>`).
- Run the repository's `identity-scan` check on the output directory or archive to verify **0** real-name matches.
