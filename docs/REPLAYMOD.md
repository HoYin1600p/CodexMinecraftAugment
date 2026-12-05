# ReplayMod integration (`replay.*` and `actor.*` actions)

CMA can drive ReplayMod (`replaymod`, Forge 1.18.2) the way a person uses it:
open a replay, play, pause, change speed, jump on the timeline, move the camera,
build camera paths, place markers, render videos and control recording. CMA can
also stage the scenes that get recorded, with scripted actor players under names
and skins you choose. The goals are runtime QA of ReplayMod integrations and
producing high-craft Minecraft cinematics and showcase videos without
hand-driving the GUI.

## Cinematography quality bar

Smooth camera motion and shaders alone do not make a compelling showcase video.
Common failure modes in hand-recorded Minecraft trailers include:

- Long stretches of flat GUI screenshots over blurred backgrounds instead of
  in-world action.
- Sparse or empty hubs/streets that make a world feel inactive.
- Slow pacing, overly long end cards, or underexposed dark sections.
- Repetitive flash/light-leak transitions or inconsistent title styling.

The phased pipeline below combines deterministic camera paths and high-quality
renders with scripted actors (populated, staged scenes), transparent UI inserts,
and automated frame quality checks.

## Adapter design and optional ReplayMod extensions

CMA keeps ReplayMod strictly optional and cleanly decoupled:

- When a feature is fragile or impossible to drive from CMA alone (private state,
  GUI-only logic, behaviour that needs nested ticks), prefer exposing a small,
  stable entry point in a compatible ReplayMod build and calling that through
  CMA's allowlisted adapter instead of fragile deep reflection. CMA always
  resolves ReplayMod classes/methods by exact name and reports `available=false`
  when ReplayMod or an optional entry point is absent.
- Features such as cast/skin overrides (`ReplayCast`, `SkinLibrary`), cinematic
  path easing, sky/weather tracks, and quality-based rendering options are
  detected dynamically at runtime and surfaced through `replay.*` only when the
  installed ReplayMod build provides them.

## Availability and gating

- The integration is optional. ReplayMod is never a compile dependency or bundled.
  `com.hoyin1600p.cma.replay.ReplayModAdapter` resolves a fixed allowlist of
  ReplayMod classes, fields and methods by exact name the first time a `replay.*`
  action runs. Callers only choose among the operations below; there is no generic
  reflection capability.
- `replay.status` always succeeds. `available=false` comes with a `reason`
  (`replaymod is not installed`, `incompatible ReplayMod API: <member>` or
  `ReplayMod API lookup failed: <exception>`).
- Every call into ReplayMod runs on the client thread inside an ordinary queued
  action.
- Replays are addressed by name (the file name without `.mcpr` in ReplayMod's
  replay folder, as listed by `replay.list`), never by filesystem path. Names with
  path separators, `..`, a leading `.` or control characters are refused.
- A replay is local playback: ReplayMod's replay connection drops every outbound
  packet, so nothing a CMA action does in a replay reaches a server. CMA therefore
  treats a replay login as a local login for the bridge's multiplayer gate.

## Stalled-tick dispatch

While a replay is paused ReplayMod sets the client timer's tick length to infinity,
so Minecraft runs no client ticks at all and CMA's queue (which advances on the
client tick) would stall: no screenshot, click, reset or quit could run. When a
replay is active and no client tick has run for 250 ms, CMA runs its client-tick
work from the render loop instead, at most once every 50 ms, until real ticks
resume. `replay.status` reports this as `stalledTickDispatch`. Outside a replay
this never happens.

## Replay restarts and nested ticks

ReplayMod restarts the replay for a backward jump, and closes it on exit, by
unloading the world itself. That fires a client logout while the replay is still
active; CMA ignores such logouts (no emergency reset, no bridge logout handling),
because the replay action that caused them is waiting for them. ReplayMod's open,
jump and exit paths also run nested client ticks, so CMA hands them to Minecraft's
task queue and `ControlService.clientTick` refuses re-entry: a GUI click that makes
ReplayMod jump synchronously (for example `ui.gesture` on the timeline) cannot
re-enter the action queue.

The replay overlay takes mouse input only after the chat key makes the cursor
visible: `key.tap key.chat`, then `ui.click` or `ui.gesture`.

## Phases

