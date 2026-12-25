# CMA 26.x edition (Fabric, Forge and NeoForge)

Minecraft 26.1.2, 26.2, 26.3, 26.4 and 26.4.1 client mods for Fabric, Forge and NeoForge that speak the same protocol v1
loopback bridge as the 1.18.2 Forge edition. The goal is full parity with the Forge edition: the core
test harness (tier 1) is ported with the Forge action contracts, so repository scripts such as
`scripts/cma-cli.ps1`, `cma-native-plan.ps1`, `cma-fast-session.ps1` and `cma-new-world.ps1` work
unchanged against every loader. Mod integrations (tier 2) follow.

It is a separate, standalone Gradle build; the root Forge build does not include it.

## Layout

- `common/` holds every action, the bridge, configuration, the action queue and the unit tests.
  `CmaClientCore` wires them together; `EditionPlatform` is the small loader-specific surface
  (game directory, mod lookup, creative tab selection).
- `fabric/` is the Fabric launcher (`CmaFabricClient`) and `fabric.mod.json`.
- `forge/` is the Forge launcher (`CmaForgeClient`, built with ForgeGradle 7), `mods.toml` (client-only) and
  one accessor mixin, because Forge keeps creative tab pages and tab selection private. Forge 26 runs on
  Mojang names, so the mixins need no refmap; the Mixin configs are listed in the jar manifest
  (`MixinConfigs`), which is how Forge discovers them. The launcher hooks Forge's EventBus 7 buses:
  `TickEvent.ClientTickEvent` (the first tick starts the bridge, standing in for "client started"),
  `SystemMessageReceivedEvent` and `ClientChatReceivedEvent` for the chat feed, `RegisterClientCommandsEvent`
  for the `/cma` commands and `GameShuttingDownEvent` (posted by `Minecraft.stop()`) for shutdown.
- `neoforge/` is the NeoForge launcher (`CmaNeoForgeClient`), `neoforge.mods.toml`, and one accessor
  mixin, because NeoForge keeps creative tab pages and tab selection private.
- The token store, event log, artifact store, bridge settings and result records are compiled from
  the Forge edition's sources (`build.gradle` lists them). They do not touch Minecraft and define
  the wire formats. If one of them moves, the `verifySharedProtocolSources` task fails the build.

## Keeping up with the Forge edition

Fixes to the Forge edition reach this edition only through the shared sources above; everything
else is ported by hand. After merging upstream changes, list what needs a port:

```powershell
./scripts/cma-edition-parity.ps1 -CommitRange '<merge commit>^1..<merge commit>^2'
```

The JSON report compares the Forge and edition action lists and classifies every commit in the range
that changed `src/main/java`: `port-candidate` (touches an action this edition also has), `review`
(no recognised action), `forge-only`, or `automatic` (only shared sources). Action names come from the
changed code and the commit message.

Share on port: when a port needs a Forge class that does not touch Minecraft (for example
`RawKeyNames` for `key.raw`), add it to `sharedProtocolSources` instead of copying it, so later fixes to
it arrive automatically. Do not share classes the edition does not use yet.

## Build

```bash
cd editions/minecraft-26.1
./gradlew clean buildAll
```

The jars are `fabric/build/libs/CodexMinecraftAugment-fabric-26.1.2-<version>.jar`,
`forge/build/libs/CodexMinecraftAugment-forge-26.1.2-<version>.jar` and
`neoforge/build/libs/CodexMinecraftAugment-neoforge-26.1.2-<version>.jar`. Minecraft 26.1 is
unobfuscated, so each jar runs both in its loader's dev run (`<project>/<loader>/run/mods/`) and in a
normal instance. The unit tests run with the Fabric build.

### Minecraft 26.2, 26.3, 26.4, 26.4.1 and other versions

Build any supported version with the repository script (builds `fabric`, `forge`, `neoforge`, or `all`):

```powershell
pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion 26.2 [-Loader all|fabric|forge|neoforge] [-OutputDirectory <dir>]
# jars are also copied to <repository>/build/editions/26.2/, so building 26.3 next does not remove them
```

or pass the profile's values to Gradle yourself (each `versions/<version>.properties` line becomes a `-P` property):

```bash
./gradlew clean buildAll -Pminecraft_version=26.4.1 -Pjava_version=25 -Ploaders=fabric,forge,neoforge \
  -Pfabric_loader_version=0.20.1 -Pfabric_api_version=0.170.1+26.4.1 -Pfabric_loom_version=1.20.2 \
  -Pforge_version=26.4.1-68.0.2 -Pneoforge_version=26.4.1.5-beta -Pforgegradle_version=7.0.42 \
  -Pmoddevgradle_version=2.0.151 -Pmodmenu_version=22.0.0-rc.3 \
  -Pbaritone_version=1.21.0+cma.src.85d16b1 -Pmod_version=0.3.34
```

