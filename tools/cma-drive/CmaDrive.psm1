# CmaDrive.psm1: one module for driving a CMA client from PowerShell.
# Replaces the ~42 hand-copied lib*.ps1 / h2.ps1 helper sets (DJ, Q, C, Click-Text, Shot, Screen-Text, Quit-Client ...).
#
# Rules kept here (see the README):
#   - The bridge token is read from the instance's token file into module memory only. It is never returned,
#     logged, put in an error message or passed on a command line.
#   - Nothing launches a client. Stop-CmaClient closes a client through CMA's own quit script and verifies the exit;
#     it never force-kills.
#   - Bridge calls run in-process (no pwsh spawn per call), through one transport function that tests replace.
Set-StrictMode -Version Latest

$script:Current = $null
$script:Tokens = @{}
$script:Transport = $null
$script:CmaRepoCache = $null

# ---------------------------------------------------------------- transport

function Invoke-CmaDefaultTransport {
    param([string]$BaseUrl, [string]$Token, [string]$Method, [string]$Path, [string]$Body, [string]$OutFile)
    $headers = @{ Authorization = "Bearer $Token"; Accept = 'application/json' }
    $p = @{ Uri = ($BaseUrl.TrimEnd('/') + $Path); Method = $Method; Headers = $headers }
    if ($OutFile) {
        Invoke-WebRequest @p -OutFile $OutFile -UseBasicParsing | Out-Null
        return $null
    }
    if ($Method -eq 'POST') { $p.ContentType = 'application/json; charset=utf-8'; $p.Body = $Body }
    Invoke-RestMethod @p
}

function Set-CmaTransport {
    <#
    .SYNOPSIS
    Replaces the HTTP layer (tests only). The scriptblock receives -Method -Path -Body -OutFile and returns the
    parsed response object. Pass $null to restore the real transport.
    #>
    param([scriptblock]$Transport)
    $script:Transport = $Transport
}

function Invoke-CmaBridge {
    param($Connection, [string]$Method, [string]$Path, [string]$Body = '', [string]$OutFile = '')
    $token = $script:Tokens[$Connection.BaseUrl]
    try {
        if ($null -ne $script:Transport) {
            return & $script:Transport -Method $Method -Path $Path -Body $Body -OutFile $OutFile
        }
        return Invoke-CmaDefaultTransport -BaseUrl $Connection.BaseUrl -Token $token -Method $Method -Path $Path -Body $Body -OutFile $OutFile
    } catch {
        $msg = if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $_.ErrorDetails.Message } else { $_.Exception.Message }
        if ($token) { $msg = $msg.Replace($token, '***') }
        throw "CMA bridge request failed ($Method $Path): $msg"
    }
}

# ---------------------------------------------------------------- connection

function Get-CmaRepoPath {
    param([string]$CmaRepo = '')
    $enclosing = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $candidates = @($CmaRepo, $enclosing, $env:CMA_REPO)
    if ($env:REPOS) {
        $candidates += (Join-Path $env:REPOS 'CodexMinecraftAugment')
    }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path -LiteralPath (Join-Path $c 'scripts/cma-instance-bridge.ps1'))) { return (Resolve-Path -LiteralPath $c).Path }
    }
    throw 'CMA repo not found. Pass -CmaRepo, set CMA_REPO, or run from inside a CodexMinecraftAugment checkout.'
}

