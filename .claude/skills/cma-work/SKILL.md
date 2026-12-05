---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "1.5.6-claude.15"
  package-sequence: "29"
  agent: "claude-code"
  derived-from: ".agents/skills/cma-work (see UPSTREAM.json)"
---

# CMA work (Claude Code edition)

Claude Code adapter of `.agents/skills/cma-work`. Every Codex skill rule applies unchanged; **Claude Code** sections map
those rules to Claude Code's tools (where they seem to conflict, the stricter reading wins). Use the repository and
running client's live schema as authority without loading the entire handbook for ordinary tasks.

## Scope gate

Invoke this skill only when at least one of these is the requested task:

- change, test, package, install, update, release, or diagnose CMA itself;
- launch, stop, ready, or inspect a Minecraft client through CMA's operating workflow;
- use CMA to control or observe the game, run a benchmark, or perform a requested in-game task.

CMA being installed in an instance is incidental, not a trigger. Vault Hunters work is not automatically CMA work.
Ordinary development in another mod—including mixin merging, particles, textures, models, source or JAR inspection,
build fixes, and offline data analysis—does not use this skill unless the user also asks to launch or control the client
through CMA. Do not start an evidence session, update check, local-history sync, or CMA reference load for an
out-of-scope task. If CMA becomes necessary later, invoke the skill at that point.

## Claude Code: environment, preflight, and managed user copy

Run natively on the Minecraft host (Windows or Linux) in `<cma-repo-path>` (or `$env:CMA_ROOT`) on `main`, or a
short-lived task worktree from `main` when editing concurrently. Never attempt CMA work in WSL, a VM, or a cloud
sandbox. Linux needs PowerShell 7 (`pwsh`) and util-linux `setsid`.

Claude Code's Bash tool is Git Bash (Windows) or login shell (Linux). Run CMA PowerShell scripts as
`pwsh -NoProfile -File <script> ...` (fallback `powershell` only if `pwsh` is missing) from the repo root; prefer the
native PowerShell tool when available so paths with spaces or apostrophes are not mis-quoted. Prefix
`Set-Location -LiteralPath '<repo>'` (PowerShell) or `cd "<repo>"` (Bash) when opened outside the checkout.

Before startup, and without other inspection:

1. Confirm `git branch --show-current` is `main` (or your concurrent task branch/worktree). Never push, force-reset, or
   publish without explicit user authorization. The former permanent `claude` branch is retired.
2. Read `.claude/skills/cma-work/UPSTREAM.json`. If `skillSha256` differs from `skill.sha256` in
   `updates/manifest.json`, review and port shared contracts after startup before other work (preserving conversation
   IDs, managed-copy destination, and feed acknowledgement; do not copy startup scripts wholesale; record as
   `-Type change`).
3. Run `pwsh -NoProfile -File scripts/agent/Get-CmaAgentSession.ps1` (error = none open for this
   `CLAUDE_CODE_SESSION_ID`). If it reports a session whose `Purpose` is not your task, stop and never log into another
   conversation's session.

Claude-only adapter changes go in `.claude/skills/cma-work`; leave `.agents/skills/cma-work`, `updates/manifest.json`,
`updates/feed.jsonl`, and `libs/` untouched unless explicitly authorized or performing a package release.

**Managed user copy:** Installed to `%USERPROFILE%\.claude\skills\cma-work` (override: `CMA_CLAUDE_SKILLS_ROOT`),
verified against `claudeSkill.sha256`, and refreshed by `Start-CmaWork` with `-SkillAgent claude`. Outside the repo, run
the installed copy's `scripts\Start-CmaWork.ps1` (resolves the canonical checkout from saved package state). Never edit
the installed copy; edit `.claude/skills/cma-work` in the repo and let the updater refresh it.

## Start first

Evidence is scoped per checkout and conversation (`CLAUDE_CODE_SESSION_ID` automatically for Claude Code, or a unique
stable `CMA_SESSION_CONTEXT` like `claude-code-<task>` on every command; Codex uses `CODEX_THREAD_ID`). Never use
another agent's selector; see [`docs/agent/EVIDENCE_CONCURRENCY.md`](../../../docs/agent/EVIDENCE_CONCURRENCY.md).

