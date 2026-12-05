# Codex Minecraft Augment (CMA)

CMA (`0.18.3-dev`, package sequence `29` in [`updates/manifest.json`](updates/manifest.json)) is a client-only Minecraft mod and self-contained PowerShell/Python tooling suite that lets coding agents and scripts play, observe, benchmark, and test real Minecraft clients through an authenticated IPv4 loopback (`127.0.0.1`) HTTP/1.1 bridge. The bridge is off and disarmed by default with a separate multiplayer mutation gate, supporting **192 actions** on Forge 1.18.2 (root) and **117–118 actions** across six standalone editions on unified `main`.

## Navigation Index & How to Use It

**Instructions for agents (progressive disclosure):**
1. **Pick one branch** from the chart or table below that matches your task.
2. **Stop at your leaf document** — never bulk-load `docs/` or `docs/handbook/`.
3. **Query the running client** (`GET /v1/actions?index=true` and `GET /v1/actions/{name}`) instead of loading static action tables.

```mermaid
flowchart TD
  Start["Start: Pick one task branch"]
  Start --> Setup["Setup, install, or updates"]
  Start --> Drive["Drive, observe, or diagnose"]
  Start --> Test["Scripted, bulk, or soak tests"]
  Start --> Mods["Mod integrations & benchmarks"]
  Start --> Dev["Editions, build, or full spec"]

  Setup --> QS["docs/agent/AGENT_QUICKSTART.md"]
  Drive --> IdxDrive["docs/agent/README.md (#2) / docs/BRIDGE.md"]
  Test --> Scripted["docs/agent/SCRIPTED_TESTING.md"]
  Mods --> IdxMods["docs/agent/README.md (#4)"]
  Dev --> Handbook["docs/agent/EDITIONS.md / CMA_AGENT_HANDBOOK.md"]
```

