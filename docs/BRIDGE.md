# CMA Loopback Bridge Protocol

## Unreleased 0.17.4 held-hover capture

`observe.hover_capture` holds a virtual pointer and Screen modifier helpers through
rendering, then captures a full-resolution PNG. It is an authenticated mutation
with normal arming/multiplayer gates, requires a rendered screen with no covering
overlay, and does not require OS focus or move native input.

Arguments: synchronized `menuId` + `slotIndex` (nonempty active slot), OR GUI-scaled
`x` + `y` (optional `menuId` guard). `modifiers` defaults to Shift `1`; supported
bits are Shift=1, Control=2, Alt=4, combined range 0..7. `settleFrames` defaults to
2, range 2..60; there is a ten-second deadline including PNG writing. The exact
screen, menu, selected stack and window dimensions must remain unchanged.
Creative/custom screens whose menu is not the synchronized player menu require
observed coordinates without `menuId`; a player slot index must not be reused as
a creative-screen slot index. Coordinate mode guards the screen/menu identity,
not the hovered item stack.

Result includes `filename`, `artifactCategory: "screenshots"`, target coordinates,
menu/slot IDs (-1 when absent), modifier mask and complete `renderedFrames` count.
Retrieve the PNG through the authenticated artifact endpoint. `captured: true`
and `tooltipContentVerified: false` deliberately distinguish image capture from
visual verification. Cancellation, reset, logout, invalidation and deadline release
owned overrides; release also occurs immediately after pixel readback. A cancelled
or timed-out write can still leave a private screenshot artifact.

This is not `key.sneak`, which may be rebound. It supports Minecraft's Screen
modifier helpers, not direct native GLFW polling; physical modifiers are not
suppressed. Screenshot events that could redirect the image are intentionally
bypassed, keeping output in the approved shadow-runtime screenshot directory.

## Unreleased 0.17.3 semantic menu entry

`screen.open_pause_menu` opens and verifies PauseScreen from gameplay without
simulated Escape input. `screen.open_mod_config` accepts exact `modId` and uses
Forge's registered config factory from Pause, Title or Mods. Both are mutations,
require normal bridge authorization, and report `verified`, `screenClass` and
`previousScreen`. Failures include a structured `reason`; unsupported factories
return `config_unavailable`. Custom screens are not discarded. Neither action
requires native keyboard focus. Verification occurs on the next client tick;
cancellation restores only a screen still owned by that action.

## Unreleased 0.17.1 additions

`client.quit` is a mutating standalone action. It leaves/saves the world before
acknowledging `shutdownRequested: true, processExitVerified: false`, then requests
normal shutdown after two seconds. The caller must verify process exit. Use it
after plans/scenarios complete, not as a nested step. The bridge has no force-kill
fallback; `scripts/cma-instance.ps1 stop -ForceAfterShutdownSeconds <n>` is the
explicit opt-in for clients that finish shutdown but hang in native exit handlers.

The optional `jei.status`, `jei.categories`, and `jei.recipes` actions are read-only.
`jei.filter` and `jei.show` are mutations subject to arming/multiplayer gates.
Categories/recipes are paginated and report visibility, including explicitly
requested hidden entries. The live schema documents all arguments. RecipeManager
search is not JEI visibility evidence. GUI input includes Forge screen hooks.

## Vault Hunters actions (category `vault`)

The optional `vault.*` actions read a running Vault Hunters vault and, in a
singleplayer world only, adjust it for testing. `vault.status`, `vault.state`,
`vault.cake`, `vault.room.scan`, `vault.modifiers.available` and
`vault.template_cache` are read-only. `vault.time.add`, `vault.time.set`,
`vault.time.hold`, `vault.modifier.add`, `vault.modifier.remove`,
`vault.objective.complete`, `vault.exit` and `vault.teleport` are mutations subject
to the arming and multiplayer gates, and additionally fail without an integrated
server. `vault.portal.enter` is a mutation under the same gates that also works in
multiplayer, where it needs operator permission to build the frame. See [VAULT.md](VAULT.md) for arguments and results.

