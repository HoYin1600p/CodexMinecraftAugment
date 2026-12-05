# Known pitfalls when testing with CMA

Short, practical traps that cost agents time. Each item says what to do and where the behavior is
defined. Read the relevant item before the matching kind of test; [`CMA_AGENT_HANDBOOK.md`](../../CMA_AGENT_HANDBOOK.md)
(and [`docs/handbook/06-action-catalog-and-scenarios.md`](../handbook/06-action-catalog-and-scenarios.md)) stays the
authority for action contracts.

## Chat and command output

- `gamerule send_command_feedback false` suppresses the acknowledgement used by `command` actions.
  Keep feedback enabled for assertions; use `allowUnverified=true` only when accepting an unverified result.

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

- Prism launch acceptance and a bridge-listening log line do not guarantee that CMA's runtime registry is ready.
  Poll `cma-cli.ps1 status -InstanceName '<name>'` every five seconds with a bounded deadline before the first
  action. `cma-fast-session.ps1 ready -MenuOnly` can wait at the menu; instance `ready` can enter a world.
- The default bridge limit is 240 POST requests per minute. Keep short sampling loops at about three calls
  per second or less, including other requests. Prefer paced native plans; honor HTTP 429 and its retry delay.

- `Unable to start the configured CMA bridge` / `Address already in use` with nothing listening on the
  port means another socket uses it, often an outbound connection that took it as an ephemeral port
  (check `ss -tanp | grep :<port>`). The bridge retries for about two minutes; a long-lived connection
  (for example a local game server's backend WebSocket) outlasts that. Give QA instances bridge ports
  below the OS ephemeral range (`configure-bridge` warns), and recover a running client with
  `/cma bridge start` typed in the chat screen once the port is free.

## Window size and screenshots

- KDE/KWin can refuse `client.resize` for a maximized window. Within authorized instance setup, set
  `overrideWidth`/`overrideHeight` while the game is closed, or crop the retained capture afterward.
- An upstream observation found Iris 1.11.3 with Complementary Reimagined r5.9.3 failing on world entry
  in a NeoForge 26.1.2 dev run (`Missing sampler Sampler1`), while Fabric worked. This is a specific
  compatibility observation: compare both loaders without shaders when reproducing that configuration.

- A CMA launch gets its window size from the game's `options.txt` (`overrideWidth` and
  `overrideHeight`), not from Prism's `instance.cfg` window keys, which did not take effect in
  testing (not verifiable from this repository). `0` means vanilla's default of 854x480, which is
  too small for screenshot comparisons of mod screens.
- Before a visual test, back up `options.txt`, set both values (for example 1920 and 1080) while the
  game is closed, and restore it afterwards. Alternatively `client.resize` (`width` 320-16384,
  `height` 240-16384) resizes a running windowed client ([`docs/handbook/03-local-commands.md`](../handbook/03-local-commands.md),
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

- On all six editions (`1.18.2`, `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, and `26.x`), `screen.create_world` goes
  through the real Create World screen, and mod worldgen can raise the experimental-settings warning.
  `confirmExperimental` (default true) presses Yes and the result reports `experimentalConfirmed`; pass false to stop
  at the dialog. The Forge 1.18.2 root calls `createLevel` directly and never shows it. After the call completes,
  follow it with `wait.world`: the controller resets while the level loads.

## Mod screens and non-vanilla UI

- Vault summary Claim buttons move when GUI scale changes. Inspect the current screen or fresh screenshot;
  never reuse a coordinate from a previous launch. Queued summaries can block the next vault entry.
- `vault.state` reads synced client data, which can miss modifier groups or lag their timers. Verify a mob
  modifier on a fresh entity's attributes or through the mod under test. In an upstream VH3 3.21.6 observation,
  `/kill` on promoted `vault_champion` mobs skipped `LivingDeathEvent`; use real `world.attack.entity` hits
  within authorized tests when asserting death listeners, with current entity ID/UUID guards.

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

- **Headless / hidden-window mouse grab (`suppressMouseGrab = true`):** a hidden or background CMA client
  (`Start-CmaDetachedProcess -WindowStyle Hidden`) can trap the user's physical OS mouse cursor inside an invisible
  window box (`GLFW_CURSOR_DISABLED` / Win32 `ClipCursor` / SDL relative mouse mode) or warp it on screen open/close
  (`glfwSetCursorPos` / `SDL_WarpMouseInWindow`) unless mouse-grab suppression is enabled. Configure
  `[bridge] suppressMouseGrab = true` in `config/cma/cma-client.toml`
  (`cma-instance.ps1 configure-bridge -Instance '<name>' -SuppressMouseGrab true`, or `-Dcma.suppressMouseGrab=true`
  for Gradle dev runs); CMA also suppresses native cursor grabs during active background isolation or while the bridge
  is armed and the window is unfocused, keeping the user's cursor free while screenshots and synthetic inputs work inside
  the JVM.
- Hold-type keybinds (a key that must stay down): hold with `key.press` (or `input.apply`), and
  release explicitly with `input.apply` plus `releaseUnspecified:true` or `key.release_all`. The
  contract is in
  [`docs/AGENT_LIGHTWEIGHT_CONTROL.md`](../AGENT_LIGHTWEIGHT_CONTROL.md) and
  [`docs/handbook/06-action-catalog-and-scenarios.md`](../handbook/06-action-catalog-and-scenarios.md) (`input.apply`); do not duplicate it here.
- Single-press bindings (`key.inventory`, `key.drop`, `key.swapOffhand`, `key.chat`, hotbar keys): vanilla reads
  them with `consumeClick`, which only a click credits. `input.pulse` and `input.apply` hold a binding down without
  a click, so `input.pulse key.inventory` does not open the inventory (checked 2026-10-13, by design). Use
  `key.tap` (click plus hold) or `key.raw` with `{"key":"key.keyboard.e"}`.
- Sky and camera scenes that teleport the player with `/tp` leave a survival-mode player under
  gravity, so the player falls between the teleport and the capture. Set spectator mode first in
  the plan (`/gamemode spectator`) and restore the owner's mode afterwards. `/cma move` is meant for
  spectator-style test tracks for the same reason ([`docs/handbook/03-local-commands.md`](../handbook/03-local-commands.md)). The fall itself is
  vanilla behavior, not something this repository tests.
