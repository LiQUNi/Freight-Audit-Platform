param([string]$DatabaseUrl='jdbc:postgresql://127.0.0.1:55435/freight_audit_java')
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if(Get-NetTCPConnection -State Listen -LocalPort 8086,8087 -ErrorAction SilentlyContinue){throw '请先按发布流程完成备份、副本恢复验证并停止待升级应用；不对在用实例自动迁移'}
if(-not(Test-Path target/java-freight-audit-1.0.0.jar)){throw '请先运行 Maven verify'}
if(-not(Test-Path work/pg-password.txt)){throw '缺少迁移账号配置，请先执行Setup-Local.ps1'}
if(-not(Test-Path work/runtime-db-password.txt)){[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/runtime-db-password.txt'),[guid]::NewGuid().ToString('N'))}
if(-not(Test-Path work/local-users.json)){
    @{admin=[guid]::NewGuid().ToString('N');reviewer=[guid]::NewGuid().ToString('N');viewer=[guid]::NewGuid().ToString('N')}|ConvertTo-Json|Set-Content work/local-users.json
}
$taskUsers=Get-Content -Raw work/local-users.json|ConvertFrom-Json
$taskPrevious=$env:SPRING_APPLICATION_JSON
Copy-Item -LiteralPath target/java-freight-audit-1.0.0.jar -Destination work/bootstrap.jar
try{
    $env:SPRING_APPLICATION_JSON=@{
        'spring.datasource.url'=$DatabaseUrl;'spring.datasource.username'='postgres'
        'spring.datasource.password'=(Get-Content -Raw work/pg-password.txt).Trim()
        'spring.flyway.enabled'=$true;'spring.batch.jdbc.initialize-schema'='always'
        'audit.bootstrap-only'=$true;'audit.runtime-role'='freight_runtime'
        'audit.runtime-password'=(Get-Content -Raw work/runtime-db-password.txt).Trim()
        'audit.admin-password'=$taskUsers.admin;'audit.reviewer-password'=$taskUsers.reviewer;'audit.viewer-password'=$taskUsers.viewer
        'audit.model-key'='';'audit.schedule.enabled'=$false;'audit.recover-on-startup'=$false
        'server.port'=0;'management.tracing.export.otlp.enabled'=$false
    }|ConvertTo-Json -Compress
    & java.exe -Xmx2g -jar work/bootstrap.jar *> work/bootstrap.log
    if($LASTEXITCODE -ne 0){throw '迁移失败，请查看work/bootstrap.log；未启动运行服务'}
}finally{$env:SPRING_APPLICATION_JSON=$taskPrevious}
Write-Output '独立迁移/初始化完成。运行进程使用work/runtime-db-password.txt，不加载迁移口令。'
