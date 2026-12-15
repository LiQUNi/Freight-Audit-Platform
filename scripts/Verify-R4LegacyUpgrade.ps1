$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$taskInfo=docker inspect audit-r4-preview-pg|ConvertFrom-Json
if($taskInfo.Config.Labels.'audit.scope' -ne 'r4-isolated' -or $taskInfo.NetworkSettings.Ports.'5432/tcp'[0].HostPort -ne '55441'){throw '仅允许本轮隔离容器'}
$taskDatabase=docker exec audit-r4-preview-pg psql -U freight -d audit_r4_legacy_copy -Atc 'select current_database()'
if($LASTEXITCODE -ne 0 -or $taskDatabase -ne 'audit_r4_legacy_copy'){throw '旧库副本身份不符'}
$taskBaseline='reports/r4/R4-00-01/20261214-223340/legacy-v8-summary.txt'
if(-not(Test-Path -LiteralPath $taskBaseline)){throw '缺少V8副本摘要，禁止空测升级'}
$taskOutput='reports/r4/R4-02-01/'+(Get-Date -Format 'yyyyMMdd-HHmmss')
New-Item -ItemType Directory -Force -Path $taskOutput,work/r4/builds | Out-Null
$taskSha=(Get-FileHash target/java-freight-audit-1.0.0.jar).Hash
$taskJar='work/r4/builds/'+$taskSha+'.jar'
if(-not(Test-Path -LiteralPath $taskJar)){Copy-Item -LiteralPath target/java-freight-audit-1.0.0.jar -Destination $taskJar}
if(-not(Test-Path work/r4/legacy-runtime-password.txt)){[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/r4/legacy-runtime-password.txt'),[guid]::NewGuid().ToString())}
$taskPrevious=$env:SPRING_APPLICATION_JSON
try{
    $env:SPRING_APPLICATION_JSON=@{
        'spring.datasource.url'='jdbc:postgresql://127.0.0.1:55441/audit_r4_legacy_copy';'spring.datasource.username'='freight'
        'spring.datasource.password'=($taskInfo.Config.Env|Where-Object {$_ -like 'POSTGRES_PASSWORD=*'}).Substring(18)
        'spring.flyway.enabled'=$true;'spring.batch.jdbc.initialize-schema'='always'
        'audit.bootstrap-only'=$true;'audit.runtime-role'='audit_r4_legacy_runtime'
        'audit.runtime-password'=(Get-Content -Raw work/r4/legacy-runtime-password.txt)
        'audit.admin-password'='';'audit.reviewer-password'='';'audit.viewer-password'=''
        'audit.model-key'='';'audit.schedule.enabled'=$false;'audit.recover-on-startup'=$false
        'server.port'=0;'management.tracing.export.otlp.enabled'=$false
    }|ConvertTo-Json -Compress
    & java.exe -Xmx2g -jar $taskJar *> (Join-Path $taskOutput 'upgrade.log')
    if($LASTEXITCODE -ne 0){throw '副本升级失败，日志已保留'}
}finally{$env:SPRING_APPLICATION_JSON=$taskPrevious}
Get-Content -Raw -Encoding utf8 scripts/r4-legacy-summary.sql|docker exec -i audit-r4-preview-pg psql -U freight -d audit_r4_legacy_copy -At > (Join-Path $taskOutput 'after-summary.txt')
if($LASTEXITCODE -ne 0){throw '副本摘要读取失败'}
$taskDifferences=Compare-Object (Get-Content -LiteralPath $taskBaseline) (Get-Content (Join-Path $taskOutput 'after-summary.txt'))
if($taskDifferences){$taskDifferences|ConvertTo-Json|Set-Content (Join-Path $taskOutput 'differences.json');throw '既有账号或业务事实摘要发生变化'}
docker exec audit-r4-preview-pg psql -U freight -d audit_r4_legacy_copy -Atc "select version from flyway_schema_history where success order by installed_rank; select initial_state,count(*) from legacy_case_mapping group by initial_state order by initial_state; select 'source_sha_mismatch',count(*) from source_document d join extraction e on e.id=d.extraction_id and e.space=d.space where d.sha256<>encode(sha256(e.raw_bytes),'hex'); select 'backfill_inserted',audit_backfill_legacy_cases();" > (Join-Path $taskOutput 'mapping.txt')
if($LASTEXITCODE -ne 0){throw '迁移映射核对失败'}
@{status='PASS';sourceDump='work/v3/acceptance.dump';sourceDumpSha256=(Get-FileHash work/v3/acceptance.dump).Hash;baseline=$taskBaseline;database='audit_r4_legacy_copy';container='audit-r4-preview-pg';jar=$taskJar;jarSha256=$taskSha;modelCalls=0;userInstancesChanged=$false}|ConvertTo-Json|Set-Content -Encoding utf8 (Join-Path $taskOutput 'result.json')
Write-Output $taskOutput
