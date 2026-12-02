#!/usr/bin/env python3
"""Reusable stdlib helpers for CMA mc-check scriptExpect validators.

Normalizes response schema differences between CMA Root (1.18.2 Forge)
and CMA Editions (1.18.2 Fabric, 1.20.1, 1.21.1, 1.21.8, 1.21.9, 26.x).

Usage in a scriptExpect validator:
    from cma_check_common import load_response, get_screen_class, assert_or_fail
    resp = load_response()
    data = resp.get("data") or {}
    cls = get_screen_class(data)
    assert_or_fail("MyScreen" in cls, f"expected MyScreen, got {cls!r}")

Self-test:
    python cma_check_common.py --self-test
"""
from __future__ import annotations

import json
import re
import sys
from typing import Any, Dict, List, Optional


def load_response(stream=None) -> Dict[str, Any]:
    """Read and parse the JSON response piped by Invoke-McCheck into stdin."""
    src = stream if stream is not None else sys.stdin
    raw = src.read()
    try:
        parsed = json.loads(raw)
    except Exception as exc:
        print(f"invalid JSON stdin: {exc}")
        sys.exit(1)
    if not isinstance(parsed, dict):
        print(f"expected JSON object, got {type(parsed).__name__}")
        sys.exit(1)
    return parsed


def get_data(resp: Dict[str, Any]) -> Dict[str, Any]:
    """Return the response's data object (or empty dict)."""
    data = resp.get("data")
    return data if isinstance(data, dict) else {}


def assert_or_fail(condition: bool, message: str) -> None:
    """Exit 1 with a diagnostic message if condition is false."""
    if not condition:
        print(message)
        sys.exit(1)


# --- Screen inspection (screen.inspect) -------------------------------------

def get_screen_class(data: Dict[str, Any]) -> str:
    """Return open screen class name across CMA root 1.18.2 and all editions."""
    if not isinstance(data, dict):
        return ""
    if data.get("class"):
        return str(data["class"])
    scr = data.get("screen")
    if isinstance(scr, dict):
        return str(scr.get("className") or scr.get("class") or "")
    return ""


def get_screen_title(data: Dict[str, Any]) -> str:
    """Return open screen title across CMA root 1.18.2 and all editions."""
    if not isinstance(data, dict):
        return ""
    if data.get("title") is not None:
        return str(data["title"])
    scr = data.get("screen")
    if isinstance(scr, dict) and scr.get("title") is not None:
        return str(scr["title"])
    return ""


def get_screen_text(data: Dict[str, Any]) -> str:
    """Join all drawn screen text and widget labels (handles glyph fragmentation)."""
    if not isinstance(data, dict):
        return ""
    parts: List[str] = []
    for entry in data.get("text") or []:
        if isinstance(entry, dict) and entry.get("text"):
            parts.append(str(entry["text"]))
        elif isinstance(entry, str) and entry:
            parts.append(entry)
    for widget in data.get("widgets") or []:
        if isinstance(widget, dict):
            label = widget.get("text") or widget.get("message") or widget.get("narration")
            if label:
                parts.append(str(label))
    return " ".join(parts)


# --- World & Block inspection (world.inspect.block / blocks) ----------------

def get_block_id(data: Dict[str, Any]) -> str:
    """Return block registry ID from world.inspect.block."""
    if not isinstance(data, dict):
        return ""
    for key in ("blockId", "id", "block"):
        val = data.get(key)
        if isinstance(val, str) and val:
            return val
    blk = data.get("block")
    if isinstance(blk, dict):
        return str(blk.get("id") or blk.get("blockId") or "")
    return ""


def get_block_properties(data: Dict[str, Any]) -> Dict[str, str]:
    """Return blockstate properties map (stringified values)."""
    if not isinstance(data, dict):
        return {}
    props = data.get("properties")
    if isinstance(props, dict):
        return {str(k): str(v) for k, v in props.items()}
    return {}


def get_block_entity_snbt(data: Dict[str, Any]) -> str:
    """Return block entity SNBT string across CMA root 1.18.2 and all editions."""
    if not isinstance(data, dict):
        return ""
    be = data.get("blockEntity")
    if isinstance(be, str) and be:
        return be
    if isinstance(be, dict):
        return json.dumps(be)
    return str(data.get("blockEntitySnbt") or "")


def extract_snbt_int(snbt: str, key: str) -> Optional[int]:
    """Extract an integer tag (e.g. Color:16711680 or Count:5b) from SNBT text."""
    m = re.search(rf"\b{re.escape(key)}\s*:\s*(-?\d+)[bBsSlL]?\b", snbt)
    return int(m.group(1)) if m else None


