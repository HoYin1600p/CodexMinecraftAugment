# Codex Minecraft Augment (CMA)

Minecraft Control development candidate: optional Windows MCP companion, server-owned
background input leases, bounded GUI gestures, private per-chat evidence and
selected-window capture. [Setup and qualification](docs/MINECRAFT_CONTROL.md).
Desktop input remains a visible last resort; strict benchmarks keep their existing workflow.

CMA is a client-only Minecraft Forge automation and diagnostics mod. It provides a queued Minecraft-side control API intended for deterministic visual testing, profiling, debugging, and player/client automation.

For the complete project scope, operating procedures, exact command and scenario
reference, configuration defaults, output contracts, safety model, troubleshooting,
and agent handoff instructions, read the
[CMA Agent Handbook](CMA_AGENT_HANDBOOK.md).

Repository work uses the discoverable [`cma-work` skill](.agents/skills/cma-work/SKILL.md)
(Codex; the Claude Code edition is `.claude/skills/cma-work`). The package installer copies
both to the user skill folders (`.agents/skills` and `.claude/skills`):
`.\scripts\package\Install-CmaSkill.ps1 -Agent all`; the update workflow keeps them current.
The skill performs a lightweight combined skill/mod update check, retains private action
history in the local clone, and owns the mandatory evidence workflow without
requiring every agent to load this entire handbook.

This repository contains Minecraft control, local observation, semantic world interaction, embedded navigation, diagnostics, render-stack adapters, native deterministic benchmarking, a local scenario engine, and an authenticated loopback HTTP bridge. Version `0.17.0-dev` expands benchmarking into workload-specific suites, load ladders, deep client/server/Create/GPU telemetry, spatial hitch analysis, and richer HTML/CSV reports. See [Autonomous Control Workflow](docs/AUTONOMOUS_CONTROL.md) and [Native CMA benchmark suite](docs/NATIVE_BENCHMARK.md).

## Platform

- Minecraft `1.18.2`
- Forge `40.3.11` or newer in the Forge 40 line
- Java 17
- Client side only
- Repository tooling: PowerShell on Windows; PowerShell 7 and `setsid` on Linux. The
  Minecraft Control companion, four-pack benchmark campaign and Java-profile helper
  are Windows-only.

## Current Capabilities

