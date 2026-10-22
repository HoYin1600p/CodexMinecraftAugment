---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "1.5.6-claude.3-linux.23"
  package-sequence: "21"
  agent: "claude-code"
  derived-from: ".agents/skills/cma-work (see UPSTREAM.json)"
---

# CMA work (Claude Code edition)

This is the Claude Code copy of the repository-owned Codex skill
`.agents/skills/cma-work`. Every rule of the Codex skill applies unchanged; the
sections marked **Claude Code** only explain how to satisfy those rules with
Claude Code's tools and on the `linux` branch. Where they seem to conflict,
the stricter reading wins.

Use the repository and the running client's live schema as authority. Keep work reconstructable without loading the entire handbook for ordinary tasks.

## Scope gate

Invoke this skill only when at least one of these is the requested task:

- change, test, package, install, update, release, or diagnose CMA itself;
- launch, stop, ready, or inspect a Minecraft client through CMA's operating workflow;
- use CMA to control or observe the game, run a benchmark, or perform a requested in-game task.

CMA being installed in an instance is incidental, not a trigger. Vault Hunters work is not automatically CMA work. Ordinary development in another mod—including mixin merging, particles, textures, models, source or JAR inspection, build fixes, and offline data analysis—does not use this skill unless the user also asks to launch or control the client through CMA. Do not start an evidence session, update check, local-history sync, or CMA reference load for an out-of-scope task. If CMA becomes necessary later, invoke the skill at that point.

## Claude Code: environment and branch preflight

Claude Code must run natively on the host that runs Minecraft (Windows or Linux)
with the CMA **Claude worktree** as the project directory (on Windows normally
`E:\Git Repo's\CodexMinecraftAugment-claude`; on Linux a `CodexMinecraftAugment-claude`
worktree beside the main clone), branch `linux`. On the Masuary fork (`origin`), `main`
and `claude` mirror HoY's branches (`upstream`); `linux` is the Claude line. WSL, a VM or a cloud sandbox
cannot reach the host's loopback bridge or launch its Prism; do not attempt CMA
work there. Linux needs PowerShell 7 (`pwsh`) and util-linux `setsid`.

Claude Code's Bash tool is Git Bash on Windows and the login shell on Linux. Run
every CMA PowerShell script as `pwsh -NoProfile -File <script> ...` (fall back to
`powershell` only if `pwsh` is missing), from the worktree root. When the session also offers a native
PowerShell tool, prefer it: CMA commands are PowerShell and the repository path
contains an apostrophe (`Git Repo's`), which is easy to mis-quote in Bash.
Each tool call starts in the session's project directory, so prefix commands with
`Set-Location -LiteralPath '<worktree>'` (PowerShell) or `cd "<worktree>"` (Bash)
when the session was not opened in the worktree.

Before the startup command, and without other inspection:

1. `git branch --show-current` must print `linux`. Never commit to `main`,
   never switch this worktree to `main`, and never push, merge into `main`,
   or publish without explicit user authorization.
2. `git diff --quiet main -- .agents/skills/cma-work updates/manifest.json updates/feed.jsonl`
   must succeed, unless the user authorized a Claude-side package release (the
   manifest then also binds `claudeSkill`). The package updater run by startup installs this
   branch's `.agents` skill into the managed user skill shared with Codex, so a
   stale or divergent copy here would overwrite Codex's installation. The owner
   allows `linux` (skill, manifest, feed and package releases) to run ahead of
   `main`, so a difference does not block CMA work: proceed from `linux` and name
   the divergence in the handoff. Merging into or pushing `main` still needs
   explicit approval.
   When the user has authorized merging `main` or `upstream/claude`, start that merge
   (`git merge --no-ff --no-commit <ref>`) before startup so `.agents` already matches
   `main`, and resolve any conflict inside `.claude/skills/cma-work` first: startup
   would otherwise install the older `.agents` skill over Codex's copy, or try to install
   a conflict-marked Claude skill. Record these pre-startup steps as events afterwards.
   Until `claudeSkill` is rebound, startup's update check refuses with a fingerprint
   mismatch; that refusal is expected and installs nothing. After the merge commit, run
   `scripts/cma-edition-parity.ps1 -CommitRange '<merge>^1..<merge>^2'` and report its
   `port-candidate` commits as fixes the 26.1 edition may need.
3. Read `.claude/skills/cma-work/UPSTREAM.json`. If its `skillSha256` differs from
   `skill.sha256` in `updates/manifest.json`, the Codex skill changed: after
   startup, update this Claude copy (verbatim references/scripts plus any new
   rules in this file) before other work, and record it as a `change` event.
