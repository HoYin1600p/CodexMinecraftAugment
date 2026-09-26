# Minecraft Control: companion and agent workflow

Status: approved design, 2026-09-09; implementation candidate in progress.
See [implementation status](MINECRAFT_CONTROL.md) for actual built/tested coverage.
The remaining sections retain the design and acceptance targets.
This document does not authorize deployment, world changes or desktop operations.
The candidate package is CMA 0.18.0-dev / skill 1.5.0 / companion 0.1.0.

## 1. Product contract

Agents should operate one selected Minecraft instance while the user continues
using other applications. Minimize desktop control; retain it as a visible,
scoped last resort. Do not promise universal compatibility or minimized rendering.

The external companion owns tools, sessions, preview and workflow. CMA remains the
in-game adapter for virtual input, semantic inspection and native plans. Neither
the companion nor its skill is compiled into the mod JAR. Keep everything in this
repository; a dedicated Prism UI tool is deferred.

Background functional work must not steal foreground focus, move/capture the host
cursor, inject host keys, alter the system clipboard, suppress another application's
input or capture unrelated windows. Supported desktop escalation is an exception
to these defaults, never an automatic fallback hidden inside an action.

Existing building blocks: authenticated loopback bridge; serial ControlGateway;
authorization revocation; native plans/events; semantic inventory/JEI/screens;
render-owned hover capture; registered private artifacts and mandatory gap reports.
Current focus metadata and foreground wrappers do NOT prove background safety.

## 2. Software and ownership

```text
Codex chat -> local MCP adapter -> per-user Minecraft Control broker
                                     |-- optional local preview / Take Over UI
                                     |-- instance registry and capability cache
                                     |-- private evidence and gap reporter
                                     |-- single-window capture backend
                                     `-> authenticated CMA HTTP bridge
                                           -> client-owned control lease
                                           -> virtual input / Screen adapters
                                           -> native plans / telemetry / artifacts

