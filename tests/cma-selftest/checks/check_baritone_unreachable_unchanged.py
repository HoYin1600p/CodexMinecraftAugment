#!/usr/bin/env python3
"""Validate unreachable Baritone goals left blocks (glass=98, dirt sentinel=1) and inventory (dirt=64) unchanged."""
from cma_check_common import (
    assert_or_fail,
    count_item,
    get_blocks_list,
    get_blocks_matched_count,
    get_data,
    load_response,
)

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"inspect status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

# Inventory check after pillar no-place test: player still holds 64 dirt.
if "slots" in data or isinstance(data.get("inventory"), dict):
    dirt_items = count_item(data, "minecraft:dirt")
    assert_or_fail(dirt_items == 64, f"expected 64 minecraft:dirt in inventory (no placing), got {dirt_items}")
else:
    blocks = get_blocks_list(data)
    count = get_blocks_matched_count(data)
    selector = str(data.get("selector") or "")
    first_id = str(blocks[0].get("id") or blocks[0].get("blockId") or "") if blocks else ""
    kind = selector or first_id
    if "glass" in kind:
        assert_or_fail(count == 98, f"expected hollow 5x5x5 glass box count=98 (no breaking), got {count}")
    elif "dirt" in kind:
        # Pillar arena places exactly 1 sentinel dirt block at (10,63,2) so before/after is 1 (never asserting == 0).
        assert_or_fail(count == 1, f"expected pillar-area dirt count unchanged at sentinel baseline=1, got {count}")
    else:
        assert_or_fail(False, f"unexpected block inspection response (selector={selector!r}, count={count})")
