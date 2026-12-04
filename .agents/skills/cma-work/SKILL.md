---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "1.6.2"
  package-sequence: "28"
---

# CMA work

Use repository scripts and the running client's live schema as authority. CMA supports the root Forge
1.18.2 integration and separate Fabric, Forge and NeoForge editions; their capabilities differ.

## Scope

Use this skill to develop, test, package, install or diagnose CMA itself, or to launch, ready, control,
observe or benchmark a Minecraft client through CMA.

Vault Hunters work is not automatically CMA work. Unrelated mod development—including
mixin merging, particles, textures, models, and offline source/JAR analysis—does not start a CMA
session unless client work becomes necessary.

## Start first

Before other inspection except this skill and the root `AGENTS.md`, run from the resolved checkout:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 -Agent 'OpenAI Codex' -Purpose '<specific task>'
```

The managed copy under `~/.agents/skills/cma-work` also works outside the repository. Its helpers resolve
an explicit root, `CMA_ROOT`, the current checkout, the bundled checkout, then saved package state.
A saved worktree resolves to the main checkout. Do not edit the managed copy: edit the repository
source and install it with `scripts/package/Install-CmaSkill.ps1 -Agent codex`.

Startup starts/reuses conversation-scoped evidence, checks the package/feed, refreshes the Codex
skill and retains audit history. Use `-SkipUpdateCheck` only when the user explicitly requests it for
this task. If `onboardingQuestion` is nonempty, ask before deploying a JAR and save the answer through
`Set-CmaPackagePreference.ps1`; never infer an installation policy.

Read every unread feed entry before client work:

```powershell
.\.agents\skills\cma-work\scripts\Get-CmaUpdates.ps1
# After reading and acting on the entries:
.\.agents\skills\cma-work\scripts\Get-CmaUpdates.ps1 -Acknowledge
```

This reader keeps `logs/codex-feed-seen.txt` in the shadow workspace, independently of the other skill.
Package policy remains machine-wide. A new disk JAR does not update a running client.

## Codex execution and evidence

- Work on `main` in its checkout. Preserve the other branch/worktree unless the user expressly
  authorizes changing it. A task to import its changes does not require editing its checkout.
- For client control, run on the host that owns Minecraft; another host's loopback is unrelated.
  Use native PowerShell on Windows and `pwsh` on Linux.
- `CODEX_THREAD_ID` scopes evidence automatically. Do not set a legacy selector or reuse another
  chat's session. Other callers need a unique stable `CMA_SESSION_CONTEXT`.
- After startup, run shell work through `scripts/agent/Invoke-CmaLoggedCommand.ps1`.
  For multiline commands use a literal PowerShell here-string; for long scripts use `-File`
  and `-ArgumentListJson`. Read [script-parameters.md](references/script-parameters.md) for binding details.
- A long Codex terminal call may return a running session ID. Retain that ID and poll it until exit;
  do not restart the command or kill it merely because the initial call yielded. Keep the wrapper alive
  so it records `command.end`.
- Record file-tool reads that inform decisions with `Write-CmaAgentEvent.ps1 -Type source`;
  edits with `-Type change`, test conclusions with `-Type test`, and decisions/handoffs similarly.
  Retain material evidence with `Add-CmaAgentArtifact.ps1`.
- Store support files only in the verified shadow workspace. On this Windows host, use the supplied
  `REPOS` and `WORKSPACES` environment variables with double-quoted paths.
- Startup can warn about stale sessions. Report the warning; leave another session intact.

## Read only the relevant references

- Repository edits, builds, commits and releases: [repository-work.md](references/repository-work.md).
- Client readiness, semantic actions, observations and plans: [client-control.md](references/client-control.md).
- Current instance, edition, Vault and window-input workflows:
  [runtime-workflows.md](references/runtime-workflows.md). Read the live action index before planning.
- Exact script parameters, arrays, exit codes and logged `-File` calls:
  [script-parameters.md](references/script-parameters.md).
- Update-feed reader and GUI verification helpers:
  [gui-and-updates.md](references/gui-and-updates.md).
- Installation, compatibility and package synchronization:
  [updates-and-installation.md](references/updates-and-installation.md).
- Only after a demonstrated normal-CMA execution/verification gap:
  [minecraft-control.md](references/minecraft-control.md), then [windows-control.md](references/windows-control.md)
  if scoped desktop control is still necessary.

For any in-game test list or test plan, read `docs/agent/SCRIPTED_TESTING.md` in the resolved repository
and run `mc-check` specs through `"$env:REPOS/claude-skills/tools/mc-check/Invoke-McCheck.ps1"`; for
reusable multi-version bulk testing, also use `.agents/skills/cma-bulk-*` (`cma-bulk-test`,
`cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`). Write a missing spec first.
Investigate unexpected failures or judge images interactively where needed; do not execute an entire test
list one action per model turn. Before visual or multi-instance work read `docs/agent/KNOWN_PITFALLS.md`.
The full handbook is for exhaustive audits or a routed section.

## Boundaries

- Do not launch, stop, configure, update or modify a Prism instance without authorization for that work.
  Automatic update policy applies only to its configured scope.
- Use normal CMA actions/scripts/native plans first. Minecraft Control is a gap-filling fallback;
  file the demonstrated gap before fallback when safe. Its registered MCP tools may require discovery.
  Do not attach merely because tools are available. Return to normal CMA after verified cleanup.
- Never infer action arguments from another edition. Fetch `GET /v1/actions?index=true`, then only the
  action schemas needed. Compact inventory arguments supported by root Forge are rejected by editions.
- Client actions are server-visible player actions. Respect multiplayer authorization and permissions;
  keep conservative Baritone defaults. Breaking, placing and other destructive activity needs explicit scope.
- Never expose bridge tokens or add arbitrary reflection, shell or filesystem access to control actions.
- Use fresh screen/frame/epoch guards and semantic widget/slot IDs. Never copy fixed coordinates from a
  different instance. Inspect screenshots when appearance is the requested evidence.
- Release owned input, stop navigation and run declared cleanup on every exit.
- Quit each client this task launched or used when its work ends:
  `scripts/cma-instance.ps1 quit -Instance '<name>'` sends standalone `client.quit`, waits for the exact
  process, and retries once. Verify `exited`; report a lingering PID instead of force-killing it.
  Keep a client open only at the owner's request or while they are playing.
- Install only the complete matching CMA JAR, never the root `-slim` JAR or a second Baritone JAR.
  Use `cma-instance.ps1 install-mod` for backups, metadata/hash checks and rollback. Never replace a
  running client's JAR or equate a disk update with loaded code.
- Preserve dirty files, local commits and existing evidence. Never publish private runtime history,
  captures or support files.

## Branch synchronization

Right after startup, read the shared branch-sync README once per session and run through the wrapper:

```powershell
python "$env:WORKSPACES/CodexMinecraftAugment/artifacts/branch-sync/branch_sync.py" pending --agent codex
python "$env:WORKSPACES/CodexMinecraftAugment/artifacts/branch-sync/branch_sync.py" drift --repo . --mine main --theirs claude
```

Tell the user what landed on the other branch that main lacks. Import only within current authorization;
record imports with `port`, or `decline` with a reason. Record each behavioral/script/skill/contract/package
commit on main through the tool; use `--not-portable` for the Codex adapter. Mention pending and newly
recorded items in the handoff. This private feature log is append-only and is never hand-edited.

## Gaps and updates

Use the package manifest and installed hash when stopped, and the live schema when running.
A failed/unavailable stable check does not establish newest-stable capability.

File an encountered CMA capability failure, workflow blockage, required unverifiable result or necessary
fallback promptly with `scripts/limitations/Report-CmaWorkflowGap.ps1`, after urgent input cleanup.
Report even when fixed in-task or a workaround succeeds, and even without Windows control or a stable
release. Link repeated findings. Corrected command typos, hypothetical features and unrelated pack bugs
are not CMA gaps. Verify `filed=true` and retain the ID/path. Reports remain private; public submission
needs separate authorization. A failed reporter must be disclosed.

## Verify and finish

Run a full root `clean build` for imported or changed runtime, Java, Gradle, mixin, resource or packaging
code; run focused script/package checks for adapter changes. Source changes under `src/main/java`
or `editions` also require `scripts/cma-edition-validate.ps1`; edition parity is reported by
`scripts/cma-edition-parity.ps1`. Use local verification, parallel workers within the owner's load limits,
and only one heavy validation run at a time. On this host games or other heavy jobs require throttled
builds. Run PowerShell fixtures with `pwsh -NoProfile -NonInteractive -File`; omit the live companion
fixture without an authorized client.

Add a contract fingerprint without publishing private evidence or attribution. Bind the edited skill's
version/hash and append the package feed entry; leave an untouched counterpart skill unchanged.
Before finishing inspect `Get-CmaAgentSession.ps1` for unfinished commands, review encountered gaps,
then close through the skill wrapper:

```powershell
.\.agents\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete -GapReview no_gaps -ClientDisposition none `
  -Summary '<changes, local verification, commit/push state, package and client state>'
```

Use `-GapReview reported` for current-session filed gaps; use a truthful partial/blocked outcome if needed.
`-ClientDisposition` is `none`, `closed`, `lingering-after-shutdown` (only when `latest.log` proves a full
shutdown via `Stopping!` and `-ClientNote` names every lingering PID reported to the owner), or
`kept-open-owner-request|kept-open-owner-playing` with `-ClientNote`. A client started after this session's
successful `cma-instance.ps1 quit` is recorded under `startedAfterSessionQuit` and does not block finish.
Finish retains the final audit sync and archives evidence. Never bypass its checks.
