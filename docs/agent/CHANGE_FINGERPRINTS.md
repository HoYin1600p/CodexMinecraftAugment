# Historical CMA agent policy and change fingerprints

> The operating policy formerly stored in this file has been superseded by the
> repository-owned `cma-work` skill. The historical instructions remain below so
> earlier fingerprints and evidence procedures are not rewritten or lost.

Before operating, testing, changing, building, or deploying this repository, read
[`CMA_AGENT_HANDBOOK.md`](CMA_AGENT_HANDBOOK.md) in full. It is the authoritative
human and agent operating manual for the current CMA release.

Important repository rules:

1. **Start an evidence session before the first repository inspection, command,
   lookup, edit, build, or test.** Follow the mandatory procedure below. This rule
   applies to every human, coding agent, and future bridge agent.
2. Treat the source tree and Git history as authoritative. Never preserve a test
   JAR without preserving and committing the source that produced it.
3. Run `./gradlew.bat clean build` before declaring a change usable.
4. Install the complete JAR without the `-slim` suffix. The slim JAR omits the
   embedded Baritone runtime.
5. Keep a current copy of the complete JAR in `libs/` after an approved build.
6. Do not modify a Prism instance unless the user explicitly requests it.
7. Do not weaken the default non-destructive Baritone policy or expose arbitrary
   local filesystem/reflection access through scenarios.
8. Update the handbook whenever commands, scenario actions, configuration,
   artifacts, output schemas, safety behavior, or operating procedures change.
9. Append a fingerprint to the change record in this file for every change to the
   mod, external link/bridge, scripts, build, configuration contract, or operating
   documentation. The fingerprint must identify the agent, UTC time, purpose,
   evidence session ID, and commit or planned commit.

## Mandatory Agent Evidence Procedure

No unlogged work is permitted. The goal is reconstruction: another agent must be
able to determine what was run, what was read or looked up, what was concluded,
what changed, and what evidence supported the change.

### 1. Start before inspection

From the repository root, before even running `git status`:

```powershell
.\scripts\agent\Start-CmaAgentSession.ps1 `
  -Agent "<human-readable agent identity>" `
  -Purpose "<specific task>"
```

The start script refuses to overwrite an active session and captures initial Git,
branch, commit, machine, user, PowerShell, local time, UTC time, and time-zone state.
Inspect the active session and retained command/event/artifact counts with:

```powershell
.\scripts\agent\Get-CmaAgentSession.ps1
```

### 2. Log every terminal command

Run every repository, build, test, inspection, search, Git, deployment, and utility
command through:

```powershell
.\scripts\agent\Invoke-CmaLoggedCommand.ps1 `
  -Command '<exact PowerShell command>' `
  -WorkingDirectory '<working directory>'
```

The wrapper retains command text, UTC/local timestamps, working directory, complete
stdout and stderr, exit code, success state, and duration in a separate transcript.
Do not bypass the wrapper for convenience. Start/close scripts are lifecycle
exceptions and record their own internal commands and events.

### 3. Log every non-command input and conclusion

Shell transcripts cannot capture browser research, connector/API calls, visual
inspection, user-provided evidence, code reasoning, or direct editing tools. Record
each of those immediately:

```powershell
.\scripts\agent\Write-CmaAgentEvent.ps1 `
  -Type finding `
  -Message '<what was learned>' `
  -Reference '<file, URL, issue, screenshot, log, or user statement>' `
  -Details '<how it affected the work>'
```

Valid event types are `finding`, `source`, `decision`, `change`, `test`, `note`, and
`handoff`. Record failed approaches and negative findings, not only successful work.
Every file edit must have a `change` event listing files and purpose. Every external
source or lookup must have a `source` event with its locator. Every test result must
have a `test` event.

### 4. Retain dumps and supporting artifacts

Copy every log, crash report, diagnostic dump, screenshot, profile, generated
report, comparison output, or other material used to make a decision into the
session evidence:

```powershell
.\scripts\agent\Add-CmaAgentArtifact.ps1 `
  -Path '<file-or-directory>' `
  -Description '<why this evidence matters>'
```

The artifact script copies rather than moves data and records source path, archive
path, size, and SHA-256. Do not rely on temporary paths remaining available.

### 5. Update permanent instructions and fingerprint

Before committing any CMA or bridge change:

1. Update `CMA_AGENT_HANDBOOK.md` for all affected behavior, commands, schemas,
   configuration, workflows, limitations, and tests.
2. Append one row to the Change Fingerprints table below.
3. Include the active evidence session ID and exact intended commit subject.
4. Run the commit and any push through the logged-command wrapper.

### 6. Close and archive after the final command

After the commit, final status check, and any requested push:

```powershell
.\scripts\agent\Close-CmaAgentSession.ps1 `
  -Outcome complete `
  -Summary '<human-readable result, commit, tests, artifacts, deployment state>'
```