function Connect-Cma {
    <#
    .SYNOPSIS
    Resolves the live bridge of a Prism instance (the same resolution as cma-agent.ps1) and makes it current.
    .EXAMPLE
    $c = Connect-Cma -Instance 'CMA 1.18.2 - Forge 3' -Evidence $ev
    .NOTES
    -BaseUrl with -TokenFile skips the instance lookup (tests, servers). The returned object never holds the token.
    #>
    [CmdletBinding()]
    param(
        [string]$Instance = '',
        [string]$PrismRoot = '',
        [string]$CmaRepo = '',
        [string]$BaseUrl = '',
        [string]$TokenFile = '',
        [string]$GameRoot = '',
        # Folder for Save-CmaScreenshot when no -To is given.
        [string]$Evidence = '',
        [switch]$NoCurrent
    )
    if ($BaseUrl -and $TokenFile) {
        $bridge = [pscustomobject]@{ BaseUrl = $BaseUrl; TokenFile = $TokenFile; GameRoot = $GameRoot }
    } else {
        if (-not $Instance) { throw 'Connect-Cma needs -Instance, or both -BaseUrl and -TokenFile.' }
        $repo = Get-CmaRepoPath -CmaRepo $CmaRepo
        $resolver = Join-Path $repo 'scripts/cma-instance-bridge.ps1'
        # Dot-sourced inside a scriptblock so its helper functions do not leak into this module.
        $bridge = & {
            param($Script, $Name, $Prism)
            . $Script
            $a = @{ InstanceName = $Name }
            if ($Prism) { $a.PrismRoot = $Prism }
            Resolve-CmaInstanceBridge @a
        } $resolver $Instance $PrismRoot
    }
    $tokenPath = (Resolve-Path -LiteralPath $bridge.TokenFile).Path
    $token = (Get-Content -LiteralPath $tokenPath -Raw).Trim()
    if ($token -notmatch '^[A-Za-z0-9_-]{43}$') { throw "Malformed CMA bridge token file: $tokenPath" }
    $url = ([string]$bridge.BaseUrl).TrimEnd('/')
    $script:Tokens[$url] = $token
    $conn = [pscustomobject]@{
        PSTypeName = 'CmaDrive.Connection'
        Instance   = $Instance
        BaseUrl    = $url
        TokenFile  = $tokenPath
        GameRoot   = [string]$bridge.GameRoot
        Evidence   = $Evidence
        CmaRepo    = $CmaRepo
        PrismRoot  = $PrismRoot
    }
    if ($Evidence) { New-Item -ItemType Directory -Force -Path $Evidence | Out-Null }
    $null = Invoke-CmaBridge -Connection $conn -Method GET -Path '/v1/status'
    if (-not $NoCurrent) { $script:Current = $conn }
    $conn
}

function Get-CmaConnection {
    param($Connection)
    if ($Connection) { return $Connection }
    if ($null -eq $script:Current) { throw 'No CMA connection. Run Connect-Cma first.' }
    $script:Current
}

function Disconnect-Cma {
    param($Connection)
    $c = if ($Connection) { $Connection } else { $script:Current }
    if ($c) { $script:Tokens.Remove($c.BaseUrl) }
    if ($null -ne $script:Current -and ($null -eq $c -or $script:Current.BaseUrl -eq $c.BaseUrl)) { $script:Current = $null }
}

# ---------------------------------------------------------------- actions and commands

function Invoke-CmaAction {
    <#
    .SYNOPSIS
    Submits one bridge action and waits for its terminal result. Returns {status, message, data}; a transport or
    timeout failure comes back as status ERR (use -Throw to raise on anything but SUCCEEDED).
    #>
    [CmdletBinding()]
    param(
        [Parameter(Mandatory, Position = 0)][string]$Action,
        [Parameter(Position = 1)]$Arguments = @{},
        [int]$TimeoutTicks = 1200,
        [int]$WallTimeoutSeconds = 120,
        [switch]$Throw,
        $Connection
    )
    $c = Get-CmaConnection $Connection
    $args_ = if ($Arguments -is [string]) { if ($Arguments.Trim()) { $Arguments | ConvertFrom-Json } else { @{} } } else { $Arguments }
    $id = [Guid]::NewGuid().ToString()
    $body = [ordered]@{ protocolVersion = 1; requestId = $id; action = $Action; arguments = $args_; timeoutTicks = $TimeoutTicks } |
        ConvertTo-Json -Depth 30 -Compress
    $out = $null
    try {
        $null = Invoke-CmaBridge -Connection $c -Method POST -Path '/v1/actions' -Body $body
        $deadline = [DateTime]::UtcNow.AddSeconds($WallTimeoutSeconds)
        do {
            $r = Invoke-CmaBridge -Connection $c -Method GET -Path "/v1/requests/${id}?waitMillis=2000"
            $res = if ($r.PSObject.Properties['result']) { $r.result } else { $null }
            if ($null -ne $res -and $res.status -notin @('QUEUED', 'RUNNING')) {
                $out = [pscustomobject]@{ status = [string]$res.status; message = [string]$res.message; data = $res.data; action = $Action }
                break
            }
        } while ([DateTime]::UtcNow -lt $deadline)
        if ($null -eq $out) {
            try { $null = Invoke-CmaBridge -Connection $c -Method POST -Path "/v1/requests/$id/cancel" -Body '{}' } catch { }
            $out = [pscustomobject]@{ status = 'ERR'; message = "wall timeout after ${WallTimeoutSeconds}s"; data = $null; action = $Action }
        }
    } catch {
        $out = [pscustomobject]@{ status = 'ERR'; message = ("$($_.Exception.Message)" -replace '\s+', ' '); data = $null; action = $Action }
    }
    if ($Throw -and $out.status -ne 'SUCCEEDED') { throw "CMA action $Action -> $($out.status): $($out.message)" }
    $out
}

