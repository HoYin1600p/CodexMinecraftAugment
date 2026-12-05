# Scripted in-game testing (use this first)

**Rule for every agent (Codex, Claude Code, Antigravity, Cursor, workers, and any other host):** in-game tests run as scripted `mc-check` specs. An agent does
not play a test list by hand, one action per model turn. Scripted specs run at about 1-2 s per action (settles of
250-300 ms, polling checks); an agent driving the client step by step takes 15-30 s per action, because every action
costs a model turn. A 300-test plan is hours by script and days by hand.

Driving a client step by step is only for work a spec cannot do or where judgement is the point:

- investigating one failing test (after the scripted run reported it),
- a visual judgement that a `capture`/`captureDiff` step cannot decide,
- an unexpected screen, crash or hang,
- multiplayer steps that need two clients acting together, when a spec per client cannot express it.

Even then, batch: build scenes with `cma-native-plan.ps1 commands -File <cmds.txt>` instead of single `do` calls.

## The runner

`mc-check` lives in the separate private `claude-skills` repository (access on request):
`$REPOS/claude-skills/tools/mc-check/Invoke-McCheck.ps1` (clone `claude-skills` beside this checkout or set `REPOS` to
their common parent folder; external agents without `mc-check` can still batch setup/control via
`scripts/cma-native-plan.ps1`, `scripts/cma-agent.ps1`, or raw loopback HTTP). Its reference lives in
`tools/mc-check/README.md` (full spec format, every step type, `expect` operators, response paths) and
`mc-check.schema.json`. It talks to the client only through this repository's scripts (`cma-instance`,
`cma-fast-session`, `cma-native-plan`, `cma-agent`) over the CMA HTTP bridge, so the normal CMA rules apply: start the
evidence session first and run it through the logged wrapper.

```powershell
$cmaRepo = (Get-Location).Path
$mcCheckArgs = ConvertTo-Json -Compress -InputObject @(
  '-Spec', '<spec.json>',
  '-Instance', '<Prism folder id>',
  '-Jar', '<mod jar>',
  '-CmaRepo', $cmaRepo
)
pwsh -NoProfile -File scripts/agent/Invoke-CmaLoggedCommand.ps1 `
  -File "$env:REPOS/claude-skills/tools/mc-check/Invoke-McCheck.ps1" `
  -ArgumentListJson $mcCheckArgs
```

Always pass `-CmaRepo (Get-Location).Path` (or the resolved canonical CMA checkout root when running from another mod
repository or a short-lived task worktree) on direct `Invoke-McCheck.ps1` calls (including `-WhatIf`). On the unified
`main` branch, `claude-skills/tools/mc-check/McCheck.Lib.ps1` now defaults to `CodexMinecraftAugment` (there is no
separate `CodexMinecraftAugment-claude` checkout), while passing `-CmaRepo` explicitly remains best practice for
portability across worktrees and external clones.

Always run `-WhatIf` once first (builds everything, starts nothing). Exit code 0 = every check passed, 1 = a check or
phase failed, 2 = bad spec. A run quits the client (unless `-NoPreQuit` is passed), copies a fresh world, installs the
jar, launches, readies the world (answering the Experimental Settings dialog, with a launch watchdog), runs `setup` and
`steps`, quits (unless `-KeepClient` is passed), then scans the log and crash reports.

Many specs on one client: run the first batch with `-KeepClient` (and `-NoPreQuit` when the caller has already verified
no foreign JVM is running so launch never touches an unrelated process), every further spec with
`-NoLaunch -KeepClient -ExpectedProcessId <pid> -ExpectedProcessStartTimeUtc <utc>` (`Invoke-McCheck.ps1` requires
**both** parameters together and exits 2 if either is omitted, binding action dispatch and cleanup strictly to the
acquired JVM), then `scripts/cma-instance.ps1 quit -Instance <id> -ExpectedProcessId <pid>` (or also pass
`-ExpectedProcessStartTimeUtc <utc>`; `cma-instance.ps1 quit` accepts `-ExpectedProcessId` alone).
The bulk runner (`cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1`) applies these guards automatically when the
installed `Invoke-McCheck.ps1` exposes `-NoPreQuit` and `-ExpectedProcessId`. This is the fast path for a large suite.

## What a test looks like

One spec (or one entry of a steps file that a builder turns into specs) per test: build the scene with commands,
trigger the behaviour, check the result. Example (a crop grows):

```json
{ "cmd": "setblock 2 -60 2 minecraft:farmland" },
{ "cmd": "setblock 2 -59 2 minecraft:wheat[age=0]" },
{ "cmd": "gamerule randomTickSpeed 300" },
{ "action": { "id": "world.inspect.block", "args": { "x": 2, "y": -59, "z": 2 }, "name": "wheat grows",
    "retries": 40, "retryDelayMs": 500,
    "expect": [ { "path": "data.properties.age", "gte": 7 } ] } },
{ "cmd": "gamerule randomTickSpeed 3" }
```

