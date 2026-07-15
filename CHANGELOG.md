# Changelog

## 0.3.0

- Embed the complete Baritone 1.8.6 Forge runtime as an intact nested JAR.
- Pin Baritone source commit `1d090d4292542f855963aa7e3d4bcc9662ac2e11` and verify the vendored runtime SHA-256 during every build.
- Add a conservative, configurable Baritone policy that disables breaking, placing, inventory manipulation, bucket falls, portals, and Baritone chat commands by default.
- Add queued coordinate navigation, stop, policy reload, and status commands through the CMA control API.
- Cancel navigation on timeout, cancellation, logout, death, an opened screen, or a dimension change.
- Include Baritone attribution, provenance, and LGPL-3.0-or-later license text in the source tree and built CMA JAR.
- Record world perception, verified interaction, checkpoints, and closed-loop movement as the next milestone before external transport.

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