function Invoke-CmaCommand {
    <#
    .SYNOPSIS
    Runs one chat/slash command on the client and returns the feedback text (lines joined with ' | ').
    #>
    [CmdletBinding()]
    param(
        [Parameter(Mandatory, Position = 0)][string]$Command,
        [int]$FeedbackTicks = 5,
        [switch]$Result,
        $Connection
    )
    $r = Invoke-CmaAction -Action 'command' -Arguments @{ command = $Command; feedbackTicks = $FeedbackTicks } -Connection $Connection
    if ($Result) { return $r }
    $fb = if ($r.data -and $r.data.PSObject.Properties['feedback']) { $r.data.feedback } else { $null }
    if ($fb) { return (@($fb | ForEach-Object { $_.text }) -join ' | ') }
    "[$($r.status)] $($r.message)"
}

function Send-CmaCommands {
    <#
    .SYNOPSIS
    Sends many commands as one batch through cma-native-plan.ps1 commands (about 150 per chunk). Returns the
    parsed JSON summary {ok, commands, okSteps, failedSteps, chunks}.
    #>
    [CmdletBinding()]
    param(
        [string[]]$Commands,
        [string]$File = '',
        [int]$Chunk = 150,
        [int]$FeedbackTicks = 3,
        [ValidateSet('continue', 'stop')][string]$OnFailure = 'continue',
        # Test seam: replaces cma-native-plan.ps1.
        [string]$PlanScript = '',
        $Connection
    )
    $c = Get-CmaConnection $Connection
    if (-not $PlanScript) { $PlanScript = Join-Path (Get-CmaRepoPath -CmaRepo $c.CmaRepo) 'scripts/cma-native-plan.ps1' }
    $tmp = $null
    if (-not $File) {
        if (-not $Commands) { throw 'Send-CmaCommands needs -Commands or -File.' }
        $dir = if ($c.Evidence) { $c.Evidence } else { [IO.Path]::GetTempPath() }
        $tmp = Join-Path $dir ("cmds-{0}.txt" -f [Guid]::NewGuid().ToString('N').Substring(0, 8))
        [IO.File]::WriteAllLines($tmp, $Commands, (New-Object Text.UTF8Encoding($false)))
        $File = $tmp
    }
    try {
        $out = & pwsh -NoProfile -File $PlanScript commands -BaseUrl $c.BaseUrl -TokenFile $c.TokenFile `
            -File $File -Chunk $Chunk -FeedbackTicks $FeedbackTicks -OnFailure $OnFailure -Json 2>&1
        $text = ($out | ForEach-Object { "$_" }) -join "`n"
        $m = [regex]::Match($text, '(?ms)^\{.*\}\s*$')
        if (-not $m.Success) { throw "Send-CmaCommands: no JSON summary (exit $LASTEXITCODE): $text" }
        $m.Value | ConvertFrom-Json
    } finally {
        if ($tmp -and (Test-Path -LiteralPath $tmp)) { Remove-Item -LiteralPath $tmp -Force }
    }
}

# ---------------------------------------------------------------- screens

