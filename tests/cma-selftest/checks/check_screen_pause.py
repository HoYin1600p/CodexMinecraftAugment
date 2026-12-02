#!/usr/bin/env python3
"""Validate screen.inspect on PauseScreen (Mojmap or Fabric intermediary class_433): screenEpoch + pause menu text."""
from cma_check_common import assert_or_fail, get_data, get_screen_class, get_screen_text, load_response

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"screen.inspect status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)
cls = get_screen_class(data)
txt = get_screen_text(data)
title = str(data.get("title") or (data.get("screen") or {}).get("title") or "")
is_pause = ("PauseScreen" in cls) or ("class_433" in cls) or ("Game Menu" in title) or ("Game Menu" in txt)
assert_or_fail(is_pause, f"expected PauseScreen/class_433/Game Menu, got class={cls!r} title={title!r}")
assert_or_fail("screenEpoch" in data, f"missing screenEpoch in screen.inspect: {list(data.keys())}")
assert_or_fail("Back to Game" in txt or "Options" in txt, f"expected pause menu text, got: {txt[:200]!r}")
