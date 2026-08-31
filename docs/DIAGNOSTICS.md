# Diagnostics

## Scope

CMA 0.5.0 provides transport-independent diagnostics for the client, JVM, render stack, input stack, and installed mod files. It complements Spark rather than replacing it: Spark attributes Java CPU samples, while CMA records Minecraft state, frame timing, OpenGL bindings, screenshots, configuration, and lifecycle evidence that a CPU profile cannot see.

## Frame And Hitch Monitoring

`FrameMonitor` retains the latest 2,400 frame durations and reports FPS, the most recent and worst frame, median, p95, p99, total frames, and frames at or above 50 ms. A hitch writes a timestamped log marker and may request a correlated observation. Consecutive observations compare a center-scene fingerprint against camera and position changes; two suspicious captures constitute frozen-frame evidence.

Automatic Spark profiling is disabled by default. When enabled, repeated hitches in a ten-second window queue a named timed profile, enforce a cooldown, stop Spark automatically, and wait for its report URL.

## Render Diagnostics

OpenGL state capture occurs only after an explicit diagnostic request or a configured hitch capture. It runs on the render thread and records vendor, renderer, OpenGL/GLSL versions, read/draw framebuffer bindings, program, active texture, read/draw buffers, viewport, blend, depth, cull, scissor, and depth-write state.

CMA intentionally does not call `glGetError` during routine monitoring because doing so would consume renderer error state. It also avoids per-frame OpenGL queries.

The Oculus and Distant Horizons adapters are optional and reflection-isolated. CMA remains loadable when either mod is absent. The adapters use the Iris public API where available and the DH public config API through reflection; unsupported versions return structured failures instead of becoming hard dependencies.

## Diagnostic Bundles

`/cma diagnostics bundle [name]` writes under:

```text
<external-runtime>/diagnostics/<utc-time>-<name>/
```

Bundles contain comprehensive telemetry, loaded mod metadata, every mod JAR filename and SHA-256, a thread dump, latest observation JSON/JPEG, bounded latest-log tail, and allowlisted CMA/Oculus/Iris/Embeddium/Sodium/DH/options/shader-setting files. Shader ZIPs, saves, credentials, arbitrary files, and oversized configuration files are not copied.

`manifest.json` lists every bundle file with its size and SHA-256.

## Input Diagnostics

Input tracing is opt-in. While enabled, CMA records GLFW key/scan/action/modifier values at Forge event priorities `HIGHEST` and `LOWEST`, cancellation state, and every matching Minecraft key mapping. Conflict reports group multiple mappings assigned to the same translated key.

## Lifecycle Marker

`<external-runtime>/session.json` is refreshed every five seconds while the client
ticks. The per-instance external runtime is outside the Minecraft game directory;
see the README for resolution rules. A normal JVM shutdown writes `STOPPED`. A
stale `RUNNING` marker does not prove a crash, but gives the later external
controller evidence of a hard exit or client hang.