def get_blocks_list(data: Dict[str, Any]) -> List[Dict[str, Any]]:
    """Return matched blocks array from world.inspect.blocks."""
    if not isinstance(data, dict):
        return []
    blocks = data.get("blocks")
    return [b for b in blocks if isinstance(b, dict)] if isinstance(blocks, list) else []


def get_blocks_matched_count(data: Dict[str, Any]) -> int:
    """Return match count from world.inspect.blocks across root (matchesFound) and editions (matched)."""
    if not isinstance(data, dict):
        return 0
    for key in ("matched", "matchesFound"):
        if key in data and data[key] is not None:
            try:
                return int(data[key])
            except (TypeError, ValueError):
                pass
    return len(get_blocks_list(data))


# --- Inventory inspection (inventory.inspect) -------------------------------

def get_inventory_slots(data: Dict[str, Any]) -> List[Dict[str, Any]]:
    """Return normalized list of {'slot', 'item', 'count'} across root 1.18.2 and all editions."""
    if not isinstance(data, dict):
        return []
    raw_slots = data.get("slots")
    if raw_slots is None and isinstance(data.get("inventory"), dict):
        raw_slots = data["inventory"].get("slots")
    out: List[Dict[str, Any]] = []
    for idx, entry in enumerate(raw_slots or []):
        if not isinstance(entry, dict):
            continue
        item = entry.get("item") or entry.get("itemId")
        count = entry.get("count")
        stack = entry.get("stack")
        if isinstance(stack, dict):
            if not item:
                item = stack.get("itemId") or stack.get("item")
            if count is None:
                count = stack.get("count")
        if item:
            out.append({
                "slot": entry.get("slot", entry.get("index", idx)),
                "item": str(item),
                "count": int(count if count is not None else 1),
            })
    return out


def count_item(data: Dict[str, Any], item_id: str) -> int:
    """Total count of item_id across all normalized inventory slots."""
    return sum(s["count"] for s in get_inventory_slots(data) if s["item"] == item_id)


# --- Sound & Entity inspection ----------------------------------------------

def has_sound(data: Dict[str, Any], substring: str) -> bool:
    """Return True if any captured sound event id contains substring."""
    if not isinstance(data, dict):
        return False
    for entry in data.get("sounds") or []:
        sid = entry.get("id") if isinstance(entry, dict) else str(entry)
        if sid and substring in str(sid):
            return True
    return False


# --- Built-in self-test -----------------------------------------------------

def _self_test() -> int:
    # Root 1.18.2 screen.inspect shape
    root_scr = {"screen": {"className": "com.example.TestScreen", "title": "Mixer"}, "text": [{"text": "Hello"}]}
    assert get_screen_class(root_scr) == "com.example.TestScreen"
    assert get_screen_title(root_scr) == "Mixer"
    assert "Hello" in get_screen_text(root_scr)

    # Edition screen.inspect shape
    ed_scr = {"class": "com.example.TestScreen", "title": "Mixer", "widgets": [{"text": "Apply"}]}
    assert get_screen_class(ed_scr) == "com.example.TestScreen"
    assert get_screen_title(ed_scr) == "Mixer"
    assert "Apply" in get_screen_text(ed_scr)

    # Root vs edition inventory.inspect
    root_inv = {"inventory": {"slots": [{"slot": 0, "stack": {"itemId": "minecraft:stone", "count": 12}}]}}
    ed_inv = {"slots": [{"slot": 0, "item": "minecraft:stone", "count": 12}]}
    assert count_item(root_inv, "minecraft:stone") == 12
    assert count_item(ed_inv, "minecraft:stone") == 12

    # Block entity SNBT + blocks matched count
    be_data = {"blockEntity": "{Color:16711680,Count:5b}"}
    snbt = get_block_entity_snbt(be_data)
    assert extract_snbt_int(snbt, "Color") == 16711680
    assert extract_snbt_int(snbt, "Count") == 5
    assert get_blocks_matched_count({"matchesFound": 3, "blocks": [{}, {}, {}]}) == 3
    assert get_blocks_matched_count({"matched": 2, "blocks": [{}, {}]}) == 2

    # Sound helper
    assert has_sound({"sounds": [{"id": "minecraft:block.anvil.use"}]}, "anvil.use")
    print("cma_check_common self-test: PASS")
    return 0


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        sys.exit(_self_test())
    print("cma_check_common.py is a library module. Run with --self-test to verify.")
