# Changelog

## 0.2.0

- Add semantic screen and widget observations with stable element IDs.
- Add event-driven, explicit, post-action, and heartbeat framebuffer captures.
- Add atomic `latest.json`/`latest.jpg` output with image hashes and correlated frame IDs.
- Add bounded timestamped observation history and capture performance metrics.
- Add stale-safe element clicking by observation frame and element ID.
- Keep framebuffer readback on the render thread while moving conversion, JPEG encoding, hashing, and I/O to a bounded worker.

## 0.1.0

- Scaffold Forge 1.18.2 / Forge 40.3.11 client-only mod.
- Add transport-neutral queued control API and structured results.
- Add messaging, command, movement, view, key, screen, screenshot, Spark, wait, and diagnostics actions.
- Add cancellation, emergency input reset, audit logging, and local `/cma` development commands.
- Document the external transport and scenario-engine direction.
