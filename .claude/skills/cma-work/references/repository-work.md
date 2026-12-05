# Repository work

Use this reference for source, script, build, documentation, commit, or release work.

## Inspect narrowly

After `Start-CmaWork.ps1`, inspect `git status`, the current commit, and only the files and focused design documents relevant to the request. Preserve unrelated changes. The source tree and reachable Git history are authoritative; the complete JAR in `libs/` must correspond to committed source.

## Change requirements

- Add focused tests for behavior, schema, validation, lifecycle, or safety changes.
- Update `CMA_AGENT_HANDBOOK.md` and focused docs only where their contracts changed.
- Add a newest-first entry to `docs/agent/CHANGE_FINGERPRINTS.md` for mod, bridge, script, build, configuration, skill, package, or operating-procedure changes.
- Record every direct edit as a CMA evidence `change` event.
- Do not infer permission to install, launch, commit, push, publish, or alter repository visibility.

## Verification tiers

- Java, Gradle, resources, mixins, packaging, action behavior, or runtime scripts: run `gradlew.bat clean build` plus focused tests.
- PowerShell-only operational changes: run their focused PowerShell tests and package validation; run the full Gradle build when Java repository-policy tests or packaged resources are affected.
- Skill, documentation, manifest, feed, or limitation-record-only changes: run skill validation, package validation, JSON parsing, and focused script tests. A Minecraft build is unnecessary unless a runtime or packaging input changed.

For a release, preserve the complete non-slim artifact, verify SHA-256, run the current public-identity procedure, and use the repository release workflow. Never push or publish without user authorization.

## Unified `main` and concurrent worktrees

Both `.claude/skills/*` and `.agents/skills/*` live together on `main`. The former permanent `claude` branch, dedicated `CodexMinecraftAugment-claude` worktree, and `branch_sync.py` cross-branch ceremony are retired.

- When a single agent edits the repository, work on `main` (or a task branch when preferred).
- When two or more agents edit concurrently, isolate each task in a short-lived feature/task branch and temporary Git worktree (for example `git worktree add ../<task-worktree> -b <task-branch> main`), land changes back onto `main` through normal Git review/merge with user authorization, and remove the temporary worktree afterward.
- Keep all Claude-created support material, logs, transcripts, scratch files, reports, and captures in the verified external shadow workspace (`CMA_CODEX_WORKSPACES_ROOT` overrides the root on machines outside the default layout), never in Git (`.claude/skills/cma-work` and `.claude/skills/cma-bulk-*` are the only tracked Claude paths). Evidence sessions isolate automatically per checkout and conversation context (`CLAUDE_CODE_SESSION_ID`, explicit `CMA_SESSION_CONTEXT`, or checkout hash; see `docs/agent/EVIDENCE_CONCURRENCY.md`).

## Useful source documents

- Architecture: `docs/ARCHITECTURE.md`
- Bridge/API: `docs/BRIDGE.md`
- Plans: `docs/ORCHESTRATION.md`
- Runtime control: `docs/AGENT_LIGHTWEIGHT_CONTROL.md`
- Prism: `docs/PRISM_CONTROL.md`
- Editions: `docs/agent/EDITIONS.md`
- Evidence concurrency: `docs/agent/EVIDENCE_CONCURRENCY.md`
- External-agent quickstart: `docs/agent/AGENT_QUICKSTART.md`
- Full operator reference: `CMA_AGENT_HANDBOOK.md`

## Multi-edition validation and Claude skill binding

Source changes under `src/main/java` or `editions/` also require `scripts/cma-edition-validate.ps1` and a review of `scripts/cma-edition-parity.ps1 -CommitRange '<base>..<head>'`. Avoid running two heavy Gradle builds concurrently; use throttled worker counts when a game client is running. Run PowerShell fixture tests with `pwsh -NoProfile -NonInteractive -File` (skip Windows-only or live companion fixtures when not applicable).

Track shared upstream skill contract changes through `.claude/skills/cma-work/UPSTREAM.json` (currently pinned at package sequence 28). After editing `.claude/skills/cma-work`, rebind `claudeSkill` in `updates/manifest.json` (`scripts/package/Set-CmaClaudeSkillBinding.ps1` or `scripts/agent/cma rebind-skill`), update the package sequence and `updates/feed.jsonl` when publishing a package update, retain the untouched Codex `skill` binding and packaged mod artifacts, validate with `scripts/package/Test-CmaPackage.ps1`, and refresh the managed copy with `scripts/package/Install-CmaSkill.ps1 -Agent claude` (or `-Agent all` when updating both adapters). Modular `.claude/skills/cma-bulk-*` skills are repo-scoped and do not require `Install-CmaSkill.ps1`. A skill-only package does not certify that older distributed JARs include all current source commits; publishing rebuilt JARs (`scripts/package/Publish-CmaEditionJars.ps1`) is separate work.
