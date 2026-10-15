# Edition tooling

The repository root builds Forge 1.18.2. Each directory under `editions/` is a
separate Gradle build with its own wrapper, loader subprojects and `buildAll` task.
The edition directory name need not match a profile's Minecraft version:
`minecraft-26.1` also contains the 26.1.2, 26.2 and 26.3 profiles.

| Target | Where | Loaders | Java | Mod version | Actions |
| --- | --- | --- | --- | --- | --- |
| Minecraft 1.18.2 | repository root (Forge `40.3.11+`) | Forge | 17 | `0.18.2-dev` | 159 (full catalog: Baritone, JEI, shaders, Distant Horizons, Spark, benchmarks, defense, `vault.*`) |
| Minecraft 1.18.2 | `editions/minecraft-1.18.2` | Fabric | 17 | `0.2.4+1.18.2` | 114 |
| Minecraft 1.21.1 | `editions/minecraft-1.21.1` | Fabric, NeoForge, Forge | 21 | `0.2.4+1.21.1` | 114 |
| Minecraft 26.1.2, 26.2, 26.3 | `editions/minecraft-26.1` | Fabric, NeoForge, Forge | 25 | `0.2.4+<version>` | 114 |

The 114 edition actions are the 113 root actions that `cma-edition-parity.ps1` reports as `shared` plus the
edition-only `wait.chunks`. The 46 root-only actions are `baritone.*`, `world.checkpoint.return`,
`world.harvest.tree`, `jei.*`, `shader.*`, `dh.*`, `assert.shader`, `assert.dh`, `profile.*`, `benchmark.*`,
`defense.*` and `vault.*`. Editions have no background control leases (`/v1/control` returns HTTP 503).
`screen.create_world` exists on all of them: the root and the 1.18.2 edition call `createLevel` directly; the
1.21.1 and 26.x editions drive the real Create World screen and take `confirmExperimental` (default true), which
presses Yes on the experimental-settings warning that mod worldgen can raise and is reported as
`experimentalConfirmed` in the result. Test instances are named `CMA <mc> - <Loader>` (for example
`CMA 26.3 - Forge`); see `cma-instance.ps1 list` for versions, loaders, installed jars and bridge ports, and the
Claude skill's `SKILL.md` for the owner's test-instance standard.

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

`-List` prints a JSON row per edition, version and loader, including Java version
and whether its expected JAR exists. It does not require Java or run Gradle.
`-Loader all` runs `clean buildAll`; a single loader runs its `clean` and `build`
tasks. Validation without a version list builds all discovered versions.
`-DryRun` prints the build plan; `-OutputDirectory` copies the resulting JARs.
Build results include JAR paths and SHA-256 values.

Set `JAVA_HOME_17`, `JAVA_HOME_21` or `JAVA_HOME_25`, or install JDKs under the
usual platform install roots. The profile selects the exact Java toolchain major;
Gradle itself uses Java 21 or newer. Discovered JDK paths are passed to Gradle for
local toolchain resolution. The default Gradle user home is
`<shadow>/temp/gradle-home-editions`; `-SharedGradleHome` uses the shared home.
JARs land in `<edition>/<loader>/build/libs/` as
`CodexMinecraftAugment-<loader>-<minecraft version>-<mod_version>.jar`.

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
  "version": "0.18.2-dev",
  "jarPath": "libs/CodexMinecraftAugment-0.18.2-dev.jar",
  "sha256": "...",
  "editions": [
    { "minecraftVersion": "1.18.2", "loader": "forge", "modVersion": "0.18.2-dev",
      "jarPath": "libs/CodexMinecraftAugment-0.18.2-dev.jar", "sha256": "...", "requires": [] },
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
