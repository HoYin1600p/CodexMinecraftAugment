# Minecraft Control dependency notices

The CMA companion is part of Codex Minecraft Augment (GPL-3.0-only).
It does not contain Minecraft game code or the mod's bundled Baritone JAR.

- Official MCP C# SDK, ModelContextProtocol 2.2.0 and ModelContextProtocol.Core:
  Copyright Model Context Protocol a Series of LF Projects, LLC.; Apache-2.0
  with retained MIT contributions as explained in `licenses/MCP-LICENSE.txt`.
  License source revision: 6fa3825973949a9c4f0cd8af344e15a8db09dc35.
- Microsoft .NET 10 runtime and Microsoft.Extensions libraries: MIT.
  https://github.com/dotnet/runtime/blob/main/LICENSE.TXT
  Runtime/package-specific notices and redistribution terms are retained under
  `licenses/` in the self-contained output, alongside `DOTNET-MIT.txt`.
- C#/WinRT and Windows SDK .NET projections: MIT.
  https://github.com/microsoft/CsWinRT/blob/master/LICENSE

The NuGet lock file identifies exact direct/transitive versions and content hashes.
Window capture interop uses documented Microsoft Windows APIs; no external
controller implementation is copied. Package checksums verify integrity, not
publisher identity. Development distributions are unsigned.