4. Evidence sessions are scoped per checkout and conversation
   (`docs/agent/EVIDENCE_CONCURRENCY.md`): Claude Code sets
   `CLAUDE_CODE_SESSION_ID`, so each conversation gets its own context even in a
   shared worktree. Run `pwsh -NoProfile -File scripts/agent/Get-CmaAgentSession.ps1`
   (an error saying there is no active session means none is open for this
   conversation). Codex scopes evidence by `CODEX_THREAD_ID`; any other agent
   sharing a checkout without `CLAUDE_CODE_SESSION_ID` must set a unique, stable
   `CMA_SESSION_CONTEXT` for the task and pass it to every command process, never
   another agent's selector. If it reports a session whose `Purpose` is not your task, stop:
   never log into another conversation's session.

Keep `.agents/skills/cma-work`, `updates/manifest.json`, `updates/feed.jsonl`
and `libs/` identical to `main` unless the user explicitly authorizes a
Claude-side package release. Skill-only changes for Claude go in
`.claude/skills/cma-work`.

## Claude Code: managed user copy

The package installs this skill, verified against `claudeSkill.sha256` in
`updates/manifest.json`, to `%USERPROFILE%\.claude\skills\cma-work` (override root:
`CMA_CLAUDE_SKILLS_ROOT`), and `Start-CmaWork` refreshes it with the Codex copy. Outside
the repository, run that copy's `scripts\Start-CmaWork.ps1` by its installed path; it
resolves the canonical checkout from the saved package state, so use the checkout's
worktree/branch rules above for any repository change. Do not edit the installed copy:
change `.claude/skills/cma-work` in the repository and let the updater refresh it.

## Start first

Evidence is scoped to the checkout and agent context. Codex uses `CODEX_THREAD_ID`
automatically. Other agents sharing one checkout must set a unique, stable
`CMA_SESSION_CONTEXT` for the task and pass it to every command process. Do not use
another agent's selector. For legacy-session recovery or concurrency details, read
[`docs/agent/EVIDENCE_CONCURRENCY.md`](../../../docs/agent/EVIDENCE_CONCURRENCY.md)
in the resolved repository; an installed skill copy must use that repository path.

**Claude Code:** the Claude worktree is its own checkout, so its evidence never
mixes with Codex's `main` checkout. If Claude ever works in a checkout another
agent also uses, set `CMA_SESSION_CONTEXT` to a unique value such as
`claude-code-<task>` before startup and keep it for every command of that task.

Before inspecting or changing anything except this file, the repository root `CLAUDE.md`
and `AGENTS.md`, and the preflight above, run:

```powershell
pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent 'Claude Code' `
  -Purpose '<specific task>'
```

This starts or reuses the mandatory evidence session, checks the verified package/update feed once, synchronizes legacy CMA action audits into this clone's shadow workspace, and records the result. Pass `-SkipUpdateCheck` only when the user explicitly asks to skip the CMA update check for the current task. Never infer a skip; skipping the update check does not skip private-history retention.

**Claude Code: read the feed next.** Right after startup, run the installed copy's
`pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1"` (through the logged-command
wrapper), read every unread entry in full before launching or controlling a client, and never filter the
`Start-CmaWork` output. Run it with `-Acknowledge` only after acting on the entries. Details:
[gui-and-updates.md](references/gui-and-updates.md).

**Claude Code:** on the `linux` branch a development-channel update performs
`git merge --ff-only origin/main`. If it reports that the update did not
fast-forward, `main` has moved ahead: do not force anything; report it (merge
`main` into `linux` only with user approval).
The package state and learned feed sequence are machine-wide and shared with
Codex; mention any `learnedEntries` in the handoff so they are not lost to the user.

If startup returns a non-empty `onboardingQuestion`, ask it before any JAR deployment
and save the answer with `scripts/package/Set-CmaPackagePreference.ps1`. Do not choose
an installation policy for the user. (**Claude Code:** the question text names
Codex; the policy is shared by every agent on this machine, so ask it as written
and explain that it applies to Claude as well.)

After startup, run every terminal command through `scripts/agent/Invoke-CmaLoggedCommand.ps1`. Record non-command sources, decisions, edits, and tests with `Write-CmaAgentEvent.ps1`. Retain material evidence with `Add-CmaAgentArtifact.ps1`.

**Claude Code** mapping of that rule:

- Every Bash tool call after startup is
  `pwsh -NoProfile -File scripts/agent/Invoke-CmaLoggedCommand.ps1 -Command '<PowerShell command>' -WorkingDirectory .`
  (the `-Command` text is PowerShell, not bash). The only exceptions are the
  logging scripts themselves (`Write-CmaAgentEvent.ps1`, `Add-CmaAgentArtifact.ps1`,
  `Get-CmaAgentSession.ps1`) and the finish script.
