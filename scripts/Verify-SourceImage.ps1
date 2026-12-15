$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$report=Get-ChildItem reports/v3/M6/V3-M6-03 -Recurse -Filter browser.json | Sort-Object FullName | Select-Object -Last 1
$database=(Get-Content $report.FullName -Raw | ConvertFrom-Json).restoreDatabase
if($database -notmatch '^acceptance_restore_[0-9]+$'){throw 'Restore database identity mismatch'}
if(docker ps -aq --filter name=^audit-v3-source-check$){throw 'Existing source check instance preserved'}
$env:DB_PASSWORD=(Get-Content work/v3/secret -Raw).Trim()
$env:ADMIN_PASSWORD=[guid]::NewGuid().ToString()
try{
    docker run -d --name audit-v3-source-check --network audit-v3-net -e DB_PASSWORD -e ADMIN_PASSWORD -e DB_USER=freight -e DATABASE_URL=jdbc:postgresql://audit-v3-pg:5432/$database -e SERVER_ADDRESS=0.0.0.0 -e OTEL_SDK_DISABLED=true -e OTEL_ENABLED=false -e SCHEDULE_ENABLED=false -e DEEPSEEK_API_KEY= -p 127.0.0.1:8095:8086 audit-v3-source | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Source image startup failed'}
    $health=$null
    for($i=0;$i -lt 60;$i++){
        try{$health=Invoke-RestMethod http://127.0.0.1:8095/health -TimeoutSec 2;if($health.status -eq 'healthy'){break}}catch{}
        Start-Sleep -Seconds 1
    }
    if($health.status -ne 'healthy' -or $health.model_available -or -not $health.ner_available){throw 'Source image health verification failed'}
    $user=docker exec audit-v3-source-check id -u
    if($LASTEXITCODE -ne 0 -or $user -eq '0'){throw 'Expected non-root runtime'}
    docker cp audit-v3-source-check:/app/app.jar work/v3/source.jar | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Cannot inspect source artifact'}
    $entries=jar tf work/v3/source.jar
    if($LASTEXITCODE -ne 0 -or @($entries|Where-Object {$_ -match 'application-local\.ya?ml|/\.env$'}).Count){throw 'Private local config was packaged'}
    $image=docker image inspect audit-v3-source --format '{{.Id}}'
    @{status='PASS';sourceBuild=$true;image=$image;database=$database;uid=$user;localConfigExcluded=$true;health=$health;jarSha256=(Get-FileHash work/v3/source.jar).Hash} |
        ConvertTo-Json -Depth 5 | Set-Content reports/v3/acceptance/deploy/source-image.json -Encoding utf8
    Write-Output 'Source Docker build, non-root startup and config exclusion verified.'
}finally{docker stop audit-v3-source-check | Out-Null}
