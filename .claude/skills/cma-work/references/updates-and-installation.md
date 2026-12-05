# Updates and installation

The repository on unified `main` is the canonical package. The Codex skill lives at `.agents/skills/cma-work` and the Claude Code skill lives alongside it at `.claude/skills/cma-work` (tracking Codex via `UPSTREAM.json` at the current package sequence). A managed, fingerprint-verified user copy of each `cma-work` skill makes them available outside the repository: `%USERPROFILE%\.agents\skills\cma-work` (Codex; override root `CMA_USER_SKILLS_ROOT`) and `%USERPROFILE%\.claude\skills\cma-work` (Claude Code; override root `CMA_CLAUDE_SKILLS_ROOT`). `updates/manifest.json` (authoritative `packageVersion` and `sequence`, `defaultBranch: "main"`) carries `skill.sha256` for the Codex tree and `claudeSkill.sha256` for the Claude tree. Repo-scoped modular bulk-testing and soak skills (`.claude/skills/cma-bulk-*`, `.claude/skills/cma-cake-soak`, `.agents/skills/cma-bulk-*`, and `.agents/skills/cma-cake-soak`) stay in the repository checkout and are not copied by `Install-CmaSkill.ps1`. Neither skill is embedded in the mod JAR.

Minecraft Control is an optional separate Windows companion, not part of the JAR.
Track its version/protocol independently. A development-only companion entry is
not a remote release; never invent a download URL. Building/installing the mod
does not authorize MCP registration or overwriting Codex configuration.

## Local policy

Package preferences are machine-local. The onboarding question is:

> When a verified CMA update is available, should Codex install the matching mod JAR automatically when Minecraft is closed, or ask you each time?

Policies are `automatic` and `ask`. Managed JAR updates apply only to instances explicitly registered with `Set-CmaPackagePreference.ps1`; external users or agents working directly in a checkout without configured instances or user-copied skills are unaffected. An explicit task-level `-SkipUpdateCheck` request bypasses remote checking, downloading, skill synchronization, and JAR replacement for that task only (while preserving evidence and local audit-history retention). By default the shadow workspace root resolves to `%LOCALAPPDATA%\codex-workspaces` on Windows and `$XDG_DATA_HOME/codex-workspaces` (or `~/.local/share/codex-workspaces`) on Linux/macOS; set `CMA_CODEX_WORKSPACES_ROOT` to override it with any local directory outside any Git repository.

## Compatibility

Track the repository package, user-installed skill, JAR on disk for each configured instance, and version loaded by each running client separately. A newer skill may operate an older supported JAR, but must use the live schema or installed artifact manifest and avoid newer actions. A newer disk JAR is only active after client restart.

## Update sequence

1. Verify the configured official remote.
2. Read the small remote manifest/feed delta.
3. Refuse checkout mutation when the tree is dirty or cannot fast-forward (on unified `main`, the development channel fast-forwards `origin/main` directly and the stable channel fast-forwards the verified release tag; temporary feature/task branches or diverged checkouts are never force-mutated).
4. Stage and hash-verify files before replacement.
5. Synchronize the managed user skills (Codex and Claude Code). Each copy is replaced only when its fingerprint differs from the manifest, after a backup under the shadow workspace `logs/package-backups/`; a locally modified copy is therefore restored to the packaged version, never edited in place.
6. If policy is `automatic`, update configured stopped instances; if `ask`, request approval first.
7. Never replace a running client's JAR. Record it as pending.
8. Register the stopped instance to write completed-action audits directly under
   the verified shadow workspace's `logs/client-runtime/` tree and import its legacy central
   audit without deleting the original.
9. Verify exactly one complete CMA JAR and retain the prior artifact backup.

The JAR is chosen per instance from `updates/manifest.json` `mod.editions` (one hash-verified jar per Minecraft
version and loader: root Forge `1.18.2` plus published editions `1.18.2` Fabric, `1.21.1` Fabric/Forge/NeoForge,
and `26.1.2`/`26.2`/`26.3` Fabric/Forge/NeoForge; editions `1.20.1`, `1.21.8`, and `1.21.9` are built locally
with `cma-edition-build.ps1` and installed with `cma-instance.ps1 install-mod -Jar` until published into
`libs/editions/` and `updates/manifest.json`). `Install-CmaJar.ps1` reads the
instance's `mmc-pack.json`, requires an exact Minecraft version and loader match, and replaces any CMA jar (any
edition, any file name with mod id `cma`) after the usual backup. An instance with no matching build comes back as
`result: skipped` with a `reason` listing the available builds; `Update-CmaPackage.ps1` reports each instance as
`{instance, minecraftVersion, loader, jar, result}` and carries on. A Fabric instance without a fabric-api jar gets
a warning (nothing is downloaded). Maintainers publish the edition jars with
`scripts/package/Publish-CmaEditionJars.ps1 [-Build] [-DryRun]`.

Install the skills manually with `scripts/package/Install-CmaSkill.ps1 -Agent all` (or `codex` / `claude`; the default is `codex`; add `-DryRun` to verify and report without writing). `Get-CmaPackageStatus.ps1` reports `installedSkillCurrent` (Codex) and `installedClaudeSkillCurrent` (Claude Code). Use `scripts/package/Set-CmaPackagePreference.ps1`, `Get-CmaPackageStatus.ps1`, `Update-CmaPackage.ps1`, `Install-CmaSkill.ps1`, and `Install-CmaJar.ps1`. The tracked `updates/manifest.json` and `updates/feed.jsonl` are authoritative for package compatibility and new agent-facing knowledge.

`Install-CmaJar.ps1 -PrepareAutomation` is a separate, explicit opt-in for a
stopped instance. It backs up and sets bridge enablement, auto-arm, and Minecraft
pause-on-lost-focus configuration; it does not fabricate a token. Do not infer
permission for these configuration changes from automatic JAR-update policy or
ordinary installation permission. Preview with `-DryRun`; see
`docs/agent/OPEN_GAPS_BATCH1.md` in the resolved repository.

Stable checks use authenticated GitHub CLI access when available and distinguish
`no_stable_release`, `missing_manifest_asset`, and `unavailable`. None proves that
the local package is latest stable; do not switch channels or publish a release
implicitly. Runtime/history registration verifies the external workspace identity;
install the repository privacy hooks with `scripts/history/Install-CmaPrivacyHooks.ps1`
without replacing unrelated existing hooks. A missing/invalid runtime registration
uses legacy external storage for the next verified history sync, never the checkout.
