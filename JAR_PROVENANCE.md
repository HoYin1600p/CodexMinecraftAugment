# CMA Jar Provenance

## Current Recoverable Artifact

The canonical complete root Forge 1.18.2 CMA `0.18.3-dev` artifact is tracked at:

```text
libs/CodexMinecraftAugment-0.18.3-dev.jar
SHA256 E54A75417362FD9929D1D3676494F727D82305CDE2534387035F7E14845E4060
```

It is an exact copy of the reobfuscated Forge JarJar output from `build/libs/`
built from clean source commit `ce27c72` (carrying build stamp
`0.18.3-dev+355.ce27c72` inside `META-INF/mods.toml` and `META-INF/MANIFEST.MF`,
copied to the stable deployment filename `libs/CodexMinecraftAugment-0.18.3-dev.jar`):

```text
build/libs/CodexMinecraftAugment-forge-1.18.2-0.18.3-dev+355.ce27c72.jar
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
