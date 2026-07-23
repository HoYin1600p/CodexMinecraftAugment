# CMA Loopback Bridge Protocol

## Status

CMA 0.6.0 implements protocol version 1 over authenticated HTTP/1.1 on IPv4
loopback. The bridge is disabled by default and starts disarmed every time it is
started. WebSocket events and image streaming are not part of this milestone.

The bridge exists inside the Minecraft client. `scripts/cma-cli.ps1` is a
short-lived client; no permanently running companion process is required.

## Security model

- The server binds exactly to `127.0.0.1`, never wildcard or LAN interfaces.
- Every endpoint requires `Authorization: Bearer <token>`.
- A random 256-bit token is generated at `config/cma/bridge-token.txt` when the
  bridge first starts. The token is never printed in chat, status, or logs.
- POSIX systems receive owner-read/write permissions. Windows inherits the ACL of
  the instance's `config/cma` directory.
- State-changing actions require local `/cma bridge arm` after every start.
- Disarming cancels queued/running requests submitted through that transport.
- Multiplayer state-changing actions are independently disabled by default.
- Request body, queue depth, rate, timeout, worker count, and worker backlog are
  bounded.
- Only action names in `ActionCatalog` can execute. The protocol cannot request Java
  reflection, shell commands, or arbitrary file reads.
- `POST /v1/reset` remains available while disarmed so an authenticated controller
  can stop bridge work.

Treat the token like a password. Do not put it directly in a shell command, chat,
source file, screenshot, or agent transcript. Pass its file path to the CLI.

## Enable and operate

Set this in the instance's `config/cma/cma-client.toml` to start automatically:

```toml
[bridge]
enabled = true
```

Alternatively, start it for the current process:

```text
/cma bridge start
```

Local lifecycle commands:

```text
/cma bridge status
/cma bridge start
/cma bridge stop
/cma bridge arm
/cma bridge disarm
/cma bridge token rotate
```

Starting or rotating the token always leaves the bridge disarmed. Token rotation
invalidates the old token and restarts a running listener on the configured port.

## CLI

Set the token path once for the current PowerShell process:

```powershell
$env:CMA_TOKEN_FILE = 'C:\path\to\instance\.minecraft\config\cma\bridge-token.txt'
```

The default base URL is `http://127.0.0.1:47653`. Override it with
`$env:CMA_BASE_URL` or `-BaseUrl` if the configured port differs.

```powershell
.\scripts\cma-cli.ps1 health
.\scripts\cma-cli.ps1 status
.\scripts\cma-cli.ps1 actions
.\scripts\cma-cli.ps1 submit -Action observe.capture -ArgumentsJson '{"reason":"bridge-test"}'
.\scripts\cma-cli.ps1 result -RequestId '<client-request-uuid>'
.\scripts\cma-cli.ps1 results -Limit 20
.\scripts\cma-cli.ps1 cancel -RequestId '<client-request-uuid>'
.\scripts\cma-cli.ps1 reset
```

For a mutating action, arm locally first:

```text
/cma bridge arm
```

```powershell
.\scripts\cma-cli.ps1 submit `
  -Action world.turn `
  -ArgumentsJson '{"yawDelta":45,"pitchDelta":0}' `
  -TimeoutTicks 200
```

The CLI generates `requestId` for submissions unless `-RequestId` is supplied. Keep
that UUID to poll or cancel the request. Reusing the same ID and same request is an
idempotent replay. Reusing it with different content returns HTTP 409.

## HTTP API

All responses are JSON with `protocolVersion: 1`. Connections close after one
response. Chunked request bodies and `Expect: 100-continue` are rejected.

### `GET /v1/health`

Authenticated process-level liveness response.

### `GET /v1/status`

Returns running, armed, multiplayer gate, address, token fingerprint, queue depth,
limits, current action, and read-only action list. It never returns the token.

### `GET /v1/actions`

Returns all strict action names and identifies those accepted while disarmed.

### `POST /v1/actions`

Request:

```json
{
  "protocolVersion": 1,
  "requestId": "3b34b3e7-b6bc-48d1-b780-2cb4e58e18cb",
  "action": "observe.capture",
  "arguments": {
    "reason": "bridge-test"
  },
  "timeoutTicks": 1200
}
```

Unknown top-level fields are rejected. `arguments` is validated by `ActionCatalog`.
Accepted requests return HTTP 202 with both client `requestId` and internal
`cmaRequestId`.

Read-only actions accepted while disarmed are:

- Screenshot and observation capture/status.
- Latest profile report.
- Diagnostics snapshot, bundle, marker, and threads.
- Render status.
- Input bindings, recent events, and conflicts.
- Checkpoint listing and world inspection.
- Wait and assertion actions.

Everything else requires local arming.

### `GET /v1/requests/{requestId}`

Returns submission metadata and current immutable CMA result. HTTP 410 means the
bounded CMA result history evicted the internal result.

### `POST /v1/requests/{requestId}/cancel`

Requests cancellation through `ControlGateway`.

### `GET /v1/results?limit=64`

Returns recent CMA results. Limit is 1 through 256.

### `POST /v1/reset`

Calls gateway cancellation for all queued/active work and releases CMA-owned input
through the existing control service. It is deliberately available while disarmed.

## Status codes

| Code | Meaning |
| --- | --- |
| 200 | Successful query, cancellation, or reset. |
| 202 | Action accepted or idempotently replayed. |
| 400 | Invalid HTTP, JSON, field, argument, query, UUID, or timeout. |
| 401 | Missing or invalid bearer token. |
| 403 | Multiplayer state-changing control is disabled. |
| 404 | Unknown endpoint or client request ID. |
| 405 | Unsupported method. |
| 409 | Reused request ID with different content. |
| 410 | Internal result was evicted. |
| 413 | Request body exceeds configured size. |
| 417 | `Expect` is unsupported. |
| 423 | State-changing action attempted while disarmed. |
| 429 | Rate or queue limit exceeded. |
| 431 | HTTP headers exceed 16 KiB. |
| 500 | Unexpected internal bridge failure. |

## Threading

The accept thread and bounded HTTP workers only parse/authenticate requests, create
typed actions, submit through the thread-safe `ControlGateway`, and read immutable
results. They never read or mutate Minecraft directly. The normal CMA queue starts
and ticks actions on the client thread.

## Current limitations and next milestone

- No WebSocket event stream yet. Poll request results.
- No observation JPEG endpoint yet. On the same machine, consume CMA's correlated
  observation files as documented in the handbook.
- No remote/LAN binding.
- No browser CORS support.
- No persisted idempotency records across Minecraft restarts or token rotation.
- Runtime arming is local-command only by design.
- In-game startup and third-party render-stack behavior still require manual testing.

The next bridge milestone should add authenticated event delivery for request
transitions and observation commits without weakening these limits.
