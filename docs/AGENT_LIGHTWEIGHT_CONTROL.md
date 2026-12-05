# Agent lightweight control guide

## Purpose

This is the required starting workflow for agents controlling CMA 0.14 or newer.
It minimizes model planning, bridge round trips, framebuffer captures, and stale
state assumptions while retaining CMA's authenticated action and audit trail.

The four relevant actions are:

| Action | Use it for |
| --- | --- |
| `state.full` | First read at a decision boundary: player, screen, crosshair, selected item, item totals, synchronized inventory slots, incoming chat, tab list, and CMA-owned keys. |
| `state.chat` | Poll only new incoming chat by sequence cursor. |
| `state.players` | Refresh the tab-list records without requesting unrelated state. |
| `input.apply` | Apply several key states, optional absolute camera view, and optional hotbar selection in one client tick. |

## Required agent workflow

1. Resolve and ready the exact Prism instance with `cma-fast-session.ps1 ready`.
   Pass exact `-WorldName` when more than one save exists; use zero-based
   `-WorldIndex` only when a stable name is unavailable.
2. Read `state.full` before planning or mutating the world.
3. Save `data.chat.nextSequence` in working state.
4. Prefer semantic actions and lightweight state reads over screenshots.
5. Before key control, read `input.catalog`; never assume another instance's key names.
6. Use `input.apply` when key/view/hotbar state belongs to one operation.
7. After held movement or use/attack input, release it explicitly with
   `input.apply` plus `releaseUnspecified:true`, or `key.release_all` in cleanup.
8. For multi-step work on CMA 0.15 or newer, submit one native plan and monitor its
   event cursor. Do not issue and inspect every step separately.
9. Let CMA verify declared completion, retries, deadlines, and no-progress limits.
   Broaden inspection only after `NEEDS_ATTENTION` or a missed heartbeat deadline.
10. Read state again only at a real decision boundary. Do not poll every tick.
11. Escalate to `observe.capture` only for visual questions, unknown custom screens,
   or render verification.
12. Retain every command and finding under CMA's normal evidence procedure.

## One-command reads

Use the instance-aware wrapper. It discovers the active bridge registry and token:

```powershell
.\scripts\cma-agent.ps1 state -InstanceName 'MyInstance'
.\scripts\cma-agent.ps1 players -InstanceName 'MyInstance'
.\scripts\cma-agent.ps1 chat -InstanceName 'MyInstance' -AfterSequence 42 -Limit 50
```

`state` invokes `state.full`; `chat` invokes `state.chat`. Their compact response
has `requestId`, `action`, `status`, `message`, and `data`. Do not use `data` unless
`status` is `SUCCEEDED`.

For direct bridge calls:

```powershell
.\scripts\cma-cli.ps1 invoke `
  -Action state.full `
  -ArgumentsJson '{"afterSequence":0,"chatLimit":50}' `
  -Compact
```

## Chat cursor rules

CMA retains the newest 256 incoming messages and returns at most 100 per request.

1. Begin with `afterSequence:0`.
2. After a successful result, retain `data.chat.nextSequence`.
3. Pass that value as the next `afterSequence`.
4. If `data.chat.truncated` is true, records older than
   `data.chat.oldestSequence` are no longer available. Continue from the returned
   batch; do not guess missing content.
5. Chat state resets on logout. Start again at cursor zero after entering another
   world or server.

Do not confuse this cursor with the bridge event cursor. Chat and bridge events
have independent sequence spaces.

## Atomic input rules

Example: face east, select hotbar slot 2, and begin sprinting forward in one tick:

```powershell
.\scripts\cma-agent.ps1 do `
  -InstanceName 'MyInstance' `
  -Action input.apply `
  -ArgumentsJson '{"keys":{"key.forward":true,"key.sprint":true},"yaw":-90,"pitch":0,"hotbarSlot":2,"releaseUnspecified":true}'
```

Stop movement without disturbing the camera or selected item:

```powershell
.\scripts\cma-agent.ps1 do `
  -InstanceName 'MyInstance' `
  -Action input.apply `
  -ArgumentsJson '{"keys":{},"releaseUnspecified":true}'
