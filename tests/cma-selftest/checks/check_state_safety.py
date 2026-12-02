#!/usr/bin/env python3
"""Validate state.full player coords + all 11 PlayerSafety fields (root + all editions)."""
from cma_check_common import assert_or_fail, get_data, load_response

REQUIRED_SAFETY_KEYS = (
    "onGround",
    "fallDistance",
    "velocity",
    "flying",
    "mayFly",
    "invulnerable",
    "alive",
    "airBelow",
    "floorKnown",
    "overVoid",
    "effects",
)

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"state.full status={resp.get('status')}")
data = get_data(resp)
player = data.get("player")
assert_or_fail(isinstance(player, dict), f"missing player object: {list(data.keys())}")
for coord in ("x", "y", "z"):
    assert_or_fail(coord in player and isinstance(player[coord], (int, float)), f"missing player.{coord}")
missing = [k for k in REQUIRED_SAFETY_KEYS if k not in player]
assert_or_fail(not missing, f"missing PlayerSafety fields: {missing}")
assert_or_fail(player["alive"] is True, f"expected alive=true, got {player['alive']!r}")
