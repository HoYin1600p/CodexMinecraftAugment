# Known pitfalls when testing with CMA

Short, practical traps that cost agents time. Each item says what to do and where the behavior is
defined. Read the relevant item before the matching kind of test; the handbook stays the authority
for action contracts.

## Chat and command output

- Client-side chat (messages printed by client commands and mods that write straight to the chat
  component) reaches `state.chat` as `CLIENT` records, and as `feedback` of a `client_handled`
  command, only on a CMA JAR that includes the display capture (package 18, mod `0.18.2-dev` and
  later; `ChatDisplayCaptureMixin`, `ClientStateService.recordDisplayed`). On older JARs, or when a
  burst exceeds the retained 1024 records (`state.chat` returns `truncated`), those lines are not
  in CMA's output at all. `CLIENT` and `ACTION_BAR` records never count as server acknowledgement.
- When the lines are missing, read the instance's `logs/latest.log` (Minecraft's own `[CHAT]`
  lines): note the file's line count before the command, run it, then read only the lines after
  that offset. The `[CHAT]` tag is vanilla's log format; CMA does not produce it.
- `state.chat` is a cursor read: keep `nextSequence` and pass it as `afterSequence`; do not
  re-read from 0 and mistake old lines for new output.

## Bridge port in use

- `Unable to start the configured CMA bridge` / `Address already in use` with nothing listening on the
  port means another socket uses it, often an outbound connection that took it as an ephemeral port
  (check `ss -tanp | grep :<port>`). The bridge retries for about two minutes; a long-lived connection
  (for example a local game server's backend WebSocket) outlasts that. Give QA instances bridge ports
  below the OS ephemeral range (`configure-bridge` warns), and recover a running client with
  `/cma bridge start` typed in the chat screen once the port is free.

## Window size and screenshots

- A CMA launch gets its window size from the game's `options.txt` (`overrideWidth` and
  `overrideHeight`), not from Prism's `instance.cfg` window keys, which did not take effect in
  testing (not verifiable from this repository). `0` means vanilla's default of 854x480, which is
  too small for screenshot comparisons of mod screens.
- Before a visual test, back up `options.txt`, set both values (for example 1920 and 1080) while the
  game is closed, and restore it afterwards. Alternatively `client.resize` (`width` 320-16384,
  `height` 240-16384) resizes a running windowed client (`CMA_AGENT_HANDBOOK.md`, section
  `/cma client resize`); fullscreen or a window manager can constrain the result.
- `observe.capture` publishes to one fixed location (`observations/latest.jpg` plus `latest.json`,
  see `docs/OBSERVATIONS.md`), so the next capture overwrites the previous frame. Copy each frame
  you need straight after capturing it (`cma-cli.ps1 image -OutputPath <file>`, or the `Shot`
  helper of `CmaGuiHelpers.ps1`, which keeps a named copy), and plan the shot names before the
  first capture.

## Build and install consistency

- Build the CMA JAR once per CMA version and install that same file in every test instance.
  `cma-instance.ps1 build`, `deploy` and `ready` each run `gradlew clean build`, and `build.gradle`
  sets no reproducible-archive options, so every build can differ byte for byte (different
  SHA-256). Build once, then use `cma-instance.ps1 install-mod -Instance 'A,B' -Jar <jar>`, which
  installs one file and verifies its SHA-256 per instance.
- Package installs (`Install-CmaJar.ps1`, `Update-CmaPackage.ps1`) copy the manifest-bound JAR and
  verify its hash, so they are consistent. Mixed paths are not: after any install on several
  instances, compare the SHA-256 of each instance's `mods\CodexMinecraftAugment-*.jar` before
  testing, and fix a mismatch first.
- Never replace a jar a running client has loaded; `install-mod` refuses a running instance. Quit
  first (`cma-instance.ps1 quit`).

## Worlds and saves

- Reusing an existing save is preferred. When a test needs a new world, run
  `scripts/cma-new-world.ps1 '<world name>' [-Instance '<name>']`. It creates and enters a creative, cheats-on,
  superflat world (launching the instance if needed) through `screen.create_world`; do not copy a save or click
  through the Create World screen for that. Other settings: `cma-fast-session.ps1 ready -CreateWorldName
  -CreateWorldOptionsJson`.

- Several saves can share one display name (cloned worlds). Select by id, never by name or index:
  `cma-fast-session.ps1 ready -WorldFolderId <id>` (ids come from `screen.worlds`);
  `screen.open_world` and `screen.enter_world` accept `folderId` alone
  (`docs/MINECRAFT_CONTROL.md`, "Runtime boundaries").

- On 1.21.1 and 26.x, `screen.create_world` goes through the real Create World screen, and mod worldgen can raise
  the experimental-settings warning. `confirmExperimental` (default true) presses Yes and the result reports
  `experimentalConfirmed`; pass false to stop at the dialog. The Forge 1.18.2 root and the 1.18.2 edition never
  show it. After the call completes, follow it with `wait.world`: the controller resets while the level loads.

## Mod screens and non-vanilla UI

- Mod screens often draw text, item icons and tooltips without widgets. `screen.inspect` with `includeText=true`
  (optionally `frames` 1-5 and `overlays`) returns what is drawn during the next rendered frames; without it
  a mod screen can look empty. `actionableOnly` trims the widget list to clickable bounds.
- In-game Dear ImGui UIs (Axiom editor) draw outside the main render target: capture with
  `observe.capture source=window` and drive them with `window.*`, never with a desktop screenshot.
- On editions, run `wait.chunks` after a teleport or large block change before taking screenshots; the root build
  has no such action (use `wait.stable_frames`).
- Several actions exist only in the Forge 1.18.2 root (Baritone, JEI, shaders, Distant Horizons, Spark,
  benchmarks, `vault.*`). Read `GET /v1/actions?index=true` on the running client before planning; an action
  missing from that list is not available on that build, not a bug. `docs/agent/EDITIONS.md` lists the split.
- Keybinds that mods read while the window is inactive may ignore CMA's synthetic input; Minecraft's own
  Pause on Lost Focus is kept off by CMA so an unfocused test client keeps running.

## Input and camera work

- Hold-type keybinds (a key that must stay down): hold with `key.press` (or `input.apply`), and
  release explicitly with `input.apply` plus `releaseUnspecified:true` or `key.release_all`. The
  contract is in
  [`docs/AGENT_LIGHTWEIGHT_CONTROL.md`](../AGENT_LIGHTWEIGHT_CONTROL.md) and
  `CMA_AGENT_HANDBOOK.md` (`input.apply`); do not duplicate it here.
- Single-press bindings (`key.inventory`, `key.drop`, `key.swapOffhand`, `key.chat`, hotbar keys): vanilla reads
  them with `consumeClick`, which only a click credits. `input.pulse` and `input.apply` hold a binding down without
  a click, so `input.pulse key.inventory` does not open the inventory (checked 2026-10-13, by design). Use
  `key.tap` (click plus hold) or `key.raw` with `{"key":"key.keyboard.e"}`.
- Sky and camera scenes that teleport the player with `/tp` leave a survival-mode player under
  gravity, so the player falls between the teleport and the capture. Set spectator mode first in
  the plan (`/gamemode spectator`) and restore the owner's mode afterwards. `/cma move` is meant for
  spectator-style test tracks for the same reason (`CMA_AGENT_HANDBOOK.md`). The fall itself is
  vanilla behavior, not something this repository tests.
