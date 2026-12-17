Set-StrictMode -Version Latest

function Test-CmaIsWindows {
    return [System.Environment]::OSVersion.Platform -eq [System.PlatformID]::Win32NT
}

function Get-CmaRepositoryRoot {
    return (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
}

function Get-CmaEvidenceRoot {
    return Join-Path (Get-CmaShadowWorkspace) 'logs\agent-evidence'
}

function Get-CmaSavedShadowWorkspaceRoot {
    $cfgPath = if (-not [string]::IsNullOrWhiteSpace($env:CMA_CLI_CONFIG)) {
        $env:CMA_CLI_CONFIG.Trim()
    } elseif (Test-CmaIsWindows) {
        $localBase = if (-not [string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) { $env:LOCALAPPDATA } else { Join-Path $HOME 'AppData\Local' }
        Join-Path $localBase 'CMA\config.json'
    } else {
        $cfgHome = if (-not [string]::IsNullOrWhiteSpace($env:XDG_CONFIG_HOME)) { $env:XDG_CONFIG_HOME } else { Join-Path $HOME '.config' }
        Join-Path $cfgHome 'cma/config.json'
    }
    if (-not (Test-Path -LiteralPath $cfgPath -PathType Leaf)) { return '' }
    try {
        $parsed = Get-Content -LiteralPath $cfgPath -Raw -Encoding utf8 | ConvertFrom-Json
        if ($null -ne $parsed -and $null -ne $parsed.PSObject.Properties['shadowWorkspaceRoot']) {
            $val = [string]$parsed.shadowWorkspaceRoot
            if (-not [string]::IsNullOrWhiteSpace($val)) { return $val.Trim() }
        }
    } catch {
        return ''
    }
    return ''
}

function Get-CmaShadowWorkspace {
    param([string]$RepositoryRoot = '')
    $root = if ($RepositoryRoot) { (Resolve-Path -LiteralPath $RepositoryRoot).Path } else { Get-CmaRepositoryRoot }
    $remote = (& git -C $root remote get-url origin 2>$null | Out-String).Trim()
    $identity = $remote -replace '\.git$', ''
    if ($identity -match '^git@([^:]+):(.+)$') { $identity = 'https://' + $Matches[1] + '/' + $Matches[2] }
    if ($identity -match '^https?://') {
        $uri = [UriBuilder]::new($identity)
        $uri.UserName = ''; $uri.Password = ''; $uri.Query = ''; $uri.Fragment = ''
        $identity = $uri.Uri.AbsoluteUri.TrimEnd('/')
    }
    $name = if ($remote) { ($identity -split '/')[-1] } else { Split-Path $root -Leaf }
    if ($name -notmatch '^[A-Za-z0-9._-]+$') { throw 'Remote repository name cannot safely name a shadow workspace.' }
    $savedShadow = Get-CmaSavedShadowWorkspaceRoot
    $base = if (-not [string]::IsNullOrWhiteSpace($env:CMA_SHADOW_ROOT)) {
        $env:CMA_SHADOW_ROOT.Trim()
    } elseif (-not [string]::IsNullOrWhiteSpace($env:CMA_CODEX_WORKSPACES_ROOT)) {
        $env:CMA_CODEX_WORKSPACES_ROOT.Trim()
    } elseif (-not [string]::IsNullOrWhiteSpace($savedShadow)) {
        $savedShadow
    } elseif (-not [string]::IsNullOrWhiteSpace($env:WORKSPACES)) {
        $env:WORKSPACES.Trim()
    } elseif (Test-CmaIsWindows) {
        if ([string]::IsNullOrWhiteSpace($env:LOCALAPPDATA)) {
            throw 'LOCALAPPDATA is not set; set CMA_CODEX_WORKSPACES_ROOT to an external directory.'
        }
        Join-Path $env:LOCALAPPDATA 'codex-workspaces'
    } else {
        # The per-user XDG data directory always exists on Linux.
        $dataHome = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path $HOME '.local/share' }
        Join-Path $dataHome 'codex-workspaces'
    }
    $baseFull = [IO.Path]::GetFullPath($base)
    if ((Test-Path -LiteralPath $baseFull) -and -not (Test-Path -LiteralPath $baseFull -PathType Container)) {
        throw 'External shadow workspace root is unavailable. Set CMA_CODEX_WORKSPACES_ROOT to an external directory.'
    }
    $workspace = Join-Path $baseFull $name
    for ($ancestor = [IO.Path]::GetFullPath($workspace); $ancestor; $ancestor = Split-Path -Parent $ancestor) {
        if (Test-Path -LiteralPath (Join-Path $ancestor '.git')) { throw 'A shadow workspace cannot live inside a Git repository.' }
        $existingAncestor = Get-Item -LiteralPath $ancestor -Force -ErrorAction SilentlyContinue
        if ($null -ne $existingAncestor -and ($existingAncestor.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Shadow workspace ancestors must not be symlinks or junctions.'
        }
    }
    if (-not (Test-Path -LiteralPath $baseFull -PathType Container)) {
        [IO.Directory]::CreateDirectory($baseFull) | Out-Null
        $createdBase = Get-Item -LiteralPath $baseFull -Force -ErrorAction SilentlyContinue
        if ($null -ne $createdBase -and ($createdBase.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Shadow workspace ancestors must not be symlinks or junctions.'
        }
    }
    $markerPath = Join-Path $workspace 'workspace-identity.json'
    $hash = Get-CmaCheckoutSha256 -RepositoryRoot $root
    if (Test-Path -LiteralPath $markerPath) {
        $marker = Get-Content -LiteralPath $markerPath -Raw | ConvertFrom-Json
        if ($marker.repositoryName -cne $name -or $marker.remoteIdentity -cne $identity -or
            (-not $identity -and $marker.normalizedGitRootSha256 -ne $hash)) { throw 'Shadow workspace identity collision; choose a distinct external workspace.' }
    } else {
        if (Test-Path -LiteralPath $workspace) { throw 'Existing shadow workspace has no identity marker; verify it before use.' }
        [IO.Directory]::CreateDirectory($workspace) | Out-Null
        Write-CmaUtf8Text -Path $markerPath -Text (@{ repositoryName=$name; remoteIdentity=$identity; normalizedGitRootSha256=$hash } | ConvertTo-Json)
    }
    return $workspace
}

function Get-CmaSha256Hex {
    param([Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text)
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($Text)))).Replace('-', '').ToLowerInvariant() } finally { $sha.Dispose() }
}

