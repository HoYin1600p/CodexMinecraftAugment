# Native CMA benchmark suite

CMA contains a dormant spectator benchmark suite. It replaces the former optional
VH Benchmark mod; do not install a separate benchmark JAR. The instrumentation does
not sample, poll, or move the player while no benchmark is active.

## Profiles

Use separate profiles instead of one score that hides unlike bottlenecks:

- `render-sweep`: near, medium, and horizon orbits around the current workload,
  including fixed-position camera turns. This isolates view distance, translucent
  layers, particles, entities, block entities, and Create rendering.
- `warm-streaming`: repeated one-way/return traversal through already-generated
  terrain. Preload runs are mandatory so this measures client/server chunk streaming,
  lighting updates, meshing, upload, readiness, and unloading rather than generation.
- `cold-generation`: a single one-way pass into untouched terrain. It requires zero
  preload runs and an explicit `worldSnapshotId`; compare only equivalent cloned
  snapshots. A route is no longer cold after the first pass.
- `boundary-churn`: a figure-eight near a stable chunk boundary to repeatedly load
  and unload fringe chunks.
- `create-simulation`: a stationary simulation hold followed by near and high
  orbits. Run it separately for `stopped`, `kinetic`, `belts`, `fluids`,
  `contraptions`, `trains`, and `mixed` declared factory states.
- `mixed-worst-case`: combined factory, chunk, entity/particle, horizon, and
  translucent passes. Use it as a final stress test, not as the only diagnosis.

Legacy `flight`, VRO `compare`/`compare-exact`, custom `route`, and Spark-backed
`diagnose` modes remain available. Spark is a separate diagnostic replay and is
never included in a scored trial because profiler overhead changes the workload.

## Controlled load ladders

`benchmark.configure` changes session-only settings. In addition to `speed`,
`preloadRuns`, `warmupTicks`, `maxTrialTicks`, `compareCycles`, `frameCsv`,
`forceSpectator`, and `reportScreenshots`, it accepts:

- `speedLadder`: bounded speed steps such as `[12,24,48,96]`;
- `renderDistanceLadder`: bounded vanilla render-distance steps;
- `factoryState`: the declared Create workload state;
- `worldSnapshotId`: a stable cloned-world/snapshot identity;
- `hitchThresholdMs` and `maxHitches`: spatial hitch capture controls;
- `baselineFile`: an exact prior JSON filename, without directory components;
- `independentVariables`: up to 16 exact `modJarFingerprints/<filename>`,
  `configFingerprints/<relative-path>`, or `activeMods/<mod-id>` entries allowed to
  differ. Requires `baselineFile`; wildcard and whole-environment exemptions are rejected.

CMA applies speed and render-distance ladder steps automatically and restores the
original render distance afterward. Factory complexity and item, particle, or entity
density are world workloads, not synthetic CMA spawns. Prepare repeatable workload
states, declare the selected state, and compare only matching states and snapshots.
VRO comparison modes reject ladders because their ABBA ordering has a different
statistical purpose.

## Telemetry

Measured frame data includes frame-start intervals, client render CPU duration,
nonblocking OpenGL elapsed-time query results when supported, percentiles, 1% and
0.1% lows, standard deviation, confidence intervals, and hitch thresholds. Per-
segment results retain phase, route endpoints, frame/CPU/GPU statistics, and hitches.

Lightweight mixins count inbound/outbound packets; chunk packet receipt and client
processing time; forgotten chunks and light updates; mesh scheduling; upload queue
and completion; render-ready chunks; client tick time; solid/translucent render time;
and entity, block-entity, and particle render time. One-second samples add:

- heap, client-thread allocation rate, and GC deltas;
- loaded/rendered chunks and mesh/upload/free-buffer queue depths;
- entity, particle, block-entity, and coarse Create workload counters;
- integrated-server MSPT/TPS;
- process/system CPU, virtual memory, and NVX VRAM when the platform exposes them;
- route segment/phase, speed, position, yaw/pitch, biome, and declared factory state.