## ReplayMod actions (category `replay`)

The optional `replay.*` actions drive ReplayMod. `replay.status` and `replay.list`
are read-only. `replay.open`, `replay.play`, `replay.pause`, `replay.speed`,
`replay.jump` and `replay.exit` are mutations subject to the arming gate. A replay
login counts as local for the multiplayer gate because the replay connection drops
every outbound packet. While a paused replay has stopped client ticks, queued
actions are advanced from the render loop. See [REPLAYMOD.md](REPLAYMOD.md).

## Status

CMA implements protocol version 1 over authenticated HTTP/1.1 on IPv4
loopback. The bridge is disabled by default and starts disarmed every time it is
started. Version 0.7.0 adds bounded cursor events, complete action schemas,
SHA-correlated observation transfer, approved artifact downloads, and an optional
persistent controller.

Version 0.15.1-dev adds private per-clone action-audit retention and legacy-audit
synchronization. Version 0.15.0-dev adds native in-client plans, durable heartbeat journals,
blocking status waits, and per-plan event cursors. Version 0.14.0 adds atomic composite input and lightweight bounded chat,
player-list, and combined client-state reads. Version 0.13.0 preserved an
explicitly configured automatic arm across safe singleplayer logout so title-screen
control remains available. Version 0.9.2
restored that arm after singleplayer login transitions. Version 0.9.1 added the default-off automatic arm
option for isolated test instances. Version 0.9.0 added autonomous benchmark
orchestration; version 0.16.0 moved the benchmark engine into CMA while preserving the repository-owned orchestration
client. It does not broaden the bridge network or filesystem authority.

The bridge exists inside the Minecraft client. `scripts/cma-cli.ps1` is a
short-lived client. `scripts/cma-controller.ps1` is an optional persistent client
that retains commands, responses, events, observations, and its resume cursor.
`scripts/cma-plan.ps1` runs strict durable multi-action plans above the same API.
`scripts/cma-native-plan.ps1` submits one complete plan for execution inside CMA,
which removes per-step bridge polling from normal autonomous work.

## Security model

- The server binds exactly to `127.0.0.1`, never wildcard or LAN interfaces.
- Every endpoint requires `Authorization: Bearer <token>`.
- Every route is versioned under `/v1`; `/health` is not a valid readiness probe.
- A random 256-bit token is generated at `config/cma/bridge-token.txt` when the
  bridge first starts. The token is never printed in chat, status, or logs.
- POSIX systems receive owner-read/write permissions, including the temporary file
  written before the atomic move; if those permissions cannot be applied, the bridge
  does not start and logs the failure. Windows inherits the ACL of the instance's
  `config/cma` directory.
- State-changing actions require local `/cma bridge arm` after every start.
- Disarming cancels queued/running requests submitted through that transport.
- Multiplayer state-changing actions are independently disabled by default.
- Request body, queue depth, rate, timeout, worker count, and worker backlog are
  bounded.
- Only action names in `ActionCatalog` can execute. The protocol cannot request Java
  reflection, shell commands, or arbitrary file reads.
- Artifact downloads require opaque IDs created by an authenticated listing and are
  restricted to diagnostics, screenshots, observation history, and audit/session
  files. The bridge token is never in an approved category.
- Latest observation JPEGs are read only when their SHA-256 matches the current
  immutable observation snapshot.
- `POST /v1/reset` remains available while disarmed so an authenticated controller
  can stop bridge work.

Treat the token like a password. Do not put it directly in a shell command, chat,
source file, screenshot, or agent transcript. Pass its file path to the CLI.

## Enable and operate

Set this in the instance's `config/cma/cma-client.toml` to start automatically:

```toml
[bridge]
enabled = true
```

Dedicated automation instances may also opt into title-screen control:

```toml
[bridge]
enabled = true
autoArmOnStart = true
suppressMouseGrab = true
```

`suppressMouseGrab = true` (also overridable via `-Dcma.suppressMouseGrab=true|false`) prevents hidden or background automation clients from calling native OS cursor grabbing or cursor warping (`GLFW_CURSOR_DISABLED` / `glfwSetCursorPos` / SDL relative mouse mode) so the user's physical mouse cursor is never trapped in an invisible window box. Even when `suppressMouseGrab = false`, an armed client suppresses mouse grab while its window is unfocused.

`autoArmOnStart` is disabled by default and should not be enabled in ordinary or
shared instances. When enabled, anyone able to read that instance's bridge token can
submit state-changing actions immediately after the bridge starts, after a safe
singleplayer login transition, and after returning to the title screen from a
singleplayer world. Outstanding actions are cancelled during logout. CMA logs a warning
on every automatically armed start.

Alternatively, start it for the current process:

```text
/cma bridge start
```

Local lifecycle commands:

```text
/cma bridge status
/cma bridge start
/cma bridge stop
/cma bridge arm
/cma bridge disarm
/cma bridge token rotate
```

Starting or rotating the token always leaves the bridge disarmed. Token rotation
invalidates the old token and restarts a running listener on the configured port.

## CLI

Do not hand-build an HTTP probe. For a running named Prism instance, use the
repository helper; it discovers the actual port and token and performs both
authenticated `/v1/health` and `/v1/status` checks:

```powershell
.\scripts\cma-bridge-ready.ps1 -InstanceName 'CMA Remastered'
```

The result distinguishes process discovery, authentication, running state, armed
state, lifecycle phase, current screen, and player presence. A bridge may be
healthy but intentionally disarmed; that is not a transport failure.

The live registry, session records, observations, diagnostic bundles, and native-plan
journals are stored in CMA's external per-instance runtime rather than inside
`.minecraft/config`. Repository scripts resolve that directory through
`scripts/cma-runtime-paths.ps1`. Package-managed instances write completed-action
audits to the installing clone's verified shadow workspace at
`logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`; the skill also imports
legacy external audits without deleting the source. Set `CMA_RUNTIME_ROOT` in both
the Prism client and the invoking shell only when a non-default central root is
required. Registered clients use that same shadow tree for CMA screenshots and all
other runtime artifacts. The bridge token and runtime/history pointers remain instance-local
under `config/cma`.

Set the token path once for the current PowerShell process:

```powershell
$env:CMA_TOKEN_FILE = 'C:\path\to\instance\.minecraft\config\cma\bridge-token.txt'
```

The default base URL is `http://127.0.0.1:47653`. Override it with
`$env:CMA_BASE_URL` or `-BaseUrl` if the configured port differs.

```powershell
.\scripts\cma-cli.ps1 health
.\scripts\cma-cli.ps1 ready
.\scripts\cma-cli.ps1 status
.\scripts\cma-cli.ps1 actions
.\scripts\cma-cli.ps1 schema -Action world.walk.cardinal
.\scripts\cma-cli.ps1 submit -Action observe.capture -ArgumentsJson '{"reason":"bridge-test"}'
.\scripts\cma-cli.ps1 invoke -Action agent.context -ArgumentsJson '{}' -Compact
.\scripts\cma-cli.ps1 invoke -Action state.full -ArgumentsJson '{"afterSequence":0,"chatLimit":25}' -Compact
.\scripts\cma-cli.ps1 invoke -Action input.apply -ArgumentsJson '{"keys":{"key.forward":true,"key.sprint":true},"yaw":45,"pitch":0,"hotbarSlot":0,"releaseUnspecified":true}' -Compact
.\scripts\cma-cli.ps1 result -RequestId '<client-request-uuid>'
.\scripts\cma-cli.ps1 results -Limit 20
.\scripts\cma-cli.ps1 cancel -RequestId '<client-request-uuid>'
.\scripts\cma-cli.ps1 reset
.\scripts\cma-cli.ps1 events -AfterSequence 0 -WaitMillis 1000
.\scripts\cma-cli.ps1 observation
.\scripts\cma-cli.ps1 image -OutputPath '.\latest-observation.jpg'
.\scripts\cma-cli.ps1 artifacts
.\scripts\cma-cli.ps1 artifacts -Category diagnostics -Limit 20
.\scripts\cma-cli.ps1 artifact -ArtifactId '<64-hex-id>' -OutputPath '.\artifact.json'
```

