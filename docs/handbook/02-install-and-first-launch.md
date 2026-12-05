# Chapter 2: Install, Editions, and First Launch

> [Handbook Router](../../CMA_AGENT_HANDBOOK.md) · [Agent Index](../agent/README.md) · [README](../../README.md) · Prev: [01 Overview & Safety](01-overview-and-safety.md) · Next: [03 Local Commands](03-local-commands.md)

## 4. Install and first launch

### 4.1 Build requirements

- Windows PowerShell or another shell capable of running the Gradle wrapper.
  Repository scripts on Linux need PowerShell 7 (`pwsh`) and util-linux `setsid`.
- A Java 17 JDK available to Gradle.
- Network access on the first dependency-resolving build.

The Minecraft instance itself may be launched with a newer compatible JVM during
experimentation, but the supported build target and baseline runtime contract are
Java 17.

### 4.2 Build

From the repository root:

```powershell
.\gradlew.bat clean build
```

On Linux use `./gradlew clean build`. The wrapper and `.githooks/*` must stay
executable (`100755`): PowerShell hands a non-executable `gradlew` to the desktop
opener and reports success without building, so `Get-CmaGradleWrapper` rejects it.

The build produces:

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev.jar
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev-slim.jar
```

(Inside a Git checkout, Gradle stamps the filename with `+<commitCount>.<shortSha>` before `.jar` / `-slim.jar`, matching `build.gradle`.)

Install the first file. The `-slim` file is a development artifact and does not
contain Baritone.

The repository also keeps a canonical complete copy in:

```text
libs/CodexMinecraftAugment-0.18.3-dev.jar
```

After a release-worthy change, copy the newly built complete JAR to `libs/`, verify
its hash against `build/libs/`, and commit source plus artifact together. Do not
leave a custom installed JAR whose source is absent from Git.

### 4.3 Install in Prism Launcher

For an agent-managed installation, first configure the local policy with
`scripts/package/Set-CmaPackagePreference.ps1`, then use the verified package
installer. The onboarding choice is whether compatible JAR updates are installed
automatically or require approval; skill updates remain automatic unless the user
explicitly skips the update check. A running client is never modified.

1. Close the Minecraft client for the target instance.
2. Open the instance's `.minecraft/mods/` directory.
3. Preserve or disable the previous CMA JAR.
4. Copy `CodexMinecraftAugment-0.18.3-dev.jar` (or the stamped complete build output) into `mods/`.
5. Confirm there is only one active CMA JAR.
6. Confirm there is no separate Baritone JAR. CMA contains Baritone.
7. Launch through Prism so the instance's Java executable and JVM arguments apply.

Do not copy the slim JAR and do not install a second standalone Baritone
distribution. Differently packaged Baritone JARs can expose the same upstream mod
ID before CMA starts.

### 4.4 First-launch verification

After entering a world:

```text
/cma status
/cma message CMA is active
/cma observe capture first_launch
/cma diagnostics snapshot
```

Then verify these files exist relative to the instance `.minecraft` directory:

```text
config/cma/cma-client.toml
config/cma/bridge-token.txt
```

Also resolve the instance's external CMA runtime through
`scripts/cma-runtime-paths.ps1`, then verify `session.json` and the `observations/`
directory exist there. For a package-managed instance, verify its completed-action
audit under `<shadow-workspace>/logs/client-runtime/instances/<game-root-sha256>/audit.jsonl`.
CMA keeps both locations outside the source repository and Minecraft game directory
so launch optimizers do not interpret evidence as changing asset configuration.

## Quick Start for External Agents & Contributors

Whether you are using **Codex**, **Claude Code**, **Antigravity**, **Cursor**, **Gemini CLI**, or a plain
HTTP/PowerShell/Python script on your own machine, this repository is **self-contained** — PowerShell CLI,
loopback HTTP, scripted `mc-check` specs, modular `cma-bulk-*` / `cma-cake-soak` skills, `cma-drive`,
`mc-logscan`, `mcworld`, and `tests/cma-selftest/` all run directly from this checkout without any external
helper repository.
For the full self-contained walkthrough (including `curl`/Python HTTP examples and portable
`CMA_CODEX_WORKSPACES_ROOT` configuration), read
[`docs/agent/AGENT_QUICKSTART.md`](../agent/AGENT_QUICKSTART.md) and
[`docs/agent/README.md`](../agent/README.md).

1. **Clone `main` and check prerequisites**
   - Required to run the tooling: **PowerShell 7** (`pwsh`), **Python 3** (`3.10+` for the inline quickstart HTTP snippet
     and scripted/bulk helpers; `3.11+` for `tools/mcworld/`), and **Prism Launcher** (or Gradle dev-run via
     `scripts/cma-devrun.ps1`).
   - Required only if building JARs from source: **JDK 17** (`1.18.2`, `1.20.1`), **JDK 21** (`1.21.1`,
     `1.21.8`, `1.21.9`), and/or **JDK 25** (`26.1.2`, `26.2`, `26.3`).
   - **Shadow workspace root (portable default on all OSes)**: CMA stores logs, captures, and evidence outside the
     repository, defaulting to `%LOCALAPPDATA%\codex-workspaces` on Windows and
     `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces` on Linux/macOS. Set `CMA_CODEX_WORKSPACES_ROOT` to
     override it with any local directory outside any Git repository (see
     [`docs/agent/AGENT_QUICKSTART.md`](../agent/AGENT_QUICKSTART.md) Section 3).

   ```powershell
   git clone https://github.com/HoYin1600p/CodexMinecraftAugment.git
   cd CodexMinecraftAugment
   # Optional: override the default shadow workspace root
   # $env:CMA_CODEX_WORKSPACES_ROOT = Join-Path $env:LOCALAPPDATA 'cma-workspaces'
   pwsh --version
   python --version
   ```

2. **Install the mod JAR and enable/arm the loopback bridge** (while the instance is stopped)
   - `-Auto` selects and hash-verifies the matching JAR from `updates/manifest.json` for your Prism instance's
     Minecraft version and loader (or pass `-Jar <path-to-complete-jar>`; never install a `-slim.jar`).
     **Note:** until the next binary release publishes freshly built JARs, `-Auto` installs the published JARs
     currently pinned in `updates/manifest.json` (last rebuilt in sequence `27`) — which predate `suppressMouseGrab`,
     shared `PlayerSafety`/incidents, and `actor.*`, and do not yet include `1.20.1`, `1.21.8`, or `1.21.9` builds.
     Build from source (see [Build](#build) / `AGENT_QUICKSTART.md` Option B) and install via `-Jar` for the full
     current feature set.
   - `configure-bridge` enables the IPv4 loopback bridge (`127.0.0.1`), binds a unique non-zero port below the OS
     ephemeral range (`-BridgePort` is required on a fresh instance whose default port is `0`), arms local control,
     and sets `suppressMouseGrab = true` for unfocused/hidden-window testing (you can also pass
     `-Dcma.suppressMouseGrab=true` as a JVM argument).

   ```powershell
   # List discovered Prism instances
   pwsh -NoProfile -File scripts/cma-instance.ps1 list

   # Install the matching CMA JAR (creates a backup in mods/.cma-backups/)
   pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod -Instance "<Prism name>" -Auto

   # Enable the loopback bridge on a dedicated port, auto-arm on start, and suppress mouse grab
   pwsh -NoProfile -File scripts/cma-instance.ps1 configure-bridge `
     -Instance "<Prism name>" -BridgePort 47653 -AutoArmOnStart true -SuppressMouseGrab true
   ```