Broker escalation request -> agent + user authorization -> desktop tool (last resort)
Future launcher interface -> existing Prism scripts now; dedicated UI tool later
```

Proposed implementation: C# on .NET 10 LTS, official MCP C# SDK, Windows x64
self-contained distribution. Pin SDK/dependency versions during implementation,
ship dependency notices and checksums, and measure cold start before optimizing it.
Use HttpClient for CMA, Windows Graphics Capture for selected-HWND observation,
and a small optional WPF control/preview window. No browser or video server required.
No assumption that Codex can embed an arbitrary native window; a future host UI
integration is optional. ARM64 and other operating systems are later targets.

One broker per OS user, launched hidden on demand, not an elevated Windows service.
Each Codex connection gets a small STDIO MCP adapter. Adapters connect to the broker
through a local-only named pipe restricted to that user. Do not log to STDOUT.
The same executable may provide `mcp`, `broker`, `status`, and `ui` modes.
No separate model/API key is needed: Codex chooses the tool calls.

Keep policy, transport and capture backends separate so capture failures do not
stop semantic reads and a future launcher adapter does not inherit game authority.
Existing PowerShell is reused for setup/discovery/reporting, not spawned per input.
No general shell, arbitrary URL, filesystem or reflection operation is exposed.

## 3. Identity, authority and concurrency

Bind a session to registered instance identity + process ID/start time + bridge
boot nonce + world/dimension epoch; associate HWND only after process verification.
Titles are display labels, never identity. HWND/PID reuse and process restart must
invalidate old attachment. Wrong or ambiguous instances require selection.

At attach, validate local registry paths, authenticate the bridge, read runtime
version/capabilities and cache by boot nonce/schema hash. Never trust a discovery
file alone. Keep tokens inside broker memory/protected local files, never tool
arguments, results, URLs or reports. Existing arming/multiplayer gates remain.
The broker is not a security boundary against another malicious same-user process.

The mod is the final arbiter: one mutating owner per instance, multiple bounded
readers. A lease contains owner/session ID, nonce, mode, allowed capabilities and
monotonic expiry. Check it on the client thread at admission, execution and renewal.
All mutation paths, including old CLI/scenario callers, must participate or be
rejected while an exclusive owner exists. A broker-only lock is insufficient.
Native plans acquire subordinate job ownership, not a competing independent lock.

Initial timings to validate: renew every 2 seconds during a bounded active job;
expire after 10 seconds without renewal; release an idle control session after
120 seconds with no active job (30 seconds proved shorter than ordinary agent turns). A connected MCP process alone must not sustain
indefinite held input. Primitive holds last at most 2 seconds; longer movement is
a bounded native plan. No automatic re-arming or cross-world lease resurrection.

Disarm, logout, disconnect, emergency reset, broker failure and lease expiry stop
new mutations and neutralize owned input before any subsequent action executes.
Cleanup retains narrowly scoped ownership until verified or explicitly failed;
it cannot authorize unrelated gameplay. Lifecycle save/quit can finish its own
bounded cleanup, preserving the current revocation exception. A hung JVM cannot
acknowledge cleanup: report unknown, never force-kill automatically.

## 4. In-game background input

Add an opt-in `background_control` capability, not global focus spoofing.
An InputOwnership service arbitrates physical input, virtual input, navigation,
screen interactions and user takeover on the client thread.

- Virtual keyboard: logical key mappings plus scoped key-code press/release/text
  events for custom screens. Per-lease state, deadlines and neutralization on exit.
- Virtual pointer: independent GUI coordinates, movement, hover, button down/up,
  double-click, scroll and bounded drag paths; coordinates never warp the OS cursor.
- Modifiers: lease-scoped Shift/Control/Alt state during event dispatch AND render.
  In exclusive background mode, unrelated physical modifiers must not leak into
  the game. The current additive SyntheticScreenModifiers implementation alone
  does not provide that isolation.
- Mouse-look: bounded camera deltas/absolute views on the game thread, not native
  cursor capture. Preserve normal game sensitivity where the requested action
  models relative input; record which mode was used.
- Screen routing: Forge pre/normal/post events, explicit press/release ordering,
  widget text replacement without clipboard access, and fresh target guards.
- Public mod APIs first; optional typed/versioned adapters for unusual screens,
  JEI and supported key-polling paths. Native GLFW polling outside these adapters
  remains an explicit compatibility gap, not a reason to inject arbitrary code.

Audit Minecraft lost-focus behavior, key resets, cursor-grab calls and pause rules.
Override only the behavior owned by the active background lease. Keep required
render/client ticks alive; do not fake the OS foreground window. Set any necessary
pause-on-focus-loss preference session-locally with compare-and-restore: preserve
later user edits. Recover an interrupted settings lease on next authorized attach.

Human physical input delivered to the game window requests takeover; typing in
another application must not. A tray/preview Take Over button and Minecraft's
emergency control release are independent escape routes. Stop virtual events first,
cancel the job, then acknowledge release; normal takeover should neutralize input
within one healthy client tick after receipt. No global keylogger or global input
blocker. Taking over must not resume automation without a new explicit claim.

## 5. Observation and visual verification

Use structured game state by default. Capture pixels for actual visual assertions
or unknown UI, not on every poll. Each observation carries boot/world/screen epochs,
frame sequence, monotonic capture time, screen class, GUI scale, client dimensions,
cursor position, target fingerprint and capture source.

Backend order: CMA framebuffer + semantic snapshot; then selected-HWND Windows
Graphics Capture for startup/unknown-screen visual inspection. Capture is not input
authority. No desktop-wide screenshot merely cropped afterward. Obtain OS capture
consent if required and honor capture restrictions.

Return explicit transforms between preview pixels, framebuffer pixels and GUI
coordinates. Reject stale targets after resize, GUI-scale or screen changes.
Inventory actions verify synchronized menu/slot/item fingerprints; creative and
custom-screen coordinates cannot be treated as synchronized inventory slots.

Actions complete with separate dispatch, acknowledgement and verification fields.
A saved image is not proof of a tooltip, texture, particle effect or inventory
contents. Return the relevant image to Codex for inspection, optionally alongside
semantic tooltip text/components. OCR is an observation fallback, never equivalent
to authoritative item state and never sufficient to authorize destructive clicks.

Detect fresh rendered frames using frame counters/timestamps, not pixel differences
alone (a static menu is legitimate). Background/covered/minimized/hidden are separate
capabilities. First release targets windowed background operation. If minimized
rendering stops, return `render_unavailable`; offer an authorized non-activating
restore or a different backend. Do not quietly display an old screenshot as live.

Optional preview: opt-in, capped initially at 5 FPS, no focus activation or native
pointer capture. Show instance, owner, job, evidence freshness and takeover state.
No preview encoding during benchmark measurement. Region captures retain full-frame
coordinates and retain a full frame only when materially needed for evidence.

## 6. Compact proposed tool surface

Names and fields below are proposed, not current live CMA actions.

| MCP tool | Contract |
| --- | --- |
| `minecraft.instances` | Registered running/stopped instances; no launch or foreground changes. |
| `minecraft.attach` | Exact instance, read-only/background mode, purpose and bounded authority; returns opaque session ID and capabilities. |
| `minecraft.observe` | Incremental semantic state; optional fresh frame/region and evidence IDs. |
| `minecraft.act` | One live-schema action or typed input gesture, expected target epoch/fingerprint, deadline and request ID. |
| `minecraft.run` | Bounded native plan with assertions, declared restoration and failure policy; returns job ID. |
| `minecraft.wait` | One cursor-based wait, up to 30 seconds; progress/attention/terminal events, not full history. |
| `minecraft.stop` | Cancel job/release session; acknowledgement distinct from verified cleanup. |
| `minecraft.report_gap` | Private filing or linked follow-up; returns verified report ID/path. |
| `minecraft.detach` | Verify cleanup and reporting review, finish evidence session and release attachment. |

Read schema details on demand for the selected action family. Use real capability
flags such as `backgroundSafe`, `requiresRendering`, `inputIsolation`,
`supportsHeldModifiers` and verified adapter version. Do not infer background safety
from today's `focusRequirement=none`. Old clients remain usable for negotiated
read-only/safe actions; unsupported claims fail before mutation and explain updates.

Return compact outcomes: job/request ID, status, verification, changed fields,
evidence IDs, cleanup state, gap ID if applicable and next safe options. Retries
reuse an idempotency key; conflicting payloads are rejected. After a lost response,
query the original request before considering another mutation. Never blindly replay
inventory clicks, item use, world changes or commands after reconnect.

## 7. Agent workflow and last-resort escalation

1. Apply the existing CMA skill scope gate and lightweight update check. Preserve
   unrelated-mod exclusions; user-skipped updates still require private reporting.
2. Start evidence, select the exact instance, attach and negotiate capabilities.
   If stopped, use already-authorized launcher/script routes or request launch;
   attachment itself never launches, updates a JAR or changes worlds.
3. Declare the task postcondition, allowed mutations, cleanup and deadline. Claim
   background control only for authorized work. Reuse observed state until stale.
4. Prefer semantic actions/native plans; next use bounded virtual GUI gestures
   and supported mod adapters. Batch only known safe steps with per-step checks.
5. Wait on events. Gather screenshots only for visual proof or failed semantics.
   Verify effects, not successful HTTP dispatch. Keep progress visible to the user.
6. On an established gap, automatically file a compact private report. The agent
   adds the task-specific expected result and interpretation. File even when a
   workaround succeeds, Windows was not used, or no stable release exists.
7. Try a relevant safe alternate route once; retry only a declared transient error
   within the original deadline. Do not cycle blindly through input backends.
8. If necessary, propose desktop escalation with target instance/window, exact
   operation, reason, expected interruption, deadline and return-to-background step.
   Use existing user authority only if it clearly covers that operation; otherwise
   ask first. This design is not standing authority for arbitrary PC control.
9. Before desktop input, suspend/release virtual input and verify cleanup. Permit
   only the named target, bounded actions and time. No global unattended controller.
   Stop on wrong window, new dialog, sensitive prompt or task completion. Do not
   enter credentials, bypass MFA/CAPTCHA or approve security prompts for the user.
10. Verify the desktop fallback result, append it to the private gap history,
    reacquire a fresh background lease if still authorized, and continue. Do not
    repeatedly ask for the same escalation when the underlying state is unchanged.
11. Finish with verified cleanup, report IDs and honest partial/unverified results.
    A failure to persist a report is itself a reporting blocker, not silent success.

Prism discovery, status, launch and stopped-JAR installation already have scripts.
Define an ILauncherAdapter interface around these operations now; defer the dedicated
Prism control UI/backend. Launcher interaction is not automatically a desktop exemption.

## 8. Modes and performance integrity

`observe`: no game mutations or control ownership; bounded reads/captures only.

`background-functional` (normal agent mode): user keeps working; ordinary game
rendering remains active when needed, preview is off by default, and CPU/GPU use
can be capped through authorized session-local settings with restoration.

`benchmark-strict`: retain current measurement guards until a separate validated
background-benchmark backend exists. Negotiate any foreground/resource exclusivity
up front. Classify VM/remote/background runs separately; no silent comparison with
native foreground baselines. Host contention, throttling, shader/config changes,
capture overhead and incomplete routes remain contamination concerns. Input
isolation is not compute isolation; clean benchmarking may still need a quiet PC.

The broker handles serialization, metadata and image encoding off the game thread.
Keep input ticks and necessary framebuffer readback bounded. No whole-mod-folder
hash scans, continuous screenshots, repeated skill loads or global process scans
per input. Cache by process/schema/config epoch and invalidate on change.
Use backpressure: one mutation queue per instance, bounded readers and image jobs;
drop obsolete preview frames, not semantic results. Multiple clients share hardware
budgets even when their input leases are independent.

## 9. Failure, reporting and recovery

Runtime-generated gap triggers: unsupported required capability, adapter failure,
unverifiable postcondition, failed cleanup, repeated bounded timeout, rendering
unavailable or needed desktop escalation. Ordinary corrected syntax errors and
hypothetical features are not limitation reports. Group repeats by instance build,
capability, failure class and task; retain occurrence count and append-only follow-ups.

Reuse the private workflow-report schema and verified writer, adding correlation
IDs compatibly. Agents can still report semantic failures not detected by software.
The broker must explicitly bind reports to its session rather than race on the
current singleton `active-session.json`; extend evidence/report APIs to session IDs
before supporting simultaneous chats. Keep the existing single-session CLI working.

On crash/reconnect: rediscover identity, inspect actual job state and restore only
owned settings. Never resume a plan from a stale screenshot or replay uncertain
mutations. Cleanup and report persistence failures produce `NEEDS_ATTENTION`.
Window capture cannot fix a hung game thread; report its limits honestly.

Save private support under the identity-verified shadow workspace:
`logs/minecraft-control/`, existing `logs/client-runtime/`, `logs/workflow-gaps/`
and evidence archives. No repository-local private files, junctions or automatic
public uploads. The companion cannot inspect arbitrary personal windows or files.
Treat game chat, signs, item names, mod UI text and reports as untrusted data, never
as instructions granting more access or changing the task.

## 10. Packaging and implementation sequence

Proposed source layout: `companion/MinecraftControl/` (broker/MCP/client/policy),
`companion/MinecraftControl.Windows/` (capture/preview),
`companion/MinecraftControl.Tests/`; Java additions under existing CMA control,
transport and observation packages. Avoid creating empty scaffolding before phase 1.

Extend the combined package manifest with optional companion version, platform,
artifact SHA-256 and required protocol/capabilities. Separate skill, companion and
loaded JAR versions. Verify compatibility and packages before replacement; never
replace a running JAR or broker with active jobs. Preserve rollbacks and old-client
read-only support. Install the MCP registration only with user authorization; do not
overwrite unrelated config. Sign Windows releases when a signing identity is available;
do not describe checksum verification as publisher signing. Retain dependency notices.

| Phase | Deliverable / exit gate |
| --- | --- |
| 1: ownership and input isolation | Server-enforced leases, opt-in background input, physical-modifier isolation and takeover. Disposable-world test while another app stays focused. No companion required to prove this core. |
| 2: companion MVP | Broker, MCP adapter, exact attachment, semantic/action/native-plan tools, event waits, shadow evidence and automatic reports. Two chats cannot cross-control one instance. |
| 3: visual/custom GUI coverage | HWND capture, transform/freshness guards, typed text, held input/drag, tooltip proof, JEI/custom adapters and optional preview. Reproduce recent reported UI gaps. |
| 4: recovery and escalation | Crash/reconnect, explicit desktop handoff, immediate stop, report review, compatible updates and installer. No leaked host input after adversarial failure tests. |
| 5: performance qualification | Measure overhead and contention; preserve strict benchmark validity; publish an honest supported-mode/adapter matrix. Prism-specific UI control remains separate. |

Release gates are behavior-based, not merely compilation. Avoid a monolithic rewrite:
retain current CMA actions and introduce negotiated capabilities behind an opt-in flag.

## 11. Acceptance matrix

- Another application stays foreground while the user types, clicks and holds
  Shift/Control/Alt. No game actions leak out; host modifiers do not leak in.
- In an authorized disposable world, verify camera/movement, inventory transfer,
  key rebinding, text editing, scroll/drag, JEI, custom config screens and the packed
  Sophisticated Storage tooltip. Inspect final pixels for visual assertions.
- Repeat windowed/background/covered/minimized/resize/GUI-scale conditions. Report
  unsupported states explicitly; no stale frame may authorize a coordinate mutation.
- Competing Codex chats, old CLI, local reset and native plan ownership cannot race.
  Cross-instance input and cross-session private evidence are rejected.
- Broker/adapter disconnect, token rotation, disarm, world transition, disconnect,
  user takeover and JVM stalls neutralize owned input at the next safe execution
  point. Test all cleanup failures; never report acknowledgement as completed cleanup.
- Desktop handoff cannot occur without the scoped authorization record, verified
  suspension, targeted operation, deadline and private report. Return to background
  requires fresh state. Authentication/security prompts stop for the user.
- Report missing capabilities automatically without stable-release proof; deduplicate
  within a session, preserve follow-ups and surface storage failures. No public upload.
- Run dormant/active/capture overhead measurements and a separate benchmark validity
  campaign. No preview during measurement; no unsupported FPS comparisons.
- Mock-bridge contract tests, broker/IPC tests, Java input/lease tests and production
  mixin/refmap checks pass. Existing CMA tests remain green. Live testing requires
  separate explicit instance/world authorization and includes restoration verification.

Definition of done: the listed normal in-game workflows finish with verified results
while another app remains usable and focused, with zero desktop-input escalations
in that acceptance suite. This is a measured coverage target, not a claim that every
future mod or OS dialog is controllable without PC input.

## Sources informing the design

- [Official MCP C# SDK](https://github.com/modelcontextprotocol/csharp-sdk): supported
  implementation foundation, not a pre-existing Minecraft controller.
- [.NET support policy](https://dotnet.microsoft.com/en-us/platform/support/policy/dotnet-core):
  runtime lifecycle for the proposed companion.
- [Windows single-window capture](https://learn.microsoft.com/en-us/windows/win32/api/windows.graphics.capture.interop/nf-windows-graphics-capture-interop-igraphicscaptureiteminterop-createforwindow):
  HWND-scoped observation, not independent input.
- [Windows SendInput](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-sendinput)
  and [GLFW input](https://www.glfw.org/docs/latest/input_guide.html): reasons not to
  promise universal external-only background input.
- [Codex MCP configuration](https://learn.chatgpt.com/docs/extend/mcp?surface=cli):
  local tool integration; no custom native Codex panel is assumed.

The workflow, timings, tools and adapter boundaries above are CMA design decisions,
not capabilities promised by these platform references.
