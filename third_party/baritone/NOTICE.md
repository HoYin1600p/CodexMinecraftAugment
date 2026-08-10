# Baritone

CMA includes an intact copy of the complete Baritone Forge runtime as a nested JAR.

- Upstream: https://github.com/cabaletta/baritone
- Minecraft branch: `1.18.2`
- Upstream release: `v1.8.6`
- Pinned commit: `1d090d4292542f855963aa7e3d4bcc9662ac2e11`
- Local pinned branch: `cma-pinned-1.8.6`
- Corresponding local source: `E:\Git Repo's\Baritone-1.18.2`
- Embedded artifact: `vendor/baritone/baritone-unoptimized-forge-1.8.6.jar`
- Artifact SHA-256: `32A289F9F09D2DB09D1B6B15C1E825E4F81024090CB2E81FF20DEF986FDD7FA5`
- License: GNU Lesser General Public License v3.0 or later

The embedded artifact is the remapped, deterministic, unoptimized Forge output from the pinned source. It retains Baritone's complete public API and implementation. CMA is a separate GPL-3.0-licensed application that uses Baritone through the supported `baritone.api` package.

## Rebuilding the embedded artifact

From the pinned Baritone source checkout:

```powershell
& .\gradlew.bat build '-Pbaritone.forge_build' '-Ploom.platform=forge'
```

The upstream ProGuard step cannot parse repository paths containing spaces or apostrophes. The build still completes compilation, tests, remapping, and produces this complete artifact before that optional optimization step fails:

```text
build/libs/baritone-unoptimized-forge-1.8.6.jar
```

Copy that file to `vendor/baritone/` only after verifying its SHA-256 and updating this notice when the pinned revision changes.
