# Client control

Use the cheapest structured CMA path that proves the requested result.

Resolve clients with `-InstanceName` and use the current schema for their edition. See
[runtime-workflows.md](runtime-workflows.md) for edition differences, Vault integration and batch commands.
Run in-game test lists as mc-check specs (`docs/agent/SCRIPTED_TESTING.md` in the resolved repository).

Use normal CMA scripts/actions/plans first. Only if that route cannot perform or
verify the required operation, file its private gap and read
[minecraft-control.md](minecraft-control.md) for the `minecraft_*` fallback before
considering Windows control. Do not attach merely because the tools are available
or background operation is convenient. Legacy focus metadata alone does
not prove background safety; require the compatible opt-in ownership protocol.

1. Resolve the exact Prism instance. Do not guess among ambiguous names or worlds.
2. Do not launch or modify an instance without user authorization.
3. Read `state.full` at the first decision boundary and retain its chat cursor.
4. Read `input.catalog` before key or ability work.
5. Prefer one bounded native plan for multi-step work on CMA 0.15 or newer.
6. Monitor the plan event cursor in one blocking call. Heartbeat proves liveness, not semantic progress.
7. Broaden inspection only after `NEEDS_ATTENTION`, terminal failure, or silence beyond the declared deadline plus one heartbeat.
8. Prefer semantic reads over screenshots. Capture pixels only for visual correctness, rendering failures, or unknown custom screens.
   Screenshots remain essential for GUI, new-block and render-mod work. Use `screen.inspect` for widgets,
   root Forge's `compact=true` on `state.full`/`inventory.inspect` (edition inventory takes no arguments), and `GET /v1/actions?index=true` for discovery.
   Heartbeat captures are off by default: for visual/render testing (Distant Horizons, VRO, Embeddium,
   shaders, flicker, corruption, frozen frames, watching a scene) enable them yourself with
   `observe.heartbeat intervalTicks=100` (shorter for flicker) and turn them off afterwards, without
   waiting for the user to ask. `cma-native-plan.ps1 run` submits and waits in one call and returns
   saved `variables`.
9. Always define input/navigation cleanup and verify completion rather than command dispatch.
10. For headless or hidden-window automated testing (`Start-CmaDetachedProcess -WindowStyle Hidden`), set `[bridge] suppressMouseGrab = true` in `config/cma/cma-client.toml` (`cma-instance.ps1 configure-bridge -Instance <name> -SuppressMouseGrab true`, or `-Dcma.suppressMouseGrab=true` for Gradle dev runs). CMA suppresses native OS cursor grabbing (`GLFW_CURSOR_DISABLED` / Win32 `ClipCursor` / SDL relative mouse mode) and cursor warping (`glfwSetCursorPos` / `SDL_WarpMouseInWindow`) whenever `suppressMouseGrab = true`, during active background isolation, or while the bridge is armed and the Minecraft window is unfocused — keeping the user's physical mouse cursor free while screenshots and CMA inputs continue to work inside the JVM.

For benchmarks, use CMA's native `benchmark.preflight`, `benchmark.configure`, and
`benchmark.run` actions. No VH Benchmark mod is required. Use `flight` for ordinary
FPS/frame-time work and run `diagnose` separately when Spark CPU attribution is
needed; Spark overhead makes diagnostic FPS unsuitable for direct comparison.
`compare` and `compare-exact` still require VRO Compare Mode support. A focus or GUI
interruption restarts the affected preload/trial after 40 stable ticks. Retrieve
the self-contained HTML final report first, then JSON/CSV/gzip/JPEG evidence as
needed from the authenticated `benchmarks` artifact category. On 0.17.2-dev+, require
`valid=true` and completed routes before comparing results. Cold-generation permits
one expanded trial per new local clone directory; interruption consumes that clone.
For deliberate mod/config comparisons, declare an exact `baselineFile` and narrow
`independentVariables`; all other environment checks remain strict. GPU CSV blanks
are unavailable frames, not zero cost. Treat generated
findings as deterministic threshold summaries; use raw telemetry before claiming root cause.

The running client's `/v1/actions` response is the action authority. Do not attempt a capability merely because a newer skill or repository version documents it.

On 0.18.2-dev+, read the current `screenEpoch` from `screen.inspect`, `state.full`,
or `observe.status` before epoch-guarded GUI actions; never reuse it after a screen
transition. Gameplay key presses/taps are refused behind blocking screens or
overlays; input release remains available. Sophisticated Storage's open crafting
tab exposes validated dynamic slot IDs and `slotCoverage`; inspect those IDs,
never infer offsets, and stop if coverage disables clicks. See
`docs/agent/SOPHISTICATED_INVENTORY.md` in the resolved repository.

Use fast-session `-MenuOnly` for readiness without automatic world entry. It does
not leave an existing world or suppress explicitly supplied run actions. Startup
diagnostics distinguish an owned updater prompt, bridge setup, and fresh launch
failure; they never approve an updater, dismiss dialogs, or kill a client. Stop
for the user's decision when an updater needs attention; see
`docs/agent/STARTUP_DIAGNOSTICS.md` for evidence and attribution limits.

