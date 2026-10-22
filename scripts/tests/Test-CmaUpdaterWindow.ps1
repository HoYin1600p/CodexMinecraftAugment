[CmdletBinding()]
param()

# Classification of an updater window and, on Windows, a live read-only UI Automation read of a disposable WinForms
# stand-in window. The stand-in closes itself; the test never closes, focuses or clicks anything.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$scriptsRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $scriptsRoot 'cma-updater-window.ps1')

function Assert-That([bool]$Condition, [string]$Message) {
    if (-not $Condition) { throw "FAILED: $Message" }
}
function New-Content([string]$Title, [string[]]$Texts, $Buttons, [bool]$Progress = $false) {
    return [pscustomobject]@{ title = $Title; texts = $Texts; buttons = @($Buttons); hasProgressBar = $Progress }
}
function New-Button([string]$Name, [bool]$Enabled = $true) { return [pscustomobject]@{ name = $Name; enabled = $Enabled } }

# --- classification ---
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @('A new version is available.') @((New-Button 'Update'), (New-Button 'Skip'), (New-Button 'Close')))) -eq 'update_prompt') 'Update/Skip with update wording is a prompt'
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @('Apply changes?') @((New-Button 'Yes'), (New-Button 'No')))) -eq 'update_prompt') 'two decision buttons are a prompt'
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @('Downloading update 3/10') @((New-Button 'Cancel')) $true)) -eq 'progress') 'a progress bar with only Cancel is progress'
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @('Please wait, checking for updates') @())) -eq 'progress') 'progress wording without choices is progress'
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @() @((New-Button 'Close')))) -eq 'unknown') 'frame buttons only are unknown'
Assert-That ((Get-CmaUpdaterWindowClassification -Content (New-Content 'unsup' @('A new version is available.') @((New-Button 'Update' $false), (New-Button 'Skip' $false)))) -eq 'unknown') 'disabled buttons are not a choice'
Assert-That ((Get-CmaUpdaterWindowClassification -Content $null) -eq 'unknown') 'no content is unknown'

# --- live read-only read (Windows) ---
if (Test-CmaWindowsPlatform) {
    $workspace = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-updater-window-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $workspace -Force | Out-Null
    $standIn = Join-Path $workspace 'updater-standin.ps1'
    Set-Content -LiteralPath $standIn -Encoding utf8NoBOM -Value @'
param([string]$Mode)
Add-Type -AssemblyName System.Windows.Forms
$form = [System.Windows.Forms.Form]::new()
$form.Text = 'unsup stand-in'
$form.Width = 420; $form.Height = 220
$label = [System.Windows.Forms.Label]::new()
$label.Text = if ($Mode -eq 'prompt') { 'A new version of the pack is available.' } else { 'Downloading update, please wait' }
$label.AutoSize = $true; $label.Left = 12; $label.Top = 12
$form.Controls.Add($label)
if ($Mode -eq 'prompt') {
    foreach ($entry in @(@('Update', 12), @('Skip', 110))) {
        $button = [System.Windows.Forms.Button]::new(); $button.Text = $entry[0]; $button.Left = $entry[1]; $button.Top = 60
        $form.Controls.Add($button)
    }
} else {
    $bar = [System.Windows.Forms.ProgressBar]::new(); $bar.Left = 12; $bar.Top = 60; $bar.Width = 300; $bar.Value = 40
    $form.Controls.Add($bar)
}
$timer = [System.Windows.Forms.Timer]::new(); $timer.Interval = 25000
$timer.Add_Tick({ $form.Close() })
$timer.Start()
[System.Windows.Forms.Application]::Run($form)
'@
    $pwshPath = (Get-Process -Id $PID).Path
    $processes = @()
    try {
        foreach ($case in @(@('prompt', 'update_prompt'), @('progress', 'progress'))) {
            $process = Start-Process -FilePath $pwshPath -ArgumentList '-NoProfile', '-File', ('"' + $standIn + '"'), $case[0] -PassThru
            $processes += $process
            $content = $null
            $deadline = [DateTime]::UtcNow.AddSeconds(20)
            while ([DateTime]::UtcNow -lt $deadline) {
                Start-Sleep -Milliseconds 700
                try { $content = Read-CmaWindowUiaContent -ProcessId $process.Id } catch { $content = $null }
                if ($null -ne $content -and @($content.texts).Count -gt 0) { break }
            }
            Assert-That ($null -ne $content -and @($content.texts).Count -gt 0) "UI Automation read the $($case[0]) stand-in window text"
            Assert-That ($content.title -eq 'unsup stand-in') 'the window title is read'
            $class = Get-CmaUpdaterWindowClassification -Content $content
            Assert-That ($class -eq $case[1]) "the $($case[0]) stand-in is classified $($case[1]) (got $class; buttons: $((@($content.buttons) | ForEach-Object { $_.name }) -join ','); progress: $($content.hasProgressBar))"
            if ($case[0] -eq 'prompt') {
                $names = @($content.buttons | ForEach-Object { $_.name })
                Assert-That (($names -contains 'Update') -and ($names -contains 'Skip')) 'the prompt buttons are listed'
                Assert-That (@($content.buttons | Where-Object { $_.name -eq 'Update' })[0].enabled) 'the button enabled state is read'
            } else {
                Assert-That ([bool]$content.hasProgressBar) 'the progress bar is detected'
            }
            # Reading changed nothing: the stand-in is still alive, with no window closed or clicked by the reader.
            Assert-That (-not $process.HasExited) 'reading the window did not close it'
        }
    } finally {
        # The stand-ins close themselves; wait for that rather than ending them.
        foreach ($process in $processes) { [void]$process.WaitForExit(40000) }
        Remove-Item -LiteralPath $workspace -Recurse -Force -ErrorAction SilentlyContinue
    }
    $threw = $false
    try { [void](Read-CmaWindowUiaContent -ProcessId 2147483000 -TimeoutSeconds 5) } catch { $threw = $true }
    $none = if ($threw) { $null } else { Read-CmaWindowUiaContent -ProcessId 2147483000 -TimeoutSeconds 5 }
    Assert-That ($threw -or (@($none.texts).Count -eq 0 -and $none.windowCount -eq 0)) 'a process without windows reads as empty'
} else {
    $threw = $false
    try { [void](Read-CmaWindowUiaContent -ProcessId 1) } catch { $threw = $_.Exception.Message -match 'only available on Windows' }
    Assert-That $threw 'the UI Automation reader is skipped off Windows'
}
Write-Output 'CMA updater window test passed.'
exit 0
