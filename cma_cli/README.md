# `cma` CLI & `cma mcp` Stdio Server

Zero-dependency Python 3.10+ CLI and Tier-1 Model Context Protocol (MCP) server for **Windows, Linux, and macOS** (stdlib only).

## Install

```powershell
# Windows (pip-free shim + PATH setup)
.\install-cli.ps1

# Cross-platform (Windows, Linux, macOS)
python -B -m cma_cli self-install
# Or editable package install:
pip install -e .
```

## Core Commands

| Command | Purpose |
| --- | --- |
| `cma doctor` | Check Python, PATH, repo, Prism, JDKs, bridges, sessions, skills |
| `cma instance list\|install\|launch\|ready\|quit\|join` | Manage Prism instances and prebuilt complete JARs (`--auto`) |
| `cma auth config\|arm\|disarm\|lease` | Configure `cma-client.toml`, arm/disarm over HTTP, manage leases |
| `cma status` / `cma call` / `cma plan` / `cma reset` | Drive the authenticated IPv4 loopback bridge (`/v1/*`) |
| `cma actions list\|get\|search [--offline]` | Inspect live or golden offline action schemas |
| `cma targets list\|build\|verify\|compare` | List, build, and compare all 20 Minecraft/loader targets |
| `cma guide list\|<topic>\|search <kw>` | Read concise built-in topic cards (progressive disclosure) |
| `cma session ...` / `cma redact` | Context-isolated evidence sessions and secret redaction |
| `cma package ...` / `cma update ...` | Verify and apply CMA skill/JAR package updates |

Pass `--json` for `{ok, command, data, error}` envelopes. Exit codes: `0` ok, `1` error, `2` usage/safety, `3` bridge.

## Stdio MCP Server (`cma mcp`)

- **Default (22 tools):** bridge status/actions/calls/events, native `ImageContent` screenshots, bounded artifact export, native plans, HTTP arm/disarm, leases, offline guides, and active-session events/gaps — plus `cma://` resources and 3 prompts.
- **Lifecycle opt-in (`--allow-lifecycle`, +3 tools):** exposes `cma_instance_launch`, `cma_instance_ready`, and `cma_instance_quit`.
- **Client snippets (read-only):** `cma mcp config --client claude|codex|json|all`.

## Tests

```powershell
python -B -W error::ResourceWarning -m unittest discover -s tests/cma_cli -p "test_*.py"
```
