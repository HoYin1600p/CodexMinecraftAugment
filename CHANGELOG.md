# Changelog

## [0.3.34] - 2026-12-20 (Package Sequence 34)

- **Unified `0.3.34` versioning across all 35 targets, CLI, and docs:**
  Bumped root Forge `1.18.2` (`gradle.properties`), all 10 multi-version edition trees (`editions/minecraft-*/gradle.properties` and `editions/minecraft-*/versions/*.properties`, 34 loader targets across `1.18.2`–`26.4`), `cma_cli`, `pyproject.toml`, and docs to `0.3.34` (`.34` tracks Package Sequence 34).
- **12 new CMA targets across Minecraft `1.19.2`–`1.21.4` (35 total targets across root Forge `1.18.2` + 10 editions):**
  - `1.19.2` (`fabric`, `forge` `43.5.2`) with embedded official `cabaletta/baritone` `v1.9.4` release (trust-on-first-use SHA-256 pins; `protocol/actions-1.19.2.json`, 128 actions).
  - `1.20.1/neoforge` (`47.1.106` via `net.neoforged.moddev.legacyforge` `2.0.148`, `CMA-Loader: neoforge`, SRG `cma.refmap.json`, reusing cached `1.20.1/forge` Baritone).
  - `1.20.4` (`fabric`, `forge` `49.2.13`, `neoforge` `20.4.253`) with patched pure-Java Baritone (`8269aab` + `1.20.4-exclude-nether-pathfinder.patch`; `protocol/actions-1.20.4.json`, 128 actions).
  - `1.20.6` (`fabric`, `forge` `50.2.17`, `neoforge` `20.6.144`) with patched pure-Java Baritone (`308d7ad` + `1.20.6-exclude-nether-pathfinder.patch`; `protocol/actions-1.20.6.json`, 128 actions).
  - `1.21.4` (`fabric`, `forge` `54.1.22`, `neoforge` `21.4.161`) with unmodified pure-Java Baritone `#5117` (`eb8894d`, zero patches; `protocol/actions-1.21.4.json`, 128 actions).
- **Shared Option B benchmarks, Baritone provenance, and docs:**
  All 10 standalone editions ship `benchmark.preflight`, `benchmark.configure`, `benchmark.run`, `benchmark.status`, and `benchmark.abort` with concurrent `status`/`abort` bypass, Vulkan-safe GPU timers, and `ObservationService` isolation. Updated `third_party/baritone/NOTICE.md` (35-target provenance table), `protocol/manifest.json`, `protocol/README.md`, `protocol/endpoints.json`, `README.md`, edition `README.md` files, and `cma_cli/guides.py`.
- **Stricter build, loader, and refmap verification:**
  - `cma_cli/targets.py` and `scripts/package/CmaEditionJars.Common.ps1`: legacy NeoForge `1.20.1` (`CMA-Loader: neoforge`) detection with contradiction rejection (preserving third-party Forge `[47.2,)` classification), SRG vs Mojmap refmap matrix across `1.18.2`–`26.x`, dangling `"refmap"` checks, whitespace-tolerant `[[mixins]]` parsing, `1.20.6` Forge Mixin `0.8.5` `JAVA_17` compatibility guard, and `1.19.2` Forge `WindowFramebufferCaptureMixin` `m_69495_` refmap guard.
  - `scripts/cma-edition-build.ps1` and `cma_cli/targets.py`: require `javac` in JDK probes and run Gradle 8.14 / Loom 1.11 / ModDevGradle on exact JDK 21 for Java 17 editions.
  - Added positive and negative verifier tests in `tests/cma_cli/test_targets_and_package.py` and `scripts/tests/Test-CmaEditionJars.ps1`.
- **Wave 3 code-review hardening:**
  - Hardened `1.19.2` `ScreenActions.hasFormatter(EditBox)` (fail-closed `try/catch` + null guards) and `RecipeService` (`!recipe.isSpecial()`, null guard before `recipe.holder.getClass()`).
- **Live-verification fixes across all 12 new Prism instances (`12/12 PASS`):**
  - Split `1.19.2` `WindowFramebufferCaptureMixin` across `fabric/` (`remap = false` for Intermediary) and `forge/` (default `remap = true` for SRG `m_69495_(J)V`).
  - Lowered `compatibilityLevel` from `JAVA_21` to `JAVA_17` across all 9 `1.20.6` `cma*.mixins.json` files (Forge `50.2.17` ships Mixin `0.8.5`).
  - Allowed transient `GenericDirtMessageScreen` while `1.19.2` `screen.create_world` awaits `CreateWorldScreen` during Forge's `CreateWorldScreen.openFresh` datapack reload screen swap.

## [0.3.33] - 2026-12-19 (Package Sequence 33)

- **Unified `0.3.33` versioning across all 23 targets, CLI, and package metadata:**
  Root Forge `1.18.2` (`gradle.properties`), all 6 multi-version edition trees (`editions/*/gradle.properties` and
  `editions/*/versions/*.properties`, 22 loader targets across `1.18.2`–`26.4`), `cma_cli`, `pyproject.toml`,
  `updates/manifest.json` (`sequence: 33`, `packageVersion: "0.3.33+skill.33"`), and release JAR filenames now share the
  single version `0.3.33` (`.33` tracks the package sequence). Release and CurseForge JAR filenames follow
  `CodexMinecraftAugment-<loader>-<mc>-0.3.33+<commitCount>.<shortSha>.jar`.
- **7 CMA & `mc-check` harness fixes ported across root and all 6 editions:**
  - Bounded HTTP timeouts across `cma-cli`, `cma-agent`, `cma-native-plan`, `cma-controller`, `cma-plan`,
    `cma_cli/bridge.py`, and `mc-check`, plus a single monotonic wall-clock deadline and scaled action budget in
    `cma-instance.ps1 quit` and `cma_cli/instance.py` (without prematurely cancelling healthy >5s saves).
  - Mid-spec fail-fast in bundled `mc-check` on new crash reports (respecting `log.failOnCrash`), end-of-run `INFO`
    crash summary when all crashes were warned mid-run, and cleaner warning/error diagnostics.
  - Hardened command/chat failure telemetry, `screen.text` visible actionable widgets, and `mc-check` quit/title-screen
    detection across HTTP and `-Transport process` modes.
