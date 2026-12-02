#!/usr/bin/env python3
"""Validate inventory.tooltip returned >= 1 non-empty tooltip line."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"inventory.tooltip status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
lines = data.get("lines") or data.get("tooltip") or []
assert_or_fail(isinstance(lines, list) and len(lines) >= 1, f"expected >=1 tooltip line, got {lines!r}")
joined = " ".join(str(x) for x in lines)
assert_or_fail("Diamond Sword" in joined or "diamond" in joined.lower(), f"unexpected tooltip lines: {joined[:200]!r}")
