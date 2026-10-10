# Edition tooling

The repository root builds Forge 1.18.2. Each directory under `editions/` is a
separate Gradle build with its own wrapper, loader subprojects and `buildAll` task.
The edition directory name need not match a profile's Minecraft version:
`minecraft-26.1` also contains the 26.2 profile.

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
