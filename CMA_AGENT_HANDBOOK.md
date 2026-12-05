# Codex Minecraft Augment Agent Handbook

This exhaustive operating reference for Codex Minecraft Augment (CMA) consists of
this thin chapter router plus the 10 focused chapters under `docs/handbook/`.
Agents start with the repository-owned `cma-work` skill and open only the single
chapter needed for their task; reading all chapters is reserved for an explicit audit.

The source code remains the final authority when this document and an
implementation detail disagree. Any such disagreement is a documentation bug and
must be corrected in the same commit as the implementation.

## Project Identity

| Item | Value |
| --- | --- |
| Full name | Codex Minecraft Augment |
| Short name | CMA |
| Current version | `0.18.3-dev` |
| Mod ID | `cma` |
| Minecraft | `1.18.2` (root build); editions also target `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.1.2`, `26.2`, `26.3` |
| Forge | `40.3.11` or a compatible newer Forge 40 release (root build) |
| Editions | Fabric 1.18.2; Fabric, Forge 1.20.1; Fabric, NeoForge, Forge 1.21.1; Fabric, NeoForge 1.21.8; Fabric, NeoForge 1.21.9; Fabric, NeoForge, Forge 26.1.2/26.2/26.3 (`editions/`) |
| Java target | Java 17 bytecode (root); editions use Java 17, 21 or 25 per profile |
| Logical side | Client only |
| Complete artifact | `libs/CodexMinecraftAugment-0.18.3-dev.jar` |
| Main command | `/cma` |

## How to Use This Handbook

- **Open only the chapter for your task** from the routing table below; do not read all 10 chapters unless performing an explicit documentation audit.
- **Query the live schema on a running client** in two requests: `GET /v1/actions?index=true` returns action names, summaries, and required argument names (192 actions on Forge 1.18.2 root; 117–118 actions on standalone editions), and `GET /v1/actions/{name}` (or `scripts/cma-cli.ps1 schema -Action <name> -InstanceName '<name>'`) returns exact argument bounds and defaults (`scripts/cma-cli.ps1 actions` fetches the full catalog).
- **Related entry points**: [Unified Agent Documentation Index](docs/agent/README.md) · [Repository README](README.md) · [External Agent Quickstart](docs/agent/AGENT_QUICKSTART.md).

## Chapters

| # | Chapter | Sections & Topics | Open When You Need... |
| --- | --- | --- | --- |
| 01 | [Overview, Scope, Safety & Mental Model](docs/handbook/01-overview-and-safety.md) | §1, §2, §3, §5, Player safety & incidents, full capability inventory | Project identity, authority/safety model, request lifecycle, `PlayerSafety` / `IncidentTracker` / `teleport.safe` rules |
| 02 | [Install, Editions & First Launch](docs/handbook/02-install-and-first-launch.md) | §4, Quick Start, Platform matrix, Editions, Embedded Baritone, Build, Workflow helpers, Linux compatibility | Prerequisites (JDK/Python/Prism), root & edition builds/installs, `configure-bridge`, `-Auto` caveats, Linux setup |
| 03 | [Local In-Client Commands](docs/handbook/03-local-commands.md) | §6.0 Command quick index, §6.1–§6.17 | Full `/cma` command syntax (queue, input, UI, observations, Baritone, world, Spark, benchmarks, diagnostics, shaders/DH, scenarios) |
| 04 | [External Bridge & Orchestration](docs/handbook/04-external-bridge-and-orchestration.md) | §6.18–§6.22 (`6.20 Native in-client plans`, `6.20b`, `6.21`, `6.22`) | Bridge lifecycle/arming, `cma-cli.ps1`, `cma-controller.ps1`, native plans, durable orchestration, fast sessions, `prism-codex.ps1`, `cma-instance.ps1` |
| 05 | [Observations, World Recipes & Mod Integrations](docs/handbook/05-observations-and-world-recipes.md) | §7, §8, Box scans & synthetic modifiers, Vault Hunters, ReplayMod, Actors | Observation contract, world recipes, `world.inspect.box`, synthetic modifiers, `vault.*`, `replay.*`, `actor.*` |
| 06 | [Action Catalog & Scenarios](docs/handbook/06-action-catalog-and-scenarios.md) | §9 (§9.1–§9.7, **§9.5 Complete 192-action catalog**), Root vs Editions action areas | Exact action names, arguments, defaults, edition availability, scenario JSON schema, state restoration, benchmark workflow |
| 07 | [Diagnostics, Config & Runtime Files](docs/handbook/07-diagnostics-config-and-files.md) | §10, §11, §16, Runtime Files & Observation Schema v4 | Frame/JVM/GL diagnostics, bundles, `cma-client.toml` keys/defaults, bridge boundary, shadow-workspace runtime layout |
| 08 | [Architecture, Build & Troubleshooting](docs/handbook/08-architecture-build-and-troubleshooting.md) | §12, §13, §14, §15, QA recovery & shutdown | Package map, threading/extension rules, build/test/release procedure, troubleshooting, QA recovery, known limitations |
| 09 | [Agent Evidence & Governance](docs/handbook/09-agent-evidence-and-governance.md) | §17, §18, §19, Skill 1.4.5 limitation filing | Handoff checklist, mandatory evidence session lifecycle & archives, skill/package update policy, mandatory workflow-gap filing |
| 10 | [Historical Release Addenda](docs/handbook/10-historical-release-addenda.md) | §20 (`0.18.2-dev` workflow-gap repairs), Unreleased `0.17.1`–`0.17.4` notes | Historical runtime additions (`client.quit`, JEI, semantic menu actions, audit hardening, held-hover capture, `0.18.2-dev` repairs) |
