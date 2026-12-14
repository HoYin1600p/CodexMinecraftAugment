# Optional Windows Desktop Companion (`MinecraftControl`)

Windows-only .NET companion providing a Win32 live preview window, window capture, and desktop handoff over named pipes.

> **Most users do not need this.** For cross-platform MCP and CLI automation on Windows, Linux, and macOS, use the zero-dependency Python [`cma mcp`](../cma_cli/README.md) server instead.

## Build from Source (Windows)

The companion is distributed as **build-from-source** (`updates/manifest.json` -> `companion.availability: "build-from-source"`). With a .NET SDK installed:

```powershell
pwsh -NoProfile -File scripts/companion/Build-MinecraftControl.ps1 -DotnetPath "<path-to-dotnet.exe>"
```

This runs `MinecraftControl.Tests`, publishes a self-contained `win-x64` bundle to `companion/build/win-x64/`, zips it with required third-party notices, and prints its SHA-256 for `scripts/package/Install-CmaCompanion.ps1 -ArchivePath <zip> -ExpectedSha256 <sha256>`.

See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and [`../limitations/known-windows-control.md`](../limitations/known-windows-control.md) for license notices and Windows-specific limits.
