# Minecraft Control companion gap resolution (2026-09-27)

Covers private companion reports bf503780, d8b5e760, ca57f85c and 8f1d0929. The
isolated contract tests in `companion/MinecraftControl.Tests` use a fake loopback
bridge, a unique private-store fixture (so the broker pipe name cannot collide) and
an in-process broker. They never touch a real client or an existing broker.

## bf503780: JsonObject failure before job_intent

**Defect fixed.** `minecraft_act.arguments` and `minecraft_run.plan` were bound as
`JsonElement` with an unconstrained schema. A client could send a JSON-encoded string
or an array, and `Broker` then called `AsObject()`, which threw a generic
`InvalidOperationException`. That exception was filed as a failure gap carrying the
runtime's type-conversion text.

- The MCP input schema now declares both parameters as `{"type":"object","additionalProperties":true}`
  and marks them required (`MinecraftTools.RequireObjectParameters`, applied through the
  shared `Program.AddMcp`). Nested objects and arrays inside the object are preserved.
- The tool methods reject a non-object value with an `invalid_arguments` result before
  any pipe call.
- `Broker` checks the shape before the session gate, bridge reads, `job_intent` and gap
  filing (`OptionalObject`/`RequiredObject`). The pipe handler and the `rpc` adapter use
  the same checks. Strings are never parsed and shapes are never coerced.
- Malformed integer, epoch and boolean fields now return `invalid_arguments` instead of
  generic cast failures.
- For compatibility, the lower-level broker still treats an omitted `act.arguments`
  as an empty object. The MCP tool requires the field. Explicit null and other
  non-object values are rejected on both routes.

## d8b5e760: generic InvalidOperationException during stale broker startup

**Defect fixed.** `PipeClient` already rejected a broker from a different build, but
`Program.Main` reduced that rejection to the exception type name. Now it throws
`CompanionSetupException`, whose codes and recovery text are fixed and allowlisted
(`broker_build_mismatch`, `broker_unavailable`), and `Main` prints only those. The
adapter still refuses a mismatched build and stops no process. The old broker still
exits naturally when idle.

## ca57f85c and 8f1d0929: image MIME and HTTP 400 uncertainty

**Confirmed routes (no route change).** `BridgeClient.Image` uses only the routes
`LoopbackHttpTransport` serves:

- `/v1/observations/latest/image` returns a JPEG with the `X-CMA-Frame-ID` and
  `X-CMA-Image-SHA256` headers.
- `/v1/artifacts?category=.&limit=512` returns the artifact index.
- `/v1/artifacts/{id}` returns an indexed artifact with its stored content type and no
  frame header.

The MIME type is derived from the magic bytes. The tests cover the JPEG and PNG MIME
types, correlating a capture job's frame ID with the latest image, the index-then-ID
path for PNGs, refusing an unindexed image without guessing a route, and rejecting a
SHA-256 mismatch.

**Hardened:**

- The MCP image block is now built from the protocol JSON shape, so the wire `data` is
  exactly the broker's base64. SDK 2.2.0 documents `ImageContentBlock.Data` as
  base64-encoded UTF-8 bytes, distinct from `DecodedData`. The previous decoded-byte
  assignment therefore violated the SDK contract. Actual MCP wire tests now verify
  exact JPEG and PNG base64 data. This fixes a confirmed serialization defect, but
  does not prove it caused every previously reported HTTP 400.
- A frame ID is now published only after the integrity and MIME checks pass.

**Java contract verified:** `BridgeArtifactStore` registers `observations` under
the runtime observation-history directory and derives IDs with uppercase SHA-256
hex. This matches the companion's index lookup and ID validation.

Independent .NET 10 validation passed all 47 isolated contract checks, including
real MCP binding and wire serialization. No live client or existing broker was used.
