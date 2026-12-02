# CMA agent skill, updates, and capability gaps

## Package layout

The Git repository is the single canonical package:

- `.agents/skills/cma-work/` contains the Codex skill and compact task references.
- `.claude/skills/cma-work/` contains the Claude Code edition of that skill (see its
  `UPSTREAM.json` for how it tracks the Codex skill).
- `updates/manifest.json` binds package, mod, JAR, skill (`skill`, Codex), Claude skill
  (`claudeSkill`), compatibility, and remote.
- `updates/feed.jsonl` is an append-only machine-readable change feed.
- `scripts/package/` validates, configures, checks, installs, and updates the package.
- `limitations/` stores sanitized capability-gap records and known exemptions.
- `<shadow-workspace>/logs/workflow-gaps/<session>/<id>.json` stores mandatory
  private reports of encountered CMA workflow/capability/verification failures.
- `<shadow-workspace>/logs/client-runtime/` retains private per-instance action
  audits, observations, screenshots, diagnostics and benchmarks outside the source
  repository. It is never part of Git, packages or GitHub publication.

The skill is never compiled into the Minecraft JAR. A repository checkout can be
used directly, while `Install-CmaSkill.ps1` copies each verified skill into the user's
skill directory for discovery outside the checkout: the Codex skill to
`%USERPROFILE%\.agents\skills\cma-work` (root override `CMA_USER_SKILLS_ROOT`) and the
Claude Code skill to `%USERPROFILE%\.claude\skills\cma-work` (root override
`CMA_CLAUDE_SKILLS_ROOT`). `Install-CmaSkill.ps1 -Agent codex|claude|all` chooses the
target (default `codex`, the historical behaviour; `-DryRun` verifies and reports
without writing; `-DestinationRoot` is the Codex root and `-ClaudeDestinationRoot` the
Claude root). Both copies use the same safety conventions: the source tree must match
its manifest fingerprint, the copy is staged and re-verified, an existing copy is backed
up under the shadow workspace `logs/package-backups/` before replacement (a modified user
copy is restored, not preserved), and an identical copy is a verified no-op. There is no
separate marker file; the manifest fingerprint is the managed-copy check.

## Startup and update policy

`Start-CmaWork.ps1` starts or reuses the CMA evidence session, performs the update
workflow, reports new feed entries, synchronizes legacy action audits into the
clone's shadow-workspace private history, and obtains repository status. `Finish-CmaWork.ps1` performs
one final lightweight sync before archiving agent evidence. These are the normal
entry and exit points for every CMA task. `-SkipUpdateCheck` is valid only when the
user explicitly requests it and never disables private-history retention.

The local preference file chooses `automatic` or `ask` for JAR installation and a
`stable` or `development` update channel. The updater accepts only the official CMA
remote from the manifest, fast-forward updates, matching skill tree fingerprints,
and the expected complete-JAR SHA-256. Skill replacement is automatic after these
checks. `Update-CmaPackage.ps1` defaults to both copies; Codex's `Start-CmaWork` passes
`-SkillAgent codex`, while a general update with `-SkillAgent all` refreshes both. A changed
`skill.sha256` or `claudeSkill.sha256` refreshes
the matching copy, and a first run creates a missing Claude copy. `-SkillAgent` restricts
this. `Get-CmaPackageStatus.ps1` reports both (`installedSkillCurrent`,
`installedClaudeSkillCurrent`). JAR replacement honors the preference, refuses a running client, makes a
backup, verifies the installed hash, and verifies that only one active non-slim CMA
JAR remains. The installer then registers the stopped instance with the current
checkout and imports its existing central audit. The history pointer is local to
that Minecraft instance; moving a checkout requires another verified install/update
to refresh it.

An agent must not infer capabilities from skill text alone. Before client control,
it queries the installed client and uses the intersection of the live action schema,
the installed JAR, and the skill instructions. A deferred JAR update therefore
cannot cause an agent to call an action that the client does not expose.

## Publishing an update

For each package update:

1. Change the implementation, skill, or both.
2. Add one concise feed item describing what agents must learn or download.
3. Increment `updates/manifest.json.sequence` and the affected component versions.
4. Recompute the skill tree fingerprints (`skill.sha256` and `claudeSkill.sha256`) and the
   complete-JAR SHA-256.
5. Run `Test-CmaPackage.ps1`, the skill validator, focused PowerShell tests, and the
   verification tier required by the changed runtime files.
6. Publish the same commit and manifest with the release artifacts.

The stable channel reads the latest GitHub release manifest. The development channel
reads the tracked manifest from the official remote branch. Update publication must
also satisfy the repository's public-identity checks.

## Mandatory private workflow reports

