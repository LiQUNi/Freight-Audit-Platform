param([switch]$KeepState)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$taskFile='work/s02-d/cluster-state.json'
if(-not(Test-Path $taskFile)){Write-Output '无 S02-D 集群状态';exit 0}
$taskState=Get-Content -Raw $taskFile|ConvertFrom-Json
$taskPids=@($taskState.web.pid)+@($taskState.workers|ForEach-Object {$_.pid})
foreach($taskPid in $taskPids){
    if(-not $taskPid){continue}
    $taskProcess=Get-CimInstance Win32_Process -Filter "ProcessId=$taskPid" -ErrorAction SilentlyContinue
    if(-not $taskProcess){continue}
    if($taskProcess.CommandLine -notlike '*work/s02-d/app.jar*' -and $taskProcess.CommandLine -notlike '*work\s02-d\app.jar*'){
        throw "进程 $taskPid 不属于 S02-D 集群，拒绝结束"
    }
    Stop-Process -Id $taskPid -Force -ErrorAction SilentlyContinue
}
Start-Sleep -Milliseconds 500
if(-not $KeepState){Remove-Item -LiteralPath $taskFile -Force -ErrorAction SilentlyContinue}
Write-Output 'S02-D 集群进程已停止'