- **3 live-verified bugs caught and fixed across 20-target in-game testing:**
  - Guarded `RuntimeRegistry.tick()` and `close()` across all 6 edition copies with `AtomicBoolean closed`,
    `!closed.get()` inside queued writes, `writer.isShutdown()`, `RejectedExecutionException` handling, and
    `writer.shutdownNow()` on timeout/interruption (fixes the shutdown crash observed on `26.3` Forge).
  - Updated `widgetCount` in shared `ScreenTextInspect.filterActionable()` so `screen.inspect { actionableOnly: true }`
    matches returned `widgets.size()` (fixes `26.4` NeoForge `widgetCount=11 != 10`).
  - Stripped edition `"Command rejected: "` prefix in `Test-McBenignCommandNoOp`, tightened `tag` remove selector
    matching, and treated `title_screen`, `world_loading`, and `screen:*` as left-world after HTTP clicks (including
    Fabric Intermediary `class_442`).
- **Verification scope:** All **23/23** targets build cleanly with pure-Java LGPL-3.0 Baritone embedded and both
  `META-INF/licenses/cma-GPL-3.0.txt` and `META-INF/licenses/baritone-LGPL-3.0-or-later.txt` packaged. All **20** local
  live-runnable targets (`18` Prism instances across `1.18.2`–`26.3` + `2` `26.4` Gradle devruns) were verified in-game
  during the harness fix cycle (`26.1.2` and `26.4` Forge are build-and-package verified with no local Prism loader
  instance).

## 0.18.3-dev (Package Sequence 32) - Embedded pure-Java Baritone across all editions, MC 26.4 support

- **Embedded pure-Java Baritone across all 23 targets (including Minecraft `26.4` Fabric, Forge, and NeoForge):**
  Every CMA target now embeds a single pinned, pure-Java LGPL-3.0-or-later `baritone-unoptimized-<loader>` runtime
  (root Forge `1.18.2` vendored `v1.8.6`, `1.18.2` Fabric official `v1.8.6` release, and custom source-built runtimes
  across `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.1.2`, `26.2`, `26.3`, and `26.4` via audited `MMZaini/baritone`
  upstream PR `cabaletta/baritone#5199`). Unlicensed `dev.babbaj:nether-pathfinder` native code is excluded from every
  target: `1.20.1` and `1.21.1` apply tracked CMA exclusion patches that fall back cleanly to `NullElytraProcess`, and
  `1.21.8` through `26.4` use Baritone's in-tree pure-Java `#5117` elytra pathfinder. Full 23-target provenance,
  SHA-256 digests, durable source bundles, and rebuild recipes are recorded in `third_party/baritone/runtimes.json` and
  `third_party/baritone/NOTICE.md`.
- **Shared Baritone actions, commands, and `baritone.status`:** Added read-only `baritone.status` to root Forge
  `1.18.2` and all editions, and ported `baritone.goto`, `baritone.stop`, `baritone.policy`, `world.checkpoint.return`,
  and `world.harvest.tree` to every edition via shared protocol and edition sources. Action counts rise to **193**
  (root Forge `1.18.2`), **123** (`1.18.2` Fabric and `1.20.1`–`1.21.9`), and **124** (`26.1.2`, `26.2`, `26.3`, and
  `26.4`). Added `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]` client commands and `[baritone]` config
  keys with non-destructive defaults and live disk reload through `baritone.policy`.
- **Unconditional safety lockdown & measured runtime provenance:** Whenever `baritone.api` is loadable (including when
  `[baritone] enabled = false` or initialization fails), CMA unconditionally forces Baritone's chat/prefix controls and
  all destructive/render flags off before applying the configured policy. Both root and editions verify pinned
  build-time provenance (`cma-baritone.properties`) against measured runtime mod versions (`baritone` on Fabric,
  `baritoe` on Forge/NeoForge), sanitize archive URLs in status and error output, fail closed on duplicate or mismatched
  runtimes, and stop Baritone on `POST /v1/reset`, emergency reset, world unload, client shutdown, and plan
  cancel/recovery.
- **Edition version bump (`0.3.0+<mc>`):** Bumped all standalone edition build profiles to `0.3.0+<mc>` (including new
  `26.4` Fabric/Forge/NeoForge), shipped both `META-INF/licenses/cma-GPL-3.0.txt` and
  `META-INF/licenses/baritone-LGPL-3.0-or-later.txt` in every JAR, and added nested-Baritone + license verification
  across `cma targets verify`, `Publish-CmaEditionJars.ps1`, and `Test-CmaPackage.ps1`.
- **Verification scope:** All **17** local Prism targets (`1.18.2`–`26.3`, including root Forge `1.18.2`) passed full
  live in-game verification (Batch 04, client commands, cancel/reset safety, and live `baritone.policy` config reload).
  `26.4` Fabric and NeoForge passed Gradle `runClient` devrun launch-smoke verification (`assert.mod`, `baritone.status`,
  `screen.inspect`, clean quit). `26.1.2` (Fabric/Forge/NeoForge) and `26.4` Forge are build-and-package verified
  (no local Prism loader instance on the test machine).

## 0.18.3-dev (Package Sequence 31) - MCP server, bridge auth security, cross-platform support, all-edition JARs

- **Security:** Enforced constant-time bearer authentication before POST rate-limiting in both root
  `LoopbackHttpTransport` and shared edition `LoopbackBridge`, preventing unauthenticated local/browser POST floods from
  exhausting the 240 POST/min window (updated `protocol/endpoints.json` and added regression tests across root and
  edition bridges). Synchronized `BridgeService.setMultiplayerConnected(boolean)` to match edition `BridgeController`.
- **Zero-dependency Python CLI & Tier-1 MCP Server (`cma`, `cma mcp`):** Added stdlib-only Python 3.10+ CLI
  (`install-cli.ps1`, `pyproject.toml`) and hardened stdio MCP server (`cma mcp`, `cma mcp config`, 22 default `cma_*`
  tools, 3 gated `--allow-lifecycle` Prism tools, `cma://` resources, 3 prompts, 15 built-in `cma guide` micro-guides,
  golden offline `protocol/*.json` schemas, and authenticated `POST /v1/auth/arm|disarm`).
- **Cross-platform & shell parity:** Added macOS Prism Launcher data/app discovery, Linux Flatpak Prism launch
  fallback, `ps -ww` wide output for macOS/BSD JVM detection, custom `InstanceDir` support in `cma doctor` and
  `mc-check`, `"skipped"` classification for unsupported editions in `cma update apply`, Windows PowerShell 5.1/7
  compatibility across core agent/platform/runtime scripts, unified shadow-root precedence across Python and
  PowerShell, and `tools/tests` + `validate-macos` in CI.
