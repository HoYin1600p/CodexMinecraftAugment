# Hardened Four-Pack VRO Benchmark Report

Date: 2026-08-02  
Campaign: `four-pack-vro-20260802-hardened`

## Conclusion

All 40 measured trials passed the hardened acceptance contract. Vault Render
Optimization (VRO) improved average FPS in all four clients and improved every
aggregate 1% low, 0.1% low, p99, p999, and average client-CPU result.

Across the four clients, the unweighted mean improvements were:

- average FPS: 5.35%
- 1% low FPS: 30.66%
- 0.1% low FPS: 35.07%
- p99 frame time: 13.94%
- average client CPU time: 4.49%

The result confirms the earlier campaign. VRO's most dependable value is better
frame consistency and fewer long frames. Third Edition's isolated average-FPS
gain is only 0.70% and its trial-level interval crosses zero, but its 1% low,
0.1% low, p99, p999, and long-frame counts all improved. No VRO source change is
justified by this rerun; `0.3-dev` remains the build-stable candidate.

## Enforced Conditions

- Each client launched through Prism with its saved Java runtime and JVM arguments.
- One Minecraft process ran at a time and remained the foreground client.
- Existing prepared disposable worlds were reused; no generation ran during tests.
- Overworld spectator mode, fixed starting point, and identical generated route.
- Time 6000 (noon), `doDaylightCycle=false`, and fully clear weather.
- Vanilla render distance 32, VSync off, and frame limit 260 (unlimited in 1.18.2).
- Shaders and Distant Horizons rendering disabled during measurement.
- Two unmeasured preload runs and 200 warm-up ticks before each trial.
- Exactly five VRO-enabled and five VRO-disabled trials per client.
- Balanced order: `enabled, disabled, disabled, enabled, enabled, disabled,
  disabled, enabled, disabled, enabled`.
- VHA remained installed and constant in both conditions.
- CMA continuously checked focus, dimension, game mode, time, daylight rule,
  weather, video settings, shader/DH state, render heartbeat, and VH Benchmark
  progress. Invalid or stalled work would abort rather than produce a result.
- Each result required ten completed routes, nonzero frame and CPU samples, valid
  metadata, and a changed scene after a controlled 30-degree camera turn.

Asgard had one brief Windows focus correction. VH Benchmark pauses and restarts an
interrupted trial, the campaign restored focus immediately, and no sustained focus
loss reached CMA's rejection threshold. The correction is retained in the event log.

## Performance Results

Values pool five trials per condition. Higher FPS values are better; lower p99 is
better.

| Client | Avg FPS off | Avg FPS on | Gain | 1% low off/on | p99 ms off/on | CPU gain |
|---|---:|---:|---:|---:|---:|---:|
| Asgard | 156.47 | 171.23 | +9.43% | 46.06 / 63.76 | 15.108 / 11.068 | 8.83% |
| Remastered | 128.57 | 136.29 | +6.00% | 56.11 / 68.60 | 13.933 / 12.062 | 5.73% |
| Third Edition | 191.52 | 192.87 | +0.70% | 66.70 / 77.80 | 11.113 / 10.530 | 1.00% |
| Wolds | 168.78 | 177.67 | +5.27% | 56.19 / 81.64 | 11.475 / 10.290 | 2.38% |

The approximate trial-level 95% intervals for average-FPS difference were +6.80
to +22.71 FPS for Asgard, +3.23 to +12.20 for Remastered, -5.97 to +8.67 for Third
Edition, and -1.30 to +19.08 for Wolds. Third Edition and Wolds therefore should not
be described as independently proven average-FPS gains, despite their positive
pooled means. Their low-FPS and tail-frame improvements remain strong.

## Tail Frames

Counts cover all five trials per condition.

| Client | Frames >16.7 ms off/on | >25 ms off/on | >33.3 ms off/on | >50 ms off/on |
|---|---:|---:|---:|---:|
| Asgard | 180 / 66 | 47 / 20 | 16 / 6 | 0 / 0 |
| Remastered | 69 / 38 | 20 / 8 | 4 / 2 | 0 / 0 |
| Third Edition | 54 / 19 | 15 / 12 | 9 / 6 | 0 / 0 |
| Wolds | 87 / 15 | 42 / 8 | 12 / 3 | 1 / 0 |

VRO reduced frames over 16.7 ms in every pack. This is the clearest practical
result and matches the user's earlier observation that enabled runs feel smoother.

## Garbage Collection

Trial-level values were summed because VH Benchmark 0.2.2 does not aggregate them
into condition rows correctly.

| Client | GC count off/on | GC time off/on |
|---|---:|---:|
| Asgard | 235 / 196 | 1394 / 1204 ms |
| Remastered | 48 / 22 | 304 / 176 ms |
| Third Edition | 33 / 21 | 325 / 246 ms |
| Wolds | 34 / 21 | 441 / 256 ms |

Both GC frequency and time fell with VRO enabled in all four clients. This is
consistent with lower allocation pressure but is not a substitute for a dedicated
allocation profile.

## CMA And Campaign Changes

- Commit `1a4a289`: deterministic benchmark preflight, continuous contamination
  and progress watchdogs, persistent VSync/frame-limit control, graceful world
  disconnect, tool-loss aborts, result validation, visual-liveness testing, and
  complete per-instance mod hash manifests.
- Commit `28ce5e3`: accept a lost disconnect response only when independent process
  or runtime-registry state proves Minecraft left the world or exited.
- Full CMA JAR: `CodexMinecraftAugment-0.12.0.jar`
- CMA SHA-256: `337A1381B55F25572813205A16472B56211F96FCD9246F1D08FD32718C740112`
- VRO SHA-256 in every client:
  `1A632115601A28BA9EE22BF6752B272F439D8B7C0667DAC5D7DCD4364097AF2C`
- VHA SHA-256 in every client:
  `0A80562C4C8558A2173DAE03FBA2B6455BEE667AB641BA714D02284B43269FC7`

No repository was pushed. No live Vaultcrafters instance was modified.

## Evidence

- State: `campaign-runtime/four-pack-vro-20260802-hardened/state.json`
- Events: `campaign-runtime/four-pack-vro-20260802-hardened/events.jsonl`
- Results and compressed raw frames:
  `campaign-runtime/four-pack-vro-20260802-hardened/results/`
- Before/after/liveness observations:
  `campaign-runtime/four-pack-vro-20260802-hardened/observations/`

The active CMA evidence archive additionally retains the campaign runtime, command
transcripts, findings, build/test results, deployment hashes, and this report.