Before inspecting or changing anything except this file, root `CLAUDE.md` / `AGENTS.md`, and the preflight above, run:

```powershell
pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent 'Claude Code' `
  -Purpose '<specific task>'
```

This starts or reuses the mandatory evidence session, checks the verified package/update feed once, and syncs legacy CMA
action audits into the shadow workspace. Pass `-SkipUpdateCheck` only when explicitly requested for this task (never
infer; never skips private-history retention).

- **Read the feed next:** Run `pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1"` through
  the logged wrapper, read every unread entry in full before client work, and never filter `Start-CmaWork` output. Run
  `-Acknowledge` only after acting ([gui-and-updates.md](references/gui-and-updates.md)).
- **Updates & shared state:** Development-channel updates run `git merge --ff-only origin/main`; if not fast-forward, do
  not force anything—report to the user before reconciling. Package state and learned feed sequence are machine-wide and
  shared with Codex; mention any `learnedEntries` in the handoff.
- **Onboarding question:** If `onboardingQuestion` is non-empty, ask it before any JAR deployment and save via
  `scripts/package/Set-CmaPackagePreference.ps1` (never choose a policy yourself; the text names Codex because policy is
  shared machine-wide, so ask as written and explain it applies to Claude as well).

## Always-on Claude Code execution rules

- **Logged-command wrapper (Bash & native PowerShell):** Every Bash and native PowerShell command after startup
  (including `gradlew.bat` / `./gradlew`) runs through
  `pwsh -NoProfile -File scripts/agent/Invoke-CmaLoggedCommand.ps1 -Command '<PowerShell command>' -WorkingDirectory .`
  (`-Command` is PowerShell, not bash; propagates non-zero exits and `throw`) or `scripts/agent/cma run <<'EOF'`. Only
  exceptions: `Write-CmaAgentEvent.ps1`, `Add-CmaAgentArtifact.ps1`, `Get-CmaAgentSession.ps1`, and the finish script.
  Full `scripts/agent/cma` subcommands: [claude-adapter.md](references/claude-adapter.md).
- **Quoting trap:** In Bash, `'...Mod''s...'` is **not** an escaped quote (Bash joins it into `Mods` and silently
  targets the wrong path). Pass `'`-bearing commands via a quoted heredoc (`CMD=$(cat <<'EOF'` … `EOF` `)` with
  `-Command "$CMD"`, or `cma run <<'EOF'`), or in native PowerShell via a single-quoted here-string (`$cmd = @'` … `'@`
  and `-Command $cmd`).
- **Command-guard deletion rule:** Claude Code's command guard may refuse PowerShell text containing the file-deletion
  cmdlet name when the working path has spaces or an apostrophe (even inside strings). Delete only files this session
  created, after verifying their hash, via `[System.IO.File]::Delete(<path>)`, and avoid the deletion cmdlet name in
  report text.
- **Non-command event mapping:** Record decision-informing Read/Grep/Glob use with
  `Write-CmaAgentEvent.ps1 -Type source`; every repo Edit/Write with `-Type change` (file + purpose); tests with
  `-Type test`; decisions with `-Type decision`; final summary with `-Type handoff`; retain material evidence with
  `Add-CmaAgentArtifact.ps1`. Subagents and background tasks inherit all rules (pass explicitly and record results as
  events).
- **Shadow workspace & tracked Claude paths:** Keep all audits, screenshots, benchmarks, evidence, archives, and Claude
  notes/transcripts/scratch/reports in the external shadow workspace shared with Codex (resolved from `origin`, override
  `$env:CMA_CODEX_WORKSPACES_ROOT`, default `%LOCALAPPDATA%\codex-workspaces\CodexMinecraftAugment` on Windows or
  `$XDG_DATA_HOME/codex-workspaces/CodexMinecraftAugment` / `~/.local/share/codex-workspaces/CodexMinecraftAugment` on
  Linux; shared across `main` and worktrees). Never commit private files, `.claude/` settings, local memory, or
  transcripts (only `.claude/skills/cma-work`, `.claude/skills/cma-bulk-*`, and `.claude/skills/cma-cake-soak` are
  tracked).
