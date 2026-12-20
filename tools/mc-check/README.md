# mc-check: data-driven in-game checks on top of CMA

One runner (`Invoke-McCheck.ps1`) plus one JSON spec per check replaces the hand-written
`verify-<version>-<loader>.ps1` scripts. The runner names no mod, Minecraft version or loader; the
spec holds all of that, and `${variables}` switch a spec between versions and loaders.

```
tools/mc-check/
  Invoke-McCheck.ps1     runner (PowerShell 7)
  McCheck.Lib.ps1        functions behind it (validation, expansion, CMA calls, log grouping, report)
  nbt_level_name.py      stdlib helper: set/read level.dat LevelName
  capture_diff.py        Pillow helper behind the captureDiff step
  mc-check.schema.json   JSON Schema of the spec (editor completion: "$schema": "../mc-check.schema.json")
  examples/alias-removal.spec.json   sample end-to-end verification spec
  examples/fixtures/alias-checks.json  sample forEach fixture used by alias-removal.spec.json
tools/tests/mc-check.tests.ps1, test_nbt_level_name.py   tests (no client needed)
```

## Running

The runner launches a client and runs for minutes, so it follows the CMA rules: start the CMA session
first, run it through `Invoke-CmaLoggedCommand.ps1 -File` from the CMA checkout, in the background.
Pass the runner's own arguments as `-ArgumentListJson` (no quoting problems):

```powershell
pwsh -NoProfile -File scripts/agent/Invoke-CmaLoggedCommand.ps1 `
  -File "tools/mc-check/Invoke-McCheck.ps1" `
  -ArgumentListJson '["-Spec","<spec.json>","-Instance","MyInstance","-Var","loader=fabric,mcVersion=1.21.1"]'
```

Always do a dry run first: `-WhatIf` builds everything and prints the CMA calls (and batch files) that
would run. It starts nothing and changes nothing.

| Parameter | Meaning |
| --- | --- |
| `-Spec` | spec JSON (required) |
| `-Instance` | Prism name or folder id; overrides `spec.instance` |
| `-Jar` | jar to install; overrides `spec.jars[instance]` and `spec.jar` |
| `-Var a=1,b=2` | variables, comma-joined (under `pwsh -File` the parameter cannot be repeated); override `spec.vars` |
| `-VarJson '{"a":"1"}'` | the same as JSON, for values that hold commas or `=` |
| `-CmaRepo` | CMA checkout; default: the enclosing CMA checkout (or `$env:CMA_ROOT`) |
| `-GameDir`, `-PrismRoot` | the instance's `.minecraft`; default: looked up under Prism's `instances` folder (`$env:APPDATA/PrismLauncher` on Windows or `$XDG_DATA_HOME/PrismLauncher` / Flatpak on Linux) by folder id or `name=` in `instance.cfg` |
| `-WorkDir` | batch files and `last-run.json`; default `<CMA_CODEX_WORKSPACES_ROOT or %LOCALAPPDATA%/codex-workspaces on Windows / ${XDG_DATA_HOME:-$HOME/.local/share}/codex-workspaces on Linux/macOS>/CodexMinecraftAugment/scratch/mc-check/<spec name>` |
| `-Transport` | bridge transport: `http` (default, in-process loopback HTTP) or `process` (spawns `cma-agent.ps1` per action); env override `MCCHECK_TRANSPORT` |
| `-Json` | print the result as one JSON object instead of the table |
| `-WhatIf` | dry run |
| `-KeepClient` | do not quit the client at the end (an aborted run still quits it); the log is scanned while it runs |
| `-NoLaunch` | a client from an earlier `-KeepClient` run is open: no quit, install or launch. Runs `key.release_all`, `screen.close`, `client.disconnect` (title screen), makes a fresh world copy, `screen.enter_world` + `wait.world`, then setup and steps. The log scan starts at the byte offset `latest.log` had when the run began; crash reports are tracked against a baseline snapshot of `crash-reports/` taken right before `ready`. Fails the run (nothing launched) when the disconnect fails, so the caller can launch fresh. |
| `-NoPreQuit` | skip the initial pre-launch quit (used by bulk runners after verifying no foreign JVM is running) and enable ownership-guarded cleanup |
| `-ExpectedProcessId`, `-ExpectedProcessStartTimeUtc` | bind cleanup and `restart` quits strictly to an already-acquired JVM identity; must be passed together (exits 2 if either is missing or invalid) |

