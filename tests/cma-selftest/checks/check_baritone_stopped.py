#!/usr/bin/env python3
"""Validate baritone.stop and post-stop baritone.status show no active pathing."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"stop/status failed: status={resp.get('status')} msg={resp.get('message')}")
data = get_data(resp)

if data.get("engine") == "Baritone":
    assert_or_fail(data.get("pathing") is False, f"expected pathing=false after stop, got {data.get('pathing')!r}")
    assert_or_fail(not str(data.get("goal") or "").strip(), f"expected empty goal after stop, got {data.get('goal')!r}")
else:
    msg = str(resp.get("message") or "").lower()
    assert_or_fail(
        "no active path" in msg or "stopped" in msg,
        f"unexpected baritone.stop message: {resp.get('message')!r}",
    )
