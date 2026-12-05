# Chapter 1: Overview, Scope, Safety, and Mental Model

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Next: [02 Install & First Launch](02-install-and-first-launch.md)

## 1. Project identity

| Item | Value |
| --- | --- |
| Full name | Codex Minecraft Augment |
| Short name | CMA |
| Current version | `0.18.3-dev` |
| Mod ID | `cma` |
| Minecraft | `1.18.2` (root build); editions also target `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.1.2`, `26.2`, `26.3` |
| Forge | `40.3.11` or a compatible newer Forge 40 release (root build) |
| Editions | Fabric 1.18.2; Fabric, Forge 1.20.1; Fabric, NeoForge, Forge 1.21.1; Fabric, NeoForge 1.21.8; Fabric, NeoForge 1.21.9; Fabric, NeoForge, Forge 26.1.2/26.2/26.3 (`editions/`) |
| Java target | Java 17 bytecode (root); editions use Java 17, 21 or 25 per profile |
| Logical side | Client only |
| Repository | `<cma-repo>` (any local Git checkout on Windows or Linux) |
| Complete artifact | `libs/CodexMinecraftAugment-0.18.3-dev.jar` |
| Main command | `/cma` |

CMA is a client-side automation, observation, diagnostics, profiling, and test
orchestration mod. It is intended to let an operator or a future external agent
control the Minecraft client through a narrow, inspectable API instead of fragile
desktop mouse and keyboard automation.

It is not a gameplay content mod, server plugin, anti-cheat bypass, remote desktop,
video streamer, or general-purpose scripting runtime.

## 2. Current scope and status

Version `0.18.3-dev` (Forge 1.18.2, **192 actions**; the six editions under `editions/` implement the **117–118-action** base harness, see
`docs/agent/EDITIONS.md`) implements the Minecraft control system, second external bridge,
durable external orchestration layer, native deterministic benchmarking, semantic
inventory/container control, fast Prism session startup, atomic composite input,
bounded lightweight client-state reads, and native in-client plans with heartbeat,
verification, recovery, and stall escalation. It
accepts actions through:

1. Local client commands under `/cma`.
2. Trusted local JSON scenario files under `config/cma/scenarios/`.
3. Authenticated protocol-v1 HTTP on IPv4 loopback through `scripts/cma-cli.ps1`.
4. The durable inbox of the optional `scripts/cma-controller.ps1` process.
5. Native authenticated plans submitted once through `scripts/cma-native-plan.ps1`.

The bridge is disabled by default, binds only to `127.0.0.1`, requires a random
bearer token, and starts disarmed. State-changing actions require local arming and
multiplayer mutation has an independent default-off gate. Version 0.9.0 provides
cursor-based event delivery, full action schemas, observation/image transfer,
approved artifact downloads, and persistent controller retention. It does not
provide LAN binding, browser CORS access, or live video.

The implemented feature groups are:

- Serialized action queue with IDs, results, cancellation, timeouts, and audit log.
- Chat, command, camera, direct spectator movement, key, and screen input control.
- Framebuffer screenshots and correlated semantic/image observations.
- Stable widget discovery and stale-safe widget clicking.
- Live stable-ID widget clicking for heartbeat-race-tolerant transitions.
- Synchronized inventory/container inspection and guarded server-authoritative slot clicks.
- Conservative embedded Baritone navigation.
- Checkpoints, measured walking, world aiming, inspection, and verified interaction.
- Frame, JVM, thread, mod, input, render-stack, and OpenGL diagnostics.
- Spark client profile orchestration and report URL correlation.
- Optional Oculus and Distant Horizons control/status adapters.
- Native deterministic spectator benchmarking, exact completion tracking, frame/CPU/GC/context telemetry, Spark diagnosis, result retrieval, and balanced VRO comparisons.
- Deterministic JSON scenarios with waits, assertions, cleanup, and state restore.
- Bounded authenticated HTTP submission, idempotency, polling, cancellation, reset,
  runtime arming, and a short-lived PowerShell CLI.
