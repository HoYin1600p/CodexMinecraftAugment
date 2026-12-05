# CMA Agent Entry Point (Claude Code)

CMA uses a single unified `main` branch for all agents (Claude Code, Codex, and
others); there is no separate long-lived agent branch.
Every rule in [`AGENTS.md`](AGENTS.md) applies to Claude Code too. Read it now:

@AGENTS.md

The documentation map for agents, with what CMA supports today (Forge 1.18.2 root
plus all 6 editions: 1.18.2, 1.20.1, 1.21.1, 1.21.8, 1.21.9, and 26.x across
Fabric, Forge, and NeoForge) and which reference fits which task, is
[`docs/agent/README.md`](docs/agent/README.md).

For Claude Code, use the Claude edition of the repository-owned skill at
[`.claude/skills/cma-work/SKILL.md`](.claude/skills/cma-work/SKILL.md) for every
CMA development, testing, client-control, release, update, or limitation-reporting
task, the modular bulk-testing skills under `.claude/skills/cma-bulk-*`
(`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`,
`cma-bulk-runner-report`) for reusable multi-version scripted test suites (driven by
the bundled `tools/mc-check/Invoke-McCheck.ps1`), and `.claude/skills/cma-cake-soak`
(`tools/cma-cake-soak/`) for Vault Hunters Cake Vault memory/lag soak runs. Additional
bundled tools live under `tools/` (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`,
`cma-cake-soak`).
`.claude/skills/cma-work` is a copy of `.agents/skills/cma-work` with Claude Code
adaptations; invoke `/cma-work` explicitly if it was not loaded automatically.

Claude-specific requirements (details in the skill):

- Work on the unified `main` branch in your local `<cma-repo>` checkout, natively
  on the host that runs Minecraft. When another agent is editing CMA concurrently,
  use a short-lived task branch/worktree branched from `main` and merge back when
  done; never push or publish without explicit user authorization.
- The package installs this skill to `%USERPROFILE%\.claude\skills\cma-work` (verified copy, kept
  current by startup; manual: `scripts/package/Install-CmaSkill.ps1 -Agent claude`).
- Complete the skill's preflight, then run the startup command with
  `pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Start-CmaWork.ps1 -Agent 'Claude Code' -Purpose '<specific task>'`.
- After startup, route every Bash/PowerShell command through
  `scripts/agent/Invoke-CmaLoggedCommand.ps1`, and record Read/Grep sources, Edit/Write
  changes, tests, decisions and the handoff with `scripts/agent/Write-CmaAgentEvent.ps1`.
- Keep all Claude-created support material (logs, transcripts, scratch, reports,
  captures) in the shared `<shadow-workspace>` (defaults to `%LOCALAPPDATA%\codex-workspaces\CodexMinecraftAugment`
  on Windows and `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces/CodexMinecraftAugment` on
  Linux/macOS; override the root with `CMA_CODEX_WORKSPACES_ROOT`), never in this repository.
- Leave `.agents/skills/cma-work`, `updates/`, and `libs/` untouched unless the
  task explicitly covers them or the user authorizes a package release.
- Finish with `.claude/skills/cma-work/scripts/Finish-CmaWork.ps1` and an explicit
  `-GapReview` and `-ClientDisposition`.
- Never delete files in this shared repository or in its shadow workspace that Claude did not create
  in the current work. Report leftovers (stray files, old backups, other agents' output) to the user instead.
- In-game tests run as scripted `mc-check` specs first (about 1-2 s per action), never as an agent playing a test
  list one action per model turn (15-30 s per action). Read
  [`docs/agent/SCRIPTED_TESTING.md`](docs/agent/SCRIPTED_TESTING.md) before any test run or test plan; drive a client
  by hand only for what a spec cannot do (investigating a reported failure, a visual judgement, an unexpected screen).
- Before visual, chat-output, multi-instance or camera tests, read
  [`docs/agent/KNOWN_PITFALLS.md`](docs/agent/KNOWN_PITFALLS.md); the Claude skill's
  `references/gui-and-updates.md` covers `Get-CmaUpdates.ps1`, `CmaGuiHelpers.ps1` and `install-mod -Restore`.
