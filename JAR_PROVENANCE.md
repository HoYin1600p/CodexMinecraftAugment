# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete root Forge 1.18.2 CMA `0.18.3-dev` artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.18.3-dev.jar
SHA256 6599E0E965CE8540F5EC67A4F470B1BD62B430F026715689F81A38D098ECACB8
```

It is an exact copy of the reobfuscated Forge JarJar output from `build/libs/`
(excluding any Git commit-count/short-SHA suffix stamped during local builds):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+<commitCount>.<shortSha>.jar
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
