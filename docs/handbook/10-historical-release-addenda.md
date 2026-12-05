# Chapter 10: Historical Release Addenda

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [09 Agent Evidence & Governance](09-agent-evidence-and-governance.md)

## 20. Workflow-gap repairs in 0.18.2-dev

Use the running action schema, not the package version alone. Screen observation
now supplies a fresh epoch for guarded GUI actions; gameplay key press/tap refuses
blocking screens while release remains possible. Fast-session `-MenuOnly` suppresses
automatic world entry, not explicitly supplied actions. Automation configuration is
a separate stopped-instance `-PrepareAutomation` opt-in, never implied by automatic
JAR updates. See `docs/agent/OPEN_GAPS_BATCH1.md`.

Sophisticated Storage crafting tabs expose validated wire IDs and slot coverage,
including base slots whose list positions differ from their synchronized IDs.
Never calculate an offset or bypass disabled clicks. See
`docs/agent/SOPHISTICATED_INVENTORY.md` for the supported API and limits.

Readiness diagnoses owned updater prompts and fresh launch failures without
approving dialogs or stopping processes. Unknown ownership or stale/undated logs
are not proof of a current crash. See `docs/agent/STARTUP_DIAGNOSTICS.md`.

Companion 0.1.2 requires real JSON objects at the MCP boundary, reports safe setup
errors, and returns correctly encoded image blocks after integrity validation.
It remains separately installed/registered and is only a demonstrated-gap fallback.
See `docs/agent/COMPANION_GAP_RESOLUTION.md`. These contracts have automated
regressions; consult retained verification evidence for actual live-client coverage.

## Unreleased 0.17.4 held-hover capture

Use `observe.hover_capture` after inspecting the current inventory to capture a
held-Shift tooltip. Supply synchronized `menuId` + `slotIndex`, or observed GUI
`x` + `y`; default `modifiers=1` means Shift regardless of the sneak binding.
The action holds virtual hover/Screen helpers through two complete render frames
and PNG readback, then releases them. Optional `settleFrames` is 2..60 and
`modifiers` is 0..7 (Shift=1, Control=2, Alt=4). Screen/menu/item/size changes,
overlays, cancellation, reset, logout and a ten-second deadline fail safely.
No native OS input is changed. Direct GLFW modifier polling is not emulated.
The result carries `latestImagePath` (absolute path of the PNG, same field name as
`observe.capture`). Inspect the returned private `screenshots` PNG before claiming tooltip contents;
`captured=true` is explicitly not visual verification. See `docs/BRIDGE.md` for
the contract. Require the action in the running schema before use.

## Unreleased 0.17.3 semantic menu actions

- `screen.open_pause_menu` requires a loaded world and no current screen (or an already-open PauseScreen). It uses normal Minecraft pause logic without keyboard injection and verifies the same PauseScreen on the following client tick.
- `screen.open_mod_config` requires exact `modId` and a Pause, Title or Forge Mods parent screen. It opens only a registered Forge config factory and verifies the exact returned screen. Missing mods, absent factories and screen replacement are explicit failures. It does not overwrite custom screens or invoke arbitrary Java classes.
- Both are authenticated mutations with normal arming/multiplayer gates but no OS-focus requirement. Cancellation restores the previous screen only while the action still owns its new screen. A config screen's normal parent is Forge Mods, which returns to the original parent.
- Some mods provide a custom pause-menu button instead of registering a Forge config factory. Open Pause, observe that button and use CMA's observed click route. A `config_unavailable` response is expected for such integrations.

## Unreleased 0.17.2 audit hardening

See `docs/NATIVE_BENCHMARK.md` for validity, cold-clone provenance, isolated
measurement, GPU frame alignment, Student-t intervals and explicit baseline
differences. `preparing`/`writing` are nonterminal background-I/O states; incomplete
routes are invalid and cannot be successful baselines. Optional hook absence is
unverified instrumentation, not measured zero cost.

Reset acknowledges HTTP 202 with cleanup pending on the client thread. Plans retain
controller ownership through `CANCELLING`/`CLEANING_UP`; inspect terminal cleanup
evidence before starting conflicting work. Exact recipe IDs never silently fall
back. See `docs/ORCHESTRATION.md` and `docs/BRIDGE.md` for these contracts.

New operational paths below (`controller-runtime/`, `orchestrator-runtime/`,
`prism-runtime/`, `fast-session-runtime/`, `instance-runtime/`) are relative to
`<shadow-workspace>/logs/`, not the source checkout. Agent archives live under
`<shadow-workspace>/artifacts/agent-archives/YYYY-MM-DD/`. Product action audits
now live in `<shadow-workspace>/logs/client-runtime/`; Git hooks and verified external
registration guard them. See `docs/AGENT_SKILL_AND_UPDATES.md` for privacy and stable-release
checks. Repository changes alone do not install a JAR or publish a stable release.

## Unreleased 0.17.1 runtime additions

- `client.quit` is a standalone authenticated mutation: leave/save the world, return a shutdown-request acknowledgement, then call normal Minecraft shutdown after two seconds. Verify the exact process exits before JAR replacement. It never force-kills; `cma-instance.ps1 stop -ForceAfterShutdownSeconds <n>` is the separate opt-in for verified-shutdown stalls. If the integrated server crashes while stopping and a crash-handler screen (for example NotEnoughCrashes) keeps the client open, CMA requests normal shutdown again every 5 s, at most 3 times, and logs a `cma/shutdown` warning naming the screen. `client.disconnect` remains a standalone leave-world action; neither belongs inside a native plan or scenario.
- `jei.status` reports optional runtime availability. `jei.categories` pages actual JEI categories; `jei.recipes` requires an exact `category` and pages its recipes. Both accept `offset` (0..1000000), `limit` (1..512), optional `item`, `role` (`input`, `output`, `catalyst`), and `includeHidden` (default false). Hidden entries are explicitly labeled; no hidden recipes are unhidden or registered by CMA.
- `jei.filter` sets `text` through JEI's runtime API. `jei.show` opens either a `category` or an `item` focus with `role`. Item focus uses a default item stack; it is not an arbitrary NBT/subtype query. Custom JEI recipes may have no registry ID or vanilla ingredient representation. JEI remains optional and is not bundled.
- `recipe.search` reads only Minecraft RecipeManager and returns `jeiEquivalent: false`. For JEI cache/visibility tests, use the JEI actions and inspect their explicit visibility fields.
- `ui.click`, `ui.key`, `ui.type`, and `ui.scroll` now dispatch Forge screen pre/vanilla/post events, including mod overlay consumers, using GUI-scaled coordinates. This is screen input, not OS keyboard/mouse injection.
- New agent support evidence and archives use the identity-verified external Codex shadow workspace. Existing private product action history is unchanged.
