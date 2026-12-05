# Edition tooling

The repository root builds Forge 1.18.2. Each directory under `editions/` is a
separate Gradle build with its own wrapper, loader subprojects and `buildAll` task.
The edition directory name need not match a profile's Minecraft version:
`minecraft-26.1` also contains the 26.1.2, 26.2 and 26.3 profiles.

| Target | Where | Loaders | Java | Mod version | Actions |
| --- | --- | --- | --- | --- | --- |
| Minecraft 1.18.2 | repository root (Forge `40.3.11+`) | Forge | 17 | `0.18.3-dev` | 192 (full catalog: Baritone, JEI, shaders, Distant Horizons, Spark, benchmarks, defense, ReplayMod `replay.*`/`actor.*`, `vault.*`, `clipboard.*`, `world.inspect.box`) |
| Minecraft 1.18.2 | [`editions/minecraft-1.18.2`](../../editions/minecraft-1.18.2/README.md) | Fabric | 17 | `0.2.4+1.18.2` | 117 |
| Minecraft 1.20.1 | [`editions/minecraft-1.20.1`](../../editions/minecraft-1.20.1/README.md) | Fabric, Forge | 17 | `0.2.4+1.20.1` | 117 |
| Minecraft 1.21.1 | [`editions/minecraft-1.21.1`](../../editions/minecraft-1.21.1/README.md) | Fabric, NeoForge, Forge | 21 | `0.2.4+1.21.1` | 117 |
| Minecraft 1.21.8 | [`editions/minecraft-1.21.8`](../../editions/minecraft-1.21.8/README.md) | Fabric, NeoForge | 21 | `0.2.4+1.21.8` | 117 |
| Minecraft 1.21.9 | [`editions/minecraft-1.21.9`](../../editions/minecraft-1.21.9/README.md) | Fabric, NeoForge (compiles `21.9.16-beta`; runs `21.9.15-beta`) | 21 | `0.2.4+1.21.9` | 117 |
| Minecraft 26.1.2, 26.2, 26.3 | [`editions/minecraft-26.1`](../../editions/minecraft-26.1/README.md) | Fabric, NeoForge, Forge (`26.3` uses SDL3) | 25 | `0.2.5+<version>` | 118 |

The edition actions are the root actions that `cma-edition-parity.ps1` reports as `shared` plus the
edition-only `wait.chunks` (and `ui.hover` on 26.x). The root-only actions are `baritone.*`,
`world.checkpoint.return`, `world.harvest.tree`, `world.inspect.box`, `jei.*`, `shader.*`, `dh.*`, `assert.shader`,
`assert.dh`, `profile.*`, `benchmark.*`, `defense.*`, `replay.*`, `actor.*`, `clipboard.*` and `vault.*`. Editions have no
background control leases (`/v1/control` returns HTTP 503).

Version-specific runtime notes:

- **1.21.9 NeoForge (`21.9.15-beta`)**: `editions/minecraft-1.21.9/versions/1.21.9.properties` compiles against
  NeoForge `21.9.16-beta`, while `neoforge.mods.toml` allows `[21.9.0-beta,)` so Prism and runtime instances can run
  NeoForge `21.9.15-beta` to avoid the upstream `21.9.16-beta` `ModListScreen` crash.
- **26.3 SDL3**: Minecraft `26.3` replaced GLFW with SDL3 (`WindowCompat` maps GLFW key/button codes to SDL3);
  `26.x` also adds `ui.hover` (118 actions total).
- **Headless / hidden-window cursor control**: every edition and the root support `suppressMouseGrab = true` in
  `config/cma/cma-client.toml` (via `cma-instance.ps1 configure-bridge -SuppressMouseGrab true` or
  `-Dcma.suppressMouseGrab=true`).

