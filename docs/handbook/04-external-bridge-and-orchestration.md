# Chapter 4: External Bridge, Native Plans, and Orchestration

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [03 Local Commands](03-local-commands.md) · Next: [05 Observations & World Recipes](05-observations-and-world-recipes.md)

## 6 (continued). External bridge, orchestration, and Prism control

### 6.18 External bridge lifecycle

The bridge is disabled in configuration by default and always starts disarmed. See
[`docs/BRIDGE.md`](../BRIDGE.md) for the complete protocol and CLI contract.

#### `/cma bridge status`

Reports running and armed state, loopback address, token path/fingerprint, queue and
request limits, event sequence range, transfer availability, artifact categories,
multiplayer state/gate, and current action. It never prints the bearer token.

#### `/cma bridge start`

Starts protocol-v1 HTTP on the configured IPv4 loopback port for this process. It
creates `config/cma/bridge-token.txt` when absent and leaves the bridge disarmed. It also
cancels a pending startup bind retry. Type it in the chat screen: it is a client command,
so `LocalPlayer.chat` (as used by some automation mods) sends it to the server instead.

#### `/cma bridge stop`

Disarms, requests cancellation of outstanding bridge actions, closes the listener,
and stops bounded worker threads.

#### `/cma bridge arm`

Locally permits state-changing bridge actions. It fails if the listener is not
running. The bridge must be armed again after start or token rotation. Normal
installs also disarm on logout. An isolated instance with explicit
`autoArmOnStart=true` preserves its arm after safe singleplayer logout so an agent
can continue at the title screen; outstanding actions are still cancelled. When
`allowMultiplayerControl=true` is also set, the arm survives a multiplayer
disconnect too, so a disposable QA client can reconnect after a proxy kick or
server transfer. Without both opt-ins a multiplayer logout disarms.

#### `/cma bridge disarm`

Rejects new state-changing bridge actions and requests cancellation of outstanding
bridge actions. Authenticated read-only queries and emergency reset remain usable.

#### `/cma bridge token rotate`

Generates a new random 256-bit token, invalidates the old token, and restarts a
running listener in the disarmed state. The token is stored only in the token file.

### 6.19 External controller

`scripts/cma-cli.ps1` supports one-shot readiness, health, status, schema, action, result,
event, observation, image, artifact-list, and artifact-download operations. Always
pass the token file path; never put the bearer token itself in a command or log.

For the first check against a named Prism instance, use:

```powershell
.\scripts\cma-bridge-ready.ps1 -InstanceName 'MyInstance'
```

This resolves the exact game root, live runtime registry, process ID, current
loopback port, and token file, then calls authenticated `/v1/health` and
`/v1/status`. Every bridge route requires the bearer token and uses `/v1`.
Unauthenticated `http://127.0.0.1:<port>/health` is not a valid CMA test. A result
with `running=true` and `armed=false` means the bridge is healthy but intentionally
refusing mutations; it does not mean CMA is unavailable at the title screen.

For continuous operation, start:

```powershell
.\scripts\cma-controller.ps1 `
  -TokenFile 'C:\path\to\instance\.minecraft\config\cma\bridge-token.txt' `
  -Workspace '.\controller-runtime'
```

The controller creates:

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

An inbox request is a JSON object with `action`, optional `requestId`, optional
`arguments`, and optional `timeoutTicks`. Producers must finish a temporary file and
rename it to `.json`; the controller treats every visible `.json` as complete.
Accepted inputs and responses move to `processed/`. Rejected inputs and structured
errors move to `failed/`.

The controller retains every submitted command and arguments, bridge response,
event, connection failure, state recovery, observation download, and lifecycle
change in daily JSONL. It saves the event cursor atomically in `state.json`, rereads
the token file for every request, and resumes after Minecraft or controller
restarts. Create an empty `controller-runtime/stop` file to request clean shutdown.

By default, an `observation.completed` event downloads the current immutable
observation JSON and JPEG. The controller verifies the JPEG SHA-256 before recording
success.

### 6.20 Native in-client plans

For multi-step work on CMA 0.15 or newer, use the native plan runtime first. It
accepts one complete bounded plan through `POST /v1/plans` and executes all typed
actions on the Minecraft client tick without requiring an external agent to submit,
poll, inspect, and re-plan every ordinary step.

```powershell
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-plan-example.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId

.\scripts\cma-native-plan.ps1 wait -PlanId $planId
.\scripts\cma-native-plan.ps1 events -PlanId $planId `
  -AfterSequence 0 -WaitMillis 25000
.\scripts\cma-native-plan.ps1 cancel -PlanId $planId

