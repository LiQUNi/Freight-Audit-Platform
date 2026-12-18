param([int]$Port=8097,[int]$DatabasePort=55441,[int]$RabbitPort=56796,[switch]$Reuse,
    [int]$Workers=2,[ValidateSet('db','rabbit')][string]$ReconciliationMode='rabbit',
    [int]$LeaseSeconds=600,[long]$ConsumerTimeoutMs=3600000,
    [string]$Failpoint='',[long]$HoldMs=0,[switch]$SkipBootstrap)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if($Port -in 8086,8087 -or $DatabasePort -in 55435,55436,55437){throw '保留用户和历史验证端口'}
if($Port -eq 8096){throw '8096 为单实例预览端口，多角色集群请使用 8097'}
if(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue){throw '应用端口已占用，未修改已有实例'}
if(-not(Test-Path -LiteralPath target/freight-audit-platform-1.0.0.jar)){throw '请先运行 Maven verify/package'}
New-Item -ItemType Directory -Path work/s02-d -Force | Out-Null
# ---- isolated PostgreSQL identity ----
$taskExisting=docker ps -aq --filter name=^audit-r4-preview-pg$
if($taskExisting){
    $taskInfo=docker inspect audit-r4-preview-pg|ConvertFrom-Json
    $taskBindings=@($taskInfo.HostConfig.PortBindings.'5432/tcp')
    $taskDataMounts=@($taskInfo.Mounts|Where-Object {$_.Destination -eq '/var/lib/postgresql/data' -and $_.Type -eq 'volume' -and $_.Name})
    if($taskInfo.Config.Labels.'audit.scope' -ne 'r4-isolated' -or $taskBindings.Count -ne 1 -or
        $taskBindings[0].HostPort -ne "$DatabasePort" -or $taskBindings[0].HostIp -ne '127.0.0.1' -or $taskDataMounts.Count -ne 1){throw '数据库容器身份、端口或持久卷不符'}
    $taskSecret=($taskInfo.Config.Env|Where-Object {$_ -like 'POSTGRES_PASSWORD=*'}).Substring(18)
    docker start audit-r4-preview-pg | Out-Null
    if($LASTEXITCODE -ne 0){throw '隔离数据库无法启动'}
}else{
    if(-not $Reuse){throw '已有R4数据库保留；核对后使用-Reuse'}
    if(Get-NetTCPConnection -State Listen -LocalPort $DatabasePort -ErrorAction SilentlyContinue){throw '数据库端口已占用'}
    $taskPriorPostgres=$env:POSTGRES_PASSWORD
    $env:POSTGRES_PASSWORD=[guid]::NewGuid().ToString();$taskSecret=$env:POSTGRES_PASSWORD
    try{docker run -d --name audit-r4-preview-pg --label audit.scope=r4-isolated --shm-size=1g -p "127.0.0.1:${DatabasePort}:5432" -e POSTGRES_PASSWORD -e POSTGRES_USER=freight -e POSTGRES_DB=audit_r4_preview postgres:16-alpine | Out-Null}
    finally{$env:POSTGRES_PASSWORD=$taskPriorPostgres}
}
$taskReady=$false
for($taskAttempt=0;$taskAttempt -lt 30;$taskAttempt++){
    docker exec audit-r4-preview-pg pg_isready -U freight -d audit_r4_preview *> $null
    if($LASTEXITCODE -eq 0){$taskReady=$true;break}
    Start-Sleep -Seconds 1
}
if(-not $taskReady){throw '隔离数据库未就绪'}
$taskIdentity=docker exec audit-r4-preview-pg psql -U freight -d audit_r4_preview -Atc 'select current_database()'
if($LASTEXITCODE -ne 0 -or $taskIdentity -ne 'audit_r4_preview'){throw '数据库身份不符'}
# ---- isolated RabbitMQ identity ----
$taskBroker=docker inspect freight-audit-s02-mq-rabbitmq-1 | ConvertFrom-Json
if($LASTEXITCODE -ne 0 -or $taskBroker.Config.Labels.'audit.scope' -ne 's02-isolated' -or
    $taskBroker.HostConfig.PortBindings.'5672/tcp'[0].HostIp -ne '127.0.0.1' -or
    $taskBroker.HostConfig.PortBindings.'5672/tcp'[0].HostPort -ne "$RabbitPort"){throw '隔离消息服务身份或端口不符'}