function Get-CmaScreen {
    [CmdletBinding()]
    param([switch]$Actionable, $Connection)
    $a = if ($Actionable) { @{ actionableOnly = $true } } else { @{ includeText = $true } }
    Invoke-CmaAction -Action 'screen.inspect' -Arguments $a -Connection $Connection
}

function Get-CmaScreenClass {
    [CmdletBinding()]
    param($Connection)
    $s = Get-CmaScreen -Actionable -Connection $Connection
    if ($s.data -and $s.data.screen -and $s.data.screen.PSObject.Properties['className'] -and $s.data.screen.className) { return [string]$s.data.screen.className }
    'none'
}

function Get-CmaScreenText {
    <# .SYNOPSIS Font text on the current screen as objects {text,x,y,...}; -Joined returns one ' | ' string. #>
    [CmdletBinding()]
    param([switch]$Joined, $Connection)
    $s = Get-CmaScreen -Connection $Connection
    $items = @()
    if ($s.data -and $s.data.PSObject.Properties['text'] -and $s.data.text) {
        $items = @($s.data.text | Where-Object { $_.source -eq 'font' })
    }
    if ($Joined) { return (($items | ForEach-Object { $_.text }) -join ' | ') }
    $items
}

function Wait-CmaCondition {
    <# .SYNOPSIS Polls a scriptblock (step <= 1 s) until it returns truthy or the timeout passes. #>
    param([Parameter(Mandatory)][scriptblock]$Condition, [double]$TimeoutSeconds = 10, [int]$StepMs = 250)
    $step = [Math]::Min($StepMs, 1000)
    $sw = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (& $Condition) { return $true }
        Start-Sleep -Milliseconds $step
    } while ($sw.Elapsed.TotalSeconds -lt $TimeoutSeconds)
    $false
}

function Wait-CmaScreen {
    <#
    .SYNOPSIS
    Waits for a screen class (regex, 'none' = in game) or text pattern. Returns the matching class/text or $null.
    #>
    [CmdletBinding()]
    param([string]$Class = '', [string]$Text = '', [double]$TimeoutSeconds = 30, [switch]$Throw, $Connection)
    if (-not $Class -and -not $Text) { throw 'Wait-CmaScreen needs -Class or -Text.' }
    $hit = $null
    $ok = Wait-CmaCondition -TimeoutSeconds $TimeoutSeconds -Condition {
        if ($Class) {
            $cls = Get-CmaScreenClass -Connection $Connection
            if ($cls -match $Class) { $script:__hit = $cls; return $true }
        }
        if ($Text) {
            $t = Get-CmaScreenText -Joined -Connection $Connection
            if ($t -cmatch $Text) { $script:__hit = $t; return $true }
        }
        $false
    }
    $hit = if ($ok) { $script:__hit } else { $null }
    if (-not $ok -and $Throw) { throw "Wait-CmaScreen: no screen matching class '$Class' / text '$Text' within ${TimeoutSeconds}s" }
    $hit
}

function Wait-CmaWorld {
    <#
    .SYNOPSIS
    Waits until the client is in a world (no screen open). Fails fast on a Disconnected, Death or Mismatch screen.
    Returns $true when in the world.
    #>
    [CmdletBinding()]
    param([double]$TimeoutSeconds = 150, [switch]$Throw, $Connection)
    $bad = $null
    $ok = Wait-CmaCondition -TimeoutSeconds $TimeoutSeconds -StepMs 1000 -Condition {
        $r = Get-CmaScreen -Actionable -Connection $Connection
        if ($r.status -ne 'SUCCEEDED') { return $false }
        $cls = if ($r.data -and $r.data.screen -and $r.data.screen.PSObject.Properties['className'] -and $r.data.screen.className) { [string]$r.data.screen.className } else { 'none' }
        if ($cls -match 'DeathScreen|Disconnected|Mismatch') { $script:__bad = $cls; return $true }
        $cls -eq 'none'
    }
    if ($ok -and (Get-Variable -Name __bad -Scope Script -ErrorAction SilentlyContinue)) { $bad = $script:__bad; Remove-Variable -Name __bad -Scope Script }
    if ($bad) { if ($Throw) { throw "Wait-CmaWorld: stopped on screen $bad" }; return $false }
    if (-not $ok -and $Throw) { throw "Wait-CmaWorld: not in a world within ${TimeoutSeconds}s" }
    [bool]$ok
}

