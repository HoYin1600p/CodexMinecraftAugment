Set-StrictMode -Version Latest

function Get-CmaRepositoryRoot {
    return (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
}

function Get-CmaEvidenceRoot {
    return Join-Path (Get-CmaRepositoryRoot) '.cma-agent-evidence'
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
