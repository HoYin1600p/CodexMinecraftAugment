---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "2.0.0-claude.1"
  package-sequence: "30"
  agent: "claude-code"
  derived-from: ".agents/skills/cma-work (see UPSTREAM.json)"
---

# CMA Work (Claude Code)

Every rule in the CMA checkout's `AGENTS.md` and `cma guide safety` applies. Vault Hunters work is not automatically CMA work: exclude unrelated mod coding, mixin merging, particles, textures, models, and offline JAR/source inspection.

Key rules: require authorization before launching/stopping/configuring/updating a Prism instance; never install `-slim` or a second Baritone JAR; `mc-check` quits target clients unless `-NoPreQuit`; file real CMA gaps via `cma session gap` (not typos or pack bugs).

Use `cma` (install: `.\install-cli.ps1`; fallback: `%USERPROFILE%\.local\bin\cma.cmd` or `~/.local/bin/cma`):
- `cma guide claude` - Claude specifics (`CLAUDE_CODE_SESSION_ID`, Bash quoting, `UPSTREAM.json`)
- `cma --help` / `cma guide list` / `cma actions list [--offline]`
- `cma session start|run|event|gap|finish` (`scripts/` wrappers remain for one release)