- **Package seq 31 binaries & repository hygiene:** Rebuilt and published all 20 complete JARs from `136e662` (stamped
  `341.9b314e6`; root Forge `1.18.2` plus all 19 multi-loader editions across `1.18.2`, `1.20.1`, `1.21.1`, `1.21.8`,
  `1.21.9`, `26.1.2`, `26.2`, and `26.3`, including `26.2` Fabric via Fabric Loom `1.16.3`), pruned 49 stale historical
  JARs from `libs/`, switched optional Windows companion metadata to `build-from-source`, and refreshed `cma-work`
  skills (`2.0.1`).

## Unreleased - proxy-safe commands, teleport.safe without /effect, Vault Hunters canvas run summaries

- Commands to a remote server are paced at least 100 ms apart (`ServerCommandPacing`, shared with every edition):
  `command`, `teleport.safe`, `vault.portal.enter` and native-plan command steps wait a tick or two instead of sending
  a second command in the same tick. Velocity 3.3+ (`RateLimitedCommandHandler`, `command-rate-limit` 50 ms) drops such
  a command without a reply even with `forward-commands-if-rate-limited = true` (1.18.2 legacy chat path). Gap f552a212.
- `vault.portal.enter` (multiplayer, `operator_commands`) sends its `/fill`, `/fill ... air`, `/tp` and `/give` one at
  a time, each waiting for the server's reply, and fails naming the refused command. Behind a rate-limiting
  Velocity proxy only the first `/fill` arrived: a solid frame with the player inside, no crystal. The frame
  timeout now reports `frame built`, `opening clear` and `player centred` separately. Gap f552a212.
