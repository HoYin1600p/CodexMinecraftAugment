# Chapter 3: Local In-Client Commands

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [02 Install & First Launch](02-install-and-first-launch.md) · Next: [04 External Bridge & Orchestration](04-external-bridge-and-orchestration.md)

## 6. Complete local command reference

Arguments written in angle brackets are required. Arguments in square brackets are
optional. Quote Brigadier string arguments containing spaces where noted.

### 6.0 Command quick index

Start an agent task from the repository root:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent "OpenAI Codex" `
  -Purpose "Describe the task"
```

The first run asks whether compatible JAR updates should install automatically or
wait for approval. Skill updates install after verification unless the user explicitly
requests `-SkipUpdateCheck`. No installer replaces a JAR while Minecraft is running.

The `/cma` client command is a local adapter over the same API used by the authenticated bridge.

```text
/cma status
/cma result <request-uuid>
/cma cancel <request-uuid>
/cma cancel all
/cma reset
/cma message <text>
/cma chat <text>
/cma command <command>
/cma look <yaw> <pitch>
/cma tp <x> <y> <z> <yaw> <pitch>
/cma move <x> <y> <z> <speed> <yaw> <pitch>
/cma key press <translation-key>
/cma key release <translation-key>
/cma key tap <translation-key> [ticks]
/cma key releaseAll
/cma ui click <gui-x> <gui-y> <button>
/cma ui scroll <gui-x> <gui-y> <amount>
/cma mouse scroll <vertical> [horizontal]
/cma ui key <glfw-key-code> <scan-code> <modifiers>
/cma ui type <text>
/cma observe
/cma observe capture [reason]
/cma observe status
/cma observe click <frame-id> <element-id> [button]
/cma baritone status
/cma baritone goto <x> <y> <z> [radius]
/cma baritone stop
/cma baritone policy
/cma world checkpoint save <name>
/cma world checkpoint list
/cma world checkpoint delete <name>
/cma world checkpoint clear
/cma world checkpoint return <name> [radius]
/cma world turn <yaw-delta> [pitch-delta]
/cma world look <x> <y> <z>
/cma world aim block <x> <y> <z>
/cma world aim entity <uuid>
/cma world walk forward <distance>
/cma world walk <north|east|south|west> <distance>
/cma world inspect crosshair
/cma world inspect blocks <registry-id|#block-tag|*> <radius> [limit]
/cma world inspect entities <registry-id|*> <radius> [limit]
/cma world use block <expected-id> [x y z]
/cma world use entity <expected-id> [uuid]
/cma world attack entity <expected-id> [uuid]
/cma wait <ticks>
/cma screenshot [name]
/cma profile start
/cma profile stop
/cma profile last
/cma profile timed <name> <ticks>
/cma benchmark status
/cma benchmark flight <profile> [runs]
/cma benchmark compare <profile> [cycles]
/cma benchmark compare-exact <profile> [trialsPerCondition]
/cma benchmark render-sweep <profile> [runs]
/cma benchmark warm-streaming <profile> [runs]
/cma benchmark cold-generation <profile> [runs]
/cma benchmark boundary-churn <profile> [runs]
/cma benchmark create-simulation <profile> [runs]
/cma benchmark mixed-worst-case <profile> [runs]
/cma benchmark diagnose <profile>
/cma benchmark route <profile> <file>
/cma benchmark abort
/cma debug
/cma diagnostics snapshot
/cma diagnostics bundle [name]
/cma diagnostics marker <message>
/cma diagnostics threads
/cma diagnostics render
/cma shader status
/cma shader set <true|false>
/cma shader reload
/cma shader select <pack>
/cma shader option <option> <value>
/cma dh status
/cma dh set <true|false>
/cma dh rebuild <radius>
/cma input trace <true|false>
/cma input bindings <glfw-key> [scan-code]
/cma input conflicts
/cma input recent [limit]
/cma client fullscreen <true|false>
/cma client resize <width> <height>
/cma client hud <hidden>
/cma client renderDistance <chunks>
/cma client reloadResources
/cma scenario list
/cma scenario actions
/cma scenario validate <name>
/cma scenario run <name>
/cma bridge status
/cma bridge start
/cma bridge stop
/cma bridge arm
/cma bridge disarm
/cma bridge token rotate
```