3. **Choose your agent interface (optional skill install OR direct CLI / HTTP)**
   - **Codex / Claude Code skill install (optional)**: installs `cma-work` into `%USERPROFILE%\.agents\skills`
     and/or `%USERPROFILE%\.claude\skills` (`-Agent all`, `codex`, or `claude`):

     ```powershell
     pwsh -NoProfile -File scripts/package/Install-CmaSkill.ps1 -Agent all
     ```

   - **Direct PowerShell CLI** (works from any agent or terminal — resolves port and bearer token automatically; wait for bridge readiness with `cma-fast-session.ps1 ready -MenuOnly` or poll `cma-cli.ps1 status` until it exits `0`, because `launch` returns before CMA publishes its bridge registry):

     ```powershell
     pwsh -NoProfile -File scripts/cma-fast-session.ps1 ready -InstanceName "<Prism name>" -MenuOnly
     pwsh -NoProfile -File scripts/cma-cli.ps1 status -InstanceName "<Prism name>"
     pwsh -NoProfile -File scripts/cma-cli.ps1 schema -Action state.full -InstanceName "<Prism name>"
     pwsh -NoProfile -File scripts/cma-agent.ps1 context -InstanceName "<Prism name>"
     ```

   - **Direct loopback HTTP** (for Antigravity, Cursor, Gemini CLI, Python, or any HTTP client — read the bearer
     token from `<instance-game-root>/config/cma/bridge-token.txt` and never print it into logs):
     - `GET http://127.0.0.1:<port>/v1/status` — live health, arming state, player safety summary, and recent incidents.
     - `GET http://127.0.0.1:<port>/v1/actions?index=true` — authoritative live action catalog for the running target (192 on Forge 1.18.2 root, 117–118 on editions).

