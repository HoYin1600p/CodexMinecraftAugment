#!/usr/bin/env python3
"""Validate baritone.policy non-destructive defaults and prefix-probe non-swallowing in state.chat."""
from cma_check_common import assert_or_fail, get_data, load_response

NON_DESTRUCTIVE_FLAGS = (
    "allowBreak",
    "allowPlace",
    "allowInventory",
    "allowWaterBucketFall",
    "allowPortals",
    "chatCommands",
    "renderPath",
    "renderGoal",
)

resp = load_response()
assert_or_fail(resp.get("status") == "SUCCEEDED", f"action status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

# Support validating state.chat after sending `#cma-prefix-probe` on both root (data.chat.messages)
# and editions (data.messages).
messages = data.get("messages")
if not isinstance(messages, list):
    chat_obj = data.get("chat")
    if isinstance(chat_obj, dict) and isinstance(chat_obj.get("messages"), list):
        messages = chat_obj["messages"]
if isinstance(messages, list):
    joined = "\n".join(
        str(m.get("text") or m.get("message") or m.get("content") or m) if isinstance(m, dict) else str(m)
        for m in messages
    )
    assert_or_fail(
        "#cma-prefix-probe" in joined,
        f"expected '#cma-prefix-probe' in state.chat (Baritone must not swallow prefix chat), got {len(messages)} messages",
    )
else:
    policy = data.get("policy") if isinstance(data.get("policy"), dict) else data
    for key in NON_DESTRUCTIVE_FLAGS:
        assert_or_fail(policy.get(key) is False, f"expected policy.{key}=false, got {policy.get(key)!r}")
    assert_or_fail(
        policy.get("navigationTimeoutTicks") == 12000,
        f"expected navigationTimeoutTicks=12000, got {policy.get('navigationTimeoutTicks')!r}",
    )
