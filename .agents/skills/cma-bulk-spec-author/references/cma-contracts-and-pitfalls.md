# CMA Response Contracts & Battle-Tested In-Game Pitfalls

Every item below caused real broken batches in multi-version CMA bulk test runs. Encode them into spec builders and lint against them before launching any client.

---

## 1. CMA Root (`1.18.2` Forge) vs CMA Editions (`1.18.2` Fabric, `1.20.1+`) Contracts

| CMA Action | Root `1.18.2` Forge JSON Path | Editions (`1.18.2` Fabric, `1.20.1+`) JSON Path | Portable Approach |
| --- | --- | --- | --- |
| `screen.inspect` (class) | `data.screen.className` | `data.class` | Use `cma_check_common.get_screen_class(data)` |
| `screen.inspect` (title) | `data.screen.title` | `data.title` | Use `cma_check_common.get_screen_title(data)` |
| `screen.inspect` (`includeText: true`) | `data.text[*].text` + `data.widgets[*].text` | `data.text[*].text` + `data.widgets[*].text` | Use `cma_check_common.get_screen_text(data)` (also joins glyph fragments) |
| `inventory.inspect` | `data.inventory.slots[*].stack.{itemId,count}` | `data.slots[*].{item,count}` | Use `cma_check_common.get_inventory_slots(data)` |
| `world.inspect.block` (block entity) | `data.blockEntity` *(SNBT string!)* | `data.blockEntity` *(SNBT string!)* | **NEVER** use `data.blockEntitySnbt` or assume a dict; use `cma_check_common.get_block_entity_snbt(data)` |
| `world.inspect.blocks` (match count) | `data.matchesFound` | `data.matched` | Assert on **`data.blocks`** with `{"path": "data.blocks", "count": {"gte": N}}` or use `cma_check_common.get_blocks_list(data)` |
| `observe.capture` (image file) | `shots/000-<name>.jpg` | `shots/000-<name>.jpg` | Preserve actual file extension (`.jpg` or `.png`); never hardcode `.png` |

---

## 2. In-Game Mechanics & Timing Pitfalls

### Held Item Selection (`inventory.select`)
- **Pitfall:** `inventory.select` changes the local selected hotbar slot, but `ServerboundSetCarriedItemPacket` does not always flush on the exact same tick. Running a server-side command or right-click immediately after can act on the *previous* slot.
- **Fix:** Wait `250ms` after `inventory.select` (and aim at the sky, e.g., `pitch=-60`, before right-click-air item actions so you do not accidentally interact with the ground block).

### Slime Blocks & Sticky Pistons
- **Pitfall:** Placing a slime block directly on the test floor (`Y`) glues the slime block to the floor blocks and exceeds the 12-block piston push limit.
- **Fix:** Always build piston/slime test rigs elevated at least **`Y+1`** above the floor (or surround with immovable blocks like glazed terracotta/obsidian).

### Negative Block Coordinates
- **Pitfall:** Block `(x, y, z) = (2, -60, -8)` spans `z in [-8.0, -7.0]`, so its center is **`-7.5`**, NOT `-8.5`! Using `z - 0.5` instead of `z + 0.5` aims at the adjacent block `z = -9`.
- **Fix:** The center of integer block `(x, y, z)` is **always** `(x + 0.5, y + 0.5, z + 0.5)` for both positive and negative coordinates.

### Piglin Chest / Container Reaction Tests
- **Pitfall:** Unarmored players get attacked immediately; unconstrained Piglins wander out of range; checking too early misses the brain sensor tick.
- **Fix:** Equip golden boots (`/item replace entity @s armor.feet with minecraft:golden_boots`), enclose the Piglin in a 1x1 fence pen beside the container, switch to survival briefly if needed, and allow **`900ms`** settle time for the Piglin brain sensor to trigger before checking aggro/state.

### Redstone Comparators & Pulses
- **Pitfall 1:** Placing a comparator on air or non-solid blocks causes it to pop off; setting a container's NBT with `/data merge block` does not always trigger a block-comparator update until a neighbor update occurs.
- **Fix 1:** Place a solid support block underneath and trigger an update (or place the comparator *after* filling the container).
- **Pitfall 2:** Lightning rods emit an 8-tick (400 ms) pulse that expires before a slow polling check sees it.
- **Fix 2:** Wire short redstone pulses into a latch (sticky piston pushing a redstone block, or copper bulb on 1.21+) and inspect the latched block state.

### Dropped Items & Player Pickup Radius
- **Pitfall:** Players pick up dropped items within ~1.5–2 blocks (wider when moving/lagging), causing item-drop checks to flake.
- **Fix:** Teleport the player **6+ blocks away** before breaking blocks or inspecting dropped item entities (`world.inspect.entities`).

### Entity / Block-Entity Spawn & Chunk Readiness
- **Pitfall:** Commands in unloaded chunks silently fail; newly placed blocks with ticking block entities may need 2–5 ticks to initialize state.
- **Fix:** Keep test arenas within 32 blocks of `(0, Y, 0)` (spawn/player chunks), wait `options.settleMs: 3000` after world entry, and poll read actions with `retries` + `retryDelayMs`.

