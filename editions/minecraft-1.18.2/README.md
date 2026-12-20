# CMA 1.18.2 edition (Fabric)

A standalone Java 17 Fabric edition with the same protocol v1 loopback bridge and shared 123-action
base catalog as the other standalone editions (`editions/minecraft-26.1` adds `+ui.hover` for 124). The repository root remains the separate Forge 1.18.2 build.
The bridge uses the same token, settings file, result fields, action queue, native plans and
observation routes. It starts disabled and accepts authenticated loopback requests only.

## Layout and shared code

- `common/` contains the 1.18.2 Minecraft adapters, action implementations, services and mixins.
- `fabric/` wires the shared `CmaClientCore` to client ticks, lifecycle events and client commands.
  Optional configuration factories use Mod Menu 3.2.5's public API and a presence-checked provider.
- `sharedProtocolSources` compiles protocol types directly from the root Forge sources.
- `sharedEditionSources` and `sharedEditionTests` compile unchanged Java 17-compatible classes
  directly from the 26.1 edition. The unchanged renderer-settings adapter is filtered separately
  from its `common/src/mc26.1` directory. Local ports keep the same packages and class names.
- The six mixin configurations use Java 17 compatibility and Loom's `cma.refmap.json`. Chat and
  action-bar capture use vanilla mixins because Fabric 1.18.2 has no client message receive event.

## Build

Use a Java 17 JDK:

```bash
cd editions/minecraft-1.18.2
./gradlew clean buildAll --parallel --max-workers=16
```

On Windows use `gradlew.bat`. `buildAll` builds and tests `:fabric`, including Loom's remapped
production jar under `fabric/build/libs`. Install the remapped jar. Defaults match
`versions/1.18.2.properties`; profile tooling passes values as Gradle `-Pkey=value` arguments.
The build uses official Mojang mappings, Loom 1.6.12, Gradle 8.6 and `-Xlint:all -Werror`.
Mod Menu is an optional compile-only dependency from its public Maven repository.

`verifySharedProtocolSources`, `verifySharedEditionSources` and `verifySharedEditionTests`
fail if a listed source moves or disappears. Share unchanged classes explicitly rather than
copying them. Version-specific code belongs in this edition; do not import an unfiltered source
directory from another Minecraft version.

## Configure an instance

Use the same `config/cma/cma-client.toml` keys as the Forge edition. The file is created with the
bridge disabled. For an isolated QA instance:

```toml
[bridge]
	enabled = true
	autoArmOnStart = true
	port = 47661
	allowMultiplayerControl = false
```

Give every client its own port when several run at once (for example Fabric 47661 and another client
47662). Register each game root so audits and screenshots go to the shadow workspace:

```powershell
./scripts/history/Register-CmaInstanceHistory.ps1 -GameRoot '<game root>'
```

