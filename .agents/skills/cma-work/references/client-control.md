# Client control

Use the cheapest structured CMA path that proves the requested result.

1. Resolve the exact Prism instance. Do not guess among ambiguous names or worlds.
2. Do not launch or modify an instance without user authorization.
3. Read `state.full` at the first decision boundary and retain its chat cursor.
4. Read `input.catalog` before key or ability work.
5. Prefer one bounded native plan for multi-step work on CMA 0.15 or newer.
6. Monitor the plan event cursor in one blocking call. Heartbeat proves liveness, not semantic progress.
7. Broaden inspection only after `NEEDS_ATTENTION`, terminal failure, or silence beyond the declared deadline plus one heartbeat.
8. Prefer semantic reads over screenshots. Capture pixels only for visual correctness, rendering failures, or unknown custom screens.
9. Always define input/navigation cleanup and verify completion rather than command dispatch.

The running client's `/v1/schema` response is the action authority. Do not attempt a capability merely because a newer skill or repository version documents it.

Use:

- `scripts/cma-fast-session.ps1` for readiness and compact sequences.
- `scripts/cma-agent.ps1` for focused reads and actions.
- `scripts/cma-native-plan.ps1` for in-client plans.
- `scripts/prism-codex.ps1` for Prism discovery/status/launch.
- `scripts/cma-instance.ps1` for retained instance lifecycle workflows.

Read `docs/AGENT_LIGHTWEIGHT_CONTROL.md` for cursor/input examples, `docs/ORCHESTRATION.md` for plan schema, or the relevant focused document when the task needs exact fields.
