param([int]$Port=8099,[string]$Project='audit-r4-deploy',[switch]$Reuse)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if($Port -in 8086,8087){throw '拒绝使用用户实例端口'}
if($Project -notlike 'audit-r4-deploy*'){throw '仅允许本轮隔离Compose项目'}
$taskSecrets=@{}
foreach($taskLine in Get-Content -LiteralPath '.env'){
    if($taskLine -match '^\s*([A-Z0-9_]+)\s*=(.*)$'){$taskSecrets[$Matches[1]]=$Matches[2]}
}
foreach($taskKey in 'DB_PASSWORD','RUNTIME_DB_PASSWORD','ADMIN_PASSWORD'){
    if(-not $taskSecrets[$taskKey]){throw ".env 缺少 $taskKey，请先运行 scripts/Setup-Compose.ps1"}
}
if(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue){throw '应用端口已占用'}
$env:APP_PORT="$Port"
# Deployment verification must never call a real model, even if .env carries a key.
$env:DEEPSEEK_API_KEY=''
$taskEvidence=[IO.Path]::GetFullPath((Join-Path (Get-Location) ('reports/r4/R4-06-05/'+(Get-Date -Format 'yyyyMMdd-HHmmss'))))
New-Item -ItemType Directory -Force $taskEvidence | Out-Null
$taskLog=Join-Path $taskEvidence 'commands.log'
$taskResult=[ordered]@{started=(Get-Date -Format o);port=$Port;project=$Project;synthetic=$true;modelCalls=0;steps=@();userInstancesTouched=$false}
function Write-TaskLog([string]$text){$text|Add-Content -LiteralPath $taskLog -Encoding utf8}
function Compose([string[]]$Arguments){
    Write-TaskLog ("docker compose -p $Project "+($Arguments -join ' '))
    $taskOutput=& docker compose -p $Project @Arguments 2>&1
    if($LASTEXITCODE -ne 0){$taskOutput|Add-Content -LiteralPath $taskLog -Encoding utf8;throw ("Compose 失败："+($Arguments -join ' '))}
    return $taskOutput
}
function Wait-Health([int]$taskPort,[int]$seconds=180){
    $taskDeadline=[DateTime]::UtcNow.AddSeconds($seconds)
    while([DateTime]::UtcNow -lt $taskDeadline){
        try{$taskHealth=Invoke-RestMethod "http://127.0.0.1:$taskPort/health" -TimeoutSec 2;if($taskHealth.status -eq 'healthy'){return $taskHealth}}catch{}
        Start-Sleep -Seconds 2
    }
    throw "健康检查未通过：$taskPort"
}
function Read-Digest([string]$database){
    $taskSql=@'
select json_build_object(
 'flyway',(select max(version::int) from flyway_schema_history where success),
 'documents',(select count(*) from source_document),
 'documentBytes',(select coalesce(sum(byte_size),0) from source_document),
 'documentSha',(select coalesce(encode(sha256(convert_to(string_agg(coalesce(encode(sha256(d.content),'hex'),d.sha256),'' order by d.space,d.id),'UTF8')),'hex'),'') from source_document d),
 'candidateBytes',(select coalesce(sum(octet_length(source_bytes)),0) from tariff_candidate where source_bytes is not null),
 'candidateSha',(select coalesce(encode(sha256(convert_to(string_agg(encode(sha256(source_bytes),'hex'),'' order by space,id),'UTF8')),'hex'),'') from tariff_candidate where source_bytes is not null),
 'pageImageSha',(select coalesce(encode(sha256(convert_to(string_agg(encode(sha256(image),'hex'),'' order by candidate_id,page_number),'UTF8')),'hex'),'') from tariff_candidate_page where image is not null),
 'blockImageSha',(select coalesce(encode(sha256(convert_to(string_agg(encode(sha256(image),'hex'),'' order by candidate_id,block_number),'UTF8')),'hex'),'') from tariff_candidate_block where image is not null),
 'events',(select count(*) from audit_event),
 'chargeLines',(select count(*) from charge_line),
 'chargeRevisions',(select count(*) from charge_revision),
 'chargeAmount',(select coalesce(sum(original_amount),0) from charge_revision),
 'expected',(select count(*) from expected_charge),
 'expectedAmount',(select coalesce(sum(amount),0) from expected_charge),
 'findings',(select count(*) from charge_finding),
 'differenceCount',(select count(*) from confirmed_difference),
 'differenceAmount',(select coalesce(sum(confirmed_amount),0) from confirmed_difference),
 'cases',(select count(*) from dispute_case),
 'allocationCount',(select count(*) from case_allocation),
 'allocationAmount',(select coalesce(sum(amount),0) from case_allocation),
 'refundCount',(select count(*) from refund_entry),
 'refundAmount',(select coalesce(sum(amount),0) from refund_entry),
 'decisions',(select count(*) from carrier_decision),
 'tasks',(select count(*) from document_task),
 'taskReady',(select count(*) from document_task where status='READY'),
 'alerts',(select count(*) from audit_alert)
)::text;
'@
    $taskJson=$taskSql|docker compose -p $Project exec -T postgres psql -U freight -d $database -At -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0){throw "摘要查询失败：$database"}
    return ($taskJson|ConvertFrom-Json)
}
try{
    if(-not $Reuse){
        $taskExisting=@(docker ps -aq --filter "label=com.docker.compose.project=$Project")
        if($taskExisting.Count -gt 0){throw '已存在同名Compose项目资源，请核对后使用 -Reuse'}
    }
    $taskHead=(git rev-parse HEAD).Trim()
    $taskJarSha=(Get-FileHash 'target/java-freight-audit-1.0.0.jar').Hash
    $taskResult.sourceCommit=$taskHead;$taskResult.jarSha256=$taskJarSha
    Write-TaskLog "sourceCommit=$taskHead jar=$taskJarSha"
    Compose @('build','app') | Out-Null
    $taskResult.steps+='source image built'
    Compose @('up','--detach','--no-build') | Out-Null
    $taskHealth=Wait-Health $Port
    if($taskHealth.model_available){throw '部署验证必须无模型密钥运行'}
    $taskResult.steps+='compose up + health'
    $taskResult.health=$taskHealth
    $taskLogin=Invoke-WebRequest "http://127.0.0.1:$Port/login" -TimeoutSec 10
    if($taskLogin.StatusCode -ne 200 -or $taskLogin.Content -notmatch '登录'){throw '登录页不可用'}
    $taskResult.steps+='login page'
    $taskImageJar=(Compose @('exec','-T','app','sha256sum','/app/app.jar')) -split '\s+' | Select-Object -First 1
    if($taskImageJar -notmatch '^[0-9a-f]{64}$'){throw '无法读取容器内应用JAR摘要'}
    $taskResult.composeJarSha256=$taskImageJar
    $taskMigrate=(Compose @('ps','-a','--format','json') | ConvertFrom-Json | Where-Object {$_.Service -eq 'migrate'})
    if(@($taskMigrate).Count -ne 1 -or $taskMigrate[0].ExitCode -ne 0){throw 'migrate 服务未成功退出'}
    $taskResult.migrateExitCode=$taskMigrate[0].ExitCode
    $taskDb=Read-Digest 'freight_audit_java'
    if($taskDb.flyway -ne 24){throw "空库迁移版本不是V24：$($taskDb.flyway)"}
    $taskResult.emptyDatabase=$taskDb
    $taskRoles=(('select rolname from pg_roles where rolname in (''freight'',''freight_runtime'') order by 1')|docker compose -p $Project exec -T postgres psql -U freight -d freight_audit_java -At)
    $taskRoleRows=@($taskRoles)
    if($taskRoleRows.Count -ne 2){throw '未找到迁移与运行账号'}
    $taskPrivileged=(('select count(*) from pg_roles where rolname=''freight_runtime'' and (rolsuper or rolbypassrls or rolcreaterole or rolcreatedb)')|docker compose -p $Project exec -T postgres psql -U freight -d freight_audit_java -At)
    if([int]$taskPrivileged -ne 0){throw '运行账号仍具特权'}
    $taskInherit=(('select count(*) from pg_auth_members m join pg_roles r on r.oid=m.member where r.rolname=''freight_runtime''')|docker compose -p $Project exec -T postgres psql -U freight -d freight_audit_java -At)
    if([int]$taskInherit -ne 0){throw '运行账号继承了其他角色'}
    $taskOwned=(('select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_roles r on r.oid=c.relowner where n.nspname=''public'' and r.rolname=''freight_runtime''')|docker compose -p $Project exec -T postgres psql -U freight -d freight_audit_java -At)
    if([int]$taskOwned -ne 0){throw '运行账号拥有业务表'}
    $taskUsers=@(('select distinct usename from pg_stat_activity where datname=''freight_audit_java'' and usename is not null')|docker compose -p $Project exec -T postgres psql -U freight -d freight_audit_java -At)
    if($taskUsers -notcontains 'freight_runtime'){throw '应用未使用运行账号连接'}
    $taskResult.roles=@{rows=$taskRoleRows;memberships=[int]$taskInherit;ownedTables=[int]$taskOwned;connections=$taskUsers}
    $taskResult.steps+='runtime role separation'
    # Same frozen documents through the container and the local JVM.
    $env:AUDIT_URL="http://127.0.0.1:$Port";$env:AUDIT_OUTPUT=Join-Path $taskEvidence 'container-documents'
    & node scripts/accept-r4-deploy-ocr.mjs 2>&1|Tee-Object (Join-Path $taskEvidence 'container-ocr.log')
    if($LASTEXITCODE -ne 0){throw '容器文档/OCR验证失败'}
    $taskResult.steps+='container document OCR'
    $env:AUDIT_URL='http://127.0.0.1:8096';$env:AUDIT_OUTPUT=Join-Path $taskEvidence 'local-documents'
    & node scripts/accept-r4-deploy-ocr.mjs 2>&1|Tee-Object (Join-Path $taskEvidence 'local-ocr.log')
    if($LASTEXITCODE -ne 0){throw '本地文档/OCR对照失败'}
    $taskResult.steps+='local document OCR'
    $taskContainer=Get-Content -Raw (Join-Path $taskEvidence 'container-documents/ocr.json')|ConvertFrom-Json
    $taskLocal=Get-Content -Raw (Join-Path $taskEvidence 'local-documents/ocr.json')|ConvertFrom-Json
    $taskTokens=@('firstCents','2800','stepCents','400','divisor','5000','remoteFeeCents','1200','peakBps','800','60.48')
    $taskNormalize={param($text) ($text -replace '[^A-Za-z0-9\.]','')}
    $taskContainerText=& $taskNormalize ([string]$taskContainer.pdf.pages[0].text)
    $taskLocalText=& $taskNormalize ([string]$taskLocal.pdf.pages[0].text)
    $taskRows=@()
    foreach($taskToken in $taskTokens){
        $taskRows+=@{token=$taskToken;container=$taskContainerText.Contains($taskToken);local=$taskLocalText.Contains($taskToken)}
    }
    $taskContainerWords=@(([string]$taskContainer.pdf.pages[0].text -split '\s+')|Where-Object {$_})
    $taskLocalWords=@(([string]$taskLocal.pdf.pages[0].text -split '\s+')|Where-Object {$_})
    $taskShared=@($taskContainerWords|Where-Object {$taskLocalWords -contains $_}).Count
    $taskCompare=[ordered]@{tokens=$taskRows;pdfMethodContainer=$taskContainer.pdf.pages[0].method;pdfMethodLocal=$taskLocal.pdf.pages[0].method;docxBlocksContainer=@($taskContainer.docx.blocks).Count;docxBlocksLocal=@($taskLocal.docx.blocks).Count;imageTextContainer=([string]$taskContainer.image.pages[0].text).Length;imageTextLocal=([string]$taskLocal.image.pages[0].text).Length;wordOverlap=[Math]::Round($taskShared/[Math]::Max(1,[Math]::Max($taskContainerWords.Count,$taskLocalWords.Count)),3)}
    $taskCompare.allTokensInBoth=@($taskRows|Where-Object {-not($_.container -and $_.local)}).Count -eq 0
    $taskCompare.normalizedEqual=($taskContainerText -eq $taskLocalText)
    $taskResult.ocr=$taskCompare
    if($taskCompare.pdfMethodContainer -ne 'OCR' -or $taskCompare.pdfMethodLocal -ne 'OCR'){throw '扫描PDF未走OCR'}
    if(-not $taskCompare.allTokensInBoth){throw '本地与容器OCR关键金额不一致'}
    if($taskCompare.wordOverlap -lt 0.8){throw "本地与容器OCR文本差异过大：$($taskCompare.wordOverlap)"}
    $taskResult.ocr=$taskCompare
    $taskResult.steps+='local/container OCR compared'
    # Backup, restore into a probe database, compare document bytes and financial digests.
    $taskBeforeBackup=Read-Digest 'freight_audit_java'
    Compose @('exec','-T','postgres','pg_dump','-U','freight','-d','freight_audit_java','-Fc','-f','/tmp/d11-backup.dump') | Out-Null
    $taskDump=Join-Path $taskEvidence 'freight_audit_java.dump'
    docker compose -p $Project cp postgres:/tmp/d11-backup.dump $taskDump|Out-Null
    if($LASTEXITCODE -ne 0){throw '备份导出失败'}
    $taskResult.backup=@{path=(Split-Path -Leaf $taskDump);sha256=(Get-FileHash $taskDump).Hash}
    $taskProbe='freight_audit_probe_'+[DateTime]::UtcNow.ToString('HHmmss')
    Compose @('exec','-T','postgres','createdb','-U','freight',$taskProbe) | Out-Null
    try{
        Compose @('exec','-T','postgres','pg_restore','-U','freight','-d',$taskProbe,'--exit-on-error','/tmp/d11-backup.dump') | Out-Null
        $taskRestored=Read-Digest $taskProbe
        if(($taskBeforeBackup|ConvertTo-Json -Compress) -ne ($taskRestored|ConvertTo-Json -Compress)){throw '恢复库与源库摘要不一致'}
        $taskResult.backupDigest=$taskBeforeBackup
        $taskResult.steps+='backup + restore digest'
        # Application rollback: current JAR image and the previous verified JAR image
        # both start against the restored data.
        & docker build -f Dockerfile.jar -t java-freight-audit:d11-jar . 2>&1|Tee-Object (Join-Path $taskEvidence 'jar-image.log')|Out-Null
        if($LASTEXITCODE -ne 0){throw 'JAR镜像构建失败'}
        New-Item -ItemType Directory -Force r4-temp | Out-Null
        Copy-Item -LiteralPath work/r4/monitoring/app/app.jar -Destination r4-temp/rollback.jar -Force
        & docker build -f Dockerfile.jar --build-arg JAR_FILE=r4-temp/rollback.jar -t java-freight-audit:d11-rollback . 2>&1|Tee-Object (Join-Path $taskEvidence 'rollback-image.log')|Out-Null
        if($LASTEXITCODE -ne 0){throw '回退镜像构建失败'}
        Remove-Item -LiteralPath r4-temp/rollback.jar -Force
        $taskNetwork="${Project}_default"
        foreach($taskRun in @(@{name='jar';image='java-freight-audit:d11-jar'},@{name='rollback';image='java-freight-audit:d11-rollback'})){
            $taskContainerName="audit-r4-deploy-$($taskRun.name)"
            & docker rm -f $taskContainerName *> $null
            & docker run -d --name $taskContainerName --network $taskNetwork -p "127.0.0.1:8100:8086" `
                -e "DATABASE_URL=jdbc:postgresql://postgres:5432/$taskProbe" -e DB_USER=freight_runtime -e "DB_PASSWORD=$($taskSecrets['RUNTIME_DB_PASSWORD'])" `
                -e FLYWAY_ENABLED=false -e BATCH_SCHEMA_INITIALIZE=never -e DEEPSEEK_API_KEY='' -e SCHEDULE_ENABLED=false -e OTEL_ENABLED=false `
                -e SERVER_ADDRESS=0.0.0.0 -e PORT=8086 $taskRun.image 2>&1|Out-Null
            if($LASTEXITCODE -ne 0){throw "启动$($taskRun.name)容器失败"}
            try{
                $taskProbeHealth=Wait-Health 8100 120
                $taskProbeLogin=Invoke-WebRequest 'http://127.0.0.1:8100/login' -TimeoutSec 10
                if($taskProbeLogin.StatusCode -ne 200){throw "$($taskRun.name)登录页不可用"}
                $taskResult.steps+="json image $($taskRun.name) started"
            }finally{& docker rm -f $taskContainerName *> $null}
        }
    }finally{
        & docker compose -p $Project exec -T postgres dropdb -U freight --if-exists $taskProbe *> $null
    }
    # Restart keeps data and stays healthy.
    Compose @('restart','app') | Out-Null
    Wait-Health $Port | Out-Null
    $taskAfterRestart=Read-Digest 'freight_audit_java'
    if(($taskBeforeBackup|ConvertTo-Json -Compress) -ne ($taskAfterRestart|ConvertTo-Json -Compress)){throw '重启后摘要变化'}
    $taskResult.steps+='restart preserved data'
    $taskResult.passed=$true
}catch{
    $taskResult.error=$_.Exception.Message
}finally{
    $taskResult.finished=(Get-Date -Format o)
    $taskResult|ConvertTo-Json -Depth 8|Set-Content -Encoding utf8 (Join-Path $taskEvidence 'deploy.json')
    Write-Output $taskEvidence
}
if(-not $taskResult.passed){throw $taskResult.error}