Agents must file encountered CMA limitations without waiting for user prompting,
including missing verification, failed Windows fallbacks, known exemptions and
issues worked around or fixed during the task. A chat explanation or evidence note
alone does not count. Use `scripts/limitations/Report-CmaWorkflowGap.ps1`; record
expected/actual behavior, attempted routes, observed CMA version, update status,
fallback outcome and evidence references. It creates and verifies a private JSON
record bound to the current evidence session. Link repeats with `RelatedReportId`.
No stable release, a skipped/failed check, or an old JAR does not prevent filing.
Such reports do not assert confirmed upstream coverage and never go into Git.

`Finish-CmaWork.ps1` requires `-GapReview no_gaps` or `reported` before it will
archive the session. It verifies current-session reports, rejects contradictory
declarations and fails closed on malformed records. Agents must disclose filing
failures and supply report IDs/paths in their final handoff. This enforces an
explicit review and report existence, not automatic discovery of unreported facts.

Finish also requires `-ClientDisposition`. Agents close every Minecraft client they
launched or used with `client.quit` and verify the process exited before finishing.
`scripts/agent/CmaClientDisposition.Common.ps1` collects the Prism instances named in
the session's logged commands and refuses `none`/`closed` while a game process for one of
them still runs. `kept-open-owner-request` and `kept-open-owner-playing` need a
`-ClientNote` and are recorded in the session evidence. `lingering-after-shutdown` is accepted only
when every still-running client logged `Stopping!` in its own `latest.log` and the `-ClientNote` names
each of their PIDs; ending such a process stays the owner's call.
Do not bypass the review using the lower-level evidence-archive script.

## Sanitized Windows-control gaps

Windows control is a fallback, not a parallel CMA implementation. After private filing,
before classifying a confirmed upstream gap, the agent checks live CMA capabilities and the newest stable package and records
the safe routes it attempted. The local reporter rejects obvious credentials and
private absolute paths, then appends a structured JSONL item.

Known unavoidable interactive operations live in
`limitations/known-windows-control.md`. New records remain `unreviewed` until a
maintainer implements a CMA route or documents a permanent exemption. Preparing a
GitHub issue is local; submitting it requires explicit user approval and an
authenticated GitHub CLI session.

## Audit hardening (0.17.2-dev)

Stable metadata uses authenticated `gh api` when available, with anonymous public
fallback. `no_stable_release`, `missing_manifest_asset`, and `unavailable` are
distinct from `current`. Applying an update fetches the exact checked tag and
verifies its sequence/JAR hash against the checked release manifest; it does not
silently select a newer release between check and apply. A stable publication must
include the asset named by `releaseManifestAsset` (`cma-package-manifest.json`)
from the same commit as the complete JAR. A private prerelease alone does not supply
the stable channel. No automatic channel switching or release publication occurs.

Install local privacy hooks with `scripts/history/Install-CmaPrivacyHooks.ps1`.
They reject private history/support paths before commits and pushes (including
reachable history); existing unrelated hook configurations are not overwritten.
CI repeats the check as defense in depth. Git hooks are locally bypassable: these
safeguards cannot stop someone deliberately overriding Git and uploading data.

Runtime/history registration verifies the external shadow workspace identity marker,
absence of tracked private paths, and safe external paths. Minecraft validates the
registered marker without spawning Git. An absent/invalid registration falls back
to legacy external runtime storage; normal skill sync retains those audits in the
verified shadow workspace later. Repository-local history is no longer supported.

Gap drafts are bounded, structurally checked and sanitized again immediately before
submission. Private evidence references are rejected. User approval remains required;
review the generated public draft rather than attaching private audit/evidence logs.

New agent/operational support output defaults to the verified external shadow
workspace, with `CMA_CODEX_WORKSPACES_ROOT` available for other machines. Linux
defaults to `$XDG_DATA_HOME/codex-workspaces` (or `~/.local/share/codex-workspaces`). Explicit
migration uses `scripts/history/Move-CmaSupportToShadow.ps1 -Apply`: copy, verify
SHA-256 and file metadata, then remove exact unchanged originals. It never runs
implicitly at task startup. The earlier repository-local history exception is
superseded. The installing clone's shadow `logs/client-runtime/instances/<hash>/`
contains all CMA runtime outputs; Minecraft config/token pointers remain in the
instance because they are required inputs. Older JARs require a separately authorized
update before they understand the new runtime pointer.

## Codex workflow adapter

The Codex skill includes the GUI helpers, script parameter reference and update-feed reader alongside
its own execution/session guidance. Its feed acknowledgement is `logs/codex-feed-seen.txt` in the shadow
workspace; it does not consume another adapter's acknowledgements. When the shared installer remembers
a worktree, the installed Codex helpers resolve that saved path to the main checkout. Explicit roots stay
explicit. Native terminal calls that yield must be resumed using their returned session ID until exit.
All test lists use the shared mc-check specification format in `docs/agent/SCRIPTED_TESTING.md`.

`Add-CmaChangeFingerprint.ps1` defaults to the public contributor label `HoY`, refuses tool attribution
in that label, and keeps the actual session identifier in its private output. The tracked table contains
only a generic private-verification reference; its default commit cell does not expose branch names.