Each phase ends with focused tests, `./gradlew clean build`, live QA in a
disposable singleplayer test instance through CMA, updates to this document, the
handbook action table, and a `docs/agent/CHANGE_FINGERPRINTS.md` row. Any phase
that adds ReplayMod-side hooks is also verified in a live render with a frame
review.

### Phase 1: foundation and core playback (done)

- Stalled-tick dispatch and local treatment of replay logins.
- `replay.status`: adapter availability, ReplayMod version, whether a replay is
  open, its name, duration, current time, paused, speed, quick mode, sync/async
  mode, hurrying (jump in progress), camera view, camera position and rotation,
  spectated entity, and the current screen.
- `replay.list`: replays in the replay folder, newest first, with an optional
  case-insensitive name filter and paging (`offset`, `limit` 1 to 256). Each entry
  has name, size and, when the metadata can be read, duration, server name,
  Minecraft version, singleplayer flag and recording date.
- `replay.open`: open a replay by name from the title screen; completes when the
  camera is in the world. `ignoreModCompat=true` skips ReplayMod's missing-mod
  warning screen.
- `replay.play`, `replay.pause`, `replay.speed`: the overlay's play/pause and speed
  slider behaviour. Speeds are the 37 slider steps: 0.1 to 0.9 in 0.1 steps, then
  1.0 to 7.75 in 0.25 steps.
- `replay.jump`: jump to a replay time in milliseconds through `doJump`, the same
  path as a timeline click, including backward jumps that restart the replay.
  Completes when the jump has finished. `retainCamera` (default true) keeps the
  camera position.
- `replay.exit`: leave the replay and return to the title screen.
- `replay.open`, `replay.jump` and `replay.exit` take `timeoutSeconds`; a CMA
  client invocation that waits for them needs a tick timeout above the default
  1200 ticks.

### Phase 2: actors (done; render check pending Phase 4)

Live-verified on 2026-10-29 in modded Forge 1.18.2 singleplayer:

- Actors spawn, walk (walk, sprint, sneak), strafe while gazing at a target and
  jump onto blocks; a crouching actor stopping at an edge is reported `stuck`.
- `actor.equip`, `actor.use` (block placed), `actor.attack` (target health 20 to
  17.55), `actor.chat` and `actor.remove all=true` all work.
- No `playerdata`, stats or advancements were written for actors.
- Recorded and played back in ReplayMod with library skins (live world and
  replay) and a cast rename and name-tag hide.
- The singleplayer recording carried the registry snapshot.
- A ReplayMod render of actors waits for Phase 4: until then camera paths cannot be
  built through `replay.*`.

Scripted players for staged scenes: crowds in spawn, parties walking to a portal,
fights, players at shops. Actors are filmed in singleplayer (or a LAN world hosted by
the filming client) on a copy of the world to film, and ReplayMod records them like
any other player.

CMA side, `actor.*`:

- Actors are real server players on the integrated server (`ActorPlayer`), added
  through `PlayerList.placeNewPlayer`, so every client and the ReplayMod recording
  sees them as players: tab list, name tag, held items, armour, swings, chat.
- Their connection (`ActorConnection`) is backed by a netty `EmbeddedChannel` and
  drops every outbound packet.
  - The channel carries Forge's `fml:netversion` attribute, because Forge's login
    path throws without it.
  - The remote address is loopback. Vault Hunters treats a player whose address it
    cannot parse as fake and excludes it from chest loot.
- The level ticks an actor like any player; the actor then applies its controller
  (gaze, movement input, jumping) and runs its own physics step (`doTick`), the
  work a client's movement packets do for a real player.
- Gating follows the vault writes in [VAULT.md](VAULT.md): bridge mutations, so
  arming and the multiplayer gate apply, and they require an integrated server.
  Without one they fail with `actors require a singleplayer or LAN world hosted by
  this client`. Each operation runs on the server thread through
  `MinecraftServer.execute`.
- Names follow vanilla rules (3 to 16 characters, letters, digits and `_`), must be
  unique and must not match a connected real player. The UUID is the offline UUID
  for the name, so the same name always gets the same UUID and the same skin.
  At most 64 actors at a time.
- Vanilla player data (`playerdata`, stats, advancements) is never saved for an
  actor (`PlayerListActorMixin`), and actors are gone after a world reload.
- Mods see actor logins as real logins. Vault Hunters creates its per-player saved
  data for them, so film on a disposable copy of the world.