Minecraft key mappings are addressed by translation key, for example `key.forward`, `key.jump`, or a mod's registered key name. The emergency-reset key binding is unbound by default and can be assigned under `Codex Minecraft Augment` in Minecraft controls.

`/cma move` updates the local player directly and is intended for spectator-mode test tracks. A multiplayer server can correct that movement. `/cma tp` sends a normal `/tp` command and therefore requires permission.

### 6.1 Queue and lifecycle

#### `/cma status`

Reports the active request, queue depth, retained result count, and control state.
Use it first when an action appears stuck.

#### `/cma result <request-uuid>`

Retrieves a retained request result by UUID. A missing result usually means the UUID
is wrong or the bounded result history has evicted it.

#### `/cma cancel <request-uuid>`

Cancels the matching queued or active request. Active multi-tick actions receive a
cancellation opportunity and owned input is released.

#### `/cma cancel all`

Cancels all queued and active requests.

#### `/cma reset`

Emergency stop. Cancels requests, releases CMA input, and stops navigation. Use this
instead of trying to manually untangle held keys.

### 6.2 Messages and commands

#### `/cma message <text>`

Displays a client-only chat message. Nothing is sent to the server. Useful for test
markers visible to the operator.

#### `/cma chat <text>`

Sends ordinary chat through the current connection. This is server-visible.

#### `/cma command <command>`

Sends an ordinary command and waits up to 20 client ticks for Minecraft feedback.
Red or known command-error system feedback fails the action. Server feedback or a
successful Forge client-command handler verifies it. No-feedback server dispatches
fail as unacknowledged rather than being reported as executed. Forge merges server
commands into its client dispatcher; CMA treats those as server dispatches, not
client-handled commands. Client-side parse errors fail, and commands over Minecraft's
256-character chat limit are rejected before dispatch instead of being truncated.
Supply the command without relying on CMA to grant permissions. Example:

```text
/cma command time set 12000
```

### 6.3 Camera and direct position control

#### `/cma look <yaw> <pitch>`

Sets the local player's view. Pitch is limited to -90 through 90 degrees. Minecraft
yaw uses its normal coordinate convention.

#### `/cma tp <x> <y> <z> <yaw> <pitch>`

Sends a normal `/tp` command to the server. It requires permission and should not be
confused with local direct movement.

#### `/cma move <x> <y> <z> <speed> <yaw> <pitch>`

Moves the local player directly toward a coordinate at `speed` blocks per second,
then applies the requested view. This is intended for deterministic spectator test
tracks. A multiplayer server can correct the position. Do not use it as a general
survival navigation command; use Baritone or normal-input walking instead.

#### `/cma wait <ticks>`

Keeps the queue occupied for the specified number of client ticks, from 0 through
72,000. This is useful between state changes that need time to settle.

### 6.4 Minecraft key mappings

Key actions address Minecraft key mapping translation keys, not printable
characters. Examples include `key.forward`, `key.jump`, and mod-registered keys.

#### `/cma key press <translation-key>`

Presses and holds a key mapping until released, cancelled, reset, or logout occurs.

#### `/cma key release <translation-key>`

Releases a key mapping previously owned by CMA.

#### `/cma key tap <translation-key> [ticks]`

Presses the mapping for the specified number of ticks. The default is one tick and
the accepted range is 1 through 1,200.

#### `/cma key releaseAll`

Releases every key currently owned by CMA.

### 6.5 Open-screen input

These commands target the currently open Minecraft `Screen`. Coordinates are
GUI-scaled coordinates, not raw framebuffer pixels.

#### `/cma ui click <x> <y> <button>`

