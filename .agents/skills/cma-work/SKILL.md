---
name: cma-work
description: Develop, update, install, diagnose, test, release, or operate Codex Minecraft Augment (CMA) and its authenticated Minecraft control workflow. Use for work in the CMA repository or with a Minecraft client running CMA; do not use for unrelated Minecraft mod development.
metadata:
  skill-version: "1.0.0"
  package-sequence: "1"
---

# CMA work

Use the repository and the running client's live schema as authority. Keep work reconstructable without loading the entire handbook for ordinary tasks.

## Start first

Before inspecting or changing anything except this file and the repository root `AGENTS.md`, run:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent '<agent identity>' `
  -Purpose '<specific task>'
```

This starts or reuses the mandatory evidence session, checks the verified package/update feed once, and records the result. Pass `-SkipUpdateCheck` only when the user explicitly asks to skip the CMA update check for the current task. Never infer a skip.

If startup returns a non-empty `onboardingQuestion`, ask it before any JAR deployment
and save the answer with `scripts/package/Set-CmaPackagePreference.ps1`. Do not choose
an installation policy for the user.

After startup, run every terminal command through `scripts/agent/Invoke-CmaLoggedCommand.ps1`. Record non-command sources, decisions, edits, and tests with `Write-CmaAgentEvent.ps1`. Retain material evidence with `Add-CmaAgentArtifact.ps1`.

## Route the task

- For repository edits, builds, tests, commits, or releases, read [repository-work.md](references/repository-work.md).
- For Minecraft control, diagnostics, observations, plans, or Prism work, read [client-control.md](references/client-control.md).
- For installation, update policy, compatibility, or package synchronization, read [updates-and-installation.md](references/updates-and-installation.md).
- Before Windows control or reporting a CMA limitation, read [windows-control.md](references/windows-control.md).

Do not read every reference by default. Read the full `CMA_AGENT_HANDBOOK.md` only for an exhaustive documentation audit or when a selected reference points to a specific handbook section that the task changes.

## Non-negotiable boundaries

- Do not modify, launch, stop, or update a Prism instance unless the user authorized that instance work.
- Prefer CMA's authenticated semantic actions, native plans, repository scripts, and live action schema over Windows input.
- Treat client actions as server-visible player actions; respect permissions and the multiplayer mutation gate.
- Preserve the conservative Baritone defaults. Destructive behavior must be explicit, narrow, verified, and cleaned up.
- Never expose the bridge token or add arbitrary shell, filesystem, or reflection access to the bridge/action catalog.
- Release owned input, stop navigation, and run declared cleanup on every exit path.
- Install only the complete CMA JAR, never the `-slim` JAR or a second Baritone JAR.
- Never replace a JAR used by a running client. A disk update does not change the version already loaded in memory.
- Do not discard a dirty tree, local commits, user files, or unreviewed evidence.

## Capability and update rule

At the first use in each evidence session, inspect the compact package manifest and new update-feed entries unless the user explicitly skipped the check. Apply verified updates according to local policy. The running bridge schema is authoritative while Minecraft is open; otherwise use the installed JAR hash and package manifest. Use only the intersection of skill knowledge and installed/running CMA capabilities.

Before classifying a Windows-control event as a CMA gap, prove that the latest checked stable CMA still lacks the capability. An older local JAR, skipped update check, or failed deployment is not an upstream CMA gap.

## Finish

Use proportionate verification. Runtime, Java, Gradle, resource, mixin, or packaging changes require `gradlew.bat clean build`; skill/docs/log-only changes require the skill/package validators and focused script tests. Update the handbook only where behavior or operating contracts changed, append the change fingerprint, and state what was not tested in-game.

After the final command, close the evidence session with:

```powershell
.\.agents\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -Summary '<changes, tests, commit/push, JAR, and deployment state>'
```
