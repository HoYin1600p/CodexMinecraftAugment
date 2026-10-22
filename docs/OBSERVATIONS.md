# Local Observations

## Purpose

The observation subsystem gives an automation client a visual framebuffer plus Minecraft's semantic understanding of the current screen and crosshair target. It is local-only in version `0.5.0`.

## Output Contract

CMA writes:

```text
<external-runtime>/observations/latest.jpg
<external-runtime>/observations/latest.json
<external-runtime>/observations/history/<frame>-<utc-time>.jpg
<external-runtime>/observations/history/<frame>-<utc-time>.json
```

`<external-runtime>` is the per-instance directory resolved by `CmaRuntimePaths`;
it is outside the Minecraft game directory. See the repository README for default
operating-system locations and the `CMA_RUNTIME_ROOT` override.

`latest.json` is written last and acts as the commit marker. Its `image.sha256` field identifies the expected bytes in `latest.jpg`. A reader should:

1. Read and parse `latest.json`.
2. Read `latest.jpg`.
3. Verify the JPEG SHA-256 against the manifest.
4. Retry from step 1 if the hash differs.

Every observation has an increasing frame ID, UTC timestamp, monotonic capture timestamp, and one or more reasons.

Schema version `2` adds `crosshair`. It reports `unavailable`, `miss`, `block`, or `entity`; block hits include registry ID, position, state properties, block-entity/fluid identity, face, distance, and visibility, while entity hits include registry ID, UUID, position, bounds, name, distance, visibility, and living health when available.

Schema version `3` adds `image.sceneSha256`, a quantized center-region fingerprint sampled before JPEG scaling and encoding. CMA uses it to detect a world image that remains unchanged while player position or camera rotation changes, without relying on HUD or waypoint pixels near the edges of the frame.

Schema version `4` adds `inventory`. It reports the synchronized menu
class/type/ID/state, selected hotbar slot and stack, carried stack, stable
fingerprint, and every menu slot with role, indexes, position, pickup/place state,
and item metadata. Each non-empty stack includes complete typed `nbtSnbt` plus a
structured `nbt` object. For example, a Temporal Index selection is available at
`selectedHotbarStack.nbt.TemporalIndexData.SelectedSlot`. NBT participates in the
fingerprint, so an internal selection change makes an old guarded click stale. Use
`inventory.inspect` for a fresh read that does not require framebuffer capture.

## Capture Triggers

- first semantic poll after CMA starts
- screen instance, viewport, GUI scale, player-presence, dimension, or game-mode change
- widget text, bounds-related identity, visibility, active state, focus, value, selection, or scroll change
- completion of a potentially display-changing CMA action
- explicit `/cma observe` or `/cma observe capture`
- optional heartbeat, **off by default** (`heartbeatEnabled=false`; interval `heartbeatTicks`, 100 ticks)

Heartbeat captures exist for visual testing, not for ordinary control: agents capture
on demand (`observe.capture`), and screen changes and completed actions still trigger
captures. Agents should enable it themselves with `observe.heartbeat intervalTicks=100`
(or shorter) when testing rendering mods (Distant Horizons, VRO, Embeddium, shaders),
hunting flicker, corruption or frozen frames, or watching a scene over time, and
turn it off (`intervalTicks=0`, or omit the argument to return to the config) when
that test ends. A 5 s still can miss one-frame flicker; use a shorter interval or
explicit captures around the suspect moment. The override is cleared on logout.

Only one capture is processed at a time. Additional triggers are coalesced by reason and produce a fresh frame after the worker becomes available. CMA does not accumulate a video-style frame backlog.

## Rendered Text (`screen.inspect includeText=true`)

