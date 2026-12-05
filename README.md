# Codex Minecraft Augment (CMA)

CMA lets a coding agent (or a script) play, observe and test a real Minecraft client through a
narrow, inspectable, authenticated API instead of fragile desktop mouse and keyboard automation. It is a
client-side mod with an authenticated IPv4-loopback HTTP bridge (protocol v1, **192 actions** on root Forge
1.18.2 and **117–118 actions** across six standalone multi-version editions), plus the PowerShell tooling,
modular bulk-testing skills, evidence workflow and verified update system that make agent work reproducible:
deterministic visual and GUI testing, gameplay and mod QA, ReplayMod cinematics and staged actor scenes,
profiling, benchmarking, diagnostics and player automation.

- **Control and observation**: state, chat and inventory reads, semantic screen and widget inspection, key,
  mouse, GUI and window-level input (`window.*`, `key.raw` with optional `cursorX`/`cursorY`, `ui.hover` on
  26.x), world interaction (aim, use, mine, attack, inspect, `world.inspect.box`), private clipboard
  (`clipboard.*`), screenshots and correlated JPEG/JSON observations, sound and particle recorders, and
  rendered-text capture, all without screenshots when a semantic read will do.
- **Shared player safety & incidents**: every edition and loader implements the shared `IncidentTracker`,
  `PlayerSafety` state fields (`onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`,
  `alive`, `airBelow`, `floorKnown`, `overVoid`, `effects`), `GET /v1/status` incident feed, `teleport.safe`,
  `MoveProgress` fail-fast stop reasons, `observe.click_text`, fail-fast `wait.world`, and enhanced
  `screen.respawn` / `screen.connect`.
- **Headless / hidden-window testing**: `suppressMouseGrab = true` (via `cma-instance.ps1 configure-bridge`
  or `-Dcma.suppressMouseGrab=true`) keeps automated runs from capturing the OS cursor on unfocused or hidden
  test windows, alongside keeping Pause on Lost Focus disabled.
- **Native plans**: a whole multi-step plan is submitted once and runs inside the client with heartbeat,
  retry, cleanup and stall escalation (`cma-native-plan.ps1`, including a chunked slash-command runner for scene setup).
- **Navigation, ReplayMod, and mod integrations (Forge 1.18.2 root)**: embedded Baritone with a non-destructive
  default policy, ReplayMod Phase 1 & Phase 2 (`replay.*` playback, camera, skins, and cast + singleplayer/LAN
  `actor.*` staging — see [ReplayMod & actor automation](docs/REPLAYMOD.md)), JEI, Oculus shaders, Distant
  Horizons, Spark profiling, native FPS/chunk/Create/GPU benchmarks (workload suites, load ladders,
  client/server/Create/GPU telemetry, spatial hitch analysis) with self-contained HTML/CSV reports, survival
  defense, and optional Vault Hunters (`vault.*`) test aids.
- **Diagnostics**: client, world, player, memory, chunk, entity, window and frame snapshots, thread dumps, markers
  and bounded diagnostic bundles (telemetry, observations, render and shader configuration, latest-log tail).
- **Client lifecycle, multi-client join, and instances**: Prism instance discovery, launch, build, deploy,
  hash-verified JAR install with backup and restore (`cma-instance.ps1 install-mod -Auto`), staggered
  multi-client server joining (`cma-join.ps1`), one-call world creation (`screen.create_world`, confirming
  experimental-settings prompts across editions), world and server entry, and a verified one-command quit.
