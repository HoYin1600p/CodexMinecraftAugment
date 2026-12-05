# cma-drive

`CmaDrive.psm1`: a PowerShell module for driving a live CMA client in-process without spawning a new `pwsh` process per bridge call.

```powershell
Import-Module "tools/cma-drive/CmaDrive.psm1" -Force
$c = Connect-Cma -Instance 'MyInstance' -Evidence $ev                 # evidence folder for screenshots
$mark = Get-CmaLogOffset                                              # log mark before the test
Invoke-CmaCommand 'give @s minecraft:stick 3'                         # feedback text
Send-CmaCommands -File cmds.txt                                       # batch via cma-native-plan commands
Invoke-CmaClickText 'Singleplayer'                                    # polls up to 5 s, then clicks
Wait-CmaWorld -TimeoutSeconds 150 -Throw
Get-CmaPlayerNbt 'Inventory'                                          # SNBT text
Save-CmaScreenshot 'step1'                                            # -> $ev\step1.png
(Read-CmaLog -Since $mark -Pattern 'ERROR').Lines
Stop-CmaClient                                                        # client.quit, verified exit
```

## Functions

| Function | Notes |
|---|---|
| `Connect-Cma -Instance` | Same resolution as `cma-agent.ps1` (loads `Resolve-CmaInstanceBridge` from the CMA repo: `-CmaRepo`, the enclosing CMA checkout, or `$env:CMA_REPO`). `-BaseUrl` + `-TokenFile` skips the lookup. Several connections can coexist: pass `-Connection` to any function; the last connected is the default. |
| `Invoke-CmaAction` | In-process HTTP (no pwsh spawn per call). Returns `{status,message,data}`; failures are `status = ERR`; `-Throw` raises. |
| `Invoke-CmaCommand` | Feedback lines joined with ` \| `. `-Result` returns the object. |
| `Send-CmaCommands` | Batch through `cma-native-plan.ps1 commands -Json`; returns the parsed summary. |
| `Get-CmaScreen`, `Get-CmaScreenClass`, `Get-CmaScreenText` | Inspect current screen class, widgets, and font text. |
| `Wait-CmaWorld`, `Wait-CmaScreen`, `Wait-CmaCondition` | Polls at 250 ms. `Wait-CmaWorld` stops early on Disconnected/Death/Mismatch screens. |
| `Invoke-CmaClickText` (`Click-CmaText`), `Invoke-CmaClickWidget` (`Click-CmaWidget`), `Invoke-CmaClick` | Polls for the text or widget instead of a fixed wait. |
| `Get-CmaBlockState`, `Get-CmaChat`, `Get-CmaPlayerNbt` | Inspect block state, incremental chat (`NextSequence`), and player NBT. |
| `Save-CmaScreenshot` | `observe.capture`, then copies the image to the evidence folder. |
| `Get-CmaLogOffset`, `Read-CmaLog -Since` | Byte offsets, shared read (safe on a live log), partial last line held back, rotation safe. |
| `Stop-CmaClient` | Runs `cma-instance.ps1 quit` (client.quit, one retry, window close if no bridge) and returns its verdict. Never force-kills. |

## Rules it keeps

- The token is read from the instance's token file into module memory only. It is not on the connection object, not
  in any return value, not in error text (scrubbed) and never on a command line.
- Nothing launches a client. Close what you launch: end every run with `Stop-CmaClient` and check `exited`; if it
  is false, retry once and report (no force-kill).
- Do not hard-code player names in the module; read them from config (`Get-CmaPlayerNbt` defaults to `@s`).
- Only target dedicated, authorized test Prism instances (never an unauthorized gameplay instance).

## Self-test

`pwsh -NoProfile -File tools/cma-drive/selftest.ps1` runs offline against a mocked HTTP layer (`Set-CmaTransport`) plus fake quit
and plan scripts: no game, no network, no Pester. Exit 0 means every check passed.
