# Codex Minecraft Augment (CMA)

CMA (`0.3.33`) is a client-only Minecraft mod with a zero-dependency Python 3.10+ CLI (`cma`) and stdio MCP server (`cma mcp`) for **Windows, Linux, and macOS** that lets coding agents and scripts play, observe, benchmark, and test real Minecraft clients over an authenticated IPv4 loopback (`127.0.0.1`) HTTP/1.1 bridge. The bridge is off and disarmed by default, guarded by a 256-bit Bearer token (`config/cma/bridge-token.txt`) and `allowMultiplayerControl = false`.

## Supported Targets

All 35 targets are client-side only, embed pure-Java LGPL-3.0 Baritone ([`third_party/baritone/NOTICE.md`](third_party/baritone/NOTICE.md)), and share protocol v1, native benchmarks (`benchmark.*`), `PlayerSafety`/`IncidentTracker` telemetry, `teleport.safe`, fail-fast `MoveProgress`, and headless `suppressMouseGrab`.

| Minecraft | Loaders | Java | Path | Actions |
| --- | --- | --- | --- | --- |
| `1.18.2` | Forge (root) | 17 | `.` | **193** |
| `1.18.2` | Fabric | 17 | [`editions/minecraft-1.18.2`](editions/minecraft-1.18.2/README.md) | **128** |
| `1.19.2` | Fabric, Forge | 17 | [`editions/minecraft-1.19.2`](editions/minecraft-1.19.2/README.md) | **128** |
| `1.20.1` | Fabric, Forge, NeoForge | 17 | [`editions/minecraft-1.20.1`](editions/minecraft-1.20.1/README.md) | **128** |
| `1.20.4` | Fabric, Forge, NeoForge | 17 | [`editions/minecraft-1.20.4`](editions/minecraft-1.20.4/README.md) | **128** |
| `1.20.6` | Fabric, Forge, NeoForge | 21 | [`editions/minecraft-1.20.6`](editions/minecraft-1.20.6/README.md) | **128** |
| `1.21.1` | Fabric, NeoForge, Forge | 21 | [`editions/minecraft-1.21.1`](editions/minecraft-1.21.1/README.md) | **128** |
| `1.21.4` | Fabric, Forge, NeoForge | 21 | [`editions/minecraft-1.21.4`](editions/minecraft-1.21.4/README.md) | **128** |
| `1.21.8` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.8`](editions/minecraft-1.21.8/README.md) | **128** |
| `1.21.9` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.9`](editions/minecraft-1.21.9/README.md) | **128** |
| `26.1.2`, `26.2`, `26.3`, `26.4` | Fabric, NeoForge, Forge | 25 | [`editions/minecraft-26.1`](editions/minecraft-26.1/README.md) | **129** |

## Requirements & Quick Start

Runs cross-platform on **Windows, Linux, and macOS** with **Python 3.10+** (stdlib only; optional `pip`/`pipx`/`setuptools` editable install via [`pyproject.toml`](pyproject.toml)) and Prism Launcher (or Gradle dev-run).

```powershell
# 1. Install the global `cma` CLI (pip-free fallback if setuptools is absent)
.\install-cli.ps1                                # Windows
# Cross-platform (Windows, Linux, macOS): python -B -m cma_cli self-install

# 2. Verify environment, targets, offline action schemas, and built-in guides
cma doctor
cma targets list
cma actions list --offline
cma guide list
```

Install the matching prebuilt complete JAR, configure, and drive Prism instances directly from `cma`:

```powershell
cma instance list
cma instance install --id "<Prism name>" --auto
cma auth config --instance "<Prism name>" --enable --port 47653 --auto-arm true --suppress-mouse-grab true
cma instance ready --instance "<Prism name>" --menu-only
cma status --instance "<Prism name>"
cma instance quit --instance "<Prism name>"
```

**Stdio MCP Server:** Run `cma mcp` for the zero-dependency Tier-1 MCP server (`cma_*` tools, native screenshots, read-only `cma://` resources). Print copy-paste registration snippets (never auto-edits configs):

```powershell
cma mcp config --client claude   # or: codex (TOML), json, all
```

`cma instance install --auto` installs the hash-verified prebuilt complete JAR for the instance's MC version and loader; build from source with `cma targets build` (or `.\gradlew.bat build` for root Forge 1.18.2). Always install the complete (non-`-slim`) JAR while the client is stopped; never install a separate Baritone JAR alongside CMA.

## Repository Pointers

- **CLI & MCP:** [`cma_cli/README.md`](cma_cli/README.md) · [`AGENTS.md`](AGENTS.md) · [`CLAUDE.md`](CLAUDE.md) · `cma guide <topic>`
- **Protocol & Schemas:** [`protocol/README.md`](protocol/README.md) · [`protocol/manifest.json`](protocol/manifest.json) (live `/v1/actions` is authoritative)
- **Bundled Tools & Testing:** [`tools/README.md`](tools/README.md) (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`) · [`tests/cma-selftest/README.md`](tests/cma-selftest/README.md) · [`companion/README.md`](companion/README.md)
- **History & Releases:** [`history/CHANGE_FINGERPRINTS.md`](history/CHANGE_FINGERPRINTS.md) · [`updates/manifest.json`](updates/manifest.json) · [`JAR_PROVENANCE.md`](JAR_PROVENANCE.md)
- **Bugs & Gaps:** [GitHub Issues](https://github.com/HoYin1600p/CodexMinecraftAugment/issues) (agents: `cma guide safety`).
- **Shadow Workspace:** Runtime data (`controller-runtime/`), evidence sessions, logs, and captures are written outside Git using precedence `CMA_SHADOW_ROOT` / `CMA_CODEX_WORKSPACES_ROOT` > saved `shadowWorkspaceRoot` > `WORKSPACES` > `%LOCALAPPDATA%\codex-workspaces` (Windows) or `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces` (POSIX).

## License & Attribution

Licensed under the GNU General Public License v3 (`HoYin1600p`, see [`LICENSE`](LICENSE)). Atomic composite-control and lightweight state APIs were designed after auditing [Codex Client Control](https://github.com/q761070659/Codex-Client-Control) — see [`third_party/codex-client-control/AUDIT.md`](third_party/codex-client-control/AUDIT.md).
