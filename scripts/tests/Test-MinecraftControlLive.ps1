[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$InstanceKey,
    [Parameter(Mandatory=$true)][switch]$AllowDisposableWorldMutations,
    [switch]$RequireBackground,
    [string]$Executable=''
)
$ErrorActionPreference='Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'The Minecraft Control live test is Windows-only; it depends on Win32 window, process or companion APIs.' }
if(-not $AllowDisposableWorldMutations){throw 'Live movement/UI checks require disposable-world authorization.'}
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
$repo=Get-CmaRepositoryRoot; $shadow=Get-CmaShadowWorkspace
if(-not $Executable){$Executable=Join-Path $repo 'companion\build\win-x64\MinecraftControl.exe'}
$start=[Diagnostics.ProcessStartInfo]::new($Executable)
$start.UseShellExecute=$false;$start.CreateNoWindow=$true;$start.WindowStyle=[Diagnostics.ProcessWindowStyle]::Hidden
$start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
foreach($argument in @('rpc','--shadow',$shadow)){$start.ArgumentList.Add($argument)}
$process=[Diagnostics.Process]::Start($start);$errors=$process.StandardError.ReadToEndAsync()
$session='';$reports=@();$results=@();$epoch=0
function Invoke-Rpc([string]$Operation,[hashtable]$Arguments) {
    $line=@{operation=$Operation;arguments=$Arguments}|ConvertTo-Json -Depth 35 -Compress
    $process.StandardInput.WriteLine($line);$process.StandardInput.Flush()
    $read=$process.StandardOutput.ReadLineAsync()
    if(-not $read.Wait(45000)){throw 'Companion RPC did not answer within 45 seconds.'}
    if(-not $read.Result){throw ('Companion exited: '+$errors.Result)}
    $response=$read.Result|ConvertFrom-Json
    if($response.PSObject.Properties['error']){throw $response.error}
    return $response.result
}
function Invoke-Action([string]$Action,[hashtable]$Arguments=@{}) {
    $id=[Guid]::NewGuid().ToString()
    $request=@{sessionId=$session;action=$Action;arguments=$Arguments;requestId=$id;deadlineSeconds=30}
    if($Action.StartsWith('ui.')){$request.screenEpoch=$script:epoch}
    $accepted=Invoke-Rpc act $request
    if(-not $accepted.PSObject.Properties['jobId']){throw ($accepted|ConvertTo-Json -Depth 20 -Compress)}
    $done=Invoke-Rpc wait @{sessionId=$session;jobId=$id;timeoutSeconds=30}
    if($done.status -ne 'SUCCEEDED'){throw ($done|ConvertTo-Json -Depth 25 -Compress)}
    if($done.result.PSObject.Properties['control']){$script:epoch=[long]$done.result.control.observation.screenEpoch}
    return $done
}
try {
    $attached=Invoke-Rpc attach @{instanceKey=$InstanceKey;purpose='Authorized disposable-world background acceptance';mode='background-functional';authoritySeconds=300}
    if(-not $attached.PSObject.Properties['sessionId']){throw ($attached|ConvertTo-Json -Depth 20 -Compress)}
    $session=$attached.sessionId;$epoch=[long]$attached.control.observation.screenEpoch
    $before=Invoke-Action 'state.full'
    if($RequireBackground -and $before.result.control.observation.windowFocused){throw 'Minecraft is foreground; background acceptance requires another app in front.'}
    $results+=@{check='state_before';data=$before}
    $results+=@{check='close_screen';data=(Invoke-Action 'screen.close')}
    $results+=@{check='look';data=(Invoke-Action 'look' @{yaw=45;pitch=10})}
    $results+=@{check='bounded_forward';data=(Invoke-Action 'input.pulse' @{keys=@('key.forward');ticks=8})}
    $after=Invoke-Action 'state.full'
    $results+=@{check='state_after';data=$after}
    $p0=$before.result.result.data.player;$p1=$after.result.result.data.player
    $distance=[Math]::Sqrt([Math]::Pow($p1.x-$p0.x,2)+[Math]::Pow($p1.y-$p0.y,2)+[Math]::Pow($p1.z-$p0.z,2))
    if($distance -lt 0.1 -or [Math]::Abs($p1.yaw-45) -gt 0.1 -or [Math]::Abs($p1.pitch-10) -gt 0.1){throw 'Movement/view postconditions were not verified.'}
    if(@($after.result.result.data.controlledKeys).Count -ne 0){throw 'Owned input remained held after the bounded pulse.'}
    $planId=[Guid]::NewGuid().ToString()
    $plan=@{schemaVersion=1;name='background-native-plan-acceptance';steps=@(
        @{id='turn';action='look';arguments=@{yaw=46;pitch=11};verify=@{type='action.success'}},
        @{id='restore';action='look';arguments=@{yaw=45;pitch=10};verify=@{type='action.success'}}
    );cleanup=@(@{id='release';action='key.release_all'})}
    $planAccepted=Invoke-Rpc run @{sessionId=$session;requestId=$planId;plan=$plan;deadlineSeconds=30}
    if(-not $planAccepted.PSObject.Properties['jobId']){throw ($planAccepted|ConvertTo-Json -Depth 12 -Compress)}
    $planResult=Invoke-Rpc wait @{sessionId=$session;jobId=$planId;timeoutSeconds=30}
    $results+=@{check='native_plan_and_cleanup';data=$planResult}
    if($planResult.status -ne 'SUCCEEDED'){throw 'Native plan or its cleanup failed.'}
    $results+=@{check='open_chat_field';data=(Invoke-Action 'key.tap' @{key='key.chat';ticks=1})}
    $chatState=Invoke-Action 'state.full'
    $results+=@{check='replace_focused_text';data=(Invoke-Action 'ui.replace_text' @{text='CMA background text acceptance - not sent';screenEpoch=$epoch})}
    $results+=@{check='close_unsent_chat';data=(Invoke-Action 'ui.key' @{keyCode=256;scanCode=0;modifiers=0})}
    $results+=@{check='pause_menu';data=(Invoke-Action 'screen.open_pause_menu')}
    $results+=@{check='gui_observation';data=(Invoke-Action 'observe.capture' @{reason='minecraft-control-acceptance'})}
    $screen=Invoke-Rpc observe @{sessionId=$session;screenSnapshot=$true}
    $results+=@{check='semantic_widgets';data=$screen}
    if(@($screen.observation.widgets).Count -eq 0){throw 'Expected pause-menu semantic widgets were unavailable.'}
    $nativeImage=Invoke-Rpc observe @{sessionId=$session;imageCategory='observations';imageFilename='latest.jpg'}
    if($nativeImage.PSObject.Properties['report']){throw ('Native image route failed: '+($nativeImage|ConvertTo-Json -Depth 12 -Compress))}
    if($nativeImage.PSObject.Properties['imageBase64']){$nativeImage.PSObject.Properties.Remove('imageBase64')}
    $results+=@{check='native_jpeg_transfer';data=$nativeImage}
    if($nativeImage.imageMimeType -ne 'image/jpeg'){throw 'Native observation transfer did not return JPEG.'}
    $results+=@{check='guarded_hover';data=(Invoke-Action 'ui.gesture' @{kind='hover';points=@(@{x=100;y=100});ticks=3;screenEpoch=$epoch;modifiers=1})}
    $capture=Invoke-Rpc observe @{sessionId=$session;windowCapture=$true}
    if($capture.PSObject.Properties['imageBase64']){$capture.PSObject.Properties.Remove('imageBase64')}
    $results+=@{check='selected_window_capture';data=$capture}
    if($RequireBackground -and $capture.control.observation.windowFocused){throw 'Minecraft became foreground during background acceptance.'}
    if($capture.PSObject.Properties['report']){$reports+=$capture.report.id}
    $results+=@{check='close_pause';data=(Invoke-Action 'screen.close')}
    $stopped=Invoke-Rpc stop @{sessionId=$session}
    $results+=@{check='cleanup';data=$stopped}
    if(-not $stopped.cleanupComplete){throw 'Mod input cleanup not verified.'}
    $review=if(@($stopped.reports).Count -gt 0){'reported'}else{'no_gaps'}
    $results+=@{check='detach';data=(Invoke-Rpc detach @{sessionId=$session;gapReview=$review})}
    $path=Join-Path $shadow ('reports\minecraft-control-live-'+$session+'.json')
    Write-CmaUtf8Text -Path $path -Text (@{session=$session;results=$results}|ConvertTo-Json -Depth 55)
    [ordered]@{completed=$true;session=$session;report=$path;gapIds=$stopped.reports;checks=$results.Count;windowCaptureSource=$capture.captureSource;foregroundAtStart=$before.result.control.observation.windowFocused} | ConvertTo-Json -Depth 12
} catch {
    $failure=$_.Exception.Message
    if($session){
        try {$gap=Invoke-Rpc report_gap @{sessionId=$session;expected='Complete disposable-world background acceptance';actual=$failure;attemptedRoute='live contract test'};$reports+=$gap.id}catch {}
        try {$cleanup=Invoke-Rpc stop @{sessionId=$session}}catch {}
    }
    $path=Join-Path $shadow ('reports\minecraft-control-live-failed-'+[Guid]::NewGuid()+'.json')
    Write-CmaUtf8Text -Path $path -Text (@{session=$session;results=$results;failure=$failure;gapIds=$reports}|ConvertTo-Json -Depth 55)
    [ordered]@{completed=$false;session=$session;report=$path;gapIds=$reports;failure=$failure}|ConvertTo-Json -Depth 15
    throw 'Minecraft Control live acceptance needs attention; inspect the retained report.'
} finally {
    $process.StandardInput.Close()
    if(-not $process.WaitForExit(10000)){Write-Warning 'Adapter has not exited; no process was force-killed. Mod lease expiry remains independent.'}
    $process.Dispose()
}
