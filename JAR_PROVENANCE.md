# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete CMA 0.11.0 artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.11.0.jar
SHA256 2171F054F45045E475039702C59120413AE1ED4992C08BAEEFF2DBD0362CF69B
```

It is an exact copy of the reobfuscated Forge JarJar output:

```text
build/libs/CodexMinecraftAugment-0.11.0.jar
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