- Bounded reconnectable lifecycle events, machine-readable action schemas,
  SHA-correlated observation transfer, and opaque approved-artifact downloads.
- Optional persistent PowerShell controller with durable inbox, responses,
  observation archive, resume cursor, and JSONL activity log.
- Strict live-schema-validated external plans with durable progress, attempts,
  results, retry policy, observations, cleanup, operator controls, and resume.
- Native client-tick plans with one controller lease, variables and conditions,
  heartbeat/progress events, deadlines, bounded recovery, live-state verification,
  cleanup, and explicit `NEEDS_ATTENTION` escalation.
- Single-process Prism launch/reuse, exact named/indexed or sole-world entry, and compact action sequences.
- Machine-readable Prism instance discovery, exact resolution, status, and launch without desktop control.
- Per-instance runtime discovery, live hotkey inventories, focus-aware execution,
  semantic world/server selection, task contracts, recipe planning/crafting,
  scoped tree harvesting, bounded opt-in survival defense, and active-control HUD.
- Window-level input and window capture for in-game Dear ImGui UIs (`window.*`,
  `observe.capture source=window`), raw keys (`key.raw`), rendered-text/item/tooltip capture
  (`screen.inspect includeText`), `inventory.tooltip`, `observe.sounds`, `observe.particles`,
  `world.pick_block`, `world.inspect.ticks`.
- QA recovery and lifecycle: `screen.create_world`, `screen.respawn`, `screen.connect`, `screen.join_server`,
  `client.quit` with verified shutdown, `cma-instance.ps1` install/restore/restart/configure-bridge.
- Optional Vault Hunters test aids (`vault.*`, root build only) and the multi-version editions.
- Agent infrastructure: per-task evidence sessions with logged commands, verified package/update feed,
  private workflow-gap reports, unified Codex and Claude Code skill packages, and the optional Minecraft Control companion.

### 2.1 Release 0.18.3-dev summary and highlights

Version `0.18.3-dev` (package sequence `29` in [`updates/manifest.json`](../../updates/manifest.json), unified `main` branch) expands Forge 1.18.2 to **192 actions**
and six standalone editions to **117–118 actions**, adding ReplayMod Phase 1 & Phase 2 (`replay.*` and
singleplayer/LAN `actor.*`), the shared player-safety and incident contract (`IncidentTracker`, `PlayerSafety`,
`teleport.safe`, `MoveProgress` fail-fast), headless/hidden-window `suppressMouseGrab`, multi-client
`cma-join.ps1`, `clipboard.*`, `world.inspect.box`, `client.gui_scale`, `key.raw` `cursorX`/`cursorY`,
26.x `ui.hover` and SDL3 support on `26.3`, modular `cma-bulk-*` skills, and the 17-target self-test matrix.
See [Autonomous Control Workflow](../AUTONOMOUS_CONTROL.md), [ReplayMod & actor automation](../REPLAYMOD.md),
and [Native CMA benchmark suite](../NATIVE_BENCHMARK.md).

- **Control and observation**: state, chat and inventory reads, semantic screen and widget inspection, key,
  mouse, GUI and window-level input (`window.*`, `key.raw` with optional `cursorX`/`cursorY`, `ui.hover` on
  26.x), world interaction (aim, use, mine, attack, inspect, `world.inspect.box`), private clipboard
  (`clipboard.*`), screenshots and correlated JPEG/JSON observations, sound and particle recorders, and
  rendered-text capture, all without screenshots when a semantic read will do.
- **Shared player safety & incidents**: every edition and loader implements the shared `IncidentTracker`,
  `PlayerSafety` state fields (`onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`,
  `alive`, `airBelow`, `floorKnown`, `overVoid`, `effects`), `GET /v1/status` incident feed, `teleport.safe`,
  `MoveProgress` fail-fast stop reasons, `observe.click_text`, fail-fast `wait.world`, and enhanced
  `screen.respawn` / `screen.connect`.
- **Headless / hidden-window testing**: `suppressMouseGrab = true` (via `cma-instance.ps1 configure-bridge`
  or `-Dcma.suppressMouseGrab=true`) keeps automated runs from capturing the OS cursor on unfocused or hidden
  test windows, alongside keeping Pause on Lost Focus disabled.