- `teleport.safe` with `safety=auto` teleports without protection when the server refuses `/effect give` (for example
  when a server's permission plugin denies `command.effect.give` while `/tp` remains allowed): `safety` none,
  `slowFallingRefused`, a warning and the message "Teleported without fall protection". `safety=slow_falling` still
  fails. Forge line and every edition. Gap 61b2dd6a.
- `vault.claim_summaries` finds Claim on newer Vault Hunters builds whose `VaultEndScreen` is an
  immediate-mode canvas (`OptionsInput` hit areas, no `ButtonElement`, no widget): the drawn Claim (or Close) label is
  read from one rendered frame with the `screen.inspect includeText` recorder and clicked at its centre. The result
  adds `presses` and `route`. Gap da0bf5da.
- `cma-edition-build.ps1` (and so `cma-edition-validate.ps1`) also finds the JDKs Gradle provisioned in
  `$GRADLE_USER_HOME/jdks` (default `~/.gradle/jdks`), so a Java 25 edition builds without `JAVA_HOME_25`. Gap e899f662
  (the 26.2 Fabric Loom gap noted originally was later resolved by upgrading to Fabric Loom 1.16.3; 26.2 Fabric ships in
  seq 31).

## Unreleased - private in-game clipboard (gap 880cbade)

- New `clipboard.set` (`text`, at most 32767 characters) and read-only `clipboard.get`. `clipboard.set` switches the
  game to a private clipboard until the bridge disarms (and it is always on while a `/v1/control` lease owns input):
  a mod screen's Paste button reads that text, and its Copy button writes into it instead of the host clipboard, so
  `clipboard.get` returns what the game copied. The host clipboard is never read or written meanwhile; disarming
  clears it. Before this, a leased client read an empty string and an unleased one read the host clipboard, which an
  unfocused XWayland client on Wayland does not see. `clipboard.get` reports `active` and `isolated`. Ctrl+V/C/X key
  shortcuts stay refused in background mode. Verified live in modded Forge 1.18.2: `clipboard.set`/`clipboard.get`
  roundtrip without a lease, and the Skill Altar's Copy button put its `VH1:` build code into `clipboard.get` with
  the host clipboard unchanged. Forge line only; the editions have no clipboard isolation.

## Unreleased - client.gui_scale

- New `client.gui_scale` (`scale`, 0 = Auto) sets and persists the GUI scale of a running client and resizes the GUI at
  once, as the vanilla GUI Scale option does. It also works in packs where Sodium or Embeddium replace Video Settings
  (GUI Scale is a slider there) and needs no restart for an `options.txt` edit. A scale above the largest one the
  current framebuffer allows is rejected with that maximum. The result has `before`, `scale`, `maxScale` and
  `viewport` with the keys `screen.inspect` returns. Forge line and every edition (shared `GuiScaleRules`).

## Unreleased - workflow gap fixes (Forge line)

- `ui.scroll` takes optional `modifiers` (Shift=1, Control=2, Alt=4, Super=8, as `ui.click`) held during the
  dispatch. The 26.1 edition's `ui.scroll` has no modifiers argument yet.
- `command`: a successful `/data get entity|block|storage` was reported as rejected because the NBT
  pretty-printer colours nested parts red. Rejection now looks at the top-level message only: error translation
  keys (`command.unknown.*`, `command.context.*`, `commands.generic.*` errors, `argument.*`) reject, other
  `commands.*` feedback is accepted unless its top-level style is red. An unacknowledged or unverified command now
  returns a `hint` (vanilla sends no feedback for no-op commands such as `/gamemode creative` when already in it;
  verify with a state read or pass `allowUnverified`).
- `observe.hover_capture` returns `latestImagePath` (absolute PNG path), as `observe.capture` does.
- New `screen.create_world` (the editions gained it later, see `cma guide editions`): `name`, `gameMode`
  (default creative), `cheats` (true), `worldType` default|flat|large_biomes|amplified|debug (flat), `seed`,
  `generateStructures` (false for flat/debug, otherwise true). Valid only while no world is loaded; creates the
  world through `Minecraft#createLevel` with a unique save folder. Like `screen.enter_world` it completes once the
  creation is requested (loading a level resets the controller); follow it with `wait.world`, as
  `cma-fast-session.ps1 ready -CreateWorldName` does.
- `screen.worlds`, `screen.open_world` and `screen.enter_world` open the vanilla world list themselves when no
  world is loaded and the current screen is not `SelectWorldScreen`, so they work from modded title screens.
- New `world.aim.point` (`x`, `y`, `z`): aims at the exact point, waits two ticks and returns `hitResult` for the
  crosshair (block position and face, entity, or miss) without using anything.
- Axiom compat: the optional poll redirect also covers `VersionUtilsClient`, `KeybindsWindow`,
  `CreativeColourScreen` and Lattice's `KeybindButton`. Polls in the static methods of Axiom's `Tool` and
  `BuilderTool` interfaces (builder-tool Ctrl+R rotation) are still not covered: Mixin does not support injectors
  in interface mixins. Not verified in game.

## Unreleased - teleport.safe no longer leaves survival players flying

- `teleport.safe` `safety=auto` flies only in creative or spectator, as documented. A survival or adventure player the
  server lets fly (`mayfly`) got flight too and kept it after arrival: not on the ground and without step-up, so a
  walk from a slab onto a full block stopped at its edge. Such a player now gets Slow Falling, and the Slow Falling
  path ends a flight they already had. The game mode comes from the client's game mode controller instead of the
  player-list entry. `safety=fly` still forces flight; the result warns whenever a non-creative player is left
  flying. Forge line and every edition (shared `SafeTeleportRules` and `SafeTeleportActions`).

## Unreleased - cma-devrun create-world waits for the title screen

- `cma-devrun.ps1 create-world` waits up to `-TimeoutSeconds` for a screen it can start from (onboarding, title,
  world selection, Create World). Right after `launch` the client can still show a loading message screen, which
  made it fail.

## Unreleased - bridge port conflicts

- Forge: when the configured bridge port is in use at client start, `BridgeService` retries the bind after
  2, 5, 10, 20, 30 and 60 s (`BridgeBindRetryPolicy`) instead of leaving the bridge down for the session.
  Each retry logs the port and publishes `bridge.bind_retry`; giving up publishes `bridge.bind_failed`.
  `/cma bridge start` and `/cma bridge stop` cancel a pending retry. Other startup errors still fail once.
  Found when a local game server's outbound backend WebSocket took the bridge port as its ephemeral port.
- `cma-instance.ps1 configure-bridge` warns (and returns `warnings`) when the port is inside the OS
  ephemeral range (Linux `ip_local_port_range`, Windows 49152-65535). Prefer a port below that range.
  `Test-CmaInstance` covers the range parsing and the warning.

## Unreleased - install-mod dry run

- `cma-instance.ps1 install-mod -DryRun` now only reports the jars it would replace and the target path;
  before, it ignored `-DryRun` and installed (found updating every instance to package 22). The JSON
  output carries `dryRun`. `Test-CmaInstance` checks that a dry run moves, copies and backs up nothing.

## Unreleased - Forge line keeps running without focus

- Forge 0.18.2-dev (package 22): the same Pause on Lost Focus policy as 26.1 edition 0.2.4.
  `ClientFocus.tick` (called first in the client tick) switches `Options.pauseOnLostFocus` off and saves
  `options.txt` whenever it is on. Previously the Forge line only skipped the pause during background
  isolation (`BackgroundFocusMixin`). `PauseOnLostFocusPolicyTest` covers the policy and tick wiring.
- `cma-devrun.ps1 install` refuses a `-BridgePort` that a Prism instance already has enabled (checked
  through `prism-codex.ps1 list`, like `cma-instance.ps1 configure-bridge`).

## Unreleased - Gradle dev-run clients

- New `scripts/cma-devrun.ps1` drives Gradle mod dev runs (`<project>/<loader>/run`), which are not Prism
  instances: `install` (complete CMA jar, previous one kept in `run/mods-previous-cma`, auto-armed
  single-player bridge on a given port), `launch` (detached, `gradlew -p <project>` so the caller's directory
  cannot select another build, waits for the bridge), `create-world` (creative superflat through the real
  Create World screen), `invoke`, `screenshot` (downloads by artifact listing and checks the SHA-256) and
  `quit` (waits for the exact game process). Linux only. `scripts/tests/Test-CmaDevRun.ps1` (15 checks).
  Promoted from repeated Gradle dev-run helper workflows.
- Claude cma-work skill 1.5.6-claude.3-linux.7: documents `cma-devrun.ps1` and the 26.1 edition's
  smaller action set (no native plans, no `compact` / `includeText` arguments, screenshot artifact IDs are
  not the image hash) (gap `ea091c4f`).

## Unreleased - 26.1 edition keeps running without focus

- 26.1 edition 0.2.4: "Pause on Lost Focus" is always off. `CmaClientCore.onClientTick` switches it
  off and saves `options.txt` whenever it is on (including after F3+P), so a controlled client no
  longer drops into the Game Menu when another window takes focus. Found running Fabric and NeoForge
  dev clients side by side: the client launched first paused as soon as the second one opened.
  `PauseOnLostFocusPolicyTest` covers the policy and its tick wiring.

## Unreleased - 26.1 edition crosshair targeting

- 26.1 edition 0.2.3: `world.inspect.crosshair`, `world.aim.block` and `world.use.block` compute their
  target the way the game crosshair does (`LocalPlayer.raycastHitResult`) instead of a fresh
  vanilla `player.pick`, so entities in the way and mod retargeting count. Found when a mod
  retargets the crosshair to a custom block on slab tops: the crosshair read showed the slab while the
  game outlined the custom block (gap `1e7da2ca`). `GameTargetPolicyTest` keeps vanilla picks out of the
  actions. Fabric and NeoForge on 26.1.2 and Fabric on 26.2.

## Unreleased - workflow helpers

- `cma-instance.ps1 list` reports Minecraft version, loader, installed CMA jars and bridge settings;
  new `configure-bridge` edits `config/cma/cma-client.toml` safely (refuses running clients and ports
  already enabled elsewhere).
- `scripts/agent/cma` is a Bash entry point for logged commands, evidence events, artifacts, the
  session id, change fingerprints, Claude skill rebinding and repeat gap reports, replacing hand-built
  wrapper calls (`scripts/tests/Test-CmaWorkflowHelpers.ps1`).

## Unreleased - 26.1 edition chat capture

- 26.1 edition 0.2.2 (port of HoY `ef55c7d`): `state.chat` also records chat lines and action-bar text
  that bypass the chat listener as `kind` `display` (`/title ... actionbar`, F3 debug feedback,
  game-event notices, mods writing to the chat component). Text the chat listener handles is still
  recorded once from the loader event; unchanged repeated action-bar text is recorded once; the feed
  keeps 1024 messages. Fabric and NeoForge on 26.1.2 and Fabric on 26.2.

## Unreleased - edition parity check

- New `scripts/cma-edition-parity.ps1` compares the Forge and 26.1 edition action lists and classifies
  each commit in a range as `port-candidate`, `review`, `forge-only` or `automatic`, so upstream fixes
  that the 26.1 edition needs are listed after each merge (`scripts/tests/Test-CmaEditionParity.ps1`).
  The edition README documents the share-on-port rule for `sharedProtocolSources`.

## Unreleased - 26.1 edition for Fabric and NeoForge

- The 26.1 edition also builds for Minecraft 26.2 on Fabric (`-Pminecraft_version=26.2` and matching
  Fabric API/Loader/mod_version properties). Client APIs that moved in 26.2 go through `ClientCompat`,
  selected per Minecraft version; the edition label now reports the running Minecraft version.
- The 26.1 edition moved to `editions/minecraft-26.1` with a shared `common` core and Fabric and
  NeoForge launchers (version 0.2.0). Both loaders expose the same 41 actions and bridge.
- New `scripts/cma-side-by-side.ps1` runs one step file on several clients in lockstep and reports
  every differing result field, with per-client screenshots (`scripts/tests/Test-CmaSideBySide.ps1`).
- 26.1 edition 0.2.1: `key.press key.attack` now mines in an unfocused client. Vanilla only continues
  a held attack while the cursor is grabbed; while CMA itself holds the attack mapping that check
  counts as grabbed (`MinecraftHeldAttackMixin`). The OS cursor and physical input are unchanged.

- New standalone `editions/fabric-26.1` build (Minecraft 26.1.2, Fabric Loader 0.19.3,
  Fabric API 0.155.2, Java 25). It keeps the protocol v1 bridge so `cma-cli.ps1` works
  unchanged, and has a block-mod QA action subset: state and chat reads, verified
  commands, teleport and view, shape-aware block aiming, use and mining, block scans,
  inventory selection, screenshots with artifact download, creative-tab selection
  through the Fabric API, GUI clicks and keys, window resize, world entry and quit.
- `BridgeArtifactStore.ArtifactTooLargeException` declares a `serialVersionUID`.
- Fabric 26.1 edition: block aiming and mining keep retrying while the target chunk is
  still loading after a teleport (100-tick settle window).

## Unreleased - window input for in-game ImGui

- New `window.pointer`, `window.button`, `window.click`, `window.scroll`, `window.key`,
  `window.type` and `window.release` deliver synthetic input through the game window's
  installed GLFW callbacks. While active, `compat.AxiomImGuiGlfwPollMixin` (optional,
  `@Pseudo`) answers Axiom's per-frame GLFW polls from the virtual state, so CMA can
  drive the Axiom editor. `key.release_all` and resets release window input.
- Window callbacks run as synthetic input (`BackgroundInput.dispatch`), so CMA's
  isolation mixins no longer cancel them as physical input on Minecraft's keyboard
  and mouse handlers or trigger an emergency takeover; `window.key` now reaches
  Minecraft key handling.
- `observe.capture` completes on the frame that carries its own request and source
  (new `CompletedCaptureLog`) and returns that frame's `frameId`, `source`, `reasons`
  and history `imagePath`. Before, any newer frame finished it, so under hitch load a
  `source=window` request could report an automatic world frame.
- World captures yield while a window capture is pending; under a stream of hitch
  captures the window capture otherwise never got the shared in-flight slot.
- `window.type` also invokes the window's plain char callback (after the char-mods
  callback, skipped with Ctrl/Alt like GLFW). Axiom 6 feeds ImGui text input from the
  plain callback, so typed characters never reached its fields (gap d0d76b71).
