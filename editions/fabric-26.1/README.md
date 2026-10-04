# CMA Fabric 26.1 edition

A Minecraft 26.1.2 Fabric client mod that speaks the same protocol v1 loopback bridge as the
1.18.2 Forge edition, with an action subset aimed at block and content mod QA. Repository
scripts such as `scripts/cma-cli.ps1` work unchanged against it.

It is a separate, standalone Gradle build. The root Forge build does not include it.

## Build

```bash
cd editions/fabric-26.1
./gradlew clean build
```

The jar is `build/libs/CodexMinecraftAugment-fabric-26.1.2-<version>.jar`. Minecraft 26.1 is
unobfuscated, so the same jar runs in a Loom dev run (`<project>/fabric/run/mods/`) and in a
normal Fabric 26.1.2 instance with Fabric API.

The token store, event log, artifact store, bridge settings and result records are compiled
from the Forge edition's sources (`build.gradle` lists them). They do not touch Minecraft
and define the wire formats. If one of them moves, the `verifySharedProtocolSources` task
fails the build.

## Configure an instance

Use the same `config/cma/cma-client.toml` keys as the Forge edition. The file is created
with the bridge disabled. For an isolated QA instance:

```toml
[bridge]
	enabled = true
	autoArmOnStart = true
	port = 47661
	allowMultiplayerControl = false
```

Register the game root so audits and screenshots go to the shadow workspace:

```powershell
./scripts/history/Register-CmaInstanceHistory.ps1 -GameRoot '<game root>'
```

Local commands: `/cma bridge status|start|stop|arm|disarm|token rotate`.

## Drive it

```powershell
$env:CMA_TOKEN_FILE = '<game root>/config/cma/bridge-token.txt'
$env:CMA_BASE_URL = 'http://127.0.0.1:47661'
./scripts/cma-cli.ps1 ready
./scripts/cma-cli.ps1 invoke -Action screen.enter_world -ArgumentsJson '{"folderId":"Testing"}' -Compact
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

- `world.aim.block` aims at the block's real shape, so slabs and lowered paths are hit on
  their actual faces. `face` and `verticalFraction` select an exact point; 0.75 on a side
  face targets the upper half, where a slab item places a top slab.
- `world.use.block` places or uses the held item against the verified crosshair block. It
  reports the clicked and adjacent block states after `settleTicks`.
- Server command feedback arrives before the matching block update, and a teleport ends
  before its destination chunks load. Aiming and mining retry for up to 100 ticks, so a
  block placed by `/setblock`, or a target right after a long teleport, is still found.
- `command` fails on red feedback. A command with no feedback fails unless
  `allowUnverified` is true.
- `wait.chunks` waits for `LevelRenderer.hasRenderedAllSections()`. Use it before
  screenshots after teleports or large block changes.
