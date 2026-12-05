# Native Plan Acceptance - 2026-08-22

## Scope

This acceptance run exercised CMA 0.15.0-dev in an isolated Forge 1.18.2 Prism test
instance and its disposable singleplayer test world. The workload was intentionally broad and
ran under native in-client plan ownership rather than step-by-step agent control.

The retained workload is
`examples/orchestration/native-ten-minute-acceptance.json`. It contains 116 main
steps and four cleanup steps covering world readiness, state reads, checkpoints,
camera turns, short cardinal movement, inventory and GUI input, mouse-wheel input,
block and entity inspection, recipe lookup, observations, screenshots, Spark,
diagnostics, and cleanup.

## Long Run Result

- Plan ID: `9b67301a-e920-4e60-b4f6-8d4df87ddbc8`
- Runtime: 10 minutes 50.4 seconds
- Step attempts: 120
- Successful steps: 118
- Heartbeats: 302
- Progress events: 3
- Crashes: 0
- Frozen-frame detections: 0
- Checkpoint restoration error: approximately 0.075 blocks

The two failed steps exposed defects that were fixed during this acceptance pass:

1. Spark completed and uploaded, but CMA did not receive the URL because this Spark
   build emits its result through Log4j rather than Forge's chat event.
2. Diagnostic bundle creation used Gson reflection on Java records and
   `java.time.Instant`, then recursively copied its own output through
   `config/cma/diagnostics`.

The long plan deliberately continued after those failures, so the remaining 118
steps and all cleanup operations completed without manual intervention.

## Runtime Snapshot

The final long-run diagnostic capture reported:

- Display mode: fullscreen
- Render distance: 32 chunks
- FPS at capture: 121.279
- Median frame time: 7.819 ms
- 95th percentile frame time: 12.688 ms
- 99th percentile frame time: 15.331 ms
- Retained frame samples: 2,400
- Heap used: approximately 6.82 GiB
- G1 old-generation collections: 0
- Loaded chunks: 3,653
- Entities considered for rendering: 190

The lifetime worst-frame and hitch totals include world startup and diagnostic
capture, so they are not steady-state benchmark values.

## Corrective Verification

The focused regression is retained as
`examples/orchestration/native-acceptance-regression.json`. On the final installed
build, plan `1209b589-afcb-484a-855f-0191bbd2e23f` completed all five main steps and
both cleanup steps in 9.3 seconds.

Verified behavior:

- `#minecraft:logs` tag selectors complete successfully.
- Spark completes and exposes viewer and raw-data URLs.
- Observation capture completes.
- Diagnostic bundle creation completes on Java 24.
- Bundle manifests do not contain credential-like paths.
- Explicit named world selection works with multiple saves present.
- Cold launch waits for the Minecraft window rather than failing when the bridge
  becomes ready before GLFW publishes its handle.

Final Spark verification URL:
`https://spark.lucko.me/<redacted>` (verified reachable during acceptance run)

Final bundle:
`config/cma/diagnostics/20260822-102455-496-native-acceptance-regression`

The bundle manifest contained 32 files and zero paths matching `token`, `password`,
`secret`, or `credential`.

### Reproduce the focused regression

With the CMA bridge running, armed where required, and the token file selected:

```powershell
$env:CMA_TOKEN_FILE = 'C:\path\to\.minecraft\config\cma\bridge-token.txt'
$submitJson = .\scripts\cma-native-plan.ps1 submit `
  -PlanPath '.\examples\orchestration\native-acceptance-regression.json'
$submit = $submitJson | ConvertFrom-Json
$planId = $submit.plan.planId
.\scripts\cma-native-plan.ps1 wait -PlanId $planId
```

The returned ID is `plan.planId`. Acceptance requires terminal state `SUCCEEDED`,
all five main steps and both cleanup steps successful, non-empty Spark
`viewerUrl`/`rawDataUrl`, a completed observation, and a diagnostic bundle whose
manifest contains no credential-like paths. HTTP 400 means the plan was rejected
and must be corrected; it is not a transient execution failure.

## Deferred Work

The unresolved autonomy and verification limits discovered during the broader log
audit remain tracked under `Native Plan Follow-Up Backlog` in `docs/ROADMAP.md`.
They were not hidden or treated as completed by this acceptance pass.
