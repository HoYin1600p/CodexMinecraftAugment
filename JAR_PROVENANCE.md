# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete root Forge 1.18.2 CMA `0.18.3-dev` artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.18.3-dev.jar
SHA256 B5309F45FF8DF2313ED3A80E9276174FA6D633923D7428EB5FCF53D987911E43
```

It is an exact copy of the reobfuscated Forge JarJar output from `build/libs/`
built from source tree `136e662` (carrying the pre-history-rewrite build stamp
`0.18.3-dev+341.9b314e6` inside `META-INF/mods.toml` and `META-INF/MANIFEST.MF`,
copied to the stable deployment filename `libs/CodexMinecraftAugment-0.18.3-dev.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+341.9b314e6.jar
```

`updates/manifest.json` is the authoritative hash manifest for the root JAR and all
published edition JARs under `libs/editions/`.

The complete artifact contains the pinned Baritone 1.8.6 nested runtime. The
similarly named `-slim` build output omits Baritone and is not the deployment
artifact.

## Build

The artifact was built cleanly from source with:

```powershell
.\gradlew.bat clean build
```

The build completed Forge reobfuscation, JarJar packaging, and all JUnit tests.
No Prism instance was modified while producing this artifact.
