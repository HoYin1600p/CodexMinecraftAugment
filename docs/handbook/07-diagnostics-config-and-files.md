# Chapter 7: Diagnostics, Configuration, and Runtime Files

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [06 Action Catalog & Scenarios](06-action-catalog-and-scenarios.md) · Next: [08 Architecture, Build & Troubleshooting](08-architecture-build-and-troubleshooting.md)

## 10. Diagnostics and output contracts

### 10.1 Frame monitor

CMA retains a 2,400-frame ring and calculates:

- Current/last and worst frame times.
- Approximate FPS.
- Median, p95, and p99 frame time.
- Hitch records at or above 50 ms.
- A recent frame-time slice for bundles.

Hitches can trigger log markers, observation capture, and optional automatic Spark
profiling. Automatic Spark profiling is disabled by default because it changes the
workload and can create unwanted profiles.

### 10.2 JVM and thread state

Snapshots include Java version/vendor/VM, uptime, processor count, heap used,
committed and maximum memory, garbage collector counts/time, memory pools, and full
thread state where requested. Thread CPU time is included when the runtime supports
and enables it.

### 10.3 Render and OpenGL state

On explicit or selected diagnostic requests, CMA records:

- OpenGL vendor, renderer, version, and GLSL version.
- Draw/read framebuffer bindings.
- Current program.
- Active texture and relevant buffer bindings.
- Viewport.
- Blend, depth-test, cull-face, and scissor state.
- Depth write mask.
- Oculus and DH adapter state.

These queries execute on the render thread. CMA deliberately avoids `glGetError`
polling and continuous per-frame GL queries because diagnostics must not become a
rendering regression.

### 10.4 Mod inventory

A diagnostic bundle records loaded mod IDs/display names/versions and every active
or `.disabled` JAR in `mods/` with filename, size, modification time, and SHA-256.
It does not edit the mods directory.

### 10.5 Diagnostic bundle contents

A typical directory is:

```text
<external-runtime>/diagnostics/20260722T123456Z-rendering_failure/
  diagnostics.json
  mods.json
  thread-dump.json
  latest.json
  latest.jpg
  latest-log-tail.txt
  config/
  manifest.json
```

The config subtree is allowlisted by names related to CMA, Oculus/Iris,
Embeddium/Sodium, and Distant Horizons, plus `options.txt` and small text/property
files directly under `shaderpacks/`. Each copied config file is bounded by the
configured maximum size. `manifest.json` lists included files, byte sizes, and
SHA-256 values.

### 10.6 Session heartbeat

`<external-runtime>/session.json` is updated asynchronously about every five seconds and
contains RUNNING/STOPPED state, timestamp, client ticks, and dimension when known.
A stale RUNNING record suggests an abnormal exit, but is not proof of a crash. The
OS or JVM can terminate before a final STOPPED write for many reasons.

### 10.7 Audit log

`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl` contains
one JSON object per completed request with request ID, source, action description,
status, timestamps, message, and result data. Package installation writes the
instance-local history pointer only while the client is stopped. An unregistered or
invalid pointer falls back to `<external-runtime>/audit.jsonl`; the skill imports
that legacy audit into the shadow workspace at task start and finish without deleting it.
Bridge actions use `bridge:<client-request-uuid>` as their explicit source identity.
The external controller separately retains submissions, responses, bridge events,
and reconnect behavior in its own daily JSONL.

## 11. Configuration reference

Configuration is generated at `config/cma/cma-client.toml`. Values below are the
version 0.14.0 defaults and accepted ranges.

### 11.1 Control

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `auditLogEnabled` | `true` | Append completed actions to the private per-clone JSONL audit, or the external fallback when unregistered. |
| `resultHistoryLimit` | `256` | 16 through 4,096 retained results. |
| `maxActionTicks` | `144000` | 20 through 1,728,000 global action limit. |
| `hudIndicator` | `true` | Show green top-right status while CMA controls the client. |
| `defenseEnabled` | `true` | Permit explicit defense arming; defense remains inactive by default. |

### 11.2 Spark

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `startCommand` | `sparkc profiler start --thread *` | Client command without slash. |
| `stopCommand` | `sparkc profiler stop` | Client command without slash. |
| `reportTimeoutTicks` | `1200` | 20 through 12,000. |
| `autoProfileOnHitches` | `false` | Start timed profile after hitch burst. |
| `autoProfileHitchCount` | `4` | 2 through 100 hitches in a 200-tick window. |
| `autoProfileDurationTicks` | `1200` | 100 through 144,000. |
| `autoProfileCooldownTicks` | `12000` | 1,200 through 1,728,000. |

### 11.3 Diagnostics

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `captureOnHitch` | `true` | Request diagnostic observation on hitch. |
| `logTailLines` | `4000` | 100 through 50,000. |
| `maxConfigFileBytes` | `2000000` | 1,024 through 20,000,000. |

