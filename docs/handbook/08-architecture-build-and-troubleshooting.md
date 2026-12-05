# Chapter 8: Architecture, Build, and Troubleshooting

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [07 Diagnostics, Config & Files](07-diagnostics-config-and-files.md) · Next: [09 Agent Evidence & Governance](09-agent-evidence-and-governance.md)

## 12. Architecture for maintainers

### 12.1 Package map

| Package | Responsibility |
| --- | --- |
| `api` | Action/result/request contracts and gateway interface. |
| `control` | Serialized queue, execution context, input ownership, frame/Spark monitoring, audit. |
| `client` | `/cma` Brigadier command registration and key binding. |
| `observation` | Frame capture, semantic screen/widget inspection, stale-safe clicks. |
| `inventory` | Synchronized menu/slot inspection, fingerprints, and guarded protocol-backed clicks. |
| `world` | Checkpoints, movement, aim, scans, verified interaction. |
| `baritone` | Embedded engine adapter and policy-bound actions. |
| `diagnostic` | Telemetry, bundles, input tracing, Oculus/DH reflection adapters. |
| `vault` | Optional Vault Hunters adapter (fixed allowlisted reflection), client-synced vault reads and singleplayer test operations; see `docs/VAULT.md`. |
| `replay` | Optional ReplayMod adapter (fixed allowlisted reflection), replay listing and playback control, stalled-tick dispatch during paused replays, cast and skin library; see `docs/REPLAYMOD.md`. |
| `actor` | Scripted actor players (`ServerPlayer`s with a packet-dropping embedded connection) on the integrated server, their movement and gaze controller, and the server-thread operations behind `actor.*`; see `docs/REPLAYMOD.md`. |
| `scenario` | Strict JSON model, action catalog, validation, execution, restore. |
| `transport` | Authenticated loopback HTTP, token lifecycle, schemas, events, approved transfers, protocol bounds, and timeout wrapper. |

### 12.2 Extension rules

When adding an action:

1. Implement a typed `ControlAction`; do not perform client mutation from a random
   worker thread.
2. Use client ticks for multi-tick lifecycle and honor cancellation.
3. Release any owned input in success, failure, timeout, cancellation, logout, and
   reset paths.
4. Return structured result data useful to a non-visual caller.
5. Add a local command only if it is useful for human testing.
6. Add a scenario action only if it can be validated without arbitrary code.
7. Add tests for argument validation and lifecycle-sensitive logic.
8. Add the action and exact arguments to this handbook.
9. Rebuild, update `libs/`, and commit source plus artifact together when approved.

### 12.3 Threading rules

- Minecraft and OpenGL state is accessed on the proper client/render thread.
- Long file hashing, JPEG encoding, diagnostics bundle writing, and lifecycle file
  writes use bounded worker executors.
- No unbounded thread creation.
- No per-frame disk writes or expensive GL state sweeps.
- Scenario execution remains serialized through the control service.

### 12.4 Optional render integrations

Oculus and DH are optional and are intentionally not mandatory Gradle/runtime mod
dependencies. `RenderStackAdapter` discovers supported APIs reflectively and
returns an explicit unavailable/incompatible result instead of crashing CMA when
the mod is absent. Reflection must remain narrowly allowlisted and version-aware.

## 13. Build, test, and release procedure

### 13.1 Before editing

```powershell
git status --short --branch
git log -1 --oneline
```

Do not discard unrelated user changes. Work with them or leave them untouched.

### 13.2 Verification

Use proportional verification. Documentation, skill, and package-script-only changes
run their focused validators. Any Java, resource, mixin, dependency, build-logic, or
runtime-contract change runs the full build:

```powershell
.\gradlew.bat clean build
```

On Linux: `./gradlew clean build`.

Inspect artifacts (excluding the `-slim` jar):

```powershell
Get-ChildItem build\libs
$completeJar = @(Get-ChildItem build\libs\CodexMinecraftAugment-forge-1.18.2-0.18.3-dev*.jar | Where-Object { $_.Name -notlike '*-slim.jar' })
if ($completeJar.Count -ne 1) { throw "Expected exactly one complete JAR in build\libs, found $($completeJar.Count)." }
Get-FileHash -LiteralPath $completeJar[0].FullName -Algorithm SHA256
```

