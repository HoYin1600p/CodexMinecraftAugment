function ConvertTo-CmaPublicGapText {
    param([AllowEmptyString()][string]$Text)
    if ($Text.Length -gt 12000) { throw 'Gap field exceeds its public submission limit.' }
    $safe = $Text -replace '(?i)[a-z]:[\\/][^\r\n]*', '[local path redacted]'
    $safe = $safe -replace '(?i)(/Users/|/home/|\\\\)[^\s]+', '[local path redacted]'
    $safe = $safe -replace '(?i)\b(?:github_pat_[A-Za-z0-9_]+|gh[pousr]_[A-Za-z0-9_]+)\b', '[credential redacted]'
    $safe = $safe -replace '(?i)(Bearer\s+|(?:token|password|secret|api[_-]?key)\s*[:=]\s*)[^\s,;]+', '$1[credential redacted]'
    $safe = $safe -replace '(?i)https?://[^\s/@]+:[^\s/@]+@', 'https://[credentials-redacted]@'
    $safe = $safe -replace '\b[A-Fa-f0-9]{32,}\b', '[identifier redacted]'
    if ($env:USERNAME -and $env:USERNAME.Length -ge 3) {
        $safe = $safe -replace ('(?i)\b' + [regex]::Escape($env:USERNAME) + '\b'), '[local account redacted]'
    }
    if ($safe -match '(?i)\.cma-local-history|bridge-token\.txt|agent-evidence|\.cma-agent-evidence') {
        throw 'Private evidence references cannot be submitted. Summarize the capability gap without evidence contents or links.'
    }
    return $safe
}
