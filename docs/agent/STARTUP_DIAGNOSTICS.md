# Startup Diagnostics Contract

`scripts/cma-startup-diagnostics.ps1` explains why a selected instance's CMA bridge has not become ready.
`scripts/cma-fast-session.ps1` calls it while waiting for the bridge after it launches an instance, and on
any failure during that wait. It is read-only: it never accepts, dismisses, focuses, clicks or closes a
window, never stops, signals or relaunches a process, and never writes configuration, tokens or game files.
Diagnosing an updater is not permission to approve it.

```powershell
pwsh -NoProfile -File scripts/cma-startup-diagnostics.ps1 `
  -GameRoot '<instance>\.minecraft' -InstancePath '<instance>' `
  -AttemptStartedUtc '2026-09-27T14:00:00Z'
```

`-AttemptStartedUtc` is the moment a launch submitted by the caller began. Evidence older than it is never
attributed to the attempt. Without it (for example an instance that was already running) crash reports and
`latest.log` are reported as `not_assessed_no_launch_attempt` and only updater and bridge-setup checks run.
`-LogBaseline` takes the object printed by `-CaptureLogBaseline` just before the launch. `-InstancePath` is
optional; without it only the game root proves ownership.

## Result

JSON (or an ordered dictionary with `-Format Object`) with `schemaVersion`, `readOnly`, an empty
`mutationsPerformed`, and:

| Field | Meaning |
| --- | --- |
| `state` | `prelaunch_updater_active`, `crashed`, `exited_during_startup`, `fatal_log_evidence`, `bridge_disabled`, `bridge_setup_missing`, `bridge_token_unavailable`, `uncertain_log_evidence`, `prelaunch_updater_running` or `unknown`, in that priority. |
| `stopWaiting` | True only for `prelaunch_updater_active`, `crashed` and `exited_during_startup`. The fast session then stops waiting. |
| `needsUserAttention` | True for `prelaunch_updater_active` and `bridge_disabled`. |
| `reason`, `source`, `nextStep` | Concise, redacted cause, the relative evidence source, and a safe next step. |
| `updater`, `crash`, `log`, `bridgeSetup` | The per-source evidence below. |

`unknown` means no decisive evidence was found; it is never replaced by a guess.

## Prelaunch updater (unsup)

A process is an unsup candidate when its command line names an `unsup*.jar` or `com.unascribed.sup`. It
belongs to the instance only when:

- its own command line names the game root or instance path at a path boundary
  (`Test-CmaCommandLineUsesPath`, so `Pack` never matches `Pack 2` or `Pack2`), or
- a `java`/`javaw` ancestor within `-ParentChainDepth` (default 4) names that path, and every link's parent
  was created no later than its child, so a reused process id cannot attach an unrelated process.

Unproved candidates are only counted (`unattributedUnsupProcessCount`) and leave `updater.state` as
`unknown`. Each owned process reports `windowEvidence`. A separate owned unsup process with a visible window
(`separate_unsup_process_window`) is `prelaunch_updater_active`. A game JVM that loaded the unsup agent blocks
only when its title contains the word `unsup` (`unsup_title`); Forge early-loading, branded or other titles
are `game_window_title_uncertain` and never stop the wait. A windowless owned updater is
`prelaunch_updater_running` and waiting continues. `updatePromptConfirmed` is always false: a window
titled `unsup` does not prove an update prompt. Output never includes command lines; window titles are
redacted and truncated.

When the state is `prelaunch_updater_active` on Windows, the report also carries `prelaunchUpdater`: a strictly
read-only UI Automation view of the blocking window (`cma-updater-window.ps1`: it enumerates elements and reads
their name, enabled state and control type; it never invokes a pattern, sets focus, sends input or closes anything).
Fields: `windowTitle`, `text` (visible text, redacted, at most about 1000 characters), `buttons` (`name`, `enabled`),
`hasProgressBar`, `classification` (`update_prompt`, `progress` or `unknown`), `readable`, `error`. A Swing or
AWT window may expose little to UI Automation; the view then says `unknown` and the reason keeps saying the prompt
is not confirmed. Off Windows, or when UI Automation fails or times out, `readable` is false and nothing else
changes. The decision to accept or decline the update stays with the user; there is no automatic policy.

