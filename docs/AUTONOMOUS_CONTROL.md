# CMA Autonomous Control Workflow

## Purpose

This document is the operational reference for fast, focus-aware Minecraft control.
It supplements [`CMA_AGENT_HANDBOOK.md`](../CMA_AGENT_HANDBOOK.md) (especially
[`docs/handbook/04-external-bridge-and-orchestration.md`](handbook/04-external-bridge-and-orchestration.md) and
[`docs/handbook/06-action-catalog-and-scenarios.md`](handbook/06-action-catalog-and-scenarios.md)); the handbook
remains authoritative for the complete bridge, safety, evidence, and maintenance contracts.

## One-command lifecycle

Use `scripts/cma-instance.ps1` to build, deploy, launch, or reach a ready world:

```powershell
.\scripts\cma-instance.ps1 status -InstanceName 'MyInstance'
.\scripts\cma-instance.ps1 build -InstanceName 'MyInstance'
.\scripts\cma-instance.ps1 deploy -InstanceName 'MyInstance'
.\scripts\cma-instance.ps1 launch -InstanceName 'MyInstance'
.\scripts\cma-instance.ps1 ready `
  -InstanceName 'MyInstance' `
  -WorldName 'TestWorld'
```

`deploy` and `ready` run a clean build, select the complete JarJar artifact, refuse
to alter a running instance, move old CMA jars into a timestamped `.cma-backups`
directory, copy the new jar, verify SHA-256 equality, and require exactly one
enabled CMA jar. `ready` then launches through Prism so saved Java/JVM settings
remain authoritative. No operation changes an instance unless `deploy` or `ready`
is explicitly selected. Every operation writes JSONL under `instance-runtime/`.

Use exact `-WorldName` whenever an instance has multiple saves. A zero-based
`-WorldIndex` is also supported but can change meaning when saves are reordered.
With neither selector, `ready` enters a world only when exactly one save exists.
Unlike `cma-fast-session.ps1`, `cma-instance.ps1 ready` performs a clean build and
deployment and therefore refuses to modify an instance that is already running.
Use the fast-session runner when the installed build should be reused.

## Runtime discovery and lifecycle

Each running CMA client atomically publishes:

```text
<external-runtime>/runtime/bridge-instance.json
```

The registry includes process ID, game root, lifecycle phase, focus, screen,
dimension, player presence, bridge address, queue depth, and active control action.
`prism-codex.ps1`, `cma-fast-session.ps1`, and `cma-controller.ps1` use this file to
find the exact client and port. A process ID must still be alive before the record
is trusted. Registry phases distinguish startup, title screen, loading, ready
world, disconnected state, and stopped state.

Repository tools resolve `<external-runtime>` through
`scripts/cma-runtime-paths.ps1`. It defaults to a hashed per-game-root directory
under the operating system's local application/state data and can be overridden
with `CMA_RUNTIME_ROOT`. It is intentionally outside the Minecraft game root so
frequent lifecycle writes cannot invalidate resource or launch caches.

The persistent controller can now start with only an instance selector:

```powershell
.\scripts\cma-controller.ps1 -InstanceName 'MyInstance'
```

## Focus behavior

Every `/v1/actions` schema contains `focusRequirement`:

- `none`: diagnostics and semantic reads can run in the background.
- `visible`: framebuffer/render actions need a visible client but do not require
  keyboard focus.
- `focused`: gameplay keys, GUI input, combat, harvesting, world interaction, and
  benchmarks foreground the exact Minecraft process before submission.

`cma-fast-session.ps1` defaults to focus-free operation and foregrounds only
`focused` actions. `-KeepForeground $true` keeps the client foregrounded for an
entire run when repeatable visual benchmarking requires it. On Linux, focus is
read from the runtime registry's `windowFocused` and requested through KWin
scripting, `xdotool` or `wmctrl`; if none can focus the window, a `focused` step
fails with a request to focus it manually instead of sending input unfocused.

## Per-instance hotkey awareness

