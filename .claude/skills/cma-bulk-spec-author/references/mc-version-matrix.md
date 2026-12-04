# Minecraft Cross-Version Command, NBT & Data Matrix (1.18.2 – 26.3)

Use this matrix inside your `TargetContext(mc, loader)` spec builder so one modular Python test definition emits valid specs across every supported Minecraft version.

## 1. Gamerules & World Setup

| Behaviour | `1.18.2` – `1.21.11` | `26.1` / `26.2` / `26.3` |
| --- | --- | --- |
| Stop daylight cycle | `gamerule doDaylightCycle false` | `gamerule advance_time false` *(also `time pause`)* |
| Stop weather cycle | `gamerule doWeatherCycle false` | `gamerule advance_weather false` |
| Stop mob spawning | `gamerule doMobSpawning false` | `gamerule spawn_mobs false` |
| Disable mob griefing | `gamerule mobGriefing false` | `gamerule mob_griefing false` |
| Random tick speed | `gamerule randomTickSpeed <N>` | `gamerule random_tick_speed <N>` |
| Stop fire spread | `gamerule doFireTick false` | `gamerule fire_spread_radius_around_player 0` *(or check exact 26.x rule)* |

> Always restore modified gamerules (`randomTickSpeed` / `random_tick_speed`) immediately after the test step finishes.

## 2. Item Stacks, NBT vs Data Components, & Offhand

| Area | `1.18.2` & `1.20.1` (Legacy NBT) | `1.21.1` – `1.21.4` (Data Components) | `1.21.5+` – `26.x` (Equipment Split) |
| --- | --- | --- | --- |
| `/give` syntax with custom data | `give @s mod:item{Key:Val} 1` | `give @s mod:item[component=val] 1` | `give @s mod:item[component=val] 1` |
| Serialized item count key | `Count:5b` | `count:5` | `count:5` |
| Serialized item id key | `id:"mod:item"` | `id:"mod:item"` | `id:"mod:item"` |
| Player offhand NBT path | `Inventory[{Slot:-106b}]` | `Inventory[{Slot:-106b}]` | `equipment.offhand` *(removed from `Inventory`!)* |
| Mob armor/hand NBT | `ArmorItems:[...]` / `HandItems:[...]` | `ArmorItems:[...]` / `HandItems:[...]` | `equipment:{feet:{...},mainhand:{...}}` |
| Equipping item via command | `item replace entity @s weapon.offhand with <item>` | Same (`item replace ...` works on all `1.18.2+`!) | Same (`item replace ...` is version-safe!) |

**Rule of thumb:** Prefer `/item replace entity ...` over `/data merge entity` for equipping players/mobs — it works uniformly from `1.18.2` through `26.3`.

## 3. Datapack & Resource Paths Inside Mod JARs

| Asset / Data Type | `1.18.2` – `1.20.4` | `1.21.0+` – `26.x` |
| --- | --- | --- |
| Recipes folder | `data/<ns>/recipes/` | `data/<ns>/recipe/` |
| Loot tables folder | `data/<ns>/loot_tables/` | `data/<ns>/loot_table/` |
| Block tags folder | `data/<ns>/tags/blocks/` | `data/<ns>/tags/block/` |
| Item tags folder | `data/<ns>/tags/items/` | `data/<ns>/tags/item/` |
| Advancements folder | `data/<ns>/advancements/` | `data/<ns>/advancement/` |
| Structures folder | `data/<ns>/structures/` | `data/<ns>/structure/` |

Keep this split in mind when writing static JAR scanners or verifying mod assets/recipes across versions.

## 4. Creative Tabs & Screen Handling

| Feature | `1.18.2` | `1.20.1+` – `26.x` |
| --- | --- | --- |
| `screen.creative_tab` matching | Legacy `CreativeModeTab` language/recipe keys (`GuiProbe.legacyTabMatches` strips `_`, not `.`). Check live `screen.inspect` or pass display name/tab id verified on 1.18.2. | Registry-backed `CreativeModeTab` resource locations (`modid:tab_name`) or localized title. |
| Portable screen open & widget click | Use `key.raw` (`key.keyboard.e`, `key.keyboard.escape`), `mc-check` `clickWidget` (`contains`), and `sleepMs` + `screen.inspect`. (`key.tap`, `wait.screen`, and `observe.click_text` are absent on `1.20.1`–`1.21.9` editions.) | Same portable pattern works on all `1.18.2`–`26.3`; on `1.21.6+` (`GuiRenderState`) and `26.x`, verify `data.textCapture` on `screen.inspect(includeText=true)`. |
| `PauseScreen` `"Mods"` button | **Forge `1.18.2` has NO `"Mods"` button on `PauseScreen`** — it only patches `TitleScreen`. Check `TitleScreen` at batch end (`client.disconnect`) or assert via `assert.mod`. | Present on Forge `1.20.1+`, NeoForge `1.21.1+`, and Fabric when Mod Menu is installed (`clickWidget {"contains": "Mods"}`). |

## 5. Additional Cross-Version Block, Entity & NBT Shifts

| Area | `1.18.2` | `1.20.1` – `1.21.1` | `1.21.5+` – `26.x` |
| --- | --- | --- | --- |
| Sign text NBT | `Text1:'"..."'` .. `Text4:'"..."'` | `front_text:{messages:['"..."',...]}` | `front_text:{messages:["...",...]}` *(plain SNBT strings)* |
| Vanilla chain block/item ID | `minecraft:chain` | `minecraft:chain` | `minecraft:iron_chain` on **`1.21.9+`** (`minecraft:chain` on `<= 1.21.8`) |
| Enderman aggro NBT | `AngerTime` | `AngerTime` | `anger_end_time` (`-1L`/`0L`) on **`26.x`** |
| CMA `inventory.inspect` args | `{}` or `{"compact": true}` | **Must be `{}`** (`compact` returns HTTP 400 on editions) | **Must be `{}`** on editions |
| CMA `jei.*` actions | Available on `1.18.2` Forge root | Not registered on editions | Not registered on editions |

## 6. Loader-Specific Notes (Forge / NeoForge / Fabric)

- **Config file locations:**
  - Forge/NeoForge mods commonly write `config/<modid>-client.toml`, `config/<modid>-common.toml`, or `saves/<world>/serverconfig/<modid>-server.toml` (or JSON under `config/`).
  - Fabric mods commonly write `config/<modid>.json` or `config/<modid>.toml` (or use `ForgeConfigAPIPort`).
  - Parameterize expected config paths per loader in `targets.json` or `TargetContext` rather than hardcoding one file name.
- **Registry / JEI / ModMenu differences:**
  - Do not assume optional companion mods (ModMenu, Cloth Config, JEI) are installed unless listed in the test instance's preflight config.
- **Server-side command feedback ticks:**
  - `1.18.2` and `26.x` can occasionally need 4–6 ticks (`feedbackTicks: 4` or `6`) for complex `/data get` or `/execute` checks immediately after block entity mutations.
