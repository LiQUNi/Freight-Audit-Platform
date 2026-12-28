# V3-06 隔离演练公共模块：独立 PostgreSQL/RabbitMQ/Redis 容器 + 进程级服务编排（仅本次创建资源，结束即清理）。
# 用法：Import-Module scripts/v3/V3Harness.psm1 -Force; $ctx = Initialize-V3Harness -Stamp <stamp> -OutDir <dir>
Set-StrictMode -Off
$ErrorActionPreference = 'Stop'
$script:Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location -LiteralPath $script:Root
$script:Processes = New-Object System.Collections.ArrayList

function Note([string]$text) {
  $line = '[' + [DateTime]::UtcNow.ToString('HH:mm:ss') + '] ' + $text
  Write-Output $line
  if ($script:Log) { Add-Content -LiteralPath $script:Log -Value $line -Encoding utf8 }
}
function Wait-Http([string]$url, [int]$seconds = 90) {
  for ($i = 0; $i -lt $seconds; $i++) {
    try {
      $r = Invoke-WebRequest -Uri $url -TimeoutSec 2 -SkipHttpErrorCheck
      if ($r -and $r.StatusCode -eq 200) {
        $body = if ($r.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($r.Content) } else { [string]$r.Content }
        if ($body -notmatch '"status"\s*:\s*"DOWN"' -and $body -notmatch '"up"\s*:\s*false') { return $true }
      }
    } catch { }
    Start-Sleep -Seconds 1
  }
  return $false
}
function Start-Jar([string]$name, [string]$jar, [System.Collections.IDictionary]$envs, [string[]]$extraArgs = @(), [string]$workDir = '') {
  $saved = @{}
  foreach ($k in $envs.Keys) {
    $saved[$k] = [Environment]::GetEnvironmentVariable($k)
    [Environment]::SetEnvironmentVariable($k, [string]$envs[$k])
  }
  try {
    $argList = @('-jar', ('"' + ((Resolve-Path $jar).Path) + '"')) + @($extraArgs | Where-Object { $_ })
    $outLog = [IO.Path]::GetFullPath((Join-Path $script:Out "$name.out.log"))
    $errLog = [IO.Path]::GetFullPath((Join-Path $script:Out "$name.err.log"))
    $sp = @{ FilePath = 'java'; ArgumentList = $argList; RedirectStandardOutput = $outLog; RedirectStandardError = $errLog; PassThru = $true; NoNewWindow = $true }
    if ($workDir) { $sp.WorkingDirectory = $workDir }
    $p = Start-Process @sp
  } finally {
    foreach ($k in $saved.Keys) {
      if ($null -eq $saved[$k]) { Remove-Item -LiteralPath "Env:$k" -ErrorAction SilentlyContinue }
      else { [Environment]::SetEnvironmentVariable($k, $saved[$k]) }
    }
  }
  [void]$script:Processes.Add($p)
  $p.Id | Set-Content -LiteralPath "$script:RunDir/$name.pid"
  Note "启动 $name pid=$($p.Id)"
  return $p
}
function Wait-Exit($proc, [int]$seconds = 60) {
  for ($i = 0; $i -lt $seconds; $i++) { if ($proc.HasExited) { return $true }; Start-Sleep -Seconds 1 }
  return $false
}
function Stop-Proc($proc) {
  try { if ($proc -and -not $proc.HasExited) { Stop-Process -Id $proc.Id -Force } } catch { }
}
function Get-PgJar {
  $jar = (Get-ChildItem "$env:USERPROFILE\.m2\repository\org\postgresql\postgresql\*\postgresql-*.jar" | Sort-Object FullName -Descending | Select-Object -First 1).FullName
  if (-not $jar) { throw '找不到 PostgreSQL JDBC 驱动（请先执行 mvnw package 或确保本地仓库存在 postgresql 驱动）' }
  return $jar
}
function Sql-RunAs([string]$db, [string]$user, [string]$pass, [string]$sql) {
  $out = & java -cp (Get-PgJar) (Join-Path $script:Root 'scripts/v3/Sql.java') "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$db" $user $pass $sql 2>&1
  if ($LASTEXITCODE -ne 0) { throw "SQL 失败($db, $user)：$sql`n$out" }
  return ($out | Out-String).Trim()
}
function Sql-Run([string]$db, [string]$sql) { return Sql-RunAs $db 'postgres' $script:OwnerPassword $sql }
function DbExec([string]$db, [string]$sql) { Sql-Run $db $sql | Out-Null }
function DbScalar([string]$db, [string]$sql) { return (Sql-Run $db $sql) }
function New-RateXlsx([string]$path) {
  Add-Type -AssemblyName System.IO.Compression
  if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force }
  $fs = [System.IO.File]::Open($path, [System.IO.FileMode]::CreateNew)
  $zip = New-Object System.IO.Compression.ZipArchive($fs, [System.IO.Compression.ZipArchiveMode]::Create)
  try {
    $enc = New-Object System.Text.UTF8Encoding($false)
    $entries = [ordered]@{
      '[Content_Types].xml' = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>'
      '_rels/.rels' = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>'
      'xl/workbook.xml' = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>'
      'xl/_rels/workbook.xml.rels' = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>'
      'xl/worksheets/sheet1.xml' = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:G2"/><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>字段</t></is></c><c r="B1" t="inlineStr"><is><t>值</t></is></c></row><row r="2"><c r="A2"><v>5000</v></c><c r="B2"><v>500</v></c><c r="C2"><v>56</v></c><c r="D2"><v>100</v></c><c r="E2"><v>4</v></c><c r="F2"><v>12</v></c><c r="G2"><v>8</v></c></row></sheetData></worksheet>'
    }
    foreach ($name in $entries.Keys) {
      $entry = $zip.CreateEntry($name, [System.IO.Compression.CompressionLevel]::Optimal)
      $stream = $entry.Open()
      $bytes = $enc.GetBytes($entries[$name])
      $stream.Write($bytes, 0, $bytes.Length)
      $stream.Dispose()
    }
  } finally { $zip.Dispose(); $fs.Dispose() }
}

