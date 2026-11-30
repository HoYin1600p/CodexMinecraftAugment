---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "1.5.6-claude.11-linux.14"
  package-sequence: "23"
  agent: "claude-code"
  derived-from: ".agents/skills/cma-work (see UPSTREAM.json)"
---

# CMA work (Linux edition - Claude Code & Antigravity)

This is the Linux/agent edition of the repository-owned Codex skill `.agents/skills/cma-work`. Every rule of the Codex skill applies unchanged; agent-specific notes below explain how to satisfy those rules on the `linux` worktree with Claude Code or Antigravity (Gemini). Where readings seem to conflict, the stricter rule wins.

Use the repository and the running client's live schema as authority. Keep work reconstructable without loading the entire handbook for ordinary tasks.

## Scope gate

Invoke this skill only when at least one of these is the requested task:

- change, test, package, install, update, release, or diagnose CMA itself;
- launch, stop, ready, or inspect a Minecraft client through CMA's operating workflow;
- use CMA to control or observe the game, run a benchmark, or perform a requested in-game task.

CMA being installed in an instance is incidental, not a trigger. Vault Hunters work is not automatically CMA work. Ordinary development in another mod -- including mixin merging, particles, textures, models, source or JAR inspection, build fixes, and offline data analysis -- does not use this skill unless the user also asks to launch or control the client through CMA. Do not start an evidence session, update check, local-history sync, or CMA reference load for an out-of-scope task. If CMA becomes necessary later, invoke the skill at that point.

## Environment and branch preflight

Run natively on the Linux host that runs Minecraft (not WSL, a VM, or a cloud sandbox) from `/mnt/data/Minecraft/Tooling/CodexMinecraftAugment-claude` on branch `linux`. Linux requires PowerShell 7 (`pwsh`) and `setsid`. Prefix commands with `cd "/mnt/data/Minecraft/Tooling/CodexMinecraftAugment-claude"` (or pass `-RepositoryRoot`) when the session is not already opened there.

Before startup:

1. `git branch --show-current` must print `linux`. On the Masuary fork (`origin`), `main` and `claude` mirror upstream (`HoYin1600p`); never commit or push our work to `main` or `claude` without explicit approval. A divergence from `main` on `linux` is expected and does not block CMA work.
2. Read `.claude/skills/cma-work/UPSTREAM.json`. If its `skillSha256` differs from `skill.sha256` in `updates/manifest.json`, port any new Codex skill changes into `.claude/skills/cma-work` after startup and record a `change` event.
3. Evidence sessions are scoped per checkout and agent context (`docs/agent/EVIDENCE_CONCURRENCY.md`):
   - **Claude Code:** sets `CLAUDE_CODE_SESSION_ID` automatically.
   - **Antigravity / other agents:** set a unique, stable `CMA_SESSION_CONTEXT` (e.g. `export CMA_SESSION_CONTEXT="antigravity-<task>"`) and pass it to every command in the task.
   - Run `pwsh -NoProfile -File scripts/agent/Get-CmaAgentSession.ps1` (an error saying there is no active session means none is open for this context). Never log into another conversation's session.

## Managed user copy

`updates/manifest.json` binds `claudeSkill.sha256` to `.claude/skills/cma-work` (symlinked at `~/.claude/skills/cma-work` and registered in `~/.gemini/config/skills.json`). Outside the repository, run `~/.claude/skills/cma-work/scripts/Start-CmaWork.ps1` by its installed path; it resolves the canonical checkout from saved package state. Always edit `.claude/skills/cma-work` inside the repository and rebind with `scripts/agent/cma rebind-skill`.

## Start first

Before inspecting or changing anything beyond this file, root instructions, and preflight, run:

```bash
pwsh -NoProfile -File .claude/skills/cma-work/scripts/Start-CmaWork.ps1 \
  -Agent '<Claude Code|Antigravity>' \
  -Purpose '<specific task>'
```

This starts or reuses the mandatory evidence session, checks the verified package/update feed once, and synchronizes local CMA action audits into the shadow workspace. Pass `-SkipUpdateCheck` only if the user explicitly asks to skip it. If startup returns a non-empty `onboardingQuestion`, ask the user before any JAR deployment and save their answer with `scripts/package/Set-CmaPackagePreference.ps1`.

Right after startup, read the update feed through the logged-command wrapper:

```bash
./scripts/agent/cma run 'pwsh -NoProfile -File "$HOME/.claude/skills/cma-work/scripts/Get-CmaUpdates.ps1"'
```

Read every unread entry in full before launching or controlling a client, and run with `-Acknowledge` only after acting on them (see [gui-and-updates.md](references/gui-and-updates.md)).

### Logging & shadow workspace rules

After startup, run every terminal command through `scripts/agent/cma` (which wraps `Invoke-CmaLoggedCommand.ps1`; `-Command` text is PowerShell, not bash):