Before executing a fast sequence, CMA requests `input.catalog`. The session report
retains every live `KeyMapping`, including translation key, category, current key,
display key, GLFW type/code, modifier, conflict context, default assignment,
pressed state, and conflicts. This includes Vault Hunters abilities and mappings
registered by any other loaded mod. Never assume one instance uses another
instance's keys.

Use these actions directly when investigating bindings:

```json
{"action":"input.catalog","arguments":{}}
{"action":"input.conflicts","arguments":{}}
{"action":"input.bindings","arguments":{"key":77,"scanCode":0}}
```

Automation should use translation keys from the current catalog. If an ability is
unbound, defense arming rejects it instead of silently pressing another key.

## Task contracts

Start meaningful work with `task.begin`. It snapshots position and inventory and
validates optional preconditions: game mode, dimension, alive state, closed GUI,
minimum health/food, required items, survival-drop semantics, and maximum travel
distance. `task.complete` verifies final item totals/deltas and travel bounds.
`task.abort` records the reason. The green HUD remains visible while a task is
active.

Example contract for collecting at least four logs in survival:

```json
{
  "action": "task.begin",
  "arguments": {
    "name": "collect-logs",
    "expectedGameMode": "survival",
    "requireSurvivalDrops": true,
    "minimumHealth": 10,
    "maximumDistanceFromStart": 48,
    "completionDeltas": {"minecraft:oak_log": 4}
  }
}
```

## Recipe knowledge and crafting

`recipe.search` searches all recipes loaded by Minecraft by output registry ID and
display name. It provides the same authoritative recipe data that JEI presents,
without making JEI a hard dependency. An agent can still use JEI's search UI for
human-visible confirmation. `recipe.plan` resolves ingredients, output count,
craft count, and current inventory availability. When a requested recipe ID was
replaced by a modpack, CMA selects the best loaded output-equivalent candidate by
known-recipe, grid-fit, and inventory availability before deterministic ID order.

`recipe.craft` requires an open player or crafting-table `RecipeBookMenu`, an
unlocked recipe, a grid large enough for that recipe, and sufficient ingredients.
It uses Minecraft's normal recipe placement and server-authoritative menu packets,
then quick-moves the result. It never fabricates items or edits inventory memory.

Begin freeform work with `state.full`. It returns compact player pose, game mode,
screen, selected item, inventory totals, fresh crosshair data, synchronized menu
slots, bounded incoming chat, the current tab list, CMA-owned keys, and relevant
next actions in one request. Retain `data.chat.nextSequence` and use it with later
`state.chat` or `state.full` calls. Use the smaller `agent.context` only when chat,
tab-list, complete slots, and controlled-key state are unnecessary. Use
`inventory.select` instead of translating a slot to a number key, and
`screen.close` instead of guessing whether a key mapping will close a GUI. The
complete decision and cleanup rules are in `docs/AGENT_LIGHTWEIGHT_CONTROL.md`.

## Semantic selection and world detection

`screen.worlds` requires an open `SelectWorldScreen`; `screen.open_world` has the
same precondition. `screen.servers` and `screen.join_server` require an open
`JoinMultiplayerScreen`. These low-level semantic actions intentionally reject the
wrong screen instead of guessing.

Use `screen.enter_world` for title-screen automation. It finds the localized
Singleplayer button on vanilla or compatible custom title screens, waits for the
world list, and opens an exact `name`/`index`. With neither selector, it requires
exactly one world. Fast startup uses this action and no longer needs an external
screen capture/click/list sequence.

GUI clicks accept optional `modifiers`: Shift `1`, Control `2`, Alt `4`, Super `8`,
combined by addition. CMA exposes these modifiers only while dispatching that click,
so custom screens that call `Screen.hasShiftDown()` work without native Windows key
injection. Ordinary `key.press` changes key mappings and is not a substitute for a
GUI modifier.

`world.find.nearest` accepts a block ID, `*`, or a tag such as
`#minecraft:logs`. `world.find.connected` performs a bounded loaded-block flood
fill. Neither action loads chunks.

`world.aim.block` succeeds only when the settled crosshair identifies the exact
requested position. `world.mine.block` holds normal attack input only after that
same verification and succeeds only when the original block changes. Vanilla keeps
attacking only while the mouse is grabbed. `BackgroundAttackMixin` also permits
continuation while CMA's input controller holds the attack mapping, so background
mining works without grabbing the native cursor. Lack of window focus alone never
bypasses the check; cancellation/reset releases the owned mapping.

