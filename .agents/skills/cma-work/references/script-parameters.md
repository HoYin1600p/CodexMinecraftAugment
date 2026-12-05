# CMA script parameters (Codex quick reference)

Quick reference for scripts used from Codex. Authoritative sources are the scripts'
`param()` blocks and `CMA_AGENT_HANDBOOK.md`. Run each as `pwsh -NoProfile -File .\scripts\<name>.ps1 ...`
from the worktree root, through the logged-command wrapper. Use `-InstanceName <Prism name or id>` everywhere;
do not paste `-BaseUrl` / `-TokenFile` by hand.

## Connection rule

`cma-agent.ps1`, `cma-cli.ps1` and `cma-native-plan.ps1` all take `-InstanceName` (optional `-PrismRoot`) and resolve
the live bridge URL and `config/cma/bridge-token.txt` through `scripts/cma-instance-bridge.ps1`. An explicit
`-BaseUrl` / `-TokenFile` still wins for that one value (a full explicit pair skips resolution). `-InstanceName`
beats the `CMA_BASE_URL` / `CMA_TOKEN_FILE` environment defaults. The instance must be running (a live runtime
registry), otherwise resolution fails with "Launch the instance first".

## Scripts

| Script | Operations | Key parameters (default) |
| --- | --- | --- |
| `cma-agent.ps1` | `context`, `state`, `chat`, `players`, `do`, `guide` | `-InstanceName` (required), `-Action`, `-ArgumentsJson '{}'`, `-Goal` (guide filter), `-AfterSequence 0`, `-Limit 50` (1-100), `-TimeoutTicks 1200`, `-WallTimeoutSeconds 180`, `-CompactInventory`, `-PrismRoot`, `-ExpectedProcessId` / `-ExpectedProcessStartTimeUtc` (optional client-session identity guard; refuses dispatch if another client took over the bridge) |
| `cma-cli.ps1` | `ready`, `health`, `status`, `actions`, `schema`, `submit`, `invoke`, `result`, `results`, `cancel`, `reset`, `events`, `observation`, `image`, `artifacts`, `artifact` | `-InstanceName`, `-PrismRoot`, `-BaseUrl`, `-TokenFile`, `-Action`, `-ArgumentsJson '{}'`, `-RequestId`, `-AfterSequence`, `-WaitMillis 0`, `-Category`, `-ArtifactId`, `-OutputPath`, `-TimeoutTicks 1200`, `-WallTimeoutSeconds 180`, `-Compact`, `-Limit 64` |
| `cma-native-plan.ps1` | `submit`, `run`, `status`, `wait`, `events`, `cancel`, `list`, `commands` | `-InstanceName`, `-PrismRoot`, `-BaseUrl`, `-TokenFile`, `-PlanPath`, `-PlanId`, `-WaitMillis 25000` (clamped to the bridge limit), `-AfterSequence`, `-Limit 64`, `-Compact`; `commands` only: `-File`, `-Chunk 150` (1-500), `-FeedbackTicks 3`, `-OnFailure continue\|stop`, `-Json`, `-ChunkTimeoutSeconds 600`, `-RateLimitDelaySeconds 5` |
| `cma-fast-session.ps1` | `ready`, `run` | `-InstanceName` (required), `-WorldName` / `-WorldFolderId` / `-WorldIndex` (pick a save) or `-CreateWorldName` + `-CreateWorldOptionsJson '{"gameMode":"creative","cheats":true,"worldType":"flat","seed":"1","generateStructures":false}'` (only these five keys; `confirmExperimental` is not passed through and keeps its default true, call `screen.create_world` through `cma-agent.ps1 do` to set it) (create one; exclusive with the selectors), `-SequencePath` (run: 1-512 steps), `-MenuOnly`, `-EnterOnlyWorld true|false` (default true), `-KeepForeground true|false` (default false), `-LaunchTimeoutSeconds 900`, `-WorldTimeoutSeconds 900`, `-PrismRoot`, `-PrismLauncher`, `-GameRoot`, `-Port`, `-RuntimeDirectory` |
| `cma-instance.ps1` | `status`, `build`, `deploy`, `launch`, `ready`, `stop`, `quit`, `install-mod`, `restart`, `list`, `configure-bridge` | `-InstanceName` (alias `-Instance`; Prism display name or folder id; install-mod takes `A,B`; not needed for list), `-Restore <backup dir>` (install-mod only), `-WorldName` (alias `-World`), `-WorldFolderId`, `-WorldIndex` (restart/ready: exactly one world selector), `-ModJar` (alias `-Jar`), `-Match` (install-mod glob of jars to replace), `-AllowDifferentModId` (install-mod -Match onto another mod id), `-Auto` (install-mod: the manifest build matching each instance), `-Force` (install-mod / restart: skip the loader and Minecraft-version fit check), `-TimeoutSeconds 900`, `-QuitTimeoutSeconds 60` (alias `-TimeoutSec`), `-ExpectedProcessId` / `-ExpectedProcessStartTimeUtc` (quit only; bind quit, window-close fallback, and retry strictly to one process identity), `-ForceAfterShutdownSeconds <n>` (stop only; owner-only, kills the exact process `n` s after the shutdown markers appear), `-BridgePort`, `-AutoArmOnStart true\|false`, `-AllowMultiplayerControl true\|false`, `-SuppressMouseGrab true\|false`, `-DisableBridge` (configure-bridge only; refuses a running client or a port another instance has enabled), `-DryRun`, `-Json`, `-PrismRoot`, `-PrismLauncher`, `-RuntimeDirectory` |
| `cma-join.ps1` | (none) | Joins already-running clients sequentially to a local/private server (`screen.connect waitForWorld`): `-InstanceName 'A,B'` (required, comma list), `-Address` (required), `-PrismRoot`, `-StaggerSeconds 15`, `-TimeoutSeconds 180`, `-Json`; exit 0 when all join, 1 otherwise |
| `cma-devrun.ps1` | `status`, `install`, `launch`, `quit`, `create-world`, `screenshot`, `invoke` | Gradle mod dev runs (`<project>/<loader>/run`), not Prism: `-Project` and `-Loader fabric\|neoforge\|forge` (both required), `-Jar` + `-BridgePort` (install), `-Action` + `-ArgumentsJson` (invoke), `-Name` + `-OutputPath` (screenshot), `-GameMode Survival\|Creative\|Hardcore` (create-world, default Creative), `-WorldType Default\|Superflat\|Large Biomes\|AMPLIFIED\|Single Biome` (default Superflat), `-TimeoutSeconds 180` (10-1800), `-PrismRoot`, `-DryRun` (install, launch). Linux only (it identifies dev-run clients by working directory) |
| `cma-new-world.ps1` | (none) | `-WorldName` (positional), `-Instance`, `-PrismRoot`, `-TimeoutSeconds 900`, `-NoWorldDefaults` |
| `cma-bridge-ready.ps1` | (none) | `-InstanceName` or `-GameRoot` (exclusive), `-PrismRoot`; verifies process, port, token, authenticated bridge and armed state |
| `prism-codex.ps1` | `list`, `resolve`, `status`, `launch` | `-Instance`, `-PrismRoot`, `-PrismLauncher`, `-Profile`, `-OfflineName` (offline player name for local QA networks), `-Server` (launch with `--server`), `-WaitForGameSeconds`, `-RuntimeDirectory`, `-GameProcessPattern`, `-ForceNew`, `-DryRun` |
| `cma-plan.ps1` | `validate`, `start`, `resume`, `status`, `pause`, `continue`, `cancel`, `resolve` | External (controller-side) plans: `-PlanPath`, `-RunId`, `-Resolution resubmit\|succeeded\|failed` (resolve), `-BaseUrl`, `-TokenFile`, `-Workspace`, `-PollMillis`. Prefer `cma-native-plan.ps1` |
| `cma-controller.ps1` | (long-running) | Persistent controller: `-BaseUrl`/`-TokenFile` or `-InstanceName`/`-GameRoot`, `-PrismRoot`, `-Workspace`, `-EventWaitMillis`, `-ReconnectDelaySeconds`, `-DownloadObservations` |
| `cma-side-by-side.ps1` | (none) | `-Client 'label\|tokenFile\|baseUrl,...'` (two or more), `-StepsPath`, `-OutputDirectory`, `-ContinueOnMismatch`; exit 2 when any step differs |
| `cma-edition-build.ps1` | (none) | `-MinecraftVersion`, `-Loader all\|fabric\|forge\|neoforge`, `-OutputDirectory`, `-MaxWorkers`, `-SharedGradleHome`, `-DryRun`, `-List`, `-RepositoryRoot` |
| `cma-edition-validate.ps1` | (none) | Builds every edition profile, edition directories in parallel (versions sharing a directory in sequence): `-MinecraftVersion` (list), `-MaxWorkers` (per group; 0 = half the cores split across groups), `-LogDirectory`, `-DryRun`. Logs and `summary.txt` per run |
| `cma-edition-parity.ps1` | (none) | `-CommitRange '<base>..<head>'` (classifies commits as `automatic`, `port-candidate`, `forge-only`, `review` per edition), `-RepositoryRoot` |
| `cma-startup-diagnostics.ps1` | (none) | Read-only launch diagnosis: `-GameRoot`/`-InstancePath`, `-CaptureLogBaseline`, `-LogBaseline`, `-Format Json\|Object`, `-ProcessSnapshot`, `-WindowTitles`, `-UpdaterWindowContent`; see `docs/agent/STARTUP_DIAGNOSTICS.md` |
| `agent\Invoke-CmaLoggedCommand.ps1` | (wrapper) | exactly one of `-Command <text>` or `-File <script.ps1>`; `-ArgumentList` / `-ScriptArguments` / `-ArgumentListJson` (File only, values passed intact); `-WorkingDirectory` (default: repo root) |
| `agent\Write-CmaAgentEvent.ps1` | (none) | `-Type finding\|source\|decision\|change\|test\|note\|handoff`, `-Message`, `-Reference`, `-Details` |
| `agent\Add-CmaAgentArtifact.ps1` | (none) | `-Path`, `-Description`: retains an artifact in the evidence session |
| `agent\Add-CmaChangeFingerprint.ps1` | (none) | `-Purpose`, `-Commit`, `-Agent`, `-EvidenceSession`, `-RepositoryRoot`: adds the `docs/agent/CHANGE_FINGERPRINTS.md` row |
| `agent\Get-CmaAgentSession.ps1` | (none) | No parameters; prints the active session for this conversation (`OpenCommands` must be 0 before finishing) |
| `agent\Close-CmaAgentSession.ps1` | (none) | Lower-level close (`-Summary`, `-Outcome`, `-SessionId`, `-OwnerApprovedStaleClose`, `-StaleIdleMinutes`); use `Finish-CmaWork.ps1` instead |
| `Finish-CmaWork.ps1` (skill) | (none) | `-Outcome complete\|partial\|blocked`, `-Summary`, `-GapReview no_gaps\|reported`, `-ClientDisposition none\|closed\|lingering-after-shutdown\|kept-open-owner-request\|kept-open-owner-playing`, `-ClientNote`, `-RepositoryRoot` |
| `limitations\Report-CmaWorkflowGap.ps1` | (none) | `-Task`, `-Phase pre-launch\|launcher\|client-startup\|in-client\|shutdown\|agent-workflow`, `-Expected`, `-Actual`, `-AttemptedRoutes`/`-AttemptedRoutesJson`, `-CmaVersion`, `-UpdateStatus`, `-Category capability\|failure\|verification\|fallback\|known-exemption\|local-setup` (default `capability`), `-WindowsControl not-used\|required\|used\|failed` (default `not-used`), `-Workaround`, `-SuggestedCapability`, `-RelatedReportId`, `-EvidenceReferences`/`-EvidenceReferencesJson`; verify `filed=true` |
| `limitations\Report-CmaWorkflowGapRepeat.ps1` | (none) | `-RepeatOf <report id>`, `-Note`, `-Task`, `-CmaVersion`, `-UpdateStatus` (a linked repeat) |
| `limitations\Report-CmaWindowsControlGap.ps1`, `Submit-CmaWindowsControlGap.ps1` | (none) | Windows-control gap report; `Submit-CmaWindowsControlGap.ps1 -GapId` writes a local outbox unless `-Submit -UserApproved` (GitHub submission needs explicit user approval) |

