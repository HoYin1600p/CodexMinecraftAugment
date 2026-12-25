"""Built-in concise CMA topic cards (`cma guide [list | <topic> | search <kw>]`)."""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from typing import Any

from .contract import UsageError, emit_success


@dataclass(frozen=True)
class GuideCard:
    topic: str
    title: str
    summary: str
    body: str


GUIDES: dict[str, GuideCard] = {
    "commands": GuideCard(
        topic="commands",
        title="In-Game /cma Local Command Syntax",
        summary="Offline reference for all registered /cma client commands (root Forge 1.18.2 + edition /cma bridge and /cma baritone).",
        body="""# In-Game `/cma` Local Commands

## Core, Queue & Messaging (Root Forge 1.18.2)
- `/cma status` | `/cma result <id>` | `/cma cancel <id|all>` | `/cma reset`
- `/cma wait <ticks>` | `/cma screenshot [name]` | `/cma debug`
- `/cma message <text>` | `/cma chat <text>` | `/cma command <command>`
- `/cma look <yaw> <pitch>` | `/cma tp <x> <y> <z> <yaw> <pitch>`
- `/cma move <x> <y> <z> <speed> <yaw> <pitch>`

## Keyboard, Mouse, UI & Input Diagnostics
- `/cma key press <translationKey>` | `/cma key release <translationKey>`
- `/cma key tap <translationKey> [ticks]` | `/cma key releaseAll`
- `/cma mouse scroll <vertical> [horizontal]`
- `/cma ui click <x> <y> <button>` | `/cma ui scroll <x> <y> <amount>`
- `/cma ui key <keyCode> <scanCode> <modifiers>` | `/cma ui type <text>`
- `/cma input trace <bool>` | `/cma input bindings <key> [scanCode]` | `/cma input recent [limit]` | `/cma input conflicts`

## Observations, Baritone, Benchmarks & Profiling
- `/cma observe [capture [reason]|status|click <frameId> <elementId> [button]]`
- `/cma baritone <status|stop|policy|goto <x> <y> <z> [radius]>` (available on root AND all 10 editions; `/cma baritone status` reads synchronously on the client thread for in-flight inspection while `baritone.status` runs sequentially between queued actions)
- `/cma benchmark status` | `/cma benchmark abort`
- `/cma benchmark <flight|compare|compare-exact|render-sweep|warm-streaming|cold-generation|boundary-churn|create-simulation|mixed-worst-case> <profile> [count]`
- `/cma benchmark diagnose <profile>` | `/cma benchmark route <profile> <file>`
- `/cma diagnostics <snapshot|threads|render|marker <message>|bundle [name]>`
- `/cma profile <start|stop|last|timed <name> <ticks>>`

## Render, Client State, Bridge & Scenarios
- `/cma shader <status|set <bool>|reload|select <pack>|option <option> <value>>`
- `/cma dh <status|set <bool>|rebuild <radius>>`
- `/cma client <fullscreen <bool>|resize <width> <height>|hud <hidden>|renderDistance <chunks>|reloadResources>`
- `/cma bridge <status|start|stop|arm|disarm|token rotate>` (available on root AND all 10 editions)
- `/cma scenario <list|actions|validate <name>|run <name>>`

## World Interaction (`/cma world ...`)
- `/cma world checkpoint <save <name>|list|delete <name>|clear|return <name> [radius]>`
- `/cma world turn <yawDelta> [pitchDelta]` | `/cma world look <x> <y> <z>`
- `/cma world aim <block <x> <y> <z>|entity <uuid>>`
- `/cma world walk <forward|north|south|east|west> <distance>`
- `/cma world inspect <crosshair|blocks <selector> <radius> [limit]|entities <selector> <radius> [limit]>`
- `/cma world use <block <expectedId> [x y z]|entity <expectedId> [uuid]>`
- `/cma world attack entity <expectedId> [uuid]`""",
    ),
    "testing": GuideCard(
        topic="testing",
        title="Scripted In-Game Testing & Bulk Suites",
        summary="mc-check specs first, 4-skill bulk pipeline, 17-target selftest, and bundled tools.",
        body="""# Scripted In-Game Testing (`mc-check` First)

## Core Rule (Every Agent)
- Always run in-game tests as scripted `mc-check` specs (~1-2 s/action vs 15-30 s per model turn).
- NEVER click through a test checklist by hand one action per turn.
- Hand-drive step-by-step ONLY for: investigating one failing spec, visual judgement `capture`/`captureDiff` cannot decide, an unexpected screen/crash/hang, or 2-client MP steps a per-client spec cannot express.
- Even when hand-driving scene setup, batch commands with `cma plan commands` / `cma-native-plan.ps1 commands -File <cmds.txt>` instead of single `do` calls.

## Runner: `tools/mc-check/Invoke-McCheck.ps1`
- Schema & docs: `tools/mc-check/README.md`, `tools/mc-check/mc-check.schema.json`.
- Always pass `-CmaRepo <resolved-cma-repo>` on direct calls and run `-WhatIf` once first (validates/builds, launches nothing).
- **Pre-quit warning:** a run **quits any running client for that instance by default UNLESS `-NoPreQuit` is passed**, then copies a fresh world, installs the JAR, launches, readies the world (answering Experimental Settings with a launch watchdog), runs `setup`/`steps`, quits (unless `-KeepClient` is passed), and scans logs/crash reports. Never run without `-NoPreQuit` if an owner-played or unrelated client could be affected.
- Exit codes: `0` = all passed, `1` = check/phase failed, `2` = bad spec or invalid args.
- Step types: `cmd`, `tp`, `check` (`execute if/unless`), `checkData`, `use`, `action` (any CMA action + `expect` or Python `scriptExpect`), `clickWidget`/`clickText`, `capture`/`captureDiff`, `sleepMs`, `repeat`, `forEach`, `restart`.
- Multi-spec fast path on one client: first batch with `-KeepClient` (and `-NoPreQuit` if caller verified no foreign JVM); subsequent batches with `-NoLaunch -KeepClient -ExpectedProcessId <pid> -ExpectedProcessStartTimeUtc <utc>` (both required together; exits 2 if either omitted); close via `cma instance quit --instance <id> --expected-pid <pid>`.

## Writing Reliable Checks
- Observe the actual behaviour (block state, NBT, entity, inventory, sound, screen text), not just command exit.
- Read mod source for exact block IDs, state properties, and NBT keys; never guess.
- Slow/random behaviour: raise `randomTickSpeed` (restore after) and poll with `retries`/`retryDelayMs` rather than one long `sleepMs`.
- Move the player 6+ blocks away from dropped items before asserting them; check sounds via `observe.sounds` and draw-only tooltips via `screen.inspect` (`includeText: true`).

## Bulk Pipeline, Selftest & Bundled Tools
- 4-skill bulk pipeline (`.agents/skills/` & `.claude/skills/`): `cma-bulk-test` (orchestrator + `Test-BulkInstances.ps1`), `cma-bulk-spec-author` (`targets.json`, cross-version matrix, `cma_check_common.py`), `cma-bulk-audit-gate` (`lint_mc_check_specs.py` zero-client-time lint + `-WhatIf`), `cma-bulk-runner-report` (`Invoke-BulkTarget.ps1` + privacy-sanitized `report_lib.py`).
- Reference 17-target selftest matrix (`1.18.2`-`26.3`): `tests/cma-selftest/README.md`.
- Companion bundled tools: `tools/cma-drive/`, `tools/mc-logscan/`, `tools/mcworld/`, `tools/cma-cake-soak/` (`cma-cake-soak` skill).
- Parallel lanes: 1 client per Prism instance copy addressed by folder ID (not colliding display names); budget ~3-6 GB plain / 8-10 GB modpack per client; tag runs with JAR path + SHA-256.""",
    ),
    "benchmarks": GuideCard(
        topic="benchmarks",
        title="Native CMA Benchmarks & Four-Pack Campaigns",
        summary="benchmark.preflight/configure/run/abort, flight vs compare-exact vs diagnose, and campaign state v2.",
        body="""# Native CMA Benchmarks & Multi-Pack Campaigns

## Dormant Native Suite (Forge 1.18.2 Root)
- Replaces the legacy VH Benchmark mod; do not install a separate benchmark JAR. Zero polling while idle.
- Lifecycle actions: `benchmark.preflight` -> `benchmark.configure` (session-only) -> `benchmark.run` (or `benchmark.abort`).
- Profiles (separate bottlenecks, never one blended score): `render-sweep`, `warm-streaming` (preload runs mandatory), `cold-generation` (0 preloads + fresh cloned world per pass + explicit `worldSnapshotId`), `boundary-churn`, `create-simulation` (`stopped`/`kinetic`/`belts`/`fluids`/`contraptions`/`trains`/`mixed`), `mixed-worst-case`.
- Modes: `flight` (single condition), `compare` / `compare-exact` (paired ABBA VRO enabled/disabled — rejects load ladders), `route` (custom), and `diagnose` (Spark-backed).
- NEVER enable Spark during scored FPS comparisons (`flight` / `compare-exact`): profiler overhead contaminates workload. Only `diagnose` owns Spark, and existing Spark sessions must stop before any run.

## Validity, Preflight & Focus Recovery
- Default `benchmark.preflight` guards: overworld spectator, noon with daylight cycle off, clear weather, render distance 32, VSync off, FPS cap 260 (1.18.2 unlimited), focused Minecraft window, shaders & DH disabled, live render heartbeat.
- `benchmark.configure` load ladders: `speedLadder`, `renderDistanceLadder`, `factoryState`, `worldSnapshotId`, `hitchThresholdMs`/`maxHitches`, `baselineFile` (filename only), `independentVariables` (<=16 exact mod/config/activeMod keys; wildcards rejected).
- Validity contract: requires `valid=true`, every route finished, and rendered samples in every trial. Hitting `maxTrialTicks` fails. Caps at 500,000 total / 250,000 per-trial frames instead of silently truncating.
- Focus loss or an opened GUI discards the contaminated series, waits for stability, and restarts the affected phase (recovery counts toward action deadline). Completion/abort/reset/logout restores player state, RD, and VRO.
- Telemetry `instrumentation.availability` marks unhit/replaced hooks as `not_observed` — never infer zero cost from absence. GPU queries carry frame IDs; skipped samples stay blank in CSVs.
- Outputs live in `<external-runtime>/instances/<key>/benchmarks/`: HTML report, `.json`, `-summary.csv`, `-frames.csv.gz`, `-telemetry.csv.gz`, unmeasured-phase screenshots, append-only `summary.csv`.

## Multi-Pack Campaign Runner (`Invoke-CmaFourPackCampaign.ps1`)
- Windows-only (`scripts/benchmark/Invoke-CmaFourPackCampaign.ps1`); refuses other OSes due to Win32 foreground/lock checks.
- Manifest (`-ManifestPath`): unique `key`, `launchName`, `worldDirectory`, `port`, `spawn [x,y,z]`; optional `cmaJar`/`cmaSha256` (defaults to `updates/manifest.json`), `requiredModPatterns`, `setupCommands`.
- Always validate first with `-Stage Full -ValidateOnly`. Stages: `Full`, `PreGenerate`, `Benchmark`.
- Flags: `-InstanceKeys`, `-TrialsPerCondition` (default 5, max 20), `-FlightOnly` (single-condition `flight` mode without VRO toggling), `-ShadersEnabled`, `-CampaignId`, `-PrismRoot`.
- Hardened resume: atomic `state.json` (`schemaVersion: 2`) with `resumeFingerprint` (manifest SHA, Prism root, targets, hashes, mode), per-attempt `benchmarkAttemptId`, `cleanup_pending` recovery, and Win32 byte-range `session.lock` verification confirming the open world matches `folderId`. Never force-kills clients or silently reduces trial counts.""",
    ),
    "gui-epochs": GuideCard(
        topic="gui-epochs",
        title="GUI Epochs, Hover, AE2, JEI, Sophisticated Storage & ImGui",
        summary="Fresh screenEpoch, hover capture, ui.hover, ui.replace_text, AE2/JEI/Sophisticated slots, and ImGui.",
        body="""# GUI Epochs, Mod Screens, AE2, JEI, Sophisticated Storage & ImGui

## Fresh `screenEpoch` & Screen Inspection
- `screen.inspect`, `state.full`, and `observe.status` compute and return a fresh `screenEpoch` (catching screen changes since the previous tick) — no extra `status` read is needed before GUI mutations.
- Mod screens often draw text, icons, and tooltips without vanilla widgets: pass `includeText=true` (and optional `frames` 1-5, `overlays=true`, `actionableOnly=true`) to `screen.inspect`.
- Exact-frame clicking: `observe.click` (`frameId` + `elementId`); heartbeat-race-tolerant clicking: `observe.click_current` or `observe.click_text`. Never cache raw coordinates across launches (GUI scale changes move buttons).

## Hover, Text Replacement & Modifiers
- `observe.hover_capture` (all targets): targets `menuId`+`slotIndex` or `x`+`y`, optional `modifiers` (`0-7`, Shift=`1`), `settleFrames` (`2-60`, default `2`), `includeText` (default `false`), 10 s deadline. Captures a private PNG; inspect pixels before claiming tooltip text.
- `ui.hover` (26.x editions only): holds a GUI-scaled virtual pointer at `x`/`y` for screenshot tooltips without moving the OS cursor. Clears on screen/epoch change, reset, cancel, `key.release_all`, or `clear=true` (`ui.gesture` takes priority while active).
- `ui.replace_text`: requires fresh `screenEpoch`, replaces focused vanilla EditBox without touching the host clipboard, and verifies resulting text. Pass optional GUI-scaled `x`+`y` (both or neither) to focus the EditBox under that point first.
- Synthetic GUI clicks & hover captures supply scoped modifier state to both `Screen` helpers and `InputConstants.isKeyDown` without host keys or background leases; explicit `modifiers=0` isolates host modifiers.

## AE2 & Custom Container Screens
- `inventory.click` uses Minecraft's guarded `vanilla_menu_packet` route (`customScreenHandlerInvoked=false`, `verificationRequired=true`).
- For AE2 custom UI behavior (Shift-transfer, terminal crafting), use observed `ui.click` with `modifiers=1` (Shift) and verify carried/inventory/server state afterward; dispatch success is not transfer proof.

## JEI Integration (Root Forge 1.18.2 Only)
- `jei.status` (adapter check), `jei.categories` (`includeHidden`, `item`, `role`, `offset`, `limit`), `jei.recipes` (`category`, filters, paging — custom recipes may omit registry IDs), `jei.filter` (`text`), `jei.show` (`category` OR `item`+`role`, mutually exclusive).

## Sophisticated Storage Dynamic Slot IDs
- Upgrade tabs live outside `AbstractContainerMenu.slots`, so list index != wire slot ID. CMA's allowlisted `SophisticatedCraftingSlots` adapter exposes open `CraftingUpgradeContainer` (9 `crafting_input` + 1 `crafting_output`) using `Slot.index` validated against `menu.getSlot(index)`.
- Check `slotCoverage` (`status`: `not_applicable`, `no_open_tab`, `tab_closed`, `unsupported_tab`, `exposed`, `unavailable`). When `unavailable`, guarded clicks are disabled. Sophisticated Backpacks & other tabs remain unexposed.

## Dear ImGui / Axiom UIs
- ImGui renders outside Minecraft's main render target: ALWAYS use `observe.capture source=window` (unobscured game window back buffer) + `window.*` (`window.pointer`, `button`, `click`, `scroll`, `key`, `type`, `release`). Never fall back to desktop screenshots.""",
    ),
    "pitfalls": GuideCard(
        topic="pitfalls",
        title="Known Testing & Scripting Pitfalls",
        summary="key.tap vs input.pulse, pwsh traps, 256-char chat, create_world/inventory diffs, lingering shutdown, PngShot.",
        body="""# Known Testing & Scripting Pitfalls

## Input & Keybinds
- `key.tap` vs `input.pulse`: single-press bindings (`key.inventory`, `key.drop`, `key.swapOffhand`, `key.chat`, hotbar keys) read `consumeClick()`, which only a click credits. `input.pulse` / `input.apply` hold WITHOUT clicking, so `input.pulse key.inventory` will NOT open inventory. Use `key.tap` or `key.raw` (`key.keyboard.e`).
- Hold bindings (`key.press` / `input.apply`) MUST be released explicitly via `input.apply` (`releaseUnspecified: true`) or `key.release_all`.

## Shell, PowerShell & Chat Command Traps
- `pwsh -Command` traps: bare `~` expands to home dir, bare `@s` is dropped, and trailing file arguments break `-ArgumentList` parsing. Keep selectors/`~` inside quoted JSON or run via `-File` with `-ArgumentListJson '["..."]'` (or `cma session run -- ...`).
- 256-char chat/command limit: put long `/give` NBT into a datapack function, run `/reload`, and wait for async reload completion before invoking the function.
- `gamerule send_command_feedback false` silences command acknowledgements (fails `command` unless `allowUnverified=true`). `CLIENT`/`ACTION_BAR` chat lines never count as server ack; pass `nextSequence` as `afterSequence` on `state.chat` cursor reads.
- Server-console `/tp` runs in the overworld dimension (yanks vault players out). Use `execute at <player> run tp ...` or `execute in <dimension> ...`.
- `DisconnectedScreen` right after login: check server log for `ArgumentTypes ... Could not serialize` (corrupt commands packet from bad server start) before relaunching the client; restart the server cleanly.

## World Creation, Inventory & Capture Idempotency
- `screen.create_world`: Forge 1.18.2 root and Fabric 1.18.2 call `Minecraft.createLevel` directly; 1.19.2+ editions drive `CreateWorldScreen` (`confirmExperimental=true` default, reports `experimentalConfirmed`; `gameMode` accepts `survival`/`creative`/`hardcore` on `1.19.2`–`1.21.9`, and `survival`/`creative`/`adventure`/`spectator` on `26.1+`) — follow with `wait.world` (controller resets while loading).
- `inventory.inspect`: root Forge supports `compact=true`; editions take NO arguments and reject `compact` with HTTP 400.
- Idempotent capture scripts: fail on command no-op/red rejections, set `/gamemode spectator` before sky/camera `/tp` (gravity drops survival players), check `DeathScreen` before/after cases, and copy `observations/latest.jpg` immediately because the next capture overwrites it.
- Window size comes from `options.txt` (`overrideWidth`/`overrideHeight`, `0` = 854x480), NOT Prism `instance.cfg`. KDE/KWin may refuse `client.resize` on maximized windows.
- `PngShot 'name' [-Crop w,h]` (`CmaGuiHelpers.ps1`): parks pointer in corner (pass `-KeepPointer` for hover tests), saves F2 full-framebuffer PNG cropped to centered `w,h` or exact `x,y,w,h`; match framebuffer size & offset on recaptures.

## Shutdown, Disconnects & Build Consistency
- WaterMedia/libvlc lingering JVM: if `latest.log` shows `Stopping!` (and `All dimensions are saved`) but the PID stays alive, report the PID to the owner and finish with `--client-disposition lingering-after-shutdown`. `-ForceAfterShutdownSeconds` is OWNER-ONLY.
- Disconnect disarmament: after multiplayer disconnect CMA disarms unless BOTH `autoArmOnStart=true` AND `allowMultiplayerControl=true`.
- Gradle JARs are non-reproducible across builds: build once per version and install that exact SHA-256-verified file across instances; never replace a JAR while the client runs.""",
    ),
    "updates": GuideCard(
        topic="updates",
        title="Package Manifest, Feed, Update Policy & Skill Sync",
        summary="updates/manifest.json, feed.jsonl, cma update check|ack|apply, seq-34 prebuilt JARs, and install-skill.",
        body="""# Package Updates, Manifest, Feed & Skill Synchronization

## Authoritative Files
- `updates/manifest.json`: pins `sequence`, `packageVersion`, `officialRemotes`, `defaultBranch` (`main`), root `mod` (`version`, `jarPath`, `sha256`), multi-version `mod.editions[]` (`minecraftVersion`, `loader`, `modVersion`, `jarPath`, `sha256`, `requires`), `skill` (`.agents/skills/cma-work` + `sha256`), `claudeSkill` (`.claude/skills/cma-work` + `sha256`), and `companion`.
- `updates/feed.jsonl`: append-only summary stream keyed by `sequence`. Read every unread entry in full before client work; acknowledge ONLY after acting on new guidance.
- Live running bridge schema (`GET /v1/actions?index=true`) is always authoritative over docs or older manifest entries.

## CLI Workflow (`cma update` & `cma package`)
- `cma update check`: compares installed state/fingerprints against `updates/manifest.json` and returns unread `feed.jsonl` entries plus any `onboardingQuestion`.
- `cma update ack`: advances the local per-adapter acknowledged feed sequence after reading and acting on unread entries.
- `cma update apply`: applies verified repository/skill/JAR updates according to the saved local update policy.
- `cma package install-skill`: syncs the managed user skill copy (`~/.agents/skills/cma-work` or `~/.claude/skills/cma-work`) from the repository and verifies its SHA-256. Never edit the installed user copy directly — edit the repo copy and sync.
- Skipping the update check (`cma session start --skip-update-check`) is allowed ONLY when explicitly requested by the user for the current task (never inferred; never skips audit retention).

## Update Policy (`automatic` vs `ask`)
- Policy is machine-wide and shared across Codex and Claude Code.
- If `onboardingQuestion` is non-empty, ask the user verbatim before any JAR deployment and persist their choice via `cma package preference`; NEVER choose `automatic` or `ask` yourself.
- Development-channel repo updates run `git merge --ff-only origin/main`. If the branch cannot fast-forward, STOP and report to the user — never force-reset or rewrite history.

## Published Prebuilt JARs (`--auto` / Seq 34) & Safe Installs
- Package sequence 34 ships prebuilt complete JARs under `libs/` covering root Forge 1.18.2 and all 37 multi-version edition targets (`1.18.2` through `26.4.1`, unified version `0.3.34`, with embedded pure-Java LGPL-3.0 Baritone, `/v1/auth/arm|disarm`, and `suppressMouseGrab`).
- Run `cma instance install --id <name> --auto` to install the manifest-pinned, SHA-256-verified prebuilt JAR for an instance's Minecraft version and loader. When testing local uncommitted Java changes, build once with `cma targets build` and install that explicit JAR.
- NEVER hot-swap a JAR used by a running client (disk edits do not reload a live JVM and break classloading). Always quit first (`cma instance quit`), verify PID exit, then install (backs up existing CMA JARs to `mods/.cma-backups/<UTC>`, checks loader/MC metadata, verifies SHA-256).

## Publishing a Package Update & Skill Binding
1. Change the implementation, skill, or both; leave any untouched counterpart skill (`.agents/` vs `.claude/`) unchanged.
2. Append one concise `updates/feed.jsonl` entry describing what agents must learn or download.
3. Increment `updates/manifest.json` `sequence` and the affected component versions.
4. Recompute skill tree fingerprints (`skill.sha256`, `claudeSkill.sha256`; update `.claude/skills/cma-work/UPSTREAM.json` via `scripts/package/Set-CmaClaudeSkillBinding.ps1` when rebinding Claude) and complete-JAR SHA-256 values (`scripts/package/Publish-CmaEditionJars.ps1` binds `mod.editions`).
5. Run `cma package verify` (`Test-CmaPackage.ps1`), skill/CLI/Gradle verification tiers, and public-identity/privacy checks.
6. Publish the same commit, release manifest asset (`cma-package-manifest.json`), and complete JARs together (stable channel checks the release manifest asset; dev channel tracks the official remote branch).""",
    ),
    "companion": GuideCard(
        topic="companion",
        title="Minecraft Control Companion & Escalation Order",
        summary="3-tier escalation order, private gap-first rule, /v1/control 10s lease (root only), and MCP boundary.",
        body="""# Minecraft Control Companion & Fallback Escalation

## Strict 3-Tier Escalation Order
1. **Normal CMA first (ALWAYS):** authenticated semantic actions, native plans (`cma plan`), Tier-1 stdio MCP (`cma mcp`, `cma_*` tools — see `cma guide mcp`), scripted `mc-check` specs, and repo/Prism CLI commands.
2. **Optional Windows Minecraft Control MCP companion (Tier 2):** `.NET 10` Windows x64 development candidate (not prebuilt in Git — build locally from `companion/` into `companion/build/`, MCP server `minecraft-control`; Claude tools `mcp__minecraft-control__minecraft_*`). Use ONLY for a demonstrated execution or verification gap that would otherwise require Windows desktop control.
3. **Scoped Windows desktop control (Tier 3, last resort):** only when both normal CMA and the companion fail, and only with explicit scoped user authority for the exact target and operation.
- Availability or background convenience is NEVER a valid reason to switch away from normal CMA.

## Mandatory Gap-First Rule
- File a private workflow-gap report (`cma session gap`) BEFORE attaching the companion when safe.
- A successful companion or desktop workaround NEVER erases the gap report.
- Limit companion attachment strictly to the gap operation, verify cleanup (`minecraft_stop` + `minecraft_detach` with consistent `gapReview=no_gaps|reported`), and return immediately to normal CMA.

## `/v1/control` Lease & Runtime Boundaries
- **Root Forge 1.18.2 ONLY:** all ten standalone editions return **HTTP 503** on `/v1/control` (no background leases).
- Requires opt-in `[control] allowBackgroundControl = true` in the stopped instance's `config/cma/cma-client.toml` (with user authority); existing bridge arming and multiplayer gates remain in force.
- Server-owned token lease expires after **10 seconds**; the hidden per-user named-pipe broker renews every 2 s during bounded authority and releases after 120 idle seconds. Physical input delivered to Minecraft requests takeover.
- Background mutation allowlist: `input.pulse`, `ui.gesture`, `ui.replace_text` (GUI mutations require fresh `screenEpoch`). Rejects `key.press`, `input.apply`, resize/fullscreen, strict benchmarks, and minimized WGC capture.
- `minecraft_desktop_handoff` first releases virtual input, verifies cleanup, and files a gap; it returns a proposal, NOT permission and NOT a desktop input API.
- Unqualified areas: physical human takeover/held host modifiers, arbitrary mod GUIs, resize/GUI-scale transitions, concurrent chats, pre-bridge startup capture, and automatic WGC-to-GUI coordinate transforms.

## Explicit MCP Registration Boundary
- Build the optional Windows companion locally from `companion/` (the archive is git-ignored); building or installing it NEVER writes MCP config automatically.
- Registering in Claude Code (`claude mcp add ...` pointing to the immutable shadow executable with `mcp --shadow <shadow-workspace>`) or Codex `config.toml` (`required=false`) requires separate explicit user approval. If the MCP tools are absent, stay on normal CMA.""",
    ),
    "safety": GuideCard(
        topic="safety",
        title="Security, Loopback Auth, Player Safety & Privacy Boundaries",
        summary="127.0.0.1 + 256-bit token, arm/MP gates, PlayerSafety, Baritone, always-on rules, gaps, ClientDisposition, shadow privacy.",
        body="""# Safety, Authentication, Player Safety & Privacy Boundaries

## Bridge Network, Auth & Mutation Gates
- Loopback ONLY: IPv4 `127.0.0.1` (no LAN binding, no browser CORS, no remote exposure).
- Authentication: per-install 256-bit random Bearer token in `config/cma/bridge-token.txt`. NEVER print, log, embed in gap reports, or pass tokens on command-line arguments; CLI/session outputs always redact to `<redacted>`.
- Default-off & disarmed: bridge starts disabled (`enabled=false`) and disarmed. State-changing actions require local runtime arming via authenticated loopback `POST /v1/auth/arm|disarm` (intentionally token-authenticated without an extra in-game step so local agents/scripts can arm singleplayer non-interactively) or in-game `/cma bridge arm|disarm`. Starting, stopping, and token rotation remain local-only (`/cma bridge start|stop|token rotate`).
- Independent multiplayer gate: `allowMultiplayerControl=false` by default. Even when armed (or when calling `POST /v1/auth/arm`), mutations on remote servers are refused unless explicitly authorized for that isolated test instance.
- `screen.connect` allowlist: accepts ONLY `localhost`, `127.0.0.0/8`, `::1`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, and RFC 4193 ULA `fc00::/7` (rejects link-local `169.254/16`, `fe80::/10`, `fec0::/10`, zone IDs, port 0, and public hostnames/IPs).
- Emergency stop: bind the in-game CMA emergency-reset key before unattended movement tests (or run `/cma reset` / `POST /v1/reset`) to immediately cancel queued/active work, release all CMA input, stop Baritone, disarm defense, and abort active task contracts.

## Shared Player Safety & Incidents (Root + All 10 Editions)
- `IncidentTracker`: every finished `GET /v1/requests/{id}` result delivers undelivered player incidents once (`died`, `damaged`, `falling`, `landed`, `entered_void`, `dimension_changed`, `screen_opened`, `left_world`, `joined_world`); `GET /v1/status` exposes live `player`, `latestIncidentSequence`, and `recentIncidents` without queueing.
- `PlayerSafety`: `state.full` / `agent.context` expose `onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`, `alive`, `airBelow`, `floorKnown`, `overVoid`, `effects`.
- `teleport.safe`: applies flight (creative/spectator) or 60 s Slow Falling before `/tp`, verifies arrival/floor, and warns if server refuses `/effect give` (`safety=auto` falls back with explicit warning; `safety=slow_falling` fails).
- `MoveProgress` fail-fast: `move` halts immediately on `dimension_changed`, `died`, `left_world`, `stalled` (40 ticks), `timed_out`, or (editions) `screen_opened`. Remote commands are paced >=100 ms for Velocity proxies.

## Conservative Defaults, Instance Authorization & Always-On Governance
- **Prism instance authorization:** NEVER launch, stop, configure, update, or modify a Prism instance without explicit authorization for that work (automatic update policy applies only to its configured scope).
- **Server-visible & destructive actions:** client actions are server-visible player actions; breaking, placing, or other destructive work requires explicit narrow scope and an audit trail. NEVER add arbitrary reflection, shell execution, or filesystem access to control actions.
- **Embedded Baritone & JAR rules:** embedded pure-Java LGPL Baritone across root and all 10 editions defaults to strictly non-destructive settings (`allowBreak`, `allowPlace`, `allowInventory`, `allowWaterBucketFall`, `allowPortals`, `chatCommands`, `renderPath`, `renderGoal` are ALL `false`), applies unconditional lockdown even when `enabled=false`, and excludes `nether-pathfinder` native binaries. NEVER install a second Baritone JAR or a `-slim` CMA JAR.
- **Trusted scenarios & diagnostic bundles:** treat `config/cma/scenarios/*.json` as executable instructions — never run an unknown scenario on a valuable world without reviewing it. Review diagnostic bundles before sharing them (they inventory mods, selected render configs, and a bounded `latest.log` tail; they exclude shader ZIPs, saves, credentials, and unbounded logs).
- Headless/unfocused protection: set `suppressMouseGrab=true` (`cma auth config --instance <name> --suppress-mouse-grab true` or `-Dcma.suppressMouseGrab=true`) to prevent OS cursor capture/warping (`ClipCursor`/`GLFW_CURSOR_DISABLED`/SDL relative); Pause on Lost Focus is kept disabled.
- File protection (always-on): NEVER delete, revert, or overwrite files you did not create without explicit user approval; preserve dirty files, local commits, and existing evidence.
- Scope exclusion (always-on): do NOT trigger CMA merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR/source inspection.
- Mandatory workflow gaps (always-on): promptly file any encountered CMA capability failure, workflow blockage, required unverifiable result, or necessary fallback via `cma session gap` (even if fixed in-task or worked around; chat-only disclosure is insufficient). Corrected command typos, hypothetical features, and unrelated modpack bugs are NOT CMA gaps. Verify `filed=true`, retain ID/path, keep reports private, and disclose any reporter failure.
- Upstream GitHub bug & gap reporting: external agents (or users) who hit a real CMA bug or capability gap may file a public GitHub issue on `HoYin1600p/CodexMinecraftAugment` (`gh issue create --repo HoYin1600p/CodexMinecraftAugment` or `.github/ISSUE_TEMPLATE/bug-or-gap.md`) **with user approval**. Include CMA version/JAR filename, MC version + loader, OS + Python version, exact action/CLI/MCP call, expected vs actual behavior, minimal repro steps, and a short bounded error snippet. **Always sanitize first:** strip Bearer/lease tokens (`bridge-token.txt`), local paths/OS usernames, real names, and private server addresses. Never file unrelated modpack bugs or typos.
- Clean client exit & `ClientDisposition`: close every touched client via `cma instance quit` (sends `client.quit`, verifies exact PID + start time exit, retries once, NEVER force-kills). `cma session finish --client-disposition` requires one of: `none`, `closed`, `lingering-after-shutdown` (only when `latest.log` proves `Stopping!` and `--client-note` names every lingering PID reported to the owner), `kept-open-owner-request`, or `kept-open-owner-playing` (both require `--client-note` naming the instance and owner instruction).
- Shadow-workspace privacy: all evidence sessions, archives, audits, workflow gaps, captures, and runtime dirs stay strictly in `<shadowWorkspace>` (never Git; symlinks/NTFS junctions rejected; verify via `cma session check-private`).""",
    ),
    "editions": GuideCard(
        topic="editions",
        title="Multi-Version Editions Matrix & Build Tooling",
        summary="Forge 1.18.2 root (193 actions) + 10 editions (1.18.2 to 26.4.1, 38 targets, 128-129 actions), native benchmarks, embedded pure-Java Baritone, Java/Loom/SDL3 caveats.",
        body="""# Multi-Version Editions Matrix & Build Tooling

## Supported Targets (`cma targets list`)
| Target | Path | Loaders | Java | Actions | Key Notes |
| --- | --- | --- | --- | --- | --- |
| 1.18.2 (root) | repo root | Forge 40.3.11+ | JDK 17 | 193 | Full catalog: vendored Baritone, JEI, shaders, DH, Spark, benchmarks, defense, `replay.*`/`actor.*`, `vault.*`, `clipboard.*`, `world.inspect.box` |
| 1.18.2 | `editions/minecraft-1.18.2` | Fabric | JDK 17 | 128 | Official Baritone v1.8.6 release nested; direct `createLevel` for `screen.create_world` |
| 1.19.2 | `editions/minecraft-1.19.2` | Fabric, Forge | JDK 17 target (Loom 1.11 / Gradle 8.14 needs exact JDK 21 to run Gradle) | 128 | Official Baritone v1.9.4 release nested; signed chat / `serverContent()`; Intermediary refmap on Fabric, SRG refmap on Forge |
| 1.20.1 | `editions/minecraft-1.20.1` | Fabric, Forge, NeoForge | JDK 17 target (Loom 1.11 / Gradle 8.14 needs exact JDK 21 to run Gradle) | 128 | Pure-Java Baritone source build (`nether-pathfinder` excluded); legacy NeoForge `47.1.106` (`CMA-Loader: neoforge`, SRG refmap); nested ForgeGradle 6 uses `<gradle-home>-forge-nested` |
| 1.20.4 | `editions/minecraft-1.20.4` | Fabric, Forge, NeoForge | JDK 17 target (Loom 1.11 / Gradle 8.14 needs exact JDK 21 to run Gradle) | 128 | Pure-Java Baritone source build (`nether-pathfinder` excluded); Forge `49.2.13` SRG refmap; NeoForge `20.4.253` (`META-INF/mods.toml` `[2,)`, `[[mixins]]`, no refmap) |
| 1.20.6 | `editions/minecraft-1.20.6` | Fabric, Forge, NeoForge | JDK 21 | 128 | Pure-Java Baritone source build (`nether-pathfinder` excluded); Mojang names on Forge `50.2.17` & NeoForge `20.6.144` (no refmap) |
| 1.21.1 | `editions/minecraft-1.21.1` | Fabric, NeoForge, Forge | JDK 21 | 128 | Pure-Java Baritone source build (`nether-pathfinder` excluded); shared edition harness |
| 1.21.4 | `editions/minecraft-1.21.4` | Fabric, Forge, NeoForge | JDK 21 | 128 | Unmodified pure-Java Baritone `#5117` source build; Mojang names on Forge `54.1.22` & NeoForge `21.4.161` (no refmap) |
| 1.21.8 | `editions/minecraft-1.21.8` | Fabric, NeoForge | JDK 21 | 128 | Pure-Java Baritone source build; shared edition harness |
| 1.21.9 | `editions/minecraft-1.21.9` | Fabric, NeoForge | JDK 21 | 128 | Pure-Java Baritone source build; compiles `21.9.16-beta` with `[21.9.0-beta,)` for Prism `21.9.15-beta` |
| 26.1.2 / 26.2 / 26.3 / 26.4 / 26.4.1 | `editions/minecraft-26.1` | Fabric, NeoForge, Forge | JDK 25 | 129 | Pure-Java Baritone source builds; adds `ui.hover`; `26.3`+ uses SDL3 & `renderpearl` (`WindowCompat`); ModDevGradle >=2.0.148 |

## Contract Differences (Root vs Editions)
- Always query `GET /v1/actions?index=true` on the running client before planning.
- Editions add `wait.chunks` (`LevelRenderer.hasRenderedAllSections()`) — run it after teleports or large block edits before screenshots (root uses `wait.stable_frames`).
- All 10 editions embed pure-Java LGPL Baritone (`baritone.goto`, `baritone.stop`, `baritone.policy`, `baritone.status`, `world.checkpoint.return`, `world.harvest.tree`) and `/cma baritone`. Per-target runtime provenance (`kind`, `repo`, `commit`, `patches`, SHA-256) is pinned in `third_party/baritone/runtimes.json` and exposed by `baritone.status` (`world.harvest.tree` uses `focusRequirement: "none"` on editions vs `"focused"` on root).
- All 10 editions include native benchmarks (`benchmark.status`, `benchmark.configure`, `benchmark.preflight`, `benchmark.run`, `benchmark.abort`) with concurrent `status`/`abort` bypass and Vulkan-safe GPU timing (all 5 `benchmark.*` actions use `focusRequirement: "none"` on editions vs `"focused"` on root).
- Editions omit root-only mod integrations (`jei.*`, `shader.*`, `dh.*`, `profile.*`, `defense.*`, `replay.*`, `actor.*`, `clipboard.*`, `vault.*`, `world.inspect.box`) and return **HTTP 503** on `/v1/control`.
- Editions share the full `PlayerSafety` / `IncidentTracker` / `teleport.safe` / `MoveProgress` / `suppressMouseGrab` contract.
- `inventory.inspect` takes no args on editions (rejects `compact=true` with HTTP 400). `screen.create_world` drives `CreateWorldScreen` on 1.19.2+ (`confirmExperimental=true`, `gameMode` accepts `survival`/`creative`/`hardcore` on `1.19.2`–`1.21.9`, and `survival`/`creative`/`adventure`/`spectator` on `26.1+`).

## Building, Output Layout & Parity (`cma targets`)
- `cma targets list`: prints JSON matrix of every edition/version/loader, Java major, Git-stamped `modVersion` (`<ver>.<commitCount>.<shortSha>`), `jarPath`, and `jarExists` without invoking Gradle.
- `cma targets baritone <list|ensure|build|verify>`: manages the external Baritone runtime cache (`CMA_BARITONE_CACHE`, `<shadow>/artifacts/baritone-cache`, or `~/.cache/cma/baritone`) using pure stdlib Python.
- `cma targets build`: ensures pinned Baritone runtimes before Gradle, runs `--no-daemon` builds with `<shadow>/temp/gradle-home-editions`, verifies every built JAR's nested Baritone runtime, and copies outputs into git-ignored `build/editions/<mc>/`.
- `cma targets parity`: compares root vs edition action schemas and classifies commit ranges (`automatic` via `sharedProtocolSources` / `sharedEditionSources`, `port-candidate`, `forge-only`, `review`).
- Release publishing: `Publish-CmaEditionJars.ps1` verifies nested Baritone on every complete JAR before copying into `libs/editions/<mc>/<loader>/` and updating only the `mod` block in `updates/manifest.json`. Fabric instances require Fabric API.""",
    ),
    "replay": GuideCard(
        topic="replay",
        title="ReplayMod Playback, Cast/Skins & Scripted Actors",
        summary="Phase 1 replay.*, Phase 2 camera/skins/cast & singleplayer/LAN actor.*, and planned phases 3-11.",
        body="""# ReplayMod & Scripted Actor Automation (Forge 1.18.2 Root)

## Availability, Safety & Tick Mechanics
- Optional integration (`ReplayModAdapter`, fixed allowlist reflection, zero compile dependency). `replay.status` always succeeds (`available=false` gives exact `reason`).
- Replays are selected by exact name from `replay.list` (without `.mcpr`), never by filesystem path (path separators/`..`/leading `.` refused).
- Replay connections drop all outbound packets, so CMA treats replay logins as local for the multiplayer gate.
- Stalled-tick dispatch: pausing a replay stops Minecraft client ticks; after 250 ms without ticks, CMA dispatches its queue from the render loop at most every 50 ms (`stalledTickDispatch=true`) so screenshots/reset/quit still work.
- Backward jumps/exits unload the world and run nested ticks: CMA ignores logout resets while a replay is active and makes `ControlService.clientTick` non-reentrant.
- Replay overlay mouse input needs the cursor visible first: run `key.tap key.chat` before `ui.click` / `ui.gesture`.

## Phase 1: Core Playback (Implemented)
- `replay.status`, `replay.list` (`filter`, `offset`, `limit` 1..256), `replay.open` (`name`, `ignoreModCompat`, `timeoutSeconds`), `replay.play`, `replay.pause`, `replay.speed` (37 slider steps: 0.1..0.9 by 0.1, 1.0..7.75 by 0.25), `replay.jump` (`timeMs`, `retainCamera=true`, `timeoutSeconds`), `replay.exit`.
- Open, jump, and exit run on Minecraft's task queue; pass a client tick timeout above the default 1200 ticks when waiting on them.

## Phase 2: Camera, Skins, Cast & Scripted Actors (Implemented)
- Live replay camera: `replay.camera.get`, `replay.camera.set` (`x`/`y`/`z`, optional `yaw`/`pitch`/`roll`).
- Skin library & cast (requires ReplayMod build exposing `SkinLibrary`/`ReplayCast`): `replay.skins.list` (`<name>.png` wide or `<name>.slim.png` slim, 64x64 or 64x32), `replay.cast.get`/`set`/`remove` (`cast.json` inside replay; skins/tags apply immediately, renames apply after a backward `replay.jump` or reopen).
- Scripted actors (`actor.*`): real `ServerPlayer`s on an integrated server (singleplayer or locally hosted LAN; fails on dedicated servers) using a packet-dropping `EmbeddedChannel` with `fml:netversion` and loopback address.
- Actor limits: max 64 actors, vanilla names (3-16 chars `[A-Za-z0-9_]`), deterministic offline UUIDs. Vanilla `playerdata`/stats/advancements are NOT saved, but mods like Vault Hunters save per-player data — always film on a disposable world copy.
- Actor actions: `actor.spawn`, `actor.list` (read-only), `actor.remove` (`name` or `all=true`), `actor.move` (`path`, `gait` walk/sprint/sneak, `wait`, ends `stuck` after 100 stalled ticks), `actor.stop`, `actor.look` (holds gaze & strafes), `actor.equip`, `actor.swing`, `actor.use`, `actor.attack`, `actor.pose` (sneak/ride/dismount), `actor.chat`. Choreograph with JSON scenarios.

## Planned Roadmap (Not Yet Implemented)
- Phase 3: `replay.camera.spectate`, `replay.entities`, `replay.overlay`, `replay.quickmode`.
- Phase 4: camera paths (`replay.path.*`), per-keyframe FOV/roll, easing, constant-speed reparametrisation, sky/weather tracks.
- Phase 5+: video rendering (`replay.render.*`, `ui.capture` transparent menu inserts, ffmpeg frame QC), external edit pipeline (Phase 6-7), markers (Phase 8), recording control (Phase 9), replay editor (Phase 10), settings/extras (Phase 11).""",
    ),
    "vault": GuideCard(
        topic="vault",
        title="Vault Hunters Integration (`vault.*`)",
        summary="SP+MP reads vs SP-only write aids, modifier double-apply bug, portal pacing, lodestone gate, claim_summaries.",
        body="""# Vault Hunters Testing (`vault.*`, Forge 1.18.2 Root Only)

## Availability & Scope Split
- **Scope exclusion (always-on):** do NOT trigger CMA merely because a Minecraft or Vault Hunters instance contains CMA; exclude unrelated mod coding, mixin merging, assets, particles, models, and offline JAR/source inspection unless live client work is actually needed.
- Optional allowlisted adapter (`VaultAdapter`, no compile dependency, no generic reflection). Start with `vault.status` to inspect `available`, `capabilities`, and `missingCapabilities`.
- **Client-synced reads (work in SP + MP):** `vault.status`, `vault.state` (`integrated=true` adds server-resolved `roomTemplateId` in SP), `vault.cake` (`state`: `ready`/`generating`/`complete`/`none`, detects `the_vault:cake` + chocolate/strawberry/golden variants), `vault.room.scan` (`regionX`/`regionZ`, `radiusRegions` 0..2, `limit` 1..512, `kinds`: chests, spawners, doors, pylons, monoliths, cakes, crates, coins), `vault.modifiers.available` (`filter`, `offset`, `limit`).
- **Singleplayer-only read:** `vault.template_cache` (`limit` 1..256).
- **Singleplayer-only write aids** (bridge mutations, require integrated server; fail clearly on dedicated servers): `vault.time.add` (`seconds` != 0), `vault.time.set`, `vault.time.hold` (`enabled` — reasserts `PAUSED` every server tick; HUD may still flicker beyond 15 blocks from start), `vault.modifier.add`/`remove`, `vault.objective.complete`, `vault.exit` (`complete=true|false`, skips reward crate), `vault.teleport` (`target`: `cake`/`start`/`pos`/`region` — check headroom/floor first).

## Regions, Scanning & Objective Rules
- Grid regions are `47x47` (`GridGenerator.CELL_X/Z`) using floor division (`x=-1` -> region `-1`; start room is `(0, 0)`).
- `vault.room.scan` reads loaded chunks only (`unloadedChunks` counts unloaded ones) and skips non-matching sections by palette; `ispawner` fires once within `playerRadius` then removes itself, so listed spawners have not fired yet.
- `vault.cake` reports `generating` with `pendingRegion` on multi-tick cake builds (seed is server-only, so never predict next room client-side; wait for `generating`/`ready`).
- `vault.objective.complete` supports: cake/brazier/obelisk (`COUNT=TARGET`), infinite cake (`TARGET=COUNT` + crake pedestal), lodestone/crake/grid gateway (`COMPLETED_PLAYERS`), boss/herald (`BOSS_DEAD`), scavenger/elixir (`CURRENT=TOTAL`), scavenger bingo, and single-board non-PvP bingo (unsupported variants fail with `unsupported objective <type>`).

## Critical Vault Hunters Pitfalls
- **Modifier double-apply bug:** ALWAYS use `vault.modifier.add` in singleplayer instead of `/the_vault` modifier chat commands — VH's `/the_vault` command applies modifiers twice. `vault.modifier.remove` matches expanded entry IDs (check `addedEntryIds`).
- **Run summary blocker:** Vault Hunters queues one `VaultEndScreen` per finished run (ignores Escape) and silently blocks subsequent `vault.portal.enter` calls. ALWAYS run `vault.claim_summaries` before entering a new vault (handles framework buttons, vanilla widgets, and immediate-mode canvas summaries).
- **Entering vaults (`vault.portal.enter`):** works in SP and MP (MP needs OP level 2 to run `/fill`, `/tp`, `/give`, or pass `build=false` while standing in an existing frame opening). Remote commands are paced **100 ms** apart so Velocity's `command-rate-limit` does not drop `/fill` steps.
- **Elixir nested lodestone gate (`gap 5a621ce2`):** `vault.objective.complete` satisfies only the top-level objective gate. In elixir vaults where the reward crate sits behind a nested `the_vault:lodestone` child with empty `completedPlayers`, `setblock` a `the_vault:lodestone` beside the player and `world.use.block` it to trigger completion/crate award.
- **Bingo & scavenger caveats:** `vault.objective.complete` settles bingo squares/lines and scavenger tiles while bypassing objective side effects & line rewards; the client bingo HUD can keep showing unsettled squares because forced settle does not resend the board.
- **Synced state & champion death events:** `vault.state` modifiers can lag or miss groups — verify mob modifiers on fresh entity attributes. `/kill` on promoted `vault_champion` mobs can skip `LivingDeathEvent` (VH3 3.21.6 observation) — use real `world.attack.entity` hits when testing death listeners.""",
    ),
    "claude": GuideCard(
        topic="claude",
        title="Claude Code Adapter Rules & Traps",
        summary="CLAUDE_CODE_SESSION_ID, Bash <<'EOF' quoting, File::Delete guard, event mapping, OpenCommands==0, UPSTREAM.json.",
        body="""# Claude Code Adapter Rules & Operational Traps

## Branch, Context Isolation & Upstream Sync
- Unified `main` branch for all agents (retired `claude` branch). Use short-lived task branches/worktrees for concurrent edits; never push or force-reset without user approval.
- Automatic context isolation via `CLAUDE_CODE_SESSION_ID` (or unique `CMA_SESSION_CONTEXT` on every command). Never log into another conversation's session or reuse another agent's context.
- Preflight: compare `.claude/skills/cma-work/UPSTREAM.json` `skillSha256` against `updates/manifest.json` `skill.sha256` and port shared contracts before other work.
- Managed user copy lives at `%USERPROFILE%\\.claude\\skills\\cma-work` (override `CMA_CLAUDE_SKILLS_ROOT`). Never edit the installed copy directly — edit `.claude/skills/cma-work` in the repo and sync via `cma package install-skill`.

## Shell Quoting & Command-Guard Rules
- **Bash single-quote trap:** in Git Bash, `'...Mod''s...'` is NOT an escaped apostrophe — Bash concatenates it into `Mods` and silently targets the wrong path! Pass apostrophe-bearing commands via a single-quoted heredoc (`cma session run --command "$(cat <<'EOF' ... EOF)"` or `scripts/agent/cma run <<'EOF'`) or native PowerShell `@' ... '@`.
- **Command-guard deletion rule:** Claude Code's command guard can reject PowerShell text containing the standard file-deletion cmdlet name when the workspace path contains spaces or an apostrophe (even inside strings/reports). Delete ONLY session-created files after hash verification via `[System.IO.File]::Delete(<path>)`, and avoid that cmdlet name in report text.

## Evidence Events & Preventing Half-Closed Sessions
- Map non-command tool usage to `cma session event`:
  - Decision-informing Read/Grep/Glob -> `--type source`
  - Every repo Edit/Write -> `--type change` (file + purpose)
  - Test runs -> `--type test`; design decisions -> `--type decision`; final summary -> `--type handoff`
  - Material evidence files -> `cma session artifact --path <file> --description <text>`
- **Prevent half-closed sessions:** tool timeouts (2 min default, 10 min max), interrupts, or `TaskStop` kill a command wrapper before `command.end` is written. Run long commands (soaks, launches, `ready`, builds) with `run_in_background` and wait for completion instead of killing them.
- Verify `openCommands == 0` (`cma session status`) before `cma session finish`. Finish immediately when CMA work ends; if startup warns of a stale session, report to the owner and never close it without approval.

## Test Runner & MCP Boundary
- Run PowerShell test suites non-interactively: `pwsh -NoProfile -NonInteractive -File scripts/tests/Test-*.ps1` (so missing mandatory params fail instead of hanging). Skip `Test-MinecraftControlLive.ps1` and `Test-MinecraftControlMcp.ps1` on Linux.
- `Test-CmaPackage.ps1` / `Test-CmaSkillPackage.ps1` fail until `claudeSkill` in `updates/manifest.json` is rebound after editing `.claude/skills/cma-work`.
- Companion tools appear as `mcp__minecraft-control__minecraft_*` ONLY if the user explicitly ran `claude mcp add ...`; never register MCP servers on your own.""",
    ),
    "architecture": GuideCard(
        topic="architecture",
        title="CMA Architecture, HTTPv1 Protocol, Config & Release Checklist",
        summary="Package map, client-thread queue, HTTPv1 bounds, Observation v4, cma-client.toml, shadow layout, release flow.",
        body="""# CMA Architecture, Protocol Limits, Config & Release Checklist

## Java Package Map (Forge 1.18.2 Root)
- `api`: action/result/request contracts and `ControlGateway`.
- `control`: serialized single-action queue (`ControlService`), input ownership, frame/Spark monitors, audit writer.
- `client`: `/cma` Brigadier commands & emergency reset keybind.
- `observation` / `inventory` / `world`: framebuffer captures, stale-safe semantic clicks, synchronized menu/slot inspection, checkpoints, aim/raycast/scans (`world.inspect.box`).
- `baritone` / `diagnostic` / `vault` / `replay` / `actor`: embedded pure-Java Baritone across root and all 10 editions (`third_party/baritone/runtimes.json`, nested JAR verified in every complete CMA JAR), telemetry/bundles/Oculus/DH, allowlisted Vault Hunters & ReplayMod adapters, integrated-server `ActorPlayer`s.
- `scenario` / `transport`: strict JSON scenarios (`config/cma/scenarios/`, max 1 MiB / 512 steps) and loopback HTTPv1 bridge.

## Threading & HTTP Protocol v1 Limits
- Single-queue serialization: `ControlService` runs ONE active action at a time on the Minecraft client tick. Network threads stay inside `ControlGateway`; hashing, JPEG encoding, and bundle I/O run on bounded worker pools.
- HTTPv1 loopback (`127.0.0.1`): max body `65536` bytes (`maxRequestBytes`), rate limit `240` POSTs/min (authenticated GET status/result polling is exempt; honor HTTP 429 retry delay), max queue depth `128`, event cursor ring `2048` (`truncated=true` signals wrap), max artifact download `64 MiB`.
- Wire strictness: standard CRLF HTTP/1.1 headers with explicit `Content-Length`; NO `Transfer-Encoding: chunked` and NO `Expect: 100-continue`. Idempotency keys are process-local UUIDs.

## Observation Schema v4 & `cma-client.toml`
- `observations/latest.json` is the commit marker written AFTER `observations/latest.jpg`. Readers MUST read JSON -> read JPEG -> verify `image.sha256` -> retry on mismatch (or use `GET /v1/observations/latest` + `/image`).
- Schema v4 fields: `frameId`, timestamp/reason, image metadata + SHA-256, raw/GUI viewport, screen class/fingerprint, mouse, player + `PlayerSafety`, crosshair, synchronized inventory + SNBT, visible widgets + stable `elementId`, center-scene hash.
- `config/cma/cma-client.toml` sections: `[control]`, `[spark]`, `[diagnostics]`, `[observations]` (`heartbeatEnabled=false` default), `[baritone]` (destructive flags `false`), `[worldInteraction]`, `[bridge]` (`enabled=false`, `port=47653`, `autoArmOnStart=false`, `allowMultiplayerControl=false`, `suppressMouseGrab=false`).

## External Shadow Layout & Release Checklist
- Shadow workspace (`<shadowWorkspace>` = `CMA_SHADOW_ROOT` / `CMA_CODEX_WORKSPACES_ROOT` > saved `shadowWorkspaceRoot` > `WORKSPACES` > `%LOCALAPPDATA%\\codex-workspaces` or `$XDG_DATA_HOME/codex-workspaces`, appended with `<repo>`): `logs/client-runtime/instances/<gameRootSha256>/` (pointed to by `config/cma/shadow-runtime-root.txt`), `logs/agent-evidence/`, `logs/workflow-gaps/`, `logs/controller-runtime/`, `logs/campaign-runtime/`, `artifacts/agent-archives/`.
- Release checklist: run `gradlew clean build` (Java/mixin/resource changes), select ONLY the single complete non-`-slim` JAR (verifying nested Baritone SHA-256/metadata/zero natives + production refmap + SHA-256 on root and every edition via `cma targets verify`), copy to `libs/`, run `cma targets parity` + `Publish-CmaEditionJars.ps1` + `Test-CmaPackage.ps1`, run `cma session check-private`, prepend `cma session fingerprint`, commit source + artifact together, never push without user approval.""",
    ),
    "plans": GuideCard(
        topic="plans",
        title="Native Bridge Plans & Resumable Orchestration",
        summary="POST /v1/plans, 400 vs 409 semantics, retry.allowMutating, 64 KiB / ~150-step limits, stalls, cleanup.",
        body="""# Native Bridge Plans & Resumable Orchestration

## Native Plans (`cma plan` / `POST /v1/plans`)
- Prefer submitting one complete native plan whenever a multi-step flow can be expressed with existing actions, then monitor with a single blocking `cma plan wait` / `cma plan events` call instead of 1-action-per-turn polling.
- Returned identifier is `plan.planId` (not `plan.id`). Only one native plan owns the controller lease at a time; all normal bridge arming and multiplayer gates apply.
- **HTTP status codes:**
  - `400`: structurally invalid plan, unknown action, invalid argument, or unsafe retry policy — fix the payload instead of retrying unchanged.
  - `409`: another plan owns the controller lease, or a reused `planId` was submitted with different content.
- **Payload & wait bounds:** a plan body MUST stay under `maxRequestBytes` (**64 KiB** default), so split large bulk command builds into batches of ~150 compact steps (`cma plan commands --file <cmds.txt>`). `cma plan events` / `wait` clamps `--wait-ms` to `maxEventWaitMillis` (**25,000 ms** default). Bridge rate limit is `requestsPerMinute` (240 POSTs/min).

## Retries, Heartbeats, Stalls & Cleanup
- Retries are disabled by default. Read-only retries may be configured normally; **state-changing retries REQUIRE explicit `retry.allowMutating: true`**.
- Supports `when` conditions, local JSON variables, `save` capture, `${name}` argument substitution, live-state verification predicates (player/position/dimension/screen/inventory/crosshair/variables), and guaranteed `cleanup` (runs on success, failure, cancellation, or timeout).
- Lifecycle events (`<external-runtime>/plans/<plan-uuid>/events.jsonl` + `summary.json`): `plan.accepted`, `plan.started`, `step.attempt`, `step.started`, `step.heartbeat`, `step.progress`, `step.retrying`, `step.succeeded`, `step.failed`, `step.stalled`, cleanup records, and one terminal `plan.*` event.
- A heartbeat proves tick liveness; progress requires a semantic fingerprint change. Stalls cancel the active action, release CMA-owned input, stop Baritone, apply only bounded retries, and terminate as `NEEDS_ATTENTION` (never looping silently). Inspect broadly only after `NEEDS_ATTENTION`, terminal failure, or silence beyond step deadline + one heartbeat interval.

## External Resumable Orchestrator (`scripts/cma-plan.ps1`)
- Persists immutable plans, SHA-256, cursors, and checkpoints under `orchestrator-runtime/runs/<run-id>/` (`validate|start|status|pause|continue|cancel|resume|resolve`).
- Uncertain mutating requests stop at `WAITING_OPERATOR` unless `resumePolicy: "resubmit"` is set; operator resolutions are `resubmit`, `succeeded`, or `failed`.""",
    ),
    "mcp": GuideCard(
        topic="mcp",
        title="Tier-1 CMA MCP Stdio Server (`cma mcp`)",
        summary="Zero-dependency Python 3.10+ MCP stdio server (cma_* tools, native ImageContent, gated --allow-lifecycle, cma mcp config).",
        body="""# Tier-1 CMA MCP Stdio Server (`cma mcp`)

## Transport, Registration & Tier Boundary
- Pure stdlib Python 3.10+ MCP JSON-RPC 2.0 server over **stdio** (`2025-03-26` and `2024-11-05`), speaking CMA `loopback-http-v1` directly to all 10 editions with zero Java JAR rebuilds and zero open network ports.
- **Explicit registration boundary:** `install-cli.ps1` and `cma self-install` NEVER auto-edit Claude Code, Codex, Antigravity, or Cursor configs. Run read-only `cma mcp config [--client claude|codex|json] [--allow-lifecycle] [--default-instance <id>]` to print copy-paste registration snippets pinned to `cma_cli/_shim_entry.py`.
- Strictly **Tier 1 (normal CMA)** with `cma_*` tool names (zero collision with Tier-2 Windows companion `minecraft-control` / `minecraft_*`). For multi-case test suites, still prefer `mc-check` specs over 1-action-per-turn driving.

## Tool Surface (22 Default + 3 Gated Lifecycle)
- **Instances & health:** `cma_instances`, `cma_set_default_instance`, `cma_status` (redacted; never exposes tokens).
- **Actions & events:** `cma_actions_list`, `cma_action_schema` (live `/v1/actions` authoritative; explicit `offline=true` for golden `protocol/*.json`), `cma_call` (reserves `client.quit` for `cma_instance_quit`), `cma_events`.
- **Observations, artifacts & bounded export:** `cma_observe` (reads latest observation + frame-matched SHA-256-verified JPEG `ImageContent` under `--max-image-bytes`; when `capture=true`, triggers `observe.capture`, which writes `latest.jpg`, `latest.json`, and capture history), read-only `cma_artifact_read` (`verified=true` only when checked against `expected_sha256` or a bridge digest header), `cma_artifacts_list`, and non-read-only `cma_export` (streams inside `<shadow>/mcp-exports` or `--export-root`, create-new default `overwrite=false`).
- **Native plans:** `cma_plan_run` (blocks `client.quit` across `steps` and `cleanup`), `cma_plan_commands` (inline command list in `<60 KiB` chunks), `cma_plan_status`, `cma_plan_cancel`.
- **Auth, leases & reset:** `cma_auth_arm` (`arm|disarm`), `cma_lease` (`status|claim|renew|release` via strict private `lease-<16hex>` handles only), `cma_reset` (requires `confirm=true`).
- **Guides & active evidence session:** `cma_guide`, `cma_session_status`, `cma_session_event`, `cma_session_gap` (requires an existing active session; never bypasses `cma session start|finish`).
- **Gated Prism lifecycle (`--allow-lifecycle` ONLY):** `cma_instance_launch`, `cma_instance_ready`, and `cma_instance_quit` are hidden and refused unless `cma mcp --allow-lifecycle` is explicitly enabled, and each requires `confirm=true`. TOML editing (`auth config`) and JAR installation stay on the CLI.

## Resources, Prompts & Security Invariants
- Read-only `cma://` resources: `cma://instances`, `cma://instances/{id}/{status,actions,observation/latest}`, `cma://guides[/{topic}]`, `cma://protocol/editions[/{edition}]`.
- Prompts: `cma_preflight`, `cma_inspect_scene`, `cma_plan_batch`.
- Reuses `BridgeClient` (strict `127.0.0.1`, no redirects/proxies), `redact.py` across every text/error/resource output, private lease handles, `allowMultiplayerControl=false`, and optional `expected_pid`/`expected_start_time` guards.""",
    ),
}

