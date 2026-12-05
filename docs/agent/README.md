# CMA Agent Documentation Index (Start Here)

Unified zero-orphan entry index for Codex Minecraft Augment (`0.18.3-dev`, unified `main` branch). The source tree, the running client's live schema (`GET /v1/actions?index=true`), and Git history are authoritative; update matching docs in the same commit as any behavior change.

**Entry card by agent host:**
- **Codex:** Read [`AGENTS.md`](../../AGENTS.md) and use [`.agents/skills/cma-work/SKILL.md`](../../.agents/skills/cma-work/SKILL.md) (start with `Start-CmaWork.ps1`, log commands via `scripts/agent/Invoke-CmaLoggedCommand.ps1`, record events via `Write-CmaAgentEvent.ps1`, finish with `Finish-CmaWork.ps1`).
- **Claude Code:** Read [`CLAUDE.md`](../../CLAUDE.md) and use [`.claude/skills/cma-work/SKILL.md`](../../.claude/skills/cma-work/SKILL.md) (same evidence lifecycle; see [`references/claude-adapter.md`](../../.claude/skills/cma-work/references/claude-adapter.md) for Claude-specific details).
- **External / generic agents (Antigravity, Cursor, Gemini CLI, HTTP/CLI):** Start with [`AGENT_QUICKSTART.md`](AGENT_QUICKSTART.md) and drive `scripts/` or `http://127.0.0.1:<port>/v1/*` directly.

**Navigation rules:**
1. Pick **one** section below and open only the leaf doc needed for your task — **never bulk-load** `docs/` or `docs/handbook/`.
2. Query `GET /v1/actions?index=true` and `GET /v1/actions/{name}` on a running client instead of reading static action tables.
3. For exhaustive contracts, use the chaptered [`CMA_AGENT_HANDBOOK.md`](../../CMA_AGENT_HANDBOOK.md) router (or jump directly to a chapter below). Back to repo overview: [`README.md`](../../README.md).

---

## 1. Setup, Install & Updates

| Need | Document |
| --- | --- |
| External-agent onboarding, prerequisites, shadow workspace (`CMA_CODEX_WORKSPACES_ROOT`), CLI & raw HTTP (`curl`/Python) | [`AGENT_QUICKSTART.md`](AGENT_QUICKSTART.md) |
| Install, first launch, edition build/JDK matrix, embedded Baritone & Linux notes | [`docs/handbook/02-install-and-first-launch.md`](../handbook/02-install-and-first-launch.md) |
| Skill installation, package manifest (`updates/manifest.json`), update workflow & Windows-control gap feed | [`docs/AGENT_SKILL_AND_UPDATES.md`](../AGENT_SKILL_AND_UPDATES.md) · skill `references/updates-and-installation.md` |
| Startup failures, updater window & prelaunch diagnostics | [`STARTUP_DIAGNOSTICS.md`](STARTUP_DIAGNOSTICS.md) |
| Evidence archive retention & rotation policy | [`ARCHIVE_RETENTION.md`](ARCHIVE_RETENTION.md) |
| Published JAR provenance & hash verification | [`JAR_PROVENANCE.md`](../../JAR_PROVENANCE.md) |

## 2. Driving & Observing Clients

| Need | Document |
| --- | --- |
| Authenticated IPv4 loopback HTTP/1.1 bridge protocol v1 (`/v1/status`, `/v1/actions`, `/v1/events`, `/v1/plans`) | [`docs/BRIDGE.md`](../BRIDGE.md) |
| Complete static action catalog (192 root / 117–118 editions, root-vs-edition matrix) & scenario system | [`docs/handbook/06-action-catalog-and-scenarios.md`](../handbook/06-action-catalog-and-scenarios.md) · [`docs/SCENARIOS.md`](../SCENARIOS.md) |
| Lightweight control (`state.full`, `state.chat`, `input.apply`) & autonomous control workflows | [`docs/AGENT_LIGHTWEIGHT_CONTROL.md`](../AGENT_LIGHTWEIGHT_CONTROL.md) · [`docs/AUTONOMOUS_CONTROL.md`](../AUTONOMOUS_CONTROL.md) |
| Prism instance discovery/launch, fast-session runner & multi-client joining (`cma-join.ps1`) | [`docs/PRISM_CONTROL.md`](../PRISM_CONTROL.md) · [`docs/FAST_SESSION.md`](../FAST_SESSION.md) |
| External controller, durable plans & native in-client plans (`cma-native-plan.ps1`) | [`docs/ORCHESTRATION.md`](../ORCHESTRATION.md) · [`docs/handbook/04-external-bridge-and-orchestration.md`](../handbook/04-external-bridge-and-orchestration.md) |
| Local `/cma` in-client commands & command quick index | [`docs/handbook/03-local-commands.md`](../handbook/03-local-commands.md) |
| Observations, screenshots, rendered text, sound/particle probes & world-interaction recipes | [`docs/OBSERVATIONS.md`](../OBSERVATIONS.md) · [`docs/handbook/05-observations-and-world-recipes.md`](../handbook/05-observations-and-world-recipes.md) |
| World aiming, mining, block/entity scans, walking & checkpoints | [`docs/WORLD_INTERACTION.md`](../WORLD_INTERACTION.md) |
| Client/world/render diagnostics, thread dumps, markers & bounded bundles | [`docs/DIAGNOSTICS.md`](../DIAGNOSTICS.md) |
| Practical testing pitfalls (chat capture, ports, window resize, mod screens, headless `suppressMouseGrab`) | [`KNOWN_PITFALLS.md`](KNOWN_PITFALLS.md) |
| Optional Windows MCP companion & gap resolution (only when normal CMA cannot cover the operation) | [`docs/MINECRAFT_CONTROL.md`](../MINECRAFT_CONTROL.md) · [`docs/MINECRAFT_CONTROL_DESIGN.md`](../MINECRAFT_CONTROL_DESIGN.md) · [`COMPANION_GAP_RESOLUTION.md`](COMPANION_GAP_RESOLUTION.md) |
| Skill operational quick references (control, script parameters, GUI/updates, companion/Windows fallback) | `cma-work/references/`: `client-control.md`, `script-parameters.md`, `gui-and-updates.md`, `minecraft-control.md`, `windows-control.md` |