### Package, update and history scripts

| Script | Key parameters |
| --- | --- |
| `package\Update-CmaPackage.ps1` | `-Operation check\|apply\|auto`, `-ApproveJarInstall`, `-NoFetch`, `-SkillAgent codex\|claude\|all`, `-RepositoryRoot` |
| `package\Get-CmaPackageStatus.ps1` | `-RepositoryRoot`, `-FetchRemote` |
| `package\Install-CmaJar.ps1` | `-InstanceName`, `-JarPath`, `-Force`, `-DryRun`, `-PrepareAutomation`, `-PrismRoot`, `-RepositoryRoot`; installs the manifest build that fits the instance (loader and Minecraft version), refuses a running client |
| `package\Install-CmaSkill.ps1` | `-Agent codex\|claude\|all`, `-DestinationRoot`, `-ClaudeDestinationRoot`, `-Force`, `-DryRun`. Writes to the real home; never run it as a test |
| `package\Publish-CmaEditionJars.ps1` | `-Build`, `-DryRun`, `-SkipMissing`, `-MinecraftVersion`: binds `mod.editions` in `updates/manifest.json` (release only, from `main`) |
| `package\Set-CmaPackagePreference.ps1` | `-JarInstallPolicy automatic\|ask`, `-UpdateChannel stable\|development`, `-InstanceName A,B`, `-PrismRoot`, `-ReplaceInstances` |
| `package\Set-CmaAutomationConfig.ps1` | `-GameRoot`, `-DryRun`, `-AdditionalProcessNames a,b` (launch-optimizer exclusions) |
| `package\Set-CmaClaudeSkillBinding.ps1` | `-Version`, `-RepositoryRoot`: rebinds `claudeSkill` after an authorized edit to `.claude/skills/cma-work`; it does not bind the Codex adapter |
| `package\Test-CmaPackage.ps1` | `-RepositoryRoot` |
| `package\Install-CmaCompanion.ps1` | `-ArchivePath`, `-DryRun` (Minecraft Control companion, explicit authorization only) |
| `history\Register-CmaInstanceHistory.ps1` | `-GameRoot`, `-RepositoryRoot`, `-RuntimeRoot`, `-DryRun`: registers a game root so audits go to the shadow workspace |
| `history\Sync-CmaLocalAuditHistory.ps1` | `-RepositoryRoot`, `-RuntimeRoot`, `-GameRoot` |
| `history\Test-CmaPrivatePaths.ps1` | `-RepositoryRoot`, `-IncludeHistory`: throws when private support or history paths are tracked or staged |
| `history\Install-CmaPrivacyHooks.ps1`, `Move-CmaSupportToShadow.ps1` | `-RepositoryRoot`; `-Apply` (migration only when explicitly in scope) |

