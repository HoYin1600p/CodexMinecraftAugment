# Vault Hunters integration (`vault.*` actions)

CMA can read and, in singleplayer test worlds, adjust a running Vault Hunters
(`the_vault`) vault. The goal is testing: find the cake, list chests and spawners
in a room, check the clock and modifiers, and set up a situation (more time, a
paused clock, a modifier, a finished objective) without chat commands or
screenshots.

## Availability and gating

- The integration is optional. Vault Hunters is all-rights-reserved and is never a
  compile dependency or bundled. CMA resolves a fixed allowlist of Vault classes,
  static data-key fields and methods by exact name the first time a `vault.*`
  action runs (`com.hoyin1600p.cma.vault.VaultAdapter`). Callers can only choose
  among the operations below; there is no generic reflection capability.
- `vault.status` always succeeds. `available=false` comes with a `reason`
  (`the_vault is not installed` or `incompatible Vault Hunters API: <member>`).
  When a core member is present but an optional one is missing, only that feature
  is disabled: `capabilities` lists what works and `missingCapabilities` says why
  the rest does not.
- Reads use the client's synced copy of the vault (`ClientVaults.ACTIVE`) on the
  client thread. They work in singleplayer and on servers. Disk-only data (seed,
  layout, room cache, crystal) is never on the client.
- Writes are bridge mutations (`readOnly=false`), so the bridge's arming and
  multiplayer gates apply. They also require an integrated server: without one
  they fail with `vault writes require a singleplayer world; server-side testing is
  not supported yet`. Each write runs on the server thread through
  `MinecraftServer.execute`, resolves the server vault by the client vault's ID
  inside that task, and the action completes when the task has run (10 s limit).
- `vault.template_cache` is read-only but server-only (singleplayer as well).
- Not being in a vault is an ordinary failure: `not in a vault`.

## Capabilities

| Capability | Needs | Used by |
| --- | --- | --- |
| `client_state` | core data API, `ClientVaults`, clock, modifiers, objectives, world manager, portal logic, listeners | every read |
| `cake_pending_region` | `CakeObjective.PENDING_CAKE_REGION_X/Z` (builds that generate cake rooms over multiple ticks) | `vault.cake` generating state |
| `stats` | `StatsCollector`, `StatCollector`, `LiveStatSummary` | live stats, discovered room, `vault.exit` |
| `modifier_registry` | `VaultModifierRegistry.get/getAll` | `vault.modifiers.available`, `vault.modifier.add` |
| `server_vaults` | `ServerVaults.get(UUID)/getWorld`, `Vault.SEED` | every server operation |
| `server_modifiers` | `Modifiers.addModifier(mod,int,boolean,RandomSource)`, `JavaRandom.ofInternal` | `vault.modifier.add` |
| `server_exit` | `Listeners.remove`, `Completion` | `vault.exit` |
| `server_room_id` | `VaultUtils.resolveRoomTemplateId`, `RegionPos.of`, `GridGenerator.LAYOUT` | `vault.state integrated=true` |
| `server_template_cache` | `GridGenerator.getTemplateCacheDebugSnapshot` | `vault.template_cache` |
| `chest_details`, `pylon_details`, `ispawner_details` | chest, pylon and ispawner block entity members | `vault.room.scan` details |
| `bingo_board` | `BingoTask` private `settledTasks`, `settledBingos`, `rewards` (bound by exact name), `getChild(int)`, `Task.onDetach()` | `vault.objective.complete` on bingo |

## Regions

Grid vaults are divided into square cells (`GridGenerator.CELL_X/CELL_Z`, 47 by
default). Region `(rx, rz)` covers blocks `rx*cellX .. rx*cellX+cellX-1` on X,
the same on Z, and every Y. Region coordinates use floor division, so block
`x=-1` is in region `-1`. The start room is region `(0, 0)`.

## Read actions

### `vault.status`

No arguments. Example:

```json
{"available": true, "modVersion": "3.21.6.6884",
 "capabilities": ["client_state", "cake_pending_region", "stats", "modifier_registry",
                  "server_vaults", "server_modifiers", "server_exit", "server_room_id",
                  "server_template_cache", "chest_details", "pylon_details", "ispawner_details"],
 "inVault": true, "vaultId": "7c0...", "integratedServer": true, "clockHeld": false}
```

### `vault.state`

Optional `integrated` (boolean, default false). One snapshot of the active vault:

