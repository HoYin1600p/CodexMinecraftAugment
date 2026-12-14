# `cma-cake-soak`: Vault Hunters Cake Vault Soak Harness

Long-running singleplayer memory, GC, and lag soak test driven through CMA's root Forge `1.18.2` `vault.*` actions (`vault.cake`, `vault.teleport`, `vault.room.scan`, `vault.time.hold`).

## Files

- `Invoke-CmaVaultCakeSoak.ps1` — Loops room-to-room inside an active Cake Vault, optionally looting chests (`-Loot`) and visiting spawners, while capturing JVM class histograms (`-HistogramMinutes`, default `5`) and heap dumps (`-DumpMinutes`, default `60`, skip with `-NoDumps`) into `<shadow workspace>/logs/soak/<utc-stamp>`.
- `analyze_cake_soak.py` — Summarizes class-histogram growth trends, memory slopes, and room/TPS logs from a soak run directory.

## Quick Start

Start with the player already inside a singleplayer Cake Vault, then run:

```powershell
pwsh -NoProfile -File tools/cma-cake-soak/Invoke-CmaVaultCakeSoak.ps1 -InstanceName "<Prism name>" -Hours 4
python -B tools/cma-cake-soak/analyze_cake_soak.py "<soak output dir>"
```

Full agent workflow: [`.agents/skills/cma-cake-soak/SKILL.md`](../../.agents/skills/cma-cake-soak/SKILL.md).