## `cma-instance.ps1` behaviour

`prism-codex.ps1 launch -Server <host[:port]>` joins a multiplayer server directly. Launch acceptance
does not prove bridge readiness: wait for a successful `cma-cli.ps1 status` before the first action.

- **Running state.** `list`, `quit`, `install-mod`, `deploy`, `restart`, `stop` and `Install-CmaJar.ps1` share one resolver
  (`scripts/cma-game-process.ps1`). A JVM is the instance's game when it is java/javaw and its `--gameDir` is that
  instance's game root (`processMatch: gameDir`), or when it is the CMA runtime registry's PID with a java/javaw
  image and the start time the registry recorded (`registry`). A Prism/MultiMC launch passes `--gameDir` on stdin, so
  its JVM is also matched by `NewLaunch.jar`/`org.prismlauncher.EntryPoint` plus a `java.library.path` equal to the
  instance's `natives` folder (`prismNatives`) or any path below the instance folder on its command line
  (`prismInstanceDir`). A registry PID failing those checks is reported as
  `staleRegistryPid` / `staleRegistryReason` and never counts as running; another project's JVM that only mentions the
  folder (a Gradle test run) does not count either. A client that crashed before its bridge started (old registry)
  therefore still counts as running, and `install-mod`, `deploy`, `-Restore` and `Install-CmaJar.ps1` refuse it.
