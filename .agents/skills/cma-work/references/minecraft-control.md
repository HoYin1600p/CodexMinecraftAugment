# Minecraft Control companion

Minecraft Control fills demonstrated gaps in normal CMA that would otherwise
lead to Windows control. First check the narrow normal CMA action/schema/plan or
repository script; a documented missing capability is sufficient evidence, so do
not repeat known failures or retry uncertain mutations. File the gap privately
with `Report-CmaWorkflowGap.ps1` before attaching when safe, and carry its report
ID in the attachment purpose. Successful companion workarounds still require the
original gap report (`WindowsControl=not-used`). Do not use this companion as a
general-purpose wrapper, for convenience, or merely because it is installed.

Use `minecraft_*` only for that authorized fallback on a compatible, locally
enabled CMA 0.18.0-dev+ client. Tool availability does not
authorize installation, launch, arming, world changes or desktop control. If the
companion is not installed, retain existing CMA scripts; do not automatically
register an MCP server or claim the integration is already installed.

After the usual lightweight startup/update check, select an exact instance key
with `minecraft_instances`, then attach with purpose, bounded authority and
`background-functional` or `observe`. Strict benchmarks retain the existing
foreground workflow. Companion, loaded JAR and skill versions are independent;
read only the needed live action schema and use their capability intersection.

Use `minecraft_observe` plus one `minecraft_wait` for semantic state, retaining
the control screen epoch. `minecraft_act` uses a UUID request ID and deadline.
GUI mutations require that epoch; plan GUI steps carry their own `screenEpoch`.
Pass `arguments` and `plan` as actual JSON objects, not JSON-encoded strings.
Companion 0.1.2 validates this at the MCP boundary and fixes image wire encoding;
safe setup errors identify the missing prerequisite without exposing credentials.
Updating a JAR does not update or re-register an already running companion.
Prefer semantic inventory/JEI/world actions before coordinates. `input.pulse`
provides bounded logical holds, `ui.gesture` bounded hover/click/drag, and
`ui.replace_text` clipboard-free replacement of an editable focused vanilla field.

For visual proof, run a fresh CMA capture/hover-capture job. `minecraft_observe`
with `screenSnapshot=true` reads the latest widgets/viewport; `imageCategory=observations`
and `imageFilename=latest.jpg` returns its JPEG with frame ID, while hover captures
return named PNGs in `screenshots`. Correlate the image frame ID with the snapshot.
Selected-HWND WGC is an explicit fallback, never desktop
capture. Its border-inclusive pixels are not automatically GUI coordinates.
Historical artifacts are not fresh frames; inspect pixels before claiming a
tooltip/texture/particle result. Minimized rendering and arbitrary mods' native
GLFW polling are not qualified. No indefinite holds or clipboard shortcuts.

The mod enforces one mutating owner across chats, scripts and plans. Do not retry
an uncertain mutation under a new ID; query/wait for the original job. Another
chat's session IDs are unusable. Takeover, world changes, expiry and disconnect
require verified cleanup and a fresh attach, only if the task still authorizes it.
Idle leases release after 120 seconds; primitive holds last at most two seconds.

Each attachment records independent evidence in the verified shadow workspace.
Automatic runtime reports and `minecraft_report_gap` use the private workflow
schema. File semantic failures the software cannot recognize yourself; telling
the user or finding a workaround is insufficient. Retain report IDs in the handoff.
The outer CLI evidence session should reference companion report IDs if it also
encounters the gap. Nothing is uploaded automatically.

Desktop input stays a last resort. `minecraft_desktop_handoff` verifies release
and files the gap, but returns only a proposal. Obtain scoped authority for the
exact target/operation, use the available desktop-control skill/tool, stop at
unexpected dialogs, then verify and reattach. Never silently switch to PC input.
Once the gap operation is done, verify cleanup/detach and return to normal CMA;
do not keep a companion lease around ordinary CMA work. Finish the companion with
`minecraft_detach` and truthful `gapReview=no_gaps|reported` for its own records;
the outer session uses `reported` for the original normal-CMA gap. Reporting
failure or unverified cleanup is not completion. Close the outer evidence session
with its normal finish script too.
