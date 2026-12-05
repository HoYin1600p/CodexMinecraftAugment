# Claude Code adapter reference

Situational Claude Code execution details, tool mappings, edition/Vault/ImGui notes,
runtime-sweep lessons, and test-runner checklists extracted from [SKILL.md](../SKILL.md).
Load this reference whenever you run `scripts/agent/cma`, configure instances/dev-runs,
drive multi-edition or Vault Hunters clients, script long test loops, or run the
Claude test/release verification suite.

## Claude Code CLI wrappers and instance setup

- **Bash helper (`scripts/agent/cma`):** From Bash, prefer the `scripts/agent/cma` entry point over hand-built wrapper
  calls: `scripts/agent/cma run <<'EOF'` / *PowerShell text* / `EOF` logs the
  command (no quoting boilerplate), and `cma event <type> <message> [ref]`,
  `cma artifact <path> <description>`, `cma session-id`,
  `cma fingerprint <purpose> [commit]` (adds the `CHANGE_FINGERPRINTS.md` row for
  the active session), `cma rebind-skill [version]` (after editing
  `.claude/skills/cma-work`; increments the last version number by default) and
  `cma gap-repeat <report-id> <note>` replace the matching hand-written steps.
- **Instance setup (`cma-instance.ps1`):** `scripts/cma-instance.ps1 list` shows each instance's Minecraft
  version, loader, installed CMA jars and bridge config; `configure-bridge
  -Instance <id> -BridgePort <port> [-AutoArmOnStart true|false]
  [-AllowMultiplayerControl true|false] [-DisableBridge] [-DryRun]` edits
  `config/cma/cma-client.toml` and refuses a running client or a port another
  instance already has enabled. Changing auto-arm or multiplayer control needs the
  owner's authorization for that instance.
- **Long scripts via `-File`:** For a long script, write it to a file and run
  `Invoke-CmaLoggedCommand.ps1 -File <script.ps1> [-ArgumentList ...]` instead of quoting a one-liner; the
  wrapper logs the path, SHA-256 and full text and keeps a copy in the evidence session
  (`commands/<id>.script.ps1`). Details in [script-parameters.md](script-parameters.md).
- **Gradle wrapper:** `gradlew.bat` (Linux: `./gradlew`, which must be executable) runs through the
  logged-command wrapper like any other command.
- **Desktop fallback naming:** "Windows control" / desktop input means any desktop-control tool available in
  the Claude session. It remains the last resort with scoped user authority.

## Companion MCP naming boundary

