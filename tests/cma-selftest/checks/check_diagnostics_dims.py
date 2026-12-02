#!/usr/bin/env python3
"""Validate diagnostics.snapshot window vs framebuffer dimensions alignment."""
from cma_check_common import assert_or_fail, get_data, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"diagnostics.snapshot status={resp.get('status')}")
data = get_data(resp)
client = data.get("client")
assert_or_fail(isinstance(client, dict), f"missing client snapshot: {list(data.keys())}")

ww = client.get("windowWidth")
wh = client.get("windowHeight")
fw = client.get("framebufferWidth")
fh = client.get("framebufferHeight")
for name, val in (("windowWidth", ww), ("windowHeight", wh), ("framebufferWidth", fw), ("framebufferHeight", fh)):
    assert_or_fail(isinstance(val, (int, float)) and val > 0, f"invalid {name}={val!r}")
assert_or_fail(fw >= ww and fh >= wh, f"framebuffer ({fw}x{fh}) smaller than window ({ww}x{wh}) — swapped?")
