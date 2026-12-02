#!/usr/bin/env python3
"""Validate observe.sounds captured minecraft:block.anvil.place."""
from cma_check_common import assert_or_fail, get_data, has_sound, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"observe.sounds status={resp.get('status')}")
data = get_data(resp)
assert_or_fail(has_sound(data, "anvil"), f"expected anvil sound in captured sounds, got {data.get('sounds')!r}")