- `./scripts/agent/cma run <<'EOF'` / *PowerShell text* / `EOF` (avoids bash quoting issues)
- `./scripts/agent/cma event <type> <message> [ref]` (`source`, `decision`, `change`, `test`, `finding`, `note`, `handoff`)
- `./scripts/agent/cma artifact <path> <description>`
- `./scripts/agent/cma session-id`
- `./scripts/agent/cma fingerprint <purpose> [commit]` (appends `CHANGE_FINGERPRINTS.md` row)
- `./scripts/agent/cma rebind-skill [version]` (increments version and updates `claudeSkill.sha256` in `updates/manifest.json`)
- `./scripts/agent/cma gap-repeat <report-id> <note>`

Only the logging scripts (`Write-CmaAgentEvent.ps1`, `Add-CmaAgentArtifact.ps1`, `Get-CmaAgentSession.ps1`) and `Finish-CmaWork.ps1` run outside the wrapper. Record non-command reads that inform a decision as `-Type source`, file edits as `-Type change`, tests as `-Type test`, decisions as `-Type decision`, and the final summary as `-Type handoff`. Subagents inherit these rules.

All generated CMA support/runtime data (action audits, screenshots, benchmarks, agent evidence, notes, scratch files) goes into the external shadow workspace (`~/.local/share/codex-workspaces/CodexMinecraftAugment` or `$CMA_CODEX_WORKSPACES_ROOT`), never inside the Git repository. Do not commit `.claude/` settings, local memory, or transcripts (`.claude/skills/cma-work` is the only tracked `.claude` material).

## Route the task

Load only the reference file(s) needed for the current task (do not read `CMA_AGENT_HANDBOOK.md` in full unless doing an exhaustive documentation audit). In verbatim Codex references, read "Codex" as "the active agent".

- **Scripted in-game tests come first:** read [SCRIPTED_TESTING.md](../../../docs/agent/SCRIPTED_TESTING.md) and run tests as `mc-check` specs (`$REPOS/claude-skills/tools/mc-check/Invoke-McCheck.ps1`, ~1-2 s/action) rather than driving actions one per model turn. Drive by hand only for what a spec cannot do (investigating a failure, visual judgement, unexpected screen).
- **Workflows, editions, dev runs, Prism instances, and Vault Hunters (`vault.*`):** read [workflows-and-editions.md](references/workflows-and-editions.md) (bridge/compact reads, `cma-native-plan.ps1 commands`, `cma-devrun.ps1`, two-client Fabric dev multiplayer, Java 25 Loom, 1.18.2/1.21.1/26.x/SDL3 editions, `Test-CmaClientJar.ps1`, `install-mod`, `cma-new-world.ps1`, Dear ImGui/Axiom `window.*`, heartbeat captures, and `vault.*` testing).
- **Test scripting & runtime pitfalls:** read [test-scripting-pitfalls.md](references/test-scripting-pitfalls.md) before writing or debugging test loops, capture scripts, or multi-client QA (SSH forwards, `pwsh -Command` traps, `incidents`, `teleport.safe`/`onGround`, 240 POSTs/min rate limit, `key.tap`, `launch` wait-until, VH summary screens, KWin resize, idempotent captures).
- **Repository edits, builds, tests, commits, releases:** read [repository-work.md](references/repository-work.md).
- **Minecraft control, diagnostics, observations, plans, Prism:** read [client-control.md](references/client-control.md).
- **Script parameters, exit codes, one-liners:** read [script-parameters.md](references/script-parameters.md).
- **Update feed (`Get-CmaUpdates.ps1`), GUI screenshot helpers (`CmaGuiHelpers.ps1`), `install-mod -Restore`:** read [gui-and-updates.md](references/gui-and-updates.md).
- **Shared visual/camera/multi-instance pitfalls:** read [KNOWN_PITFALLS.md](../../../docs/agent/KNOWN_PITFALLS.md).
- **Installation, update policy, compatibility:** read [updates-and-installation.md](references/updates-and-installation.md).
- **Fallback companion (`minecraft-control`) and workflow gap reporting:** read [minecraft-control.md](references/minecraft-control.md) and [windows-control.md](references/windows-control.md) only when normal CMA cannot perform or verify the operation.

Instance bridge setup helper: `scripts/cma-instance.ps1 list` and `configure-bridge -Instance <id> -BridgePort <port> [-AutoArmOnStart true|false] [-AllowMultiplayerControl true|false] [-DisableBridge] [-DryRun]` (refuses running clients and port collisions; changing auto-arm or multiplayer control requires owner authorization).

## Non-negotiable boundaries

