param([switch]$Rebuild,[switch]$Tracing)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
function Assert-DockerSuccess {
    if($LASTEXITCODE -ne 0){throw 'Docker 操作失败，已停止'}
}
$database=docker inspect audit-v3-pg | ConvertFrom-Json
Assert-DockerSuccess
if($database.Name -ne '/audit-v3-pg' -or -not $database.NetworkSettings.Networks.'audit-v3-net'){
    throw '测试数据库身份不符'
}
if(-not(Test-Path -LiteralPath work/v3/secret)){throw '缺少隔离数据库配置'}
docker start audit-v3-pg | Out-Null
Assert-DockerSuccess
$actual=docker exec audit-v3-pg psql -U freight -d audit_v3 -Atc 'select current_database()'
Assert-DockerSuccess
if($actual -ne 'audit_v3'){throw '测试数据库名称不符'}
if($Rebuild){
    docker build -t audit-v3-build -f work/v3/compile/Dockerfile.jar work/v3/compile
    Assert-DockerSuccess
}
$previous=docker ps -aq --filter name=^audit-v3-web$
if($previous){
    $previousInfo=docker inspect audit-v3-web | ConvertFrom-Json
    Assert-DockerSuccess
    if($previousInfo.Name -ne '/audit-v3-web' -or -not $previousInfo.NetworkSettings.Networks.'audit-v3-net'){
        throw '已有容器身份不符'
    }
    docker stop audit-v3-web | Out-Null
    Assert-DockerSuccess
    docker rm audit-v3-web | Out-Null
    Assert-DockerSuccess
}
$env:DB_PASSWORD=(Get-Content -LiteralPath work/v3/secret -Raw).Trim()
$env:ADMIN_PASSWORD=[guid]::NewGuid().ToString()
$traceDisabled=if($Tracing){'false'}else{'true'}
$traceEnabled=if($Tracing){'true'}else{'false'}
docker run -d --name audit-v3-web --network audit-v3-net -e DB_PASSWORD -e ADMIN_PASSWORD -e DB_USER=freight -e DATABASE_URL=jdbc:postgresql://audit-v3-pg:5432/audit_v3 -e SERVER_ADDRESS=0.0.0.0 -e OTEL_SDK_DISABLED=$traceDisabled -e OTEL_ENABLED=$traceEnabled -e OTEL_ENDPOINT=http://audit-v3-jaeger:4318/v1/traces -e SCHEDULE_ENABLED=false -e DEEPSEEK_API_KEY= -p 127.0.0.1:8089:8086 audit-v3-build | Out-Null
Assert-DockerSuccess
for($attempt=0;$attempt -lt 60;$attempt++){
    try{
        $health=Invoke-RestMethod http://127.0.0.1:8089/health -TimeoutSec 2
        if($health.status -eq 'healthy'){Write-Output 'http://127.0.0.1:8089/login';exit 0}
    }catch{}
    Start-Sleep -Seconds 1
}
throw '预览服务未就绪，请检查 audit-v3-web 日志'
