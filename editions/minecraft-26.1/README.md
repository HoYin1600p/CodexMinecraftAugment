# CMA 26.1 edition (Fabric and NeoForge)

Minecraft 26.1.2 client mods for Fabric and NeoForge that speak the same protocol v1 loopback
bridge as the 1.18.2 Forge edition, with an action subset aimed at block and content mod QA.
Repository scripts such as `scripts/cma-cli.ps1` work unchanged against both.

It is a separate, standalone Gradle build; the root Forge build does not include it.

## Layout

- `common/` holds every action, the bridge, configuration, the action queue and the unit tests.
  `CmaClientCore` wires them together; `EditionPlatform` is the small loader-specific surface
  (game directory, mod lookup, creative tab selection).
- `fabric/` is the Fabric launcher (`CmaFabricClient`) and `fabric.mod.json`.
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

The jars are `fabric/build/libs/CodexMinecraftAugment-fabric-26.1.2-<version>.jar` and
`neoforge/build/libs/CodexMinecraftAugment-neoforge-26.1.2-<version>.jar`. Minecraft 26.1 is
unobfuscated, so each jar runs both in its loader's dev run (`<project>/<loader>/run/mods/`) and in a
normal instance. The unit tests run with the Fabric build.

### Minecraft 26.2 and other versions

Build any supported version for both loaders with the repository script:

```powershell
pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion 26.2 [-Loader all|fabric|neoforge] [-OutputDirectory <dir>]
```

Each version's Minecraft, Fabric loader, Fabric API, NeoForge, ModDevGradle and mod versions live in
`versions/<minecraft version>.properties` (`26.1.2`, `26.2`); add a file there for a new version. The script
passes every value of the profile (Gradle configures both loader subprojects even for a one-loader build), runs
on a Java 25 JDK (`JAVA_HOME_25`, or one found under the usual install folders; the machine default may be
Java 17), uses a CMA-only Gradle user home in the shadow workspace (another project's idle Gradle daemon can
hold the shared `~/.gradle` journal lock; `-SharedGradleHome` opts out) and prints the jar paths and SHA-256.
NeoForge 26.2 needs ModDevGradle 2.0.148 or newer; 2.0.143 fails recompiling Minecraft 26.2.

Client APIs that moved between versions (screen, overlay, HUD, chat, main render target, rendered
section count) are reached through `ClientCompat`; the build compiles `common/src/mc26.1` or
`common/src/mc26.2` according to `minecraft_version`, for Fabric and NeoForge alike.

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

Local commands on both loaders: `/cma bridge status|start|stop|arm|disarm|token rotate`.

## Drive it

```powershell
./scripts/cma-cli.ps1 ready -BaseUrl 'http://127.0.0.1:47661' -TokenFile '<game root>/config/cma/bridge-token.txt'
./scripts/cma-cli.ps1 invoke -Action screen.enter_world -ArgumentsJson '{"folderId":"Testing"}' -Compact -BaseUrl ... -TokenFile ...
```

`GET /v1/actions?index=true` is the authoritative action list. The current set:

| Area | Actions |
| --- | --- |
| State | `agent.context`, `state.full`, `state.chat` |
| Communication | `message`, `command` |
| View and movement | `look`, `teleport`, `world.look`, `world.turn` |
| Waits | `wait`, `wait.world`, `wait.screen`, `wait.chunks` |
| Capture | `screenshot` (PNG in the `screenshots` artifact category) |
| Client | `client.hud`, `client.resize`, `client.disconnect`, `client.quit` |
| Keys | `key.press`, `key.release`, `key.tap`, `key.release_all` |
| Inventory | `inventory.inspect`, `inventory.select` (creative mode can create the stack) |
| World | `world.inspect.block`, `world.inspect.blocks`, `world.inspect.crosshair`, `world.aim.block`, `world.use.block`, `world.mine.block` |
| Screens | `screen.enter_world`, `screen.close`, `screen.inspect`, `screen.creative_tab`, `ui.click`, `ui.scroll`, `ui.key`, `ui.type` |
| Assertions | `assert.mod`, `assert.dimension`, `assert.screen` |

Not part of this edition: native plans, background control leases, observations, Baritone,
benchmarks, Spark, JEI and recipe automation. Those endpoints return HTTP 503.

Behaviour notes:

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