Every profile declares `java_version` (25) and `loaders` (a comma-separated list of `fabric`, `forge`, `neoforge`).
`settings.gradle` includes only those loader projects, and `buildAll` builds exactly that set. When no `loaders`
property is supplied the settings include all three. `gradle.properties` is the Minecraft 26.1.2 profile; Forge
builds for 26.1.2 (64.1.3), 26.2 (65.1.3), 26.3 (66.0.10), 26.4 (67.0.5) and 26.4.1 (68.0.2) from the same sources.

Each version's Minecraft, Fabric loader, Fabric API, Forge, ForgeGradle, NeoForge, ModDevGradle, Baritone and mod versions live in
`versions/<minecraft version>.properties` (`26.1.2`, `26.2`, `26.3`, `26.4`, `26.4.1`); add a file there for a new version. The script
passes every value of the profile (Gradle configures the selected loader subprojects even for a one-loader build), runs
on a Java 25 JDK (`JAVA_HOME_25`, or one found under the usual install folders; the machine default may be
Java 17), uses a CMA-only Gradle user home in the shadow workspace (another idle Gradle daemon can
hold the shared `~/.gradle` journal lock; `-SharedGradleHome` opts out) and prints the jar paths and SHA-256.
NeoForge 26.2 needs ModDevGradle 2.0.148 or newer; 2.0.143 fails recompiling Minecraft 26.2.

Client APIs that moved between versions (screen, overlay, HUD, chat, main render target, rendered
section count, swinging, windowing and raw input) are reached through the adapter classes `ClientCompat`,
`ClientSettingsCompat`, `ObservationCompat`, `WindowCompat` and `WindowEvents`, plus the adapter-owned mixins
that hook `InputConstants`. The build selects `common/src/mc<major.minor>` when it exists, otherwise the newest
adapter directory no newer than the target version. Minecraft 26.1.x uses `mc26.1`, 26.2 uses `mc26.2`, 26.3
uses `mc26.3`, and 26.4 / 26.4.1 use `mc26.4` when present (falling back to `mc26.3`), for every selected loader.

Minecraft 26.3 replaced GLFW with SDL3 and moved the OpenGL backend into `renderpearl`. The action contract does
not change: `mc26.3` keeps GLFW key codes, GLFW modifier bits and zero-based mouse buttons as arguments and converts
them to SDL scancodes, SDL key modifiers and one-based SDL buttons (`WindowCompat`). The `window.*` actions deliver
through the client's input handlers, because SDL has no per-window callbacks to wrap. A GLFW key with no SDL
scancode is refused. The optional Axiom ImGui GLFW polling hooks do not exist on 26.3.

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

Give every client its own port when several run at once (for example Fabric 47661 and NeoForge
47662). Register each game root so audits and screenshots go to the shadow workspace:

```powershell
./scripts/history/Register-CmaInstanceHistory.ps1 -GameRoot '<game root>'
```

