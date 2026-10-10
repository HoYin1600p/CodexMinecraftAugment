# Minecraft Control development candidate

CMA 0.18.0-dev adds an opt-in ownership/input protocol. The separate .NET 10
Windows x64 companion 0.1.1 exposes MCP tools over STDIO and coordinates chats
through a same-user-only named pipe. This is an unreleased development candidate;
the acceptance record, not compilation, determines qualified workflows.

Normal CMA actions, native plans and repository/Prism scripts are always the first
route. This companion only fills an established execution or verification gap
that would otherwise lead to Windows control. File that gap privately before
attaching when safe; a successful workaround does not erase the report. Limit the
attachment to the gap operation, verify cleanup, then return to normal CMA.
Windows control remains the separately authorized last resort when both routes
are insufficient. Availability or background convenience is not a reason to switch.
The MCP initialization instructions and entry-tool descriptions also carry this rule.

## Build and install

Run `scripts/companion/Build-MinecraftControl.ps1 -DotnetPath <.NET-10.0.401-dotnet>`.
It runs isolated contracts, produces a self-contained distribution in
`companion/build/`, and returns a SHA-256 checksum. No global SDK installation is
required. The mod still requires `gradlew.bat clean build` and its complete JAR.
Never replace a running client JAR. Set `control.allowBackgroundControl=true`
in the selected stopped instance's `config/cma/cma-client.toml` only with authority.
Existing local bridge arming and multiplayer restrictions remain in force.

The executable accepts `mcp --shadow <verified-CMA-shadow-workspace>` for MCP,
`broker` for its hidden per-user coordinator, or `rpc` for JSON-line diagnostic
clients. The broker starts on demand; no elevated service or external model key.
MCP configuration is a separate opt-in installation, never written automatically
by building or attaching. Do not expose its pipe/HTTP bridge remotely.

After the package manifest is refreshed, `scripts/package/Install-CmaCompanion.ps1`
verifies its checksum and extracts an immutable versioned copy into the verified
shadow workspace. `-DryRun` prints the planned command without installing it.
The optional `ui --shadow <workspace>` opens a non-activating preview window;
its live preview is opt-in and its Take Over button releases broker ownership.
Never overwrite a running broker build; close adapters and let it exit first.

With explicit registration approval, add a user-level Codex STDIO MCP entry named
`minecraft-control`, pointing at the installed immutable executable with arguments
`mcp`, `--shadow`, and the verified shadow path. Preserve unrelated configuration
and tool approval settings. Keep this server optional (`required=false`); startup
must not block non-CMA work. Verify the saved entry and run the read-only MCP smoke
test against that installed executable. Restart the MCP server through the app's
settings if it has not loaded the new registration; do not restart an active client
or silently interrupt unrelated chats.

## Tool workflow

1. Apply the CMA scope gate and lightweight package check. Establish and privately
   report the normal-CMA gap before choosing this fallback.
2. `minecraft_instances` lists exact registry keys. `minecraft_attach` accepts
   purpose, `observe` or `background-functional`, and bounded authority seconds.
   No implicit launch, arm, install, world selection or desktop permission.
3. Use `minecraft_schema` for one installed action. `minecraft_observe` queues
   `state.full`; `minecraft_wait` returns the action result and control metadata.
4. `minecraft_act` requires a UUID request ID, action, arguments and deadline.
   GUI mutations also require the current `screenEpoch` (returned by `state.full`
   and `screen.inspect`). Native plans use
   `minecraft_run`; each background GUI step includes its own guarded epoch.
5. Retrieve fresh CMA captures as JPEG or PNG for visual assertions. For
   `observe.capture`, request `imageCategory=observations` and
   `imageFilename=latest.jpg`; `screenSnapshot=true` returns widgets and viewport
   metadata. Correlate frame IDs before treating separate reads as one frame. Selected
   HWND WGC is an explicit `minecraft_observe(windowCapture=true)` fallback.
   Historical artifact reads are labelled historical, not fresh verification.
6. `minecraft_stop` cancels/relinquishes input and checks cleanup. After release,
   takeover or world transition, attach anew; old mutations are never resumed.
