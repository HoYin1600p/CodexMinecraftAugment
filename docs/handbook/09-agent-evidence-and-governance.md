# Chapter 9: Agent Evidence, Handoff, and Governance

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [08 Architecture, Build & Troubleshooting](08-architecture-build-and-troubleshooting.md) · Next: [10 Historical Release Addenda](10-historical-release-addenda.md)

## 17. Handoff checklist for a new agent

Before doing work:

1. Read `AGENTS.md` and `.agents/skills/cma-work/SKILL.md`, then run the skill startup.
2. Do not skip its lightweight update/feed check unless the user explicitly asks.
3. Preserve existing work and load only the references routed by the skill.
4. Confirm whether the request includes build, install, commit, push, or client
   control. Do not infer instance deployment.

Before reporting completion:

1. Run the verification tier required by the skill; runtime changes require
   `.\gradlew.bat clean build` (Linux: `./gradlew clean build`).
2. Report tests and anything not tested in-game.
3. If requested, update `libs/` and verify matching SHA-256.
4. Confirm all behavior changes are represented in source and this handbook.
5. Update affected references and append the mandatory fingerprint in
   `docs/agent/CHANGE_FINGERPRINTS.md`.
6. Commit with an accurate message through the logged-command wrapper when requested
   or when maintaining the established restore-point workflow.
7. State explicitly whether any Prism instance was changed.
8. Close the evidence session only after the final command so it is compressed and
   retained under `agent-archives/YYYY-MM-DD/`.

This handbook exists so a future operator does not need the original agent chat to
understand what CMA can do, how to invoke it, what evidence it produces, and where
its safety boundaries are.

## 18. Mandatory agent evidence retention

Every agent or human who inspects, operates, edits, builds, tests, deploys, or
extends CMA or its future external bridge must follow `AGENTS.md`. This is a release
and handoff requirement, not an optional debugging aid.

### 18.1 Retention objective

The retained record must make a session reconstructable without the original chat.
It must answer:

- Who performed the work and when, in local time and UTC?
- What task were they attempting?
- What exact commands ran, from which working directories, with what output and exit
  status?
- What source files, logs, documentation, websites, issues, screenshots, API data,
  user statements, or other information were consulted?
- What findings, assumptions, decisions, and failed approaches affected the result?
- What files or behavior changed and why?
- What builds and tests ran, and what did not run?
- What dumps and artifacts supported the result?
- What commit, push, JAR, or instance deployment resulted?

### 18.2 Required session lifecycle

Start through the repository skill before the first inspection:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent "OpenAI Codex" `
  -Purpose "Implement loopback bridge request protocol"
```