```

Rules:

- `keys` maps exact Minecraft translation keys to `true` (held) or `false`
  (released). Obtain names from `input.catalog`.
- `yaw` and `pitch` are absolute, not relative. Pitch is limited to -90 through 90.
- `hotbarSlot` is zero-based, from 0 through 8.
- `releaseUnspecified:false` changes only listed keys.
- `releaseUnspecified:true` first releases every key CMA owns, then applies listed
  states. Prefer true when replacing a complete movement state.
- CMA validates every key before changing anything. An invalid key fails the whole
  action without partially applying the request.
- These controls do not bypass server authority, movement checks, screens, death,
  or dimension transitions.
- Cancellation, bridge disarm, logout, and emergency reset release CMA-owned keys,
  but plans and sequences should still define explicit cleanup.

For a timed key press, continue using `key.tap`. For measured travel, verified
mining, target use, Baritone navigation, or screen interaction, prefer the
corresponding semantic action instead of raw held keys.

Use `mouse.scroll` when a task specifically requires physical wheel semantics,
including hotbar cycling, spectator speed/menu control, Forge scroll hooks, or an
open screen at the current cursor. A single notch is normally `vertical:1` or
`vertical:-1`; the final direction follows Minecraft's own behavior and settings.
Use `ui.scroll` instead when the agent must provide an explicit GUI coordinate.

## Choosing the cheapest correct read

| Need | Use |
| --- | --- |
| Player pose, selected item totals, crosshair, recommendations | `agent.context` |
| The standard first planning snapshot | `state.full` |
| New chat only | `state.chat` |
| Current connected players only | `state.players` |
| Current container slots only | `inventory.inspect` |
| Nearby blocks/entities | `world.inspect.*` or `world.find.*` |
| Current render stack | `render.status` |
| Screen widgets without an image | latest semantic observation or `observe.status` |
| Actual pixels or visual correctness | `observe.capture` |

Do not repeatedly call `state.full` when only chat or player presence changed.
Do not capture JPEGs to read inventory, chat, coordinates, crosshair targets, or
tab-list state that CMA already exposes semantically.

## Plans and sequences

`state.*` actions are read-only and may be retried safely. `input.apply` is
mutating and must not be automatically resubmitted after an uncertain timeout.

For durable plans:

- Put a `state.full` read before the first decision.
- Put movement input cleanup in the plan's cleanup section.
- Do not branch on screenshots when a structured data path exists.
- Record the chat cursor in external controller state when chat drives decisions.
- Re-read after screen, world, dimension, inventory, or connection transitions.

On CMA 0.15 or newer, prefer `scripts/cma-native-plan.ps1` for a bounded job that
can finish while the external agent is idle. Every step appends `step.attempt`,
`step.started`, periodic `step.heartbeat`, changed `step.progress`, retry/failure,
and terminal events to `<external-runtime>/plans/<plan-id>/events.jsonl`. The attempt is
recorded before action startup. A heartbeat proves that the
client tick and plan state machine are alive; it does not itself prove progress.
The caller should use the declared deadline plus one heartbeat interval as its
silence threshold. If no event arrives in that window, inspect bridge/process
health and then request a diagnostic bundle. Do not continuously fetch screenshots.

When a plan returns `NEEDS_ATTENTION`, read its final events and compact summary,
perform one targeted semantic inspection, then submit a new corrective plan. Never
silently loop or blindly replay an uncertain mutating step.

Parse the submitted plan UUID from `plan.planId` in the submit response. A native
plan rejected with HTTP 400 was not accepted: correct its schema, action arguments,
or policy before submitting again. Do not treat command dispatch as task success;
wait for terminal plan state and declared verification.

For fast sequences, use `input.apply` to collapse simultaneous input setup into
one step, but do not use it to replace waits or completion checks. An accepted
input action means the requested local state was applied; it does not prove that a
server-authoritative gameplay objective completed.

## Failure interpretation

- `Unknown key mapping`: refresh `input.catalog`; the instance differs or a mod is
  absent.
- `worldReady:false`: use semantic screen actions or wait for the world.
- Empty `players`: there is no active connection or the client is between sessions.
- `chat.truncated:true`: the polling cursor fell behind bounded retention.
- Action timeout after input submission: issue authenticated reset or
  `key.release_all`, inspect current state, and do not blindly retry.
- Visual result differs despite successful state/action output: capture an
  observation and diagnostic bundle; the semantic API does not prove pixels.

## Handoff requirement

Every agent working with CMA must use `.agents/skills/cma-work/SKILL.md`, including
its lightweight update check and evidence lifecycle. Read this guide when the task
involves client control; open only the specific chapter in [`CMA_AGENT_HANDBOOK.md`](../CMA_AGENT_HANDBOOK.md)
(such as [`docs/handbook/04-external-bridge-and-orchestration.md`](handbook/04-external-bridge-and-orchestration.md)
or [`docs/handbook/06-action-catalog-and-scenarios.md`](handbook/06-action-catalog-and-scenarios.md)) routed by the
skill or [`docs/agent/README.md`](agent/README.md).
Document new actions, response fields, safety rules, or limitations before
committing. Source and the committed complete JAR remain reconstructable.
