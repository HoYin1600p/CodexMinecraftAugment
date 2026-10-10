# CMA 1.21.1 edition (Fabric, NeoForge and Forge)

A standalone Minecraft 1.21.1 client-only edition scaffold. The root 1.18.2 Forge build
does not include it. **Action code is ported next:** these launchers log one startup line;
they do not start a bridge, register commands, create configuration or control the game.

## Layout

- `common/` contains `EditionPlatform` and empty client mixin configurations. The package
  layout matches the 26.1 edition so its common action code can be ported mechanically.
- `fabric/` and `neoforge/` contain their client launchers and loader metadata.
- `forge/` contains a standalone ForgeGradle build and client launcher.
- `shared-sources.gradle` explicitly selects protocol sources from `../../src/main/java`
  and Java-only edition sources from `../minecraft-26.1/common/src/main/java`.
  Sources are compiled in place, never copied. The initial edition list is `BoundedLogTail`,
  `FrameMetrics` and `MovementMath`; none depends on Minecraft, Mixin or LWJGL.
  Existing `BoundedLogTailTest` and `MovementMathTest` are compiled directly from the
  26.1 test tree and run by Fabric's `test` task. FrameMetrics has no dedicated test there.
- `versions/1.21.1.properties` records the build profile; defaults in `gradle.properties`
  match it. Every listed shared source and test is guarded by a verification task, so a
  moved or deleted file fails the build instead of silently disappearing from a jar.

## Build

Use a Java 21 JDK (set `JAVA_HOME`); all loaders use the Java 21 toolchain, `--release 21`,
`-Xlint:all` and `-Werror`, and Mojang official mappings. Fabric uses Loom's
`officialMojangMappings()`, NeoForge uses ModDevGradle's default official mappings,
and Forge uses ForgeGradle's `official` mapping channel. Dependencies come from public Maven.

```powershell
cd editions/minecraft-1.21.1
./gradlew.bat clean buildAll --parallel --max-workers=2
```

On POSIX use `sh ./gradlew clean buildAll --parallel --max-workers=2`.
`-Ploaders=fabric,neoforge` selects a subset. Profile values can be passed as
`-P<key>=<value>`; `buildAll` forwards the resolved Forge values to the nested build.
The wrapper does not read a profile automatically.

Loom 1.11 uses Gradle 8.14; the edition wrapper pins 8.14.3. ForgeGradle 6 uses its own
Gradle 8.8 wrapper to avoid coupling its Gradle compatibility and plugin classpath to
Loom and ModDevGradle. The root `buildForge` task invokes that wrapper, including `clean`
when root `clean` is requested. A direct Forge-only build uses `forge/gradlew.bat clean build`.
The nested build inherits edition defaults and accepts the same `-P` overrides. It runs with its own
Gradle user home, a sibling of the outer one named `<outer home>-forge-nested`, because two Gradle
runtimes sharing one home time out on cache locks (`caches/jars-9`).

The distributable jars are:

- `fabric/build/libs/CodexMinecraftAugment-fabric-1.21.1-0.2.4+1.21.1.jar`
- `neoforge/build/libs/CodexMinecraftAugment-neoforge-1.21.1-0.2.4+1.21.1.jar`
- `forge/build/libs/CodexMinecraftAugment-forge-1.21.1-0.2.4+1.21.1.jar`

Use Fabric's remapped jar, not its development jar. Loom generates Fabric refmaps;
Forge and NeoForge use Mojang names and omit the Fabric refmap field. All loaders
register the six empty common mixin configurations now, ready for the action port.

## Configure an instance

Create a Minecraft 1.21.1 client instance with the matching loader and install only that
loader's jar. Fabric also requires Fabric API; Mod Menu is optional and compile-only.
No Vault Hunters or other mod integrations are included. Creative tab selection currently
throws `UnsupportedOperationException` on every loader.

The scaffold has no bridge or configuration yet. After the action port, instance setup
will document the supported settings, isolated bridge ports and audit-history registration.
Do not assume the 26.1 edition's commands or actions are available in this scaffold.
