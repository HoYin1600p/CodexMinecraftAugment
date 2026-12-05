# CMA agent documentation index (start here)

> **External agents & contributors (Antigravity, Cursor, Gemini CLI, Codex, Claude Code, or generic HTTP/CLI agents):**
> start with the standalone [**`AGENT_QUICKSTART.md`**](AGENT_QUICKSTART.md) for prerequisites, shadow-workspace
> portability (`CMA_CODEX_WORKSPACES_ROOT`), installing/configuring CMA, PowerShell CLI + raw HTTP examples, and
> safety/shutdown rules.

This is the single entry point for agents working on or with Codex Minecraft Augment (CMA) on the unified `main`
branch (`0.18.3-dev`). The source tree, the running client's live schema (`GET /v1/actions?index=true`) and Git
history are authoritative; every document below must be corrected in the same commit as a behaviour change.

## 1. Where to start

1. Choose your entry point on unified `main` (there is no separate permanent `claude` branch; Codex and Claude Code
   skills live side by side on `main`):
   - **Codex**: read [`AGENTS.md`](../../AGENTS.md) and use `.agents/skills/cma-work`.
   - **Claude Code**: read [`CLAUDE.md`](../../CLAUDE.md) and use `.claude/skills/cma-work`.
   - **Antigravity, Cursor, Gemini CLI, or generic HTTP/PowerShell/Python agents**: follow
     [`AGENT_QUICKSTART.md`](AGENT_QUICKSTART.md) and use `scripts/` or the loopback HTTP bridge directly.
2. When working inside the `cma-work` skill, run its `Start-CmaWork.ps1` before any other inspection. It opens the
   mandatory evidence session, checks the verified package and update feed, and asks the one-time onboarding question
   if needed. Read every unread feed entry (`Get-CmaUpdates.ps1` in the active `cma-work` skill).
3. Route every later shell command through `scripts/agent/Invoke-CmaLoggedCommand.ps1`; record sources, edits,
   tests, decisions and the handoff with `Write-CmaAgentEvent.ps1`; end with the skill's `Finish-CmaWork.ps1`
   (`-GapReview`, `-ClientDisposition`).
4. Pick the reference for the task from the table in section 2. Do not read the whole handbook unless you audit it.

## 2. Which document for which task

