# CMA agent skill, updates, and capability gaps

## Package layout

The Git repository is the single canonical package:

- `.agents/skills/cma-work/` contains the Codex skill and compact task references.
- `updates/manifest.json` binds package, mod, JAR, skill, compatibility, and remote.
- `updates/feed.jsonl` is an append-only machine-readable change feed.
- `scripts/package/` validates, configures, checks, installs, and updates the package.
- `limitations/` stores sanitized capability-gap records and known exemptions.

The skill is never compiled into the Minecraft JAR. A repository checkout can be
used directly, while `Install-CmaSkill.ps1` copies a verified skill into the user's
Codex skill directory for discovery outside the checkout.

## Startup and update policy

`Start-CmaWork.ps1` starts or reuses the CMA evidence session, performs the update
workflow, reports new feed entries, and obtains repository status. It is the normal
entry point for every CMA task. `-SkipUpdateCheck` is valid only when the user
explicitly requests it.

The local preference file chooses `automatic` or `ask` for JAR installation and a
`stable` or `development` update channel. The updater accepts only the official CMA
remote from the manifest, fast-forward updates, matching skill tree fingerprints,
and the expected complete-JAR SHA-256. Skill replacement is automatic after these
checks. JAR replacement honors the preference, refuses a running client, makes a
backup, verifies the installed hash, and verifies that only one active non-slim CMA
JAR remains.

An agent must not infer capabilities from skill text alone. Before client control,
it queries the installed client and uses the intersection of the live action schema,
the installed JAR, and the skill instructions. A deferred JAR update therefore
cannot cause an agent to call an action that the client does not expose.

## Publishing an update

For each package update:

1. Change the implementation, skill, or both.
2. Add one concise feed item describing what agents must learn or download.
3. Increment `updates/manifest.json.sequence` and the affected component versions.
4. Recompute the skill tree fingerprint and complete-JAR SHA-256.
5. Run `Test-CmaPackage.ps1`, the skill validator, focused PowerShell tests, and the
   verification tier required by the changed runtime files.
6. Publish the same commit and manifest with the release artifacts.

The stable channel reads the latest GitHub release manifest. The development channel
reads the tracked manifest from the official remote branch. Update publication must
also satisfy the repository's public-identity checks.

## Windows-control gaps

Windows control is a fallback, not a parallel CMA implementation. Before recording a
gap, the agent checks live CMA capabilities and the newest stable package and records
the safe routes it attempted. The local reporter rejects obvious credentials and
private absolute paths, then appends a structured JSONL item.

Known unavoidable interactive operations live in
`limitations/known-windows-control.md`. New records remain `unreviewed` until a
maintainer implements a CMA route or documents a permanent exemption. Preparing a
GitHub issue is local; submitting it requires explicit user approval and an
authenticated GitHub CLI session.
