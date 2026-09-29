# CMA open-gap batch 1 contracts

## Fresh screen epoch

- `screen.inspect`, `state.full` and `observe.status` return `data.screenEpoch`, read on the client thread
  when the action runs. No companion lease is required.
- `ui.replace_text`, `ui.gesture` and lease-scoped `expectedScreenEpoch` checks recompute the epoch before
  they compare it. Any screen, overlay, GUI-scale or window-size change advances the epoch, including a
  change after the last client tick. A mismatch is rejected with `Stale screen epoch <expected> (current <n>)`;
  read the epoch again and retry.

## Gameplay key input behind menus

- `key.press` and `key.tap` return `FAILED` without pressing anything if a loading overlay is showing, or if
  a screen is open that does not pass events through (for example pause, inventory or chat). Gameplay key
  bindings are not processed in either case, so reporting success would be misleading.
- `key.release`, `key.release_all`, `input.apply` releases and emergency reset stay unconditional.
- To act on a GUI, use `ui.*`, `screen.*` or `observe.click_current`, or close the screen first.

## Automation preparation (explicit opt-in)

- `scripts/package/Install-CmaJar.ps1 -InstanceName <exact> -PrepareAutomation [-DryRun]` refuses a running
  instance. It also prepares an instance whose JAR is already current. It sets `[bridge] enabled = true`,
  `[bridge] autoArmOnStart = true` and `options.txt` `pauseOnLostFocus:false`.
- `scripts/package/Set-CmaAutomationConfig.ps1 -GameRoot <root> [-DryRun]` does the same work alone:
  - It refuses to run if the instance may be running, and fails closed:
    - when `bridge-instance.json` names a live `processId`, unless `processStartedAt` shows the PID was reused;
    - when a `java.exe`/`javaw.exe` command line names the game root or its instance directory, which also
      catches a client that has not written a registry yet. Matching uses exact path boundaries
      (`Test-CmaCommandLineUsesPath`), so a prefix sibling does not match. Java is always searched;
      `-AdditionalProcessNames` can only add names;
    - when the registry cannot be read, processes cannot be listed, or a candidate's command line is
      unreadable. In that case, ask the user to establish the target instance state; never stop unrelated
      processes.
  - It rejects ambiguous TOML and leaves it for a manual fix: a duplicate `[bridge]` table, a duplicate or
    unparsable target key, or a dotted `bridge.<key>`. A commented header such as `[bridge] # note` is
    recognized.
  - It changes only those three values and keeps other fields, comments and line endings.
  - Repeated runs are no-ops.
  - Before writing, it backs up changed files to `<gameRoot>/.cma-backups/automation-<utc>/`.
  - A dry run writes nothing.
- Defaults stay disabled without the switch. The bridge stays loopback-only and bearer-authenticated. No
  token is created; if `config/cma/bridge-token.txt` is missing, the output tells you to launch once with the
  bridge enabled so CMA generates it. Use this only for isolated automation instances, not multiplayer
  accounts you care about.

## Title-screen readiness

- `scripts/cma-fast-session.ps1 ready|run -MenuOnly` skips automatic world entry during readiness only.
  Readiness takes a fresh observation of whatever is currently shown, without calling `screen.enter_world`
  or `wait.world`.
- It does not unload a world that is already loaded or return to a menu.
- It does not restrict the actions in a `run` sequence, which may still include world entry.
- It rejects `-MenuOnly` combined with `-WorldName`, `-WorldFolderId`, `-WorldIndex` or an explicit
  `-EnterOnlyWorld $true`.
- `-EnterOnlyWorld $false` behaves the same as before.

Tests: `ScreenEpochTrackerTest`, `GameplayKeyGuardTest`, `scripts/tests/Test-CmaAutomationConfig.ps1`,
`scripts/tests/Test-CmaFastSession.ps1`.