Step types: `cmd`, `tp`, `check` (an `execute if/unless` condition), `checkData` (`data get` with expected text),
`use` (aim at a block and right-click with an item), `action` (any CMA action, with `expect` on its JSON response or a
Python `scriptExpect`), `clickWidget` / `clickText` (operate a mod screen), `capture` / `captureDiff` (screenshots),
`sleepMs`, `repeat`, `forEach`, `restart` (quit, change files, relaunch into the same world). Details and response paths:
the mc-check README.

Writing good checks:

- Each test needs at least one check that observes the behaviour itself (block state, NBT, entity, item count, screen
  text, sound), not just that a command ran.
- Random or slow behaviour: raise `randomTickSpeed` (restore it) and POLL with `retries`/`retryDelayMs` instead of one
  long `sleepMs`. "Never happens" needs a bounded wait long enough to show the effect if it were broken.
- Read the mod's code for exact block ids, block-state properties and NBT keys; never guess.
- Move the player 6+ blocks away from dropped items before checking them.
- Sounds: `observe.sounds` start / trigger / read with `expect` on `data.sounds[*].id`, then stop.
- Tooltips and screen text: `screen.inspect` with `includeText: true` (`data.text[*].text`).
- Parts a single-player client cannot check (second player, dedicated server, restart of a server, another mod) go in
  the test's `limits` and are covered separately; do not drop the rest of the test.

## Turning a test plan into specs (fast)

Writing specs is parallel, read-only work, so it scales:

1. Split the test list into small batches (about 12 tests each, grouped by area so a writer reads few classes).
2. Give each batch to a writer (a Codex `analyze` task through the delegate-to-codex bridge, or a worker) with: the
   tests (id, steps, expected result), the world assumptions (superflat floor, where the player starts, what the
   runner resets before each test), the step format above, the CMA action reference and real response samples. It
   returns one JSON array `{id, steps, checks, limits}` per test.
3. Merge the arrays into one steps file; lint them (ids exist, commands valid, `Invoke-McCheck.ps1 -CmaRepo (Get-Location).Path -WhatIf` passes) before
   any client time.
4. Build specs from the steps file in batches (one spec per ~15 tests, a per-test reset of the build area), run them
   with `-KeepClient`/`-NoLaunch` across every free test instance in parallel, and collect PASS/FAIL per test.
5. Compare against a reference jar (the previous release) to separate regressions from old behaviour.

A complete implementation of this pipeline for BuildScape (task generator, merge, spec builder with per-test reset and
polling settles, lint, parallel runner with instance locks, A/B comparison) is in the BuildScape shadow workspace,
`$WORKSPACES/Buildscape-26/scratch/parity/` (`README.md`, `worker-rules.md`, `build-behaviour-specs.py`,
`lint-specs.py`, `run-ids.ps1`, `run-behaviour.ps1`, `compare-behaviour.py`).

For reusable, mod-agnostic bulk testing across any mod and Minecraft version (`1.18.2`–`26.3`), use the modular
bulk-testing skill suite on unified `main` in `.agents/skills/` (Codex) or `.claude/skills/` (Claude Code):

- `cma-bulk-test` — orchestrator workflow, sequential vs pool selection, and `scripts/Test-BulkInstances.ps1` preflight.
- `cma-bulk-spec-author` — `targets.json` + modular batch builder patterns, cross-version MC matrix, CMA root-vs-edition contracts, and `scripts/cma_check_common.py`.
- `cma-bulk-audit-gate` — mandatory zero-client-time static lint (`scripts/lint_mc_check_specs.py`), `-WhatIf` dry run, and review checklist.
- `cma-bulk-runner-report` — persistent-client runner (`scripts/Invoke-BulkTarget.ps1`, with strict single-client guard, `-NoPreQuit`, and `-ExpectedProcessId` ownership binding) and privacy-sanitized reporter (`scripts/report_lib.py`).

For an end-to-end CMA reference implementation across 17 targets (`1.18.2`–`26.3`), see
[`tests/cma-selftest/README.md`](../../tests/cma-selftest/README.md).

## Running in parallel

- One client per test instance; several instances can run at once (memory decides how many: about 3-6 GB per plain
  client, 8-10 GB per large modpack client, plus a dedicated server when one is used).
- Use separate copies of a test instance for parallel lanes (address copies by Prism folder id; display names can
  collide).
- Give each run a fresh tag and record which jar (path and SHA-256) it tested; results always name the build.
- Keep watching: a run that writes nothing for minutes is checked at once (log, screenshot, `cma-instance list`), not
  hours later.

## When the agent must not drive step by step

If a task says "test X in game" and no spec exists yet, write the spec (or the steps entry) first and run it; do not
start clicking through it by hand. If the tooling cannot express a step, say so, file a gap report
(`windows-control.md`), and drive only that step by hand.