### 11.4 Observations

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `enabled` | `true` | Master observation output. |
| `semanticPollTicks` | `4` | 1 through 1,200. |
| `heartbeatEnabled` | `false` | Periodic captures when nothing changes. Off by default; use `observe.heartbeat` for visual/render test sessions. |
| `heartbeatTicks` | `100` | 0 through 72,000; interval used when `heartbeatEnabled` is true. |
| `captureAfterActions` | `true` | Schedule post-action observation. |
| `postActionDelayTicks` | `2` | 0 through 1,200. |
| `historyLimit` | `100` | 0 through 10,000 frames. |
| `maxImageWidth` | `1280` | 0 through 16,384; zero keeps native width. |
| `jpegQuality` | `0.84` | 0.1 through 1.0. |

### 11.5 Baritone

| Setting | Default | Purpose/range |
| --- | --- | --- |
| `enabled` | `true` | Allow CMA navigation. |
| `allowBreak` | `false` | Permit block breaking. |
| `allowPlace` | `false` | Permit block placement. |
| `allowInventory` | `false` | Permit inventory behavior. |
| `allowWaterBucketFall` | `false` | Permit bucket-fall behavior. |
| `allowPortals` | `false` | Permit portal pathing. |
| `chatCommands` | `false` | Expose Baritone's own chat commands. |
| `renderPath` | `false` | Draw path. |
| `renderGoal` | `false` | Draw goal. |
| `navigationTimeoutTicks` | `12000` | 20 through 144,000. |

### 11.6 World interaction

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `maxWalkDistance` | `256` | 0 through 4,096 blocks. |
| `movementTimeoutTicks` | `2400` | 20 through 144,000. |
| `movementStallTicks` | `40` | 5 through 1,200. |
| `maxBlockScanRadius` | `32` | 1 through 128. |
| `blockScanBudgetPerTick` | `4096` | 64 through 65,536 positions. |
| `maxEntityRadius` | `128` | 1 through 1,024. |
| `maxInspectionResults` | `256` | 1 through 4,096. |
| `interactionSettleTicks` | `2` | 1 through 40. |

### 11.7 External bridge

| Setting | Default | Range/purpose |
| --- | --- | --- |
| `enabled` | `false` | Start listener during client setup. Runtime still starts disarmed. |
| `autoArmOnStart` | `false` | Arm an enabled bridge for an isolated automation instance at startup and after safe singleplayer transitions, including return to title. Logout cancels outstanding work but preserves the explicit arm; after a multiplayer logout only when `allowMultiplayerControl` is also true. This permits authenticated mutation without a local command, logs a warning, and never bypasses the multiplayer gate. |
| `port` | `47653` | IPv4 loopback port, 1,024 through 65,535. |
| `maxRequestBytes` | `65536` | HTTP body limit, 1,024 through 1,048,576 bytes. |
| `maxQueueDepth` | `128` | Reject new bridge work at 1 through 4,096 queued actions. |
| `requestsPerMinute` | `240` | Fixed-window POST limit, 10 through 10,000; authenticated GET result/status polling is outside this mutation budget. |
| `maxTimeoutTicks` | `144000` | Maximum accepted per-request timeout, 20 through 1,728,000. |
| `eventHistoryLimit` | `2048` | Retained reconnectable events, 64 through 65,536. |
| `maxEventWaitMillis` | `25000` | Maximum long-poll wait, 100 through 60,000 milliseconds. |
| `maxArtifactBytes` | `67108864` | Per-download limit, 1 MiB through 512 MiB. |
| `allowMultiplayerControl` | `false` | Permit armed state-changing requests while connected to multiplayer. |
| `suppressMouseGrab` | `false` | Suppress native OS mouse grab (`GLFW_CURSOR_DISABLED` / Win32 `ClipCursor` / SDL relative mouse mode) and cursor warping (`glfwSetCursorPos` / `SDL_WarpMouseInWindow`) so hidden or background test clients never trap or teleport the user's physical mouse cursor. Also automatically enforced while armed and unfocused (or overridable with `-Dcma.suppressMouseGrab=true|false`). |

Changing config limits can materially increase per-tick work, file volume, or the
blast radius of automation. Increase them only for a measured reason.

## 16. External bridge boundary

CMA `0.18.3-dev` hosts authenticated protocol-v1 HTTP on `127.0.0.1`. The short-lived
`scripts/cma-cli.ps1` handles one-shot operations and
`scripts/cma-controller.ps1` provides optional durable continuous operation.
Implemented properties are:

- Random per-install 256-bit bearer token stored under `config/cma`.
- Completed-action audit retained under the installing clone's external shadow runtime tree, with safe legacy external-runtime fallback and import.
- High-churn observation, diagnostic, session, native-plan, and runtime-registry output stored under the external per-instance CMA runtime.
- Disabled-by-default listener and local-only runtime arm/disarm.
- Independent default-off multiplayer state-changing control.
- Versioned strict requests and allowlisted `ActionCatalog` dispatch.
- Client request UUIDs, bounded process-local idempotency, and conflicting replay
  rejection.
- Queue, body, header, rate, timeout, worker, and backlog bounds.
- Status, complete action schemas, submission, result polling, cancellation, recent
  results, and emergency reset endpoints.
- Monotonic bounded events for bridge/client lifecycle, accepted/cancelled/completed
  control work, and observation commits.