- **`quit` without a bridge.** If `client.quit` cannot be delivered (loading-error or crash screen, no bridge) and the
  resolver confirmed the game process, `quit` closes its main window like clicking X: `reason: window_closed_no_bridge`,
  exit 0 once it exited; `still_running_after_window_close` or `no_bridge_window_close_unavailable` exit 1 with the PID.
  It never terminates the process. Linux has no graceful close in the platform layer: it reports the PID and exits 1.
- **`install-mod` fit and `-Auto`.** The new jar's metadata is checked against the instance read from `mmc-pack.json`
  (`minecraftVersion`, `loader` forge/neoforge/fabric): a different loader, or a Minecraft version outside the jar's
  declared range, is refused with the reason unless `-Force`. `-Auto` (no `-Jar`) picks the build from
  `updates/manifest.json` `mod.editions` for each instance and exits 1 for an instance with no matching build.
  `deploy` and `ready` build the matching edition (`cma-edition-build.ps1`) for non-Forge-1.18.2 instances. `list`
  shows `packageBuild`, the manifest build that fits each instance.
- **`install-mod` by mod id.** The id is read from the jars without extracting (`META-INF/mods.toml` or
  `META-INF/neoforge.mods.toml` first `[[mods]]` `modId`; `fabric.mod.json` `id`). Default: only jars with the same mod id
  are replaced (an addon named like `Create-1.18.2-u6.jar` is not Create). A new jar without a readable id falls back to
  the file-name prefix and says so in `warnings`. `-Match` refuses a matched jar that declares a different mod id unless
  `-AllowDifferentModId`. A jar inside a git work tree adds `sourceCommit` and `sourceDirty` to the output.
