# V3-06：核对隔离 Compose 环境（migrator 一次性退出、runtime 非特权账号、跨库无权限、模型关闭、端口与健康）。
# 不打印任何凭据；输出 JSON 证据。
param(
  [string]$ComposeFile = 'compose.v3.yml',
  [string]$EnvFile = 'work/v3/compose.env',
  [string]$OutFile = 'work/v3/compose-verify.json',
  [string]$GatewayUrl = 'http://127.0.0.1:18099',
  [string]$Project = 'freight-audit-v3'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
if (-not (Test-Path $EnvFile)) { throw "缺少 $EnvFile：先运行 scripts/v3/New-V3Env.ps1" }
$envMap = @{}
foreach ($line in Get-Content $EnvFile) {
  if ($line -match '^\s*([A-Za-z0-9_]+)=(.*)$') { $envMap[$Matches[1]] = $Matches[2].Trim() }
}
$compose = @('-p', $Project, '-f', $ComposeFile, '--env-file', $EnvFile)
function Compose([string[]]$rest) { & docker compose @compose @rest 2>&1 }
function PgExec([string]$sql, [string]$db = 'postgres') {
  $container = (& docker compose @compose ps -q postgres).Trim()
  if (-not $container) { throw 'postgres 容器未运行' }
  $out = & docker exec $container psql -U freight -d $db -tAc $sql 2>&1
  return ($out -join "`n").Trim()
}
$result = [ordered]@{ ok = $false; checks = [ordered]@{}; failures = @() }
function Check([string]$name, [bool]$pass, $detail) {
  $result.checks[$name] = @{ pass = $pass; detail = $detail }
  if (-not $pass) { $result.failures += $name }
}
try {
  $psJson = Compose @('ps', '-a', '--format', 'json')
  $services = @()
  foreach ($line in $psJson) { if ($line.Trim().StartsWith('{')) { $services += ($line | ConvertFrom-Json) } }
  $byService = @{}
  foreach ($s in $services) { if (-not $byService.ContainsKey($s.Service)) { $byService[$s.Service] = @() }; $byService[$s.Service] += $s }
  $migrators = @('identity-migrate', 'document-migrate', 'audit-migrate', 'dispute-migrate', 'host-migrate', 'roles-migrate')
  $migratorExit = [ordered]@{}
  foreach ($m in $migrators) {
    $list = @($byService[$m])
    $codes = @()
    foreach ($entry in $list) {
      $inspect = & docker inspect $entry.ID 2>$null | ConvertFrom-Json
      $codes += [int]$inspect[0].State.ExitCode
    }
    $migratorExit[$m] = @{ containers = $list.Count; exitCodes = $codes }
  }
  $migratorOk = ($migratorExit.Values | Where-Object { $_.containers -lt 1 -or (($_.exitCodes | Where-Object { $_ -ne 0 }).Count -gt 0) }).Count -eq 0
  Check 'migrators_exit_zero' $migratorOk $migratorExit

  $runtime = @('identity', 'document', 'audit', 'dispute', 'legacy-host', 'gateway')
  $runtimeState = [ordered]@{}
  foreach ($r in $runtime) {
    $list = @($byService[$r])
    $state = if ($list.Count -eq 1) { $list[0].State } else { 'missing' }
    $health = if ($list.Count -eq 1) { $list[0].Health } else { '' }
    $runtimeState[$r] = @{ state = $state; health = $health; id = if ($list.Count -eq 1) { $list[0].ID } else { '' } }
  }
  $runtimeOk = ($runtimeState.Values | Where-Object { $_.state -ne 'running' -or $_.health -ne 'healthy' }).Count -eq 0
  Check 'runtime_running_healthy' $runtimeOk $runtimeState

  $roles = @(
    @{ role = 'identity_runtime'; db = 'identity' }, @{ role = 'document_runtime'; db = 'document' },
    @{ role = 'audit_runtime'; db = 'audit' }, @{ role = 'dispute_runtime'; db = 'dispute' },
    @{ role = 'host_runtime'; db = 'platform' })
  $dbs = @('identity', 'document', 'audit', 'dispute', 'platform')
  $roleChecks = [ordered]@{}
  foreach ($r in $roles) {
    $attrs = PgExec "select rolsuper||','||rolbypassrls||','||rolcreatedb||','||rolcreaterole||','||rolcanlogin from pg_roles where rolname='$($r.role)'"
    $owned = PgExec "select count(*) from pg_tables where schemaname='public' and tableowner='$($r.role)'" $r.db
    $dml = PgExec "select count(*) from pg_tables where schemaname='public' and has_table_privilege('$($r.role)', quote_ident(schemaname)||'.'||quote_ident(tablename), 'INSERT')" $r.db
    $create = PgExec "select has_schema_privilege('$($r.role)','public','CREATE')" $r.db
    $cross = [ordered]@{}
    foreach ($d in $dbs) {
      if ($d -eq $r.db) { continue }
      $cross[$d] = PgExec "select has_database_privilege('$($r.role)','$d','CONNECT')"
    }
    $roleChecks[$r.role] = @{ attrs = $attrs; ownedTables = $owned; ownDbDmlTables = $dml; canCreate = $create; crossConnect = $cross }
  }
  $roleOk = $true
  foreach ($entry in $roleChecks.GetEnumerator()) {
    $v = $entry.Value
    if ($v.attrs -ne 'false,false,false,false,true') { $roleOk = $false }
    if ($v.ownedTables -ne '0') { $roleOk = $false }
    if ([int]$v.ownDbDmlTables -lt 1) { $roleOk = $false }
    if ($v.canCreate -ne 'f') { $roleOk = $false }
    foreach ($c in $v.crossConnect.Values) { if ($c -ne 'f') { $roleOk = $false } }
  }
  Check 'runtime_roles_least_privilege' $roleOk $roleChecks

  $identityFnHost = PgExec "select count(*) from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='public' and (p.proname ilike '%identity%' or p.proname ilike '%login%' or p.proname ilike '%session%') and has_function_privilege('host_runtime', p.oid, 'EXECUTE')" 'platform'
  Check 'host_runtime_no_identity_functions' ($identityFnHost -eq '0') @{ executableIdentityFunctions = $identityFnHost }

  # 以运行账号直连他域库必须被拒绝（真实连接断言，不只看目录权限）。
  $pgContainer = (& docker compose @compose ps -q postgres).Trim()
  $crossDenied = [ordered]@{}
  $pairs = @(@('identity_runtime', 'identity', 'document'), @('document_runtime', 'document', 'audit'), @('audit_runtime', 'audit', 'dispute'), @('dispute_runtime', 'dispute', 'identity'), @('host_runtime', 'platform', 'audit'))
  foreach ($p in $pairs) {
    $role = $p[0]; $ownDb = $p[1]; $other = $p[2]
    $pw = if ($role -eq 'host_runtime') { $envMap['V3_HOST_RUNTIME_PASSWORD'] } elseif ($role -eq 'identity_runtime') { $envMap['V3_IDENTITY_RUNTIME_PASSWORD'] } elseif ($role -eq 'document_runtime') { $envMap['V3_DOCUMENT_RUNTIME_PASSWORD'] } elseif ($role -eq 'audit_runtime') { $envMap['V3_AUDIT_RUNTIME_PASSWORD'] } else { $envMap['V3_DISPUTE_RUNTIME_PASSWORD'] }
    $own = & docker exec -e "PGPASSWORD=$pw" $pgContainer psql -h 127.0.0.1 -U $role -d $ownDb -tAc 'select 1' 2>&1
    $denied = & docker exec -e "PGPASSWORD=$pw" $pgContainer psql -h 127.0.0.1 -U $role -d $other -tAc 'select 1' 2>&1
    $ownOk = (($own -join ' ') -match '^\s*1\s*$')
    $deniedOk = -not (($denied -join ' ') -match '^\s*1\s*$')
    $crossDenied[$role] = @{ ownDb = $ownOk; crossDb = $other; crossDenied = $deniedOk; crossMessage = (($denied | Select-Object -First 1) -replace '\s+', ' ') }
  }
  Check 'runtime_real_connection_boundary' (($crossDenied.Values | Where-Object { -not ($_.ownDb -and $_.crossDenied) }).Count -eq 0) $crossDenied

  $model = [ordered]@{}
  foreach ($pair in @(@('legacy-host', 'DEEPSEEK_API_KEY'), @('document', 'DOCUMENT_MODEL_KEY'))) {
    $svc = $pair[0]; $key = $pair[1]
    $id = $runtimeState[$svc].id
    $envs = @((& docker inspect $id | ConvertFrom-Json)[0].Config.Env)
    $value = ($envs | Where-Object { $_ -like "$key=*" } | Select-Object -First 1)
    $empty = ($null -eq $value) -or ($value -eq "$key=")
    $model[$svc] = @{ key = $key; empty = $empty }
  }
  Check 'model_disabled_empty_keys' (($model.Values | Where-Object { -not $_.empty }).Count -eq 0) $model

  $ports = [ordered]@{}
  $portOk = $true
  foreach ($svc in @('gateway', 'postgres', 'rabbitmq', 'redis', 'legacy-host', 'identity', 'document', 'audit', 'dispute')) {
    $id = if ($runtimeState.Contains($svc)) { $runtimeState[$svc].id } else { (& docker compose @compose ps -q $svc).Trim() }
    if (-not $id) { continue }
    $info = (& docker inspect $id | ConvertFrom-Json)[0]
    $bindings = @($info.NetworkSettings.Ports.PSObject.Properties | ForEach-Object { $_.Value } | Where-Object { $_ })
    $mapped = @($bindings | ForEach-Object { "$($_.HostIp):$($_.HostPort)" })
    $ports[$svc] = $mapped
    foreach ($m in $mapped) {
      if ($m -match ':(8086|8087)$') { $portOk = $false }
    }
  }
  Check 'ports_isolated_no_user_instances' ($portOk -and ($ports['gateway'] -match '127\.0\.0\.1:18099')) $ports

  $health = $null; $upstreams = $null
  try { $health = (Invoke-WebRequest -Uri "$GatewayUrl/health" -UseBasicParsing -TimeoutSec 5).Content } catch { $health = "error: $($_.Exception.Message)" }
  try { $upstreams = (Invoke-WebRequest -Uri "$GatewayUrl/health/upstreams" -UseBasicParsing -TimeoutSec 5).Content } catch { $upstreams = "error: $($_.Exception.Message)" }
  $healthOk = ($health -match '"status"\s*:\s*"UP"') -or ($health -match 'UP')
  $upstreamOk = ($upstreams -notmatch 'error:') -and ($upstreams -notmatch '"up"\s*:\s*false')
  Check 'gateway_health' $healthOk @{ body = $health }
  Check 'gateway_upstreams' $upstreamOk @{ body = $upstreams }
} catch {
  $result.failures += ("exception: " + $_.Exception.Message)
}
$result.ok = ($result.failures.Count -eq 0)
$json = $result | ConvertTo-Json -Depth 8
Set-Content -LiteralPath $OutFile -Value $json -Encoding utf8NoBOM
Write-Host ("COMPOSE_VERIFY ok=$($result.ok) checks=$($result.checks.Count) failures=$($result.failures -join ',') out=$OutFile")
if (-not $result.ok) { exit 1 }