- Quoting: in Bash, `'...Repo''s...'` is **not** an escaped quote; Bash joins
  the pieces into `Repos` and the command silently targets the wrong path. When
  the `-Command` text contains `'`, pass it through a quoted heredoc so Bash
  leaves it untouched:
  `CMD=$(cat <<'EOF'` / *PowerShell text* / `EOF` / `)` and then
  `-Command "$CMD"`. With the native PowerShell tool, put the text in a
  single-quoted here-string (`$cmd = @'` … `'@`) and pass `-Command $cmd`.
  The wrapper propagates non-zero exits (native exit codes and `throw`).
- From Bash, prefer the `scripts/agent/cma` entry point over hand-built wrapper
  calls: `scripts/agent/cma run <<'EOF'` / *PowerShell text* / `EOF` logs the
  command (no quoting boilerplate), and `cma event <type> <message> [ref]`,
  `cma artifact <path> <description>`, `cma session-id`,
  `cma fingerprint <purpose> [commit]` (adds the CHANGE_FINGERPRINTS.md row for
  the active session), `cma rebind-skill [version]` (after editing
  `.claude/skills/cma-work`; increments the last version number by default) and
  `cma gap-repeat <report-id> <note>` replace the matching hand-written steps.
- Instance setup: `scripts/cma-instance.ps1 list` shows each instance's Minecraft
  version, loader, installed CMA jars and bridge config; `configure-bridge
  -Instance <id> -BridgePort <port> [-AutoArmOnStart true|false]
  [-AllowMultiplayerControl true|false] [-DisableBridge] [-DryRun]` edits
  `config/cma/cma-client.toml` and refuses a running client or a port another
  instance already has enabled.
- Waiting: do not poll with `sleep` loops. Run long work with `run_in_background`
  and wait for its notification, or block once with
  `~/.claude/tools/wait-until` (log regex, file, port, process exit; see its `--help`).
- The same logging rule applies to the native PowerShell tool: after startup,
  every PowerShell tool call that runs a command also goes through the wrapper.
- Claude Code's command guard may refuse any PowerShell command whose text contains
  the file-deletion cmdlet name when the working path is `Git Repo's` (it misreads the
  apostrophe path as protected), even inside a string. Delete only files this session
  created, after verifying their hash, with `[System.IO.File]::Delete(<path>)`, and
  avoid the cmdlet name in report text.
- Read, Grep and Glob tool use on material that informs a decision is a
  non-command source: record it with `Write-CmaAgentEvent.ps1 -Type source`.
- Every Edit/Write tool change to a repository file is recorded with
  `-Type change` naming the file and purpose; tests with `-Type test`; decisions
  with `-Type decision`; the final summary with `-Type handoff`.
- Subagents or background tasks inherit all of these rules; pass them on
  explicitly and record their results as events.

All generated CMA support/runtime data uses the verified external Codex shadow
workspace, including action audits, screenshots, benchmarks, agent evidence and
archives. Nothing private is retained inside the source repository.

**Claude Code:** the shadow workspace is shared with Codex and resolved by the
repository scripts from the `origin` remote name, so both worktrees use
`E:\Git Repo's\Codex Workspaces\CodexMinecraftAugment` on Windows,
`$XDG_DATA_HOME/codex-workspaces/CodexMinecraftAugment` (or
`~/.local/share/codex-workspaces/...`) on Linux, or
`$env:CMA_CODEX_WORKSPACES_ROOT`. Write any Claude-created notes, transcripts,
scratch files, reports and captures there too, never in the repository, and do
not add a `.claude/` settings file, local memory or transcript to Git
(`.claude/skills/cma-work` is the only tracked Claude material).

## Route the task

- For repository edits, builds, tests, commits, or releases, read [repository-work.md](references/repository-work.md).
- For Minecraft control, diagnostics, observations, plans, or Prism work, read [client-control.md](references/client-control.md).
- For script parameters, exit codes and one-line invocations, read the Claude-side [script-parameters.md](references/script-parameters.md).
- For the update-feed step (`Get-CmaUpdates.ps1`), in-game GUI checks of mod screens (`CmaGuiHelpers.ps1`, owner permission only), and `cma-instance.ps1 list` / `install-mod -Restore`, read [gui-and-updates.md](references/gui-and-updates.md).
- Before visual, screenshot, chat-output, multi-instance or camera tests, read the shared [KNOWN_PITFALLS.md](../../../docs/agent/KNOWN_PITFALLS.md) in the resolved repository (window size, client-side chat, overwritten captures, one jar for every instance, shared world names, spectator for camera scenes).
- Only when normal CMA cannot perform or verify the required operation, read [minecraft-control.md](references/minecraft-control.md) before using the fallback companion tools.
- For installation, update policy, compatibility, or package synchronization, read [updates-and-installation.md](references/updates-and-installation.md).
- On any encountered CMA workflow gap, failed capability, missing verification, or Windows fallback, read [windows-control.md](references/windows-control.md).

