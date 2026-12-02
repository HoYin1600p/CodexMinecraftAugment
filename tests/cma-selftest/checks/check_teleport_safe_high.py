#!/usr/bin/env python3
"""Validate teleport.safe 70 blocks above floor: floorKnown=false, airBelow>=64, warning present."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"teleport.safe high status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
assert_or_fail(data.get("arrived") is True, f"expected arrived=true, got {data.get('arrived')!r}")
assert_or_fail(data.get("floorKnown") is False, f"expected floorKnown=false at Y+70, got {data.get('floorKnown')!r}")
assert_or_fail(data.get("overVoid") is False, f"expected overVoid=false above solid floor, got {data.get('overVoid')!r}")
air_below = data.get("airBelow")
assert_or_fail(isinstance(air_below, (int, float)) and air_below >= 64, f"expected airBelow>=64, got {air_below!r}")
warnings = " | ".join(str(w) for w in (data.get("warnings") or []))
assert_or_fail("no floor within 64 blocks" in warnings.lower(), f"missing 64-block warning in warnings={warnings!r}")