- **`restart` world.** Exactly one of `-World <displayed name>`, `-WorldFolderId <save folder>`, `-WorldIndex <n>`. "Expected
  one exact world named" errors hint at `-WorldFolderId`.
- **`cma-new-world.ps1 '<world name>' [-Instance '<name>'] [-PrismRoot '<dir>'] [-TimeoutSeconds 900]`** is the standard way to get a new
  test world when an existing save will not do (reusing a save is preferred): creative, cheats on, superflat, launching the instance if it is closed (instance default:
  `$env:CMA_DEFAULT_INSTANCE`, then `CMA Remastered`). It then applies the standard world rules (peaceful, daylight
  and weather cycles off, noon, clear, `/time pause` on 26.2+) and prints `{"worldDefaults":"applied"|"partial"}`;
  `-NoWorldDefaults` skips them. Exit 0 when the world opened and every rule applied.
- **`cma-edition-build.ps1 [-MinecraftVersion <mc>] [-Loader all|fabric|forge|neoforge] [-OutputDirectory <dir>] [-DryRun] [-List]`**
  finds the edition whose `editions/*/versions/<mc>.properties` profile matches (1.18.2, 1.20.1, 1.21.1, 1.21.8, 1.21.9, 26.1.2, 26.2, 26.3),
  builds the requested loaders with the profile's Java version and a CMA-only Gradle home, and prints jar paths and
  SHA-256. Jars are also kept in `build/editions/<mc>/` (a later version's `clean` cannot remove them); `-List` prints the
  edition/version/loader/Java matrix with that `jarPath` without building. Do not hand-type `-P` overrides.
- **`prism-codex.ps1 launch -WaitForGameSeconds <n>`** stops early with Prism's own reason (from
  `logs/PrismLauncher-0.log`) when Prism cannot resolve or launch the instance, for example a metadata checksum
  mismatch from a stale Prism meta cache (fixed by restarting Prism after its index refreshes).
- **`cma-fast-session.ps1 ready -CreateWorldName`** creates a world through `screen.create_world` with any settings;
  see `docs/FAST_SESSION.md`.
