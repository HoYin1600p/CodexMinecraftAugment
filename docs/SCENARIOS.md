# Local Scenarios

## Files

Scenario JSON files live under:

```text
config/cma/scenarios/
```

CMA creates `render-lifecycle-example.json` on first launch. Scenario filenames are restricted to letters, numbers, dots, dashes, and underscores; files are limited to 1 MB and 512 combined action/cleanup steps.

## Format

```json
{
  "schemaVersion": 1,
  "name": "shader-toggle-test",
  "stopOnFailure": true,
  "restoreState": true,
  "steps": [
    {"action":"wait.world", "args":{"timeoutTicks":1200}},
    {"action":"shader.set", "args":{"enabled":true}},
    {"action":"wait.stable_frames", "args":{"maximumMilliseconds":50,"consecutiveFrames":20,"timeoutTicks":1200}},
    {"action":"observe.capture", "args":{"reason":"shader_enabled"}},
    {"action":"assert.not_frozen"}
  ],
  "cleanup": [
    {"action":"key.release_all"}
  ]
}
```

Each step has an action, optional label, argument object, and optional `continueOnFailure`. Cleanup steps always continue so one cleanup failure does not suppress the remaining cleanup operations.

`restoreState` captures shader and DH enablement, camera rotation, fullscreen state, window size, HUD visibility, and vanilla render distance. CMA restores those values and releases controlled inputs after success, failure, or cancellation. Server-owned time, weather, dimension, and player position are not changed implicitly; scenarios can use explicit commands or checkpoints when appropriate permissions exist.

## Commands

```text
/cma scenario list
/cma scenario actions
/cma scenario validate <filename>
/cma scenario run <filename>
```

The final control result contains every step status, message, elapsed time, returned data, cleanup status, restoration errors, and overall failure count. Scenario actions execute through the same `ControlAction` boundary used by local commands and the authenticated loopback transport.

## Autonomous Benchmarks

When VH Benchmark 0.2.1 or newer is installed, scenarios and external plans can use `benchmark.status`, `benchmark.configure`, `benchmark.run`, and `benchmark.abort`. VH Benchmark 0.2.2 or newer additionally supports `compare-exact`, where `count` is the exact number of trials per condition. `benchmark.run` waits for the exact run completion sequence and returns the written result path. Cancellation and timeout abort the benchmark, while `disableAfter` defaults to `true` so its recorder becomes dormant again.

The complete external example is `examples/orchestration/vro-benchmark-matrix.json`. Benchmark result JSON, CSV, gzip, and HTML files are available through CMA's authenticated `benchmarks` artifact category.