- Send client commands, acknowledged server commands, chat, and client-only messages; detect command rejection feedback instead of treating dispatch as execution.
- Set player view and request server-authoritative teleports.
- Move the local player along a direct path for deterministic spectator tests.
- Press, hold, tap, release, and emergency-reset Minecraft key mappings.
- Apply multiple key states, absolute view, and hotbar selection atomically in one client-thread action.
- Dispatch normal mouse-wheel input, and click, scroll, type into, or send key events to open Minecraft screens.
- Apply scoped Shift/Control/Alt/Super state to raw or semantic GUI clicks without native desktop input.
- Capture explicitly named screenshots from Minecraft's framebuffer.
- Start and stop Spark client profiles and capture the resulting report URL.
- Capture client, world, player, memory, chunk, entity, window, and frame diagnostics.
- Queue multi-tick actions, cancel requests, retain structured results, and write a private per-clone JSONL audit trail that Git excludes from publication.
- Execute a semantic action to completion with one long-polled CLI call and request compact agent context before planning.
- Read bounded incoming chat, online players, or combined client state without a framebuffer capture.
- Inspect open screens and publish semantic widget text, bounds, state, focus, values, and stable element IDs.
- Publish event-driven, on-demand, and heartbeat framebuffer observations as correlated JSON and JPEG files.
- Click observed elements by frame ID and element ID, rejecting stale screen or widget state.
- Resolve a stable element ID against the live screen when harmless observation heartbeat races would otherwise reject the click.
- Inspect synchronized player/container slots, the selected stack, carried items, complete structured/SNBT item data, slot roles, and NBT-sensitive inventory fingerprints without screenshots.
- Click guarded menu slots through Minecraft's normal server-authoritative container protocol.
- Retain a bounded timestamped observation history with capture performance metrics.
- Navigate to block coordinates with the complete embedded Baritone 1.8.6 Forge engine.
- Apply a non-destructive Baritone policy and cancel navigation safely through the normal CMA request lifecycle.
- Aim and mine exact blocks with settled crosshair verification, select inventory items by registry ID, and close screens semantically.
- Save named player pose checkpoints and return through normal Baritone navigation.
- Walk measured distances relative to the view or in cardinal directions using normal player input.
- Inspect the current crosshair target plus bounded nearby loaded blocks and entities.
- Aim at world positions, shape-aware block centers, and loaded entities.
- Use blocks/entities and attack entities only after validating a fresh raycast against the expected target.
- Record frame-time percentiles, hitches, JVM/GC/thread state, OpenGL bindings, render-stack state, and possible frozen observations.
- Inventory active mods and hash every JAR in the instance without modifying it.
- Write bounded diagnostic bundles containing telemetry, thread dumps, observations, selected render configuration, shader settings, and a latest-log tail.
- Run named or automatic timed Spark client profiles and correlate the report URL with diagnostic markers.
- Inspect Oculus shader and Distant Horizons state, toggle/reload/select shaders, update shader options, toggle DH, and invoke the custom nearby DH rebuild command.
- Trace Forge key events at high and low priority and report conflicting Minecraft key mappings.
- Run strict local JSON scenarios with waits, assertions, cleanup, and state restoration.
- Run CMA-native render, warm/cold chunk, boundary-churn, Create-simulation, and mixed stress profiles with load ladders; frame/CPU/GPU/server/chunk/Create/process telemetry; spatial hitch analysis; optional Spark diagnosis; VRO comparisons; and self-contained HTML/CSV reports.
- Accept authenticated, idempotent protocol-v1 actions over bounded HTTP on IPv4 loopback.
- Require local runtime arming for state-changing bridge actions and independently gate multiplayer control.
- Operate the bridge through a short-lived repository CLI without exposing its token on the command line.
- Resume a bounded event feed by sequence cursor and retain controller commands, responses, findings, and lifecycle events in JSONL.
- Retrieve SHA-correlated observation metadata/JPEGs and opaque-ID artifacts from approved CMA output roots.
- Discover every action's category, safety class, arguments, defaults, ranges, and enum values.
- Validate and run strict external multi-action plans against the live bridge schema.
- Submit a complete plan to Minecraft once and let the client execute its typed actions locally without per-step agent polling.
- Follow timestamped attempt, progress, heartbeat, retry, cleanup, and terminal plan events by sequence cursor.
- Detect plan deadlines and caller-configured no-progress stalls, recover bounded input/navigation state, and escalate unresolved work as `NEEDS_ATTENTION`.
- Persist plan source hashes, progress, attempts, results, observations, cleanup, and operator decisions.
- Pause, continue, cancel, resolve uncertain work, and resume interrupted runs conservatively.
- Submit plans through the persistent controller without adding another Minecraft-side action engine.
- Reuse or launch a Prism instance, enter an exact named/indexed or sole test world, and run a compact action sequence from one PowerShell process.
- List, resolve, inspect, and asynchronously launch Prism instances by exact folder ID while preserving all saved Java/JVM settings and detecting either `minecraft` or `.minecraft` game roots.
- Publish per-instance bridge/lifecycle state and automatically discover the correct bridge port.
- Capture every live key mapping, modifier, conflict context, and Vault Hunters ability binding before fast control runs.
- Validate bounded task preconditions and completion item/distance contracts.
- Search and plan loaded recipes and craft through normal server-authoritative crafting menus without requiring JEI.
- Select worlds and saved servers semantically instead of guessing screen coordinates.
- Enter an exact or sole singleplayer world directly from either the title menu or world list.
- Verify a named instance's live process, discovered port, token, authenticated bridge, lifecycle, and armed state with one command.
- Find tagged/connected blocks and harvest one tree with temporary, narrowly scoped Baritone break permissions.
- Explicitly arm bounded hostile detection, shield, melee, and configured low-health ability defense.
- Show a small green top-right `CMA CONTROL` label while automation owns the client.
- Build, back up, hash-verify, deploy, launch, and ready a named Prism instance through one retained command workflow.

## Development Commands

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

## Files

After first launch, CMA uses:

```text
config/cma/cma-client.toml
config/cma/scenarios/
config/cma/bridge-token.txt
<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl
<external-runtime>/observations/latest.json
<external-runtime>/observations/latest.jpg
<external-runtime>/observations/history/
<external-runtime>/diagnostics/
<external-runtime>/session.json
<external-runtime>/plans/
<external-runtime>/benchmarks/
<external-runtime>/runtime/bridge-instance.json
controller-runtime/inbox/
controller-runtime/processed/
controller-runtime/failed/
controller-runtime/observations/
controller-runtime/logs/
controller-runtime/state.json
controller-runtime/plans/inbox/
controller-runtime/plans/processed/
controller-runtime/plans/failed/
controller-runtime/plans/runs/<run-id>/
orchestrator-runtime/runs/<run-id>/
fast-session-runtime/<session-id>/
<external-runtime>/screenshots/<requested-name>.png
```

Completed-action audits for package-managed instances are written directly under
the verified shadow workspace's `logs/client-runtime/` tree. That external tree
must never be staged or published, and remains on the local machine without an
automatic deletion policy. The installer writes an instance-local pointer only
after an authorized stopped-instance install/update; until then CMA falls back to
legacy external runtime storage and the skill imports that audit into the shadow workspace.

