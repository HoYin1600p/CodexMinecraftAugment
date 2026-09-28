# CMA Evidence Session Contexts

Several agents, threads and worktrees can share one shadow workspace. Each keeps its own
evidence session, selected by an **evidence context** rather than a single
`active-session.json`.

## Context selection

`Get-CmaSessionContext` (in `scripts/agent/AgentLog.Common.ps1`) picks the first match:

| Priority | Source | Kind | Use |
| --- | --- | --- | --- |
| 1 | `CMA_SESSION_CONTEXT` | `explicit` | Any agent that shares a checkout with another agent. |
| 2 | `CODEX_THREAD_ID` | `codex-thread` | Codex threads, automatically. |
| 3 | `CLAUDE_CODE_SESSION_ID` | `claude-session` | Claude Code conversations, automatically. |
| 4 | none | `checkout` | Default: one context per checkout (worktree). |

A session started before a selector existed for that agent stays under the `checkout` context. To
reach it again (for example to finish it), clear that agent's variable for the call; do not start a
second session to replace it.

- The checkout (normalized Git root hash) is always part of the key, so worktrees never
  share a context, even with the same selector.
- Selector values must be 1-256 printable characters; anything else fails the command.
- Only a 32-hex SHA-256 prefix of the selector is stored or used in paths. The raw value is not.
- Selection never uses the process ID. Every tool call (a separate process) resolves the same
  context from the checkout and environment. `Invoke-CmaLoggedCommand.ps1` passes the selector
  variables and the shadow root to its child command explicitly.
- If a context has no session, it has none. Commands fail and never fall back to another
  context's active session.

## Pointers and lifecycle

- Active pointer: `logs/agent-evidence/active/<context-key>.json`. It must have
  `schemaVersion` 2, and its `contextKind`, `contextKey` and `checkoutSha256` must all match the
  resolving context. The session's `metadata.json` must record the same `sessionId` and
  `sessionContext.key`. The session directory must be exactly `work/<sessionId>`, and the ID
  cannot consist only of dots. No symlink or junction may appear between the shadow workspace and
  the pointer, the session directory or its evidence children. Anything else fails closed before
  any write.
- Appends, including to the shared archive `index.jsonl`, take an exclusive handle. On a sharing
  violation they retry a bounded number of times, so concurrent closes never interleave lines.
- Start claims the pointer atomically (`FileMode.CreateNew`) before it writes any evidence. When
  starts race in the same context, exactly one wins. The rest fail without writing evidence,
  and an existing pointer (even a malformed one) is never overwritten. Session IDs carry a
  random suffix.
- Close archives only its own session directory. It refuses to archive a directory that contains
  a symlink or junction. The manifest never lists itself. Removing the pointer is the final
  step, and only while the pointer still names the session. The original evidence is **retained**
  in its private `work/<sessionId>` directory; nothing is deleted after archival. If a close
  fails at any step, the session stays active and the close can be retried. A retry never
  overwrites an existing archive: it uses `<sessionId>.retry-<n>.zip`.

## Interrupted commands and stale sessions

An agent tool timeout, a user interrupt or the end of an agent conversation can kill
`Invoke-CmaLoggedCommand.ps1` before it writes `command.end`. Each `command.start` therefore records
`wrapperProcessId` and `wrapperStartedUtc`. A wrapper is alive only if that PID exists with the same start time,
so a reused PID never counts.

- **Close reconciliation:** `Close-CmaAgentSession.ps1` adds a `command.end` with `interrupted = true`,
  `succeeded = false` and no exit code for every open command whose wrapper is gone. The reason is
  `wrapper_terminated`, or `wrapper_identity_unrecorded` for records written before this field existed.
  A command whose wrapper is still alive stays open. `session.end` lists `interruptedCommands` and
  `runningCommandsAtClose`, and `summary.md` shows both counts.
- **Stale detection:** `Get-CmaAgentSession.ps1` runs at every startup. It warns about stale active sessions
  of other contexts: idle for at least 120 minutes with no live command. This usually means the agent
  conversation ended without `Finish-CmaWork`. Report each one to the owner.
- **Stale close:** use this only with the owner's approval.
  `Close-CmaAgentSession.ps1 -SessionId <id> -OwnerApprovedStaleClose -Outcome partial -Summary <why>`
  closes one stale session through the normal archive path. `session.end` records `staleClose`. It refuses
  the caller's own session, a session with a live command, and one idle for less than `-StaleIdleMinutes`.

## Legacy `active-session.json`

No context adopts a pre-context `logs/agent-evidence/active-session.json` implicitly. To keep
using one during migration, set `CMA_LEGACY_SESSION_ID` to its exact `sessionId`. Logged child
commands inherit this pin. A pinned legacy pointer is used only if all of these hold:

- its session's `metadata.json` records the current checkout;
- the ID matches exactly;
- the context has no scoped pointer of its own.

Any other combination fails closed. Without the pin, every context, including the owning
checkout's default context, ignores the legacy file and starts its own scoped session. The
scripts never migrate, rewrite or delete it. After the pinned session closes, unset the pin.

## Tests

`scripts/tests/Test-CmaEvidenceConcurrency.ps1` tests these behaviors in a private fixture
shadow root:

- distinct contexts and racing starts;
- malformed, missing-field, copied-legacy or rebound pointers;
- dot-only IDs and junctions;
- a failed close and its retry, with valid manifest hashes;
- concurrent closes that share the index;
- child-command inheritance and archive isolation;
- pinned and unpinned legacy use.

It never touches the caller's live session.

`scripts/tests/Test-CmaInterruptedCommands.ps1` covers these cases, also in a private fixture:

- wrapper identity;
- killed, live and pre-identity commands;
- close reconciliation;
- stale detection and the startup warning;
- the approval, liveness and own-session guards of stale close.
