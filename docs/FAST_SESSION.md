# CMA Fast Session Runner

## Purpose

`scripts/cma-fast-session.ps1` removes avoidable startup and per-action overhead
from interactive agent work. One process reads the bridge token once per invocation,
reuses an already-running client when possible, launches through Prism when needed,
enters a selected singleplayer test world, and executes an optional action sequence
with 25-150 ms adaptive result polling.

Instance display names are resolved through `scripts/prism-codex.ps1` to exact
Prism folder IDs. `GameRoot` is normally discovered automatically.

It does not bypass bridge arming, multiplayer mutation policy, Minecraft server
authority, Prism's saved Java/JVM settings, or CMA's serialized action queue.

## Ready Command

```powershell
.\scripts\cma-fast-session.ps1 ready `
  -InstanceName 'MyInstance' `
  -WorldName 'TestWorld'
```

The runner discovers the live bridge port from that instance's atomic runtime
registry, then falls back to its `cma-client.toml` and finally port 47653. An
explicit `-Port` still overrides discovery. If that instance's bridge answers, it reuses
it. Otherwise, it resolves the name and asks Prism Launcher to execute
`--launch <instance-folder-id>`, which keeps the instance's configured Java
executable and JVM arguments. Bridge readiness uses adaptive polling rather than a
fixed startup sleep.

`EnterOnlyWorld` defaults to true. The runner invokes `screen.enter_world`, which
finds the localized `Singleplayer` control semantically from the title menu or
continues from an already-open world list. Prefer exact
`-WorldName '<level name>'` selection. `-WorldIndex <zero-based index>` is available
when names cannot be used, but is less stable if saves are added or reordered. With
no selector, world entry succeeds only when exactly one save exists. Use
`-EnterOnlyWorld $false` only when the caller intentionally handles world selection
itself.

The bridge can become ready before GLFW publishes the Minecraft window. Cold-start
world entry waits for the active CMA runtime PID to own a usable game window before
performing foreground input; do not add arbitrary startup sleeps around `ready`.

`KeepForeground` defaults to false. Each action schema declares `none`, `visible`,
or `focused`; the runner foregrounds the exact Minecraft process only for focused
actions. On Linux the runner first checks the runtime registry's `windowFocused`,
then activates the window through KWin scripting (KDE), `xdotool` or `wmctrl`
(X11) and waits up to three seconds for the registry to confirm focus; a
`focus.activated` event records the route. A focused step fails if focus cannot be
confirmed. Force full-session focus for controlled visual benchmarks with:

```powershell
-KeepForeground $true
```

### Creating a new world

Reusing an existing save is preferred. Agents that need a new test world run `scripts/cma-new-world.ps1 '<world name>' [-Instance '<name>']`: it calls
`ready -CreateWorldName` with creative, cheats on and superflat (pass `-Instance` or set `$env:CMA_DEFAULT_INSTANCE`). Use `ready` directly only for other settings.

`ready -CreateWorldName '<name>'` creates a world from the title screen with the bridge action
`screen.create_world` instead of entering a saved one, and reports `createdWorld`
(`name`, `folderId`, `worldType`, `gameMode`, `cheats`). `-CreateWorldOptionsJson` takes a JSON object with
`gameMode` (`survival|creative|adventure|spectator`), `cheats` (bool), `worldType`
(`default|flat|large_biomes|amplified|debug`), `seed` (string or integer) and `generateStructures` (bool):

```powershell
.\scripts\cma-fast-session.ps1 ready -InstanceName 'X' -CreateWorldName 'Test 1' `
  -CreateWorldOptionsJson '{"gameMode":"creative","cheats":true,"worldType":"flat"}'
```

It cannot be combined with `-WorldName`, `-WorldFolderId`, `-WorldIndex`, `-MenuOnly` or `-EnterOnlyWorld false`, and it
is refused when a world is already open. Option values are validated before any bridge call.

`-EnterOnlyWorld` and `-KeepForeground` take `true`, `false`, `1`, `0`, `$true` or `$false`
(any case). They also bind when the script is started as `pwsh -File`, where every value arrives
as a string: `pwsh -NoProfile -File .\scripts\cma-fast-session.ps1 ready -InstanceName X -KeepForeground true`.
Any other value is refused with an explicit message.

## Sequence Command

```powershell
.\scripts\cma-fast-session.ps1 run `
  -InstanceName 'MyInstance' `
  -SequencePath '.\examples\orchestration\fast-sequence-example.json'
