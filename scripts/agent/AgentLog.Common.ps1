Set-StrictMode -Version Latest

function Get-CmaRepositoryRoot {
    return (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
}

function Get-CmaEvidenceRoot {
    return Join-Path (Get-CmaShadowWorkspace) 'logs\agent-evidence'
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
    $base = if ($env:CMA_CODEX_WORKSPACES_ROOT) {
        $env:CMA_CODEX_WORKSPACES_ROOT
    } elseif ([OperatingSystem]::IsWindows()) {
        "E:\Git Repo's\Codex Workspaces"
    } else {
        # The per-user XDG data directory always exists on Linux, unlike a removable Windows drive.
        $dataHome = if ($env:XDG_DATA_HOME) { $env:XDG_DATA_HOME } else { Join-Path $HOME '.local/share' }
        $default = Join-Path $dataHome 'codex-workspaces'
        [IO.Directory]::CreateDirectory($default) | Out-Null
        $default
    }
    if (-not (Test-Path -LiteralPath $base -PathType Container)) { throw 'External Codex workspace root is unavailable. Set CMA_CODEX_WORKSPACES_ROOT to an external directory.' }
    $workspace = Join-Path $base $name
    for ($ancestor = [IO.Path]::GetFullPath($workspace); $ancestor; $ancestor = Split-Path -Parent $ancestor) {
        if (Test-Path -LiteralPath (Join-Path $ancestor '.git')) { throw 'A shadow workspace cannot live inside a Git repository.' }
        if ((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Shadow workspace ancestors must not be symlinks or junctions.'
        }
    }
    $markerPath = Join-Path $workspace 'workspace-identity.json'
    $normalized = [IO.Path]::GetFullPath($root).Replace('\', '/').TrimEnd('/').ToLowerInvariant()
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $hash = ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($normalized)))).Replace('-', '').ToLowerInvariant() } finally { $sha.Dispose() }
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

function Get-CmaActiveSessionFile {
    return Join-Path (Get-CmaEvidenceRoot) 'active-session.json'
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
    $encoding = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::AppendAllText($Path, $Line + [Environment]::NewLine, $encoding)
}

function Get-CmaActiveSession {
    $stateFile = Get-CmaActiveSessionFile
    if (-not (Test-Path -LiteralPath $stateFile -PathType Leaf)) {
        throw 'No active CMA agent evidence session. Run Start-CmaAgentSession.ps1 first.'
    }

    $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
    $expected = [IO.Path]::GetFullPath((Join-Path (Join-Path (Get-CmaEvidenceRoot) 'work') ([string]$state.sessionId)))
    if ([string]$state.sessionId -notmatch '^[A-Za-z0-9._-]+$' -or
            [IO.Path]::GetFullPath([string]$state.sessionDirectory) -ne $expected) {
        throw 'Active evidence session points outside its exact external work directory.'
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
        [hashtable]$Data = @{}
    )

    $session = Get-CmaActiveSession
    $event = [ordered]@{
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
        -Line ($event | ConvertTo-Json -Depth 20 -Compress)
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

    $baseUri = New-Object System.Uri(((Resolve-Path -LiteralPath $BasePath).Path.TrimEnd('\') + '\'))
    $pathUri = New-Object System.Uri((Resolve-Path -LiteralPath $Path).Path)
    return [System.Uri]::UnescapeDataString($baseUri.MakeRelativeUri($pathUri).ToString())
}
