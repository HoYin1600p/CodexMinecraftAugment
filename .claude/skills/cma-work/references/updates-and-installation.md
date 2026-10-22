# Updates and installation

The repository is the canonical package. The Codex skill lives at `.agents/skills/cma-work` and the Claude Code skill at `.claude/skills/cma-work`; a managed, fingerprint-verified user copy of each makes them available outside the repository: `%USERPROFILE%\.agents\skills\cma-work` (Codex; override root `CMA_USER_SKILLS_ROOT`) and `%USERPROFILE%\.claude\skills\cma-work` (Claude Code; override root `CMA_CLAUDE_SKILLS_ROOT`). `updates/manifest.json` carries `skill.sha256` for the Codex tree and `claudeSkill.sha256` for the Claude tree. Neither skill is embedded in the mod JAR.

Minecraft Control is an optional separate Windows companion, not part of the JAR.
Track its version/protocol independently. A development-only companion entry is
not a remote release; never invent a download URL. Building/installing the mod
does not authorize MCP registration or overwriting Codex configuration.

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
5. Synchronize the managed user skills (Codex and Claude Code). Each copy is replaced only when its fingerprint differs from the manifest, after a backup under the shadow workspace `logs/package-backups/`; a locally modified copy is therefore restored to the packaged version, never edited in place.
6. If policy is `automatic`, update configured stopped instances; if `ask`, request approval first.
7. Never replace a running client's JAR. Record it as pending.
8. Register the stopped instance to write completed-action audits directly under
   the verified shadow workspace's `logs/client-runtime/` tree and import its legacy central
   audit without deleting the original.
9. Verify exactly one complete CMA JAR and retain the prior artifact backup.

The JAR is chosen per instance from `updates/manifest.json` `mod.editions` (one hash-verified jar per Minecraft
version and loader: Forge 1.18.2 plus the Fabric, Forge and NeoForge editions). `Install-CmaJar.ps1` reads the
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
