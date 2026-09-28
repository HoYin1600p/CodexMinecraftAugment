[CmdletBinding()]
param([string]$Executable='')
$ErrorActionPreference='Stop'
if (-not [OperatingSystem]::IsWindows()) { throw 'The Minecraft Control MCP test is Windows-only; it depends on Win32 window, process or companion APIs.' }
. (Join-Path $PSScriptRoot '..\agent\AgentLog.Common.ps1')
$root=Get-CmaRepositoryRoot;$shadow=Get-CmaShadowWorkspace
if(-not $Executable){$Executable=Join-Path $root 'companion\build\win-x64\MinecraftControl.exe'}
$start=[Diagnostics.ProcessStartInfo]::new($Executable)
$start.UseShellExecute=$false;$start.CreateNoWindow=$true;$start.WindowStyle=[Diagnostics.ProcessWindowStyle]::Hidden
$start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
foreach($argument in @('mcp','--shadow',$shadow)){$start.ArgumentList.Add($argument)}
$process=[Diagnostics.Process]::Start($start);$stderr=$process.StandardError.ReadToEndAsync()
function Send-Mcp($Value){$process.StandardInput.WriteLine(($Value|ConvertTo-Json -Depth 30 -Compress));$process.StandardInput.Flush()}
function Read-Mcp([int]$Id){
    for($i=0;$i -lt 20;$i++){
        $read=$process.StandardOutput.ReadLineAsync()
        if(-not $read.Wait(15000)){throw 'MCP response timed out.'}
        if(-not $read.Result){throw 'MCP server exited without a response.'}
        $value=$read.Result|ConvertFrom-Json
        if($value.PSObject.Properties['id'] -and $value.id -eq $Id){if($value.PSObject.Properties['error']){throw ($value.error|ConvertTo-Json)};return $value.result}
    }
    throw 'MCP did not return the expected response ID.'
}
try {
    Send-Mcp @{jsonrpc='2.0';id=1;method='initialize';params=@{protocolVersion='2025-11-25';capabilities=@{};clientInfo=@{name='cma-contract-test';version='1.0'}}}
    $initialized=Read-Mcp 1
    if(-not $initialized.instructions -or -not $initialized.instructions.Contains('Fallback only after normal CMA')){throw 'MCP initialization omitted fallback-only routing instructions.'}
    Send-Mcp @{jsonrpc='2.0';method='notifications/initialized'}
    Send-Mcp @{jsonrpc='2.0';id=2;method='tools/list';params=@{}}
    $list=Read-Mcp 2
    $names=@($list.tools|ForEach-Object {$_.name})
    foreach($tool in $list.tools | Where-Object {$_.name -in @('minecraft_instances','minecraft_attach','minecraft_act','minecraft_run')}){
        if(-not $tool.description.StartsWith('Fallback only after normal CMA')){throw 'MCP entry tool omitted normal-CMA-first routing.'}
    }
    foreach($expected in @('minecraft_instances','minecraft_attach','minecraft_observe','minecraft_act','minecraft_run','minecraft_wait','minecraft_stop','minecraft_report_gap','minecraft_detach')){if($names -notcontains $expected){throw "Missing MCP tool: $expected"}}
    Send-Mcp @{jsonrpc='2.0';id=3;method='tools/call';params=@{name='minecraft_instances';arguments=@{}}}
    $read=Read-Mcp 3
    if($read.isError){throw 'MCP discovery call failed.'}
    [ordered]@{passed=$true;protocol=$initialized.protocolVersion;tools=$names;fallbackInstructionsVerified=$true;discoveryReturned=$true;mutationsPerformed=$false}|ConvertTo-Json -Depth 12
} finally {
    $process.StandardInput.Close();$null=$process.WaitForExit(10000);$process.Dispose()
}
