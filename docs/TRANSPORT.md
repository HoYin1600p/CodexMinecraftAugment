# Transport Plan

## Current State

Version `0.6.0` implements protocol-v1 authenticated HTTP on `127.0.0.1` and ships a
repository-owned PowerShell CLI. Requests enter the existing Java `ControlGateway`
through the strict shared `ActionCatalog`; transport workers never access Minecraft
directly. See [Bridge protocol](BRIDGE.md) for the wire contract and operation.

## Implemented Direction

The likely long-term design is:

1. A loopback-only HTTP server inside CMA.
2. A random per-install authentication token stored under `config/cma` with restrictive file permissions where available.
3. A small repository-owned `cma-cli` program that Codex invokes from a terminal command.
4. HTTP for request/response actions.

Codex does not need a permanently running companion program. The CLI is a
short-lived client of the listener hosted by the mod. WebSocket events for progress,
observation commits, profile completion, and lifecycle state are the next transport
milestone. A file inbox/outbox transport remains a possible fallback but is not
implemented.

## Required Safety Properties

- Bind only to `127.0.0.1`.
- Reject unauthenticated requests.
- Start disabled in config and disarmed at runtime.
- Use request IDs and idempotency keys.
- Enforce request-size, queue-size, and action-duration limits.
- Provide a visible connected/armed state.
- Separate read-only diagnostics from state-changing actions.
- Allow multiplayer control to be disabled independently.
- Cancel active work and release inputs on disconnect, world unload, and client shutdown.
- Never expose arbitrary Java reflection or arbitrary filesystem paths through the protocol.

## Protocol Shape

The implemented wire request is:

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
