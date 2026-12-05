# CMA External-Agent & Contributor Quickstart

This standalone guide is for **external contributors and third-party AI agents** — Codex, Claude Code, Antigravity,
Cursor, Gemini CLI, or generic PowerShell, Python, or HTTP agents — operating **Codex Minecraft Augment (CMA)** on
their own machine without any private maintainer setup.

CMA runs on a single unified `main` branch (`0.18.3-dev` root Forge 1.18.2 plus six standalone edition projects under
`editions/`). All Codex (`.agents/skills/*`) and Claude Code (`.claude/skills/*`) skills live side by side on `main`.

---

## 1. Entry-point routing by agent host

| Agent host | Start here | Skill / tooling path |
| --- | --- | --- |
| **Codex** | [`AGENTS.md`](../../AGENTS.md) | Repository-owned `.agents/skills/cma-work`, `.agents/skills/cma-bulk-*`, and `.agents/skills/cma-cake-soak`. Optional user install: `pwsh -NoProfile -File scripts/package/Install-CmaSkill.ps1 -Agent codex` (or `-Agent all`). |
| **Claude Code** | [`CLAUDE.md`](../../CLAUDE.md) | Repository-owned `.claude/skills/cma-work`, `.claude/skills/cma-bulk-*`, and `.claude/skills/cma-cake-soak`. Optional user install: `pwsh -NoProfile -File scripts/package/Install-CmaSkill.ps1 -Agent claude` (or `-Agent all`). |
| **Antigravity, Cursor, Gemini CLI, or generic agents** | This guide + [`docs/agent/README.md`](README.md) | Drive CMA directly via `scripts/` (`cma-instance.ps1`, `cma-fast-session.ps1`, `cma-agent.ps1`, `cma-native-plan.ps1`, `cma-join.ps1`, `cma-cli.ps1`), bundled `tools/` (`mc-check`, `cma-drive`, `mc-logscan`, `mcworld`, `cma-cake-soak`), or raw HTTP against `http://127.0.0.1:<port>/v1/*`. |

Read [`docs/agent/README.md`](README.md) for the full task-to-document index and [`docs/BRIDGE.md`](../BRIDGE.md) for
the complete HTTP/1.1 protocol v1 specification.

---

## 2. Prerequisites

- **PowerShell 7 (`pwsh`)** — required for all `scripts/*.ps1` and `tools/mc-check/` / `tools/cma-drive/` helpers on
  Windows and Linux (macOS is untested and requires passing `-PrismRoot <path>` explicitly and installing `setsid`). Raw
  HTTP agents that talk directly to the loopback bridge only need an HTTP client such as `curl` or Python 3.
- **Python 3** (`3.10+` for the inline `urllib` type annotations below; `3.11+` for `tools/mcworld/`) — required for
  scripted bulk-test spec builders, static linting, `tools/mc-logscan/`, `tools/mcworld/`, `tools/cma-cake-soak/`, the
  multi-version self-test suite (`tests/cma-selftest/`), or standalone `urllib` HTTP clients.
- **Self-contained tooling (`tools/`)** — no external helper repository is needed: `tools/mc-check/`,
  `tools/cma-drive/`, `tools/mc-logscan/`, `tools/mcworld/`, `tools/cma-cake-soak/`, and `tools/tests/` are all bundled
  directly inside this checkout.
- **Prism Launcher** (recommended for multi-version instance management) **or** a Gradle dev-run:
  - `scripts/cma-platform.ps1` auto-detects default Prism roots (`%APPDATA%\PrismLauncher` on Windows;
    `${XDG_DATA_HOME:-$HOME/.local/share}/PrismLauncher` or the Flatpak data root on Linux). Override anytime with
    `-PrismRoot <path>`.
  - On Linux, `scripts/cma-devrun.ps1` manages `<project>/<loader>/run` Gradle dev-run directories (`status`,
    `install`, `launch`, `quit`, `create-world`, `screenshot`, `invoke`). On any OS, you can also run Gradle
    directly and point `scripts/cma-cli.ps1 -BaseUrl ... -TokenFile ...` at the dev-run bridge.