- `key.press` also clicks the mapping once, as a physical press does, so mods that read
  `KeyMapping.consumeClick()` (for example the Axiom context menu) react to it.
- The optional Axiom poll compat also covers `EditorUI`, `Keybind` and `InputHelper`, so Axiom's
  in-game keybinds (polled with `glfwGetKey` outside the editor) see `window.key` input.
- Window captures size the back buffer from GLFW (Axiom rewrites Minecraft's Window
  framebuffer size to its editor viewport).

## Unreleased - composited window capture

- `observe.capture` takes `source=window` to read the composited window back buffer
  just before the swap (`MinecraftWindowCaptureMixin`, `WindowFramebufferReader`).
  Overlays drawn onto the default framebuffer, such as Dear ImGui editors, were not
  in `world` captures, which read the main render target. `world` stays the default.
- The Claude skill copy is synced to skill 1.5.4 so package and update checks run
  cleanly on Linux.

## Unreleased - upstream 0.18.2-dev merge

- Merged upstream `main` through `c2925b4`; the `screenEpoch` exposure now uses
  upstream's `ScreenEpochTracker`, with `ui.replace_text` x/y focus kept on top.
- Linux fixes for the merged scripts: portable evidence path checks, correct
  `Get-CmaRelativePath` output, POSIX process snapshots for startup diagnostics and
  automation preparation, and symlink-based redirect fixtures in
  `Test-CmaEvidenceConcurrency`.
- `Add-CmaUtf8Line` appends under an exclusive lock off Windows. With a shared lock,
  concurrent writers such as parallel session closes lost or corrupted evidence and
  archive index lines (8 writers x 50 lines kept only 314 intact).
- `BenchmarkProbe` reads system CPU load through `getCpuLoad()` instead of the
  deprecated `getSystemCpuLoad()`.

## Unreleased - QA recovery and shutdown

- `state.full` and `screen.inspect` return `screenEpoch` (merged with upstream).
- `ui.replace_text` takes optional `x`/`y` to focus the EditBox at that GUI point.
- New `screen.respawn` action presses the death screen's Respawn button and verifies
  the player is alive; `state.full` recommends it on a `DeathScreen`.
- `screen.enter_world` and `screen.join_server` work from a `DisconnectedScreen` or
  Forge `ModMismatchDisconnectedScreen`;
  `screen.join_server` also opens the server list from the title screen.
- New `screen.connect` direct-connects to `localhost` or a loopback/private-network IP
  literal without a saved entry; public addresses and host names are rejected.
- `cma-instance.ps1 stop` quits a client and waits for exit, reporting clients that
  finish shutdown but hang in native exit handlers. `-ForceAfterShutdownSeconds`
  opts into killing that exact process only after the shutdown log evidence.

## Unreleased - offline QA launches

