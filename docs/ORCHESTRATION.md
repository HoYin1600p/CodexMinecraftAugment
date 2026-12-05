# CMA Plan Orchestration

## Cleanup acknowledgement (0.17.2-dev)

Cancellation acceptance is not completion. Running plans enter `CANCELLING` then
`CLEANING_UP`, retain their controller lease, and tick declared cleanup steps with
their normal verification and deadlines. Cleanup has a 1,000-tick overall safety
deadline; incomplete/failed cleanup is journaled and ends in `NEEDS_ATTENTION`.
Queued plans cancelled before execution need no cleanup. Action failure/timeout
also releases owned input and polls cleanup before the control result becomes
terminal. Do not issue conflicting work based on a cancellation acknowledgement.

New default external runner/controller outputs live beneath the verified shadow
workspace's `logs/` directory. Paths such as `controller-runtime/` below are relative
to that directory unless an explicit `-Workspace` override is supplied. Existing
repository-local runtime directories are not automatically migrated or removed.

## Purpose

Version 0.15.0-dev adds a native plan runtime inside CMA. The agent submits one
bounded plan, then Minecraft executes the typed steps, verification, retries,
cleanup, heartbeat journal, and stall policy locally. This is the preferred path
when reducing model round trips and elapsed orchestration time matters.

Version 0.10.0 also provides a durable external plan runner above the authenticated CMA
protocol-v1 bridge. It coordinates existing typed CMA actions; it does not execute
Minecraft code, shell commands, arbitrary Java, reflection, or arbitrary filesystem
requests inside the client.

Use orchestration when one operator or agent request requires multiple actions,
terminal-result checks, retries, observations, cleanup, and a reconstructable run
record. Continue using `cma-cli.ps1` for one action and Minecraft's local scenario
engine when one in-client scenario file is sufficient.

For short interactive sequences where retry/resume/cleanup policy is unnecessary,
use `scripts/cma-fast-session.ps1`. It keeps one process alive across startup,
world entry, action submission, and polling; see `docs/FAST_SESSION.md`.

`examples/orchestration/vro-benchmark-matrix.json` demonstrates an autonomous
native CMA benchmark run. It checks the required mods, configures session-only measurement
settings, waits for stable frame pacing, runs five VRO-enabled and five VRO-disabled
trials (`compare-exact`, count `5`), and leaves
the benchmark recorder dormant. Result files can then be listed and downloaded
from the bridge's `benchmarks` artifact category.

## Entry Points

The preferred native runner is:

```powershell
$env:CMA_TOKEN_FILE = 'C:\path\to\.minecraft\config\cma\bridge-token.txt'
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-plan-example.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId
.\scripts\cma-native-plan.ps1 wait -PlanId $planId
```

When nothing needs to happen between submission and completion, use one process:
`.\scripts\cma-native-plan.ps1 run -PlanPath <plan.json> -Compact` submits the plan and
prints only its terminal snapshot, including saved `variables`.

The submit response stores the UUID at `plan.planId`, not `plan.id`. One quiet
`wait` process can block until completion. Use `events` with `-AfterSequence` for
heartbeats and incremental findings. Native
events and the terminal summary are retained under the instance's
`<external-runtime>/plans/<plan-uuid>/` directory. Only one native plan owns control at a
time. A second submission receives HTTP 409 until the first reaches a terminal
state.

HTTP 400 means CMA rejected the native plan schema, action, arguments, verification,
or policy before execution. Correct the payload; do not retry it unchanged. HTTP
409 means another native plan owns the controller lease, or a caller reused a
`planId` with different content. Repeating the same `planId` with identical content
is an idempotent lookup/submission.

The older process-resumable external runner is:

```powershell
.\scripts\cma-plan.ps1
```

The persistent controller also watches:

```text
controller-runtime/plans/inbox/
```

The bridge must be running. State-changing actions still require local
`/cma bridge arm`, and multiplayer mutation still requires the independent client
configuration gate. Orchestration never bypasses those controls.

Set the token path without placing the token itself on a command line:

```powershell
$env:CMA_TOKEN_FILE = 'C:\path\to\.minecraft\config\cma\bridge-token.txt'
```

## Operations

Validate against the currently running client's live action schemas:

```powershell
.\scripts\cma-plan.ps1 validate `
  -PlanPath '.\examples\orchestration\observation-smoke-test.json'
```

Start a foreground run:

```powershell
.\scripts\cma-plan.ps1 start `
  -PlanPath '.\my-plan.json' `
  -RunId 'shader-regression-001'
