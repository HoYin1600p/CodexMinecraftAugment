# ReplayMod integration (`replay.*` actions)

CMA can drive ReplayMod (`replaymod`, Forge 1.18.2 port) the way a person uses it:
open a replay, play, pause, change speed, jump on the timeline, move the camera,
build camera paths, place markers, render videos and control recording. The goals
are runtime QA of ReplayMod itself and producing top-quality (AAA trailer grade)
videos without hand-driving the GUI.

## Both sides may change

The ReplayMod fork at `/mnt/data/Minecraft/Forks/ReplayMod` (Forge 1.18.2 port) is
ours, so the best end result wins over adapting to ReplayMod as it is:

- When a feature is fragile or impossible to drive from CMA (private state, GUI-only
  logic, behaviour that needs nested ticks), add a small, stable entry point in
  ReplayMod and call that from the adapter instead of reaching deeper with
  reflection. Keep the CMA side optional: CMA still resolves ReplayMod by name and
  reports `available=false` when ReplayMod or the entry point is missing.
- When ReplayMod limits video quality (camera smoothing, interpolation, encoding,
  motion blur, frame pacing, anti-aliasing, shader support during renders), improve
  ReplayMod itself, then expose the new options through `replay.*`.
- ReplayMod changes follow that repository's rules: shared `src/` stays in the 1.16.4
  Fabric preprocessor state, Forge-only code goes in `//#if` blocks or
  `versions/1.18.2-forge/`, and every change is verified in a live render.

## Availability and gating

- The integration is optional. ReplayMod is never a compile dependency or bundled.
  `com.hoyin1600p.cma.replay.ReplayModAdapter` resolves a fixed allowlist of
  ReplayMod classes, fields and methods by exact name the first time a `replay.*`
  action runs. Callers only choose among the operations below; there is no generic
  reflection capability.
- `replay.status` always succeeds. `available=false` comes with a `reason`
  (`replaymod is not installed` or `incompatible ReplayMod API: <member>`).
- Every call into ReplayMod runs on the client thread inside an ordinary queued
  action.
- Replays are addressed by name (the file name without `.mcpr` in ReplayMod's
  replay folder, as listed by `replay.list`), never by filesystem path. Names with
  path separators, `..` or control characters are refused.
- A replay is local playback: ReplayMod's replay connection drops every outbound
  packet, so nothing a CMA action does in a replay reaches a server. CMA therefore
  treats a replay login as a local login for the bridge's multiplayer gate.

## Stalled-tick dispatch

While a replay is paused ReplayMod sets the client timer's tick length to infinity,
so Minecraft runs no client ticks at all and CMA's queue (which advances on the
client tick) would stall: no screenshot, click, reset or quit could run. When a
replay is active and no client tick has run for 250 ms, CMA runs its client-tick
work from the render loop instead, at most once every 50 ms, until real ticks
resume. Outside a replay this never happens.

## Replay restarts and nested ticks

ReplayMod restarts the replay for a backward jump, and closes it on exit, by
unloading the world itself. That fires a client logout while the replay is still
active; CMA ignores such logouts (no emergency reset, no bridge logout handling),
because the replay action that caused them is waiting for them. ReplayMod's open,
jump and exit paths also run nested client ticks, so CMA hands them to Minecraft's
task queue and `ControlService.clientTick` refuses re-entry: a GUI click that makes
ReplayMod jump synchronously (for example `ui.gesture` on the timeline) cannot
re-enter the action queue.

## Phases

Each phase ends with focused tests, `./gradlew clean build`, live QA in a disposable
ReplayMod QA instance through CMA, this document, the handbook action table and a
`docs/agent/CHANGE_FINGERPRINTS.md` row.

### Phase 1: foundation and core playback (done)

- Stalled-tick dispatch and local treatment of replay logins.
- `replay.status`: adapter availability, ReplayMod version, whether a replay is
  open, its name, duration, current time, paused, speed, quick mode, sync/async
  mode, hurrying (jump in progress), camera position and spectated entity.
