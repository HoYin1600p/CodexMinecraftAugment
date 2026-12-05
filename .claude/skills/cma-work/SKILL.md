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

Every rule in `AGENTS.md` applies. Vault Hunters work is not automatically CMA work: exclude unrelated mod coding, mixin merging, particles, textures, models, and offline JAR/source inspection.

Use `cma` (install: `.\install-cli.ps1`; fallback: `%USERPROFILE%\.local\bin\cma.cmd` or `~/.local/bin/cma`):
- `cma guide claude` - Claude specifics (`CLAUDE_CODE_SESSION_ID`, Bash quoting, `UPSTREAM.json`)
- `cma --help` / `cma guide list` / `cma actions list [--offline]`
- `cma session start|run|finish` (`scripts/` wrappers remain for one release)