- **Pre-launch updater.** When the bridge is unreachable, `cma-fast-session.ps1`, `cma-native-plan.ps1`, `cma-cli.ps1` and
  `cma-agent.ps1` run the startup diagnostics once and fail with `prelaunch_updater_active` plus the updater window
  summary (`prelaunchUpdater`: read-only UI Automation view, `update_prompt` / `progress` / `unknown`). Agents never
  accept, dismiss or close that window; the user decides.

## Parameter binding under `pwsh -File`

Under `pwsh -File` every value arrives as a string. The entry scripts are written for that:

- Boolean value parameters (`cma-fast-session.ps1 -EnterOnlyWorld` / `-KeepForeground`, `cma-controller.ps1
  -DownloadObservations`) are `[object]` and converted by `ConvertTo-CmaBool` (`scripts/cma-parameters.ps1`). Write
  `-KeepForeground true`, `-KeepForeground 1`, `-KeepForeground:$true` or a real boolean from an in-process caller;
  `true/false/1/0` and `$true/$false` are accepted in any case, anything else is refused with a clear message.
  Defaults are unchanged. No entry script may declare a `[bool]` parameter (`Test-CmaScriptParameters.ps1` fails on one).
- List parameters that name identifiers accept one comma-joined value: `-InstanceKeys a,b`
  (`Invoke-CmaFourPackCampaign.ps1`), `-InstanceName A,B` (`Set-CmaPackagePreference.ps1`, `cma-join.ps1`), `-AdditionalProcessNames a,b`
  (`Set-CmaAutomationConfig.ps1`), `-Client 'x|tok|url,y|tok|url'` (`cma-side-by-side.ps1`); the script splits on commas.
- Free-text lists cannot be split on commas. `Report-CmaWorkflowGap.ps1` and `Report-CmaWindowsControlGap.ps1` take
  `-AttemptedRoutesJson '["route one","route two"]'`, and `Report-CmaWorkflowGap.ps1` also
  `-EvidenceReferencesJson '["path one"]'`, a JSON array of strings, as the `-File` form of `-AttemptedRoutes` /
  `-EvidenceReferences` (a single `-AttemptedRoutes 'one route'` still works; the JSON values are added to it).
- `Set-PrismJavaProfile.ps1 -JvmArgument` stays a `[string[]]`: JVM flags start with `-`, so no list syntax is safe under
  `-File`. Pass one flag per call, or call the script in-process (`& .\script.ps1 -JvmArgument '-Xmx4g','-XX:+UseZGC'`).
- `Invoke-CmaLoggedCommand.ps1 -File x.ps1 -ArgumentList` and `cma-instance.ps1 install-mod -Instance 'A,B'` follow their
  own documented forms (script arguments last with no keyword; comma list).

Exit codes: `cma-native-plan.ps1 commands` returns 0 all steps ok, 1 some step or chunk failed, 2 bad input or
unreachable bridge. `cma-instance.ps1 quit` returns 0 when the client exited or was already closed, 1 when it is
still running. `cma-devrun.ps1 quit` exits 1 when the dev client is still running after `-TimeoutSeconds`.

## Common one-liners

```powershell
pwsh -NoProfile -File .\scripts\cma-agent.ps1 state -InstanceName 'CMA Remastered' -CompactInventory
pwsh -NoProfile -File .\scripts\cma-agent.ps1 do -InstanceName 'CMA Remastered' -Action teleport -ArgumentsJson '{"x":0,"y":80,"z":0}'
pwsh -NoProfile -File .\scripts\cma-cli.ps1 status -InstanceName 'CMA Remastered'
pwsh -NoProfile -File .\scripts\cma-native-plan.ps1 run -InstanceName 'CMA Remastered' -PlanPath <plan.json> -Compact
pwsh -NoProfile -File .\scripts\cma-native-plan.ps1 commands -InstanceName 'CMA Remastered' -File <cmds.txt> [-Chunk 150] [-FeedbackTicks 3] [-OnFailure continue|stop] [-Json]
pwsh -NoProfile -File .\scripts\cma-instance.ps1 install-mod -Instance 'A,B' -Jar <path> -Match <glob>
pwsh -NoProfile -File .\scripts\cma-instance.ps1 restart -Instance 'X' -World 'W' [-Jar <path>]
pwsh -NoProfile -File .\scripts\cma-instance.ps1 quit -Instance 'X'
pwsh -NoProfile -File .\scripts\cma-instance.ps1 list
pwsh -NoProfile -File .\scripts\cma-instance.ps1 install-mod -Instance 'X' -Restore <backup dir>
pwsh -NoProfile -File "$HOME\.agents\skills\cma-work\scripts\Get-CmaUpdates.ps1" [-Acknowledge]
```