- Actions:
  - `actor.spawn`: name, position, rotation, game mode.
  - `actor.list`: names, UUIDs, positions, health and the current task.
  - `actor.remove`: one actor, or all of them.
  - `actor.move`: waypoints at walk, sprint or sneak speed, with step-up and
    jumping. The actor faces its travel direction unless a look target is set, and
    then strafes. It returns at once by default, so many actors move together;
    `wait=true` waits for arrival.
    - A move with no progress for 100 ticks ends as `stuck`.
    - A crouching actor, like a player, does not walk off an edge.
    - An actor that dies is logged out at the next actor action (it cannot
      respawn); spawn it again.
    - An actor that leaves the world in any way (removed, kicked, died, or the
      world closing) is dismounted first, so its mount stays in the world.
  - `actor.stop`: end the current move.
  - `actor.look`: yaw and pitch, or a position or entity to track, with a turn
    rate so heads move naturally.
  - `actor.equip`: an item in a hand or armour slot.
  - `actor.swing`, `actor.use`, `actor.attack`: arm swing, item or block use,
    attacking an entity by UUID.
  - `actor.pose`: crouching, riding an entity, dismounting (sprinting is a gait of
    `actor.move`).
  - `actor.chat`: a chat message from the actor.
- Choreography uses CMA scenarios ([SCENARIOS.md](SCENARIOS.md)), so a scene is a
  repeatable JSON file and a retake is one command.

ReplayMod side, cast and skins:

- A skin library (`SkinLibrary`) in the `skins` folder of the replay folder:
  `<name>.png` (wide arms) or `<name>.slim.png` (slim arms), 64x64 or legacy 64x32 (converted like vanilla). A player whose
  cast skin or profile name matches a file is drawn with that skin.
  - The folder is rescanned at most every 2 s.
  - A changed file is uploaded again.
- A cast (`ReplayCast`) stored as `cast.json` inside the replay file, keyed by
  recorded player UUID: display name, skin (defaults to the display name) and
  whether the name tag shows.
  - Skins and name tags apply at once.
  - A new name applies when the player's tab-list entry arrives again: after a
    backward jump, on reopening, and in every render.
  - Real players in old recordings can be recast the same way.
- Actor skins also apply in the live world on the filming client, so live previews
  and screenshots match the render.
- Singleplayer recordings carry the Forge registry snapshot (before Phase 2 only
  server sessions did), so filmed replays play back correctly on other instances.
- CMA: `replay.skins.list`, `replay.cast.get`, `replay.cast.set` and
  `replay.cast.remove` for the open replay.

### Phase 3: camera control

- `replay.camera.get` / `replay.camera.set`: position, yaw, pitch and roll of the
  replay camera (done early, with Phase 2, to frame actor shots).
- `replay.camera.spectate`: spectate a recorded entity by UUID, or return to the
  free camera.
- `replay.entities`: recorded players and entities near the camera (name, UUID,
  type, position) for choosing spectate targets.
- `replay.overlay`: show or hide the replay overlay and HUD for clean screenshots.
- `replay.quickmode`: toggle quick mode.

### Phase 4: camera paths

- `replay.path.status`: keyframes of the position and time paths, interpolators and
  path duration.
- `replay.path.keyframe.add` / `update` / `remove`: position keyframes (camera pose
  or spectated entity) and time keyframes (replay time) at a path time.
- `replay.path.interpolator`: default and per-segment interpolator (linear, cubic,
  Catmull-Rom).
- `replay.path.clear`, `replay.path.preview` (play and stop path playback),
  `replay.path.save` / `replay.path.load` (named timelines stored in the replay).
- ReplayMod side for cinematic paths:
  - per-keyframe FOV and roll;
  - easing (ease in/out, hold) per segment;
  - constant-speed reparametrisation, so the camera does not surge between
    unevenly spaced keyframes;
  - smoothed spectator and follow cameras;
  - optional procedural handheld shake.
- Time-of-day and weather tracks in ReplayMod: keyframed sky time, rain and
  thunder that override the recorded values during preview and render. Any shot
  can then be golden hour or night without re-recording, and dark interiors get
  a usable sky light.

### Phase 5: video rendering and quality

- `replay.render.presets`: render methods, encoding presets and their file types,
  ffmpeg availability.
- `replay.render.start`: render the current camera path with the full settings set
  (method, preset, size, fps, bitrate, name tags, alpha, stabilisation, chroma key,
  spherical FOV and metadata, depth map, camera path export, anti-aliasing,
  ffmpeg arguments, high performance). Output goes to ReplayMod's video folder
  under a validated file name, never an arbitrary path.
