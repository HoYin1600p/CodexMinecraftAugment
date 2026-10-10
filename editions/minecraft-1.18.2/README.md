# CMA 1.18.2 edition (Fabric)

A standalone Java 17 Gradle build for Minecraft 1.18.2 on Fabric. Forge 1.18.2
remains the repository root build; neither build includes the other.

This is the scaffold only. The client entrypoint logs that the edition loaded;
the common client core, loopback bridge and action code are ported next. There
are no active mixins, bridge endpoints or mod integrations yet.

## Layout

- `common/` contains `EditionPlatform` and empty mixin configurations. The layout
  matches `../minecraft-26.1` so the later common-code port is mechanical.
- `fabric/` contains `CmaFabricClient`, `FabricEditionPlatform` and `fabric.mod.json`.
  Creative tab selection currently throws `UnsupportedOperationException`.
- Protocol v1 token, event, artifact, settings and result classes compile directly
  from `../../src/main/java`, using `sharedProtocolSources` in `build.gradle`.
- `sharedEditionSources` includes Java 17-compatible schema, diagnostic,
  observation and world helpers directly from the 26.1 common source tree.
  No shared source is copied. Filtered directory sets prevent importing its
  Minecraft-specific classes or its own `EditionPlatform`.
- `sharedEditionTests` runs seven unchanged 26.1 test classes through Fabric's
  test source set. Tests requiring the full action catalog, diagnostic bundle
  or Java 21 library methods (such as `CheckpointStoreTest`) await the port.

## Build

Use a Java 17 JDK:

```bash
cd editions/minecraft-1.18.2
./gradlew clean buildAll --parallel --max-workers=16
```

On Windows use `gradlew.bat`. `buildAll` depends on `:fabric:build`, including
the shared JUnit tests and Loom's remapped production jar:

`fabric/build/libs/CodexMinecraftAugment-fabric-1.18.2-0.2.4+1.18.2.jar`

Minecraft 1.18.2 uses official Mojang mappings in development. Install the
remapped jar, not the development jar. Mod Menu is an optional compile-only
dependency from its public Maven repository.

The defaults match `versions/1.18.2.properties`. Version-profile tooling can
pass each profile value as a Gradle `-Pkey=value` argument. Loom 1.6.12 and
Gradle 8.6 keep this standalone build compatible with Java 17. Compilation uses
release 17 and `-Xlint:all -Werror`.

## Keeping shared sources in sync

`verifySharedProtocolSources`, `verifySharedEditionSources` and
`verifySharedEditionTests` fail when a listed original file moves or disappears.
When adding a shared class, list it explicitly and include all its dependencies;
do not copy it. Minecraft, Mixin, LWJGL and newer-Java classes need a separate
port. The existing root Forge edition remains authoritative for the protocol.

Instance configuration and client-control instructions follow with the action
port; this scaffold does not create a config or open a listener.
