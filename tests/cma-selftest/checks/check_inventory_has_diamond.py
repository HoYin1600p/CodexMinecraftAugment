#!/usr/bin/env python3
"""Validate inventory.inspect sees >= 5 minecraft:diamond across root 1.18.2 and all editions."""
from cma_check_common import assert_or_fail, count_item, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"inventory.inspect status={resp.get('status')}")
data = get_data(resp)
n = count_item(data, "minecraft:diamond")
assert_or_fail(n >= 5, f"expected >=5 minecraft:diamond in inventory, got {n}")