```

A sequence contains 1-512 ordered steps:

```json
{
  "steps": [
    {
      "id": "inspect",
      "action": "inventory.inspect",
      "arguments": {},
      "timeoutTicks": 1200,
      "wallTimeoutSeconds": 180,
      "retryCount": 1,
      "retryDelayMilliseconds": 250,
      "continueOnFailure": false
    },
    {
      "id": "only-after-inspect",
      "action": "render.status",
      "arguments": {},
      "when": {
        "path": "steps.inspect.result.status",
        "equals": "SUCCEEDED"
      }
    }
  ]
}
```

Only `action` is required. The runner submits through ordinary protocol-v1 actions,
waits for each terminal result, and stops on the first failure unless
`continueOnFailure` is true. Conditions can address `ready`, `steps.<id>`, and
`last`; supported comparisons are `exists`, `equals`, `notEquals`, `greaterThan`,
and `lessThan`. Retries are explicit and should not be used for uncertain mutating
actions. Use the durable plan runner when work needs cleanup, pause/resume, or
uncertain-mutation recovery.

## Fast Interactive Workflow

For freeform agent requests:

1. Run `ready` once. Reuse the running client for subsequent requests.
   For diagnosis without launch or world entry, run
   `.\scripts\cma-bridge-ready.ps1 -InstanceName '<exact name>'`. Never probe
   `/health` manually; all CMA endpoints require the instance token and `/v1` path.
2. Read the automatically retained `input.catalog` before issuing key or ability
   actions. Never reuse assumed bindings from another instance. The printed report
   only summarises it (`hotkeys.bindings` count and `hotkeys.resultPath`); the full
   catalog is in that result file, or query `input.bindings` / `input.catalog`.
3. Begin planning with `cma-agent.ps1 state -CompactInventory` (or `compact=true` on
   `state.full` / `inventory.inspect`), retain its chat `nextSequence`, and
   use `chat` or `players` for smaller later refreshes. Use `inventory.inspect` or
   a small-radius world inspection when that narrower state is sufficient. Do not
   capture a screenshot merely to read slots, chat, player presence, or pose.
4. Resolve a static group of actions into one sequence file and execute it with one
   `run` process.
5. For block discovery, scan radius 8, then 16, and use 32 only if needed. A radius
   32 cube examines 274,625 positions and should not be the first probe.
6. Use `observe.click_current` for a known stable element ID when heartbeat capture
   timing is the only source of staleness. Use strict `observe.click` when the exact
   observed widget tree must remain unchanged.
7. Use `inventory.click` with `menuId` plus expected item/count/carried-item or the
   full fingerprint when a stale click could affect the wrong stack.
8. Batch simultaneous held keys, absolute view, and hotbar selection through
   `input.apply`; always include explicit release cleanup. See
   `docs/AGENT_LIGHTWEIGHT_CONTROL.md`.

## Retained Evidence

Every invocation creates (under `<shadow-workspace>/logs/` by default, overridable via `-RuntimeDirectory`):

```text
<shadow-workspace>/logs/fast-session-runtime/<session-id>/events.jsonl
<shadow-workspace>/logs/fast-session-runtime/<session-id>/result.json
```

The event log records launch/reuse, every action submission, arguments, request ID,
terminal result, and elapsed time. The result file records bridge state, ready
screen/world, total elapsed time, the full per-instance hotkey catalog, attempts,
conditions, and all sequence results. Tokens are never written
to these files.

## Verification

Run the isolated mock test without Minecraft or Prism:

```powershell
.\scripts\tests\Test-CmaFastSession.ps1
```

The test starts a local mock CMA bridge, verifies client reuse, observation capture,
ordered actions, retry recovery, conditional skipping, hotkey capture, structured
output, and retained JSONL logging.

Prism discovery and launch argument construction have a separate isolated test:

```powershell
.\scripts\tests\Test-PrismCodex.ps1
```

See `docs/PRISM_CONTROL.md` for the complete Prism interface contract.