Player safety is on every edition and loader with the root contract: finished `GET /v1/requests/{id}` results carry
`incidents`, `GET /v1/status` adds `player`, `latestIncidentSequence` and `recentIncidents`, `state.full` and
`agent.context` report the safety fields (`onGround`, `fallDistance`, `velocity`, `flying`, `mayFly`, `invulnerable`,
`alive`, `airBelow`, `floorKnown`, `overVoid`, `effects`), and `teleport.safe`, `observe.click_text`,
`screen.respawn waitForDeathTicks`/`alreadyAlive`, `screen.connect waitForWorld`/`timeoutTicks`, the fail-fast
`wait.world` and the `move` stop reasons are the same. The pure rules (`IncidentTracker`, `MoveProgress`,
`SafeTeleportRules`) compile from the root sources; the client adapter is the edition's `state/PlayerCompat` (and
the `DisconnectedScreenAccessor` mixin). Edition differences: `move` also stops with `screen_opened` when a screen
opens and with `left_world` when the player or world object is replaced; `mayFly` on NeoForge is NeoForge's
`Player.mayFly()` (its creative-flight attribute). Editions never reset the controller on logout, so a failed
connection needs no special case there.
`screen.create_world` exists on all of them: only root Forge calls `createLevel` directly; all six editions
(`1.18.2`, `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.x`) drive the real `CreateWorldScreen` and take
`confirmExperimental` (default true), which presses Yes on the experimental-settings warning that mod worldgen
can raise and is reported as `experimentalConfirmed` in the result. Test instances are named `CMA <mc> - <Loader>` (for example
`CMA 26.3 - Forge`); see `cma-instance.ps1 list` for versions, loaders, installed jars and bridge ports, and the
`cma-work` skill references for the owner's test-instance standard.

Profiles live in `editions/<edition>/versions/<minecraft version>.properties`.
They declare `minecraft_version`, `mod_version`, loader version keys, `java_version`
(17, 21 or 25; default 25) and `loaders` (a comma list of `fabric`, `forge`,
`neoforge`; default `fabric,neoforge`). A version must resolve to exactly one profile.

```powershell
./scripts/cma-edition-build.ps1 -List
./scripts/cma-edition-build.ps1 -MinecraftVersion 26.2 -Loader all
./scripts/cma-edition-build.ps1 -MinecraftVersion 1.21.1 -Loader forge
./scripts/cma-edition-validate.ps1
./scripts/cma-edition-parity.ps1 -CommitRange '<base>..<head>'
```

`-List` prints a JSON row per edition, version and loader, including Java version, the Git-stamped `modVersion`,
expected `jarName`, `jarPath`, `outputPath`, `libsPath`, and whether its expected JAR exists (`jarExists`). It does
not require Java or run Gradle. Inside a Git checkout, `scripts/CmaBuildVersion.Common.ps1` and
`gradle/cma-version.gradle` append `.<commitCount>.<shortSha>` to edition versions that already contain `+<mc>` (for
example `0.2.4+1.21.9.<commitCount>.<shortSha>`) and `+<commitCount>.<shortSha>` to root versions (`0.18.3-dev+<commitCount>.<shortSha>`),
so `-List` always reports the exact current-HEAD stamped path. `-Loader all` runs `clean buildAll`; a single loader runs
its `clean` and `build` tasks; both run Gradle with `--no-daemon`. `-DryRun` prints the build plan. Build results
include JAR paths and SHA-256 values.

Every build starts with `clean`, and the versions of one edition project (26.1.2,
26.2, 26.3 in `editions/minecraft-26.1`) share its `build/libs`, so each build also
copies its JARs to `<repository>/build/editions/<minecraft version>/` (or to
`-OutputDirectory`). That folder is git-ignored and survives later builds. `-List`
reports it as `jarPath` (`outputPath`; `libsPath` is the build/libs location, used as
`jarPath` only for a JAR built before the folder existed), so `cma-instance.ps1`
deploys and `Publish-CmaEditionJars.ps1` pick the right version's JAR.

`cma-edition-validate.ps1` without a version list builds all discovered versions.
Edition directories build in parallel (separate processes); versions that share a
directory build one after another inside it. The default is half the logical
processors split across the groups (at least 2 workers each); `-MaxWorkers <n>` sets
the workers per group. Per-version logs, a `summary.txt` and the wall time go to
`<shadow>/logs/edition-validate/<UTC time>/` (`-LogDirectory`). On failure it prints
the failing logs' tails and exits 1; `-DryRun` prints the groups. Child builds are
ended with the script.