function Initialize-V3Harness {
  param(
    [string]$Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'),
    [string]$OutDir = '',
    [string]$Tag = 'v3-06',
    [int]$DbPort = 55460,
    [int]$RabbitPort = 56860,
    [int]$RedisPort = 56460,
    [int]$IdentityPort = 8168,
    [int]$DocumentPort = 8167,
    [int]$AuditPort = 8165,
    [int]$DisputePort = 8164,
    [int]$GatewayPort = 8169,
    [int]$HostPort = 8160,
    [int]$BootPort = 8161,
    [string]$Secret = 'v3-06-internal-secret-0123456789abcd',
    [switch]$WithRabbit,
    [switch]$WithRedis
  )
  $script:Tag = $Tag
  $script:DbPort = $DbPort
  $script:RabbitPort = $RabbitPort
  $script:RedisPort = $RedisPort
  $script:Secret = $Secret
  $script:IdentityPort = $IdentityPort
  $script:DocumentPort = $DocumentPort
  $script:AuditPort = $AuditPort
  $script:DisputePort = $DisputePort
  $script:GatewayPort = $GatewayPort
  $script:HostPort = $HostPort
  $script:BootPort = $BootPort
  $script:OwnerPassword = 'v3ownerpass'
  $script:HostDb = "platform_$($Tag -replace '-','_')"
  $script:IdentityDb = "identity_$($Tag -replace '-','_')"
  $script:DocumentDb = "document_$($Tag -replace '-','_')"
  $script:AuditDb = "audit_$($Tag -replace '-','_')"
  $script:DisputeDb = "dispute_$($Tag -replace '-','_')"
  $script:Container = "$Tag-pg"
  $script:RabbitContainer = "$Tag-rabbit"
  $script:RedisContainer = "$Tag-redis"
  $script:RunDir = "work/$Tag/run"
  $script:Out = if ($OutDir) { $OutDir } else { "reports/v3-microservices/$Tag" }
  New-Item -ItemType Directory -Path $script:Out -Force | Out-Null
  New-Item -ItemType Directory -Path $script:RunDir -Force | Out-Null
  $script:Log = "$script:Out/environment.log"
  $script:Processes = New-Object System.Collections.ArrayList

  Note '创建隔离 PostgreSQL 容器'
  & docker rm -f $script:Container 2>&1 | Out-Null
  & docker run -d --name $script:Container --label "audit.scope=$Tag-isolated" --shm-size=1g -e POSTGRES_PASSWORD=$script:OwnerPassword -p "127.0.0.1:$($script:DbPort):5432" postgres:16-alpine | Out-Null
  $ready = $false
  for ($i = 0; $i -lt 90; $i++) { try { Sql-Run 'postgres' 'select 1' | Out-Null; $ready = $true; break } catch { Start-Sleep -Seconds 1 } }
  if (-not $ready) { throw '隔离数据库未就绪' }
  foreach ($db in @($script:HostDb, $script:IdentityDb, $script:DocumentDb, $script:AuditDb, $script:DisputeDb)) { DbExec 'postgres' "create database $db" }
  Note '五个独立数据库已创建'

  if ($WithRabbit) {
    & docker rm -f $script:RabbitContainer 2>&1 | Out-Null
    & docker run -d --name $script:RabbitContainer --label "audit.scope=$Tag-isolated" --user 100:101 -e RABBITMQ_DEFAULT_USER='v3broker' -e RABBITMQ_DEFAULT_PASS='v3brokerpass-0123456789' -p "127.0.0.1:$($script:RabbitPort):5672" rabbitmq:4.4.2-alpine | Out-Null
    $ok = $false
    for ($i = 0; $i -lt 60; $i++) { $r = & docker exec $script:RabbitContainer rabbitmq-diagnostics -q ping 2>&1; if ($LASTEXITCODE -eq 0) { $ok = $true; break }; Start-Sleep -Seconds 2 }
    if (-not $ok) { throw '隔离 RabbitMQ 未就绪' }
    Note 'RabbitMQ 已就绪'
  }
  if ($WithRedis) {
    & docker rm -f $script:RedisContainer 2>&1 | Out-Null
    & docker run -d --name $script:RedisContainer --label "audit.scope=$Tag-isolated" -p "127.0.0.1:$($script:RedisPort):6379" redis:7 redis-server --appendonly yes --requirepass 'v3redispass' | Out-Null
    $ok = $false
    for ($i = 0; $i -lt 30; $i++) {
      try {
        $tcp = [Net.Sockets.TcpClient]::new(); $tcp.Connect('127.0.0.1', $script:RedisPort)
        $stream = $tcp.GetStream(); $stream.ReadTimeout = 2000; $stream.WriteTimeout = 2000
        $cmd = [Text.Encoding]::ASCII.GetBytes("AUTH v3redispass`r`nPING`r`n")
        $stream.Write($cmd, 0, $cmd.Length); Start-Sleep -Milliseconds 150
        $buf = New-Object byte[] 128; $n = $stream.Read($buf, 0, 128)
        $resp = [Text.Encoding]::ASCII.GetString($buf, 0, $n); $tcp.Close()
        if ($resp -match '\+PONG') { $ok = $true; break }
      } catch { }
      Start-Sleep -Seconds 1
    }
    if (-not $ok) { throw '隔离 Redis 未就绪' }
    Note 'Redis 已就绪'
  }
  return [ordered]@{
    tag = $Tag; out = $script:Out; container = $script:Container; rabbitContainer = $script:RabbitContainer; redisContainer = $script:RedisContainer
    dbPort = $script:DbPort; rabbitPort = $script:RabbitPort; redisPort = $script:RedisPort; secret = $script:Secret; ownerPassword = $script:OwnerPassword
    hostDb = $script:HostDb; identityDb = $script:IdentityDb; documentDb = $script:DocumentDb; auditDb = $script:AuditDb; disputeDb = $script:DisputeDb
    identityPort = $script:IdentityPort; documentPort = $script:DocumentPort; auditPort = $script:AuditPort; disputePort = $script:DisputePort
    gatewayPort = $script:GatewayPort; hostPort = $script:HostPort; bootPort = $script:BootPort
  }
}