Do not read every reference by default. Read the full `CMA_AGENT_HANDBOOK.md` only for an exhaustive documentation audit or when a selected reference points to a specific handbook section that the task changes.

The reference files are verbatim copies of the Codex skill's references. Read
"Codex" in them as "the active agent", and apply these **Claude Code** notes:

- Minecraft Control tools appear in Claude Code as
  `mcp__minecraft-control__minecraft_*` only if the user has registered the
  companion in Claude Code (`claude mcp add ...` with the same executable and
  `mcp --shadow <shadow workspace>` arguments as Codex's `config.toml`).
  Registering it is a separate, explicitly authorized action; never do it on
  your own. If the tools are absent, stay with normal CMA scripts.
- Discover actions with `GET /v1/actions?index=true` and fetch
  `/v1/actions/{name}` only for actions you will use; avoid the full schema dump.
- Pass `compact=true` to `state.full` and `inventory.inspect` (`cma-agent.ps1 state
  -CompactInventory`) unless you need slot GUI coordinates, class names or structured
  NBT; use `screen.inspect` for widgets (`includeText=true` also reads text, item icons and
  tooltips that mod screens draw without widgets), and `cma-native-plan.ps1 run` for one-call plans
  whose `save` values come back in `plan.variables`.
- Connect with `-InstanceName '<Prism name>'` on `cma-agent.ps1`, `cma-cli.ps1` and
  `cma-native-plan.ps1`; they resolve the live bridge URL and token the same way. Do not paste
  `-BaseUrl` / `-TokenFile` by hand (an explicit one still wins if you must).
- Scene setup (many `/tp`, `/summon`, `/setblock`, `/fill`, `/time` commands): write one command per
  line to a text file in the shadow workspace and run
  `cma-native-plan.ps1 commands -InstanceName '<name>' -File <cmds.txt> [-Chunk 150] [-FeedbackTicks 3]
  [-OnFailure continue|stop] [-Json]`. It builds chunked native plans, paces itself under the bridge's
  240 POSTs/minute and 64 KiB limits, retries HTTP 429, and reports failures by file line (exit 0 all ok,
  1 some failed, 2 bad input or no bridge). Do not hand-build chunked plan scripts and do not send hundreds
  of single `do` or fast-session steps. The file is commands only: `shader.set` and other non-command actions
  are rejected inside native plans, so run those with `cma-agent.ps1 do` between command files.
- Gradle dev runs of a mod project (`./gradlew :<loader>:runClient`, game directory `<project>/<loader>/run`)
  are not Prism instances. Drive them with `scripts/cma-devrun.ps1 <operation> -Project <dir> -Loader <loader>`:
  `install -Jar <complete CMA jar> -BridgePort <unique port>` (previous CMA jar moves to `run/mods-previous-cma`,
  bridge auto-armed, multiplayer control off), `launch` (detached, passes `-p <project>` so the caller's directory
  cannot pick another build, waits for the bridge), `create-world` (creative superflat through the real Create World
  screen), `invoke -Action <name> -ArgumentsJson '<json>'`, `screenshot -Name <n> -OutputPath <png>` (downloads and
  hash-checks) and `quit` (waits for the exact game process). Give side-by-side dev runs different ports.
- The 26.1 edition (Fabric/NeoForge 26.1.x and 26.2) has a smaller action set than the Forge line: no native
  plans (so no `cma-native-plan.ps1 commands`; send scene setup as a datapack function plus one `command`), no
  observations, and the Forge-line `compact` / `includeText` arguments are rejected with HTTP 400:
  `inventory.inspect` and `screen.inspect` take no arguments, `state.full` only `afterSequence` and `chatLimit`. Screenshot artifact IDs are not the image
  SHA-256; look the capture up by `relativePath` in the `screenshots` artifact listing (`cma-devrun.ps1
  screenshot` does this). Read `GET /v1/actions?index=true` on the running client before planning.
- Install a mod build with `cma-instance.ps1 install-mod -Instance '<A,B>' -Jar <jar> [-Match <glob>]`:
  it refuses running instances, backs the old jars up to `mods\.cma-backups\<UTC>`, verifies SHA-256,
  restores the backups on failure, and accepts dev builds. Do not hand-copy jars into `mods`.
  `-Instance` takes a Prism display name or a folder id (ambiguous or unknown names are refused with the
  candidates; `cma-instance.ps1 list` shows folder, display name and running state). Revert a test jar with
  `install-mod -Instance '<X>' -Restore <backup dir printed by install-mod>` (hash-verified, refuses while running).
- Restart into a world with `cma-instance.ps1 restart -Instance '<X>' -World '<W>' [-Jar <jar>]`:
  quit, optional install, then fast-session ready; it stops at the first failed phase and names it.
- For a long script, write it to a file and run
  `Invoke-CmaLoggedCommand.ps1 -File <script.ps1> [-ArgumentList ...]` instead of quoting a one-liner; the
  wrapper logs the path, SHA-256 and full text and keeps a copy in the evidence session. Details in
  [script-parameters.md](references/script-parameters.md).
- Screenshots stay essential for GUI, new-block and render-mod work; semantic reads
  save tokens but never replace looking at the pixels when appearance is under test.
  Heartbeat captures are off by default: for visual or render testing (Distant
  Horizons, VRO, Embeddium, shaders, flicker, corruption, frozen frames, watching a
  scene over time) enable them yourself with `observe.heartbeat intervalTicks=100`
  (shorter for flicker) and turn them off when that test ends. Do not wait for the
  user to ask.
- Vault Hunters (`the_vault`) testing: read `docs/VAULT.md` before using the
  `vault.*` actions. Start with `vault.status`, then read with `vault.state`,
  `vault.cake` (cake position and ready/generating/complete state),
  `vault.room.scan` (chests, spawners, doors, pylons, monoliths, cakes, crates, coins in
  a region) and `vault.modifiers.available` instead of screenshots or chat commands.
  The test aids `vault.time.*`, `vault.modifier.*`, `vault.objective.complete`,
  `vault.exit`, `vault.teleport` and `vault.template_cache` work only in a
  singleplayer world; never try them on a server. Prefer them over `/the_vault`
  commands (the modifier command applies modifiers twice).
  Enter a vault with one `vault.portal.enter` call (singleplayer, or a server where
  the player is an operator) instead of hand-built frames, aiming and teleports: it
  builds a frame around the player standing on the ground, gives a crystal, uses it
  on the block under the feet and returns once the player is in the vault. Pass
  `build=false` inside an existing frame's opening when not an operator.
  `vault.objective.complete` satisfies only the top-level gate (gap 5a621ce2): in
  VH3 Remastered 20.0.3 elixir vaults the crate and victory sit behind a nested
  `the_vault:lodestone` gate, so no crate follows. Read the tree with `vault.state`;
  if a lodestone child still lists no `completedPlayers`, `setblock` a
  `the_vault:lodestone` beside the runner and `world.use.block` it (any unconsumed
  lodestone in the vault counts) and the crate award follows at once. It also settles a
  whole bingo board (every square and line) and every scavenger bingo tile; rune boss and
  obelisk waves stay unsupported (win a rune boss fight through its pillar instead: set the
  pillar's `runeCount`, sneak-use it with an empty hand via `input.apply` `key.sneak`, and
  `kill` the boss). Never `vault.teleport` to a `pos` without checking it is open air with a
  floor (`world.inspect.box` over the column, or `world.inspect.blocks`): a teleport into a wall suffocates the runner.
  In a singleplayer world `vault.state` reads the client's synced copy of the vault, which can miss
  modifier groups and lag their `ticksLeft` (gap d606a4a0); confirm mob modifiers on a freshly
  summoned mob (`data get entity ... Attributes`) or through the mod under test, not from `vault.state` alone.
  `/kill` on a champion that Vault Hunters has promoted (a mob carrying the `vault_champion` tag, with vault-scaled
  health) removes it without a `LivingDeathEvent`, so nothing that listens for champion deaths fires (VH3 3.21.6,
  singleplayer). Kill champions with real hits instead: `world.aim.entity` with the mob's `uuid` (from
  `world.inspect.entities`), then `world.attack.entity` with `expectedId` and `uuid` until it dies; vanilla weapons do
  little damage in a vault, and `attribute <uuid> minecraft:generic.knockback_resistance base set 1` keeps a no-AI
  mob under the crosshair.
