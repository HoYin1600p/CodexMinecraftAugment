# Current client workflows

Read the action index on the running client. The root Forge integration and the versioned editions have
different catalogs. See `docs/agent/EDITIONS.md` for the current version, loader and Java matrix.

## Resolve and operate an instance

Use `scripts/cma-instance.ps1 list` to resolve Prism folder IDs, display names, versions, loaders and
running state. Pass `-InstanceName '<name>'` to `cma-agent.ps1`, `cma-cli.ps1` and
`cma-native-plan.ps1`; they resolve the current bridge and token. Avoid copying ports or credentials.

`launch` returns when Prism accepts the request, before bridge startup and runtime registration.
Before the first action, poll `cma-cli.ps1 status -InstanceName '<name>'` with a bounded deadline
and a five-second interval until it exits successfully. A bridge-listening log line alone is insufficient.
Use `cma-fast-session.ps1 ready -MenuOnly` for an authorized launch that should stop at the menu;
`cma-instance.ps1 ready` can also enter a world. Do not depend on another tool's home-directory helpers.

For large scene setup, write commands to a shadow file and use
`cma-native-plan.ps1 commands -InstanceName '<name>' -File <commands.txt>`.
It chunks and paces requests, retries HTTP 429 and reports errors by source line. Non-command actions
such as `shader.set` run separately with `cma-agent.ps1 do`.

- `cma-instance.ps1 install-mod -Instance '<name>' -Auto` selects the manifest's matching version/loader.
  `-Jar <path>` uses an explicit build; `-Restore <backup directory>` restores hash-verified backups.
  Each refuses a running instance. Do not bypass a loader/version mismatch.
- `cma-instance.ps1 restart -Instance '<name>' -World '<world>'` quits, optionally installs, then readies
  the client; it stops at the failed phase. Restart requires authorization for that instance.
- **Headless / hidden-window testing:** set `[bridge] suppressMouseGrab = true` via
  `cma-instance.ps1 configure-bridge -Instance '<name>' -SuppressMouseGrab true` (or `-Dcma.suppressMouseGrab=true`
  for Gradle dev runs) so hidden or unfocused CMA clients never grab or warp the user's OS mouse cursor.
- **Multi-client launches & joining:** `cma-instance.ps1 ready` rebuilds and redeploys CMA before launching, so
  running several in parallel collides in the Gradle tree (`:test` fails). Bring multiple clients into worlds with
  `cma-fast-session.ps1 ready -InstanceName '<name>' -WorldFolderId '<id>'` per client, and start large 1.18.2 packs
  sequentially to avoid concurrent mod-loading races. Join multiple already-running clients to a local/private server
  with `scripts/cma-join.ps1 -InstanceName 'A,B' -Address '<host:port>'` (staggered by `-StaggerSeconds`, default 15 s,
  for Velocity/proxy login pacing; accepts loopback and private-network addresses only).
- Reuse existing worlds with `-WorldFolderId`. For an authorized new test world use
  `cma-new-world.ps1 '<world name>' -Instance '<name>'` or fast-session world-creation options.
  Do not launch an instance simply to inspect repository state.
- Recommended test-instance defaults use maximized windows, music off and GUI scale 3. Standard new test worlds
  use peaceful, noon, clear weather and stopped daylight/weather cycles; 26.2+ also uses `/time pause`.
  Apply instance options only within authorized setup.

Gradle dev-run clients are separate from Prism. Use `scripts/cma-devrun.ps1` with `-Project` and
`-Loader`: `install`, `launch`, `create-world`, `invoke`, `screenshot`, `quit`.
Use distinct ports for simultaneous clients. These operations still need instance/workflow authorization.

## Editions and schemas

Root Forge 1.18.2 exposes the full **192-action** catalog (including Baritone, JEI, shader/DH/Spark
integrations, benchmarks, defense, `clipboard.*`, `world.inspect.box`, ReplayMod `replay.*`/`actor.*`,
and `vault.*`). Six edition projects carry the shared **117–118 action** base harness (observations,
plans, player safety/incidents, world/screens, input, inventory, recipes, checkpoints, tasks, and
diagnostics; no root integrations or `/v1/control` background leases):

