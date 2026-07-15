# Roadmap

## Milestone 1: Minecraft Control Core

- Forge 1.18.2 client-only scaffold
- queued action execution on the client thread
- gameplay and screen input
- movement, camera, commands, screenshots, Spark, and diagnostics
- cancellation, emergency input reset, results, and audit log
- local `/cma` development adapter

## Milestone 2: Local Observation Layer

- semantic screen and widget inspection
- stable element IDs and stale-safe element clicking
- event-driven, explicit, post-action, and heartbeat captures
- correlated atomic latest JSON/JPEG output
- bounded timestamped history
- capture coalescing and performance metrics

## Milestone 3: Scenario Engine

- JSON scenario format
- action sequences with stop/continue failure policies
- conditions and assertions
- wait for world, screen, player, chunks, stable FPS, or fixed frame count
- deterministic framebuffer captures and output manifests
- cleanup/finally actions that restore camera, HUD, time, weather, shader, and player state
- reusable spectator tracks compatible with VH Benchmark route data

## Milestone 4: External Control

- authenticated loopback transport
- `cma-cli` request client
- capability and protocol version negotiation
- progress and state-change events
- reconnect and idempotency behavior
- explicit armed/disarmed user controls

## Milestone 5: Diagnostics

- frame-time ring buffer and hitch markers
- heap, GC, render, chunk, entity, and integrated-server snapshots
- Spark profile lifecycle and artifact retrieval
- log markers and bounded log streaming
- mod-list, shader, resource-pack, world, and graphics configuration inventory
- benchmark result bundles with machine-readable manifests

## Milestone 6: Test Automation

- world selection and load orchestration
- shader selection/reload/toggle adapters
- time-of-day and weather sweeps
- screenshot comparison hooks
- controlled client exit and crash detection
- Prism-oriented launch handoff without embedding launcher credentials
