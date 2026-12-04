Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
. (Join-Path $repo 'scripts\CmaBuildVersion.Common.ps1')

function Assert-Eq($Actual, $Expected, [string]$Message) {
    if ($Actual -cne $Expected) {
        throw "Assertion failed ($Message): expected '$Expected', got '$Actual'"
    }
}

# Explicit stamp formatting (root version without '+', edition version with '+')
Assert-Eq (Format-CmaModVersion -BaseVersion '0.18.3-dev' -Stamp '412.b8a0478') '0.18.3-dev+412.b8a0478' 'root version gets +stamp'
Assert-Eq (Format-CmaModVersion -BaseVersion '0.2.4+1.18.2' -Stamp '412.b8a0478') '0.2.4+1.18.2.412.b8a0478' 'edition version with + gets .stamp'
Assert-Eq (Format-CmaModVersion -BaseVersion '0.18.3-dev+412.b8a0478' -Stamp '412.b8a0478') '0.18.3-dev+412.b8a0478' 'root version stamping is idempotent'
Assert-Eq (Format-CmaModVersion -BaseVersion '0.2.4+1.18.2.412.b8a0478' -Stamp '412.b8a0478') '0.2.4+1.18.2.412.b8a0478' 'edition version stamping is idempotent'
Assert-Eq (Format-CmaModVersion -BaseVersion '0.18.3-dev' -Stamp 'none') '0.18.3-dev' 'none disables stamp'

# Non-git directory returns no stamp
$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-ver-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmp -Force | Out-Null
try {
    Assert-Eq (Get-CmaGitStamp -RepositoryRoot $tmp) '' 'non-git directory produces empty stamp'
    Assert-Eq (Format-CmaModVersion -BaseVersion '1.0' -RepositoryRoot $tmp) '1.0' 'non-git directory leaves version unchanged'
} finally {
    Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

# Real repository checkout returns <digits>.<7+ hex> and never appends .dirty
$liveStamp = Get-CmaGitStamp -RepositoryRoot $repo
if ($liveStamp -notmatch '^\d+\.[0-9a-f]{7,}$') {
    throw "Live git stamp did not match <count>.<shortSha>: '$liveStamp'"
}
if ($liveStamp -match 'dirty') {
    throw "Live git stamp must not include dirty: '$liveStamp'"
}

Write-Host "PASS: Test-CmaBuildVersion.ps1 (liveStamp=$liveStamp)"