Local Fabric commands: `/cma bridge status|start|stop|arm|disarm|token rotate` and `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.

## Drive it

```powershell
./scripts/cma-cli.ps1 ready -BaseUrl 'http://127.0.0.1:47661' -TokenFile '<game root>/config/cma/bridge-token.txt'
./scripts/cma-cli.ps1 invoke -Action screen.enter_world -ArgumentsJson '{"folderId":"Testing"}' -Compact -BaseUrl ... -TokenFile ...
```

`GET /v1/actions?index=true` is the authoritative action list (123 actions; the Forge 1.18.2 root build has 193).
`scripts/cma-edition-parity.ps1` lists the difference. Ported with the Forge contracts (tier 1):

| Area | Actions |
| --- | --- |
| State | `agent.context`, `state.full` (player `x`/`y`/`z` as on Forge, plus `position`/`blockPos`), `state.chat`, `state.players` |
| Communication | `message`, `command`, `chat` |
| View and movement | `look`, `teleport`, `teleport.safe`, `move` (stops with a `reason`), `world.look`, `world.turn`, `world.walk.cardinal`, `world.walk.forward` |
| Waits and asserts | `wait`, `wait.world`, `wait.screen`, `wait.chunks`, `wait.stable_frames`, `assert.mod`, `assert.dimension`, `assert.screen`, `assert.not_frozen` |
| Observations | `observe.capture` (`source` world or window), `observe.status`, `observe.heartbeat`, `observe.sounds`, `observe.particles`, `observe.click`, `observe.click_current`, `observe.click_text`, `observe.hover_capture`, `screenshot`; `/v1/observations/latest` and `/latest/image` |
| Native plans | `/v1/plans` submit, status, events, cancel, list (`cma-native-plan.ps1`, including `commands`) |
| Benchmarks | `benchmark.preflight`, `benchmark.configure`, `benchmark.run`, `benchmark.status`, `benchmark.abort` |
| Client | `client.hud`, `client.resize`, `client.disconnect`, `client.quit`, `client.fullscreen`, `client.render_distance`, `client.gui_scale`, `client.video_settings`, `client.reload_resources` |
| Input | `key.press`, `key.release`, `key.tap`, `key.release_all`, `key.raw`, `mouse.scroll`, `input.apply`, `input.pulse`, `input.catalog`, `input.bindings`, `input.conflicts`, `input.recent`, `input.trace`, `window.pointer`, `window.button`, `window.click`, `window.scroll`, `window.key`, `window.type`, `window.release` |
| Inventory and recipes | `inventory.inspect`, `inventory.tooltip`, `inventory.select`, `inventory.click`, `recipe.search`, `recipe.plan`, `recipe.craft` (integrated-server RecipeManager in singleplayer, unlocked client RecipeManager recipes on servers; the result names the source) |
| Baritone | `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status` |
| World | `world.inspect.block`, `world.inspect.ticks`, `world.pick_block`, `world.inspect.blocks`, `world.inspect.crosshair`, `world.inspect.entities`, `world.aim.block`, `world.aim.point`, `world.aim.entity`, `world.use.block`, `world.use.entity`, `world.attack.entity`, `world.mine.block`, `world.find.nearest`, `world.find.connected`, `world.checkpoint.save`/`list`/`return`/`delete`/`clear` (checkpoints last for the session), `world.harvest.tree` |
| Screens | `screen.enter_world`, `screen.worlds`, `screen.open_world`, `screen.create_world`, `screen.servers`, `screen.join_server`, `screen.connect`, `screen.respawn`, `screen.open_pause_menu`, `screen.open_mod_config` (Fabric through Mod Menu when installed), `screen.close`, `screen.inspect`, `screen.creative_tab`, `ui.click`, `ui.scroll` (with `modifiers`), `ui.key`, `ui.type`, `ui.replace_text`, `ui.gesture` |
| Tasks and diagnostics | `task.begin`, `task.status`, `task.complete`, `task.abort`, `diagnostics.snapshot`, `diagnostics.threads`, `diagnostics.marker`, `diagnostics.bundle`, `render.status` |

Not yet in this edition (tier 2, mod integrations and root-only helpers): `world.inspect.box`, ReplayMod
(`replay.*`, `actor.*`), `clipboard.*`, JEI (`jei.*`), shaders (`shader.*`, `assert.shader`), Distant
Horizons (`dh.*`, `assert.dh`), Spark profiling (`profile.*`), `defense.*`,
and the Vault Hunters actions (`vault.*`). Background control leases (`/v1/control`) return HTTP 503.

## Baritone

- **Embedded runtime:** Nests the unmodified official `cabaletta/baritone` `v1.8.6` Fabric release (`kind: "release"`, commit `1d090d42`, `baritone-unoptimized-fabric-1.8.6.jar`), pure Java under LGPL-3.0-or-later with no native code (see [`third_party/baritone/NOTICE.md`](../../third_party/baritone/NOTICE.md)).
- **Actions (6):** `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status`, `world.checkpoint.return`, and `world.harvest.tree` (`world.harvest.tree` uses `focusRequirement: "none"` on editions vs `"focused"` on root). Because the edition action queue runs sequentially, `baritone.status` reports state between actions; use `/cma baritone status` to inspect an in-flight navigation synchronously on the client thread.
- **Commands:** `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.
- **Configuration (`[baritone]` in `config/cma/cma-client.toml`):** Non-destructive defaults: `enabled = true`, `allowBreak = false`, `allowPlace = false`, `allowInventory = false`, `allowWaterBucketFall = false`, `allowPortals = false`, `chatCommands = false`, `renderPath = false`, `renderGoal = false`, `navigationTimeoutTicks = 12000` (`20..144000`). Call `baritone.policy` to reload `[baritone]` edits from disk and reapply policy without restarting the client.
- **Always-loaded runtime & lockdown:** Baritone is always loaded as a nested mod (Fabric mod ID `baritone`; Forge/NeoForge editions advertise `baritoe` in the mod list sent to servers), and its mixins remain loaded even when the bridge is off or `[baritone] enabled = false`. Setting `enabled = false` keeps Baritone unconditionally locked down (chat/prefix control and all destructive/render flags forced off) without unloading it.
- **Single-runtime rule:** Never install a second standalone Baritone or Meteor JAR alongside CMA in `mods/`. CMA checks both pinned and measured runtime provenance and fails closed on duplicate or mismatched runtimes.