`-KeepClient` and `-NoLaunch` let a caller run many specs against one client: first a normal run with `-KeepClient`, then
`-NoLaunch -KeepClient` for each further spec, and a final `cma-instance.ps1 quit`. Without them the flow is unchanged
(quit, install, launch, run, quit).

Exit codes: `0` every check passed, `1` a check or phase failed (or the client would not exit),
`2` bad spec or arguments (nothing was started).

## What a run does

1. `cma-instance quit` (a client still running before the test stops the run).
2. `cleanBefore` files deleted (only inside the game folder).
3. `world.copyFrom` copied fresh into `saves/<world>`, marker file written, `level.dat` LevelName set.
   The runner only ever replaces a folder that holds its marker file and refuses anything else.
4. `copyBefore` items copied into the game folder (after the world copy, so a datapack can go into
   `saves/<world>/datapacks`).
5. `cma-instance install-mod -Jar ... [-Match installMatch]` when a jar is given.
6. `cma-fast-session ready` for the world, then `options.settleMs` (default 3000) of settle time.
7. `setup` commands, then `steps`. Adjacent `cmd`/`tp` steps go out as one `cma-native-plan commands` batch
   (unless `options.batchCommands` is false); every other step is a `cma-agent do` call.
8. `cma-instance quit` always runs, even after a failure; a client that does not exit is a FAIL (the
   runner never force-kills; report the PID).
9. After the client has exited: log scan, new crash reports, `collect` copies, report.

## Spec format

Full detail: `mc-check.schema.json`. Unknown keys are errors, so typos fail fast (exit 2).

```json
{
  "instance": "MyInstance",                  // or -Instance
  "jar": "${modJar}",                        // or "${env:EXAMPLE_MOD_JAR}", or "jars": {"<instance>": "..."}
  "installMatch": "examplemod-*.jar",
  "vars": { "loader": "neoforge", "ver": "1.0.0" },
  "world": { "name": "Test World", "copyFrom": "Source Save", "renameLevel": true },
  "cleanBefore": ["mod/cache/x.bin"],
  "copyBefore": [ { "from": "fixtures/pack.zip", "to": "resourcepacks/pack.zip" } ],
  "ready": { "launchTimeoutSeconds": 900 },
  "options": { "settleMs": 3000, "checkRetries": 1, "retryDelayMs": 1000, "feedbackTicks": 4, "batchCommands": true, "failFastOnDisconnect": true },
  "setup": ["gamerule doFireTick false", "weather clear"],
  "steps": [ ... ],
  "log": { "errorPatterns": ["/ERROR\\]", "Exception"], "mustMatch": ["mymod"], "failOnErrors": true },
  "collect": [ { "from": "mod/cache/x.bin", "to": "out/x-${loader}.bin" } ]
}
```

(The comments above are explanation only; JSON has none.)

### Variables

`${name}`, `${a.b}` (field of a `forEach` item), `${env:NAME}`, `${name+2}` / `-` / `*` with an integer
(`${c.y+2}`), and `$${` for a literal `${`. An undefined name is a spec error. Precedence: `-Var` over `spec.vars`.
Built in: `instance`, `world`, `jar`, `gameDir`, `workDir`, `specDir` (`specDir` is also available while expanding `spec.vars`); `i` (0-based) and `n` (1-based) inside
`repeat`/`forEach`. A string that is exactly one `${...}` and resolves to a number becomes a number in
`action.args`, `use.aim` and similar JSON arguments.

### Steps (exactly one kind per step)

