# Changelog

## 0.15.0-dev

- Add authenticated native plans that execute complete multi-step jobs inside the Minecraft client instead of requiring an agent round trip for every action.
- Add durable JSONL plan journals with timestamped attempt, progress, heartbeat, retry, cleanup, and terminal events.
- Add per-step deadlines, optional no-progress detection, bounded retries, input/navigation recovery, cleanup, variables, conditions, and live-state verification.
- Add an explicit `NEEDS_ATTENTION` terminal state with compact escalation details when CMA cannot safely prove or recover completion.
- Add plan submit, list, blocking wait, event-cursor, and cancellation bridge endpoints plus a low-overhead PowerShell client.
- Store high-churn audit, observation, diagnostic, session, native-plan, and bridge-runtime output in a centralized per-instance runtime outside Minecraft so launch/resource cache fingerprints remain stable.
- Add a repository-owned Codex skill with lightweight combined mod/skill update checks, verified user-skill and complete-JAR installation, and live-schema capability synchronization.
- Add structured Windows-control gap reporting, known unavoidable exemptions, and an approved GitHub contribution path for closing CMA capability gaps.

## 0.14.0

- Relicense CMA from MIT to GNU GPL version 3 with HoYin1600p as the public project identity.
- Add `input.apply` for validated atomic multi-key, camera, and hotbar control in one client-thread action.
- Add bounded sequence-cursor chat history through `state.chat`.
- Add current tab-list inspection through `state.players`.
- Add `state.full` for compact player, screen, crosshair, inventory, chat, player-list, and controlled-key state without framebuffer capture.
- Document the Codex Client Control source audit, exact revision, license discrepancy, adopted behavior, and deferred WebSocket/fake-player scope.
- Add a complete future-agent operating guide and instance-aware `state`, `chat`, and `players` wrapper commands.
- Add `mouse.scroll` and `/cma mouse scroll` to reproduce normal wheel input for hotbars, spectator controls, Forge hooks, and open screens.
- Detect populated Prism `minecraft` and `.minecraft` game roots instead of assuming one layout.
- Expose the selected hotbar stack plus complete SNBT and structured NBT for every inspected stack, and include NBT in stale-state fingerprints.
- Wait for Minecraft command feedback, reject known/red command errors, and require explicit opt-in for unacknowledged dispatches.

## 0.13.1

- Fix the 0.13.0 production launch crash by generating and embedding CMA's dedicated mixin reference map.
- Verify every complete build contains production mappings for synthetic Shift, Control, and Alt screen modifiers.

## 0.13.0

- Add one-command authenticated bridge readiness checks with per-instance process, port, token, lifecycle, and armed-state discovery.
- Add `screen.enter_world` to enter an exact or sole world from either the title menu or world list without coordinate clicks.
- Preserve explicitly configured singleplayer auto-arm after returning to the title screen while still cancelling outstanding actions.
- Add scoped Shift, Control, Alt, and Super masks to raw and semantic GUI clicks for custom-screen modifier behavior without desktop input injection.
- Update fast-session startup, agent guidance, tests, and documentation around title-screen action preconditions and bridge authentication.

## 0.12.0

- Replace the crashing Baritone mine-process tree path with conservative navigation plus CMA-owned, crosshair-verified normal mining input.
- Make block aiming settle for a client tick and fail when the requested block is not actually under the crosshair.
- Add exact `world.mine.block`, semantic `inventory.select`, verified `screen.close`, and compact `agent.context` actions.
- Let coordinate navigation expand an unreachable exact goal through a caller-bounded near-goal radius and report the fallback used.
- Resolve replaced modpack recipes automatically by scoring loaded, known, grid-compatible, inventory-craftable candidates.
- Preserve bounded exception stack traces in failed action results.
- Exempt authenticated read-only lookups from the mutation rate budget and add bounded request long polling.
- Add one-command `cma-cli.ps1 invoke` and instance-aware `cma-agent.ps1` context/guide/action workflows.

## 0.11.0

- Add atomic per-instance bridge/lifecycle discovery and focus requirements to every bridge action schema.
- Add semantic world/server selection, complete live keybind catalogs, task preflight/completion contracts, loaded-recipe search/planning/crafting, and bounded tag-aware block discovery.
- Add survival-only scoped tree harvesting with temporary Baritone permissions and verified drops.
- Add explicitly armed hostile detection, shield, melee, and configured low-health ability defense with logout cleanup.
- Add a configurable green top-right active-control indicator.
- Add conditional/retry fast sequences, automatic bridge-port discovery, per-run hotkey retention, and a build/backup/hash/deploy/launch/ready instance workflow.
- Let the persistent controller resolve its token and bridge endpoint from a named Prism instance.

## 0.10.1

- Add a machine-readable Prism interface for exact instance discovery, resolution, status, and asynchronous launch without desktop control.
- Keep Prism authoritative for account, Java, memory, environment, and JVM argument selection.
- Let the fast-session runner derive an instance's game root automatically and launch by its exact folder ID.
- Retain Prism interface requests and results in date-organized JSONL logs.

## 0.10.0