- SHA-correlated observation metadata/JPEG transfer.
- Opaque-ID indexing and bounded download from diagnostics, screenshots,
  observation history, approved native benchmark results, audit JSONL, and session
  state only.
- Persistent controller inbox, processed/failed retention, cursor state,
  observation archive, reconnect handling, and daily JSONL activity log.
- Live-schema-validated external plans with immutable source hashes, atomic state,
  exclusive run ownership, terminal polling, explicit retries, observations,
  cleanup, pause/cancel controls, uncertain-action resolution, and resume.
- A single-process fast session runner that launches/reuses Prism, enters an exact
  named/indexed or sole test world, adaptively polls actions, and retains every
  action/result/timing record.
- An exact, machine-readable Prism discovery/status/launch interface that requires
  no desktop navigation and leaves Java/JVM selection to Prism.
- Network threads limited to `ControlGateway`; Minecraft work remains on client tick.
- No arbitrary reflection, filesystem path, or shell execution protocol fields.

Remaining autonomy and runtime work is maintained in `docs/ROADMAP.md`, including
the `Native Plan Follow-Up Backlog`. Future work must retain the same
loopback/authentication/arming limits and must not embed launcher credentials.

## Files

After first launch, CMA uses:

```text
config/cma/cma-client.toml
config/cma/scenarios/
config/cma/bridge-token.txt
<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl
<external-runtime>/observations/latest.json
<external-runtime>/observations/latest.jpg
<external-runtime>/observations/history/
<external-runtime>/diagnostics/
<external-runtime>/session.json
<external-runtime>/plans/
<external-runtime>/benchmarks/
<external-runtime>/runtime/bridge-instance.json
controller-runtime/inbox/
controller-runtime/processed/
controller-runtime/failed/
controller-runtime/observations/
controller-runtime/logs/
controller-runtime/state.json
controller-runtime/plans/inbox/
controller-runtime/plans/processed/
controller-runtime/plans/failed/
controller-runtime/plans/runs/<run-id>/
orchestrator-runtime/runs/<run-id>/
fast-session-runtime/<session-id>/
<external-runtime>/screenshots/<requested-name>.png
```

Completed-action audits for package-managed instances are written directly under
the verified shadow workspace's `logs/client-runtime/` tree. That external tree
must never be staged or published, and remains on the local machine without an
automatic deletion policy. The installer writes an instance-local pointer only
after an authorized stopped-instance install/update; until then CMA falls back to
legacy external runtime storage and the skill imports that audit into the shadow workspace.

Other high-churn output is deliberately stored outside the Minecraft game directory so
launch optimizers and resource fingerprints do not mistake diagnostics for asset
configuration changes. Registered CMA instances use
`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>` for all CMA
runtime data, including screenshots, observations, benchmark reports and audits.
Operational `*-runtime/` paths above are relative to `<shadow-workspace>/logs/`.
Unregistered/older clients use the legacy fallback; on Windows it defaults to
`%LOCALAPPDATA%/CodexMinecraftAugment/runtime/instances/<game-root-sha256>`.
Linux uses `$XDG_STATE_HOME/codex-minecraft-augment` when available and otherwise
`~/.local/state/codex-minecraft-augment`. Set `CMA_RUNTIME_ROOT` for both the client
and repository tools to select another central runtime root, or `CMA_CODEX_WORKSPACES_ROOT`
to relocate the shadow workspace root cleanly on any machine. Stable user configuration,
scenarios, and the bridge token remain under `config/cma`.

The `controller-runtime/` paths are created under `<shadow-workspace>/logs/controller-runtime`
by default (overridable via `-Workspace`), never inside the Git checkout.
They are not part of the Minecraft instance.

The private audit file contains completed request IDs, sources, action descriptions,
statuses, timestamps, messages, and result data.

`latest.json` is the observation commit marker. It identifies `latest.jpg`, includes the image SHA-256, and contains the screen, player, mouse, viewport, widget, reason, and capture-performance data associated with that image. Readers should verify the hash and retry if the image is replaced during a read.

Observation schema version `4` includes the semantic crosshair and center-scene fingerprint from earlier schemas plus synchronized inventory/container menu, selected/carried-stack, and slot records. Stack records include full typed SNBT and structured JSON NBT; internal state such as `TemporalIndexData.SelectedSlot` is directly readable. Block, entity, and item records use registry IDs.

`cma-client.toml` controls the retained result count, action timeout, active-control HUD, survival-defense availability, Spark commands and optional automatic hitch profiling, semantic polling, heartbeat captures, observation history, JPEG width, diagnostic bundle limits, and JPEG quality.

It also controls Baritone navigation, destructive capabilities, inventory access, water-bucket falls, portals, chat commands, path/goal rendering, and the navigation timeout. Breaking, placing, inventory manipulation, bucket falls, portals, and Baritone's own chat commands are disabled by default. CMA coordinate navigation does not require Baritone chat commands.

World-interaction settings bound normal-input walk distance and duration, stall detection, block-scan radius and per-tick budget, entity radius, result count, and post-interaction settle time. Block scans inspect only loaded chunks and never request chunk loads. Named checkpoints remain process-local and are cleared when the client exits.
