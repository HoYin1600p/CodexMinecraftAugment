---
name: cma-work
description: Develop or release CMA itself, install or update it, launch or ready a CMA client, or use CMA for in-game control, observation, diagnostics, and benchmarking. Do not invoke merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR or source inspection.
metadata:
  skill-version: "1.5.6"
  package-sequence: "17"
---

# CMA work

Use the repository and the running client's live schema as authority. Keep work reconstructable without loading the entire handbook for ordinary tasks.

## Scope gate

Invoke this skill only when at least one of these is the requested task:

- change, test, package, install, update, release, or diagnose CMA itself;
- launch, stop, ready, or inspect a Minecraft client through CMA's operating workflow;
- use CMA to control or observe the game, run a benchmark, or perform a requested in-game task.

CMA being installed in an instance is incidental, not a trigger. Vault Hunters work is not automatically CMA work. Ordinary development in another mod—including mixin merging, particles, textures, models, source or JAR inspection, build fixes, and offline data analysis—does not use this skill unless the user also asks to launch or control the client through CMA. Do not start an evidence session, update check, local-history sync, or CMA reference load for an out-of-scope task. If CMA becomes necessary later, invoke the skill at that point.

## Start first

Evidence is scoped to the checkout and agent context. Codex uses `CODEX_THREAD_ID`
automatically. Other agents sharing one checkout must set a unique, stable
`CMA_SESSION_CONTEXT` for the task and pass it to every command process. Do not use
another agent's selector. For legacy-session recovery or concurrency details, read
[`docs/agent/EVIDENCE_CONCURRENCY.md`](../../../docs/agent/EVIDENCE_CONCURRENCY.md)
in the resolved repository; an installed skill copy must use that repository path.

Before inspecting or changing anything except this file and the repository root `AGENTS.md`, run:

```powershell
.\.agents\skills\cma-work\scripts\Start-CmaWork.ps1 `
  -Agent '<agent identity>' `
  -Purpose '<specific task>'
```

This starts or reuses the mandatory evidence session, checks the verified package/update feed once, synchronizes legacy CMA action audits into this clone's shadow workspace, and records the result. Pass `-SkipUpdateCheck` only when the user explicitly asks to skip the CMA update check for the current task. Never infer a skip; skipping the update check does not skip private-history retention.

If startup returns a non-empty `onboardingQuestion`, ask it before any JAR deployment
and save the answer with `scripts/package/Set-CmaPackagePreference.ps1`. Do not choose
an installation policy for the user.

After startup, run every terminal command through `scripts/agent/Invoke-CmaLoggedCommand.ps1`. Record non-command sources, decisions, edits, and tests with `Write-CmaAgentEvent.ps1`. Retain material evidence with `Add-CmaAgentArtifact.ps1`.

All generated CMA support/runtime data uses the verified external Codex shadow
workspace, including action audits, screenshots, benchmarks, agent evidence and
archives. Nothing private is retained inside the source repository.

## Route the task

- For repository edits, builds, tests, commits, or releases, read [repository-work.md](references/repository-work.md).
- For Minecraft control, diagnostics, observations, plans, or Prism work, read [client-control.md](references/client-control.md).
- Only when normal CMA cannot perform or verify the required operation, read [minecraft-control.md](references/minecraft-control.md) before using the fallback companion tools.
- For installation, update policy, compatibility, or package synchronization, read [updates-and-installation.md](references/updates-and-installation.md).
- On any encountered CMA workflow gap, failed capability, missing verification, or Windows fallback, read [windows-control.md](references/windows-control.md).

Do not read every reference by default. Read the full `CMA_AGENT_HANDBOOK.md` only for an exhaustive documentation audit or when a selected reference points to a specific handbook section that the task changes.

## Non-negotiable boundaries

