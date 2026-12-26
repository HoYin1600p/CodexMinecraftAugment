# Codex Minecraft Augment (CMA)

CMA (`0.3.34`) is a client-only Minecraft mod with a zero-dependency Python 3.10+ CLI (`cma`) and stdio MCP server (`cma mcp`) for **Windows, Linux, and macOS**. Coding agents and scripts drive real clients over an authenticated IPv4 loopback (`127.0.0.1`) HTTP/1.1 bridge (off/disarmed by default; 256-bit Bearer token in `config/cma/bridge-token.txt`; `allowMultiplayerControl = false`).

## Supported Targets

All 38 client-only targets embed pure-Java LGPL-3.0 Baritone ([`third_party/baritone/NOTICE.md`](third_party/baritone/NOTICE.md)) and share protocol v1, native benchmarks (`benchmark.*`), `PlayerSafety`, `teleport.safe`, fail-fast `MoveProgress`, and `suppressMouseGrab`.

| MC | Loaders | JDK | Path | Actions |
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
| `26.1.2`–`26.4.1` | Fabric, NeoForge, Forge | 25 | [`editions/minecraft-26.1`](editions/minecraft-26.1/README.md) | **129** |

## Quick Start

Requires **Python 3.10+** (stdlib only; optional editable install via [`pyproject.toml`](pyproject.toml)) and Prism Launcher (or Gradle dev-run).

```powershell
.\install-cli.ps1                                # Windows (POSIX: python -B -m cma_cli self-install)
cma doctor; cma targets list; cma actions list --offline; cma guide list
cma instance list
cma instance install --id "<Prism name>" --auto
cma auth config --instance "<Prism name>" --enable --port 47653 --auto-arm true --suppress-mouse-grab true
cma instance ready --instance "<Prism name>" --menu-only
cma status --instance "<Prism name>"
cma instance quit --instance "<Prism name>"
cma mcp config --client claude                   # or: codex, json, all
```

`--auto` installs the hash-verified complete (non-`-slim`) JAR while stopped; never install a separate Baritone JAR alongside CMA. Build from source via `cma targets build` (or `.\gradlew.bat build` for root Forge `1.18.2`). `cma mcp` runs the stdlib Tier-1 stdio MCP server without auto-editing configs.

## Pointers

- **CLI & MCP:** [`cma_cli/README.md`](cma_cli/README.md) · [`AGENTS.md`](AGENTS.md) · [`CLAUDE.md`](CLAUDE.md) · `cma guide <topic>`
- **Protocol:** [`protocol/README.md`](protocol/README.md) · [`protocol/manifest.json`](protocol/manifest.json) (live `/v1/actions` is authoritative)
- **Tools & Tests:** [`tools/README.md`](tools/README.md) (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`) · [`tests/cma-selftest/README.md`](tests/cma-selftest/README.md) · [`companion/README.md`](companion/README.md)
- **Releases:** [`history/CHANGE_FINGERPRINTS.md`](history/CHANGE_FINGERPRINTS.md) · [`updates/manifest.json`](updates/manifest.json) · [`JAR_PROVENANCE.md`](JAR_PROVENANCE.md)
- **Security & Privacy:** [`SECURITY.md`](SECURITY.md) · [`PRIVACY.md`](PRIVACY.md)
- **Bugs & Gaps:** [GitHub Issues](https://github.com/HoYin1600p/CodexMinecraftAugment/issues) (agents: `cma guide safety`)
- **Shadow Workspace:** Kept outside Git (`CMA_SHADOW_ROOT` / `CMA_CODEX_WORKSPACES_ROOT` > saved root > `WORKSPACES` > `%LOCALAPPDATA%\codex-workspaces` or `$XDG_DATA_HOME/codex-workspaces`).

## License

GPL-3.0 (`HoYin1600p`, [`LICENSE`](LICENSE)). Composite-control and state APIs were designed after auditing [Codex Client Control](https://github.com/q761070659/Codex-Client-Control) ([`third_party/codex-client-control/AUDIT.md`](third_party/codex-client-control/AUDIT.md)).

[![M8ven Score](https://m8ven.ai/badge/mcp/hoyin1600p/codexminecraftaugment)](https://m8ven.ai/mcp/hoyin1600p/codexminecraftaugment?s=readme)