Native plan operations use a separate focused client:

```powershell
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-plan-example.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId
.\scripts\cma-native-plan.ps1 status -PlanId $planId
.\scripts\cma-native-plan.ps1 wait -PlanId $planId
.\scripts\cma-native-plan.ps1 events -PlanId $planId -AfterSequence 0 -WaitMillis 25000
.\scripts\cma-native-plan.ps1 cancel -PlanId $planId
```

The native endpoints are `POST /v1/plans`, `GET /v1/plans`,
`GET /v1/plans/{uuid}`, `GET /v1/plans/{uuid}/events`, and
`POST /v1/plans/{uuid}/cancel`. Submission is idempotent by `planId` and exact
plan content. Only one native plan may own the controller lease. Mutation still
requires local bridge arming and the multiplayer gate. `waitMillis` is bounded by
the normal bridge event-wait setting and returns immediately on a terminal state.
The submit response stores the UUID at `plan.planId`. HTTP 400 means validation
rejected the plan before execution; fix the payload rather than retrying it. HTTP
409 means the controller lease is occupied or the same `planId` was reused with
different content. Repeating the same `planId` with identical content is
idempotent.

For a mutating action, arm locally first:

```text
/cma bridge arm
```

```powershell
.\scripts\cma-cli.ps1 submit `
  -Action world.turn `
  -ArgumentsJson '{"yawDelta":45,"pitchDelta":0}' `
  -TimeoutTicks 200
```

The CLI generates `requestId` for submissions unless `-RequestId` is supplied. Keep
that UUID to poll or cancel the request. Reusing the same ID and same request is an
idempotent replay. Reusing it with different content returns HTTP 409.

Use `state.chat` with its returned `nextSequence` as the next `afterSequence`
cursor. CMA retains at most 256 incoming messages and returns at most 100 per call;
`truncated` reports that a cursor fell behind retention. `state.players` reads the
current tab list. `state.full` combines compact player/screen/crosshair context,
the synchronized inventory, chat batch, tab list, and CMA-owned key state without
capturing or encoding an image. Chat history is cleared on logout so a later world
or server cannot receive stale records from the previous session. Each chat record
contains plain text, serialized component JSON, root translation key/color when
present, message type, sender UUID, timestamp, and sequence.

The mutating `command` action waits for Minecraft feedback. Its result data reports
`verified`, `acknowledgement`, elapsed ticks, and all correlated feedback. By
default, rejection feedback and no-feedback timeouts fail. Set `feedbackTicks`
between 1 and 100 to change the window. Set `allowUnverified=true` only when a
known server suppresses command feedback and downstream state explicitly verifies
the effect; this returns `acknowledgement=unverified_dispatch`, never a false claim
of server acknowledgement. `clientHandled=true` means a client-registered command
ran locally and nothing was sent to the server; server commands that Forge merges
into its client dispatcher are forwarded dispatches and must be acknowledged.
Client-side parse errors fail as `rejected`. A `FAILED` result from an action that
reported its own failure carries that action's message and data; `exceptionType`
and `stackTrace` are present only when an action threw an unexpected exception. Commands longer than 256 characters
(Minecraft's chat packet limit, which silently truncates) are rejected before dispatch.

`input.apply` is a mutating action. It validates all translation-key names before
changing state, then applies `keys`, optional `yaw`/`pitch`, and optional zero-based
`hotbarSlot` together. Set `releaseUnspecified` to true when replacing the complete
CMA-owned held-key state; cancellation, logout, reset, and disarm still release
all held mappings.

Use `invoke` for normal agent work. It submits once, waits through bounded
`waitMillis` request lookups, and returns the terminal result. Read-only GET
lookups do not consume the state-changing request rate budget; POST requests still
do. `scripts/cma-agent.ps1` additionally resolves a named Prism instance and its
live bridge registry:

```powershell
.\scripts\cma-agent.ps1 state -InstanceName 'CMA Remastered'
.\scripts\cma-agent.ps1 chat -InstanceName 'CMA Remastered' -AfterSequence 42 -Limit 50
.\scripts\cma-agent.ps1 players -InstanceName 'CMA Remastered'
.\scripts\cma-agent.ps1 context -InstanceName 'CMA Remastered'
.\scripts\cma-agent.ps1 guide -InstanceName 'CMA Remastered' -Goal 'mine coal'
.\scripts\cma-agent.ps1 do -InstanceName 'CMA Remastered' -Action world.mine.block `
  -ArgumentsJson '{"x":10,"y":64,"z":10,"expectedSelector":"#forge:ores/coal"}'
```