The build verifies the pinned embedded Baritone artifact and rejects a complete
archive that lacks CMA's production screen-modifier refmap. Unit tests validate
scenario parsing/catalog behavior, handbook coverage, authentication and safety
gates, action-schema completeness, event cursor behavior, observation correlation,
approved artifact boundaries, size limits, and binary HTTP transfer.

### 13.3 Preserve the canonical JAR

After the build passes and the user wants an installable checkpoint, select the single
complete (non-`-slim`) JAR explicitly before copying and hashing:

```powershell
$completeJar = @(Get-ChildItem build\libs\CodexMinecraftAugment-forge-1.18.2-0.18.3-dev*.jar | Where-Object { $_.Name -notlike '*-slim.jar' })
if ($completeJar.Count -ne 1) { throw "Expected exactly one complete JAR in build\libs, found $($completeJar.Count)." }
Copy-Item -LiteralPath $completeJar[0].FullName -Destination libs\CodexMinecraftAugment-0.18.3-dev.jar -Force
Get-FileHash -LiteralPath $completeJar[0].FullName, 'libs\CodexMinecraftAugment-0.18.3-dev.jar' -Algorithm SHA256
```

Hashes must match. Use safe native PowerShell file operations and never replace a
JAR in a running client — stop the client first (`scripts/cma-instance.ps1 quit`) and
verify its process has exited before modifying `mods/`.

### 13.4 Commit checkpoint

Commit source, documentation, tests, and canonical artifact with a message that
describes actual behavior. Confirm a clean tree afterward. Do not push unless the
user asks.

### 13.5 In-game acceptance

Automated Java tests cannot prove Forge startup, mixin compatibility, GPU behavior,
shader output, or third-party mod integration. A release candidate still needs:

- Client launch through the real Prism configuration.
- Single-player world load.
- `/cma status`, observation, and diagnostics smoke tests.
- Key release/reset test.
- Baritone navigation in a disposable area.
- Oculus/DH actions with the intended custom stack when applicable.
- Repeated shader/DH toggles, resize, and dimension transitions for render changes.

Document which checks were not run.

## 14. Troubleshooting guide

### Action stays queued

Run `/cma status`. Another multi-tick request may own the queue. Retrieve or cancel
the active UUID. Use `/cma reset` if ownership is unclear.

### Player keeps moving

Run `/cma key releaseAll`, then `/cma reset`. If movement continues, it may be
Baritone or another mod; run `/cma baritone stop` and inspect key tracing.

### Baritone is unavailable or startup fails

Confirm the complete CMA JAR is installed, not `-slim`. Remove a separate Baritone
JAR. Check `latest.log` for duplicate mod ID `baritoe` or JarJar failures.

### Semantic click is rejected as stale

This is expected safety behavior. Capture a fresh observation, use the new frame ID
and element ID, then click.

### Observation JSON and JPEG do not match

Retry the hash-correlated read procedure. The writer may have committed a newer
pair between reads. Persistent mismatch is a bug and warrants a diagnostic bundle.

### Shader or DH command reports unavailable

Confirm the relevant mod is loaded and supported. Capture `/cma diagnostics render`
and inspect `latest.log`. Do not convert optional integration failure into a hard CMA
startup crash.

### DH rebuild command does nothing

`dh.rebuild` depends on a custom DH `/dhrefresh` command. A public DH build may
not support it. Check chat/action result and DH version.

### Spark returns no URL

Confirm Spark is installed client-side, `sparkc` works manually, commands in
`cma-client.toml` match the installed Spark syntax, and the report timeout is long
enough. Inspect recent log lines in a diagnostic bundle.

### Diagnostic bundle is slow

Mod JAR hashing, thread capture, and selected file copies can take time. Bundle I/O
runs asynchronously, but storage and antivirus can still contribute load. Do not
spam concurrent bundle requests.

### Screen appears frozen while UI elements move

