# Transport Plan

## Current State

The mod exposes a Java `ControlGateway`, strict shared `ActionCatalog`, and a `ControlTransport` lifecycle interface, but version `0.5.0` ships no external transport implementation. Local JSON scenarios exercise the same actions the transport will eventually expose.

## Recommended Direction

The likely long-term design is:

1. A loopback-only HTTP/WebSocket server inside CMA.
2. A random per-install authentication token stored under `config/cma` with restrictive file permissions where available.
3. A small repository-owned `cma-cli` program that Codex invokes from a terminal command.
4. HTTP for request/response actions and WebSocket events for progress, logs, screenshots, profile completion, crashes, and world/client state changes.

Codex would not need a permanently running companion program. The CLI would be a short-lived client of the listener hosted by the mod. A file inbox/outbox transport remains a useful fallback because it is simple and survives reconnects, but it is slower and less suitable for interactive controls or streamed diagnostics.

## Required Safety Properties

- Bind only to `127.0.0.1` and `::1` by default.
- Reject unauthenticated requests.
- Start disabled until explicitly enabled in the client config.
- Use request IDs and idempotency keys.
- Enforce request-size, queue-size, and action-duration limits.
- Provide a visible connected/armed state.
- Separate read-only diagnostics from state-changing actions.
- Allow multiplayer control to be disabled independently.
- Cancel active work and release inputs on disconnect, world unload, and client shutdown.
- Never expose arbitrary Java reflection or arbitrary filesystem paths through the protocol.

## Protocol Shape

The eventual wire request should include at least:

```json
{
  "protocolVersion": 1,
  "requestId": "client-generated-uuid",
  "action": "screenshot",
  "arguments": {
    "name": "1200.png"
  },
  "timeoutTicks": 200
}
```

Responses and events should use the same request ID and the statuses already represented by `ControlResult`.