4. **Shut down cleanly when finished** (never leave background test clients running or force-kill):

   ```powershell
   pwsh -NoProfile -File scripts/cma-instance.ps1 quit -Instance "<Prism name>"
   ```

## Platform

- Root build: Minecraft `1.18.2`, Forge `40.3.11` or newer in the Forge 40 line, Java 17, client side only.
- Editions (six separate Gradle builds under `editions/`, client side only, same protocol v1 bridge):

| Minecraft | Loaders | Java | Folder | Mod version | Actions | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| `1.18.2` | Forge (repository root) | 17 | `.` | `0.18.3-dev` | **192** | Full catalog (Baritone, ReplayMod `replay.*`/`actor.*`, JEI, shaders, DH, Spark, benchmarks, defense, `vault.*`, `clipboard.*`, `world.inspect.box`) |
| `1.18.2` | Fabric | 17 | [`editions/minecraft-1.18.2`](../../editions/minecraft-1.18.2/README.md) | `0.2.4+1.18.2` | **117** | Separate from root; Fabric API required, Mod Menu optional |
| `1.20.1` | Fabric, Forge | 17 | [`editions/minecraft-1.20.1`](../../editions/minecraft-1.20.1/README.md) | `0.2.4+1.20.1` | **117** | Shared edition harness + player safety |
| `1.21.1` | Fabric, NeoForge, Forge | 21 | [`editions/minecraft-1.21.1`](../../editions/minecraft-1.21.1/README.md) | `0.2.4+1.21.1` | **117** | Shared edition harness + player safety |
| `1.21.8` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.8`](../../editions/minecraft-1.21.8/README.md) | `0.2.4+1.21.8` | **117** | Shared edition harness + player safety |
| `1.21.9` | Fabric, NeoForge | 21 | [`editions/minecraft-1.21.9`](../../editions/minecraft-1.21.9/README.md) | `0.2.4+1.21.9` | **117** | `neoforge.mods.toml` accepts `[21.9.0-beta,)` so instances can run NeoForge `21.9.15-beta` (avoids upstream `21.9.16-beta` `ModListScreen` crash) |
| `26.1.2`, `26.2`, `26.3` | Fabric, NeoForge, Forge | 25 | [`editions/minecraft-26.1`](../../editions/minecraft-26.1/README.md) | `0.2.5+<version>` | **118** | Adds `+ui.hover`; `26.3` supports SDL3/`renderpearl` while preserving the GLFW key/modifier/mouse wire contract |

- Repository tooling: PowerShell 7 on Windows; PowerShell 7 and `setsid` on Linux. The
  Minecraft Control companion, multi-pack benchmark campaign and Java-profile helper
  are Windows-only.

## Editions

The Forge 1.18.2 root has the full **192-action** catalog, including Baritone, ReplayMod (`replay.*`/`actor.*`),
JEI, shaders, Distant Horizons, Spark, benchmarks, survival defense, `vault.*`, `clipboard.*`, and
`world.inspect.box`. The six standalone editions under `editions/` carry the shared **117-action** base harness
(shared root actions plus edition-only `wait.chunks`), and `editions/minecraft-26.1` (`26.1.2`/`26.2`/`26.3`)
carries **118 actions** with `+ui.hover`: state, chat, communication, player safety (`IncidentTracker`,
`PlayerSafety` fields, `teleport.safe`, `MoveProgress` fail-fast), waits and assertions, observations, native
plans, client settings (`client.gui_scale`, etc.), key/mouse/window input (`key.raw` with `cursorX`/`cursorY`),
inventory and recipes, world interaction, screens and GUI input, tasks, and diagnostics.

Root-only actions are `baritone.*`, `world.checkpoint.return`, `world.harvest.tree`, `world.inspect.box`,
`jei.*`, `shader.*`, `dh.*`, `assert.shader`, `assert.dh`, `profile.*`, `benchmark.*`, `defense.*`, `replay.*`,
`actor.*`, `clipboard.*`, and `vault.*`. `screen.create_world` exists on every target: root Forge and Fabric
`1.18.2` (`editions/minecraft-1.18.2`) call `Minecraft.createLevel` directly without `CreateWorldScreen`, while the
five `1.20.1+` editions (`1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, and `26.x`) drive `CreateWorldScreen` and support
`confirmExperimental` (default `true`). `GET /v1/actions?index=true` on the running client is authoritative;
`scripts/cma-edition-parity.ps1` reports the diff, and [`docs/agent/EDITIONS.md`](../agent/EDITIONS.md)
explains building, selecting, and installing the matching JAR per instance (`cma-instance.ps1 install-mod -Auto`).

