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
- Reuse existing worlds with `-WorldFolderId`. For an authorized new test world use
  `cma-new-world.ps1 '<world name>' -Instance '<name>'` or fast-session world-creation options.
  Do not launch an instance simply to inspect repository state.
- The owner's test instances use maximized windows, music off and GUI scale 3. Standard new test worlds
  use peaceful, noon, clear weather and stopped daylight/weather cycles; 26.2+ also uses `/time pause`.
  Apply instance options only within authorized setup.

Gradle dev-run clients are separate from Prism. Use `scripts/cma-devrun.ps1` with `-Project` and
`-Loader`: `install`, `launch`, `create-world`, `invoke`, `screenshot`, `quit`.
Use distinct ports for simultaneous clients. These operations still need instance/workflow authorization.

## Editions and schemas

Root Forge 1.18.2 includes Baritone, JEI, shader/DH/Spark integrations, defense and Vault actions.
The edition projects cover Fabric 1.18.2, Fabric/Forge/NeoForge 1.21.1, and Fabric/Forge/NeoForge
26.1.2, 26.2 and 26.3. They share the base harness (observations, plans, world/screens, input,
inventory, recipes, checkpoints, tasks and diagnostics), without those root integrations.

Build a target with `cma-edition-build.ps1 -MinecraftVersion <version> -Loader <loader>`;
`-List` reports the matrix. Common edition sources propagate automatically; copied input, screen
and world sources need an explicit port. Version 26.3 uses SDL3 through the repository adapters;
action arguments still use translated GLFW key codes.

Root Forge adds `world.inspect.box` for inclusive absolute corners, with the same selectors and
loaded-block budget as `world.inspect.blocks`. Its volume is capped by the configured maximum scan radius.
26.x adds `ui.hover` (`x`, `y`, or `clear=true`) for persistent GUI hover in screenshots; it releases
on a screen/epoch change or input reset. Bounded `ui.gesture` takes priority while active.
Root Forge uses `observe.hover_capture` for bounded hover evidence.

Optional ReplayMod playback on root Forge exposes `replay.status`, `list`, `open`, `play`, `pause`,
`speed`, `jump` and `exit`. Read `docs/REPLAYMOD.md`; camera-path editing, recording and video-render
controls remain planned. A missing or incompatible ReplayMod port reports unavailability.

Root `state.full` and `inventory.inspect` accept compact inventory options. Edition
`inventory.inspect` takes no arguments and rejects `compact`; check schemas before constructing plans.
`screen.inspect` supports `actionableOnly`, `includeText`, `frames` and `overlays`.
Rendered text and item icons can reveal custom UI with no normal widgets.
For world creation on 1.21.1 and 26.x, `confirmExperimental` defaults true and the result reports
`experimentalConfirmed`; supported game modes also differ by edition.

Dear ImGui/Axiom content is outside Minecraft's main framebuffer. Use
`observe.capture source=window` and the semantic `window.*` input actions. Do not use desktop capture
merely because a framebuffer capture omitted ImGui.

## Visual and scripted testing

Run test lists as mc-check specs (see `docs/agent/SCRIPTED_TESTING.md`). Use compact structured reads
for assertions and inspect pixels for appearance. For GUI work, dot-source the Codex skill's
`scripts/CmaGuiHelpers.ps1` inside the logged command. `PngShot` keeps a full-quality F2 PNG;
`-KeepPointer` preserves hover evidence, and `-Crop` selects framebuffer pixels.
For temporal render tests enable `observe.heartbeat intervalTicks=100` (shorter for flicker)
and disable it during cleanup.

Keep Minecraft selectors/relative coordinates inside JSON or command files: nested shell expansion can
alter `@s` and `~`. Commands are limited to 256 chat characters; longer authorized commands belong in
a datapack function. Confirm asynchronous reload completion before calling it.

Use a fresh `screenEpoch` for text replacement and current widget/slot IDs for GUI interaction.
Check for death/disconnect before and after each test case and invalidate interrupted cases.
A login disconnect can originate in the server's command packet; inspect available logs before
retrying. A server restart requires its owner's express authorization.

## Vault Hunters

Read `docs/VAULT.md` first. Begin with `vault.status`; prefer `vault.state`, `vault.cake`,
`vault.room.scan` and `vault.modifiers.available` for structured evidence.
The time, modifier, objective, exit, teleport and template-cache test aids are singleplayer-only.
Prefer them over commands that can apply modifiers twice.

Within authorized vault entry, `vault.portal.enter` builds/uses a frame and enters the vault.
Server use requires the action's operator permission; `build=false` uses an existing opening.
This is world mutation, not a read-only probe.

`vault.objective.complete` completes the top-level gate only. VH3 Remastered elixir vaults can still
have a nested lodestone gate; read the objective tree and satisfy the in-game lodestone interaction
within test scope. Queued summary screens can block later entry: inspect the current screen and
use its observed Claim button until dismissed. Never reuse coordinates from a different capture.

Bingo completion settles board squares/lines and scavenger tiles but bypasses line rewards; the client
board may lag integrated-server state. Inspect safe headroom/floor before an authorized vault teleport.
For synced-state and champion-death caveats read `docs/agent/KNOWN_PITFALLS.md`.
