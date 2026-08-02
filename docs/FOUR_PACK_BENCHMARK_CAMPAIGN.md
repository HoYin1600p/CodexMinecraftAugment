# Four-Pack VRO Benchmark Campaign

`scripts/benchmark/Invoke-CmaFourPackCampaign.ps1` is the retained runner for the
August 2026 comparison across the Asgard, Remastered, Third Edition, and Wolds CMA
test instances. It is deliberately machine-specific and is not a general release
installer.

## Test Contract

- Launch every client through Prism so its saved Java executable and JVM arguments
  remain authoritative.
- Run one Minecraft client at a time.
- Use the only local world in each instance.
- Reuse the already-prepared disposable test worlds. The hardened rerun does not
  repeat Forge generation; this avoids spending hours generating terrain that the
  fixed route does not use.
- Keep vanilla render distance at 32, VSync off, and the 1.18.2 unlimited FPS value
  of 260.
- Require CMA's bridge to be armed and disconnected from multiplayer.
- Require the target Minecraft window to be the Windows foreground window before
  setup and throughout every measured run. Restore focus immediately if another
  process takes it; VH Benchmark discards and restarts the interrupted trial.
- Temporarily disable shaders and Distant Horizons during measurement to prevent a
  GPU or LOD workload from masking the Java-side VRO comparison. Restore their
  original enabled states after the result is retained.
- Fix spectator mode, noon, clear weather, daylight-cycle state, starting position,
  route, speed, warmup, preload count, and measurement limits.
- Prove setup through `benchmark.preflight`, continuously enforce it inside CMA,
  reject stalled progress or sustained focus loss, and perform a post-run
  scene-change/frozen-frame check.
- Run `compare-exact` with count 5, producing exactly five VRO-enabled and five
  VRO-disabled trials in balanced `ABBA ABBA BA` order.

## Pinned Test Stack

The runner calculates SHA-256 from the built `CodexMinecraftAugment-0.12.0.jar`
and retained `vh-benchmark-0.2.2.jar` at campaign start, then requires those exact
bytes in every client. It requires exactly one active VRO and VHA jar per instance
but does not require the four clients to have identical unrelated mod stacks.
Every active mod JAR name and hash is retained with that instance's deployment
event. Replaced automation jars are renamed in place. No live or main Vaultcrafters
instance is referenced or modified.

## Running And Resuming

Validate paths, worlds, and pinned source artifacts without changing a client:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 -Stage Full -ValidateOnly
```

Run or resume the complete campaign:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 -Stage Full
```

`PreGenerate` and `Benchmark` stages are available for recovery. The hardened
benchmark stage uses the existing prepared worlds. The script stores atomic state
in `campaign-runtime/four-pack-vro-20260802-hardened/state.json`; a
second invocation skips completed work and continues pending instances.

## Retained Evidence

The runtime directory contains:

- `events.jsonl`: launches, actions, focus corrections, generation progress,
  deployment hashes, benchmark outcomes, and errors.
- `pregeneration/<instance>-latest.log`: the Forge generation evidence.
- `observations/<instance>/`: before/after semantic manifests and screenshots.
- `results/<instance>/`: VH Benchmark JSON, summary CSV, compressed frame samples,
  and the corresponding Minecraft log.

The active CMA agent evidence session must separately retain the campaign runtime,
final report, relevant repository commits, and exact command transcript before the
session is closed and archived.

## Failure Rules

The runner stops on ambiguous Minecraft windows, a missing world, hash mismatch,
unsafe bridge state, failed action, failed focus restoration, failed deterministic
preflight, condition drift, stalled progress, wrong VH Benchmark API, non-exact or
incomplete samples, zero frame samples, wrong dimension, contaminated result
metadata, failed post-run scene liveness, missing result files, or a client that
will not disconnect and close cleanly. It does not force-kill clients or silently
reduce the sample count.
