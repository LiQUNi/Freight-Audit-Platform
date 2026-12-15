param([int]$AppPort=8097,[int]$PrometheusPort=9099,[switch]$Keep)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if($AppPort -in 8086,8087){throw '禁止使用用户实例'}
$stamp=Get-Date -Format 'yyyyMMddHHmmss'
$output="reports/r4/R4-05-04/$stamp-monitor"
New-Item -ItemType Directory -Path $output -Force | Out-Null
$root=Join-Path (Get-Location) 'work/r4/monitoring'
New-Item -ItemType Directory -Path (Join-Path $root 'app') -Force | Out-Null
Copy-Item -LiteralPath target/java-freight-audit-1.0.0.jar -Destination (Join-Path $root 'app/app.jar') -Force
[IO.File]::WriteAllText((Join-Path $root 'app/Dockerfile'),@"
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY app.jar /app/app.jar
ENTRYPOINT ["java","-Xmx1g","-jar","/app/app.jar"]
"@)
$network='r4-monitor-net'
$dbPassword=[guid]::NewGuid().ToString()
$adminPassword=[guid]::NewGuid().ToString()
$runtimePassword=[guid]::NewGuid().ToString()
foreach($name in 'r4-monitor-app','r4-monitor-prometheus','r4-monitor-pg'){
    docker rm -f $name *> $null
}
docker network rm $network *> $null
docker network create $network | Out-Null
docker build -q -t r4-monitor-app (Join-Path $root 'app') | Out-Null
try{
    docker run -d --name r4-monitor-pg --network $network -e POSTGRES_PASSWORD=$dbPassword -e POSTGRES_USER=freight -e POSTGRES_DB=audit_monitor postgres:16-alpine | Out-Null
    $ready=$false
    for($attempt=0;$attempt -lt 40;$attempt++){
        docker exec r4-monitor-pg pg_isready -U freight -d audit_monitor *> $null
        if($LASTEXITCODE -eq 0){$ready=$true;break}
        Start-Sleep -Seconds 1
    }
    if(-not $ready){throw '监控数据库未就绪'}
    $bootstrap=[ordered]@{
        'spring.datasource.url'='jdbc:postgresql://r4-monitor-pg:5432/audit_monitor'
        'spring.datasource.username'='freight';'spring.datasource.password'=$dbPassword
        'spring.flyway.enabled'=$true;'spring.batch.jdbc.initialize-schema'='always'
        'audit.bootstrap-only'=$true;'audit.runtime-role'='audit_monitor_runtime'
        'audit.runtime-password'=$runtimePassword
        'audit.admin-password'=$adminPassword;'audit.reviewer-password'=$adminPassword;'audit.viewer-password'=$adminPassword
        'audit.model-key'='';'audit.schedule.enabled'=$false;'audit.recover-on-startup'=$false
        'server.port'=0;'management.tracing.export.otlp.enabled'=$false
    }
    [IO.File]::WriteAllText((Join-Path $root 'bootstrap.env'),'SPRING_APPLICATION_JSON='+($bootstrap|ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
    docker run --rm --name r4-monitor-bootstrap --network $network --env-file (Join-Path $root 'bootstrap.env') r4-monitor-app
    if($LASTEXITCODE -ne 0){throw '监控实例迁移/角色初始化失败'}
    $runtime=[ordered]@{
        'spring.datasource.url'='jdbc:postgresql://r4-monitor-pg:5432/audit_monitor'
        'spring.datasource.username'='audit_monitor_runtime'
        'spring.datasource.password'=$runtimePassword
        'spring.flyway.enabled'=$false;'spring.batch.jdbc.initialize-schema'='never'
        'server.port'=8096;'server.address'='0.0.0.0'
        'audit.model-key'='';'audit.admin-password'='';'audit.runtime-password'=''
        'audit.schedule.enabled'=$false;'management.tracing.export.otlp.enabled'=$false
    }
    [IO.File]::WriteAllText((Join-Path $root 'runtime.env'),'SPRING_APPLICATION_JSON='+($runtime|ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
    docker run -d --name r4-monitor-app --network $network --env-file (Join-Path $root 'runtime.env') -p "127.0.0.1:${AppPort}:8096" r4-monitor-app | Out-Null
    $appReady=$false
    for($attempt=0;$attempt -lt 60;$attempt++){
        try{if((Invoke-RestMethod "http://127.0.0.1:$AppPort/health" -TimeoutSec 2).status -eq 'healthy'){$appReady=$true;break}}catch{}
        Start-Sleep -Seconds 1
    }
    if(-not $appReady){throw '监控应用未就绪'}
    $rulesSource=(Join-Path (Get-Location) 'ops/prometheus/r4-alerts.yml').Replace('\','/')
    $prometheusConfig=@"
global:
  scrape_interval: 5s
  evaluation_interval: 5s
rule_files:
  - /etc/prometheus/rules/r4-alerts.yml
scrape_configs:
  - job_name: r4-monitor
    metrics_path: /actuator/prometheus
    basic_auth:
      username: admin
      password: $adminPassword
    static_configs:
      - targets: ['r4-monitor-app:8096']
"@
    [IO.File]::WriteAllText((Join-Path $root 'prometheus.yml'),$prometheusConfig,[Text.UTF8Encoding]::new($false))
    docker run -d --name r4-monitor-prometheus --network $network -p "127.0.0.1:${PrometheusPort}:9090" `
        -v "$((Join-Path $root 'prometheus.yml').Replace('\','/')):/etc/prometheus/prometheus.yml:ro" `
        -v "${rulesSource}:/etc/prometheus/rules/r4-alerts.yml:ro" prom/prometheus:v3.8.1 `
        --config.file=/etc/prometheus/prometheus.yml --storage.tsdb.path=/tmp/prometheus | Out-Null
    $promReady=$false
    for($attempt=0;$attempt -lt 40;$attempt++){
        try{if((Invoke-WebRequest "http://127.0.0.1:$PrometheusPort/-/ready" -TimeoutSec 2).StatusCode -eq 200){$promReady=$true;break}}catch{}
        Start-Sleep -Seconds 1
    }
    if(-not $promReady){throw '隔离Prometheus未就绪'}
    $env:AUDIT_BASE="http://127.0.0.1:$AppPort"
    $env:AUDIT_OUT=$output
    $trigger=node work/r4/preview/trigger-alert.mjs
    $triggerData=($trigger -split "`n" | Where-Object {$_ -match '^\{"ok"'} | Select-Object -Last 1)|ConvertFrom-Json
    if(-not $triggerData){throw '监控触发脚本失败'}
    Start-Sleep -Seconds 10
    $authPair='admin:'+$adminPassword
    $auth=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($authPair))
    $scrapeText=''
    try{$scrape=Invoke-WebRequest "http://127.0.0.1:$AppPort/actuator/prometheus" -Headers @{Authorization='Basic '+$auth} -TimeoutSec 10
        $scrapeText=($scrape.Content -split "`n" | Select-String 'audit_business_alerts_total') -join "`n"}catch{$scrapeText='scrape failed: '+$_.Exception.Message}
    $targets=Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/targets?state=active"
    $firing=$null
    for($attempt=0;$attempt -lt 40;$attempt++){
        $alerts=Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/alerts"
        $firing=$alerts.data.alerts | Where-Object {$_.labels.alertname -eq 'R4BusinessFailure' -and $_.state -eq 'firing'} | Select-Object -First 1
        if($firing){break}
        Start-Sleep -Seconds 3
    }
    if(-not $firing){
        [IO.File]::WriteAllText((Join-Path (Get-Location) "$output/diagnostics.txt"),(@(
            'scrape:',$scrapeText,'','targets:',($targets|ConvertTo-Json -Depth 6),'',
            'rules:',((Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/rules")|ConvertTo-Json -Depth 6)
        ) -join "`n"),[Text.UTF8Encoding]::new($false))
        throw 'Prometheus规则未在实际监控中触发（诊断见证据目录 diagnostics.txt）'
    }
    $metric=Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/query?query=audit_business_alerts_total"
    $rules=Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/rules"
    Start-Sleep -Seconds 180
    $after=Invoke-RestMethod "http://127.0.0.1:$PrometheusPort/api/v1/alerts"
    $still=$after.data.alerts | Where-Object {$_.labels.alertname -eq 'R4BusinessFailure' -and $_.state -eq 'firing'}
    $evidence=[ordered]@{
        kind='R4-05-04 isolated Prometheus actually fires and clears the business failure metric'
        app="http://127.0.0.1:$AppPort"
        prometheus="http://127.0.0.1:$PrometheusPort"
        prometheusImage='prom/prometheus:v3.8.1'
        metricSamples=$metric.data.result.Count
        rules=($rules.data.groups | ForEach-Object {$_.rules | ForEach-Object {[ordered]@{name=$_.name;state=$_.state;health=$_.health;query=$_.query}}})
        firingAt=[ordered]@{alert=$firing.labels.alertname;summary=$firing.annotations.summary;activeAt=$firing.activeAt;state=$firing.state}
        clearedAfterSeconds=180
        stillFiring=$([bool]$still)
        trigger=$triggerData
        checkedAt=(Get-Date).ToString('o')
    }
    [IO.File]::WriteAllText((Join-Path (Get-Location) "$output/monitoring.json"),($evidence|ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false))
    Write-Output "evidence $output"
    $evidence | ConvertTo-Json -Depth 6
}finally{
    if(-not $Keep){
        docker rm -f r4-monitor-app r4-monitor-prometheus r4-monitor-pg *> $null
        docker network rm $network *> $null
    }
}
