# CMA 1.20.4 edition (Fabric, Forge, and NeoForge)

A standalone Minecraft 1.20.4 client-only edition sharing protocol v1 and the shared 128-action edition catalog across Fabric, Forge and NeoForge (`editions/minecraft-26.1` adds `+ui.hover` for 129). The root 1.18.2 build does not include it.

## Layout

- `common/` holds version-dependent actions, input callbacks, recipe lookup and mixins.
- Each loader (`fabric/`, `forge/`, `neoforge/`) provides lifecycle forwarding, client commands, creative-tab selection and config-screen factories.
- `shared-sources.gradle` compiles unchanged 26.1 classes, adapters and tests in place through guarded include lists. The protocol records, stores and settings also remain shared with the root edition.
- Fabric runs the shared and version-specific common tests.
- `versions/1.20.4.properties` records the build profile; defaults in `gradle.properties`
  match it. Every listed shared source and test is guarded by a verification task, so a
  moved or deleted file fails the build instead of silently disappearing from a jar.

## Build

Run Gradle on JDK 21 (Loom 1.11.8 and ModDevGradle 2.0.148 are built for Java 21 bytecode; Gradle 8.14.3 rejects JDK 25) with a Java 17 JDK
available for the toolchain (`-Dorg.gradle.java.installations.paths=<jdk17>,<jdk21>`). All loaders compile Java 17 bytecode
(`--release 17`, `-Xlint:all`, `-Werror`) against Mojang official mappings. Fabric uses Loom's `officialMojangMappings()`,
Forge uses ForgeGradle's `official` mapping channel, and NeoForge uses ModDevGradle's default official mappings.
`cma targets build --mc 1.20.4` and `scripts/cma-edition-build.ps1` select the JDKs automatically.
Dependencies come from public Maven.

```powershell
cd editions/minecraft-1.20.4
./gradlew.bat clean buildAll --parallel --max-workers=2
```

On POSIX use `sh ./gradlew clean buildAll --parallel --max-workers=2`.
`-Ploaders=fabric`, `-Ploaders=forge` or `-Ploaders=neoforge` selects a subset. Profile values can be passed as
`-P<key>=<value>`; `buildAll` forwards the resolved Forge values to the nested build.
The wrapper does not read a profile automatically.

Loom 1.11 and ModDevGradle 2.0.148 use Gradle 8.14; the edition wrapper pins 8.14.3. ForgeGradle 6.0.36 uses its own
Gradle 8.8 wrapper to avoid coupling its Gradle compatibility and plugin classpath to
Loom. The root `buildForge` task invokes that wrapper, including `clean`
when root `clean` is requested. A direct Forge-only build uses `forge/gradlew.bat clean build`.
The nested build inherits edition defaults and accepts the same `-P` overrides. It runs with its own
Gradle user home, a sibling of the outer one named `<outer home>-forge-nested`, because two Gradle
runtimes sharing one home time out on cache locks (`caches/jars-9`).

Inside a Git checkout, distributable jar filenames include the `.<commitCount>.<shortSha>` build stamp appended to
`mod_version` (for example `CodexMinecraftAugment-<loader>-1.20.4-0.3.0+1.20.4.<commitCount>.<shortSha>.jar`), and
`scripts/cma-edition-build.ps1` copies built jars to `build/editions/1.20.4/`. To inspect the exact expected `jarPath`
and `jarExists` status for each loader (`fabric`, `forge`, `neoforge`), run from the repository root:

```powershell
pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion 1.20.4 -List
```

Use Fabric's remapped jar, not its development jar. Loom generates Fabric refmaps. Forge 1.20.4-49.2.13 still runs
SRG names in production, so its build keeps the Mixin Gradle plugin, `reobfJar`/`reobfJarJar` and the packaged
`cma.refmap.json`. NeoForge 20.4.253 runs on Mojang names, reads `META-INF/mods.toml` (FML 2.0, `loaderVersion="[2,)"`,
`[[mixins]]` entries), strips the `refmap` field from the mixin configs and marks its manifest with `CMA-Loader: neoforge`.
All loaders register the common mixin configurations, plus loader creative-tab accessors where needed.

## Configure an instance

Install the jar for the instance's loader (Fabric, Forge or NeoForge). Fabric requires Fabric API; Mod Menu is optional.
The bridge creates `config/cma/cma-client.toml` with the same 26.1 defaults, disabled initially.
For an isolated automation instance:

```toml
[bridge]
    enabled = true
    autoArmOnStart = true
    port = 47661
    allowMultiplayerControl = false
```

Give each running client a separate port. Register its game root with the root repository's
`scripts/history/Register-CmaInstanceHistory.ps1` so audits and screenshots use the external
runtime directory. The token remains `config/cma/bridge-token.txt`.

Local commands on all loaders: `/cma bridge status|start|stop|arm|disarm|token rotate` and `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.
The bridge binds IPv4 loopback and retains protocol v1 authentication, arming and multiplayer gates.
`GET /v1/actions?index=true` provides the authoritative 128-action schemas.

## Action catalog

| Area | Actions |
| --- | --- |
| State | `agent.context`, `state.full` (player `x`/`y`/`z` as on Forge, plus `position`/`blockPos`), `state.chat`, `state.players` |
| Communication | `message`, `command`, `chat` |
| View and movement | `look`, `teleport`, `teleport.safe`, `move`, `world.look`, `world.turn`, `world.walk.cardinal`, `world.walk.forward` |
| Waits and asserts | `wait`, `wait.world`, `wait.screen`, `wait.chunks`, `wait.stable_frames`, `assert.mod`, `assert.dimension`, `assert.screen`, `assert.not_frozen` |
| Observations | `observe.capture` (`source` world or window), `observe.status`, `observe.heartbeat`, `observe.sounds`, `observe.particles`, `observe.click`, `observe.click_current`, `observe.click_text`, `observe.hover_capture`, `screenshot`; `/v1/observations/latest` and `/latest/image` |
| Native plans | `/v1/plans` submit, status, events, cancel, list (`cma-native-plan.ps1`, including `commands`) |
| Benchmarks | `benchmark.preflight`, `benchmark.configure`, `benchmark.run`, `benchmark.status`, `benchmark.abort` |
| Client | `client.hud`, `client.resize`, `client.gui_scale`, `client.disconnect`, `client.quit`, `client.fullscreen`, `client.render_distance`, `client.video_settings`, `client.reload_resources` |
| Input | `key.press`, `key.release`, `key.tap`, `key.release_all`, `key.raw`, `mouse.scroll`, `input.apply`, `input.pulse`, `input.catalog`, `input.bindings`, `input.conflicts`, `input.recent`, `input.trace`, `window.pointer`, `window.button`, `window.click`, `window.scroll`, `window.key`, `window.type`, `window.release` |
| Inventory and recipes | `inventory.inspect`, `inventory.tooltip`, `inventory.select`, `inventory.click`, `recipe.search`, `recipe.plan`, `recipe.craft` |
| Baritone | `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status` |
| World | `world.inspect.block`, `world.inspect.ticks`, `world.pick_block`, `world.inspect.blocks`, `world.inspect.crosshair`, `world.inspect.entities`, `world.aim.block`, `world.aim.point`, `world.aim.entity`, `world.use.block`, `world.use.entity`, `world.attack.entity`, `world.mine.block`, `world.find.nearest`, `world.find.connected`, `world.checkpoint.save`/`list`/`return`/`delete`/`clear` (checkpoints last for the session), `world.harvest.tree` |
| Screens | `screen.enter_world`, `screen.worlds`, `screen.open_world`, `screen.create_world`, `screen.servers`, `screen.join_server`, `screen.connect`, `screen.respawn`, `screen.open_pause_menu`, `screen.open_mod_config` (Forge and NeoForge `ConfigScreenHandler`; Fabric through Mod Menu when installed), `screen.close`, `screen.inspect`, `screen.creative_tab`, `ui.click`, `ui.scroll` (with `modifiers`), `ui.key`, `ui.type`, `ui.replace_text`, `ui.gesture` |
| Tasks and diagnostics | `task.begin`, `task.status`, `task.complete`, `task.abort`, `diagnostics.snapshot`, `diagnostics.threads`, `diagnostics.marker`, `diagnostics.bundle`, `render.status` |

## 1.20.4 differences and behavior

- `screen.create_world` keeps the 26.1 argument names and accepts survival, creative and hardcore. `confirmExperimental`
  (default true) answers the experimental-settings warning with Yes; the result reports `experimentalConfirmed`.
- `screen.enter_world` and `screen.open_world` take `confirmExperimental` (default true): the experimental load warning of an
  existing world (`selectWorld.backupQuestion.experimental`) is answered with "I know what I'm doing!" (no backup), and the
  result reports `experimentalConfirmed`.
  Hardcore disables cheats as vanilla does. Adventure and spectator require a later `/gamemode`.
- Recipes use `RecipeHolder<?>` (1.20.2+) with the one-parameter `RecipeBookMenu<?>` and legacy NBT item data (components arrive in 1.20.5). Exact recipe IDs, types and serializers are available
  on servers; there are no numeric display IDs. Multiplayer search still covers unlocked recipes.
  Special recipes cannot provide an exact static craft plan.
- GUI actions use raw key, character and mouse callbacks. Modifiers and virtual pointers stay scoped
  to the request; they do not move the desktop cursor. Supplementary text uses UTF-16 character callbacks.
- Crosshair actions refresh `GameRenderer.pick`, including entity occlusion and loader/mod retargeting.
  Aiming retains shape-aware target points and the bounded 100-tick retries after block updates/teleports.
- Pause on Lost Focus is disabled and saved on every tick if necessary. Held attack mappings bypass only
  the mouse-grabbed continuation check while CMA owns attack; release actions and shutdown clean up input.
- Screenshots read back synchronously on the render thread and encode on worker threads. `source=window`
  captures the composited OpenGL back buffer before swapping; `source=world` captures the main render target.
- Chat keeps the latest 1024 messages with chat/game/display kinds and action-bar deduplication.
  Commands retain feedback verification; `allowUnverified` is required when no feedback arrives.
- Native plans retain submit/status/events/cancel/list routes. Background `/v1/control` returns HTTP 503.
- Fabric opens mod config screens through optional Mod Menu. Forge and NeoForge use `ConfigScreenHandler`. All loaders select and verify creative tabs and their pages.
- Vault Hunters, JEI, shaders, Distant Horizons and Spark integrations are not included.

## Baritone

- **Embedded runtime:** Nests a custom source-built pure-Java LGPL-3.0-or-later `baritone-unoptimized-<loader>` runtime (`kind: "source-build"`, `cabaletta/baritone` branch `1.20.4`, commit `8269aab8`, version `1.10.7+cma.src.8269aab`, modified by CMA with tracked patch `1.20.4-exclude-nether-pathfinder` to exclude unlicensed `dev.babbaj:nether-pathfinder` native code and fall back cleanly to `NullElytraProcess`; see [`third_party/baritone/NOTICE.md`](../../third_party/baritone/NOTICE.md)).
- **Actions (6):** `baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status`, `world.checkpoint.return`, and `world.harvest.tree` (`world.harvest.tree` uses `focusRequirement: "none"` on editions vs `"focused"` on root). Because the edition action queue runs sequentially, `baritone.status` reports state between actions; use `/cma baritone status` to inspect an in-flight navigation synchronously on the client thread.
- **Commands:** `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.
- **Configuration (`[baritone]` in `config/cma/cma-client.toml`):** Non-destructive defaults: `enabled = true`, `allowBreak = false`, `allowPlace = false`, `allowInventory = false`, `allowWaterBucketFall = false`, `allowPortals = false`, `chatCommands = false`, `renderPath = false`, `renderGoal = false`, `navigationTimeoutTicks = 12000` (`20..144000`). Call `baritone.policy` to reload `[baritone]` edits from disk and reapply policy without restarting the client.
- **Always-loaded runtime & lockdown:** Baritone is always loaded as a nested mod (Forge and NeoForge advertise mod ID `baritoe` in the mod list sent to servers; Fabric uses `baritone`), and its mixins remain loaded even when the bridge is off or `[baritone] enabled = false`. Setting `enabled = false` keeps Baritone unconditionally locked down (chat/prefix control and all destructive/render flags forced off) without unloading it.
- **Single-runtime rule:** Never install a second standalone Baritone or Meteor JAR alongside CMA in `mods/`. CMA checks both pinned and measured runtime provenance and fails closed on duplicate or mismatched runtimes.

Validate builds across loaders with `scripts/cma-edition-validate.ps1` and live runtime parity with the
multi-version self-test suite in [`tests/cma-selftest/README.md`](../../tests/cma-selftest/README.md).
