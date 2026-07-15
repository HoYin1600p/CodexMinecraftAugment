# Architecture

## Control Flow

`ControlGateway` is the stable submission boundary. A caller submits a `ControlAction` and receives a UUID immediately. `ControlService` keeps structured state for queued, running, successful, failed, and cancelled requests.

Only one action runs at a time. The service advances it during the Forge client tick end phase, ensuring Minecraft state is only accessed from the client thread. Immediate actions complete on their first tick. Movement, waits, key holds, screenshots, and future scenario actions may span multiple ticks.

A configurable global action timeout prevents a stalled screenshot callback, server-corrected movement action, or future faulty action from blocking the queue indefinitely.

Transport threads must never manipulate Minecraft directly. They may only submit work through `ControlGateway` and read immutable `ControlResult` snapshots.

## Action Layer

`MinecraftActions` contains factories for the initial action set:

- messaging and commands
- view, teleport, and direct-path movement
- logical Minecraft key mappings
- direct open-screen input
- waits and screenshots
- Spark client profiling
- debug snapshots

`BaritoneActions` adapts the complete embedded Baritone runtime to the same queued action model. CMA uses only Baritone's supported `baritone.api` package. Navigation completion, failure, timeout, and cancellation become ordinary `ActionOutcome` results, while Baritone remains responsible for path calculation and movement execution.

`WorldActions` adds the semantic interaction layer above raw controls. It owns measured normal-input walking, checkpoints, incremental loaded-block inspection, entity inspection, aiming, and target-verified use/attack actions. `WorldInspector` produces registry-based block, entity, visibility, and crosshair records shared by action results and observations.

New actions implement `ControlAction` and create an `ActionExecution`. `ActionExecution.tick` returns `null` while work remains and an `ActionOutcome` when complete. Cancellation cleanup belongs in `ActionExecution.cancel`.

Batch submission preserves insertion order. A future scenario runner should build on batch submission but add explicit failure policies, variables, assertions, and cleanup blocks rather than placing those concerns in individual actions.

## Input Safety

`InputController` tracks every key mapping held by CMA. Cancellation, logout, `/cma reset`, and the emergency key binding release all tracked inputs. Multi-tick key actions also release their mapping in cancellation cleanup.

Screen actions call the currently open `Screen` directly. Their coordinates are GUI-scaled coordinates, not raw framebuffer pixels. They fail if no screen is open.

Baritone navigation is governed by a CMA policy applied after client setup and before every navigation action. Destructive movement, placement, inventory access, water-bucket falls, portals, and Baritone's independent chat controls are disabled by default. Opening a screen, dying, changing dimensions, logging out, cancelling the request, or reaching the navigation timeout stops pathing.

## Embedded Dependency

Baritone is packaged as an intact Forge JarJar dependency rather than flattened into CMA. This preserves Baritone's own Forge metadata, Mixin connector, refmap, implementation packages, and public API boundary. It also keeps the LGPL-covered library separable from CMA's MIT-licensed application code.

The vendored artifact is pinned by SHA-256 and corresponds to an adjacent clean upstream checkout. Build-time verification rejects unrecorded replacement of that binary. The generated CMA JAR includes Baritone's notice and LGPL license.

## Observability

Every completed request can be appended to `config/cma/audit.jsonl`. Results contain action data such as command routing, screenshot names, diagnostics, or Spark URLs.

`FrameMonitor` records a rolling frame-rate estimate, latest frame time, and worst observed frame time. This is intentionally independent of private Minecraft FPS fields and therefore stable under official 1.18.2 mappings.

`WidgetInspector` reads the current public `Screen` control tree and produces semantic widget records. `ObservationService` correlates that semantic state with a framebuffer image and publishes the result through atomic local files. OpenGL readback remains on the render thread; pixel conversion, scaling, JPEG encoding, hashing, history management, and file writes run on one bounded worker.

Only one observation image may be in flight. Requests arriving during a capture are coalesced into the next frame rather than queued as stale screenshots. The latest manifest is replaced after the latest image and includes its SHA-256 so readers can detect the narrow two-file replacement window.

Observed element clicks require both a frame ID and element ID. The service rejects the click if the screen instance or semantic widget fingerprint changed after that frame.

Observation schema version 2 includes Minecraft's current semantic crosshair hit. It gives a future transport the block position/state or entity UUID/type associated with the framebuffer without relying on image recognition for ordinary world objects.

## Boundaries

CMA is client-only. It does not bypass server authority or permissions. Server commands and teleports remain subject to normal permissions, and direct local movement may be corrected by a multiplayer server.

No external transport is enabled in `0.4.0`. The control, observation, navigation, and world-interaction layers are transport-neutral so the eventual link can submit the same queued actions used by the local command adapter.