- **Native plans**: a whole multi-step plan is submitted once and runs inside the client with heartbeat,
  retry, cleanup and stall escalation (`cma-native-plan.ps1`, including a chunked slash-command runner for scene setup).
- **Navigation, ReplayMod, and mod integrations (Forge 1.18.2 root)**: embedded Baritone with a non-destructive
  default policy, ReplayMod Phase 1 & Phase 2 (`replay.*` playback, camera, skins, and cast + singleplayer/LAN
  `actor.*` staging — see [ReplayMod & actor automation](../REPLAYMOD.md)), JEI, Oculus shaders, Distant
  Horizons, Spark profiling, native FPS/chunk/Create/GPU benchmarks (workload suites, load ladders,
  client/server/Create/GPU telemetry, spatial hitch analysis) with self-contained HTML/CSV reports, survival
  defense, and optional Vault Hunters (`vault.*`) test aids.
- **Diagnostics**: client, world, player, memory, chunk, entity, window and frame snapshots, thread dumps, markers
  and bounded diagnostic bundles (telemetry, observations, render and shader configuration, latest-log tail).
- **Client lifecycle, multi-client join, and instances**: Prism instance discovery, launch, build, deploy,
  hash-verified JAR install with backup and restore (`cma-instance.ps1 install-mod -Auto`), staggered
  multi-client server joining (`cma-join.ps1`), one-call world creation (`screen.create_world`, confirming
  experimental-settings prompts across editions), world and server entry, and a verified one-command quit.