- `prism-codex.ps1 launch -OfflineName <name>` starts a Prism instance offline with an
  explicit player name (`--offline`) for local offline-mode test networks, so QA
  clients without Prism accounts no longer need a launcher call outside CMA. The name
  must be a valid 3-16 character Minecraft username and cannot be combined with `-Profile`.

## Unreleased - multiplayer QA reconnect

- Keep an explicit `autoArmOnStart` arm across a multiplayer disconnect when
  `allowMultiplayerControl` is also enabled, so disposable QA clients can click through
  a proxy kick or server-transfer reconnect. Without both opt-ins a multiplayer logout
  still disarms. Verified live against a local proxy test server.

## Unreleased - Linux tooling

- Run the repository tooling on Linux with PowerShell 7: shared `scripts/cma-platform.ps1`
  resolves XDG/Flatpak Prism roots, `prismlauncher` on `PATH`, Java processes without
  CIM and the POSIX Gradle wrapper; Windows keeps its existing routes.
- Launch Prism through `setsid` with private stdio so a logged caller returns and the
  client survives the caller's session. Focus-requiring fast-session steps verify the
  registry's `windowFocused` and activate through KWin scripting, `xdotool` or `wmctrl`.
- Match POSIX instance command lines case-sensitively with `:` classpath boundaries;
  default the shadow workspace to `$XDG_DATA_HOME/codex-workspaces` off Windows.
- Create the bridge token's temporary file owner-only and fail the bridge start closed
  when POSIX permissions cannot be applied.
- Commit `gradlew` and hooks executable; reject a non-executable wrapper instead of
  letting PowerShell open it as a document. Windows-only scripts fail immediately
  elsewhere. Add a Linux CI job and `Test-CmaPlatform.ps1`.

## 0.18.1-dev / skill 1.5.2

- Fix normal synthetic Shift-clicks for container slots that poll InputConstants,
  including AE2's player-inventory path. Scope both modifier helper/polling routes
  to the game thread/window and restore them on exit; no OS input or companion needed.
- Add compiled `namespace:*` selectors to bounded loaded-block inspection; reject
  malformed globs and normalize Minecraft registry-ID parser errors to validation
  failures rather than HTTP 500s.
- Label guarded inventory clicks as vanilla menu-packet dispatch, not proof of a
  custom screen action or item transfer. Live AE2 acceptance remains pending.

## Skill 1.5.1 / companion 0.1.1 (CMA JAR unchanged)

- Make normal CMA the default; use Minecraft Control only for demonstrated gaps
  before separately authorized last-resort Windows control.
- Retain the original private limitation report even when fallback succeeds;
  release/detach and return to normal CMA after the gap operation.
- Advertise the routing rule in MCP initialization and entry-tool descriptions;
  verify those actual protocol responses in the smoke test.

## 0.18.0-dev — Minecraft Control candidate

- Add opt-in server-owned background leases, bounded input, physical takeover,
  clipboard isolation and runtime-scoped lost-focus pause suppression.
- Add `input.pulse`, guarded `ui.gesture` and clipboard-free `ui.replace_text`.
- Add a separate .NET 10 MCP/broker companion with exact instance identity,
  same-user IPC, bounded jobs, private per-attachment evidence/reports,
  selected-HWND capture and optional preview/takeover UI.
- Preserve explicit desktop escalation and strict benchmark boundaries. This is
  an unreleased candidate, not universal GLFW/minimized/mod-adapter qualification.

## Skill 1.4.5 (CMA JAR unchanged)

- Require immediate private filing of encountered CMA workflow/capability/verification gaps, including failed fallbacks and issues worked around or fixed in the same task.
- Add a verified shadow-workspace reporter independent of stable-release availability and Windows usage; keep sanitized upstream classification and approved public submissions separate.
- Require an explicit finish-time gap review and verify current-session reports before archiving. Chat-only disclosure is not filing.

## 0.17.4-dev (unreleased)

- Add `observe.hover_capture` for bounded virtual GUI hover with Shift/Control/Alt held through complete rendered frames and full-resolution PNG readback.
- Guard synchronized menu slots and item changes, reject covering overlays, clean up on cancellation/reset/logout/timeout, and keep screenshots in the private shadow runtime without OS input.
- Document the live-schema gate and require visual inspection before claiming tooltip content; native GLFW polling is not emulated.

## 0.17.3-dev (unreleased)

- Add focus-independent `screen.open_pause_menu` using normal Minecraft pause-menu logic, with next-tick verification.
- Add `screen.open_mod_config` for exact Forge-registered mod configuration factories, explicit unsupported results, safe parent screens and cancellation restoration.
- Preserve custom screens instead of discarding them; document the existing observed-button route for mods that add custom pause-menu buttons instead of registering a Forge config factory.

## 0.17.2-dev (unreleased)

- Reject incomplete/unsampled benchmarks and warmed cold-clone reuse; fix render-distance ladder guards and bounded focus recovery.
- Isolate measured work from routine observations, automatic profiling and defense; move file fingerprints and final aggregation/reports off the client thread; bound frame memory.
- Align GPU samples by frame ID, compute Student-t intervals for actual sample counts, distinguish unobserved instrumentation, and support explicit file/mod baseline differences.
- Run reset cleanup on the client thread, revoke stale bridge admission leases, retain controller ownership through bounded plan cleanup, and clean up failed actions.
- Refuse missing explicit crafting recipes and cap diagnostic log-tail reads.
- Authenticate private stable-release checks, pin updates to the checked tag/manifest, sanitize gap drafts again before submission, verify private-history retention, and add pre-commit/pre-push private-path guards.
- Route all CMA runtime/history/screenshots and operational support output to the verified external shadow workspace. Add an explicit copy/hash/metadata-verified migration; repository-local history is superseded.

## 0.17.1-dev (unreleased)

- Add standalone `client.quit`: save/disconnect, acknowledge, then request normal Minecraft shutdown; never force-kill and never claim process-exit verification.
- Add optional public-API JEI category/recipe visibility inspection, hidden-entry labeling, filter text, and normal recipe-screen opening. Minecraft recipe search no longer claims JEI equivalence.
- Route screen clicks, keys, text, and scrolling through Forge screen pre/post events so mod overlays receive synthetic GUI input.
- Keep new agent evidence and archives in a verified external Codex shadow workspace; retain existing product action-history behavior.

## 0.17.0-dev