```json
{"vaultId": "7c0...", "level": 42, "theme": "the_vault:classic_vault_chromatic",
 "facing": "north", "cell": {"x": 47, "z": 47}, "generator": "the_vault:grid",
 "portalLogic": "the_vault:classic", "start": {"x": 23, "y": 27, "z": 23},
 "playerStart": {"x": 23, "y": 27, "z": 18}, "finished": false,
 "clock": {"type": "timer", "typeId": "the_vault:tick_timer", "timeLeftTicks": 11820,
           "timeLeftSeconds": 591.0, "displayTime": 11820, "logicalTime": 180,
           "globalTime": 400, "paused": false, "infinite": false, "visible": true, "held": false},
 "modifiers": {"entries": 5, "groups": [{"id": "the_vault:speed", "stacks": 2, "displayed": true,
                                         "applied": 2, "ticksLeft": [1200, 1200]}]},
 "objectives": [{"id": 0, "type": "the_vault:cake", "progress": {"count": 3, "target": 10},
                 "children": [{"id": 1, "type": "the_vault:award_crate", "progress": {}}]},
                {"id": 3, "type": "the_vault:bail", "progress": {}}],
 "cake": {"state": "ready", "pos": {"x": 118, "y": 31, "z": -70}, "...": "see vault.cake"},
 "player": {"uuid": "...", "x": 40.5, "y": 28.0, "z": 12.3, "blockPos": {"x": 40, "y": 28, "z": 12}},
 "region": {"x": 0, "z": 0, "bounds": {"minX": 0, "maxX": 46, "minZ": 0, "maxZ": 46, "allY": true},
            "discoveredRoom": "the_vault:vault/starts/..."},
 "stats": {"completion": "COMPLETED", "chests": [{"type": "wooden", "rarity": "common", "count": 4}],
           "barrels": [], "mobKills": {"minecraft:zombie": 3}, "roomsDiscovered": 2}}
```

- Clock `type` is `timer`, `stopwatch`, `trial` (time-trial timer) or `other`.
  Time left is `DISPLAY_TIME` for timers and `LIMIT - LOGICAL_TIME` for stopwatches.
  `held` is true while `vault.time.hold` holds this vault.
- Modifier groups are per ID and HUD visibility; `applied` counts entries the server
  has already applied (`CONSUMED`); `ticksLeft` lists up to 16 timed entries.
- Objective `progress` includes whichever of `count`, `target`, `base_target`,
  `completedPlayers`, `bossDead`, `progress`, `goals` and (scavenger bingo) `tiles` with
  `tilesCompleted` the objective has. The tree is
  cut at depth 6.
- `region.discoveredRoom` comes from the player's `ROOMS_DISCOVERED` stat and is
  absent until the region is discovered.
- Fields whose value is unknown are omitted from the JSON.
- `integrated=true` in singleplayer adds `integrated: {available, regionX, regionZ,
  roomTemplateId}`, the room template of the player's region resolved by the server
  (it needs the seed, which clients never receive). Without an integrated server it
  adds `integrated: {available: false, reason}` and still succeeds.

### `vault.cake`

No arguments. Example while the next cake room generates (on Vault Hunters builds with pending-region keys):

```json
{"state": "generating", "count": 4, "target": 10, "infinite": false,
 "pendingRegionSupported": true,
 "pendingRegion": {"x": 2, "z": 0, "bounds": {"minX": 94, "maxX": 140, "minZ": 0, "maxZ": 46, "allY": true}}}
```

and once placed:

```json
{"state": "ready", "pos": {"x": 118, "y": 31, "z": 12}, "count": 4, "target": 10,
 "infinite": false, "distance": 78.4, "chunkLoaded": true,
 "blockId": "the_vault:cake", "blockPresent": true}
```

`state` is `ready` (a cake position is set), `generating` (only the next region is
known), `complete` (count reached a finite target) or `none` (no cake objective or
no known cake). `blockPresent` checks the loaded block at `pos` against
`the_vault:cake` and variant cake blocks (`chocolate_cake`, `strawberry_cake`, and `golden_cake`) when present.

### `vault.room.scan`

| Argument | Default | Meaning |
| --- | --- | --- |
| `regionX`, `regionZ` | player's region | must be given together |
| `radiusRegions` | 0 | 0..2; also scan regions up to this far away |
| `limit` | 128 | 1..512 listed blocks, nearest first; `counts` cover every match |
| `kinds` | all | comma list of `chests`, `spawners`, `doors`, `pylons`, `monoliths`, `cakes`, `crates`, `coins` |

Only chunks the client has loaded are read; `unloadedChunks` counts the rest.
Chunk sections without a target block are skipped by palette, and the work is spread
over client ticks. Example block entries:

```json
{"kind": "chests", "id": "the_vault:gilded_chest", "x": 30, "y": 29, "z": 8, "distance": 11.2,
 "generated": false, "rarity": "rare", "hidden": false}
{"kind": "spawners", "id": "ispawner:spawner", "x": 12, "y": 28, "z": 40, "distance": 30.1,
 "spawnEggs": ["the_vault:vault_zombie_spawn_egg"], "playerRadius": 16, "mode": "redstone_on"}
{"kind": "doors", "id": "the_vault:treasure_door", "x": 23, "y": 28, "z": 46, "distance": 34.0,
 "properties": {"facing": "north", "half": "lower", "open": "false"}, "open": false}
{"kind": "pylons", "id": "the_vault:pylon", "x": 5, "y": 28, "z": 5, "distance": 36.3, "consumed": false}
{"kind": "monoliths", "id": "the_vault:monolith", "...": "...", "properties": {"state": "extinguished"}}
```

Kinds by registry ID: chests are `the_vault` IDs ending in `_chest`,
`_chest_placeable`, `_strongbox` or `_barrel`; spawners are `ispawner:spawner`,
`ispawner:survival_spawner` and the_vault `custom_entity_spawner`, `elite_spawner`,
`wild_spawner`; doors are `dungeon_door`, `vendor_door`, `treasure_door`; crates are
IDs starting with `vault_crate`; coins are `coin_pile`, `vault_bronze`,
`vault_silver`, `vault_gold`, `vault_platinum`. `generated=true` means the chest was
opened or looted. An ispawner in a vault fires once when a player comes within
`playerRadius`, then removes itself, so an existing spawner has not fired yet.

### `vault.modifiers.available`

`filter` (substring, case-insensitive), `offset` (0..1000000), `limit` (1..512,
default 128). Returns sorted registry IDs: `{"total": 311, "returned": 128, "ids": [...]}`.

### `vault.template_cache` (singleplayer)

`limit` 1..256 (default 20). Summary of the grid generator's room template cache:
`capacity`, `entryCount` and the most accessed entries with `regionX/Z`,
`templateId`, `accessCount`, `idleMillis`, `ageMillis`, section, tile and entity counts.

## Write actions (singleplayer test aids)

| Action | Arguments | Exactly what it does |
| --- | --- | --- |
| `vault.time.add` | `seconds` -86400..86400, not 0 | Timer: `DISPLAY_TIME += seconds*20`. Stopwatch: `LIMIT += seconds*20`. Time left never goes below 0 (`clampedAtZero`). Returns old/new time left. |
| `vault.time.set` | `seconds` 0..86400 | Timer: `DISPLAY_TIME = seconds*20`. Stopwatch: `LIMIT = LOGICAL_TIME + seconds*20`. |
| `vault.time.hold` | `enabled` | true: sets `TickClock.PAUSED` now and again at the end of every server tick for this vault. false: stops, and removes `PAUSED` unless the clock was already paused when the hold began. |
| `vault.modifier.add` | `id`, `stacks` 1..100 (1), `display` (true) | `VaultModifierRegistry.get(id)` (unknown IDs fail), then only `Modifiers.addModifier(mod, stacks, display, JavaRandom.ofInternal(seed))`. The vault applies each new entry once on the next server tick. |
| `vault.modifier.remove` | `id`, optional `stacks` 1..100 (all) | From the newest entry backwards, calls `setExpired()` on active entries whose ID matches; the vault removes them and undoes their effect on the next server tick. Fails when none matched. |
| `vault.objective.complete` | none | Satisfies the main objective's own gate (see below) so its reward crate and victory children run normally. Reports the rule used. |
| `vault.exit` | `complete` (true) | Sets the player's `StatCollector.COMPLETION` to `COMPLETED` or `BAILED`, then `Listeners.remove(world, vault, listener)`, the `/the_vault vault kick` path. |
| `vault.teleport` | `target` cake, start, pos or region; `x`,`y`,`z` for pos; `regionX`,`regionZ` for region | Teleports the local player inside the vault dimension: cake stands on the cake (`x+0.5, y+1, z+0.5`), start uses `ClassicPortalLogic.getPlayerStartPos`, pos is exact, region goes to the centre column at the nearest loaded standing spot within 48 blocks of the start height (`safeStanding`). |

## Entering a vault (`vault.portal.enter`)

Works in singleplayer and on servers; it uses no Vault Hunters internals, only the
registered `the_vault:vault_stone`, `the_vault:vault_crystal` and `the_vault:vault_portal`.

| Argument | Default | Meaning |
| --- | --- | --- |
| `build` | true | Build the frame around the player. false uses the frame whose opening the player already stands in. |
| `giveCrystal` | true | Give one default vault crystal when the inventory has none. |
| `timeoutTicks` | 300 (60..1200) | Limit for the whole action. |