On CMA 0.17.4-dev+, use `observe.hover_capture` for held-Shift tooltip evidence.
Inspect the inventory first; prefer its synchronized `menuId` + `slotIndex`, or use
observed GUI-scaled `x` + `y`. Default `modifiers=1` holds Shift through two complete
rendered frames. Creative/custom menus not matching `inventory.inspect` require
observed coordinates without a `menuId` guard. The override remains through
PNG readback (optional `settleFrames=2..60`, ten second deadline).
Retrieve the returned filename from the `screenshots` artifact category and inspect
the pixels. `captured=true` is not proof of tooltip contents. Screen/menu/item/size
changes, cancellation and reset release the override. No OS key or cursor is moved;
remapped `key.sneak` is not physical Shift. This covers Minecraft Screen modifier
helpers, not mods polling native GLFW keys directly. Before 0.18.1, ordinary CMA
does not override direct InputConstants modifier polling outside a background lease.
Requires rendering, no covering overlay, and normal mutation
authorization. Do not substitute event-only `ui.key` modifiers for held evidence.

On 0.18.1-dev+, ordinary `ui.click modifiers=1` and render-held hover supply both
Screen helpers and InputConstants Shift polling on the game window/thread. This
covers the container-slot path used by AE2; it needs no companion lease or OS key.
Other synthetic modifiers work similarly; unrelated keys remain native outside a
background lease. `inventory.click` sends a guarded vanilla menu packet, bypassing
custom screen handlers. Its success is dispatch only: verify inventory/carried
state and server effects. For custom AE2 UI actions, use freshly observed `ui.click`
coordinates and verify the result; never blindly retry a transfer or craft.

On 0.18.1-dev+, `world.inspect.blocks` accepts exact IDs, `#namespace:tag`,
`namespace:*` (for example `ae2:*`), and `*` for non-air. Other glob syntax is
rejected. Scans retain existing radius, per-tick and loaded-chunk bounds. Namespace
globs are not automatically supported by entity, harvest or other selector actions.

On CMA 0.17.3-dev+, use `screen.open_pause_menu` from gameplay rather than sending
Escape through `ui.key` (screen-only input). `screen.open_mod_config` takes an exact
`modId` and uses Forge's registered config factory from Pause, Title or Mods. Both
verify the resulting screen without requiring OS focus. A mod that only adds a
custom pause-menu button, such as BuildScape, may return `config_unavailable`;
inspect the opened pause menu and use its observed button through CMA instead.
Never substitute arbitrary class construction or Windows input for a missing factory.

On CMA 0.17.1-dev or newer, use `jei.status`, `jei.categories`, and `jei.recipes`
for actual JEI runtime evidence. Look up the category first; page recipes with its
exact ID and optional item/role focus. `includeHidden` explicitly labels hidden
entries. `recipe.search` is Minecraft RecipeManager evidence only. Use `jei.filter`
or `jei.show` for semantic JEI UI control; custom non-vanilla recipe objects may
not expose IDs/ingredients, and item focus uses a default stack, not arbitrary NBT.

Use `scripts/cma-instance.ps1 quit -Instance '<name>'` after any plan/scenario finishes.
It submits standalone `client.quit`, waits for the exact process and retries once. For a direct bridge
caller, submit `client.quit` as a standalone action.
It leaves/saves the world before scheduling normal shutdown. Its result is an
acknowledgement, not proof of exit: verify the exact client process exits before
replacing a JAR. `client.disconnect` is also standalone and leaves the client open.
Neither action kills a stalled process. Do not escalate to force-kill automatically.

When the task's work with a client ends, quit it this way and confirm the process is gone before
the handoff; never leave a client running unattended. If the integrated server crashes during
shutdown and a crash-handler screen keeps the client open, CMA builds from package 18 request normal
shutdown again every 5 s (up to 3 times) and log a `cma/shutdown` warning; read the crash report, and
send `client.quit` once more if the process still has not exited. Keep a
client open only at the owner's request, and record that with `Finish-CmaWork.ps1
-ClientDisposition kept-open-owner-request -ClientNote '<instance and instruction>'`.

On 0.17.2-dev+, reset returns HTTP 202 with `completed=false`; cleanup runs on the
client thread. `CANCELLING`/`CLEANING_UP` plans still own the controller. Wait for a
terminal result and inspect cleanup errors before issuing conflicting work.

Use:

- `scripts/cma-fast-session.ps1` for readiness and compact sequences.
- `scripts/cma-agent.ps1` for focused reads and actions.
- `scripts/cma-native-plan.ps1` for in-client plans.
- `scripts/prism-codex.ps1` for Prism discovery/status/launch.
- `scripts/cma-instance.ps1` for retained instance lifecycle workflows.

Read `docs/AGENT_LIGHTWEIGHT_CONTROL.md` for cursor/input examples, `docs/ORCHESTRATION.md` for plan schema, or the relevant focused document when the task needs exact fields.
