# CMA Agent Entry Point

Canonical rules for all agents. Codex skill: [`.agents/skills/cma-work/SKILL.md`](.agents/skills/cma-work/SKILL.md).

## Scope Gate
CMA work = develop, test, package, install, or diagnose CMA, or launch, ready, control, observe, or benchmark Minecraft via CMA. **Vault Hunters work is not automatically CMA work**—exclude unrelated mod coding, mixin merging, particles, textures, models, and offline JAR/source inspection.

## CLI Discovery
Install via `.\install-cli.ps1` (before PATH refresh: `%USERPROFILE%\.local\bin\cma.cmd` / `~/.local/bin/cma`):
- `cma --help` / `cma <cmd> --help` — full CLI reference
- `cma actions list [--offline]` / `cma actions schema <name>` — live `/v1/actions` or offline `protocol/*.json`
- `cma guide list` / `cma guide <topic>` — `commands`, `mcp`, `plans`, `testing`, `benchmarks`, `gui-epochs`, `pitfalls`, `updates`, `companion`, `safety`, `editions`, `replay`, `vault`, `claude`, `architecture`
- `cma mcp` / `cma mcp config` — Tier-1 stdio MCP server (`cma guide mcp`)

## Branch & Evidence
- Use unified `main` (short-lived task branch/worktree only for concurrent edits); never push/publish without explicit authorization.
- Start: `cma session start` (or legacy `.agents/skills/cma-work/scripts/Start-CmaWork.ps1`; pass `-SkipUpdateCheck` only if asked).
- Route shell commands via `cma session run` (or `Invoke-CmaLoggedCommand.ps1`), log non-shell steps via `cma session event`, and file gaps via `cma session gap` (or sanitized GitHub Issues when approved; see `cma guide safety`).
- Finish: `cma session finish --gap-review <no_gaps|reported> --client-disposition <...>` (`ClientDisposition`) after closing every client (`client.quit`, process verified gone; never auto force-kill).

## Testing & Safety
- Run in-game tests as `mc-check` specs (`tools/mc-check/Invoke-McCheck.ps1`) first, not 1 action/turn.
- Never install `-slim` JARs or swap JARs while a client runs; keep loopback `127.0.0.1`, Bearer auth, and `allowMultiplayerControl=false` by default.
- Use the external shadow workspace only (`CMA_CODEX_WORKSPACES_ROOT`), never Git.
- Never delete files you did not create. Add a newest-first row to [`history/CHANGE_FINGERPRINTS.md`](history/CHANGE_FINGERPRINTS.md) on repo changes.