- **Supported targets**: Forge 1.18.2 (repository root, **192 actions**) and six standalone editions under
  `editions/` for `1.18.2` Fabric, `1.20.1` Fabric/Forge, `1.21.1` Fabric/NeoForge/Forge, `1.21.8`
  Fabric/NeoForge, `1.21.9` Fabric/NeoForge, and `26.1.2`/`26.2`/`26.3` Fabric/NeoForge/Forge (see
  [Editions](#editions)).
- **Unified `main` branch, self-contained tools & agent workflow**: Codex (`.agents/skills/*` + `AGENTS.md`)
  and Claude Code (`.claude/skills/*` + `CLAUDE.md`) live side by side on `main` — no permanent second branch,
  cross-branch sync, or external helper repository is needed (use short-lived task branches or Git worktrees for
  concurrent edits). Bundles six skills under both `.agents/skills/` and `.claude/skills/` (`cma-work`,
  `cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`, and `cma-cake-soak`),
  self-contained testing and Minecraft tools under `tools/` (`tools/mc-check/`, `tools/cma-drive/`,
  `tools/mc-logscan/`, `tools/mcworld/`, `tools/cma-cake-soak/`, and `tools/tests/`), the 17-target self-test
  suite ([`tests/cma-selftest/`](tests/cma-selftest/README.md)), mandatory per-task evidence sessions, a private
  shadow workspace for logs/captures/reports, private audit history, verified package updates (`sequence 28`),
  and workflow-gap reporting. External agents and contributors start at
  [`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md) and
  [`docs/agent/README.md`](docs/agent/README.md).
- **Safety**: the bridge is off by default, binds to `127.0.0.1`, needs a random bearer token and starts
  disarmed; every state-changing action needs local arming; multiplayer mutation has its own default-off gate;
  Baritone's destructive capabilities are off by default; there is no arbitrary shell, file or reflection access.
- **Minecraft Control companion**: an optional Windows MCP companion (server-owned background input leases,
  bounded GUI gestures, selected-window capture) used only when normal CMA cannot perform or verify an
  operation. [Setup and qualification](docs/MINECRAFT_CONTROL.md). Desktop input remains a visible last resort.

For the complete project scope, operating procedures, exact command and scenario
reference, configuration defaults, output contracts, safety model, troubleshooting,
and agent handoff instructions, read the
[CMA Agent Handbook](CMA_AGENT_HANDBOOK.md).

Repository work on unified `main` uses the discoverable `cma-work` skill
([`.agents/skills/cma-work/SKILL.md`](.agents/skills/cma-work/SKILL.md) for Codex;
[`.claude/skills/cma-work/SKILL.md`](.claude/skills/cma-work/SKILL.md) for Claude Code),
alongside the repo-scoped skills (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`,
`cma-bulk-runner-report`, and `cma-cake-soak`) under both `.agents/skills/` and `.claude/skills/`, and
bundled tools under `tools/` (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`). The package
installer copies `cma-work` into user skill folders (`%USERPROFILE%\.agents\skills` and/or
`%USERPROFILE%\.claude\skills`): `pwsh -NoProfile -File scripts/package/Install-CmaSkill.ps1 -Agent all`;
the update workflow keeps them current without requiring every agent to load the entire handbook.

Version `0.18.3-dev` (package sequence `28`, unified `main` branch) expands Forge 1.18.2 to **192 actions**
and six standalone editions to **117–118 actions**, adding ReplayMod Phase 1 & Phase 2 (`replay.*` and
singleplayer/LAN `actor.*`), the shared player-safety and incident contract (`IncidentTracker`, `PlayerSafety`,
`teleport.safe`, `MoveProgress` fail-fast), headless/hidden-window `suppressMouseGrab`, multi-client
`cma-join.ps1`, `clipboard.*`, `world.inspect.box`, `client.gui_scale`, `key.raw` `cursorX`/`cursorY`,
26.x `ui.hover` and SDL3 support on `26.3`, modular `cma-bulk-*` skills, and the 17-target self-test matrix.
See [Autonomous Control Workflow](docs/AUTONOMOUS_CONTROL.md), [ReplayMod & actor automation](docs/REPLAYMOD.md),
and [Native CMA benchmark suite](docs/NATIVE_BENCHMARK.md).

## Quick Start for External Agents & Contributors

Whether you are using **Codex**, **Claude Code**, **Antigravity**, **Cursor**, **Gemini CLI**, or a plain
HTTP/PowerShell/Python script on your own machine, this repository is **self-contained** — PowerShell CLI,
loopback HTTP, scripted `mc-check` specs, modular `cma-bulk-*` / `cma-cake-soak` skills, `cma-drive`,
`mc-logscan`, `mcworld`, and `tests/cma-selftest/` all run directly from this checkout without any external
helper repository.
For the full self-contained walkthrough (including `curl`/Python HTTP examples and portable
`CMA_CODEX_WORKSPACES_ROOT` configuration), read
[`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md) and
[`docs/agent/README.md`](docs/agent/README.md).

1. **Clone `main` and check prerequisites**
   - Required to run the tooling: **PowerShell 7** (`pwsh`), **Python 3** (`3.10+` for the inline quickstart HTTP snippet
     and scripted/bulk helpers; `3.11+` for `tools/mcworld/`), and **Prism Launcher** (or Gradle dev-run via
     `scripts/cma-devrun.ps1`).
   - Required only if building JARs from source: **JDK 17** (`1.18.2`, `1.20.1`), **JDK 21** (`1.21.1`,
     `1.21.8`, `1.21.9`), and/or **JDK 25** (`26.1.2`, `26.2`, `26.3`).
   - **Required on Windows** (optional on Linux/macOS, where it defaults to `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces`):
     set `CMA_CODEX_WORKSPACES_ROOT` to an existing local directory outside any Git repository before running
     `scripts/cma-instance.ps1`, `tools/mc-check/Invoke-McCheck.ps1`, or other repo scripts (see
     [`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md) Section 3).

   ```powershell
   git clone https://github.com/HoYin1600p/CodexMinecraftAugment.git
   cd CodexMinecraftAugment
   if ($IsWindows) {
     $env:CMA_CODEX_WORKSPACES_ROOT = Join-Path $env:LOCALAPPDATA 'cma-workspaces'
     New-Item -ItemType Directory -Path $env:CMA_CODEX_WORKSPACES_ROOT -Force | Out-Null
   }
   pwsh --version
   python --version
   ```

2. **Install the mod JAR and enable/arm the loopback bridge** (while the instance is stopped)
   - `-Auto` selects and hash-verifies the matching JAR from `updates/manifest.json` for your Prism instance's
     Minecraft version and loader (or pass `-Jar <path-to-complete-jar>`; never install a `-slim.jar`).
     **Note:** until the next binary release publishes freshly built JARs, `-Auto` installs the sequence-28 published
     JARs — which predate `suppressMouseGrab`, shared `PlayerSafety`/incidents, and `actor.*`, and do not yet include
     `1.20.1`, `1.21.8`, or `1.21.9` builds. Build from source (see [Build](#build) / `AGENT_QUICKSTART.md` Option B)
     and install via `-Jar` for the full current feature set.
   - `configure-bridge` enables the IPv4 loopback bridge (`127.0.0.1`), arms local control, and sets
     `suppressMouseGrab = true` for unfocused/hidden-window testing (you can also pass
     `-Dcma.suppressMouseGrab=true` as a JVM argument).

   ```powershell
   # List discovered Prism instances
   pwsh -NoProfile -File scripts/cma-instance.ps1 list

   # Install the matching CMA JAR (creates a backup in mods/.cma-backups/)
   pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod -Instance "<Prism name>" -Auto

   # Enable the loopback bridge, auto-arm on start, and suppress mouse grab for headless/background runs
   pwsh -NoProfile -File scripts/cma-instance.ps1 configure-bridge `
     -Instance "<Prism name>" -AutoArmOnStart true -SuppressMouseGrab true
   ```

3. **Choose your agent interface (optional skill install OR direct CLI / HTTP)**
   - **Codex / Claude Code skill install (optional)**: installs `cma-work` into `%USERPROFILE%\.agents\skills`
     and/or `%USERPROFILE%\.claude\skills` (`-Agent all`, `codex`, or `claude`):

     ```powershell
     pwsh -NoProfile -File scripts/package/Install-CmaSkill.ps1 -Agent all
     ```

   - **Direct PowerShell CLI** (works from any agent or terminal — resolves port and bearer token automatically):

     ```powershell
     pwsh -NoProfile -File scripts/cma-instance.ps1 launch -Instance "<Prism name>"
     pwsh -NoProfile -File scripts/cma-cli.ps1 status -InstanceName "<Prism name>"
     pwsh -NoProfile -File scripts/cma-cli.ps1 actions -InstanceName "<Prism name>"
     pwsh -NoProfile -File scripts/cma-agent.ps1 context -InstanceName "<Prism name>"
     ```

   - **Direct loopback HTTP** (for Antigravity, Cursor, Gemini CLI, Python, or any HTTP client — read the bearer
     token from `<instance-game-root>/config/cma/bridge-token.txt` and never print it into logs):
     - `GET http://127.0.0.1:<port>/v1/status` — live health, arming state, player safety summary, and recent incidents.
     - `GET http://127.0.0.1:<port>/v1/actions?index=true` — authoritative live action catalog for the running target (192 on Forge 1.18.2 root, 117–118 on editions).

4. **Shut down cleanly when finished** (never leave background test clients running or force-kill):

   ```powershell
   pwsh -NoProfile -File scripts/cma-instance.ps1 quit -Instance "<Prism name>"
   ```

## Platform

- Root build: Minecraft `1.18.2`, Forge `40.3.11` or newer in the Forge 40 line, Java 17, client side only.
- Editions (six separate Gradle builds under `editions/`, client side only, same protocol v1 bridge):

| Minecraft | Loaders | Java | Folder | Mod version | Actions | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| `1.18.2` | Forge (repository root) | 17 | `.` | `0.18.3-dev` | **192** | Full catalog (Baritone, ReplayMod `replay.*`/`actor.*`, JEI, shaders, DH, Spark, benchmarks, defense, `vault.*`, `clipboard.*`, `world.inspect.box`) |
| `1.18.2` | Fabric | 17 | [`editions/minecraft-1.18.2`](editions/minecraft-1.18.2/README.md) | `0.2.4+1.18.2` | **117** | Separate from root; Fabric API required, Mod Menu optional |
| `1.20.1` | Fabric, Forge | 17 | [`editions/minecraft-1.20.1`](editions/minecraft-1.20.1/README.md) | `0.2.4+1.20.1` | **117** | Shared edition harness + player safety |
| `1.21.1` | Fabric, NeoForge, Forge | 21 | [`editions/minecraft-1.21.1`](editions/minecraft-1.21.1/README.md) | `0.2.4+1.21.1` | **117** | Shared edition harness + player safety |
| `1.21.8` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.8`](editions/minecraft-1.21.8/README.md) | `0.2.4+1.21.8` | **117** | Shared edition harness + player safety |
| `1.21.9` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.9`](editions/minecraft-1.21.9/README.md) | `0.2.4+1.21.9` | **117** | `neoforge.mods.toml` accepts `[21.9.0-beta,)` so instances can run NeoForge `21.9.15-beta` (avoids upstream `21.9.16-beta` `ModListScreen` crash) |
| `26.1.2`, `26.2`, `26.3` | Fabric, NeoForge, Forge | 25 | [`editions/minecraft-26.1`](editions/minecraft-26.1/README.md) | `0.2.5+<version>` | **118** | Adds `+ui.hover`; `26.3` supports SDL3/`renderpearl` while preserving the GLFW key/modifier/mouse wire contract |

- Repository tooling: PowerShell 7 on Windows; PowerShell 7 and `setsid` on Linux. The
  Minecraft Control companion, four-pack benchmark campaign and Java-profile helper
  are Windows-only.

## Editions

The Forge 1.18.2 root has the full **192-action** catalog, including Baritone, ReplayMod (`replay.*`/`actor.*`),
JEI, shaders, Distant Horizons, Spark, benchmarks, survival defense, `vault.*`, `clipboard.*`, and
`world.inspect.box`. The six standalone editions under `editions/` carry the shared **117-action** base harness
(shared root actions plus edition-only `wait.chunks`), and `editions/minecraft-26.1` (`26.1.2`/`26.2`/`26.3`)
carries **118 actions** with `+ui.hover`: state, chat, communication, player safety (`IncidentTracker`,
`PlayerSafety` fields, `teleport.safe`, `MoveProgress` fail-fast), waits and assertions, observations, native
plans, client settings (`client.gui_scale`, etc.), key/mouse/window input (`key.raw` with `cursorX`/`cursorY`),
inventory and recipes, world interaction, screens and GUI input, tasks, and diagnostics.

Root-only actions are `baritone.*`, `world.checkpoint.return`, `world.harvest.tree`, `world.inspect.box`,
`jei.*`, `shader.*`, `dh.*`, `assert.shader`, `assert.dh`, `profile.*`, `benchmark.*`, `defense.*`, `replay.*`,
`actor.*`, `clipboard.*`, and `vault.*`. `screen.create_world` exists on every target: root Forge calls
`createLevel` directly, while all six editions drive `CreateWorldScreen` and support `confirmExperimental`
(default `true`). `GET /v1/actions?index=true` on the running client is authoritative;
`scripts/cma-edition-parity.ps1` reports the diff, and [`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md)
explains building, selecting, and installing the matching JAR per instance (`cma-instance.ps1 install-mod -Auto`).

Edition documentation:
[1.18.2 Fabric](editions/minecraft-1.18.2/README.md) ·
[1.20.1 Fabric/Forge](editions/minecraft-1.20.1/README.md) ·
[1.21.1 Fabric/NeoForge/Forge](editions/minecraft-1.21.1/README.md) ·
[1.21.8 Fabric/NeoForge](editions/minecraft-1.21.8/README.md) ·
[1.21.9 Fabric/NeoForge](editions/minecraft-1.21.9/README.md) ·
[26.1.2 / 26.2 / 26.3 Fabric/NeoForge/Forge](editions/minecraft-26.1/README.md).

## Tooling

All scripts run as `pwsh -NoProfile -File scripts/<name>.ps1`; `-InstanceName '<Prism name>'` resolves the live
bridge and token. Parameters and exit codes: [`.agents/skills/cma-work/references/script-parameters.md`](.agents/skills/cma-work/references/script-parameters.md)
(identical reference also at [`.claude/skills/cma-work/references/script-parameters.md`](.claude/skills/cma-work/references/script-parameters.md)).

| Area | Scripts / Skills |
| --- | --- |
| Drive a client | `cma-agent.ps1` (context/state/chat/players/do/guide), `cma-cli.ps1` (raw bridge), `cma-native-plan.ps1` (native plans and chunked command files), `cma-plan.ps1` and `cma-controller.ps1` (external plans), `cma-fast-session.ps1`, `cma-side-by-side.ps1`, `cma-join.ps1` (staggered multi-client server join) |
| Instances (Prism) | `prism-codex.ps1`, `cma-instance.ps1` (status, build, deploy, launch, ready, stop, quit, install-mod, restart, list, configure-bridge), `cma-new-world.ps1`, `cma-bridge-ready.ps1`, `cma-devrun.ps1` (Gradle dev runs, Linux) |
| Editions | `cma-edition-build.ps1`, `cma-edition-validate.ps1`, `cma-edition-parity.ps1` |
| Bulk testing & self-test | `.agents/skills/cma-bulk-*` and `.claude/skills/cma-bulk-*` (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`) and the 17-target self-test suite in [`tests/cma-selftest/`](tests/cma-selftest/README.md) |
| Evidence and logging | `scripts/agent/*` (`Start`, `Invoke-CmaLoggedCommand`, `Write-CmaAgentEvent`, `Add-CmaAgentArtifact`, `Add-CmaChangeFingerprint`, `Close`) and the skill's `Start-CmaWork.ps1` / `Finish-CmaWork.ps1` |
| Package and updates | `scripts/package/*` (`Update-CmaPackage`, `Install-CmaJar`, `Install-CmaSkill`, `Publish-CmaEditionJars`, `Set-CmaPackagePreference`, ...) with `updates/manifest.json` (sequence 28) and `updates/feed.jsonl` |
| Gaps and history | `scripts/limitations/Report-CmaWorkflowGap.ps1`, `scripts/history/*` (private audit history in the shadow workspace) |

## Current Capabilities

- Send client commands, acknowledged server commands, chat, and client-only messages; detect command rejection feedback instead of treating dispatch as execution.
- Set player view and request server-authoritative teleports, including `teleport.safe` floor/drop safety checks and `MoveProgress` fail-fast movement stop reasons.
- Monitor shared player-safety telemetry and incidents across root and every edition: `IncidentTracker`, 11 `PlayerSafety` fields on `state.full`/`agent.context`, and `player`/`latestIncidentSequence`/`recentIncidents` on `GET /v1/status`.
- Move the local player along a direct path for deterministic spectator tests.
- Press, hold, tap, release, and emergency-reset Minecraft key mappings, plus send raw keys (`key.raw`) with optional virtual `cursorX`/`cursorY` coordinates.
- Apply multiple key states, absolute view, and hotbar selection atomically in one client-thread action.
- Dispatch normal mouse-wheel input, and click, hover (`ui.hover` on 26.x), scroll, type into, or send key events to open Minecraft screens.
- Apply scoped Shift/Control/Alt/Super state to raw or semantic GUI clicks without native desktop input.
- Run automated tests cleanly in unfocused or hidden windows with `suppressMouseGrab = true` (via `cma-instance.ps1 configure-bridge` or `-Dcma.suppressMouseGrab=true`) and Pause on Lost Focus disabled.
- Capture explicitly named screenshots from Minecraft's framebuffer and adjust `client.gui_scale`, `client.render_distance`, `client.video_settings`, `client.hud`, `client.resize`, and `client.fullscreen`.
- Start and stop Spark client profiles and capture the resulting report URL.
- Capture client, world, player, memory, chunk, entity, window, and frame diagnostics.
- Queue multi-tick actions, cancel requests, retain structured results, and write a private per-clone JSONL audit trail that Git excludes from publication.
- Execute a semantic action to completion with one long-polled CLI call and request compact agent context before planning.
- Read bounded incoming chat, online players, or combined client state without a framebuffer capture.
- Inspect open screens and publish semantic widget text, bounds, state, focus, values, and stable element IDs.
- Publish event-driven, on-demand, and heartbeat framebuffer observations as correlated JSON and JPEG files.
- Click observed elements by frame ID, element ID, or rendered text (`observe.click_text`), rejecting stale screen or widget state.
- Resolve a stable element ID against the live screen when harmless observation heartbeat races would otherwise reject the click.
- Inspect synchronized player/container slots, the selected stack, carried items, complete structured/SNBT item data, slot roles, and NBT-sensitive inventory fingerprints without screenshots.
- Click guarded menu slots through Minecraft's normal server-authoritative container protocol.
- Retain a bounded timestamped observation history with capture performance metrics.
- Navigate to block coordinates with the complete embedded Baritone 1.8.6 Forge engine.
- Apply a non-destructive Baritone policy and cancel navigation safely through the normal CMA request lifecycle.
- Aim and mine exact blocks with settled crosshair verification, select inventory items by registry ID, and close screens semantically.
- Save named player pose checkpoints and return through normal Baritone navigation.
- Walk measured distances relative to the view or in cardinal directions using normal player input.
- Inspect the current crosshair target plus bounded nearby loaded blocks, bounding boxes (`world.inspect.box`, root), and entities.
- Aim at world positions, shape-aware block centers, and loaded entities.
- Use blocks/entities and attack entities only after validating a fresh raycast against the expected target.
- Read and write a private, process-local CMA clipboard (`clipboard.get`/`clipboard.set`, root) without touching the host OS clipboard.
- Drive ReplayMod Phase 1 & Phase 2 (`replay.status/list/open/play/pause/speed/jump/exit`, `replay.camera.get/set`, `replay.skins.list`, `replay.cast.get/set/remove`) and stage singleplayer/LAN actor scenes (`actor.spawn/list/remove/move/stop/look/equip/swing/use/attack/pose/chat`, Forge 1.18.2 root — see [docs/REPLAYMOD.md](docs/REPLAYMOD.md)).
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
- Join multiple running clients to a local or private server with staggered delays and fail-fast disconnect reporting (`cma-join.ps1`).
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
- Read rendered text, item icons and tooltips that mod screens draw without widgets (`screen.inspect includeText`), the tooltip of any stack (`inventory.tooltip`), held-hover captures, creative tabs, scheduled ticks, block pick, particle censuses (`observe.particles`) and played sounds (`observe.sounds`).
- Drive in-game Dear ImGui UIs through window-level input (`window.*`) and `observe.capture source=window`; send raw keys such as F3 with `key.raw`.
- Create a world (`screen.create_world`, any game mode, world type and seed), respawn (`screen.respawn` with `waitForDeathTicks`/`alreadyAlive`), join or directly connect to a local server (`screen.connect` with `waitForWorld`/`timeoutTicks`), open the pause menu or a mod's config screen, and quit the client with verified shutdown, all semantically.
- Test Vault Hunters content with `vault.*` reads, test aids and one-call portal entry (Forge 1.18.2 only).
- Run the same harness across all six standalone editions (`1.18.2` Fabric, `1.20.1` Fabric/Forge, `1.21.1` Fabric/NeoForge/Forge, `1.21.8` Fabric/NeoForge, `1.21.9` Fabric/NeoForge, and `26.1.2`/`26.2`/`26.3` Fabric/NeoForge/Forge; 117–118 actions), compare loaders side by side with `cma-side-by-side.ps1`, and run automated multi-version campaigns with the modular `cma-bulk-*` skills and the 17-target self-test suite (`tests/cma-selftest/`).
- Capture chat and action-bar text that mods write straight to the chat component, and keep Pause on Lost Focus off so an unfocused test client keeps running.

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
and repository tools to select another central runtime root, or `CMA_CODEX_WORKSPACES_ROOT`
to relocate the shadow workspace root cleanly on any machine. Stable user configuration,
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

The corresponding source checkout is maintained beside this repository at `$REPOS/Baritone-1.18.2`. Artifact provenance, the expected SHA-256, rebuild notes, and the LGPL license are under `third_party/baritone/`. The build fails if the embedded runtime differs from the pinned hash.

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

The complete reobfuscated JAR is written to `build/libs/` (inside a Git checkout, Gradle stamps the filename with the
commit count and short SHA, e.g. `build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+<commitCount>.<shortSha>.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+<commitCount>.<shortSha>.jar
```

Always install the complete (non-`-slim`) JAR from `build/libs/`; the `*-slim.jar` omits the embedded Baritone runtime
and is not the JAR to install.

Editions build separately: `pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion <mc> [-Loader fabric|forge|neoforge|all]`
(`-List` shows the matrix across all six editions). Their JARs are `CodexMinecraftAugment-<loader>-<mc>-<version>.jar`
(with Git build stamps appended inside a Git checkout), kept per version in `build/editions/<mc>/`;
`scripts/cma-edition-validate.ps1` builds all of them, editions in parallel; see
[`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md).

## Design Documents

- [External agent & contributor quick start](docs/agent/AGENT_QUICKSTART.md)
- [Agent documentation index (start here)](docs/agent/README.md)
- [Editions and JAR selection](docs/agent/EDITIONS.md)
- [Scripted & bulk testing (`mc-check` and `cma-bulk-*`)](docs/agent/SCRIPTED_TESTING.md)
- [17-target multi-version self-test suite](tests/cma-selftest/README.md)
- [ReplayMod & actor automation (`replay.*` and `actor.*`)](docs/REPLAYMOD.md)
- [Vault Hunters test aids](docs/VAULT.md)
- [Minecraft Control companion](docs/MINECRAFT_CONTROL.md)
- [Prism control](docs/PRISM_CONTROL.md)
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
