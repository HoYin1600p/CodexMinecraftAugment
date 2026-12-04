# GUI helpers, the update-feed step, and test-jar install/restore (Claude Code)

These helpers ship with the Claude skill, so the installed copy
(`%USERPROFILE%\.claude\skills\cma-work\scripts\`, override root `CMA_CLAUDE_SKILLS_ROOT`) has them. They
resolve the CMA checkout like `Start-CmaWork.ps1` (`-CmaRoot`/`-RepositoryRoot`, `CMA_ROOT`, the current
directory, this copy's repository, then the saved package state), so run them from anywhere. Run them through
the logged-command wrapper like every other command after startup.

## `Get-CmaUpdates.ps1 [-Acknowledge]` - the step right after `Start-CmaWork`

```powershell
pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1"
pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Get-CmaUpdates.ps1" -Acknowledge
```

- Run it immediately after `Start-CmaWork`, before launching or controlling any client. Read every unread
  entry in full: CMA behavior changes between packages (widget bounds units, redaction, close rules, new
  actions, a new JAR that a running client has not loaded). Never filter or truncate the `Start-CmaWork`
  output either; the feed it prints is the same data.
- It lists `updates/feed.jsonl` entries newer than the last acknowledged sequence, with `ATTENTION` flags
  (new JAR, skill change, geometry, secret handling, close rules, actions).
- Acknowledge only after reading and acting on the entries. The seen-sequence is kept in the shadow workspace
  at `logs\claude-feed-seen.txt` (override: `-SeenFile`; replay: `-Since <n>`).

## `CmaGuiHelpers.ps1` - in-game GUI checks of mod screens

Use it only with the owner's permission, inside an open `cma-work` session, for checking a mod's own
screens (config GUIs, panels) through `screen.inspect`, `ui.click`, `ui.replace_text` and `observe.capture`.
Dot-source it in the same logged command that uses it:

```powershell
. "$HOME\.claude\skills\cma-work\scripts\CmaGuiHelpers.ps1" -InstanceName '<Prism name or folder>' [-ShotDir <dir>]
```

`-InstanceName` (aliases `-InstanceFolder`, `-Instance`) uses the checkout's `cma-instance-bridge.ps1`, the same
resolver as `cma-agent.ps1 -InstanceName`, so no token file or base URL is typed. `-ShotDir` defaults to
`<shadow>\artifacts\screenshots\<yyyy-MM-dd>`; `-RepositoryRoot` and `-PrismRoot` are optional. The instance
must be running with a live bridge.

| Function | Use |
| --- | --- |
| `Open-ModConfig 'modid'` | Pause menu, then the Forge config screen of that mod |
| `Set-CanvasScale -CanvasWidth w -CanvasHeight h` | Only for screens that scale their own canvas; auto-detects whether bounds are GUI units (CMA from 2026-10-03) or canvas units |
| `Describe` | Widget list; text-field values of secret-looking fields print `<hidden>` |
| `ClickText '<regex>' [-Index n]` | Click the widget whose text matches |
| `SetField '<id or text regex>' 'value'` | Focus a text field and replace its value. A mod input that is not an `EditBox` (listed as a generic widget) is matched by text, id or class name, clicked, emptied with Ctrl+A and typed into |
| `Shot 'name'` | Capture and keep a named copy (the capture itself is overwritten by the next one) |
| `PngShot 'name' [-Crop w,h \| x,y,w,h] [-KeepPointer]` | Full-quality PNG through F2 (lossless, full framebuffer; `Shot` is the bridge capture). Parks the pointer in the corner first unless `-KeepPointer` (hover states), waits for the new file and up to 15 s for its closing PNG `IEND` chunk, and crops to `w,h` centered or an exact `x,y,w,h` in framebuffer pixels. Cropping uses System.Drawing on Windows and python3 with Pillow elsewhere. Consecutive calls wait until 11 s after the previous one, because each F2 posts a "Saved screenshot" chat line that stays visible behind open screens for 10 s. Use it for showcase and before/after images |
| `Close-AllScreens` | Close open screens before finishing |
| `Status` | Bridge status as an object (`armed`, `controlSession`, event sequence); `status` is a `cma-cli.ps1` operation, not an action, so `Cma 'status'` fails |
| `Cma`, `CmaCli`, `Widgets`, `Val` | Low-level calls the above are built from |

Security: `screen.inspect` and CMA observation snapshots hold the real value of masked text boxes. Never print
text-field values on login or connection screens, and scrub them from the shadow logs afterwards. Close the
screens and quit the client when done (`cma-instance.ps1 quit`).

## `cma-instance.ps1` test-jar helpers

```powershell
pwsh -NoProfile -File .\scripts\cma-instance.ps1 list
pwsh -NoProfile -File .\scripts\cma-instance.ps1 install-mod -Instance '<name or folder>[,<name>...]' -Jar <jar> [-Match <glob>] [-Force]
pwsh -NoProfile -File .\scripts\cma-instance.ps1 install-mod -Instance '<name or folder>[,<name>...]' -Auto
pwsh -NoProfile -File .\scripts\cma-instance.ps1 install-mod -Instance '<name or folder>' -Restore <backup dir>
```

- `list` prints every Prism instance as `{instanceId (folder), name (display), running, processId}`. Prism
  display names can differ from folder names, and two instances can have look-alike names: list first
  instead of guessing.
- `-Instance` takes a folder id or a display name (folder id wins when both match). An ambiguous display name
  or an unknown name is refused, and the error names the candidates or close matches.
- `install-mod` reads the jar's own metadata (loader file, Minecraft range) and refuses a jar whose loader or Minecraft
  version does not fit the instance (`-Force` overrides). `-Auto` takes no `-Jar`: it installs the CMA build from the
  package manifest that matches each named instance's Minecraft version and loader (`deploy` likewise builds the
  matching edition instead of always the root Forge 1.18.2 jar).
- `install-mod` backs the replaced jars up to `<instance>\mods\.cma-backups\<UTC>` and writes `restore.json`
  there. The result's `backup` field is the directory to pass to `-Restore`.
- `-Restore <backup dir>` takes exactly one `-Instance` and no `-Jar`. It refuses a running instance, a backup
  of another instance and any backed-up jar whose SHA-256 no longer matches, before changing anything. Then it
  moves the installed test jar aside (to `mods\.cma-backups\<UTC>-restore`, never deleting it), copies the old
  jars back and re-verifies their hashes. Exit codes: 0 ok, 1 refused or failed (nothing left half-done),
  2 bad input.
- Build the CMA jar once per version and install that same jar everywhere; see
  [KNOWN_PITFALLS.md](../../../../docs/agent/KNOWN_PITFALLS.md) in the resolved repository.

Pitfalls for visual and chat-based tests (window size, client-side chat, overwritten captures, shared world
names, camera scenes) are in `docs/agent/KNOWN_PITFALLS.md` of the resolved repository.

## `Remove-SecretFromLogs.ps1` - after any screen that held a token

`screen.inspect` and observation snapshots record the real value of masked text fields. After an in-game
check that showed a login, token or connection screen, scrub the secret from local evidence without ever
typing it: the script reads it from the mod's config file and replaces it with `[REDACTED-SECRET]` in every
file under the given roots changed in the last `-SinceMinutes`, printing counts and file names only (locked
files, such as a running client's latest.log, are skipped and reported).

```powershell
pwsh -NoProfile -File "$HOME\.claude\skills\cma-work\scripts\Remove-SecretFromLogs.ps1" `
  -ConfigFile "<instance>\config\mymod\mymod.json" -JsonPath twitch.accessToken `
  -Roots "<CMA shadow workspace>\logs" -SinceMinutes 120
```