- **Prevent half-closed sessions:** Tool timeouts (2 min default, 10 min max), interrupts, or TaskStop kill the wrapper
  without `command.end` (close records them interrupted, losing the result). Run long commands (soaks,
  `cma-fast-session ready` / `run`, launches, waits) through the wrapper with `run_in_background` and wait for
  completion instead of killing them. Verify `OpenCommands == 0` via `Get-CmaAgentSession.ps1` before `Finish-CmaWork`
  (note deliberate stops in summary). Finish immediately when the CMA task ends before switching tasks (an abandoned
  session requires an owner-approved stale close). If startup warns of a stale session, tell the user and never reuse or
  close it without their approval.

## Route the task

**Testing comes first as scripts.** For any in-game test or plan, read
[`SCRIPTED_TESTING.md`](../../../docs/agent/SCRIPTED_TESTING.md) and run `mc-check` specs
(`tools/mc-check/Invoke-McCheck.ps1 -CmaRepo <resolved-cma-repo>`, ~1–2 s/action vs 15–30 s per model turn). Write
missing specs first; hand-drive only for failure investigation, visual judgement, or unexpected screens; delegated
workers get specs. Bulk multi-version runs use `.claude/skills/cma-bulk-*` (`cma-bulk-test`, `cma-bulk-spec-author`,
`cma-bulk-audit-gate`, `cma-bulk-runner-report`); Cake Vault soaks use `.claude/skills/cma-cake-soak`
(`tools/cma-cake-soak/`); additional bundled helpers live under `tools/cma-drive/`, `tools/mc-logscan/`, and
`tools/mcworld/`.

| Need | Read |
| --- | --- |
| Claude mechanics, `cma` CLI, `configure-bridge`, MCP naming, devrun, editions/Vault/ImGui, runtime-sweep lessons, test-runner checklist | [claude-adapter.md](references/claude-adapter.md) |
| Shared multi-edition, player-safety, ReplayMod/actor, and Vault workflows | [runtime-workflows.md](references/runtime-workflows.md) |
| Client readiness, semantic actions, observations, plans, benchmarks, JEI | [client-control.md](references/client-control.md) |
| Script parameters, exit codes, one-line invocations, `-File` logging | [script-parameters.md](references/script-parameters.md) |
| Feed step (`Get-CmaUpdates.ps1`), GUI checks (`CmaGuiHelpers.ps1`, owner-only), `cma-instance.ps1 list`/`install-mod -Restore` | [gui-and-updates.md](references/gui-and-updates.md) |
| Repository edits, builds, tests, commits, or releases | [repository-work.md](references/repository-work.md) |
| Installation, update policy, compatibility, or package sync | [updates-and-installation.md](references/updates-and-installation.md) |
| Companion fallback (only when normal CMA cannot perform/verify) | [minecraft-control.md](references/minecraft-control.md) |
| Workflow gaps, failed capabilities, missing verification, Windows fallback | [windows-control.md](references/windows-control.md) |
| Unified docs index, scripted tests, visual/multi-instance/camera pitfalls | [docs/agent/README.md](../../../docs/agent/README.md), [SCRIPTED_TESTING.md](../../../docs/agent/SCRIPTED_TESTING.md), [KNOWN_PITFALLS.md](../../../docs/agent/KNOWN_PITFALLS.md) |

Do not read every reference by default; use `CMA_AGENT_HANDBOOK.md` to open only the routed `docs/handbook/` chapter
for your task, and read all handbook chapters only for exhaustive documentation audits. Review upstream via `UPSTREAM.json`.

## Non-negotiable boundaries

- Never modify, launch, stop, or update a Prism instance without user authorization.
- Use normal CMA first (authenticated semantic actions, native plans, repo/Prism scripts, live schemas). Minecraft
  Control is a gap-filling fallback, not a convenience default: file the demonstrated normal-CMA gap first when safe
  (record workarounds too), consider scoped Windows control only when both fail, and return to normal CMA after verified
  cleanup.
- Client actions are server-visible player actions; respect permissions and the multiplayer mutation gate. Preserve
  conservative Baritone defaults; destructive actions must be explicit, narrow, verified, and cleaned up.