Immediately add a marker if possible, capture an observation, request render state,
and write a bundle. Test shader and DH toggles separately only if doing so will not
destroy the reproduction. The moving UI indicates the game loop may still run while
a world framebuffer or composite target is stale.

## QA recovery and shutdown

- `state.full`, `screen.inspect` and `observe.status` return a freshly computed
  `screenEpoch` (upstream batch 1), so GUI mutations need no separate `status` read.
- `ui.replace_text` accepts optional `x` and `y` (GUI-scaled, both or neither). The
  visible EditBox under that point is focused before replacement; without them the
  already focused EditBox is still required.
- `screen.respawn` presses the death screen's Respawn button (Spectate in hardcore)
  once it activates after Minecraft's 20-tick delay, then waits until the player is
  alive and no death screen is open (a living player is a success, see [Player safety and incidents](01-overview-and-safety.md#player-safety-and-incidents)). `state.full`
  recommends it while a `DeathScreen` is open.
- `screen.enter_world` and `screen.join_server` start from a `DisconnectedScreen`
  or Forge `ModMismatchDisconnectedScreen` by returning to the title screen first. `screen.join_server` also opens the server
  list from the title screen through the normal Multiplayer button and fails if the
  first-run multiplayer warning appears instead. `screen.servers` stays read-only.
- `screen.connect address=<host[:port]>` opens a direct connection from the title,
  server list or disconnected screen without a saved entry, for clients launched
  with `--server`. It accepts only `localhost` and loopback or private-network IP
  literals (10/8, 172.16/12, 192.168/16, 127/8, `::1`); public addresses and host
  names are rejected at admission, so it cannot reach production servers.
- `scripts/cma-instance.ps1 stop` sends `client.quit` and waits for process exit.
  When `latest.log` shows `Stopping!` (and `All dimensions are saved` after an
  integrated server stopped) but the process stays alive in native exit handlers,
  it reports a stall. Only with `-ForceAfterShutdownSeconds <n>` does it kill the
  exact instance process, and only `n` seconds after that shutdown evidence. A rerun
  against a client whose current log already shows that shutdown skips `client.quit`.

## 15. Known limitations

- Protocol 1 uses reconnectable long polling rather than WebSocket full duplex.
- Idempotency records are process-local and do not survive restart or token rotation.
- The bridge supports IPv4 loopback only, with no LAN binding or browser CORS.
- Runtime arming is intentionally local-command only.
- Plan pause takes effect between actions and cannot suspend an active Minecraft action.
- A mutating action interrupted across client/controller state loss may require an
  explicit operator resolution before resume.
- Event history is bounded; consumers must detect `truncated=true`.
- Artifact IDs are process-local and require an authenticated category listing.
- Approved diagnostic bundle files download individually rather than as generated ZIPs.
- No live video stream exists.
- Visual understanding outside semantic UI/world records requires image analysis.
- Server authority can reject or correct commands and local movement. CMA detects
  bounded red/known command rejection feedback, but custom delayed server/plugin
  responses outside the requested window still require a later `state.chat` read.
- Block scans see loaded chunks only.
- Entity scans see loaded entities only.
- Checkpoints are not persisted across process restarts.
- State restoration cannot undo arbitrary server/world mutations.
- Optional Oculus/DH integration is sensitive to upstream API/version changes.
- VRO comparison modes require a VRO build that exposes Compare Mode; flight,
  custom-route, and Spark diagnostic modes do not require a separate benchmark mod.
- Spark CPU profiles do not diagnose GPU rendering output.
- The still-image heartbeat may miss very short visual corruption.
- Unit tests do not replace in-game Forge and render-stack tests.
- Fast session startup can select an exact semantic world by name or index. When no
  world selector is supplied, automatic startup intentionally requires exactly one
  world rather than guessing.
- Recipe crafting requires an unlocked recipe and an already open 2x2 or 3x3
  synchronized crafting menu. It does not automatically acquire ingredients.
- Survival defense is a bounded guard, not general combat AI; it does not select
  gear, flee, heal, or infer the meaning of modded ability bindings.
