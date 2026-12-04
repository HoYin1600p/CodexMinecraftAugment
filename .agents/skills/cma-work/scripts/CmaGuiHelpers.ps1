# CMA GUI verification helpers for mod screens (dot-source inside an open CMA evidence session and through
# Invoke-CmaLoggedCommand.ps1, per the cma-work skill; only with the owner's permission). Works from the installed
# skill copy: the CMA checkout is resolved like Start-CmaWork.ps1 (CmaSkillCommon.ps1) and the live bridge URL and
# token come from the checkout's cma-instance-bridge.ps1 (the same resolver as cma-agent.ps1 -InstanceName).
#
#   . "$HOME\.agents\skills\cma-work\scripts\CmaGuiHelpers.ps1" -InstanceName '<Prism name or folder>' [-ShotDir '<dir>']
#   Open-ModConfig 'mymod'            # pause menu -> Forge config factory
#   Set-CanvasScale -CanvasWidth 980 -CanvasHeight 560   # only for screens that scale their own canvas
#   Describe                          # widget list (text-field values of secret-looking fields are hidden)
#   ClickText '^Save$'                # click a widget by its text (regex)
#   SetField 'title' 'New value'      # focus a text field by id/text and replace its value
#   Shot 'T01-settings'               # capture and keep a named copy of the framebuffer
#   PngShot 'shop-list' -Crop 1236,702  # full-quality F2 PNG, pointer parked first; optional centered/x,y,w,h crop
#   Close-AllScreens                  # close open screens before finishing
# -ShotDir defaults to <shadow workspace>\logs\client-runtime\instances\<key>\screenshots.
#
# Why the canvas scale (older CMA only; Set-CanvasScale auto-detects): screens that draw on a fixed virtual canvas and scale it with the PoseStack report widget
# bounds in canvas units through screen.inspect, while ui.click expects real GUI units. Multiply by the scale
# (min(1, guiWidth/canvasWidth, guiHeight/canvasHeight)) or clicks near the bottom/right miss.
# SECURITY: screen.inspect and CMA observation snapshots contain the REAL value of masked text boxes. Never print
# text-field values on login/connection screens; afterwards run Remove-SecretFromLogs.ps1.
param(
    [Parameter(Mandatory = $true)][Alias('InstanceFolder', 'Instance')][string]$InstanceName,
    [string]$ShotDir = '',
    [string]$RepositoryRoot = '',
    [string]$PrismRoot = ''
)
. (Join-Path $PSScriptRoot 'CmaSkillCommon.ps1')
$script:CmaRoot = Get-CmaCheckoutRoot -Explicit $RepositoryRoot
. (Join-Path $script:CmaRoot 'scripts\cma-instance-bridge.ps1')
$script:Cli = Join-Path $script:CmaRoot 'scripts\cma-cli.ps1'
$bridge = Resolve-CmaInstanceBridge -InstanceName $InstanceName -PrismRoot $PrismRoot
$script:TokenFile = $bridge.TokenFile
$script:GameRoot = $bridge.GameRoot
$script:BaseUrl = $bridge.BaseUrl
if ([string]::IsNullOrWhiteSpace($ShotDir)) {
    $instanceKey = Split-Path -Leaf (Get-CmaInstanceRuntimeDirectory -GameRoot $script:GameRoot)
    $ShotDir = Join-Path (Get-CmaCheckoutShadowWorkspace -Root $script:CmaRoot) ('logs/client-runtime/instances/' + $instanceKey + '/screenshots')
}
$script:ShotDir = $ShotDir
$script:Scale = 1.0
$script:LastPngShotAt = $null
New-Item -ItemType Directory -Force $ShotDir | Out-Null