See [gui-and-updates.md](gui-and-updates.md) for `Get-CmaUpdates.ps1`, `CmaGuiHelpers.ps1`, `list` and `-Restore`.

## `cma-native-plan.ps1 commands` (scene setup)

Use it for any run of more than a handful of slash commands (`/tp`, `/summon`, `/setblock`, `/fill`, `/time`):
one POST per chunk instead of one per command, so it stays far below the bridge's 240 POSTs/minute limit and the
64 KiB request body limit.

- The file is commands only: one slash command per line (leading `/` optional), blank lines and lines starting
  with `#` are skipped. Native plans reject non-command actions such as `shader.set`; run those separately
  with `cma-agent.ps1 do` between command files.
- Each command becomes a step `{id: "L<file line>", action: "command", arguments: {command, feedbackTicks},
  onFailure}` in a plan with `defaults {timeoutTicks: 200, maxAttempts: 1}`. Chunks hold at most `-Chunk`
  commands and at most about 60 KB of steps, whichever comes first.
- Chunks run one after another (submit, wait for the terminal state, read the plan's event journal). HTTP 429 is
  retried, honoring `Retry-After`, otherwise after `-RateLimitDelaySeconds`, for up to 180 s.
- Output: `chunk n/m lines a-b: N steps, X ok, Y failed [STATUS]`, then up to five failures as
  `line <file line>: <command> -> <reason>`, then a total. `-Json` prints one JSON object with every chunk and all
  failures instead. With `-OnFailure stop` the first failing chunk halts the run and later chunks report `not run`.
- Commands that actually ran but whose chat feedback never arrived within `-FeedbackTicks` are reported as failed;
  raise `-FeedbackTicks` for slow or heavy commands.

## `Invoke-CmaLoggedCommand.ps1 -File`

Write the script to a file in the shadow workspace (`scratch\`) and run it instead of quoting a long one-liner:

```powershell
pwsh -NoProfile -File .\scripts\agent\Invoke-CmaLoggedCommand.ps1 -File <shadow>\scratch\probe.ps1 -Name value
pwsh -NoProfile -File .\scripts\agent\Invoke-CmaLoggedCommand.ps1 -File <script.ps1> -ArgumentList 'plain value'
```

- The script runs with real `-File` semantics: named parameters bind, its exit code is the wrapper's exit code.
  Put the script's own arguments last and without a keyword (every unmatched token is passed on), or use
  `-ArgumentList` for values that do not start with `-`.
- `command.start` records the invocation, the SHA-256, byte count and the full script text (so finish-time
  instance detection sees `-InstanceName` inside it), and the session keeps an exact copy at
  `commands/<id>.script.ps1`. Edit the script and re-run to get a new hash and copy; never overwrite evidence.
- Use `"$env:WORKSPACES/CodexMinecraftAugment/scratch/probe.ps1"` for the shadow path in PowerShell and `"$WORKSPACES/CodexMinecraftAugment/scratch/probe.ps1"` in Bash. Keep the path double quoted.

## Array parameters (`Report-CmaWorkflowGap.ps1 -AttemptedRoutes`)

A nested `pwsh -NoProfile -File <script> -AttemptedRoutes 'a','b'` passes each route as a separate native argument,
so the second route binds to the next positional parameter (for the reporter, `-WindowsControl`, which then fails
validation). Call scripts that take `[string[]]` parameters in-process inside the logged command instead:
`& ./scripts/limitations/Report-CmaWorkflowGap.ps1 ... -AttemptedRoutes @('first route', 'second route')`.