`state` is the standard first planning read. `context` remains the smaller fallback
when full slots, chat, tab-list, and controlled-key state are unnecessary. The
agent operating procedure is in `docs/AGENT_LIGHTWEIGHT_CONTROL.md`.

## Persistent controller

Run the controller in a dedicated PowerShell process:

```powershell
.\scripts\cma-controller.ps1 `
  -TokenFile 'C:\path\to\instance\.minecraft\config\cma\bridge-token.txt' `
  -Workspace '.\controller-runtime'
```

The default workspace is `<shadow-workspace>/logs/controller-runtime/`, resolved
through the verified external workspace marker. The following paths are relative
to `<shadow-workspace>/logs/`; an explicit `-Workspace` overrides this default:

```text
controller-runtime/
  inbox/
  processed/
  failed/
  observations/
  logs/controller-YYYY-MM-DD.jsonl
  state.json
  plans/
    inbox/
    processed/
    failed/
    process-logs/
    runs/<run-id>/
```

Submit work by atomically placing a JSON file in `inbox/`. Producers should write a
temporary suffix and rename it to `.json` only after the file is complete:

```json
{
  "requestId": "optional-client-uuid",
  "action": "world.turn",
  "arguments": {
    "yawDelta": 45,
    "pitchDelta": 0
  },
  "timeoutTicks": 200
}
```

Accepted request files and bridge responses move to `processed/`. Invalid or
rejected requests move to `failed/` with a structured error. Every submission,
response, event, reconnect, observation, state problem, and controller lifecycle
change is retained in the daily JSONL log.

The controller polls events by sequence and writes `state.json` atomically. It
detects when its cursor fell behind the bounded bridge history. Token rotation is
handled on the next retry because each request rereads the token file. By default,
`observation.completed` events trigger metadata and JPEG download with a SHA-256
verification. Create an empty `controller-runtime/stop` file for a clean shutdown.

Plan JSON files placed atomically in `controller-runtime/plans/inbox/` are launched
through `scripts/cma-plan.ps1` in a hidden child PowerShell process. The controller
records the exact invocation and redirected process output. Accepted plan inputs
move to `plans/processed/`; invalid runner inputs move to `plans/failed/`. Run state
and results remain under `plans/runs/<run-id>/`. Nonterminal runs are resumed when
the controller starts. A `WAITING_OPERATOR` run is never resumed until its uncertain
active action receives an explicit resolution.

See [External orchestration](ORCHESTRATION.md) for the plan format and controls.

## HTTP API

All responses are JSON with `protocolVersion: 1`. Connections close after one
response. Chunked request bodies and `Expect: 100-continue` are rejected.

