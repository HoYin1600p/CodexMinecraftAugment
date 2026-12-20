# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete root Forge 1.18.2 CMA `0.3.33` artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.3.33.jar
SHA256 2A2BB0586F54950643E56098FB74BFBB1F4B2F07327A6C2BDC13415EE63D7102
```

It is an exact copy of the reobfuscated Forge JarJar output from `build/libs/`
built from clean source commit `ce931ad` (carrying build stamp
`0.3.33+361.ce931ad` inside `META-INF/mods.toml` and `META-INF/MANIFEST.MF`,
copied to the stable deployment filename `libs/CodexMinecraftAugment-0.3.33.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.3.33+361.ce931ad.jar
```

`updates/manifest.json` is the authoritative hash manifest for the root JAR and all
22 published edition JARs under `libs/editions/` (23 total targets including MC `26.4`).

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
