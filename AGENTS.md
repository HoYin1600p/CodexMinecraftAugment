# CMA Agent Entry Point

For a map of every agent document (what CMA supports today, which reference fits which task, action areas,
tooling and safety boundaries) read [`docs/agent/README.md`](docs/agent/README.md).
External or third-party agents (Cursor, Windsurf, Copilot, Gemini, Antigravity, etc.) should start with
[`docs/agent/AGENT_QUICKSTART.md`](docs/agent/AGENT_QUICKSTART.md).

CMA uses a single unified `main` branch for all agents (Codex, Claude Code, and others). Work directly on
`main` in the canonical checkout, or create a short-lived task branch/worktree when two agents edit
concurrently and merge back into `main` when done.

Use the repository-owned skill at [`.agents/skills/cma-work/SKILL.md`](.agents/skills/cma-work/SKILL.md)
for every CMA development, testing, client-control, release, update, or limitation-reporting task.
Codex discovers it automatically from this repository; invoke `$cma-work` explicitly if needed.

Before other repository inspection, run the skill startup command:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent "<agent identity>" `
  -Purpose "<specific task>"
```

Only pass `-SkipUpdateCheck` when the user explicitly asks to skip the update check.
The startup performs the lightweight combined skill/mod feed check, starts or reuses the
mandatory evidence session, and reports any onboarding choice that still needs the user.

While a session is active, route every shell command through
`scripts/agent/Invoke-CmaLoggedCommand.ps1`. Record non-shell sources, findings, edits,
tests, and handoffs with `scripts/agent/Write-CmaAgentEvent.ps1`; retain used artifacts
with `scripts/agent/Add-CmaAgentArtifact.ps1`. Finish with the skill's
`scripts/Finish-CmaWork.ps1` after the last command, with explicit
`-GapReview no_gaps` or `-GapReview reported`, and `-ClientDisposition` after closing every Minecraft client
the task launched or used (`client.quit`, process verified gone; use `lingering-after-shutdown` with
`-ClientNote` naming each lingering PID only when `latest.log` proves full shutdown via `Stopping!` and the
owner was told; keep a client open only at the owner's request). File encountered CMA workflow limitations immediately using
`scripts/limitations/Report-CmaWorkflowGap.ps1`; chat-only disclosure is insufficient.
Private reporting never waits for a stable release or Windows-control usage.

In-game tests run as scripted `mc-check` specs first (bundled at `tools/mc-check/Invoke-McCheck.ps1`, about 1-2 s per
action), never as an agent playing a test list one action per model turn (15-30 s per action). Read
[`docs/agent/SCRIPTED_TESTING.md`](docs/agent/SCRIPTED_TESTING.md) and the modular skills under `.agents/skills/`
(`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`, and `cma-cake-soak`) plus
bundled utilities under `tools/` (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`) before any test
run or test plan; drive a client by hand only for what a spec cannot do (investigating a reported failure, a visual
judgement, an unexpected screen). Before visual, chat-output, multi-instance or camera tests, read
[`docs/agent/KNOWN_PITFALLS.md`](docs/agent/KNOWN_PITFALLS.md); the skill's
[`.agents/skills/cma-work/references/gui-and-updates.md`](.agents/skills/cma-work/references/gui-and-updates.md)
covers `Get-CmaUpdates.ps1`, `CmaGuiHelpers.ps1` and `install-mod -Restore`.

The source tree and Git history are authoritative. Never deploy a JAR without matching
source, never install the `-slim` JAR, never modify a Prism instance unless requested,
and never weaken CMA's non-destructive or loopback/authentication safety boundaries.
Use proportional verification from the skill; runtime changes still require the full build.

Permanent historical change fingerprints are in
[`docs/agent/CHANGE_FINGERPRINTS.md`](docs/agent/CHANGE_FINGERPRINTS.md). Add a new top row
for each repository change. The exhaustive handbook is reference material; read only the
sections routed by the skill unless the task is an audit of the full operating contract.
