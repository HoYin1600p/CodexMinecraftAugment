# Updates and installation

The repository is the canonical package. The repo skill lives at `.agents/skills/cma-work`; a managed user copy makes it available outside the repository. The skill is never embedded in the mod JAR.

## Local policy

Package preferences are machine-local. The onboarding question is:

> When a verified CMA update is available, should Codex install the matching mod JAR automatically when Minecraft is closed, or ask you each time?

Policies are `automatic` and `ask`. An explicit task-level request to skip updates bypasses remote checking, downloading, skill synchronization, and JAR replacement for that task only.

## Compatibility

Track the repository package, user-installed skill, JAR on disk for each configured instance, and version loaded by each running client separately. A newer skill may operate an older supported JAR, but must use the live schema or installed artifact manifest and avoid newer actions. A newer disk JAR is only active after client restart.

## Update sequence

1. Verify the configured official remote.
2. Read the small remote manifest/feed delta.
3. Refuse checkout mutation when the tree is dirty or cannot fast-forward.
4. Stage and hash-verify files before replacement.
5. Synchronize the managed user skill.
6. If policy is `automatic`, update configured stopped instances; if `ask`, request approval first.
7. Never replace a running client's JAR. Record it as pending.
8. Verify exactly one complete CMA JAR and retain the prior artifact backup.

Use `scripts/package/Set-CmaPackagePreference.ps1`, `Get-CmaPackageStatus.ps1`, `Update-CmaPackage.ps1`, `Install-CmaSkill.ps1`, and `Install-CmaJar.ps1`. The tracked `updates/manifest.json` and `updates/feed.jsonl` are authoritative for package compatibility and new agent-facing knowledge.
