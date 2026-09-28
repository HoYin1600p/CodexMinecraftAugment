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

## Milestone 3: World Interaction and Navigation

Status: implemented in `0.4.0`; runtime validation remains part of the later test-automation milestone.

- complete embedded Baritone 1.8.6 runtime with pinned source and artifact verification
- complete conservative Baritone policy, coordinate navigation, cancellation, timeout, and status
- saved pose checkpoints and return-to-checkpoint actions
- relative and cardinal closed-loop walking through normal player input
- bounded nearby block and entity inspection with registry IDs, positions, and state
- look-at actions for positions, blocks, and entities
- crosshair raycast observations and expected-target assertions
- verified use, attack, and interact actions
- obstruction, server correction, death, dimension, screen, and timeout handling
- optional Baritone delegation for routes that exceed CMA's simple movement controller

See [World interaction](WORLD_INTERACTION.md).

## Milestone 4: Scenario Engine

Status: implemented in `0.5.0`; runtime validation remains pending.

- strict JSON scenario format and shared action catalog
- action sequences with stop/continue failure policies
- world, screen, mod, shader, DH, dimension, and frozen-frame assertions
- wait for world, screen, stable frames, or fixed client ticks
- deterministic framebuffer captures and output manifests
- cleanup/finally actions and restoration of camera, HUD, window, render distance, shader, and DH state
- reusable spectator tracks remain compatible with the existing movement and Baritone actions

## Milestone 5: External Control

Status: request/response core implemented in `0.6.0`; reconnectable events,
machine-readable schemas, approved artifact transfer, and persistent controller
implemented in `0.7.0`. Runtime in-game validation remains pending.

- authenticated IPv4 loopback HTTP transport
- `cma-cli` request client
- protocol version and strict action capability discovery
- bounded request, queue, rate, timeout, worker, and backlog handling
- client request IDs, idempotent replay, result polling, cancellation, and reset
- explicit local armed/disarmed controls and independent multiplayer mutation gate
- bounded sequence events with truncation detection and reconnect cursors
- complete action argument/safety schemas
- SHA-correlated latest observation metadata and JPEG transfer
- opaque-ID downloads restricted to approved CMA output roots
- persistent controller inbox, response retention, event log, and observation archive
- full-duplex WebSocket transport remains unnecessary unless long polling proves inadequate

## Milestone 6: Diagnostics

Status: core implemented in `0.5.0`; deeper mod-specific queue/cache instrumentation remains future work.

- frame-time ring buffer, percentiles, hitch markers, and possible frozen-frame detection
- heap, GC, thread, render, chunk, entity, OpenGL, and integrated-client snapshots
- named/timed Spark profile lifecycle and report retrieval
- log markers and bounded log capture
- mod JAR hashes plus shader, DH, world, window, and graphics configuration inventory
- diagnostic result bundles with machine-readable checksummed manifests

## Milestone 7: Test Automation

Status: durable external plan orchestration implemented in `0.8.0`, optional
benchmark orchestration in `0.9.0`, fast Prism launch/reuse in `0.10.0`, and
semantic world/server selection plus task, hotkey, recipe, harvest, and defense
control in `0.11.0`; visual comparison and broader real-client runtime acceptance remain.

- strict live-schema-validated external plan files
- durable run state, immutable plan hashes, step/cleanup cursors, and attempt results
- explicit retry and failure policy with mutating-retry opt-in
- before/after/failure observation checkpoints
- operator pause, continue, cancel, and uncertain-action resolution
- conservative resume and always-run cleanup
- persistent-controller plan inbox and interrupted-run resume
- native CMA benchmark configuration, exact-run completion tracking, cancellation, telemetry, and result retrieval
- reusable VRO A/B comparison matrix with dormant-after-run recorder cleanup
- world selection and load orchestration
- shader selection/reload/toggle adapters
- time-of-day and weather sweeps
- screenshot comparison hooks
- controlled client exit and crash detection
- Prism-oriented launch handoff without embedding launcher credentials

## Linux Tooling

Done on branch `claude` (2026-09-28): PowerShell 7 repository tooling on Linux,
detached Prism launch, registry-verified window activation, POSIX command-line
matching, XDG shadow-workspace default, owner-only token temporary file,
executable wrapper and hooks, and a Linux CI job. Verified with a Linux clean build
and a live Prism client (launch, bridge, GUI world creation, focused input, commands,
chat, capture, quit).

Still open:

- run the changed scripts on Windows to confirm unchanged behavior
- verify `xdotool`/`wmctrl` activation on an X11 session and a Flatpak Prism launch
- observe the new `validate-linux` job on GitHub Actions
- let the package update check accept a configured fork remote
- bundle the cross-agent branch-sync tool so a new machine can bootstrap its log

## Native Plan Follow-Up Backlog

The `0.15.0-dev` native heartbeat plan engine reduces controller polling and
retains detailed progress journals, but it does not yet solve every autonomous
task failure mode. Keep these items open until they have dedicated runtime
tests and acceptance criteria:

- automatically attach fresh crosshair-target verification to aiming and
  interaction steps instead of requiring plan authors to request it
- recover from stale UI widgets and late modal screens by classifying the
  current screen, dismissing known-safe dialogs, and reacquiring controls
- select or change navigation strategies when Baritone stalls rather than only
  stopping, retrying, or escalating to `NEEDS_ATTENTION`
- improve tree harvesting, floating-drop collection, ravine avoidance, and
  other task-specific movement behavior beyond generic failure detection
- record benchmark configuration provenance and attribute result drift to the
  exact client, Java, mod, shader, and runtime settings used
- decompose high-level goals such as collecting a requested item count into
  verified executable steps inside CMA
- replan automatically after obstacles, failed interactions, lost targets, or
  changed world state
- reacquire aim immediately before interactions and apply inventory capacity,
  tool suitability, player safety, and danger checks where relevant
- provide bounded recovery bundles that can select and execute corrective plans
  without requiring Codex to inspect the client after every ordinary failure