Other high-churn output is deliberately stored outside the Minecraft game directory so
launch optimizers and resource fingerprints do not mistake diagnostics for asset
configuration changes. Registered CMA instances use
`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>` for all CMA
runtime data, including screenshots, observations, benchmark reports and audits.
Operational `*-runtime/` paths above are relative to `<shadow-workspace>/logs/`.
Unregistered/older clients use the legacy fallback; on Windows it defaults to
`%LOCALAPPDATA%/CodexMinecraftAugment/runtime/instances/<game-root-sha256>`.
Linux uses `$XDG_STATE_HOME/codex-minecraft-augment` when available and otherwise
`~/.local/state/codex-minecraft-augment`. Set `CMA_RUNTIME_ROOT` for both the client
and repository tools to select another central root. Stable user configuration,
scenarios, and the bridge token remain under `config/cma`.

The `controller-runtime/` paths are created in the external controller workspace,
which defaults to the repository root when the controller is launched from there.
They are not part of the Minecraft instance.

The private audit file contains completed request IDs, sources, action descriptions,
statuses, timestamps, messages, and result data.

`latest.json` is the observation commit marker. It identifies `latest.jpg`, includes the image SHA-256, and contains the screen, player, mouse, viewport, widget, reason, and capture-performance data associated with that image. Readers should verify the hash and retry if the image is replaced during a read.

Observation schema version `4` includes the semantic crosshair and center-scene fingerprint from earlier schemas plus synchronized inventory/container menu, selected/carried-stack, and slot records. Stack records include full typed SNBT and structured JSON NBT; internal state such as `TemporalIndexData.SelectedSlot` is directly readable. Block, entity, and item records use registry IDs.

`cma-client.toml` controls the retained result count, action timeout, active-control HUD, survival-defense availability, Spark commands and optional automatic hitch profiling, semantic polling, heartbeat captures, observation history, JPEG width, diagnostic bundle limits, and JPEG quality.

It also controls Baritone navigation, destructive capabilities, inventory access, water-bucket falls, portals, chat commands, path/goal rendering, and the navigation timeout. Breaking, placing, inventory manipulation, bucket falls, portals, and Baritone's own chat commands are disabled by default. CMA coordinate navigation does not require Baritone chat commands.

World-interaction settings bound normal-input walk distance and duration, stall detection, block-scan radius and per-tick budget, entity radius, result count, and post-interaction settle time. Block scans inspect only loaded chunks and never request chunk loads. Named checkpoints remain process-local and are cleared when the client exits.

## Embedded Baritone

CMA contains the complete Baritone Forge runtime as an intact Forge JarJar dependency. The embedded version is Baritone `1.8.6`, built from the official Minecraft 1.18.2 branch at commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11`.

The corresponding source checkout is maintained beside this repository at `E:\Git Repo's\Baritone-1.18.2`. Artifact provenance, the expected SHA-256, rebuild notes, and the LGPL license are under `third_party/baritone/`. The build fails if the embedded runtime differs from the pinned hash.

Do not install a separate standalone Baritone JAR alongside CMA. Forge JarJar deduplicates an identical contained artifact when possible, but differently named standalone Baritone distributions can present the same upstream Forge mod ID before CMA starts. CMA's bundled runtime is the supported Baritone provider.

## License and audited inspiration

CMA is licensed under the GNU General Public License version 3. Copyright and
public project identity belong to HoYin1600p. The atomic composite-control and
lightweight state APIs were designed after auditing
[Codex Client Control](https://github.com/q761070659/Codex-Client-Control).
Source revision, license handling, adopted behavior, and intentionally deferred
features are documented in [the audit](docs/CODEX_CLIENT_CONTROL_AUDIT.md).

## Build

```powershell
.\gradlew.bat build
```

On Linux, run `./gradlew build`.

The complete reobfuscated JAR is written to:

```text
build/libs/CodexMinecraftAugment-0.16.1-dev.jar
```

`CodexMinecraftAugment-0.16.1-dev-slim.jar` omits the embedded Baritone runtime and is not the JAR to install.

## Design Documents

- [Architecture](docs/ARCHITECTURE.md)
- [Observations](docs/OBSERVATIONS.md)
- [Transport plan](docs/TRANSPORT.md)
- [Roadmap](docs/ROADMAP.md)
- [World interaction](docs/WORLD_INTERACTION.md)
- [Diagnostics](docs/DIAGNOSTICS.md)
- [Scenarios](docs/SCENARIOS.md)
- [Loopback bridge](docs/BRIDGE.md)
- [External orchestration](docs/ORCHESTRATION.md)
- [Fast session runner](docs/FAST_SESSION.md)
- [Agent lightweight control guide](docs/AGENT_LIGHTWEIGHT_CONTROL.md)
- [Known pitfalls when testing with CMA](docs/agent/KNOWN_PITFALLS.md)
- [Agent skill, updates, and Windows-control gaps](docs/AGENT_SKILL_AND_UPDATES.md)
- [Four-pack VRO benchmark campaign](docs/FOUR_PACK_BENCHMARK_CAMPAIGN.md)
- [Codex Client Control audit](docs/CODEX_CLIENT_CONTROL_AUDIT.md)