Steps: the frame is planned from the player's block and yaw (opening two wide and
three tall, the player's cell plus the cell to their right; the border's bottom bar
is under the feet). Singleplayer sets the 14 frame blocks and clears the opening on
the integrated server, centres the player in their cell and adds the crystal.
Multiplayer requires permission level 2 and sends `/fill` (frame plane, then the
opening as air), `/tp @s` to the cell centre and `/give @s the_vault:vault_crystal`,
one at a time: each waits for the server's reply (20 ticks; a silent one counts as
sent), a refused one fails the action with its text, and remote commands are paced
100 ms apart because Velocity drops a command that follows another within its
`command-rate-limit` without a reply (before this, a proxy kept only the first `/fill`
and left the player inside a solid frame). A frame timeout names what is missing
(`frame built`, `opening clear`, `player centred`).
The action then waits until the client sees the frame and the centred player,
selects the crystal into the hotbar, looks straight down, verifies the crosshair is
the top face of the block under the feet and presses use. Vault Hunters opens the
portal in the cell next to the clicked face, which is the player's own cell, so the
player enters at once. Success reports `mode` (`integrated_server`,
`operator_commands` or `existing_frame`), `axis`, `feet`, `crystalTarget`,
`crystalGiven`, the vault `dimension` and `elapsedTicks`. It fails when the player is
already in a vault or not standing on the ground, a screen is open, Vault Hunters is missing, the frame does not
appear within 100 ticks, no crystal arrives within 40 ticks, or no portal block forms
within 60 ticks of the use (frame or crystal not accepted).

Objective completion rules (main objective = first top-level objective that is not
bail or death):

| Objective | Rule |
| --- | --- |
| cake with a target, brazier (monolith), legacy obelisk | `COUNT = TARGET` |
| infinite cake (no target) | `TARGET = COUNT`, and every runner is added to the crake pedestal child's `COMPLETED_PLAYERS` |
| lodestone, crake pedestal, grid gateway | every runner added to `COMPLETED_PLAYERS` |
| kill boss, herald | `BOSS_DEAD` set |
| scavenger, elixir | every goal's `CURRENT` set to its `TOTAL`/`TARGET` |
| scavenger bingo | every tile's `CURRENT` set to its `TOTAL`; the board's next tick settles the tiles and lines and opens the gateway |
| bingo (one board, not PvP) | every square and line settled as the board's own tick does (each square's task detached), pending line rewards dropped: a full board, so `areAllCompleted()` holds and blackout boards are satisfied too |
| anything else (for example obelisk waves, rune boss, royale, custom bingo variants) | fails with `unsupported objective <type>` |

Argument errors are rejected before queueing: missing `regionZ` with `regionX`,
`radiusRegions` above 2, unknown `kinds`, `seconds` of 0 for `add`, an invalid
modifier ID, and teleport argument combinations that do not match the target.

## Version notes

Behaviour is gated on member presence rather than pack or mod version numbers.

- Vault Hunters builds that generate the next cake room over several ticks publish
  `PENDING_CAKE_REGION_X/Z`, so `vault.cake` can report `generating` with the next
  region. Builds without pending keys generate the room and place the cake in the same
  tick, transitioning straight from one `ready` cake to the next.
- Variant cake blocks (`chocolate_cake`, `strawberry_cake`, and `golden_cake`) are
  recognized alongside `the_vault:cake` when present.
- Unused `TickClock.MANUAL_PAUSED` fields are ignored by CMA.
- If `vault.status` reports a missing capability after a `the_vault` update, re-verify
  the adapter against that jar.

## Known limits

- The next cake room cannot be predicted client-side. The server picks it with a
  seeded random walk, and clients never receive the seed. Wait for
  `generating`/`ready` instead.
- `vault.time.hold` keeps the server clock from advancing, but the vault's own logic
  removes `PAUSED` during each tick when the player is more than 15 blocks from the
  start, so the client HUD may still show the clock as running between re-assertions.
  The hold ends when the vault finishes or is gone, the world closes, or on
  `enabled=false`. `vault.time.set/add` do not touch the special timers of
  rebirth objectives or the Vessel fight, which `/the_vault vault addTime` also edits.
- `vault.objective.complete` bypasses objective side effects (modifiers from eating
  cakes, brazier lighting, bingo line rewards and so on). On bingo the server board is
  complete at once (VH announces the open gateways), but the client's board display can
  keep showing unsettled squares, because the forced settle does not resend the board. The cake objective multiplies objective
  experience by `COUNT` when the player leaves, so forced completion changes XP.
- `vault.exit` skips the reward crate and the victory flow. Use
  `vault.objective.complete` when the reward itself is under test.
- `vault.modifier.remove` matches the entry IDs the modifier expanded into; a
  compound modifier may add entries under other IDs (`addedEntryIds` of
  `vault.modifier.add` shows them).
- ispawner details depend on the block entity data the client received with the
  chunk; spawners that fired and removed themselves are not listed.
- Server-side (dedicated server) writes are not supported, except `vault.portal.enter`,
  which builds through operator commands.