- Add observation schema 4 with synchronized inventory/container menus, carried stacks, semantic slot roles, item metadata, and stale-state fingerprints.
- Add read-only `inventory.inspect` plus guarded, server-authoritative `inventory.click` actions for reliable crafting and container work without screenshots.
- Add `observe.click_current` to eliminate false stale-click failures caused only by newer heartbeat captures.
- Add a retained, single-process fast session runner that reuses or launches Prism, enters a sole test world, and executes compact action sequences with adaptive polling.
- Document staged block scans so broad radius-32 searches are reserved for fallback use.

## 0.9.3

- Add VH Benchmark 0.2.2 exact-count comparisons through local commands, scenarios, and external plans.
- Reject exact-count requests against older VH Benchmark automation APIs instead of silently running an unsupported mode.
- Update the VRO benchmark matrix to collect exactly five enabled and five disabled trials in balanced order.

## 0.9.2

- Restore an explicitly configured automatic bridge arm after a safe singleplayer login, because Forge emits a disconnect safety transition while opening an integrated-server world.
- Continue disarming on logout and refusing automatic or external mutation whenever the multiplayer control gate is closed.

## 0.9.1

- Add a default-off `bridge.autoArmOnStart` option for isolated automation instances that must accept authenticated title-screen control after launch.
- Keep normal installations disarmed by default and emit an explicit warning whenever automatic arming is enabled.

## 0.9.0

- Add optional VH Benchmark 0.2.1 automation with structured status and session configuration.
- Add autonomous flight, VRO ABBA comparison, Spark diagnostic, and custom-route actions that wait for exact completion and return the result path.
- Abort benchmark work safely when a CMA request is cancelled or times out, and return VH Benchmark to dormant mode by default.
- Expose approved VH Benchmark JSON, CSV, gzip, and HTML results through the authenticated `benchmarks` artifact category.
- Add local benchmark commands and an external benchmark-matrix plan example.

## 0.5.0

- Add retained frame-time telemetry with median, p95, p99, hitch counts, and correlated observation capture.
- Add JVM memory, garbage collector, thread CPU/stack, client/world, OpenGL, mod inventory, render-stack, and input diagnostics.
- Add bounded diagnostic bundles containing checksummed manifests, selected configuration, shader settings, latest observations, thread dumps, and log tails.
- Add named timed Spark profiles, report URL correlation, diagnostic markers, and optional recurring-hitch profile triggers.
- Add reflection-isolated Oculus and Distant Horizons adapters for shader state, shader reload/selection/options, DH state, and nearby LOD rebuild requests.
- Add Forge key-event tracing at high and low priority plus keybind conflict reports.
- Add client fullscreen, window size, HUD, vanilla render distance, and resource-reload actions.
- Add strict JSON scenarios with a shared action catalog, waits, assertions, failure policies, cleanup, cancellation safety, and render/client state restoration.
- Add a local session heartbeat and clean-shutdown marker for later external process monitoring.
- Add JUnit coverage for scenario validation and action-catalog boundaries.

## 0.4.0

- Add process-local named pose checkpoints and Baritone-backed checkpoint return.
- Add measured forward and cardinal walking through normal Minecraft input with stall, deviation, timeout, screen, death, and dimension guards.
- Add bounded loaded-block and entity inspection with registry IDs, state, distance, health, and visibility data.
- Add world-position, shape-aware block, and entity aiming actions.
- Add fresh crosshair inspection to both queued actions and observation schema version 2.
- Add expected-target validation before normal use or attack input is dispatched.
- Add configurable world-interaction distance, radius, result, work-budget, and settle-time limits.

## 0.3.0

- Embed the complete Baritone 1.8.6 Forge runtime as an intact nested JAR.
- Pin Baritone source commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11` and verify the vendored runtime SHA-256 during every build.
- Add a conservative, configurable Baritone policy that disables breaking, placing, inventory manipulation, bucket falls, portals, and Baritone chat commands by default.
- Add queued coordinate navigation, stop, policy reload, and status commands through the CMA control API.
- Cancel navigation on timeout, cancellation, logout, death, an opened screen, or a dimension change.
- Include Baritone attribution, provenance, and LGPL-3.0-or-later license text in the source tree and built CMA JAR.
- Record world perception, verified interaction, checkpoints, and closed-loop movement as the next milestone before external transport.

## 0.2.0

- Add semantic screen and widget observations with stable element IDs.
- Add event-driven, explicit, post-action, and heartbeat framebuffer captures.
- Add atomic `latest.json`/`latest.jpg` output with image hashes and correlated frame IDs.
- Add bounded timestamped observation history and capture performance metrics.
- Add stale-safe element clicking by observation frame and element ID.
- Keep framebuffer readback on the render thread while moving conversion, JPEG encoding, hashing, and I/O to a bounded worker.

## 0.1.0

- Scaffold Forge 1.18.2 / Forge 40.3.11 client-only mod.
- Add transport-neutral queued control API and structured results.
- Add messaging, command, movement, view, key, screen, screenshot, Spark, wait, and diagnostics actions.
- Add cancellation, emergency input reset, audit logging, and local `/cma` development commands.
- Document the external transport and scenario-engine direction.