- Never expose the bridge token or add arbitrary shell, filesystem, or reflection access.
- Release owned input, stop navigation, and run declared cleanup on every exit path.
- Close every Minecraft client launched/used before handoff or stopping for any reason via
  `pwsh -NoProfile -File .\scripts\cma-instance.ps1 quit -Instance '<name>' [-TimeoutSec 60]` (standalone `client.quit`,
  waits for exact PID + start time, retries once, never force-kills, prints `{instance, pid, exited, retried, reason}`;
  exit 0 closed, exit 1 lingering—report PID to owner; never hand-roll the quit/poll loop). Keep open only if owner
  asked or is playing, and say so in the handoff.
- Install only the complete CMA JAR, never `-slim` or a second Baritone JAR. Never replace a JAR used by a running
  client (disk updates do not change the loaded JAR).
- Keep audits/artifacts under `<shadow-workspace>/logs/client-runtime/`; never stage, commit, package, publish, or
  submit private history/evidence. Preserve dirty trees, local commits, user files, and unreviewed evidence. Never
  modify Codex's configuration or managed skill copy directly.

## Capability and update rule

At first use per session, inspect the compact manifest and new feed entries unless explicitly skipped; apply verified
updates per local policy. The running bridge schema is authoritative while open; otherwise use installed JAR hash and
manifest. Use only the intersection of skill knowledge and installed/running capabilities. Before classifying a
Windows-control event as a confirmed upstream gap, prove the latest checked stable CMA still lacks it (this
classification gate never blocks mandatory private reporting below).

## Mandatory gap reporting

On any unavailable/broken CMA capability, workflow blockage, unverifiable required result, or necessary Windows
fallback, file a private report via `scripts/limitations/Report-CmaWorkflowGap.ps1` immediately after urgent input
cleanup—do not wait to be asked (telling the user, evidence notes, or workarounds do not count). Report even if Windows
control was unused/failed/exempt, if fixed in-task, or if updates were skipped/unavailable/deferred/no stable release
exists (record uncertainty honestly). Do not manufacture gaps for hypothetical features, unrelated mod bugs, or
corrected typos; link repeat findings. Verify `filed=true` and retain ID/path for handoff. Reports stay in the shadow
workspace (never Git); public submission needs explicit approval. Disclose reporter failure; never claim a gap-bearing
task is complete if filing failed.

## Claude Code: unified `main` workflow

CMA uses a single unified `main` branch for all agents (Codex, Claude Code, and others). Work directly on `main` in
`<cma-repo-path>` / `$env:CMA_ROOT`; when collaborating concurrently with another agent editing CMA, use a short-lived
task branch/worktree from `main` so edits and Gradle builds do not collide, then merge back into `main` when done (user
approval required before pushing).

## Finish

Use proportionate verification: runtime, Java, Gradle, resource, mixin, or packaging edits require
`gradlew.bat clean build` (`./gradlew clean build` on Linux); skill/docs/log-only edits require skill/package validators
and focused script tests (full Claude test-runner and edition release checklist:
[claude-adapter.md](references/claude-adapter.md)). Update the handbook only where behavior or contracts changed, append
the change fingerprint with agent name `Claude Code`, and state what was not tested in-game.

Verify `OpenCommands == 0` (`Get-CmaAgentSession.ps1`), review encountered gaps (`-GapReview no_gaps` or
`-GapReview reported`; finish rejects missing, contradictory, or malformed reviews—never bypass with the lower-level
close script), and pass `-ClientDisposition`: `none`, `closed` (`cma-instance.ps1 quit` output carries
`clientDisposition`), `lingering-after-shutdown` (logged shutdown but lingered; include PID in `-ClientNote`), or
`kept-open-owner-request` / `kept-open-owner-playing` with `-ClientNote` (instance + owner instruction). Finish refuses
while any named Prism instance still runs unless kept open by owner request (a client left idle for hours is a defect,
not a convenience), runs one final lightweight audit sync, and closes the session:

```powershell
pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -GapReview no_gaps `
  -ClientDisposition closed `
  -Summary '<changes, tests, commit/push, JAR, and deployment state>'
```