Edition differences: `screen.create_world` accepts survival, creative, adventure and hardcore.
`screen.enter_world` and `screen.open_world` take `confirmExperimental` (default true) and answer the experimental load warning
of an existing world ("I know what I'm doing!", no backup); the result reports `experimentalConfirmed`.
Hardcore forces survival, hard difficulty and cheats off. World creation uses the same vanilla
`Minecraft.createLevel` route as the root Forge 1.18.2 edition and returns immediately after the
request; follow it with `wait.world`.

Recipes use 1.18.2's `RecipeManager` and `Recipe<?>`. Singleplayer can inspect all loaded recipes;
multiplayer is restricted to unlocked client recipes. Exact resource recipe IDs are available in
both cases. `displayId` is an edition-local index into the sorted recipe catalog, not a network
display ID. Item stacks expose legacy NBT through the existing `hasTag`, `nbtSnbt` and `nbt` fields.
Creative tab IDs refer to the twelve vanilla 1.18.2 tabs and select page zero.

Behaviour notes:

- "Pause on Lost Focus" is always off: every client tick switches it off again (and saves
  `options.txt`) if it was on, so a controlled client keeps running while another window, such as a
  second test client, has focus.
- `world.inspect.crosshair`, `world.aim.block` and `world.use.block` target exactly like the game
  crosshair (`GameRenderer.pick` and `Minecraft.hitResult`): an entity in the way is the target, and mods that
  retarget the crosshair (for example to content drawn below its own block) are respected.
- `world.aim.block` aims at the block's real shape, so slabs and lowered paths are hit on their
  actual faces. `face` and `verticalFraction` select an exact point; 0.75 on a side face targets
  the upper half, where a slab item places a top slab.
- `world.use.block` places or uses the held item against the verified crosshair block. It reports
  the clicked and adjacent block states after `settleTicks`.
- Server command feedback arrives before the matching block update, and a teleport ends before its
  destination chunks load. Aiming and mining retry for up to 100 ticks, so a block placed by
  `/setblock`, or a target right after a long teleport, is still found.
- `command` fails on red feedback. A command with no feedback fails unless `allowUnverified` is true.
- `key.press key.attack` holds the attack button like a physical mouse button, including in an
  unfocused window: while CMA holds that mapping, vanilla's "mouse grabbed" check for continuing an
  attack passes. Move the crosshair with `world.look` while holding to test sweep mining, and end
  with `key.release` or `key.release_all`.
- `wait.chunks` waits for `LevelRenderer.hasRenderedAllChunks()`. Use it before screenshots after
  teleports or large block changes.
- `state.chat` messages carry a `kind`: `chat` (player chat), `game` (system and action-bar messages
  captured from vanilla chat packets), or
  `display` (text added straight to the chat or action bar: `/title ... actionbar`, F3 debug feedback,
  game-event notices and mods writing to the chat component). `overlay` is true for action-bar text.
  A `display` action-bar text repeated unchanged is recorded once. The feed keeps the newest 1024
  messages.