# Submit and wait in one process; prints the terminal snapshot with saved variables.
.\scripts\cma-native-plan.ps1 run -PlanPath '.\examples\orchestration\native-plan-example.json' -Compact
```

The returned identifier is `plan.planId`, not `plan.id`. A structurally invalid
plan, unknown action, invalid argument, or unsafe retry policy returns HTTP 400.
Correct the payload instead of retrying it unchanged. HTTP 409 means another plan
owns the controller lease, or a reused `planId` has different content.

Every plan has one UUID, immutable submitted definition, append-only
`events.jsonl`, and terminal `summary.json` under
`<external-runtime>/plans/<plan-uuid>/`. Event records include timestamps and monotonically
increasing per-plan sequence numbers. Normal lifecycle types are `plan.accepted`,
`plan.started`, `step.attempt`, `step.started`, `step.heartbeat`, `step.progress`,
`step.retrying`, `step.succeeded`, `step.failed`, `step.stalled`, cleanup records,
and one terminal `plan.*` event.

A heartbeat proves the client tick and plan state machine are alive. Progress is a
separate semantic fingerprint change. Plan authors may set a step deadline and an
optional no-progress window. A stall cancels the current action, releases CMA-owned
input, stops Baritone for navigation/harvesting work, and applies only the declared
bounded retry. Unresolved stalls and `onFailure:"attention"` end as
`NEEDS_ATTENTION`; they do not loop silently.

Conditions (`when`), local JSON variables, result capture (`save`), typed
`${name}` argument substitution, cleanup, and live-state verification are supported.
Verification predicates cover player life/position, dimension, screen, inventory
counts, crosshair block, variables, and result fields. Mutating retries require
`retry.allowMutating:true`. Only one native plan owns the controller lease, and all
normal bridge arming and multiplayer gates still apply.

Future agents must submit a complete native plan whenever the request can be
expressed with existing actions. Monitor the event cursor in one blocking call.
Perform a broader state or visual inspection only after `NEEDS_ATTENTION`, a
terminal failure, or silence beyond the step deadline plus one heartbeat interval.
Do not return to one-command-at-a-time orchestration for ordinary movement,
benchmark setup, waits, verification, and cleanup.

The exact native schema, monitor bounds, endpoints, example, and legacy runner
comparison are in `docs/ORCHESTRATION.md`.

### 6.20b External process-resumable orchestration

`scripts/cma-plan.ps1` coordinates strict multi-action plans above protocol 1. It
validates every action and argument against the running client's live schema, then
persists an immutable plan copy, SHA-256, step and cleanup cursors, active request,
per-attempt results, observation checkpoints, operator decisions, and terminal
status.

Primary operations are:

```powershell
.\scripts\cma-plan.ps1 validate -PlanPath '.\plan.json'
.\scripts\cma-plan.ps1 start -PlanPath '.\plan.json' -RunId 'test-001'
.\scripts\cma-plan.ps1 status -RunId 'test-001'
.\scripts\cma-plan.ps1 pause -RunId 'test-001'
.\scripts\cma-plan.ps1 continue -RunId 'test-001'
.\scripts\cma-plan.ps1 cancel -RunId 'test-001'
.\scripts\cma-plan.ps1 resume -RunId 'test-001'
.\scripts\cma-plan.ps1 resolve -RunId 'test-001' -Resolution failed
```

Pause applies between actions. Cancel asks CMA to cancel the active request and then
runs cleanup. A missing or evicted read-only request may be resubmitted safely. A
mutating request with an uncertain outcome stops at `WAITING_OPERATOR` unless its
plan explicitly selected `resumePolicy: "resubmit"`. Operator resolutions are
`resubmit`, `succeeded`, and `failed`.

Retries are disabled by default. Read-only retries may be configured normally.
State-changing retries require the explicit `retry.allowMutating: true` field.
Cleanup always continues after individual cleanup failures and is attempted on
success, action failure, cancellation, timeout, and unexpected runner failure.

The standalone workspace defaults to `orchestrator-runtime/runs/<run-id>/`. The
persistent controller also accepts complete plan JSON files under
`controller-runtime/plans/inbox/`, starts the same runner in a hidden child process,
retains stdout/stderr, and resumes nonterminal runs when the controller restarts.

The complete format, retry and resume semantics, file layout, exit codes, and
acceptance procedure are in `docs/ORCHESTRATION.md`. The read-only starting example
is `examples/orchestration/observation-smoke-test.json`.

### 6.21 Fast session and sequence runner

Use `scripts/cma-fast-session.ps1` for interactive work where durable-plan recovery
is unnecessary and startup latency matters. It reuses a bridge that is already
running or launches the named instance through Prism, adaptively waits for CMA,
optionally enters a selected singleplayer test world, and executes 1-512 actions
from one process with 25-150 ms result polling.

Each step is one bridge POST. The bridge allows `requestsPerMinute` POSTs per fixed
60 s window (default 240); on HTTP 429 the script waits for the window to reset and
resubmits the same idempotent request ID (up to 75 s) instead of failing part-way.
For hundreds of bulk commands (summons, setblocks) prefer native plans: one POST runs
many steps, but a plan body must stay under `maxRequestBytes` (64 KiB by default), so
split large builds into plans of about 150 compact steps. `cma-native-plan.ps1` clamps
`-WaitMillis` to the bridge's `maxEventWaitMillis` (default 25000).

When an instance has multiple saves, pass `-WorldName '<exact name>'` or
`-WorldIndex <zero-based index>` instead of relying on sole-world selection. The
launcher trusts the active CMA runtime PID and waits for GLFW to publish the game
window before attempting foreground control, because the bridge can become ready
first. Linux has no native window handle: the live registered process is the
window owner, and focus is confirmed through the runtime registry ([section 6.22](#622-prism-command-interface)).

Title-screen entry uses `screen.enter_world`. This action accepts a title
screen containing the localized Singleplayer button, a `DisconnectedScreen` (it
returns to the title screen first) or an existing `SelectWorldScreen`; it selects by exact `name`, current `index`, or requires one
sole world when neither is supplied. `screen.worlds` and `screen.open_world` are
lower-level actions and require `SelectWorldScreen` already to be open.

```powershell
.\scripts\cma-fast-session.ps1 ready `
  -InstanceName 'MyInstance' `
  -Port <port>

