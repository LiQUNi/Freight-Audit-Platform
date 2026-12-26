param([int]$Port=8096,[int]$DatabasePort=55441,[switch]$Reuse,[string]$FlightRecording='',
    [ValidateSet('db','rabbit')][string]$ReconciliationMode='db',[int]$RabbitPort=56796)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if($Port -in 8086,8087 -or $DatabasePort -in 55435,55436,55437){throw '保留用户和历史验证端口'}
if($ReconciliationMode -eq 'rabbit'){
    $taskBroker=docker inspect freight-audit-s02-mq-rabbitmq-1 | ConvertFrom-Json
    if($LASTEXITCODE -ne 0 -or $taskBroker.Config.Labels.'audit.scope' -ne 's02-isolated' -or
        -not $taskBroker.State.Running -or $taskBroker.NetworkSettings.Ports.'5672/tcp'[0].HostIp -ne '127.0.0.1' -or
        $taskBroker.NetworkSettings.Ports.'5672/tcp'[0].HostPort -ne "$RabbitPort"){throw '隔离消息服务身份或端口不符'}
    if(-not $env:RABBITMQ_USER -or $env:RABBITMQ_USER -eq 'guest' -or $env:RABBITMQ_PASSWORD.Length -lt 16){throw '缺少隔离消息服务专用凭据'}
}
if(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue){throw '应用端口已占用，未修改已有实例'}
$taskExisting=docker ps -aq --filter name=^audit-r4-preview-pg$
if($taskExisting -and -not $Reuse){throw '已有R4数据库保留；核对后使用-Reuse'}
if(-not(Test-Path -LiteralPath legacy-host/target/legacy-host-1.0.0.jar)){throw '请先运行 Maven verify'}
New-Item -ItemType Directory -Path work/r4/preview -Force | Out-Null
if($taskExisting){
    $taskInfo=docker inspect audit-r4-preview-pg|ConvertFrom-Json
    if($LASTEXITCODE -ne 0){throw '无法读取已有数据库容器，保留原资源'}
    # Stopped containers may have no NetworkSettings.Ports. Validate the saved
    # binding and persistent mount before starting, then verify the live binding.
    $taskBindings=@($taskInfo.HostConfig.PortBindings.'5432/tcp')
    $taskDataMounts=@($taskInfo.Mounts|Where-Object {$_.Destination -eq '/var/lib/postgresql/data' -and $_.Type -eq 'volume' -and $_.Name})
    if($taskInfo.Config.Labels.'audit.scope' -ne 'r4-isolated' -or $taskBindings.Count -ne 1 -or $taskBindings[0].HostPort -ne "$DatabasePort" -or $taskBindings[0].HostIp -ne '127.0.0.1' -or $taskDataMounts.Count -ne 1){throw '数据库容器身份、端口或持久卷不符'}
    $taskSecret=($taskInfo.Config.Env|Where-Object {$_ -like 'POSTGRES_PASSWORD=*'}).Substring(18)
    docker start audit-r4-preview-pg | Out-Null
    if($LASTEXITCODE -ne 0){throw '隔离数据库无法启动'}
    $taskLiveInfo=docker inspect audit-r4-preview-pg|ConvertFrom-Json
    $taskLiveBindings=@($taskLiveInfo.NetworkSettings.Ports.'5432/tcp')
    if($LASTEXITCODE -ne 0 -or -not $taskLiveInfo.State.Running -or $taskLiveBindings.Count -ne 1 -or $taskLiveBindings[0].HostPort -ne "$DatabasePort" -or $taskLiveBindings[0].HostIp -ne '127.0.0.1'){throw '启动后的数据库端口身份不符，未启动应用'}
}else{
    if(Get-NetTCPConnection -State Listen -LocalPort $DatabasePort -ErrorAction SilentlyContinue){throw '数据库端口已占用'}
    $taskPriorPostgres=$env:POSTGRES_PASSWORD
    $env:POSTGRES_PASSWORD=[guid]::NewGuid().ToString()
    $taskSecret=$env:POSTGRES_PASSWORD
    try{
    docker run -d --name audit-r4-preview-pg --label audit.scope=r4-isolated --shm-size=1g -p "127.0.0.1:${DatabasePort}:5432" -e POSTGRES_PASSWORD -e POSTGRES_USER=freight -e POSTGRES_DB=audit_r4_preview postgres:16-alpine | Out-Null
    if($LASTEXITCODE -ne 0){throw '无法创建隔离数据库'}
    }finally{$env:POSTGRES_PASSWORD=$taskPriorPostgres}
}
$taskReady=$false
for($taskAttempt=0;$taskAttempt -lt 30;$taskAttempt++){
    docker exec audit-r4-preview-pg pg_isready -U freight -d audit_r4_preview *> $null
    if($LASTEXITCODE -eq 0){$taskReady=$true;break}
    Start-Sleep -Seconds 1
}
if(-not $taskReady){throw '隔离数据库未就绪，保留以便诊断'}
$taskIdentity=docker exec audit-r4-preview-pg psql -U freight -d audit_r4_preview -Atc 'select current_database()'
if($LASTEXITCODE -ne 0 -or $taskIdentity -ne 'audit_r4_preview'){throw '数据库身份不符'}
$taskPriorJson=$env:SPRING_APPLICATION_JSON
if(-not(Test-Path work/r4/preview/runtime-password.txt)){[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/r4/preview/runtime-password.txt'),[guid]::NewGuid().ToString())}
$taskRuntimePassword=Get-Content -Raw work/r4/preview/runtime-password.txt
if(-not(Test-Path work/r4/preview/users.json)){
    @{admin=[guid]::NewGuid().ToString();reviewer=[guid]::NewGuid().ToString();viewer=[guid]::NewGuid().ToString()}|ConvertTo-Json|Set-Content -Encoding utf8 work/r4/preview/users.json
}
$taskUsers=Get-Content -Raw work/r4/preview/users.json|ConvertFrom-Json
Copy-Item -LiteralPath legacy-host/target/legacy-host-1.0.0.jar -Destination work/r4/preview/bootstrap.jar
try{
    $env:SPRING_APPLICATION_JSON=@{
        'spring.datasource.url'="jdbc:postgresql://127.0.0.1:${DatabasePort}/audit_r4_preview?reWriteBatchedInserts=true"
        'spring.datasource.username'='freight';'spring.datasource.password'=$taskSecret
        'spring.flyway.enabled'=$true;'spring.batch.jdbc.initialize-schema'='always'
        'audit.bootstrap-only'=$true;'audit.runtime-role'='audit_r4_preview_runtime';'audit.runtime-password'=$taskRuntimePassword
        'audit.reconciliation.mode'='db'
        'audit.admin-password'=$taskUsers.admin;'audit.reviewer-password'=$taskUsers.reviewer;'audit.viewer-password'=$taskUsers.viewer
        'audit.model-key'='';'audit.schedule.enabled'=$false;'audit.recover-on-startup'=$false
        'server.port'=0;'management.tracing.export.otlp.enabled'=$false
    }|ConvertTo-Json -Compress
    & java.exe -Xmx2g -jar work/r4/preview/bootstrap.jar *> work/r4/preview/bootstrap.log
    if($LASTEXITCODE -ne 0){throw '迁移/运行角色初始化失败，请查看work/r4/preview/bootstrap.log'}
}finally{$env:SPRING_APPLICATION_JSON=$taskPriorJson}
Copy-Item -LiteralPath legacy-host/target/legacy-host-1.0.0.jar -Destination work/r4/preview/runtime.jar
try{
    $env:SPRING_APPLICATION_JSON=@{
        'spring.datasource.url'="jdbc:postgresql://127.0.0.1:${DatabasePort}/audit_r4_preview?reWriteBatchedInserts=true"
        'spring.datasource.username'='audit_r4_preview_runtime'
        'spring.datasource.password'=$taskRuntimePassword
        'spring.flyway.enabled'=$false
        'spring.batch.jdbc.initialize-schema'='never'
        'server.port'=$Port
        'server.address'='127.0.0.1'
        'audit.model-key'=''
        'audit.admin-password'=''
        'audit.runtime-password'=''
        'audit.schedule.enabled'=$false
        'audit.reconciliation.mode'=$ReconciliationMode
        'spring.rabbitmq.host'='127.0.0.1';'spring.rabbitmq.port'=$RabbitPort
        'spring.rabbitmq.username'=$env:RABBITMQ_USER;'spring.rabbitmq.password'=$env:RABBITMQ_PASSWORD
        'management.tracing.export.otlp.enabled'=$false
    }|ConvertTo-Json -Compress
    $taskJavaArgs=@('-Xmx2g')
    if($FlightRecording){$taskJavaArgs+="-XX:StartFlightRecording=filename=$FlightRecording,settings=profile,dumponexit=true"}
    $taskJavaArgs+='-jar','work/r4/preview/runtime.jar'
    $taskProcess=Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $taskJavaArgs -WorkingDirectory (Get-Location).Path -WindowStyle Hidden -RedirectStandardOutput work/r4/preview/app.log -RedirectStandardError work/r4/preview/error.log -PassThru
}finally{$env:SPRING_APPLICATION_JSON=$taskPriorJson}
$taskState=@{pid=$taskProcess.Id;port=$Port;databasePort=$DatabasePort;container='audit-r4-preview-pg';database='audit_r4_preview';runtimeRole='audit_r4_preview_runtime';model=$false;jar=(Resolve-Path work/r4/preview/runtime.jar).Path;sha256=(Get-FileHash legacy-host/target/legacy-host-1.0.0.jar).Hash;started=(Get-Date -Format o)}
$taskState.reconciliationMode=$ReconciliationMode
$taskState.rabbitPort=$RabbitPort
$taskState|ConvertTo-Json|Set-Content -Encoding utf8 work/r4/preview/state.json
for($taskAttempt=0;$taskAttempt -lt 60;$taskAttempt++){
    if($taskProcess.HasExited){throw '预览进程退出，请查work/r4/preview日志'}
    try{
        $taskHealth=Invoke-RestMethod "http://127.0.0.1:$Port/health" -TimeoutSec 2
        if($taskHealth.status -eq 'healthy' -and -not $taskHealth.model_available){
            if((Get-NetTCPConnection -State Listen -LocalPort $Port).OwningProcess -ne $taskProcess.Id){throw '监听进程不符'}
            Write-Output "R4隔离预览：http://127.0.0.1:$Port/login"
            exit 0
        }
    }catch{}
    Start-Sleep -Seconds 1
}
throw '预览未就绪，未触及用户实例'