| If you need to… | Go straight to (≤2 hops) |
| --- | --- |
| Onboard an external agent, configure shadow workspace, or use raw HTTP | [`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md) · [`docs/agent/README.md#1-setup-install--updates`](docs/agent/README.md#1-setup-install--updates) |
| Drive, observe, or diagnose a client (CLI, native plans, HTTP bridge) | [`docs/BRIDGE.md`](docs/BRIDGE.md) · [`docs/agent/README.md#2-driving--observing-clients`](docs/agent/README.md#2-driving--observing-clients) |
| Run scripted `mc-check` specs, bulk suites, soak runs, or 17-target self-tests | [`docs/agent/SCRIPTED_TESTING.md`](docs/agent/SCRIPTED_TESTING.md) · [`docs/agent/README.md#3-scripted-bulk--soak-testing--bundled-tools`](docs/agent/README.md#3-scripted-bulk--soak-testing--bundled-tools) |
| Use ReplayMod/actors, Vault Hunters, Sophisticated Storage, or benchmarks | [`docs/agent/README.md#4-mod-integrations--benchmarks`](docs/agent/README.md#4-mod-integrations--benchmarks) |
| Check supported Minecraft versions, loaders, or build/select edition JARs | [`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md) · [`docs/agent/README.md#5-development-editions-architecture--governance`](docs/agent/README.md#5-development-editions-architecture--governance) |
| Look up exhaustive contracts, commands, config keys, or safety rules | [`CMA_AGENT_HANDBOOK.md`](CMA_AGENT_HANDBOOK.md) (thin router to 10 focused chapters in `docs/handbook/`) |
| Browse every document in the repository (zero-orphan master index) | [`docs/agent/README.md`](docs/agent/README.md) |

## Platform Summary

All targets are client-side only and share protocol v1, player-safety/incident telemetry (`IncidentTracker`, `PlayerSafety`, `teleport.safe`, fail-fast `MoveProgress`), and headless `suppressMouseGrab`.

| Minecraft | Loaders | Java | Folder | Mod version | Actions |
| --- | --- | --- | --- | --- | --- |
| `1.18.2` | Forge (repository root) | 17 | `.` | `0.18.3-dev` | **192** |
| `1.18.2` | Fabric | 17 | [`editions/minecraft-1.18.2`](editions/minecraft-1.18.2/README.md) | `0.2.4+1.18.2` | **117** |
| `1.20.1` | Fabric, Forge | 17 | [`editions/minecraft-1.20.1`](editions/minecraft-1.20.1/README.md) | `0.2.4+1.20.1` | **117** |
| `1.21.1` | Fabric, NeoForge, Forge | 21 | [`editions/minecraft-1.21.1`](editions/minecraft-1.21.1/README.md) | `0.2.4+1.21.1` | **117** |
| `1.21.8` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.8`](editions/minecraft-1.21.8/README.md) | `0.2.4+1.21.8` | **117** |
| `1.21.9` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.9`](editions/minecraft-1.21.9/README.md) | `0.2.4+1.21.9` | **117** |
| `26.1.2`, `26.2`, `26.3` | Fabric, NeoForge, Forge | 25 | [`editions/minecraft-26.1`](editions/minecraft-26.1/README.md) | `0.2.5+<version>` | **118** |

See [`docs/agent/EDITIONS.md`](docs/agent/EDITIONS.md) and [`docs/handbook/02-install-and-first-launch.md`](docs/handbook/02-install-and-first-launch.md) for the full loader matrix, root-only actions (`baritone.*`, `replay.*`, `actor.*`, `vault.*`, `benchmark.*`, `shader.*`, `dh.*`, `jei.*`, `defense.*`, `clipboard.*`, `world.inspect.box`), and platform notes (`1.21.9` NeoForge beta range, `26.3` SDL3, Linux `setsid`).

## Quick Start

Requires PowerShell 7 (`pwsh`), Python 3 (`3.10+`; `3.11+` for `tools/mcworld/`), and Prism Launcher (or Gradle dev-run).

1. **Clone `main`:**
   ```powershell
   git clone https://github.com/HoYin1600p/CodexMinecraftAugment.git
   cd CodexMinecraftAugment
   ```
2. **List instances, install the mod, and enable the bridge on a dedicated port (while stopped; fresh instances default to port `0`, so `-BridgePort` is required):**
   ```powershell
   pwsh -NoProfile -File scripts/cma-instance.ps1 list
   pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod -Instance "<Prism name>" -Auto
   pwsh -NoProfile -File scripts/cma-instance.ps1 configure-bridge `
     -Instance "<Prism name>" -BridgePort 47653 -AutoArmOnStart true -SuppressMouseGrab true
   ```
   > **Note:** Until the next binary release updates `libs/`, `-Auto` installs the sequence-27 JARs pinned in `updates/manifest.json` (which predate `suppressMouseGrab`, shared `PlayerSafety`/incidents, `actor.*`, and `1.20.1`/`1.21.8`/`1.21.9`); build from source and install with `-Jar` for the current feature set — see [`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md).
3. **Launch, wait for bridge readiness, and inspect (or install bundled skills with `scripts/package/Install-CmaSkill.ps1 -Agent all`):**
   ```powershell
   pwsh -NoProfile -File scripts/cma-fast-session.ps1 ready -InstanceName "<Prism name>" -MenuOnly
   pwsh -NoProfile -File scripts/cma-cli.ps1 status -InstanceName "<Prism name>"
   ```
   *(If you use `cma-instance.ps1 launch` directly, poll `cma-cli.ps1 status -InstanceName "<Prism name>"` until it exits `0` — `launch` returns before CMA publishes its bridge registry.)*
4. **Shut down cleanly when finished (never force-kill):**
   ```powershell
   pwsh -NoProfile -File scripts/cma-instance.ps1 quit -Instance "<Prism name>"
   ```

## Runtime, Bridge & Build

- **Bridge & safety:** Loopback HTTP/1.1 (`127.0.0.1`, random 256-bit bearer token in `config/cma/bridge-token.txt`, disarmed by default, `allowMultiplayerControl = false`) is specified in [`docs/BRIDGE.md`](docs/BRIDGE.md).
- **Shadow workspace & runtime data:** Logs, observations, captures, evidence sessions, and `controller-runtime/` are written outside Git under `%LOCALAPPDATA%\codex-workspaces` (Windows) or `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces` (POSIX); override with `CMA_CODEX_WORKSPACES_ROOT` (full layout in [`docs/handbook/07-diagnostics-config-and-files.md`](docs/handbook/07-diagnostics-config-and-files.md)).
- **Build from source:** Run `.\gradlew.bat build` (Windows) or `./gradlew build` (Linux) for root Forge 1.18.2 and always install the complete (non-`-slim`) JAR from `build/libs/`. Build standalone editions with `scripts/cma-edition-build.ps1` (`-List` shows targets; output under `build/editions/<mc>/`).
- **Embedded Baritone:** Root Forge 1.18.2 bundles intact Baritone `1.8.6` (`third_party/baritone/`, pinned SHA-256) via Forge JarJar with destructive options disabled by default; do not install a separate standalone Baritone JAR alongside CMA.
- **Full capabilities & `/cma` commands:** See [`docs/handbook/01-overview-and-safety.md`](docs/handbook/01-overview-and-safety.md) and [`docs/handbook/03-local-commands.md`](docs/handbook/03-local-commands.md). Codex (`.agents/skills/*` + `AGENTS.md`) and Claude Code (`.claude/skills/*` + `CLAUDE.md`) share unified `main` alongside bundled `tools/` and [`tests/cma-selftest/`](tests/cma-selftest/README.md).

## License & Audited Inspiration

CMA is licensed under the GNU General Public License v3 (`HoYin1600p`). Its atomic composite-control and lightweight state APIs were designed after auditing [Codex Client Control](https://github.com/q761070659/Codex-Client-Control) — see [`docs/CODEX_CLIENT_CONTROL_AUDIT.md`](docs/CODEX_CLIENT_CONTROL_AUDIT.md).
