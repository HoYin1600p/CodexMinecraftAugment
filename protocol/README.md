# CMA Protocol v1 Golden Schemas

Offline, golden-tested specifications for CMA's IPv4 loopback (`127.0.0.1`) HTTP/1.1 protocol v1. **At runtime, `GET /v1/actions` on the running Minecraft client is always authoritative**; these files power offline CLI/MCP discovery (`cma actions list --offline`) and Gradle drift checks.

## Files

- `manifest.json` — Index of schema profiles, loaders, Java versions, and action counts across all editions.
- `endpoints.json` — Loopback HTTP routes, Bearer auth (`Authorization: Bearer <token>`), auth-before-rate-limit enforcement (240 POST/min), arming (`POST /v1/auth/arm|disarm`), and `allowMultiplayerControl` safety gates.
- `actions-root-1.18.2.json` — Root Forge `1.18.2` catalog (**193** actions: core + Baritone including `baritone.status`, Vault Hunters, Spark, shaders, DH, JEI, ReplayMod, benchmarks, leases).
- `actions-1.18.2-fabric.json` (**128**), `actions-1.19.2.json` / `1.20.1` / `1.20.4` / `1.20.6` / `1.21.1` / `1.21.4` / `1.21.8` / `1.21.9` (**128**), `actions-26.1.json` (**129**, covering `26.1.2`, `26.2`, `26.3`, `26.4`, and `26.4.1`) — Multi-loader edition catalogs (all include native benchmarks and embedded pure-Java Baritone actions).

## Regenerating Golden Schemas

```powershell
# Root Forge 1.18.2
.\gradlew.bat test --tests com.hoyin1600p.cma.transport.ActionSchemaGoldenTest -Dcma.updateSchemas=true --no-daemon --parallel --max-workers=16
```
