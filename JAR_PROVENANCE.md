# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete root Forge 1.18.2 CMA `0.3.34` artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.3.34.jar
SHA256 ECCB11E6D442C7EDDA5FC776E37FBFDE5921DFF9108F5C69867DF73BDCC27D90
```

It is an exact copy of the reobfuscated Forge JarJar output from `build/libs/`
built from clean source commit `dac2c9d` (carrying build stamp
`0.3.34+385.dac2c9d` inside `META-INF/mods.toml` and `META-INF/MANIFEST.MF`,
copied to the stable deployment filename `libs/CodexMinecraftAugment-0.3.34.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.3.34+385.dac2c9d.jar
```

`updates/manifest.json` is the authoritative hash manifest for the root JAR and all
37 published edition JARs under `libs/editions/` (38 total targets across `1.18.2`–`26.4.1`).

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