- Expand native benchmarking into render-sweep, warm-streaming, cold-generation, chunk-boundary-churn, Create-simulation, and mixed worst-case profiles with route segments and stationary phases.
- Add speed/render-distance ladders, explicit cache/snapshot/factory workload classification, cold-pass validity rules, deterministic environment fingerprints, and render-distance restoration.
- Add dormant packet, chunk, mesh/upload/readiness, client-tick, solid/translucent, entity, block-entity, particle, OpenGL GPU-time, allocation, integrated-server, process, VRAM, and coarse Create telemetry with explicit capability gaps.
- Add per-segment frame/CPU/GPU statistics, confidence intervals, spatial hitch/camera records, cautious bottleneck-candidate findings, a combined load timeline, deep HTML tables, and compressed telemetry spreadsheets.
- Narrow the CMA Codex skill so incidental Vault Hunters work, unrelated mod coding, mixin merging, particle/asset/model work, and offline JAR/source inspection no longer activate CMA workflows.

## 0.16.1-dev

- Generate a self-contained HTML report for every native benchmark with executive metrics, deterministic remarks, SVG graphs, spreadsheet-style condition/trial/telemetry tables, environment details, and artifact references.
- Capture bounded route and condition screenshots only during unmeasured preload/warmup phases, embed them in the HTML, and retain standalone JPEG artifacts.
- Compare single-condition runs automatically against the newest prior result with the same profile, mode, and route hash, while keeping changes within +/-2% informational.
- Return the HTML report path alongside the JSON result path and keep report generation dormant outside benchmark finalization.

## 0.16.0-dev

- Replace the optional VH Benchmark adapter with a dormant benchmark engine built directly into CMA.
- Fly the deterministic six-point spectator route continuously through preload, warmup, and measured trials while recording primitive frame intervals, client render CPU time, GC deltas, heap/chunk/entity context, and environment metadata.
- Preserve balanced VRO ABBA and exact-count comparison modes, while keeping ordinary flight and Spark diagnostic modes independent of any separate benchmark mod.
- Restart interrupted preloads/trials after stable focus recovery, and restore player position, abilities, game mode, and VRO state on completion, cancellation, reset, or logout.
- Write JSON, summary CSV, and optional compressed raw-frame CSV results to the external per-instance CMA runtime and expose them through the authenticated benchmark artifact category.

## 0.15.1-dev

- Retain completed CMA action audits inside each local checkout under the Git-ignored `.cma-local-history/` tree.
- Register stopped package-managed instances to write directly to their installing checkout while retaining a safe external-runtime fallback.
- Import existing external audits at skill start and finish without deleting originals, extending prefix-compatible history and preserving divergent imports separately.
- Make package validation reject missing ignore protection or any tracked private-history path.

## 0.15.0-dev

- Add authenticated native plans that execute complete multi-step jobs inside the Minecraft client instead of requiring an agent round trip for every action.
- Add durable JSONL plan journals with timestamped attempt, progress, heartbeat, retry, cleanup, and terminal events.
- Add per-step deadlines, optional no-progress detection, bounded retries, input/navigation recovery, cleanup, variables, conditions, and live-state verification.
- Add an explicit `NEEDS_ATTENTION` terminal state with compact escalation details when CMA cannot safely prove or recover completion.
- Add plan submit, list, blocking wait, event-cursor, and cancellation bridge endpoints plus a low-overhead PowerShell client.
- Store high-churn audit, observation, diagnostic, session, native-plan, and bridge-runtime output in a centralized per-instance runtime outside Minecraft so launch/resource cache fingerprints remain stable.
- Add a repository-owned Codex skill with lightweight combined mod/skill update checks, verified user-skill and complete-JAR installation, and live-schema capability synchronization.
- Add structured Windows-control gap reporting, known unavoidable exemptions, and an approved GitHub contribution path for closing CMA capability gaps.

## 0.14.0

- Relicense CMA from MIT to GNU GPL version 3 with HoYin1600p as the public project identity.
- Add `input.apply` for validated atomic multi-key, camera, and hotbar control in one client-thread action.
- Add bounded sequence-cursor chat history through `state.chat`.
- Add current tab-list inspection through `state.players`.
- Add `state.full` for compact player, screen, crosshair, inventory, chat, player-list, and controlled-key state without framebuffer capture.
- Document the Codex Client Control source audit, exact revision, license discrepancy, adopted behavior, and deferred WebSocket/fake-player scope.
- Add a complete future-agent operating guide and instance-aware `state`, `chat`, and `players` wrapper commands.
- Add `mouse.scroll` and `/cma mouse scroll` to reproduce normal wheel input for hotbars, spectator controls, Forge hooks, and open screens.
- Detect populated Prism `minecraft` and `.minecraft` game roots instead of assuming one layout.
- Expose the selected hotbar stack plus complete SNBT and structured NBT for every inspected stack, and include NBT in stale-state fingerprints.
- Wait for Minecraft command feedback, reject known/red command errors, and require explicit opt-in for unacknowledged dispatches.

## 0.13.1

- Fix the 0.13.0 production launch crash by generating and embedding CMA's dedicated mixin reference map.
- Verify every complete build contains production mappings for synthetic Shift, Control, and Alt screen modifiers.

## 0.13.0

- Add one-command authenticated bridge readiness checks with per-instance process, port, token, lifecycle, and armed-state discovery.
- Add `screen.enter_world` to enter an exact or sole world from either the title menu or world list without coordinate clicks.
- Preserve explicitly configured singleplayer auto-arm after returning to the title screen while still cancelling outstanding actions.
- Add scoped Shift, Control, Alt, and Super masks to raw and semantic GUI clicks for custom-screen modifier behavior without desktop input injection.
- Update fast-session startup, agent guidance, tests, and documentation around title-screen action preconditions and bridge authentication.

## 0.12.0

- Replace the crashing Baritone mine-process tree path with conservative navigation plus CMA-owned, crosshair-verified normal mining input.
- Make block aiming settle for a client tick and fail when the requested block is not actually under the crosshair.
- Add exact `world.mine.block`, semantic `inventory.select`, verified `screen.close`, and compact `agent.context` actions.
- Let coordinate navigation expand an unreachable exact goal through a caller-bounded near-goal radius and report the fallback used.
- Resolve replaced modpack recipes automatically by scoring loaded, known, grid-compatible, inventory-craftable candidates.
- Preserve bounded exception stack traces in failed action results.
- Exempt authenticated read-only lookups from the mutation rate budget and add bounded request long polling.
- Add one-command `cma-cli.ps1 invoke` and instance-aware `cma-agent.ps1` context/guide/action workflows.