- "Windows control" / desktop input means any desktop-control tool available in
  the Claude session. It remains the last resort with scoped user authority.
- `gradlew.bat` (Linux: `./gradlew`, which must be executable) runs through the
  logged-command wrapper like any other command.

## Claude Code: test scripting pitfalls

- The bridge allows 240 POSTs a minute. A tight sampling loop (for example `state.full` every
  100 ms to trace a jump) exhausts it within a minute and the following calls fail with HTTP 429
  ("Bridge rate limit exceeded"). Sample at most about 3 times a second, keep traces short, and
  wait a minute before the next calls when a loop already tripped it.
- Key bindings that act on a click (`KeyMapping.consumeClick`: `key.swapOffhand`, Vault Hunters
  screens and the ability cast key) need `key.tap` with the binding's translation key.
  `input.pulse` only holds the key down: it reports success while nothing happens (gap e8078616).
- The Forge 1.18.2 line has no `screen.create_world` (gap dbef83b2). Create a world through the
  real screens instead: `ui.click` on the widgets `screen.inspect` lists (Singleplayer, cycle
  "Game Mode" to Creative, which also turns cheats on, then "Create New World").

Lessons from long runtime sweeps; check these before scripting a test loop:

- `pwsh -Command "... ~ ..."` expands a bare `~` to the home directory and drops a
  bare `@s`. Keep Minecraft selectors and relative coordinates inside the quoted
  `-ArgumentsJson` string, or send them from a plan/function file.