Widgets only cover `Screen.children()` and renderables. Many mod screens draw
labels, tabs, stat panels, item icons and tooltips directly. With
`includeText=true`, `screen.inspect` records everything the open screen draws during
the next 1-5 frames (from Forge `DrawScreenEvent.Pre` at highest priority to the
screen's own content; with `overlays=true` until `Post` at lowest priority, so overlays
other mods draw afterwards, such as JEI's ingredient list, are included) through HEAD-only hooks on
`Font.drawInternal`, `ItemRenderer.renderGuiItem` and `Screen.renderTooltipInternal`.
Each entry has `source` (`font`, `item` or `tooltip`), `text` (item entries are the
registry ID plus `xN` count), GUI `x`/`y` (model-view and pose transforms applied),
and RGB `color`. Entries are de-duplicated (shadows, repeated frames), sorted top to
bottom, and bounded to 500. Nothing is recorded unless armed, and never during a
benchmark. This reads what was drawn, not how it looks: use `observe.capture` for
appearance.

The Fabric/NeoForge/Forge editions (1.18.2, 1.21.1, 26.x) accept the same arguments and
return the same `textCapture` / `text` fields. They record through the shared
`RenderedTextLog` (the hooks `observe.hover_capture includeText` uses), armed for the
next `frames` frames that draw the open screen and limited to the screen's own draw
(`Screen.renderWithTooltip` on 1.21.1, `Screen.extractRenderStateWithTooltipAndSubtitles` on 26.x,
the `Screen.render` call in `GameRenderer.render` on 1.18.2), so the in-game HUD beneath is not recorded.
`overlays` is accepted but has no effect (no item-list overlay hooks). Editions also return
`viewport` and `widgetCount`; `actionableOnly` keeps widgets with positive bounds. On 26.x, button labels
drawn through widget text collectors can be missing from `text` (the same limit as hover capture).
`screen.width` / `screen.height` are GUI-scaled everywhere (framebuffer / `viewport.guiScale`), so
a different size on two instances means a different window or GUI scale, not a different meaning.

## Semantic Widgets

The inspector walks `Screen.children()`, additional renderable controls, and nested public container children. It recognizes:

- buttons
- cycle buttons and their values
- text fields, values, selections, and cursor positions
- sliders
- selection lists, scroll state, entry count, and selection
- generic `AbstractWidget` controls
- other public GUI listeners

Known controls include their class, type, text, GUI-scaled bounds, visible/active/focused/hovered state, attributes, and stable element ID. Custom draw-only controls that expose no public listener or geometry remain visible in the JPEG but cannot yet be clicked semantically.

## Element Clicks

Use:

```text
/cma observe click <frame-id> <element-id> [mouse-button]
```

The frame ID must be the latest completed frame. Before dispatching the click, CMA re-inspects the screen and compares its semantic fingerprint with the requested frame. A changed screen or widget tree is rejected, and CMA requests a replacement observation.

`observe.click_current` accepts a stable element ID without a frame ID. It resolves
that ID against the current live screen and is intended for benign heartbeat races.
It still rejects missing, hidden, inactive, or changed semantic elements.

Both semantic click actions accept an optional GLFW `modifiers` mask: Shift `1`,
Control `2`, Alt `4`, and Super `8`. Masks may be combined. CMA scopes this synthetic
state to the click dispatch so screens using Minecraft's static modifier helpers see
the requested modifier without persistent or native desktop key state.

Coordinates in the manifest and click API are GUI-scaled coordinates. The mouse record distinguishes GLFW window, framebuffer, and GUI-scaled coordinates so high-DPI displays remain unambiguous.

## Performance

Framebuffer texture download is performed at render-tick end. Native pixel conversion, optional downscaling, JPEG encoding, SHA-256, and disk writes are moved to a daemon worker. The worker retains at most one image; triggers arriving while it runs are coalesced.

Each manifest reports semantic inspection, framebuffer readback, pixel conversion, JPEG encoding, image writing, and pre-manifest elapsed times. `/cma observe status` also reports completed/failed captures, coalesced requests, latest and average total duration, image bytes, widget count, and paths.

The defaults are:

```text
semanticPollTicks = 4
heartbeatEnabled = false
heartbeatTicks = 100
captureAfterActions = true
postActionDelayTicks = 2
historyLimit = 100
maxImageWidth = 1280
jpegQuality = 0.84
```

Set `historyLimit` to `0` to retain only the latest pair. Set `heartbeatEnabled` to `true` to keep unchanged-state heartbeat captures on permanently for an instance (prefer the per-session `observe.heartbeat` action).

## Sound events

`observe.sounds` lets automated tests check which sounds play instead of listening. `mode=start`
clears a ring buffer (2000 entries, oldest dropped first) and begins recording; `mode=read`
(default) returns `data.sounds`; `mode=stop` ends recording but keeps the buffer until the next
start. The recorder hooks `SoundEngine.play`, so it sees sounds from both client-side code and
server packets, including positioned block and entity sounds and UI sounds.

```json
{"action":"observe.sounds","args":{"mode":"read","contains":"stone"}}
{"recording":true,"buffered":1,"capacity":2000,"totalRecorded":1,"dropped":0,"tick":8120,"count":1,
 "sounds":[{"id":"minecraft:block.stone.break","category":"blocks","x":10.5,"y":64.5,"z":-3.5,
            "volume":1.0,"pitch":0.8,"tick":8118,"gameTime":9440}]}
```

`since` keeps entries whose client `tick` is at least the value; `contains` keeps ids containing
the text (case-insensitive). `volume` and `pitch` are the instance's requested values after the
sound's own variation, before the player's volume sliders. UI sounds report position 0,0,0.
Available in every edition; it is not cleared on logout, so start it after joining a world.

## GUI probes: tooltips, creative tabs and block states

Three read/select actions let automated GUI tests assert on what a player would see. All editions answer with the
same shapes (one shared `GuiProbe` core, thin per-edition game reads).

`inventory.tooltip` returns the tooltip lines the game would show for a stack, without hovering. Give exactly one of
`slot` (player inventory slot, 0-8 hotbar, 36-39 armor, 40 offhand), `menuSlot` (slot of the open container menu),
`held` (`true`: main hand) or `item` (item id plus NBT on 1.18.2 or components on 1.21+, built client-side);
`advanced` (default `false`) adds the F3+H lines. Two sources, none, or an empty stack are rejected.
`data.lines` is plain text, `data.linesRaw` is one component JSON string per line.

```json
{"action":"inventory.tooltip","args":{"held":true}}
{"item":"minecraft:diamond_sword","count":1,"source":"held item","advanced":false,
 "lines":["Diamond Sword","Test lore","","When in Main Hand:"," 7 Attack Damage"," 1.6 Attack Speed"],
 "linesRaw":["{\"text\":\"\",\"extra\":[{\"translate\":\"item.minecraft.diamond_sword\"}],\"color\":\"white\"}",
             "{\"text\":\"Test lore\",\"color\":\"dark_purple\",\"italic\":true}", "..."]}
```

`screen.creative_tab` selects a creative tab while the creative inventory is open (open it with `key.raw`
`key.keyboard.e`; see the single-press binding note in `docs/agent/KNOWN_PITFALLS.md`). `tab` is a registry id such as
`minecraft:building_blocks` or `buildscape:buildscape_tab`; optional `limit` (default 256) caps `data.items`.
Forge 1.18.2 tabs have no registry id: `minecraft:<name>` selects a vanilla tab and `namespace:key` a modded tab by
its language key (a trailing `_tab` is ignored, so `buildscape:buildscape_tab` finds the key `buildscape`).

```json
{"action":"screen.creative_tab","args":{"tab":"buildscape:buildscape_tab","limit":2}}
{"tab":"buildscape:buildscape_tab","title":"Buildscape","page":0,"itemCount":3154,"truncated":true,
 "items":[{"id":"buildscape:bit_copper_block","name":"Bit Copper Block","count":1},
          {"id":"buildscape:bit_copper_block_stairs","name":"Bit Copper Block Stairs","count":1}]}
```

`world.inspect.block` (`x`, `y`, `z`) reads one loaded block: `data.id`, `data.properties` (state property to string)
and, for a block entity, `data.blockEntityType` and `data.blockEntity` (its NBT as SNBT text). An unloaded position
answers `loaded: false`.

```json
{"action":"world.inspect.block","args":{"x":1,"y":191,"z":0}}
{"pos":{"x":1,"y":191,"z":0},"loaded":true,"id":"minecraft:chest",
 "properties":{"facing":"north","type":"single","waterlogged":"false"},
 "blockEntityType":"minecraft:chest","blockEntity":"{Items:[],id:\"minecraft:chest\",x:1,y:191,z:0}"}
```

## Pick-block, scheduled ticks, particles and hover text

Four more probes for automated behaviour tests. Every edition answers with the same shapes (shared `GuiProbe`,
`ParticleCensus` and `RenderedTextLog` cores, thin per-edition game reads).

`world.pick_block` runs the game's own middle-click code (`Minecraft.pickBlock()` through a Mixin invoker) on the
crosshair target, so aim first with `world.aim.block`. `sneak` holds the sneak key until the player really sneaks (some
blocks read it); `control` makes Control read as held, which in creative mode copies the block entity's data. The answer
is the picked stack: `data.hitType` (`block`, `entity`, `miss`), `data.target`, `data.item`, `data.count`, `data.nbt`
(the stack's tag as SNBT on 1.18.2, its component patch on 1.21+; empty when none), `data.hasNbt` and
`data.selectedSlot`. A miss fails with the same data. Creative mode puts the stack in the hotbar; survival only selects
a matching stack the player already carries. On 1.21+ the server answers the pick, so the action waits (at most 20
ticks) for the selected stack to change.

```json
{"action":"world.pick_block","args":{"control":true}}
{"hitType":"block","target":"minecraft:chest","sneak":false,"control":true,"item":"minecraft:chest","count":1,
 "hasNbt":true,"nbt":"{BlockEntityTag:{Items:[],id:\"minecraft:chest\",x:4,y:-60,z:2},display:{Lore:['\"(+NBT)\"']}}",
 "selectedSlot":2}
```

`world.inspect.ticks` (`x`, `y`, `z`, optional `block` and `fluid` ids) reads the integrated server's scheduled-tick
queues at one position: `data.blockTickScheduled`, `data.fluidTickScheduled` and `data.pendingCount` (the whole level's
queues; `blockTickCount` and `fluidTickCount` split it). The block and fluid default to the ones at the position, so a
waterlogged block is checked for a scheduled water tick. Ticks run: a water update is queued for five ticks, so read it
inside a native plan right after the change. It fails with `no_integrated_server` in a remote world.

```json
{"action":"world.inspect.ticks","args":{"x":8,"y":-60,"z":2}}
{"pos":{"x":8,"y":-60,"z":2},"block":"minecraft:oak_stairs","fluid":"minecraft:water","blockTickScheduled":false,
 "fluidTickScheduled":true,"pendingCount":20,"blockTickCount":0,"fluidTickCount":20}
```

`observe.particles` is a read-only census of the live client particles (`type` id or `*`, `centerX/Y/Z` with `radius`,
`limit` of listed particles, default 64). `data.count` counts the matches, `data.engineTotal` every live particle,
`data.byType` maps type ids to counts, `data.bbox` is the matches' bounding box (null when none), `data.colors` the top
eight `r,g,b` buckets (0-255) and `data.particles` the first `limit` matches with position, colour and age. A Mixin on
particle creation remembers each particle's type; particles added without one (for example firework sparks) report
`unknown:<class>`. Particles live a few seconds, so read soon after causing them. `data.bbox` is `null` (editions) or
absent (Forge 1.18.2) when nothing matches. Only sprite particles carry a colour on 26.x; other particles read white.

```json
{"action":"observe.particles","args":{"type":"minecraft:end_rod","limit":1}}
{"count":50,"engineTotal":63,"byType":{"minecraft:end_rod":50},
 "bbox":{"min":{"x":-0.68,"y":-59.84,"z":5.37},"max":{"x":1.55,"y":-58.15,"z":7.82}},
 "colors":[{"r":255,"g":255,"b":255,"hex":"#ffffff","count":50}],"truncated":true,
 "particles":[{"type":"minecraft:end_rod","x":0.71,"y":-58.24,"z":6.21,"r":255,"g":255,"b":255,"age":18}]}
```

`inventory.tooltip` takes `modifiers` (GLFW mask, Shift = 1) so lines that appear only while Shift is held are read
(`Screen.hasShiftDown` sees the synthetic mask). `observe.hover_capture` takes `includeText:true` and then also returns
`data.text`, every string, item icon and tooltip line drawn while the hover was held, each `{source, text, x, y, color}`
with `source` `tooltip`, `item` or `font` and GUI coordinates, plus `data.textCapture` (`complete`, `truncated`,
`no_font_calls`, `no_frame`). On 26.x the held hover now reaches the rendered screen (before, no tooltip was drawn in
the captured image on 26.2).

```json
{"action":"observe.hover_capture","args":{"menuId":0,"slotIndex":48,"modifiers":1,"includeText":true}}
{"captured":true,"modifiers":1,"textCapture":"complete",
 "text":[{"source":"tooltip","text":"Shulker Box","x":412,"y":267,"color":16777215},
         {"source":"tooltip","text":"Dirt x3","x":412,"y":279,"color":16777215}]}
```