if(-not $taskBroker.State.Running){
    docker start freight-audit-s02-mq-rabbitmq-1 | Out-Null
    if($LASTEXITCODE -ne 0){throw '隔离消息服务无法启动'}
}
$taskBrokerReady=$false
for($taskAttempt=0;$taskAttempt -lt 30;$taskAttempt++){
    docker exec freight-audit-s02-mq-rabbitmq-1 rabbitmq-diagnostics -q ping *> $null
    if($LASTEXITCODE -eq 0){$taskBrokerReady=$true;break}
    Start-Sleep -Seconds 1
}
if(-not $taskBrokerReady){throw '隔离消息服务未就绪'}
$taskCredentials=Get-Content work/tech-upgrade/S02-C/broker-credentials.json -Raw|ConvertFrom-Json
if(-not $taskCredentials.user -or $taskCredentials.user -eq 'guest' -or $taskCredentials.password.Length -lt 16){throw '缺少隔离消息服务专用凭据'}
# ---- runtime credential/bootstrap ----
if(-not(Test-Path work/r4/preview/runtime-password.txt)){[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/r4/preview/runtime-password.txt'),[guid]::NewGuid().ToString())}
$taskRuntimePassword=(Get-Content -Raw work/r4/preview/runtime-password.txt).Trim()
if(-not(Test-Path work/r4/preview/users.json)){
    New-Item -ItemType Directory -Path work/r4/preview -Force | Out-Null
    @{admin=[guid]::NewGuid().ToString();reviewer=[guid]::NewGuid().ToString();viewer=[guid]::NewGuid().ToString()}|ConvertTo-Json|Set-Content -Encoding utf8 work/r4/preview/users.json
}
$taskUsers=Get-Content -Raw work/r4/preview/users.json|ConvertFrom-Json
$taskJar=(Resolve-Path target/freight-audit-platform-1.0.0.jar).Path
$taskAppJar=Join-Path (Get-Location) 'work/s02-d/app.jar'
Copy-Item -LiteralPath $taskJar -Destination $taskAppJar -Force
$taskPriorJson=$env:SPRING_APPLICATION_JSON
if(-not $SkipBootstrap){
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
        & java.exe -Xmx2g -jar $taskAppJar *> work/s02-d/bootstrap.log
        if($LASTEXITCODE -ne 0){throw '迁移/运行角色初始化失败，请查看work/s02-d/bootstrap.log'}
    }finally{$env:SPRING_APPLICATION_JSON=$taskPriorJson}
}
function Start-RoleProcess([string]$Role,[string]$Log,[hashtable]$Extra){
    $taskConfig=@{
        'spring.datasource.url'="jdbc:postgresql://127.0.0.1:${DatabasePort}/audit_r4_preview?reWriteBatchedInserts=true"
        'spring.datasource.username'='audit_r4_preview_runtime'
        'spring.datasource.password'=$taskRuntimePassword
        'spring.flyway.enabled'=$false;'spring.batch.jdbc.initialize-schema'='never'
        'audit.model-key'='';'audit.admin-password'='';'audit.runtime-password'=''
        'audit.schedule.enabled'=$false;'audit.recover-on-startup'=$false
        'audit.reconciliation.mode'=$ReconciliationMode
        'audit.reconciliation.lease-seconds'=$LeaseSeconds
        'audit.reconciliation.consumer-timeout-ms'=$ConsumerTimeoutMs
        'audit.failpoint'=$Failpoint;'audit.failpoint-hold-ms'=$HoldMs
        'spring.rabbitmq.host'='127.0.0.1';'spring.rabbitmq.port'=$RabbitPort
        'spring.rabbitmq.username'=$taskCredentials.user;'spring.rabbitmq.password'=$taskCredentials.password
        'management.tracing.export.otlp.enabled'=$false
        'audit.role'=$Role
    }
    foreach($taskKey in $Extra.Keys){$taskConfig[$taskKey]=$Extra[$taskKey]}
    $taskPriorRole=$env:AUDIT_ROLE;$taskPriorJson=$env:SPRING_APPLICATION_JSON
    try{
        $env:AUDIT_ROLE=$Role
        $env:SPRING_APPLICATION_JSON=$taskConfig|ConvertTo-Json -Compress
        $taskArguments="-Xmx2g -jar `"$taskAppJar`""
        return Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $taskArguments `
            -WorkingDirectory (Get-Location).Path -WindowStyle Hidden -RedirectStandardOutput $Log `
            -RedirectStandardError ($Log -replace '\.log$','-error.log') -PassThru
    }finally{$env:AUDIT_ROLE=$taskPriorRole;$env:SPRING_APPLICATION_JSON=$taskPriorJson}
}
$taskWeb=Start-RoleProcess 'web' (Join-Path (Get-Location) 'work/s02-d/web.log') @{'server.port'=$Port;'server.address'='127.0.0.1'}
$taskWorkerList=@();$taskWorkerEntries=@()
for($taskIndex=1;$taskIndex -le $Workers;$taskIndex++){
    $taskLogPath=Join-Path (Get-Location) "work/s02-d/worker$taskIndex.log"
    $taskProc=Start-RoleProcess 'worker' $taskLogPath @{'spring.main.web-application-type'='none'}
    $taskWorkerList+=$taskProc
    $taskWorkerEntries+=@{pid=$taskProc.Id;log=$taskLogPath}
}
$taskState=[ordered]@{
    mode=$ReconciliationMode;port=$Port;databasePort=$DatabasePort;rabbitPort=$RabbitPort
    container='audit-r4-preview-pg';database='audit_r4_preview';runtimeRole='audit_r4_preview_runtime'
    jar=$taskAppJar;sha256=(Get-FileHash $taskJar).Hash
    web=@{pid=$taskWeb.Id;log=(Join-Path (Get-Location) 'work/s02-d/web.log')}
    workers=$taskWorkerEntries
    leaseSeconds=$LeaseSeconds;consumerTimeoutMs=$ConsumerTimeoutMs;started=(Get-Date -Format o)
}
$taskState|ConvertTo-Json -Depth 5|Set-Content -Encoding utf8 work/s02-d/cluster-state.json
for($taskAttempt=0;$taskAttempt -lt 60;$taskAttempt++){
    if($taskWeb.HasExited){throw 'web 进程退出，请查 work/s02-d/web.log'}
    try{
        $taskHealth=Invoke-RestMethod "http://127.0.0.1:$Port/health" -TimeoutSec 2
        if($taskHealth.status -eq 'healthy' -and $taskHealth.database -eq 'up'){
            if((Get-NetTCPConnection -State Listen -LocalPort $Port).OwningProcess -ne $taskWeb.Id){throw '监听进程不符'}
            break
        }
    }catch{}
    Start-Sleep -Seconds 1
    if($taskAttempt -eq 59){throw 'web 未就绪'}
}
for($taskIdx=0;$taskIdx -lt $taskWorkerList.Count;$taskIdx++){
    $taskWorker=$taskWorkerList[$taskIdx];$taskStarted=$false
    $taskWorkerLog="work/s02-d/worker$($taskIdx+1).log"
    for($taskAttempt=0;$taskAttempt -lt 45;$taskAttempt++){
        if($taskWorker.HasExited){throw 'worker 进程退出，请查 work/s02-d/worker*.log'}
        $taskLog=Get-Content -Raw $taskWorkerLog -ErrorAction SilentlyContinue
        if($taskLog -match 'Started FreightAuditApplication'){$taskStarted=$true;break}
        Start-Sleep -Seconds 1
    }
    if(-not $taskStarted){throw 'worker 未完成启动'}
    if(@(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue|Where-Object {$_.OwningProcess -eq $taskWorker.Id}).Count -ne 0){throw 'worker 不得监听 HTTP 端口'}
}
Write-Output "S02-D 隔离集群：web http://127.0.0.1:$Port ; workers=$Workers mode=$ReconciliationMode"
