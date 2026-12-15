$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot
if(Test-Path work/app.pid) {
    $taskProcessId=[int](Get-Content work/app.pid -Raw).Trim()
    $taskProcess=Get-CimInstance Win32_Process -Filter "ProcessId=$taskProcessId"
    if($taskProcess -and $taskProcess.Name -eq 'java.exe' -and $taskProcess.CommandLine -like '*java-freight-audit-1.0.0.jar*') {
        Stop-Process -Id $taskProcessId
        Write-Output 'Stopped this project JVM. PostgreSQL remains running.'
    } elseif($taskProcess) {throw 'PID now belongs to another process; left it running.'}
}
