# Bundled CMA Tools

Self-contained verification, automation, and log/world helpers layered on top of CMA. Read only the tool README you need:

| Tool | Purpose | README |
| --- | --- | --- |
| `mc-check` | Data-driven JSON spec runner (`Invoke-McCheck.ps1`) for repeatable in-game checks, screenshots, and log assertions | [`mc-check/README.md`](mc-check/README.md) |
| `cma-drive` | Compact interactive/scripted session driver over CMA actions | [`cma-drive/README.md`](cma-drive/README.md) |
| `mc-logscan` | Structured Minecraft `latest.log` and crash-report error scanner/grouper | [`mc-logscan/README.md`](mc-logscan/README.md) |
| `mcworld` | Offline world save inspection and setup helpers | [`mcworld/README.md`](mcworld/README.md) |
| `cma-cake-soak` | Long-running Vault Hunters Cake Vault memory, GC, and TPS soak harness + analyzer | [`cma-cake-soak/README.md`](cma-cake-soak/README.md) |

## Tests (No Client Needed)

```powershell
python -B -W error::ResourceWarning -m unittest discover -s tools/tests -p "test_*.py"
pwsh -NoProfile -File tools/tests/mc-check.tests.ps1
```