- Minecraft Control tools appear in Claude Code as
  `mcp__minecraft-control__minecraft_*` only if the user has registered the
  companion in Claude Code (`claude mcp add ...` with the same executable and
  `mcp --shadow <shadow workspace>` arguments as Codex's `config.toml`).
  Registering it is a separate, explicitly authorized action; never do it on
  your own. If the tools are absent, stay with normal CMA scripts.

## Action discovery, compact reads, and instance resolution

- Discover actions with `GET /v1/actions?index=true` and fetch
  `/v1/actions/{name}` only for actions you will use; avoid the full schema dump.
- Pass `compact=true` to `state.full` and `inventory.inspect` (`cma-agent.ps1 state
  -CompactInventory`) on root Forge unless you need slot GUI coordinates, class names or structured
  NBT; edition `inventory.inspect` takes no arguments and rejects `compact` with HTTP 400.
  Use `screen.inspect` for widgets (`actionableOnly`, `includeText`, `frames`, `overlays`;
  returns `viewport`, `widgetCount`, and `overlays`; `includeText=true` also reads text, item icons and
  tooltips that mod screens draw without widgets), and `cma-native-plan.ps1 run` for one-call plans
  whose `save` values come back in `plan.variables`.
- Connect with `-InstanceName '<Prism name>'` on `cma-agent.ps1`, `cma-cli.ps1` and
  `cma-native-plan.ps1`; they resolve the live bridge URL and token the same way. Do not paste
  `-BaseUrl` / `-TokenFile` by hand (an explicit one still wins if you must).

## Scene setup with chunked native plans

- Scene setup (many `/tp`, `/summon`, `/setblock`, `/fill`, `/time` commands): write one command per
  line to a text file in the shadow workspace and run
  `cma-native-plan.ps1 commands -InstanceName '<name>' -File <cmds.txt> [-Chunk 150] [-FeedbackTicks 3]
  [-OnFailure continue|stop] [-Json]`. It builds chunked native plans, paces itself under the bridge's
  240 POSTs/minute and 64 KiB limits, retries HTTP 429, and reports failures by file line (exit 0 all ok,
  1 some failed, 2 bad input or no bridge). Do not hand-build chunked plan scripts and do not send hundreds
  of single `do` or fast-session steps. The file is commands only: `shader.set` and other non-command actions
  are rejected inside native plans, so run those with `cma-agent.ps1 do` between command files.

## Gradle dev runs (`cma-devrun.ps1`)

- Gradle dev runs of a mod project (`./gradlew :<loader>:runClient`, game directory `<project>/<loader>/run`)
  are not Prism instances. Drive them with `scripts/cma-devrun.ps1 <operation> -Project <dir> -Loader <loader>`:
  `install -Jar <complete CMA jar> -BridgePort <unique port>` (previous CMA jar moves to `run/mods-previous-cma`,
  bridge auto-armed, multiplayer control off), `launch` (detached, passes `-p <project>` so the caller's directory
  cannot pick another build, waits for the bridge), `create-world` (creative superflat through the real Create World
  screen), `invoke -Action <name> -ArgumentsJson '<json>'`, `screenshot -Name <n> -OutputPath <png>` (downloads and
  hash-checks) and `quit` (waits for the exact game process). Give side-by-side dev runs different ports.

## Supported targets, editions, and instance operations

- **Supported targets (`docs/agent/EDITIONS.md`, shared details in [runtime-workflows.md](runtime-workflows.md)):**
  Forge 1.18.2 is the repository root (full **192-action** catalog incl. Baritone, ReplayMod `replay.*` and
  singleplayer/LAN `actor.*`, JEI, shaders, DH, Spark, benchmarks, defense, `clipboard.*`, `world.inspect.box`,
  and `vault.*`). Six standalone editions carry the shared **117–118-action** base harness:
  `editions/minecraft-1.18.2` (Fabric, Java 17, 117), `editions/minecraft-1.20.1` (Fabric, Forge; Java 17, 117),
  `editions/minecraft-1.21.1` (Fabric, NeoForge, Forge; Java 21, 117), `editions/minecraft-1.21.8` (Fabric, NeoForge;
  Java 21, 117), `editions/minecraft-1.21.9` (Fabric, NeoForge; Java 21, 117), and `editions/minecraft-26.1`
  (Fabric, NeoForge, Forge for `26.1.2`, `26.2`, and `26.3`; Java 25, 118 with `+ui.hover`). Test instances
  typically follow a `CMA <mc> - <Loader>` naming convention (for example `CMA 1.21.1 - Fabric`) with distinct
  localhost bridge ports. All targets share player safety/incidents (`IncidentTracker`, `PlayerSafety`,
  `teleport.safe`, `MoveProgress` fail-fast), `suppressMouseGrab` (headless/hidden-window runs via
  `configure-bridge -SuppressMouseGrab true` or `-Dcma.suppressMouseGrab=true`), observations, native plans
  (`cma-native-plan.ps1 commands`), world/screen actions incl. `screen.create_world` (`cma-new-world.ps1`,
  `cma-fast-session.ps1`), multi-client `scripts/cma-join.ps1`, input and window input, entities, checkpoints,
  tasks, recipes, and diagnostics; editions omit root-only integrations and return HTTP 503 on `/v1/control`.
  Build one target with `scripts/cma-edition-build.ps1 -MinecraftVersion <mc> [-Loader fabric|forge|neoforge|all]`;
  `-List` prints the version/loader/Java matrix. Shared protocol sources (`sharedProtocolSources`) and 26.1 common
  sources (`sharedEditionSources`) propagate automatically to consuming editions; Minecraft `26.3` replaced GLFW
  with SDL3 via `WindowCompat` and `WindowEvents` adapters (action arguments still use translated GLFW key codes).
  Edition differences: `inventory.inspect compact` is rejected with HTTP 400 (it takes no arguments), while
  `screen.inspect` takes `actionableOnly`, `includeText`, `frames` and `overlays` (reporting `viewport`,
  `widgetCount`, and `overlays`) like the root; root Forge and Fabric `1.18.2` call `Minecraft.createLevel`
  directly for `screen.create_world`, while the five `1.20.1+` editions drive `CreateWorldScreen` and answer the
  experimental-settings warning with Yes unless `confirmExperimental=false` (result reports
  `experimentalConfirmed`; supported game modes also differ by edition). Read `GET /v1/actions?index=true` on the
  running client before planning.
- **Recommended test-instance setup:** configure test instances to open maximized with music
  off and GUI scale 3 (re-apply after a client closes, since the game rewrites `options.txt`), and every world
  `cma-new-world.ps1` creates starts peaceful with daylight and weather cycles off, noon, clear weather and, on
  26.2+, `/time pause` (`-NoWorldDefaults` skips it). Fabric instances also need Fabric API in `mods`.
- **Dear ImGui / Axiom UIs:** In-game Dear ImGui UIs (Axiom editor) draw outside the main render target: capture them with
  `observe.capture source=window` (the whole game window, nothing else of the desktop) and drive them with the
  `window.*` actions (`window.pointer`, `window.button`, `window.click`, `window.scroll`, `window.key`,
  `window.type`, `window.release`), which reach GLFW callbacks and, for Axiom, its GLFW polls. Never fall back to
  a Windows screen capture for these.
- **Installing and reverting mods (`cma-instance.ps1 install-mod`):** Install a mod build with
  `cma-instance.ps1 install-mod -Instance '<A,B>' -Jar <jar> [-Match <glob>]`:
  it refuses running instances, backs the old jars up to `mods\.cma-backups\<UTC>`, verifies SHA-256,
  restores the backups on failure, and accepts dev builds. Do not hand-copy jars into `mods`.
  It refuses a jar whose loader or Minecraft range does not fit the instance (`-Force` overrides);
  `install-mod -Instance '<A,B>' -Auto` installs the package-manifest build that matches each instance.
  `-Instance` takes a Prism display name or a folder id (ambiguous or unknown names are refused with the
  candidates; `cma-instance.ps1 list` shows folder, display name and running state). Revert a test jar with
  `install-mod -Instance '<X>' -Restore <backup dir printed by install-mod>` (hash-verified, refuses while running).
- **Worlds (`cma-new-world.ps1`):** reusing an existing save is preferred (select it with `-WorldFolderId`). When a test needs a new
  world, run `pwsh -NoProfile -File scripts/cma-new-world.ps1 '<world name>' [-Instance '<X>']` (creative, cheats
  on, superflat; launches the instance if it is closed, refuses while a world is open) instead of copying a save
  or clicking through the Create World screen. Pass `-Instance '<name>'` or set
  `$env:CMA_DEFAULT_INSTANCE` (no hardcoded default). For other settings use `cma-fast-session.ps1 ready
  -CreateWorldName <name> -CreateWorldOptionsJson '<json>'`.
- **Restart into a world:** Restart into a world with `cma-instance.ps1 restart -Instance '<X>' -World '<W>' [-Jar <jar>]`:
  quit, optional install, then fast-session ready; it stops at the first failed phase and names it.
- **Screenshots and visual heartbeat captures:** Screenshots stay essential for GUI, new-block and render-mod work;
  semantic reads save tokens but never replace looking at the pixels when appearance is under test.
  Heartbeat captures are off by default: for visual or render testing (Distant
  Horizons, Embeddium, Sodium, shaders, flicker, corruption, frozen frames, watching a
  scene over time) enable them yourself with `observe.heartbeat intervalTicks=100`
  (shorter for flicker) and turn them off when that test ends. Do not wait for the
  user to ask.

## Vault Hunters (`the_vault`) testing

- Read `docs/VAULT.md` before using the `vault.*` actions. Start with `vault.status`, then read with `vault.state`,
  `vault.cake` (cake position and ready/generating/complete state),
  `vault.room.scan` (chests, spawners, doors, pylons, monoliths, cakes, crates, coins in
  a region) and `vault.modifiers.available` instead of screenshots or chat commands.
- The test aids `vault.time.*`, `vault.modifier.*`, `vault.objective.complete`,
  `vault.exit`, `vault.teleport` and `vault.template_cache` work only in a
  singleplayer world; never try them on a server. Prefer them over `/the_vault`
  commands (the modifier command applies modifiers twice).
- Enter a vault with one `vault.portal.enter` call (singleplayer, or a server where
  the player is an operator) instead of hand-built frames, aiming and teleports: it
  builds a frame around the player standing on the ground, gives a crystal, uses it
  on the block under the feet and returns once the player is in the vault. Pass
  `build=false` inside an existing frame's opening when not an operator.
- `vault.objective.complete` satisfies only the top-level gate (`gap 5a621ce2`): in
  some Vault Hunters elixir vaults the crate and victory sit behind a nested
  `the_vault:lodestone` gate, so no crate follows. Read the tree with `vault.state`;
  if a lodestone child still lists no `completedPlayers`, `setblock` a
  `the_vault:lodestone` beside the runner and `world.use.block` it (any unconsumed
  lodestone in the vault counts) and the crate award follows at once.

## Test scripting pitfalls and runtime-sweep lessons

Read `docs/agent/KNOWN_PITFALLS.md` for bridge startup/registration, request pacing, Linux window sizing,
command feedback, scaled summary buttons, synced vault state and champion-death caveats.
`world.inspect.box` reads an inclusive absolute box with a configured volume cap (root Forge).
`vault.objective.complete` also settles bingo boards and scavenger tiles, bypassing line rewards;
the client board can lag server state. Check headroom and floor before a vault teleport.
26.x `ui.hover` holds a GUI pointer until screen/epoch change, reset, cancel, release-all or `clear=true`.
Root Forge uses `observe.hover_capture`; optional ReplayMod Phase 1 playback (`replay.*`) and Phase 2
camera/cast/actor automation (`replay.camera.*`, `replay.skins.list`, `replay.cast.*`, singleplayer/LAN `actor.*`)
are documented in `docs/REPLAYMOD.md`. Camera-path editing, rendering and recording controls remain planned.
Never use broad process-name matching to terminate clients; preserve the owner-authorized quit workflow.

Lessons from long runtime sweeps; check these before scripting a test loop:

- `pwsh -Command "... ~ ..."` expands a bare `~` to the home directory and drops a
  bare `@s`. Keep Minecraft selectors and relative coordinates inside the quoted
  `-ArgumentsJson` string, or send them from a plan/function file.
- A server-console `/tp` targets the console's dimension (the overworld), which
  pulls a vault player out and lets Vault Hunters snap them back. Use
  `execute at <player> run tp ...` or `execute in <dimension> ...`.
- `ui.replace_text` needs a current `screenEpoch` (from `status`, `state.full` or
  `screen.inspect`) and either a focused EditBox or `x`/`y` inside the target field.
- Chat-based probes (for example a KubeJS `player.chat` handler) must cancel the
  message and must be updated when the classes they reference move; otherwise
  every probe shows in the player's chat and returns nothing.
- Give test players resistance and slow falling, check for `DeathScreen` before and
  after each case, and mark a case invalid instead of continuing after a death,
  kick or disconnect. Recover with `screen.respawn`; from a `DisconnectedScreen` or
  `ModMismatchDisconnectedScreen`, `screen.enter_world`, `screen.join_server` or
  (for a local test server without a saved entry) `screen.connect` rejoin directly.
- If `client.quit` logs a full shutdown but the process lingers (native exit
  handlers such as WaterMedia/libvlc), report the PID to the owner.
  `cma-instance.ps1 stop -ForceAfterShutdownSeconds 20` (kills only after the save
  and `Stopping!` markers appear) is owner-only: use it only when the owner has
  explicitly told you to force-end that client.
- Chat commands are limited to 256 characters: put long `give` NBT in a datapack
  function, and wait for an asynchronous `/reload` to finish before calling it.
- After a client or server-side disconnect CMA disarms unless both
  `autoArmOnStart` and `allowMultiplayerControl` are enabled; relaunch with
  `prism-codex.ps1 launch -Server` rather than waiting on a disarmed bridge.
- Screenshots of GUI work: use `PngShot 'name' [-Crop w,h]` from `CmaGuiHelpers.ps1`. It parks the
  pointer in a corner (skip with `-KeepPointer` when hover state is under test), sends F2 and keeps the new
  full-framebuffer PNG, cropped to a centered `w,h` or an exact `x,y,w,h`. For a recapture, crop at the
  same framebuffer size and offset as the image it replaces.
- A `DisconnectedScreen` right after login is not always the client's fault: check
  the server log for a flood of `ArgumentTypes ... Could not serialize` (a corrupt
  commands packet from a bad server start) before relaunching the client; a clean
  server restart fixes it.
- Vault Hunters queues one summary screen per finished run when a server ends it while the
  player is away from the screen (for example `/the_vault vault kick`). They stay open over the
  next scene, and `vault.portal.enter` then silently enters nothing. Before each new vault, run
  `vault.claim_summaries` (handles both widget-button and canvas-drawn summaries; the screen
  ignores Escape). GUI scale can change across launches, so never reuse coordinates from a different capture.

## Claude Code test-runner and release verification checklist

- There is no aggregate test runner. Run each `scripts/tests/Test-*.ps1` with
  `pwsh -NoProfile -NonInteractive -File`, so a test with mandatory parameters fails instead of
  waiting for input.
- On Linux skip `Test-MinecraftControlLive.ps1` and
  `Test-MinecraftControlMcp.ps1` (Windows-only companion tests; the live one also needs an
  instance).
- `Test-CmaPackage.ps1` and `Test-CmaSkillPackage.ps1` fail until `claudeSkill` in
  `updates/manifest.json` is rebound to the edited `.claude/skills/cma-work`.
- A change that touches `src/main/java` or `editions/` also needs `scripts/cma-edition-validate.ps1` (builds every
  edition profile; editions compile shared protocol sources from the Forge tree and 26.1 common sources);
  `scripts/cma-edition-parity.ps1 [-CommitRange '<base>..<head>']` reports per-edition action
  differences and which commits need a hand port.
- After rebuilding jars for a release, run
  `scripts/package/Publish-CmaEditionJars.ps1` (binds `mod.editions` in `updates/manifest.json`) and install
  with `cma-instance.ps1 install-mod -Instance '<A,B>' -Auto`, which picks each instance's version/loader build.