- `editions/minecraft-1.18.2`: Fabric (Java 17, 117 actions)
- `editions/minecraft-1.20.1`: Fabric, Forge (Java 17, 117 actions)
- `editions/minecraft-1.21.1`: Fabric, NeoForge, Forge (Java 21, 117 actions)
- `editions/minecraft-1.21.8`: Fabric, NeoForge (Java 21, 117 actions)
- `editions/minecraft-1.21.9`: Fabric, NeoForge (Java 21, 117 actions; NeoForge `21.9.15-beta` avoids the upstream `21.9.16-beta` `ModListScreen` crash)
- `editions/minecraft-26.1`: Fabric, NeoForge, Forge for `26.1.2`, `26.2`, and `26.3` (Java 25, 118 actions, adds `ui.hover`)

Build a target with `cma-edition-build.ps1 -MinecraftVersion <version> -Loader <loader>`;
`-List` reports the matrix. Common edition sources propagate automatically; copied input, screen
and world sources need an explicit port. Version 26.3 uses SDL3 through the repository adapters;
action arguments still use translated GLFW key codes.

Root Forge adds `world.inspect.box` for inclusive absolute corners, with the same selectors and
loaded-block budget as `world.inspect.blocks` (volume capped by the configured maximum scan radius),
and `clipboard.set` / `clipboard.get` (private in-game clipboard retained until the bridge disarms).
All targets support `client.gui_scale` (live GUI scale changes) and `key.raw` with optional
`cursorX`/`cursorY` (holds the render-time cursor on a GUI point during the hold and one tick after
release, for mod radial menus). 26.x adds `ui.hover` (`x`, `y`, or `clear=true`) for persistent GUI
hover in screenshots; it releases on a screen/epoch change or input reset, while bounded `ui.gesture`
takes priority when active. Root Forge uses `observe.hover_capture` for bounded hover evidence.

Optional ReplayMod integration on root Forge (`docs/REPLAYMOD.md`) covers Phase 1 playback
(`replay.status`, `list`, `open`, `play`, `pause`, `speed`, `jump`, `exit`) and Phase 2 staging/camera
(`replay.camera.get`, `replay.camera.set`, `replay.skins.list`, `replay.cast.get`/`set`/`remove`, and
singleplayer/LAN `actor.*`: `actor.spawn`, `list`, `remove`, `move`, `stop`, `look`, `equip`, `swing`,
`use`, `attack`, `pose`, `chat`). Camera-path editing, recording, and video-render controls remain planned.
A missing or incompatible ReplayMod port reports unavailability.

Root `state.full` and `inventory.inspect` accept compact inventory options. Edition
`inventory.inspect` takes no arguments and rejects `compact`; check schemas before constructing plans.
`screen.inspect` supports `actionableOnly`, `includeText`, `frames` and `overlays`.
Rendered text and item icons can reveal custom UI with no normal widgets, and `observe.click_text`
clicks widgets or rendered screen text by match.
Root Forge and the Fabric `1.18.2` edition call `Minecraft.createLevel` directly without `CreateWorldScreen`,
while the five `1.20.1+` editions (`1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.x`) drive the real
`CreateWorldScreen` with `confirmExperimental` (default true, result reports `experimentalConfirmed`);
supported game modes also differ by edition.

## Player safety and incidents

Every target (root Forge and all six editions) shares the player-safety and incident contract:

- **Incidents:** finished `GET /v1/requests/{id}` results carry `incidents` (deaths, damage, falls,
  void, dimension changes, opened screens since the previous result) from `IncidentTracker`, and
  `GET /v1/status` adds `player`, `latestIncidentSequence`, and `recentIncidents`. Always read them.
- **Safety fields:** `state.full` and `agent.context` expose `PlayerSafety` fields (`onGround`,
  `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`, `alive`, `airBelow`, `floorKnown`,
  `overVoid`, `effects`).
- **Safe teleport:** prefer `teleport.safe` over raw `teleport` or `/tp`. With `safety=auto`, survival
  players end flight and receive Slow Falling (falling back cleanly without protection if a server
  refuses Slow Falling); creative/spectator and `safety=fly` retain flight. Before walk/jump/collision
  tests, verify `flying=false`, `onGround=true`, and clear residual `slow_falling`.
- **Movement & fail-fast transitions:** `MoveProgress` stops `move` with explicit reasons
  (`dimension_changed`, `stalled`, `died`, plus `screen_opened` and `left_world` on editions).
  `screen.connect` (`waitForWorld` / `timeoutTicks`) and `wait.world` fail fast on disconnect with the
  server's reason. `screen.respawn` accepts `waitForDeathTicks` and reports `alreadyAlive`.

Dear ImGui/Axiom content is outside Minecraft's main framebuffer. Use
`observe.capture source=window` and the semantic `window.*` input actions. Do not use desktop capture
merely because a framebuffer capture omitted ImGui.