The report's capability table explicitly marks unavailable measurements. CMA does
not invent network-byte, disk-throughput, GPU-utilization, Flywheel-instance, or
server chunk disk-read/generation timing when those counters are not reliable.

## Determinism and recovery

Use `benchmark.preflight` before a run. Default guards require overworld spectator
mode, noon with daylight cycle disabled, clear weather, render distance 32, VSync
off, an unlimited-equivalent frame cap, focused Minecraft, disabled shaders/DH, and
a live render heartbeat.

Run metadata captures the route hash, Minecraft/Forge/Java/OS and JVM details,
window/OpenGL/render stack, server type, selected packs, active mods, mod/config
fingerprints, world identity/seed where available, snapshot identity, ladders, and
factory state. If focus is lost or a GUI opens, CMA discards the contaminated series,
waits for stability, and restarts the affected phase. Completion, cancellation,
emergency reset, and logout restore player state, render distance, and VRO state.

## Results

Results are written under `<external-runtime>/instances/<instance-key>/benchmarks/`:

- `<timestamp>-<profile>-report.html`: self-contained report with findings,
  comparison summaries, confidence intervals, SVG graphs, a combined load timeline,
  per-segment tables, a spatial hitch/camera map, deep telemetry tables, screenshots,
  capability coverage, reproducibility metadata, and artifact links;
- `<timestamp>-<profile>.json`: the complete structured result;
- `<timestamp>-<profile>-summary.csv`: condition and trial summary rows;
- `<timestamp>-<profile>-frames.csv.gz`: optional raw frame, CPU, and GPU samples;
- `<timestamp>-<profile>-telemetry.csv.gz`: one-second telemetry spreadsheet;
- `<timestamp>-<profile>-screenshot-<n>.jpg`: bounded images captured only during
  unmeasured preload/warmup phases;
- `summary.csv`: append-only cross-run summary.

Baseline matching requires the same profile, mode, route, cache classification,
factory state, snapshot, settings, and measured mod/render/JVM environment. Findings
use deterministic thresholds and cautious "bottleneck candidate" wording; telemetry
correlation is evidence, not an automatic root-cause claim. Download approved files
through the authenticated `benchmarks` artifact category.

## Validity and isolation (0.17.2-dev)

A successful run requires `valid=true`, every requested route completed, and rendered
samples in every trial. Reaching `maxTrialTicks` without finishing the route is a
failure, not a fixed-duration success. Invalid/legacy-unverified results cannot be
baselines or produce VRO gain/regression comparisons; raw partial evidence remains.
Planned render distance is checked during each ladder step, and original settings
are checked after restoration. Focus recovery counts against the action deadline.

Cold-generation requires exactly one expanded trial and an integrated-server clone.
Each clone directory is claimed once in an external registry before measurement;
interruption or failed preparation does not make it reusable. Create a fresh clone
directory for every cold pass. Snapshot identity is declared provenance, not proof
of actual terrain generation; server generation timing remains unavailable.

CMA temporarily suppresses routine observations, automatic hitch profiling and
defense ticks. Owned setup screenshots must drain before measurement. User settings
are not rewritten. Existing Spark sessions must stop before starting a run. Only
`diagnose` owns Spark during its measurement, and those results remain diagnostic.

GPU queries carry frame IDs. Skipped/pending samples are blank in frame CSVs, never
shifted onto another CPU frame. Confidence intervals use the actual Student-t
degrees of freedom. Trial `instrumentation.availability` distinguishes observed
hooks from `not_observed` (no events or unavailable/replaced hooks); do not infer
measured zero cost from absence. File hashing and final aggregation/report generation
run on a background worker; `preparing`/`writing` are nonterminal states. The run
fails explicitly at 500,000 total retained/discarded frames or 250,000 in a trial
instead of silently truncating samples or exhausting memory.

Automatic baseline matching stays strict. An explicit baseline with declared file/mod
differences verifies every remaining environment field and reports the actual changed
entries. Hardware, JVM, world, workload, route and rendering differences remain blockers.
