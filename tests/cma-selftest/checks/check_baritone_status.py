#!/usr/bin/env python3
"""Validate baritone.status runtime provenance, lockdown, and non-destructive defaults."""
import re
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
assert_or_fail(resp.get("status") == "SUCCEEDED", f"baritone.status status={resp.get('status')}: {resp.get('message')}")
data = get_data(resp)

assert_or_fail(data.get("engine") == "Baritone", f"expected engine='Baritone', got {data.get('engine')!r}")
for flag in ("available", "embedded", "initialized", "enabled", "lockdownApplied", "runtimeMatchesPin"):
    assert_or_fail(data.get(flag) is True, f"expected {flag}=true, got {data.get(flag)!r}")
assert_or_fail(data.get("pathing") is False, f"expected pathing=false, got {data.get('pathing')!r}")
assert_or_fail(not data.get("error"), f"expected empty error, got {data.get('error')!r}")

runtime_source = str(data.get("runtimeSource") or "")
assert_or_fail(bool(runtime_source), "missing non-empty runtimeSource")
assert_or_fail("/" not in runtime_source and "\\" not in runtime_source, f"runtimeSource leaked path separators: {runtime_source!r}")

loaded_mod = str(data.get("loadedModVersion") or "")
expected_mod = str(data.get("pinnedExpectedModVersion") or "")
assert_or_fail(bool(loaded_mod), "missing non-empty loadedModVersion")
if expected_mod:
    assert_or_fail(loaded_mod == expected_mod, f"loadedModVersion {loaded_mod!r} != pinnedExpectedModVersion {expected_mod!r}")

pinned_kind = str(data.get("pinnedKind") or "")
assert_or_fail(pinned_kind in ("vendored", "release", "source-build"), f"unexpected pinnedKind={pinned_kind!r}")
pinned_commit = str(data.get("pinnedCommit") or "")
assert_or_fail(bool(re.fullmatch(r"[0-9a-fA-F]{40}", pinned_commit)), f"invalid pinnedCommit={pinned_commit!r}")
pinned_sha = str(data.get("pinnedSha256") or "")
assert_or_fail(bool(re.fullmatch(r"[0-9a-fA-F]{64}", pinned_sha)), f"invalid pinnedSha256={pinned_sha!r}")

policy = data.get("policy")
assert_or_fail(isinstance(policy, dict), f"missing policy object in baritone.status: {list(data.keys())}")
for key in NON_DESTRUCTIVE_FLAGS:
    assert_or_fail(policy.get(key) is False, f"expected policy.{key}=false, got {policy.get(key)!r}")
assert_or_fail(policy.get("navigationTimeoutTicks") == 12000, f"expected navigationTimeoutTicks=12000, got {policy.get('navigationTimeoutTicks')!r}")
