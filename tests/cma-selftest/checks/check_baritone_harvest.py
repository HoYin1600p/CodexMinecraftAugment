#!/usr/bin/env python3
"""Validate world.harvest.tree mined all oak logs and collected drops."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"world.harvest.tree status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

target_logs = data.get("targetLogs")
remaining_logs = data.get("remainingLogs")
collected_delta = data.get("collectedDelta")

assert_or_fail(isinstance(target_logs, int) and target_logs >= 1, f"expected targetLogs>=1, got {target_logs!r}")
assert_or_fail(remaining_logs == 0, f"expected remainingLogs=0, got {remaining_logs!r}")
assert_or_fail(
    isinstance(collected_delta, int) and collected_delta >= 1,
    f"expected collectedDelta>=1, got {collected_delta!r}",
)
cleared_leaves = data.get("clearedLeaves", 0)
assert_or_fail(
    isinstance(cleared_leaves, int) and cleared_leaves >= 0,
    f"expected non-negative integer clearedLeaves, got {cleared_leaves!r}",
)