- Do not modify, launch, stop, or update a Prism instance unless the user authorized that instance work.
- Use normal CMA first: authenticated semantic actions, native plans, repository/Prism scripts, and live schemas. Minecraft Control is a gap-filling fallback, not a convenience wrapper. File the demonstrated normal-CMA gap before using it when safe; record successful workarounds too.
- Treat client actions as server-visible player actions; respect permissions and the multiplayer mutation gate.
- Preserve conservative Baritone defaults. Destructive behavior must be explicit, narrow, verified, and cleaned up.
- Never expose the bridge token or add arbitrary shell, filesystem, or reflection access to the bridge/action catalog.
- Release owned input, stop navigation, and run declared cleanup on every exit path.
- Close every Minecraft client this task launched or used before handoff or stopping (unless kept open at the owner's request; say so in the handoff). Use `pwsh -NoProfile -File ./scripts/cma-instance.ps1 quit -Instance '<name>' [-TimeoutSec 60]` (exits 0 when exited, 1 if still running). Never hand-roll a quit/poll loop.
- Install only the complete CMA JAR, never `-slim` or a second Baritone JAR. Never replace a JAR used by a running client.
- Keep CMA audits and runtime artifacts under `<shadow-workspace>/logs/client-runtime/`. Never stage, commit, package, publish, or submit private history or evidence.
- Do not discard a dirty tree, local commits, user files, or unreviewed evidence.
- Work only on branch `linux` in this checkout; never modify `main`, `claude`, or Codex's configuration directly.

## Capability and update rule

At first use in each evidence session, inspect the compact package manifest and new update-feed entries unless the user explicitly skipped the check. The running bridge schema is authoritative while Minecraft is open; otherwise use the installed JAR hash and package manifest. Use only the intersection of skill knowledge and installed/running CMA capabilities.

## Mandatory gap reporting

If a CMA task encounters an unavailable/broken capability, workflow blockage, unverifiable required result, or necessary desktop fallback, file a private report immediately with `scripts/limitations/Report-CmaWorkflowGap.ps1` (after urgent input cleanup if needed). Do not wait for the user to ask. Telling the user, writing only a note, or finding a workaround does not count as filing. Link repeat findings with `./scripts/agent/cma gap-repeat <report-id> <note>`.

Verify `filed=true` and retain the ID/path for the handoff. All reports stay in the shadow workspace, never Git. Public issue submission needs explicit approval.

## Cross-agent branch sync

Shared append-only log in the shadow workspace: `<shadow>/artifacts/branch-sync/branch_sync.py`.

```bash
BS="$(pwsh -NoProfile -Command '. ./scripts/agent/AgentLog.Common.ps1; Join-Path (Get-CmaShadowWorkspace) "artifacts/branch-sync/branch_sync.py"')"
python3 "$BS" pending --agent claude
```

After commits that change behaviour, scripts, skill rules, contracts, or packaging, record them in the branch-sync log when applicable (use `--not-portable` for local/Linux adapter-only work) and mention any pending items in the handoff.

## Finish

Use proportionate verification:
- Runtime, Java, Gradle, resource, mixin, or packaging changes require `./gradlew clean build` plus `scripts/cma-edition-validate.ps1` (when touching `src/main/java` or `editions/`) and `scripts/cma-edition-parity.ps1`. After rebuilding release jars, run `scripts/package/Publish-CmaEditionJars.ps1` and install with `cma-instance.ps1 install-mod -Instance '<A,B>' -Auto`.
- Skill/docs/log-only changes require the skill/package validators and focused script tests (`Test-CmaPackage.ps1`, `Test-CmaSkillPackage.ps1`), plus `./scripts/agent/cma rebind-skill` whenever `.claude/skills/cma-work` changed.
- There is no aggregate test runner: run each `scripts/tests/Test-*.ps1` with `pwsh -NoProfile -NonInteractive -File` (on Linux skip `Test-MinecraftControlLive.ps1` and `Test-MinecraftControlMcp.ps1`).
- Update the handbook only where behavior or operating contracts changed, append the change fingerprint (`./scripts/agent/cma fingerprint '<purpose>' [commit]`), and state what was not tested in-game.

Close the session with `Finish-CmaWork.ps1` (do not bypass it with `Close-CmaAgentSession.ps1`):

```bash
pwsh -NoProfile -File .claude/skills/cma-work/scripts/Finish-CmaWork.ps1 \
  -Outcome complete \
  -GapReview no_gaps \
  -ClientDisposition none \
  -Summary '<changes, tests, commit/push, JAR, deployment state>'
```

- `-GapReview`: `no_gaps` or `reported`.
- `-ClientDisposition`: `none`, `closed`, `kept-open-owner-request`, `kept-open-owner-playing`, or `lingering-after-shutdown` (with `-ClientNote` when applicable).
- **Never leave a session half-closed:** run long commands (`soaks`, `cma-fast-session ready/run`, launches) in the background (`run_in_background` in Claude Code; short `WaitMsBeforeAsync` + `NotificationTimeoutSeconds` in Antigravity `run_command`) so timeouts do not kill the wrapper mid-command. Before `Finish-CmaWork.ps1`, verify `Get-CmaAgentSession.ps1` reports `OpenCommands: 0`. Finish as soon as the CMA task ends; if startup warns about a stale session, tell the user and do not close it without approval.
