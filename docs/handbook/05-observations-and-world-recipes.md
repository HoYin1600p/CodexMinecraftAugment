# Chapter 5: Observations, World Recipes, and Mod Integrations

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [04 External Bridge & Orchestration](04-external-bridge-and-orchestration.md) · Next: [06 Action Catalog & Scenarios](06-action-catalog-and-scenarios.md)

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

## Absolute box scans and optional replay playback

Root Forge `world.inspect.box` accepts inclusive absolute corners `x1,y1,z1` and `x2,y2,z2` in any order,
plus optional `selector` and `limit` (1..4096, default 256). It uses the same loaded-only scan and per-tick
budget as `world.inspect.blocks`. Volume is capped at `(2 * maxBlockScanRadius + 1)^3`; results report
`min`/`max` instead of `radius`. The separate editions retain their existing scan catalog.

Optional ReplayMod integration on root Forge exposes playback (`replay.status`, `replay.list`, `replay.open`,
`replay.play`, `replay.pause`, `replay.speed`, `replay.jump`, `replay.exit`), live camera and skin/cast controls
(`replay.camera.get`, `replay.camera.set`, `replay.skins.list`, `replay.cast.*`), and singleplayer/LAN actor
automation (`actor.*`). Playback can dispatch
while replay ticks are paused; nested ticks cannot re-enter the CMA action queue. Reads report adapter
availability and playback state. Files are selected by replay name, never arbitrary paths; reflection uses
a fixed API allowlist. Open/jump/exit run through Minecraft's task queue. Cancellation withdraws queued
calls but cannot safely interrupt a ReplayMod operation that already started. See [REPLAYMOD.md](../REPLAYMOD.md)
for arguments, compatibility and the clearly marked roadmap for unimplemented camera-path/render/recording controls.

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

Minecraft Control development candidate: see [implementation and supported modes](../MINECRAFT_CONTROL.md)
and the [design](../MINECRAFT_CONTROL_DESIGN.md). The separate companion uses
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
contract, output examples and version notes are in [docs/VAULT.md](../VAULT.md).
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
  finished run a few seconds after it ends, a moment apart, and they block input. It finds the button by the Vault Hunters
  framework `ButtonElement`, a vanilla widget labelled Claim, or (on newer Vault Hunters immediate-mode canvas summaries
  without widgets) the drawn Claim or Close label read from one rendered frame. On canvas summaries, the first press while a summary's
  reveal animation still runs only skips the animation; the press repeats after 40 ticks. The result reports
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
phased roadmap toward full feature parity are in [docs/REPLAYMOD.md](../REPLAYMOD.md).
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
- Cast and skins need ReplayMod builds exposing `ReplayCast` and `SkinLibrary`; other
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
[docs/REPLAYMOD.md](../REPLAYMOD.md) (Phase 2). Actors are real `ServerPlayer`s on the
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