function Invoke-CmaClick {
    [CmdletBinding()]
    param([Parameter(Mandatory)][double]$X, [Parameter(Mandatory)][double]$Y, [int]$Button = 0, [int]$Modifiers = 0, $Epoch = $null, $Connection)
    $a = @{ x = [int]$X; y = [int]$Y; button = $Button; modifiers = $Modifiers }
    if ($null -ne $Epoch) { $a.screenEpoch = $Epoch }
    Invoke-CmaAction -Action 'ui.click' -Arguments $a -Connection $Connection
}

function Invoke-CmaClickText {
    <#
    .SYNOPSIS
    Polls the screen text for a pattern (case-sensitive regex unless -IgnoreCase) and clicks it. Returns $true if
    clicked. Polls every 250 ms up to -TimeoutSeconds; no fixed waits.
    #>
    [CmdletBinding()]
    param([Parameter(Mandatory, Position = 0)][string]$Pattern, [int]$Index = 0, [double]$TimeoutSeconds = 5, [switch]$IgnoreCase, $Connection)
    $script:__clicked = $false
    $null = Wait-CmaCondition -TimeoutSeconds $TimeoutSeconds -Condition {
        $s = Get-CmaScreen -Connection $Connection
        if (-not ($s.data -and $s.data.PSObject.Properties['text'] -and $s.data.text)) { return $false }
        $m = @($s.data.text | Where-Object {
            $_.source -eq 'font' -and $(if ($IgnoreCase) { $_.text -match $Pattern } else { $_.text -cmatch $Pattern })
        })
        if ($m.Count -le $Index) { return $false }
        $e = $m[$Index]
        $w = if ($e.PSObject.Properties['width'] -and $e.width) { [double]$e.width / 2 } else { 20 }
        $epoch = if ($s.data.PSObject.Properties['screenEpoch']) { $s.data.screenEpoch } else { $null }
        $r = Invoke-CmaClick -X ($e.x + $w) -Y ($e.y + 4) -Epoch $epoch -Connection $Connection
        $script:__clicked = ($r.status -eq 'SUCCEEDED')
        return $true
    }
    $script:__clicked
}

function Invoke-CmaClickWidget {
    <# .SYNOPSIS Same as Invoke-CmaClickText but for actionable widgets (buttons) matched by text. #>
    [CmdletBinding()]
    param([Parameter(Mandatory, Position = 0)][string]$Pattern, [double]$TimeoutSeconds = 5, $Connection)
    $script:__clicked = $false
    $null = Wait-CmaCondition -TimeoutSeconds $TimeoutSeconds -Condition {
        $s = Get-CmaScreen -Actionable -Connection $Connection
        if (-not ($s.data -and $s.data.PSObject.Properties['widgets'] -and $s.data.widgets)) { return $false }
        $w = $s.data.widgets | Where-Object { $_.text -match $Pattern } | Select-Object -First 1
        if (-not $w) { return $false }
        $r = Invoke-CmaClick -X ($w.x + $w.width / 2) -Y ($w.y + $w.height / 2) -Connection $Connection
        $script:__clicked = ($r.status -eq 'SUCCEEDED')
        return $true
    }
    $script:__clicked
}

Set-Alias -Name Click-CmaText -Value Invoke-CmaClickText
Set-Alias -Name Click-CmaWidget -Value Invoke-CmaClickWidget

# ---------------------------------------------------------------- world state