Evidence is scoped to the checkout plus `CMA_SESSION_CONTEXT`, or
`CODEX_THREAD_ID` (then Claude Code's `CLAUDE_CODE_SESSION_ID`) when no explicit
selector exists. Agents sharing a checkout
without a thread identifier must set distinct stable contexts and preserve them
across command processes. See [Evidence Session Contexts](../agent/EVIDENCE_CONCURRENCY.md)
for ownership, concurrency, and explicit legacy-session recovery.

Inspect the current session at any time:

```powershell
.\scripts\agent\Get-CmaAgentSession.ps1
```

Run every ordinary shell command through:

```powershell
.\scripts\agent\Invoke-CmaLoggedCommand.ps1 `
  -Command 'git status --short --branch' `
  -WorkingDirectory "<cma-repo>"
```

Record non-shell evidence and reasoning through:

```powershell
.\scripts\agent\Write-CmaAgentEvent.ps1 `
  -Type source `
  -Message 'Reviewed Forge networking thread-safety documentation.' `
  -Reference 'https://example.invalid/documentation' `
  -Details 'Requests must be handed to the client thread before Minecraft access.'
```

Retain supporting material through:

```powershell
.\scripts\agent\Add-CmaAgentArtifact.ps1 `
  -Path 'C:\path\to\latest.log' `
  -Description 'Client log from bridge disconnect reproduction.'
```

After all commits, pushes, deployment commands, and final status checks:

```powershell
.\.agents\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -GapReview no_gaps `
  -ClientDisposition none `
  -Summary 'Implemented bridge framing, tests passed, commit abc1234, no instance changed.'
```

### 18.3 What counts as a command

All terminal and process execution counts, including read-only commands. Examples:

- `git status`, `git diff`, `git log`, `git show`, commit, push, branch, and tag.
- `rg`, file listing, file reads, hashes, archive listing, and comparisons.
- Gradle builds, tests, Java execution, and formatting.
- Copying or installing JARs.
- Reading Prism logs through PowerShell.
- Starting or stopping Minecraft, helper processes, or the future bridge.
- Network utilities and repository tooling.

The start and close scripts are lifecycle exceptions because they create/remove the
active state; they record their own lifecycle and internal Git commands. Everything
between them uses `Invoke-CmaLoggedCommand.ps1`.

### 18.4 What counts as a finding or source

Record information obtained without a logged shell transcript, including:

- Web searches and pages, with URL and access context.
- GitHub issues, pull requests, commits, release notes, and API responses.
- Connector or MCP results.
- Visual inspection of screenshots, Minecraft, IntelliJ, Prism, or another GUI.
- User-provided facts, test feedback, and reproduction steps.
- Inferences from source code or decompiled code.
- Negative results such as "this class does not touch framebuffer teardown."
- Assumptions accepted because direct verification was unavailable.

Use a separate event when a finding changes the implementation decision. Do not
compress multiple unrelated sources into a vague note.

### 18.5 What must be retained as an artifact

Retain any material actually used to diagnose, compare, approve, or reject a change:

- Minecraft `latest.log`, debug logs, crash reports, JVM fatal error logs.
- CMA diagnostic bundles, observations, and input traces.
- Spark reports or exported profile data when locally available.
- Screenshots and screen recordings used as evidence.
- JAR inventories, hashes, decompiler output, and binary comparisons.
- Shader compiler logs and render captures.
- Test reports and benchmark outputs not already completely present in command logs.
- Handoff notes from another agent.

The artifact copy records SHA-256 and source location. It never moves or deletes the
original.

### 18.6 Archive layout and retention

New active evidence is staged under `<shadow-workspace>/logs/agent-evidence/work/`.
The shadow workspace is external and identity-verified; configure the external base
with `CMA_CODEX_WORKSPACES_ROOT` when the configured default is unavailable. The
default is `%LOCALAPPDATA%\codex-workspaces` on Windows and
`$XDG_DATA_HOME/codex-workspaces` (or `~/.local/share/codex-workspaces`) elsewhere.
Existing repository-local support material is not migrated automatically. Closing produces:

```text
<shadow-workspace>/artifacts/agent-archives/
  2026-07-23/
    2026-07-23T01-34-05.116Z-openai-codex-purpose.zip
  index.jsonl
```

Archives use optimal ZIP compression and are verified by reopening them before
the context's active pointer is removed. The original session directory is retained
privately; it is not deleted after archival. `index.jsonl` records archive path, size,
entry count, outcome, and SHA-256.

Archive closure is fail-fast. Timeline, manifest, ZIP creation, verification, or
index errors leave the active evidence state available for recovery instead of
silently reporting a clean close.

Each ZIP also includes a concise `summary.md`, chronological `timeline.md`, canonical
`events.jsonl`, individual command transcripts, and `manifest.json` with byte size
and SHA-256 for each retained file written before the manifest itself. This makes a
session readable without custom tooling while preserving machine-checkable evidence.

ZIPs and the local index are not committed because they may contain private paths,
logs, mod inventories, and large binary dumps. They remain locally retained beside
the repository. The small `docs/agent/CHANGE_FINGERPRINTS.md` Change Fingerprints table is committed and
points to the corresponding session ID.

CMA's in-instance completed-action history is separately retained under
`<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`. This
external tree must never be staged, committed,
packaged, attached to an issue, or uploaded to GitHub. This applies to the owner's
history and every downstream clone. It has no automatic deletion policy.

No automatic retention limit or deletion is applied. If storage policy is changed,
the deletion must itself be a logged session and a new fingerprint must identify
every removed archive and its last known hash.

### 18.7 Required change documentation

Every change to the mod, bridge/link, diagnostics scripts, build logic, action
schemas, configuration, deployment process, or these instructions requires all of:

1. A `change` event in the active session with files and rationale.
2. Updated behavioral documentation in this handbook where applicable.
3. A new top row in `docs/agent/CHANGE_FINGERPRINTS.md`.
4. A commit run through the logged command wrapper.
5. A closed, verified local evidence ZIP after the final command.

An agent that only researches and makes no source change still closes an archive and
records a `finding` or `handoff` event. It does not add a change fingerprint unless
the repository itself changed.

### 18.8 Failure and recovery

If an agent or process exits before closing, do not delete its
`<shadow-workspace>/logs/agent-evidence/active/<context-key>.json` pointer.
Recover only the intended session with its original context; do not adopt another
agent's active session. Independent contexts may continue normally. A legacy
`active-session.json` requires `CMA_LEGACY_SESSION_ID` set to its exact session ID
and matching checkout ownership. Record a recovery note and use the skill finish
workflow with an honest outcome and gap review. Unset the legacy pin after closing.

If a command accidentally bypasses the wrapper, immediately add a `note` event with
the exact command, working directory, known output/exit status, reason it bypassed
logging, and any resulting files. Repeated bypass is a process failure and must be
reported in the handoff.

If sensitive data is accidentally captured, do not silently edit an archive. Record
the incident, create a redacted replacement, record both hashes, and obtain human
approval before deleting the original.

## 19. Agent skill, package updates, and capability gaps

The canonical workflow skills live side by side on unified `main` under `.agents/skills/`
(Codex) and `.claude/skills/` (Claude Code): `cma-work` is installed into user skill folders,
while repo-scoped `cma-bulk-*` (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`,
`cma-bulk-runner-report`) and `cma-cake-soak` support scripted/soak testing alongside bundled
tools under `tools/` (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`). They are
source, not part of the compiled mod JAR. `updates/manifest.json` binds the repository package,
complete JAR, skill version, tree fingerprint, compatibility policy, and official
remote. `updates/feed.jsonl` is the small append-only list agents inspect to learn
new capabilities or required downloads before work.

On startup the skill checks the feed and learns only entries newer than its recorded
sequence. The user may explicitly skip that check for a task. Verified skill updates
are installed automatically. JAR installation follows the user's local `automatic`
or `ask` preference, refuses running clients, backs up the previous JAR, verifies the
SHA-256, and requires exactly one active complete CMA JAR afterward. If skill and JAR
versions differ, agents use only the intersection of the installed JAR and the live
bridge schema rather than assuming a newly documented action exists.

Every task start and finish lightly synchronizes legacy external `audit.jsonl` files
into the current clone's verified shadow workspace. Package installation registers
each stopped instance so new completed actions write there directly. Existing
history is preserved; an explicitly authorized migration copies and verifies it
before removing repository originals. Divergent files are retained as private imports.

Every encountered CMA workflow limitation first requires a private, verified report
with `scripts/limitations/Report-CmaWorkflowGap.ps1`, even without Windows usage or
stable-release proof. Finish requires an explicit current-session gap review.
When Windows control was actually necessary and used, and the newest checked stable
CMA still cannot complete the operation, the agent also records a sanitized item with
`scripts/limitations/Report-CmaWindowsControlGap.ps1`. The stable unavoidable cases
are listed in `limitations/known-windows-control.md`. Remote contributors prepare a
GitHub issue with `Submit-CmaWindowsControlGap.ps1`; network submission requires
explicit user approval. Full design and operator details are in
`docs/AGENT_SKILL_AND_UPDATES.md`.

## Skill 1.4.5 mandatory limitation filing

Encountered CMA workflow failures, missing capabilities, unverifiable required
results and necessary Windows fallbacks require an immediate private report via
`scripts/limitations/Report-CmaWorkflowGap.ps1`, not merely a chat disclosure.
No stable release, skipped updates, failed fallbacks or successful workarounds
excuse filing. Reports remain in shadow `logs/workflow-gaps/<session>/<id>.json`.
Finish requires `-GapReview no_gaps` or `reported` and verifies current-session
records. Since skill 1.5.5 it also requires `-ClientDisposition` (`none`, `closed`,
`kept-open-owner-request` or `kept-open-owner-playing` with `-ClientNote`) and refuses
while a client of an instance the session used is still running. `lingering-after-shutdown` covers a
client whose own `latest.log` shows the full shutdown (`Stopping!`) while its process stays alive (native
exit handlers such as WaterMedia/libvlc); its `-ClientNote` must name every lingering PID for the owner. Public submissions and latest-stable classification remain separate.
See `docs/AGENT_SKILL_AND_UPDATES.md` for the reporting contract.
