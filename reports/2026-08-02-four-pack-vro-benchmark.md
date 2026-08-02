# Four-Pack VRO Benchmark Report

Date: 2026-08-02  
Campaign: `four-pack-vro-20260802`

## Conclusion

The Vault Render Optimization (VRO) produced a positive result in all four tested
Vault Hunters clients. Across the four packs, VRO enabled improved average FPS by
5.9% on average, improved 1% lows by 28.1%, improved 0.1% lows by 31.1%, reduced
p99 frame time by 15.0%, and reduced average client CPU time by 5.6%.

The improvement is primarily a frame-consistency improvement rather than only a
higher headline FPS result. Frames longer than 16.7 ms fell substantially in every
pack. No VRO source change is justified by this campaign: the tested `0.3-dev`
build should remain the current candidate.

The user's term `CRM` was interpreted as VRO. No installed mod, local repository,
jar, or command named CRM was found, while the existing automated comparison and
runtime toggle explicitly target VRO.

## Test Controls

- Instances: CMA Asgard, CMA Remastered, CMA Third, and CMA Wolds.
- Minecraft 1.18.2 Forge clients were launched through Prism with their saved Java
  runtimes and JVM arguments.
- Hardware: Intel Core i9-13900K, 96 GiB RAM, NVIDIA RTX 5080, Windows 11.
- Render distance: 32 chunks.
- VSync: off.
- Frame limit: Minecraft's 1.18.2 unlimited value (`260`).
- Minecraft remained the Windows foreground application during every measured run.
- Focus corrections during measured runs: zero in all four clients.
- Test route: automated spectator flight at 12 blocks per second.
- Per client: two unmeasured preload runs, then exactly five VRO-enabled and five
  VRO-disabled trials.
- Trial order: `enabled, disabled, disabled, enabled, enabled, disabled, disabled,
  enabled, disabled, enabled`.
- Time and weather were fixed, and each run started from the same pack-specific
  spawn-relative position.
- Shaders and Distant Horizons were temporarily disabled during measurements to
  isolate the Java/client-render effect of VRO. Their original state was restored.
- VHA remained installed and constant in both conditions.
- Standalone mods superseded by the tested optimization stack remained disabled.

## World Preparation

The original 200-chunk-radius request was reduced during execution because Forge's
generator is serialized and required hours per pack. The final requirement was a
64-chunk radius, twice the 32-chunk test view distance.

| Instance | Prepared chunks | Status |
|---|---:|---|
| Asgard | 160,801 | Original large pass completed before reduction |
| Remastered | 34,542 | Saved after it exceeded the reduced target |
| Third Edition | 16,641 | Reduced 64-chunk-radius target completed |
| Wolds | 16,641 | Reduced 64-chunk-radius target completed |

## Performance Results

Values below are pooled across the five trials in each condition. Higher FPS and
low-FPS values are better; lower p99 frame time is better.

| Instance | Avg FPS off | Avg FPS on | Gain | 1% low off/on | 0.1% low off/on | p99 ms off/on |
|---|---:|---:|---:|---:|---:|---:|
| Asgard | 173.46 | 189.24 | +9.09% | 52.98 / 79.30 | 35.61 / 41.14 | 14.10 / 9.49 |
| Remastered | 136.53 | 144.78 | +6.04% | 56.17 / 72.39 | 33.16 / 44.16 | 13.59 / 11.54 |
| Third Edition | 196.90 | 207.28 | +5.28% | 71.49 / 83.84 | 35.02 / 49.73 | 10.81 / 10.12 |
| Wolds | 173.84 | 179.41 | +3.20% | 74.01 / 86.41 | 36.41 / 48.65 | 10.44 / 9.83 |

Conservative trial-level 95% intervals for the average-FPS difference were
`+7.80 to +23.75` FPS for Asgard, `+4.67 to +11.84` for Remastered, `+4.36 to
+16.42` for Third Edition, and `-1.31 to +12.44` for Wolds. Wolds is the weakest
average-FPS result, but its low-FPS and tail-frame metrics still improved strongly.

## Frame Consistency

The counts below cover all five trials per condition.

| Instance | Frames >16.7 ms off/on | Frames >25 ms off/on | Frames >33.3 ms off/on | Frames >50 ms off/on |
|---|---:|---:|---:|---:|
| Asgard | 146 / 47 | 22 / 11 | 2 / 1 | 0 / 0 |
| Remastered | 75 / 30 | 23 / 4 | 4 / 2 | 0 / 0 |
| Third Edition | 48 / 15 | 19 / 8 | 6 / 5 | 0 / 0 |
| Wolds | 39 / 12 | 19 / 6 | 2 / 2 | 0 / 1 |

No condition produced a frame over 100 ms. Wolds VRO-enabled trial 4 contained
one isolated 74.66 ms frame. Its remaining enabled trials and aggregate p99/p999
metrics were better than disabled, so this is retained as an outlier rather than
evidence of a VRO regression.

## Garbage Collection

The original condition rows incorrectly wrote zero GC totals. Trial-level data was
intact and was used here. VH Benchmark 0.2.3 now aggregates these values correctly.

| Instance | GC count off/on | GC time off/on |
|---|---:|---:|
| Asgard | 126 / 82 | 758 / 575 ms |
| Remastered | 50 / 18 | 295 / 135 ms |
| Third Edition | 29 / 12 | 325 / 158 ms |
| Wolds | 33 / 21 | 376 / 298 ms |

VRO enabled reduced both GC frequency and GC pause time in every pack. This is
consistent with lower allocation pressure, although a dedicated allocation
profile would be required to attribute the reduction to a specific VRO feature.

## Changes Made

CodexMinecraftAugment campaign commits, local only:

- `23303a0` - Fix Prism campaign launch identifiers.
- `6ce7666` - Reduce benchmark pre-generation radius.
- `91cb2fc` - Parse configured pre-generation count.
- `dc1c527` - Use current DH render status field.
- `4f0ef9d` - Preserve case-sensitive benchmark metadata.

VH Benchmark commit, local only:

- `b389725` - Report condition GC metrics accurately.

VH Benchmark was bumped to `0.2.3`. Its clean build and tests passed. The retained
jar is `E:\Git Repo's\vh-benchmark\libs\vh-benchmark-0.2.3.jar`, SHA-256
`01BCDF978CC8A6F71AC7A379A9D35C97CB66824654F82838D0ABBA823372BCB2`.
It was not deployed to any instance after the completed campaign.

No VRO or VHA source changes were made from the benchmark results. No repository
was pushed.

## Artifacts

- Campaign state: `campaign-runtime/four-pack-vro-20260802/state.json`
- Event stream: `campaign-runtime/four-pack-vro-20260802/events.jsonl`
- Per-client result JSON, summary CSV, and compressed frame CSV:
  `campaign-runtime/four-pack-vro-20260802/results/`
- Combined trial analysis:
  `campaign-runtime/four-pack-vro-20260802/analysis/all-trials.csv`
- Combined condition analysis:
  `campaign-runtime/four-pack-vro-20260802/analysis/trial-condition-summary.csv`
- Before/after observations:
  `campaign-runtime/four-pack-vro-20260802/observations/`

## Next Test Layer

The next useful campaign should keep this route and exact-count design but test a
render-stack scenario with shaders and DH enabled. That would measure end-user FPS
under the GPU-heavy configuration rather than isolate VRO's Java-side contribution.
Workload-specific routes near mob farms and inside vault dimensions should be
separate scenarios so their variance does not obscure the baseline comparison.