Edition documentation:
[1.18.2 Fabric](../../editions/minecraft-1.18.2/README.md) ·
[1.20.1 Fabric/Forge](../../editions/minecraft-1.20.1/README.md) ·
[1.21.1 Fabric/NeoForge/Forge](../../editions/minecraft-1.21.1/README.md) ·
[1.21.8 Fabric/NeoForge](../../editions/minecraft-1.21.8/README.md) ·
[1.21.9 Fabric/NeoForge](../../editions/minecraft-1.21.9/README.md) ·
[26.1.2 / 26.2 / 26.3 Fabric/NeoForge/Forge](../../editions/minecraft-26.1/README.md).

### Editions implementation and runtime notes

Besides the Forge 1.18.2 root build (**192 actions**), `editions/` holds six standalone client builds that keep the
protocol v1 loopback bridge, token, event, artifact and result formats, so every repository script works
unchanged against them: `editions/minecraft-1.18.2` (Fabric 1.18.2, Java 17), `editions/minecraft-1.20.1`
(Fabric and Forge 1.20.1, Java 17), `editions/minecraft-1.21.1` (Fabric, NeoForge and Forge 1.21.1, Java 21),
`editions/minecraft-1.21.8` (Fabric and NeoForge 1.21.8, Java 21), `editions/minecraft-1.21.9` (Fabric and
NeoForge 1.21.9, Java 21), and `editions/minecraft-26.1` (Fabric, NeoForge and Forge for 26.1.2, 26.2 and
26.3, Java 25). Every edition carries a **117-action** base harness (the shared root actions listed by
`scripts/cma-edition-parity.ps1`, plus the edition-only `wait.chunks`), native plans, observations, window
input, player safety and incidents, world and screen actions including `screen.create_world`, recipes, tasks
and diagnostics; `26.x` carries **118 actions** with `+ui.hover`.
Baritone, ReplayMod (`replay.*`, `actor.*`), JEI, shaders,
Distant Horizons, Spark, benchmarks, `defense.*`, `clipboard.*`, `world.inspect.box` and `vault.*` exist only in the root build; background control
leases (`/v1/control`) return HTTP 503 on editions. Selection, building and installing per instance:
[`docs/agent/EDITIONS.md`](../agent/EDITIONS.md); per-edition tables and behaviour notes:
[`editions/minecraft-1.18.2/README.md`](../../editions/minecraft-1.18.2/README.md),
[`editions/minecraft-1.20.1/README.md`](../../editions/minecraft-1.20.1/README.md),
[`editions/minecraft-1.21.1/README.md`](../../editions/minecraft-1.21.1/README.md),
[`editions/minecraft-1.21.8/README.md`](../../editions/minecraft-1.21.8/README.md),
[`editions/minecraft-1.21.9/README.md`](../../editions/minecraft-1.21.9/README.md), and
[`editions/minecraft-26.1/README.md`](../../editions/minecraft-26.1/README.md). `scripts/cma-side-by-side.ps1` runs
one step file against several clients in lockstep (for example a Fabric and a NeoForge client on different
ports) and reports every result field that differs, with per-client screenshots. The root Forge build is
unaffected. The 26.1 edition compiles Minecraft-independent protocol classes from `src/main/java`
and fails its build if they move. A CMA-held `key.attack` continues attacks even when the client
window is unfocused (0.2.1); real input and the OS cursor are unaffected. Since 0.2.2 `state.chat`
also records text shown without a chat event (`kind` `display`: `/title` action bars, F3 debug
feedback, mods writing to the chat directly) and keeps 1024 messages; `display` text is not server
acknowledgement. Every CMA client (Forge line from package 22, 26.1 edition from 0.2.4) keeps Minecraft's
Pause on Lost Focus off: each client tick switches it off and saves `options.txt` if it was on (also after
F3+P), so a controlled client keeps running while another window, such as a second test client, has focus.
Since 0.2.5 `ui.hover` holds a GUI-scaled cursor on the open screen, so slot tooltips and hover states render in
`screenshot` captures without moving the OS pointer; it ends when the screen changes, on reset, cancel or
`key.release_all`, or with `clear=true` (the Forge line covers the same need with `observe.hover_capture`).