| Step | Meaning |
| --- | --- |
| `{"cmd": "setblock ...", "ticks": 4, "required": false}` | slash command. A failure is a WARN unless `required` (or `options.strictCommands`). |
| `{"tp": "x y z [yaw pitch]"}` | `tp @s ...` |
| `{"check": {"name", "execute": "if block ...", "retries", "retryDelayMs", "onFail": [steps]}}` | runs `execute <text>`; PASS = command succeeded, was not rejected, feedback holds no `failed`. `onFail` (cmd/action steps) runs after the last failed attempt and its answers are added to the detail. |
| `{"checkData": {"name", "command": "data get ...", "expectContains", "expectNotContains", "expectMatches", "retries"}}` | PASS = command succeeded and the feedback satisfies every expectation (string or list; `expectMatches` is a regex). |
| `{"use": {"item", "aim": [x,y,z], "expectedId", "name", "settleMs"}}` | holds `item` in the main hand, then `world.aim.block` and `world.use.block` (with `expectedId` as the guard). `name` reports the click itself as a check; otherwise a failed click is a WARN. |
| `{"capture": {"name", "reason"}}` | `observe.capture`; the image path goes in the report. |
| `{"sleepMs": 1500}` | wait |
| `{"repeat": {"times": 2, "steps": [...]}}` | repeat with `${i}`/`${n}` |
| `{"forEach": {"file": "list.json" \| "items": [...], "as": "c", "steps": [...]}}` | one pass per item of a JSON list (file relative to the spec); fields via `${c.field}` |
| `{"action": {"id": "world.inspect.blocks", "args": {...}, "name": "optional", "expect": [...], "scriptExpect": "checks/x.py", "retries": 0, "retryDelayMs": 1000}}` | any CMA action; `name` makes it a check. Without `expect` it passes on `status == SUCCEEDED`. With `expect` it also asserts on the response JSON (see below); `scriptExpect` hands the response to a Python script. |
| `{"clickWidget": {"text": "Pillar IDs"}}` | find a widget on the open screen and click its centre (see "Clicking widgets and text"). |
| `{"clickText": {"matches": "^S-P\\d+$"}}` | find drawn text and click it. |
| `{"captureDiff": {"name", "a", "b", "region": [x,y,w,h], "minChangedFraction"}}` | compare two earlier `capture` steps (see "Comparing captures"). |
| `{"restart": {"world": "${world}", "files": [{"delete": "..."}, {"copy": {"from", "to"}}]}}` | quit the client, change files, launch and enter the world again (see "Restarting"). |

### Asserting on an action's response (`expect`)

`expect` is a list of expectations; all must hold, and the step becomes a PASS/FAIL check (named `name`, else
`action: <id>`). Each entry has a `path` and exactly one operator. The response is what the bridge returns,
`{"status", "message", "data": {...}}`, so paths normally start with `data.`.

| Part | Meaning |
| --- | --- |
| `path` | dots and indexes: `data.screen.title`, `data.widgets[0].text`, `data.items`. `[*]` collects every element (`data.sounds[*].id`). |
| `equals` | string, number or bool. Numbers compare numerically (`7` equals `"7"` and `7.0`), text compares exactly. |
| `contains` | substring of a string; for an array, any element whose JSON text contains it. |
| `matches` | .NET regex, case-sensitive (`(?i)` to ignore case), searched anywhere in the value's text. |
| `exists` | `true` or `false`; a missing path fails every other operator. |
| `gte` / `lte` | number (a numeric string such as a block property `"7"` counts). |
| `count` | length of the array at `path` compared with `{"gte": n}`, `{"lte": n}` and/or `{"equals": n}`. |

With `[*]`, `equals`, `contains`, `matches`, `gte` and `lte` pass if any collected value passes; `exists` needs at
least one value; `count` counts the collected values. A failing step lists each failed expectation with the
actual value (cut at 200 characters), for example
`status=SUCCEEDED | data.screen.title equals 'Anvil' but was 'Crafting'`.

`retries` (default 0) and `retryDelayMs` (default `options.retryDelayMs`) re-run the action until it answers
`SUCCEEDED` and every expectation holds, so a test can poll something slow or random. Only use retries on read
actions; a retried action runs again in full. A PASS after a retry shows `[attempt N]`.

