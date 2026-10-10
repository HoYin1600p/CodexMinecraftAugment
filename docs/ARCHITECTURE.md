# Architecture

Planned, not implemented: [Minecraft Control companion design](MINECRAFT_CONTROL_DESIGN.md)
defines opt-in background input, external MCP ownership, visual control and scoped
last-resort desktop escalation. Existing behavior below remains authoritative until
those capabilities are implemented and advertised by the running client.

## Control Flow

`ControlGateway` is the stable submission boundary. A caller submits a `ControlAction` and receives a UUID immediately. `ControlService` keeps structured state for queued, running, successful, failed, and cancelled requests.

Only one action runs at a time. The service advances it during the Forge client tick end phase, ensuring Minecraft state is only accessed from the client thread. Immediate actions complete on their first tick. Movement, waits, key holds, screenshots, Spark sessions, and scenarios may span multiple ticks.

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

`input.apply` resolves every requested mapping before mutation and then applies
multiple key states, optional absolute view, and optional hotbar selection during
one client-thread tick. `ClientStateService` retains only the newest 256 incoming
chat records and exposes cursor-based chat, tab-list, and combined state reads
without requiring framebuffer capture.

Public command actions retain their starting chat cursor, dispatch through the
normal Forge/server path, and remain active for a bounded feedback window. Red or
known command-error system messages fail the action. Server acknowledgement or a
successful client-registered command verifies it; no-feedback dispatches fail unless
the caller explicitly opts into an `unverified_dispatch` result. `CommandDispatch`
runs Forge's client dispatcher itself and uses a `LocalPlayer.chat` probe to tell a
local client command from a server command that Forge forwarded, because
`ClientCommandHandler.sendMessage` returns true for both and posts local parse
errors to the chat GUI where no chat event records them.

`BaritoneActions` adapts the complete embedded Baritone runtime to the same queued action model. CMA uses only Baritone's supported `baritone.api` package. Navigation completion, failure, timeout, and cancellation become ordinary `ActionOutcome` results, while Baritone remains responsible for path calculation and movement execution.

`WorldActions` adds the semantic interaction layer above raw controls. It owns measured normal-input walking, checkpoints, incremental loaded-block inspection, entity inspection, aiming, and target-verified use/attack actions. `WorldInspector` produces registry-based block, entity, visibility, and crosshair records shared by action results and observations.

`InventoryService` reads the synchronized player `AbstractContainerMenu`, classifies ordinary player/crafting/container slots, exposes the selected stack and complete structured/SNBT stack data, and produces NBT-sensitive item/menu fingerprints. `InventoryActions` sends guarded clicks through `MultiPlayerGameMode.handleInventoryMouseClick`; it never edits stacks locally.

`BenchmarkActions` drives CMA's dormant `NativeBenchmarkService`. The service owns
the workload-specific spectator route suite, preload/warmup/trial state machine,
speed/render-distance ladders, primitive frame/CPU sampling, nonblocking GPU queries,
client/server/chunk/Create/context/GC telemetry, result aggregation, optional Spark
diagnostic lifecycle, VRO comparison condition switching, and player/config restore.
Completion sequence numbers correlate an action with the exact run it started, and
results are written to the external per-instance runtime and exposed through the
approved artifact index. Finalization also selects a completed matching baseline,
generates threshold-scoped findings, writes standalone unmeasured screenshots and
compressed telemetry spreadsheets, and renders a self-contained HTML report with
inline SVG, images, confidence intervals, segment analysis, and hitch maps. No separate
benchmark mod is loaded or reflected into.

New actions implement `ControlAction` and create an `ActionExecution`. `ActionExecution.tick` returns `null` while work remains and an `ActionOutcome` when complete. Cancellation cleanup belongs in `ActionExecution.cancel`.

Batch submission preserves insertion order. The scenario runner adds explicit failure policies, assertions, cleanup, and state restoration without placing those concerns in individual actions.