# 四域 + 宿主一次性 migrator（owner + BOOTSTRAP_ONLY=true，完成后自行退出，退出码应为 0），随后创建运行账号。
function Initialize-V3Migrations {
  param([switch]$WithRabbit)
  $identity = Start-Jar 'identity-migrate' 'services/identity-service/target/identity-service-1.0.0.jar' @{
    PORT = "$script:BootPort"; IDENTITY_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:IdentityDb)"; IDENTITY_DB_USER = 'postgres'
    IDENTITY_DB_PASSWORD = $script:OwnerPassword; IDENTITY_DB_ALLOW_OWNER = 'true'; IDENTITY_FLYWAY_ENABLED = 'true'; IDENTITY_BOOTSTRAP_ONLY = 'true'
    IDENTITY_INTERNAL_SECRET = $script:Secret
  }
  if (-not (Wait-Exit $identity 180)) { throw 'identity migrator 未退出' }
  if ($identity.ExitCode -ne 0) { throw "identity migrator 退出码=$($identity.ExitCode)" }
  Note 'identity migrator 完成并退出 0'

  $document = Start-Jar 'document-migrate' 'services/document-service/target/document-service-1.0.0.jar' @{
    PORT = "$script:BootPort"; DOCUMENT_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:DocumentDb)"; DOCUMENT_DB_USER = 'postgres'
    DOCUMENT_DB_PASSWORD = $script:OwnerPassword; DOCUMENT_DB_ALLOW_OWNER = 'true'; DOCUMENT_FLYWAY_ENABLED = 'true'; DOCUMENT_BOOTSTRAP_ONLY = 'true'
    DOCUMENT_INTERNAL_SECRET = $script:Secret; DOCUMENT_MODEL_KEY = ''
  }
  if (-not (Wait-Exit $document 180)) { throw 'document migrator 未退出' }
  if ($document.ExitCode -ne 0) { throw "document migrator 退出码=$($document.ExitCode)" }
  Note 'document migrator 完成并退出 0'

  $audit = Start-Jar 'audit-migrate' 'services/audit-service/target/audit-service-1.0.0.jar' @{
    PORT = "$script:BootPort"; AUDIT_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:AuditDb)"; AUDIT_DB_USER = 'postgres'
    AUDIT_DB_PASSWORD = $script:OwnerPassword; AUDIT_FLYWAY_ENABLED = 'true'; AUDIT_BATCH_SCHEMA = 'always'; AUDIT_BOOTSTRAP_ONLY = 'true'
    AUDIT_DATABASE_ALLOW_OWNER = 'true'; AUDIT_INTERNAL_SECRET = $script:Secret; AUDIT_ROLE = 'all'
  }
  if (-not (Wait-Exit $audit 180)) { throw 'audit migrator 未退出' }
  if ($audit.ExitCode -ne 0) { throw "audit migrator 退出码=$($audit.ExitCode)" }
  Note ('audit migrator 完成并退出 0；Flyway=' + (DbScalar $script:AuditDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success"))

  $dispute = Start-Jar 'dispute-migrate' 'services/dispute-service/target/dispute-service-1.0.0.jar' @{
    PORT = "$script:BootPort"; DISPUTE_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:DisputeDb)"; DISPUTE_DB_USER = 'postgres'
    DISPUTE_DB_PASSWORD = $script:OwnerPassword; DISPUTE_FLYWAY_ENABLED = 'true'; DISPUTE_BOOTSTRAP_ONLY = 'true'
    DISPUTE_DATABASE_ALLOW_OWNER = 'true'; DISPUTE_INTERNAL_SECRET = $script:Secret
  }
  if (-not (Wait-Exit $dispute 180)) { throw 'dispute migrator 未退出' }
  if ($dispute.ExitCode -ne 0) { throw "dispute migrator 退出码=$($dispute.ExitCode)" }
  Note ('dispute migrator 完成并退出 0；Flyway=' + (DbScalar $script:DisputeDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success"))

  $host = Start-Jar 'host-migrate' 'legacy-host/target/legacy-host-1.0.0.jar' @{
    PORT = "$script:BootPort"; DATABASE_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:HostDb)?reWriteBatchedInserts=true"
    DB_USER = 'postgres'; DB_PASSWORD = $script:OwnerPassword; FLYWAY_ENABLED = 'true'; BATCH_SCHEMA_INITIALIZE = 'always'; BOOTSTRAP_ONLY = 'true'
    RUNTIME_DB_USER = 'host_runtime'; RUNTIME_DB_PASSWORD = 'host-runtime-pass'; DEEPSEEK_API_KEY = ''; SCHEDULE_ENABLED = 'false'
  }
  if (-not (Wait-Exit $host 240)) { throw 'host migrator 未退出' }
  if ($host.ExitCode -ne 0) { throw "host migrator 退出码=$($host.ExitCode)" }
  Note ('host migrator 完成并退出 0；Flyway 最新=' + (DbScalar $script:HostDb 'select version from flyway_schema_history order by installed_rank desc limit 1'))

  foreach ($spec in @(
      @('identity', $script:IdentityDb, 'identity_runtime', 'identity-runtime-pass'),
      @('document', $script:DocumentDb, 'document_runtime', 'document-runtime-pass'),
      @('audit', $script:AuditDb, 'audit_runtime', 'audit-runtime-pass'),
      @('dispute', $script:DisputeDb, 'dispute_runtime', 'dispute-runtime-pass'))) {
    $domain = $spec[0]; $db = $spec[1]; $role = $spec[2]; $pw = $spec[3]
    DbExec $db @"
do `$`$ begin
  if not exists(select 1 from pg_roles where rolname='$role') then
    create role $role login nosuperuser nobypassrls nocreatedb nocreaterole password '$pw';
  end if;
end `$`$;
revoke all on database $db from public;
grant connect on database $db to $role;
grant usage on schema public to $role;
grant select,insert,update,delete on all tables in schema public to $role;
grant usage,select on all sequences in schema public to $role;
grant execute on all functions in schema public to $role;
"@
  }
  DbExec $script:HostDb "revoke all on database $($script:HostDb) from public; grant connect on database $($script:HostDb) to host_runtime;"
  DbExec 'postgres' 'revoke all on database postgres from public'
  Note '四域运行账号与宿主运行账号权限已就绪（跨库 CONNECT 已撤销）'
}

function Start-V3Identity([System.Collections.IDictionary]$extra = @{}, [string]$Jar = '') {
  $envs = [ordered]@{
    PORT = "$script:IdentityPort"; IDENTITY_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:IdentityDb)"; IDENTITY_DB_USER = 'identity_runtime'
    IDENTITY_DB_PASSWORD = 'identity-runtime-pass'; IDENTITY_FLYWAY_ENABLED = 'false'; IDENTITY_DB_ALLOW_OWNER = 'false'; IDENTITY_BOOTSTRAP_ONLY = 'false'
    IDENTITY_INTERNAL_SECRET = $script:Secret; IDENTITY_INTERNAL_CALLERS = 'legacy-host,document,audit,dispute,gateway'
  }
  foreach ($k in $extra.Keys) { $envs[$k] = $extra[$k] }
  $p = Start-Jar 'identity' $(if ($Jar) { $Jar } else { 'services/identity-service/target/identity-service-1.0.0.jar' }) $envs
  if (-not (Wait-Http "http://127.0.0.1:$($script:IdentityPort)/actuator/health" 120)) { throw 'identity 未就绪' }
  Note 'identity health UP（identity_runtime）'
  return $p
}
function Start-V3Document([System.Collections.IDictionary]$extra = @{}, [string]$workDir = '', [string]$Jar = '') {
  $envs = [ordered]@{
    PORT = "$script:DocumentPort"; DOCUMENT_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:DocumentDb)"; DOCUMENT_DB_USER = 'document_runtime'
    DOCUMENT_DB_PASSWORD = 'document-runtime-pass'; DOCUMENT_FLYWAY_ENABLED = 'false'; DOCUMENT_DB_ALLOW_OWNER = 'false'; DOCUMENT_BOOTSTRAP_ONLY = 'false'
    DOCUMENT_INTERNAL_SECRET = $script:Secret; DOCUMENT_AUTHORITY_URL = "http://127.0.0.1:$($script:IdentityPort)"; DOCUMENT_HOST_URL = "http://127.0.0.1:$($script:HostPort)"
    DOCUMENT_WORKER_ENABLED = 'false'; DOCUMENT_MODEL_KEY = ''; DOCUMENT_ROLE = 'all'
  }
  foreach ($k in $extra.Keys) { $envs[$k] = $extra[$k] }
  $p = Start-Jar 'document' $(if ($Jar) { $Jar } else { 'services/document-service/target/document-service-1.0.0.jar' }) $envs @() $workDir
  if (-not (Wait-Http "http://127.0.0.1:$($script:DocumentPort)/actuator/health" 150)) { throw 'document 未就绪' }
  Note 'document health UP（document_runtime）'
  return $p
}
function Start-V3Audit {
  param([string]$Name = 'audit', [string]$Role = 'all', [int]$Port = 0, [string]$Mode = 'db', [System.Collections.IDictionary]$Extra = @{}, [string]$Failpoint = '', [int]$FailpointHoldMs = 0, [string]$Jar = '')
  if (-not $Port) { $Port = $script:AuditPort }
  $rabbitMode = $Mode -eq 'rabbit'
  $envs = [ordered]@{
    PORT = "$Port"; AUDIT_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:AuditDb)?reWriteBatchedInserts=true&prepareThreshold=0"; AUDIT_DB_USER = 'audit_runtime'
    AUDIT_DB_PASSWORD = 'audit-runtime-pass'; AUDIT_FLYWAY_ENABLED = 'false'; AUDIT_BATCH_SCHEMA = 'never'; AUDIT_DATABASE_ALLOW_OWNER = 'false'
    AUDIT_BOOTSTRAP_ONLY = 'false'; AUDIT_INTERNAL_SECRET = $script:Secret; AUDIT_INTERNAL_CALLERS = 'legacy-host,dispute-host'; AUDIT_ROLE = $Role
    AUDIT_DISPATCH_ENABLED = 'true'; AUDIT_PUBLISHER_ENABLED = "$rabbitMode".ToLower(); AUDIT_CONSUMER_ENABLED = "$rabbitMode".ToLower()
    AUDIT_RECONCILIATION_MODE = $Mode; AUDIT_RECOVER_ON_STARTUP = 'false'; AUDIT_SCHEDULE_ENABLED = 'false'
    RABBITMQ_HOST = '127.0.0.1'; RABBITMQ_PORT = "$($script:RabbitPort)"; RABBITMQ_USER = 'v3broker'; RABBITMQ_PASSWORD = 'v3brokerpass-0123456789'
    DOCUMENT_SERVICE_URL = "http://127.0.0.1:$($script:DocumentPort)"; DOCUMENT_EVENT_SECRET = $script:Secret
    AUDIT_FAILPOINT = $Failpoint; AUDIT_FAILPOINT_HOLD_MS = "$FailpointHoldMs"
  }
  foreach ($k in $Extra.Keys) { $envs[$k] = $Extra[$k] }
  $p = Start-Jar $Name $(if ($Jar) { $Jar } else { 'services/audit-service/target/audit-service-1.0.0.jar' }) $envs @(
    '--audit.authority.url=http://127.0.0.1:' + $script:IdentityPort,
    '--audit.document.base-url=http://127.0.0.1:' + $script:DocumentPort,
    '--audit.document.event-secret=' + $script:Secret)
  if ($Failpoint) {
    $deadline = (Get-Date).AddSeconds(60); $up = $false
    while ((Get-Date) -lt $deadline) {
      if ($p.HasExited) { break }
      try { $h = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/actuator/health" -TimeoutSec 2 -SkipHttpErrorCheck; if ($h.StatusCode -eq 200) { $up = $true; break } } catch { }
      Start-Sleep -Milliseconds 300
    }
    if ($p.HasExited) { Note "audit($Name) failpoint=$Failpoint 启动后立即停机"; return $p }
    if (-not $up) { throw "audit($Name) 未就绪" }
  } elseif (-not (Wait-Http "http://127.0.0.1:$Port/actuator/health" 120)) { throw "audit($Name) 未就绪" }
  Note "audit($Name) health UP role=$Role mode=$Mode failpoint=$Failpoint"
  return $p
}
function Start-V3Dispute([System.Collections.IDictionary]$extra = @{}, [string]$Jar = '') {
  $envs = [ordered]@{
    PORT = "$script:DisputePort"; DISPUTE_DB_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:DisputeDb)"; DISPUTE_DB_USER = 'dispute_runtime'
    DISPUTE_DB_PASSWORD = 'dispute-runtime-pass'; DISPUTE_FLYWAY_ENABLED = 'false'; DISPUTE_BOOTSTRAP_ONLY = 'false'; DISPUTE_DATABASE_ALLOW_OWNER = 'false'
    DISPUTE_INTERNAL_SECRET = $script:Secret; DISPUTE_INTERNAL_CALLERS = 'legacy-host'; DISPUTE_AUDIT_CALLER = 'dispute-host'
    IDENTITY_SERVICE_URL = "http://127.0.0.1:$($script:IdentityPort)"; AUDIT_SERVICE_URL = "http://127.0.0.1:$($script:AuditPort)"; DISPUTE_BINDING_RETRY_MS = '3000'
  }
  foreach ($k in $extra.Keys) { $envs[$k] = $extra[$k] }
  $p = Start-Jar 'dispute' $(if ($Jar) { $Jar } else { 'services/dispute-service/target/dispute-service-1.0.0.jar' }) $envs
  if (-not (Wait-Http "http://127.0.0.1:$($script:DisputePort)/actuator/health" 120)) { throw 'dispute 未就绪' }
  Note 'dispute health UP（dispute_runtime）'
  return $p
}
function Start-V3Gateway([System.Collections.IDictionary]$extra = @{}) {
  $envs = [ordered]@{
    PORT = "$script:GatewayPort"; GATEWAY_HOST_URL = "http://127.0.0.1:$($script:HostPort)"; GATEWAY_IDENTITY_URL = "http://127.0.0.1:$($script:IdentityPort)"
    GATEWAY_DOCUMENT_URL = "http://127.0.0.1:$($script:DocumentPort)"
  }
  foreach ($k in $extra.Keys) { $envs[$k] = $extra[$k] }
  $p = Start-Jar 'gateway' 'services/gateway/target/gateway-1.0.0.jar' $envs
  if (-not (Wait-Http "http://127.0.0.1:$($script:GatewayPort)/health" 90)) { throw 'gateway 未就绪' }
  $upstreams = Invoke-RestMethod "http://127.0.0.1:$($script:GatewayPort)/health/upstreams" -TimeoutSec 10
  Note ('gateway upstreams=' + ($upstreams | ConvertTo-Json -Compress))
  return $p
}
function Start-V3Host {
  param([string]$Name = 'host', [int]$Port = 0, [switch]$RemoteDisabled, [System.Collections.IDictionary]$Extra = @{}, [string[]]$Args = @('--audit.reconciliation.dispatch-enabled=false', '--audit.role=all'))
  if (-not $Port) { $Port = $script:HostPort }
  $remote = if ($RemoteDisabled) { 'false' } else { 'true' }
  $envs = [ordered]@{
    PORT = "$Port"; DATABASE_URL = "jdbc:postgresql://127.0.0.1:$($script:DbPort)/$($script:HostDb)?reWriteBatchedInserts=true"
    DB_USER = 'host_runtime'; DB_PASSWORD = 'host-runtime-pass'; FLYWAY_ENABLED = 'false'; BATCH_SCHEMA_INITIALIZE = 'never'
    SCHEDULE_ENABLED = 'false'; DEEPSEEK_API_KEY = ''; OTEL_ENABLED = 'false'
    IDENTITY_SERVICE_URL = "http://127.0.0.1:$($script:IdentityPort)"; AUDIT_INTERNAL_SECRET = $script:Secret
    AUDIT_REMOTE_ENABLED = $remote; AUDIT_SERVICE_URL = "http://127.0.0.1:$($script:AuditPort)"
    DISPUTE_REMOTE_ENABLED = $remote; DISPUTE_SERVICE_URL = "http://127.0.0.1:$($script:DisputePort)"; DISPUTE_INTERNAL_SECRET = $script:Secret
    DOCUMENT_REMOTE_ENABLED = $remote; DOCUMENT_SERVICE_URL = "http://127.0.0.1:$($script:DocumentPort)"
    RECONCILIATION_MODE = 'db'; RECONCILIATION_PUBLISHER_ENABLED = 'false'; RECONCILIATION_CONSUMER_ENABLED = 'false'
    MODEL_QUOTA_MODE = 'local'; MODEL_QUOTA_KEY_SECRET = ''
    REDIS_HOST = '127.0.0.1'; REDIS_PORT = "$($script:RedisPort)"; REDIS_PASSWORD = 'v3redispass'; REDIS_TIMEOUT = '200ms'; REDIS_CONNECT_TIMEOUT = '200ms'
  }
  foreach ($k in $Extra.Keys) { $envs[$k] = $Extra[$k] }
  $p = Start-Jar $Name 'legacy-host/target/legacy-host-1.0.0.jar' $envs $Args
  if (-not (Wait-Http "http://127.0.0.1:$Port/health" 150)) { throw "宿主($Name) 未就绪" }
  Note "宿主($Name) health UP remote=$remote port=$Port"
  return $p
}
function Cleanup-V3Harness {
  foreach ($p in $script:Processes) { Stop-Proc $p }
  foreach ($file in Get-ChildItem $script:RunDir -Filter *.pid -ErrorAction SilentlyContinue) {
    $pidText = (Get-Content $file.FullName -Raw).Trim()
    if ($pidText) { try { Stop-Process -Id ([int]$pidText) -Force -ErrorAction Stop } catch { } }
  }
  foreach ($name in @($script:Container, $script:RabbitContainer, $script:RedisContainer)) {
    if ($name) { try { & docker rm -f $name 2>&1 | Out-Null } catch { } }
  }
  Note '进程与隔离容器已清理'
}

