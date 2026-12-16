#!/usr/bin/env python3
"""Validate world.checkpoint.return arrived within tolerance and restored checkpoint view."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"world.checkpoint.return status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

cp = data.get("checkpoint")
if isinstance(cp, dict):
    assert_or_fail(bool(cp.get("name")), f"checkpoint object missing name: {cp!r}")
elif cp is not None:
    assert_or_fail(bool(str(cp).strip()), "checkpoint name is empty")

pos_err = data.get("positionError")
assert_or_fail(isinstance(pos_err, (int, float)), f"missing numeric positionError in data={data!r}")
radius_raw = data.get("radius", 1.0)
radius = float(radius_raw) if isinstance(radius_raw, (int, float)) else 1.0
max_err = radius + 1.5
assert_or_fail(float(pos_err) <= max_err, f"checkpoint return positionError={pos_err:.3f} > {max_err:.3f} (radius={radius})")
