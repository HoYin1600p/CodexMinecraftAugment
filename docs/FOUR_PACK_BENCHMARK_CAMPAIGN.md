# Multi-Pack Benchmark Campaign Runner

`scripts/benchmark/Invoke-CmaFourPackCampaign.ps1` is a Windows-only, manifest-driven
runner for repeatable multi-pack benchmark campaigns across local Prism test
instances. It depends on Win32 window focus and companion/process APIs and refuses
to start on other platforms.

## Campaign Manifest

Pass a JSON manifest via `-ManifestPath`. Each instance entry must specify a unique
`key`, `launchName`, `worldDirectory`, integer `port` (`1-65535`), and 3-element
integer `spawn` `[x, y, z]`.

```json
{
  "campaignId": "example-campaign",
  "profilePrefix": "campaign",
  "requiredModPatterns": ["*example-render-mod*.jar"],
  "setupCommands": [],
  "instances": [
    {
      "key": "pack-a",
      "name": "Pack A",
      "launchName": "CMA Pack A",
      "worldDirectory": "BenchmarkWorld",
      "port": 47621,
      "spawn": [0, 64, 0]
    }
  ]
}
```

Optional top-level manifest keys:
- `cmaJar` / `cmaSha256`: explicit CMA JAR path (relative to repo root or absolute) and optional expected SHA-256. When omitted (and `-CmaJar` is not passed), the runner resolves the root Forge CMA JAR pinned in `updates/manifest.json` (`mod.jarPath`) and verifies its recorded `mod.sha256`.
- `benchmarkJar` / `benchmarkSha256` / `benchmarkJarPattern`: optional external benchmark mod JAR to deploy and verify across instances.
- `requiredModPatterns`: optional glob patterns requiring exactly one matching JAR per instance `mods/` directory.
- `setupCommands`: optional commands run before preflight (e.g. `["/vro compare off"]` when using `-FlightOnly` with an optional VRO comparison build). Per-instance `setupCommands` are also supported.
- `generationChunks`: optional expected pre-generation chunk count (default `16641`).

Optional per-instance manifest keys:
- `gameRoot`: explicit path to the instance's game directory (overriding Prism auto-discovery).
- `gameSubdir`: subdirectory name under the instance folder (`minecraft` or `.minecraft`).
- `setupCommands`: instance-specific commands executed after top-level `setupCommands` before preflight.

Optional CLI parameters:
- `-PrismRoot <path>`: override the resolved Prism data directory (also passed to Prism via `--dir`).
- `-PrismLauncherPath <path>`: explicit path to `prismlauncher.exe`.
- `-CampaignId <id>`: label for the campaign runtime directory under `<shadow-workspace>/logs/campaign-runtime/<CampaignId>` when `-RuntimeDirectory` is not passed.

## Test Contract

- Launch every client through Prism with `--dir <resolvedPrismRoot> --launch <launchName>`
  so the chosen Prism data directory, Java executable, and JVM arguments remain authoritative.
- Run one Minecraft client at a time.
- Use the configured disposable test world (`saves/<worldDirectory>/level.dat`) in each instance.
- Reuse already-prepared disposable test worlds during the `Benchmark` stage instead of
  regenerating terrain that the fixed route does not use.
- Keep vanilla render distance at 32, VSync off, and the 1.18.2 unlimited FPS value
  of 260.
- Require CMA's bridge to be armed and disconnected from multiplayer.
- Require the target Minecraft window to be the Windows foreground window before
  setup and throughout every measured run. Restore focus immediately if another
  process takes it; CMA discards and restarts the interrupted trial.
- Temporarily disable shaders and Distant Horizons during measurement unless
  `-ShadersEnabled` is requested, and restore their original enabled states after
  retaining results.
- Fix spectator mode, noon, clear weather, daylight-cycle state, starting position,
  route, speed, warmup, preload count, and measurement limits.
- Label every benchmark chart and comparison table with the Java distribution and
  version, custom JVM argument profile (or explicitly `none`), and measured trial count.
  Retain the exact JVM argument string and Prism configuration used for the run.
- Prove setup through `benchmark.preflight`, continuously enforce it inside CMA,
  reject stalled progress or sustained focus loss, and perform a post-run
  scene-change/frozen-frame check.
- In default `compare-exact` mode, require `TrialsPerCondition` enabled trials and
  `TrialsPerCondition` disabled trials (default `5`, up to `20` per condition) when an
  optional comparison-capable render mod (such as VRO) is installed.

## Pinned Test Stack

By default the runner resolves the CMA JAR from `updates/manifest.json` and verifies
its recorded SHA-256 before changing any client; `-CmaJar` (or manifest `cmaJar`)
overrides it with an explicit file verified by SHA-256. An optional user-supplied
`-BenchmarkJar` (or manifest `benchmarkJar`) is verified and deployed the same way.
When `requiredModPatterns` are configured in the manifest, each instance must contain
exactly one matching active JAR per pattern. Every active mod JAR name and hash is
retained with that instance's deployment event. Replaced automation jars are renamed
in place. No unconfigured or primary gameplay instance is referenced or modified.

