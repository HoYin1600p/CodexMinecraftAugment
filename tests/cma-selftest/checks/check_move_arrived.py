#!/usr/bin/env python3
"""Validate move reached the requested coordinates."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"move status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
x = data.get("x")
z = data.get("z")
if x is None and isinstance(data.get("position"), dict):
    x = data["position"].get("x")
    z = data["position"].get("z")
assert_or_fail(isinstance(x, (int, float)) and isinstance(z, (int, float)), f"missing coordinates in move data={data!r}")
assert_or_fail(abs(float(x) - 4.5) < 0.75 and abs(float(z) - 0.5) < 0.75, f"move ended at ({x}, {z}), expected near (4.5, 0.5)")