Local commands on all loaders: `/cma bridge status|start|stop|arm|disarm|token rotate` and `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.

## Drive it

```powershell
./scripts/cma-cli.ps1 ready -BaseUrl 'http://127.0.0.1:47661' -TokenFile '<game root>/config/cma/bridge-token.txt'
./scripts/cma-cli.ps1 invoke -Action screen.enter_world -ArgumentsJson '{"folderId":"Testing"}' -Compact -BaseUrl ... -TokenFile ...
```

`GET /v1/actions?index=true` is the authoritative action list (124 actions; the Forge 1.18.2 root build has 193).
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
| Inventory and recipes | `inventory.inspect`, `inventory.tooltip`, `inventory.select`, `inventory.click`, `recipe.search`, `recipe.plan`, `recipe.craft` (integrated-server RecipeManager in singleplayer, client recipe displays on servers; the result names the source) |
| Baritone | `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status` |
| World | `world.inspect.block`, `world.inspect.ticks`, `world.pick_block`, `world.inspect.blocks`, `world.inspect.crosshair`, `world.inspect.entities`, `world.aim.block`, `world.aim.point`, `world.aim.entity`, `world.use.block`, `world.use.entity`, `world.attack.entity`, `world.mine.block`, `world.find.nearest`, `world.find.connected`, `world.checkpoint.save`/`list`/`return`/`delete`/`clear` (checkpoints last for the session), `world.harvest.tree` |
| Screens | `screen.enter_world`, `screen.worlds`, `screen.open_world`, `screen.create_world`, `screen.servers`, `screen.join_server`, `screen.connect`, `screen.respawn`, `screen.open_pause_menu`, `screen.open_mod_config` (NeoForge and Forge config factories; Fabric through Mod Menu when installed), `screen.close`, `screen.inspect`, `screen.creative_tab`, `ui.click`, `ui.hover` (holds a GUI-scaled cursor so hover states and tooltips render; `clear=true` releases it), `ui.scroll` (with `modifiers`), `ui.key`, `ui.type`, `ui.replace_text`, `ui.gesture` |
| Tasks and diagnostics | `task.begin`, `task.status`, `task.complete`, `task.abort`, `diagnostics.snapshot`, `diagnostics.threads`, `diagnostics.marker`, `diagnostics.bundle`, `render.status` |

Not yet in this edition (tier 2, mod integrations and root-only helpers): `world.inspect.box`, ReplayMod
(`replay.*`, `actor.*`), `clipboard.*`, JEI (`jei.*`), shaders (`shader.*`, `assert.shader`), Distant
Horizons (`dh.*`, `assert.dh`), Spark profiling (`profile.*`), `defense.*`,
and the Vault Hunters actions (`vault.*`). Background control leases (`/v1/control`) return HTTP 503.

## Baritone

- **Embedded runtimes:** Every `26.x` loader build nests a custom source-built pure-Java LGPL-3.0-or-later `baritone-unoptimized-<loader>` runtime (`kind: "source-build"`, unmodified, using Baritone's in-tree pure-Java `#5117` elytra pathfinder and excluding `dev.babbaj:nether-pathfinder` native code; see [`third_party/baritone/NOTICE.md`](../../third_party/baritone/NOTICE.md)):
  - `26.1.2`: `cabaletta/baritone` branch `26.1`, commit `ea39f87a` (`1.18.0+cma.src.ea39f87`)
  - `26.2`: `cabaletta/baritone` branch `26.2`, commit `8503cbfe` (`1.19.0+cma.src.8503cbf`)
  - `26.3`: `cabaletta/baritone` branch `26.3`, commit `5bb372ef` (`1.20.0+cma.src.5bb372e`)
  - `26.4` / `26.4.1`: `MMZaini/baritone` branch `26.4`, commit `85d16b1169ea4889ece8f2d290a66d2ae3fd5b8f` (`1.21.0+cma.src.85d16b1`; corresponding-source upstream PR: `https://github.com/cabaletta/baritone/pull/5199`)