# ---- HTTP helpers（经 gateway 的普通账号链路）----
function CsrfFrom($session, [string]$path) {
  $page = Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)$path" -WebSession $session -TimeoutSec 10
  $match = [regex]::Match($page.Content, 'name="_csrf"\s+value="([^"]+)"')
  if (-not $match.Success) { $match = [regex]::Match($page.Content, 'value="([^"]+)"\s+name="_csrf"') }
  if (-not $match.Success) { throw "未找到 CSRF 令牌：$path" }
  return $match.Groups[1].Value
}
function ApiHeaders($session) {
  $info = Invoke-RestMethod -Uri "http://127.0.0.1:$($script:GatewayPort)/api/session" -WebSession $session -TimeoutSec 10
  return @{ $info.csrfHeader = $info.csrfToken }
}
function Register-Account([string]$name, [string]$password) {
  $s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
  $t = CsrfFrom $s '/register'
  return Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)/register" -Method Post -WebSession $s -Body @{
    username = $name; password = $password; confirmPassword = $password; _csrf = $t } -SkipHttpErrorCheck -TimeoutSec 20
}
function Login-Account([string]$name, [string]$password) {
  $s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
  $t = CsrfFrom $s '/login'
  Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)/login" -Method Post -WebSession $s -Body @{
    username = $name; password = $password; _csrf = $t } -SkipHttpErrorCheck -TimeoutSec 20 | Out-Null
  return $s
}
function Invoke-Form($session, [string]$path, $form) {
  return Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)$path" -Method Post -WebSession $session -Headers (ApiHeaders $session) -Body $form -SkipHttpErrorCheck -TimeoutSec 120
}
function Invoke-Json($session, [string]$path, $obj) {
  return Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)$path" -Method Post -WebSession $session -Headers (ApiHeaders $session) -ContentType 'application/json' -Body ($obj | ConvertTo-Json -Depth 8 -Compress) -SkipHttpErrorCheck -TimeoutSec 120
}
function Get-HostPage($session, [string]$path) {
  return Invoke-WebRequest -Uri "http://127.0.0.1:$($script:GatewayPort)$path" -WebSession $session -SkipHttpErrorCheck -TimeoutSec 90
}
function Invoke-GetJson($session, [string]$path) {
  return Invoke-RestMethod -Uri "http://127.0.0.1:$($script:GatewayPort)$path" -WebSession $session -TimeoutSec 90
}
Export-ModuleMember -Function *
