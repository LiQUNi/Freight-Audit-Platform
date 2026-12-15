param([string]$Evidence='reports/r4/RESUME-20261215/sandbox')
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$taskRoot=(Get-Location).Path
$taskOutput=[IO.Path]::GetFullPath((Join-Path $taskRoot $Evidence))
if(-not $taskOutput.StartsWith((Join-Path $taskRoot 'reports')+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw '证据目录必须位于项目reports内'}
New-Item -ItemType Directory -Force $taskOutput | Out-Null
$taskJava=(Get-Command java.exe).Source
$taskHelper=(Resolve-Path 'tools/document-sandbox.exe').Path
$taskSource=(Resolve-Path 'scripts/SandboxProbe.java').Path
$taskReport=@{synthetic=$true;helperSha256=(Get-FileHash $taskHelper).Hash;sourceSha256=(Get-FileHash 'scripts/DocumentSandbox.cs').Hash}
function Start-Probe([string]$taskDirectory,[string[]]$taskArguments){
    New-Item -ItemType Directory -Force $taskDirectory | Out-Null
    $taskAllArguments=@($taskDirectory,$taskJava)+$taskArguments
    # Fixed probe arguments only; quote each literal path for Windows CreateProcess.
    $taskQuoted=@($taskAllArguments|ForEach-Object {'"'+$_+'"'})
    return Start-Process -FilePath $taskHelper -ArgumentList $taskQuoted -WorkingDirectory $taskRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput "$taskDirectory/stdout.log" -RedirectStandardError "$taskDirectory/stderr.log"
}
$taskMemoryDirectory=Join-Path $taskOutput ('memory-'+[guid]::NewGuid().ToString('N'))
$taskMemory=Start-Probe $taskMemoryDirectory @('-Xms16m','-Xmx768m',$taskSource,'allocate')
if(-not $taskMemory.WaitForExit(45000)){throw '内存探针未在45秒内结束；保留进程与证据供检查'}
$taskMemory.Refresh()
$taskMemoryRecord=Import-Csv -Delimiter "`t" -LiteralPath "$taskMemoryDirectory/sandbox.tsv"
if($taskMemory.ExitCode -ne 20 -or [long]$taskMemoryRecord.peakJobMemory -lt 419430400 -or [long]$taskMemoryRecord.peakRssBytes -gt 536870912){throw '内存限制未通过，原始证据已保留'}
$taskMemoryErrors=@(Get-ChildItem -LiteralPath $taskMemoryDirectory -Filter 'hs_err_pid*.log')
$taskExpectedMemoryFailure=$taskMemoryRecord.reason -eq 'MEMORY_LIMIT'
foreach($taskErrorFile in $taskMemoryErrors){
    if(Select-String -LiteralPath $taskErrorFile.FullName -Pattern 'Native memory allocation .* failed|Out of Memory Error' -Quiet){$taskExpectedMemoryFailure=$true}
}
if(-not $taskExpectedMemoryFailure){throw '探针虽失败但没有预期内存耗尽证据，不能算作限制通过'}
$taskReport.memory=@{exitCode=$taskMemory.ExitCode;record=$taskMemoryRecord;directory=$taskMemoryDirectory}
$taskCancelDirectory=Join-Path $taskOutput ('cancel-'+[guid]::NewGuid().ToString('N'))
$taskCancel=Start-Probe $taskCancelDirectory @('-Xms16m','-Xmx192m',$taskSource,'spawn',$taskSource)
$taskDeadline=[DateTime]::UtcNow.AddSeconds(40)
while(-not(Test-Path "$taskCancelDirectory/child.pid")){
    $taskCancel.Refresh()
    if($taskCancel.HasExited -or [DateTime]::UtcNow -gt $taskDeadline){throw '子树探针启动失败，保留证据'}
    Start-Sleep -Milliseconds 100
}
$taskChildPid=[int](Get-Content "$taskCancelDirectory/child.pid")
$taskWorkerPid=[int](Get-Content "$taskCancelDirectory/worker.pid")
$taskCancel.Refresh()
if($taskCancel.HasExited -or [IO.Path]::GetFullPath($taskCancel.MainModule.FileName) -ne $taskHelper){throw '隔离助手身份变化，拒绝终止'}
Stop-Process -Id $taskCancel.Id
$taskDeadline=[DateTime]::UtcNow.AddSeconds(5)
do{
    $taskRemaining=@(Get-Process -Id $taskChildPid,$taskWorkerPid -ErrorAction SilentlyContinue)
    if($taskRemaining.Count -eq 0){break}
    Start-Sleep -Milliseconds 100
}while([DateTime]::UtcNow -lt $taskDeadline)
if($taskRemaining.Count -ne 0){throw '取消后子树仍存活，未执行额外进程终止'}
$taskReport.cancel=@{helperPid=$taskCancel.Id;workerPid=$taskWorkerPid;childPid=$taskChildPid;remaining=0;directory=$taskCancelDirectory}
$taskReport.status='PASS'
$taskReport|ConvertTo-Json -Depth 5|Set-Content -Encoding utf8 (Join-Path $taskOutput 'result.json')
Write-Output (Join-Path $taskOutput 'result.json')