## 3. Scripted, Bulk & Soak Testing + Bundled Tools

| Need | Document / Tool |
| --- | --- |
| Scripted & bulk testing guide (run `mc-check` specs first — never play large test checklists by hand) | [`SCRIPTED_TESTING.md`](SCRIPTED_TESTING.md) |
| Data-driven spec runner (`Invoke-McCheck.ps1`, schema & tests) | [`tools/mc-check/README.md`](../../tools/mc-check/README.md) |
| In-process PowerShell HTTP driver (`CmaDrive.psm1`) | [`tools/cma-drive/README.md`](../../tools/cma-drive/README.md) |
| Standard-library Python Minecraft/Forge log & crash scanner | [`tools/mc-logscan/README.md`](../../tools/mc-logscan/README.md) |
| Offline Python NBT, Anvil region, `level.dat` & comment-preserving JSON config editor | [`tools/mcworld/README.md`](../../tools/mcworld/README.md) |
| 17-target multi-version CMA self-test suite (`1.18.2` through `26.3`) | [`tests/cma-selftest/README.md`](../../tests/cma-selftest/README.md) |
| Modular bulk-testing skills (`cma-bulk-test`, `cma-bulk-spec-author`, `cma-bulk-audit-gate`, `cma-bulk-runner-report`) | Codex: [`cma-bulk-test`](../../.agents/skills/cma-bulk-test/SKILL.md) · [`cma-bulk-spec-author`](../../.agents/skills/cma-bulk-spec-author/SKILL.md) · [`cma-bulk-audit-gate`](../../.agents/skills/cma-bulk-audit-gate/SKILL.md) · [`cma-bulk-runner-report`](../../.agents/skills/cma-bulk-runner-report/SKILL.md) (Claude mirrors under `.claude/skills/`: [`test`](../../.claude/skills/cma-bulk-test/SKILL.md) · [`spec-author`](../../.claude/skills/cma-bulk-spec-author/SKILL.md) · [`audit-gate`](../../.claude/skills/cma-bulk-audit-gate/SKILL.md) · [`runner-report`](../../.claude/skills/cma-bulk-runner-report/SKILL.md)) |
| Vault Hunters Cake Vault multi-hour memory/lag soak workflow & analyzer | Codex: [`.agents/skills/cma-cake-soak/SKILL.md`](../../.agents/skills/cma-cake-soak/SKILL.md) · Claude: [`.claude/skills/cma-cake-soak/SKILL.md`](../../.claude/skills/cma-cake-soak/SKILL.md) (`tools/cma-cake-soak/`) |
| Native in-client plan acceptance run record | [`docs/testing/NATIVE_PLAN_ACCEPTANCE_2026-08-22.md`](../testing/NATIVE_PLAN_ACCEPTANCE_2026-08-22.md) |

## 4. Mod Integrations & Benchmarks