| Task | Read |
| --- | --- |
| External-agent onboarding, first-time setup, raw HTTP (`curl`/Python), shadow workspace portability | [`AGENT_QUICKSTART.md`](AGENT_QUICKSTART.md) |
| Any in-game test or test plan (run it as scripted `mc-check` specs FIRST; never play a test list by hand) | [`SCRIPTED_TESTING.md`](SCRIPTED_TESTING.md), [`tools/mc-check/README.md`](../../tools/mc-check/README.md), modular `.agents/skills/cma-bulk-*` / `.claude/skills/cma-bulk-*`, and [`tests/cma-selftest/README.md`](../../tests/cma-selftest/README.md) |
| Bundled PowerShell driver, log scanner, offline world editor, and Vault Hunters cake-vault soak tests | [`tools/cma-drive/README.md`](../../tools/cma-drive/README.md), [`tools/mc-logscan/README.md`](../../tools/mc-logscan/README.md), [`tools/mcworld/README.md`](../../tools/mcworld/README.md), and `.agents/skills/cma-cake-soak` / `.claude/skills/cma-cake-soak` (`tools/cma-cake-soak/`) |
| Edit, build, test, commit or release CMA | skill `references/repository-work.md`; `docs/agent/CHANGE_FINGERPRINTS.md` (add a top row per change) |
| Control, observe, diagnose or benchmark a client | skill `references/client-control.md`; handbook section 9.5 (action catalog) and `docs/BRIDGE.md` (protocol) |
| Script parameters, exit codes, one-liners | skill `references/script-parameters.md` |
| Update feed, GUI checks of mod screens, `install-mod -Restore` | skill `references/gui-and-updates.md` |
| Which Minecraft versions and loaders exist, building and installing the right jar | [`EDITIONS.md`](EDITIONS.md) and the six `editions/*/README.md` |
| Visual, screenshot, chat-output, multi-instance, camera tests | [`KNOWN_PITFALLS.md`](KNOWN_PITFALLS.md) |
| ReplayMod playback, camera/skins/cast, and singleplayer/LAN scripted actors (`replay.*`, `actor.*`) | [`docs/REPLAYMOD.md`](../REPLAYMOD.md) |
| Vault Hunters (`vault.*`) | [`docs/VAULT.md`](../VAULT.md) |
| Installation, updates, package manifest, skill sync | skill `references/updates-and-installation.md`; [`docs/AGENT_SKILL_AND_UPDATES.md`](../AGENT_SKILL_AND_UPDATES.md) |
| Evidence sessions, concurrency, stale sessions | [`EVIDENCE_CONCURRENCY.md`](EVIDENCE_CONCURRENCY.md), [`ARCHIVE_RETENTION.md`](ARCHIVE_RETENTION.md) |
| Startup problems, updater window, prelaunch diagnostics | [`STARTUP_DIAGNOSTICS.md`](STARTUP_DIAGNOSTICS.md) |
| Prism instances, fast session, native plans | [`docs/PRISM_CONTROL.md`](../PRISM_CONTROL.md), [`docs/FAST_SESSION.md`](../FAST_SESSION.md), [`docs/ORCHESTRATION.md`](../ORCHESTRATION.md) |
| Observations, screenshots, sound and particle probes | [`docs/OBSERVATIONS.md`](../OBSERVATIONS.md) |
| Benchmarks | [`docs/NATIVE_BENCHMARK.md`](../NATIVE_BENCHMARK.md), [`docs/FOUR_PACK_BENCHMARK_CAMPAIGN.md`](../FOUR_PACK_BENCHMARK_CAMPAIGN.md) |
| Normal CMA cannot do the job (companion, Windows control) | skill `references/minecraft-control.md` and `windows-control.md`; [`docs/MINECRAFT_CONTROL.md`](../MINECRAFT_CONTROL.md); [`COMPANION_GAP_RESOLUTION.md`](COMPANION_GAP_RESOLUTION.md) |
| A CMA gap, failure or missing verification | file it with `scripts/limitations/Report-CmaWorkflowGap.ps1` at once (`windows-control.md` explains) |
| Anything exhaustive (every command, config key, output contract) | [`CMA_AGENT_HANDBOOK.md`](../../CMA_AGENT_HANDBOOK.md) |

## 3. What CMA is today

- A client-side mod (`0.18.3-dev`) with an authenticated loopback HTTP bridge (protocol v1, IPv4 `127.0.0.1` only,
  bearer token, disarmed by default, separate multiplayer gate, plus `suppressMouseGrab = true` /
  `-Dcma.suppressMouseGrab=true` for headless and hidden-window automated testing). Actions are queued on the client
  thread, return structured results and are audited privately in the shadow workspace.
- Targets: Forge 1.18.2 (repository root, **192 actions**) and six standalone edition projects under `editions/` with
  the **117–118 action** base harness:
  - `1.18.2` Fabric (`editions/minecraft-1.18.2`, 117 actions)
  - `1.20.1` Fabric and Forge (`editions/minecraft-1.20.1`, 117 actions)
  - `1.21.1` Fabric, NeoForge and Forge (`editions/minecraft-1.21.1`, 117 actions)
  - `1.21.8` Fabric and NeoForge (`editions/minecraft-1.21.8`, 117 actions)
  - `1.21.9` Fabric and NeoForge (`editions/minecraft-1.21.9`, 117 actions)
  - `26.1.2`, `26.2` and `26.3` Fabric, NeoForge and Forge (`editions/minecraft-26.1`, 118 actions with `ui.hover`;
    `26.3` runs on SDL3)
  See [`EDITIONS.md`](EDITIONS.md).
- Shared Player Safety & incident contract across root and all six editions: `IncidentTracker` attaches newly observed
  player incidents to terminal `GET /v1/requests/{id}` responses; `GET /v1/status` exposes `player`,
  `latestIncidentSequence`, and `recentIncidents`; `state.full` and `agent.context` expose `PlayerSafety` fields
  (`onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`, `alive`, `airBelow`, `floorKnown`,
  `overVoid`, `effects`); `teleport.safe` and fail-fast `MoveProgress` share the same rules across every target.
