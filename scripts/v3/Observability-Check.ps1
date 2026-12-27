# 06-07 可观测性、告警、权限/撤权/CSRF/原件保护验证（隔离环境真实进程）
# 用法：pwsh -File scripts/v3/Observability-Check.ps1 -Stamp <stamp>
param(
  [string]$Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'),
  [string]$OutDir = '',
  [string]$SyntheticDir = 'work/v3/synthetic'
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'V3Harness.psm1') -Force
if (-not $OutDir) { $OutDir = "reports/v3-microservices/V3-06/B/$Stamp/07" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$ctx = Initialize-V3Harness -Stamp 'v3-06-07' -OutDir $OutDir -Tag 'v3-06-07' -DbPort 55467 -RabbitPort 56867 -RedisPort 56467 `
  -IdentityPort 8468 -DocumentPort 8467 -AuditPort 8465 -DisputePort 8464 -GatewayPort 8469 -HostPort 8460 -BootPort 8461
$script:gw = "http://127.0.0.1:$($ctx.gatewayPort)"
$results = [ordered]@{}
$script:procs = @{}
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
function New-Fixture([string]$suffix) {
  $owner = "f07o_$suffix"; $reviewer = "f07r_$suffix"; $cashier = "f07c_$suffix"; $logistics = "f07l_$suffix"; $password = 'M07-passw0rd'
  foreach ($n in @($owner, $reviewer, $cashier, $logistics)) { if ((Register-Account $n $password).StatusCode -ne 200) { throw "注册失败 $n" } }
  $so = Login-Account $owner $password; $sr = Login-Account $reviewer $password; $sc = Login-Account $cashier $password; $sl = Login-Account $logistics $password
  $orgResp = Invoke-Form $so '/api/organizations/create' @{ name = "可观测演练企业 $suffix" }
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
  $terms = @{
    carrier = 'CN'; contract = "C-07-$suffix"; route = 'CN-US'; service = 'STANDARD_PARCEL'; currency = 'CNY'
    from = '2026-10-01'; through = '2026-10-31'; divisor = 5000; dimension_unit = 'CM'; weight_unit = 'G'
    first_grams = 500; step_grams = 100; first_cents = 5600; step_cents = 400; remote_authorized = $true
    remote_condition = 'remote list confirmed in shipment facts'; remote_fee_cents = 1200
    peak_bps = 800; peak_base = 'WEIGHT_SUBTOTAL'; peak_billing_mode = 'BUNDLED_IN_BASE'; rounding = 'STEP_CEIL_HALF_UP'
  }
  $draft = Invoke-Json $sl '/api/tariffs' $terms
  if ($draft.StatusCode -ne 200) { throw "合同草稿失败：$($draft.StatusCode) $($draft.Content)" }
  $contractId = ($draft.Content | ConvertFrom-Json).id
  $rateFile = Join-Path $SyntheticDir 'demo/rate-attachment.xlsx'
  $upload = Invoke-WebRequest -Uri (Gw "/api/tariffs/$contractId/attachments") -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{ file = (Get-Item -LiteralPath $rateFile) } -SkipHttpErrorCheck -TimeoutSec 120
  if ($upload.StatusCode -ne 200) { throw "费率附件失败：$($upload.StatusCode) $($upload.Content)" }
  $attachment = ($upload.Content | ConvertFrom-Json).id
  foreach ($f in @(@{ field = 'divisor'; col = 1 }, @{ field = 'firstGrams'; col = 2 }, @{ field = 'firstCents'; col = 3 }, @{ field = 'stepGrams'; col = 4 }, @{ field = 'stepCents'; col = 5 }, @{ field = 'remoteFeeCents'; col = 6 }, @{ field = 'peakBps'; col = 7 })) {
    $m = Invoke-Json $sl "/api/tariffs/attachments/$attachment/mapping" @{ field = $f.field; sheet = 1; row = 2; col = $f.col }
    if ($m.StatusCode -ne 200) { throw "费率映射失败 $($f.field)：$($m.StatusCode) $($m.Content)" }
  }
  foreach ($step in @(@($sl, 'submit'), @($sr, 'approve'), @($so, 'publish'))) {
    $r = Invoke-Json $step[0] "/api/tariffs/$contractId/$($step[1])" @{}
    if ($r.StatusCode -ne 200) { throw "合同 $($step[1]) 失败：$($r.StatusCode) $($r.Content)" }
  }
  $warehouse = Join-Path $SyntheticDir 'demo/warehouse.csv'; $bills = Join-Path $SyntheticDir 'demo/bills.csv'
  $preview = Invoke-WebRequest -Uri (Gw '/api/relations/preview') -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    carrier = 'CN'; contract = "C-07-$suffix"; warehouse = (Get-Item -LiteralPath $warehouse); bills = (Get-Item -LiteralPath $bills) } -SkipHttpErrorCheck -TimeoutSec 120
  if ($preview.StatusCode -ne 200) { throw "关系预览失败：$($preview.StatusCode) $($preview.Content)" }
  $import = Invoke-WebRequest -Uri (Gw '/api/relations/import') -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    name = "可观测演练账单 $suffix"; carrier = 'CN'; contract = "C-07-$suffix"; warehouse = (Get-Item -LiteralPath $warehouse)
    bills = (Get-Item -LiteralPath $bills); confirmation = (($preview.Content | ConvertFrom-Json).hash) } -SkipHttpErrorCheck -TimeoutSec 180
  if (@(200, 202) -notcontains $import.StatusCode) { throw "关系导入失败：$($import.StatusCode) $($import.Content)" }
  $body = $import.Content | ConvertFrom-Json
  $status = Wait-Run $sl $body.run
  if ($status -ne 'COMPLETED') { throw "基线复算未完成：$status" }
  $eligible = Invoke-RestMethod -Uri (Gw "/api/cases/eligible?input=$($body.id)&offset=0&limit=200") -WebSession $sl -TimeoutSec 60
  $row = @($eligible | Where-Object { [decimal]$_.available -gt 0 })[0]
  if (-not $row) { throw '基线复算没有可建案差额' }
  return [ordered]@{
    suffix = $suffix; owner = $owner; reviewer = $reviewer; cashier = $cashier; logistics = $logistics; password = $password
    space = $space; contractId = $contractId; attachment = $attachment; so = $so; sr = $sr; sc = $sc; sl = $sl
    input = $body.id; run = $body.run; assessment = $row.id; available = $row.available
  }
}
function Get-Case($fx, [string]$id) { return Invoke-RestMethod -Uri (Gw "/api/cases/$id") -WebSession $fx.sl -TimeoutSec 30 }

try {
  Initialize-V3Migrations
  $script:procs['identity'] = Start-V3Identity
  $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' }
  $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db'
  $script:procs['dispute'] = Start-V3Dispute
  $script:procs['host'] = Start-V3Host
  $script:procs['gateway'] = Start-V3Gateway
  $fx = New-Fixture 'base'

  # 1) 告警触发/确认/恢复与案件链路追踪
  try {
    $create = Invoke-Form $fx.sl '/api/cases' @{ assessment = $fx.assessment; amount = [decimal]$fx.available; title = '可观测告警案件'; reason = '06-07 追踪' }
    if ($create.StatusCode -ne 200) { throw "建案失败：$($create.StatusCode) $($create.Content)" }
    $caseId = ($create.Content | ConvertFrom-Json).id
    $d = Get-Case $fx $caseId
    Invoke-Form $fx.sl "/api/cases/$caseId/submit" @{ version = $d.version } | Out-Null
    $d = Get-Case $fx $caseId; Invoke-Form $fx.sr "/api/cases/$caseId/approve" @{ version = $d.version } | Out-Null
    $d = Get-Case $fx $caseId; Invoke-Form $fx.sr "/api/cases/$caseId/register" @{ version = $d.version; reference = "REG-07-$($fx.suffix)" } | Out-Null
    $d = Get-Case $fx $caseId; Invoke-Form $fx.sr "/api/cases/$caseId/decision" @{ reference = 'CAR-07'; accepted = [decimal]$fx.available; note = '认可' } | Out-Null
    $d = Get-Case $fx $caseId; $half = [decimal]::Round([decimal]$fx.available / 2, 2, [MidpointRounding]::ToEven)
    $pay = Invoke-Form $fx.sc "/api/cases/$caseId/payments" @{ reference = "PAY-07-$($fx.suffix)"; amount = $half; note = '部分到账' }
    if ($pay.StatusCode -ne 200) { throw "到账失败：$($pay.StatusCode) $($pay.Content)" }
    $d = Get-Case $fx $caseId
    $earlyClose = Invoke-Form $fx.sr "/api/cases/$caseId/close" @{ version = $d.version; reason = '未收齐提前结案' }
    $alertsBody = Invoke-RestMethod -Uri (Gw '/api/alerts?state=OPEN') -WebSession $fx.so -TimeoutSec 30
    $alert = @($alertsBody.alerts | Where-Object { $_.business_id -eq $caseId -and $_.code -eq 'SETTLEMENT_REJECTED' })[0]
    if (-not $alert) { throw '未发现 SETTLEMENT_REJECTED 告警' }
    $alertId = $alert.id
    $traceOpen = Invoke-RestMethod -Uri (Gw "/api/traces?business=$caseId") -WebSession $fx.so -TimeoutSec 30
    $tOpen = @($traceOpen.alerts | Where-Object { $_.id -eq $alertId })[0]
    $disputeEvents = [int](DbScalar $ctx.disputeDb "select count(*) from dispute_event where resource_id='$caseId'")
    $hostCaseEvents = [int](DbScalar $ctx.hostDb "select count(*) from audit_event where resource_id='$caseId'")
    Record 'case_trace_alert_open' ($earlyClose.StatusCode -eq 400 -and $traceOpen.business -eq $caseId -and $tOpen -and $tOpen.state -eq 'OPEN' -and $disputeEvents -gt 0 -and $alert.occurrences -ge 1) "earlyClose=$($earlyClose.StatusCode) alert=$alertId traceAlerts=$(@($traceOpen.alerts).Count) traceEvents=$(@($traceOpen.events).Count) alertState=$($tOpen.state) disputeEvents=$disputeEvents hostEvents=$hostCaseEvents"
    # 角色与 CSRF 门禁：CASHIER 不可确认；REVIEWER 不可恢复；MANAGER（企业创建者）可恢复；REVIEWER 可确认
    $cashierAck = Invoke-Form $fx.sc "/api/alerts/$alertId/ack" @{}
    $reviewerResolve = Invoke-Form $fx.sr "/api/alerts/$alertId/resolve" @{ note = '越权恢复' }
    $noCsrf = Invoke-WebRequest -Uri (Gw "/api/alerts/$alertId/ack") -Method Post -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20
    $ack = Invoke-Form $fx.sr "/api/alerts/$alertId/ack" @{}
    $traceAck = Invoke-RestMethod -Uri (Gw "/api/traces?business=$caseId") -WebSession $fx.so -TimeoutSec 30
    $tAck = @($traceAck.alerts | Where-Object { $_.id -eq $alertId })[0]
    $openAfterAck = Invoke-RestMethod -Uri (Gw '/api/alerts?state=OPEN') -WebSession $fx.so -TimeoutSec 30
    $stillOpen = @($openAfterAck.alerts | Where-Object { $_.id -eq $alertId }).Count
    $resolve = Invoke-Form $fx.so "/api/alerts/$alertId/resolve" @{ note = '已核对并人工处理' }
    $traceResolved = Invoke-RestMethod -Uri (Gw "/api/traces?business=$caseId") -WebSession $fx.so -TimeoutSec 30
    $tResolved = @($traceResolved.alerts | Where-Object { $_.id -eq $alertId })[0]
    Record 'alert_ack_resolve_and_guards' ($cashierAck.StatusCode -eq 403 -and $reviewerResolve.StatusCode -eq 403 -and $noCsrf.StatusCode -eq 403 -and $ack.StatusCode -eq 200 -and $tAck.state -eq 'ACKNOWLEDGED' -and $stillOpen -eq 0 -and $resolve.StatusCode -eq 200 -and $tResolved.state -eq 'RESOLVED') "cashierAck=$($cashierAck.StatusCode) reviewerResolve=$($reviewerResolve.StatusCode) noCsrf=$($noCsrf.StatusCode) ack=$($ack.StatusCode) ackTrace=$($tAck.state) openAfterAck=$stillOpen resolve=$($resolve.StatusCode) resolveTrace=$($tResolved.state)"
    Record 'csrf_required_for_api_write' ($noCsrf.StatusCode -eq 403) "postWithoutCsrfHeader=$($noCsrf.StatusCode)"
  } catch { Record 'observability_alert' $false $_.Exception.Message }

  # 2) 文档/任务/审计事件链路与原件下载保护
  try {
    $docAudit = [int](DbScalar $ctx.documentDb "select count(*) from audit_event where resource_id='$($fx.attachment)' and action='TARIFF_RATE_ATTACHMENT'")
    $srcCount = [int](DbScalar $ctx.documentDb "select count(*) from source_document where id=(select source_document_id from tariff_rate_attachment where id='$($fx.attachment)')")
    $rateFile = Join-Path $SyntheticDir 'demo/rate-attachment.xlsx'
    $srcResp = Invoke-WebRequest -Uri (Gw "/api/tariffs/attachments/$($fx.attachment)/source") -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 60
    $srcBytes = if ($srcResp.Content -is [byte[]]) { $srcResp.Content.Length } else { [Text.Encoding]::UTF8.GetByteCount([string]$srcResp.Content) }
    $cashierSrc = (Invoke-WebRequest -Uri (Gw "/api/tariffs/attachments/$($fx.attachment)/source") -WebSession $fx.sc -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
    $anonSrc = (Invoke-WebRequest -Uri (Gw "/api/tariffs/attachments/$($fx.attachment)/source") -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
    # 另一租户不可下载
    $otherName = "f07x_$($fx.suffix)"; Register-Account $otherName $fx.password | Out-Null
    $sox = Login-Account $otherName $fx.password
    $orgX = Invoke-Form $sox '/api/organizations/create' @{ name = "另一租户 $($fx.suffix)" }
    $spaceX = ($orgX.Content | ConvertFrom-Json).space
    Invoke-Form $sox '/api/organizations/switch' @{ space = $spaceX } | Out-Null
    $crossSrc = (Invoke-WebRequest -Uri (Gw "/api/tariffs/attachments/$($fx.attachment)/source") -WebSession $sox -SkipHttpErrorCheck -TimeoutSec 30).StatusCode
    $disp = [string]($srcResp.Headers['Content-Disposition'] -join ';')
    $nosniff = [string]($srcResp.Headers['X-Content-Type-Options'] -join ';')
    $cache = [string]($srcResp.Headers['Cache-Control'] -join ';')
    $expectedSize = (Get-Item -LiteralPath $rateFile).Length
    Record 'source_download_protection' ($docAudit -gt 0 -and $srcCount -eq 1 -and $srcResp.StatusCode -eq 200 -and $srcBytes -eq $expectedSize -and $disp -match 'attachment' -and $nosniff -match 'nosniff' -and $cache -match 'no-store' -and $cashierSrc -eq 403 -and @(401, 403) -contains $anonSrc -and @(403, 404, 409) -contains $crossSrc) "docAudit=$docAudit sourceDocs=$srcCount download=$($srcResp.StatusCode) bytes=$srcBytes expected=$expectedSize disposition=$disp nosniff=$nosniff cache=$cache cashier=$cashierSrc anon=$anonSrc crossTenant=$crossSrc"

    # 上传最小 PDF 生成 document_task，验证任务/事件链（模型关闭，仅任务受理与事件）
    $pdfPath = Join-Path 'work/v3-06-07' 'tiny.pdf'
    New-Item -ItemType Directory -Path (Split-Path -Parent $pdfPath) -Force | Out-Null
    $pdf = "%PDF-1.4`n1 0 obj<< /Type /Catalog /Pages 2 0 R >>endobj`n2 0 obj<< /Type /Pages /Kids [3 0 R] /Count 1 >>endobj`n3 0 obj<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >>endobj`nxref`n0 4`n0000000000 65535 f `n0000000009 00000 n `n0000000058 00000 n `n0000000115 00000 n `ntrailer<< /Size 4 /Root 1 0 R >>`nstartxref`n190`n%%EOF`n"
    [IO.File]::WriteAllText($pdfPath, $pdf, [Text.Encoding]::ASCII)
    $upTask = Invoke-WebRequest -Uri (Gw '/api/tariffs/uploads') -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{ file = (Get-Item -LiteralPath $pdfPath) } -SkipHttpErrorCheck -TimeoutSec 120
    $taskBody = if ($upTask.StatusCode -eq 200) { $upTask.Content | ConvertFrom-Json } else { $null }
    $taskId = if ($taskBody) { [string]$taskBody.taskId } else { '' }
    $taskRows = if ($taskId) { [int](DbScalar $ctx.documentDb "select count(*) from document_task where id='$taskId'") } else { 0 }
    $taskSource = if ($taskId) { [int](DbScalar $ctx.documentDb "select count(*) from source_document where id=(select source_document_id from document_task where id='$taskId')") } else { 0 }
    $taskEvents = if ($taskId) { [int](DbScalar $ctx.documentDb "select count(*) from audit_event where resource_id='$taskId'") } else { 0 }
    $taskHost = if ($taskId) { (Invoke-WebRequest -Uri (Gw "/api/tariffs/uploads/$taskId") -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 30).StatusCode } else { 0 }
    $inboxExists = [int](DbScalar $ctx.auditDb "select count(*) from information_schema.tables where table_name='audit_document_event_inbox'")
    $inboxCount = if ($inboxExists -gt 0) { [int](DbScalar $ctx.auditDb "select count(*) from audit_document_event_inbox") } else { 0 }
    $docOutboxRows = [int](DbScalar $ctx.documentDb "select count(*) from document_outbox")
    $inboxWait = (Get-Date).AddSeconds(30)
    while ($inboxExists -gt 0 -and $inboxCount -eq 0 -and (Get-Date) -lt $inboxWait) { Start-Sleep -Seconds 1; $inboxCount = [int](DbScalar $ctx.auditDb "select count(*) from audit_document_event_inbox") }
    Record 'document_task_and_event_chain' ($upTask.StatusCode -eq 200 -and $taskId -ne '' -and $taskRows -eq 1 -and $taskSource -eq 1 -and $taskEvents -gt 0 -and $taskHost -eq 200 -and $docOutboxRows -gt 0 -and $inboxCount -gt 0) "upload=$($upTask.StatusCode) task=$taskId status=$($taskBody.status) taskRows=$taskRows sourceDocs=$taskSource taskEvents=$taskEvents hostRead=$taskHost docOutboxRows=$docOutboxRows auditInboxTable=$inboxExists auditInboxRows=$inboxCount"

    # 审计链路：运行/事件/追踪
    $auditEvents = [int](DbScalar $ctx.auditDb "select count(*) from audit_event where resource_id='$($fx.run)'")
    $runStatus = [string](DbScalar $ctx.auditDb "select status from audit_run where id='$($fx.run)'")
    $hostTraceInput = Invoke-RestMethod -Uri (Gw "/api/traces?business=$($fx.input)") -WebSession $fx.so -TimeoutSec 30
    Record 'audit_run_event_chain' ($auditEvents -gt 0 -and $runStatus -eq 'COMPLETED') "run=$($fx.run) status=$runStatus auditEvents=$auditEvents hostTraceEvents=$(@($hostTraceInput.events).Count)"
  } catch { Record 'observability_document_audit' $false $_.Exception.Message }

  # 3) 日志/指标/消息无密钥、原文、高基数 PII
  try {
    $secretPatterns = @('v3-06-internal-secret-0123456789abcd', 'v3ownerpass', 'v3brokerpass-0123456789', 'v3redispass', 'M07-passw0rd', 'V3DEMO-A', 'V3S1', '账单号', '运单号', '首重 500 克')
    $rx = ($secretPatterns | ForEach-Object { [regex]::Escape($_) }) -join '|'
    $logFiles = Get-ChildItem -LiteralPath $OutDir -Filter '*.log' | Where-Object { $_.Name -ne 'environment.log' }
    $hits = New-Object System.Collections.ArrayList
    $totalLogBytes = 0
    foreach ($f in $logFiles) {
      $totalLogBytes += $f.Length
      $txt = Get-Content -LiteralPath $f.FullName -Raw -ErrorAction SilentlyContinue
      if ($txt -and $txt -match $rx) { [void]$hits.Add($f.Name) }
    }
    Record 'logs_no_secret_raw_pii' ($logFiles.Count -ge 8 -and $hits.Count -eq 0) "files=$($logFiles.Count) bytes=$totalLogBytes hits=$($hits -join ',')"

    $cols = [string](DbScalar $ctx.auditDb "select string_agg(column_name,',' order by ordinal_position) from information_schema.columns where table_name='reconciliation_outbox'")
    $outboxText = [string](DbScalar $ctx.auditDb "select coalesce(string_agg(t::text,' '),'') from reconciliation_outbox t")
    $outboxRows = [int](DbScalar $ctx.auditDb "select count(*) from reconciliation_outbox")
    $docOutboxText = [string](DbScalar $ctx.documentDb "select coalesce(string_agg(payload::text,' '),'') from document_outbox")
    $msgHits = @($secretPatterns | Where-Object { $outboxText -match [regex]::Escape($_) -or $docOutboxText -match [regex]::Escape($_) })
    $schemaOpaque = ($cols -notmatch 'payload|body|raw|content|secret|password|token')
    Record 'messages_no_secret_raw_pii' ($schemaOpaque -and $msgHits.Count -eq 0) "auditOutboxRows=$outboxRows auditOutboxCols=[$cols] docOutboxBytes=$($docOutboxText.Length) hits=$($msgHits -join ',')"

    DbExec $ctx.identityDb "update app_user set role='ADMIN' where username='$($fx.owner)'"
    $ha = Login-Account $fx.owner $fx.password
    $metrics = Invoke-WebRequest -Uri (Gw '/actuator/prometheus') -WebSession $ha -SkipHttpErrorCheck -TimeoutSec 30
    $metricsText = if ($metrics.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($metrics.Content) } else { [string]$metrics.Content }
    Set-Content -LiteralPath (Join-Path $OutDir 'prometheus.txt') -Value $metricsText -Encoding utf8NoBOM
    $metricsHits = @($secretPatterns + @('f07o_', 'f07l_', 'f07r_', 'f07c_', 'V3DEMO-', '@')) | Where-Object { $metricsText -match [regex]::Escape($_) }
    $metricLines = ($metricsText -split "`n").Count
    Record 'metrics_no_secret_or_high_card_pii' ($metrics.StatusCode -eq 200 -and $metricsHits.Count -eq 0) "status=$($metrics.StatusCode) bytes=$($metricsText.Length) lines=$metricLines hits=$($metricsHits -join ',')"
  } catch { Record 'observability_leak_scan' $false $_.Exception.Message }

  # 4) 撤权：移除成员后旧会话立即失效
  try {
    $remove = Invoke-Form $fx.so '/api/organizations/remove' @{ username = $fx.cashier }
    $revoked = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.sc -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
    Record 'revocation_immediate_deny' ($remove.StatusCode -eq 200 -and $revoked -eq 403) "remove=$($remove.StatusCode) oldSessionApi=$revoked"
  } catch { Record 'revocation' $false $_.Exception.Message }

  $summary = [ordered]@{
    stamp = $Stamp; batch = 'V3-06-B'; acceptance = '06-07'; date = (Get-Date).ToUniversalTime().ToString('o')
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