| Need | Document |
| --- | --- |
| ReplayMod Phase 1 & 2 (`replay.*`) and singleplayer/LAN scripted actor scenes (`actor.*`) | [`docs/REPLAYMOD.md`](../REPLAYMOD.md) |
| Vault Hunters (`vault.*`) read/write test aids & one-call portal entry | [`docs/VAULT.md`](../VAULT.md) |
| Sophisticated Storage crafting-upgrade inventory slot adapter | [`SOPHISTICATED_INVENTORY.md`](SOPHISTICATED_INVENTORY.md) |
| Native CMA FPS, chunk, Create & GPU benchmark suite (HTML/CSV reports) | [`docs/NATIVE_BENCHMARK.md`](../NATIVE_BENCHMARK.md) |
| Multi-pack benchmark campaign (Windows) | [`docs/FOUR_PACK_BENCHMARK_CAMPAIGN.md`](../FOUR_PACK_BENCHMARK_CAMPAIGN.md) |
| World-interaction recipes, block scans & mod-integration handbook details | [`docs/handbook/05-observations-and-world-recipes.md`](../handbook/05-observations-and-world-recipes.md) |

## 5. Development, Editions, Architecture & Governance

| Need | Document |
| --- | --- |
| Complete handbook router (all 10 chapters) | [`CMA_AGENT_HANDBOOK.md`](../../CMA_AGENT_HANDBOOK.md) |
| Project identity, canonical scope/capabilities, safety model & player-safety incidents | [`docs/handbook/01-overview-and-safety.md`](../handbook/01-overview-and-safety.md) |
| Supported Minecraft versions, loaders, parity & edition JAR builds | [`EDITIONS.md`](EDITIONS.md) · Edition READMEs: [`1.18.2`](../../editions/minecraft-1.18.2/README.md), [`1.20.1`](../../editions/minecraft-1.20.1/README.md), [`1.21.1`](../../editions/minecraft-1.21.1/README.md), [`1.21.8`](../../editions/minecraft-1.21.8/README.md), [`1.21.9`](../../editions/minecraft-1.21.9/README.md), [`26.1–26.3`](../../editions/minecraft-26.1/README.md) |
| Architecture, transport plan & roadmap | [`docs/ARCHITECTURE.md`](../ARCHITECTURE.md) · [`docs/TRANSPORT.md`](../TRANSPORT.md) · [`docs/ROADMAP.md`](../ROADMAP.md) |
| Diagnostics output contracts, `cma-client.toml` config & runtime file layout | [`docs/handbook/07-diagnostics-config-and-files.md`](../handbook/07-diagnostics-config-and-files.md) |
| Maintainer architecture, build/test/release, troubleshooting & QA recovery | [`docs/handbook/08-architecture-build-and-troubleshooting.md`](../handbook/08-architecture-build-and-troubleshooting.md) · skill `references/repository-work.md` |
| Mandatory agent evidence, concurrency, handoff & capability-gap filing (`Report-CmaWorkflowGap.ps1`) | [`docs/handbook/09-agent-evidence-and-governance.md`](../handbook/09-agent-evidence-and-governance.md) · [`EVIDENCE_CONCURRENCY.md`](EVIDENCE_CONCURRENCY.md) |
| Open-gap batch 1 contracts (`screenEpoch`, gameplay key guard, `-PrepareAutomation`) | [`OPEN_GAPS_BATCH1.md`](OPEN_GAPS_BATCH1.md) |
| Change fingerprints (add a top row per repository change) | [`CHANGE_FINGERPRINTS.md`](CHANGE_FINGERPRINTS.md) |
| Audited inspiration (`Codex Client Control`) & historical release addenda | [`docs/CODEX_CLIENT_CONTROL_AUDIT.md`](../CODEX_CLIENT_CONTROL_AUDIT.md) · [`docs/handbook/10-historical-release-addenda.md`](../handbook/10-historical-release-addenda.md) |

---

## 6. Safety Boundaries

- Normal CMA first (authenticated semantic actions, native plans, repository and Prism scripts); the companion only for a demonstrated gap; Windows control last, with scoped user authority. File any CMA gap or missing verification at once with `scripts/limitations/Report-CmaWorkflowGap.ps1`.
- State-changing actions need local arming; multiplayer mutation needs `allowMultiplayerControl` and is off by default. `screen.connect` accepts only loopback and private-network addresses.
- No arbitrary shell, file or reflection access in the bridge or action catalog; never expose the bridge token or masked/secret text fields (`screen.inspect` redacts masked inputs as `<redacted>`).
- Baritone's destructive capabilities stay off unless explicitly, narrowly enabled and cleaned up.
- Do not modify, launch, stop or update a Prism instance without authorization, never replace the jar of a running client, install only the complete (non-`-slim`) jar, and cleanly close every client the task launched before finishing (`client.quit` / `scripts/cma-instance.ps1 quit` + verify process exit; never force-kill).
- Vault Hunters write aids (`vault.time.*`, `vault.modifier.*`, `vault.objective.complete`, `vault.exit`, `vault.teleport`, `vault.template_cache`) work only in singleplayer worlds.
- Keep all private logs, evidence sessions, captures, reports, and scratch data in the per-repository shadow workspace (`%LOCALAPPDATA%\codex-workspaces` on Windows; `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces` on POSIX; overridable via `CMA_CODEX_WORKSPACES_ROOT`) — never stage or publish them.
