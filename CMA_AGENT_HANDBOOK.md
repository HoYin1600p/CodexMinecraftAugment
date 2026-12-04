# Codex Minecraft Augment Agent Handbook

## Unreleased (branch `linux`) workflow helpers

`scripts/cma-instance.ps1 list` also reports each instance's `minecraftVersion`, `loader`,
`loaderVersion`, installed `cmaJars` and `bridge` settings (`configured`, `enabled`, `port`,
`autoArmOnStart`, `allowMultiplayerControl`, `suppressMouseGrab`) from `config/cma/cma-client.toml`. The new
`configure-bridge` operation sets those keys for one instance (`-BridgePort`, `-AutoArmOnStart true|false`,
`-AllowMultiplayerControl true|false`, `-SuppressMouseGrab true|false`, `-DisableBridge`, `-DryRun`). It leaves other keys, sections and
comments alone, refuses while the client is running, refuses a port another instance has enabled, and
never changes the arming or multiplayer keys unless they are passed. It warns (`warnings` in the JSON) when the
port is inside the OS ephemeral range (Linux `ip_local_port_range`, normally 32768-60999; Windows 49152-65535),
because an outbound connection can hold such a port; prefer a port below that range. If the port is taken at
client start, the bridge retries the bind after 2, 5, 10, 20, 30 and 60 s (`bridge.bind_retry` events) before
giving up (`bridge.bind_failed`); `/cma bridge start` then starts it manually once the port is free. From Bash, `scripts/agent/cma`
wraps the evidence workflow: `run` (logged command from stdin), `event`, `artifact`, `session-id`,
`fingerprint` (`scripts/agent/Add-CmaChangeFingerprint.ps1`), `rebind-skill`
(`scripts/package/Set-CmaClaudeSkillBinding.ps1`) and `gap-repeat`
(`scripts/limitations/Report-CmaWorkflowGapRepeat.ps1`, a linked repeat of an existing report).

## Editions (Fabric, NeoForge and Forge on 1.18.2, 1.21.1 and 26.x)

Besides the Forge 1.18.2 root build, `editions/` holds standalone client builds that keep the
protocol v1 loopback bridge, token, event, artifact and result formats, so every repository script works
unchanged against them. `editions/minecraft-1.18.2` is Fabric 1.18.2 (Java 17); `editions/minecraft-1.21.1`
is Fabric, NeoForge and Forge 1.21.1 (Java 21; Forge is a nested Gradle build started by `buildAll`);
`editions/minecraft-26.1` is Fabric, NeoForge and Forge for 26.1.2, 26.2 and 26.3 (Java 25). Every edition
carries a 114-action base harness (the 113 root actions listed by `scripts/cma-edition-parity.ps1`
as `shared`, plus the edition-only `wait.chunks`), native plans, observations, window input, world and
screen actions including `screen.create_world`, recipes, tasks and diagnostics; 26.x also has `ui.hover`.
Baritone, JEI, shaders,
Distant Horizons, Spark, benchmarks, `defense.*` and `vault.*` exist only in the root build; background control
leases (`/v1/control`) return HTTP 503 on editions. Selection, building and installing per instance:
[`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md); per-edition tables and behaviour notes:
[`editions/minecraft-26.1/README.md`](editions/minecraft-26.1/README.md),
[`editions/minecraft-1.21.1/README.md`](editions/minecraft-1.21.1/README.md) and
[`editions/minecraft-1.18.2/README.md`](editions/minecraft-1.18.2/README.md). `scripts/cma-side-by-side.ps1` runs
one step file against several clients in lockstep (for example a Fabric and a NeoForge client on different
ports) and reports every result field that differs, with per-client screenshots. The root Forge build is
unaffected. The 26.1 edition compiles Minecraft-independent protocol classes from `src/main/java`
and fails its build if they move. A CMA-held `key.attack` continues attacks even when the client
window is unfocused (0.2.1); real input and the OS cursor are unaffected. Since 0.2.2 `state.chat`
also records text shown without a chat event (`kind` `display`: `/title` action bars, F3 debug
feedback, mods writing to the chat directly) and keeps 1024 messages; `display` text is not server
acknowledgement. Every CMA client (Forge line from package 22, 26.1 edition from 0.2.4) keeps Minecraft's
Pause on Lost Focus off: each client tick switches it off and saves `options.txt` if it was on (also after
F3+P), so a controlled client keeps running while another window, such as a second test client, has focus.
Since 0.2.5 `ui.hover` holds a GUI-scaled cursor on the open screen, so slot tooltips and hover states render in
`screenshot` captures without moving the OS pointer; it ends when the screen changes, on reset, cancel or
`key.release_all`, or with `clear=true` (the Forge line covers the same need with `observe.hover_capture`).

26.x `ui.hover` holds a GUI-scaled virtual pointer for screenshots without moving the OS cursor.
It ends on screen/epoch change, reset, cancel, `key.release_all` or `clear=true`; bounded gestures take priority.
Root Forge provides bounded hover evidence with `observe.hover_capture` and continues background mining
only while CMA owns the attack mapping.

## Absolute box scans and optional replay playback

Root Forge `world.inspect.box` accepts inclusive absolute corners `x1,y1,z1` and `x2,y2,z2` in any order,
plus optional `selector` and `limit` (1..4096, default 256). It uses the same loaded-only scan and per-tick
budget as `world.inspect.blocks`. Volume is capped at `(2 * maxBlockScanRadius + 1)^3`; results report
`min`/`max` instead of `radius`. The separate editions retain their existing scan catalog.

Optional ReplayMod integration on root Forge exposes `replay.status`, `replay.list`, `replay.open`,
`replay.play`, `replay.pause`, `replay.speed`, `replay.jump` and `replay.exit`. Playback can dispatch
while replay ticks are paused; nested ticks cannot re-enter the CMA action queue. Reads report adapter
availability and playback state. Files are selected by replay name, never arbitrary paths; reflection uses
a fixed API allowlist. Open/jump/exit run through Minecraft's task queue. Cancellation withdraws queued
calls but cannot safely interrupt a ReplayMod operation that already started. See [REPLAYMOD.md](docs/REPLAYMOD.md)
for arguments, compatibility and the clearly marked roadmap for unimplemented camera/render/recording controls.

## Unreleased (branch `linux`) upstream 0.18.2-dev merge on Linux

`linux` includes upstream `main` through `c2925b4` (0.18.2-dev, package 15). The
merged evidence, startup-diagnostics and automation-preparation scripts run on
Linux: evidence path checks use the platform separator and case-sensitive
comparison off Windows, `Get-CmaRelativePath` no longer repeats the base folder,
`cma-startup-diagnostics.ps1` reads the process table through `Get-Process` off
Windows, `Set-CmaAutomationConfig.ps1` matches `java`/`javaw` processes by
name there, and evidence appends take an exclusive lock so concurrent writers no
longer lose lines. Evidence sessions are now scoped per Claude Code conversation
(`CLAUDE_CODE_SESSION_ID`); a session started by the pre-merge scripts is reached
with `CMA_LEGACY_SESSION_ID=<exact session id>`.

## Unreleased (branch `linux`) player safety and incidents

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
- Editions: everything above except `vault.claim_summaries` is also in the 1.18.2, 1.21.1 and 26.x editions on every
  loader, with the same names, arguments and result fields (differences in [`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md)).

## Unreleased (branch `linux`) QA recovery and shutdown

- `state.full`, `screen.inspect` and `observe.status` return a freshly computed
  `screenEpoch` (upstream batch 1), so GUI mutations need no separate `status` read.
- `ui.replace_text` accepts optional `x` and `y` (GUI-scaled, both or neither). The
  visible EditBox under that point is focused before replacement; without them the
  already focused EditBox is still required.
- `screen.respawn` presses the death screen's Respawn button (Spectate in hardcore)
  once it activates after Minecraft's 20-tick delay, then waits until the player is
  alive and no death screen is open (a living player is a success, see player safety above). `state.full`
  recommends it while a `DeathScreen` is open.
- `screen.enter_world` and `screen.join_server` start from a `DisconnectedScreen`
  or Forge `ModMismatchDisconnectedScreen` by returning to the title screen first. `screen.join_server` also opens the server
  list from the title screen through the normal Multiplayer button and fails if the
  first-run multiplayer warning appears instead. `screen.servers` stays read-only.
- `screen.connect address=<host[:port]>` opens a direct connection from the title,
  server list or disconnected screen without a saved entry, for clients launched
  with `--server`. It accepts only `localhost` and loopback or private-network IP
  literals (10/8, 172.16/12, 192.168/16, 127/8, `::1`); public addresses and host
  names are rejected at admission, so it cannot reach production servers.
- `scripts/cma-instance.ps1 stop` sends `client.quit` and waits for process exit.
  When `latest.log` shows `Stopping!` (and `All dimensions are saved` after an
  integrated server stopped) but the process stays alive in native exit handlers,
  it reports a stall. Only with `-ForceAfterShutdownSeconds <n>` does it kill the
  exact instance process, and only `n` seconds after that shutdown evidence. A rerun
  against a client whose current log already shows that shutdown skips `client.quit`.

## 0.18.1-dev block scans and synthetic modifier correction

`world.inspect.blocks` accepts an exact block ID, `#namespace:tag`, `namespace:*`
(such as `ae2:*`), or `*` for non-air. It compiles the selector once; the loaded-only
scan, per-tick budget, radius and nearest-result limits remain unchanged. Other
glob forms receive argument errors. This namespace syntax is specific to block
inspection, not entity/harvest selectors. Invalid Minecraft registry identifiers
at action admission are validation errors rather than internal HTTP failures.

`world.inspect.box` scans an absolute box instead of a sphere around the player:
corners `x1,y1,z1` and `x2,y2,z2` in any order, both inclusive, with the same
selector syntax, loaded-only scan, per-tick budget and `limit`. The box may hold
at most as many positions as a scan at `worldInteraction.maxBlockScanRadius`
(a 65-block cube at the default 32). The result names `min` and `max` instead of
`radius`. Use it for columns and walls, such as the headroom above the player
(`x1=x2`, `z1=z2`, `y1` the feet, `y2` ten blocks up, selector `*`).

Normal synthetic GUI clicks and held-hover captures now supply modifier state to
both `Screen` helpers and `InputConstants.isKeyDown`, scoped to Minecraft's own
window/thread. This fixes the path used by vanilla container slots and AE2 player
slots; no background companion lease or native key is required. Explicit zero
modifier scopes keep host modifiers out of those two paths, while non-modifier
keys and direct native GLFW polling remain outside this override. Scope exit,
exceptions, cancellation and expired hover leases restore polling naturally.

`inventory.click` remains the guarded vanilla menu-packet route, not a custom UI
handler. Its result includes `dispatchRoute=vanilla_menu_packet`,
`verificationRequired=true`, and `customScreenHandlerInvoked=false`. For AE2
custom UI behavior, use observed `ui.click` with the needed modifiers, then verify
carried/inventory/server state. Dispatch success is not transfer/crafting proof.
These fixes have automated regression coverage; live AE2 deployment/acceptance
must be recorded separately.

Minecraft Control development candidate: see [implementation and supported modes](docs/MINECRAFT_CONTROL.md)
and the [design](docs/MINECRAFT_CONTROL_DESIGN.md). The separate companion uses
server-owned leases and opt-in background input. Do not infer installation or live
acceptance from source availability. Desktop control remains a scoped last resort;
neither tool availability nor the design grants instance or desktop authority.

Control routing is **normal CMA first, Minecraft Control only for a demonstrated
gap, Windows control last**. File the original normal-CMA limitation privately
even if the companion succeeds. Keep fallback sessions bounded to that operation,
verify cleanup, and return to normal CMA. Skill 1.5.1 and companion 0.1.1 expose
this rule to agents; MCP registration is opt-in and never launches the game.

## Vault Hunters integration

Optional `vault.*` actions for testing Vault Hunters (`the_vault`); the full
contract, output examples and version notes are in [docs/VAULT.md](docs/VAULT.md).
Vault classes are resolved through a fixed allowlist on first use; there is no
generic reflection and no compile dependency. `vault.status` always succeeds and
reports `available`, a `reason`, `capabilities` and `missingCapabilities`.

- Reads (read-only, client-synced data, work in multiplayer): `vault.status`,
  `vault.state` (level, theme, start, clock and time left, modifiers, objective tree,
  cake, player region and discovered room, live stats; `integrated=true` adds the
  server-resolved room template ID in singleplayer), `vault.cake` (position,
  distance, count/target, pending region, `ready`/`generating`/`complete`/`none`),
  `vault.room.scan` (`regionX`/`regionZ`, `radiusRegions` 0..2, `limit` 1..512,
  `kinds`: chests, spawners, doors, pylons, monoliths, cakes, crates, coins) and
  `vault.modifiers.available` (`filter`, `offset`, `limit`).
