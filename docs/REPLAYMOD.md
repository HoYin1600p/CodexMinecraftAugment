# ReplayMod integration (`replay.*` and `actor.*` actions)

CMA can drive ReplayMod (`replaymod`, Forge 1.18.2 port) the way a person uses it:
open a replay, play, pause, change speed, jump on the timeline, move the camera,
build camera paths, place markers, render videos and control recording. CMA can
also stage the scenes that get recorded, with scripted actor players under names
and skins we choose. The goals are runtime QA of ReplayMod itself and producing
top-quality (AAA trailer grade) Vault Hunters 3 Remastered videos without
hand-driving the GUI.

## Quality bar

The current MasuCraft server trailer (YouTube `ewCXGMmf5lA`, 2:43, 1080p60) is the
video to beat. Its camera moves are smooth and it uses shaders, a warm grade and a
letterbox. A frame-by-frame review (2026-10-29) found that its weak spots are
content and editing, not the camera:

- About 25 s of flat GUI screenshots (shops, crates, kits, cosmetics) over a
  blurred background.
- No vault gameplay, combat, bosses or loot.
- Near-empty streets, so the server looks inactive.
- About 5 s average shot length and an 11 s end card.
- One underexposed, nearly black section (1:56 to 2:11).
- The same white flash or light-leak transition used about 10 times.
- Five different title styles, and one claim repeated.

Better camera paths and renders alone therefore do not beat it. The plan below also
adds actors (populated, staged scenes), an edit pipeline and a reference trailer
with measurable acceptance criteria.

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

Each phase ends with focused tests, `./gradlew clean build`, live QA in the
disposable ReplayMod QA instance through CMA, this document, the handbook action
table and a `docs/agent/CHANGE_FINGERPRINTS.md` row. A phase that changes ReplayMod
also builds `:1.18.2-forge:bundleJar` in the fork, installs that jar in the QA
instance and verifies the change in a live render with a frame review.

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

Live-verified on 2026-10-29 in VH3 Remastered singleplayer:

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
  frames, stutter, underexposed and clipped shots, and sudden chunk pop-in for a
  rendered file. It folds in the animation pipeline's `flicker.py` and its black
  and freeze detection. Every render is checked with it before review.
- `ui.capture` for menu inserts: CMA renders the current screen at a chosen GUI
  scale onto a transparent background (still or short sequence), so menus can be
  composited cleanly instead of screenshotted over the world.

### Phase 6: trailer edit pipeline

Lives outside CMA and ReplayMod; its folder and area line are created when the
phase starts. It starts from the MasuCompanion trailer tooling and its lessons in
`~/.claude/docs/minecraft/minecraft-animation-pipeline.md`:

- `analyze-music.py`: librosa beat grid.
- `compose.py`: FFV1 shot assembly, captions, music and loudnorm.
- `mg-render.mjs`: time-pure HTML motion graphics.
- `flicker.py` and `preview.py`.
- `edit.json`: the edit plan.

These live in that project's scratch
`movie/tools/` and get generalised for ReplayMod shots instead of rewritten.

- Input:
  - `edit.json`: shots (ReplayMod or Blender renders with in and out points),
    titles, transitions, music track and grade;
  - a brand kit: logo, fonts, colours, one title style and the end card.
- Output: a rendered master (1080p60 and 4K60) and the same edit as a Kdenlive
  project for hand tweaks.
- Every shot start snaps to the music's beat grid.
- Grade with a LUT and per-shot exposure; transitions from a small fixed set with
  a repeat limit.
- Needs from the owner: a licensed music track, the logo (PNG or SVG), brand fonts
  and colours. Kdenlive is installed through pacman.

### Phase 7: reference trailer

A MasuCraft trailer made end to end with this pipeline that beats the one in
[Quality bar](#quality-bar):

- Shot list: spawn fly-throughs, populated streets and shops (actors), a party
  entering a vault, vault combat and a boss, loot, crates and cosmetics shown in
  the world with short menu inserts, golden hour and night shots.
- Filmed on a copy of the MasuCraft spawn world in the QA instance, with 1 to 2
  extra CMA clients joining over LAN as hero players where real gameplay is
  needed. Those clients need `allowMultiplayerControl = true`, which is allowed
  because they are disposable QA clients on a private local world.
- Acceptance criteria:
  - average shot length of 3 s or less;
  - at least 40% gameplay;
  - no menu insert longer than 2 s;
  - every frame passes frame QC: no stutter or pop-in, no shot underexposed;
  - no HUD leaks;
  - one title style;
  - no transition used more than 3 times;
  - end card of 4 s or less.
- The owner's video workflow applies:
  - script and shot list approved before production;
  - one shot at a time (render, preview clip with music, approval, next shot),
    tracked in a `FIXES.md`;
  - characters never walk through terrain;
  - no flicker.

  ReplayMod renders carry world and gameplay shots. ReplayMod renders frame by
  frame, so the stutter, flat light and HUD clutter of screen captures do not
  apply. Blender (the animation pipeline) remains the tool for hero close-ups
  that in-game animation cannot carry.
- Every shot is reviewed frame by frame; each defect is fixed in ReplayMod, CMA or
  the edit pipeline, then the shot is re-rendered.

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
