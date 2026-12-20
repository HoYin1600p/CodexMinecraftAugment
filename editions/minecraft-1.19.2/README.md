# CMA 1.19.2 edition (Fabric and Forge)

A standalone Minecraft 1.19.2 client-only edition sharing protocol v1 and the 128-action edition catalog across Fabric and Forge. The root 1.18.2 build does not include it.

## Layout

- `common/` holds version-dependent actions, input callbacks, recipe lookup, pre-1.19.3 rendering/registry/UI adapters, 1.19.2 signed-chat and world-creation hooks, and mixins.
- Each loader provides lifecycle forwarding, client commands, creative-tab selection, config-screen factories, `ParticleEngineBenchmarkMixin`, `WindowFramebufferCaptureMixin` (`remap = false` on Fabric; SRG `m_69495_(J)V` on Forge), and `ScreenDrawScopeMixin` (vanilla `Screen.render` on Fabric; `ForgeHooksClient.drawScreen` on Forge).
- `shared-sources.gradle` compiles unchanged 26.1 classes, adapters and tests in place through guarded include lists (with 5 post-1.19.2 classes kept locally in `common/`). The protocol records, stores and settings also remain shared with the root edition.
- Fabric runs the shared and version-specific common tests.
- `versions/1.19.2.properties` records the build profile; defaults in `gradle.properties` match it. Every listed shared source and test is guarded by a verification task, so a moved or deleted file fails the build instead of silently disappearing from a jar.

## Build

Run Gradle on **JDK 21** (required by Loom 1.11.8) while compiling Java 17 bytecode (`--release 17`, Java 17 toolchain, `-Xlint:all`, `-Werror`) against Mojang official mappings.

```powershell
cd editions/minecraft-1.19.2
./gradlew.bat clean buildAll --parallel --max-workers=2
```

On POSIX use `sh ./gradlew clean buildAll --parallel --max-workers=2`.
`-Ploaders=fabric` or `-Ploaders=forge` selects a subset. Profile values can be passed as `-P<key>=<value>`; `buildAll` forwards the resolved Forge values to the nested build.

Loom 1.11.8 uses Gradle 8.14.3. ForgeGradle 6.0.36 uses its own Gradle 8.8 wrapper inside `forge/` with a sibling Gradle user home (`<outer home>-forge-nested`) to avoid cache lock timeouts. A direct Forge-only build uses `forge/gradlew.bat clean build`.

Use Fabric's remapped jar and Forge's complete `jarJar` output (not `-slim.jar`). Both loaders run obfuscated mappings at runtime (Intermediary on Fabric; SRG on Forge), so `cma.refmap.json` is required on both.

## Configure an instance

Install the jar for the instance's loader. Fabric requires Fabric API `0.77.0+1.19.2`; Mod Menu `4.1.2` is optional. Forge targets `43.5.2` (`[43.2,)`).
The bridge creates `config/cma/cma-client.toml` disabled initially.

Local commands on both loaders: `/cma bridge status|start|stop|arm|disarm|token rotate` and `/cma baritone status|stop|policy|goto <x> <y> <z> [radius]`.

## Baritone

- **Embedded runtime:** Nests official unmodified LGPL-3.0-or-later `cabaletta/baritone` `v1.9.4` (`kind: "release"`, `baritone-unoptimized-<loader>-1.9.4.jar`), which predates `dev.babbaj:nether-pathfinder`.
- **Single-runtime rule:** Never install a second standalone Baritone or Meteor JAR alongside CMA in `mods/`.