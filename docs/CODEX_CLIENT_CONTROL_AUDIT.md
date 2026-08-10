# Codex Client Control audit

## Source and license

Codex Client Control was audited from
<https://github.com/q761070659/Codex-Client-Control> at commit
`ad88f3397d0029ae5d26371225183db3bd52df65`. Its Modrinth page is
<https://modrinth.com/mod/codex-client-control>.

The Modrinth metadata says `LGPL-3.0-or-later`, but the source repository ships
the full GNU GPL version 3 license and GitHub identifies the repository as
GPL-3.0. CMA conservatively treats GPL-3.0 as controlling and is licensed under
GPL-3.0.

## Capability comparison

Codex Client Control provides an authenticated loopback HTTP/WebSocket service,
player movement and view control, GUI inspection and clicks, inventory/container
inspection, chat history, player-list state, screenshots, sequences, managed
actions, fake players, and an optional server plugin.

CMA already provides the larger Forge 1.18.2 testing surface: authenticated and
versioned HTTP, reconnectable cursor-based long polling, semantic observations,
bounded diagnostics, render-stack adapters, Spark integration, world inspection
and verified interaction, Baritone navigation, recipes, defense, durable plans,
scenario assertions, Prism lifecycle control, and benchmark automation.

## Adopted behavior

- `input.apply` batches key state, camera orientation, and hotbar selection into
  one queued client-thread action. Every key is resolved before state changes,
  avoiding partial application when a key name is invalid.
- `state.chat` provides a 256-entry incoming-chat ring with sequence cursors and
  bounded results.
- `state.players` reads the current tab-list records.
- `state.full` combines compact agent context, full synchronized inventory,
  bounded chat, player list, and CMA-controlled key state without framebuffer
  capture.

These implementations use CMA's existing action queue, authentication, safety
gates, schemas, audit logs, and cancellation behavior. They are not copies of
the upstream transport implementation.

## Deferred behavior

- A second WebSocket server is deferred. CMA's persistent controller and bounded
  long polling already preserve reconnectable delivery without adding another
  socket parser, thread model, or security surface.
- Fake-player spawning is deferred because it has a substantially larger
  compatibility and lifecycle risk on modded Forge 1.18.2.
- The server plugin and LAN bot are outside CMA's client-side testing scope.
- Unversioned convenience endpoints are intentionally rejected in favor of
  CMA's strict authenticated `/v1` API and machine-readable action schemas.