- **Verification scope:** `26.2` and `26.3` (Fabric, Forge, NeoForge) passed full live Prism in-game verification; `26.4` (Fabric `0.20.1` + `0.169.4+26.4`, Forge `67.0.8` [built against `67.0.5`], NeoForge `26.4.0.34-beta`) and `26.4.1` (Fabric `0.20.1` + `0.170.1+26.4.1`, Forge `68.0.2`, NeoForge `26.4.1.5-beta`) passed live Prism in-game smoke verification (`FINAL_MC_JVMS=0`); `26.1.2` (Fabric, Forge, NeoForge) is build-and-package verified (no local Prism loader instance on the test machine).
- **Actions (6):** `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status`, `world.checkpoint.return`, and `world.harvest.tree` (`world.harvest.tree` uses `focusRequirement: "none"` on editions vs `"focused"` on root). Because the edition action queue runs sequentially, `baritone.status` reports state between actions; use `/cma baritone status` to inspect an in-flight navigation synchronously on the client thread.
- **Commands:** `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.
- **Configuration (`[baritone]` in `config/cma/cma-client.toml`):** Non-destructive defaults: `enabled = true`, `allowBreak = false`, `allowPlace = false`, `allowInventory = false`, `allowWaterBucketFall = false`, `allowPortals = false`, `chatCommands = false`, `renderPath = false`, `renderGoal = false`, `navigationTimeoutTicks = 12000` (`20..144000`). Call `baritone.policy` to reload `[baritone]` edits from disk and reapply policy without restarting the client.
- **Always-loaded runtime & lockdown:** Baritone is always loaded as a nested mod (Forge and NeoForge advertise mod ID `baritoe` in the mod list sent to servers; Fabric uses `baritone`), and its mixins remain loaded even when the bridge is off or `[baritone] enabled = false`. Setting `enabled = false` keeps Baritone unconditionally locked down (chat/prefix control and all destructive/render flags forced off) without unloading it.
- **Single-runtime rule:** Never install a second standalone Baritone or Meteor JAR alongside CMA in `mods/`. CMA checks both pinned and measured runtime provenance and fails closed on duplicate or mismatched runtimes.

Edition differences: `screen.create_world` accepts `gameMode` survival or creative only (the 26.x Create World
screen has no adventure or spectator; create the world, then use `/gamemode`). On servers, `recipe.*` sees only
the recipe displays the server sent, so exact recipe ids are unavailable there. `screen.create_world` presses Yes on
the experimental-settings warning that mod worldgen can raise (`confirmExperimental`, default true; the result reports
`experimentalConfirmed`). `screen.enter_world` and `screen.open_world` take the same argument for the
experimental load warning of an existing world ("I know what I'm doing!", no backup).

Behaviour notes:

- `ui.hover` accepts GUI-scaled `x`/`y` and holds a virtual pointer for screenshot tooltips. It releases on
  screen/epoch change, reset, cancel, `key.release_all` or `clear=true`. `ui.gesture` takes priority while active.
  No OS cursor movement occurs. This action is shared by the 26.1.2, 26.2, 26.3, 26.4 and 26.4.1 profiles.

- "Pause on Lost Focus" is always off: every client tick switches it off again (and saves
  `options.txt`) if it was on, so a controlled client keeps running while another window, such as a
  second test client, has focus.
- `world.inspect.crosshair`, `world.aim.block` and `world.use.block` target exactly like the game
  crosshair (`LocalPlayer.raycastHitResult`): an entity in the way is the target, and mods that
  retarget the crosshair (for example to content drawn below its own block) are respected.
- `world.aim.block` aims at the block's real shape, so slabs and lowered paths are hit on their
  actual faces. `face` and `verticalFraction` select an exact point; 0.75 on a side face targets
  the upper half, where a slab item places a top slab.
- `world.use.block` places or uses the held item against the verified crosshair block. It reports
  the clicked and adjacent block states after `settleTicks`.
- Server command feedback arrives before the matching block update, and a teleport ends before its
  destination chunks load. Aiming and mining retry for up to 100 ticks, so a block placed by
  `/setblock`, or a target right after a long teleport, is still found.
- `ui.hover x y` holds a GUI-scaled cursor for the open screen: rendering reads it instead of the OS
  pointer, so container slot tooltips and widget hover states show up in the next `screenshot`. The real
  pointer never moves. The hold ends when the screen changes, on reset, cancel or `key.release_all`, or with
  `ui.hover clear=true`.
- `command` fails on red feedback. A command with no feedback fails unless `allowUnverified` is true.
- `key.press key.attack` holds the attack button like a physical mouse button, including in an
  unfocused window: while CMA holds that mapping, vanilla's "mouse grabbed" check for continuing an
  attack passes. Move the crosshair with `world.look` while holding to test sweep mining, and end
  with `key.release` or `key.release_all`.
- `wait.chunks` waits for `LevelRenderer.hasRenderedAllSections()`. Use it before screenshots after
  teleports or large block changes.
- `state.chat` messages carry a `kind`: `chat` (player chat), `game` (system and action-bar messages
  handled by the chat listener, including `sendSystemMessage`/`sendOverlayMessage` from mods), or
  `display` (text added straight to the chat or action bar: `/title ... actionbar`, F3 debug feedback,
  game-event notices and mods writing to the chat component). `overlay` is true for action-bar text.
  A `display` action-bar text repeated unchanged is recorded once. The feed keeps the newest 1024
  messages.

## Side-by-side loader comparison

`scripts/cma-side-by-side.ps1` runs one step file on several clients in lockstep, normalises each
result and reports every field that differs:

```powershell
./scripts/cma-side-by-side.ps1 `
  -Client 'fabric|<fabric game root>/config/cma/bridge-token.txt|http://127.0.0.1:47661', `
          'neoforge|<neoforge game root>/config/cma/bridge-token.txt|http://127.0.0.1:47662' `
  -StepsPath plan.json -OutputDirectory <shadow-workspace dir> -ContinueOnMismatch
```

A step is `{"name", "action", "arguments", "timeoutTicks", "compare", "ignore"}`. `compare` is
`data` (default, the whole normalised result), `status`, `none`, or a list of result fields such as
`["adjacentAfter.id", "adjacentAfter.properties"]`. Hashes, tick counts, file names, chat cursors,
UUIDs, player names and the edition label are ignored by default; `ignore` adds leaf names or
dotted paths. Screenshot steps download each client's PNG into the output directory. The JSON
report exits with code 2 when any step differs.

For meaningful comparisons give both clients a copy of the same save, freeze `random_tick_speed`
while building, and compare end states rather than one-tick snapshots of scheduled behaviour such
as falling blocks. Screenshots still differ by each run's own video settings (clouds, brightness,
renderer options) and by drifting entities.