### `GET /v1/health`

Authenticated process-level liveness response.

### `GET /v1/status`

Returns running, armed, multiplayer gate, address, token fingerprint, queue depth,
limits, and current action. It never returns the token. `player` is the local player
as of the last client tick (world ready, screen, dimension, position, health, on
ground, flying, fall distance, `sampledAt`), answered without queueing an action;
`latestIncidentSequence` and `recentIncidents` (last five) show incidents without
marking them reported. The read-only action list
is in `GET /v1/actions` so frequently polled status stays small.

### `GET /v1/actions`

With `?index=true`, returns a compact index (about a quarter of the full size): each
action's name, category, read-only flag, required argument names and summary. Agents
should start here and fetch `GET /v1/actions/{action}` for the argument detail of the
actions they use. Without it, returns all strict action names, the read-only subset,
and complete machine-readable schemas. Each schema includes category, safety classification, summary, arguments,
required/default state, numeric bounds, and enum values.

The schema is enforced for every action, whether it arrives through `POST /v1/actions`,
a native plan step or a scenario: unknown argument names, missing required arguments,
wrong JSON types (for example `"4"` or `4.5` for an integer, `"yes"` for a boolean),
out-of-range numbers and unlisted enum values are rejected with HTTP 400 and a message
naming the argument and the accepted names. Absent optional arguments receive the
published default. `additionalArgumentsIgnored` is `false`. Every `ui.*` action accepts
`screenEpoch`, which background-lease plan steps require. `status`, `state.full`,
`screen.inspect` and `observe.status` all return the current `screenEpoch`.

### `GET /v1/actions/{action}`

Returns one action schema.

### `POST /v1/actions`

Request:

```json
{
  "protocolVersion": 1,
  "requestId": "3b34b3e7-b6bc-48d1-b780-2cb4e58e18cb",
  "action": "observe.capture",
  "arguments": {
    "reason": "bridge-test"
  },
  "timeoutTicks": 1200
}
```

Unknown top-level fields are rejected. `arguments` is validated by `ActionCatalog`.
Accepted requests return HTTP 202 with both client `requestId` and internal
`cmaRequestId`.

Read-only actions accepted while disarmed are:

- Screenshot and observation capture/status.
- Latest profile report.
- Diagnostics snapshot, bundle, marker, and threads.
- Render status.
- Input bindings, recent events, and conflicts.
- Checkpoint listing and world inspection.
- Wait and assertion actions.

Everything else requires local arming.

### `GET /v1/requests/{requestId}`

Optional `waitMillis` from zero through configured `maxEventWaitMillis` waits for
a terminal result before returning. A timeout returns the current queued/running
result and does not cancel it.

Returns submission metadata and current immutable CMA result. HTTP 410 means the
bounded CMA result history evicted the internal result. A terminal result carries
`incidents`: what happened to the local player up to the moment that action
finished and was not reported yet (death, damage, falls, the void, dimension
changes, opened screens, a lost world), each handed out once; later incidents go
to the next terminal result.

### `POST /v1/requests/{requestId}/cancel`

Requests cancellation through `ControlGateway`.

### `GET /v1/results?limit=64`

Returns recent CMA results. Limit is 1 through 256.

### `POST /v1/reset`

Returns HTTP 202 with `accepted=true`, `completed=false`. Queue cancellation is
requested immediately; input release and auxiliary cleanup run on the client thread.
Mutation admission is blocked while reset is pending. It remains available while
disarmed. Observe action/plan terminal results and cleanup evidence before proceeding.
Disarm, reset and logout revoke admission epochs; re-arming does not revive an old
queued mutation. A standalone disconnect/quit admitted before its own logout may
finish saving; explicit cancellation still applies.

### `GET /v1/events?after=0&limit=64&waitMillis=1000`

