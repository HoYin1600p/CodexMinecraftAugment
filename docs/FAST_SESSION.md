# CMA Fast Session Runner

## Purpose

`scripts/cma-fast-session.ps1` removes avoidable startup and per-action overhead
from interactive agent work. One process reads the bridge token once per invocation,
reuses an already-running client when possible, launches through Prism when needed,
enters the instance's sole singleplayer test world, and executes an optional action
sequence with 25-150 ms adaptive result polling.

Instance display names are resolved through `scripts/prism-codex.ps1` to exact
Prism folder IDs. `GameRoot` is normally discovered automatically.

It does not bypass bridge arming, multiplayer mutation policy, Minecraft server
authority, Prism's saved Java/JVM settings, or CMA's serialized action queue.

## Ready Command

```powershell
.\scripts\cma-fast-session.ps1 ready `
  -InstanceName 'Buildscape 4 test' `
  -Port 47661
```

If that instance's bridge already answers on the requested port, the runner reuses
it. Otherwise, it resolves the name and asks Prism Launcher to execute
`--launch <instance-folder-id>`, which keeps the instance's configured Java
executable and JVM arguments. Bridge readiness uses adaptive polling rather than a
fixed startup sleep.

`EnterOnlyWorld` defaults to true. The runner clicks `Singleplayer`, selects the
first/sole world when necessary, clicks `Play Selected World`, waits for a playable
world, and returns a structured ready record. This mode is intentionally for CMA
test instances with one world. Use `-EnterOnlyWorld $false` when the caller will
choose a world separately.

`KeepForeground` defaults to true. Disable it for mock testing or operations that
do not need foreground input:

```powershell
-KeepForeground $false
```

## Sequence Command

```powershell
.\scripts\cma-fast-session.ps1 run `
  -InstanceName 'Buildscape 4 test' `
  -Port 47661 `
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
      "continueOnFailure": false
    }
  ]
}
```

Only `action` is required. The runner submits through ordinary protocol-v1 actions,
waits for each terminal result, and stops on the first failure unless
`continueOnFailure` is true. Use the durable plan runner instead when work needs
retry policy, cleanup, pause/resume, or uncertain-mutation recovery.

## Fast Interactive Workflow

For freeform agent requests:

1. Run `ready` once. Reuse the running client for subsequent requests.
2. Submit one `inventory.inspect` or a small-radius world inspection when semantic
   state is needed. Do not capture a screenshot merely to read item slots.
3. Resolve a static group of actions into one sequence file and execute it with one
   `run` process.
4. For block discovery, scan radius 8, then 16, and use 32 only if needed. A radius
   32 cube examines 274,625 positions and should not be the first probe.
5. Use `observe.click_current` for a known stable element ID when heartbeat capture
   timing is the only source of staleness. Use strict `observe.click` when the exact
   observed widget tree must remain unchanged.
6. Use `inventory.click` with `menuId` plus expected item/count/carried-item or the
   full fingerprint when a stale click could affect the wrong stack.

## Retained Evidence

Every invocation creates:

```text
fast-session-runtime/<session-id>/events.jsonl
fast-session-runtime/<session-id>/result.json
```

The event log records launch/reuse, every action submission, arguments, request ID,
terminal result, and elapsed time. The result file records bridge state, ready
screen/world, total elapsed time, and all sequence results. Tokens are never written
to these files.

## Verification

Run the isolated mock test without Minecraft or Prism:

```powershell
.\scripts\tests\Test-CmaFastSession.ps1
```

The test starts a local mock CMA bridge, verifies client reuse, observation capture,
two ordered actions, structured output, and retained JSONL logging.

Prism discovery and launch argument construction have a separate isolated test:

```powershell
.\scripts\tests\Test-PrismCodex.ps1
```

See `docs/PRISM_CONTROL.md` for the complete Prism interface contract.