function Get-CmaBlockState {
    <# .SYNOPSIS "minecraft:id prop=value,..." for a block, or "n/a <reason>". #>
    [CmdletBinding()]
    param([Parameter(Mandatory)][int]$X, [Parameter(Mandatory)][int]$Y, [Parameter(Mandatory)][int]$Z, $Connection)
    $r = Invoke-CmaAction -Action 'world.inspect.block' -Arguments @{ x = $X; y = $Y; z = $Z } -Connection $Connection
    if (-not $r.data) { return "n/a $($r.message)" }
    $props = if ($r.data.PSObject.Properties['properties'] -and $r.data.properties) {
        ($r.data.properties.PSObject.Properties | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join ','
    } else { '' }
    ("$($r.data.id) $props").Trim()
}

function Get-CmaPlayerNbt {
    <#
    .SYNOPSIS
    Reads the player's NBT (or one path of it) with "data get entity" and returns the SNBT text after
    "entity data:", or $null if the command gave no entity data.
    #>
    [CmdletBinding()]
    param([string]$Path = '', [string]$Selector = '@s', $Connection)
    $cmd = "data get entity $Selector" + $(if ($Path) { " $Path" } else { '' })
    $t = Invoke-CmaCommand -Command $cmd -FeedbackTicks 8 -Connection $Connection
    $m = [regex]::Match($t, 'entity data: (.*)$')
    if ($m.Success) { return $m.Groups[1].Value }
    $null
}

function Get-CmaChat {
    <# .SYNOPSIS Recent chat lines (text array). Pass -AfterSequence from a previous call's NextSequence to get only new ones. #>
    [CmdletBinding()]
    param([int]$Limit = 8, [long]$AfterSequence = 0, $Connection)
    $s = Invoke-CmaAction -Action 'state.full' -Arguments @{ compact = $true; chatLimit = $Limit; afterSequence = $AfterSequence } -Connection $Connection
    $msgs = $null
    if ($s.data) {
        if ($s.data.PSObject.Properties['chat'] -and $s.data.chat -and $s.data.chat.PSObject.Properties['messages']) { $msgs = $s.data.chat.messages }
        elseif ($s.data.PSObject.Properties['messages']) { $msgs = $s.data.messages }
    }
    $next = if ($s.data -and $s.data.PSObject.Properties['chat'] -and $s.data.chat -and $s.data.chat.PSObject.Properties['nextSequence']) { $s.data.chat.nextSequence } else { $AfterSequence }
    [pscustomobject]@{ Lines = @($msgs | ForEach-Object { $_.text }); NextSequence = $next }
}

function Save-CmaScreenshot {
    <#
    .SYNOPSIS
    Captures the client view (observe.capture) and copies the image to -To, or <Evidence>\<Name>.<ext>.
    Returns the saved path, or $null when the capture failed.
    #>
    [CmdletBinding()]
    param([Parameter(Mandatory, Position = 0)][string]$Name, [string]$To = '', $Connection)
    $c = Get-CmaConnection $Connection
    $r = Invoke-CmaAction -Action 'observe.capture' -Arguments @{} -Connection $c
    $src = if ($r.data -and $r.data.PSObject.Properties['latestImagePath']) { [string]$r.data.latestImagePath } else { '' }
    if (-not $src -or -not (Test-Path -LiteralPath $src)) { Write-Warning "Save-CmaScreenshot: capture failed for $Name ($($r.status) $($r.message))"; return $null }
    $dir = if ($To) { Split-Path -Parent $To } else { $c.Evidence }
    if (-not $dir) { throw 'Save-CmaScreenshot needs -To or a connection created with -Evidence.' }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $dest = if ($To) { $To } else { Join-Path $dir ($Name + [IO.Path]::GetExtension($src)) }
    Copy-Item -LiteralPath $src -Destination $dest -Force
    $dest
}

# ---------------------------------------------------------------- logs

function Get-CmaLogPath {
    param($Connection)
    $c = Get-CmaConnection $Connection
    if (-not $c.GameRoot) { throw 'This connection has no GameRoot; pass -Path to Read-CmaLog.' }
    Join-Path $c.GameRoot 'logs/latest.log'
}

function Get-CmaLogOffset {
    <# .SYNOPSIS Current byte length of the log: the mark to pass later as Read-CmaLog -Since. #>
    [CmdletBinding()]
    param([string]$Path = '', $Connection)
    if (-not $Path) { $Path = Get-CmaLogPath $Connection }
    if (Test-Path -LiteralPath $Path) { (Get-Item -LiteralPath $Path).Length } else { 0 }
}

function Read-CmaLog {
    <#
    .SYNOPSIS
    Reads the log from a byte offset (shared read, safe on a live log). Returns {Path, From, Offset, Lines}; keep
    Offset for the next call. A log shorter than the offset (rotated) is read from the start.
    #>
    [CmdletBinding()]
    param([long]$Since = 0, [string]$Path = '', [string]$Pattern = '', $Connection)
    if (-not $Path) { $Path = Get-CmaLogPath $Connection }
    if (-not (Test-Path -LiteralPath $Path)) { return [pscustomobject]@{ Path = $Path; From = $Since; Offset = $Since; Lines = @() } }
    $fs = [IO.File]::Open($Path, 'Open', 'Read', 'ReadWrite')
    try {
        $from = if ($Since -gt $fs.Length) { 0 } else { $Since }
        $null = $fs.Seek($from, 'Begin')
        $ms = New-Object IO.MemoryStream
        $fs.CopyTo($ms)
        $bytes = $ms.ToArray()
        # Stop at the last newline so a half-written line is read next time.
        $end = [Array]::LastIndexOf($bytes, [byte]10) + 1
        $text = [Text.Encoding]::UTF8.GetString($bytes, 0, $end)
        $lines = @($text -split "`r?`n" | Where-Object { $_ -ne '' })
        if ($Pattern) { $lines = @($lines | Where-Object { $_ -match $Pattern }) }
        [pscustomobject]@{ Path = $Path; From = $from; Offset = ($from + $end); Lines = $lines }
    } finally { $fs.Dispose() }
}

# ---------------------------------------------------------------- shutdown

function Stop-CmaClient {
    <#
    .SYNOPSIS
    Closes the client through CMA's own quit (client.quit, retried once, main-window close if there is no bridge)
    and returns its verdict {instance, pid, exited, reason}. Never force-kills: if exited is false, report the
    process to the owner.
    #>
    [CmdletBinding()]
    param([string]$Instance = '', [int]$TimeoutSec = 90, [string]$QuitScript = '', $Connection)
    $c = if ($Connection) { $Connection } elseif ($script:Current) { $script:Current } else { $null }
    if (-not $Instance -and $c) { $Instance = $c.Instance }
    if (-not $Instance) { throw 'Stop-CmaClient needs -Instance or a connection created with -Instance.' }
    if (-not $QuitScript) {
        $repo = Get-CmaRepoPath -CmaRepo $(if ($c) { $c.CmaRepo } else { '' })
        $QuitScript = Join-Path $repo 'scripts/cma-instance.ps1'
    }
    $out = & pwsh -NoProfile -File $QuitScript quit -Instance $Instance -TimeoutSec $TimeoutSec 2>&1
    $text = ($out | ForEach-Object { "$_" }) -join "`n"
    $m = [regex]::Match($text, '(?ms)^\{.*\}\s*$')
    if (-not $m.Success) { throw "Stop-CmaClient: no verdict from the quit script (exit $LASTEXITCODE): $text" }
    $v = $m.Value | ConvertFrom-Json
    if (-not $v.exited) { Write-Warning "Stop-CmaClient: '$Instance' is still running ($($v.reason)). Retry once, then report; do not force-kill." }
    elseif ($c) { Disconnect-Cma -Connection $c }
    $v
}

Export-ModuleMember -Function Connect-Cma, Get-CmaConnection, Disconnect-Cma, Set-CmaTransport,
    Invoke-CmaAction, Invoke-CmaCommand, Send-CmaCommands,
    Get-CmaScreen, Get-CmaScreenClass, Get-CmaScreenText, Wait-CmaCondition, Wait-CmaScreen, Wait-CmaWorld,
    Invoke-CmaClick, Invoke-CmaClickText, Invoke-CmaClickWidget,
    Get-CmaBlockState, Get-CmaPlayerNbt, Get-CmaChat, Save-CmaScreenshot,
    Get-CmaLogPath, Get-CmaLogOffset, Read-CmaLog, Stop-CmaClient -Alias Click-CmaText, Click-CmaWidget
