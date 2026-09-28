# Prism-to-Codex Control

## Purpose

`scripts/prism-codex.ps1` is the machine-readable boundary between Codex and
Prism Launcher. It discovers instances from Prism's configured root, resolves a
human display name to the exact instance folder ID, reports whether its game is
running, and submits an official Prism `--launch` request without desktop control.

Prism remains the launch authority. CMA does not construct Minecraft classpaths,
choose Java, or reproduce JVM arguments. Every launch therefore uses the account,
Java executable, memory limits, environment, pre-launch commands, and JVM options
already saved in Prism.

All responses are JSON. Every invocation also appends a timestamped JSONL record
under `prism-runtime/<UTC-date>/events.jsonl`. No account tokens are included.

## List Instances

```powershell
.\scripts\prism-codex.ps1 list
```

Each record includes the exact `instanceId`, display `name`, instance path, game
root, Minecraft/loader versions, Java override flags, and running process state.
When available it also includes CMA's validated runtime-registry path, process,
lifecycle phase, focus, active control action, bridge address, and update time.

Prism packs in this installation use both `<instance>/.minecraft` and
`<instance>/minecraft`. CMA scores both candidates using the live bridge registry
and normal game markers (`mods`, `config`, `options.txt`, `logs`, and `saves`) and
returns the populated root. An empty instance with neither layout still defaults to
`.minecraft` until Prism creates its game directory.

## Resolve a Name

```powershell
.\scripts\prism-codex.ps1 resolve -Instance 'CMA Remastered'
```

Exact folder IDs take priority over display names. Display names must resolve to
one instance; ambiguous names fail with the matching IDs instead of launching an
arbitrary pack. Fuzzy matching is intentionally not used.

## Status

```powershell
.\scripts\prism-codex.ps1 status -Instance 'CMA Remastered'
```

The result reports whether a Java process contains that instance or game-root
path and includes its process ID when found.

## Launch

```powershell
.\scripts\prism-codex.ps1 launch -Instance 'CMA Remastered'
```

The launch operation:

1. Resolves the display name to the exact folder ID.
2. Reuses an already-running game unless `-ForceNew` is supplied.
3. Locates the normal installed Prism executable.
4. Submits `--launch <instance-id>` asynchronously with no GUI navigation.
5. Returns immediately by default so CMA can begin adaptive bridge polling.

Optional arguments:

```powershell
-Profile '<Prism account profile name>'
-OfflineName '<Minecraft username>'
-Server '<host[:port]>'
-WaitForGameSeconds 120
-ForceNew
-DryRun
```

`-OfflineName` passes Prism's `--offline <name>` for local offline-mode test networks
whose QA players have no Prism account. It accepts only a 3-16 character Minecraft
username (letters, digits, underscore) and cannot be combined with `-Profile`.

`-DryRun` resolves and validates everything but does not start a process. Use
`-WaitForGameSeconds` only when a caller specifically needs a Java process ID;
normal CMA startup should return immediately and wait for its bridge instead.

Custom Prism locations can be supplied with `-PrismRoot` and `-PrismLauncher`.
The defaults are `%APPDATA%\PrismLauncher` and the normal per-user/system Windows
install locations. On Linux they are `$XDG_DATA_HOME/PrismLauncher` (else
`~/.local/share/PrismLauncher`, then the Flatpak data directory) and `prismlauncher`
on `PATH`; launch runs Prism in its own session with output in the `prism-runtime`
log so the client outlives the calling script.

## Fast CMA Startup

`cma-fast-session.ps1` uses this interface automatically. `GameRoot` is optional:

```powershell
.\scripts\cma-fast-session.ps1 ready `
  -InstanceName 'CMA Remastered' `
  -WorldName 'CMA Test'
```

The fast session resolves the game root and bridge port, asks Prism to launch only when the CMA
bridge is not already available, polls bridge readiness adaptively, and then uses
one process for the complete action sequence. It never needs to find or click the
Prism window.

Use exact `-WorldName` for instances with multiple saves. Zero-based
`-WorldIndex` is supported when necessary; with neither selector, automatic entry
requires exactly one save.

## Upgrade and Settings Safety

Prism stores installed program files separately from its application data. On a
normal Windows installation, launcher settings, accounts, icons, and instances
are under `%APPDATA%\PrismLauncher`; replacing the application under
`%LOCALAPPDATA%\Programs\PrismLauncher` does not replace that data. On Linux the data
is under `$XDG_DATA_HOME/PrismLauncher` (normally `~/.local/share/PrismLauncher`, or the
Flatpak data directory) and a package-manager upgrade of `prismlauncher` leaves it intact.

Before a launcher upgrade:

1. Confirm no Minecraft game is running.
2. Close Prism so configuration writes are complete.
3. Back up top-level launcher files, custom launcher assets, and each instance's
   root metadata and `patches` directory.
4. Record a backup manifest and SHA-256 hash.
5. Install the official current stable package.
6. Verify the launcher version, instance count, and hashes of
   `prismlauncher.cfg` and `accounts.json` before launching a game.

The local migration from Prism `9.4` to `11.0.3` followed that procedure. Its
machine-local backup is documented in the corresponding CMA evidence archive;
credentials and absolute account data are not committed to Git.

## Verification

Run the isolated discovery/resolution test without launching Prism or Minecraft:

```powershell
.\scripts\tests\Test-PrismCodex.ps1
```