26.x `ui.hover` holds a GUI-scaled virtual pointer for screenshots without moving the OS cursor.
It ends on screen/epoch change, reset, cancel, `key.release_all` or `clear=true`; bounded gestures take priority.
Root Forge provides bounded hover evidence with `observe.hover_capture` and continues background mining
only while CMA owns the attack mapping.

## Embedded Baritone

CMA contains the complete Baritone Forge runtime as an intact Forge JarJar dependency. The embedded version is Baritone `1.8.6`, built from the official Minecraft 1.18.2 branch at commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11`.

Artifact provenance (upstream Baritone `1.8.6`, commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11`), the expected SHA-256, rebuild notes, and the LGPL license are under `third_party/baritone/`. The build fails if the embedded runtime differs from the pinned hash.

Do not install a separate standalone Baritone JAR alongside CMA. Forge JarJar deduplicates an identical contained artifact when possible, but differently named standalone Baritone distributions can present the same upstream Forge mod ID before CMA starts. CMA's bundled runtime is the supported Baritone provider.

## Build

```powershell
.\gradlew.bat build
```

On Linux, run `./gradlew build`.

The complete reobfuscated JAR is written to `build/libs/` (inside a Git checkout, Gradle stamps the filename with the
commit count and short SHA, e.g. `build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+<commitCount>.<shortSha>.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+<commitCount>.<shortSha>.jar
```

Always install the complete (non-`-slim`) JAR from `build/libs/`; the `*-slim.jar` omits the embedded Baritone runtime
and is not the JAR to install.

Editions build separately: `pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion <mc> [-Loader fabric|forge|neoforge|all]`
(`-List` shows the matrix across all six editions). Their JARs are `CodexMinecraftAugment-<loader>-<mc>-<version>.jar`
(with Git build stamps appended inside a Git checkout), kept per version in `build/editions/<mc>/`;
`scripts/cma-edition-validate.ps1` builds all of them, editions in parallel; see
[`docs/agent/EDITIONS.md`](../agent/EDITIONS.md).

## Workflow helpers

`scripts/cma-instance.ps1 list` also reports each instance's `minecraftVersion`, `loader`,
`loaderVersion`, installed `cmaJars` and `bridge` settings (`configured`, `enabled`, `port`,
`autoArmOnStart`, `allowMultiplayerControl`, `suppressMouseGrab`) from `config/cma/cma-client.toml`. The new
`configure-bridge` operation sets those keys for one instance (`-BridgePort`, `-AutoArmOnStart true|false`,
`-AllowMultiplayerControl true|false`, `-SuppressMouseGrab true|false`, `-DisableBridge`, `-DryRun`). It leaves other keys, sections and
comments alone, refuses while the client is running, refuses a port another instance has enabled, and
never changes the arming or multiplayer keys unless they are passed. It warns (`warnings` in the JSON) when the
port is inside the OS ephemeral range (Linux `ip_local_port_range`, normally 32768-60999; Windows 49152-65535),
because an outbound connection can hold such a port; prefer a port below that range. If the port is taken at
client start, the bridge retries the bind after 2, 5, 10, 20, 30 and 60 s (`bridge.bind_retry` events) before
giving up (`bridge.bind_failed`); `/cma bridge start` then starts it manually once the port is free. From Bash, `scripts/agent/cma`
wraps the evidence workflow: `run` (logged command from stdin), `event`, `artifact`, `session-id`,
`fingerprint` (`scripts/agent/Add-CmaChangeFingerprint.ps1`), `rebind-skill`
(`scripts/package/Set-CmaClaudeSkillBinding.ps1`) and `gap-repeat`
(`scripts/limitations/Report-CmaWorkflowGapRepeat.ps1`, a linked repeat of an existing report).

## Linux compatibility for evidence and startup tooling

The evidence, startup-diagnostics and automation-preparation scripts run on
Linux: evidence path checks use the platform separator and case-sensitive
comparison off Windows, `Get-CmaRelativePath` no longer repeats the base folder,
`cma-startup-diagnostics.ps1` reads the process table through `Get-Process` off
Windows, `Set-CmaAutomationConfig.ps1` matches `java`/`javaw` processes by
name there, and evidence appends take an exclusive lock so concurrent writers no
longer lose lines. Evidence sessions are now scoped per Claude Code conversation
(`CLAUDE_CODE_SESSION_ID`); a session started by the pre-merge scripts is reached
with `CMA_LEGACY_SESSION_ID=<exact session id>`.