- ReplayMod Phase 1 & Phase 2 (root Forge 1.18.2): `replay.*` playback, camera, skin library, and cast actions plus
  singleplayer/LAN scripted `actor.*` players ([`docs/REPLAYMOD.md`](../REPLAYMOD.md)).
- Multi-client joining (`scripts/cma-join.ps1`), six bundled skills under both `.agents/skills/` and
  `.claude/skills/` (`cma-work`, `cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`,
  `cma-bulk-runner-report`, and `cma-cake-soak`), self-contained utilities under `tools/` (`mc-check`, `cma-drive`,
  `mc-logscan`, `mcworld`, `cma-cake-soak`, `tools/tests/`), and the 17-target self-test suite in
  [`tests/cma-selftest/`](../../tests/cma-selftest/README.md).
- Companion: the optional Windows Minecraft Control MCP companion for the narrow cases normal CMA cannot cover.

### Action areas (Forge 1.18.2 root; "all" = also in every edition)

| Area | Actions | Where |
| --- | --- | --- |
| Context and state | `agent.context`, `state.full`, `state.chat`, `state.players` | all |
| Communication and view | `message`, `chat`, `command`, `look`, `teleport`, `teleport.safe`, `move` | all |
| Waits and assertions | `wait`, `wait.world`, `wait.screen`, `wait.stable_frames`, `assert.mod`, `assert.dimension`, `assert.screen`, `assert.not_frozen`; `wait.chunks` (editions only); `assert.shader`, `assert.dh` (root) | all except noted |
| Observation | `screenshot`, `observe.capture` (`source` world or window), `observe.status`, `observe.heartbeat`, `observe.click`, `observe.click_current`, `observe.click_text`, `observe.hover_capture`, `observe.sounds`, `observe.particles`, `screen.inspect` (`actionableOnly`, `includeText`, `frames`, `overlays`) | all |
| Client settings and lifecycle | `client.fullscreen`, `client.resize`, `client.hud`, `client.render_distance`, `client.gui_scale`, `client.video_settings`, `client.reload_resources`, `client.disconnect`, `client.quit` | all |
| Key and mouse input | `key.press`, `key.release`, `key.tap`, `key.raw` (with optional `cursorX`/`cursorY`), `key.release_all`, `input.apply`, `input.pulse`, `mouse.scroll` | all |
| Window-level input | `window.pointer`, `window.button`, `window.click`, `window.scroll`, `window.key`, `window.type`, `window.release` | all |
| Screens and GUI | `ui.click`, `ui.scroll`, `ui.key`, `ui.type`, `ui.replace_text`, `ui.gesture`, `ui.hover` (26.x editions), `screen.worlds`, `screen.open_world`, `screen.enter_world`, `screen.create_world`, `screen.servers`, `screen.join_server`, `screen.connect`, `screen.respawn`, `screen.close`, `screen.creative_tab`, `screen.open_pause_menu`, `screen.open_mod_config` | all except noted |
| Inventory and recipes | `inventory.inspect`, `inventory.tooltip`, `inventory.select`, `inventory.click`, `recipe.search`, `recipe.plan`, `recipe.craft` | all |
| Tasks | `task.begin`, `task.status`, `task.complete`, `task.abort` | all |
| Input and render diagnostics | `diagnostics.snapshot`, `diagnostics.bundle`, `diagnostics.marker`, `diagnostics.threads`, `render.status`, `input.trace`, `input.bindings`, `input.recent`, `input.conflicts`, `input.catalog` | all |
| World interaction | `world.look`, `world.turn`, `world.walk.forward`, `world.walk.cardinal`, `world.aim.point`, `world.aim.block`, `world.aim.entity`, `world.mine.block`, `world.use.block`, `world.use.entity`, `world.attack.entity`, `world.inspect.crosshair`, `world.inspect.block`, `world.inspect.blocks`, `world.inspect.box` (root only), `world.inspect.entities`, `world.inspect.ticks`, `world.pick_block`, `world.find.nearest`, `world.find.connected`, `world.checkpoint.save/list/delete/clear` | all except noted |
| Clipboard | `clipboard.set`, `clipboard.get` | root only |
| Navigation (Baritone) | `baritone.goto`, `baritone.stop`, `baritone.policy`, `world.checkpoint.return`, `world.harvest.tree` | root only |
| Profiling and benchmarks | `profile.start/stop/report/timed`, `benchmark.status/configure/preflight/run/abort` | root only |
| Render mods | `shader.set/reload/select/option`, `dh.set`, `dh.rebuild` | root only |
| JEI and defense | `jei.status/categories/recipes/filter/show`, `defense.start/status/panic/stop` | root only |
| ReplayMod and actors | `replay.status/list/open/play/pause/speed/jump/exit`, `replay.camera.get/set`, `replay.skins.list`, `replay.cast.get/set/remove`, `actor.spawn/list/remove/move/stop/look/equip/swing/use/attack/pose/chat` | root only |
| Vault Hunters | `vault.status`, `vault.state`, `vault.cake`, `vault.room.scan`, `vault.modifiers.available`, `vault.template_cache`, `vault.time.add/set/hold`, `vault.modifier.add/remove`, `vault.objective.complete`, `vault.exit`, `vault.teleport`, `vault.portal.enter`, `vault.claim_summaries` | root only |