A tooltip: `screen.inspect` with `includeText=true` returns every string and item tooltip the screen drew
(`observe.hover_capture` only returns a screenshot path and `tooltipContentVerified: false`, so hover first, then
read the text):

```json
{ "action": { "id": "observe.hover_capture", "args": { "menuId": 1, "slotIndex": 36, "modifiers": 1 } } },
{ "action": { "id": "screen.inspect", "args": { "includeText": true }, "name": "sword tooltip shows damage",
    "expect": [
      { "path": "data.textCapture", "equals": "complete" },
      { "path": "data.text[*].text", "contains": "Attack Damage" },
      { "path": "data.text[*].text", "matches": "^\\+?\\d+(\\.\\d+)? Attack Speed" }
    ] } }
```

Polling a crop until it is fully grown:

```json
{ "action": { "id": "world.inspect.block", "args": { "x": 10, "y": 64, "z": 10 }, "name": "wheat reaches age 7",
    "retries": 30, "retryDelayMs": 2000,
    "expect": [ { "path": "data.id", "equals": "minecraft:wheat" }, { "path": "data.properties.age", "gte": 7 } ] } }
```

Useful response paths (CMA 1.18.2 edition and main branch; the 26.x editions flatten `data.screen.*` to `data.*`,
so check the running schema with a real call when unsure):

| Action | Paths |
| --- | --- |
| `screen.inspect` | `data.screen.className`, `data.screen.title` (26.x editions: `data.class`, `data.title`; 1.18.2 edition also `data.open`, `data.width`, `data.height`), `data.widgets` (count: `data.widgetCount`), `data.widgets[0].text`, `data.widgets[*].text`, `data.widgets[*].actionable` (editions: `active`, `visible`), `data.fingerprint`. With `includeText=true`: `data.textCapture` (`complete`, `truncated`, `no_font_calls`, `no_frame`), `data.text[*].text`, `data.text[*].source` (`font`, `item`, `tooltip`), `data.text[*].x`/`y`/`color`. |
| `inventory.inspect` | `data.slots` (non-empty slots only), `data.slots[*].item`, `data.slots[*].count`, `data.slots[*].name`, `data.slots[*].slot`, `data.slots[*].role` (`hotbar`/`main`), `data.selectedSlot`, `data.carried`, `data.menuId`, `data.fingerprint`. |
| `observe.hover_capture` | `data.captured`, `data.latestImagePath`, `data.screenClass`, `data.menuId`, `data.slotIndex`, `data.renderedFrames`, `data.tooltipContentVerified` (always false). No tooltip text: use `screen.inspect includeText=true`. |
| `world.inspect.block` | `data.loaded`, `data.id`, `data.properties.<name>` (values are strings, for example `data.properties.age`), `data.pos.x`/`y`/`z`. |

`saveAs` (storing a response for later `${name.path}` references) is not supported: variables are expanded for
the whole spec before the client starts, so a runtime value cannot feed a later step. Use `retries` to wait for
a value instead.

### Asserting with a script (`scriptExpect`)

When the paths and operators of `expect` are not enough (arithmetic across values, a lookup in a data file), give the
action a Python script: `"scriptExpect": "checks/h0984.py"` (relative to the spec's folder, or absolute; a missing
file is a spec error, exit 2). The runner starts `python -B <file>` and writes the action's whole response JSON
(`{status, message, data}`) to its stdin. **Exit 0 is a PASS; stdout is the detail** (cut at 300 characters; on a
failure the exit code and stderr are added). The script runs after `expect` holds, once per `retries` attempt, so
the two combine and polling works. A step with only `scriptExpect` is reported as `action: <id>` unless it has a
`name`.

```python
import json, sys
response = json.load(sys.stdin)
total = sum(slot["count"] for slot in response["data"]["slots"] if slot["item"] == "minecraft:oak_log")
print("oak logs:", total)
sys.exit(0 if total == 12 else 1)
```

### Clicking widgets and text (`clickWidget`, `clickText`)

```json
{ "clickWidget": { "text": "Pillar IDs" } }
{ "clickWidget": { "idPrefix": "exampleconfigscreen.button.others", "name": "open Others tab" } }
{ "clickText":   { "matches": "^S-P\\d+$", "index": 1, "button": 0, "modifiers": 0 } }
```