- **JDKs (only needed when building CMA from source)** — set `JAVA_HOME_17`, `JAVA_HOME_21`, and/or `JAVA_HOME_25`
  (or let Gradle provision toolchains into `$GRADLE_USER_HOME/jdks`):
  - **JDK 17**: Forge 1.18.2 root, Fabric 1.18.2, Fabric/Forge 1.20.1.
  - **JDK 21**: Fabric/NeoForge/Forge 1.21.1, Fabric/NeoForge 1.21.8, Fabric/NeoForge 1.21.9 (and minimum Gradle
    runtime JDK for edition builds).
  - **JDK 25**: Fabric/NeoForge/Forge 26.1.2, 26.2, and 26.3.

---

## 3. Set up your shadow workspace (cross-platform portability)

CMA keeps all runtime artifacts, evidence sessions, screenshots, logs, and scratch output **outside** the Git
repository in a per-repository **shadow workspace** (resolved by `scripts/agent/AgentLog.Common.ps1`). Never place
runtime logs, captures, or tokens inside the checkout.

- **Linux / macOS**: defaults automatically to `${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces/<repo-name>`.
- **Windows**: external contributors and agents **should set `CMA_CODEX_WORKSPACES_ROOT`** to an existing local
  directory outside any Git repository (and with no symlinks or junctions in its ancestor path) before running
  repository scripts:

```powershell
# PowerShell (Windows example — create once, then export in your shell/profile)
$workspacesRoot = Join-Path $env:LOCALAPPDATA 'cma-workspaces'
New-Item -ItemType Directory -Path $workspacesRoot -Force | Out-Null
$env:CMA_CODEX_WORKSPACES_ROOT = $workspacesRoot
```

```bash
# POSIX (optional override; defaults to ${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces)
mkdir -p "$HOME/.local/share/cma-workspaces"
export CMA_CODEX_WORKSPACES_ROOT="$HOME/.local/share/cma-workspaces"
```

Additional optional environment variables:

- `CMA_SESSION_CONTEXT`: explicit session key when running multiple concurrent agent sessions against the same checkout
  (Codex's `CODEX_THREAD_ID` and Claude Code's `CLAUDE_CODE_SESSION_ID` are detected automatically; see
  [`docs/agent/EVIDENCE_CONCURRENCY.md`](EVIDENCE_CONCURRENCY.md)).
- `CMA_RUNTIME_ROOT`: optional override for the central per-instance runtime directory (must match in both the
  Minecraft client process and invoking shell when overridden).

---

## 4. Install CMA into a Prism instance

First list your available Prism instances (including folder IDs, Minecraft versions, loaders, installed CMA JARs, and
bridge configs):

```powershell
pwsh -NoProfile -File scripts/cma-instance.ps1 list
```

> Use Prism **folder IDs** (`instanceId`) when display names might collide. Never modify a Prism instance you are not
> authorized to touch, and never replace a mod JAR while that client is running.

### Option A: Install the manifest-verified build automatically (`-Auto`)

Reads `updates/manifest.json` (`mod.editions`), matches the instance's exact Minecraft version and loader, verifies
SHA-256, and backs up any replaced CMA JAR into `mods/.cma-backups/<UTC>/`:

> **Binary-release caveat:** Until the next binary release publishes freshly stamped JARs into `libs/`, `-Auto` installs
> the sequence-28 published JARs — which predate `suppressMouseGrab`, shared `PlayerSafety`/incidents, and `actor.*`,
> and do not yet include `1.20.1`, `1.21.8`, or `1.21.9` builds. Build from source (Option B below, producing Git-stamped
> `+<count>.<sha>` / `.<count>.<sha>` JARs) and install via `-Jar` for the current source feature set.