- `replay.render.status` (frame, total, elapsed, ETA, output), `replay.render.cancel`,
  render queue add, list and run. Finished videos are listed for retrieval.
- ReplayMod side for quality:
  - quality-based encoding: x264/x265 CRF with slow presets, 10-bit, NVENC HEVC
    for fast drafts;
  - ProRes and lossless PNG sequences for grading;
  - motion blur by sub-frame accumulation (shutter angle);
  - supersampling;
  - reliable shader pack (Oculus) rendering, including depth of field with a
    focus track;
  - verified frame pacing: no duplicated or dropped frames, no chunk pop-in.
- Frame QC tool (outside the mod, ffmpeg based): reports duplicated and dropped
  frames, stutter, underexposed and clipped shots, black/freeze frames, and
  sudden chunk pop-in for a rendered file. Every render should be checked with it
  before review.
- `ui.capture` for menu inserts: CMA renders the current screen at a chosen GUI
  scale onto a transparent background (still or short sequence), so menus can be
  composited cleanly instead of screenshotted over the world.

### Phase 6: external edit pipeline

Lives outside CMA and ReplayMod as an optional post-production pipeline for
assembling rendered ReplayMod shots:

- Beat-grid analysis (for example librosa-based beat extraction) so shot cuts
  snap cleanly to music.
- Lossless/intermediate shot assembly (such as FFV1 or ProRes) with captions,
  music mixing, and loudness normalization (`loudnorm`).
- Time-pure HTML/vector motion graphics for consistent titles and end cards.
- Automated frame-QC and preview-clip generation (flicker, black-frame, and
  freeze detection).
- Declarative edit plan (`edit.json`):
  - Input: shots (ReplayMod or external 3D renders with in/out points), titles,
    transitions, licensed music track, brand kit (logo, fonts, palette), and
    color grade (LUT plus per-shot exposure).
  - Output: rendered 1080p60 / 4K60 masters plus an editable NLE project file
    (such as an MLT/OpenTimelineIO timeline) for final manual tweaks.
  - Transition discipline: a small fixed transition set with a per-transition
    repeat cap.

### Phase 7: reference showcase workflow

An end-to-end showcase video built with this pipeline validates every stage from
actor staging to final master:

- Shot list: world fly-throughs, populated hubs/streets (staged with `actor.*`),
  gameplay/combat sequences, short transparent menu inserts (`ui.capture`), and
  varied time-of-day lighting.
- Filmed on a disposable copy of the target world in a local singleplayer/LAN
  test instance, optionally with 1 to 2 extra local CMA clients joining over LAN
  when live multi-player gameplay is needed (explicitly enabling
  `allowMultiplayerControl = true` only on those isolated local test clients).
- Recommended acceptance criteria:
  - average shot length of 3 s or less;
  - at least 40% active gameplay;
  - no menu insert longer than 2 s;
  - every frame passes frame QC: no stutter, flicker, pop-in, or underexposed
    shots;
  - no HUD leaks and no characters clipping through terrain;
  - one consistent title style;
  - no transition used more than 3 times;
  - concise end card (4 s or less).
- Iterative production workflow:
  - lock script and shot list before recording;
  - render and review one shot at a time with music context, fixing defects in
    ReplayMod, CMA, or the edit pipeline before re-rendering.
  - ReplayMod frame-by-frame rendering eliminates live screen-capture stutter
    and HUD clutter, while external 3D animation tools remain optional for
    bespoke hero close-ups that in-game animation cannot carry.

### Phase 8: markers

- `replay.markers.list` / `add` / `update` / `remove`, including jumping to a
  marker and using markers as cut points for Phase 10 and as shot in and out
  points for the edit pipeline.

### Phase 9: recording control

- `replay.recording.status`, recording markers, pause and resume, and the
  record-singleplayer / record-server / auto-start settings.

### Phase 10: replay files and editor

- File info, rename and thumbnail; deletion only with an explicit confirmation
  argument.
- Trim and cut by markers (ReplayMod's marker processor) and connect replays,
  writing new replays under validated names.

### Phase 11: settings and extras

- `replay.settings.get` / `set` for an allowlist of ReplayMod settings across its
  modules.
- Extras: full brightness, player overview (hide players), 360/advanced
  screenshots.