- **Supported targets**: Forge 1.18.2 (repository root, **192 actions**) and six standalone editions under
  `editions/` for `1.18.2` Fabric, `1.20.1` Fabric/Forge, `1.21.1` Fabric/NeoForge/Forge, `1.21.8`
  Fabric/NeoForge, `1.21.9` Fabric/NeoForge, and `26.1.2`/`26.2`/`26.3` Fabric/NeoForge/Forge (see
  [Editions](02-install-and-first-launch.md#editions)).
- **Unified `main` branch, self-contained tools & agent workflow**: Codex (`.agents/skills/*` + `AGENTS.md`)
  and Claude Code (`.claude/skills/*` + `CLAUDE.md`) live side by side on `main` — no permanent second branch,
  cross-branch sync, or external helper repository is needed (use short-lived task branches or Git worktrees for
  concurrent edits). Bundles six skills under both `.agents/skills/` and `.claude/skills/` (`cma-work`,
  `cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`, and `cma-cake-soak`),
  self-contained testing and Minecraft tools under `tools/` (`tools/mc-check/`, `tools/cma-drive/`,
  `tools/mc-logscan/`, `tools/mcworld/`, `tools/cma-cake-soak/`, and `tools/tests/`), the 17-target self-test
  suite ([`tests/cma-selftest/`](../../tests/cma-selftest/README.md)), mandatory per-task evidence sessions, a private
  shadow workspace for logs/captures/reports, private audit history, verified package updates (see `updates/manifest.json`),
  and workflow-gap reporting. External agents and contributors start at
  [`docs/agent/AGENT_QUICKSTART.md`](../agent/AGENT_QUICKSTART.md) and
  [`docs/agent/README.md`](../agent/README.md).
- **Safety**: the bridge is off by default, binds to `127.0.0.1`, needs a random bearer token and starts
  disarmed; every state-changing action needs local arming; multiplayer mutation has its own default-off gate;
  Baritone's destructive capabilities are off by default; there is no arbitrary shell, file or reflection access.
- **Minecraft Control companion**: an optional Windows MCP companion (server-owned background input leases,
  bounded GUI gestures, selected-window capture) used only when normal CMA cannot perform or verify an
  operation. [Setup and qualification](../MINECRAFT_CONTROL.md). Desktop input remains a visible last resort.

### 2.2 Detailed capability inventory

- Send client commands, acknowledged server commands, chat, and client-only messages; detect command rejection feedback instead of treating dispatch as execution.
- Set player view and request server-authoritative teleports, including `teleport.safe` floor/drop safety checks and `MoveProgress` fail-fast movement stop reasons.
- Monitor shared player-safety telemetry and incidents across root and every edition: `IncidentTracker`, 11 `PlayerSafety` fields on `state.full`/`agent.context`, and `player`/`latestIncidentSequence`/`recentIncidents` on `GET /v1/status`.
- Move the local player along a direct path for deterministic spectator tests.
- Press, hold, tap, release, and emergency-reset Minecraft key mappings, plus send raw keys (`key.raw`) with optional virtual `cursorX`/`cursorY` coordinates.
- Apply multiple key states, absolute view, and hotbar selection atomically in one client-thread action.
- Dispatch normal mouse-wheel input, and click, hover (`ui.hover` on 26.x), scroll, type into, or send key events to open Minecraft screens.
- Apply scoped Shift/Control/Alt/Super state to raw or semantic GUI clicks without native desktop input.
- Run automated tests cleanly in unfocused or hidden windows with `suppressMouseGrab = true` (via `cma-instance.ps1 configure-bridge` or `-Dcma.suppressMouseGrab=true`) and Pause on Lost Focus disabled.
- Capture explicitly named screenshots from Minecraft's framebuffer and adjust `client.gui_scale`, `client.render_distance`, `client.video_settings`, `client.hud`, `client.resize`, and `client.fullscreen`.
- Start and stop Spark client profiles and capture the resulting report URL.
- Capture client, world, player, memory, chunk, entity, window, and frame diagnostics.
- Queue multi-tick actions, cancel requests, retain structured results, and write a private per-clone JSONL audit trail that Git excludes from publication.
- Execute a semantic action to completion with one long-polled CLI call and request compact agent context before planning.
- Read bounded incoming chat, online players, or combined client state without a framebuffer capture.
- Inspect open screens and publish semantic widget text, bounds, state, focus, values, and stable element IDs.
- Publish event-driven, on-demand, and heartbeat framebuffer observations as correlated JSON and JPEG files.
- Click observed elements by frame ID, element ID, or rendered text (`observe.click_text`), rejecting stale screen or widget state.
- Resolve a stable element ID against the live screen when harmless observation heartbeat races would otherwise reject the click.
- Inspect synchronized player/container slots, the selected stack, carried items, complete structured/SNBT item data, slot roles, and NBT-sensitive inventory fingerprints without screenshots.
- Click guarded menu slots through Minecraft's normal server-authoritative container protocol.
- Retain a bounded timestamped observation history with capture performance metrics.
- Navigate to block coordinates with the complete embedded Baritone 1.8.6 Forge engine.
- Apply a non-destructive Baritone policy and cancel navigation safely through the normal CMA request lifecycle.
- Aim and mine exact blocks with settled crosshair verification, select inventory items by registry ID, and close screens semantically.
- Save named player pose checkpoints and return through normal Baritone navigation.
- Walk measured distances relative to the view or in cardinal directions using normal player input.
- Inspect the current crosshair target plus bounded nearby loaded blocks, bounding boxes (`world.inspect.box`, root), and entities.
- Aim at world positions, shape-aware block centers, and loaded entities.
- Use blocks/entities and attack entities only after validating a fresh raycast against the expected target.
- Read and write a private, process-local CMA clipboard (`clipboard.get`/`clipboard.set`, root) without touching the host OS clipboard.
- Drive ReplayMod Phase 1 & Phase 2 (`replay.status/list/open/play/pause/speed/jump/exit`, `replay.camera.get/set`, `replay.skins.list`, `replay.cast.get/set/remove`) and stage singleplayer/LAN actor scenes (`actor.spawn/list/remove/move/stop/look/equip/swing/use/attack/pose/chat`, Forge 1.18.2 root — see [docs/REPLAYMOD.md](../REPLAYMOD.md)).
- Record frame-time percentiles, hitches, JVM/GC/thread state, OpenGL bindings, render-stack state, and possible frozen observations.
- Inventory active mods and hash every JAR in the instance without modifying it.
- Write bounded diagnostic bundles containing telemetry, thread dumps, observations, selected render configuration, shader settings, and a latest-log tail.
- Run named or automatic timed Spark client profiles and correlate the report URL with diagnostic markers.
- Inspect Oculus shader and Distant Horizons state, toggle/reload/select shaders, update shader options, toggle DH, and invoke the custom nearby DH rebuild command.
- Trace Forge key events at high and low priority and report conflicting Minecraft key mappings.
- Run strict local JSON scenarios with waits, assertions, cleanup, and state restoration.
- Run CMA-native render, warm/cold chunk, boundary-churn, Create-simulation, and mixed stress profiles with load ladders; frame/CPU/GPU/server/chunk/Create/process telemetry; spatial hitch analysis; optional Spark diagnosis; VRO comparisons; and self-contained HTML/CSV reports.
- Accept authenticated, idempotent protocol-v1 actions over bounded HTTP on IPv4 loopback.
- Require local runtime arming for state-changing bridge actions and independently gate multiplayer control.
- Operate the bridge through a short-lived repository CLI without exposing its token on the command line.
- Resume a bounded event feed by sequence cursor and retain controller commands, responses, findings, and lifecycle events in JSONL.
- Retrieve SHA-correlated observation metadata/JPEGs and opaque-ID artifacts from approved CMA output roots.
- Discover every action's category, safety class, arguments, defaults, ranges, and enum values.
- Validate and run strict external multi-action plans against the live bridge schema.
- Submit a complete plan to Minecraft once and let the client execute its typed actions locally without per-step agent polling.
- Follow timestamped attempt, progress, heartbeat, retry, cleanup, and terminal plan events by sequence cursor.
- Detect plan deadlines and caller-configured no-progress stalls, recover bounded input/navigation state, and escalate unresolved work as `NEEDS_ATTENTION`.
- Persist plan source hashes, progress, attempts, results, observations, cleanup, and operator decisions.
- Pause, continue, cancel, resolve uncertain work, and resume interrupted runs conservatively.
- Submit plans through the persistent controller without adding another Minecraft-side action engine.
- Reuse or launch a Prism instance, enter an exact named/indexed or sole test world, and run a compact action sequence from one PowerShell process.
- Join multiple running clients to a local or private server with staggered delays and fail-fast disconnect reporting (`cma-join.ps1`).
- List, resolve, inspect, and asynchronously launch Prism instances by exact folder ID while preserving all saved Java/JVM settings and detecting either `minecraft` or `.minecraft` game roots.
- Publish per-instance bridge/lifecycle state and automatically discover the correct bridge port.
- Capture every live key mapping, modifier, conflict context, and Vault Hunters ability binding before fast control runs.
- Validate bounded task preconditions and completion item/distance contracts.
- Search and plan loaded recipes and craft through normal server-authoritative crafting menus without requiring JEI.
- Select worlds and saved servers semantically instead of guessing screen coordinates.
- Enter an exact or sole singleplayer world directly from either the title menu or world list.
- Verify a named instance's live process, discovered port, token, authenticated bridge, lifecycle, and armed state with one command.
- Find tagged/connected blocks and harvest one tree with temporary, narrowly scoped Baritone break permissions.
- Explicitly arm bounded hostile detection, shield, melee, and configured low-health ability defense.
- Show a small green top-right `CMA CONTROL` label while automation owns the client.
- Build, back up, hash-verify, deploy, launch, and ready a named Prism instance through one retained command workflow.
- Read rendered text, item icons and tooltips that mod screens draw without widgets (`screen.inspect includeText`), the tooltip of any stack (`inventory.tooltip`), held-hover captures, creative tabs, scheduled ticks, block pick, particle censuses (`observe.particles`) and played sounds (`observe.sounds`).
- Drive in-game Dear ImGui UIs through window-level input (`window.*`) and `observe.capture source=window`; send raw keys such as F3 with `key.raw`.
- Create a world (`screen.create_world`, any game mode, world type and seed), respawn (`screen.respawn` with `waitForDeathTicks`/`alreadyAlive`), join or directly connect to a local server (`screen.connect` with `waitForWorld`/`timeoutTicks`), open the pause menu or a mod's config screen, and quit the client with verified shutdown, all semantically.
- Test Vault Hunters content with `vault.*` reads, test aids and one-call portal entry (Forge 1.18.2 only).
- Run the same harness across all six standalone editions (`1.18.2` Fabric, `1.20.1` Fabric/Forge, `1.21.1` Fabric/NeoForge/Forge, `1.21.8` Fabric/NeoForge, `1.21.9` Fabric/NeoForge, and `26.1.2`/`26.2`/`26.3` Fabric/NeoForge/Forge; 117–118 actions), compare loaders side by side with `cma-side-by-side.ps1`, and run automated multi-version campaigns with the modular `cma-bulk-*` skills and the 17-target self-test suite (`tests/cma-selftest/`).
- Capture chat and action-bar text that mods write straight to the chat component, and keep Pause on Lost Focus off so an unfocused test client keeps running.

## 3. Safety and authority model

Read this section before using CMA in multiplayer or extending its command surface.

### 3.1 Client-only does not mean consequence-free

CMA runs only on the client and declares `IGNORE_SERVER_VERSION`, so a server does
not need CMA installed. However, CMA can send ordinary chat messages and commands,
press gameplay keys, use or attack targets, and navigate the player. Those actions
have the same server-visible consequences as the player performing them manually.

CMA does not bypass server permission checks. For example, `/cma tp` sends a normal
`/tp` command and only succeeds if the current player has permission.

### 3.2 One action owns control at a time

All control actions enter one queue and execute on the client tick. Only one action
is active at a time. This prevents two requests from holding contradictory keys or
mutating the same client state concurrently. Multi-tick actions remain active until
they succeed, fail, time out, or are cancelled.

Every queued request receives a UUID. Keep that UUID when an action matters. Use
`/cma result <uuid>` to retrieve the retained structured result.

### 3.3 Emergency stop

Use `/cma reset` if CMA leaves input held or an action behaves unexpectedly. Reset:

- Cancels queued and active CMA requests.
- Releases input owned by CMA.
- Cancels active Baritone navigation.
- Disarms survival defense.
- Aborts the active task contract.

CMA also registers an emergency reset key binding under the `Codex Minecraft
Augment` controls category. It is unbound by default and should be assigned before
running unattended movement tests.

Input is also released on logout, cancellation, and normal shutdown paths.

### 3.4 Baritone defaults are intentionally non-destructive

CMA embeds the full Baritone 1.8.6 Forge engine, but applies a conservative policy:

- Block breaking is disabled.
- Block placement is disabled.
- Inventory manipulation is disabled.
- Water-bucket fall behavior is disabled.
- Portal use is disabled.
- Baritone chat commands are disabled.
- Path and goal rendering are disabled.

Do not enable destructive behavior by default. A future request that permits block
changes must be explicit, narrowly scoped, and leave a clear audit trail.

### 3.5 Local scenarios are trusted input

Scenarios can send chat and server commands and control the player. Treat JSON files
in `config/cma/scenarios/` as executable test instructions. Do not run an unknown
scenario on a valuable world without reviewing it.

### 3.6 Diagnostic privacy boundary

Diagnostic bundles inventory mods and copy selected render configuration and a
bounded tail of `latest.log`. Review a bundle before sharing it. CMA intentionally
does not copy shader ZIPs, saves, account credentials, arbitrary files, or an
unbounded full log.

## 5. Mental model: requests, actions, and results

Local commands do not directly perform most work. They construct a typed action,
submit it to `ControlService`, and report the request UUID. The service starts the
action on a later client tick when it reaches the front of the queue.

An action result has a lifecycle status such as queued, running, succeeded, failed,
cancelled, or timed out. Completed results are retained in memory up to the
configured history limit and appended to the audit log when enabled.

Recommended operating sequence:

1. Issue one command.
2. Record the UUID printed in chat.
3. Use `/cma status` to see queue and active request state.
4. Use `/cma result <uuid>` for the final structured message and data.
5. Use `/cma cancel <uuid>` or `/cma reset` if progress is unsafe or impossible.

The default maximum action lifetime is 144,000 ticks. Individual actions can use a
shorter limit. At the normal 20 ticks per second, 20 ticks is approximately one
second, but lag can make wall-clock duration longer.

## Player safety and incidents

Lessons from the Immersive Portals QA sessions, where players fell into the void after teleports and nobody noticed
for minutes:

- Every finished result from `GET /v1/requests/{id}` carries `incidents`: what happened to the local player up to
  the moment that action finished and was not reported yet, each handed out once (later ones go to the next result) (`died`, `damaged` with `amount`, `falling`, `landed` with
  `fellBlocks`, `entered_void`, `dimension_changed`, `screen_opened` with the class and title or disconnect reason,
  `left_world`, `joined_world`; each with `sequence`, `at` and the position). Read them after every action.
- `GET /v1/status` adds `player` (the player as of the last client tick: world ready, screen, dimension, position,
  health, on ground, flying, fall distance), `latestIncidentSequence` and `recentIncidents`, answered without queueing
  an action, so it stays fast while a world loads.
- `state.full` player data adds `onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`, `alive`,
  `airBelow` (open blocks to the floor), `floorKnown`, `overVoid` and `effects`.
- `teleport.safe` (`x`, `y`, `z`, `yaw`, `pitch`, optional `dimension`, `safety` auto/fly/slow_falling/none,
  `settleTicks`, `timeoutTicks`) protects the player first (flight in creative or spectator, Slow Falling 60 s
  otherwise, also for a survival player the server lets fly, whose existing flight it ends: a flight left on after
  arrival means no step-up and no ground contact), teleports, waits for arrival and reports `arrived`, `position`, the
  floor below, `warnings` (void, open drop, fall, damage, a non-creative player left flying) and the `incidents` of
  those ticks. The game mode is read from the client's game mode controller. Slow Falling keeps running after
  arrival, so jump and fall tests clear it first (`effect clear`). Use it instead of `teleport` or a console `/tp`
  for scene setup. When the server refuses the player's `/effect give` (a permission plugin such as LuckPerms can deny
  `command.effect.give` while `/tp` stays allowed), `safety=auto` teleports without protection: the result has
  `safety` none, `slowFallingRefused` (the server's reply), a first warning naming the refusal and the message
  "Teleported without fall protection"; an explicit `safety=slow_falling` still fails.
- Commands to a remote server are paced at least 100 ms apart (`command`, `teleport.safe`, `vault.portal.enter`,
  native-plan command steps; the Forge line and every edition). Velocity 3.3+ drops a command that arrives within its
  `command-rate-limit` (50 ms by default) of the previous one without any reply, so two commands sent in one client
  tick through a proxy ran only the first. The integrated server is not paced.
- `move` stops with a `reason` instead of steering on: `dimension_changed` (a portal crossing), `died`, `left_world`,
  `stalled` (no progress for 40 ticks) or `timed_out` (twice the time the distance needs plus 100 ticks).
- `screen.respawn` succeeds with `alreadyAlive` for a living player, waits for the death screen of a dead player and
  takes `waitForDeathTicks` for a kill that is about to land.
- `screen.connect waitForWorld=true` finishes when the world is loaded; `wait.world` fails at once with the
  disconnect reason ("You are logging in too fast") instead of waiting out its timeout.
- `observe.click_text` clicks a widget by its text; `vault.claim_summaries` claims every Vault Hunters run summary.
- `scripts/cma-join.ps1 -InstanceName A,B -Address 127.0.0.1:25565` joins several running clients one after the
  other (`StaggerSeconds`, default 15, for proxies that refuse fast logins) and reports each disconnect reason.
- Editions: everything above except `vault.claim_summaries` is also in all six standalone editions (`1.18.2`,
  `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, and `26.x`) on every supported loader, with the same names, arguments and
  result fields (differences in [`docs/agent/EDITIONS.md`](../agent/EDITIONS.md)).
