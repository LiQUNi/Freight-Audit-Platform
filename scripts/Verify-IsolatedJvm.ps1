$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if(Get-NetTCPConnection -State Listen -LocalPort 8094,55439 -ErrorAction SilentlyContinue){throw 'Isolated JVM test ports are occupied'}
if(docker ps -aq --filter name=^audit-v3-jvm-pg$){throw 'Existing JVM test database preserved; choose a new instance before rerunning'}
$env:POSTGRES_PASSWORD=[guid]::NewGuid().ToString()
$secret=$env:POSTGRES_PASSWORD
docker run -d --name audit-v3-jvm-pg -p 127.0.0.1:55439:5432 -e POSTGRES_PASSWORD -e POSTGRES_USER=freight -e POSTGRES_DB=jvm_acceptance postgres:16-alpine | Out-Null
if($LASTEXITCODE -ne 0){throw 'Cannot start isolated database'}
for($i=0;$i -lt 30;$i++){
    docker exec audit-v3-jvm-pg pg_isready -U freight -d jvm_acceptance 2>&1 | Out-Null
    if($LASTEXITCODE -eq 0){break}
    Start-Sleep -Seconds 1
}
$directory='reports/v3/acceptance/deploy'
New-Item -ItemType Directory -Path $directory -Force | Out-Null
$priorJson=$env:SPRING_APPLICATION_JSON
$priorOtel=$env:OTEL_SDK_DISABLED
$process=$null
try{
    $env:SPRING_APPLICATION_JSON=@{
        'spring.datasource.url'='jdbc:postgresql://127.0.0.1:55439/jvm_acceptance'
        'spring.datasource.username'='freight'
        'spring.datasource.password'=$secret
        'server.port'=8094
        'server.address'='127.0.0.1'
        'audit.model-key'=''
        'audit.admin-password'=[guid]::NewGuid().ToString()
        'audit.schedule.enabled'=$false
    }|ConvertTo-Json -Compress
    $env:OTEL_SDK_DISABLED='true'
    $process=Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList @('-jar','work/v3/compile/target/java-freight-audit-1.0.0.jar','--spring.profiles.active=local') -WorkingDirectory (Get-Location).Path -WindowStyle Hidden -RedirectStandardOutput work/v3/jvm-check.log -RedirectStandardError work/v3/jvm-check-error.log -PassThru
    $health=$null
    for($i=0;$i -lt 60;$i++){
        if($process.HasExited){throw 'Standalone Java process exited'}
        try{$health=Invoke-RestMethod http://127.0.0.1:8094/health -TimeoutSec 2;if($health.status -eq 'healthy'){break}}catch{}
        Start-Sleep -Seconds 1
    }
    if($health.status -ne 'healthy' -or $health.model_available){throw 'Standalone JVM config verification failed'}
    $listener=Get-NetTCPConnection -State Listen -LocalPort 8094
    if($listener.OwningProcess -ne $process.Id){throw 'Unexpected process owns test port'}
    $migrations=docker exec audit-v3-jvm-pg psql -U freight -d jvm_acceptance -Atc 'select version from flyway_schema_history where success order by installed_rank'
    if($LASTEXITCODE -ne 0 -or $migrations.Count -lt 6){throw 'Migration verification failed'}
    @{status='PASS';profiles='local';runtime='standalone Java 21, same profile and main class as IDEA';port=8094;database='isolated jvm_acceptance';migrations=$migrations;modelEnabled=$false;ideaGuiClicked=$false;artifactSha256=(Get-FileHash work/v3/compile/target/java-freight-audit-1.0.0.jar).Hash} |
        ConvertTo-Json -Depth 5 | Set-Content "$directory/jvm.json" -Encoding utf8
    Write-Output 'Standalone JVM with local profile and isolated database verified.'
}finally{
    if($process -and -not $process.HasExited){Stop-Process -Id $process.Id -Force}
    docker stop audit-v3-jvm-pg | Out-Null
    $env:SPRING_APPLICATION_JSON=$priorJson
    $env:OTEL_SDK_DISABLED=$priorOtel
}