Clicks at a GUI position. Button 0 is normally left, 1 right, and 2 middle. Prefer
semantic observed-element clicking when possible because raw coordinates become
stale after resize, GUI-scale changes, or layout changes.

The bridge/scenario form also accepts optional `modifiers`. Use the GLFW bit mask
Shift `1`, Control `2`, Alt `4`, Super `8`, adding values for combinations. The
modifier exists only during that click. `key.press` operates Minecraft key mappings
and cannot make custom GUI code using `Screen.hasShiftDown()` see native Shift.

`key.tap`, `key.press` and `key.release` act on the exact named mapping (a tap
queues one click on that mapping even when another binding shares its key) and,
like a real key press with no screen open, post Forge `InputEvent.KeyInputEvent`
for keyboard-bound mappings, so mods that react to key events instead of polling
the mapping also see the input. The event carries the mapping's Forge key modifier.

Keys that are not mappings, such as F3, are rejected by those actions with
`Unknown key binding`. Use `key.raw` for them: it presses, holds (`ticks`, default 2,
at most 100; 40 under a background lease) and releases a raw keyboard key or mouse
button through Minecraft's own `KeyboardHandler.keyPress` / `MouseHandler.onPress`.
Vanilla hardcoded keys and mods that read raw `KeyInputEvent` / `MouseInputEvent`
then react as to a physical press. `{"key":"F3"}` toggles the debug screen (its
result reports `renderDebug`; with BetterF3 it stays `true` until the close animation ends, so confirm with a screenshot); `{"key":"B","holdKey":"F3"}` sends the F3+B combo with
F3 reported as held; `{"key":"middle"}` clicks the middle mouse button. F11 and F3+C
are refused because they act on the owner's desktop or crash the client.