The runner calls `screen.inspect {includeText: true}`, picks the target and dispatches `ui.click` at its centre.
The 1.18.2/1.21.1 editions (`data.screen.*`, widgets with `actionable`) and the 26.x editions (flat `data.class`,
widgets with `active` + `visible`) are both handled.

| Key | Meaning |
| --- | --- |
| `text` | exact text, ignoring case and surrounding spaces |
| `contains` | substring, ignoring case |
| `matches` | .NET regular expression, searched anywhere in the text |
| `idPrefix` | (`clickWidget` only) start of the widget id, ignoring case; ids such as `exampleconfigscreen.button.off.<hash>` embed the label, so use a prefix |
| `index` | which match to click when several match, 0-based, in the order the screen lists them (default 0) |
| `button` | mouse button 0..7 (default 0, left) |
| `modifiers` | GLFW mask: Shift=1, Control=2, Alt=4, Super=8 |
| `name` | report the click as a PASS/FAIL check; without it a failed lookup is a WARN and a click is silent |
| `retries`, `retryDelayMs` | look the target up again while the screen is still opening (default `options.checkRetries` and `options.retryDelayMs`) |
| `settleMs` | wait after the click (default 400) |

At least one selector is required and all given selectors must match. `clickWidget` looks only at widgets that are
clickable (`actionable`, or `active` and `visible`) and have x, y, width and height; it clicks the middle. A
matching widget that is disabled is not clicked, and the failure says so. `clickText` looks at `data.text[*]`
(`font` and `item` entries, never `tooltip`) and clicks the middle of the text. The 1.18.2 edition reports only the
top-left `x`/`y` of text, so the width is estimated at 5.5 px per character and the height at 8 px (an `item` icon
is 16 x 16); an entry that carries `width`/`height` uses them. When nothing matches, the failure names the
selector, the screen class and title, and how many widgets and text entries were seen.

### Comparing captures (`captureDiff`)

```json
{ "capture": { "name": "before" } },
{ "cmd": "setblock 1 -60 1 minecraft:glowstone" },
{ "capture": { "name": "after" } },
{ "captureDiff": { "name": "glowstone lights the scene", "a": "before", "b": "after",
                   "region": [800, 400, 400, 300], "minChangedFraction": 0.01 } }
```

`a` and `b` name two earlier `capture` steps of the run (anything else is a spec error before launch). The
comparison uses the copies the runner keeps in `<work dir>/shots/` at capture time, because CMA rotates its own
image history. A pixel counts as changed when any colour channel differs by more than `threshold` (default 16, so
render noise and a blinking cursor do not count). `region` is `[x, y, width, height]` in captured-image pixels (the
screenshot's resolution, not the GUI scale), clipped to the image; without it the whole image is compared. Give
`minChangedFraction` (at least this share of the region's pixels changed, `0.01` = 1 %), `maxChangedFraction` (at
most this share changed, for example `0.001` to assert "nothing moved"), or both. Images of different sizes, a
missing file or an empty region fail the step. The helper `capture_diff.py` needs Pillow (`pip install pillow`) and
can be run by hand: `python capture_diff.py a.png b.png --region 10 10 100 50 --threshold 16`.

### Fixture files (`copyBefore`) and relaunching (`restart`)

`copyBefore` is a top-level list of `{"from", "to"}`. `from` is a file or folder, absolute or relative to the
spec's folder; `to` is relative to the game folder and must stay inside it (the same rule as `cleanBefore`; a spec
that breaks it exits with code 2). A folder source is merged into the target folder; existing files are replaced.
The copy runs after the world copy and before the jar install and launch, so it can place a resource pack into
`resourcepacks/` (plus `options.txt`) or a datapack into `saves/${world}/datapacks/dp`.

```json
{ "restart": { "world": "${world}",
               "files": [ { "delete": "saves/${world}/data/examplemod_state.dat" },
                          { "copy": { "from": "fixtures/presets.json", "to": "config/examplemod/presets.json" } } ] } }
```