```powershell
pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod -Instance "<instance-id>" -Auto
```

### Option B: Build from source and install a specific complete JAR (`-Jar`)

- **Forge 1.18.2 (root)**: run `./gradlew clean build --no-daemon` (produces the complete JAR in `build/libs/`).
- **Standalone editions**: run `scripts/cma-edition-build.ps1`:

```powershell
# Inspect all edition profiles, loaders, Java majors, and exact Git-stamped JAR paths:
pwsh -NoProfile -File scripts/cma-edition-build.ps1 -List

# Build one Minecraft version (all loaders or a single loader):
pwsh -NoProfile -File scripts/cma-edition-build.ps1 -MinecraftVersion 1.21.9 -Loader neoforge
```

Install the resulting complete JAR:

```powershell
pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod `
  -Instance "<instance-id>" `
  -Jar "<path-to-complete-jar>"
```

- **Never install `-slim` JARs** (only the complete remapped/bundled JAR).
- **Fabric instances** also require `fabric-api` in `mods/` (CMA does not download dependencies automatically).
- **Rollback**: restore the previous JAR from any backup directory printed by `install-mod`:

```powershell
pwsh -NoProfile -File scripts/cma-instance.ps1 install-mod `
  -Instance "<instance-id>" `
  -Restore "<instance-game-root>/mods/.cma-backups/<UTC>"
```

---

## 5. Enable, configure, and arm the loopback bridge

### Safety defaults (by design)

- **Loopback only**: binds strictly to IPv4 `127.0.0.1` (never wildcard or LAN interfaces).
- **Random 256-bit Bearer token**: created at `<gameRoot>/config/cma/bridge-token.txt` on first bridge start
  (owner-only permissions on POSIX; never printed in chat, status, or logs).
- **Disabled and disarmed by default**: the bridge does not listen until enabled, and every start begins **disarmed**
  (read-only queries succeed; mutating actions return HTTP `423` until armed locally via `/cma bridge arm` or
  explicitly opted in via `autoArmOnStart = true` on isolated test instances).
- **Multiplayer control off by default**: `allowMultiplayerControl = false` blocks mutating actions on remote servers
  (HTTP `403`).

### Configure via `cma-instance.ps1` (recommended)

Choose a dedicated port in `1024..65535` (below the OS ephemeral range, e.g., `47653`, and unique per simultaneously
running instance):

```powershell
pwsh -NoProfile -File scripts/cma-instance.ps1 configure-bridge `
  -Instance "<instance-id>" `
  -BridgePort 47653 `
  -AutoArmOnStart true `
  -SuppressMouseGrab true
```

Or edit `<gameRoot>/config/cma/cma-client.toml` directly:

```toml
[bridge]
enabled = true
port = 47653
autoArmOnStart = true
allowMultiplayerControl = false
suppressMouseGrab = true
```

- **`suppressMouseGrab = true`** (also overridable via JVM arg `-Dcma.suppressMouseGrab=true|false`) prevents hidden
  or background automation clients from calling native OS cursor grabbing/warping (`GLFW_CURSOR_DISABLED` /
  `glfwSetCursorPos` / SDL relative mouse mode), so your desktop mouse cursor is never trapped in a hidden window.
- **`autoArmOnStart = true`** should be enabled **only** on dedicated, isolated automation/test instances — keep it
  `false` on ordinary or shared gameplay instances and arm manually in-game with `/cma bridge arm`.
- Local in-game commands: `/cma bridge status`, `/cma bridge start`, `/cma bridge stop`, `/cma bridge arm`,
  `/cma bridge disarm`, `/cma bridge token rotate`.
- To disable the bridge again: `scripts/cma-instance.ps1 configure-bridge -Instance "<instance-id>" -DisableBridge`.

---

## 6. Discover live capabilities (the running client is authoritative)

Action sets differ between root Forge 1.18.2 and the standalone editions:

| Target | Actions | Highlights |
| --- | --- | --- |
| **Root Forge 1.18.2** (`0.18.3-dev`) | **192** | Full catalog: base harness plus Baritone, JEI, shaders, Distant Horizons, Spark/benchmarks, defense, ReplayMod (`replay.*`, `actor.*`), Vault Hunters (`vault.*`), `clipboard.*`, `world.inspect.box` |
| **Editions 1.18.2 / 1.20.1 / 1.21.1 / 1.21.8 / 1.21.9** (`0.2.4+<mc>`) | **117** | Base harness + edition-only `wait.chunks` + shared PlayerSafety/`IncidentTracker` |
| **Edition 26.1.2 / 26.2 / 26.3** (`0.2.5+<mc>`) | **118** | Base harness + `wait.chunks` + `ui.hover` (SDL3 input backend on `26.3`) |

Always query the **running client** rather than guessing action names or argument types:

- **Compact action index**: `GET /v1/actions?index=true` (names, categories, `readOnly`, required argument names,
  summaries).
- **Single action schema**: `GET /v1/actions/{action}` (exact types, bounds, defaults, enum values).
- **Live client & player status**: `GET /v1/status` (running/armed/multiplayer gate, queue depth, current action,
  `player` safety snapshot, `latestIncidentSequence`, `recentIncidents`, `screenEpoch`).
- **PowerShell goal-filtered guide**:

```powershell
pwsh -NoProfile -File scripts/cma-agent.ps1 guide -InstanceName "<instance-id>" -Goal "inspect block"
```

---

## 7. End-to-end control: PowerShell CLI vs. raw HTTP

### A. PowerShell CLI workflow

```powershell
# 1. Launch and enter a world (existing world, new flat creative world, or -MenuOnly)
pwsh -NoProfile -File scripts/cma-fast-session.ps1 ready `
  -InstanceName "<instance-id>" `
  -CreateWorldName "CMA Quickstart" `
  -CreateWorldOptionsJson '{"gameMode":"creative","cheats":true,"worldType":"flat"}'

# 2. Verify authenticated bridge health, armed state, and lifecycle phase
pwsh -NoProfile -File scripts/cma-bridge-ready.ps1 -InstanceName "<instance-id>"

# 3. Read compact full state (player, safety fields, screen, inventory, chat cursor, tab list)
pwsh -NoProfile -File scripts/cma-agent.ps1 state -InstanceName "<instance-id>"

# 4. Run a single semantic action (submits, waits, returns terminal JSON + incidents)
pwsh -NoProfile -File scripts/cma-agent.ps1 do `
  -InstanceName "<instance-id>" `
  -Action world.inspect.block `
  -ArgumentsJson '{"x":0,"y":-60,"z":0}'

# 5. Batch slash commands in-client via a native plan (much faster than one action per turn)
pwsh -NoProfile -File scripts/cma-native-plan.ps1 commands `
  -InstanceName "<instance-id>" `
  -File "./setup-commands.txt"

# 6. Join multiple running clients to a local/private server sequentially with stagger
pwsh -NoProfile -File scripts/cma-join.ps1 `
  -InstanceName "ClientA,ClientB" `
  -Address "127.0.0.1:25565" `
  -StaggerSeconds 15 `
  -TimeoutSeconds 180

# 7. Cleanly quit every client you launched and verify exit
pwsh -NoProfile -File scripts/cma-instance.ps1 quit -Instance "<instance-id>"
```

### B. Minimal raw HTTP (`curl` and Python `urllib`) for non-PowerShell agents

Every endpoint is under `/v1/` on `http://127.0.0.1:<port>` and requires `Authorization: Bearer <token>`. Always read
the token directly from `<gameRoot>/config/cma/bridge-token.txt` without echoing it to stdout or logs.

#### `curl` (POSIX shell)