function Get-CmaCheckoutSha256 {
    param([string]$RepositoryRoot = '')
    $root = if ($RepositoryRoot) { $RepositoryRoot } else { Get-CmaRepositoryRoot }
    return Get-CmaSha256Hex -Text ([IO.Path]::GetFullPath($root).Replace('\', '/').TrimEnd('/').ToLowerInvariant())
}

# Evidence context selection (cma guide architecture): CMA_SESSION_CONTEXT, else
# CODEX_THREAD_ID, else CLAUDE_CODE_SESSION_ID, else the checkout alone. The checkout is always part
# of the key, so worktrees never share a context. Only a bounded hash of the selector is stored or used in paths.
function Get-CmaSessionContext {
    param([string]$RepositoryRoot = '')
    $kind = 'checkout'; $value = ''
    if (-not [string]::IsNullOrEmpty($env:CMA_SESSION_CONTEXT)) {
        $kind = 'explicit'; $value = $env:CMA_SESSION_CONTEXT
    } elseif (-not [string]::IsNullOrEmpty($env:CODEX_THREAD_ID)) {
        $kind = 'codex-thread'; $value = $env:CODEX_THREAD_ID
    } elseif (-not [string]::IsNullOrEmpty($env:CLAUDE_CODE_SESSION_ID)) {
        $kind = 'claude-session'; $value = $env:CLAUDE_CODE_SESSION_ID
    }
    if ($value.Length -gt 256 -or $value -match '[\x00-\x1f\x7f]' -or ($kind -ne 'checkout' -and [string]::IsNullOrWhiteSpace($value))) {
        throw "CMA evidence context selector ($kind) must be 1-256 printable characters."
    }
    $checkout = Get-CmaCheckoutSha256 -RepositoryRoot $RepositoryRoot
    $key = (Get-CmaSha256Hex -Text ("cma-session-context/v1`n$checkout`n$kind`n$value")).Substring(0, 32)
    return [pscustomobject]@{ kind = $kind; key = $key; checkoutSha256 = $checkout }
}

function Get-CmaContextSessionFile {
    param([string]$RepositoryRoot = '')
    $context = Get-CmaSessionContext -RepositoryRoot $RepositoryRoot
    return Join-Path (Join-Path (Get-CmaEvidenceRoot) 'active') ($context.key + '.json')
}

function Get-CmaLegacySessionFile {
    return Join-Path (Get-CmaEvidenceRoot) 'active-session.json'
}

function Read-CmaSessionPointer {
    param([Parameter(Mandatory = $true)][string]$Path)
    Assert-CmaNoReparsePoint -Path $Path
    try {
        $state = Get-Content -LiteralPath $Path -Raw -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
    } catch {
        throw "Malformed CMA evidence session pointer: $Path"
    }
    if ($null -eq $state -or $null -eq $state.PSObject.Properties['sessionId'] -or
            $null -eq $state.PSObject.Properties['sessionDirectory']) {
        throw "Malformed CMA evidence session pointer: $Path"
    }
    $id = [string]$state.sessionId
    $work = [IO.Path]::GetFullPath((Join-Path (Get-CmaEvidenceRoot) 'work')).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $directory = [IO.Path]::GetFullPath([string]$state.sessionDirectory).TrimEnd([IO.Path]::DirectorySeparatorChar)
    if ($id -notmatch '^[A-Za-z0-9._-]+$' -or $id -match '^\.+$' -or
            (Split-Path -Leaf $directory) -cne $id -or (Split-Path -Parent $directory) -ne $work) {
        throw 'Active evidence session points outside its exact external work directory.'
    }
    foreach ($evidencePath in @($directory) + @('events.jsonl', 'metadata.json', 'commands', 'artifacts' | ForEach-Object { Join-Path $directory $_ })) {
        Assert-CmaNoReparsePoint -Path $evidencePath
    }
    return $state
}

# Every existing item between the shadow workspace and Path must be a real file or directory,
# so a symlink or junction cannot redirect evidence writes outside the exact session.
function Assert-CmaNoReparsePoint {
    param([Parameter(Mandatory = $true)][string]$Path)
    $separator = [IO.Path]::DirectorySeparatorChar
    $comparison = if (Test-CmaIsWindows) { [StringComparison]::OrdinalIgnoreCase } else { [StringComparison]::Ordinal }
    $shadow = [IO.Path]::GetFullPath((Split-Path -Parent (Split-Path -Parent (Get-CmaEvidenceRoot)))).TrimEnd($separator)
    $full = [IO.Path]::GetFullPath($Path).TrimEnd($separator)
    if (-not $full.StartsWith($shadow + $separator, $comparison)) {
        throw 'Evidence path escapes the shadow workspace.'
    }
    for ($item = $full; $item.Length -gt $shadow.Length; $item = Split-Path -Parent $item) {
        if ((Test-Path -LiteralPath $item) -and
                ((Get-Item -LiteralPath $item -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Evidence path contains a symlink or junction: $item"
        }
    }
}

# A context-scoped pointer must carry its full context binding, and its session metadata must agree.
function Assert-CmaScopedSessionPointer {
    param([Parameter(Mandatory = $true)]$State)
    $context = Get-CmaSessionContext
    $fields = @{}
    foreach ($name in 'schemaVersion', 'contextKind', 'contextKey', 'checkoutSha256') {
        $property = $State.PSObject.Properties[$name]
        if ($null -eq $property) { throw "Evidence session pointer lacks $name; refusing to use it." }
        $fields[$name] = [string]$property.Value
    }
    if ($fields.schemaVersion -ne '2' -or $fields.contextKind -cne $context.kind -or
            $fields.contextKey -cne $context.key -or $fields.checkoutSha256 -cne $context.checkoutSha256) {
        throw 'Evidence session pointer belongs to a different context; refusing to use it.'
    }
    try {
        $metadata = Get-Content -LiteralPath (Join-Path $State.sessionDirectory 'metadata.json') -Raw -ErrorAction Stop |
            ConvertFrom-Json -ErrorAction Stop
    } catch {
        throw 'Evidence session metadata is missing or malformed; refusing to use it.'
    }
    $metadataId = $metadata.PSObject.Properties['sessionId']
    $binding = $metadata.PSObject.Properties['sessionContext']
    $boundKey = if ($null -ne $binding -and $null -ne $binding.Value) { $binding.Value.PSObject.Properties['key'] } else { $null }
    if ($null -eq $metadataId -or [string]$metadataId.Value -cne [string]$State.sessionId -or
            $null -eq $boundKey -or [string]$boundKey.Value -cne $context.key) {
        throw 'Evidence session metadata is bound to a different session or context.'
    }
}

# A pre-context active-session.json belongs only to the checkout recorded in its session metadata.
function Test-CmaLegacySessionOwned {
    param(
        [Parameter(Mandatory = $true)]$State,
        [string]$RepositoryRoot = ''
    )
    try {
        $metadata = Get-Content -LiteralPath (Join-Path $State.sessionDirectory 'metadata.json') -Raw -ErrorAction Stop |
            ConvertFrom-Json -ErrorAction Stop
        $owner = $metadata.PSObject.Properties['repository']
        if ($null -eq $owner -or [string]::IsNullOrWhiteSpace([string]$owner.Value)) { return $false }
        return (Get-CmaCheckoutSha256 -RepositoryRoot ([string]$owner.Value)) -eq (Get-CmaCheckoutSha256 -RepositoryRoot $RepositoryRoot)
    } catch {
        return $false
    }
}

function Get-CmaActiveSessionFile {
    param([string]$RepositoryRoot = '')
    $scoped = Get-CmaContextSessionFile -RepositoryRoot $RepositoryRoot
    $legacy = Get-CmaLegacySessionFile
    # Legacy active-session.json is used only when CMA_LEGACY_SESSION_ID pins its exact session;
    # no context adopts it implicitly. Once it is closed the pin falls through to the scoped pointer.
    $pin = $env:CMA_LEGACY_SESSION_ID
    if ([string]::IsNullOrEmpty($pin) -or -not (Test-Path -LiteralPath $legacy -PathType Leaf)) {
        return $scoped
    }
    if (Test-Path -LiteralPath $scoped) {
        throw 'CMA_LEGACY_SESSION_ID is set but this context also has its own evidence session; unset one.'
    }
    $state = Read-CmaSessionPointer -Path $legacy
    if ([string]$state.sessionId -cne $pin -or -not (Test-CmaLegacySessionOwned -State $state -RepositoryRoot $RepositoryRoot)) {
        throw 'CMA_LEGACY_SESSION_ID does not name the legacy evidence session owned by this checkout.'
    }
    return $legacy
}

function New-CmaUtf8TextFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text
    )

    # CreateNew is the atomic claim: it fails instead of replacing an existing file.
    [System.IO.Directory]::CreateDirectory((Split-Path -Parent $Path)) | Out-Null
    $bytes = (New-Object System.Text.UTF8Encoding($false)).GetBytes($Text)
    $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::CreateNew, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
}

function ConvertTo-CmaSafeName {
    param(
        [Parameter(Mandatory = $true)][string]$Value,
        [int]$MaximumLength = 80
    )

    $safe = $Value.Trim().ToLowerInvariant() -replace '[^a-z0-9._-]+', '-'
    $safe = $safe.Trim('-')
    if ([string]::IsNullOrWhiteSpace($safe)) {
        $safe = 'session'
    }
    if ($safe.Length -gt $MaximumLength) {
        $safe = $safe.Substring(0, $MaximumLength)
    }
    return $safe
}

function Write-CmaUtf8Text {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Text
    )

    $parent = Split-Path -Parent $Path
    if ($parent) {
        [System.IO.Directory]::CreateDirectory($parent) | Out-Null
    }
    $encoding = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($Path, $Text, $encoding)
}

function Add-CmaUtf8Line {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Line
    )

    $parent = Split-Path -Parent $Path
    if ($parent) {
        [System.IO.Directory]::CreateDirectory($parent) | Out-Null
    }
    $bytes = (New-Object System.Text.UTF8Encoding($false)).GetBytes($Line + [Environment]::NewLine)
    # Exclusive append with bounded retry, so concurrent writers (such as closes sharing the
    # archive index) never interleave lines or fail on a transient sharing violation.
    # Off Windows, FileShare.Read maps to a shared advisory lock, so only FileShare.None serializes appenders.
    $share = if (Test-CmaIsWindows) { [System.IO.FileShare]::Read } else { [System.IO.FileShare]::None }
    for ($attempt = 1; ; $attempt++) {
        try {
            $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Append, [System.IO.FileAccess]::Write, $share)
            break
        } catch {
            $sharing = $_.Exception
            while ($null -ne $sharing -and $sharing -isnot [System.IO.IOException]) { $sharing = $sharing.InnerException }
            if ($null -eq $sharing -or $sharing -is [System.IO.FileNotFoundException] -or
                    $sharing -is [System.IO.DirectoryNotFoundException] -or $attempt -ge 100) { throw }
            Start-Sleep -Milliseconds (Get-Random -Minimum 10 -Maximum 60)
        }
    }
    try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
}