`restart` quits the client with the same `cma-instance quit` call as the start and end of a run, applies `files`
in order (`delete` removes a file or folder and tolerates it being absent; `copy` is as in `copyBefore`; every
path is checked to be inside the game folder before the run starts), then runs the same staged ready as the
first launch into `world` (default: the spec's world), including the Experimental Settings handling and the
launch watchdog, and waits `options.settleMs`. The `setup` commands do not run again, and the world is not
recopied, so state saved by the first session is what the second session loads. The result is an `INFO` line;
a client that will not exit, or a world that will not load, aborts the run (later steps need a client). Only the
log of the last session is scanned at the end (`logs/latest.log` is rotated on launch). `restart` is a
top-level step: it is not allowed inside `onFail`.

### Log, crashes, collect

`log` greps `logs/latest.log` (case-insensitive regexes): a line is an error when it matches an
`errorPatterns` entry (default `/ERROR\]` and `Exception`), matches `mustMatch` if set (for example the mod id),
and matches no `ignorePatterns` (stack-trace frames are skipped unless `includeStackFrames`). Errors are grouped by
a normalised key: `groupBy` is a list of `timestamp`, `uuid`, `hex`, `numbers`, `whitespace` (default
`timestamp`, `uuid`, `numbers`), after any custom `normalize` rules `{pattern, replacement}`. The report shows the
count and a sample per group, plus up to `maxShow` lines matching `showPatterns`. `failOnErrors` (default true)
and `failOnCrash` (default true) decide whether they fail the run. Crash reports are tracked against a
baseline snapshot of `crash-reports/` refreshed right before `ready`; when `failOnCrash` is true, any new or
modified crash report aborts the run mid-spec (`aborted: true`, `abortReason: "crash_report"`). Unreachable
bridge errors (`"bridge_lost"`) and unexpected world-unload/disconnect errors while expecting to be in a world
(set after `ready`/`restart`/`wait.world`, cleared before `client.disconnect`/`vault.exit`/`replay.exit`;
`"client_disconnected"`, opt-out via `options.failFastOnDisconnect: false`) also fail fast while still running
the final quit. Benign idempotent setup/reset command no-ops (when not `required` and not `strictCommands`) are
counted in `counts.suppressedWarnings` and recorded (up to 200 entries) in `suppressed` instead of inflating
`WARN` rows. `collect` copies files (SHA-256 recorded) after the client has exited.

## Robustness built in

- The bridge prints text before its JSON: the runner parses the first complete, valid `{...}` object.
- Every process is started with an argument list, never a joined string, and JSON arguments are one value, so
  PowerShell `-ArgumentList` mangling and quote loss cannot happen between the runner and CMA.
- The first action right after world load can flake: `options.settleMs` (default 3 s) after ready, and
  `options.checkRetries` (default 1, per check `retries`/`retryDelayMs`) re-run a failed check; a PASS after a retry
  shows `[attempt 2]`.
- Lightning, particles and anything timing-sensitive: put a `sleepMs` step before the check and use
  fractional centre coordinates (`x.5`) in the `summon`; there is no runner magic for it.
- The runner never creates files in a repository: batch files and results go to `-WorkDir` (the shadow workspace).

## Converting a hand-written script

Setup commands and `Cmd` calls become `cmd`/`tp`; `Test`/`Do-Action` + `execute` become `check`; loops over
data become `forEach` (data file or inline `items`); `Start-Sleep` becomes `sleepMs`; hard-coded instance, loader,
world and jar become `instance`, `vars`, `world`, `jar`. See `examples/alias-removal.spec.json`:
`-Instance 'MyFabricInstance' -Var loader=fabric -WhatIf` dry-runs it directly (for a live run, also pass
`-Jar <path-to-mod-jar>` or `-Var modJar=<path>`).

## Tests

```
pwsh -NoProfile -File tools/tests/mc-check.tests.ps1
python -B -m unittest discover -s tools/tests -p "test_*.py"
```

The end-to-end cases run the real runner against a stub CMA repository (scripts that log their arguments and
return canned JSON), so no Minecraft client is ever started.