TOPIC_ORDER = (
    "commands",
    "mcp",
    "plans",
    "testing",
    "benchmarks",
    "gui-epochs",
    "pitfalls",
    "updates",
    "companion",
    "safety",
    "editions",
    "replay",
    "vault",
    "claude",
    "architecture",
)


def list_guides() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []
    for name in TOPIC_ORDER:
        card = GUIDES[name]
        rows.append(
            {
                "topic": card.topic,
                "title": card.title,
                "summary": card.summary,
                "lines": len(card.body.splitlines()),
            }
        )
    return rows


def get_guide(topic: str) -> dict[str, Any]:
    key = topic.strip().lower()
    if key not in GUIDES:
        available = ", ".join(TOPIC_ORDER)
        raise UsageError(f"Unknown guide topic '{topic}'. Available topics: {available}")
    card = GUIDES[key]
    return {
        "topic": card.topic,
        "title": card.title,
        "summary": card.summary,
        "lines": len(card.body.splitlines()),
        "content": card.body,
    }


def search_guides(query: str) -> dict[str, Any]:
    terms = [t.lower() for t in query.split() if t.strip()]
    if not terms:
        raise UsageError("Specify a non-empty search keyword: `cma guide search <keyword>`.")
    matches: list[dict[str, Any]] = []
    for name in TOPIC_ORDER:
        card = GUIDES[name]
        haystack = f"{card.topic}\n{card.title}\n{card.summary}\n{card.body}".lower()
        if not all(term in haystack for term in terms):
            continue
        hit_lines: list[dict[str, Any]] = []
        for idx, line in enumerate(card.body.splitlines(), start=1):
            low = line.lower()
            if any(term in low for term in terms):
                hit_lines.append({"line": idx, "text": line.strip()})
        matches.append(
            {
                "topic": card.topic,
                "title": card.title,
                "summary": card.summary,
                "hits": hit_lines[:8],
            }
        )
    return {"query": query.strip(), "matchCount": len(matches), "matches": matches}