```

`RunId` is optional for `start`; a UUID is generated when omitted. IDs contain 1
through 64 letters, numbers, dots, dashes, or underscores.

Inspect or control a run:

```powershell
.\scripts\cma-plan.ps1 status -RunId 'shader-regression-001'
.\scripts\cma-plan.ps1 pause -RunId 'shader-regression-001'
.\scripts\cma-plan.ps1 continue -RunId 'shader-regression-001'
.\scripts\cma-plan.ps1 cancel -RunId 'shader-regression-001'
.\scripts\cma-plan.ps1 resume -RunId 'shader-regression-001'
```

Pause takes effect before the next action. It does not suspend an action already
executing inside Minecraft. Cancel asks CMA to cancel the active action, then runs
the plan cleanup list.

An uncertain mutating action requires an explicit decision:

```powershell
.\scripts\cma-plan.ps1 resolve `
  -RunId 'shader-regression-001' `
  -Resolution resubmit

.\scripts\cma-plan.ps1 resume -RunId 'shader-regression-001'
```

Allowed resolutions are:

- `resubmit`: explicitly accept possible duplicate side effects and retry.
- `succeeded`: record operator-confirmed success and continue.
- `failed`: record operator-confirmed failure and apply normal failure policy.

## Plan Format

### Native format

Native plans accept only `schemaVersion`, `name`, `description`, optional JSON
`variables`, `defaults`, `steps`, and `cleanup`. Each step accepts only `id`,
`label`, `action`,
`arguments` (or `args`), `retry`, `monitor`, `verify`, `when`, `save`, and
`onFailure`. Unknown structural fields and simultaneous `arguments`/`args` are
rejected so misspelled safety or heartbeat policy cannot silently use a default.

```json
{
  "schemaVersion": 1,
  "name": "verified-move",
  "variables": {"targetX": 12},
  "defaults": {"heartbeatTicks": 20, "timeoutTicks": 1200},
  "steps": [{
    "id": "move",
    "action": "teleport",
    "arguments": {"x": "${targetX}", "y": 80, "z": 4, "yaw": 0, "pitch": 0},
    "retry": {"maxAttempts": 2, "delayTicks": 20, "allowMutating": true},
    "monitor": {"deadlineTicks": 200, "noProgressTicks": 80},
    "verify": {"type": "player.position", "x": 12, "y": 80, "z": 4, "tolerance": 1},
    "onFailure": "attention"
  }],
  "cleanup": [{"id": "release", "action": "key.release_all"}]
}
```

Native structural limits are:

- `schemaVersion` must be `1`; `name` is 1-120 characters.
- A plan has at least one main step and at most 512 combined main/cleanup steps.
- Step IDs are unique and match `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`.
- Action names match `[a-z0-9_.-]{1,80}` and must exist in the live action catalog.
- Use variable names matching `[A-Za-z_][A-Za-z0-9_.-]{0,63}` for exact
  substitution and result capture. Values may be any JSON value.
- Defaults are `timeoutTicks:1200`, `heartbeatTicks:20`,
  `noProgressTicks:0`, `maxAttempts:1`, and `retryDelayTicks:20`.
- Timeouts/deadlines are 1-72000 ticks, heartbeat is 1-1200 ticks,
  no-progress is 0-72000 ticks, attempts are 1-10, retry delay is 0-1200 ticks,
  and `retryDelayMillis`/`delayMillis` is 0-60000 ms.

Retries of mutating actions with more than one attempt require
`allowMutating:true`. `onFailure` is `stop`, `continue`, or `attention`; normal
steps default to `attention` and cleanup defaults to `continue`. Stalls eventually
produce `NEEDS_ATTENTION`. CMA always releases its held input during recovery and
stops Baritone for navigation/harvesting steps.

Verification types are `action.success`, `player.alive`, `player.position`,
`dimension`, `screen`, `inventory.count`, `crosshair.block`, `variable`, and
`result.field`. `when` uses the same predicate format before starting a step.
`save` maps variable names to result paths such as `data.itemCount`; later arguments
may use exact typed `${name}` substitution or embed primitive variables in text.
Paths address the result JSON as the bridge returns it, including nested objects
such as `data.inventory.menuId` and zero-based list indexes such as
`data.inventory.slots.0.item`. Saved values are also returned in the plan snapshot
(`plan.variables`, from `GET /v1/plans/{id}` and the terminal wait), so a plan
submitted up front can report what it observed without extra calls. Saved outputs
are bounded to 16 KB per plan; a value that would exceed it is skipped and a
`plan.output_truncated` event is published. Save only what the caller needs.
An exact `${name}` value preserves the complete JSON value and type. Interpolation
inside a larger string uses primitive variables only and always produces a string.

Spark actions return structured fields. `profile.timed` exposes `name`,
`durationTicks`, `viewerUrl`, `rawDataUrl`, and `capturedAt`; `profile.report`
exposes `viewerUrl`, `key`, `rawDataUrl`, and `capturedAt`. Native event summaries
list compact `dataKeys`, not every value. Preserve URLs explicitly when later steps
need them:

```json
"save": {
  "sparkViewerUrl": "data.viewerUrl",
  "sparkRawDataUrl": "data.rawDataUrl"
}
```

The terminal state must be `SUCCEEDED` and any declared verification must pass;
successful HTTP dispatch alone is not completion. A `diagnostics.bundle` includes
the latest Spark report in `diagnostics.json` when one is available.

Reproduce the focused native acceptance regression with:

```powershell
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-acceptance-regression.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId
.\scripts\cma-native-plan.ps1 wait -PlanId $planId
```

The heartbeat is an append-only liveness record, not a completion claim. Changed
semantic fingerprints generate `step.progress`. A plan that starts but exceeds a
declared deadline or no-progress window cancels that action, releases controlled
input, applies bounded retry policy, and eventually records `NEEDS_ATTENTION` with
the step, attempt, reason, and journal path.

### External process-resumable format

```json
{
  "schemaVersion": 1,
  "name": "turn-and-inspect",
  "description": "Example orchestration plan.",
  "defaults": {
    "timeoutTicks": 1200,
    "completionTimeoutSeconds": 120,
    "maxAttempts": 1,
    "retryDelayMillis": 1000,
    "retryStatuses": ["FAILED", "TIMED_OUT", "ORCHESTRATOR_TIMEOUT"],
    "observe": "none",
    "onFailure": "stop"
  },
  "steps": [
    {
      "id": "turn-left",
      "action": "world.turn",
      "arguments": {
        "yawDelta": -45,
        "pitchDelta": 0
      },
      "observe": "after",
      "resumePolicy": "manual"
    },
    {
      "id": "inspect-target",
      "action": "world.inspect.crosshair",
      "arguments": {},
      "onFailure": "continue"
    }
  ],
  "cleanup": [
    {
      "id": "release-input",
      "action": "key.release_all",
      "arguments": {}
    }
  ]
}
```

Top-level fields are strict:

| Field | Required | Meaning |
| --- | --- | --- |
| `schemaVersion` | Yes | Must be `1`. |
| `name` | Yes | Human-readable run name, 1 through 128 characters. |
| `description` | No | Human context retained in the immutable plan copy. |
| `defaults` | No | Default execution policy inherited by steps and cleanup. |
| `steps` | Yes | One or more ordered action steps. |
| `cleanup` | No | Ordered actions attempted after success, failure, or cancellation. |

Steps plus cleanup are limited to 512 entries and the plan file is limited to
1 MiB. Step IDs are unique across both lists.

## Step Fields

| Field | Required | Meaning |
| --- | --- | --- |
| `id` | Yes | Stable unique step ID. |
| `action` | Yes | Exact action name from `GET /v1/actions`. |
| `arguments` | No | Action argument object; defaults to empty. |
| `timeoutTicks` | No | Minecraft action timeout sent to the bridge. |
| `completionTimeoutSeconds` | No | External wall-clock wait before cancellation. |
| `retry` | No | Explicit retry policy. |
| `observe` | No | `none`, `before`, `after`, `both`, or `on_failure`. |
| `onFailure` | No | `stop` or `continue`. Cleanup always continues. |
| `resumePolicy` | No | `manual` or `resubmit` for uncertain outcomes. |

The runner fetches live schemas before validation and rejects unknown actions,
missing required arguments, wrong primitive types, invalid UUIDs, out-of-range
numbers, invalid enum values, unknown action arguments, partial optional block
coordinates, excessive timeouts, and unknown plan policy fields.
Minecraft remains the final argument-validation boundary.

## Retry Policy

```json
{
  "retry": {
    "maxAttempts": 3,
    "delayMillis": 1000,
    "statuses": ["FAILED", "TIMED_OUT", "ORCHESTRATOR_TIMEOUT"],
    "allowMutating": false
  }
}
```

`maxAttempts` is 1 through 10 and delay is 0 through 60,000 milliseconds. Retry
statuses may include `FAILED`, `CANCELLED`, `TIMED_OUT`,
`ORCHESTRATOR_TIMEOUT`, and `UNKNOWN`.

Read-only actions may retry under ordinary policy. A state-changing action with
more than one attempt is rejected unless `retry.allowMutating` is explicitly
`true`. This prevents a generic retry default from duplicating chat, commands,
attacks, interactions, movement, or configuration changes.

Each attempt receives a new client request UUID. A transport-level replay of the
same attempt retains the same UUID and uses bridge idempotency.

## Resume And Uncertainty

The runner writes active state before submitting an action. On restart it queries
the retained request UUID:

- A known queued/running request continues to be polled.
- A terminal result is recorded normally.
- A missing or evicted read-only request may be safely resubmitted.
- A missing or evicted mutating request defaults to `WAITING_OPERATOR`.
- `resumePolicy: "resubmit"` is an explicit plan-author opt-in to possible
  duplicate mutation.

The conservative stop exists because a process can fail after Minecraft performed
an action but before the external runner recorded its result. Automatic replay
cannot prove whether a mutating action already happened.

Only one process may own a run. The runner holds an exclusive `run.lock` for its
lifetime. Plan copies are hashed at creation and rechecked on resume.

## Observations

Observation checkpoints submit the normal read-only `observe.capture` action.
After success the runner downloads metadata and JPEG, rereads metadata, and accepts
the files only when frame ID and SHA-256 remain identical. It retries the transfer
three times if a newer observation commits during the read.

Observation checkpoint errors are logged but do not replace the action's own
success or failure. Use an explicit `observe.capture` or assertion step when the
capture itself must determine plan success.

## Cleanup And Failure Recovery

Cleanup runs after:

- all steps succeed;
- a step stops the plan;
- operator cancellation;
- external completion timeout;
- an ordinary failed or timed-out CMA action.

Cleanup entries continue after individual cleanup failures. A cleanup failure turns
an otherwise successful run into `FAILED`.

The outer runner fault boundary also makes a best-effort attempt to cancel the
known active request and execute remaining cleanup. A process kill, power loss, or
machine failure cannot execute cleanup immediately; resume the run after recovery.

## Run Files

Standalone default:

```text
orchestrator-runtime/
  runs/<run-id>/
    plan.json
    state.json
    run.lock
    events.jsonl
    attempts/<step-id>-<attempt>.json
    observations/<frame>-<step>-<position>.json
    observations/<frame>-<step>-<position>.jpg
    pause
    cancel