- A server-console `/tp` targets the console's dimension (the overworld), which
  pulls a vault player out and lets Vault Hunters snap them back. Use
  `execute at <player> run tp ...` or `execute in <dimension> ...`.
- `pkill -f <pattern>` and `pgrep -f <pattern>` also match the calling shell when the
  pattern appears in its command line (for example `for p in $(pgrep -f "x.mjs"); do kill $p; done`),
  so the shell kills itself and the tool call ends with exit 144. Collect exact PIDs first
  (`ps -eo pid,args | grep` excluding the grep, `pgrep -x java` plus a `/proc/<pid>/cwd` or
  cmdline check) and kill those. A Playwright driver may ignore SIGTERM; check it exited.
- `ui.replace_text` needs a current `screenEpoch` (from `status`, `state.full` or
  `screen.inspect`) and either a focused EditBox or `x`/`y` inside the target field.
- Chat-based probes (for example a KubeJS `player.chat` handler) must cancel the
  message and must be updated when the classes they reference move; otherwise
  every probe shows in the player's chat and returns nothing.
- Give test players resistance and slow falling, check for `DeathScreen` before and
  after each case, and mark a case invalid instead of continuing after a death,
  kick or disconnect. Recover with `screen.respawn`; from a `DisconnectedScreen` or
  `ModMismatchDisconnectedScreen`, `screen.enter_world`, `screen.join_server` or
  (for a local test server without a saved entry) `screen.connect` rejoin directly.
- If `client.quit` logs a full shutdown but the process lingers (native exit
  handlers such as WaterMedia/libvlc), use
  `cma-instance.ps1 stop -ForceAfterShutdownSeconds 20`, which only kills after the
  save and `Stopping!` markers appear. Rerunning it on an already shut-down client
  skips `client.quit`.
- Chat commands are limited to 256 characters: put long `give` NBT in a datapack
  function, and wait for an asynchronous `/reload` to finish before calling it.
- `cma-instance.ps1 launch` returns once Prism accepted the launch, before the client's bridge listens; a bridge
  call made right after it fails with "The CMA runtime registry for '<instance>' is stale. Launch the instance
  first." even though the client is starting. "CMA bridge listening" in latest.log is not enough either: the runtime
  registry the scripts read can appear about a minute later, after the main menu loads (gap 1fceabca). Before the first
  bridge call (for example `screen.connect` to a server), block until a status call succeeds:
  `~/.claude/tools/wait-until --command "pwsh -NoProfile -File scripts/cma-cli.ps1 -InstanceName '<instance>' status > /dev/null 2>&1" --interval 5 --timeout 240`.
  `cma-instance.ps1 ready` waits too, but it also enters a singleplayer world; `cma-cli.ps1 ready` only checks once.
- After a client or server-side disconnect CMA disarms unless both
  `autoArmOnStart` and `allowMultiplayerControl` are enabled; relaunch with
  `prism-codex.ps1 launch -Server` rather than waiting on a disarmed bridge.
- The Bash tool times out after 2 minutes. Run client launches, server restarts and
  capture batches longer than that with `run_in_background` (or split them into
  chunks under the limit) and wait for the completion notification; a blocking
  `sleep` loop or an outer `timeout` that is too short leaves the run half done.
- Screenshots of GUI work: use `PngShot 'name' [-Crop w,h]` from `CmaGuiHelpers.ps1`. It parks the
  pointer in a corner (skip with `-KeepPointer` when hover state is under test), sends F2 and keeps the new
  full-framebuffer PNG, cropped to a centered `w,h` or an exact `x,y,w,h`. For a recapture, crop at the
  same framebuffer size and offset as the image it replaces.
- A `DisconnectedScreen` right after login is not always the client's fault: check
  the server log for a flood of `ArgumentTypes ... Could not serialize` (a corrupt
  commands packet from a bad server start) before relaunching the client; a clean
  server restart fixes it.
