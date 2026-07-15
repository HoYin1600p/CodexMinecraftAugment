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

New actions implement `ControlAction` and create an `ActionExecution`. `ActionExecution.tick` returns `null` while work remains and an `ActionOutcome` when complete. Cancellation cleanup belongs in `ActionExecution.cancel`.

Batch submission preserves insertion order. A future scenario runner should build on batch submission but add explicit failure policies, variables, assertions, and cleanup blocks rather than placing those concerns in individual actions.

## Input Safety

`InputController` tracks every key mapping held by CMA. Cancellation, logout, `/cma reset`, and the emergency key binding release all tracked inputs. Multi-tick key actions also release their mapping in cancellation cleanup.

Screen actions call the currently open `Screen` directly. Their coordinates are GUI-scaled coordinates, not raw framebuffer pixels. They fail if no screen is open.

## Observability

Every completed request can be appended to `config/cma/audit.jsonl`. Results contain action data such as command routing, screenshot names, diagnostics, or Spark URLs.

`FrameMonitor` records a rolling frame-rate estimate, latest frame time, and worst observed frame time. This is intentionally independent of private Minecraft FPS fields and therefore stable under official 1.18.2 mappings.

## Boundaries

CMA is client-only. It does not bypass server authority or permissions. Server commands and teleports remain subject to normal permissions, and direct local movement may be corrected by a multiplayer server.

No external transport is enabled in `0.1.0`.