Set `JAVA_HOME_17`, `JAVA_HOME_21` or `JAVA_HOME_25`, or install JDKs under the
usual platform install roots or let Gradle provision them (`$GRADLE_USER_HOME/jdks`, default `~/.gradle/jdks`). The profile selects the exact Java toolchain major;
Gradle itself uses Java 21 or newer. Discovered JDK paths are passed to Gradle for
local toolchain resolution. The default Gradle user home is
`<shadow>/temp/gradle-home-editions`; `-SharedGradleHome` uses the shared home.
JARs land in `<edition>/<loader>/build/libs/` and are copied to `build/editions/<minecraft version>/` as
`CodexMinecraftAugment-<loader>-<minecraft version>-<stamped_mod_version>.jar` (with `.<commitCount>.<shortSha>`
appended inside a Git checkout; use `cma-edition-build.ps1 -List` to read the exact path without hardcoding it).

Parity compares root Forge action schemas with every edition, reporting missing
and extra actions in `editions`. The existing top-level fields still describe
`minecraft-26.1`. With a commit range, each edition gets port classifications:
`automatic`, `port-candidate`, `forge-only` or `review`.
Fixes to root files listed in `sharedProtocolSources` reach their consumers
automatically. A fix to 26.1 common Java sources also reaches every edition that
includes those files through `sharedEditionSources`; those commits are classified
as `automatic` when all changed source files are already consumed by that edition.

## Deployment

`updates/manifest.json` keeps `mod` (the Forge 1.18.2 jar, unchanged for older readers) and adds `mod.editions`, one
entry per Minecraft version and loader:

```json
"mod": {
  "version": "0.18.3-dev",
  "jarPath": "libs/CodexMinecraftAugment-0.18.3-dev.jar",
  "sha256": "...",
  "editions": [
    { "minecraftVersion": "1.18.2", "loader": "forge", "modVersion": "0.18.3-dev",
      "jarPath": "libs/CodexMinecraftAugment-0.18.3-dev.jar", "sha256": "...", "requires": [] },
    { "minecraftVersion": "1.21.1", "loader": "fabric", "modVersion": "0.2.4+1.21.1",
      "jarPath": "libs/editions/1.21.1/fabric/CodexMinecraftAugment-fabric-1.21.1-0.2.4+1.21.1.jar",
      "sha256": "...", "requires": [ { "modId": "fabric-api" } ] }
  ]
}
```

A manifest without `editions` is read as the single Forge 1.18.2 entry. `schemaVersion` stays 1.

- Selection (`scripts/package/CmaEditionJars.Common.ps1`): the instance's Minecraft version and loader come from its
  `mmc-pack.json` (`net.minecraftforge` is forge, `net.neoforged` neoforge, `net.fabricmc.fabric-loader` fabric). The
  version must match exactly; there is no nearest-version fallback. No match is an error that lists the available
  builds (`Select-CmaEdition`) or, for the updater, a skipped instance with that reason.
- `Install-CmaJar.ps1 -InstanceName <name>` installs the matching jar, hash-verified, replacing every CMA jar of any
  edition (file name `CodexMinecraftAugment-*` or mod id `cma`) with the usual `mods/.cma-backups/<UTC>` backup. It
  reports `{instance, minecraftVersion, loader, jar, result}` where `result` is `installed`, `current`, `dry-run` or
  `skipped`. A Fabric instance without a fabric-api jar gets a warning; nothing is downloaded. `-JarPath` still works
  for a jar the manifest lists; the jar must fit the instance unless `-Force`.
- `Update-CmaPackage.ps1` runs this for every configured instance; instances without a matching build are skipped
  without failing the update.
- `cma-instance.ps1 install-mod` reads the jar's own metadata (Fabric `fabric.mod.json`, Forge `mods.toml`, NeoForge
  `neoforge.mods.toml`) and refuses a different loader or a Minecraft version outside its declared range unless
  `-Force`. `install-mod -Instance A,B -Auto` installs the manifest build for each instance. `deploy` and `ready`
  build and deploy the edition that matches the instance (root build for Forge 1.18.2).
- Release: `scripts/package/Publish-CmaEditionJars.ps1 [-Build] [-DryRun] [-SkipMissing]` copies each built edition
  jar to `libs/editions/<minecraft version>/<loader>/`, hashes it, checks its metadata and rewrites only the `mod` block
  of the manifest. It does not touch `sequence` or the feed.