`cma-fast-session.ps1`, `cma-native-plan.ps1`, `cma-cli.ps1` and `cma-agent.ps1` run this probe once when the
bridge is unreachable and, on `prelaunch_updater_active`, fail with that reason instead of a DNS or
stale-registry error.

## Crash and log evidence

- `crash-reports/crash-*.txt`: at most 50 entries are listed by timestamp. Only reports written at or after
  the attempt start (at most three) are read, first 16 KiB each, for `Description:` and the following
  exception line. The newest older report is labelled `prior_attempt_not_this_attempt` and never read.
  An unreadable fresh report still yields `crashed` with the cause stated as unknown.
- `logs/latest.log`: skipped if last written before the attempt start; otherwise at most the last 64 KiB is
  read. A recent modification time does not date older lines, so each matching line is attributed:
  - with a launch baseline (`attribution = launch_baseline`: length plus SHA-256 of the first 512 bytes),
    only bytes after the recorded length are read; if the head changed the file was replaced and all of it
    is current;
  - otherwise (`line_timestamps`) a line takes the date of the nearest preceding Forge
    `[ddMMMyyyy HH:mm:ss.SSS]` stamp: older lines only increase `priorMatchCount`, and lines with no dated
    predecessor (for example vanilla `[HH:mm:ss]`) are `uncertain`.
  A current `#@!@# Game crashed!` or `Crash report saved to` line yields `crashed`; current FATAL,
  mod-loading or main-thread exception lines yield `fatal_log_evidence` without stopping the wait. Only
  uncertain matches give `uncertain_attribution` (overall `uncertain_log_evidence`), which never stops the
  wait. At most five current or uncertain lines are returned.

## Observed game process

`-ObservedGameProcessId <pid>` names a game JVM seen earlier in the same attempt (the fast session passes
the first `running` `gameProcess` it observed). `updater.observedGameProcess.state` is `not_requested`
without it, `running` while that PID is still in the snapshot, `replaced` when it is gone but another game
JVM for the instance exists (for example an unsup restart), and `exited` when no game JVM remains. `exited`
yields `exited_during_startup` and stops the wait; the reason carries the last current fatal log line when
there is one. This covers failures that write no crash report, such as a Mixin apply error.

No other game files are read.

## Bridge setup

`config/cma/cma-client.toml` (first 64 KiB) follows CMA's Forge client spec, which holds `enabled` and
`port` in the `[bridge]` section. Only `[bridge].enabled` and `[bridge].port` are read; comments and
same-named keys in any other section (including `[bridge.*]` subsections) are ignored. It reports `missing`,
`unreadable`, `disabled`, `enabled`, `enabled_unrecognized` or `enabled_unspecified`, plus the configured
port. `config/cma/bridge-token.txt` reports only `missing`, `malformed`,
`unreadable` or `present_valid_format`; its value is never returned. Next steps direct the agent to ask the
user or let the client finish loading; tokens and configuration are never created or edited.

## Redaction

Returned text replaces the game root and instance path, user-profile names, bearer and `--accessToken`
style arguments, `token=`/`password=` style values, JWTs, 43-character tokens, UUIDs, e-mail addresses and
`Setting user:` names, and is truncated.

## Fast-session integration

Before launching, the fast session captures a log baseline. It passes the attempt start and baseline only
when Prism reports the launch request was submitted; an already-running instance gets updater and setup
checks only, so old crash or log evidence is never presented as current. `Wait-Bridge` probes every three
seconds (first probe after two) in both cases. When `stopWaiting` is true it records a
`startup.diagnostics` event and fails. On any failure during the wait the result file keeps `error` as the
original message and adds `startupDiagnostics`; the thrown message starts with the original cause, then
the diagnosis, next step and result path. If diagnostics themselves fail, only the exception type is
recorded in a fixed message. Successful readiness is unchanged.

Fixture test: `scripts/tests/Test-CmaStartupDiagnostics.ps1` (no real processes or clients).
