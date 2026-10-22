# CMA Agent Entry Point (Claude Code)

This `claude` branch is where Claude Code works on CMA. Codex works on `main`
and follows [`AGENTS.md`](AGENTS.md); every rule in `AGENTS.md` applies to
Claude too. Read it now:

@AGENTS.md

The documentation map for agents, with what CMA supports today (Forge 1.18.2 root plus the Fabric, NeoForge and Forge
editions for 1.18.2, 1.21.1 and 26.x) and which reference fits which task, is
[`docs/agent/README.md`](docs/agent/README.md).

For Claude Code, use the Claude edition of the repository-owned skill at
[`.claude/skills/cma-work/SKILL.md`](.claude/skills/cma-work/SKILL.md) for every
CMA development, testing, client-control, release, update, or limitation-reporting
task. It is a copy of `.agents/skills/cma-work` with Claude Code adaptations;
invoke `/cma-work` explicitly if it was not loaded automatically.

Claude-specific requirements (details in the skill):

- Work only from the Claude worktree on branch `claude`, natively on Windows.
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
- Keep `.agents/skills/cma-work`, `updates/` and `libs/` identical to `main` unless the
  user authorizes a Claude-side package release.
- Finish with `.claude/skills/cma-work/scripts/Finish-CmaWork.ps1` and an explicit
  `-GapReview`.
- Never delete files in this shared repository or in its shadow workspace that Claude did not create
  in the current work. Report leftovers (stray files, old backups, other agents' output) to the user instead.
- In-game tests run as scripted `mc-check` specs first (about 1-2 s per action), never as an agent playing a test
  list one action per model turn (15-30 s per action). Read
  [`docs/agent/SCRIPTED_TESTING.md`](docs/agent/SCRIPTED_TESTING.md) before any test run or test plan; drive a client
  by hand only for what a spec cannot do (investigating a reported failure, a visual judgement, an unexpected screen).
- Before visual, chat-output, multi-instance or camera tests, read
  [`docs/agent/KNOWN_PITFALLS.md`](docs/agent/KNOWN_PITFALLS.md); the Claude skill's
  `references/gui-and-updates.md` covers `Get-CmaUpdates.ps1`, `CmaGuiHelpers.ps1` and `install-mod -Restore`.
