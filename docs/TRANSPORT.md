# Transport Plan

## Current State

Version `0.7.0` implements protocol-v1 authenticated HTTP on `127.0.0.1`, a
repository-owned CLI, and a persistent controller. Requests enter the existing Java
`ControlGateway` through the strict shared `ActionCatalog`; transport workers never
access Minecraft directly. See [Bridge protocol](BRIDGE.md) for the wire contract
and operation.

## Implemented Direction

The likely long-term design is:

1. A loopback-only HTTP server inside CMA.
2. A random per-install authentication token stored under `config/cma` with restrictive file permissions where available.
3. A small repository-owned `cma-cli` program for one-shot operations.
4. HTTP for request/response actions.
5. Bounded cursor-based event long polling for reconnectable near-real-time state.
6. A persistent controller that retains an inbox, responses, events, observations,
   and its resume cursor.

The controller is optional. Codex can continue using the short-lived CLI, or run
`cma-controller.ps1` when continuous event and observation retention is useful. The
controller's file inbox is implemented as a durable local handoff, but all Minecraft
work still enters the normal Java action queue.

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

Responses and events use the same request ID and statuses represented by
`ControlResult`. Completed events contain bounded summaries and result keys; large
result data remains available through the result endpoint.