Mod radial menus that open while a key is held and act on release from the cursor
position (Effortless Building's build-mode menu on Left Alt) need the cursor and the
held key at once: pass `cursorX`/`cursorY` (GUI coordinates, both or neither) and the
render-time cursor (`MouseHandler.xpos`/`ypos`) stays on that point while the key is held
and for one tick after the release; native OS input never moves. All six editions (`1.18.2`
through `26.x`) accept the same arguments; there the point rides the `ui.gesture` pointer
(`xpos`/`ypos`, and on 26.x also `getScaledXPos`/`getScaledYPos`). Read the GUI size from
`screen.inspect` `viewport.guiWidth`/`guiHeight` (open any screen first). Example: EB
"Line" is `{"key":"LEFT_ALT","ticks":20,"cursorX":<w/2 + 47*cos(a)>,"cursorY":<h/2 +
47*sin(a)>}` with `a = (2.5 * 2*PI/12) - PI/2`. A screenshot cannot be taken mid-hold
(actions are serialized); verify the mode by its effect.

Some mods only act on their keybinds while `Minecraft.isWindowActive()` is true (Curios'
"open Curios" key, for example). Under a background lease the game window is usually
not the active OS window, so `key.tap` and `key.raw` succeed but the mod ignores them.
CMA never fakes OS focus. Open the mod's screen another way instead: `ui.click` its
inventory button, or a command the mod provides.

#### `/cma ui scroll <x> <y> <amount>`

Dispatches a scroll event at the GUI position. Positive and negative directions
follow Minecraft's screen event convention.

#### `/cma mouse scroll <vertical> [horizontal]`

Dispatches raw wheel offsets through Minecraft's normal `MouseHandler` path. One
physical wheel notch is normally `1` or `-1`. This applies the client's discrete
scroll and sensitivity settings, fires Forge mouse-scroll hooks, scrolls the open
screen under the current cursor, changes the survival hotbar, or adjusts spectator
controls exactly as normal Minecraft would. Use `ui.scroll` when an explicit GUI
coordinate is required; use `mouse.scroll` to reproduce real wheel input.

#### `/cma ui key <glfw-key-code> <scan-code> <modifiers>`

Dispatches a key event to the current screen. GLFW integer codes are required. This
is lower level and less readable than a key mapping action.

#### `/cma ui type <text>`

Dispatches text characters to the current screen. It is suitable for an already
focused text field. It does not discover or focus a field automatically.

### 6.6 Screenshots and observations

#### `/cma screenshot [name]`

Captures Minecraft's framebuffer using the normal screenshot path. A supplied name
must be a single safe command word. Output is under `screenshots/`.

#### `/cma observe`

Equivalent to an explicit observation capture with a local-command reason.

#### `/cma observe capture [reason]`

Publishes a correlated semantic JSON record and JPEG image. A reason can explain
the test phase, for example `before_shader_reload`.

#### `/cma observe status`

Reports observation service state, latest frame ID, and capture information.

#### `/cma observe click <frame-id> <element-id> [button]`

Clicks the center of a widget previously reported in an observation. CMA rejects
the operation if the frame is not current or the screen/widget fingerprint has
changed. This prevents an agent from clicking an old coordinate after a menu
transition. Button defaults to 0.

The bridge/scenario action `observe.click_current` accepts `elementId` and optional
`button` and `modifiers`. `observe.click` accepts the same optional modifier mask.
They use Shift `1`, Control `2`, Alt `4`, and Super `8`. It re-inspects the live screen and resolves that stable element ID without
requiring the source frame to remain the latest completed observation. Use it when
an unchanged button is being rejected only because a heartbeat capture advanced the
frame. It still rejects missing, hidden, inactive, or semantically different IDs.

The bridge/scenario action `inventory.inspect` returns the current synchronized
menu and all slots without requiring an inventory screenshot. The result includes
screen/menu class, menu type and ID, state ID, selected hotbar slot, carried stack,
inventory fingerprint, and each slot's menu/container index, semantic role,
position, activity, pickup/place state, and item record.

The selected hotbar stack is returned directly as `selectedHotbarStack`. Every
non-empty stack includes complete typed `nbtSnbt` and a recursively structured
`nbt` object. For example, the Temporal Index's internal selection is
`selectedHotbarStack.nbt.TemporalIndexData.SelectedSlot`. NBT is part of the
fingerprint, so changes to internal stack state invalidate stale guarded requests.
Complete NBT can be large; request `inventory.inspect` or `state.full` deliberately
rather than polling it when a compact `agent.context` is sufficient.

The bridge/scenario action `inventory.click` sends a normal Minecraft container
click. Required arguments are `menuId`, `slotIndex`, and `clickType`. Optional
arguments are `button`, `expectedFingerprint`, `expectedItem`, `expectedCount`, and
`expectedCarriedItem`. Guards are checked immediately before the click. The action
fails rather than touching a different menu or stack. Click types are `pickup`,
`quick_move`, `swap`, `clone`, `throw`, `quick_craft`, and `pickup_all`. Server
authority and ordinary menu synchronization remain in force.

### 6.7 Baritone navigation

#### `/cma baritone status`

Reports whether the embedded engine is available and current navigation state.

#### `/cma baritone policy`

Reapplies and reports CMA's configured conservative Baritone policy.

#### `/cma baritone goto <x> <y> <z> [radius]`

Navigates to an integer block coordinate. Radius defaults to 0 and may be 0 through
128. A nonzero radius allows success near the exact goal. Navigation cancels on
logout, death, dimension change, screen interruption, request cancellation, or
timeout.

#### `/cma baritone stop`

Stops active Baritone navigation through CMA's queue.

### 6.8 Checkpoints and world movement

Checkpoints are process-local. They disappear when Minecraft exits and are tied to
their saved dimension.

#### `/cma world checkpoint save <name>`

Saves current dimension, position, yaw, and pitch under a name.

#### `/cma world checkpoint list`

Lists process-local checkpoints.

#### `/cma world checkpoint delete <name>`

Deletes one checkpoint.

#### `/cma world checkpoint clear`

Deletes every checkpoint.

#### `/cma world checkpoint return <name> [radius]`

Returns using normal Baritone navigation and restores saved view on arrival. It
fails if the player is in a different dimension. Radius follows Baritone goal
radius semantics.

#### `/cma world turn <yaw-delta> [pitch-delta]`

Rotates relative to the current view. Pitch delta defaults to zero.

#### `/cma world look <x> <y> <z>`

Looks at an exact world-space point.

#### `/cma world aim block <x> <y> <z>`

Finds a visible point on the block's collision/selection shape and aims at it. This
is more reliable than blindly aiming at a block center for partial blocks.

#### `/cma world aim entity <uuid>`

Aims at a currently loaded entity identified by UUID.

#### `/cma world walk forward <distance>`

Walks the requested number of blocks relative to current yaw using normal movement
input. It detects stalls, excessive deviation, death, dimension changes, screens,
and timeout.

#### `/cma world walk <north|east|south|west> <distance>`

Walks a cardinal distance using normal input. Distance is bounded by the
`worldInteraction.maxWalkDistance` configuration.

### 6.9 World inspection and verified interaction

World scans inspect loaded data only. They do not request chunk loads.

#### `/cma world inspect crosshair`

Reports whether the current crosshair is a miss, block, entity, or unavailable,
including registry IDs and target-specific state when available.

#### `/cma world inspect blocks <registry-id|#block-tag|*> <radius> [limit]`

Scans loaded blocks around the player over multiple ticks. Use `*` for all blocks
or a full ID such as `minecraft:lever`. Prefix a block tag with `#`, for example
`#minecraft:logs`. Radius and result count are bounded by configuration and
per-tick work is budgeted.

#### `/cma world inspect entities <registry-id|*> <radius> [limit]`

Finds loaded entities around the player. Use a full entity registry ID or `*`.

#### `/cma world use block <expected-id> [x y z]`

Uses a block only after a fresh raycast confirms the expected registry ID. If a
coordinate is provided, CMA also confirms the hit position. This is the preferred
safe primitive for operating a lever or button.

#### `/cma world use entity <expected-id> [uuid]`

Uses an entity only after a fresh raycast confirms its registry ID and optional
UUID.

#### `/cma world attack entity <expected-id> [uuid]`

Attacks an entity only after the same fresh expected-target validation. This can
have irreversible gameplay consequences.

### 6.10 Spark client profiles

Spark must already be installed in the client and provide `sparkc`.

#### `/cma profile start`

Sends the configured Spark client start command. The default is:

```text
sparkc profiler start --thread *
```

#### `/cma profile stop`

Sends the configured stop command and waits for Spark's report URL. Default:

```text
sparkc profiler stop
```

#### `/cma profile last`

Reports the latest Spark URL detected by CMA.

#### `/cma profile timed <name> <ticks>`

Writes a diagnostic marker, starts Spark, waits 20 through 144,000 ticks, stops it,
and correlates the resulting URL with the named request.

On Windows, Spark may fall back to its built-in Java sampler because async-profiler
and allocation profiling depend on platform support. Spark is useful for CPU stack
sampling. It does not explain framebuffer corruption, shader output, or GPU-only
cost by itself.

### 6.11 Native CMA benchmarking

These commands use CMA's dormant native benchmark engine. No separate VH Benchmark
mod is required. The engine samples and moves the player only while a run is active.

#### `/cma benchmark status`

Returns native API version, running state, completion sequence, session settings,
last JSON result path, last HTML report path, and any result-write error.

#### `/cma benchmark flight <profile> [runs]`

Runs one or more deterministic flights and waits until the exact result is written.

#### `/cma benchmark compare <profile> [cycles]`

Runs the VRO enabled/disabled ABBA comparison. The local command defaults to one
cycle when the count is omitted; external plans should normally request at least
three cycles.

#### `/cma benchmark compare-exact <profile> [trialsPerCondition]`

Runs a balanced comparison with exactly the requested number of VRO-enabled and
VRO-disabled trials. VRO Compare Mode support is required. For five trials per
condition, the order is `ABBA ABBA BA`; this retains local counterbalancing without
silently doubling the requested sample count.

#### Workload-specific suite commands

`/cma benchmark render-sweep <profile> [runs]`, `warm-streaming`,
`cold-generation`, `boundary-churn`, `create-simulation`, and
`mixed-worst-case` select deterministic routes for visual rendering, warm chunk
streaming, one-shot cloned-world generation, fringe chunk churn, stationary/orbiting
Create workloads, and combined stress respectively. Cold generation requires zero
preloads, one trial, and an explicit world snapshot identity. Warm streaming requires
at least one preload. See `docs/NATIVE_BENCHMARK.md` for workload preparation and
interpretation.

#### `/cma benchmark diagnose <profile>`

Runs CMA's isolated Spark diagnostic mode. Do not compare its FPS directly
with unprofiled runs because sampling overhead is intentional.

#### `/cma benchmark route <profile> <file>`

Runs a JSON route under `.minecraft/config/cma/benchmark-routes` and waits for completion.

#### `/cma benchmark abort`

Aborts active benchmark work, retains completed trials, and restores the player and
any changed VRO state.

Scenarios and external plans also expose `benchmark.configure`, which accepts
optional `speed`, `preloadRuns`, `warmupTicks`, `maxTrialTicks`, `compareCycles`,
`frameCsv`, `forceSpectator`, `reportScreenshots`, `speedLadder`,
`renderDistanceLadder`, `factoryState`, `worldSnapshotId`, `hitchThresholdMs`, and
`maxHitches`. Screenshots are captured only
during unmeasured preload/warmup phases and default on. `benchmark.run` accepts `mode`, `profile`,
optional `count`, `routeFile`, `timeoutTicks`, `disableAfter`, and the deterministic
guard fields documented in the command table. `benchmark.preflight` validates the
same guard without starting a run. Supported modes
are `flight`, `compare`, `compare-exact`, `diagnose`, `route`, `render-sweep`,
`warm-streaming`, `cold-generation`, `boundary-churn`, `create-simulation`, and
`mixed-worst-case`. It waits for a
new completion sequence and returns the exact result path. The native sampler is
always dormant afterward; `disableAfter` remains accepted for plan compatibility.
A run is rejected unless its player,
dimension, game mode, noon time, daylight rule, weather, render distance, VSync,
frame limit, focus, shader/DH isolation, and render heartbeat match the requested
contract. Focus or GUI interruptions discard and restart the affected pass after 40
stable ticks. Other changed conditions or stalled progress abort the run instead of
producing a usable result. CMA writes JSON, summary CSV, optional compressed raw-frame
CPU/GPU CSV, compressed periodic telemetry CSV, bounded JPEGs, and a self-contained HTML report under the external per-instance
runtime's `benchmarks/` directory. The report contains executive cards, deterministic
findings, confidence intervals, frame and combined-load SVG graphs, per-segment and
deep-telemetry tables, a spatial hitch/camera map, embedded screenshots, capability
coverage, environment details, and prior matching-run or within-run comparison deltas. It has no network
dependencies. Prior-run matching requires the same profile, mode, route hash,
condition, benchmark settings, and measured mod/render/JVM environment; changes
within +/-2% remain informational.

### 6.12 Diagnostics

#### `/cma debug`

Captures the lightweight built-in debug snapshot retained by the action layer.

#### `/cma diagnostics snapshot`

Returns a structured point-in-time client diagnostic snapshot.

#### `/cma diagnostics threads`

Captures every JVM thread, state, stack, lock, wait/block counts, and CPU time where
supported.

#### `/cma diagnostics render`

Requests render-stack and OpenGL state. OpenGL reads occur on the render thread only
when requested; CMA avoids per-frame state queries that could perturb performance.

#### `/cma diagnostics marker <message>`

Writes `CMA DIAGNOSTIC MARKER` plus a bounded message to the Minecraft log. Use it
at the exact moment a problem starts or stops so another agent can align telemetry
and logs with the operator's observation.

#### `/cma diagnostics bundle [name]`

Writes a timestamped, checksummed diagnostic directory asynchronously under
the external per-instance CMA runtime under `diagnostics/`. See [section 10](07-diagnostics-config-and-files.md#10-diagnostics-and-output-contracts) for
contents, location rules, and privacy limits.
Generated CMA artifact trees are excluded from config collection so a bundle cannot
copy itself recursively. Files whose paths contain `token`, `password`, `secret`, or
`credential` are also excluded. Spark completion URLs are captured from both chat
and Spark's Log4j output, including clients where Spark bypasses Forge chat events.

### 6.13 Oculus shader control

These actions use an optional reflection adapter so CMA does not hard-depend on
Oculus. They fail with structured data if Oculus is absent, incompatible, or not
initialized.

#### `/cma shader status`

Reports the complete render-stack snapshot, including shader state when available.

#### `/cma shader set <true|false>`

Enables or disables shaders and applies the required reload through supported Oculus
or Iris APIs/configuration.

#### `/cma shader reload`

Reloads the current shader pipeline.

#### `/cma shader select <pack>`

Selects a shader pack and reloads. Quote names containing spaces, for example:

```text
/cma shader select "ExampleShader-1.0.zip"
```

Names containing path separators or `..` are rejected.

#### `/cma shader option <option> <value>`

Updates one shader option and reloads. Option names may contain letters, numbers,
underscore, dot, and hyphen. Values are bounded and cannot contain a newline. Quote
values containing spaces.

### 6.14 Distant Horizons control

These actions also use an optional adapter and fail clearly when DH is unavailable.

#### `/cma dh status`

Reports rendering enabled state, configured distance, rendering mode, LOD-only
state, and worker/thread information available through the installed DH API.

#### `/cma dh set <true|false>`

Enables or disables DH rendering through its client API/configuration.

#### `/cma dh rebuild <radius>`

Sends the client-side `/dhrefresh <radius>` command for radius 1 through 64. This
nearby rebuild command exists in custom DH builds that add `/dhrefresh` and is not guaranteed
to exist in a public DH release.

### 6.15 Input tracing and keybind diagnosis

#### `/cma input trace <true|false>`

Enables or disables Forge key-event tracing at both high and low event priority.
Use it to determine whether another handler consumed or cancelled a press.

#### `/cma input bindings <key-code> [scan-code]`

Reports Minecraft key mappings assigned to the supplied GLFW key and optional scan
code.

#### `/cma input conflicts`

Reports keys with multiple active Minecraft key mappings.

#### `/cma input recent [limit]`

Returns recent traced events. Limit defaults at the action layer and is bounded to
1 through 512 for the local command.

### 6.16 Client state control

#### `/cma client fullscreen <true|false>`

Sets fullscreen state and waits for the client/window change to settle.

#### `/cma client resize <width> <height>`

Sets a windowed client size. Width range is 320 through 16,384; height range is 240
through 16,384. Fullscreen/window manager behavior can constrain the result.

#### `/cma client hud <true|false>`

Sets whether the HUD is hidden. The argument is named `hidden`, so `true` hides it.

#### `/cma client renderDistance <chunks>`

Sets vanilla render distance from 2 through 64 chunks.

#### `/cma client reloadResources`

Starts a client resource reload and waits for completion. This can be expensive and
can trigger other mods' resource lifecycle hooks.

### 6.17 Scenarios

#### `/cma scenario list`

Lists safe scenario filenames under `config/cma/scenarios/`.

#### `/cma scenario actions`

Lists every registered scenario action name.

#### `/cma scenario validate <name>`

Parses and validates a scenario without executing it.

#### `/cma scenario run <name>`

Runs a validated scenario as one parent request that serially submits nested CMA
actions. The `.json` extension is optional. Valid names contain only letters,
numbers, dot, underscore, and hyphen.

> For external bridge lifecycle, controller, native in-client plans, durable orchestration, fast sessions, and Prism CLI commands (§6.18–§6.22), continue to [Chapter 4: External Bridge & Orchestration](04-external-bridge-and-orchestration.md).
