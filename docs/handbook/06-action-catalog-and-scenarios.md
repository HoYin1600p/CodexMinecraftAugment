# Chapter 6: Action Catalog and Scenarios

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [05 Observations & World Recipes](05-observations-and-world-recipes.md) · Next: [07 Diagnostics, Config & Files](07-diagnostics-config-and-files.md)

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
| `client.quit` | none | Standalone: save and disconnect, acknowledge, then call normal Minecraft shutdown after two seconds. Verify process exit separately (`cma-instance.ps1 quit`); never inside a plan. See [Unreleased 0.17.1 runtime additions](10-historical-release-addenda.md#unreleased-0171-runtime-additions). |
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
| `screen.creative_tab` | `tab`, optional `limit` (default 256) | Select a creative inventory tab while the creative inventory is open (open it with `key.raw` `key.keyboard.e`). `tab` is a registry id such as `minecraft:building_blocks` or `examplemod:example_tab`; Forge 1.18.2 tabs have no registry id, so `namespace:key` matches the tab's language key and `minecraft:` selects vanilla tabs. Returns `data.tab`, `data.title`, `data.page`, `data.itemCount`, `data.truncated` and `data.items[*]` (`id`, `name`, `count`). See `docs/OBSERVATIONS.md`. |
| `screen.respawn` | optional `waitForDeathTicks` | On the death screen, press Respawn (Spectate in hardcore) once active and verify the player is alive; a living player is a success (`alreadyAlive`). |
| `screen.worlds` | none | List semantic singleplayer world entries. |
| `screen.open_world` | optional exact `folderId` (use alone), `name` or `index`; optional `confirmExperimental` (default true) | Open one exact world. `screen.worlds`, `screen.open_world` and `screen.enter_world` open the vanilla world list themselves when no world is loaded and the screen is not a `SelectWorldScreen` (for example a modded title screen). `confirmExperimental` (default true): when the opened world has an experimental lifecycle (mod worldgen), vanilla and Forge show a load warning (title `selectWorld.backupQuestion.experimental`); after requesting the load, CMA waits up to about 2 s for exactly that screen and presses "I know what I'm doing!" (Forge 1.18.2: Proceed), loading without a backup, and the result reports `experimentalConfirmed`. `false` leaves the warning open (`experimentalDialogOpen` true). Other confirm or backup screens are never answered. |
| `screen.create_world` | `name`; optional `gameMode` (survival/creative/adventure/spectator, default creative), `cheats` (default true), `worldType` (default/flat/large_biomes/amplified/debug, default flat), `seed`, `generateStructures` (default false for flat/debug, else true) | Present in every edition (the 26.x edition accepts `gameMode` survival or creative only, the `1.20.1`/`1.21.x` editions also hardcore, the `1.18.2` edition also adventure and hardcore). Singleplayer, only while no world is loaded. Creates the world through the vanilla `Minecraft#createLevel` path with a unique save folder (`FileUtil.findAvailableName`). Like `screen.enter_world`, it completes once the creation is requested, because loading a level resets the controller; follow it with `wait.world`. Returns `name`, `folderId`, `worldType`, `gameMode`, `cheats`, `generateStructures`, `seed`, `nextStep`. The five `1.20.1+` editions (`1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, and `26.x`) go through the real Create World screen instead; their `confirmExperimental` argument (default true) presses Yes on the experimental-settings warning (`selectWorld.warning.experimental.title`) that mod worldgen can raise, and the result adds `experimentalConfirmed`. The Forge 1.18.2 root line and the Fabric 1.18.2 edition call `createLevel` directly and never show it. |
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
| `world.inspect.blocks` | optional `selector`, `radius`, optional `limit` | Bounded loaded-block scan by registry ID, `namespace:*`, `#block-tag`, or `*`; selector defaults to `*`. |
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
| `jei.status` | none | Root only: report whether the optional JEI runtime adapter is available. |
| `jei.categories` | optional `includeHidden`, `item`, `role`, `offset`, `limit` | Root only: page visible categories from the live JEI runtime. |
| `jei.recipes` | `category`, optional `includeHidden`, `item`, `role`, `offset`, `limit` | Root only: page visible JEI recipes in an exact category (custom recipes may omit registry IDs or vanilla ingredients). |
| `jei.filter` | `text` | Root only: set JEI ingredient filter text through its runtime API. |
| `jei.show` | optional `category`, `item`, `role` | Root only: open a JEI category or focused item recipes/usages (`category` and `item` are mutually exclusive). |
| `replay.status` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): report ReplayMod adapter availability and open-replay playback/camera state. |
| `replay.list` | optional `filter`, `offset`, `limit` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): list replays in ReplayMod's replay folder (newest first) with metadata. |
| `replay.open` | `name`, optional `ignoreModCompat`, `timeoutSeconds` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): open a replay by name from the title screen and wait until the camera enters the replay world. |
| `replay.play` | optional `speed` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): resume replay playback at the overlay speed (optionally selecting a speed step first). |
| `replay.pause` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): pause replay playback. |
| `replay.speed` | `speed` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): set the ReplayMod overlay playback speed slider. |
| `replay.jump` | `timeMs`, optional `retainCamera`, `timeoutSeconds` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): jump to a replay timestamp in milliseconds (including backward jumps) and wait for completion. |
| `replay.exit` | optional `timeoutSeconds` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): leave the open replay and wait until its world unloads. |
| `replay.camera.get` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): read the open replay's free-camera pose (`x`, `y`, `z`, `yaw`, `pitch`, `roll`). |
| `replay.camera.set` | `x`, `y`, `z`, optional `yaw`, `pitch`, `roll` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): move the open replay's free camera. |
| `replay.skins.list` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): list custom skins in the ReplayMod skin library folder. |
| `replay.cast.get` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): read the open replay's cast and tab-list players. |
| `replay.cast.set` | `uuid`, `name`, optional `skin`, `nameTag` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): remap a recorded player's display name, skin, and name-tag visibility. |
| `replay.cast.remove` | `uuid` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): remove a recorded player UUID from the open replay's cast. |
| `actor.list` | none | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): list scripted actor players on the integrated server with pose, health, mode, task, and gaze. |
| `actor.spawn` | `name`, optional `x`, `y`, `z`, `yaw`, `pitch`, `gameMode` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): spawn a scripted actor player in the hosted singleplayer/LAN world. |
| `actor.remove` | optional `name`, `all` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): log out one actor (`name`) or every actor (`all=true`). |
| `actor.move` | `name`, `path`, optional `gait`, `wait`, `timeoutSeconds` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): walk an actor through semicolon-separated waypoints (`path`) at `walk`/`sprint`/`sneak` (`gait`) with step-up and jumping. |
| `actor.stop` | `name` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): stop an actor's active movement. |
| `actor.look` | `name`, optional `yaw`, `pitch`, `x`, `y`, `z`, `uuid`, `clear`, `turnDegreesPerTick` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): point an actor's gaze at yaw/pitch, coordinates, or entity UUID, or reset it to travel direction (`clear=true`). |
| `actor.equip` | `name`, `slot`, `item`, optional `count` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): equip an item in an actor's `mainhand`/`offhand`/`head`/`chest`/`legs`/`feet` slot. |
| `actor.swing` | `name`, optional `hand` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): swing an actor's `main` or `off` arm. |
| `actor.use` | `name`, optional `hand`, `x`, `y`, `z`, `face` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): use the actor's held item or right-click a block face. |
| `actor.attack` | `name`, `uuid` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): attack a target entity UUID as an actor with the held item. |
| `actor.pose` | `name`, optional `sneak`, `ride`, `dismount` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): make an actor crouch/stand (`sneak`), ride an entity UUID (`ride`), or dismount (`dismount`). |
| `actor.chat` | `name`, `message` | Root only ([`REPLAYMOD.md`](../REPLAYMOD.md)): send a chat message as an actor. |
| `vault.status` | none | Root only ([`VAULT.md`](../VAULT.md)): report Vault Hunters adapter availability, version, capabilities, and active vault ID. |
| `vault.state` | optional `integrated` | Root only ([`VAULT.md`](../VAULT.md)): read synced active vault state (level, theme, clock, modifiers, objective tree, cake, region, live stats). |
| `vault.cake` | none | Root only ([`VAULT.md`](../VAULT.md)): read cake objective position, count, target, pending region (multi-tick generation builds), and ready/generating/complete state. |
| `vault.room.scan` | optional `regionX`, `regionZ`, `radiusRegions`, `limit`, `kinds` | Root only ([`VAULT.md`](../VAULT.md)): scan loaded chunks of a vault region for chests, spawners, doors, pylons, monoliths, cakes, crates, and coins. |
| `vault.modifiers.available` | optional `filter`, `offset`, `limit` | Root only ([`VAULT.md`](../VAULT.md)): page registered Vault Hunters modifier IDs. |
| `vault.template_cache` | optional `limit` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): summarize the vault's room template cache. |
| `vault.time.add` | `seconds` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): add or subtract vault clock seconds (non-zero integer; never below zero). |
| `vault.time.set` | `seconds` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): set vault remaining time in seconds directly. |
| `vault.time.hold` | `enabled` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): hold the vault clock paused every server tick until released or the vault ends. |
| `vault.modifier.add` | `id`, optional `stacks`, `display` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): add stacks of a registered vault modifier on the next server tick. |
| `vault.modifier.remove` | `id`, optional `stacks` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): expire newest active entries of a vault modifier. |
| `vault.objective.complete` | none | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): satisfy the top-level vault objective gate so reward/victory children run. |
| `vault.exit` | optional `complete` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): record completion (`complete=true` COMPLETED, `false` BAILED) and exit the vault without reward crate. |
| `vault.claim_summaries` | optional `quietTicks`, `timeoutTicks` | Root only ([`VAULT.md`](../VAULT.md)): claim all queued Vault Hunters run-summary screens (`VaultEndScreen`). |
| `vault.teleport` | `target`, optional `x`, `y`, `z`, `regionX`, `regionZ` | Root only, singleplayer ([`VAULT.md`](../VAULT.md)): teleport within the vault (`target`: `cake`/`start`/`pos`/`region`). |
| `vault.portal.enter` | optional `build`, `giveCrystal`, `timeoutTicks` | Root only ([`VAULT.md`](../VAULT.md)): build/use a vault portal frame, apply a vault crystal, and wait for vault entry. |