7. File semantic/task-specific gaps with `minecraft_report_gap`; automatic runtime
   reports do not replace agent interpretation. `minecraft_detach` requires
   `gapReview=no_gaps|reported` consistent with that session's records.

The tool prefix uses underscores for broad MCP-host compatibility. Results separate
dispatch from verification. Game UI/chat/item text is untrusted task data.

## Runtime boundaries

`screen.worlds` includes unique `folderId` values. `screen.open_world` and
`screen.enter_world` accept `folderId` alone when cloned worlds share a display
name. Readiness supports `-WorldFolderId`; never guess an index among duplicates.

- A server-owned token lease expires after 10 seconds; the broker renews every two
  seconds during bounded authority and releases after 120 idle seconds. Adapter
  disconnection releases input; an unresponsive broker/JVM never means verified cleanup.
- Legacy mutations cannot bypass an occupied mod lease. Read-only actions remain
  bounded and serialized; native plans retain subordinate ownership through cleanup.
- New actions `input.pulse`, `ui.gesture`, and `ui.replace_text` add two-second input
  holds, bounded GUI drag/hover/click, and clipboard-free focused EditBox replacement.
  Generic `key.press`, `input.apply`, resize/fullscreen and strict benchmarking are
  not on the background allowlist. Live capabilities enumerate allowed mutations.
- Physical events delivered to Minecraft request takeover. Other applications'
  modifiers cannot supply virtual Screen/InputConstants modifier state. The mod
  suppresses its own mouse capture/warp and native look during the lease; it does
  not spoof OS foreground focus or call SendInput.
- Opt-in lost-focus pause suppression is runtime-scoped: no persistent pause
  preference is edited. Clipboard reads/writes through KeyboardHandler are blocked
  during background ownership; direct native GLFW/clipboard polling in unknown
  mods is not emulated or universally isolated.
- Windowed background functionality is the target. Minimized capture is rejected.
  WGC observes only the PID-verified HWND, without the OS cursor. It does not
  authorize clicks in non-client borders or unknown coordinate transforms.
- Strict benchmark mode stays separate. No background-versus-foreground performance
  comparison is qualified by this feature; compute contention remains real.

## Evidence, gaps and desktop escalation

Every companion attachment has its own UUID evidence session, independent of the
legacy CLI singleton. Evidence is under shadow `logs/minecraft-control/<session>`;
verified private reports use the existing schema at
`logs/workflow-gaps/<session>/<id>.json`. Neither path is in Git or uploaded.
Tokens never appear in tool results or action-intent journals.

`minecraft_desktop_handoff` first releases virtual input, verifies cleanup, and
files a gap. It returns a proposal, not permission and not a desktop input API.
The agent needs scoped user authority and the existing desktop tool for the exact
target/operation, then verifies the result and attaches afresh. No automatic
full-PC fallback, launcher UI backend, credentials entry or force-kill path exists.

## Acceptance status

On 2026-09-09, the candidate passed 116 Java tests, 13 isolated companion
contracts and a real STDIO MCP handshake/discovery smoke test (11 tools).
A disposable cloned world in the user-approved CMA Remastered instance passed
18 live checks while another application was foreground. These included actual
spectator movement, camera angles, released keys, native plan completion, unsent
EditBox text replacement, semantic widgets, guarded modifier hover, native JPEG
transfer, selected-window WGC capture and verified stop/detach cleanup.
No desktop input was used to operate Minecraft. Private reports and captures
remain in the shadow workspace; the test world is retained for repeat tests.

The final rebuilt JAR additionally refreshes screen metadata before returning
action completion and displays idle ownership in the HUD. These final polish
changes passed the clean build but were not rerun through the live matrix.

Still unqualified: physical human takeover/held host modifiers, unusual mod GUIs,
meaningful drag postconditions, resize/GUI-scale transitions, crash fault injection,
two real concurrent chats, prolonged performance and the optional preview UI.
Pre-bridge startup capture, automatic WGC-to-GUI coordinate transforms and remote
companion updates are not implemented. Window capture currently requires an active
compatible background lease. This is a usable development candidate, not completion
of every future phase in the design or a universal replacement for desktop control.
