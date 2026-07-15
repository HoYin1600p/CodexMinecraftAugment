# Codex Minecraft Augment (CMA)

CMA is a client-only Minecraft Forge automation and diagnostics mod. It provides a queued Minecraft-side control API intended for deterministic visual testing, profiling, debugging, and player/client automation.

This repository currently contains the Minecraft control and local observation layers. Version `0.2.0` does not open a socket, watch an inbox, or accept commands from another process.

## Platform

- Minecraft `1.18.2`
- Forge `40.3.11` or newer in the Forge 40 line
- Java 17
- Client side only

## Current Capabilities

- Send client commands, server commands, chat, and client-only messages.
- Set player view and request server-authoritative teleports.
- Move the local player along a direct path for deterministic spectator tests.
- Press, hold, tap, release, and emergency-reset Minecraft key mappings.
- Click, scroll, type into, and send key events to open Minecraft screens.
- Capture explicitly named screenshots from Minecraft's framebuffer.
- Start and stop Spark client profiles and capture the resulting report URL.
- Capture client, world, player, memory, chunk, entity, window, and frame diagnostics.
- Queue multi-tick actions, cancel requests, retain structured results, and write a JSONL audit trail.
- Inspect open screens and publish semantic widget text, bounds, state, focus, values, and stable element IDs.
- Publish event-driven, on-demand, and heartbeat framebuffer observations as correlated JSON and JPEG files.
- Click observed elements by frame ID and element ID, rejecting stale screen or widget state.
- Retain a bounded timestamped observation history with capture performance metrics.

## Development Commands

The `/cma` client command is a temporary local adapter over the same API a future transport will use.

```text
/cma status
/cma result <request-uuid>
/cma cancel <request-uuid>
/cma cancel all
/cma reset
/cma message <text>
/cma chat <text>
/cma command <command>
/cma look <yaw> <pitch>
/cma tp <x> <y> <z> <yaw> <pitch>
/cma move <x> <y> <z> <speed> <yaw> <pitch>
/cma key press <translation-key>
/cma key release <translation-key>
/cma key tap <translation-key> [ticks]
/cma key releaseAll
/cma ui click <gui-x> <gui-y> <button>
/cma ui scroll <gui-x> <gui-y> <amount>
/cma ui key <glfw-key-code> <scan-code> <modifiers>
/cma ui type <text>
/cma observe
/cma observe capture [reason]
/cma observe status
/cma observe click <frame-id> <element-id> [button]
/cma wait <ticks>
/cma screenshot [name]
/cma profile start
/cma profile stop
/cma profile last
/cma debug
```

Minecraft key mappings are addressed by translation key, for example `key.forward`, `key.jump`, or a mod's registered key name. The emergency-reset key binding is unbound by default and can be assigned under `Codex Minecraft Augment` in Minecraft controls.

`/cma move` updates the local player directly and is intended for spectator-mode test tracks. A multiplayer server can correct that movement. `/cma tp` sends a normal `/tp` command and therefore requires permission.

## Files

After first launch, CMA uses:

```text
config/cma/cma-client.toml
config/cma/audit.jsonl
config/cma/observations/latest.json
config/cma/observations/latest.jpg
config/cma/observations/history/
screenshots/<requested-name>.png
```

The audit file contains completed request IDs, sources, action descriptions, statuses, timestamps, messages, and result data.

`latest.json` is the observation commit marker. It identifies `latest.jpg`, includes the image SHA-256, and contains the screen, player, mouse, viewport, widget, reason, and capture-performance data associated with that image. Readers should verify the hash and retry if the image is replaced during a read.

`cma-client.toml` controls the retained result count, action timeout, Spark commands, semantic polling, heartbeat captures, observation history, JPEG width, and JPEG quality.

## Build

```powershell
.\gradlew.bat build
```

The reobfuscated JAR is written to:

```text
build/libs/CodexMinecraftAugment-0.2.0.jar
```

## Design Documents

- [Architecture](docs/ARCHITECTURE.md)
- [Observations](docs/OBSERVATIONS.md)
- [Transport plan](docs/TRANSPORT.md)
- [Roadmap](docs/ROADMAP.md)