Returns events with sequence numbers greater than `after`. `limit` is 1 through
512. `waitMillis` is zero through configured `maxEventWaitMillis`; the request waits
until an event arrives or the interval expires.

The response includes `oldestSequence`, `latestSequence`, and `truncated`.
`truncated=true` means the requested cursor predates retained history. Consumers
must process returned events in order and persist the greatest processed sequence.

Current event types include:

- `bridge.initialized`, `bridge.started`, `bridge.stopped`, `bridge.armed`,
  `bridge.disarmed`, and `bridge.token_rotated`.
- `client.connection` and `client.disconnected`.
- `control.accepted`, `control.cancel_requested`, `control.reset`, and
  `control.completed`.
- `observation.completed`.

Completion events intentionally contain bounded summaries and result-data keys, not
large thread dumps or diagnostic payloads. Retrieve full data through the request
or recent-results endpoints.

### `GET /v1/observations/latest`

Returns the latest immutable semantic observation record.

### `GET /v1/observations/latest/image`

Returns the corresponding `image/jpeg` only after verifying its SHA-256 against the
current snapshot. Response headers include `X-CMA-Frame-ID`,
`X-CMA-Image-SHA256`, and `ETag`.

### `GET /v1/artifacts`

Lists approved categories: `diagnostics`, `screenshots`, `observations`,
`benchmarks`, and `audit`.

### `GET /v1/artifacts?category=diagnostics&limit=128`

Indexes recent regular files under one approved root and returns metadata plus an
opaque 64-hex artifact ID. Symbolic links are not followed. The audit category only
permits `audit.jsonl` and `session.json`.

The `benchmarks` category is restricted to JSON, CSV, gzip, HTML, and generated JPEG files under
the external per-instance CMA runtime's `benchmarks/` directory. It does not expose
custom route files or arbitrary game files.

### `GET /v1/artifacts/{artifactId}`

Downloads a previously indexed artifact if it remains a regular approved file and
does not exceed `maxArtifactBytes`. There is no path argument.

## Status codes

| Code | Meaning |
| --- | --- |
| 200 | Successful query or cancellation acknowledgement. |
| 202 | Action accepted or idempotently replayed. |
| 400 | Invalid HTTP, JSON, field, argument, query, UUID, or timeout. |
| 401 | Missing or invalid bearer token. |
| 403 | Multiplayer state-changing control is disabled. |
| 404 | Unknown endpoint or client request ID. |
| 405 | Unsupported method. |
| 409 | Reused request ID with different content. |
| 410 | Internal result was evicted. |
| 413 | Request body exceeds configured size. |
| 417 | `Expect` is unsupported. |
| 423 | State-changing action attempted while disarmed. |
| 429 | Rate or queue limit exceeded. |
| 431 | HTTP headers exceed 16 KiB. |
| 500 | Unexpected internal bridge failure. |
| 503 | Observation or artifact transfer is unavailable during initialization. |

## Threading

The accept thread and bounded HTTP workers only parse/authenticate requests, create
typed actions, submit through the thread-safe `ControlGateway`, read immutable
results/observations, await the synchronized event ring, and read approved files.
They never read or mutate Minecraft directly. The normal CMA queue starts and ticks
actions on the client thread.

## Current limitations and next milestone

- Event delivery is reconnectable long polling, not WebSocket full duplex.
- No remote/LAN binding.
- No browser CORS support.
- No persisted idempotency records across Minecraft restarts or token rotation.
- Runtime arming is local-command only by design.
- Artifact IDs are process-local and must be obtained from an authenticated listing.
- Diagnostic bundle directories are exposed as individual approved files, not
  dynamically generated ZIP downloads.
- In-game startup and third-party render-stack behavior still require manual testing.

The fast session runner covers Prism launch/reuse and semantic world entry by exact
name, zero-based index, or sole-world fallback. Remaining bridge work is tracked in
`docs/ROADMAP.md`; do not use this limitations section as an implementation backlog.