Direction for `world.walk.cardinal` must be one of `north`, `east`, `south`, or
`west`. Default block/entity result limit is 256. Default stable-frame values are
33.4 ms maximum, 20 consecutive frames, and 1,200 timeout ticks. For exact argument
bounds and defaults on any action, query `GET /v1/actions/{name}` on the running client
(or `scripts/cma-cli.ps1 schema -Action <name> -InstanceName '<name>'`); see also
[`05-observations-and-world-recipes.md`](05-observations-and-world-recipes.md),
[`docs/REPLAYMOD.md`](../REPLAYMOD.md), and [`docs/VAULT.md`](../VAULT.md).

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
[section 9.5](#95-complete-scenario-action-catalog) and `/v1/actions/{name}` on the running client.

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

For a retained multi-instance Prism campaign, pass a manifest JSON (`-ManifestPath`) to
`scripts/benchmark/Invoke-CmaFourPackCampaign.ps1` and follow
`docs/FOUR_PACK_BENCHMARK_CAMPAIGN.md`. That runner supports paired `compare-exact`
comparisons as well as `-FlightOnly` runs, uses the manifest-pinned CMA JAR by default
(overridable with `-CmaJar`, `-BenchmarkJar`, and `-PrismRoot`), pre-generates the
configured chunk radius, resumes from atomic state, enforces foreground focus, temporarily
isolates shaders/DH, and retains exact results and supporting logs.

After the plan completes, query `GET /v1/artifacts?category=benchmarks` or use:

```powershell
.\scripts\cma-cli.ps1 artifacts -Category benchmarks -Limit 20
.\scripts\cma-cli.ps1 artifact -ArtifactId '<64-hex-id>' -OutputPath '.\result.json'
```

For a configuration matrix, duplicate `benchmark.run` steps with unique profile
names and explicit shader/DH/render settings before each run. Do not run Spark in
the same step as an FPS comparison. Use `mode=diagnose` as a separate follow-up
when Java CPU attribution is needed.