def _as_json(args: argparse.Namespace) -> bool:
    return bool(getattr(args, "json", False) or getattr(args, "global_json", False))


def _cmd_guide(args: argparse.Namespace) -> int:
    as_json = _as_json(args)
    target = (args.topic or "list").strip()
    extra = list(args.extra or [])

    if target.lower() == "list" and not extra:
        rows = list_guides()
        lines = ["CMA Built-in Topic Guides (`cma guide <topic>` or `cma guide search <kw>`):", ""]
        for row in rows:
            lines.append(f"  {row['topic']:<14} {row['summary']} ({row['lines']} lines)")
        return emit_success("guide list", {"topics": rows}, as_json=as_json, text="\n".join(lines))

    if target.lower() == "search":
        query = " ".join(extra).strip()
        if not query:
            raise UsageError("Usage: `cma guide search <keyword...>`")
        res = search_guides(query)
        if not res["matches"]:
            text = f"No guide topics matched '{query}'. Run `cma guide list` to see all {len(TOPIC_ORDER)} topics."
        else:
            lines = [f"Guide matches for '{query}' ({res['matchCount']} topic(s)):", ""]
            for m in res["matches"]:
                lines.append(f"[{m['topic']}] {m['title']}")
                for hit in m["hits"][:4]:
                    lines.append(f"  L{hit['line']}: {hit['text']}")
            text = "\n".join(lines)
        return emit_success("guide search", res, as_json=as_json, text=text)

    if extra:
        raise UsageError(f"Unexpected extra arguments for `cma guide {target}`: {' '.join(extra)}")

    card = get_guide(target)
    return emit_success(f"guide {card['topic']}", card, as_json=as_json, text=card["content"])


def register_guides(subparsers: argparse._SubParsersAction[argparse.ArgumentParser]) -> None:
    """Register `cma guide [list | <topic> | search <kw>] [--json]`."""
    p = subparsers.add_parser(
        "guide",
        help="Read built-in concise CMA topic cards (`list`, `<topic>`, or `search <kw>`).",
        description=(
            "Display concise 20-45 line CMA reference cards.\n"
            "Topics: " + ", ".join(TOPIC_ORDER)
        ),
    )
    p.add_argument(
        "topic",
        nargs="?",
        default="list",
        help="Topic name, `list` (default), or `search`.",
    )
    p.add_argument(
        "extra",
        nargs="*",
        help="Search keyword(s) when using `cma guide search <kw>`.",
    )
    p.add_argument("--json", action="store_true", default=argparse.SUPPRESS, help="Emit structured JSON envelope.")
    p.set_defaults(handler=_cmd_guide, command_label="guide")