`ActionCatalog` is the strict name/argument-to-action boundary shared by local JSON scenarios and the authenticated loopback transport. It exposes an allowlist of typed operations and never accepts Java class names, reflection targets, or filesystem paths.

`ScenarioService` executes one nested action at a time inside an ordinary queued `scenario` action. It records every step result, obeys stop/continue policies, runs cleanup steps, releases controlled input, and restores captured client/render state on completion or cancellation.

`PlanService` is the durable in-client orchestration layer. A native plan is one
ordinary queued `native_plan` action, so its nested steps still execute serially on
the client tick and never let a transport thread touch Minecraft. The service owns
one explicit plan lease, validates every action against `ActionCatalog`, resolves
bounded variables and conditions, ticks nested executions directly, verifies live
postconditions, and performs declared retries and cleanup. Attempt, heartbeat,
progress, retry, failure, stall, and terminal records are published both to the
bounded bridge event feed and to an append-only per-plan JSONL journal. Large action
payloads remain in memory for verification but only result keys enter the event
journal. An unresolved stall or internal engine fault terminates as
`NEEDS_ATTENTION` and releases the controller lease rather than looping or leaving
the runtime permanently busy.

## Input Safety

`InputController` tracks every key mapping held by CMA. Cancellation, logout, `/cma reset`, and the emergency key binding release all tracked inputs. Multi-tick key actions also release their mapping in cancellation cleanup.

Screen actions dispatch Forge screen pre-events, the current `Screen`, and post-events in normal handled-event order. Their coordinates are GUI-scaled coordinates, not raw framebuffer pixels. They fail if no screen is open. Optional JEI integration uses its public runtime API through a plugin-installed backend; the core action facade has no JEI class references.

Normal wheel input uses a narrowly scoped Mixin invoker for the private
`MouseHandler.onScroll` entry point. This preserves vanilla sensitivity,
discrete-scroll accumulation, hotbar and spectator behavior, current-cursor screen
dispatch, and Forge pre/post hooks. The build verifies that the production refmap
contains the exact obfuscated `(long, double, double)` target.

Modifier-assisted clicks use `SyntheticScreenModifiers` plus a client-only
`Screen` mixin. The thread-local mask exists only around one click dispatch and
augments `Screen.hasShiftDown`, `hasControlDown`, and `hasAltDown`; it never leaves a
native key held. `screen.enter_world` is a bounded semantic state machine over the
localized Singleplayer button and `SelectWorldScreen`, avoiding desktop coordinates.

Baritone navigation is governed by a CMA policy applied after client setup and before every navigation action. Destructive movement, placement, inventory access, water-bucket falls, portals, and Baritone's independent chat controls are disabled by default. Opening a screen, dying, changing dimensions, logging out, cancelling the request, or reaching the navigation timeout stops pathing.

## Embedded Dependency

Baritone is packaged as an intact Forge JarJar dependency rather than flattened into CMA. This preserves Baritone's own Forge metadata, Mixin connector, refmap, implementation packages, and public API boundary. Baritone remains a separable LGPL-covered library inside GPL-3.0-licensed CMA.

The vendored artifact is pinned by SHA-256 and corresponds to an adjacent clean upstream checkout. Build-time verification rejects unrecorded replacement of that binary. The generated CMA JAR includes Baritone's notice and LGPL license.

## Observability

Every completed request can be appended to the clone's verified external shadow
`logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`. A package-managed
instance receives instance-local runtime/history pointers after an authorized
stopped-instance install, update or storage migration. `CmaRuntimePaths` validates
the shadow identity marker and rejects repository-local or redirected paths;
otherwise it falls back to legacy external per-instance storage. Results contain
action data such as command routing, screenshot names, diagnostics, or Spark URLs.
Observation, diagnostic, session, plan, and bridge-discovery output remains in the
same shadow runtime so source and Minecraft game roots stay free of volatile CMA evidence.