## Visual and scripted testing

Run test lists as `mc-check` specs (see `docs/agent/SCRIPTED_TESTING.md`). For reusable, mod-agnostic
bulk testing across Minecraft versions, use the four modular bulk-testing skills under
`.agents/skills/`: `cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, and
`cma-bulk-runner-report`. When working in another mod repository outside `CodexMinecraftAugment`,
invoke those bundled `.agents/skills/cma-bulk-*` scripts directly via the resolved CMA checkout path
(for example `<resolved-cma-repo>/.agents/skills/cma-bulk-runner-report/scripts/Invoke-BulkTarget.ps1`).
Always pass `-CmaRepo <resolved-cma-repo>` on direct `tools/mc-check/Invoke-McCheck.ps1` calls (including `-WhatIf`)
so the bundled `tools/mc-check/McCheck.Lib.ps1` helper always targets the active checkout (it defaults to its
enclosing CMA checkout). Use compact structured reads for assertions and inspect pixels for appearance.
For GUI work, dot-source the Codex skill's `scripts/CmaGuiHelpers.ps1` inside the logged command.
`PngShot` keeps a full-quality F2 PNG (waiting for the closing `IEND` chunk); `-KeepPointer` preserves
hover evidence, and `-Crop` selects framebuffer pixels. For temporal render tests enable
`observe.heartbeat intervalTicks=100` (shorter for flicker) and disable it during cleanup.

Key runtime pitfalls:

- **`pwsh -Command` trailing file-arg trap:** `pwsh -Command '<code>' path/to/file.ps1` appends the
  path to the command text and **executes** the file instead of passing `$args`. Put path-taking code
  in a `.ps1` script and run `pwsh -NoProfile -File <script.ps1> <path>`.
- **Shell expansion & command limits:** keep Minecraft selectors/relative coordinates inside quoted
  `-ArgumentsJson` or command files (nested shell expansion alters `@s` and `~`). Commands are limited
  to 256 chat characters; longer authorized commands belong in a datapack function, waiting for
  asynchronous `/reload` completion before calling it.
- **`key.tap` vs `input.pulse`:** click-based bindings (`KeyMapping.consumeClick`, such as `key.inventory`,
  `key.swapOffhand`, Vault Hunters screens, and ability cast keys) require `key.tap` (or `key.raw`);
  `input.pulse` only holds the binding without crediting a click and succeeds while doing nothing.
- **Idempotent capture scripts:** `screen.enter_world` fails if a world is already loaded, and no-op
  commands (`difficulty` already set, `kill` with no target, `clear` on an empty inventory) are rejected
  even with `allowUnverified:true`. Handle those replies explicitly, clear plants before their supports
  in scene functions so rebuilds drop no items, and capture in spectator mode so teleport-then-capture
  does not fall during waits.
- **Fresh guards & failure checks:** use a fresh `screenEpoch` for text replacement and current
  widget/slot IDs for GUI interaction. Check for death/disconnect before and after each test case and
  invalidate interrupted cases. A login disconnect can originate in the server's command packet;
  inspect available logs before retrying. A server restart requires its owner's express authorization.

## Vault Hunters

Read `docs/VAULT.md` first. Begin with `vault.status`; prefer `vault.state`, `vault.cake`,
`vault.room.scan` and `vault.modifiers.available` for structured evidence.
The time, modifier, objective, exit, teleport and template-cache test aids are singleplayer-only.
Prefer them over commands that can apply modifiers twice.

Within authorized vault entry, `vault.portal.enter` builds/uses a frame and enters the vault.
Server use requires operator permission; `build=false` uses an existing opening. On multiplayer
servers, remote commands are paced 100 ms apart and `vault.portal.enter` sends its build commands
sequentially (one at a time, waiting for server reply) so proxies such as Velocity do not drop
back-to-back commands. This is world mutation, not a read-only probe.

`vault.objective.complete` completes the top-level gate only. Some Vault Hunters elixir vaults can still
have a nested lodestone gate; read the objective tree and satisfy the in-game lodestone interaction
within test scope. Queued summary screens can block later entry and ignore Escape: run
`vault.claim_summaries` before each new vault (handles both widget-button summaries and
canvas-drawn summaries by drawn label). Never reuse coordinates from a different capture.

Bingo completion settles board squares/lines and scavenger tiles but bypasses line rewards; the client
board may lag integrated-server state. Inspect safe headroom/floor before an authorized vault teleport.
For synced-state and champion-death caveats read `docs/agent/KNOWN_PITFALLS.md`.
