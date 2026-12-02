#!/usr/bin/env python3
"""Validate no screen is currently open (root 1.18.2 + all editions)."""
from cma_check_common import assert_or_fail, get_data, get_screen_class, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"state/screen status={resp.get('status')}")
data = get_data(resp)
cls = get_screen_class(data)
assert_or_fail(cls in ("", "none", "null"), f"expected no screen open, got class={cls!r}")
