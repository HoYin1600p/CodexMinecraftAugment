---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "2.0.1"
  package-sequence: "31"
---

# CMA Work

Read the CMA checkout's `AGENTS.md` and `cma guide safety` for full always-on rules. Vault Hunters work is not automatically CMA work: exclude unrelated mod coding, mixin merging, particles, textures, models, and offline JAR/source inspection.

Key rules: require authorization before launching/stopping/configuring/updating a Prism instance; never install `-slim` or a second Baritone JAR; `mc-check` quits target clients unless `-NoPreQuit`; file real CMA gaps via `cma session gap` (not typos or pack bugs).

Use `cma` (install: `.\install-cli.ps1`; fallback: `%USERPROFILE%\.local\bin\cma.cmd` or `~/.local/bin/cma`):
- `cma --help` / `cma <cmd> --help` - commands & flags
- `cma guide list` / `cma guide <topic>` - commands, mcp, plans, testing, pitfalls, safety, updates, editions
- `cma mcp` / `cma mcp config` / `cma guide mcp` - Tier-1 stdio MCP server
- `cma actions list [--offline]` / `cma actions schema <name>`
- `cma session start|run|event|gap|finish` (`scripts/` compatibility wrappers remain for one release)