- Singleplayer-only read: `vault.template_cache` (`limit` 1..256).
- Singleplayer-only mutations (integrated server; otherwise they fail with "vault
  writes require a singleplayer world; server-side testing is not supported yet"):
  `vault.time.add` (`seconds` ±86400, not 0), `vault.time.set` (`seconds` 0..86400),
  `vault.time.hold` (`enabled`), `vault.modifier.add` (`id`, `stacks` 1..100,
  `display`), `vault.modifier.remove` (`id`, optional `stacks`),
  `vault.objective.complete`, `vault.exit` (`complete`, default true) and
  `vault.teleport` (`target` cake, start, pos with `x`/`y`/`z`, or region with
  `regionX`/`regionZ`).
- Run summaries: `vault.claim_summaries` (`quietTicks` 1..600, default 60, `timeoutTicks`) presses Claim on every
  `VaultEndScreen` until none has shown for `quietTicks`; works on servers too. Vault Hunters opens one summary per
  finished run a few seconds after it ends, a moment apart, and they block input. It finds the button by the VH 3.x
  framework `ButtonElement`, a vanilla widget labelled Claim, or (VH 22 / Remastered 4.x, an immediate-mode canvas
  without widgets) the drawn Claim or Close label read from one rendered frame. On VH 22 the first press on a summary
  whose reveal animation still runs only skips the animation; the press repeats after 40 ticks. The result reports
  `claimed`, `presses` and the `route` (`framework_button`, `widget`, `drawn_label`).
- Entering a vault: `vault.portal.enter` (`build` true, `giveCrystal` true,
  `timeoutTicks` 60..1200, default 300) builds a vault stone frame around the player
  (bottom bar under the feet, two-wide opening to the player's right), gives a default
  crystal when none is carried, looks straight down, uses the crystal on the block
  under the feet and succeeds once the player is in a vault dimension. Singleplayer
  builds on the integrated server; multiplayer needs operator permission (it sends
  `/fill`, `/tp` and `/give` one at a time, each waiting for the server's reply, and
  fails naming the command a server refused), or `build=false` while standing in an
  existing frame's opening. It replaces hand-built frames, aiming and teleports into the portal.
- Forced completion bypasses objective side effects; `vault.exit` skips the reward
  crate; the next cake room cannot be predicted client-side.

## ReplayMod integration

Optional `replay.*` actions for driving ReplayMod (`replaymod`); the contract and the
phased roadmap toward full feature parity are in [docs/REPLAYMOD.md](docs/REPLAYMOD.md).
ReplayMod classes are resolved through a fixed allowlist on first use; there is no
generic reflection and no compile dependency. Replays are addressed by name from
`replay.list`, never by path.

- Reads: `replay.status` (always succeeds; adapter availability, ReplayMod version,
  and for an open replay its name, `durationMs`, `timeMs`, `paused`, `speed`,
  `asyncMode`, `hurrying`, `quickMode`, camera pose and spectated UUID) and
  `replay.list` (`filter`, `offset`, `limit` 1..256; name, size, duration, server
  name and recording date from each replay's metadata).
- Mutations: `replay.open` (`name`, `ignoreModCompat`, `timeoutSeconds`), `replay.play`
  (optional `speed`), `replay.pause`, `replay.speed` (`speed`: 0.1..0.9, then 1.0
  upward in 0.25 steps, the overlay slider steps), `replay.jump` (`timeMs`,
  `retainCamera` true, `timeoutSeconds`; the timeline-click path, including
  backward jumps that restart the replay) and `replay.exit`. Open, jump and exit run
  on Minecraft's task queue outside the action tick and the action waits for them.
- A replay login counts as local for the multiplayer gate: the replay connection
  drops every outbound packet.
- A paused replay stops client ticks. While a replay is active and no client tick
  has run for 250 ms, CMA runs its client-tick work from the render loop at most
  every 50 ms, so actions, reset and `client.quit` keep working.
- A logout while a replay is still active (ReplayMod restarting for a backward jump,
  or closing) does not trigger CMA's logout reset. `ControlService.clientTick` is not
  re-entrant, so an action whose tick runs nested Minecraft ticks cannot re-enter it.
- The replay overlay takes mouse input only after the chat key makes the cursor
  visible: `key.tap key.chat`, then `ui.click`/`ui.gesture` on the overlay screen.
- `replay.camera.get` (read-only) and `replay.camera.set` (`x`, `y`, `z`; optional
  `yaw`, `pitch`, `roll`, kept when omitted) read and move the open replay's free
  camera (Phase 3 of `docs/REPLAYMOD.md`, brought forward for actor QA).
- Cast and skins need the Masuary ReplayMod fork (`ReplayCast`, `SkinLibrary`); other
  builds fail these actions with `this ReplayMod build has no cast and skin support`.
  `replay.skins.list` (read-only) lists the skin library folder (`<name>.png` wide,
  `<name>.slim.png` slim, 64x64 or legacy 64x32) and each skin's model or error. A player whose cast
  skin or profile name matches a skin is drawn with it, in replays and the live world.
  `replay.cast.get` (read-only) returns the open replay's cast and its tab-list players
  (UUID, recorded name); `replay.cast.set` (`uuid`, `name`, optional `skin`, `nameTag`
  true) and `replay.cast.remove` (`uuid`) edit the cast stored as `cast.json` in the
  replay. Skins and name tags apply at once, a new name after a backward `replay.jump`.

## Actors

Optional `actor.*` actions stage scenes with scripted players; the contract is in
[docs/REPLAYMOD.md](docs/REPLAYMOD.md) (Phase 2). Actors are real `ServerPlayer`s on the
integrated server of a singleplayer or LAN world hosted by this client, so every client
and a ReplayMod recording sees them as players. Without an integrated server every
actor action fails with `actors require a singleplayer or LAN world hosted by this
client`. They are bridge mutations (arming and the multiplayer gate apply), except
`actor.list`. Vanilla player data is never saved for an actor; Vault Hunters creates
its per-player saved data for them, so film on a disposable world copy.

- `actor.list` (read-only): name, UUID, dimension, position, rotation, health, game
  mode, vehicle, task (`idle`, `moving`, `arrived`, `stuck`, `stopped`), waypoints left,
  gait, crouching and gaze.
- `actor.spawn` (`name` 3-16 letters, digits or `_`, unique; optional `x`/`y`/`z`,
  `yaw`, `pitch`, default the local player's pose; `gameMode`): the UUID is the
  offline UUID of the name. At most 64 actors.
- `actor.remove` (`name` or `all=true`): logs actors out like a disconnect.
- `actor.move` (`name`, `path` `"x y z; x y z"` up to 64 waypoints, `gait`
  walk/sprint/sneak, `wait`, `timeoutSeconds`): walks with step-up and jumps over
  one-block steps; returns at once unless `wait=true`, which ends on arrival, `stuck`
  (no progress for 100 ticks), `actor.stop` or a newer move (`superseded`).
  `actor.stop` (`name`) ends the current move.
- `actor.look` (`name` plus exactly one of `yaw` with optional `pitch`, `x`/`y`/`z`,
  `uuid`, `clear=true`; `turnDegreesPerTick` default 15): the gaze holds while the actor
  walks (it strafes as needed); `clear` returns it to the travel direction.
- `actor.equip` (`name`, `slot` mainhand/offhand/head/chest/legs/feet, `item` ID or
  `air`, `count`), `actor.swing` (`name`, `hand` main/off), `actor.use` (`name`,
  `hand`, optional block `x`/`y`/`z` and `face`: right click with the held item),
  `actor.attack` (`name`, target `uuid`: one hit plus a swing), `actor.pose` (`name`,
  `sneak`, `ride` UUID or `dismount=true`) and `actor.chat` (`name`, `message` up to
  256 characters, sent as player chat).
- Choreograph scenes as scenarios (`docs/SCENARIOS.md`): moves return immediately, so
  one scenario can start many actors walking at once and a retake is one command.

## Skill 1.4.5 mandatory limitation filing

Encountered CMA workflow failures, missing capabilities, unverifiable required
results and necessary Windows fallbacks require an immediate private report via
`scripts/limitations/Report-CmaWorkflowGap.ps1`, not merely a chat disclosure.
No stable release, skipped updates, failed fallbacks or successful workarounds
excuse filing. Reports remain in shadow `logs/workflow-gaps/<session>/<id>.json`.
Finish requires `-GapReview no_gaps` or `reported` and verifies current-session
records. Since skill 1.5.5 it also requires `-ClientDisposition` (`none`, `closed`,
`kept-open-owner-request` or `kept-open-owner-playing` with `-ClientNote`) and refuses
while a client of an instance the session used is still running. `lingering-after-shutdown` covers a
client whose own `latest.log` shows the full shutdown (`Stopping!`) while its process stays alive (native
exit handlers such as WaterMedia/libvlc); its `-ClientNote` must name every lingering PID for the owner. Public submissions and latest-stable classification remain separate.
See `docs/AGENT_SKILL_AND_UPDATES.md` for the reporting contract.

## Unreleased 0.17.4 held-hover capture

Use `observe.hover_capture` after inspecting the current inventory to capture a
held-Shift tooltip. Supply synchronized `menuId` + `slotIndex`, or observed GUI
`x` + `y`; default `modifiers=1` means Shift regardless of the sneak binding.
The action holds virtual hover/Screen helpers through two complete render frames
and PNG readback, then releases them. Optional `settleFrames` is 2..60 and
`modifiers` is 0..7 (Shift=1, Control=2, Alt=4). Screen/menu/item/size changes,
overlays, cancellation, reset, logout and a ten-second deadline fail safely.
No native OS input is changed. Direct GLFW modifier polling is not emulated.
The result carries `latestImagePath` (absolute path of the PNG, same field name as
`observe.capture`). Inspect the returned private `screenshots` PNG before claiming tooltip contents;
`captured=true` is explicitly not visual verification. See `docs/BRIDGE.md` for
the contract. Require the action in the running schema before use.

## Unreleased 0.17.2 audit hardening

See `docs/NATIVE_BENCHMARK.md` for validity, cold-clone provenance, isolated
measurement, GPU frame alignment, Student-t intervals and explicit baseline
differences. `preparing`/`writing` are nonterminal background-I/O states; incomplete
routes are invalid and cannot be successful baselines. Optional hook absence is
unverified instrumentation, not measured zero cost.

Reset acknowledges HTTP 202 with cleanup pending on the client thread. Plans retain
controller ownership through `CANCELLING`/`CLEANING_UP`; inspect terminal cleanup
evidence before starting conflicting work. Exact recipe IDs never silently fall
back. See `docs/ORCHESTRATION.md` and `docs/BRIDGE.md` for these contracts.

New operational paths below (`controller-runtime/`, `orchestrator-runtime/`,
`prism-runtime/`, `fast-session-runtime/`, `instance-runtime/`) are relative to
`<shadow-workspace>/logs/`, not the source checkout. Agent archives live under
`<shadow-workspace>/artifacts/agent-archives/YYYY-MM-DD/`. Product action audits
now live in `<shadow-workspace>/logs/client-runtime/`; Git hooks and verified external
registration guard them. See `docs/AGENT_SKILL_AND_UPDATES.md` for privacy and stable-release
checks. Repository changes alone do not install a JAR or publish a stable release.

## Unreleased 0.17.3 semantic menu actions

- `screen.open_pause_menu` requires a loaded world and no current screen (or an already-open PauseScreen). It uses normal Minecraft pause logic without keyboard injection and verifies the same PauseScreen on the following client tick.
- `screen.open_mod_config` requires exact `modId` and a Pause, Title or Forge Mods parent screen. It opens only a registered Forge config factory and verifies the exact returned screen. Missing mods, absent factories and screen replacement are explicit failures. It does not overwrite custom screens or invoke arbitrary Java classes.
- Both are authenticated mutations with normal arming/multiplayer gates but no OS-focus requirement. Cancellation restores the previous screen only while the action still owns its new screen. A config screen's normal parent is Forge Mods, which returns to the original parent.
- BuildScape provides a custom `B` pause-menu button, not a registered Forge config factory. Open Pause, observe that button and use CMA's observed click route. A `config_unavailable` response is expected for such integrations.

## Unreleased 0.17.1 runtime additions

- `client.quit` is a standalone authenticated mutation: leave/save the world, return a shutdown-request acknowledgement, then call normal Minecraft shutdown after two seconds. Verify the exact process exits before JAR replacement. It never force-kills; `cma-instance.ps1 stop -ForceAfterShutdownSeconds <n>` is the separate opt-in for verified-shutdown stalls. If the integrated server crashes while stopping and a crash-handler screen (for example NotEnoughCrashes) keeps the client open, CMA requests normal shutdown again every 5 s, at most 3 times, and logs a `cma/shutdown` warning naming the screen. `client.disconnect` remains a standalone leave-world action; neither belongs inside a native plan or scenario.
- `jei.status` reports optional runtime availability. `jei.categories` pages actual JEI categories; `jei.recipes` requires an exact `category` and pages its recipes. Both accept `offset` (0..1000000), `limit` (1..512), optional `item`, `role` (`input`, `output`, `catalyst`), and `includeHidden` (default false). Hidden entries are explicitly labeled; no hidden recipes are unhidden or registered by CMA.
- `jei.filter` sets `text` through JEI's runtime API. `jei.show` opens either a `category` or an `item` focus with `role`. Item focus uses a default item stack; it is not an arbitrary NBT/subtype query. Custom JEI recipes may have no registry ID or vanilla ingredient representation. JEI remains optional and is not bundled.
- `recipe.search` reads only Minecraft RecipeManager and returns `jeiEquivalent: false`. For JEI cache/visibility tests, use the JEI actions and inspect their explicit visibility fields.
- `ui.click`, `ui.key`, `ui.type`, and `ui.scroll` now dispatch Forge screen pre/vanilla/post events, including mod overlay consumers, using GUI-scaled coordinates. This is screen input, not OS keyboard/mouse injection.
- New agent support evidence and archives use the identity-verified external Codex shadow workspace. Existing private product action history is unchanged.

This is the exhaustive operating reference for Codex Minecraft Augment (CMA).
Agents start with the repository-owned `cma-work` skill and load only the handbook
sections relevant to the task; a full read is reserved for an explicit audit.

The source code remains the final authority when this document and an
implementation detail disagree. Any such disagreement is a documentation bug and
must be corrected in the same commit as the implementation.

## Contents

1. [Project identity](#1-project-identity)
2. [Current scope and status](#2-current-scope-and-status)
3. [Safety and authority model](#3-safety-and-authority-model)
4. [Install and first launch](#4-install-and-first-launch)
5. [Mental model: requests, actions, and results](#5-mental-model-requests-actions-and-results)
6. [Complete local command reference](#6-complete-local-command-reference)
7. [Observation contract](#7-observation-contract)
8. [World interaction operating recipes](#8-world-interaction-operating-recipes)
9. [Scenario system](#9-scenario-system)
10. [Diagnostics and output contracts](#10-diagnostics-and-output-contracts)
11. [Configuration reference](#11-configuration-reference)
12. [Architecture for maintainers](#12-architecture-for-maintainers)
13. [Build, test, and release procedure](#13-build-test-and-release-procedure)
14. [Troubleshooting guide](#14-troubleshooting-guide)
15. [Known limitations](#15-known-limitations)
16. [External bridge boundary](#16-external-bridge-boundary)
17. [Handoff checklist for a new agent](#17-handoff-checklist-for-a-new-agent)
18. [Mandatory agent evidence retention](#18-mandatory-agent-evidence-retention)
19. [Agent skill, package updates, and capability gaps](#19-agent-skill-package-updates-and-capability-gaps)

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
| Repository | `E:\Git Repo's\CodexMinecraftAugment` (maintainer's Windows clone; any clone path works on Linux) |
| Complete artifact | `libs/CodexMinecraftAugment-0.18.3-dev.jar` |
| Main command | `/cma` |

CMA is a client-side automation, observation, diagnostics, profiling, and test
orchestration mod. It is intended to let an operator or a future external agent
control the Minecraft client through a narrow, inspectable API instead of fragile
desktop mouse and keyboard automation.

It is not a gameplay content mod, server plugin, anti-cheat bypass, remote desktop,
video streamer, or general-purpose scripting runtime.

## 2. Current scope and status

Version 0.18.2-dev (Forge 1.18.2; the editions under `editions/` implement the 114-action base harness, see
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
  private workflow-gap reports, cross-agent branch sync, and the optional Minecraft Control companion.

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

## 4. Install and first launch

### 4.1 Build requirements

- Windows PowerShell or another shell capable of running the Gradle wrapper.
  Repository scripts on Linux need PowerShell 7 (`pwsh`) and util-linux `setsid`.
- A Java 17 JDK available to Gradle.
- Network access on the first dependency-resolving build.

The Minecraft instance itself may be launched with a newer compatible JVM during
experimentation, but the supported build target and baseline runtime contract are
Java 17.

### 4.2 Build

From the repository root:

```powershell
.\gradlew.bat clean build
```

On Linux use `./gradlew clean build`. The wrapper and `.githooks/*` must stay
executable (`100755`): PowerShell hands a non-executable `gradlew` to the desktop
opener and reports success without building, so `Get-CmaGradleWrapper` rejects it.

The build produces:

```text
build/libs/CodexMinecraftAugment-0.18.2-dev.jar
build/libs/CodexMinecraftAugment-0.18.2-dev-slim.jar
```

Install the first file. The `-slim` file is a development artifact and does not
contain Baritone.

The repository also keeps a canonical complete copy in:

```text
libs/CodexMinecraftAugment-0.18.2-dev.jar
```

After a release-worthy change, copy the newly built complete JAR to `libs/`, verify
its hash against `build/libs/`, and commit source plus artifact together. Do not
leave a custom installed JAR whose source is absent from Git.

### 4.3 Install in Prism Launcher

For an agent-managed installation, first configure the local policy with
`scripts/package/Set-CmaPackagePreference.ps1`, then use the verified package
installer. The onboarding choice is whether compatible JAR updates are installed
automatically or require approval; skill updates remain automatic unless the user
explicitly skips the update check. A running client is never modified.

1. Close the Minecraft client for the target instance.
2. Open the instance's `.minecraft/mods/` directory.
3. Preserve or disable the previous CMA JAR.
4. Copy `CodexMinecraftAugment-0.18.2-dev.jar` into `mods/`.
5. Confirm there is only one active CMA JAR.
6. Confirm there is no separate Baritone JAR. CMA contains Baritone.
7. Launch through Prism so the instance's Java executable and JVM arguments apply.

Do not copy the slim JAR and do not install a second standalone Baritone
distribution. Differently packaged Baritone JARs can expose the same upstream mod
ID before CMA starts.

### 4.4 First-launch verification

After entering a world:

```text
/cma status
/cma message CMA is active
/cma observe capture first_launch
/cma diagnostics snapshot
```

Then verify these files exist relative to the instance `.minecraft` directory:

```text
config/cma/cma-client.toml
config/cma/bridge-token.txt
```

Also resolve the instance's external CMA runtime through
`scripts/cma-runtime-paths.ps1`, then verify `session.json` and the `observations/`
directory exist there. For a package-managed instance, verify its completed-action
audit under `<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`.
CMA keeps both locations outside the source repository and Minecraft game directory
so launch optimizers do not interpret evidence as changing asset configuration.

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

## 6. Complete local command reference

Arguments written in angle brackets are required. Arguments in square brackets are
optional. Quote Brigadier string arguments containing spaces where noted.

### 6.1 Queue and lifecycle

#### `/cma status`

Reports the active request, queue depth, retained result count, and control state.
Use it first when an action appears stuck.

#### `/cma result <request-uuid>`

Retrieves a retained request result by UUID. A missing result usually means the UUID
is wrong or the bounded result history has evicted it.

#### `/cma cancel <request-uuid>`

Cancels the matching queued or active request. Active multi-tick actions receive a
cancellation opportunity and owned input is released.

#### `/cma cancel all`

Cancels all queued and active requests.

#### `/cma reset`

Emergency stop. Cancels requests, releases CMA input, and stops navigation. Use this
instead of trying to manually untangle held keys.

### 6.2 Messages and commands

#### `/cma message <text>`

Displays a client-only chat message. Nothing is sent to the server. Useful for test
markers visible to the operator.

#### `/cma chat <text>`

Sends ordinary chat through the current connection. This is server-visible.

#### `/cma command <command>`

Sends an ordinary command and waits up to 20 client ticks for Minecraft feedback.
Red or known command-error system feedback fails the action. Server feedback or a
successful Forge client-command handler verifies it. No-feedback server dispatches
fail as unacknowledged rather than being reported as executed. Forge merges server
commands into its client dispatcher; CMA treats those as server dispatches, not
client-handled commands. Client-side parse errors fail, and commands over Minecraft's
256-character chat limit are rejected before dispatch instead of being truncated.
Supply the command without relying on CMA to grant permissions. Example:

```text
/cma command time set 12000
```

### 6.3 Camera and direct position control

#### `/cma look <yaw> <pitch>`

Sets the local player's view. Pitch is limited to -90 through 90 degrees. Minecraft
yaw uses its normal coordinate convention.

#### `/cma tp <x> <y> <z> <yaw> <pitch>`

Sends a normal `/tp` command to the server. It requires permission and should not be
confused with local direct movement.

#### `/cma move <x> <y> <z> <speed> <yaw> <pitch>`

Moves the local player directly toward a coordinate at `speed` blocks per second,
then applies the requested view. This is intended for deterministic spectator test
tracks. A multiplayer server can correct the position. Do not use it as a general
survival navigation command; use Baritone or normal-input walking instead.

#### `/cma wait <ticks>`

Keeps the queue occupied for the specified number of client ticks, from 0 through
72,000. This is useful between state changes that need time to settle.

### 6.4 Minecraft key mappings

Key actions address Minecraft key mapping translation keys, not printable
characters. Examples include `key.forward`, `key.jump`, and mod-registered keys.

#### `/cma key press <translation-key>`

Presses and holds a key mapping until released, cancelled, reset, or logout occurs.

#### `/cma key release <translation-key>`

Releases a key mapping previously owned by CMA.

#### `/cma key tap <translation-key> [ticks]`

Presses the mapping for the specified number of ticks. The default is one tick and
the accepted range is 1 through 1,200.

#### `/cma key releaseAll`

Releases every key currently owned by CMA.

### 6.5 Open-screen input

These commands target the currently open Minecraft `Screen`. Coordinates are
GUI-scaled coordinates, not raw framebuffer pixels.

#### `/cma ui click <x> <y> <button>`

Clicks at a GUI position. Button 0 is normally left, 1 right, and 2 middle. Prefer
semantic observed-element clicking when possible because raw coordinates become
stale after resize, GUI-scale changes, or layout changes.

The bridge/scenario form also accepts optional `modifiers`. Use the GLFW bit mask
Shift `1`, Control `2`, Alt `4`, Super `8`, adding values for combinations. The
modifier exists only during that click. `key.press` operates Minecraft key mappings
and cannot make custom GUI code using `Screen.hasShiftDown()` see native Shift.

`key.tap`, `key.press` and `key.release` act on the exact named mapping (a tap
queues one click on that mapping even when another binding shares its key) and,
like a real key press with no screen open, post Forge `InputEvent.KeyInputEvent`
for keyboard-bound mappings, so mods that react to key events instead of polling
the mapping also see the input. The event carries the mapping's Forge key modifier.

Keys that are not mappings, such as F3, are rejected by those actions with
`Unknown key binding`. Use `key.raw` for them: it presses, holds (`ticks`, default 2,
at most 100; 40 under a background lease) and releases a raw keyboard key or mouse
button through Minecraft's own `KeyboardHandler.keyPress` / `MouseHandler.onPress`.
Vanilla hardcoded keys and mods that read raw `KeyInputEvent` / `MouseInputEvent`
then react as to a physical press. `{"key":"F3"}` toggles the debug screen (its
result reports `renderDebug`; with BetterF3 it stays `true` until the close animation ends, so confirm with a screenshot); `{"key":"B","holdKey":"F3"}` sends the F3+B combo with
F3 reported as held; `{"key":"middle"}` clicks the middle mouse button. F11 and F3+C
are refused because they act on the owner's desktop or crash the client.

Mod radial menus that open while a key is held and act on release from the cursor
position (Effortless Building's build-mode menu on Left Alt) need the cursor and the
held key at once: pass `cursorX`/`cursorY` (GUI coordinates, both or neither) and the
render-time cursor (`MouseHandler.xpos`/`ypos`) stays on that point while the key is held
and for one tick after the release; native OS input never moves. The Fabric 1.18.2, 1.21.1
and 26.x editions accept the same arguments; there the point rides the `ui.gesture` pointer
(`xpos`/`ypos`, and on 26.x also `getScaledXPos`/`getScaledYPos`). Read the GUI size from
`screen.inspect` `viewport.guiWidth`/`guiHeight` (open any screen first). Example: EB
"Line" is `{"key":"LEFT_ALT","ticks":20,"cursorX":<w/2 + 47*cos(a)>,"cursorY":<h/2 +
47*sin(a)>}` with `a = (2.5 * 2*PI/12) - PI/2`. A screenshot cannot be taken mid-hold
(actions are serialized); verify the mode by its effect.

Some mods only act on their keybinds while `Minecraft.isWindowActive()` is true (Curios'
"open Curios" key, for example). Under a background lease the game window is usually
not the active OS window, so `key.tap` and `key.raw` succeed but the mod ignores them.
CMA never fakes OS focus. Open the mod's screen another way instead: `ui.click` its
inventory button, or a command the mod provides.

#### `/cma ui scroll <x> <y> <amount>`

Dispatches a scroll event at the GUI position. Positive and negative directions
follow Minecraft's screen event convention.

#### `/cma mouse scroll <vertical> [horizontal]`

Dispatches raw wheel offsets through Minecraft's normal `MouseHandler` path. One
physical wheel notch is normally `1` or `-1`. This applies the client's discrete
scroll and sensitivity settings, fires Forge mouse-scroll hooks, scrolls the open
screen under the current cursor, changes the survival hotbar, or adjusts spectator
controls exactly as normal Minecraft would. Use `ui.scroll` when an explicit GUI
coordinate is required; use `mouse.scroll` to reproduce real wheel input.

#### `/cma ui key <glfw-key-code> <scan-code> <modifiers>`

Dispatches a key event to the current screen. GLFW integer codes are required. This
is lower level and less readable than a key mapping action.

#### `/cma ui type <text>`

Dispatches text characters to the current screen. It is suitable for an already
focused text field. It does not discover or focus a field automatically.

### 6.6 Screenshots and observations

#### `/cma screenshot [name]`

Captures Minecraft's framebuffer using the normal screenshot path. A supplied name
must be a single safe command word. Output is under `screenshots/`.

#### `/cma observe`

Equivalent to an explicit observation capture with a local-command reason.

#### `/cma observe capture [reason]`

Publishes a correlated semantic JSON record and JPEG image. A reason can explain
the test phase, for example `before_shader_reload`.

#### `/cma observe status`

Reports observation service state, latest frame ID, and capture information.

#### `/cma observe click <frame-id> <element-id> [button]`

Clicks the center of a widget previously reported in an observation. CMA rejects
the operation if the frame is not current or the screen/widget fingerprint has
changed. This prevents an agent from clicking an old coordinate after a menu
transition. Button defaults to 0.

The bridge/scenario action `observe.click_current` accepts `elementId` and optional
`button` and `modifiers`. `observe.click` accepts the same optional modifier mask.
They use Shift `1`, Control `2`, Alt `4`, and Super `8`. It re-inspects the live screen and resolves that stable element ID without
requiring the source frame to remain the latest completed observation. Use it when
an unchanged button is being rejected only because a heartbeat capture advanced the
frame. It still rejects missing, hidden, inactive, or semantically different IDs.

The bridge/scenario action `inventory.inspect` returns the current synchronized
menu and all slots without requiring an inventory screenshot. The result includes
screen/menu class, menu type and ID, state ID, selected hotbar slot, carried stack,
inventory fingerprint, and each slot's menu/container index, semantic role,
position, activity, pickup/place state, and item record.

The selected hotbar stack is returned directly as `selectedHotbarStack`. Every
non-empty stack includes complete typed `nbtSnbt` and a recursively structured
`nbt` object. For example, the Temporal Index's internal selection is
`selectedHotbarStack.nbt.TemporalIndexData.SelectedSlot`. NBT is part of the
fingerprint, so changes to internal stack state invalidate stale guarded requests.
Complete NBT can be large; request `inventory.inspect` or `state.full` deliberately
rather than polling it when a compact `agent.context` is sufficient.

The bridge/scenario action `inventory.click` sends a normal Minecraft container
click. Required arguments are `menuId`, `slotIndex`, and `clickType`. Optional
arguments are `button`, `expectedFingerprint`, `expectedItem`, `expectedCount`, and
`expectedCarriedItem`. Guards are checked immediately before the click. The action
fails rather than touching a different menu or stack. Click types are `pickup`,
`quick_move`, `swap`, `clone`, `throw`, `quick_craft`, and `pickup_all`. Server
authority and ordinary menu synchronization remain in force.

### 6.7 Baritone navigation

#### `/cma baritone status`

Reports whether the embedded engine is available and current navigation state.

#### `/cma baritone policy`

Reapplies and reports CMA's configured conservative Baritone policy.

#### `/cma baritone goto <x> <y> <z> [radius]`

Navigates to an integer block coordinate. Radius defaults to 0 and may be 0 through
128. A nonzero radius allows success near the exact goal. Navigation cancels on
logout, death, dimension change, screen interruption, request cancellation, or
timeout.

#### `/cma baritone stop`

Stops active Baritone navigation through CMA's queue.

### 6.8 Checkpoints and world movement

Checkpoints are process-local. They disappear when Minecraft exits and are tied to
their saved dimension.

#### `/cma world checkpoint save <name>`

Saves current dimension, position, yaw, and pitch under a name.

#### `/cma world checkpoint list`

Lists process-local checkpoints.

#### `/cma world checkpoint delete <name>`

Deletes one checkpoint.

#### `/cma world checkpoint clear`

Deletes every checkpoint.

#### `/cma world checkpoint return <name> [radius]`

Returns using normal Baritone navigation and restores saved view on arrival. It
fails if the player is in a different dimension. Radius follows Baritone goal
radius semantics.

#### `/cma world turn <yaw-delta> [pitch-delta]`

Rotates relative to the current view. Pitch delta defaults to zero.

#### `/cma world look <x> <y> <z>`

Looks at an exact world-space point.

#### `/cma world aim block <x> <y> <z>`

Finds a visible point on the block's collision/selection shape and aims at it. This
is more reliable than blindly aiming at a block center for partial blocks.

#### `/cma world aim entity <uuid>`

Aims at a currently loaded entity identified by UUID.

#### `/cma world walk forward <distance>`

Walks the requested number of blocks relative to current yaw using normal movement
input. It detects stalls, excessive deviation, death, dimension changes, screens,
and timeout.

#### `/cma world walk <north|east|south|west> <distance>`

Walks a cardinal distance using normal input. Distance is bounded by the
`worldInteraction.maxWalkDistance` configuration.

### 6.9 World inspection and verified interaction

World scans inspect loaded data only. They do not request chunk loads.

#### `/cma world inspect crosshair`

Reports whether the current crosshair is a miss, block, entity, or unavailable,
including registry IDs and target-specific state when available.

#### `/cma world inspect blocks <registry-id|#block-tag|*> <radius> [limit]`

Scans loaded blocks around the player over multiple ticks. Use `*` for all blocks
or a full ID such as `minecraft:lever`. Prefix a block tag with `#`, for example
`#minecraft:logs`. Radius and result count are bounded by configuration and
per-tick work is budgeted.

#### `/cma world inspect entities <registry-id|*> <radius> [limit]`

Finds loaded entities around the player. Use a full entity registry ID or `*`.

#### `/cma world use block <expected-id> [x y z]`

Uses a block only after a fresh raycast confirms the expected registry ID. If a
coordinate is provided, CMA also confirms the hit position. This is the preferred
safe primitive for operating a lever or button.

#### `/cma world use entity <expected-id> [uuid]`

Uses an entity only after a fresh raycast confirms its registry ID and optional
UUID.

#### `/cma world attack entity <expected-id> [uuid]`

Attacks an entity only after the same fresh expected-target validation. This can
have irreversible gameplay consequences.

### 6.10 Spark client profiles

Spark must already be installed in the client and provide `sparkc`.

#### `/cma profile start`

Sends the configured Spark client start command. The default is:

```text
sparkc profiler start --thread *
```

#### `/cma profile stop`

Sends the configured stop command and waits for Spark's report URL. Default:

```text
sparkc profiler stop
```

#### `/cma profile last`

Reports the latest Spark URL detected by CMA.

#### `/cma profile timed <name> <ticks>`

Writes a diagnostic marker, starts Spark, waits 20 through 144,000 ticks, stops it,
and correlates the resulting URL with the named request.

On Windows, Spark may fall back to its built-in Java sampler because async-profiler
and allocation profiling depend on platform support. Spark is useful for CPU stack
sampling. It does not explain framebuffer corruption, shader output, or GPU-only
cost by itself.

### 6.11 Native CMA benchmarking

These commands use CMA's dormant native benchmark engine. No separate VH Benchmark
mod is required. The engine samples and moves the player only while a run is active.

#### `/cma benchmark status`

Returns native API version, running state, completion sequence, session settings,
last JSON result path, last HTML report path, and any result-write error.

#### `/cma benchmark flight <profile> [runs]`

Runs one or more deterministic flights and waits until the exact result is written.

#### `/cma benchmark compare <profile> [cycles]`

Runs the VRO enabled/disabled ABBA comparison. The local command defaults to one
cycle when the count is omitted; external plans should normally request at least
three cycles.

#### `/cma benchmark compare-exact <profile> [trialsPerCondition]`

Runs a balanced comparison with exactly the requested number of VRO-enabled and
VRO-disabled trials. VRO Compare Mode support is required. For five trials per
condition, the order is `ABBA ABBA BA`; this retains local counterbalancing without
silently doubling the requested sample count.

#### Workload-specific suite commands

`/cma benchmark render-sweep <profile> [runs]`, `warm-streaming`,
`cold-generation`, `boundary-churn`, `create-simulation`, and
`mixed-worst-case` select deterministic routes for visual rendering, warm chunk
streaming, one-shot cloned-world generation, fringe chunk churn, stationary/orbiting
Create workloads, and combined stress respectively. Cold generation requires zero
preloads, one trial, and an explicit world snapshot identity. Warm streaming requires
at least one preload. See `docs/NATIVE_BENCHMARK.md` for workload preparation and
interpretation.

#### `/cma benchmark diagnose <profile>`

Runs CMA's isolated Spark diagnostic mode. Do not compare its FPS directly
with unprofiled runs because sampling overhead is intentional.

#### `/cma benchmark route <profile> <file>`

Runs a JSON route under `.minecraft/config/cma/benchmark-routes` and waits for completion.

#### `/cma benchmark abort`

Aborts active benchmark work, retains completed trials, and restores the player and
any changed VRO state.

Scenarios and external plans also expose `benchmark.configure`, which accepts
optional `speed`, `preloadRuns`, `warmupTicks`, `maxTrialTicks`, `compareCycles`,
`frameCsv`, `forceSpectator`, `reportScreenshots`, `speedLadder`,
`renderDistanceLadder`, `factoryState`, `worldSnapshotId`, `hitchThresholdMs`, and
`maxHitches`. Screenshots are captured only
during unmeasured preload/warmup phases and default on. `benchmark.run` accepts `mode`, `profile`,
optional `count`, `routeFile`, `timeoutTicks`, `disableAfter`, and the deterministic
guard fields documented in the command table. `benchmark.preflight` validates the
same guard without starting a run. Supported modes
are `flight`, `compare`, `compare-exact`, `diagnose`, `route`, `render-sweep`,
`warm-streaming`, `cold-generation`, `boundary-churn`, `create-simulation`, and
`mixed-worst-case`. It waits for a
new completion sequence and returns the exact result path. The native sampler is
always dormant afterward; `disableAfter` remains accepted for plan compatibility.
A run is rejected unless its player,
dimension, game mode, noon time, daylight rule, weather, render distance, VSync,
frame limit, focus, shader/DH isolation, and render heartbeat match the requested
contract. Focus or GUI interruptions discard and restart the affected pass after 40
stable ticks. Other changed conditions or stalled progress abort the run instead of
producing a usable result. CMA writes JSON, summary CSV, optional compressed raw-frame
CPU/GPU CSV, compressed periodic telemetry CSV, bounded JPEGs, and a self-contained HTML report under the external per-instance
runtime's `benchmarks/` directory. The report contains executive cards, deterministic
findings, confidence intervals, frame and combined-load SVG graphs, per-segment and
deep-telemetry tables, a spatial hitch/camera map, embedded screenshots, capability
coverage, environment details, and prior matching-run or within-run comparison deltas. It has no network
dependencies. Prior-run matching requires the same profile, mode, route hash,
condition, benchmark settings, and measured mod/render/JVM environment; changes
within +/-2% remain informational.

### 6.12 Diagnostics

#### `/cma debug`

Captures the lightweight built-in debug snapshot retained by the action layer.

#### `/cma diagnostics snapshot`

Returns a structured point-in-time client diagnostic snapshot.

#### `/cma diagnostics threads`

Captures every JVM thread, state, stack, lock, wait/block counts, and CPU time where
supported.

#### `/cma diagnostics render`

Requests render-stack and OpenGL state. OpenGL reads occur on the render thread only
when requested; CMA avoids per-frame state queries that could perturb performance.

#### `/cma diagnostics marker <message>`

Writes `CMA DIAGNOSTIC MARKER` plus a bounded message to the Minecraft log. Use it
at the exact moment a problem starts or stops so another agent can align telemetry
and logs with the operator's observation.

#### `/cma diagnostics bundle [name]`

Writes a timestamped, checksummed diagnostic directory asynchronously under
the external per-instance CMA runtime under `diagnostics/`. See section 10 for
contents, location rules, and privacy limits.
Generated CMA artifact trees are excluded from config collection so a bundle cannot
copy itself recursively. Files whose paths contain `token`, `password`, `secret`, or
`credential` are also excluded. Spark completion URLs are captured from both chat
and Spark's Log4j output, including clients where Spark bypasses Forge chat events.

### 6.13 Oculus shader control

These actions use an optional reflection adapter so CMA does not hard-depend on
Oculus. They fail with structured data if Oculus is absent, incompatible, or not
initialized.

#### `/cma shader status`

Reports the complete render-stack snapshot, including shader state when available.

#### `/cma shader set <true|false>`

Enables or disables shaders and applies the required reload through supported Oculus
or Iris APIs/configuration.

#### `/cma shader reload`

Reloads the current shader pipeline.

#### `/cma shader select <pack>`

Selects a shader pack and reloads. Quote names containing spaces, for example:

```text
/cma shader select "SolasVH-1.0.zip"
```

Names containing path separators or `..` are rejected.

#### `/cma shader option <option> <value>`

Updates one shader option and reloads. Option names may contain letters, numbers,
underscore, dot, and hyphen. Values are bounded and cannot contain a newline. Quote
values containing spaces.

### 6.14 Distant Horizons control

These actions also use an optional adapter and fail clearly when DH is unavailable.

#### `/cma dh status`

Reports rendering enabled state, configured distance, rendering mode, LOD-only
state, and worker/thread information available through the installed DH API.

#### `/cma dh set <true|false>`

Enables or disables DH rendering through its client API/configuration.

#### `/cma dh rebuild <radius>`

Sends the client-side `/dhrefresh <radius>` command for radius 1 through 64. This
nearby rebuild command exists in the project's custom DH build and is not guaranteed
to exist in a public DH release.

### 6.15 Input tracing and keybind diagnosis

#### `/cma input trace <true|false>`

Enables or disables Forge key-event tracing at both high and low event priority.
Use it to determine whether another handler consumed or cancelled a press.

#### `/cma input bindings <key-code> [scan-code]`

Reports Minecraft key mappings assigned to the supplied GLFW key and optional scan
code.

#### `/cma input conflicts`

Reports keys with multiple active Minecraft key mappings.

#### `/cma input recent [limit]`

Returns recent traced events. Limit defaults at the action layer and is bounded to
1 through 512 for the local command.

### 6.16 Client state control

#### `/cma client fullscreen <true|false>`

Sets fullscreen state and waits for the client/window change to settle.

#### `/cma client resize <width> <height>`

Sets a windowed client size. Width range is 320 through 16,384; height range is 240
through 16,384. Fullscreen/window manager behavior can constrain the result.

#### `/cma client hud <true|false>`

Sets whether the HUD is hidden. The argument is named `hidden`, so `true` hides it.

#### `/cma client renderDistance <chunks>`

Sets vanilla render distance from 2 through 64 chunks.

#### `/cma client reloadResources`

Starts a client resource reload and waits for completion. This can be expensive and
can trigger other mods' resource lifecycle hooks.

### 6.17 Scenarios

#### `/cma scenario list`

Lists safe scenario filenames under `config/cma/scenarios/`.

#### `/cma scenario actions`

Lists every registered scenario action name.

#### `/cma scenario validate <name>`

Parses and validates a scenario without executing it.

#### `/cma scenario run <name>`

Runs a validated scenario as one parent request that serially submits nested CMA
actions. The `.json` extension is optional. Valid names contain only letters,
numbers, dot, underscore, and hyphen.

### 6.18 External bridge lifecycle

The bridge is disabled in configuration by default and always starts disarmed. See
[`docs/BRIDGE.md`](docs/BRIDGE.md) for the complete protocol and CLI contract.

#### `/cma bridge status`

Reports running and armed state, loopback address, token path/fingerprint, queue and
request limits, event sequence range, transfer availability, artifact categories,
multiplayer state/gate, and current action. It never prints the bearer token.

#### `/cma bridge start`

Starts protocol-v1 HTTP on the configured IPv4 loopback port for this process. It
creates `config/cma/bridge-token.txt` when absent and leaves the bridge disarmed. It also
cancels a pending startup bind retry. Type it in the chat screen: it is a client command,
so `LocalPlayer.chat` (as used by some automation mods) sends it to the server instead.

#### `/cma bridge stop`

Disarms, requests cancellation of outstanding bridge actions, closes the listener,
and stops bounded worker threads.

#### `/cma bridge arm`

Locally permits state-changing bridge actions. It fails if the listener is not
running. The bridge must be armed again after start or token rotation. Normal
installs also disarm on logout. An isolated instance with explicit
`autoArmOnStart=true` preserves its arm after safe singleplayer logout so an agent
can continue at the title screen; outstanding actions are still cancelled. When
`allowMultiplayerControl=true` is also set, the arm survives a multiplayer
disconnect too, so a disposable QA client can reconnect after a proxy kick or
server transfer. Without both opt-ins a multiplayer logout disarms.

#### `/cma bridge disarm`

Rejects new state-changing bridge actions and requests cancellation of outstanding
bridge actions. Authenticated read-only queries and emergency reset remain usable.

#### `/cma bridge token rotate`

Generates a new random 256-bit token, invalidates the old token, and restarts a
running listener in the disarmed state. The token is stored only in the token file.

### 6.19 External controller

`scripts/cma-cli.ps1` supports one-shot readiness, health, status, schema, action, result,
event, observation, image, artifact-list, and artifact-download operations. Always
pass the token file path; never put the bearer token itself in a command or log.

For the first check against a named Prism instance, use:

```powershell
.\scripts\cma-bridge-ready.ps1 -InstanceName 'CMA Remastered'
```

This resolves the exact game root, live runtime registry, process ID, current
loopback port, and token file, then calls authenticated `/v1/health` and
`/v1/status`. Every bridge route requires the bearer token and uses `/v1`.
Unauthenticated `http://127.0.0.1:<port>/health` is not a valid CMA test. A result
with `running=true` and `armed=false` means the bridge is healthy but intentionally
refusing mutations; it does not mean CMA is unavailable at the title screen.

For continuous operation, start:

```powershell
.\scripts\cma-controller.ps1 `
  -TokenFile 'C:\path\to\instance\.minecraft\config\cma\bridge-token.txt' `
  -Workspace '.\controller-runtime'
```

The controller creates:

```text
controller-runtime/
  inbox/
  processed/
  failed/
  observations/
  logs/controller-YYYY-MM-DD.jsonl
  state.json
  plans/
    inbox/
    processed/
    failed/
    process-logs/
    runs/<run-id>/
```

An inbox request is a JSON object with `action`, optional `requestId`, optional
`arguments`, and optional `timeoutTicks`. Producers must finish a temporary file and
rename it to `.json`; the controller treats every visible `.json` as complete.
Accepted inputs and responses move to `processed/`. Rejected inputs and structured
errors move to `failed/`.

The controller retains every submitted command and arguments, bridge response,
event, connection failure, state recovery, observation download, and lifecycle
change in daily JSONL. It saves the event cursor atomically in `state.json`, rereads
the token file for every request, and resumes after Minecraft or controller
restarts. Create an empty `controller-runtime/stop` file to request clean shutdown.

By default, an `observation.completed` event downloads the current immutable
observation JSON and JPEG. The controller verifies the JPEG SHA-256 before recording
success.

### 6.20 Native in-client plans

For multi-step work on CMA 0.15 or newer, use the native plan runtime first. It
accepts one complete bounded plan through `POST /v1/plans` and executes all typed
actions on the Minecraft client tick without requiring an external agent to submit,
poll, inspect, and re-plan every ordinary step.

```powershell
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-plan-example.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId

.\scripts\cma-native-plan.ps1 wait -PlanId $planId
.\scripts\cma-native-plan.ps1 events -PlanId $planId `
  -AfterSequence 0 -WaitMillis 25000
.\scripts\cma-native-plan.ps1 cancel -PlanId $planId

# Submit and wait in one process; prints the terminal snapshot with saved variables.
.\scripts\cma-native-plan.ps1 run -PlanPath '.\examples\orchestration\native-plan-example.json' -Compact
```

The returned identifier is `plan.planId`, not `plan.id`. A structurally invalid
plan, unknown action, invalid argument, or unsafe retry policy returns HTTP 400.
Correct the payload instead of retrying it unchanged. HTTP 409 means another plan
owns the controller lease, or a reused `planId` has different content.

Every plan has one UUID, immutable submitted definition, append-only
`events.jsonl`, and terminal `summary.json` under
`<external-runtime>/plans/<plan-uuid>/`. Event records include timestamps and monotonically
increasing per-plan sequence numbers. Normal lifecycle types are `plan.accepted`,
`plan.started`, `step.attempt`, `step.started`, `step.heartbeat`, `step.progress`,
`step.retrying`, `step.succeeded`, `step.failed`, `step.stalled`, cleanup records,
and one terminal `plan.*` event.

A heartbeat proves the client tick and plan state machine are alive. Progress is a
separate semantic fingerprint change. Plan authors may set a step deadline and an
optional no-progress window. A stall cancels the current action, releases CMA-owned
input, stops Baritone for navigation/harvesting work, and applies only the declared
bounded retry. Unresolved stalls and `onFailure:"attention"` end as
`NEEDS_ATTENTION`; they do not loop silently.

Conditions (`when`), local JSON variables, result capture (`save`), typed
`${name}` argument substitution, cleanup, and live-state verification are supported.
Verification predicates cover player life/position, dimension, screen, inventory
counts, crosshair block, variables, and result fields. Mutating retries require
`retry.allowMutating:true`. Only one native plan owns the controller lease, and all
normal bridge arming and multiplayer gates still apply.

Future agents must submit a complete native plan whenever the request can be
expressed with existing actions. Monitor the event cursor in one blocking call.
Perform a broader state or visual inspection only after `NEEDS_ATTENTION`, a
terminal failure, or silence beyond the step deadline plus one heartbeat interval.
Do not return to one-command-at-a-time orchestration for ordinary movement,
benchmark setup, waits, verification, and cleanup.

The exact native schema, monitor bounds, endpoints, example, and legacy runner
comparison are in `docs/ORCHESTRATION.md`.

### 6.20b External process-resumable orchestration

`scripts/cma-plan.ps1` coordinates strict multi-action plans above protocol 1. It
validates every action and argument against the running client's live schema, then
persists an immutable plan copy, SHA-256, step and cleanup cursors, active request,
per-attempt results, observation checkpoints, operator decisions, and terminal
status.

Primary operations are:

```powershell
.\scripts\cma-plan.ps1 validate -PlanPath '.\plan.json'
.\scripts\cma-plan.ps1 start -PlanPath '.\plan.json' -RunId 'test-001'
.\scripts\cma-plan.ps1 status -RunId 'test-001'
.\scripts\cma-plan.ps1 pause -RunId 'test-001'
.\scripts\cma-plan.ps1 continue -RunId 'test-001'
.\scripts\cma-plan.ps1 cancel -RunId 'test-001'
.\scripts\cma-plan.ps1 resume -RunId 'test-001'
.\scripts\cma-plan.ps1 resolve -RunId 'test-001' -Resolution failed
```

Pause applies between actions. Cancel asks CMA to cancel the active request and then
runs cleanup. A missing or evicted read-only request may be resubmitted safely. A
mutating request with an uncertain outcome stops at `WAITING_OPERATOR` unless its
plan explicitly selected `resumePolicy: "resubmit"`. Operator resolutions are
`resubmit`, `succeeded`, and `failed`.

Retries are disabled by default. Read-only retries may be configured normally.
State-changing retries require the explicit `retry.allowMutating: true` field.
Cleanup always continues after individual cleanup failures and is attempted on
success, action failure, cancellation, timeout, and unexpected runner failure.

The standalone workspace defaults to `orchestrator-runtime/runs/<run-id>/`. The
persistent controller also accepts complete plan JSON files under
`controller-runtime/plans/inbox/`, starts the same runner in a hidden child process,
retains stdout/stderr, and resumes nonterminal runs when the controller restarts.

The complete format, retry and resume semantics, file layout, exit codes, and
acceptance procedure are in `docs/ORCHESTRATION.md`. The read-only starting example
is `examples/orchestration/observation-smoke-test.json`.

### 6.21 Fast session and sequence runner

Use `scripts/cma-fast-session.ps1` for interactive work where durable-plan recovery
is unnecessary and startup latency matters. It reuses a bridge that is already
running or launches the named instance through Prism, adaptively waits for CMA,
optionally enters a selected singleplayer test world, and executes 1-512 actions
from one process with 25-150 ms result polling.

Each step is one bridge POST. The bridge allows `requestsPerMinute` POSTs per fixed
60 s window (default 240); on HTTP 429 the script waits for the window to reset and
resubmits the same idempotent request ID (up to 75 s) instead of failing part-way.
For hundreds of bulk commands (summons, setblocks) prefer native plans: one POST runs
many steps, but a plan body must stay under `maxRequestBytes` (64 KiB by default), so
split large builds into plans of about 150 compact steps. `cma-native-plan.ps1` clamps
`-WaitMillis` to the bridge's `maxEventWaitMillis` (default 25000).

When an instance has multiple saves, pass `-WorldName '<exact name>'` or
`-WorldIndex <zero-based index>` instead of relying on sole-world selection. The
launcher trusts the active CMA runtime PID and waits for GLFW to publish the game
window before attempting foreground control, because the bridge can become ready
first. Linux has no native window handle: the live registered process is the
window owner, and focus is confirmed through the runtime registry (section 6.22).

Title-screen entry uses `screen.enter_world`. This action accepts a title
screen containing the localized Singleplayer button, a `DisconnectedScreen` (it
returns to the title screen first) or an existing `SelectWorldScreen`; it selects by exact `name`, current `index`, or requires one
sole world when neither is supplied. `screen.worlds` and `screen.open_world` are
lower-level actions and require `SelectWorldScreen` already to be open.

```powershell
.\scripts\cma-fast-session.ps1 ready `
  -InstanceName 'Buildscape 4 test' `
  -Port 47661

.\scripts\cma-fast-session.ps1 run `
  -InstanceName 'Buildscape 4 test' `
  -Port 47661 `
  -SequencePath '.\examples\orchestration\fast-sequence-example.json'

.\scripts\cma-agent.ps1 state -InstanceName 'Buildscape 4 test'
.\scripts\cma-agent.ps1 chat -InstanceName 'Buildscape 4 test' -AfterSequence 42 -Limit 50
.\scripts\cma-agent.ps1 players -InstanceName 'Buildscape 4 test'
```

The runner preserves every request/result and timing under
`fast-session-runtime/<session-id>/`. It never writes the bridge token into its
logs. It does not bypass arming or multiplayer control policy. See
`docs/FAST_SESSION.md` for the sequence schema, exact options, retained output, and
mock acceptance test.

Version 0.14.0 additionally discovers the port from the selected instance,
captures `input.catalog` before work, selects worlds semantically, foregrounds only
actions whose schema says `focused`, and supports conditions and explicit retries.
Version 0.15 adds exact `-WorldName` and zero-based `-WorldIndex` selection. The
complete workflow and safety rules are in
`docs/AUTONOMOUS_CONTROL.md`.

Every future agent must also follow `docs/AGENT_LIGHTWEIGHT_CONTROL.md`. It defines
the required first state read, independent chat cursor, atomic input batching,
explicit release cleanup, cheapest-correct-read table, and visual-capture
escalation rules for CMA 0.14 and newer.

### 6.22 Prism command interface

Use `scripts/prism-codex.ps1` to list, resolve, inspect, or launch Prism instances
without taking desktop control:

```powershell
.\scripts\prism-codex.ps1 list
.\scripts\prism-codex.ps1 resolve -Instance 'CMA Remastered'
.\scripts\prism-codex.ps1 status -Instance 'CMA Remastered'
.\scripts\prism-codex.ps1 launch -Instance 'CMA Remastered'
```

On Linux, platform differences live in `scripts/cma-platform.ps1`. Prism defaults to
`$XDG_DATA_HOME/PrismLauncher` (or `~/.local/share/PrismLauncher`, then the Flatpak data
directory) and the launcher to `prismlauncher` on `PATH`. Java processes are read with
`Get-Process` command lines instead of CIM. Launch starts Prism through `setsid` with
stdin from `/dev/null` and output in a `prism-runtime` log, so the client neither holds
the caller's pipes open nor stops when the caller's session ends. Focus-requiring
fast-session steps use the runtime registry's `windowFocused`, then KWin scripting
(KDE), `xdotool` or `wmctrl` (X11); otherwise they fail with a request to focus the
window manually. The four-pack benchmark campaign, `Set-PrismJavaProfile.ps1` and
the Minecraft Control companion scripts remain Windows-only and say so immediately.

Resolution is exact and prefers the instance folder ID before the display name.
Ambiguous display names fail closed. Launch uses Prism's official `--launch`
interface and returns immediately by default; Prism continues to select the saved
account, Java executable, memory, environment, pre-launch commands, and JVM
arguments. `launch -OfflineName <name>` passes Prism's `--offline <name>` for local
offline-mode QA players that have no Prism account; it validates the username and is
exclusive with `-Profile`. Every request and response is retained under
`prism-runtime/<UTC-date>/events.jsonl`. See `docs/PRISM_CONTROL.md`.

Game-root discovery supports both `<instance>/.minecraft` and
`<instance>/minecraft`. It prefers the candidate containing a live CMA registry or
normal populated game markers, and uses `.minecraft` only as the fallback when an
empty instance has neither directory.

Use `scripts/cma-instance.ps1` for a retained `status`, `build`, `deploy`, `launch`,
`ready` or `stop` workflow. Deployment refuses running clients, backs up prior CMA jars,
verifies the copied hash, and requires exactly one enabled CMA jar. `stop` sends
`client.quit`, waits up to `-TimeoutSeconds` for exit and reports a stall when the
log shows a completed shutdown but the process lingers; add
`-ForceAfterShutdownSeconds <n>` to kill that exact process `n` seconds after the
shutdown evidence.

## 7. Observation contract

Observations are an external agent's primary way to understand Minecraft
without desktop screen control.

### 7.1 Output files

```text
<external-runtime>/observations/latest.json
<external-runtime>/observations/latest.jpg
<external-runtime>/observations/history/
```

The external runtime is keyed by the normalized game-root SHA-256. Windows defaults
to `%LOCALAPPDATA%/CodexMinecraftAugment/runtime/instances/<hash>`. Linux uses
`$XDG_STATE_HOME/codex-minecraft-augment/instances/<hash>` when available and
otherwise `~/.local/state/codex-minecraft-augment/instances/<hash>`. Set
`CMA_RUNTIME_ROOT` in both the client and repository-tool environments to override
the central root. Use `Get-CmaInstanceRuntimeDirectory` from
`scripts/cma-runtime-paths.ps1`; do not duplicate the hashing algorithm.

`latest.json` is the commit marker and is written after the image. A reader must:

1. Read `latest.json`.
2. Read the image named by its image record.
3. Calculate the image SHA-256.
4. Compare it to `image.sha256` in JSON.
5. Retry if the hash does not match because a new capture replaced the pair.

Never assume two independently read `latest` files belong to the same frame without
performing this check.

Authenticated bridge consumers should prefer
`GET /v1/observations/latest` followed by
`GET /v1/observations/latest/image`. The bridge performs the same frame and hash
correlation and returns frame/hash headers with the JPEG.

### 7.2 What an observation contains

Schema version 4 includes:

- Increasing `frameId`.
- Capture timestamp and reason.
- Image filename, dimensions, and SHA-256.
- Raw and GUI-scaled viewport/window information.
- Current screen class and semantic fingerprint.
- Mouse position.
- Player presence, pose, dimension, and game mode.
- Current crosshair hit, registry ID, position/UUID, and target-specific state.
- Current synchronized inventory/container menu, selected and carried stacks,
  stable NBT-sensitive fingerprint, semantic slot roles, and complete structured
  and SNBT item metadata.
- Visible widgets with text, bounds, active/visible/focused state, value, and stable
  element ID.
- A quantized center-scene SHA-256 used to detect suspicious frozen world imagery.
- Capture and encoding performance metrics.

Element IDs are stable for the same semantic widget arrangement, but are not a
permanent identity across arbitrary screen changes.

### 7.3 When captures happen

Depending on configuration, CMA captures on:

- First observation poll.
- Screen changes.
- Viewport or GUI-scale changes.
- Player, dimension, or game-mode changes.
- Meaningful widget state changes.
- Explicit `/cma observe` requests.
- Completion of actions when post-action capture is enabled.
- Heartbeat intervals.
- Selected hitch/frozen-image diagnostics.

Only one capture runs at a time. Additional reasons are coalesced. Framebuffer
readback occurs on the render thread; JPEG encoding and file writes occur on a
worker so expensive I/O is not performed every render frame.

### 7.4 How an agent should click a button

1. Request `/cma observe capture before_click`.
2. Read a hash-correlated JSON/JPEG pair.
3. Find the intended visible and active widget by text and bounds.
4. Record `frameId` and `elementId`.
5. Submit `/cma observe click <frameId> <elementId> 0`.
6. Wait for the action result.
7. Capture again and verify the expected screen transition.

Do not cache a raw coordinate across frames when semantic widget data exists.
For quick menu transitions where only an unrelated heartbeat advanced the latest
frame, submit `observe.click_current` with the stable element ID. For destructive or
ambiguous UI work, retain the stricter exact-frame procedure above.

### 7.5 Current visual limitations

- CMA provides still JPEG observations, not video.
- It cannot semantically identify arbitrary textures or 3D objects that are not
  represented by a widget or world registry record.
- Image understanding must be supplied by the future external agent.
- Very fast one-frame flicker may not be captured by a low-frequency heartbeat.
- An unchanged center fingerprint is evidence of a possible frozen scene, not proof;
  the player may simply be looking at a static view.
- Slot semantics describe synchronized menus but do not identify draw-only custom
  inventory controls that do not expose ordinary Minecraft slots.

## 8. World interaction operating recipes

### 8.1 Walk, operate a lever, and return

This is the intended safe workflow for a request such as "walk north, turn left,
find a lever, use it, and return."

```text
/cma world checkpoint save start
/cma world walk north 10
/cma world turn -45 0
/cma world walk forward 3
/cma world inspect blocks minecraft:lever 8 32
/cma world aim block <x> <y> <z>
/cma world inspect crosshair
/cma world use block minecraft:lever <x> <y> <z>
/cma world checkpoint return start 1
```

An autonomous agent should inspect each request result, not blindly issue the whole
sequence. In particular it must verify that the block inspection found the intended
lever and the crosshair points to it before use.

### 8.2 Diagnose a missing keybind

1. Enable tracing: `/cma input trace true`.
2. Press the failing key manually.
3. Run `/cma input recent 64`.
4. Query mappings with `/cma input bindings <glfw-code> <scan-code>`.
5. Run `/cma input conflicts`.
6. Add `/cma diagnostics marker key_test_complete`.
7. Disable tracing when finished to reduce noise.

This can show registered conflicts and Forge event cancellation. It cannot always
identify a mod that polls raw GLFW state outside Forge events.

### 8.3 Capture a rendering failure

```text
/cma diagnostics marker before_failure
/cma observe capture before_failure
...perform the smallest action that triggers the fault...
/cma diagnostics marker failure_visible
/cma observe capture failure_visible
/cma diagnostics render
/cma diagnostics threads
/cma diagnostics bundle rendering_failure
```

If CPU sampling is relevant, bracket the reproduction with a timed Spark profile.
For a framebuffer or shader corruption bug, the image, render state, configuration,
and log markers are usually more useful than Spark alone.

### 8.4 Test shader and DH lifecycle transitions

A robust lifecycle test should cover:

1. Capture baseline with shader and DH status.
2. Disable DH, wait for stable frames, capture, and assert state.
3. Re-enable DH, wait, capture, and assert state.
4. Disable shaders, wait, capture, and assert state.
5. Re-enable shaders, wait, capture, and assert state.
6. Reload shaders.
7. Resize the window while windowed.
8. Change dimension and return if the test world permits it.
9. Capture a diagnostic bundle on the first visual failure.
10. Restore initial shader, DH, window, HUD, camera, and render-distance state.

Use a JSON scenario for repeatability. Do not assume that a successful API toggle
proves the rendered image is correct; inspect observations too.

### 8.5 Start and execute freeform work quickly

Run `cma-fast-session.ps1 ready` once and leave the test client open. For freeform
work, call `cma-agent.ps1 state` once, retain `data.chat.nextSequence`, then use
`cma-agent.ps1 do` for semantic actions and the `chat` or `players` shortcuts for
narrow refreshes. Use `context` only when the smaller player/crosshair/item-total
snapshot is sufficient. Each call submits and long-polls to completion without model-managed
100 ms result polling. Convert known static groups into one fast-sequence JSON
document. Pause only when new semantic state is actually required.

For gathering/crafting work, request `inventory.inspect` before opening or changing
a menu, then use guarded `inventory.click` actions. Do not infer slots from a JPEG.
For world discovery, scan blocks at radius 8, then 16, and only then 32. The radius
32 cube contains 274,625 candidate positions and is an expensive fallback.

Use a new sequence after each decision boundary. This preserves deterministic
request/result logs while keeping ordinary action groups smooth and close to the
client's tick rate.

Use `input.apply` when held keys, absolute view, and hotbar selection are one
logical state transition. Read exact translation keys from `input.catalog`, set
`releaseUnspecified:true` when replacing complete movement state, and put
`key.release_all` or an empty releasing `input.apply` in cleanup. Do not blindly
retry mutating input after an uncertain timeout. Full examples, chat cursor rules,
response interpretation, and screenshot-escalation rules are in
`docs/AGENT_LIGHTWEIGHT_CONTROL.md`.

Do not open or navigate Prism with desktop automation. Use `prism-codex.ps1` to
resolve and launch the instance, then let `cma-fast-session.ps1` wait for the CMA
bridge. This removes cold visual discovery and retains the exact launch request.

## 9. Scenario system

Scenarios are strict local JSON test programs. They are intentionally declarative
and expose a fixed action catalog rather than arbitrary Java reflection, shell
commands, or filesystem access.

### 9.1 File location and limits

```text
config/cma/scenarios/<name>.json
```

- Filename characters: letters, numbers, dot, underscore, and hyphen.
- Maximum file size: 1 MiB.
- Maximum combined normal and cleanup steps: 512.
- Schema version: 1.
- Unknown actions, malformed arguments, or invalid bounds fail validation.

### 9.2 Complete scenario shape

```json
{
  "schemaVersion": 1,
  "name": "shader-dh-lifecycle",
  "stopOnFailure": true,
  "restoreState": true,
  "steps": [
    {
      "label": "Capture baseline",
      "action": "observe.capture",
      "args": { "reason": "baseline" },
      "continueOnFailure": false
    }
  ],
  "cleanup": [
    {
      "label": "Release keys",
      "action": "key.release_all",
      "args": {}
    }
  ]
}
```

`label` is for readable reports. `action` must match the catalog exactly. `args` is
an object. `continueOnFailure` overrides the scenario's stop behavior for that
step.

### 9.3 Execution semantics

- The whole scenario is one parent queue request.
- It submits one nested action at a time and waits for its result.
- Normal steps run in order.
- With `stopOnFailure: true`, the first non-overridden failure aborts later normal
  steps.
- Cleanup steps are attempted even after normal failure.
- Cleanup continues through its own failures so one cleanup error does not suppress
  the rest.
- Cancellation attempts immediate cleanup, cancels multi-tick cleanup that cannot
  complete, restores captured state, and releases CMA input.
- The final result records every step, failures, aborted state, and restore errors.

### 9.4 Automatic state restoration

When `restoreState` is true, CMA captures and attempts to restore:

- Shader enabled state.
- Distant Horizons rendering enabled state.
- Camera yaw and pitch.
- Fullscreen state.
- Window size when applicable.
- HUD hidden state.
- Vanilla render distance.
- CMA-owned input release.

It does not implicitly restore server-owned time, weather, dimension, inventory,
health, blocks, entities, or player position. Add explicit cleanup for those when a
test has permission and a safe method.

### 9.5 Complete scenario action catalog

The following names and argument keys are exact.

| Action | Arguments | Purpose |
| --- | --- | --- |
| `message` | `text` | Client-only message. |
| `chat` | `text` | Send server-visible chat. |
| `command` | `command`, optional `feedbackTicks`, `allowUnverified` | Send a command, reject error feedback, and require acknowledgement by default; feedback wait defaults to 20 ticks and unverified dispatch defaults to false. |
| `look` | `yaw`, `pitch` | Set absolute camera view. |
| `teleport` | `x`, `y`, `z`, `yaw`, `pitch` | Send permission-controlled teleport command. |
| `teleport.safe` | `x`, `y`, `z`, `yaw`, `pitch`; optional `dimension`, `safety` (auto/fly/slow_falling/none), `settleTicks`, `timeoutTicks` | Teleport without falling: flight (creative/spectator) or Slow Falling first, then wait for arrival and report the floor below, warnings, damage, death and incidents. Present in every edition; `auto` flies only in creative or spectator and, on NeoForge editions, only when NeoForge's `Player.mayFly()` (creative-flight attribute) also allows it. |
| `move` | `x`, `y`, `z`, `yaw`, `pitch`, `blocksPerSecond` | Direct local spectator-style movement; stops with `reason` dimension_changed, died, left_world, stalled or timed_out. The editions also stop with `screen_opened` when a screen opens, and with `left_world` when the player or world object is replaced. |
| `agent.context` | none | Compact player, screen, inventory, crosshair, and next-action planning context. |
| `state.chat` | optional `afterSequence`, `limit` | Read up to 100 retained chat messages after a sequence cursor (1024 retained). Besides network chat (`CHAT`, `SYSTEM`, `GAME_INFO`) it records text shown without a network message: client-side command output and mod messages added straight to chat (`CLIENT`, also returned as `feedback` for `client_handled` commands) and action-bar overlay text (`ACTION_BAR`). `CLIENT` and `ACTION_BAR` never count as server acknowledgement. |
| `state.players` | none | Read current tab-list names, UUIDs, display names, game modes, latency, and local-player marker. |
| `state.full` | optional `afterSequence`, `chatLimit`, `compact` | Read compact agent context, synchronized inventory, chat, player list, and controlled keys without framebuffer capture. `compact=true` uses the compact inventory form (recommended). |
| `wait` | `ticks` | Wait client ticks. |
| `screenshot` | optional `name` | Save framebuffer screenshot. |
| `client.fullscreen` | `enabled` | Set fullscreen state. |
| `client.resize` | `width`, `height` | Resize windowed client. |
| `client.hud` | `hidden` | Hide/show HUD. |
| `client.render_distance` | `chunks` | Set vanilla render distance. |
| `client.gui_scale` | `scale` (0 = Auto) | Set and persist the GUI scale and resize the GUI at once (vanilla `Options.guiScale` plus the GUI resize the GUI Scale button does), also when Sodium/Embeddium replaces Video Settings, so no restart is needed. A scale above the largest one the framebuffer allows (`Window.calculateScale`) fails with that maximum; read the effective scale before and after from `screen.inspect` `viewport.guiScale`. Result: `before`, `scale`, `maxScale`, `viewport` (`framebufferWidth`, `framebufferHeight`, `guiWidth`, `guiHeight`, `guiScale`). All editions. |
| `client.video_settings` | `vsync`, `frameLimit` | Set and persist VSync and the 1.18.2 frame limiter; 260 is unlimited. |
| `client.reload_resources` | none | Reload client resources. |
| `client.disconnect` | none | Save and leave the loaded world, then wait for the title screen. |
| `client.quit` | none | Standalone: save and disconnect, acknowledge, then call normal Minecraft shutdown after two seconds. Verify process exit separately (`cma-instance.ps1 quit`); never inside a plan. See the 0.17.1 runtime additions at the top of this handbook. |
| `key.press` | `key` | Hold translation-key mapping; like a physical press it also clicks the mapping once (`consumeClick()` readers react). |
| `key.release` | `key` | Release mapping. |
| `key.tap` | `key`, optional `ticks` | Tap mapping; default one tick. |
| `key.raw` | `key`, optional `holdKey`, `ticks`, `modifiers`, `cursorX`+`cursorY` | Raw keyboard key or mouse button through KeyboardHandler/MouseHandler (F3, F3 combos, mouse-bound mod keys); with a cursor point the render-time cursor stays there during the hold (mod radial menus). |
| `key.release_all` | none | Release all CMA-owned input. |
| `window.pointer` | `x`, `y` (GLFW window coordinates, top-left origin) | Move a virtual pointer through the game window's installed GLFW cursor callback. Starts window input: while it is active, compat mixins answer the GLFW polls of known in-game Dear ImGui backends (currently Axiom's `CustomImGuiImplGlfw`, `EditorUI`, `Keybind` and `InputHelper`: cursor, buttons, keys, focus; Axiom's in-game keybinds such as Ctrl+R rotate-placement therefore see `window.key` too, but the GLFW polls inside the `Tool`/`BuilderTool` interfaces do not) from the virtual state. End with `window.release`; `key.release_all` and resets also release it. |
| `window.button` | `action` (`press`/`release`), optional `button` (0-7), `modifiers` | Press or release a virtual mouse button through the window callback after `window.pointer`; combine with `window.pointer` moves for drags. |
| `window.click` | `x`, `y`, optional `button`, `modifiers`, `ticks` (1-40, default 2) | Move the virtual pointer, press, hold for `ticks`, release. Reaches ImGui widgets and, when nothing captures the mouse, Minecraft's own mouse handler (attacks, uses). |
| `window.scroll` | `x`, `y`, optional `horizontal`, `vertical` | Move the virtual pointer and scroll through the window scroll callback. |
| `window.key` | `keyCode` (GLFW 32-348), optional `scanCode`, `action` (`tap`/`press`/`release`), `modifiers`, `ticks` | Key event through the window key callback (ImGui shortcuts such as Ctrl+Z, and Minecraft key handling). Use `ui.key` for Minecraft Screens and `key.tap` for key mappings: when several mods bind the same key, Forge's `KeyMapping.click` counts the press only for the first active mapping, so a raw key can miss the mapping you want. |
| `window.type` | `text` (at most 4096 characters) | Character events through the window's char-mods callback and, as GLFW does for characters typed without Ctrl/Alt, its plain char callback (ImGui text fields; Axiom 6 reads the plain one). |
| `window.release` | none | Release every virtual window button and key and return GLFW polling to the OS. |
| `input.apply` | optional `keys`, `yaw`, `pitch`, `hotbarSlot`, `releaseUnspecified` | Atomically apply key states, absolute view, and zero-based hotbar selection after validating every key. Only holds key states: single-press bindings that vanilla reads with `consumeClick` (`key.inventory`, `key.drop`, `key.swapOffhand`, `key.chat`, hotbar keys, `key.use` to start using) never see a click, so use `key.tap` or `key.raw` for them. |
| `mouse.scroll` | `vertical`, optional `horizontal` | Dispatch normal Minecraft mouse-wheel input using raw offsets; one notch is normally 1 or -1. |
| `ui.click` | `x`, `y`, optional `button`, `modifiers` | Raw GUI-scaled click; button defaults to 0 and modifiers use Shift=1, Control=2, Alt=4, Super=8. On vanilla 1.18.2 cycle buttons Shift cycles backwards and Alt selects the alternate value list, so Create World's `Debug Mode` world type needs `modifiers=4`, not 1. |
| `ui.scroll` | `x`, `y`, `amount`, optional `modifiers` | Raw screen scroll; `modifiers` uses the same mask as `ui.click` (Shift=1, Control=2, Alt=4, Super=8) and is held for the duration of the dispatch, so Shift/Ctrl-scroll handlers see the key down. The 26.1 edition's `ui.scroll` has no modifiers argument. |
| `ui.key` | `keyCode`, optional `scanCode`, optional `modifiers` | Raw screen key event; optional values default to 0. |
| `ui.type` | `text` | Type into focused screen field. |
| `input.pulse` | `keys`, optional `ticks=1` | Hold 1..16 logical bindings for at most 40 ticks/two seconds; release on completion/cancel. Holds only, like `input.apply`: it does not open the inventory; use `key.tap` (or `key.raw` with `key.keyboard.e`) for single-press bindings. |
| `ui.gesture` | `kind`, `points`, `screenEpoch`, optional `ticks`, `button`, `modifiers` | Bounded hover/click/double_click/drag with GUI coordinates and fresh target validation. |
| `clipboard.set` | `text` (at most 32767 characters) | Put text on the private in-game clipboard and switch the game to it until the bridge disarms (always on while CMA owns input): a mod screen's Paste button reads it and its Copy button writes into it; Ctrl+V/C/X key shortcuts stay refused in background mode; the host clipboard is never read or written. Disarming clears it. Needs an armed bridge. |
| `clipboard.get` | none | Read the private in-game clipboard, for example what a mod's Copy button wrote after `clipboard.set` (send any text first so the copy stays off the host clipboard) or while CMA owned input; `active` says whether the game currently uses it (read-only). |
| `ui.replace_text` | `text`, `screenEpoch`, optional `x` and `y` | Replace the focused (or the one at `x`,`y`) editable vanilla EditBox without using the host clipboard; verify actual text. |
| `observe.capture` | optional `reason`, `source` (`world` default, or `window`) | Publish JSON/JPEG observation. `world` reads Minecraft's main render target. `window` reads the composited window back buffer just before the buffer swap, so overlays drawn outside the main target (for example the Axiom editor's Dear ImGui UI, which also shrinks the main target to its viewport) are included; it needs a visible, unobscured window because covered pixels of the default framebuffer are undefined. The action completes on the frame captured for this request from this source (automatic action/hitch captures can land in between and overwrite `latest.jpg`); read `data.frameId`, `data.source` and `data.imagePath` (that frame's history image) instead of `latest.*`. |
| `observe.click` | `frameId`, `elementId`, optional `button`, `modifiers` | Stale-safe semantic widget click with optional scoped modifier mask. |
| `observe.click_text` | `text`, optional `button` | Click the first visible, active widget whose text matches (case ignored); no coordinates. |
| `observe.click_current` | `elementId`, optional `button`, `modifiers` | Resolve and click a stable ID on the live screen without an exact-frame dependency. |
| `observe.status` | none | Observation state. |
| `screen.inspect` | optional `actionableOnly`, `includeText`, `frames` (1-5), `overlays` | Semantic widget tree of the open screen (IDs, text, bounds, state, values) in one call, without a framebuffer capture. `includeText=true` also returns `text`: every string (`font`), item icon (`item`, registry ID and count) and tooltip line (`tooltip`) drawn during the next rendered frame(s), with GUI positions, so labels, tabs and panels that mod screens draw without widgets are readable. Overlays (JEI's ingredient list and bookmarks, and anything other mods draw after the screen) are excluded unless `overlays=true`; `overlayEntriesOmitted` counts what was left out. `textCapture` is `complete`, `truncated` (500 entries), `no_font_calls` (a mod replaced the font renderer) or `no_frame` (nothing rendered, for example a minimized window). Use `observe.capture` whenever appearance itself is under test. Bounds are GUI coordinates even on screens that scale or translate their own canvas; such widgets also report `canvasX`/`canvasY`/`canvasWidth`/`canvasHeight`/`canvasScale`. Masked or secret text fields report `value` as `<redacted>`. |
| `observe.heartbeat` | optional `intervalTicks` (0-72000) | Turn periodic heartbeat captures on for this session (100 = every 5 s), off (0), or back to the config (omit). **Enable it yourself, without being asked, for visual/render testing**: rendering mods (Distant Horizons, VRO, Embeddium, shaders), suspected flicker or corruption, frozen-frame hunting, or watching a scene change over time. Turn it off when that test ends. Cleared on logout. |
| `observe.sounds` | optional `mode` (`start`, `read` default, `stop`), `since` (client tick), `contains` (id substring) | Sound-event recorder for automated behaviour tests. `start` clears a 2000-entry ring buffer and records every sound the client plays (client-side, server-sent, positioned block/entity sounds and UI sounds, hooked at `SoundEngine.play`); `read` returns `data.sounds`, oldest first, each `{id, category, x, y, z, volume, pitch, tick, gameTime}` plus `recording`, `buffered`, `dropped`, `tick`; `stop` ends recording and keeps the buffer. `tick` is the client tick counter, `gameTime` the level's game time (-1 without a level). Present in every edition. |
| `observe.particles` | optional `type` (id, `*` default), `centerX`/`centerY`/`centerZ` (all three or none) with `radius`, `limit` (0-1000, default 64) | Read-only census of the live client particles. `data.count` (matches), `data.engineTotal`, `data.byType` (type id to count), `data.bbox` (`min`/`max` x,y,z, null when empty), `data.colors` (top 8 `{r,g,b,hex,count}`, 0-255) and `data.particles` (`type,x,y,z,r,g,b,age`, capped by `limit`, `truncated` flag). A mixin on the particle creation path remembers each particle's type; particles added without one (firework sparks) report `unknown:<class>`. Runs on the render thread. Present in every edition. See `docs/OBSERVATIONS.md`. |
| `inventory.tooltip` | exactly one of `slot` (player inventory slot, 0-8 hotbar), `menuSlot` (open container menu slot), `held` (true: main hand) or `item` (id plus optional NBT on 1.18.2 or components on 1.21+, built client-side); optional `advanced`, `modifiers` (GLFW mask, Shift=1: reads Shift-gated lines) | The tooltip lines the game would show for that stack, without hovering: `data.item`, `data.lines[*]` (plain text) and `data.linesRaw[*]` (component JSON strings). Uses `ItemStack.getTooltipLines` with the normal or advanced flag. See `docs/OBSERVATIONS.md`. |
| `inventory.inspect` | optional `compact` | Read synchronized menu, selected/carried stacks, slots, roles, complete structured/SNBT item data, and NBT-sensitive fingerprint. `compact=true` (recommended for agents) returns only non-empty slots with SNBT, empty-slot counts by role, and no class names or GUI coordinates; `menuId`, slot indexes and `fingerprint` still support guarded clicks. |
| `inventory.select` | `item`, optional `preferredHotbarSlot` | Select an item by registry ID and safely swap it into the hotbar when needed. |
| `inventory.click` | `menuId`, `slotIndex`, `clickType`, optional `button`, `expectedFingerprint`, `expectedItem`, `expectedCount`, `expectedCarriedItem` | Guarded server-authoritative menu click. |
| `profile.start` | none | Start configured Spark client profile. |
| `profile.stop` | none | Stop profile and await URL. |
| `profile.report` | none | Return the latest Spark `viewerUrl`, `rawDataUrl`, key, and capture time when available. |
| `profile.timed` | optional `name`, `durationTicks` | Named timed Spark profile returning `viewerUrl`, `rawDataUrl`, duration, and capture time. |
| `diagnostics.snapshot` | none | Point-in-time diagnostic state. |
| `diagnostics.bundle` | optional `name` | Write complete bounded bundle. |
| `diagnostics.marker` | `message` | Add timestamped log marker. |
| `diagnostics.threads` | none | Thread dump. |
| `render.status` | none | Render stack and OpenGL state. |
| `shader.set` | `enabled` | Toggle shaders. |
| `shader.reload` | none | Reload shader pipeline. |
| `shader.select` | `pack` | Select safe pack filename. |
| `shader.option` | `option`, `value` | Set one bounded shader option and reload. |
| `dh.set` | `enabled` | Toggle DH rendering. |
| `dh.rebuild` | `radius` | Invoke custom nearby DH rebuild. |
| `input.trace` | `enabled` | Toggle Forge key tracing. |
| `input.bindings` | `key`, optional `scanCode` | Find mappings for GLFW key. |
| `input.recent` | optional `limit` | Read recent traced input. |
| `input.conflicts` | none | List mapping conflicts. |
| `input.catalog` | none | List every live key mapping, modifier, context, state, default, and conflict for this instance. |
| `screen.close` | none | Close the current screen and verify world control returns. |
| `screen.open_pause_menu` | none | Open the vanilla pause menu from gameplay and verify it on the next tick; no simulated Escape. |
| `screen.open_mod_config` | `modId` | Open a registered config screen (Forge factory; Fabric through Mod Menu when installed) from Pause, Title or Mods and verify the exact resulting screen; `config_unavailable` when the mod registers none. |
| `observe.hover_capture` | `menuId` + `slotIndex`, or `x` + `y`; optional `modifiers` (0-7, Shift=1), `settleFrames` (2-60, default 2), `includeText` (default false) | Hold a virtual hover and Screen modifiers through rendered frames, then capture a private PNG (ten-second deadline). `includeText` also returns the text, item icons and tooltip lines drawn during the hover. Inspect the pixels before claiming tooltip content. |
| `screen.creative_tab` | `tab`, optional `limit` (default 256) | Select a creative inventory tab while the creative inventory is open (open it with `key.raw` `key.keyboard.e`). `tab` is a registry id such as `minecraft:building_blocks` or `buildscape:buildscape_tab`; Forge 1.18.2 tabs have no registry id, so `namespace:key` matches the tab's language key and `minecraft:` selects vanilla tabs. Returns `data.tab`, `data.title`, `data.page`, `data.itemCount`, `data.truncated` and `data.items[*]` (`id`, `name`, `count`). See `docs/OBSERVATIONS.md`. |
| `screen.respawn` | optional `waitForDeathTicks` | On the death screen, press Respawn (Spectate in hardcore) once active and verify the player is alive; a living player is a success (`alreadyAlive`). |
| `screen.worlds` | none | List semantic singleplayer world entries. |
| `screen.open_world` | optional exact `folderId` (use alone), `name` or `index`; optional `confirmExperimental` (default true) | Open one exact world. `screen.worlds`, `screen.open_world` and `screen.enter_world` open the vanilla world list themselves when no world is loaded and the screen is not a `SelectWorldScreen` (for example a modded title screen). `confirmExperimental` (default true): when the opened world has an experimental lifecycle (mod worldgen), vanilla and Forge show a load warning (title `selectWorld.backupQuestion.experimental`); after requesting the load, CMA waits up to about 2 s for exactly that screen and presses "I know what I'm doing!" (Forge 1.18.2: Proceed), loading without a backup, and the result reports `experimentalConfirmed`. `false` leaves the warning open (`experimentalDialogOpen` true). Other confirm or backup screens are never answered. |
| `screen.create_world` | `name`; optional `gameMode` (survival/creative/adventure/spectator, default creative), `cheats` (default true), `worldType` (default/flat/large_biomes/amplified/debug, default flat), `seed`, `generateStructures` (default false for flat/debug, else true) | Present in every edition (the 26.x edition accepts `gameMode` survival or creative only, the 1.21.1 edition also hardcore, the 1.18.2 edition also adventure and hardcore). Singleplayer, only while no world is loaded. Creates the world through the vanilla `Minecraft#createLevel` path with a unique save folder (`FileUtil.findAvailableName`). Like `screen.enter_world`, it completes once the creation is requested, because loading a level resets the controller; follow it with `wait.world`. Returns `name`, `folderId`, `worldType`, `gameMode`, `cheats`, `generateStructures`, `seed`, `nextStep`. The 1.21.1 and 26.x editions go through the real Create World screen instead; their `confirmExperimental` argument (default true) presses Yes on the experimental-settings warning (`selectWorld.warning.experimental.title`) that mod worldgen can raise, and the result adds `experimentalConfirmed`. The Forge 1.18.2 line and the 1.18.2 edition call `createLevel` directly and never show it. |
| `screen.enter_world` | optional exact `folderId` (use alone), `name` or `index`; optional `confirmExperimental` (default true) | From a title, disconnected or world-list screen, open an exact world; with no selector, require one sole world. Answers the experimental load warning exactly like `screen.open_world` and reports `experimentalConfirmed`. |
| `screen.servers` | none | List semantic saved/LAN server entries. |
| `screen.join_server` | optional exact `name`, `address`, or `index` | Join one exact server; opens the server list from the title or disconnected screen first. |
| `screen.connect` | `address`; optional `waitForWorld`, `timeoutTicks` | Direct connection to `localhost` or a loopback/private IP literal from the title, server list or disconnected screen; public addresses and host names are rejected. With `waitForWorld` it finishes when the world is loaded and fails at once with the disconnect reason. |
| `task.begin` | optional `name` (default `unnamed`), `expectedGameMode`, `expectedDimension` (empty means any), `requireAlive` (true), `requireNoScreen` (true), `requireSurvivalDrops` (false; rejects creative for item-producing work), `minimumHealth`, `minimumFood`, `maximumDistanceFromStart` (0 disables), `requiredItems` (object, registry ID to starting count), `completionItems` (object, final counts), `completionDeltas` (object, required positive item deltas) | Validate and begin bounded work. |
| `task.status` | none | Read task baseline and progress. |
| `task.complete` | none | Verify completion and close the task. |
| `task.abort` | optional `reason` | Abort and record the reason. |
| `recipe.search` | `query`, optional `limit` | Search all loaded recipe outputs by ID/name. |
| `recipe.plan` | `item`, optional `count`, `recipeId` | Resolve ingredients and inventory availability. |
| `recipe.craft` | `item`, optional `count`, `recipeId` | Craft through the open synchronized recipe-book menu. |
| `defense.start` | optional `radius` (1-32, default 8), `attack` (true), `useShield` (true), `attackReach` (1-6, 3), `attackCooldownTicks` (1-200, 12), `abilityHealthThreshold` (0-40, 8), `abilityCooldownTicks` (1-72000, 200), `abilityKeys` (array of translation keys triggered at low health) | Explicitly arm survival defense. |
| `defense.status` | none | Read current threat and defense state. |
| `defense.panic` | none | Trigger configured emergency bindings and shield. |
| `defense.stop` | optional `reason` | Disarm and release defense input. |
| `baritone.goto` | integer `x`, `y`, `z`, optional `radius`, `maximumFallbackRadius` | Conservative navigation with a reported bounded near-goal fallback. |
| `baritone.stop` | none | Stop navigation. |
| `baritone.policy` | none | Reapply/report policy. |
| `benchmark.status` | none | Read native CMA benchmark structured status. Runs alongside an active `benchmark.run` instead of queueing behind it. |
| `benchmark.configure` | optional `speed`, `preloadRuns`, `warmupTicks`, `maxTrialTicks`, `compareCycles`, `frameCsv`, `forceSpectator`, `reportScreenshots`, `speedLadder`, `renderDistanceLadder`, `factoryState`, `worldSnapshotId`, `hitchThresholdMs`, `maxHitches` | Configure the current benchmark session, load ladder, reproducibility labels, hitch capture, and unmeasured report screenshots. |
| `benchmark.preflight` | optional guard fields `expectedDimension`, `expectedRenderDistance` (0-64), `expectedTimeOfDay` (-1..23999), `timeTolerance` (0-1200), `requireDaylightCycleOff`, `requireClearWeather`, `requireVsyncOff`, `minimumFrameLimit` (0-1000), `requireFocused`, `requireSpectator`, `requireShadersDisabled`, `requireDistantHorizonsDisabled`, `focusGraceTicks` (0-200), `maximumStallTicks` (200-72000); `benchmark.run` takes the same fields | Validate benchmark conditions without starting measurement. Defaults require overworld spectator mode, noon +/- 20 ticks, daylight cycle off, clear weather, 32 chunks, VSync off, frame limit 260+, focused Minecraft, shaders/DH off, and a live render heartbeat. |
| `benchmark.run` | `mode`, `profile`, optional `count`, `routeFile`, `timeoutTicks`, `disableAfter`, deterministic guard fields | Start, guard, await, and correlate a native benchmark result; VRO is required only for `compare` and `compare-exact`. |
| `benchmark.abort` | none | Abort active benchmark work. Runs alongside an active `benchmark.run`; the run then fails with its abort reason. A run whose window stays unfocused (or has a screen open) for 60 s fails with `focus_lost`. |
| `world.checkpoint.save` | `name` | Save process-local pose. |
| `world.checkpoint.list` | none | List checkpoints. |
| `world.checkpoint.delete` | `name` | Delete checkpoint. |
| `world.checkpoint.clear` | none | Clear checkpoints. |
| `world.checkpoint.return` | `name`, optional `radius` | Navigate to saved pose. |
| `world.turn` | `yawDelta`, optional `pitchDelta` | Relative camera turn. |
| `world.look` | `x`, `y`, `z` | Look at world point. |
| `world.aim.point` | number `x`, `y`, `z` | Aim the camera at the exact point (same aim as `world.look`), wait two ticks and return `hitResult` (crosshair `type` block/entity/miss, block `block`/`face` or `entity`, hit `location`, `distance`). Does not fire a use; check `hitResult` before `key.tap key.use`. |
| `world.aim.block` | integer `x`, `y`, `z` | Aim at a block and verify the settled crosshair position. |
| `world.mine.block` | integer `x`, `y`, `z`, optional `expectedSelector`, `maximumTicks` | Mine one exact verified block through normal attack input. |
| `world.aim.entity` | `uuid` | Aim at loaded entity. |
| `world.walk.forward` | `distance` | Normal-input forward walk. |
| `world.walk.cardinal` | `distance`, `direction` | Walk north/east/south/west. |
| `world.inspect.block` | `x`, `y`, `z` | Read one exact loaded block: `data.id`, `data.properties` (state property to string value) and, for a block entity, `data.blockEntityType` and `data.blockEntity` (its NBT as SNBT text). An unloaded position returns `loaded=false`. Same shape in every edition. |
| `world.inspect.ticks` | `x`, `y`, `z`, optional `block`, `fluid` | Reads the integrated server's scheduled-tick queues at one position: `data.blockTickScheduled`, `data.fluidTickScheduled`, `data.pendingCount` (whole-level queues; `blockTickCount`, `fluidTickCount` split it). Defaults to the block and fluid at the position. Fails with `no_integrated_server` in a remote world. Same shape in every edition. |
| `world.pick_block` | optional `sneak`, `control` | Middle-click pick-block on the crosshair target through the game's own `Minecraft.pickBlock()` (aim first with `world.aim.block`). `data.hitType` (block/entity/miss), `target`, `item`, `count`, `nbt` (SNBT, empty when none), `hasNbt`, `selectedSlot`. `sneak` holds the sneak key until the player sneaks; `control` makes Control read as held (creative: copies block entity data). Same shape in every edition. |
| `world.inspect.crosshair` | none | Inspect current hit. |
| `world.inspect.blocks` | optional `selector`, `radius`, optional `limit` | Bounded loaded-block scan by registry ID, `#block-tag`, or `*`; selector defaults to `*`. |
| `world.inspect.box` | `x1`, `y1`, `z1`, `x2`, `y2`, `z2`, optional `selector`, optional `limit` | The same scan over an absolute box (corners in any order, inclusive), capped at the volume of a `maxBlockScanRadius` scan. |
| `world.inspect.entities` | optional `selector`, `radius`, optional `limit` | Bounded loaded-entity scan. |
| `world.find.nearest` | optional `selector`, `radius` | Find nearest loaded block by ID/tag. |
| `world.find.connected` | `x`, `y`, `z`, optional `selector` (block ID or `#tag`, default `#minecraft:logs`), `maximumBlocks` (1-4096, 256), `maximumDistance` (1-128, 16) | Find a bounded connected block cluster. |
| `world.harvest.tree` | optional `searchRadius` (1-128, 16), `maximumLogs` (1-256, 64), `minimumDrops` (0-256, 1) | Navigate non-destructively and mine one connected tree with verified input; abort if the selected tool is lost or changed while logs remain. |
| `world.use.block` | `expectedId`, optional `x`, `y`, `z` | Verified block use. |
| `world.use.entity` | `expectedId`, optional `uuid` | Verified entity use. |
| `world.attack.entity` | `expectedId`, optional `uuid` | Verified entity attack. |
| `wait.world` | optional `timeoutTicks` | Wait until world and player exist; default 1,200. Fails at once with the reason when a disconnect screen shows. |
| `wait.screen` | `contains`, optional `timeoutTicks` | Wait for screen class/text match. |
| `wait.chunks` | optional `stableTicks` (1-200, default 10), `timeoutTicks` (1-144000, default 600) | Edition builds only (not in the Forge 1.18.2 root): wait until the level renderer reports every visible section compiled for `stableTicks` consecutive ticks. Use it before screenshots after teleports or large block changes. |
| `wait.stable_frames` | optional `maximumMilliseconds`, `consecutiveFrames`, `timeoutTicks` | Wait for bounded consecutive frame times. |
| `assert.mod` | `modId`, optional `loaded` | Assert mod presence/absence; loaded defaults true. |
| `assert.shader` | `enabled` | Assert shader state. |
| `assert.dh` | `enabled` | Assert DH state. |
| `assert.dimension` | `dimension` | Assert dimension registry ID. |
| `assert.screen` | `contains` | Assert screen match. |
| `assert.not_frozen` | none | Assert observation fingerprint is not suspiciously frozen. |

Direction for `world.walk.cardinal` must be one of `north`, `east`, `south`, or
`west`. Default block/entity result limit is 256. Default stable-frame values are
33.4 ms maximum, 20 consecutive frames, and 1,200 timeout ticks.

### 9.6 Minimal rendering scenario example

```json
{
  "schemaVersion": 1,
  "name": "dh-toggle-smoke-test",
  "stopOnFailure": true,
  "restoreState": true,
  "steps": [
    { "label": "World ready", "action": "wait.world", "args": { "timeoutTicks": 1200 } },
    { "label": "DH installed", "action": "assert.mod", "args": { "modId": "distanthorizons" } },
    { "label": "Baseline", "action": "observe.capture", "args": { "reason": "dh_baseline" } },
    { "label": "Disable DH", "action": "dh.set", "args": { "enabled": false } },
    { "label": "Settle off", "action": "wait.stable_frames", "args": { "maximumMilliseconds": 50.0, "consecutiveFrames": 20, "timeoutTicks": 1200 } },
    { "label": "Capture off", "action": "observe.capture", "args": { "reason": "dh_off" } },
    { "label": "DH off", "action": "assert.dh", "args": { "enabled": false } },
    { "label": "Enable DH", "action": "dh.set", "args": { "enabled": true } },
    { "label": "Settle on", "action": "wait.stable_frames", "args": { "maximumMilliseconds": 50.0, "consecutiveFrames": 20, "timeoutTicks": 1200 } },
    { "label": "Capture on", "action": "observe.capture", "args": { "reason": "dh_on" } },
    { "label": "Not frozen", "action": "assert.not_frozen", "args": {} }
  ],
  "cleanup": [
    { "label": "Release CMA keys", "action": "key.release_all", "args": {} },
    { "label": "Final diagnostic bundle", "action": "diagnostics.bundle", "args": { "name": "dh_toggle_smoke" }, "continueOnFailure": true }
  ]
}
```

The generated first-launch example `render-lifecycle-example.json` is another
starting point. Validate before running.

### 9.7 Autonomous benchmark workflow

Use `examples/orchestration/vro-benchmark-matrix.json` as the starting point for
repeatable mod-performance work. The plan verifies the world and required mods,
applies explicit session-only native benchmark settings, waits for stable frames,
runs exactly five VRO-enabled and five VRO-disabled trials in balanced order,
records the exact result path in the CMA action result, and performs abort/input
cleanup. The sampler returns to its no-sampling dormant state after every run.

For the retained four-instance Prism campaign, use
`scripts/benchmark/Invoke-CmaFourPackCampaign.ps1` and follow
`docs/FOUR_PACK_BENCHMARK_CAMPAIGN.md`. That runner pre-generates a 200-chunk
radius, resumes from atomic state, pins artifact hashes, enforces foreground focus,
temporarily isolates shaders/DH, and retains exact 5+5 results and supporting logs.

After the plan completes, query `GET /v1/artifacts?category=benchmarks` or use:

```powershell
.\scripts\cma-cli.ps1 artifacts -Category benchmarks -Limit 20
.\scripts\cma-cli.ps1 artifact -ArtifactId '<64-hex-id>' -OutputPath '.\result.json'
```

For a configuration matrix, duplicate `benchmark.run` steps with unique profile
names and explicit shader/DH/render settings before each run. Do not run Spark in
the same step as an FPS comparison. Use `mode=diagnose` as a separate follow-up
when Java CPU attribution is needed.

## 10. Diagnostics and output contracts

### 10.1 Frame monitor

CMA retains a 2,400-frame ring and calculates:

- Current/last and worst frame times.
- Approximate FPS.
- Median, p95, and p99 frame time.
- Hitch records at or above 50 ms.
- A recent frame-time slice for bundles.

Hitches can trigger log markers, observation capture, and optional automatic Spark
profiling. Automatic Spark profiling is disabled by default because it changes the
workload and can create unwanted profiles.

### 10.2 JVM and thread state

Snapshots include Java version/vendor/VM, uptime, processor count, heap used,
committed and maximum memory, garbage collector counts/time, memory pools, and full
thread state where requested. Thread CPU time is included when the runtime supports
and enables it.

### 10.3 Render and OpenGL state

On explicit or selected diagnostic requests, CMA records:

- OpenGL vendor, renderer, version, and GLSL version.
- Draw/read framebuffer bindings.
- Current program.
- Active texture and relevant buffer bindings.
- Viewport.
- Blend, depth-test, cull-face, and scissor state.
- Depth write mask.
- Oculus and DH adapter state.

These queries execute on the render thread. CMA deliberately avoids `glGetError`
polling and continuous per-frame GL queries because diagnostics must not become a
rendering regression.

### 10.4 Mod inventory

A diagnostic bundle records loaded mod IDs/display names/versions and every active
or `.disabled` JAR in `mods/` with filename, size, modification time, and SHA-256.
It does not edit the mods directory.

### 10.5 Diagnostic bundle contents

A typical directory is:

```text
<external-runtime>/diagnostics/20260722T123456Z-rendering_failure/
  diagnostics.json
  mods.json
  thread-dump.json
  latest.json
  latest.jpg
  latest-log-tail.txt
  config/
  manifest.json
```

The config subtree is allowlisted by names related to CMA, Oculus/Iris,
Embeddium/Sodium, and Distant Horizons, plus `options.txt` and small text/property
files directly under `shaderpacks/`. Each copied config file is bounded by the
configured maximum size. `manifest.json` lists included files, byte sizes, and
SHA-256 values.

### 10.6 Session heartbeat

`<external-runtime>/session.json` is updated asynchronously about every five seconds and
contains RUNNING/STOPPED state, timestamp, client ticks, and dimension when known.
A stale RUNNING record suggests an abnormal exit, but is not proof of a crash. The
OS or JVM can terminate before a final STOPPED write for many reasons.

### 10.7 Audit log

`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl` contains
one JSON object per completed request with request ID, source, action description,
status, timestamps, message, and result data. Package installation writes the
instance-local history pointer only while the client is stopped. An unregistered or
invalid pointer falls back to `<external-runtime>/audit.jsonl`; the skill imports
that legacy audit into the shadow workspace at task start and finish without deleting it.
Bridge actions use `bridge:<client-request-uuid>` as their explicit source identity.
The external controller separately retains submissions, responses, bridge events,
and reconnect behavior in its own daily JSONL.

## 11. Configuration reference

Configuration is generated at `config/cma/cma-client.toml`. Values below are the
version 0.14.0 defaults and accepted ranges.

### 11.1 Control

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `auditLogEnabled` | `true` | Append completed actions to the private per-clone JSONL audit, or the external fallback when unregistered. |
| `resultHistoryLimit` | `256` | 16 through 4,096 retained results. |
| `maxActionTicks` | `144000` | 20 through 1,728,000 global action limit. |
| `hudIndicator` | `true` | Show green top-right status while CMA controls the client. |
| `defenseEnabled` | `true` | Permit explicit defense arming; defense remains inactive by default. |

### 11.2 Spark

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `startCommand` | `sparkc profiler start --thread *` | Client command without slash. |
| `stopCommand` | `sparkc profiler stop` | Client command without slash. |
| `reportTimeoutTicks` | `1200` | 20 through 12,000. |
| `autoProfileOnHitches` | `false` | Start timed profile after hitch burst. |
| `autoProfileHitchCount` | `4` | 2 through 100 hitches in a 200-tick window. |
| `autoProfileDurationTicks` | `1200` | 100 through 144,000. |
| `autoProfileCooldownTicks` | `12000` | 1,200 through 1,728,000. |

### 11.3 Diagnostics

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `captureOnHitch` | `true` | Request diagnostic observation on hitch. |
| `logTailLines` | `4000` | 100 through 50,000. |
| `maxConfigFileBytes` | `2000000` | 1,024 through 20,000,000. |

### 11.4 Observations

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `enabled` | `true` | Master observation output. |
| `semanticPollTicks` | `4` | 1 through 1,200. |
| `heartbeatEnabled` | `false` | Periodic captures when nothing changes. Off by default; use `observe.heartbeat` for visual/render test sessions. |
| `heartbeatTicks` | `100` | 0 through 72,000; interval used when `heartbeatEnabled` is true. |
| `captureAfterActions` | `true` | Schedule post-action observation. |
| `postActionDelayTicks` | `2` | 0 through 1,200. |
| `historyLimit` | `100` | 0 through 10,000 frames. |
| `maxImageWidth` | `1280` | 0 through 16,384; zero keeps native width. |
| `jpegQuality` | `0.84` | 0.1 through 1.0. |

### 11.5 Baritone

| Setting | Default | Purpose/range |
| --- | --- | --- |
| `enabled` | `true` | Allow CMA navigation. |
| `allowBreak` | `false` | Permit block breaking. |
| `allowPlace` | `false` | Permit block placement. |
| `allowInventory` | `false` | Permit inventory behavior. |
| `allowWaterBucketFall` | `false` | Permit bucket-fall behavior. |
| `allowPortals` | `false` | Permit portal pathing. |
| `chatCommands` | `false` | Expose Baritone's own chat commands. |
| `renderPath` | `false` | Draw path. |
| `renderGoal` | `false` | Draw goal. |
| `navigationTimeoutTicks` | `12000` | 20 through 144,000. |

### 11.6 World interaction

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `maxWalkDistance` | `256` | 0 through 4,096 blocks. |
| `movementTimeoutTicks` | `2400` | 20 through 144,000. |
| `movementStallTicks` | `40` | 5 through 1,200. |
| `maxBlockScanRadius` | `32` | 1 through 128. |
| `blockScanBudgetPerTick` | `4096` | 64 through 65,536 positions. |
| `maxEntityRadius` | `128` | 1 through 1,024. |
| `maxInspectionResults` | `256` | 1 through 4,096. |
| `interactionSettleTicks` | `2` | 1 through 40. |

### 11.7 External bridge

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `enabled` | `false` | Start listener during client setup. Runtime still starts disarmed. |
| `autoArmOnStart` | `false` | Arm an enabled bridge for an isolated automation instance at startup and after safe singleplayer transitions, including return to title. Logout cancels outstanding work but preserves the explicit arm; after a multiplayer logout only when `allowMultiplayerControl` is also true. This permits authenticated mutation without a local command, logs a warning, and never bypasses the multiplayer gate. |
| `port` | `47653` | IPv4 loopback port, 1,024 through 65,535. |
| `maxRequestBytes` | `65536` | HTTP body limit, 1,024 through 1,048,576 bytes. |
| `maxQueueDepth` | `128` | Reject new bridge work at 1 through 4,096 queued actions. |
| `requestsPerMinute` | `240` | Fixed-window POST limit, 10 through 10,000; authenticated GET result/status polling is outside this mutation budget. |
| `maxTimeoutTicks` | `144000` | Maximum accepted per-request timeout, 20 through 1,728,000. |
| `eventHistoryLimit` | `2048` | Retained reconnectable events, 64 through 65,536. |
| `maxEventWaitMillis` | `25000` | Maximum long-poll wait, 100 through 60,000 milliseconds. |
| `maxArtifactBytes` | `67108864` | Per-download limit, 1 MiB through 512 MiB. |
| `allowMultiplayerControl` | `false` | Permit armed state-changing requests while connected to multiplayer. |
| `suppressMouseGrab` | `false` | Suppress native OS mouse grab (`GLFW_CURSOR_DISABLED` / Win32 `ClipCursor` / SDL relative mouse mode) and cursor warping (`glfwSetCursorPos` / `SDL_WarpMouseInWindow`) so hidden or background test clients never trap or teleport the user's physical mouse cursor. Also automatically enforced while armed and unfocused (or overridable with `-Dcma.suppressMouseGrab=true|false`). |

Changing config limits can materially increase per-tick work, file volume, or the
blast radius of automation. Increase them only for a measured reason.

## 12. Architecture for maintainers

### 12.1 Package map

| Package | Responsibility |
| --- | --- |
| `api` | Action/result/request contracts and gateway interface. |
| `control` | Serialized queue, execution context, input ownership, frame/Spark monitoring, audit. |
| `client` | `/cma` Brigadier command registration and key binding. |
| `observation` | Frame capture, semantic screen/widget inspection, stale-safe clicks. |
| `inventory` | Synchronized menu/slot inspection, fingerprints, and guarded protocol-backed clicks. |
| `world` | Checkpoints, movement, aim, scans, verified interaction. |
| `baritone` | Embedded engine adapter and policy-bound actions. |
| `diagnostic` | Telemetry, bundles, input tracing, Oculus/DH reflection adapters. |
| `vault` | Optional Vault Hunters adapter (fixed allowlisted reflection), client-synced vault reads and singleplayer test operations; see `docs/VAULT.md`. |
| `replay` | Optional ReplayMod adapter (fixed allowlisted reflection), replay listing and playback control, stalled-tick dispatch during paused replays, cast and skin library; see `docs/REPLAYMOD.md`. |
| `actor` | Scripted actor players (`ServerPlayer`s with a packet-dropping embedded connection) on the integrated server, their movement and gaze controller, and the server-thread operations behind `actor.*`; see `docs/REPLAYMOD.md`. |
| `scenario` | Strict JSON model, action catalog, validation, execution, restore. |
| `transport` | Authenticated loopback HTTP, token lifecycle, schemas, events, approved transfers, protocol bounds, and timeout wrapper. |

### 12.2 Extension rules

When adding an action:

1. Implement a typed `ControlAction`; do not perform client mutation from a random
   worker thread.
2. Use client ticks for multi-tick lifecycle and honor cancellation.
3. Release any owned input in success, failure, timeout, cancellation, logout, and
   reset paths.
4. Return structured result data useful to a non-visual caller.
5. Add a local command only if it is useful for human testing.
6. Add a scenario action only if it can be validated without arbitrary code.
7. Add tests for argument validation and lifecycle-sensitive logic.
8. Add the action and exact arguments to this handbook.
9. Rebuild, update `libs/`, and commit source plus artifact together when approved.

### 12.3 Threading rules

- Minecraft and OpenGL state is accessed on the proper client/render thread.
- Long file hashing, JPEG encoding, diagnostics bundle writing, and lifecycle file
  writes use bounded worker executors.
- No unbounded thread creation.
- No per-frame disk writes or expensive GL state sweeps.
- Scenario execution remains serialized through the control service.

### 12.4 Optional render integrations

Oculus and DH are optional and are intentionally not mandatory Gradle/runtime mod
dependencies. `RenderStackAdapter` discovers supported APIs reflectively and
returns an explicit unavailable/incompatible result instead of crashing CMA when
the mod is absent. Reflection must remain narrowly allowlisted and version-aware.

## 13. Build, test, and release procedure

### 13.1 Before editing

```powershell
git status --short --branch
git log -1 --oneline
```

Do not discard unrelated user changes. Work with them or leave them untouched.

### 13.2 Verification

Use proportional verification. Documentation, skill, and package-script-only changes
run their focused validators. Any Java, resource, mixin, dependency, build-logic, or
runtime-contract change runs the full build:

```powershell
.\gradlew.bat clean build
```

On Linux: `./gradlew clean build`.

Inspect artifacts:

```powershell
Get-ChildItem build\libs
Get-FileHash build\libs\CodexMinecraftAugment-0.18.2-dev.jar -Algorithm SHA256
```

The build verifies the pinned embedded Baritone artifact and rejects a complete
archive that lacks CMA's production screen-modifier refmap. Unit tests validate
scenario parsing/catalog behavior, handbook coverage, authentication and safety
gates, action-schema completeness, event cursor behavior, observation correlation,
approved artifact boundaries, size limits, and binary HTTP transfer.

### 13.3 Preserve the canonical JAR

After the build passes and the user wants an installable checkpoint:

```powershell
Copy-Item build\libs\CodexMinecraftAugment-0.18.2-dev.jar libs\CodexMinecraftAugment-0.18.2-dev.jar -Force
Get-FileHash build\libs\CodexMinecraftAugment-0.18.2-dev.jar, libs\CodexMinecraftAugment-0.18.2-dev.jar -Algorithm SHA256
```

Hashes must match. Use safe native PowerShell file operations and do not replace a
JAR in a running client unless the user explicitly accepts crash/locking risk.

### 13.4 Commit checkpoint

Commit source, documentation, tests, and canonical artifact with a message that
describes actual behavior. Confirm a clean tree afterward. Do not push unless the
user asks.

### 13.5 In-game acceptance

Automated Java tests cannot prove Forge startup, mixin compatibility, GPU behavior,
shader output, or third-party mod integration. A release candidate still needs:

- Client launch through the real Prism configuration.
- Single-player world load.
- `/cma status`, observation, and diagnostics smoke tests.
- Key release/reset test.
- Baritone navigation in a disposable area.
- Oculus/DH actions with the intended custom stack when applicable.
- Repeated shader/DH toggles, resize, and dimension transitions for render changes.

Document which checks were not run.

## 14. Troubleshooting guide

### Action stays queued

Run `/cma status`. Another multi-tick request may own the queue. Retrieve or cancel
the active UUID. Use `/cma reset` if ownership is unclear.

### Player keeps moving

Run `/cma key releaseAll`, then `/cma reset`. If movement continues, it may be
Baritone or another mod; run `/cma baritone stop` and inspect key tracing.

### Baritone is unavailable or startup fails

Confirm the complete CMA JAR is installed, not `-slim`. Remove a separate Baritone
JAR. Check `latest.log` for duplicate mod ID `baritoe` or JarJar failures.

### Semantic click is rejected as stale

This is expected safety behavior. Capture a fresh observation, use the new frame ID
and element ID, then click.

### Observation JSON and JPEG do not match

Retry the hash-correlated read procedure. The writer may have committed a newer
pair between reads. Persistent mismatch is a bug and warrants a diagnostic bundle.

### Shader or DH command reports unavailable

Confirm the relevant mod is loaded and supported. Capture `/cma diagnostics render`
and inspect `latest.log`. Do not convert optional integration failure into a hard CMA
startup crash.

### DH rebuild command does nothing

`dh.rebuild` depends on the custom DH `/dhrefresh` command. A public DH build may
not support it. Check chat/action result and DH version.

### Spark returns no URL

Confirm Spark is installed client-side, `sparkc` works manually, commands in
`cma-client.toml` match the installed Spark syntax, and the report timeout is long
enough. Inspect recent log lines in a diagnostic bundle.

### Diagnostic bundle is slow

Mod JAR hashing, thread capture, and selected file copies can take time. Bundle I/O
runs asynchronously, but storage and antivirus can still contribute load. Do not
spam concurrent bundle requests.

### Screen appears frozen while UI elements move

Immediately add a marker if possible, capture an observation, request render state,
and write a bundle. Test shader and DH toggles separately only if doing so will not
destroy the reproduction. The moving UI indicates the game loop may still run while
a world framebuffer or composite target is stale.

## 15. Known limitations

- Protocol 1 uses reconnectable long polling rather than WebSocket full duplex.
- Idempotency records are process-local and do not survive restart or token rotation.
- The bridge supports IPv4 loopback only, with no LAN binding or browser CORS.
- Runtime arming is intentionally local-command only.
- Plan pause takes effect between actions and cannot suspend an active Minecraft action.
- A mutating action interrupted across client/controller state loss may require an
  explicit operator resolution before resume.
- Event history is bounded; consumers must detect `truncated=true`.
- Artifact IDs are process-local and require an authenticated category listing.
- Approved diagnostic bundle files download individually rather than as generated ZIPs.
- No live video stream exists.
- Visual understanding outside semantic UI/world records requires image analysis.
- Server authority can reject or correct commands and local movement. CMA detects
  bounded red/known command rejection feedback, but custom delayed server/plugin
  responses outside the requested window still require a later `state.chat` read.
- Block scans see loaded chunks only.
- Entity scans see loaded entities only.
- Checkpoints are not persisted across process restarts.
- State restoration cannot undo arbitrary server/world mutations.
- Optional Oculus/DH integration is sensitive to upstream API/version changes.
- VRO comparison modes require a VRO build that exposes Compare Mode; flight,
  custom-route, and Spark diagnostic modes do not require a separate benchmark mod.
- Spark CPU profiles do not diagnose GPU rendering output.
- The still-image heartbeat may miss very short visual corruption.
- Unit tests do not replace in-game Forge and render-stack tests.
- Fast session startup can select an exact semantic world by name or index. When no
  world selector is supplied, automatic startup intentionally requires exactly one
  world rather than guessing.
- Recipe crafting requires an unlocked recipe and an already open 2x2 or 3x3
  synchronized crafting menu. It does not automatically acquire ingredients.
- Survival defense is a bounded guard, not general combat AI; it does not select
  gear, flee, heal, or infer the meaning of modded ability bindings.

## 16. External bridge boundary

CMA 0.18.1-dev hosts authenticated protocol-v1 HTTP on `127.0.0.1`. The short-lived
`scripts/cma-cli.ps1` handles one-shot operations and
`scripts/cma-controller.ps1` provides optional durable continuous operation.
Implemented properties are:

- Random per-install 256-bit bearer token stored under `config/cma`.
- Completed-action audit retained under the installing clone's external shadow runtime tree, with safe legacy external-runtime fallback and import.
- High-churn observation, diagnostic, session, native-plan, and runtime-registry output stored under the external per-instance CMA runtime.
- Disabled-by-default listener and local-only runtime arm/disarm.
- Independent default-off multiplayer state-changing control.
- Versioned strict requests and allowlisted `ActionCatalog` dispatch.
- Client request UUIDs, bounded process-local idempotency, and conflicting replay
  rejection.
- Queue, body, header, rate, timeout, worker, and backlog bounds.
- Status, complete action schemas, submission, result polling, cancellation, recent
  results, and emergency reset endpoints.
- Monotonic bounded events for bridge/client lifecycle, accepted/cancelled/completed
  control work, and observation commits.
- SHA-correlated observation metadata/JPEG transfer.
- Opaque-ID indexing and bounded download from diagnostics, screenshots,
  observation history, approved native benchmark results, audit JSONL, and session
  state only.
- Persistent controller inbox, processed/failed retention, cursor state,
  observation archive, reconnect handling, and daily JSONL activity log.
- Live-schema-validated external plans with immutable source hashes, atomic state,
  exclusive run ownership, terminal polling, explicit retries, observations,
  cleanup, pause/cancel controls, uncertain-action resolution, and resume.
- A single-process fast session runner that launches/reuses Prism, enters an exact
  named/indexed or sole test world, adaptively polls actions, and retains every
  action/result/timing record.
- An exact, machine-readable Prism discovery/status/launch interface that requires
  no desktop navigation and leaves Java/JVM selection to Prism.
- Network threads limited to `ControlGateway`; Minecraft work remains on client tick.
- No arbitrary reflection, filesystem path, or shell execution protocol fields.

Remaining autonomy and runtime work is maintained in `docs/ROADMAP.md`, including
the `Native Plan Follow-Up Backlog`. Future work must retain the same
loopback/authentication/arming limits and must not embed launcher credentials.

## 17. Handoff checklist for a new agent

Before doing work:

1. Read `AGENTS.md` and `.agents/skills/cma-work/SKILL.md`, then run the skill startup.
2. Do not skip its lightweight update/feed check unless the user explicitly asks.
3. Preserve existing work and load only the references routed by the skill.
4. Confirm whether the request includes build, install, commit, push, or client
   control. Do not infer instance deployment.

Before reporting completion:

1. Run the verification tier required by the skill; runtime changes require
   `.\gradlew.bat clean build` (Linux: `./gradlew clean build`).
2. Report tests and anything not tested in-game.
3. If requested, update `libs/` and verify matching SHA-256.
4. Confirm all behavior changes are represented in source and this handbook.
5. Update affected references and append the mandatory fingerprint in
   `docs/agent/CHANGE_FINGERPRINTS.md`.
6. Commit with an accurate message through the logged-command wrapper when requested
   or when maintaining the established restore-point workflow.
7. State explicitly whether any Prism instance was changed.
8. Close the evidence session only after the final command so it is compressed and
   retained under `agent-archives/YYYY-MM-DD/`.

This handbook exists so a future operator does not need the original agent chat to
understand what CMA can do, how to invoke it, what evidence it produces, and where
its safety boundaries are.

## 18. Mandatory agent evidence retention

Every agent or human who inspects, operates, edits, builds, tests, deploys, or
extends CMA or its future external bridge must follow `AGENTS.md`. This is a release
and handoff requirement, not an optional debugging aid.

### 18.1 Retention objective

The retained record must make a session reconstructable without the original chat.
It must answer:

- Who performed the work and when, in local time and UTC?
- What task were they attempting?
- What exact commands ran, from which working directories, with what output and exit
  status?
- What source files, logs, documentation, websites, issues, screenshots, API data,
  user statements, or other information were consulted?
- What findings, assumptions, decisions, and failed approaches affected the result?
- What files or behavior changed and why?
- What builds and tests ran, and what did not run?
- What dumps and artifacts supported the result?
- What commit, push, JAR, or instance deployment resulted?

### 18.2 Required session lifecycle

Start through the repository skill before the first inspection:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent "OpenAI Codex" `
  -Purpose "Implement loopback bridge request protocol"
```

Evidence is scoped to the checkout plus `CMA_SESSION_CONTEXT`, or
`CODEX_THREAD_ID` (then Claude Code's `CLAUDE_CODE_SESSION_ID`) when no explicit
selector exists. Agents sharing a checkout
without a thread identifier must set distinct stable contexts and preserve them
across command processes. See [Evidence Session Contexts](docs/agent/EVIDENCE_CONCURRENCY.md)
for ownership, concurrency, and explicit legacy-session recovery.

Inspect the current session at any time:

```powershell
.\scripts\agent\Get-CmaAgentSession.ps1
```

Run every ordinary shell command through:

```powershell
.\scripts\agent\Invoke-CmaLoggedCommand.ps1 `
  -Command 'git status --short --branch' `
  -WorkingDirectory "E:\Git Repo's\CodexMinecraftAugment"
```

Record non-shell evidence and reasoning through:

```powershell
.\scripts\agent\Write-CmaAgentEvent.ps1 `
  -Type source `
  -Message 'Reviewed Forge networking thread-safety documentation.' `
  -Reference 'https://example.invalid/documentation' `
  -Details 'Requests must be handed to the client thread before Minecraft access.'
```

Retain supporting material through:

```powershell
.\scripts\agent\Add-CmaAgentArtifact.ps1 `
  -Path 'C:\path\to\latest.log' `
  -Description 'Client log from bridge disconnect reproduction.'
```

After all commits, pushes, deployment commands, and final status checks:

```powershell
.\.agents\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -GapReview no_gaps `
  -ClientDisposition none `
  -Summary 'Implemented bridge framing, tests passed, commit abc1234, no instance changed.'
```

### 18.3 What counts as a command

All terminal and process execution counts, including read-only commands. Examples:

- `git status`, `git diff`, `git log`, `git show`, commit, push, branch, and tag.
- `rg`, file listing, file reads, hashes, archive listing, and comparisons.
- Gradle builds, tests, Java execution, and formatting.
- Copying or installing JARs.
- Reading Prism logs through PowerShell.
- Starting or stopping Minecraft, helper processes, or the future bridge.
- Network utilities and repository tooling.

The start and close scripts are lifecycle exceptions because they create/remove the
active state; they record their own lifecycle and internal Git commands. Everything
between them uses `Invoke-CmaLoggedCommand.ps1`.

### 18.4 What counts as a finding or source

Record information obtained without a logged shell transcript, including:

- Web searches and pages, with URL and access context.
- GitHub issues, pull requests, commits, release notes, and API responses.
- Connector or MCP results.
- Visual inspection of screenshots, Minecraft, IntelliJ, Prism, or another GUI.
- User-provided facts, test feedback, and reproduction steps.
- Inferences from source code or decompiled code.
- Negative results such as "this class does not touch framebuffer teardown."
- Assumptions accepted because direct verification was unavailable.

Use a separate event when a finding changes the implementation decision. Do not
compress multiple unrelated sources into a vague note.

### 18.5 What must be retained as an artifact

Retain any material actually used to diagnose, compare, approve, or reject a change:

- Minecraft `latest.log`, debug logs, crash reports, JVM fatal error logs.
- CMA diagnostic bundles, observations, and input traces.
- Spark reports or exported profile data when locally available.
- Screenshots and screen recordings used as evidence.
- JAR inventories, hashes, decompiler output, and binary comparisons.
- Shader compiler logs and render captures.
- Test reports and benchmark outputs not already completely present in command logs.
- Handoff notes from another agent.

The artifact copy records SHA-256 and source location. It never moves or deletes the
original.

### 18.6 Archive layout and retention

New active evidence is staged under `<shadow-workspace>/logs/agent-evidence/work/`.
The shadow workspace is external and identity-verified; configure the external base
with `CMA_CODEX_WORKSPACES_ROOT` when the configured default is unavailable. The
default is `E:\Git Repo's\Codex Workspaces` on Windows and
`$XDG_DATA_HOME/codex-workspaces` (or `~/.local/share/codex-workspaces`) elsewhere.
Existing repository-local support material is not migrated automatically. Closing produces:

```text
<shadow-workspace>/artifacts/agent-archives/
  2026-07-23/
    2026-07-23T01-34-05.116Z-openai-codex-purpose.zip
  index.jsonl
```

Archives use optimal ZIP compression and are verified by reopening them before
the context's active pointer is removed. The original session directory is retained
privately; it is not deleted after archival. `index.jsonl` records archive path, size,
entry count, outcome, and SHA-256.

Archive closure is fail-fast. Timeline, manifest, ZIP creation, verification, or
index errors leave the active evidence state available for recovery instead of
silently reporting a clean close.

Each ZIP also includes a concise `summary.md`, chronological `timeline.md`, canonical
`events.jsonl`, individual command transcripts, and `manifest.json` with byte size
and SHA-256 for each retained file written before the manifest itself. This makes a
session readable without custom tooling while preserving machine-checkable evidence.

ZIPs and the local index are not committed because they may contain private paths,
logs, mod inventories, and large binary dumps. They remain locally retained beside
the repository. The small `AGENTS.md` Change Fingerprints table is committed and
points to the corresponding session ID.

CMA's in-instance completed-action history is separately retained under
`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`. This
external tree must never be staged, committed,
packaged, attached to an issue, or uploaded to GitHub. This applies to the owner's
history and every downstream clone. It has no automatic deletion policy.

No automatic retention limit or deletion is applied. If storage policy is changed,
the deletion must itself be a logged session and a new fingerprint must identify
every removed archive and its last known hash.

### 18.7 Required change documentation

Every change to the mod, bridge/link, diagnostics scripts, build logic, action
schemas, configuration, deployment process, or these instructions requires all of:

1. A `change` event in the active session with files and rationale.
2. Updated behavioral documentation in this handbook where applicable.
3. A new top row in `docs/agent/CHANGE_FINGERPRINTS.md`.
4. A commit run through the logged command wrapper.
5. A closed, verified local evidence ZIP after the final command.

An agent that only researches and makes no source change still closes an archive and
records a `finding` or `handoff` event. It does not add a change fingerprint unless
the repository itself changed.

### 18.8 Failure and recovery

If an agent or process exits before closing, do not delete its
`<shadow-workspace>/logs/agent-evidence/active/<context-key>.json` pointer.
Recover only the intended session with its original context; do not adopt another
agent's active session. Independent contexts may continue normally. A legacy
`active-session.json` requires `CMA_LEGACY_SESSION_ID` set to its exact session ID
and matching checkout ownership. Record a recovery note and use the skill finish
workflow with an honest outcome and gap review. Unset the legacy pin after closing.

If a command accidentally bypasses the wrapper, immediately add a `note` event with
the exact command, working directory, known output/exit status, reason it bypassed
logging, and any resulting files. Repeated bypass is a process failure and must be
reported in the handoff.

If sensitive data is accidentally captured, do not silently edit an archive. Record
the incident, create a redacted replacement, record both hashes, and obtain human
approval before deleting the original.

## 19. Agent skill, package updates, and capability gaps

The canonical Codex workflow lives in `.agents/skills/cma-work/`; it is source, not
part of the compiled mod JAR. `updates/manifest.json` binds the repository package,
complete JAR, skill version, tree fingerprint, compatibility policy, and official
remote. `updates/feed.jsonl` is the small append-only list agents inspect to learn
new capabilities or required downloads before work.

On startup the skill checks the feed and learns only entries newer than its recorded
sequence. The user may explicitly skip that check for a task. Verified skill updates
are installed automatically. JAR installation follows the user's local `automatic`
or `ask` preference, refuses running clients, backs up the previous JAR, verifies the
SHA-256, and requires exactly one active complete CMA JAR afterward. If skill and JAR
versions differ, agents use only the intersection of the installed JAR and the live
bridge schema rather than assuming a newly documented action exists.

Every task start and finish lightly synchronizes legacy external `audit.jsonl` files
into the current clone's verified shadow workspace. Package installation registers
each stopped instance so new completed actions write there directly. Existing
history is preserved; an explicitly authorized migration copies and verifies it
before removing repository originals. Divergent files are retained as private imports.

Every encountered CMA workflow limitation first requires a private, verified report
with `scripts/limitations/Report-CmaWorkflowGap.ps1`, even without Windows usage or
stable-release proof. Finish requires an explicit current-session gap review.
When Windows control was actually necessary and used, and the newest checked stable
CMA still cannot complete the operation, the agent also records a sanitized item with
`scripts/limitations/Report-CmaWindowsControlGap.ps1`. The stable unavoidable cases
are listed in `limitations/known-windows-control.md`. Remote contributors prepare a
GitHub issue with `Submit-CmaWindowsControlGap.ps1`; network submission requires
explicit user approval. Full design and operator details are in
`docs/AGENT_SKILL_AND_UPDATES.md`.

## 20. Workflow-gap repairs in 0.18.2-dev

Use the running action schema, not the package version alone. Screen observation
now supplies a fresh epoch for guarded GUI actions; gameplay key press/tap refuses
blocking screens while release remains possible. Fast-session `-MenuOnly` suppresses
automatic world entry, not explicitly supplied actions. Automation configuration is
a separate stopped-instance `-PrepareAutomation` opt-in, never implied by automatic
JAR updates. See `docs/agent/OPEN_GAPS_BATCH1.md`.

Sophisticated Storage crafting tabs expose validated wire IDs and slot coverage,
including base slots whose list positions differ from their synchronized IDs.
Never calculate an offset or bypass disabled clicks. See
`docs/agent/SOPHISTICATED_INVENTORY.md` for the supported API and limits.

Readiness diagnoses owned updater prompts and fresh launch failures without
approving dialogs or stopping processes. Unknown ownership or stale/undated logs
are not proof of a current crash. See `docs/agent/STARTUP_DIAGNOSTICS.md`.

Companion 0.1.2 requires real JSON objects at the MCP boundary, reports safe setup
errors, and returns correctly encoded image blocks after integrity validation.
It remains separately installed/registered and is only a demonstrated-gap fallback.
See `docs/agent/COMPANION_GAP_RESOLUTION.md`. These contracts have automated
regressions; consult retained verification evidence for actual live-client coverage.