## 0.11.0

- Add atomic per-instance bridge/lifecycle discovery and focus requirements to every bridge action schema.
- Add semantic world/server selection, complete live keybind catalogs, task preflight/completion contracts, loaded-recipe search/planning/crafting, and bounded tag-aware block discovery.
- Add survival-only scoped tree harvesting with temporary Baritone permissions and verified drops.
- Add explicitly armed hostile detection, shield, melee, and configured low-health ability defense with logout cleanup.
- Add a configurable green top-right active-control indicator.
- Add conditional/retry fast sequences, automatic bridge-port discovery, per-run hotkey retention, and a build/backup/hash/deploy/launch/ready instance workflow.
- Let the persistent controller resolve its token and bridge endpoint from a named Prism instance.

## 0.10.1

- Add a machine-readable Prism interface for exact instance discovery, resolution, status, and asynchronous launch without desktop control.
- Keep Prism authoritative for account, Java, memory, environment, and JVM argument selection.
- Let the fast-session runner derive an instance's game root automatically and launch by its exact folder ID.
- Retain Prism interface requests and results in date-organized JSONL logs.

## 0.10.0

- Add observation schema 4 with synchronized inventory/container menus, carried stacks, semantic slot roles, item metadata, and stale-state fingerprints.
- Add read-only `inventory.inspect` plus guarded, server-authoritative `inventory.click` actions for reliable crafting and container work without screenshots.
- Add `observe.click_current` to eliminate false stale-click failures caused only by newer heartbeat captures.
- Add a retained, single-process fast session runner that reuses or launches Prism, enters a sole test world, and executes compact action sequences with adaptive polling.
- Document staged block scans so broad radius-32 searches are reserved for fallback use.

## 0.9.3

- Add VH Benchmark 0.2.2 exact-count comparisons through local commands, scenarios, and external plans.
- Reject exact-count requests against older VH Benchmark automation APIs instead of silently running an unsupported mode.
- Update the VRO benchmark matrix to collect exactly five enabled and five disabled trials in balanced order.

## 0.9.2

- Restore an explicitly configured automatic bridge arm after a safe singleplayer login, because Forge emits a disconnect safety transition while opening an integrated-server world.
- Continue disarming on logout and refusing automatic or external mutation whenever the multiplayer control gate is closed.

## 0.9.1

- Add a default-off `bridge.autoArmOnStart` option for isolated automation instances that must accept authenticated title-screen control after launch.
- Keep normal installations disarmed by default and emit an explicit warning whenever automatic arming is enabled.

## 0.9.0

- Add optional VH Benchmark 0.2.1 automation with structured status and session configuration.
- Add autonomous flight, VRO ABBA comparison, Spark diagnostic, and custom-route actions that wait for exact completion and return the result path.
- Abort benchmark work safely when a CMA request is cancelled or times out, and return VH Benchmark to dormant mode by default.
- Expose approved VH Benchmark JSON, CSV, gzip, and HTML results through the authenticated `benchmarks` artifact category.
- Add local benchmark commands and an external benchmark-matrix plan example.

## 0.5.0

- Add retained frame-time telemetry with median, p95, p99, hitch counts, and correlated observation capture.
- Add JVM memory, garbage collector, thread CPU/stack, client/world, OpenGL, mod inventory, render-stack, and input diagnostics.
- Add bounded diagnostic bundles containing checksummed manifests, selected configuration, shader settings, latest observations, thread dumps, and log tails.
- Add named timed Spark profiles, report URL correlation, diagnostic markers, and optional recurring-hitch profile triggers.
- Add reflection-isolated Oculus and Distant Horizons adapters for shader state, shader reload/selection/options, DH state, and nearby LOD rebuild requests.
- Add Forge key-event tracing at high and low priority plus keybind conflict reports.
- Add client fullscreen, window size, HUD, vanilla render distance, and resource-reload actions.
- Add strict JSON scenarios with a shared action catalog, waits, assertions, failure policies, cleanup, cancellation safety, and render/client state restoration.
- Add a local session heartbeat and clean-shutdown marker for later external process monitoring.
- Add JUnit coverage for scenario validation and action-catalog boundaries.

## 0.4.0

- Add process-local named pose checkpoints and Baritone-backed checkpoint return.
- Add measured forward and cardinal walking through normal Minecraft input with stall, deviation, timeout, screen, death, and dimension guards.
- Add bounded loaded-block and entity inspection with registry IDs, state, distance, health, and visibility data.
- Add world-position, shape-aware block, and entity aiming actions.
- Add fresh crosshair inspection to both queued actions and observation schema version 2.
- Add expected-target validation before normal use or attack input is dispatched.
- Add configurable world-interaction distance, radius, result, work-budget, and settle-time limits.

## 0.3.0

- Embed the complete Baritone 1.8.6 Forge runtime as an intact nested JAR.
- Pin Baritone source commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11` and verify the vendored runtime SHA-256 during every build.
- Add a conservative, configurable Baritone policy that disables breaking, placing, inventory manipulation, bucket falls, portals, and Baritone chat commands by default.
- Add queued coordinate navigation, stop, policy reload, and status commands through the CMA control API.
- Cancel navigation on timeout, cancellation, logout, death, an opened screen, or a dimension change.
- Include Baritone attribution, provenance, and LGPL-3.0-or-later license text in the source tree and built CMA JAR.
- Record world perception, verified interaction, checkpoints, and closed-loop movement as the next milestone before external transport.

## 0.2.0

- Add semantic screen and widget observations with stable element IDs.
- Add event-driven, explicit, post-action, and heartbeat framebuffer captures.
- Add atomic `latest.json`/`latest.jpg` output with image hashes and correlated frame IDs.
- Add bounded timestamped observation history and capture performance metrics.
- Add stale-safe element clicking by observation frame and element ID.
- Keep framebuffer readback on the render thread while moving conversion, JPEG encoding, hashing, and I/O to a bounded worker.

## 0.1.0

- Scaffold Forge 1.18.2 / Forge 40.3.11 client-only mod.
- Add transport-neutral queued control API and structured results.
- Add messaging, command, movement, view, key, screen, screenshot, Spark, wait, and diagnostics actions.
- Add cancellation, emergency input reset, audit logging, and local `/cma` development commands.
- Document the external transport and scenario-engine direction.