function Get-CmaActiveSession {
    $stateFile = Get-CmaActiveSessionFile
    if (-not (Test-Path -LiteralPath $stateFile -PathType Leaf)) {
        throw 'No active CMA agent evidence session. Run Start-CmaAgentSession.ps1 first.'
    }

    $state = Read-CmaSessionPointer -Path $stateFile
    # Get-CmaActiveSessionFile returns the legacy pointer only after verifying its pinned owner.
    if ($stateFile -ne (Get-CmaLegacySessionFile)) {
        Assert-CmaScopedSessionPointer -State $state
    }
    if (-not (Test-Path -LiteralPath $state.sessionDirectory -PathType Container)) {
        throw "Active CMA session directory is missing: $($state.sessionDirectory)"
    }
    return $state
}

function Write-CmaAgentEventInternal {
    param(
        [Parameter(Mandatory = $true)][string]$Type,
        [Parameter(Mandatory = $true)][AllowEmptyString()][string]$Message,
        [hashtable]$Data = @{},
        # Only for closing a validated stale session; everything else writes to this context's session.
        $Session = $null
    )

    $session = if ($null -ne $Session) { $Session } else { Get-CmaActiveSession }
    $eventRecord = [ordered]@{
        schemaVersion = 1
        timestampUtc = [DateTimeOffset]::UtcNow.ToString('o')
        timestampLocal = [DateTimeOffset]::Now.ToString('o')
        sessionId = $session.sessionId
        agent = $session.agent
        type = $Type
        message = $Message
        data = $Data
    }
    Add-CmaUtf8Line -Path (Join-Path $session.sessionDirectory 'events.jsonl') `
        -Line ($eventRecord | ConvertTo-Json -Depth 20 -Compress)
}

# ConvertFrom-Json turns ISO timestamps into DateTime (Local or Utc kind); keep the exact instant.
function ConvertTo-CmaInstant {
    param($Value)
    if ($Value -is [DateTimeOffset]) { return $Value }
    if ($Value -is [DateTime]) {
        return [DateTimeOffset]$(if ($Value.Kind -eq [DateTimeKind]::Unspecified) { [DateTime]::SpecifyKind($Value, [DateTimeKind]::Utc) } else { $Value })
    }
    return [DateTimeOffset]::Parse([string]$Value, [Globalization.CultureInfo]::InvariantCulture)
}

# A logged command's wrapper can be killed (agent tool timeout, user interrupt, the conversation ending) before
# it writes command.end. The start record carries the wrapper PID and process start time, so a later close can
# tell a dead wrapper from a live one without trusting a reused PID.
function Test-CmaWrapperAlive {
    param($StartData)
    $pidProperty = if ($null -ne $StartData) { $StartData.PSObject.Properties['wrapperProcessId'] } else { $null }
    $startProperty = if ($null -ne $StartData) { $StartData.PSObject.Properties['wrapperStartedUtc'] } else { $null }
    if ($null -eq $pidProperty -or $null -eq $startProperty) { return $null }
    $process = Get-Process -Id ([int]$pidProperty.Value) -ErrorAction SilentlyContinue
    if ($null -eq $process) { return $false }
    try {
        $delta = [Math]::Abs(($process.StartTime.ToUniversalTime() - (ConvertTo-CmaInstant $startProperty.Value).UtcDateTime).TotalSeconds)
        return $delta -lt 2
    } catch {
        return $null
    } finally {
        $process.Dispose()
    }
}

function Read-CmaSessionEvents {
    param([Parameter(Mandatory = $true)]$Session)
    $path = Join-Path $Session.sessionDirectory 'events.jsonl'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { return @() }
    return @(Get-Content -LiteralPath $path | ForEach-Object {
        try { $_ | ConvertFrom-Json -ErrorAction Stop } catch { $null }
    } | Where-Object { $null -ne $_ })
}

# command.start records without a command.end. alive is true/false, or null for records written before
# the wrapper recorded its process identity.
function Get-CmaOpenCommands {
    param([Parameter(Mandatory = $true)]$Session)
    $events = Read-CmaSessionEvents -Session $Session
    $ended = @{}
    foreach ($eventRecord in $events) {
        if ($eventRecord.type -eq 'command.end' -and $null -ne $eventRecord.data) { $ended[[string]$eventRecord.data.commandId] = $true }
    }
    return @($events | Where-Object { $_.type -eq 'command.start' -and $null -ne $_.data -and -not $ended[[string]$_.data.commandId] } |
        ForEach-Object {
            [pscustomobject]@{
                commandId = [string]$_.data.commandId
                startedAtUtc = (ConvertTo-CmaInstant $_.timestampUtc).ToString('o')
                command = [string]$_.message
                transcript = [string]$_.data.transcript
                alive = Test-CmaWrapperAlive -StartData $_.data
            }
        })
}

# Adds an explicit interrupted command.end for every open command whose wrapper is gone (or unknown, for
# pre-identity records). Commands whose wrapper is still alive are left open and returned as running.
function Complete-CmaInterruptedCommands {
    param([Parameter(Mandatory = $true)]$Session)
    $interrupted = @(); $running = @()
    foreach ($open in Get-CmaOpenCommands -Session $Session) {
        if ($open.alive -eq $true) { $running += $open.commandId; continue }
        Write-CmaAgentEventInternal -Session $Session -Type 'command.end' -Message $open.command -Data @{
            commandId = $open.commandId
            interrupted = $true
            reason = if ($null -eq $open.alive) { 'wrapper_identity_unrecorded' } else { 'wrapper_terminated' }
            exitCode = $null
            succeeded = $false
            transcript = $open.transcript
            reconciledAtUtc = [DateTimeOffset]::UtcNow.ToString('o')
        }
        $interrupted += $open.commandId
    }
    return [pscustomobject]@{ interrupted = @($interrupted); running = @($running) }
}

# Active sessions in other contexts that look abandoned: idle for at least IdleMinutes and no live wrapper.
# Detection only; closing one needs the owner (Close-CmaAgentSession.ps1 -SessionId -OwnerApprovedStaleClose).
function Get-CmaStaleSessions {
    param([int]$IdleMinutes = 120)
    $activeDirectory = Join-Path (Get-CmaEvidenceRoot) 'active'
    if (-not (Test-Path -LiteralPath $activeDirectory -PathType Container)) { return @() }
    $own = Get-CmaContextSessionFile
    $now = [DateTimeOffset]::UtcNow
    $stale = @()
    foreach ($file in Get-ChildItem -LiteralPath $activeDirectory -Filter '*.json' -File) {
        if ($file.FullName -eq $own) { continue }
        try { $state = Read-CmaSessionPointer -Path $file.FullName } catch { continue }
        $events = Read-CmaSessionEvents -Session $state
        $last = ConvertTo-CmaInstant $(if ($events.Count -gt 0) { $events[-1].timestampUtc } else { $state.startedAtUtc })
        $idle = ($now - $last).TotalMinutes
        if ($idle -lt $IdleMinutes) { continue }
        $open = Get-CmaOpenCommands -Session $state
        if (@($open | Where-Object { $_.alive -eq $true }).Count -gt 0) { continue }
        $stale += [pscustomobject]@{
            sessionId = [string]$state.sessionId
            agent = [string]$state.agent
            purpose = [string]$state.purpose
            lastEventUtc = $last.ToString('o')
            idleHours = [Math]::Round($idle / 60, 1)
            openCommands = @($open).Count
        }
    }
    return @($stale)
}

function Get-CmaFileSha256 {
    param([Parameter(Mandatory = $true)][string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
}

function Get-CmaRelativePath {
    param(
        [Parameter(Mandatory = $true)][string]$BasePath,
        [Parameter(Mandatory = $true)][string]$Path
    )

    $resolvedBase = [System.IO.Path]::GetFullPath((Resolve-Path -LiteralPath $BasePath).Path)
    $resolvedPath = [System.IO.Path]::GetFullPath((Resolve-Path -LiteralPath $Path).Path)
    $comparison = if (Test-CmaIsWindows) { [System.StringComparison]::OrdinalIgnoreCase } else { [System.StringComparison]::Ordinal }
    $baseRoot = [System.IO.Path]::GetPathRoot($resolvedBase)
    $pathRoot = [System.IO.Path]::GetPathRoot($resolvedPath)
    if (-not [string]::Equals($baseRoot, $pathRoot, $comparison)) {
        return $resolvedPath.Replace('\', '/')
    }
    $separators = [char[]]@([System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
    $baseRest = $resolvedBase.Substring($baseRoot.Length).Trim($separators)
    $pathRest = $resolvedPath.Substring($pathRoot.Length).Trim($separators)
    [string[]]$baseParts = @()
    if (-not [string]::IsNullOrEmpty($baseRest)) {
        [string[]]$baseParts = @($baseRest.Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries))
    }
    [string[]]$pathParts = @()
    if (-not [string]::IsNullOrEmpty($pathRest)) {
        [string[]]$pathParts = @($pathRest.Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries))
    }
    $common = 0
    $limit = [Math]::Min($baseParts.Count, $pathParts.Count)
    while ($common -lt $limit -and [string]::Equals($baseParts[$common], $pathParts[$common], $comparison)) {
        $common++
    }
    $relativeParts = [System.Collections.Generic.List[string]]::new()
    for ($i = $common; $i -lt $baseParts.Count; $i++) {
        $relativeParts.Add('..')
    }
    for ($i = $common; $i -lt $pathParts.Count; $i++) {
        $relativeParts.Add($pathParts[$i])
    }
    if ($relativeParts.Count -eq 0) {
        return '.'
    }
    return ($relativeParts.ToArray() -join '/')
}
