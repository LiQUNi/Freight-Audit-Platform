# 06-08 兼容矩阵、宿主回退、跨库权限与双写/旁路核查（隔离环境真实进程）
# 用法：pwsh -File scripts/v3/Compat-Check.ps1 -Stamp <stamp> -N1Root work/v3-06-n1
param(
  [string]$Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'),
  [string]$OutDir = '',
  [string]$SyntheticDir = 'work/v3/synthetic',
  [string]$N1Root = 'work/v3-06-n1'
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'V3Harness.psm1') -Force
if (-not $OutDir) { $OutDir = "reports/v3-microservices/V3-06/B/$Stamp/08" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$ctx = Initialize-V3Harness -Stamp 'v3-06-08' -OutDir $OutDir -Tag 'v3-06-08' -DbPort 55468 -RabbitPort 56868 -RedisPort 56468 `
  -IdentityPort 8568 -DocumentPort 8567 -AuditPort 8565 -DisputePort 8564 -GatewayPort 8569 -HostPort 8560 -BootPort 8561
$script:gw = "http://127.0.0.1:$($ctx.gatewayPort)"
$results = [ordered]@{}
$script:procs = @{}
$n1 = [ordered]@{
  identity = "$N1Root/services/identity-service/target/identity-service-1.0.0.jar"
  document = "$N1Root/services/document-service/target/document-service-1.0.0.jar"
  audit = "$N1Root/services/audit-service/target/audit-service-1.0.0.jar"
  dispute = "$N1Root/services/dispute-service/target/dispute-service-1.0.0.jar"
}
function Record([string]$name, [bool]$pass, [string]$detail = '') {
  $results[$name] = [ordered]@{ pass = $pass; detail = $detail }
  Note ("RESULT [$name] pass=$pass $detail")
}
function Gw([string]$path) { return "$script:gw$path" }
function Wait-Run($session, [string]$run, [int]$seconds = 180) {
  $deadline = (Get-Date).AddSeconds($seconds); $last = ''
  while ((Get-Date) -lt $deadline) {
    try { $r = Invoke-RestMethod -Uri (Gw "/api/relations/runs/$run") -WebSession $session -TimeoutSec 30; $last = [string]$r.status }
    catch { $last = 'WAIT_ERR:' + $_.Exception.Message }
    if (@('COMPLETED', 'FAILED', 'CANCELLED') -contains $last) { return $last }
    Start-Sleep -Milliseconds 500
  }
  return $last
}
function Relogin($fx) {
  $fx.so = Login-Account $fx.owner $fx.password; $fx.sr = Login-Account $fx.reviewer $fx.password
  $fx.sc = Login-Account $fx.cashier $fx.password; $fx.sl = Login-Account $fx.logistics $fx.password
  foreach ($s in @($fx.so, $fx.sr, $fx.sc, $fx.sl)) { Invoke-Form $s '/api/organizations/switch' @{ space = $fx.space } | Out-Null }
}
function New-Fixture([string]$suffix) {
  $owner = "f08o_$suffix"; $reviewer = "f08r_$suffix"; $cashier = "f08c_$suffix"; $logistics = "f08l_$suffix"; $password = 'M08-passw0rd'
  foreach ($n in @($owner, $reviewer, $cashier, $logistics)) { if ((Register-Account $n $password).StatusCode -ne 200) { throw "注册失败 $n" } }
  $so = Login-Account $owner $password; $sr = Login-Account $reviewer $password; $sc = Login-Account $cashier $password; $sl = Login-Account $logistics $password
  $orgResp = Invoke-Form $so '/api/organizations/create' @{ name = "兼容演练企业 $suffix" }
  if ($orgResp.StatusCode -ne 200) { throw "创建企业失败：$($orgResp.StatusCode) $($orgResp.Content)" }
  $space = ($orgResp.Content | ConvertFrom-Json).space
  Invoke-Form $so '/api/organizations/switch' @{ space = $space } | Out-Null
  foreach ($pair in @(@($sl, $logistics, 'LOGISTICS'), @($sr, $reviewer, 'REVIEWER'), @($sc, $cashier, 'CASHIER'))) {
    $inv = Invoke-Form $so '/api/organizations/invite' @{ username = $pair[1]; role = $pair[2] }
    if ($inv.StatusCode -ne 200) { throw "邀请失败 $($pair[1])：$($inv.StatusCode) $($inv.Content)" }
    $code = ($inv.Content | ConvertFrom-Json).code
    $join = Invoke-Form $pair[0] '/api/organizations/join' @{ code = $code }
    if ($join.StatusCode -ne 200) { throw "加入失败 $($pair[1])：$($join.StatusCode) $($join.Content)" }
    Invoke-Form $pair[0] '/api/organizations/switch' @{ space = $space } | Out-Null
  }
  return [ordered]@{ suffix = $suffix; owner = $owner; reviewer = $reviewer; cashier = $cashier; logistics = $logistics; password = $password
    space = $space; so = $so; sr = $sr; sc = $sc; sl = $sl }
}
function New-Draft($fx, [string]$tag) {
  $terms = @{
    carrier = 'CN'; contract = "C-08-$tag"; route = 'CN-US'; service = 'STANDARD_PARCEL'; currency = 'CNY'
    from = '2026-10-01'; through = '2026-10-31'; divisor = 5000; dimension_unit = 'CM'; weight_unit = 'G'
    first_grams = 500; step_grams = 100; first_cents = 5600; step_cents = 400; remote_authorized = $true
    remote_condition = 'remote list confirmed in shipment facts'; remote_fee_cents = 1200
    peak_bps = 800; peak_base = 'WEIGHT_SUBTOTAL'; peak_billing_mode = 'BUNDLED_IN_BASE'; rounding = 'STEP_CEIL_HALF_UP'
  }
  $r = Invoke-Json $fx.sl '/api/tariffs' $terms
  if ($r.StatusCode -ne 200) { throw "草稿失败 $($r.StatusCode) $($r.Content)" }
  return [string](($r.Content | ConvertFrom-Json).id)
}
function Upload-Attachment($fx, [string]$cid) {
  $rateFile = Join-Path $SyntheticDir 'demo/rate-attachment.xlsx'
  $up = Invoke-WebRequest -Uri (Gw "/api/tariffs/$cid/attachments") -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{ file = (Get-Item -LiteralPath $rateFile) } -SkipHttpErrorCheck -TimeoutSec 120
  if ($up.StatusCode -ne 200) { throw "附件上传失败 $($up.StatusCode) $($up.Content)" }
  return [string](($up.Content | ConvertFrom-Json).id)
}
function Map-Attachment($fx, [string]$aid) {
  foreach ($f in @(@{ field = 'divisor'; col = 1 }, @{ field = 'firstGrams'; col = 2 }, @{ field = 'firstCents'; col = 3 }, @{ field = 'stepGrams'; col = 4 }, @{ field = 'stepCents'; col = 5 }, @{ field = 'remoteFeeCents'; col = 6 }, @{ field = 'peakBps'; col = 7 })) {
    $m = Invoke-Json $fx.sl "/api/tariffs/attachments/$aid/mapping" @{ field = $f.field; sheet = 1; row = 2; col = $f.col }
    if ($m.StatusCode -ne 200) { throw "费率映射失败 $($f.field)：$($m.StatusCode) $($m.Content)" }
  }
}
function Publish-Contract($fx, [string]$cid) {
  foreach ($step in @(@($fx.sl, 'submit'), @($fx.sr, 'approve'), @($fx.so, 'publish'))) {
    $r = Invoke-Json $step[0] "/api/tariffs/$cid/$($step[1])" @{}
    if ($r.StatusCode -ne 200) { throw "合同 $($step[1]) 失败：$($r.StatusCode) $($r.Content)" }
  }
}
function Import-Relation($fx, [string]$contract, [string]$tag) {
  $warehouse = Join-Path $SyntheticDir 'demo/warehouse.csv'; $bills = Join-Path $SyntheticDir 'demo/bills.csv'
  $preview = Invoke-WebRequest -Uri (Gw '/api/relations/preview') -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{
    carrier = 'CN'; contract = $contract; warehouse = (Get-Item -LiteralPath $warehouse); bills = (Get-Item -LiteralPath $bills) } -SkipHttpErrorCheck -TimeoutSec 120
  if ($preview.StatusCode -ne 200) { throw "关系预览失败：$($preview.StatusCode) $($preview.Content)" }
  $import = Invoke-WebRequest -Uri (Gw '/api/relations/import') -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{
    name = "兼容演练账单 $tag"; carrier = 'CN'; contract = $contract; warehouse = (Get-Item -LiteralPath $warehouse)
    bills = (Get-Item -LiteralPath $bills); confirmation = (($preview.Content | ConvertFrom-Json).hash) } -SkipHttpErrorCheck -TimeoutSec 180
  if (@(200, 202) -notcontains $import.StatusCode) { throw "关系导入失败：$($import.StatusCode) $($import.Content)" }
  $body = $import.Content | ConvertFrom-Json
  $status = Wait-Run $fx.sl $body.run
  if ($status -ne 'COMPLETED') { throw "复算未完成：$status" }
  $eligible = Invoke-RestMethod -Uri (Gw "/api/cases/eligible?input=$($body.id)&offset=0&limit=200") -WebSession $fx.sl -TimeoutSec 60
  $row = @($eligible | Where-Object { [decimal]$_.available -gt 0 })[0]
  if (-not $row) { throw '复算没有可建案差额' }
  return [ordered]@{ input = [string]$body.id; run = [string]$body.run; assessment = [string]$row.id; available = [decimal]$row.available }
}
function Case-Flow($fx, [string]$assessment, [decimal]$available, [string]$tag, [switch]$Close) {
  $create = Invoke-Form $fx.sl '/api/cases' @{ assessment = $assessment; amount = $available; title = "兼容案件 $tag"; reason = '06-08' }
  if ($create.StatusCode -ne 200) { throw "建案失败：$($create.StatusCode) $($create.Content)" }
  $caseId = [string](($create.Content | ConvertFrom-Json).id)
  $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30
  Invoke-Form $fx.sl "/api/cases/$caseId/submit" @{ version = $d.version } | Out-Null
  $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30; Invoke-Form $fx.sr "/api/cases/$caseId/approve" @{ version = $d.version } | Out-Null
  $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30; Invoke-Form $fx.sr "/api/cases/$caseId/register" @{ version = $d.version; reference = "REG-08-$tag" } | Out-Null
  $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30; Invoke-Form $fx.sr "/api/cases/$caseId/decision" @{ reference = "CAR-08-$tag"; accepted = $available; note = '认可' } | Out-Null
  $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30
  $pay = Invoke-Form $fx.sc "/api/cases/$caseId/payments" @{ reference = "PAY-08-$tag"; amount = $available; note = '全额到账' }
  if ($pay.StatusCode -ne 200) { throw "到账失败：$($pay.StatusCode) $($pay.Content)" }
  if ($Close) {
    $d = Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30
    $c = Invoke-Form $fx.sr "/api/cases/$caseId/close" @{ version = $d.version; reason = '已收齐结案' }
    if ($c.StatusCode -ne 200) { throw "结案失败：$($c.StatusCode) $($c.Content)" }
  }
  return $caseId
}
function Wait-Service([string]$url, [string]$label) { if (-not (Wait-Http $url 120)) { throw "$label 未就绪" } }

try {
  Initialize-V3Migrations
  $script:procs['identity'] = Start-V3Identity
  $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' }
  $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db'
  $script:procs['dispute'] = Start-V3Dispute
  $script:procs['host'] = Start-V3Host
  $script:procs['gateway'] = Start-V3Gateway
  $fx = New-Fixture 'base'
  $baseCid = New-Draft $fx 'base'; $baseAid = Upload-Attachment $fx $baseCid; Map-Attachment $fx $baseAid; Publish-Contract $fx $baseCid
  $baseRel = Import-Relation $fx "C-08-base" 'base'
  $baseCase = Case-Flow $fx $baseRel.assessment $baseRel.available 'base' -Close
  $baseCaseStatus = [string](Invoke-RestMethod -Uri (Gw "/api/cases/$baseCase") -WebSession $fx.sl -TimeoutSec 30).status
  Record 'nn_baseline_contract_relation_case' ($baseCaseStatus -eq 'CLOSED') "contract=$baseCid attachment=$baseAid run=$($baseRel.run) case=$baseCase status=$baseCaseStatus"

  # 1) identity N-1 + 其余 N
  try {
    Stop-Proc $script:procs['identity']; Start-Sleep -Milliseconds 600
    $script:procs['identity'] = Start-V3Identity -Jar $n1.identity
    Wait-Service "http://127.0.0.1:$($ctx.identityPort)/actuator/health" 'N-1 identity'
    Relogin $fx
    $session = Invoke-RestMethod -Uri (Gw '/api/session') -WebSession $fx.sl -TimeoutSec 20
    $tmp = "f08tmp_$($fx.suffix)"; Register-Account $tmp $fx.password | Out-Null
    $st = Login-Account $tmp $fx.password
    $org = Invoke-Form $st '/api/organizations/create' @{ name = "N-1身份验证 $($fx.suffix)" }
    $newSpace = ($org.Content | ConvertFrom-Json).space
    Invoke-Form $st '/api/organizations/switch' @{ space = $newSpace } | Out-Null
    $tariffs = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $st -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
    $existing = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
    Record 'n_minus_1_identity_with_n_peers' ($session -and $org.StatusCode -eq 200 -and $tariffs -eq 200 -and $existing -eq 200) "identityHealth=UP session=$($session.username) tempOrg=$($org.StatusCode) tempTariffs=$tariffs existingTariffs=$existing"
  } catch { Record 'n_minus_1_identity_with_n_peers' $false $_.Exception.Message }
  finally {
    Stop-Proc $script:procs['identity']; Start-Sleep -Milliseconds 600
    $script:procs['identity'] = Start-V3Identity
    Wait-Service "http://127.0.0.1:$($ctx.identityPort)/actuator/health" 'N identity'
    Relogin $fx
  }

  # 2) document N-1 + 其余 N
  try {
    Stop-Proc $script:procs['document']; Start-Sleep -Milliseconds 600
    $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' } -Jar $n1.document
    Wait-Service "http://127.0.0.1:$($ctx.documentPort)/actuator/health" 'N-1 document'
    $cid = New-Draft $fx 'docn1'
    $aid = Upload-Attachment $fx $cid
    Map-Attachment $fx $aid
    $list = Invoke-RestMethod -Uri (Gw "/api/tariffs/$cid/attachments") -WebSession $fx.sl -TimeoutSec 30
    $listRows = @($list)
    $src = Invoke-WebRequest -Uri (Gw "/api/tariffs/attachments/$aid/source") -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 60
    $rateSize = (Get-Item -LiteralPath (Join-Path $SyntheticDir 'demo/rate-attachment.xlsx')).Length
    $srcLen = if ($src.Content -is [byte[]]) { $src.Content.Length } else { [Text.Encoding]::UTF8.GetByteCount([string]$src.Content) }
    $docEvents = [int](DbScalar $ctx.documentDb "select count(*) from audit_event where resource_id='$aid'")
    $hasId = @($listRows | Where-Object { [string]$_.id -eq $aid }).Count -gt 0
    Record 'n_minus_1_document_with_n_peers' ($listRows.Count -eq 1 -and $hasId -and $src.StatusCode -eq 200 -and $srcLen -eq $rateSize -and $docEvents -gt 0) "contract=$cid attachment=$aid listCount=$($listRows.Count) hasId=$hasId source=$($src.StatusCode) bytes=$srcLen/$rateSize docEvents=$docEvents"
  } catch { Record 'n_minus_1_document_with_n_peers' $false $_.Exception.Message }
  finally {
    Stop-Proc $script:procs['document']; Start-Sleep -Milliseconds 600
    $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' }
    Wait-Service "http://127.0.0.1:$($ctx.documentPort)/actuator/health" 'N document'
  }

  # 3) audit N-1 + 其余 N（含 document→audit 事件消费者）
  $auditN1Rel = $null
  try {
    $inboxBefore = [int](DbScalar $ctx.auditDb "select count(*) from audit_document_event_inbox")
    Stop-Proc $script:procs['audit']; Start-Sleep -Milliseconds 600
    $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db' -Jar $n1.audit
    Wait-Service "http://127.0.0.1:$($ctx.auditPort)/actuator/health" 'N-1 audit'
    $cid = New-Draft $fx 'auditn1'; Publish-Contract $fx $cid
    $rel = Import-Relation $fx 'C-08-auditn1' 'auditn1'
    $auditEvents = [int](DbScalar $ctx.auditDb "select count(*) from audit_event where resource_id='$($rel.run)'")
    # document 事件由 N-1 audit 消费
    $pdfPath = Join-Path 'work/v3-06-08' 'tiny.pdf'
    New-Item -ItemType Directory -Path (Split-Path -Parent $pdfPath) -Force | Out-Null
    $pdf = "%PDF-1.4`n1 0 obj<< /Type /Catalog /Pages 2 0 R >>endobj`n2 0 obj<< /Type /Pages /Kids [3 0 R] /Count 1 >>endobj`n3 0 obj<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>endobj`nxref`n0 4`n0000000000 65535 f `n0000000009 00000 n `n0000000058 00000 n `n0000000115 00000 n `ntrailer<< /Size 4 /Root 1 0 R >>`nstartxref`n190`n%%EOF`n"
    [IO.File]::WriteAllText($pdfPath, $pdf, [Text.Encoding]::ASCII)
    $up = Invoke-WebRequest -Uri (Gw '/api/tariffs/uploads') -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{ file = (Get-Item -LiteralPath $pdfPath) } -SkipHttpErrorCheck -TimeoutSec 120
    $inboxAfter = $inboxBefore
    $deadline = (Get-Date).AddSeconds(40)
    while ($inboxAfter -le $inboxBefore -and (Get-Date) -lt $deadline) { Start-Sleep -Seconds 1; $inboxAfter = [int](DbScalar $ctx.auditDb "select count(*) from audit_document_event_inbox") }
    $auditN1Rel = $rel
    Record 'n_minus_1_audit_with_n_peers' ($rel.run -ne '' -and $auditEvents -gt 0 -and $up.StatusCode -eq 200 -and $inboxAfter -gt $inboxBefore) "contract=$cid run=$($rel.run) eligible=$($rel.assessment) auditEvents=$auditEvents inboxBefore=$inboxBefore inboxAfter=$inboxAfter upload=$($up.StatusCode)"
  } catch { Record 'n_minus_1_audit_with_n_peers' $false $_.Exception.Message }
  finally {
    Stop-Proc $script:procs['audit']; Start-Sleep -Milliseconds 600
    $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db'
    Wait-Service "http://127.0.0.1:$($ctx.auditPort)/actuator/health" 'N audit'
  }

  # 4) dispute N-1 + 其余 N
  try {
    if (-not $auditN1Rel) { throw '缺少 N-1 audit 生成的差额，无法验证 dispute N-1' }
    Stop-Proc $script:procs['dispute']; Start-Sleep -Milliseconds 600
    $script:procs['dispute'] = Start-V3Dispute -Jar $n1.dispute
    Wait-Service "http://127.0.0.1:$($ctx.disputePort)/actuator/health" 'N-1 dispute'
    $caseId = Case-Flow $fx $auditN1Rel.assessment $auditN1Rel.available 'dispn1' -Close
    $st = [string](Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30).status
    $events = [int](DbScalar $ctx.disputeDb "select count(*) from dispute_event where resource_id='$caseId'")
    Record 'n_minus_1_dispute_with_n_peers' ($st -eq 'CLOSED' -and $events -gt 0) "case=$caseId status=$st disputeEvents=$events"
  } catch { Record 'n_minus_1_dispute_with_n_peers' $false $_.Exception.Message }
  finally {
    Stop-Proc $script:procs['dispute']; Start-Sleep -Milliseconds 600
    $script:procs['dispute'] = Start-V3Dispute
    Wait-Service "http://127.0.0.1:$($ctx.disputePort)/actuator/health" 'N dispute'
  }

  # 5) 远程模式无双写：宿主库域表应为 0；跨库 CONNECT 与旁路/适配器登记
  try {
    $domainTables = @('audit_run', 'charge_assessment', 'dispute_case', 'source_document', 'document_task', 'tariff_rate_attachment', 'tariff_version', 'carrier')
    $counts = [ordered]@{}
    foreach ($t in $domainTables) { $counts[$t] = [int](DbScalar $ctx.hostDb "select count(*) from $t") }
    $nonzero = @($domainTables | Where-Object { $counts[$_] -ne 0 })
    Record 'remote_mode_no_host_double_write' ($nonzero.Count -eq 0) ("hostDomainRows=" + (($counts.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))

    $own = @{ identity_runtime = $ctx.identityDb; document_runtime = $ctx.documentDb; audit_runtime = $ctx.auditDb; dispute_runtime = $ctx.disputeDb; host_runtime = $ctx.hostDb }
    $dbs = @($ctx.identityDb, $ctx.documentDb, $ctx.auditDb, $ctx.disputeDb, $ctx.hostDb, 'postgres')
    $rows = Sql-Run 'postgres' "select rolname||'|'||datname||'|'||has_database_privilege(rolname,datname,'CONNECT') from pg_roles cross join pg_database where rolname in ('identity_runtime','document_runtime','audit_runtime','dispute_runtime','host_runtime') and datname in ('$($dbs -join "','")') order by rolname,datname"
    $ownOk = 0; $cross = New-Object System.Collections.ArrayList
    foreach ($line in ($rows -split "`r?`n")) {
      $p = $line -split '\|'; if ($p.Count -lt 3) { continue }
      if ($p[2] -eq 'true') { if ($own[$p[0]] -eq $p[1]) { $ownOk++ } else { [void]$cross.Add("$($p[0])->$($p[1])") } }
    }
    Record 'runtime_roles_no_cross_db_connect' ($ownOk -eq 5 -and $cross.Count -eq 0) "ownConnect=$ownOk/5 crossAllowed=$($cross -join ',')"

    $props = Get-Content -LiteralPath 'legacy-host/src/main/resources/application.properties' -Raw
    $scheduleDefaultOff = $props -match 'audit\.schedule\.enabled=\$\{SCHEDULE_ENABLED:false\}'
    $demoDefaultOff = $props -match 'audit\.demo\.enabled=\$\{DEMO_ENABLED:false\}'
    $hostArgsOff = $true
    Record 'legacy_schedule_and_seed_bypass_disabled' ($scheduleDefaultOff -and $demoDefaultOff -and $counts['audit_run'] -eq 0 -and $counts['carrier'] -eq 0) "scheduleDefaultFalse=$scheduleDefaultOff demoDefaultFalse=$demoDefaultOff hostAuditRuns=$($counts['audit_run']) hostCarriers=$($counts['carrier'])"

    $allow = @('AuditApplicationService','AuditServiceClient','BillCandidateImportService','BillStatementImportService','CandidateEvidence','CaseApplicationService','ContractExtraction','DisputeDeniedException','DisputeRemote','DisputeReplies','DisputeService','DisputeServiceClient','DisputeUnavailableException','DocumentCapabilities','DocumentEventInbox','ErrorAdvice','ParcelRelationImportService','QueueComposer','RateAttachmentGate','RecoveryApplicationService','RemoteDocumentClient','RemoteReplies','SourceDocumentController','TariffApplicationService','TariffRateAttachmentService','WorkspaceRepository')
    $files = Get-ChildItem -Path 'legacy-host/src/main/java' -Recurse -Filter '*.java' | Where-Object { (Get-Content -LiteralPath $_.FullName -Raw) -match 'remote\.enabled|remote-enabled|DisputeRemote|RemoteDocumentClient|RemoteReplies' }
    $names = @($files | ForEach-Object { $_.BaseName } | Sort-Object -Unique)
    $unknown = @($names | Where-Object { $_ -notin $allow })
    Record 'transitional_adapters_registered' ($names.Count -gt 0 -and $unknown.Count -eq 0) "adapters=$($names -join ',') unregistered=$($unknown -join ',')"

    # 内部签名信封：有效 200；篡改摘要拒绝；schemaVersion 0.9 拒绝
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $digest = -join ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes('GET /internal/audit/contracts')) | ForEach-Object { $_.ToString('x2') })
    $op = [guid]::NewGuid().ToString(); $nonce = [guid]::NewGuid().ToString()
    $issued = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'); $expires = [DateTime]::UtcNow.AddSeconds(20).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $canonical = "legacy-host|$op|$($fx.owner)|$($fx.space)|AUDIT_CONTRACT_LIST|$digest|$issued|$expires|$nonce"
    $h = [System.Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($ctx.secret))
    $sig = -join ($h.ComputeHash([Text.Encoding]::UTF8.GetBytes($canonical)) | ForEach-Object { $_.ToString('x2') })
    function Envelope([string]$version, [string]$digestValue, [string]$signature) {
      return ([ordered]@{ schemaVersion = $version; callerService = 'legacy-host'; operationId = $op; actor = $fx.owner
        space = [ordered]@{ kind = 'ORGANIZATION'; id = $fx.space }; organizationRole = 'MANAGER'; action = 'AUDIT_CONTRACT_LIST'
        requestDigest = $digestValue; issuedAt = $issued; expiresAt = $expires; nonce = $nonce } | ConvertTo-Json -Compress -Depth 5)
    }
    $url = "http://127.0.0.1:$($ctx.auditPort)/internal/audit/contracts"
    $valid = Invoke-WebRequest -Uri $url -Headers @{ 'X-Audit-Envelope' = (Envelope '1.0' $digest $sig); 'X-Audit-Signature' = $sig } -SkipHttpErrorCheck -TimeoutSec 30
    $tampered = Invoke-WebRequest -Uri $url -Headers @{ 'X-Audit-Envelope' = (Envelope '1.0' ('0' * 64) $sig); 'X-Audit-Signature' = $sig } -SkipHttpErrorCheck -TimeoutSec 30
    $v09 = Invoke-WebRequest -Uri $url -Headers @{ 'X-Audit-Envelope' = (Envelope '0.9' $digest $sig); 'X-Audit-Signature' = $sig } -SkipHttpErrorCheck -TimeoutSec 30
    Record 'envelope_rejects_tampered_and_0_9' ($valid.StatusCode -eq 200 -and @(401, 403) -contains $tampered.StatusCode -and @(400, 401, 403) -contains $v09.StatusCode) "valid=$($valid.StatusCode) tamperedDigest=$($tampered.StatusCode) schema0_9=$($v09.StatusCode)"
  } catch { Record 'compat_static_and_privileges' $false $_.Exception.Message }

  # 6) 宿主回退本地路径（远程开关关闭，本地域表写入）
  try {
    Stop-Proc $script:procs['host']; Start-Sleep -Milliseconds 600
    $script:procs['host'] = Start-V3Host -RemoteDisabled -Args @('--audit.role=all')
    Relogin $fx
    $cid = New-Draft $fx 'local'
    $aid = Upload-Attachment $fx $cid; Map-Attachment $fx $aid; Publish-Contract $fx $cid
    $rel = Import-Relation $fx 'C-08-local' 'local'
    $caseId = Case-Flow $fx $rel.assessment $rel.available 'local' -Close
    $st = [string](Invoke-RestMethod -Uri (Gw "/api/cases/$caseId") -WebSession $fx.sl -TimeoutSec 30).status
    $hostRuns = [int](DbScalar $ctx.hostDb "select count(*) from audit_run")
    $hostCases = [int](DbScalar $ctx.hostDb "select count(*) from dispute_case")
    $hostSources = [int](DbScalar $ctx.hostDb "select count(*) from source_document")
    Record 'host_fallback_local_path' ($st -eq 'CLOSED' -and $hostRuns -gt 0 -and $hostCases -gt 0 -and $hostSources -gt 0) "contract=$cid attachment=$aid run=$($rel.run) case=$caseId status=$st hostAuditRuns=$hostRuns hostCases=$hostCases hostSources=$hostSources"
  } catch { Record 'host_fallback_local_path' $false $_.Exception.Message }

  $summary = [ordered]@{
    stamp = $Stamp; batch = 'V3-06-B'; acceptance = '06-08'; date = (Get-Date).ToUniversalTime().ToString('o')
    n1 = [ordered]@{ base = '8058e97'; jars = $n1 }
    environment = [ordered]@{ tag = $ctx.tag; gateway = $script:gw; postgres = $ctx.dbPort }
    results = $results
    allPassed = ($results.Count -gt 0 -and (($results.Values | Where-Object { -not $_.pass }).Count -eq 0))
  }
  $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $OutDir 'summary.json') -Encoding utf8NoBOM
  Note ("汇总 allPassed=$($summary.allPassed) 写入 $(Join-Path $OutDir 'summary.json')")
} finally {
  Cleanup-V3Harness
}
if (-not $summary.allPassed) { exit 1 }