`baritone.goto` defaults to an exact goal with `maximumFallbackRadius=2`. If the
exact block is unreachable, it retries radius one and two before failing, and its
result reports the actual radius. Set both radii equal when exact placement is a
hard requirement.

`world.harvest.tree` is intentionally narrow: it requires survival, finds one
nearby connected log cluster, uses non-destructive Baritone goals only to move in
reach, mines each log through the verified normal-input action, restores the
configured Baritone policy afterward, verifies removal plus collected log-item delta,
and aborts immediately if its selected tool breaks or changes while work remains.
Use task contracts around it for stronger end-to-end guarantees.

## Deterministic benchmark guard

Run `benchmark.preflight` immediately before measurement. Its default contract
requires the overworld, spectator mode, noon (6000 +/- 20 ticks), daylight cycle
off, clear rain and thunder state, 32-chunk vanilla distance, VSync off, the
1.18.2 unlimited frame limit of 260, a focused window, shaders and DH rendering
off when present, and a live render heartbeat. `benchmark.run` enforces the same
contract throughout measurement and after completion. It aborts after sustained
focus loss, any other condition drift, or unchanged benchmark progress beyond the
configured watchdog. Do not publish or compare a failed run.

Use `client.disconnect` after retaining results. It leaves the world through
Minecraft's normal local-server save path and reports success only after the title
screen is reached; only then should an external controller close the process.

## Survival defense

Defense is inactive until `defense.start`, is independently configurable with
`control.defenseEnabled`, and stops on logout. It can detect loaded hostile mobs in
a bounded radius, hold an equipped shield, aim and attack only within configured
reach and line of sight, and trigger explicitly listed ability translation keys at
a health threshold with a cooldown. `defense.panic` triggers the configured
abilities immediately; `defense.stop` releases owned use input.

Defense is a last-resort guard, not autonomous combat AI. It does not choose gear,
consume arbitrary items, flee, navigate through hazards, or infer which Vault
Hunters ability is appropriate. The requesting agent must inspect hotkeys and
inventory, choose bindings deliberately, and keep task scope bounded.
The emergency key, `/cma reset`, and bridge `/v1/reset` all cancel queued work,
release owned input, stop Baritone, disarm defense, and abort the active task.

## Active-control HUD

While CMA owns an action, task, defense session, or Baritone path, a small green
`CMA CONTROL` label appears at the top right. The active action is appended when
available. It is controlled by `control.hudIndicator` and is hidden with the normal
Minecraft HUD. This is the human-visible signal that automation is currently
driving the client.

## Fast sequence conditions and retries

Fast steps may include `id`, `when`, `retryCount`, and
`retryDelayMilliseconds`. Condition paths address `ready`, `steps.<id>`, or `last`.
Supported comparisons are `exists`, `equals`, `notEquals`, `greaterThan`, and
`lessThan`. A false condition produces a retained `SKIPPED` result. Retries are
explicit; do not retry a mutating action unless its result makes repetition safe.

Every run retains `events.jsonl`, `result.json`, ready state, bridge status,
per-instance hotkeys, action attempts, results, and skipped conditions under
`fast-session-runtime/<session-id>/`.

## Acceptance checklist

1. Run the Java test suite and PowerShell mock tests.
2. Confirm `/v1/actions` schemas exactly match `ActionCatalog`.
3. Confirm runtime registry writes atomically and stale PIDs are rejected.
4. Confirm no-focus diagnostics do not foreground Minecraft.
5. Confirm key/gameplay actions foreground the correct instance.
6. Confirm the green HUD starts and clears with control ownership.
7. Test task pass and failure contracts in a disposable world.
8. Test recipe planning, 2x2 crafting, and crafting-table crafting.
9. Test tree harvesting in survival and verify policy restoration on cancellation.
10. Arm defense with harmless/test bindings first; verify logout and stop release input.
11. Confirm no instance was modified unless deployment was explicitly requested.
