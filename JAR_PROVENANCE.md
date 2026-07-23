# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete CMA 0.5.0 artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.5.0.jar
SHA256 491F0CAE66E9966F05982F8097050C61CC1E4426515A1679A9ECF888723F40DA
```

It is an exact copy of the reobfuscated Forge JarJar output:

```text
build/libs/CodexMinecraftAugment-0.5.0.jar
```

The complete artifact contains the pinned Baritone 1.8.6 nested runtime. The
similarly named `-slim` build output omits Baritone and is not the deployment
artifact.

## Build

The artifact was produced from branch `codex/diagnostics-scenarios` with:

```powershell
.\gradlew.bat clean build
```

The build completed Forge reobfuscation, JarJar packaging, and all JUnit tests.
No Prism instance was modified while producing this artifact.