Native plans (`/v1/plans`, `cma-native-plan.ps1`) run on every edition. Exact argument names, defaults and results:
handbook section 9.5 and `/v1/actions/{name}` on the running client.

### Tooling

`scripts/` holds the drivers (`cma-agent`, `cma-cli`, `cma-native-plan`, `cma-plan`, `cma-controller`,
`cma-fast-session`, `cma-side-by-side`, `cma-join`), instance management (`prism-codex`, `cma-instance`, `cma-new-world`,
`cma-bridge-ready`, `cma-devrun`), edition tooling (`cma-edition-build`, `-validate`, `-parity`), evidence and
logging (`scripts/agent`), package and update tooling (`scripts/package`), private history (`scripts/history`),
gap reporting (`scripts/limitations`), benchmark helpers, the companion build and the `scripts/tests/Test-*.ps1`
suites. `tools/` bundles the self-contained test and Minecraft helpers (`tools/mc-check`, `tools/cma-drive`,
`tools/mc-logscan`, `tools/mcworld`, `tools/cma-cake-soak`, and `tools/tests`). The skill's `script-parameters.md`
reference lists every operation and parameter.

### Where private data lives

Nothing private is kept in the repository. Logs, evidence sessions, captures, benchmark output, reports and agent
scratch live in the per-repository shadow workspace (`<shadow-workspace>/`, configured via
`CMA_CODEX_WORKSPACES_ROOT` on Windows or defaulting to `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces` on
POSIX, resolved by `scripts/agent/AgentLog.Common.ps1`). Never stage or publish it.

## 4. Safety boundaries (all agents)

- Normal CMA first (authenticated semantic actions, native plans, repository and Prism scripts); the companion only
  for a demonstrated gap; Windows control last, with scoped user authority.
- State-changing actions need local arming; multiplayer mutation needs `allowMultiplayerControl` and is off by
  default. `screen.connect` accepts only loopback and private-network addresses.
- No arbitrary shell, file or reflection access in the bridge or action catalog; never expose the bridge token or
  masked/secret text fields (`screen.inspect` redacts masked inputs as `<redacted>`).
- Baritone's destructive capabilities stay off unless explicitly, narrowly enabled and cleaned up.
- Do not modify, launch, stop or update a Prism instance without authorization, never replace the jar of a running
  client, install only the complete (non-`-slim`) jar, and cleanly close every client the task launched before
  finishing (`client.quit` / `scripts/cma-instance.ps1 quit` + verify process exit; never force-kill).
- Vault Hunters write aids (`vault.time.*`, `vault.modifier.*`, `vault.objective.complete`, `vault.exit`,
  `vault.teleport`, `vault.template_cache`) work only in singleplayer worlds.