### Chat / Command Length Cap (256 Characters)
- **Pitfall:** Minecraft silently truncates chat-dispatched commands at 256 characters, producing cryptic syntax errors mid-batch.
- **Fix:** Enforce a hard **240-character** limit in `lint_mc_check_specs.py` (leaving margin for leading `/` and variable expansion).

### Screen Text Glyph Fragmentation
- **Pitfall:** Mod screens sometimes render a single label across multiple draw calls (e.g., styled text spans or individual characters).
- **Fix:** `cma_check_common.get_screen_text(data)` concatenates `data.text[*].text` and `data.widgets[*].text` cleanly; check substrings against the joined text rather than assuming a single array entry holds the whole label.

### Nested Menus & `screen.close` (Root vs Editions)
- **Pitfall:** Root `1.18.2` `screen.close` loops to close parent screens, whereas CMA Editions (`1.20.1`–`26.x`) call `screen.onClose()` **once** and fail if a parent screen remains open. Closing `Pause -> Options -> Controls -> Key Binds` with a single `screen.close` leaves `ControlsScreen` open (pausing singleplayer!) and breaks every remaining step in the batch.
- **Fix:** Unwind `N`-deep menus with `N - 1` calls to `key.raw {"key": "key.keyboard.escape", "ticks": 2}` + `sleepMs: 250` before the final `screen.close`.

### Floor-Block Aim Clipping & `/tp` -> `world.aim.block` Race
- **Pitfall 1:** Calling `world.aim.block` immediately after a server `/tp` can execute before `ClientboundPlayerPositionPacket` reaches the client, aiming from the old position.
- **Pitfall 2:** On `1.18.2`, aiming at a floor block `(x, Y_FLOOR, z)` from 2+ blocks away without `"face": "up"` aims at the block center `(x+0.5, Y_FLOOR+0.5, z+0.5)` below the floor plane, so the ray clips the closer floor block (`z - 1`) and places blocks in front of the player's face!
- **Fix:** Sleep `200–250ms` after `/tp`, pass `retries` on `world.aim.block`, and for floor-block placements stand ~1 block back (`pitch ~58`), pass `"face": "up"` to `world.aim.block`, and pass explicit `x, y, z` to `world.use.block`.

### Forge/NeoForge Input Hooks vs `world.pick_block`
- **Pitfall:** CMA's `world.pick_block` calls `Minecraft.pickBlock()` directly, bypassing Forge `ClickInputEvent` and Forge/NeoForge `InteractionKeyMappingTriggered` in `handleKeybinds()`. Mods that hook middle-click (e.g., color-sampling brushes) never trigger under `world.pick_block` on Forge/NeoForge even though they work on Fabric (`MinecraftMixin`).
- **Fix:** Keep `world.pick_block` for vanilla pick-block checks, and use `key.press {"key": "key.pickItem"}` + `sleepMs: 120` + `key.release_all {}` whenever testing mod middle-click hooks.

### Fabric Pre-`26.x` Intermediary Screen Class Names
- **Pitfall:** On Fabric `1.18.2`–`1.21.11`, vanilla screen classes report intermediary names (`net.minecraft.class_490` Inventory, `class_481` Creative, `class_476` Container, `class_433` Pause, `class_442` Title), whereas `26.x` Fabric is unobfuscated. Asserting only Mojmap substrings (`"inventory" in cls.lower()`) fails on all pre-`26.x` Fabric targets.
- **Fix:** Match intermediary class IDs (`class_490`/`class_481`/`class_476`) or screen title/text alongside Mojmap names, and explicitly reject `class_433`/`class_442`/`"game menu"`.

### `NoAI:1b` Mobs & Command-Bypassed BlockEntity Menu Previews
- **Pitfall 1:** Mobs summoned with `NoAI:1b` skip `checkInsideBlocks()` and `stepOn()`, so they never trigger weighted pressure plates or block step hooks (magma/honey).
- **Fix 1:** Use falling `minecraft:item` entities for weighted pressure plates, or AI-enabled mobs inside a 1x1 glass pen for `stepOn()` checks.
- **Pitfall 2:** Server commands (`/item replace block`, `/data merge block`) mutate a `BlockEntity` directly without running `AbstractContainerMenu` listeners (`slotsChanged()` / constructor preview updates), leaving virtual output/preview slots empty.
- **Fix 2:** Open the container screen (`world.use.block` with explicit `x, y, z` + `retries` so sequential `menuId`s never drift) to trigger real menu updates or click slots inside the open menu.

### Deterministic Survival-Mining Drop Pickup
- **Pitfall:** Survival-mined drops can bounce just outside player pickup radius, flaking `inventory.inspect`.
- **Fix:** After `world.mine.block`, run `tp @e[type=minecraft:item,distance=..8] @s` + `sleepMs: 250` before `inventory.inspect`.