```bash
BASE_URL="http://127.0.0.1:47653"
TOKEN_FILE="/path/to/instance/.minecraft/config/cma/bridge-token.txt"
AUTH_HEADER="Authorization: Bearer $(tr -d '\r\n' < "$TOKEN_FILE")"

# 1. Status & compact action index
curl -fsS -H "$AUTH_HEADER" "$BASE_URL/v1/status"
curl -fsS -H "$AUTH_HEADER" "$BASE_URL/v1/actions?index=true"

# 2. Submit an action (returns HTTP 202)
REQ_ID="$(python3 -c 'import uuid; print(uuid.uuid4())')"
curl -fsS -X POST "$BASE_URL/v1/actions" \
  -H "$AUTH_HEADER" \
  -H "Content-Type: application/json" \
  -d "{\"protocolVersion\":1,\"requestId\":\"$REQ_ID\",\"action\":\"state.full\",\"arguments\":{\"afterSequence\":0,\"chatLimit\":25},\"timeoutTicks\":200}"

# 3. Long-poll for the terminal result (SUCCEEDED / FAILED / CANCELLED)
curl -fsS -H "$AUTH_HEADER" "$BASE_URL/v1/requests/$REQ_ID?waitMillis=5000"
```

#### Python 3 (`urllib.request`, zero third-party packages)

```python
import json, pathlib, urllib.request, uuid

BASE_URL = "http://127.0.0.1:47653"
TOKEN = pathlib.Path("/path/to/instance/.minecraft/config/cma/bridge-token.txt").read_text(encoding="utf-8").strip()
HEADERS = {"Authorization": f"Bearer {TOKEN}", "Accept": "application/json"}

def req(method: str, path: str, payload: dict | None = None) -> dict:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = dict(HEADERS)
    if data is not None:
        headers["Content-Type"] = "application/json; charset=utf-8"
    r = urllib.request.Request(BASE_URL + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))

status = req("GET", "/v1/status")
print("running:", status.get("running"), "armed:", status.get("armed"))

request_id = str(uuid.uuid4())
req("POST", "/v1/actions", {
    "protocolVersion": 1,
    "requestId": request_id,
    "action": "agent.context",
    "arguments": {},
    "timeoutTicks": 200,
})

while True:
    result = req("GET", f"/v1/requests/{request_id}?waitMillis=5000")
    if result.get("status") in {"SUCCEEDED", "FAILED", "CANCELLED"}:
        print("status:", result["status"], "incidents:", result.get("incidents", []))
        break
```

> Note: CMA rejects chunked transfer encoding and `Expect: 100-continue`. Always send a standard `Content-Length` JSON
> body (as `urllib.request` with `bytes` and `curl -d` do by default).

---

## 8. Evidence sessions (for CMA repository contributors)

Agents developing or testing CMA itself use the evidence workflow (`scripts/agent/`):

- **Codex / Claude Code skill users**: run `Start-CmaWork.ps1` at the start, route shell commands through
  `scripts/agent/Invoke-CmaLoggedCommand.ps1`, record non-shell sources/edits/decisions via
  `scripts/agent/Write-CmaAgentEvent.ps1`, and close with `Finish-CmaWork.ps1` (`-GapReview`, `-ClientDisposition`).
- **Other agents contributing to this repo**: use `scripts/agent/Start-CmaAgentSession.ps1`,
  `Invoke-CmaLoggedCommand.ps1`, `Write-CmaAgentEvent.ps1`, `Add-CmaAgentArtifact.ps1`, and
  `Close-CmaAgentSession.ps1` directly (with `CMA_CODEX_WORKSPACES_ROOT` set as shown in Section 3).

---

## 9. Scripted testing, bulk suites & bundled tools

Never click through a large in-game test checklist one action per model turn (15–30 s/action). Run scripted
`mc-check` specs first (~1–2 s/action) using the runner bundled directly in this repository:

- **Bundled tools under `tools/`** (100% self-contained — no external repo required):
  - [`tools/mc-check/`](../../tools/mc-check/README.md) — data-driven `Invoke-McCheck.ps1` spec runner, schema, and helpers (`tools/tests/mc-check.tests.ps1`).
  - [`tools/cma-drive/`](../../tools/cma-drive/README.md) — `CmaDrive.psm1` in-process PowerShell HTTP driver (`Connect-Cma`, `Invoke-CmaAction`, `Wait-CmaWorld`, `Stop-CmaClient`, offline `selftest.ps1`).
  - [`tools/mc-logscan/`](../../tools/mc-logscan/README.md) — standard-library Python Minecraft/Forge log & crash scanner (`tools/tests/test_mc_logscan.py`).
  - [`tools/mcworld/`](../../tools/mcworld/README.md) — offline Python NBT, Anvil region, `level.dat`, and comment-preserving JSON config inspector/editor (`tools/tests/test_mcworld*.py`).
  - `tools/cma-cake-soak/` — Vault Hunters Cake Vault memory/lag soak runner (`Invoke-CmaVaultCakeSoak.ps1`) and class-histogram analyzer (`analyze_cake_soak.py`).
- **Full scripted-testing guide**: [`docs/agent/SCRIPTED_TESTING.md`](SCRIPTED_TESTING.md).
- **Bundled repo-scoped skills** (available identically under `.agents/skills/` and `.claude/skills/`):
  - `cma-bulk-test` — orchestration and `scripts/Test-BulkInstances.ps1` preflight.
  - `cma-bulk-spec-author` — `targets.json` + modular batch builders, version matrix, and `scripts/cma_check_common.py`.
  - `cma-bulk-audit-gate` — zero-client-time static lint (`scripts/lint_mc_check_specs.py`) and `-WhatIf` dry runs.
  - `cma-bulk-runner-report` — persistent-client runner (`scripts/Invoke-BulkTarget.ps1`) and sanitized reporter
    (`scripts/report_lib.py`).
  - `cma-cake-soak` — multi-hour Vault Hunters Cake Vault memory, stability, and lag soak workflow.
- **Built-in 17-target CMA self-test suite**: [`tests/cma-selftest/README.md`](../../tests/cma-selftest/README.md)
  (covers `1.18.2`, `1.20.1`, `1.21.1`, `1.21.8`, `1.21.9`, `26.2`, and `26.3` across Fabric, Forge, and NeoForge).

---

## 10. Mandatory safety & clean-shutdown checklist

Before finishing any session that launched or controlled Minecraft:

1. **Clean shutdown & verified exit**: always stop every client your task launched or used via
   `pwsh -NoProfile -File scripts/cma-instance.ps1 quit -Instance "<instance-id>"` (or `POST /v1/actions` with
   `client.quit`) and verify the JVM process actually exited. **Never force-kill** a Minecraft JVM (the only exception
   is the explicit opt-in `scripts/cma-instance.ps1 stop -ForceAfterShutdownSeconds <n>` when `latest.log` confirms
   shutdown completed and native exit handlers hung).
2. **Never leak tokens or masked secrets**: never print, log, commit, or paste `config/cma/bridge-token.txt` into
   commands, transcripts, or screenshots. Never try to extract or log masked/secret GUI text fields (`screen.inspect`
   deliberately returns `<redacted>`).
3. **Respect instance authorization**: never modify, launch, stop, or install mods into a Prism instance without
   authorization. Never overwrite a JAR while the client is running, and never install a `-slim` JAR.
4. **Preserve bridge boundaries**: keep the bridge bound to `127.0.0.1`, keep `allowMultiplayerControl = false` unless
   explicitly authorized for a local/private server, keep `autoArmOnStart = false` on ordinary/shared instances, and
   never add arbitrary shell, file, or reflection capabilities.
5. **Keep the repository clean**: keep all logs, evidence, screenshots, and scratch files in your shadow workspace
   (`CMA_CODEX_WORKSPACES_ROOT`), never inside the Git working tree.
