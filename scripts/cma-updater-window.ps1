Set-StrictMode -Version Latest

# Read-only observation of the window a pack's pre-launch updater (unsup) shows, through UI Automation.
# This only enumerates elements and reads their Name/IsEnabled/ControlType. It never calls an automation pattern
# (Invoke, Toggle, ...), never sets focus, never sends input and never closes anything, so the user's decision
# stays with the user. Windows only; callers treat an unreadable window as "unknown".

. (Join-Path $PSScriptRoot 'cma-platform.ps1')

# UI Automation read of every top-level window of one process. Returns { title, texts[], buttons[{name, enabled}],
# hasProgressBar, elementCount }. Runs in its own runspace with a timeout because a hung window can block UIA calls.
function Read-CmaWindowUiaContent {
    param([Parameter(Mandatory = $true)][int]$ProcessId, [int]$TimeoutSeconds = 8, [int]$MaxElements = 300)
    if (-not (Test-CmaWindowsPlatform)) { throw 'UI Automation is only available on Windows.' }
    $reader = {
        param([int]$TargetProcessId, [int]$Limit)
        Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
        $automation = [System.Windows.Automation.AutomationElement]
        $scope = [System.Windows.Automation.TreeScope]
        $condition = [System.Windows.Automation.PropertyCondition]::new($automation::ProcessIdProperty, $TargetProcessId)
        $content = [ordered]@{ title = ''; texts = @(); buttons = @(); hasProgressBar = $false; elementCount = 0; windowCount = 0 }
        $windows = $automation::RootElement.FindAll($scope::Children, $condition)
        $content.windowCount = $windows.Count
        $seen = 0
        foreach ($window in $windows) {
            if (-not $content.title) { $content.title = [string]$window.Current.Name }
            foreach ($element in $window.FindAll($scope::Descendants, [System.Windows.Automation.Condition]::TrueCondition)) {
                if (++$seen -gt $Limit) { break }
                $type = [string]$element.Current.ControlType.ProgrammaticName
                $name = [string]$element.Current.Name
                switch ($type) {
                    'ControlType.Text' { if ($name.Trim()) { $content.texts += $name.Trim() } }
                    'ControlType.Button' { $content.buttons += [ordered]@{ name = $name.Trim(); enabled = [bool]$element.Current.IsEnabled } }
                    'ControlType.ProgressBar' { $content.hasProgressBar = $true }
                }
            }
        }
        $content.elementCount = [Math]::Min($seen, $Limit)
        return $content
    }
    $shell = [powershell]::Create()
    try {
        [void]$shell.AddScript($reader.ToString()).AddArgument($ProcessId).AddArgument($MaxElements)
        $async = $shell.BeginInvoke()
        if (-not $async.AsyncWaitHandle.WaitOne([TimeSpan]::FromSeconds($TimeoutSeconds))) {
            [void]$shell.BeginStop($null, $null)
            throw "UI Automation did not answer within $TimeoutSeconds seconds."
        }
        $output = $shell.EndInvoke($async)
        if ($shell.HadErrors) { throw [string]$shell.Streams.Error[0] }
        return $output | Select-Object -First 1
    } finally {
        # Not disposed while a timed-out read may still be running; the short-lived caller process ends it.
        if ($async.IsCompleted) { $shell.Dispose() }
    }
}

# Title-bar buttons of the window frame are not part of what the updater asks.
function Test-CmaFrameButton {
    param([string]$Name)
    return $Name -match '(?i)^(minimi[sz]e|maximi[sz]e|restore|restore down|close|system|system menu)$' -or [string]::IsNullOrWhiteSpace($Name)
}

# update_prompt: the window offers a choice (an enabled button besides the frame buttons) about an update.
# progress: a progress bar, or progress wording with nothing to choose. unknown: anything else.
function Get-CmaUpdaterWindowClassification {
    param($Content)
    if ($null -eq $Content) { return 'unknown' }
    $buttons = @($Content.buttons | Where-Object { -not (Test-CmaFrameButton ([string]$_.name)) })
    $enabledButtons = @($buttons | Where-Object { [bool]$_.enabled })
    $text = (@($Content.texts) + @([string]$Content.title) + @($buttons | ForEach-Object { [string]$_.name })) -join ' '
    $promptWords = '(?i)\b(update|updates|new version|available|changelog|download|install|upgrade)\b'
    # A lone Cancel/OK next to a progress bar is not a decision about an update.
    $choiceWords = '(?i)^(yes|no|update|skip|later|install|download|accept|decline|continue|ignore|not now|remind me later|update now|skip update)$'
    $hasChoice = @($enabledButtons | Where-Object { ([string]$_.name) -match $choiceWords }).Count -gt 0
    if ($hasChoice -and ($text -match $promptWords -or $enabledButtons.Count -ge 2)) { return 'update_prompt' }
    if ([bool]$Content.hasProgressBar) { return 'progress' }
    if ($enabledButtons.Count -eq 0 -and $text -match '(?i)\b(downloading|checking|applying|updating|please wait|progress)\b') { return 'progress' }
    return 'unknown'
}