.\scripts\cma-fast-session.ps1 run `
  -InstanceName 'MyInstance' `
  -Port <port> `
  -SequencePath '.\examples\orchestration\fast-sequence-example.json'

.\scripts\cma-agent.ps1 state -InstanceName 'MyInstance'
.\scripts\cma-agent.ps1 chat -InstanceName 'MyInstance' -AfterSequence 42 -Limit 50
.\scripts\cma-agent.ps1 players -InstanceName 'MyInstance'
```

The runner preserves every request/result and timing under
`fast-session-runtime/<session-id>/`. It never writes the bridge token into its
logs. It does not bypass arming or multiplayer control policy. See
`docs/FAST_SESSION.md` for the sequence schema, exact options, retained output, and
mock acceptance test.

Version 0.14.0 additionally discovers the port from the selected instance,
captures `input.catalog` before work, selects worlds semantically, foregrounds only
actions whose schema says `focused`, and supports conditions and explicit retries.
Version 0.15 adds exact `-WorldName` and zero-based `-WorldIndex` selection. The
complete workflow and safety rules are in
`docs/AUTONOMOUS_CONTROL.md`.

Every future agent must also follow `docs/AGENT_LIGHTWEIGHT_CONTROL.md`. It defines
the required first state read, independent chat cursor, atomic input batching,
explicit release cleanup, cheapest-correct-read table, and visual-capture
escalation rules for CMA 0.14 and newer.

### 6.22 Prism command interface

Use `scripts/prism-codex.ps1` to list, resolve, inspect, or launch Prism instances
without taking desktop control:

```powershell
.\scripts\prism-codex.ps1 list
.\scripts\prism-codex.ps1 resolve -Instance 'MyInstance'
.\scripts\prism-codex.ps1 status -Instance 'MyInstance'
.\scripts\prism-codex.ps1 launch -Instance 'MyInstance'
```

On Linux, platform differences live in `scripts/cma-platform.ps1`. Prism defaults to
`$XDG_DATA_HOME/PrismLauncher` (or `~/.local/share/PrismLauncher`, then the Flatpak data
directory) and the launcher to `prismlauncher` on `PATH`. Java processes are read with
`Get-Process` command lines instead of CIM. Launch starts Prism through `setsid` with
stdin from `/dev/null` and output in a `prism-runtime` log, so the client neither holds
the caller's pipes open nor stops when the caller's session ends. Focus-requiring
fast-session steps use the runtime registry's `windowFocused`, then KWin scripting
(KDE), `xdotool` or `wmctrl` (X11); otherwise they fail with a request to focus the
window manually. The multi-pack benchmark campaign (`Invoke-CmaFourPackCampaign.ps1`), `Set-PrismJavaProfile.ps1` and
the Minecraft Control companion scripts remain Windows-only and say so immediately.

Resolution is exact and prefers the instance folder ID before the display name.
Ambiguous display names fail closed. Launch uses Prism's official `--launch`
interface and returns immediately by default; Prism continues to select the saved
account, Java executable, memory, environment, pre-launch commands, and JVM
arguments. `launch -OfflineName <name>` passes Prism's `--offline <name>` for local
offline-mode QA players that have no Prism account; it validates the username and is
exclusive with `-Profile`. Every request and response is retained under
`prism-runtime/<UTC-date>/events.jsonl`. See `docs/PRISM_CONTROL.md`.

Game-root discovery supports both `<instance>/.minecraft` and
`<instance>/minecraft`. It prefers the candidate containing a live CMA registry or
normal populated game markers, and uses `.minecraft` only as the fallback when an
empty instance has neither directory.

Use `scripts/cma-instance.ps1` for a retained `list`, `status`, `build`, `deploy`, `install-mod`,
`configure-bridge`, `launch`, `ready`, `restart`, `quit`, or `stop` workflow. Deployment refuses running clients,
backs up prior CMA jars, verifies the copied hash, and requires exactly one enabled CMA jar. `quit` / `stop`
sends `client.quit`, waits up to `-TimeoutSeconds` for exit and reports a stall when the log shows a completed
shutdown but the process lingers; add `-ForceAfterShutdownSeconds <n>` to kill that exact process `n` seconds
after the shutdown evidence. For fresh test worlds on stopped or running instances, use `scripts/cma-new-world.ps1`
(pass `-Instance <name>` or set `CMA_DEFAULT_INSTANCE`).
