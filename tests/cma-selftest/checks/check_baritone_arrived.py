#!/usr/bin/env python3
"""Validate baritone.goto arrived near the requested target without fallback."""
import math
import os
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"baritone.goto status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

if "fallbackUsed" in data:
    assert_or_fail(data["fallbackUsed"] is False, f"expected fallbackUsed=false, got {data['fallbackUsed']!r}")

# Compare against spec-requested coordinates rather than trusting response-echoed defaults.
expected_x = float(os.environ.get("CMA_EXPECT_TARGET_X", "24"))
expected_y = float(os.environ.get("CMA_EXPECT_TARGET_Y", "64"))
expected_z = float(os.environ.get("CMA_EXPECT_TARGET_Z", "8"))
expected_radius = float(os.environ.get("CMA_EXPECT_TARGET_RADIUS", "1"))

for key, expected_val in (
    ("targetX", expected_x),
    ("targetY", expected_y),
    ("targetZ", expected_z),
):
    if key in data and isinstance(data[key], (int, float)):
        assert_or_fail(
            abs(float(data[key]) - expected_val) <= 0.5,
            f"baritone.goto response {key}={data[key]} != requested {expected_val}",
        )

px = data.get("playerX")
py = data.get("playerY")
pz = data.get("playerZ")
if px is None and isinstance(data.get("player"), dict):
    px = data["player"].get("x")
    py = data["player"].get("y")
    pz = data["player"].get("z")

assert_or_fail(
    isinstance(px, (int, float)) and isinstance(py, (int, float)) and isinstance(pz, (int, float)),
    f"missing player coordinates in baritone.goto data={data!r}",
)

dist = math.sqrt((float(px) - expected_x) ** 2 + (float(py) - expected_y) ** 2 + (float(pz) - expected_z) ** 2)
max_dist = expected_radius + 1.5
assert_or_fail(
    dist <= max_dist,
    f"baritone.goto ended at ({px}, {py}, {pz}), distance {dist:.2f} > {max_dist:.2f} from ({expected_x}, {expected_y}, {expected_z})",
)
