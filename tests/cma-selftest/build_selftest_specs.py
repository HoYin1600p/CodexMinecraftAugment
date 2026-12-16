#!/usr/bin/env python3
"""Generate the complete multi-version CMA self-test mc-check spec suite.

Reads tests/cma-selftest/targets.template.json, copies reusable scriptExpect
validators into the shadow workspace, resolves targets.json, and generates
4 dense persistent-client batch specs per target under:
    $CMA_CODEX_WORKSPACES_ROOT/CodexMinecraftAugment/harness/cma-selftest/

Never writes generated specs, logs, or temporary files into the repository.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sys
from pathlib import Path
from typing import Any, Dict, List


REPO_ROOT = Path(__file__).resolve().parents[2]
SELFTEST_DIR = Path(__file__).resolve().parent
TEMPLATE_PATH = SELFTEST_DIR / "targets.template.json"
CHECKS_SRC_DIR = SELFTEST_DIR / "checks"
COMMON_LIB_CANDIDATES = (
    REPO_ROOT
    / ".agents"
    / "skills"
    / "cma-bulk-spec-author"
    / "scripts"
    / "cma_check_common.py",
    REPO_ROOT
    / ".claude"
    / "skills"
    / "cma-bulk-spec-author"
    / "scripts"
    / "cma_check_common.py",
)


def resolve_common_lib_src() -> Path:
    for candidate in COMMON_LIB_CANDIDATES:
        if candidate.is_file():
            return candidate
    searched = ", ".join(str(p) for p in COMMON_LIB_CANDIDATES)
    raise SystemExit(f"Missing shared validator library (checked: {searched})")


class TargetContext:
    """Version- and loader-aware helper for emitting portable CMA mc-check specs."""

    def __init__(self, target_id: str, cfg: Dict[str, Any], checks_dir: Path) -> None:
        self.target_id = target_id
        self.instance: str = cfg["instance"]
        self.mc: str = cfg["mc"]
        self.loader: str = cfg["loader"]
        self.root_forge: bool = bool(cfg.get("rootForge", False))
        self.checks_dir = checks_dir

    @property
    def is_26x(self) -> bool:
        return self.mc.startswith("26.")

    @property
    def is_1215_plus(self) -> bool:
        if self.is_26x:
            return True
        m = re.match(r"^1\.(\d+)(?:\.(\d+))?", self.mc)
        if not m:
            return False
        minor = int(m.group(1))
        patch = int(m.group(2) or 0)
        return minor > 21 or (minor == 21 and patch >= 5)

    def check_script(self, filename: str) -> str:
        return str((self.checks_dir / filename).resolve())

    def setup_commands(self) -> List[str]:
        if self.is_26x:
            gamerules = [
                "gamerule advance_time false",
                "gamerule advance_weather false",
                "gamerule spawn_mobs false",
                "gamerule mob_griefing false",
            ]
        else:
            gamerules = [
                "gamerule doDaylightCycle false",
                "gamerule doWeatherCycle false",
                "gamerule doMobSpawning false",
                "gamerule mobGriefing false",
            ]
        return gamerules + [
            "time set 6000",
            "weather clear",
            "gamemode creative @s",
            "clear @s",
            "effect clear @s",
            "fill -10 63 -10 10 63 10 minecraft:stone",
            "fill -10 64 -10 10 74 10 minecraft:air",
            "tp @s 0.5 64 0.5 0 0",
        ]


def act(
    action_id: str,
    args: Dict[str, Any] | None = None,
    name: str | None = None,
    expect: List[Dict[str, Any]] | None = None,
    script_expect: str | None = None,
    retries: int | None = None,
    retry_delay_ms: int | None = None,
) -> Dict[str, Any]:
    body: Dict[str, Any] = {"id": action_id}
    if args:
        body["args"] = args
    if name:
        body["name"] = name
    if expect:
        body["expect"] = expect
    if script_expect:
        body["scriptExpect"] = script_expect
    if retries is not None:
        body["retries"] = retries
    if retry_delay_ms is not None:
        body["retryDelayMs"] = retry_delay_ms
    return {"action": body}


def on_fail_shot(reason: str) -> List[Dict[str, Any]]:
    return [
        {
            "action": {
                "id": "observe.capture",
                "args": {"reason": reason, "source": "window"},
            }
        }
    ]


def base_spec(
    ctx: TargetContext,
    description: str,
    template_world: str,
    batch_tag: str,
    setup: List[str],
    steps: List[Dict[str, Any]],
) -> Dict[str, Any]:
    return {
        "description": f"[{ctx.target_id}] {description}",
        "instance": ctx.instance,
        "vars": {
            "mc": ctx.mc,
            "loader": ctx.loader,
            "target": ctx.target_id,
        },
        "world": {
            "name": f"CMA SelfTest {batch_tag}",
            "folder": f"cma_selftest_{batch_tag}",
            "copyFrom": template_world,
            "renameLevel": True,
        },
        "ready": {
            "launchTimeoutSeconds": 240,
            "worldTimeoutSeconds": 180,
        },
        "options": {
            "settleMs": 2000,
            "checkRetries": 2,
            "retryDelayMs": 600,
            "feedbackTicks": 6,
            "batchCommands": True,
            "strictCommands": False,
            "quitTimeoutSec": 120,
        },
        "log": {
            "path": "logs/latest.log",
            "mustMatch": ["com\\.hoyin1600p\\.cma", "CodexMinecraftAugment", "\\[cma\\]"],
            "ignorePatterns": [
                "CMA_SELFTEST_MARKER",
            ],
            "failOnErrors": True,
            "failOnCrash": True,
        },
        "setup": setup,
        "steps": steps,
    }


def build_batch_01(ctx: TargetContext, template_world: str) -> Dict[str, Any]:
    """Batch 01: Core state, safety fields, diagnostics, client settings, teleport, movement, respawn."""
    setup = ctx.setup_commands() + [
        # Clear vertical column above (0,64,0) up to Y=146 for teleport.safe 64-block open drop check.
        "fill -2 64 -2 2 146 2 minecraft:air",
    ]
    steps: List[Dict[str, Any]] = [
        # 1. Agent context, full state + all 11 PlayerSafety fields, chat, players
        act("agent.context", name="01_agent_context"),
        act(
            "state.full",
            args={"compact": True},
            name="01_state_full_safety_fields",
            script_expect=ctx.check_script("check_state_safety.py"),
        ),
        act("message", args={"text": "CMA selftest client message"}, name="01_client_message"),
        act("chat", args={"text": "CMA selftest chat ping"}, name="01_server_chat"),
        act("wait", args={"ticks": 4}),
        act("state.chat", args={"afterSequence": 0, "limit": 20}, name="01_state_chat"),
        act("state.players", name="01_state_players"),
        # 2. Assertions
        act("assert.mod", args={"modId": "cma", "loaded": True}, name="01_assert_mod_cma"),
        act("assert.dimension", args={"dimension": "minecraft:overworld"}, name="01_assert_dimension_overworld"),
        act("assert.not_frozen", name="01_assert_not_frozen"),
        # 3. Diagnostics & render status (verifies framebuffer >= window fix)
        act("diagnostics.marker", args={"message": "CMA_SELFTEST_MARKER_01"}, name="01_diagnostics_marker"),
        act(
            "diagnostics.snapshot",
            name="01_diagnostics_snapshot_dims",
            script_expect=ctx.check_script("check_diagnostics_dims.py"),
        ),
        act("render.status", name="01_render_status"),
        act("diagnostics.threads", name="01_diagnostics_threads"),
        # 4. Client settings
        act("client.hud", args={"hidden": True}, name="01_client_hud_hide"),
        act("client.hud", args={"hidden": False}, name="01_client_hud_show"),
        act("client.gui_scale", args={"scale": 2}, name="01_client_gui_scale_2"),
        act("client.render_distance", args={"chunks": 8}, name="01_client_render_distance_8"),
        act(
            "client.video_settings",
            args={"vsync": False, "frameLimit": 120},
            name="01_client_video_settings",
        ),
        # 5. Teleport, teleport.safe (floor + 76-block open drop warning), view, move
        act(
            "teleport",
            args={"x": 2.5, "y": 64.0, "z": 0.5, "yaw": 0.0, "pitch": 0.0},
            name="01_teleport_basic",
        ),
        act(
            "teleport.safe",
            args={
                "x": 0.5,
                "y": 64.0,
                "z": 0.5,
                "yaw": 0.0,
                "pitch": 0.0,
                "safety": "auto",
                "settleTicks": 10,
            },
            name="01_teleport_safe_floor",
            script_expect=ctx.check_script("check_teleport_safe_floor.py"),
        ),
        act(
            "teleport.safe",
            args={
                "x": 0.5,
                "y": 140.0,
                "z": 0.5,
                "yaw": 0.0,
                "pitch": 0.0,
                "safety": "fly",
                "settleTicks": 10,
            },
            name="01_teleport_safe_high_warning",
            script_expect=ctx.check_script("check_teleport_safe_high.py"),
        ),
        act(
            "teleport.safe",
            args={
                "x": 0.5,
                "y": 64.0,
                "z": 0.5,
                "yaw": 0.0,
                "pitch": 0.0,
                "safety": "auto",
                "settleTicks": 10,
            },
            name="01_teleport_safe_return_floor",
            script_expect=ctx.check_script("check_teleport_safe_floor.py"),
        ),
        act("look", args={"yaw": 90.0, "pitch": 15.0}, name="01_look_absolute"),
        act("world.turn", args={"yawDelta": -90.0, "pitchDelta": -15.0}, name="01_world_turn_relative"),
        act("world.look", args={"x": 0.5, "y": 65.0, "z": 3.5}, name="01_world_look_point"),
        act(
            "move",
            args={"x": 4.5, "y": 64.0, "z": 0.5, "yaw": 0.0, "pitch": 0.0, "blocksPerSecond": 12.0},
            name="01_move_arrival",
            script_expect=ctx.check_script("check_move_arrived.py"),
        ),
        # 6. Respawn (alreadyAlive + real survival /kill death & respawn)
        act("screen.respawn", args={"waitForDeathTicks": 0}, name="01_respawn_already_alive"),
        {"cmd": "tp @s 0.5 64 0.5 0 0"},
        {"cmd": "spawnpoint @s 0 64 0"},
        {"cmd": "gamemode survival @s"},
        {"cmd": "kill @s"},
        act("screen.respawn", args={"waitForDeathTicks": 60}, name="01_respawn_after_death"),
        act("wait", args={"ticks": 10}),
        act(
            "state.full",
            args={"compact": True},
            name="01_state_alive_after_respawn",
            script_expect=ctx.check_script("check_state_safety.py"),
        ),
        {"cmd": "gamemode creative @s"},
    ]

    if ctx.root_forge:
        steps.extend(
            [
                act("clipboard.set", args={"text": "CMA_SELFTEST_CLIP_1182"}, name="01_root_clipboard_set"),
                act(
                    "clipboard.get",
                    name="01_root_clipboard_get",
                    expect=[{"path": "data.text", "equals": "CMA_SELFTEST_CLIP_1182"}],
                ),
                act(
                    "world.inspect.box",
                    args={
                        "x1": -1,
                        "y1": 63,
                        "z1": -1,
                        "x2": 1,
                        "y2": 63,
                        "z2": 1,
                        "selector": "minecraft:stone",
                        "limit": 32,
                    },
                    name="01_root_world_inspect_box",
                ),
                act("replay.status", name="01_root_replay_status"),
                act("jei.status", name="01_root_jei_status"),
            ]
        )

    return base_spec(
        ctx,
        "Core state, safety, diagnostics, settings, teleport, movement & respawn",
        template_world,
        "01_core",
        setup,
        steps,
    )


def build_batch_02(ctx: TargetContext, template_world: str) -> Dict[str, Any]:
    """Batch 02: World inspection/interaction, inventory, recipes, observe, sounds, particles, checkpoints, tasks."""
    setup = ctx.setup_commands()
    steps: List[Dict[str, Any]] = [
        # 1. Chest BlockEntity SNBT + scheduled ticks inspection
        {"cmd": "setblock 0 64 3 minecraft:chest[facing=north]"},
        {"cmd": "item replace block 0 64 3 container.0 with minecraft:diamond 5"},
        act("wait", args={"ticks": 4}),
        act(
            "world.inspect.block",
            args={"x": 0, "y": 64, "z": 3},
            name="02_world_inspect_block_chest_snbt",
            script_expect=ctx.check_script("check_block_entity_chest.py"),
            retries=3,
            retry_delay_ms=400,
        ),
        {
            "checkData": {
                "command": "data get block 0 64 3 Items",
                "expectContains": "diamond",
                "name": "02_chest_server_items_diamond",
                "onFail": on_fail_shot("02-chest-items-fail"),
            }
        },
        act("world.inspect.ticks", args={"x": 0, "y": 64, "z": 3}, name="02_world_inspect_ticks"),
        {"cmd": "setblock 0 64 3 minecraft:air"},
        # 2. Block scan, nearest, connected cluster
        {"cmd": "setblock 3 64 3 minecraft:oak_log"},
        {"cmd": "setblock 3 65 3 minecraft:oak_log"},
        {"cmd": "setblock 3 66 3 minecraft:oak_log"},
        act(
            "world.inspect.blocks",
            args={"selector": "minecraft:oak_log", "radius": 8, "limit": 32},
            name="02_world_inspect_blocks",
        ),
        act(
            "world.find.nearest",
            args={"selector": "minecraft:oak_log", "radius": 8},
            name="02_world_find_nearest",
        ),
        act(
            "world.find.connected",
            args={
                "x": 3,
                "y": 64,
                "z": 3,
                "selector": "minecraft:oak_log",
                "maximumBlocks": 16,
                "maximumDistance": 8,
            },
            name="02_world_find_connected",
        ),
        {"cmd": "fill 3 64 3 3 66 3 minecraft:air"},
        # 3. Aim block, crosshair, world.use.block on wall lever + powered property check
        {"cmd": "tp @s 0.5 64 0.5 0 0"},
        {"cmd": "setblock 0 65 3 minecraft:stone"},
        {"cmd": "setblock 0 65 2 minecraft:lever[face=wall,facing=north,powered=false]"},
        act("wait", args={"ticks": 4}),
        act("world.aim.block", args={"x": 0, "y": 65, "z": 2}, name="02_world_aim_lever"),
        act("world.inspect.crosshair", name="02_world_inspect_crosshair"),
        act(
            "world.use.block",
            args={"expectedId": "minecraft:lever", "x": 0, "y": 65, "z": 2},
            name="02_world_use_block_lever",
            script_expect=ctx.check_script("check_use_block.py"),
        ),
        act(
            "world.inspect.block",
            args={"x": 0, "y": 65, "z": 2},
            name="02_lever_powered_true",
            expect=[{"path": "data.properties.powered", "equals": "true"}],
            retries=3,
            retry_delay_ms=400,
        ),
        {"cmd": "setblock 0 65 2 minecraft:air"},
        {"cmd": "setblock 0 65 3 minecraft:air"},
        # 4. Mine block
        {"cmd": "setblock 0 65 2 minecraft:dirt"},
        act("wait", args={"ticks": 3}),
        act("world.aim.block", args={"x": 0, "y": 65, "z": 2}, name="02_world_aim_dirt"),
        act(
            "world.mine.block",
            args={"x": 0, "y": 65, "z": 2, "expectedSelector": "minecraft:dirt", "maximumTicks": 80},
            name="02_world_mine_dirt",
        ),
        {
            "check": {
                "execute": "if block 0 65 2 minecraft:air",
                "name": "02_dirt_mined_to_air",
                "onFail": on_fail_shot("02-dirt-mine-fail"),
            }
        },
        # 5. Pick block (async server settle check across all versions incl. 1.21.8/1.21.9/26.x)
        {"cmd": "clear @s"},
        {"cmd": "setblock 0 65 2 minecraft:gold_block"},
        act("wait", args={"ticks": 3}),
        act("world.aim.block", args={"x": 0, "y": 65, "z": 2}, name="02_world_aim_gold"),
        act(
            "world.pick_block",
            args={"sneak": False, "control": False},
            name="02_world_pick_block_gold",
            script_expect=ctx.check_script("check_pick_block_gold.py"),
        ),
        {"cmd": "setblock 0 65 2 minecraft:air"},
        # 6. Aim point, entity scan, attack entity
        act("world.aim.point", args={"x": 0.5, "y": 63.5, "z": 2.5}, name="02_world_aim_point"),
        {"cmd": "kill @e[type=minecraft:cow,distance=..16]"},
        {"cmd": "summon minecraft:cow 0.5 64 2.5 {NoAI:1b}"},
        act("wait", args={"ticks": 5}),
        act(
            "world.inspect.entities",
            args={"selector": "minecraft:cow", "radius": 8, "limit": 16},
            name="02_world_inspect_entities_cow",
        ),
        act("world.aim.point", args={"x": 0.5, "y": 64.9, "z": 2.5}, name="02_world_aim_cow"),
        act(
            "world.attack.entity",
            args={"expectedId": "minecraft:cow"},
            name="02_world_attack_cow",
        ),
        {"cmd": "kill @e[type=minecraft:cow,distance=..16]"},
        {"cmd": "kill @e[type=minecraft:item,distance=..24]"},
        # 7. Walk forward/cardinal + checkpoints
        {"cmd": "tp @s 0.5 64 0.5 0 0"},
        act("world.checkpoint.save", args={"name": "selftest_cp1"}, name="02_checkpoint_save"),
        act("world.checkpoint.list", name="02_checkpoint_list"),
        act("world.walk.forward", args={"distance": 2.0}, name="02_walk_forward"),
        act("world.walk.cardinal", args={"distance": 2.0, "direction": "east"}, name="02_walk_cardinal_east"),
        act("world.checkpoint.delete", args={"name": "selftest_cp1"}, name="02_checkpoint_delete"),
        act("world.checkpoint.clear", name="02_checkpoint_clear"),
        # 8. Inventory inspect/select/tooltip (normal + Shift) + recipe search/plan
        {"cmd": "clear @s"},
        {"cmd": "give @s minecraft:diamond 5"},
        {"cmd": "give @s minecraft:diamond_sword 1"},
        act("wait", args={"ticks": 5}),
        act(
            "inventory.inspect",
            args={"compact": True} if ctx.root_forge else None,
            name="02_inventory_inspect_diamond",
            script_expect=ctx.check_script("check_inventory_has_diamond.py"),
        ),
        act(
            "inventory.select",
            args={"item": "minecraft:diamond_sword", "preferredHotbarSlot": 0},
            name="02_inventory_select_sword",
        ),
        act(
            "inventory.tooltip",
            args={"item": "minecraft:diamond_sword", "advanced": True, "modifiers": 0},
            name="02_inventory_tooltip_item",
            script_expect=ctx.check_script("check_tooltip_nonempty.py"),
        ),
        act(
            "inventory.tooltip",
            args={"held": True, "advanced": False, "modifiers": 1},
            name="02_inventory_tooltip_held_shift",
            script_expect=ctx.check_script("check_tooltip_nonempty.py"),
        ),
        act("recipe.search", args={"query": "stick", "limit": 16}, name="02_recipe_search_stick"),
        act("recipe.plan", args={"item": "minecraft:stick", "count": 4}, name="02_recipe_plan_stick"),
        # 9. Observation: status, world/window captures, screenshot, sounds, particles
        act("observe.status", name="02_observe_status"),
        act(
            "observe.capture",
            args={"reason": "selftest-world", "source": "world"},
            name="02_observe_capture_world",
        ),
        act(
            "observe.capture",
            args={"reason": "selftest-window", "source": "window"},
            name="02_observe_capture_window",
        ),
        act("screenshot", args={"name": "cma_selftest_shot"}, name="02_screenshot"),
        act("observe.sounds", args={"mode": "start"}, name="02_sounds_start"),
        {"cmd": "playsound minecraft:block.anvil.place master @s ~ ~ ~ 1 1"},
        act("wait", args={"ticks": 6}),
        act(
            "observe.sounds",
            args={"mode": "read"},
            name="02_sounds_read_anvil",
            script_expect=ctx.check_script("check_sound_anvil.py"),
            retries=2,
            retry_delay_ms=400,
        ),
        act("observe.sounds", args={"mode": "stop"}, name="02_sounds_stop"),
        {"cmd": "tp @s 0.5 64 0.5 0 0"},
        {"cmd": "particle minecraft:flame 0.5 65.5 2.5 0.2 0.2 0.2 0 40 force"},
        act("wait", args={"ticks": 2}),
        act(
            "observe.particles",
            args={"type": "minecraft:flame", "radius": 12.0, "limit": 32},
            name="02_observe_particles_flame",
            expect=[{"path": "data.count", "gte": 1}],
        ),
        # 10. Task contract lifecycle
        act(
            "task.begin",
            args={
                "name": "selftest_task1",
                "expectedDimension": "minecraft:overworld",
                "requireAlive": True,
                "requireNoScreen": True,
            },
            name="02_task_begin_1",
        ),
        act("task.status", name="02_task_status_1"),
        act("task.complete", name="02_task_complete_1"),
        act(
            "task.begin",
            args={"name": "selftest_task2", "requireAlive": True, "requireNoScreen": True},
            name="02_task_begin_2",
        ),
        act("task.abort", args={"reason": "selftest_abort_check"}, name="02_task_abort_2"),
    ]

    return base_spec(
        ctx,
        "World inspection/interaction, inventory, recipes, observation, sounds, particles & tasks",
        template_world,
        "02_world",
        setup,
        steps,
    )


def build_batch_03(ctx: TargetContext, template_world: str) -> Dict[str, Any]:
    """Batch 03: Screens, text capture, creative tabs, chest hover capture, input & wait actions."""
    setup = ctx.setup_commands()
    creative_screen_needle = (
        "class_481" if (ctx.loader == "fabric" and not ctx.is_26x) else "Creative"
    )
    steps: List[Dict[str, Any]] = [
        # 1. Pause menu + screen.inspect(includeText=true) + observe.click_text
        act("screen.open_pause_menu", name="03_open_pause_menu"),
        act("wait.screen", args={"contains": "Game Menu", "timeoutTicks": 60}, name="03_wait_pause_screen"),
        act("assert.screen", args={"contains": "Game Menu"}, name="03_assert_pause_screen"),
        act(
            "screen.inspect",
            args={"includeText": True, "frames": 2},
            name="03_screen_inspect_pause_text",
            script_expect=ctx.check_script("check_screen_pause.py"),
        ),
        act("observe.click_text", args={"text": "Back to Game", "button": 0}, name="03_click_text_back_to_game"),
        act("wait", args={"ticks": 6}),
        act(
            "screen.inspect",
            name="03_screen_closed_after_click_text",
            script_expect=ctx.check_script("check_screen_none.py"),
            retries=2,
            retry_delay_ms=400,
        ),
        # 2. Pause menu + screen.close
        act("screen.open_pause_menu", name="03_open_pause_for_close"),
        act("wait.screen", args={"contains": "Game Menu", "timeoutTicks": 60}, name="03_wait_pause_for_close"),
        act("screen.close", name="03_screen_close_pause"),
        act(
            "screen.inspect",
            name="03_screen_closed_after_close",
            script_expect=ctx.check_script("check_screen_none.py"),
        ),
        # 3. Creative inventory + screen.creative_tab
        act("key.tap", args={"key": "key.inventory", "ticks": 2}, name="03_open_creative_inventory"),
        act("wait.screen", args={"contains": creative_screen_needle, "timeoutTicks": 60}, name="03_wait_creative_screen"),
        act(
            "screen.creative_tab",
            args={"tab": "minecraft:building_blocks", "limit": 32},
            name="03_creative_tab_building_blocks",
            expect=[{"path": "data.itemCount", "gte": 1}],
        ),
        act("screen.close", name="03_close_creative_inventory"),
        act(
            "screen.inspect",
            name="03_screen_closed_after_creative",
            script_expect=ctx.check_script("check_screen_none.py"),
        ),
        # 4. Chest screen + observe.hover_capture + ui.scroll (+ 26.x ui.hover)
        {"cmd": "tp @s 0.5 64 0.5 0 0"},
        {"cmd": "setblock 0 65 2 minecraft:chest[facing=north]"},
        {"cmd": "item replace block 0 65 2 container.0 with minecraft:diamond_sword 1"},
        act("wait", args={"ticks": 4}),
        act("world.aim.block", args={"x": 0, "y": 65, "z": 2}, name="03_aim_chest"),
        act(
            "world.use.block",
            args={"expectedId": "minecraft:chest", "x": 0, "y": 65, "z": 2},
            name="03_open_chest",
        ),
        act("wait.screen", args={"contains": "Chest", "timeoutTicks": 60}, name="03_wait_chest_screen"),
        act(
            "screen.inspect",
            args={"includeText": True, "frames": 2},
            name="03_screen_inspect_chest",
        ),
        act(
            "observe.hover_capture",
            args={"x": 100, "y": 80, "modifiers": 1, "settleFrames": 3, "includeText": True},
            name="03_observe_hover_capture",
        ),
        act(
            "ui.scroll",
            args={"x": 100, "y": 80, "amount": 1.0, "modifiers": 0},
            name="03_ui_scroll_chest",
        ),
    ]

    if ctx.is_26x:
        steps.extend(
            [
                act("ui.hover", args={"x": 100, "y": 80, "clear": False}, name="03_26x_ui_hover_set"),
                act("ui.hover", args={"clear": True}, name="03_26x_ui_hover_clear"),
            ]
        )

    steps.extend(
        [
            act("screen.close", name="03_close_chest"),
            act(
                "screen.inspect",
                name="03_screen_closed_after_chest",
                script_expect=ctx.check_script("check_screen_none.py"),
            ),
            {"cmd": "setblock 0 65 2 minecraft:air"},
            # 5. Keyboard, raw input (incl. cursorX/cursorY), input diagnostics, mouse scroll, window pointer
            act("input.trace", args={"enabled": True}, name="03_input_trace_on"),
            act("key.press", args={"key": "key.sneak"}, name="03_key_press_sneak"),
            act("wait", args={"ticks": 3}),
            act("key.release", args={"key": "key.sneak"}, name="03_key_release_sneak"),
            act("key.tap", args={"key": "key.jump", "ticks": 2}, name="03_key_tap_jump"),
            act("key.raw", args={"key": "SPACE", "ticks": 2, "modifiers": 0}, name="03_key_raw_space"),
            act(
                "key.raw",
                args={"key": "B", "ticks": 2, "modifiers": 0, "cursorX": 100, "cursorY": 100},
                name="03_key_raw_cursor_xy",
            ),
            act("key.release_all", name="03_key_release_all"),
            act("input.pulse", args={"keys": ["key.sneak"], "ticks": 3}, name="03_input_pulse"),
            act(
                "input.apply",
                args={"keys": {"key.sneak": False}, "yaw": 0.0, "pitch": 0.0, "hotbarSlot": 0, "releaseUnspecified": True},
                name="03_input_apply",
            ),
            act("mouse.scroll", args={"vertical": 1.0, "horizontal": 0.0}, name="03_mouse_scroll"),
            act("input.bindings", args={"key": 87, "scanCode": 0}, name="03_input_bindings_w"),
            act("input.recent", args={"limit": 16}, name="03_input_recent"),
            act("input.conflicts", name="03_input_conflicts"),
            act("input.catalog", name="03_input_catalog"),
            act("input.trace", args={"enabled": False}, name="03_input_trace_off"),
            act("window.pointer", args={"x": 120.0, "y": 120.0}, name="03_window_pointer"),
            act("window.release", name="03_window_release"),
            # 6. Wait actions
            act("wait", args={"ticks": 5}, name="03_wait_ticks"),
            act(
                "wait.stable_frames",
                args={"maximumMilliseconds": 250.0, "consecutiveFrames": 3, "timeoutTicks": 200},
                name="03_wait_stable_frames",
            ),
        ]
    )

    if not ctx.root_forge:
        steps.append(
            act(
                "wait.chunks",
                args={"stableTicks": 3, "timeoutTicks": 200},
                name="03_edition_wait_chunks",
            )
        )

    return base_spec(
        ctx,
        "Screens, text capture, creative tabs, chest hover capture, input & wait actions",
        template_world,
        "03_gui",
        setup,
        steps,
    )


def _inspect_box_step(
    ctx: TargetContext,
    *,
    selector: str,
    x1: int,
    y1: int,
    z1: int,
    x2: int,
    y2: int,
    z2: int,
    center_x: int,
    center_y: int,
    center_z: int,
    radius: int,
    name: str,
    script_expect: str,
) -> Dict[str, Any]:
    """Emit root world.inspect.box or edition world.inspect.blocks with centerX/Y/Z."""
    if ctx.root_forge:
        return act(
            "world.inspect.box",
            args={
                "selector": selector,
                "x1": x1,
                "y1": y1,
                "z1": z1,
                "x2": x2,
                "y2": y2,
                "z2": z2,
                "limit": 256,
            },
            name=name,
            script_expect=script_expect,
        )
    return act(
        "world.inspect.blocks",
        args={
            "selector": selector,
            "centerX": center_x,
            "centerY": center_y,
            "centerZ": center_z,
            "radius": radius,
            "limit": 256,
        },
        name=name,
        script_expect=script_expect,
    )


def build_batch_04(ctx: TargetContext, template_world: str) -> Dict[str, Any]:
    """Batch 04: Embedded pure-Java Baritone status, policy, navigation, non-destructive guards, checkpoints, and tree harvest."""
    setup = ctx.setup_commands() + [
        "difficulty peaceful",
        "fill -4 63 -6 30 63 18 minecraft:stone",
        "fill -4 64 -6 30 76 18 minecraft:air",
        "tp @s 0.5 64 0.5 0 0",
    ]
    baritone_mod_id = "baritone" if ctx.loader == "fabric" else "baritoe"
    steps: List[Dict[str, Any]] = []

    if ctx.root_forge:
        steps.append(
            act(
                "wait.stable_frames",
                args={"maximumMilliseconds": 250.0, "consecutiveFrames": 3, "timeoutTicks": 200},
                name="04_wait_ready_frames",
            )
        )
    else:
        steps.append(
            act(
                "wait.chunks",
                args={"stableTicks": 3, "timeoutTicks": 200},
                name="04_wait_ready_chunks",
            )
        )

    steps.extend(
        [
            # 1. Load evidence, baritone.status provenance & lockdown, policy & prefix probe
            act("assert.mod", args={"modId": baritone_mod_id, "loaded": True}, name="04_assert_mod_baritone"),
            act(
                "baritone.status",
                name="04_baritone_status",
                script_expect=ctx.check_script("check_baritone_status.py"),
            ),
            act(
                "baritone.policy",
                name="04_baritone_policy",
                script_expect=ctx.check_script("check_baritone_policy.py"),
            ),
            act("chat", args={"text": "#cma-prefix-probe"}, name="04_baritone_prefix_probe_send"),
            act("wait", args={"ticks": 6}),
            act(
                "state.chat",
                args={"afterSequence": 0, "limit": 100},
                name="04_baritone_prefix_probe_not_swallowed",
                script_expect=ctx.check_script("check_baritone_policy.py"),
                retries=2,
                retry_delay_ms=400,
            ),
            # 2. Reachable baritone.goto + baritone.stop idle check
            act(
                "baritone.goto",
                args={"x": 24, "y": 64, "z": 8, "radius": 1},
                name="04_baritone_goto_reachable",
                script_expect=ctx.check_script("check_baritone_arrived.py"),
            ),
            act(
                "baritone.stop",
                name="04_baritone_stop_after_arrival",
                script_expect=ctx.check_script("check_baritone_stopped.py"),
            ),
            act(
                "baritone.status",
                name="04_baritone_status_idle_after_stop",
                script_expect=ctx.check_script("check_baritone_stopped.py"),
            ),
            # 3. No breaking: unreachable hollow 5x5x5 glass box (98 blocks unchanged)
            {"cmd": "tp @s 0.5 64 0.5 0 0"},
            {"cmd": "fill 10 64 -2 14 68 2 minecraft:glass hollow"},
            act("wait", args={"ticks": 4}),
            _inspect_box_step(
                ctx,
                selector="minecraft:glass",
                x1=10,
                y1=64,
                z1=-2,
                x2=14,
                y2=68,
                z2=2,
                center_x=12,
                center_y=66,
                center_z=0,
                radius=4,
                name="04_baritone_glass_before",
                script_expect=ctx.check_script("check_baritone_unreachable_unchanged.py"),
            ),
            # Unnamed expected-failure negative step (verified by unchanged glass count below)
            act("baritone.goto", args={"x": 12, "y": 65, "z": 0, "radius": 0, "maximumFallbackRadius": 2}),
            _inspect_box_step(
                ctx,
                selector="minecraft:glass",
                x1=10,
                y1=64,
                z1=-2,
                x2=14,
                y2=68,
                z2=2,
                center_x=12,
                center_y=66,
                center_z=0,
                radius=4,
                name="04_baritone_glass_after_unchanged",
                script_expect=ctx.check_script("check_baritone_unreachable_unchanged.py"),
            ),
            act(
                "baritone.stop",
                name="04_baritone_stop_after_glass",
                script_expect=ctx.check_script("check_baritone_stopped.py"),
            ),
            {"cmd": "fill 10 64 -2 14 68 2 minecraft:air"},
            # 4. No placing: 1x1 stone pillar 6 high (y=64..69), goal top+1 (y=70), sentinel dirt before==after==1
            {"cmd": "tp @s 0.5 64 0.5 0 0"},
            {"cmd": "gamemode survival @s"},
            {"cmd": "clear @s"},
            {"cmd": "give @s minecraft:dirt 64"},
            {"cmd": "setblock 10 63 2 minecraft:dirt"},
            {"cmd": "fill 10 64 0 10 69 0 minecraft:stone"},
            act("wait", args={"ticks": 5}),
            _inspect_box_step(
                ctx,
                selector="minecraft:dirt",
                x1=7,
                y1=63,
                z1=-3,
                x2=13,
                y2=71,
                z2=3,
                center_x=10,
                center_y=67,
                center_z=0,
                radius=4,
                name="04_baritone_pillar_dirt_before",
                script_expect=ctx.check_script("check_baritone_unreachable_unchanged.py"),
            ),
            # Unnamed expected-failure negative step targeting pillar top+1 (y=70)
            act("baritone.goto", args={"x": 10, "y": 70, "z": 0, "radius": 0, "maximumFallbackRadius": 0}),
            _inspect_box_step(
                ctx,
                selector="minecraft:dirt",
                x1=7,
                y1=63,
                z1=-3,
                x2=13,
                y2=71,
                z2=3,
                center_x=10,
                center_y=67,
                center_z=0,
                radius=4,
                name="04_baritone_pillar_dirt_after_unchanged",
                script_expect=ctx.check_script("check_baritone_unreachable_unchanged.py"),
            ),
            act(
                "inventory.inspect",
                args={"compact": True} if ctx.root_forge else None,
                name="04_baritone_pillar_inventory_dirt_unchanged",
                script_expect=ctx.check_script("check_baritone_unreachable_unchanged.py"),
            ),
            act(
                "baritone.stop",
                name="04_baritone_stop_after_pillar",
                script_expect=ctx.check_script("check_baritone_stopped.py"),
            ),
            {"cmd": "gamemode creative @s"},
            {"cmd": "clear @s"},
            {"cmd": "fill 10 64 0 10 69 0 minecraft:air"},
            {"cmd": "setblock 10 63 2 minecraft:stone"},
            # 5. Checkpoint return via Baritone
            {"cmd": "tp @s 0.5 64 0.5 45 10"},
            act("world.checkpoint.save", args={"name": "baritone_home"}, name="04_baritone_checkpoint_save"),
            act(
                "teleport.safe",
                args={"x": 24.5, "y": 64.0, "z": 0.5, "yaw": 0.0, "pitch": 0.0, "safety": "auto", "settleTicks": 6},
                name="04_baritone_checkpoint_tp_away",
            ),
            act(
                "world.checkpoint.return",
                args={"name": "baritone_home", "radius": 1},
                name="04_baritone_checkpoint_return",
                script_expect=ctx.check_script("check_baritone_checkpoint_return.py"),
            ),
            act("world.checkpoint.delete", args={"name": "baritone_home"}, name="04_baritone_checkpoint_delete"),
            # 6. Tree harvest (survival + iron axe; mid-run tool-swap negative is unit-tested)
            {"cmd": "tp @s 0.5 64 0.5 0 0"},
            {"cmd": "clear @s"},
            {"cmd": "kill @e[type=minecraft:item,distance=..32]"},
            {"cmd": "fill 8 64 0 8 68 0 minecraft:oak_log"},
            {"cmd": "fill 6 67 -2 10 69 2 minecraft:oak_leaves[persistent=true] keep"},
            {"cmd": "gamemode survival @s"},
            {"cmd": "give @s minecraft:iron_axe 1"},
            act("wait", args={"ticks": 5}),
            act(
                "inventory.select",
                args={"item": "minecraft:iron_axe", "preferredHotbarSlot": 0},
                name="04_baritone_harvest_select_axe",
            ),
            act(
                "world.harvest.tree",
                args={"searchRadius": 16, "maximumLogs": 64, "minimumDrops": 1},
                name="04_baritone_harvest_tree",
                script_expect=ctx.check_script("check_baritone_harvest.py"),
            ),
            act(
                "baritone.status",
                name="04_baritone_status_after_harvest",
                script_expect=ctx.check_script("check_baritone_status.py"),
            ),
            {"cmd": "gamemode creative @s"},
            {"cmd": "clear @s"},
            {"cmd": "fill 6 64 -2 10 70 2 minecraft:air"},
            {"cmd": "kill @e[type=minecraft:item,distance=..32]"},
        ]
    )

    spec = base_spec(
        ctx,
        "Embedded pure-Java Baritone status, policy, navigation, non-destructive guards, checkpoints & tree harvest",
        template_world,
        "04_baritone",
        setup,
        steps,
    )
    spec["log"]["mustMatch"].append("baritone")
    return spec


def resolve_harness_dir(cli_out: str | None) -> Path:
    if cli_out:
        return Path(cli_out).resolve()
    workspaces = os.environ.get("CMA_CODEX_WORKSPACES_ROOT")
    if not workspaces:
        if os.name == "nt":
            local_appdata = os.environ.get("LOCALAPPDATA")
            if local_appdata:
                workspaces = str(Path(local_appdata) / "codex-workspaces")
        else:
            xdg = os.environ.get("XDG_DATA_HOME") or str(Path.home() / ".local" / "share")
            workspaces = str(Path(xdg) / "codex-workspaces")
    if not workspaces:
        raise SystemExit(
            "CMA_CODEX_WORKSPACES_ROOT environment variable is not set and --out-dir was not given."
        )
    return (Path(workspaces) / "CodexMinecraftAugment" / "harness" / "cma-selftest").resolve()


def _protocol_path_for_target(ctx: TargetContext) -> Path:
    proto_dir = REPO_ROOT / "protocol"
    if ctx.root_forge:
        return proto_dir / "actions-root-1.18.2.json"
    if ctx.mc == "1.18.2":
        return proto_dir / "actions-1.18.2-fabric.json"
    if ctx.is_26x:
        return proto_dir / "actions-26.1.json"
    return proto_dir / f"actions-{ctx.mc}.json"


def _target_supports_baritone_actions(ctx: TargetContext) -> bool:
    proto_path = _protocol_path_for_target(ctx)
    if not proto_path.is_file():
        return False
    try:
        data = json.loads(proto_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return False
    actions = data.get("actions")
    return isinstance(actions, list) and "baritone.status" in actions


def main(argv: List[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Generate CMA multi-version mc-check self-test specs.")
    parser.add_argument(
        "--out-dir",
        default=None,
        help="Output harness dir (default: <CMA_CODEX_WORKSPACES_ROOT>/CodexMinecraftAugment/harness/cma-selftest).",
    )
    parser.add_argument("--targets", default="", help="Optional comma-separated subset of target IDs.")
    args = parser.parse_args(argv)

    template = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    harness_dir = resolve_harness_dir(args.out_dir)
    checks_dir = harness_dir / "checks"
    specs_root = harness_dir / "specs"
    checks_dir.mkdir(parents=True, exist_ok=True)
    specs_root.mkdir(parents=True, exist_ok=True)

    # Copy cma_check_common.py + all self-test check scripts into shadow workspace.
    common_lib_src = resolve_common_lib_src()
    shutil.copy2(common_lib_src, checks_dir / "cma_check_common.py")
    for src in sorted(CHECKS_SRC_DIR.glob("*.py")):
        shutil.copy2(src, checks_dir / src.name)

    selected = {t.strip() for t in args.targets.split(",") if t.strip()}
    template_world: str = template["templateWorld"]

    resolved_targets: Dict[str, Any] = {}
    total_specs = 0
    baritone_supported_flags: List[bool] = []
    for target_id, tcfg in template["targets"].items():
        if selected and target_id not in selected:
            continue
        resolved_targets[target_id] = tcfg
        ctx = TargetContext(target_id, tcfg, checks_dir)
        target_spec_dir = specs_root / target_id
        target_spec_dir.mkdir(parents=True, exist_ok=True)

        supports_baritone = _target_supports_baritone_actions(ctx)
        baritone_supported_flags.append(supports_baritone)

        batches = {
            "01-core-safety-client.json": build_batch_01(ctx, template_world),
            "02-world-inventory-observe.json": build_batch_02(ctx, template_world),
            "03-screens-gui-input.json": build_batch_03(ctx, template_world),
        }
        if supports_baritone:
            batches["04-baritone-navigation.json"] = build_batch_04(ctx, template_world)
        else:
            stale_b4 = target_spec_dir / "04-baritone-navigation.json"
            if stale_b4.exists():
                stale_b4.unlink()
        for filename, spec in batches.items():
            (target_spec_dir / filename).write_text(
                json.dumps(spec, indent=2) + "\n", encoding="utf-8"
            )
            total_specs += 1

    emitted_batches = [
        b for b in template["batches"] if b != "04-baritone-navigation.json"
    ]
    if baritone_supported_flags and all(baritone_supported_flags):
        emitted_batches.append("04-baritone-navigation.json")

    resolved_cfg = {
        "project": template["project"],
        "namespace": template["namespace"],
        "templateWorld": template_world,
        "batches": emitted_batches,
        "targets": resolved_targets,
    }
    (harness_dir / "targets.json").write_text(
        json.dumps(resolved_cfg, indent=2) + "\n", encoding="utf-8"
    )

    print(
        f"Generated {total_specs} specs across {len(resolved_targets)} targets in {harness_dir}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
