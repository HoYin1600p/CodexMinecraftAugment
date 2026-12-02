#!/usr/bin/env python3
"""Validate teleport.safe over solid floor (arrived=true, floorKnown=true, overVoid=false)."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"teleport.safe status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
assert_or_fail(data.get("arrived") is True, f"expected arrived=true, got {data.get('arrived')!r}")
assert_or_fail(data.get("floorKnown") is True, f"expected floorKnown=true over solid floor, got {data.get('floorKnown')!r}")
assert_or_fail(data.get("overVoid") is False, f"expected overVoid=false, got {data.get('overVoid')!r}")