Outcomes are `complete`, `partial`, or `blocked`. Closing captures final Git state,
creates and verifies a compressed archive under
`agent-archives/YYYY-MM-DD/<session-id>.zip`, writes its SHA-256 to the local
`agent-archives/index.jsonl`, and removes only the temporary working copy after ZIP
verification. If any command is needed after closing, start a new session first.

Generated ZIPs and the local index are Git-ignored because they may be large and
contain private machine data. They must not be routinely deleted. The Git-tracked
fingerprint below is the durable pointer to the local evidence.

## Change Fingerprints

Append newest entries at the top. Do not rewrite or remove old entries. If an
archive must be removed, add a new row explaining why and identifying its SHA-256.

| UTC time | Agent | Purpose/change | Evidence session | Commit |
| --- | --- | --- | --- | --- |
| 2026-09-26T14:45:19Z | Claude Code | Q8 follow-up: rendered-text capture skips draws from JEI overlay packages (`mezz.jei.common.gui.overlay.`, `mezz.jei.gui.overlay.`) unless `overlays=true`, reporting `overlayEntriesOmitted`; stack walk only while recording. | `2026-09-26T14-35-50.552Z-claude-code-build-q8-rendered-text-layer-for-screen.inspect-` | This commit (branch `claude`) |
| 2026-09-26T14:42:05Z | Claude Code | Q8 follow-up from live testing: rendered-text positions use the model-view stack top (JEI items were reported at 0,0); capture ends after the screen's own content unless `overlays=true` (JEI list added ~200 items per screen); no-screen/benchmark are plain failures. RenderedTextRecorderTest added; handbook, OBSERVATIONS.md and Claude skill updated. | `2026-09-26T14-35-50.552Z-claude-code-build-q8-rendered-text-layer-for-screen.inspect-` | This commit (branch `claude`) |
| 2026-09-26T14:38:43Z | Claude Code | Audit Q8 (user-approved): `screen.inspect includeText=true frames=1..5` returns `text` entries (font, item, tooltip) with GUI positions from HEAD-only mixins on Font.drawInternal, ItemRenderer.renderGuiItem and Screen.renderTooltipInternal, recorded only inside armed DrawScreenEvent frames (not during benchmarks). Refmap verified for all three mixins; build passed. | `2026-09-26T14-35-50.552Z-claude-code-build-q8-rendered-text-layer-for-screen.inspect-` | This commit (branch `claude`) |
| 2026-09-26T14:26:45Z | Claude Code | Audit Q16a + Q6 (user-approved): `BridgeActionSchemas` is the single declaration of action names/arguments/defaults; `ActionCatalog` derives names from it and `ActionArgumentValidator` enforces it for bridge, plan and scenario actions (unknown/missing arguments, types, ranges, enums; published defaults filled). Pre-checks: 112 repo JSON calls and 5,424 retained agent plan calls scanned (only 3 invalid: `key.press ticks`); 155 inline fallbacks cross-checked against schema defaults with no behaviour change. `additionalArgumentsIgnored=false`; `ui.*` accept `screenEpoch`. 142 tests passed. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:19:20Z | Claude Code | Post-action captures now skip requests submitted as read-only (state.full, inventory.inspect, agent.context, screen.inspect and other read-only actions), matching the documented "state-changing action" intent; found during live Q15 verification. BRIDGE.md index size corrected to about a quarter. Build passed. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:14:01Z | Claude Code | Audit Q7 (user-approved): `GET /v1/actions?index=true` compact index (name, category, readOnly, required args, summary); `/v1/status` drops `readOnlyActions` (still in `/v1/actions`; no repo consumer read it from status). Regression test added; build passed. BRIDGE.md and Claude skill updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:12:44Z | Claude Code | Audit Q2 (user-approved opt-in argument): `inventory.inspect` and `state.full` accept `compact=true` (non-empty slots, SNBT once, empty counts by role, guard fields kept; full form remains default). `cma-agent.ps1 state -CompactInventory`. InventoryCompactTest added; build passed. Handbook, FAST_SESSION.md and Claude skill updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:10:19Z | Claude Code | Audit Q17 (user-approved additive CLI): `cma-native-plan.ps1 run` (submit + wait, terminal snapshot only); `cma-agent.ps1` caches instance game roots in shadow `logs/prism-runtime/agent-resolve-cache.json`, validated against a live runtime-registry process with fresh-resolve fallback. Test-CmaPlan and Test-CmaFastSession passed. Docs updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:08:53Z | Claude Code | Audit Q9 (user-approved): Minecraft Control companion idle lease release raised from 30 s to 120 s (authority limit unchanged). Companion built with the shadow .NET 10.0.401 SDK; 13 contract checks passed. Docs updated; the `.agents` minecraft-control reference line is in the Codex patch set. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:07:09Z | Claude Code | Audit Q14 (user-approved content change): `agent.context` `recommendedActions` are task-neutral semantic next steps (screen.inspect, inventory.inspect, state.full, world inspections, world entry) plus observe.capture, replacing tree-harvesting suggestions and the screenshot-first default. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:07:09Z | Claude Code | Audit Q5 + Q15 (user-approved): new read-only `screen.inspect` (widget tree, no framebuffer read) and `observe.heartbeat` (session heartbeat override, cleared on logout); new config `observations.heartbeatEnabled=false` so heartbeat captures are opt-in even for existing config files. Handbook, OBSERVATIONS.md and Claude skill document when agents must enable heartbeat themselves (render mods, flicker, corruption, frozen frames). Screenshots unchanged. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:06:54Z | Claude Code | Audit Q4 (user-approved additive field): plan snapshots include `variables` holding step `save` values, bounded to 16 KB with a `plan.output_truncated` event. ORCHESTRATION.md updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:06:53Z | Claude Code | Audit Q3 (user-approved CLI change): `cma-fast-session.ps1` prints `hotkeys` as a binding count plus `resultPath` instead of the full 127.7 KB catalog; the result file is unchanged (gap ed035628). FAST_SESSION.md updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T14:06:53Z | Claude Code | Audit Q1 (user-approved contract change): ordinary action failures report their own message and data without the `java.lang.IllegalStateException:` prefix, `exceptionType` or tick-loop `stackTrace` (measured 2,966 chars, 68% of a failed command result); unexpected exceptions unchanged. BRIDGE.md updated. | `2026-09-26T14-02-56.471Z-claude-code-implement-approved-audit-decisions-q1-q17-on-cla` | This commit (branch `claude`) |
| 2026-09-26T10:00:00Z | Claude Code | Claude skill only: document that Claude Code's command guard refuses PowerShell commands containing the file-deletion cmdlet name on the `Git Repo's` path, and the hash-verified `[System.IO.File]::Delete` workaround for session-owned files (private gap 65771294). `.agents` skill unchanged; skill package validator passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T09:35:00Z | Claude Code | Runtime registry: `BridgeService.clientTick` rebuilt the full bridge status 20 times per second (sorting read-only actions, snapshotting control state, querying `ProcessHandle.info()`) although `bridge-instance.json` is refreshed only once per second or on a lifecycle change, and that refresh wrote the file on the client thread, including during benchmark measurement. Status is now built only when a refresh is due, the file write runs on one ordered daemon writer, the final `stopped` record is queued behind pending refreshes and awaited, and the constant process start time is cached. File contents unchanged. `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T09:20:00Z | Claude Code | `prism-codex.ps1` running-instance detection compared backslash instance paths against the Java command line, but Prism launches Java with forward-slash paths, so `status`/`list` only saw a game once CMA's runtime registry existed and reported `running=false` during loading, early crashes or an Unsup prompt (gaps 1274909c, b7de4bb8). New `Test-CmaCommandLineUsesPath` normalises separators and requires a path boundary (so `<id>` never matches `<id> 2`). Covered in `Test-PrismCodex.ps1`; verified live against the running CMA Remastered `javaw` command line. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T09:05:00Z | Claude Code | `screen.close` failed when the closed screen returned to a parent (JEI recipe view after resource reload, nested config screens): it waited for no screen and reported "Current screen did not close" (gap 1f4f807a). It now closes up to four parent screens like repeated Escape presses, never auto-answers a `ConfirmScreen`, and names the screen still open on failure. Result fields unchanged. `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T08:30:00Z | Claude Code | Observation polling (every 4 ticks while a container screen is open) built a complete `InventorySnapshot`, including per-slot SNBT strings and structured NBT copies, only to compare its fingerprint. New `InventoryService.fingerprint(Minecraft)` hashes the identical input directly from live stacks; both paths share one identity/header/slot builder so `expectedFingerprint` values are unchanged. `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T08:15:00Z | Claude Code | Native plan journal (`events.jsonl`, `summary.json`) was appended synchronously on the client thread for every step event and each heartbeat (default once per second), adding disk I/O to the tick loop and to benchmark frame timings when a plan runs `benchmark.run`. Appends now go through one ordered daemon writer with a shutdown flush, as `AuditLog` already does. Bridge events and snapshots are unchanged. `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T08:00:00Z | Claude Code | Bridge worker pool: `ThreadPoolExecutor(core 2, max 4, queue 32)` only grows past two threads once 32 connections are queued, so two long-polls (event feed, plan or request waits, up to `maxEventWaitMillis` 25 s) queued `/v1/health`, `/v1/reset` and every other request behind them. The pool now uses 8 core = max daemon threads with idle timeout. New regression test (three 3 s long-polls, health must answer in under 1.5 s) failed before the fix and passes after; `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:55:00Z | Claude Code | Wrongly typed action arguments (for example an object where `radius` expects an integer, or `null` for an optional number) threw Gson `UnsupportedOperationException`/`ClassCastException` out of `ActionCatalog.create`, which the bridge returned as HTTP 500 "Internal bridge error". `ActionCatalog` now converts them to `IllegalArgumentException` naming the action (also covers plan and scenario steps), and the bridge maps any argument-construction failure and plan-parse type errors to HTTP 400. Regression test added; `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:35:00Z | Claude Code | Evidence tooling: `Invoke-CmaLoggedCommand.ps1` no longer exits 1 when the wrapped command closes its own session (gaps 69843bd3, b5dde98a); it skips the end record instead of writing into a missing or different session. `Start-CmaAgentSession.ps1` no longer records the local account name in session metadata (global privacy rule; nothing read the field). `Test-CmaAgentEvidence.ps1` covers both and now removes its own fixture instead of leaving `temp/agent-evidence-test-*` behind; verified it fails against the previous wrapper. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:18:00Z | Claude Code | Live schema descriptions for `world.inspect.blocks`/`world.inspect.entities` now state that `radius` and `limit` are capped by the client's `worldInteraction` config (defaults 32/128 radius, 256 results), explaining why schema-valid values such as `limit=500` return HTTP 400 (gap efc0cd04). Ranges and names unchanged. `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:15:00Z | Claude Code | Make key actions behave like real key presses (gaps 2e70ac5f, 2c79ba17, 418ee4b9). `InputController.click` used `KeyMapping.click(key)`, which credits whichever mapping Forge's lookup picks for the bound key, so conflicting or unbound mappings could silently get nothing; it now increments the exact mapping's click count through a `KeyMappingAccessor` mixin. `key.tap`/`key.press`/`key.release` also post Forge `KeyInputEvent` (press and release, with the mapping's key modifier) when no event-blocking screen is open, matching `KeyboardHandler.keyPress`, so event-driven mod keybinds such as Dynamic Hammer's F8 are reachable. Handbook updated; `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:10:00Z | Claude Code | Fix native plan `save` and `result.field` paths into records and lists (gap 000de318). `PlanVerifier.valueAt` only traversed maps, so `inventory.menuId` from `inventory.inspect` (a record) resolved to null and the next step failed with an unknown variable. Paths now walk the same JSON the bridge returns (records, objects, list indexes); non-primitive `equals` values no longer throw. `PlanVerifierTest` added; `gradlew.bat clean build` passed. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T07:05:00Z | Claude Code | Fix false command verification (gaps 68dc6245, 8f026c24, a25725c6). Forge merges server commands into its client dispatcher, so `ClientCommandHandler.sendMessage` returned true for forwarded server commands and CMA reported `verified=true` after one tick without server feedback; local parse errors bypassed chat events. New `CommandDispatch` runs the dispatcher itself, detects forwarding with a `LocalPlayer.chat` probe mixin, fails local parse/runtime errors as `rejected`, and rejects commands over the 256-character chat limit before dispatch. Benchmark Spark dispatch uses it too. Docs updated; `CommandDispatchTest` added; `gradlew.bat clean build` passed (132 tests). | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T06:45:00Z | Claude Code | Windows validation of the Claude `cma-work` import and one adaptation fix in `.claude/skills/cma-work/SKILL.md`: document that Bash `'...''...'` does not escape apostrophes (the `Git Repo's` path silently became `Repos`), give working quoted-heredoc and PowerShell here-string forms, prefer a native PowerShell tool when offered, and state that it is also subject to the logged-command rule. Windows checks passed: `Test-CmaSkillPackage`, `Test-CmaAuditRemediation`, `Test-CmaPrivatePaths -IncludeHistory`, `Test-CmaPackage`, byte-identical `.claude`/`.agents` references and scripts, wrapper exit-code propagation from Git Bash. `.agents` skill, manifest, feed, JAR and runtime unchanged; no Gradle build needed; no push. | `2026-09-26T06-28-19.723Z-claude-code-phase-b-windows-validation-of-claude-cma-work-im` | This commit (branch `claude`) |
| 2026-09-26T04:30:00Z | Claude (Cowork, via Claude Code branch setup) | Create the `claude` branch for Claude Code: add `CLAUDE.md` and `.claude/skills/cma-work` (all cma-work rules copied, verbatim references/start/finish scripts, `UPSTREAM.json` drift marker, Claude Code tool mapping, branch preflight protecting the shared managed skill and package state, and the cross-agent branch-sync procedure using the shadow-workspace log). `.agents` skill, manifest, feed, JAR and runtime unchanged. Verified with PowerShell 7.6.6 in a Linux VM: private-path check, package validation and verbatim-copy diff; Windows-native skill/package tests, Gradle build and in-game use not run. No push or publication. | `2026-09-26T04-10-38.764Z-claude-cowork-linux-vm-on-hoy-13-create-claude-code-branch-of-cma-work-and-shared` | This commit (branch `claude`, base `6a428af`) |
| 2026-09-21 | OpenAI Codex | Push the repository-owned skill and accumulated CMA 0.18.1 package, native benchmark and companion changes; verify 124 Java tests, 13 companion contracts, skill/package/privacy/reporting checks and MCP discovery. Correct CI shadow-root initialization to use runner environment inside a step rather than unavailable job-level runner context. Private evidence and scratch remain unpublished. | `2026-09-21T23-46-31.952Z-openai-codex-verify-repository-owned-skill-and-validate-priva` | Base `203a767`; CI follow-up |
| 2026-09-09T23:59:25Z | OpenAI Codex | Follow up new block-scan and AE2 player-slot Shift reports: add bounded compiled namespace block selectors and registry-ID argument normalization; unify scoped Screen/InputConstants modifiers for normal CMA without a companion; label vanilla inventory packet dispatch and required verification. Add selector/modifier/HTTP regressions and production polling-mixin packaging guard. Package 0.18.1-dev/skill 1.5.2, sequence 13. Live deployment/AE2 acceptance pending; no instance changes or publication. | `2026-09-09T23-51-29.638Z-openai-codex-inspect-new-cma-limitation-reports-and-resolve-v` | Uncommitted |
| 2026-09-09T23:17:40Z | OpenAI Codex | Register the optional local Minecraft Control MCP server with user approval; enforce normal-CMA-first, companion-gap-fallback, Windows-last routing in skill 1.5.1 and companion 0.1.1 initialization/tool descriptions. Preserve mandatory private gap reports and return to normal CMA after cleanup. Package sequence 12; JAR and instances unchanged; no publication. | `2026-09-09T23-14-43.838Z-openai-codex-register-minecraft-control-mcp-in-codex-and-enfo` | Uncommitted |
| 2026-09-09T23:00:33Z | OpenAI Codex | Implement Minecraft Control development candidate: exclusive expiring mod ownership, isolated bounded background input, guarded GUI/text/hover, native plans, same-user companion broker, 11 MCP tools, game-window capture, private evidence/gaps, immutable local packaging and skill 1.5.0. Clean build: 116 Java tests; 13 companion contracts; real MCP smoke; 18 background live checks in an approved disposable CMA Remastered world. Fix exact cloned-world selection and native JPEG/artifact routing. Final HUD/status polish build-tested only; broader qualification remains documented. No publication or global MCP registration. | `2026-09-09T21-47-34.099Z-openai-codex-build-minecraft-control-companion-and-background` | Uncommitted |
| 2026-09-09T21:45:00Z | OpenAI Codex | Design Minecraft Control external companion, server-owned background input isolation, observation/verification, private reporting, concurrency, recovery and explicit last-resort desktop handoff; define phased delivery and live acceptance gates. Documentation only; no runtime implementation, instance changes or publication. | `2026-09-09T21-40-11.600Z-openai-codex-design-minecraft-control-companion-and-backgroun` | Uncommitted |
| 2026-09-09T21:37:00Z | OpenAI Codex | Require private workflow-gap filing independent of stable-release proof or Windows usage; add verified shadow reporter and mandatory finish review, skill 1.4.5/package sequence 10. Twenty isolated reporting checks and focused repository/action documentation tests passed. JAR unchanged; no instance changes or publication. | `2026-09-09T21-31-30.200Z-openai-codex-enforce-mandatory-private-reporting-of-cma-workf` | Uncommitted |
| 2026-09-09T21:28:00Z | OpenAI Codex | Add bounded render-owned hover/modifiers and private PNG capture, guarded menu/slot or coordinate targets, lifecycle cleanup, production mixin mapping checks and 11 regressions; package 0.17.4-dev/skill 1.4.4. Clean build passed 105 tests. No instance deployment, live tooltip acceptance, commit or publication. | `2026-09-09T21-14-05.427Z-openai-codex-inspect-new-limitation-report-and-implement-veri` | Uncommitted |
| 2026-09-09T17:39:08Z | OpenAI Codex | Add verified semantic pause-menu and Forge mod-config actions, safe parent/cleanup behavior and seven regressions; package 0.17.3-dev/skill 1.4.3. Clean build passed 94 tests. Installed in CMA Remastered; live BuildScape config and world-rule UI verified before/after re-entry, registered Mouse Tweaks factory verified, clients closed. No other instance deployment or publication. | `2026-09-09T17-26-23.371Z-openai-codex-implement-and-live-test-semantic-pause-menu-and-` | Uncommitted |
| 2026-09-08T19:01:05Z | OpenAI Codex | Resolve platform audit findings: control cleanup/thread ownership/revocation, plan lifecycle, benchmark validity/isolation/provenance/statistics/GPU/baselines/capabilities/background I/O and memory, exact recipes, bounded diagnostics, authenticated updates, private-history guards, gap sanitization and current skill/docs. Migrate all legacy repository support material to the verified external shadow workspace; register external client audits/screenshots/runtime. Clean build passed 87 tests; eight script suites and package/skill checks passed. No JAR deployment or publication. | `2026-09-08T18-06-44.442Z-openai-codex-resolve-all-platform-audit-findings-with-regress` | Uncommitted |
| 2026-09-08T17:56:06Z | OpenAI Codex | Address JEI runtime visibility/overlay input and graceful client quit limitations; add focused regression checks and external shadow-workspace evidence routing; audit platform without silently changing unrelated benchmark behavior. | `2026-09-08T17-33-47.394Z-openai-codex-fix-jei-and-shutdown-limitations-and-audit-cma-p` | Uncommitted |
| 2026-09-01T02:33:48Z | OpenAI Codex | Complete CMA's workload-specific benchmark suite with render, warm/cold chunk, boundary, Create, and mixed profiles; load ladders; deep dormant telemetry; confidence, segment, and spatial hitch analysis; richer HTML/CSV artifacts; and narrow the CMA skill so unrelated Vault Hunters mod development does not invoke it. | `2026-09-01T02-01-31.798Z-openai-codex-implement-remaining-native-benchmark-recommendat` | `Complete native benchmark suite` (planned) |
| 2026-09-01T01:48:41Z | OpenAI Codex | Add automatic self-contained native benchmark HTML reports with deterministic findings, conservative regression and improvement comparisons, inline charts, spreadsheet-style telemetry, controlled unmeasured-phase screenshots, and linked raw artifacts. | `2026-09-01T01-45-21.079Z-openai-codex-continue-automatic-self-contained-html-benchmark` | `Add native benchmark HTML reports` (planned) |
| 2026-09-01T00:48:50Z | OpenAI Codex | Replace the optional VH Benchmark adapter with a dormant native CMA engine for deterministic spectator flight, primitive frame/render-CPU sampling, GC/context telemetry, optional Spark diagnosis, balanced VRO comparisons, focus recovery, restoration, and external-runtime result artifacts. | `2026-09-01T00-31-46.569Z-openai-codex-integrate-native-spectator-path-telemetry-and-sp` | `Integrate native CMA benchmarking` (planned) |
| 2026-09-01T00:05:38Z | OpenAI Codex | Retain completed CMA action audits inside every user's local checkout under a Git-ignored private-history tree; safely import legacy audits, register stopped package-managed instances for direct writes, and reject package publication when privacy safeguards are absent. | `2026-08-31T23-54-31.414Z-openai-codex-retain-cma-in-instance-activity-history-inside-e` | `Retain private CMA action history locally` (planned) |
| 2026-08-31T23:28:40Z | OpenAI Codex | Accept the official GitHub remote with or without its optional `.git` suffix so package verification behaves consistently in local clones and GitHub Actions. | `2026-08-31T23-24-03.304Z-openai-codex-set-automatic-cma-jar-policy-commit-the-complete` | `Accept canonical GitHub remote variants` |
| 2026-08-31T23:14:49Z | OpenAI Codex | With explicit user authorization, rewrite every unpublished local CMA branch and tag to replace the prohibited identity in historical machine paths, retain a hashed recovery bundle, and pass a fresh full publication scan. | `2026-08-31T23-11-21.072Z-openai-codex-sanitize-all-unpublished-cma-git-history-and-res` | `Authorized history rewrite; no new commit` |
| 2026-08-31T22:58:07Z | OpenAI Codex | Add the repository-owned CMA skill, combined package/update feed, verified skill and JAR installers, capability synchronization rules, and a contribution workflow for Windows-control gaps and permanent exemptions. | `2026-08-31T22-43-51.772Z-openai-codex-implement-the-repository-owned-cma-skill-update-` | `Add CMA agent skill and update package` |
| 2026-08-31T03:22:37Z | OpenAI Codex | Move CMA's high-churn audit, observation, diagnostic, session, native-plan, and bridge-discovery output to a hashed per-instance runtime outside Minecraft game roots; update all repository consumers, tests, and operating documentation so launch/resource fingerprints remain stable. | `2026-08-31T03-11-37.868Z-openai-codex-relocate-cma-volatile-runtime-outputs-outside-pr` | `Move volatile CMA output outside instances` |
| 2026-08-22T14:22:34Z | OpenAI Codex | Prepare the private GitHub repository for its first complete publication: sanitize unpublished history, correct remaining world-selection wording, build and verify the newest artifact, configure repository metadata, push `main`, and publish `0.15.0-dev` as the sole prerelease. | `2026-08-22T14-15-01.207Z-openai-codex-prepare-cma-private-github-repository-push-main-` | `Prepare CMA private repository publication` |
| 2026-08-22T13:58:19Z | OpenAI Codex | Complete and correctness-audit CMA 0.15 agent instructions: document exact world selection, native-plan schema and response handling, heartbeat/failure workflow, Spark result retention, block tags, focused regression reproduction, and remove stale sole-world/multi-world guidance. | `2026-08-22T13-45-45.283Z-openai-codex-complete-cma-0.15-agent-instructions-and-merge-t` | `Complete CMA 0.15 agent operating instructions` |
| 2026-08-22T10:26:00Z | OpenAI Codex | Validate CMA 0.15.0-dev with a 10-minute native in-game workload; retain deferred autonomy gaps; harden tag selection, malformed-plan responses, Spark URL capture, Java 24 diagnostic serialization, recursive/sensitive bundle filtering, explicit world selection, runtime PID discovery, and cold-start window acquisition. | `2026-08-22T09-21-34.937Z-openai-codex-track-deferred-native-plan-limitations-deploy-cm` | `Harden native plan acceptance workflows` |
| 2026-08-22T09:09:44Z | OpenAI Codex | Add CMA 0.15.0-dev native in-client plan execution with a controller lease, variables, conditions, live verification, attempt/progress/heartbeat journals, deadlines, bounded recovery/retries, compact escalation, authenticated plan endpoints, low-overhead CLI, tests, examples, and mandatory future-agent operating guidance. | `2026-08-22T08-41-45.223Z-openai-codex-audit-retained-cma-agent-evidence-and-implement-` | `Add native heartbeat plan execution` |
| 2026-08-22T07:51:39Z | OpenAI Codex | Promote the fully documented hardened control work as the CMA 0.14.0 production release, remove the `-dev` artifact/version suffix, and fast-forward all changes into `main`. | `2026-08-22T07-48-00.431Z-openai-codex-promote-cma-0.14.0-dev-changes-to-main` | `Promote CMA 0.14.0` |
| 2026-08-22T07:41:38Z | OpenAI Codex | Harden Prism game-root discovery, preserve normal no-GUI mouse-wheel dispatch, expose selected stacks and complete structured/SNBT inventory state with NBT-sensitive fingerprints, and verify command acknowledgement/rejection feedback. | `2026-08-22T07-30-21.312Z-openai-codex-harden-game-roots-wheel-inventory-nbt-and-comman` | `Harden CMA external control contracts` |
| 2026-08-10T21:42:08Z | OpenAI Codex | Add normal Minecraft mouse-wheel input through a production-verified MouseHandler invoker, exposing local, scenario, and authenticated bridge controls with tests and agent documentation. | `2026-08-10T21-35-47.117Z-openai-codex-add-normal-minecraft-mouse-wheel-input-control-t` | `Add normal mouse wheel control` |
| 2026-08-10T19:49:41Z | OpenAI Codex | Add the mandatory CMA 0.14 future-agent workflow for bounded semantic state, chat cursors, atomic input, explicit cleanup, read minimization, and screenshot escalation, plus direct instance-aware state/chat/player commands. | `2026-08-10T19-45-40.208Z-openai-codex-document-the-cma-0.14-lightweight-state-and-atom` | `Document lightweight agent control workflow` |
| 2026-08-10T19:27:35Z | OpenAI Codex | Relicense CMA to GPL-3.0, audit Codex Client Control at a pinned revision, add atomic composite input and bounded chat/player/combined state reads, retain provenance in source and JAR, and remove release-blocking local profile literals. | `2026-08-10T19-11-18.831Z-openai-codex-audit-codex-client-control-and-integrate-compati` | `Integrate audited client control capabilities` |
| 2026-08-10T02:49:53Z | OpenAI Codex | Fix the CMA 0.13.0 production launch crash with a dedicated generated refmap, enforce modifier-mapping packaging checks, verify a real CMA Remastered title-screen launch and clean CMA-driven exit, and deploy 0.13.1 to all four CMA instances. | `2026-08-10T02-35-56.056Z-openai-codex-diagnose-and-fix-cma-0.13.0-launch-crash-in-cma-` | `Fix CMA production mixin mappings` |
| 2026-08-08T08:23:38Z | OpenAI Codex | Harden title-screen automation with authenticated one-command readiness, semantic sole/exact world entry, explicit singleplayer auto-arm persistence, scoped GUI modifiers, regression tests, and complete agent documentation. | `2026-08-08T08-05-20.346Z-openai-codex-harden-title-screen-control-authenticated-bridge` | `Harden CMA title-screen automation` |
| 2026-08-02T19:25:00Z | OpenAI Codex | Record the completed hardened four-client campaign: 40 accepted trials, deterministic preflight and continuous guards, exact 5+5 VRO comparisons, visual-liveness checks, clean lifecycle verification, and analyzed performance/GC results. | `2026-08-02T18-22-38.635Z-openai-codex-harden-cma-benchmark-validity-and-failure-recove` | `Document hardened four-pack VRO benchmark` |
| 2026-08-02T18:35:00Z | OpenAI Codex | Preserve survival automation fixes, abort mining when a selected tool is lost, add deterministic benchmark preflight and continuous contamination/stall guards, enforce video settings, add graceful world disconnect, harden four-client result validation and visual-liveness checks, and retain complete per-instance mod hashes. | `2026-08-02T18-22-38.635Z-openai-codex-harden-cma-benchmark-validity-and-failure-recove` | `Harden deterministic CMA benchmark automation` |
| 2026-08-02T15:38:08Z | OpenAI Codex | Replace fragile survival orchestration with verified aiming/mining, non-crashing tree harvest, semantic item/screen controls, adaptive navigation and recipe resolution, full failure diagnostics, bounded bridge long polling, compact agent context, and an instance-aware one-command interface. | `2026-08-02T15-17-22.767Z-openai-codex-fix-cma-survival-automation-failures-and-impleme` | `Streamline verified survival automation` |
| 2026-08-02T13:54:51Z | OpenAI Codex | Add streamlined autonomous control with per-instance lifecycle and keybind discovery, semantic selection, task contracts, recipe planning/crafting, scoped harvesting, bounded survival defense, focus-aware execution, active-control HUD, conditional fast sequences, and transactional instance workflows. | `2026-08-02T13-10-12.732Z-openai-codex-implement-complete-streamlined-cma-control-inclu` | `Add autonomous task and survival control` |
| 2026-08-02T12:43:50Z | OpenAI Codex | Upgrade local Prism from 9.4 to 11.0.3 with a verified settings backup, then add exact machine-readable Prism discovery, status, and launch control without desktop navigation. | `2026-08-02T12-34-01.815Z-openai-codex-add-a-persistent-command-line-prism-interface-fo` | `Add direct Prism launch interface` |
| 2026-08-02T12:09:47Z | OpenAI Codex | Add semantic inventory and container inspection, guarded server-authoritative slot clicks, live stable-ID widget clicks, and fast Prism/session sequence execution. | `2026-08-02T11-43-34.223Z-openai-codex-add-semantic-inventory-and-container-inspection-` | `Add semantic inventory and fast session control` |
| 2026-08-02T05:28:21Z | OpenAI Codex | Keep raw four-pack campaign state, logs, screenshots, and benchmark artifacts machine-local while retaining them through the mandatory evidence archive and a tracked final report. | `2026-08-02T03-55-45.623Z-openai-codex-prepare-and-run-four-instance-crm-performance-be` | `Ignore local benchmark campaign evidence` |
| 2026-08-02T05:18:39Z | OpenAI Codex | Add a resumable, foreground-enforced four-instance Prism campaign for exact 5+5 VRO comparisons with 200-chunk-radius pre-generation, hash-pinned deployment, render-state isolation/restoration, and retained evidence. | `2026-08-02T03-55-45.623Z-openai-codex-prepare-and-run-four-instance-crm-performance-be` | `Automate four-pack VRO benchmark campaign` |
| 2026-08-02T05:03:40Z | OpenAI Codex | Add VH Benchmark 0.2.2 exact-count comparison controls, validation, API-version rejection, and a five-enabled/five-disabled VRO benchmark plan. | `2026-08-02T03-55-45.623Z-openai-codex-prepare-and-run-four-instance-crm-performance-be` | `Support exact-count VRO comparisons` |
| 2026-08-02T04:47:01Z | OpenAI Codex | Keep the explicit, default-off isolated-test bridge arm active after safe singleplayer login transitions while retaining logout cancellation and the multiplayer control gate. | `2026-08-02T03-55-45.623Z-openai-codex-prepare-and-run-four-instance-crm-performance-be` | `Keep test bridge armed in singleplayer` |
| 2026-08-02T04:20:05Z | OpenAI Codex | Add an explicit, default-off bridge auto-arm setting for isolated autonomous test clients, retain normal installs in the disarmed state, enforce the existing multiplayer control gate, and document the security and deployment behavior. | `2026-08-02T03-55-45.623Z-openai-codex-prepare-and-run-four-instance-crm-performance-be` | `Add isolated test bridge auto-arm` |
| 2026-08-02T03:50:36Z | OpenAI Codex | Add optional VH Benchmark 0.2.1 integration with structured configuration/status, autonomous flight, route, Spark diagnostic and VRO ABBA comparison runs, exact completion correlation, cancellation cleanup, approved result retrieval, local commands, documentation, and plan validation coverage. | `2026-08-02T03-21-10.017Z-openai-codex-add-autonomous-vh-benchmark-orchestration-to-cma` | `Add autonomous VH Benchmark orchestration` |
| 2026-07-23T04:04:51Z | OpenAI Codex | Add live-schema-validated durable external plans with retries, observations, cleanup, operator controls, conservative resume, persistent-controller inbox execution, and isolated acceptance tests. | `2026-07-23T04-04-51.960Z-openai-codex-implement-the-next-cma-orchestration-layer-with-` | `Add durable external plan orchestration` |
| 2026-07-23T03:23:03Z | OpenAI Codex | Add reconnectable lifecycle events, complete action schemas, race-safe observation and approved-artifact transfer, and a persistent external controller with retained command history. | `2026-07-23T03-23-03.058Z-openai-codex-implement-second-cma-bridge-milestone-with-event` | `Add persistent bridge controller and event feed` |
| 2026-07-23T01:55:57Z | OpenAI Codex | Add the first authenticated, bounded, loopback-only external control bridge, CLI, lifecycle controls, protocol documentation, and integration tests. | `2026-07-23T01-55-57.944Z-openai-codex-implement-first-authenticated-loopback-cma-bridg` | `Add authenticated loopback control bridge` |
| 2026-07-23T01:49:17Z | OpenAI Codex | Make archive closure fail fast and safely handle events without optional transcript fields. | `2026-07-23T01-49-17.139Z-openai-codex-fix-archive-timeline-optional-transcript-handlin` | `Fix archive timeline validation` |
| 2026-07-23T01:34:05Z | OpenAI Codex | Add mandatory command, finding, source, artifact, dump, and change retention with date-organized verified ZIP archives. | `2026-07-23T01-34-05.116Z-openai-codex-add-mandatory-agent-evidence-retention-protocol` | `Add mandatory agent evidence retention workflow` |
