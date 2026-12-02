#!/usr/bin/env python3
"""Validate world.pick_block picked minecraft:gold_block (async server settle verified)."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"world.pick_block status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
item = str(data.get("selectedItem") or data.get("item") or data.get("pickedItem") or "")
if not item and isinstance(data.get("selected"), dict):
    item = str(data["selected"].get("item") or data["selected"].get("itemId") or "")
assert_or_fail(item == "minecraft:gold_block", f"expected picked minecraft:gold_block, got item={item!r} data={data}")