- Vault Hunters queues one summary screen per finished run when a server ends it while the
  player is away from the screen (for example `/the_vault vault kick`). They stay open over the
  next scene, and `vault.portal.enter` then silently enters nothing. Before each new vault, check
  `status` for a screen and click its Claim button (GUI 362,219 in VH3 Remastered; the screen
  ignores Escape) until none is left. The button moves with the GUI scale, which can change after a
  relaunch (VH3 3.21.7 at 854x480: framebuffer 575,218, GUI 575,218 at scale 1 and 287,109 at scale 2):
  read the screen size from `screen.inspect` and scale the point, or take a `PngShot` to find it.
- On Linux KDE (KWin) a client window that opens maximized refuses `client.resize` ("The window manager
  did not apply WxH") and screenshots come out at the monitor's work-area size. For a fixed capture size,
  set `overrideWidth`/`overrideHeight` in the instance's `options.txt` (or the dev run's `run/options.txt`)
  while the game is closed, or crop to the wanted aspect afterwards.
- `gamerule send_command_feedback false` (used to keep chat clean for screenshots) makes every later
  `command` action fail with "Command produced no feedback" even though the command ran. Pass
  `allowUnverified:true` for those commands, or switch feedback back on before commands whose result
  matters.
- Iris 1.11.3 on a NeoForge 26.1.2 Gradle dev run crashed on world entry with Complementary Reimagined
  r5.9.3 (`IllegalStateException: Missing sampler Sampler1`), while the same pack ran on Fabric 26.1.2.
  For Fabric vs NeoForge comparison shots there, capture both sides without shaders.
- Write capture scripts so they can be rerun after fixing one camera point. `screen.enter_world` fails with
  "A world is already loaded", and a `command` that changes nothing (`difficulty` already set, `kill` with
  no target, `clear` on an empty inventory) is rejected even with `allowUnverified:true`. Catch exactly those
  replies, and clear plants before their supports in scene functions so a rebuild drops no items into the shots.
  Teleport-then-capture in creative or survival lets the player fall during the wait: capture in spectator.

## Non-negotiable boundaries

- Do not modify, launch, stop, or update a Prism instance unless the user authorized that instance work.
- Use normal CMA first: authenticated semantic actions, native plans, repository/Prism scripts and live schemas. Minecraft Control is a gap-filling fallback, not an alternative default or convenience wrapper. File the demonstrated normal-CMA gap before using it when safe; record successful workarounds too. Only consider scoped Windows control when neither normal CMA nor the compatible companion can do the job. Return to normal CMA after verified companion cleanup.
- Treat client actions as server-visible player actions; respect permissions and the multiplayer mutation gate.
- Preserve the conservative Baritone defaults. Destructive behavior must be explicit, narrow, verified, and cleaned up.
- Never expose the bridge token or add arbitrary shell, filesystem, or reflection access to the bridge/action catalog.
- Release owned input, stop navigation, and run declared cleanup on every exit path.
- Close every Minecraft client this task launched or used when the work with it ends, before the handoff and before stopping for any reason (done, blocked, waiting on the owner). Run `pwsh -NoProfile -File .\scripts\cma-instance.ps1 quit -Instance '<name>' [-TimeoutSec 60]`: it sends standalone `client.quit`, waits for the exact game process (PID plus start time) to exit, retries once, never force-kills, and prints `{instance, pid, exited, retried, reason}` (exit 0 when exited or already closed, 1 when still running: report that PID to the owner). Do not hand-roll the quit/poll loop. Keep a client open only when the owner asked for that or is playing on it, and say so in the handoff.
- Install only the complete CMA JAR, never the `-slim` JAR or a second Baritone JAR.
- Never replace a JAR used by a running client. A disk update does not change the version already loaded in memory.
- Keep CMA audits and runtime artifacts under `<shadow-workspace>/logs/client-runtime/`. Never stage, commit, package, publish, or submit private history or evidence.
- Do not discard a dirty tree, local commits, user files, or unreviewed evidence.
- **Claude Code:** work only on the `linux` branch in the Claude worktree;
  never modify the `main` checkout, Codex's configuration, or Codex's managed skill directly.

## Capability and update rule

At the first use in each evidence session, inspect the compact package manifest and new update-feed entries unless the user explicitly skipped the check. Apply verified updates according to local policy. The running bridge schema is authoritative while Minecraft is open; otherwise use the installed JAR hash and package manifest. Use only the intersection of skill knowledge and installed/running CMA capabilities.

Before classifying a Windows-control event as a confirmed upstream gap, prove that the latest checked stable CMA still lacks the capability. This classification gate never blocks the mandatory private report below.

## Mandatory gap reporting