`FrameMonitor` records a rolling frame-rate estimate, latest frame time, and worst observed frame time. This is intentionally independent of private Minecraft FPS fields and therefore stable under official 1.18.2 mappings.

`DiagnosticsService` extends this with a bounded frame-time ring, percentiles, hitch markers, JVM/GC/thread snapshots, mod JAR hashes, optional key tracing, render-stack status, requested render-thread OpenGL snapshots, diagnostic bundles, and a session heartbeat. OpenGL state is queried only on request and CMA does not consume `glGetError`.

`RenderStackAdapter` keeps Oculus and Distant Horizons optional. It reaches their public API surfaces through reflection so CMA has no mandatory load-time dependency on either mod and can report an unsupported version as an action failure.

`WidgetInspector` reads the current public `Screen` control tree and produces semantic widget records. `ObservationService` correlates that semantic state with a framebuffer image and publishes the result through atomic local files. OpenGL readback remains on the render thread; pixel conversion, scaling, JPEG encoding, hashing, history management, and file writes run on one bounded worker.

Only one observation image may be in flight. Requests arriving during a capture are coalesced into the next frame rather than queued as stale screenshots. The latest manifest is replaced after the latest image and includes its SHA-256 so readers can detect the narrow two-file replacement window.

Observed element clicks require both a frame ID and element ID. The service rejects the click if the screen instance or semantic widget fingerprint changed after that frame.

Observation schema version 4 includes Minecraft's semantic crosshair hit, center-scene fingerprint, and synchronized inventory/container snapshot. It gives the external controller block/entity/item state without image recognition and lets diagnostics distinguish a frozen world region from independently changing edge overlays.

## Boundaries

CMA is client-only. It does not bypass server authority or permissions. Server commands and teleports remain subject to normal permissions, and direct local movement may be corrected by a multiplayer server.

Version `0.10.0` provides an authenticated HTTP/1.1 transport bound only to
`127.0.0.1`. It submits through the same `ControlGateway` used by local commands,
starts disabled and disarmed, independently gates multiplayer mutation, and applies
bounded request, queue, rate, worker, and timeout limits. Transport threads never
touch Minecraft state directly. A bounded sequence event log supports reconnectable
long polling. Observation images are hash-checked against immutable snapshots before
transfer, and artifact access uses opaque IDs indexed only from approved CMA output
roots. The persistent PowerShell controller retains its own cursor, commands,
responses, observations, and JSONL activity log without becoming a second action
engine.

Repository tooling isolates operating-system differences in
`scripts/cma-platform.ps1`: Prism data and launcher discovery, Java process command
lines, hidden or detached process start, the Gradle wrapper, window activation and
Windows-only guards. Callers keep one code path; Windows branches retain the original
APPDATA, CIM and user32 behavior, while Linux uses XDG paths, `/proc` command lines,
`setsid` with private stdio, and KWin scripting or X11 tools verified through the
runtime registry. The Minecraft Control companion remains a Windows-only component.

Protocol-v1 also exposes native plans under `/v1/plans`. Submission is idempotent
by plan UUID and exact JSON content. Status supports bounded blocking waits and
plan events use an independent resumable sequence cursor. Bridge arming,
multiplayer control, rate, request-size, and authentication boundaries are reused;
disarm or shutdown cancels the native lease as well as ordinary bridge requests.

`scripts/cma-plan.ps1` is the orchestration layer above that transport. It validates
plans against the live action schema and submits only ordinary protocol-v1 actions.
It persists an immutable plan copy, SHA-256, active request, per-attempt results,
step and cleanup cursors, observations, operator decisions, and terminal status.
An exclusive run lock prevents concurrent owners. Atomic state replacement plus
bounded read retry makes restart and status inspection deterministic on Windows.
The persistent controller may launch this runner for files in `plans/inbox`, but
the runner remains a separate process so controller state and plan state have
independent failure boundaries.
