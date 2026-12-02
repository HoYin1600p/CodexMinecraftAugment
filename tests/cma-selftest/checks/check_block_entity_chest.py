#!/usr/bin/env python3
"""Validate world.inspect.block returns chest id and client-synced blockEntity SNBT."""
from cma_check_common import assert_or_fail, get_block_entity_snbt, get_block_id, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"world.inspect.block status={resp.get('status')}")
data = get_data(resp)
bid = get_block_id(data)
assert_or_fail("chest" in bid, f"expected chest block, got {bid!r}")
snbt = get_block_entity_snbt(data)
assert_or_fail(bool(snbt) and ("chest" in snbt.lower() or "x:" in snbt), f"expected non-empty chest blockEntity SNBT, got {snbt[:200]!r}")