- Do not modify, launch, stop, or update a Prism instance unless the user authorized that instance work.
- Use normal CMA first: authenticated semantic actions, native plans, repository/Prism scripts and live schemas. Minecraft Control is a gap-filling fallback, not an alternative default or convenience wrapper. File the demonstrated normal-CMA gap before using it when safe; record successful workarounds too. Only consider scoped Windows control when neither normal CMA nor the compatible companion can do the job. Return to normal CMA after verified companion cleanup.
- Treat client actions as server-visible player actions; respect permissions and the multiplayer mutation gate.
- Preserve the conservative Baritone defaults. Destructive behavior must be explicit, narrow, verified, and cleaned up.
- Never expose the bridge token or add arbitrary shell, filesystem, or reflection access to the bridge/action catalog.
- Release owned input, stop navigation, and run declared cleanup on every exit path.
- Close every Minecraft client this task launched or used when the work with it ends, before the handoff and before stopping for any reason (done, blocked, waiting on the owner). Use standalone `client.quit`, then verify the exact game process exited; retry once, then report a client that will not close instead of force-killing it. Keep a client open only when the owner asked for that or is playing on it, and say so in the handoff.
- Install only the complete CMA JAR, never the `-slim` JAR or a second Baritone JAR.
- Never replace a JAR used by a running client. A disk update does not change the version already loaded in memory.
- Keep CMA audits and runtime artifacts under `<shadow-workspace>/logs/client-runtime/`. Never stage, commit, package, publish, or submit private history or evidence.
- Do not discard a dirty tree, local commits, user files, or unreviewed evidence.

## Capability and update rule

At the first use in each evidence session, inspect the compact package manifest and new update-feed entries unless the user explicitly skipped the check. Apply verified updates according to local policy. The running bridge schema is authoritative while Minecraft is open; otherwise use the installed JAR hash and package manifest. Use only the intersection of skill knowledge and installed/running CMA capabilities.

Before classifying a Windows-control event as a confirmed upstream gap, prove that the latest checked stable CMA still lacks the capability. This classification gate never blocks the mandatory private report below.

## Mandatory gap reporting

If a CMA task encounters an unavailable/broken capability, workflow blockage,
unverifiable required result, or necessary Windows fallback, file a private report
with `scripts/limitations/Report-CmaWorkflowGap.ps1` as soon as identified, after
urgent input cleanup if needed. Do not wait for the user to ask. Telling the user,
writing only an evidence note, or finding a workaround does not count as filing.
Report even if Windows control was not used, failed, or was a known exemption;
even if the issue is fixed during the task; and even if updates were skipped,
unavailable, deferred, or no stable release exists. Record that uncertainty honestly.
Do not manufacture gaps for hypothetical features, unrelated mod bugs, or corrected
agent typos. Link repeat findings to an existing report rather than re-investigating.

Verify the reporter returns `filed=true` and retain its ID/path for the final handoff.
All reports stay in the CMA shadow workspace, never Git. Public issue submission
still needs explicit approval. If filing fails, disclose the reporting blocker;
do not claim a report was filed or a gap-bearing task is fully complete.

## Finish

Use proportionate verification. Runtime, Java, Gradle, resource, mixin, or packaging changes require `gradlew.bat clean build`; skill/docs/log-only changes require the skill/package validators and focused script tests. Update the handbook only where behavior or operating contracts changed, append the change fingerprint, and state what was not tested in-game.

Before finishing, review encountered gaps. `-GapReview no_gaps` explicitly attests
that none occurred; use `-GapReview reported` when they did. The finish script
rejects missing review, missing current-session reports, contradictory no-gap
claims, and malformed reports. Do not bypass it with the lower-level close script.
Finish also requires `-ClientDisposition`: `none` (no client used), `closed` (every client
used was quit and its process exited), or `kept-open-owner-request` / `kept-open-owner-playing`
with `-ClientNote` naming the instance and the owner's instruction. It refuses to finish while a
game process still runs for any Prism instance this session's commands named, unless kept open
at the owner's request. A client left idle for hours is a defect, not a convenience.
It then performs one last lightweight audit-history sync and closes the session:

```powershell
.\.agents\skills\cma-work\scripts\Finish-CmaWork.ps1 `
  -Outcome complete `
  -GapReview no_gaps `
  -ClientDisposition closed `
  -Summary '<changes, tests, commit/push, JAR, deployment and client state>'
```
