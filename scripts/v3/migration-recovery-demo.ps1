# V3-06-04 交付演示：从 V3-00 冻结源库到四域迁移、FreshDB、跨库引用/单写切换、数据与原件核对、
# 迁移后新事实备份恢复与回退演练。仅在本次创建的隔离容器/进程上运行，结束清理。
param(
  [string]$Stamp = '',
  [string]$OutDir = '',
  [switch]$Keep,
  [string]$SourceDump = 'reports/v3-microservices/V3-00/C/20261226T060401Z/db/restore/audit_r4_preview.dump',
  [string]$SyntheticDir = 'work/v3/synthetic'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location -LiteralPath $root
Import-Module (Join-Path $root 'scripts/v3/V3Harness.psm1') -Force
if (-not $Stamp) { $Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ') }
if (-not $OutDir) { $OutDir = "reports/v3-microservices/V3-06/B/$Stamp/04" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$summary = [ordered]@{
  ok = $false; stamp = $Stamp; checks = [ordered]@{}; failures = @(); sourceDump = $SourceDump
  reconciliation = [ordered]@{}; crossRefs = [ordered]@{}; newFacts = [ordered]@{}; backupRestore = [ordered]@{}; rollback = [ordered]@{}
}
function Save-Summary { $summary | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath "$OutDir/summary.json" -Encoding utf8NoBOM }
function Assert-That($condition, [string]$message) { if (-not $condition) { $summary.failures += $message; throw $message } }
function Check([string]$name, [bool]$pass, $detail) { $summary.checks[$name] = @{ pass = $pass; detail = $detail }; if (-not $pass) { $summary.failures += $name } }
function Sha256File([string]$path) {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try { $stream = [System.IO.File]::OpenRead((Resolve-Path -LiteralPath $path)); try { return ([Convert]::ToHexString($sha.ComputeHash($stream))).ToLowerInvariant() } finally { $stream.Dispose() } } finally { $sha.Dispose() }
}
function Revoke-HostDomainWrites {
  DbExec $script:HostDb @"
do `$`$ declare r record; begin
  for r in select tablename from pg_tables where schemaname='public' and tablename not in ('audit_event','audit_alert') loop
    execute format('revoke insert,update,delete on public.%I from host_runtime', r.tablename);
  end loop;
end `$`$;
revoke update on all sequences in schema public from host_runtime;
grant usage on sequence public.audit_event_id_seq to host_runtime;
"@
}
function PgDump([string]$db, [string]$file) {
  $dir = (Resolve-Path (Split-Path -Parent $file)).Path
  $leaf = Split-Path -Leaf $file
  for ($attempt = 0; $attempt -lt 3; $attempt++) {
    Remove-Item -LiteralPath $file -ErrorAction SilentlyContinue
    & docker run --rm --network "container:$($script:Container)" -v "${dir}:/backup" -e "PGPASSWORD=$($script:OwnerPassword)" postgres:16-alpine pg_dump -h 127.0.0.1 -p 5432 -U postgres -Fc -d $db -f "/backup/$leaf" | Out-Null
    if ($LASTEXITCODE -eq 0 -and (Test-Path -LiteralPath $file) -and (Get-Item -LiteralPath $file).Length -gt 0) { return }
    Start-Sleep -Milliseconds 600
  }
  throw "pg_dump $db 失败"
}
function PgRestore([string]$db, [string]$file) {
  $dir = (Resolve-Path (Split-Path -Parent $file)).Path
  $leaf = Split-Path -Leaf $file
  for ($attempt = 0; $attempt -lt 3; $attempt++) {
    & docker run --rm --network "container:$($script:Container)" -v "${dir}:/backup" -e "PGPASSWORD=$($script:OwnerPassword)" postgres:16-alpine sh -c "dropdb -h 127.0.0.1 -p 5432 -U postgres --if-exists $db && createdb -h 127.0.0.1 -p 5432 -U postgres $db && pg_restore -h 127.0.0.1 -p 5432 -U postgres -d $db --no-owner --no-privileges /backup/$leaf" | Out-Null
    if ($LASTEXITCODE -eq 0) { return }
    Start-Sleep -Milliseconds 600
  }
  throw "pg_restore $db 失败"
}
function Initialize-ForeignMirror([string]$db, [string]$sourceDb = 'source_00', [string]$server = 'source_00', [string]$schema = 'src') {
  # 源库存在跨域函数与生成列，import foreign schema 会因目标库缺少源函数而失败；
  # 这里按源列类型显式建只读外部表（排除生成列）。
  Sql-Run $db @"
create extension if not exists postgres_fdw;
create extension if not exists dblink;
drop server if exists $server cascade;
create server $server foreign data wrapper postgres_fdw options (host '127.0.0.1', port '5432', dbname '$sourceDb');
create user mapping for postgres server $server options (user 'postgres', password '$($script:OwnerPassword)');
drop schema if exists $schema cascade;
create schema $schema;
"@ | Out-Null
  $conn = "host=127.0.0.1 port=5432 dbname=$sourceDb user=postgres password=$($script:OwnerPassword)"
  $remoteSql = "select c.table_name||'|'||c.column_name||'|'||format_type(a.atttypid,a.atttypmod) from information_schema.columns c join pg_class k on k.relname=c.table_name and k.relkind='r' join pg_namespace n on n.oid=k.relnamespace and n.nspname='public' join pg_attribute a on a.attrelid=k.oid and a.attname=c.column_name and not a.attisdropped where c.table_schema='public' and c.is_generated='NEVER' order by c.table_name,c.ordinal_position"
  $remoteSqlEsc = $remoteSql -replace "'", "''"
  $sourceRows = Sql-Run $db "select line from dblink('$conn','$remoteSqlEsc') as x(line text)"
  $foreign = @{}
  foreach ($line in ($sourceRows -split "`r?`n")) {
    if (-not $line) { continue }
    $parts = $line -split '\|', 3
    if ($parts.Length -lt 3) { continue }
    $table = $parts[0]; $column = $parts[1]; $type = $parts[2]
    if (-not $foreign.ContainsKey($table)) { $foreign[$table] = New-Object System.Collections.ArrayList }
    [void]$foreign[$table].Add(('"' + $column + '" ' + $type))
  }
  $statements = New-Object System.Collections.ArrayList
  foreach ($table in ($foreign.Keys | Sort-Object)) {
    $cols = $foreign[$table] -join ', '
    [void]$statements.Add("create foreign table $schema.`"$table`"($cols) server $server options (schema_name 'public', table_name '$table');")
  }
  $ddl = "begin;`n" + ($statements -join "`n") + "`ncommit;"
  $file = Join-Path $OutDir ("mirror-$server-$db.sql")
  Set-Content -LiteralPath $file -Value $ddl -Encoding utf8NoBOM
  Sql-Run $db "@$file" | Out-Null
  return $foreign
}
function Copy-DomainTables([string]$db, [string[]]$tables, [string]$sourceDb = 'source_00') {
  $foreign = Initialize-ForeignMirror $db $sourceDb
  $list = ($tables | ForEach-Object { "'$_'" }) -join ','
  $sql = @"
begin;
set local session_replication_role = replica;
do `$`$
declare r record; cols text;
begin
  for r in select c.relname as table_name from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='src' and c.relkind='f' and c.relname = any(array[$list]) loop
    if exists(select 1 from information_schema.tables where table_schema='public' and table_name=r.table_name) then
      select string_agg(quote_ident(t.column_name), ',') into cols
      from information_schema.columns t
      where t.table_schema='public' and t.table_name=r.table_name and t.is_generated='NEVER'
        and exists(select 1 from information_schema.columns s where s.table_schema='src' and s.table_name=r.table_name and s.column_name=t.column_name);
      if cols is not null then
        execute format('insert into public.%I(%s) select %s from src.%I on conflict do nothing', r.table_name, cols, cols, r.table_name);
      end if;
    end if;
  end loop;
end `$`$;
commit;
"@
  $file = Join-Path $OutDir ("copy-$db.sql")
  Set-Content -LiteralPath $file -Value $sql -Encoding utf8NoBOM
  Sql-Run $db "@$file" | Out-Null
}

$ctx = $null
$started = @{}
try {
  $ctx = Initialize-V3Harness -Stamp 'v3-06-04' -OutDir $OutDir -Tag 'v3-06-04' -DbPort 55464 -RabbitPort 56864 -RedisPort 56464 `
    -IdentityPort 8268 -DocumentPort 8267 -AuditPort 8265 -DisputePort 8264 -GatewayPort 8269 -HostPort 8260 -BootPort 8261
  $gw = "http://127.0.0.1:$($ctx.gatewayPort)"
  $script:Container = $ctx.container; $script:DbPort = $ctx.dbPort; $script:OwnerPassword = $ctx.ownerPassword
  $script:IdentityDb = $ctx.identityDb; $script:DocumentDb = $ctx.documentDb; $script:AuditDb = $ctx.auditDb
  $script:DisputeDb = $ctx.disputeDb; $script:HostDb = $ctx.hostDb
  Note '1) 恢复 V3-00 冻结源库'
  & docker cp $SourceDump "${script:Container}:/tmp/source_00.dump" | Out-Null
  & docker exec $script:Container createdb -U postgres source_00 | Out-Null
  $restoreOut = & docker exec $script:Container pg_restore -U postgres -d source_00 --no-owner --no-privileges /tmp/source_00.dump 2>&1
  $restoreErr = @($restoreOut | Where-Object { $_ -match 'error' })
  Check 'source_00_restored' ($restoreErr.Count -eq 0) @{ errors = $restoreErr.Count; dumpSha256 = (Sha256File $SourceDump); dumpBytes = (Get-Item $SourceDump).Length }
  $sourceCounts = [ordered]@{}
  foreach ($t in @('app_user', 'organization', 'membership', 'invitation', 'source_document', 'tariff_candidate', 'tariff_rate_attachment', 'tariff_rate_row', 'tariff_rate_mapping', 'document_task', 'tariff_version', 'tariff_field_review', 'dataset', 'audit_run', 'shipment_result', 'charge_line', 'charge_revision', 'charge_assessment', 'charge_adjustment', 'expected_charge', 'charge_finding', 'parcel_shipment', 'parcel_shipment_revision', 'carrier_statement', 'input_charge', 'dispute_case', 'confirmed_difference', 'case_allocation', 'carrier_decision', 'refund_entry', 'audit_alert', 'audit_event', 'bill_candidate', 'bill_candidate_line')) {
    $sourceCounts[$t] = [int](Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword "select count(*) from $t")
  }
  $summary.sourceCounts = $sourceCounts
  Note ("源库行数：" + (($sourceCounts.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))

  Note '2) FreshDB：四域 + 宿主独立 Flyway 迁移与一次性 migrator 退出'
  Initialize-V3Migrations
  $flyway = [ordered]@{
    identity = (DbScalar $script:IdentityDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success")
    document = (DbScalar $script:DocumentDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success")
    audit = (DbScalar $script:AuditDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success")
    dispute = (DbScalar $script:DisputeDb "select string_agg(version,',' order by installed_rank) from flyway_schema_history where success")
    platform = (DbScalar $script:HostDb 'select version from flyway_schema_history order by installed_rank desc limit 1')
  }
  Check 'fresh_migrations' ($flyway.identity -eq '1' -and $flyway.document -match '^1,2,3,4$' -and $flyway.audit -match '^1,2,3,4$' -and $flyway.dispute -match '^1,2,3$' -and $flyway.platform -eq '51') $flyway

  Note '3) 四域数据复制（postgres_fdw 只读源库）'
  Copy-DomainTables $script:IdentityDb @('app_user', 'organization', 'membership', 'invitation')
  Copy-DomainTables $script:DocumentDb @('extraction', 'tariff_candidate', 'tariff_candidate_page', 'tariff_candidate_block', 'source_document', 'document_task', 'document_task_image', 'document_task_directory', 'tariff_rate_attachment', 'tariff_rate_row', 'audit_quota_day')
  # bill_candidate：document 侧只保留信封完整行（task_id 与 candidate_id 非空）；人工复核行归 audit.bill_review。
  Initialize-ForeignMirror $script:DocumentDb | Out-Null
  $billCopy = @"
begin;
set local session_replication_role = replica;
insert into bill_candidate(space,id,task_id,candidate_id,source_document_id,source_kind,filled_by,filled_at)
select space,id,task_id,candidate_id,source_document_id,source_kind,filled_by,filled_at from src.bill_candidate
where task_id is not null and candidate_id is not null on conflict do nothing;
commit;
"@
  Set-Content -LiteralPath "$OutDir/copy-document-bill.sql" -Value $billCopy -Encoding utf8NoBOM
  Sql-Run $script:DocumentDb "@$OutDir/copy-document-bill.sql" | Out-Null
  $billExcluded = [int](Sql-Run $script:DocumentDb "select count(*) from src.bill_candidate where task_id is null or candidate_id is null")

  Copy-DomainTables $script:AuditDb @('dataset', 'carrier', 'tariff_version', 'tariff_field_review', 'tariff_rate_mapping', 'parcel_input_revision', 'parcel_shipment', 'parcel_shipment_revision', 'carrier_statement', 'input_charge', 'charge_duplicate_review', 'expected_charge', 'charge_finding', 'charge_line', 'charge_revision', 'charge_assessment', 'audit_run', 'audit_run_directory', 'audit_schedule_directory', 'shipment_result', 'audit_alert')
  Initialize-ForeignMirror $script:AuditDb | Out-Null
  $auditExtra = @"
begin;
set local session_replication_role = replica;
-- 源 charge_adjustment 缺少 V1 的 created_by 列，以 resolved_by 回填。
insert into charge_adjustment(id,space,source_revision_id,target_revision_id,state,amount,reference_line,kind,target_kind,shipment_id,currency,reason,version,reference_statement,resolved_by,resolved_at,created_by)
select id,space,source_revision_id,target_revision_id,state,null,reference_line,kind,target_kind,shipment_id,currency,reason,version,reference_statement,resolved_by,resolved_at,coalesce(resolved_by,'migration')
from src.charge_adjustment on conflict do nothing;
-- 候选引用投影（合同与账单）
insert into tariff_candidate_ref(space,id,purpose,source_kind,parse_status,source_hash,extraction_version,received_at,updated_at)
select distinct v.space,v.candidate_id,'CONTRACT',coalesce(c.source_kind,'PDF'),coalesce(c.parse_status,'LEGACY'),coalesce(c.source_hash,repeat('0',64)),'',coalesce(c.created_at,now()),coalesce(c.created_at,now())
from src.tariff_version v left join src.tariff_candidate c on c.id=v.candidate_id and c.space=v.space
where v.candidate_id is not null
on conflict(space,id) do nothing;
insert into tariff_candidate_ref(space,id,purpose,source_kind,parse_status,source_hash,extraction_version,received_at,updated_at)
select distinct b.space,b.candidate_id,'BILL',coalesce(c.source_kind,'PDF'),coalesce(c.parse_status,'LEGACY'),coalesce(c.source_hash,repeat('0',64)),'',coalesce(c.created_at,now()),coalesce(c.created_at,now())
from src.bill_candidate b left join src.tariff_candidate c on c.id=b.candidate_id and c.space=b.space
where b.candidate_id is not null and not exists(select 1 from tariff_candidate_ref r where r.space=b.space and r.id=b.candidate_id)
on conflict(space,id) do nothing;
-- 合同版本-费率附件归属（替代原跨域 FK）
insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256,created_at)
select a.space,a.version_id,a.id,a.sha256,a.created_at
from src.tariff_rate_attachment a join tariff_version v on v.id=a.version_id and v.space=a.space
on conflict do nothing;
-- 账单复核（信封 + 人工录入行）
insert into bill_review(space,id,candidate_id,task_id,source_document_id,source_kind,carrier,contract_number,statement_number,status,filled_by,filled_at,confirmed_by,confirmed_at,input_revision_id)
select space,id,candidate_id,task_id,source_document_id,source_kind,carrier,contract_number,statement_number,status,filled_by,filled_at,confirmed_by,confirmed_at,input_revision_id
from src.bill_candidate on conflict do nothing;
insert into bill_review_line(space,bill_id,line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note)
select space,bill_id,line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note
from src.bill_candidate_line on conflict do nothing;
commit;
"@
  Set-Content -LiteralPath "$OutDir/copy-audit-extra.sql" -Value $auditExtra -Encoding utf8NoBOM
  Sql-Run $script:AuditDb "@$OutDir/copy-audit-extra.sql" | Out-Null

  Initialize-ForeignMirror $script:DisputeDb | Out-Null
  $disputeCopy = @"
begin;
set local session_replication_role = replica;
insert into dispute_case(id,run_id,tracking_id,status,version,draft,draft_by,returned_reason,approved_by,updated_at,
 space,case_source,currency,claim_amount,title,created_by,tracking_snapshot,submitted_by,submitted_at,approved_at,
 registered_at,registered_reference,closed_at,close_reason,reopened_at,reopen_reason,
 requested_amount,requested_currency,origin,migration_batch)
select s.id,s.run_id,s.tracking_id,s.status,s.version,s.draft,s.draft_by,s.returned_reason,s.approved_by,s.updated_at,
 s.space,s.case_source,s.currency,s.claim_amount,s.title,s.created_by,s.tracking_snapshot,s.submitted_by,
 s.submitted_at,s.approved_at,s.registered_at,s.registered_reference,s.closed_at,s.close_reason,s.reopened_at,
 s.reopen_reason,
 case when s.case_source='LEGACY' then r.recoverable else null end,
 case when s.case_source='LEGACY' then coalesce(s.currency,r.currency) else null end,
 'MIGRATED','$Stamp'
from src.dispute_case s
left join src.shipment_result r on r.run_id=s.run_id and r.tracking_id=s.tracking_id
on conflict (id) do nothing;
insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version,reason,
 assessment_id,confirmed_by,confirmed_at,source_unresolved,origin,migration_batch)
select d.id,d.space,d.charge_line_id,d.obligation_key,d.currency,d.confirmed_amount,d.version,d.reason,
 d.assessment_id,d.confirmed_by,d.confirmed_at,true,'MIGRATED','$Stamp'
from src.confirmed_difference d on conflict (id) do nothing;
insert into case_allocation(id,space,case_id,difference_id,amount,state,created_at)
select a.id,a.space,a.case_id,a.difference_id,a.amount,a.state,a.created_at from src.case_allocation a on conflict (id) do nothing;
insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor,created_at)
select d.case_id,d.space,d.reference,d.accepted,d.rejected,d.reason,d.actor,d.created_at from src.carrier_decision d on conflict (case_id) do nothing;
insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note,created_at)
select e.id,e.space,e.case_id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at from src.refund_entry e on conflict (id) do nothing;
insert into claim_registration(space,fingerprint,case_id)
select k.space,k.fingerprint,k.case_id from src.claim_registration k on conflict (space,fingerprint) do nothing;
insert into legacy_case_mapping(space,case_id,source,original_status,original_version,initial_state,needs_evidence,migrated_at)
select m.space,m.case_id,m.source,m.original_status,m.original_version,m.initial_state,m.needs_evidence,m.migrated_at
from src.legacy_case_mapping m on conflict (space,case_id) do nothing;
commit;
"@
  Set-Content -LiteralPath "$OutDir/copy-dispute.sql" -Value $disputeCopy -Encoding utf8NoBOM
  Sql-Run $script:DisputeDb "@$OutDir/copy-dispute.sql" | Out-Null

  # 历史多域 audit_event 保留在过渡宿主 platform（只读历史），域内本地 audit_event 由新写入产生。
  Initialize-ForeignMirror $script:HostDb | Out-Null
  $eventCopy = @"
begin;
set local session_replication_role = replica;
insert into audit_event(id,actor,action,resource_id,detail,created_at,space)
select id,actor,action,resource_id,detail,created_at,space from src.audit_event on conflict (id) do nothing;
select setval(pg_get_serial_sequence('audit_event','id'), coalesce((select max(id) from audit_event),1));
commit;
"@
  Set-Content -LiteralPath "$OutDir/copy-host-events.sql" -Value $eventCopy -Encoding utf8NoBOM
  Sql-Run $script:HostDb "@$OutDir/copy-host-events.sql" | Out-Null

  Note '4) 数据与原件核对'
  $tableMap = @(
    @('app_user', $script:IdentityDb, 'app_user'), @('organization', $script:IdentityDb, 'organization'),
    @('membership', $script:IdentityDb, 'membership'), @('invitation', $script:IdentityDb, 'invitation'),
    @('source_document', $script:DocumentDb, 'source_document'), @('tariff_candidate', $script:DocumentDb, 'tariff_candidate'),
    @('tariff_candidate_page', $script:DocumentDb, 'tariff_candidate_page'), @('tariff_candidate_block', $script:DocumentDb, 'tariff_candidate_block'),
    @('document_task', $script:DocumentDb, 'document_task'), @('document_task_image', $script:DocumentDb, 'document_task_image'),
    @('document_task_directory', $script:DocumentDb, 'document_task_directory'), @('tariff_rate_attachment', $script:DocumentDb, 'tariff_rate_attachment'),
    @('tariff_rate_row', $script:DocumentDb, 'tariff_rate_row'),
    @('dataset', $script:AuditDb, 'dataset'), @('tariff_version', $script:AuditDb, 'tariff_version'),
    @('tariff_field_review', $script:AuditDb, 'tariff_field_review'), @('tariff_rate_mapping', $script:AuditDb, 'tariff_rate_mapping'),
    @('parcel_input_revision', $script:AuditDb, 'parcel_input_revision'), @('parcel_shipment', $script:AuditDb, 'parcel_shipment'),
    @('parcel_shipment_revision', $script:AuditDb, 'parcel_shipment_revision'), @('carrier_statement', $script:AuditDb, 'carrier_statement'),
    @('input_charge', $script:AuditDb, 'input_charge'), @('charge_duplicate_review', $script:AuditDb, 'charge_duplicate_review'),
    @('expected_charge', $script:AuditDb, 'expected_charge'), @('charge_finding', $script:AuditDb, 'charge_finding'),
    @('charge_line', $script:AuditDb, 'charge_line'), @('charge_revision', $script:AuditDb, 'charge_revision'),
    @('charge_assessment', $script:AuditDb, 'charge_assessment'), @('charge_adjustment', $script:AuditDb, 'charge_adjustment'),
    @('audit_run', $script:AuditDb, 'audit_run'), @('shipment_result', $script:AuditDb, 'shipment_result'),
    @('audit_alert', $script:AuditDb, 'audit_alert'), @('bill_candidate', $script:AuditDb, 'bill_review'),
    @('bill_candidate_line', $script:AuditDb, 'bill_review_line'),
    @('dispute_case', $script:DisputeDb, 'dispute_case'), @('confirmed_difference', $script:DisputeDb, 'confirmed_difference'),
    @('case_allocation', $script:DisputeDb, 'case_allocation'), @('carrier_decision', $script:DisputeDb, 'carrier_decision'),
    @('refund_entry', $script:DisputeDb, 'refund_entry'), @('claim_registration', $script:DisputeDb, 'claim_registration'),
    @('legacy_case_mapping', $script:DisputeDb, 'legacy_case_mapping')
  )
  $countDiffs = @()
  $countPairs = [ordered]@{}
  foreach ($m in $tableMap) {
    $srcCount = [int](Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword "select count(*) from $($m[0])")
    $dstCount = [int](Sql-Run $m[1] "select count(*) from $($m[2])")
    $countPairs["$($m[0])->$($m[2])"] = "$srcCount/$dstCount"
    if ($srcCount -ne $dstCount) { $countDiffs += "$($m[0])->$($m[2]) src=$srcCount dst=$dstCount" }
  }
  $summary.reconciliation.tableCounts = $countPairs
  $summary.reconciliation.billCandidateDocumentExcluded = $billExcluded
  $summary.reconciliation.tableCountMismatches = $countDiffs
  Check 'row_counts_match' ($countDiffs.Count -eq 0) @{ mismatches = $countDiffs; pairs = $countPairs.Count; billExcludedLegacyEnvelope = $billExcluded }
  $eventCount = [int](Sql-Run $script:HostDb 'select count(*) from audit_event')
  $sourceEventCount = [int](Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword 'select count(*) from audit_event')
  Check 'historical_events_preserved_in_host' ($eventCount -eq $sourceEventCount) @{ source = $sourceEventCount; platform = $eventCount }

  $identitySrc = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword "select count(*)||'|'||md5(string_agg(username||':'||coalesce(password_hash,'')||':'||coalesce(role,'')||':'||coalesce(enabled::text,'')||':'||coalesce(space,''),',' order by username)) from app_user"
  $identityDst = Sql-Run $script:IdentityDb "select count(*)||'|'||md5(string_agg(username||':'||coalesce(password_hash,'')||':'||coalesce(role,'')||':'||coalesce(enabled::text,'')||':'||coalesce(space,''),',' order by username)) from app_user"
  Check 'identity_rows_hash_match' ($identitySrc -eq $identityDst) @{ source = $identitySrc; target = $identityDst }

  $bytesSql = @{
    source_document = "select count(*)||'|'||coalesce(sum(octet_length(content)),0)||'|'||encode(sha256(convert_to(coalesce(string_agg(encode(sha256(content),'hex'),',' order by id),''),'UTF8')),'hex') from source_document where content is not null"
    extraction = "select count(*)||'|'||coalesce(sum(octet_length(raw_bytes)),0)||'|'||encode(sha256(convert_to(coalesce(string_agg(encode(sha256(raw_bytes),'hex'),',' order by id),''),'UTF8')),'hex') from extraction where raw_bytes is not null"
    tariff_candidate_page = "select count(*)||'|'||coalesce(sum(octet_length(image)),0)||'|'||encode(sha256(convert_to(coalesce(string_agg(encode(sha256(image),'hex'),',' order by space,candidate_id,page_number),''),'UTF8')),'hex') from tariff_candidate_page where image is not null"
    tariff_candidate_block = "select count(*)||'|'||coalesce(sum(octet_length(image)),0)||'|'||encode(sha256(convert_to(coalesce(string_agg(encode(sha256(image),'hex'),',' order by space,candidate_id,block_number),''),'UTF8')),'hex') from tariff_candidate_block where image is not null"
  }
  $candidateBytesSql = "select count(*)||'|'||coalesce(sum(octet_length(source_bytes)),0)||'|'||encode(sha256(convert_to(coalesce(string_agg(encode(sha256(source_bytes),'hex'),',' order by id),''),'UTF8')),'hex') from tariff_candidate where source_bytes is not null"
  $bytesPairs = [ordered]@{}
  $bytesOk = $true
  foreach ($k in @('source_document', 'extraction', 'tariff_candidate_block')) {
    $srcVal = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword $bytesSql[$k]
    $dstVal = Sql-Run $script:DocumentDb $bytesSql[$k]
    $bytesPairs[$k] = @{ source = $srcVal; target = $dstVal; equal = ($srcVal -eq $dstVal) }
    if ($srcVal -ne $dstVal) { $bytesOk = $false }
  }
  foreach ($k in @('tariff_candidate_page')) {
    $srcVal = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword $bytesSql[$k]
    $dstVal = Sql-Run $script:DocumentDb $bytesSql[$k]
    $bytesPairs[$k] = @{ source = $srcVal; target = $dstVal; equal = ($srcVal -eq $dstVal) }
    if ($srcVal -ne $dstVal) { $bytesOk = $false }
  }
  $candSrc = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword $candidateBytesSql
  $candDst = Sql-Run $script:DocumentDb $candidateBytesSql
  $bytesPairs['tariff_candidate_source_bytes'] = @{ source = $candSrc; target = $candDst; equal = ($candSrc -eq $candDst) }
  if ($candSrc -ne $candDst) { $bytesOk = $false }
  $summary.reconciliation.originals = $bytesPairs
  Check 'originals_bytes_sha_match' $bytesOk $bytesPairs

  $moneyPairs = [ordered]@{}
  $moneyOk = $true
  $auditMoney = @(
    @('charge_revision_amount', "select count(*)||'|'||coalesce(sum(original_amount),0) from charge_revision"),
    @('charge_assessment_difference', "select count(*)||'|'||coalesce(sum(difference),0) from charge_assessment"),
    @('expected_charge_amount', "select count(*)||'|'||coalesce(sum(amount),0) from expected_charge"),
    @('shipment_result_recoverable', "select count(*)||'|'||coalesce(sum(recoverable),0) from shipment_result")
  )
  foreach ($m in $auditMoney) {
    $s = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword $m[1]
    $d = Sql-Run $script:AuditDb $m[1]
    $moneyPairs[$m[0]] = @{ source = $s; target = $d; equal = ($s -eq $d) }
    if ($s -ne $d) { $moneyOk = $false }
  }
  $disputeMoney = @(
    @('dispute_case_claim', "select count(*)||'|'||coalesce(sum(claim_amount),0) from dispute_case"),
    @('confirmed_difference', "select count(*)||'|'||coalesce(sum(confirmed_amount),0) from confirmed_difference"),
    @('case_allocation', "select count(*)||'|'||coalesce(sum(amount),0) from case_allocation"),
    @('carrier_decision', "select count(*)||'|'||coalesce(sum(accepted),0)||'|'||coalesce(sum(rejected),0) from carrier_decision"),
    @('refund_entry', "select count(*)||'|'||coalesce(sum(amount),0) from refund_entry")
  )
  foreach ($m in $disputeMoney) {
    $s = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword $m[1]
    $d = Sql-Run $script:DisputeDb $m[1]
    $moneyPairs[$m[0]] = @{ source = $s; target = $d; equal = ($s -eq $d) }
    if ($s -ne $d) { $moneyOk = $false }
  }
  $legacyRequestedSrc = Sql-RunAs 'source_00' 'postgres' $script:OwnerPassword "select count(*)||'|'||coalesce(sum(r.recoverable),0) from dispute_case c join shipment_result r on r.run_id=c.run_id and r.tracking_id=c.tracking_id where c.case_source='LEGACY'"
  $legacyRequestedDst = Sql-Run $script:DisputeDb "select count(*)||'|'||coalesce(sum(requested_amount),0) from dispute_case where case_source='LEGACY'"
  $moneyPairs['legacy_requested_materialized'] = @{ source = $legacyRequestedSrc; target = $legacyRequestedDst; equal = ($legacyRequestedSrc -eq $legacyRequestedDst) }
  if ($legacyRequestedSrc -ne $legacyRequestedDst) { $moneyOk = $false }
  $summary.reconciliation.money = $moneyPairs
  Check 'money_sums_match' $moneyOk $moneyPairs

  Note '5) 跨库引用核对'
  Initialize-ForeignMirror $script:AuditDb $script:DocumentDb 'doc_ref' 'docref' | Out-Null
  $auditRefSql = @"
select 'version_attachment_missing='||(select count(*) from tariff_version_attachment a where not exists(select 1 from docref.tariff_rate_attachment d where d.id=a.attachment_id and d.space=a.space));
select 'candidate_ref_missing='||(select count(*) from tariff_candidate_ref r where not exists(select 1 from docref.tariff_candidate d where d.id=r.id and d.space=r.space));
select 'shipment_source_doc_missing='||(select count(*) from parcel_shipment_revision s where s.source_document_id is not null and not exists(select 1 from docref.source_document d where d.id=s.source_document_id and d.space=s.space));
"@
  Set-Content -LiteralPath "$OutDir/crossref-audit.sql" -Value $auditRefSql -Encoding utf8NoBOM
  $auditRefs = (Sql-Run $script:AuditDb "@$OutDir/crossref-audit.sql") -split "`n" | Where-Object { $_ -match '=' }
  Initialize-ForeignMirror $script:DisputeDb $script:AuditDb 'audit_ref' 'auditref' | Out-Null
  $disputeRefSql = @"
select 'difference_charge_line_missing='||(select count(*) from confirmed_difference d where not exists(select 1 from auditref.charge_line l where l.id=d.charge_line_id and l.space=d.space));
select 'difference_assessment_missing='||(select count(*) from confirmed_difference d where d.assessment_id is not null and not exists(select 1 from auditref.charge_assessment a where a.id=d.assessment_id and a.space=d.space));
select 'legacy_result_missing='||(select count(*) from dispute_case c where c.case_source='LEGACY' and not exists(select 1 from auditref.shipment_result r where r.run_id=c.run_id and r.tracking_id=c.tracking_id and r.space=c.space));
"@
  Set-Content -LiteralPath "$OutDir/crossref-dispute.sql" -Value $disputeRefSql -Encoding utf8NoBOM
  $disputeRefs = (Sql-Run $script:DisputeDb "@$OutDir/crossref-dispute.sql") -split "`n" | Where-Object { $_ -match '=' }
  $allRefs = @($auditRefs) + @($disputeRefs)
  $refOk = (($allRefs | Where-Object { $_ -notmatch '=0$' }).Count -eq 0)
  $summary.crossRefs = $allRefs
  Check 'cross_domain_refs_complete' $refOk $allRefs

  Note '6) 单写切换：撤销 host_runtime 对 platform 已迁移业务表的写权限（保留宿主自有 audit_event/audit_alert 动作日志）'
  Revoke-HostDomainWrites
  $hostWriteDenied = @{}
  foreach ($t in @('audit_run', 'dispute_case', 'source_document', 'app_user')) {
    try {
      Sql-RunAs $script:HostDb 'host_runtime' 'host-runtime-pass' "delete from $t where false" | Out-Null
      $hostWriteDenied[$t] = $false
    } catch {
      $hostWriteDenied[$t] = ($_.Exception.Message -match 'permission denied')
    }
  }
  $hostRead = ''
  try { $hostRead = [string](Sql-RunAs $script:HostDb 'host_runtime' 'host-runtime-pass' 'select count(*) from dispute_case') }
  catch { $hostRead = 'ERR:' + $_.Exception.Message }
  Check 'single_writer_host_dml_revoked' (($hostWriteDenied.Values | Where-Object { -not $_ }).Count -eq 0) @{ denied = $hostWriteDenied; readCount = $hostRead.Trim() }

  Note '7) 启动四域运行服务（runtime 账号）并产生迁移后新事实'
  $started.identity = Start-V3Identity
  $started.document = Start-V3Document
  $started.audit = Start-V3Audit
  $started.dispute = Start-V3Dispute
  $started.host = Start-V3Host
  $started.gateway = Start-V3Gateway
  $before = [ordered]@{
    app_user = [int](DbScalar $script:IdentityDb 'select count(*) from app_user')
    source_document = [int](DbScalar $script:DocumentDb 'select count(*) from source_document')
    tariff_rate_attachment = [int](DbScalar $script:DocumentDb 'select count(*) from tariff_rate_attachment')
    tariff_version = [int](DbScalar $script:AuditDb 'select count(*) from tariff_version')
    audit_run = [int](DbScalar $script:AuditDb 'select count(*) from audit_run')
    charge_assessment = [int](DbScalar $script:AuditDb 'select count(*) from charge_assessment')
    dispute_case = [int](DbScalar $script:DisputeDb 'select count(*) from dispute_case')
    refund_entry = [int](DbScalar $script:DisputeDb 'select count(*) from refund_entry')
  }
  $suffix = [guid]::NewGuid().ToString('N').Substring(0, 6)
  $owner = "m04o_$suffix"; $reviewer = "m04r_$suffix"; $logistics = "m04l_$suffix"; $cashier = "m04c_$suffix"; $password = 'M04-passw0rd'
  foreach ($n in @($owner, $reviewer, $logistics, $cashier)) { Assert-That ((Register-Account $n $password).StatusCode -eq 200) "注册新账号失败 $n" }
  $so = Login-Account $owner $password; $sr = Login-Account $reviewer $password
  $sl = Login-Account $logistics $password; $sc = Login-Account $cashier $password
  $orgResp = Invoke-Form $so '/api/organizations/create' @{ name = "M04 迁移后企业 $suffix" }
  if ($orgResp.StatusCode -ne 200) { throw "创建企业失败：$($orgResp.StatusCode) $($orgResp.Content)" }
  $space = ($orgResp.Content | ConvertFrom-Json).space
  if (-not $space) { throw "创建企业响应缺少 space：$($orgResp.Content)" }
  Invoke-Form $so '/api/organizations/switch' @{ space = $space } | Out-Null
  foreach ($pair in @(@($sl, $logistics, 'LOGISTICS'), @($sr, $reviewer, 'REVIEWER'), @($sc, $cashier, 'CASHIER'))) {
    $inv = Invoke-Form $so '/api/organizations/invite' @{ username = $pair[1]; role = $pair[2] }
    if ($inv.StatusCode -ne 200) { throw "邀请失败 $($pair[1])：$($inv.StatusCode) $($inv.Content)" }
    $code = ($inv.Content | ConvertFrom-Json).code
    $join = Invoke-Form $pair[0] '/api/organizations/join' @{ code = $code }
    if ($join.StatusCode -ne 200) { throw "加入失败 $($pair[1])：$($join.StatusCode) $($join.Content)" }
    Invoke-Form $pair[0] '/api/organizations/switch' @{ space = $space } | Out-Null
  }
  $terms = @{
    carrier = 'CN'; contract = "C-M04-$suffix"; route = 'CN-US'; service = 'STANDARD_PARCEL'; currency = 'CNY'
    from = '2026-10-01'; through = '2026-10-31'; divisor = 5000; dimension_unit = 'CM'; weight_unit = 'G'
    first_grams = 500; step_grams = 100; first_cents = 5600; step_cents = 400; remote_authorized = $true
    remote_condition = 'remote list confirmed in shipment facts'; remote_fee_cents = 1200
    peak_bps = 800; peak_base = 'WEIGHT_SUBTOTAL'; peak_billing_mode = 'BUNDLED_IN_BASE'; rounding = 'STEP_CEIL_HALF_UP'
  }
  $draft = Invoke-Json $sl '/api/tariffs' $terms
  Assert-That ($draft.StatusCode -eq 200) "合同草稿失败：$($draft.Content)"
  $contractId = ($draft.Content | ConvertFrom-Json).id
  $rateFile = Join-Path $SyntheticDir 'demo/rate-attachment.xlsx'
  $upload = Invoke-WebRequest -Uri "$gw/api/tariffs/$contractId/attachments" -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{ file = (Get-Item -LiteralPath $rateFile) } -SkipHttpErrorCheck -TimeoutSec 120
  Assert-That ($upload.StatusCode -eq 200) "费率附件失败：$($upload.StatusCode) $($upload.Content)"
  $attachment = ($upload.Content | ConvertFrom-Json).id
  foreach ($f in @(@{ field = 'divisor'; col = 1 }, @{ field = 'firstGrams'; col = 2 }, @{ field = 'firstCents'; col = 3 }, @{ field = 'stepGrams'; col = 4 }, @{ field = 'stepCents'; col = 5 }, @{ field = 'remoteFeeCents'; col = 6 }, @{ field = 'peakBps'; col = 7 })) {
    $mapResp = Invoke-Json $sl "/api/tariffs/attachments/$attachment/mapping" @{ field = $f.field; sheet = 1; row = 2; col = $f.col }
    Assert-That ($mapResp.StatusCode -eq 200) "费率映射失败 $($f.field)：$($mapResp.StatusCode) $($mapResp.Content)"
  }
  $sub = Invoke-Json $sl "/api/tariffs/$contractId/submit" @{}; Assert-That ($sub.StatusCode -eq 200) "合同送审失败：$($sub.Content)"
  $app = Invoke-Json $sr "/api/tariffs/$contractId/approve" @{}; Assert-That ($app.StatusCode -eq 200) "合同复核失败：$($app.Content)"
  $pub = Invoke-Json $so "/api/tariffs/$contractId/publish" @{}; Assert-That ($pub.StatusCode -eq 200) "合同发布失败：$($pub.Content)"
  $warehouse = Join-Path $SyntheticDir 'demo/warehouse.csv'; $bills = Join-Path $SyntheticDir 'demo/bills.csv'
  $preview = Invoke-WebRequest -Uri "$gw/api/relations/preview" -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    carrier = 'CN'; contract = "C-M04-$suffix"; warehouse = (Get-Item $warehouse); bills = (Get-Item $bills) } -SkipHttpErrorCheck -TimeoutSec 120
  Assert-That ($preview.StatusCode -eq 200) "关系预览失败：$($preview.Content)"
  $import = Invoke-WebRequest -Uri "$gw/api/relations/import" -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    name = "M04 新事实账单 $suffix"; carrier = 'CN'; contract = "C-M04-$suffix"; warehouse = (Get-Item $warehouse);
    bills = (Get-Item $bills); confirmation = (($preview.Content | ConvertFrom-Json).hash) } -SkipHttpErrorCheck -TimeoutSec 180
  Assert-That (@(200, 202) -contains $import.StatusCode) "关系导入失败：$($import.StatusCode) $($import.Content)"
  $importBody = $import.Content | ConvertFrom-Json
  $deadline = (Get-Date).AddSeconds(240); $runStatus = ''
  while ((Get-Date) -lt $deadline) {
    $r = Invoke-RestMethod -Uri "$gw/api/relations/runs/$($importBody.run)" -WebSession $sl -TimeoutSec 30
    $runStatus = [string]$r.status
    if (@('COMPLETED', 'FAILED', 'CANCELLED') -contains $runStatus) { break }
    Start-Sleep -Milliseconds 500
  }
  Assert-That ($runStatus -eq 'COMPLETED') "新事实关系复算未完成：$runStatus"
  $eligible = Invoke-RestMethod -Uri "$gw/api/cases/eligible?input=$($importBody.id)&offset=0&limit=200" -WebSession $sl -TimeoutSec 60
  $row = @($eligible | Where-Object { [decimal]$_.available -gt 0 })[0]
  Assert-That ($row) '迁移后新事实没有可建案差额'
  $caseResp = Invoke-Form $sl '/api/cases' @{ assessment = $row.id; title = "M04 新事实案件 $suffix"; reason = '迁移后新写入差额' }
  Assert-That ($caseResp.StatusCode -eq 200) "建案失败：$($caseResp.StatusCode) $($caseResp.Content)"
  $newCaseId = ($caseResp.Content | ConvertFrom-Json).id
  $detail = Invoke-RestMethod "$gw/api/cases/$newCaseId" -WebSession $sl -TimeoutSec 30
  $cSub = Invoke-Form $sl "/api/cases/$newCaseId/submit" @{ version = $detail.version }; Assert-That ($cSub.StatusCode -eq 200) "案件送审失败：$($cSub.Content)"
  $detail = Invoke-RestMethod "$gw/api/cases/$newCaseId" -WebSession $sl -TimeoutSec 30
  $cApp = Invoke-Form $sr "/api/cases/$newCaseId/approve" @{ version = $detail.version }; Assert-That ($cApp.StatusCode -eq 200) "案件批准失败：$($cApp.Content)"
  $detail = Invoke-RestMethod "$gw/api/cases/$newCaseId" -WebSession $sl -TimeoutSec 30
  $cReg = Invoke-Form $sr "/api/cases/$newCaseId/register" @{ version = $detail.version; reference = "REG-M04-$suffix" }; Assert-That ($cReg.StatusCode -eq 200) "案件登记失败：$($cReg.Content)"
  $cDec = Invoke-Form $sr "/api/cases/$newCaseId/decision" @{ reference = "CAR-M04-$suffix"; accepted = $detail.claim; note = '全额认可' }; Assert-That ($cDec.StatusCode -eq 200) "案件决定失败：$($cDec.Content)"
  $cPay = Invoke-Form $sc "/api/cases/$newCaseId/payments" @{ reference = "PAY-M04-$suffix"; amount = $detail.claim; note = '迁移后到账' }; Assert-That ($cPay.StatusCode -eq 200) "案件到账失败：$($cPay.Content)"
  $detail = Invoke-RestMethod "$gw/api/cases/$newCaseId" -WebSession $sl -TimeoutSec 30
  $cClose = Invoke-Form $sr "/api/cases/$newCaseId/close" @{ version = $detail.version; reason = '已核销' }; Assert-That ($cClose.StatusCode -eq 200) "案件结案失败：$($cClose.Content)"
  $closed = Invoke-RestMethod "$gw/api/cases/$newCaseId" -WebSession $sl -TimeoutSec 30
  Assert-That ($closed.status -eq 'CLOSED') "新事实案件未结案：$($closed.status)"
  $after = [ordered]@{
    app_user = [int](DbScalar $script:IdentityDb 'select count(*) from app_user')
    source_document = [int](DbScalar $script:DocumentDb 'select count(*) from source_document')
    tariff_rate_attachment = [int](DbScalar $script:DocumentDb 'select count(*) from tariff_rate_attachment')
    tariff_version = [int](DbScalar $script:AuditDb 'select count(*) from tariff_version')
    audit_run = [int](DbScalar $script:AuditDb 'select count(*) from audit_run')
    charge_assessment = [int](DbScalar $script:AuditDb 'select count(*) from charge_assessment')
    dispute_case = [int](DbScalar $script:DisputeDb 'select count(*) from dispute_case')
    refund_entry = [int](DbScalar $script:DisputeDb 'select count(*) from refund_entry')
  }
  $newFactOk = $after.app_user -eq ($before.app_user + 4) -and $after.source_document -gt $before.source_document -and
    $after.tariff_rate_attachment -gt $before.tariff_rate_attachment -and $after.tariff_version -eq ($before.tariff_version + 1) -and
    $after.audit_run -gt $before.audit_run -and $after.charge_assessment -gt $before.charge_assessment -and
    $after.dispute_case -eq ($before.dispute_case + 1) -and $after.refund_entry -eq ($before.refund_entry + 1)
  $summary.newFacts = @{ before = $before; after = $after; newCaseId = $newCaseId; runId = $importBody.run; relationInput = $importBody.id }
  Check 'post_migration_new_facts' $newFactOk $summary.newFacts
  Note ("迁移后新事实：$($before | ConvertTo-Json -Compress) -> $($after | ConvertTo-Json -Compress)")

  Note '8) 迁移后新事实备份恢复'
  $backupDir = Join-Path $OutDir 'backup'
  New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
  $backups = [ordered]@{}
  $restoreChecks = [ordered]@{}
  foreach ($db in @($script:IdentityDb, $script:DocumentDb, $script:AuditDb, $script:DisputeDb, $script:HostDb)) {
    $file = Join-Path $backupDir "$db.dump"
    PgDump $db $file
    $backups[$db] = @{ bytes = (Get-Item $file).Length; sha256 = (Sha256File $file) }
    $restoreDb = "restore_$db"
    $probe = switch ($db) {
      $script:IdentityDb { "select count(*)||'|'||md5(string_agg(username,',' order by username)) from app_user" }
      $script:DocumentDb { "select count(*)||'|'||coalesce(sum(octet_length(content)),0) from source_document" }
      $script:AuditDb { "select count(*)||'|'||coalesce(sum(recoverable),0) from shipment_result" }
      $script:DisputeDb { "select count(*)||'|'||coalesce(sum(claim_amount),0) from dispute_case" }
      $script:HostDb { "select count(*) from audit_event" }
    }
    $orig = Sql-Run $db $probe
    $restored = ''
    for ($try = 0; $try -lt 3; $try++) {
      PgRestore $restoreDb $file
      try { $restored = Sql-Run $restoreDb $probe; if ($orig -eq $restored) { break } } catch { $restored = '' }
      Start-Sleep -Milliseconds 600
    }
    $restoreChecks[$db] = @{ probe = $probe; original = $orig; restored = $restored; equal = ($orig -eq $restored) }
  }
  $restoredCase = Sql-Run "restore_$($script:DisputeDb)" "select status||'|'||claim_amount from dispute_case where id='$newCaseId'"
  $restoreChecks['new_fact_case_restored'] = @{ value = $restoredCase; closed = ($restoredCase -match '^CLOSED\|') }
  $summary.backupRestore = @{ backups = $backups; checks = $restoreChecks }
  $backupOk = (($restoreChecks.GetEnumerator() | Where-Object { $_.Value.ContainsKey('equal') -and -not $_.Value.equal }).Count -eq 0) -and ($restoredCase -match '^CLOSED\|')
  Check 'backup_restore_verified' $backupOk $summary.backupRestore

  Note '9) 回退演练：停新写者 → 旧路径只读核对 → 重新切回远程单写'
  foreach ($name in @('document', 'audit', 'dispute', 'host', 'gateway')) { Stop-Proc $started[$name] }
  Start-Sleep -Seconds 2
  # 回退到旧路径：恢复 host_runtime 对 platform 的 DML（仅旧路径容器运行期间）。
  DbExec $script:HostDb 'grant select,insert,update,delete on all tables in schema public to host_runtime; grant usage,select on all sequences in schema public to host_runtime;'
  $oldHost = Start-V3Host -Name 'host-old' -Port $ctx.hostPort -RemoteDisabled
  $oldGateway = Start-V3Gateway
  $oldSession = Login-Account $owner $password
  Invoke-Form $oldSession '/api/organizations/switch' @{ space = $space } | Out-Null
  $oldCases = Invoke-WebRequest -Uri "http://127.0.0.1:$($ctx.gatewayPort)/api/cases?limit=50" -WebSession $oldSession -SkipHttpErrorCheck -TimeoutSec 30
  $oldCaseCount = if ($oldCases.StatusCode -eq 200) { $parsedCases = $oldCases.Content | ConvertFrom-Json; if ($null -eq $parsedCases) { 0 } elseif ($parsedCases -is [array]) { @($parsedCases).Count } else { 1 } } else { -1 }
  $oldTariffs = Invoke-WebRequest -Uri "http://127.0.0.1:$($ctx.gatewayPort)/api/tariffs/search?contract=C-M04-$suffix&offset=0&limit=25" -WebSession $oldSession -SkipHttpErrorCheck -TimeoutSec 30
  $oldTariffTotal = if ($oldTariffs.StatusCode -eq 200) { ($oldTariffs.Content | ConvertFrom-Json).total } else { -1 }
  $platformDomainRows = [ordered]@{
    dispute_case = [int](DbScalar $script:HostDb 'select count(*) from dispute_case')
    audit_run = [int](DbScalar $script:HostDb 'select count(*) from audit_run')
    source_document = [int](DbScalar $script:HostDb 'select count(*) from source_document')
    app_user = [int](DbScalar $script:HostDb 'select count(*) from app_user')
  }
  $rollbackRead = @{
    oldCaseStatus = $oldCases.StatusCode; oldCasesVisible = $oldCaseCount; oldTariffTotal = $oldTariffTotal
    platformDomainRows = $platformDomainRows; newCaseStillHiddenInOldPath = ($oldCaseCount -eq 0)
  }
  Check 'rollback_old_path_readonly_no_migrated_or_new_facts' ($oldCases.StatusCode -eq 200 -and $oldCaseCount -eq 0 -and $oldTariffTotal -eq 0 -and $platformDomainRows.dispute_case -eq 0 -and $platformDomainRows.audit_run -eq 0 -and $platformDomainRows.source_document -eq 0 -and $platformDomainRows.app_user -eq 0) $rollbackRead
  Stop-Proc $oldHost; Stop-Proc $oldGateway
  # 重新切回远程单写：再次撤销 host_runtime 对已迁移业务表的 DML，恢复新写者。
  Revoke-HostDomainWrites
  $started.document = Start-V3Document
  $started.audit = Start-V3Audit
  $started.dispute = Start-V3Dispute
  $started.host = Start-V3Host
  $started.gateway = Start-V3Gateway
  $resumeSession = Login-Account $owner $password
  Invoke-Form $resumeSession '/api/organizations/switch' @{ space = $space } | Out-Null
  $resumeCase = Invoke-RestMethod "http://127.0.0.1:$($ctx.gatewayPort)/api/cases/$newCaseId" -WebSession $resumeSession -TimeoutSec 30
  $resumeRun = Invoke-RestMethod "http://127.0.0.1:$($ctx.gatewayPort)/api/relations/runs/$($importBody.run)" -WebSession $resumeSession -TimeoutSec 30
  $afterResume = [ordered]@{
    dispute_case = [int](DbScalar $script:DisputeDb 'select count(*) from dispute_case')
    refund_entry = [int](DbScalar $script:DisputeDb 'select count(*) from refund_entry')
    audit_run = [int](DbScalar $script:AuditDb 'select count(*) from audit_run')
    tariff_version = [int](DbScalar $script:AuditDb 'select count(*) from tariff_version')
  }
  $rollbackResume = @{
    caseStatus = $resumeCase.status; runStatus = $resumeRun.status
    counts = $afterResume; beforeResume = $after
    noDuplicates = ($afterResume.dispute_case -eq $after.dispute_case -and $afterResume.refund_entry -eq $after.refund_entry -and $afterResume.audit_run -eq $after.audit_run -and $afterResume.tariff_version -eq $after.tariff_version)
  }
  $summary.rollback = @{ oldPath = $rollbackRead; resume = $rollbackResume }
  Check 'resume_remote_no_duplicates' ($resumeCase.status -eq 'CLOSED' -and $resumeRun.status -eq 'COMPLETED' -and $rollbackResume.noDuplicates) $rollbackResume
  $summary.rollback.oldBackupDataLoss = @{
    note = '恢复 V3-00 旧备份会丢失迁移后新事实；正确恢复路径为第 8 步新备份'
    source_00 = @{ app_user = $sourceCounts['app_user']; tariff_version = $sourceCounts['tariff_version']; audit_run = $sourceCounts['audit_run']; dispute_case = $sourceCounts['dispute_case'] }
    current = @{ app_user = $after.app_user; tariff_version = $after.tariff_version; audit_run = $after.audit_run; dispute_case = $after.dispute_case }
  }
  $summary.ok = ($summary.failures.Count -eq 0)
} catch {
  $summary.error = "$($_.Exception.Message)`n$($_.ScriptStackTrace)"
  $summary.ok = $false
} finally {
  try { Save-Summary } catch { }
  if (-not $Keep) { try { Cleanup-V3Harness } catch { } }
}
Write-Host ("MIGRATION_RECOVERY ok=$($summary.ok) failures=$($summary.failures -join ';') out=$OutDir")
if (-not $summary.ok) { exit 1 }