- `replay.list`: replays in the replay folder (name, size, modified, duration and
  server name when the metadata can be read), paged.
- `replay.open`: open a replay by name from the title screen; completes when the
  camera is in the world. `ignoreModCompat=true` skips ReplayMod's missing-mod
  warning screen.
- `replay.play`, `replay.pause`, `replay.speed`: the overlay's play/pause and speed
  slider behaviour (speed 0.1 to 4.0, the slider steps).
- `replay.jump`: jump to a replay time in milliseconds through `doJump`, the same
  path as a timeline click, including backward jumps that restart the replay.
  Completes when the jump has finished. `retainCamera` keeps the camera position.
- `replay.exit`: leave the replay and return to the title screen.

### Phase 2: camera control

- `replay.camera.get` / `replay.camera.set`: position, yaw, pitch and roll of the
  replay camera.
- `replay.camera.spectate`: spectate a recorded entity by UUID, or return to the
  free camera.
- `replay.entities`: recorded players and entities near the camera (name, UUID,
  type, position) for choosing spectate targets.
- `replay.overlay`: show or hide the replay overlay and HUD for clean screenshots.
- `replay.quickmode`: toggle quick mode.

### Phase 3: camera paths

- `replay.path.status`: keyframes of the position and time paths, interpolators and
  path duration.
- `replay.path.keyframe.add` / `update` / `remove`: position keyframes (camera pose
  or spectated entity) and time keyframes (replay time) at a path time.
- `replay.path.interpolator`: default and per-segment interpolator (linear, cubic,
  Catmull-Rom).
- ReplayMod side as needed for cinematic paths: per-keyframe FOV and roll, easing
  (ease in/out, hold) per segment, constant-speed reparametrisation so the camera
  does not surge between unevenly spaced keyframes, and smoothed spectator/follow
  cameras.
- `replay.path.clear`, `replay.path.preview` (play and stop path playback),
  `replay.path.save` / `replay.path.load` (named timelines stored in the replay).

### Phase 4: markers

- `replay.markers.list` / `add` / `update` / `remove`, including jumping to a
  marker and using markers as cut points for Phase 7.

### Phase 5: video rendering

- `replay.render.presets`: render methods, encoding presets and their file types,
  ffmpeg availability.
- `replay.render.start`: render the current camera path with the full settings set
  (method, preset, size, fps, bitrate, name tags, alpha, stabilisation, chroma key,
  spherical FOV and metadata, depth map, camera path export, anti-aliasing,
  ffmpeg arguments, high performance). Output goes to ReplayMod's video folder
  under a validated file name, never an arbitrary path.
- `replay.render.status` (frame, total, elapsed, ETA, output), `replay.render.cancel`,
  render queue add, list and run. Finished videos are listed for retrieval.
- ReplayMod side for quality: quality-based encoding (x264/x265 CRF with slow
  presets, 10-bit, ProRes/DNxHR and lossless PNG/EXR sequences for grading), motion
  blur by sub-frame accumulation (shutter angle), supersampling, reliable shader
  pack (Oculus) rendering, and verified frame pacing (no duplicated or dropped
  frames, no chunk pop-in).

### Phase 6: recording control

- `replay.recording.status`, recording markers, pause and resume, and the
  record-singleplayer / record-server / auto-start settings.

### Phase 7: replay files and editor

- File info, rename and thumbnail; deletion only with an explicit confirmation
  argument.
- Trim and cut by markers (ReplayMod's marker processor) and connect replays,
  writing new replays under validated names.

### Phase 8: settings and extras

- `replay.settings.get` / `set` for an allowlist of ReplayMod settings across its
  modules.
- Extras: full brightness, player overview (hide players), 360/advanced
  screenshots.

### Phase 9: cinematic quality pass

- A reference shot list (fly-through, orbit, follow-cam, slow-motion, time-lapse)
  rendered end to end through `replay.*` in a real Vault Hunters world, reviewed
  frame by frame for stutter, pop-in, HUD leaks, aliasing, banding and colour, with
  every defect fixed in ReplayMod or CMA and the shots re-rendered.