```

`plan.json` is the immutable retained source. `state.json` is atomically replaced
and records phase, status, cursors, active request, attempts, failure counts,
operator resolution, and timestamps. `events.jsonl` records full action arguments,
request IDs, retries, bridge outages, observations, cleanup, controls, and errors.

Run statuses include `PENDING`, `RUNNING`, `PAUSED`, `CLEANUP`,
`WAITING_OPERATOR`, `SUCCEEDED`, `FAILED`, and `CANCELLED`.

## Persistent Controller Inbox

Run the controller normally:

```powershell
.\scripts\cma-controller.ps1 `
  -TokenFile 'C:\path\to\bridge-token.txt' `
  -Workspace '.\controller-runtime'
```

Write a plan to a temporary filename and rename it to `.json` only after the write
finishes:

```text
controller-runtime/plans/inbox/my-plan.json
```

The controller launches the same runner in a hidden child PowerShell process. It
records executable, arguments, run ID, stdout, stderr, and exit code. The child
keeps plan execution independent from controller event polling. Nonterminal runs
are resumed when the controller starts; `WAITING_OPERATOR` runs remain stopped.

Creating `controller-runtime/stop` requests controller shutdown and is passed to an
active plan as cancellation, allowing cleanup before exit.

## Exit Codes

| Code | Meaning |
| --- | --- |
| `0` | Validation passed, management control accepted, or run succeeded. |
| `2` | Run reached `FAILED` or `CANCELLED`. |
| `3` | Run stopped at `WAITING_OPERATOR`. |
| `1` | Invalid input, bridge/protocol failure, lock conflict, or runner fault. |

## Verification

The isolated acceptance harness does not launch Minecraft:

```powershell
.\scripts\tests\Test-CmaPlan.ps1
```

It starts a loopback mock bridge and verifies:

- live schema validation;
- a successful multi-step run;
- failed-attempt retry;
- SHA-correlated observation retention;
- cleanup;
- uncertain mutating-action refusal;
- operator resolution and resume;
- persistent-controller plan inbox processing and clean shutdown.

Real acceptance still requires the Forge client, local bridge arming for mutation,
the intended mod stack, and in-game observation of movement/render behavior.
