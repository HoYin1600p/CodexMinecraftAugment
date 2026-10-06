# CMA Agent Entry Point (Claude Code)

This `linux` branch is where Claude Code works on CMA. Codex works on `main`
and follows [`AGENTS.md`](AGENTS.md); every rule in `AGENTS.md` applies to
Claude too. On the Masuary fork (`origin`), `main` and `claude` mirror HoY's
branches (`upstream`); never commit to them here. Read `AGENTS.md` now:

@AGENTS.md

For Claude Code, use the Claude edition of the repository-owned skill at
[`.claude/skills/cma-work/SKILL.md`](.claude/skills/cma-work/SKILL.md) for every
CMA development, testing, client-control, release, update, or limitation-reporting
task. It is a copy of `.agents/skills/cma-work` with Claude Code adaptations;
invoke `/cma-work` explicitly if it was not loaded automatically.

Claude-specific requirements (details in the skill):

- Work only from the Claude worktree on branch `linux`, natively on the host that
  runs Minecraft (Windows, or Linux with PowerShell 7 and `setsid`; never WSL or a sandbox).
  Never commit to or check out `main` here; never push, merge into `main` or
  publish without explicit user authorization.
- The package installs this skill to `%USERPROFILE%\.claude\skills\cma-work` (verified copy, kept
  current by startup; manual: `scripts/package/Install-CmaSkill.ps1 -Agent claude`).
- Complete the skill's branch preflight, then run the startup command with
  `pwsh -NoProfile -File .\.claude\skills\cma-work\scripts\Start-CmaWork.ps1 -Agent 'Claude Code' -Purpose '<specific task>'`.
- After startup, route every Bash tool command through
  `scripts/agent/Invoke-CmaLoggedCommand.ps1`, and record Read/Grep sources, Edit/Write
  changes, tests, decisions and the handoff with `scripts/agent/Write-CmaAgentEvent.ps1`.
- Keep all Claude-created support material (logs, transcripts, scratch, reports,
  captures) in the shared shadow workspace, never in this repository.
- Check and update the shared cross-agent branch-sync log in the shadow workspace
  at the start and after each commit, so Codex and Claude can import each other's features.
- The owner has authorized Claude-side changes to `.agents/skills/cma-work`, `updates/`
  and `libs/` on `linux` when they improve CMA; `linux` may run ahead of `main`.
  Merging into or pushing `main` still needs explicit approval.
- Finish with `.claude/skills/cma-work/scripts/Finish-CmaWork.ps1` and an explicit
  `-GapReview`.
- Never delete files in this shared repository or in its shadow workspace that Claude did not create
  in the current work. Report leftovers (stray files, old backups, other agents' output) to the user instead.
- Before visual, chat-output, multi-instance or camera tests, read
  [`docs/agent/KNOWN_PITFALLS.md`](docs/agent/KNOWN_PITFALLS.md); the Claude skill's
  `references/gui-and-updates.md` covers `Get-CmaUpdates.ps1`, `CmaGuiHelpers.ps1` and `install-mod -Restore`.
