#!/usr/bin/env python3
"""Validate world.use.block across root 1.18.2 (use_block dispatch) and editions (canonical interactionResult)."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"world.use.block status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
if "interactionResult" in data:
    ir = str(data.get("interactionResult") or "")
    assert_or_fail(ir and ir != "InteractionResult", f"bad interactionResult={ir!r} (expected enum/record name like SUCCESS/Success/CONSUME/Consume)")
    assert_or_fail(ir.lower() in ("success", "consume", "consume_partial", "success_no_item_used"), f"unexpected interactionResult={ir!r}")
else:
    # Root Forge 1.18.2 uses keyUse with a 2-tick settle window; powered=true is asserted in the next step.
    assert_or_fail(data.get("interaction") == "use_block", f"unexpected root world.use.block data={data!r}")
    assert_or_fail(isinstance(data.get("after"), dict), f"missing after block snapshot in root world.use.block data={data!r}")