## Running And Resuming

Validate manifest schema, instance keys, ports, spawn coordinates, worlds, Prism root,
and pinned source artifacts without creating runtime state or changing any client:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 `
  -ManifestPath .\path\to\campaign-manifest.json `
  -Stage Full `
  -ValidateOnly
```

Run or resume the complete campaign:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 `
  -ManifestPath .\path\to\campaign-manifest.json `
  -Stage Full
```

Select one or more configured instances with `-InstanceKeys`, and set the exact
sample count per condition with `-TrialsPerCondition`. Example single-pack run:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 `
  -ManifestPath .\path\to\campaign-manifest.json `
  -Stage Full `
  -CampaignId pack-a `
  -InstanceKeys pack-a `
  -TrialsPerCondition 10
```

For JVM, driver, or graphics-setting tuning where a single condition is measured
without enabled/disabled toggling, add `-FlightOnly` (alias `-EnabledOnly`). The
runner uses CMA's native single-condition `flight` mode, verifies exact trial count
(`TrialsPerCondition`), deterministic video/focus metadata, and trial completeness,
and runs any configured manifest/instance `setupCommands` (such as `/vro compare off`
when holding a render mod in a fixed state). Note that `-FlightOnly` does not assert
third-party mod-specific optimization flags in trial metadata — use `compare-exact`
when paired enabled/disabled verification is required:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 `
  -ManifestPath .\path\to\campaign-manifest.json `
  -Stage Benchmark `
  -CampaignId jvm-candidate `
  -InstanceKeys pack-a `
  -TrialsPerCondition 3 `
  -FlightOnly
```

(Passing `-CampaignId` stores runtime state under `<shadow-workspace>/logs/campaign-runtime/<CampaignId>`; pass `-RuntimeDirectory <external-path>` only when directing output to another external directory outside the Git repository.)

Add `-ShadersEnabled` when the candidate must be measured with the configured
Oculus shader pack active. The runner enables shaders before preflight, rejects
results that record an off or unknown shader pack, and restores the instance's
original shader state afterward. Distant Horizons remains disabled to isolate
the 32-chunk near renderer unless a future campaign explicitly changes that
contract.

Configured instance keys are defined in the campaign manifest. An unknown key,
duplicate key, invalid port, invalid spawn triple, or missing world is rejected
before any output directory is created or any client is changed.

`PreGenerate` and `Benchmark` stages are available for recovery. The hardened
benchmark stage uses the existing prepared worlds. The script stores atomic state
(`state.json`, `schemaVersion: 2`) with a `resumeFingerprint` binding the manifest SHA-256,
Prism root, selected targets, artifact hashes, and run mode under the selected runtime
directory; resuming with matching inputs skips completed work, while a mismatch is
rejected instead of reusing stale state (pass a distinct `-RuntimeDirectory` or
`-CampaignId`). Each benchmark attempt records a unique `benchmarkAttemptId` and tracks
post-run teardown via `cleanup_pending` so interrupted runs recover cleanly. If the
matching client and bridge are already open, the benchmark stage resumes that client
after verifying its bridge address and confirming the active world matches `folderId`
(backed by Win32 byte-range verification on `session.lock`).

## Retained Evidence

The runtime directory (defaulting to `<shadow-workspace>/logs/campaign-runtime/<CampaignId>`) contains:

- `state.json`: atomic campaign resume state (`schemaVersion: 2`), `resumeFingerprint`,
  per-instance `benchmarkAttemptId`, and `cleanup_pending` recovery tracking.
- `events.jsonl`: launches, actions, focus corrections, generation progress,
  deployment hashes, benchmark outcomes, and errors.
- `pregeneration/<instance>-latest.log`: the Forge generation evidence.
- `observations/<instance>/`: before/after semantic manifests and screenshots.
- `results/<instance>/`: CMA benchmark HTML report, JSON, summary CSV, compressed frame samples,
  and the corresponding Minecraft log (`latest-<attemptId>.log` written immutably per attempt
  and published atomically to `latest.log` on completion).

The active CMA agent evidence session must separately retain the campaign runtime,
final report, relevant repository commits, and exact command transcript before the
session is closed and archived.

## Failure Rules

The runner stops on ambiguous Minecraft windows, a missing world, hash mismatch,
unsafe bridge state, failed action, failed focus restoration, failed deterministic
preflight, condition drift, stalled progress, missing native CMA benchmark API, non-exact or
incomplete samples, zero frame samples, wrong dimension, contaminated result
metadata, failed post-run scene liveness, missing result files, or a client that
will not disconnect and close cleanly. It does not force-kill clients or silently
reduce the sample count.