If a CMA task encounters an unavailable/broken capability, workflow blockage,
unverifiable required result, or necessary Windows fallback, file a private report
with `scripts/limitations/Report-CmaWorkflowGap.ps1` as soon as identified, after
urgent input cleanup if needed. Do not wait for the user to ask. Telling the user,
writing only an evidence note, or finding a workaround does not count as filing.
Report even if Windows control was not used, failed, or was a known exemption;
even if the issue is fixed during the task; and even if updates were skipped,
unavailable, deferred, or no stable release exists. Record that uncertainty honestly.
Do not manufacture gaps for hypothetical features, unrelated mod bugs, or corrected
agent typos. Link repeat findings to an existing report rather than re-investigating.

Verify the reporter returns `filed=true` and retain its ID/path for the final handoff.
All reports stay in the CMA shadow workspace, never Git. Public issue submission
still needs explicit approval. If filing fails, disclose the reporting blocker;
do not claim a report was filed or a gap-bearing task is fully complete.

## Claude Code: upstream drift

On the Masuary fork `linux` is the only line anyone develops; nobody works on `main`,
so there is no cross-agent feature log to keep. The only other source of changes is
HoY's repository (`upstream`). Right after startup, through the logged-command wrapper:

```powershell
git fetch upstream
git log --oneline linux..upstream/claude
```

Tell the user what upstream landed that `linux` lacks. Import it only when the current
task covers it or the user asks, preferring `git merge upstream/claude` (with approval)
over re-implementation. Mention new upstream commits in the final handoff.

## Finish

Use proportionate verification. Runtime, Java, Gradle, resource, mixin, or packaging changes require `gradlew.bat clean build` (Linux: `./gradlew clean build`); skill/docs/log-only changes require the skill/package validators and focused script tests. Update the handbook only where behavior or operating contracts changed, append the change fingerprint, and state what was not tested in-game.

**Claude Code:** there is no aggregate test runner. Run each `scripts/tests/Test-*.ps1` with
`pwsh -NoProfile -NonInteractive -File`, so a test with mandatory parameters fails instead of
waiting for input. On Linux skip `Test-MinecraftControlLive.ps1` and
`Test-MinecraftControlMcp.ps1` (Windows-only companion tests; the live one also needs an
instance). `Test-CmaPackage.ps1` and `Test-CmaSkillPackage.ps1` fail until `claudeSkill` in
`updates/manifest.json` is rebound to the edited `.claude/skills/cma-work` (version in both
`SKILL.md` and the manifest, fingerprint from `Get-CmaTreeFingerprint`). A merge or edit that
touches `src/main/java` also needs `./gradlew clean buildAll` in `editions/minecraft-26.1`,
which compiles shared protocol sources from the Forge tree.

Before finishing, review encountered gaps. `-GapReview no_gaps` explicitly attests
that none occurred; use `-GapReview reported` when they did. The finish script
rejects missing review, missing current-session reports, contradictory no-gap
claims, and malformed reports. Do not bypass it with the lower-level close script.
Finish also requires `-ClientDisposition`: `none` (no client used), `closed` (every client
used was quit and its process exited; `scripts\cma-instance.ps1 quit` output carries `clientDisposition` with this value), or `kept-open-owner-request` / `kept-open-owner-playing`
with `-ClientNote` naming the instance and the owner's instruction. It refuses to finish while a
game process still runs for any Prism instance this session's commands named, unless kept open
at the owner's request. A client left idle for hours is a defect, not a convenience.
It then performs one last lightweight audit-history sync and closes the session:

```powershell
pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -GapReview no_gaps `
  -ClientDisposition closed `
  -Summary '<changes, tests, commit/push, JAR, deployment state, and upstream drift>'
```

**Claude Code:** fingerprint rows use the agent name `Claude Code`.

**Claude Code: never leave a session half-closed.** Claude tools kill the logged-command wrapper when a
call times out (2 min by default, 10 min at most), is interrupted, or is stopped with TaskStop. The
command then has no `command.end`. Close records such commands as interrupted, but the result is lost.
To avoid that:

- Run anything that can outlast the tool timeout through the wrapper with `run_in_background`, for example
  soaks, `cma-fast-session ready`/`run`, launches and long waits. Wait for its completion notification
  instead of killing it.
- Before `Finish-CmaWork`, run `Get-CmaAgentSession.ps1`. `OpenCommands` must be 0 unless you deliberately
  stopped a command; say so in the summary.
- Finish as soon as the CMA task ends, before switching to unrelated work. A conversation that ends or is
  abandoned without the finish script leaves an active session that only an owner-approved stale close can
  release.
- If startup warns about a stale session, tell the user. Do not reuse it or close it without their approval.