function Cma([string]$Action, [string]$Json = '{}', [int]$Ticks = 400, [int]$Wall = 60) {
    $raw = & $script:Cli invoke -BaseUrl $script:BaseUrl -TokenFile $script:TokenFile -Action $Action `
        -ArgumentsJson $Json -TimeoutTicks $Ticks -WallTimeoutSeconds $Wall -Compact
    return ($raw | Out-String | ConvertFrom-Json)
}

function CmaCli([string]$Operation, [hashtable]$Extra = @{}) {
    & $script:Cli $Operation -BaseUrl $script:BaseUrl -TokenFile $script:TokenFile @Extra
}

# Bridge status (armed, control session, event sequence). It is a cma-cli operation, not an action, so Cma 'status' fails.
function Status() {
    return (CmaCli 'status' | Out-String | ConvertFrom-Json)
}

function Set-CanvasScale([int]$CanvasWidth, [int]$CanvasHeight) {
    # Older CMA reported widget bounds in the screen's canvas units; CMA from 2026-10-03 reports them already
    # transformed to GUI units. Detect which: canvas-unit bounds overflow the GUI size on a scaled screen.
    $d = (Cma 'screen.inspect' '{"actionableOnly":true}').data
    $v = $d.viewport
    $scale = [Math]::Min(1.0, [Math]::Min($v.guiWidth / [double]$CanvasWidth, $v.guiHeight / [double]$CanvasHeight))
    $maxRight = ($d.widgets | ForEach-Object { [double]$_.x + [double]$_.width } | Measure-Object -Maximum).Maximum
    $maxBottom = ($d.widgets | ForEach-Object { [double]$_.y + [double]$_.height } | Measure-Object -Maximum).Maximum
    $canvasUnits = $scale -lt 1.0 -and ($maxRight -gt $v.guiWidth -or $maxBottom -gt $v.guiHeight)
    $script:Scale = if ($canvasUnits) { $scale } else { 1.0 }
    "click scale $($script:Scale) (canvas scale $scale, bounds look like $(if ($canvasUnits) { 'canvas' } else { 'GUI' }) units; gui $($v.guiWidth)x$($v.guiHeight))"
}
function Shot([string]$Name) {
    $c = Cma 'observe.capture' (@{ reason = $Name } | ConvertTo-Json -Compress)
    $source = [string]$c.data.latestImagePath
    $target = Join-Path $script:ShotDir ($Name + [IO.Path]::GetExtension($source))
    Copy-Item -LiteralPath $source -Destination $target -Force
    return $target
}

function PngShot([string]$Name, [int[]]$Crop = @(), [switch]$KeepPointer) {
    $dir = Join-Path $script:GameRoot 'screenshots'
    New-Item -ItemType Directory -Force $dir | Out-Null
    $before = @(Get-ChildItem -LiteralPath $dir -Filter '*.png' | ForEach-Object FullName)
    if (-not $KeepPointer) {
        Cma 'window.pointer' '{"x":1,"y":1}' | Out-Null
        Start-Sleep -Milliseconds 400
    }
    if ($script:LastPngShotAt) {
        $sinceLast = ([DateTime]::UtcNow - $script:LastPngShotAt).TotalMilliseconds
        if ($sinceLast -lt 11000) { Start-Sleep -Milliseconds (11000 - $sinceLast) }
    }
    Cma 'window.key' '{"keyCode":291,"action":"tap"}' | Out-Null
    $script:LastPngShotAt = [DateTime]::UtcNow
    $new = $null
    for ($i = 0; $i -lt 30 -and -not $new; $i++) {
        Start-Sleep -Milliseconds 300
        $new = Get-ChildItem -LiteralPath $dir -Filter '*.png' | Where-Object { $before -notcontains $_.FullName } |
            Sort-Object LastWriteTime | Select-Object -Last 1
    }
    if (-not $new) { throw "F2 produced no new screenshot in '$dir' within 9 seconds (is a text field focused?)" }
    # Minecraft creates the file before its worker thread encodes the PNG, so an empty or half-written file can look
    # stable for a moment (gap 2cf88fcc): wait for the PNG's closing IEND chunk instead.
    $deadline = [DateTime]::UtcNow.AddSeconds(15)
    while (-not (Test-PngComplete $new.FullName) -and [DateTime]::UtcNow -lt $deadline) {
        Start-Sleep -Milliseconds 250
    }
    $new.Refresh()
    if (-not (Test-PngComplete $new.FullName)) {
        throw "F2 screenshot '$($new.FullName)' is still incomplete ($($new.Length) bytes) after 15 seconds"
    }
    $target = Join-Path $script:ShotDir ($Name + '.png')
    if ($Crop.Count -eq 0) { Copy-Item -LiteralPath $new.FullName -Destination $target -Force }
    else { Save-CroppedPng -Source $new.FullName -Target $target -Rect $Crop }
    return $target
}

function Test-PngComplete([string]$Path) {
    $stream = $null
    try {
        $stream = [System.IO.File]::Open($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        if ($stream.Length -lt 20) { return $false }
        $null = $stream.Seek(-12, [System.IO.SeekOrigin]::End)
        $trailer = [byte[]]::new(12)
        if ($stream.Read($trailer, 0, 12) -ne 12) { return $false }
        return [System.Text.Encoding]::ASCII.GetString($trailer, 4, 4) -eq 'IEND'
    } catch [System.IO.IOException] {
        return $false
    } finally {
        if ($stream) { $stream.Dispose() }
    }
}

function Save-CroppedPng([string]$Source, [string]$Target, [int[]]$Rect) {
    if ($Rect.Count -notin 2, 4) { throw '-Crop takes width,height (centered) or x,y,width,height in framebuffer pixels' }
    if ($IsWindows) {
        Add-Type -AssemblyName System.Drawing
        $image = [System.Drawing.Bitmap]::FromFile($Source)
        try {
            $x, $y, $w, $h = if ($Rect.Count -eq 2) {
                [int](($image.Width - $Rect[0]) / 2), [int](($image.Height - $Rect[1]) / 2), $Rect[0], $Rect[1]
            } else { $Rect }
            if ($x -lt 0 -or $y -lt 0 -or $x + $w -gt $image.Width -or $y + $h -gt $image.Height) {
                throw "Crop $x,$y ${w}x$h lies outside the $($image.Width)x$($image.Height) screenshot"
            }
            $cropped = $image.Clone([System.Drawing.Rectangle]::new($x, $y, $w, $h), $image.PixelFormat)
            try { $cropped.Save($Target, [System.Drawing.Imaging.ImageFormat]::Png) } finally { $cropped.Dispose() }
        } finally { $image.Dispose() }
        return
    }
    $python = Get-Command python3 -ErrorAction SilentlyContinue
    if (-not $python) { throw 'Cropping outside Windows needs python3 with Pillow; omit -Crop to keep the full screenshot' }
    $cropScript = @'
import sys
from PIL import Image
image = Image.open(sys.argv[1])
rect = [int(value) for value in sys.argv[3:]]
if len(rect) == 2:
    rect = [(image.width - rect[0]) // 2, (image.height - rect[1]) // 2] + rect
x, y, w, h = rect
if x < 0 or y < 0 or x + w > image.width or y + h > image.height:
    sys.exit(f"Crop {x},{y} {w}x{h} lies outside the {image.width}x{image.height} screenshot")
image.crop((x, y, x + w, y + h)).save(sys.argv[2])
'@
    $output = & $python.Source -c $cropScript $Source $Target @($Rect | ForEach-Object { [string]$_ }) 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Cropping '$Source' failed: $(($output | Out-String).Trim())" }
}

function Widgets() { return @((Cma 'screen.inspect' '{"actionableOnly":true}').data.widgets) }

function Val($w) {
    if ([string]$w.id -match '(?i)token|secret|password|client_id|api_key|oauth') { return '<hidden>' }
    if ($w.PSObject.Properties['attributes'] -and $w.attributes.PSObject.Properties['value']) { return [string]$w.attributes.value }
    return ''
}

function Describe() {
    $d = (Cma 'screen.inspect' '{"actionableOnly":true}').data
    "screen: $($d.screen.className) pause=$($d.screen.pauseScreen) gui=$($d.viewport.guiWidth)x$($d.viewport.guiHeight)"
    ($d.widgets | ForEach-Object { "$($_.type):$($_.text)=$(Val $_)" }) -join ' | '
}

function ClickText([string]$Pattern, [int]$Index = 0) {
    $w = @(Widgets | Where-Object { $_.text -match $Pattern })
    if ($w.Count -le $Index) { throw "No widget matching '$Pattern' (found $($w.Count))" }
    $t = $w[$Index]
    $x = ([double]$t.x + [double]$t.width / 2) * $script:Scale; $y = ([double]$t.y + [double]$t.height / 2) * $script:Scale
    $r = Cma 'ui.click' (@{ x = $x; y = $y } | ConvertTo-Json -Compress)
    Start-Sleep -Milliseconds 250
    return "$($r.status) click '$($t.text)'"
}

function SetField([string]$Pattern, [string]$Text) {
    $all = @(Widgets)
    $w = @($all | Where-Object { $_.type -eq 'text_field' -and ($_.text -match $Pattern -or $_.id -match $Pattern) })
    if ($w.Count -gt 0) {
        $t = $w[0]
        $x = ([double]$t.x + [double]$t.width / 2) * $script:Scale; $y = ([double]$t.y + [double]$t.height / 2) * $script:Scale
        Cma 'ui.click' (@{ x = $x; y = $y } | ConvertTo-Json -Compress) | Out-Null
        $epoch = [int](Cma 'screen.inspect' '{"actionableOnly":true}').data.screenEpoch
        $r = Cma 'ui.replace_text' (@{ text = $Text; screenEpoch = $epoch } | ConvertTo-Json -Compress)
        return "$($r.status) set '$($t.text)'"
    }
    # Mod text inputs that are not EditBox subclasses show up as generic widgets: focus by click, select all, then type.
    $custom = @($all | Where-Object { $_.type -ne 'button' -and ($_.text -match $Pattern -or $_.id -match $Pattern -or $_.className -match $Pattern) })
    if ($custom.Count -eq 0) { throw "No text field or custom input widget matching '$Pattern'" }
    $t = $custom[0]
    $x = ([double]$t.x + [math]::Min(20.0, [double]$t.width / 2)) * $script:Scale; $y = ([double]$t.y + [double]$t.height / 2) * $script:Scale
    if ((Cma 'ui.click' (@{ x = $x; y = $y } | ConvertTo-Json -Compress)).status -ne 'SUCCEEDED') { throw "Could not focus '$($t.text)'" }
    if ((Cma 'ui.key' '{"keyCode":65,"modifiers":2}').status -ne 'SUCCEEDED') { throw "Could not select the text of '$($t.text)'" }
    $r = Cma 'ui.type' (@{ text = $Text } | ConvertTo-Json -Compress)
    return "$($r.status) typed into custom widget '$($t.text)' ($($t.className))"
}

function Open-ModConfig([string]$ModId) {
    Cma 'screen.open_pause_menu' | Out-Null
    $r = Cma 'screen.open_mod_config' (@{ modId = $ModId } | ConvertTo-Json -Compress)
    return "$($r.status) $($r.message)"
}

function Close-AllScreens([int]$Max = 4) {
    for ($i = 0; $i -lt $Max; $i++) {
        $s = (Cma 'screen.inspect' '{"actionableOnly":true}').data.screen.className
        if (-not $s -or $s -eq 'none') { break }
        Cma 'screen.close' | Out-Null; Start-Sleep -Milliseconds 300
    }
}
