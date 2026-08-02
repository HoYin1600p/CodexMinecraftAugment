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
- Pre-generate exactly `16641` chunks, a 129-by-129 area centered on the recorded
  world spawn and therefore a 64-chunk radius in every horizontal direction. This
  prepares twice the 32-chunk benchmark view distance without spending hours on
  unused outer terrain.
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
- Run `compare-exact` with count 5, producing exactly five VRO-enabled and five
  VRO-disabled trials in balanced `ABBA ABBA BA` order.

## Pinned Test Stack

The runner refuses to operate when either automation artifact differs from its
recorded SHA-256:

- `CodexMinecraftAugment-0.9.3.jar`:
  `8E1835631D1B8FE8B76AC5279AB0F505FEFE548376E33E2A4C228DCADA9E5BAF`
- `vh-benchmark-0.2.2.jar`:
  `692407CF44E8EEAE009FEACA5BCDE3F590F6DC2A05C8FBEBA5D0499588F2FB61`

It also requires exactly one active `vault_render_optimization.0.3-dev.jar` and
`VH-Accelerator-1.0.8.jar` in every instance. Replaced CMA and VH Benchmark jars are
renamed in place with a `.disabled-cma-campaign-20260802` suffix. No live or main
Vaultcrafters instance is referenced or modified.

## Running And Resuming

Validate paths, worlds, and pinned source artifacts without changing a client:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 -Stage Full -ValidateOnly
```

Run or resume the complete campaign:

```powershell
.\scripts\benchmark\Invoke-CmaFourPackCampaign.ps1 -Stage Full
```

`PreGenerate` and `Benchmark` stages are available for recovery. The benchmark
stage refuses to run until all four pre-generation states are complete. The script
stores atomic state in `campaign-runtime/four-pack-vro-20260802/state.json`; a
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
unsafe bridge state, failed action, failed focus restoration, incomplete generation,
wrong VH Benchmark API, non-exact sample counts, missing result files, or a client
that will not close cleanly. It does not force-kill clients and does not silently
reduce the generation radius or sample count.
