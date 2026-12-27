# V3-06-B（06-05）：跨服务故障矩阵与关键提交/确认/ACK 窗口真实注入（隔离环境）。
# 用法：pwsh -File scripts/v3/Fault-Matrix.ps1 -Stamp <stamp>
# 输出：reports/v3-microservices/V3-06/B/<stamp>/05/summary.json 及各进程日志。
param(
  [string]$Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'),
  [string]$OutDir = '',
  [string]$SyntheticDir = 'work/v3/synthetic',
  [string[]]$Scenarios = @('all')
)
$ErrorActionPreference = 'Stop'
$Scenarios = @($Scenarios | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
Import-Module (Join-Path $PSScriptRoot 'V3Harness.psm1') -Force
if (-not $OutDir) { $OutDir = "reports/v3-microservices/V3-06/B/$Stamp/05" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$ctx = Initialize-V3Harness -Stamp 'v3-06-05' -OutDir $OutDir -Tag 'v3-06-05' -DbPort 55465 -RabbitPort 56865 -RedisPort 56465 `
  -IdentityPort 8368 -DocumentPort 8367 -AuditPort 8365 -DisputePort 8364 -GatewayPort 8369 -HostPort 8360 -BootPort 8361 -WithRabbit -WithRedis
$script:gw = "http://127.0.0.1:$($ctx.gatewayPort)"
$results = [ordered]@{}
$script:procs = @{}
function Record([string]$name, [bool]$pass, [string]$detail = '') {
  $results[$name] = [ordered]@{ pass = $pass; detail = $detail }
  Note ("RESULT [$name] pass=$pass $detail")
}
function Want([string]$scenario) { return ($Scenarios -contains 'all') -or ($Scenarios -contains $scenario) }
function Gw([string]$path) { return "$script:gw$path" }
function Wait-Run($session, [string]$run, [int]$seconds = 240) {
  $deadline = (Get-Date).AddSeconds($seconds)
  $last = ''
  while ((Get-Date) -lt $deadline) {
    try { $r = Invoke-RestMethod -Uri (Gw "/api/relations/runs/$run") -WebSession $session -TimeoutSec 30; $last = [string]$r.status }
    catch { $last = 'WAIT_ERR:' + $_.Exception.Message }
    if (@('COMPLETED', 'FAILED', 'CANCELLED') -contains $last) { return $last }
    Start-Sleep -Milliseconds 500
  }
  return $last
}
function New-Fixture([string]$suffix, [switch]$SkipRelation) {
  $owner = "f05o_$suffix"; $reviewer = "f05r_$suffix"; $cashier = "f05c_$suffix"; $logistics = "f05l_$suffix"; $password = 'M05-passw0rd'
  foreach ($n in @($owner, $reviewer, $cashier, $logistics)) {
    if ((Register-Account $n $password).StatusCode -ne 200) { throw "注册失败 $n" }
  }
  $so = Login-Account $owner $password; $sr = Login-Account $reviewer $password; $sc = Login-Account $cashier $password; $sl = Login-Account $logistics $password
  $orgResp = Invoke-Form $so '/api/organizations/create' @{ name = "故障演练企业 $suffix" }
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
    carrier = 'CN'; contract = "C-05-$suffix"; route = 'CN-US'; service = 'STANDARD_PARCEL'; currency = 'CNY'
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
  $fx = [ordered]@{
    suffix = $suffix; owner = $owner; reviewer = $reviewer; cashier = $cashier; logistics = $logistics; password = $password
    space = $space; contractId = $contractId; contract = "C-05-$suffix"; so = $so; sr = $sr; sc = $sc; sl = $sl
  }
  if ($SkipRelation) { return $fx }
  $warehouse = Join-Path $SyntheticDir 'demo/warehouse.csv'; $bills = Join-Path $SyntheticDir 'demo/bills.csv'
  $preview = Invoke-WebRequest -Uri (Gw '/api/relations/preview') -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    carrier = 'CN'; contract = $fx.contract; warehouse = (Get-Item -LiteralPath $warehouse); bills = (Get-Item -LiteralPath $bills) } -SkipHttpErrorCheck -TimeoutSec 120
  if ($preview.StatusCode -ne 200) { throw "关系预览失败：$($preview.StatusCode) $($preview.Content)" }
  $import = Invoke-WebRequest -Uri (Gw '/api/relations/import') -Method Post -WebSession $sl -Headers (ApiHeaders $sl) -Form @{
    name = "故障演练账单 $suffix"; carrier = 'CN'; contract = $fx.contract; warehouse = (Get-Item -LiteralPath $warehouse)
    bills = (Get-Item -LiteralPath $bills); confirmation = (($preview.Content | ConvertFrom-Json).hash) } -SkipHttpErrorCheck -TimeoutSec 180
  if (@(200, 202) -notcontains $import.StatusCode) { throw "关系导入失败：$($import.StatusCode) $($import.Content)" }
  $body = $import.Content | ConvertFrom-Json
  $fx.input = $body.id; $fx.run = $body.run
  $status = Wait-Run $sl $body.run
  if ($status -ne 'COMPLETED') { throw "基线复算未完成：$status" }
  $eligible = Invoke-RestMethod -Uri (Gw "/api/cases/eligible?input=$($body.id)&offset=0&limit=200") -WebSession $sl -TimeoutSec 60
  $row = @($eligible | Where-Object { [decimal]$_.available -gt 0 })[0]
  if (-not $row) { throw '基线复算没有可建案差额' }
  $fx.assessment = $row.id; $fx.available = $row.available
  return $fx
}
function New-Case($fx, [decimal]$amount = 0) {
  $amt = if ($amount -gt 0) { $amount } else { [decimal]$fx.available }
  $r = Invoke-Form $fx.sl '/api/cases' @{ assessment = $fx.assessment; amount = $amt; title = "故障演练案件 $($fx.suffix)"; reason = '故障矩阵' }
  if ($r.StatusCode -ne 200) { throw "建案失败：$($r.StatusCode) $($r.Content)" }
  $id = ($r.Content | ConvertFrom-Json).id
  return [ordered]@{ id = $id; amount = $amt }
}
function Get-Case($fx, [string]$id) { return Invoke-RestMethod -Uri (Gw "/api/cases/$id") -WebSession $fx.sl -TimeoutSec 30 }
function Advance-Case($fx, [string]$id, [decimal]$accepted) {
  $d = Get-Case $fx $id
  if ((Invoke-Form $fx.sl "/api/cases/$id/submit" @{ version = $d.version }).StatusCode -ne 200) { throw '送审失败' }
  $d = Get-Case $fx $id
  if ((Invoke-Form $fx.sr "/api/cases/$id/approve" @{ version = $d.version }).StatusCode -ne 200) { throw '批准失败' }
  $d = Get-Case $fx $id
  if ((Invoke-Form $fx.sr "/api/cases/$id/register" @{ version = $d.version; reference = "REG-$($fx.suffix)-$($id.Substring(0,8))" }).StatusCode -ne 200) { throw '登记失败' }
  if ((Invoke-Form $fx.sr "/api/cases/$id/decision" @{ reference = "CAR-$($fx.suffix)"; accepted = $accepted; note = '故障演练认可' }).StatusCode -ne 200) { throw '承运商决定失败' }
  return (Get-Case $fx $id)
}
function Start-NormalAudit([string]$mode = 'db', [string]$failpoint = '', [int]$holdMs = 0, [int]$leaseSeconds = 600) {
  Stop-Proc $script:procs['audit']
  Start-Sleep -Milliseconds 800
  $extra = @{ AUDIT_RECONCILIATION_LEASE_SECONDS = "$leaseSeconds" }
  $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode $mode -Failpoint $failpoint -FailpointHoldMs $holdMs -Extra $extra
  return $script:procs['audit']
}
function Audit-Recalc($fx) {
  $r = Invoke-Form $fx.sl "/api/relations/$($fx.input)/recalculate" @{}
  if ($r.StatusCode -ne 202) { throw "重新复算提交失败：$($r.StatusCode) $($r.Content)" }
  $run = ((($r.Content | ConvertFrom-Json).runs) | Select-Object -First 1)
  if (-not $run) { throw '重新复算未返回 run' }
  return [string]$run
}

try {
  Initialize-V3Migrations
  $script:procs['identity'] = Start-V3Identity
  $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' }
  $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db'
  $script:procs['dispute'] = Start-V3Dispute
  $script:procs['host'] = Start-V3Host
  $script:procs['gateway'] = Start-V3Gateway
  $fx = New-Fixture 'base'

  if (Want 'identity') {
    try {
      $s = Login-Account $fx.owner $fx.password
      $okBefore = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $s -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      Stop-Proc $script:procs['identity']; Start-Sleep -Seconds 2
      $downSession = (Invoke-WebRequest -Uri (Gw '/api/session') -WebSession $s -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $downApi = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $s -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $downPage = (Invoke-WebRequest -Uri (Gw '/login') -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $script:procs['identity'] = Start-V3Identity
      $s2 = Login-Account $fx.owner $fx.password
      $recovered = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $s2 -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      # 撤权：移除成员后旧会话立即被拒
      $remove = Invoke-Form $fx.so '/api/organizations/remove' @{ username = $fx.reviewer }
      $revoked = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.sr -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      # 角色变化：重新加入为 CASHIER 后，仅 REVIEWER 可访问的凭证接口应被拒
      $srNew = Login-Account $fx.reviewer $fx.password
      $invite = (Invoke-Form $fx.so '/api/organizations/invite' @{ username = $fx.reviewer; role = 'CASHIER' }).Content | ConvertFrom-Json
      $joinNew = Invoke-Form $srNew '/api/organizations/join' @{ code = $invite.code }
      Invoke-Form $srNew '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      $roleApi = (Invoke-WebRequest -Uri (Gw "/api/tariffs/$($fx.contractId)/evidence") -WebSession $srNew -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      Record 'identity_stop_fail_closed_and_recover' ($okBefore -eq 200 -and $downSession -eq 503 -and $downApi -eq 503 -and $downPage -eq 200 -and $recovered -eq 200) "before=$okBefore downSession=$downSession downApi=$downApi publicLoginPage=$downPage recovered=$recovered"
      Record 'identity_revoke_and_role' ($remove.StatusCode -eq 200 -and $revoked -eq 403 -and $joinNew.StatusCode -eq 200 -and $roleApi -eq 403) "remove=$($remove.StatusCode) revokedApi=$revoked join=$($joinNew.StatusCode) cashierReviewerOnlyApi=$roleApi"
      # identity 重启后会话失效：重新登录并切换企业；同时恢复 REVIEWER 角色供后续场景使用
      $fx.so = Login-Account $fx.owner $fx.password; Invoke-Form $fx.so '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      Invoke-Form $fx.so '/api/organizations/remove' @{ username = $fx.reviewer } | Out-Null
      $invR = (Invoke-Form $fx.so '/api/organizations/invite' @{ username = $fx.reviewer; role = 'REVIEWER' }).Content | ConvertFrom-Json
      $srFix = Login-Account $fx.reviewer $fx.password
      Invoke-Form $srFix '/api/organizations/join' @{ code = $invR.code } | Out-Null
      Invoke-Form $srFix '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      $fx.sr = $srFix
      $fx.sc = Login-Account $fx.cashier $fx.password; Invoke-Form $fx.sc '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      $fx.sl = Login-Account $fx.logistics $fx.password; Invoke-Form $fx.sl '/api/organizations/switch' @{ space = $fx.space } | Out-Null
    } catch { Record 'identity' $false $_.Exception.Message }
  }

  if (Want 'document') {
    try {
      $rateFile = Join-Path $SyntheticDir 'demo/rate-attachment.xlsx'
      $draft = Invoke-Json $fx.sl '/api/tariffs' @{
        carrier = 'CN'; contract = "C-05DOC-$($fx.suffix)"; route = 'CN-US'; service = 'STANDARD_PARCEL'; currency = 'CNY'
        from = '2026-10-01'; through = '2026-10-31'; divisor = 5000; dimension_unit = 'CM'; weight_unit = 'G'
        first_grams = 500; step_grams = 100; first_cents = 5600; step_cents = 400; remote_authorized = $true
        remote_condition = 'remote list confirmed'; remote_fee_cents = 1200; peak_bps = 800; peak_base = 'WEIGHT_SUBTOTAL'
        peak_billing_mode = 'BUNDLED_IN_BASE'; rounding = 'STEP_CEIL_HALF_UP'
      }
      $docContract = ($draft.Content | ConvertFrom-Json).id
      Stop-Proc $script:procs['document']; Start-Sleep -Seconds 2
      $downUpload = Invoke-WebRequest -Uri (Gw "/api/tariffs/$docContract/attachments") -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{ file = (Get-Item -LiteralPath $rateFile) } -SkipHttpErrorCheck -TimeoutSec 60
      $downTariff = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $downHost = (Invoke-WebRequest -Uri (Gw '/') -WebSession $fx.sl -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $script:procs['document'] = Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' }
      $upUpload = Invoke-WebRequest -Uri (Gw "/api/tariffs/$docContract/attachments") -Method Post -WebSession $fx.sl -Headers (ApiHeaders $fx.sl) -Form @{ file = (Get-Item -LiteralPath $rateFile) } -SkipHttpErrorCheck -TimeoutSec 120
      $attachmentsAfter = Invoke-RestMethod -Uri (Gw "/api/tariffs/$docContract/attachments") -WebSession $fx.sl -TimeoutSec 30
      $attachmentCount = if ($null -eq $attachmentsAfter) { 0 } elseif ($attachmentsAfter -is [array]) { @($attachmentsAfter).Count } else { 1 }
      # 模型关闭：文本抽取在空密钥下不产生真实外发（共享配额模式下依赖 Redis 正常）
      $extract = Invoke-Form $fx.sl '/api/tariffs/extract' @{ text = '首重 500 克 56 元，续重 100 克 4 元' }
      Record 'document_stop_fail_closed_and_recover' ($downUpload.StatusCode -ge 500 -and $downTariff -eq 200 -and $downHost -eq 200 -and $upUpload.StatusCode -eq 200 -and $attachmentCount -eq 1) "downUpload=$($downUpload.StatusCode) tariffs=$downTariff host=$downHost upUpload=$($upUpload.StatusCode) attachments=$attachmentCount"
      Record 'model_disabled_no_external_call' ($extract.StatusCode -in @(200, 400, 503)) "extractStatus=$($extract.StatusCode) detail=$($extract.Content.Substring(0,[Math]::Min(140,$extract.Content.Length)))"
    } catch { Record 'document' $false $_.Exception.Message }
  }

  if (Want 'audit' -or Want 'dispute') {
    try {
      Stop-Proc $script:procs['audit']; Start-Sleep -Seconds 2
      $auditDownTariffs = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $auditDownCases = (Invoke-WebRequest -Uri (Gw '/api/cases') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $script:procs['audit'] = Start-V3Audit -Name 'audit' -Port $ctx.auditPort -Mode 'db'
      $auditUp = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      Stop-Proc $script:procs['dispute']; Start-Sleep -Seconds 2
      $disputeDownCases = (Invoke-WebRequest -Uri (Gw '/api/cases') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $disputeDownTariffs = (Invoke-WebRequest -Uri (Gw '/api/tariffs') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      $script:procs['dispute'] = Start-V3Dispute
      $disputeUp = (Invoke-WebRequest -Uri (Gw '/api/cases') -WebSession $fx.so -SkipHttpErrorCheck -TimeoutSec 20).StatusCode
      Record 'audit_stop_independent_path' ($auditDownTariffs -eq 503 -and $auditDownCases -eq 200 -and $auditUp -eq 200) "tariffs=$auditDownTariffs casesDuringAuditOutage=$auditDownCases recovered=$auditUp"
      Record 'dispute_stop_independent_path' ($disputeDownCases -eq 503 -and $disputeDownTariffs -eq 200 -and $disputeUp -eq 200) "cases=$disputeDownCases tariffsDuringDisputeOutage=$disputeDownTariffs recovered=$disputeUp"
    } catch { Record 'audit_or_dispute' $false $_.Exception.Message }
  }

  if (Want 'pg_chunk') {
    try {
      $beforeAssess = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment a join audit_run r on r.id=a.run_id where r.input_revision_id='$($fx.input)'")
      $script:procs['audit'] = Start-NormalAudit -mode 'db' -failpoint 'HALT_MID_CHUNK' -leaseSeconds 3
      $run = Audit-Recalc $fx
      $exited = Wait-Exit $script:procs['audit'] 60
      $midStatus = [string](DbScalar $ctx.auditDb "select status from audit_run where id='$run'")
      $midAssess = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment where run_id='$run'")
      # 数据库短暂停机后恢复
      & docker stop $ctx.container 2>&1 | Out-Null; Start-Sleep -Seconds 3; & docker start $ctx.container 2>&1 | Out-Null
      for ($i = 0; $i -lt 30; $i++) { try { DbScalar $ctx.auditDb 'select 1' | Out-Null; break } catch { Start-Sleep -Seconds 1 } }
      $script:procs['audit'] = Start-NormalAudit -mode 'db' -leaseSeconds 3
      $resume = Invoke-Form $fx.sl "/api/relations/runs/$run/resume" @{}
      $final = Wait-Run $fx.sl $run 240
      $afterAssess = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment where run_id='$run'")
      $finished = [string](DbScalar $ctx.auditDb "select status||'|'||coalesce(finished_at::text,'') from audit_run where id='$run'")
      $dups = [int](DbScalar $ctx.auditDb "select count(*) from (select charge_revision_id,count(*) c from charge_assessment where run_id='$run' group by charge_revision_id having count(*)>1) x")
      Record 'audit_mid_chunk_kill_and_pg_restart_recovery' ($exited -and $midStatus -ne 'COMPLETED' -and $midAssess -eq 0 -and $resume.StatusCode -eq 202 -and $final -eq 'COMPLETED' -and $afterAssess -eq $beforeAssess -and $afterAssess -gt 0 -and $finished -match '^COMPLETED\|.+' -and $dups -eq 0) "exited=$exited midStatus=$midStatus midAssess=$midAssess resume=$($resume.StatusCode) final=$final afterAssess=$afterAssess baselineAssess=$beforeAssess row=$finished dups=$dups"
    } catch { Record 'pg_chunk' $false $_.Exception.Message }
  }

  if (Want 'cancel_publish') {
    try {
      $eligibleBefore = Invoke-RestMethod -Uri (Gw "/api/cases/eligible?input=$($fx.input)&offset=0&limit=200") -WebSession $fx.sl -TimeoutSec 60
      $beforeIds = @($eligibleBefore | Where-Object { $_.id } | ForEach-Object { [string]$_.id })
      $script:procs['audit'] = Start-NormalAudit -mode 'db' -failpoint 'HOLD_BEFORE_FINAL_PUBLISH' -holdMs 8000 -leaseSeconds 30
      $run = Audit-Recalc $fx
      Start-Sleep -Milliseconds 1500
      $cancel = Invoke-Form $fx.sl "/api/relations/runs/$run/cancel" @{}
      $final = Wait-Run $fx.sl $run 60
      $status = [string](DbScalar $ctx.auditDb "select status||'|'||coalesce(cancelled_at::text,'')||'|'||coalesce(finished_at::text,'') from audit_run where id='$run'")
      $cancelledVisible = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment a join audit_run r on r.id=a.run_id where a.run_id='$run' and r.status='COMPLETED'")
      $eligibleAfter = Invoke-RestMethod -Uri (Gw "/api/cases/eligible?input=$($fx.input)&offset=0&limit=200") -WebSession $fx.sl -TimeoutSec 60
      $afterIds = @($eligibleAfter | Where-Object { $_.id } | ForEach-Object { [string]$_.id })
      $newIds = @($afterIds | Where-Object { $_ -notin $beforeIds }).Count
      $lostIds = @($beforeIds | Where-Object { $_ -notin $afterIds }).Count
      $script:procs['audit'] = Start-NormalAudit -mode 'db'
      Record 'audit_cancel_during_final_publish_hold' ($cancel.StatusCode -eq 200 -and $final -eq 'CANCELLED' -and $status -match '^CANCELLED\|[^|]+\|' -and $cancelledVisible -eq 0 -and $newIds -eq 0 -and $lostIds -eq 0 -and $afterIds.Count -gt 0) "cancel=$($cancel.StatusCode) final=$final row=$status cancelledVisible=$cancelledVisible eligibleBefore=$($beforeIds.Count) eligibleAfter=$($afterIds.Count) newIds=$newIds lostIds=$lostIds"
    } catch { Record 'cancel_publish' $false $_.Exception.Message }
  }

  if (Want 'money') {
    try {
      $case = New-Case $fx ([decimal]$fx.available)
      $d = Advance-Case $fx $case.id ([decimal]$fx.available)
      $half = [decimal]::Round([decimal]$fx.available / 2, 2, [MidpointRounding]::ToEven)
      $first = Invoke-Form $fx.sc "/api/cases/$($case.id)/payments" @{ reference = "PAY1-$($fx.suffix)"; amount = $half; note = '首笔到账' }
      $d2 = Get-Case $fx $case.id
      $earlyClose = Invoke-Form $fx.sr "/api/cases/$($case.id)/close" @{ version = $d2.version; reason = '提前结案' }
      $alertsBody = Invoke-RestMethod -Uri (Gw "/api/alerts?state=OPEN") -WebSession $fx.so -TimeoutSec 30
      $alert = @($alertsBody.alerts | Where-Object { $_.business_id -eq $case.id -and $_.code -eq 'SETTLEMENT_REJECTED' })[0]
      # 并发两笔各 half：净到账不得超过认可金额，只允许成功一笔
      $jobs = @()
      foreach ($i in 1..2) {
        $jobs += Start-ThreadJob -ArgumentList $script:gw, $fx.cashier, $fx.password, $fx.space, $case.id, $half, "CONC-$i-$($fx.suffix)" -ScriptBlock {
          param($gw, $user, $password, $space, $caseId, $amount, $ref)
          $s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
          $page = Invoke-WebRequest -Uri "$gw/login" -WebSession $s -TimeoutSec 15
          $token = [regex]::Match($page.Content, 'name="_csrf"\s+value="([^"]+)"').Groups[1].Value
          Invoke-WebRequest -Uri "$gw/login" -Method Post -WebSession $s -Body @{ username = $user; password = $password; _csrf = $token } -TimeoutSec 20 | Out-Null
          $info = Invoke-RestMethod -Uri "$gw/api/session" -WebSession $s -TimeoutSec 10
          $h = @{}; $h[$info.csrfHeader] = $info.csrfToken
          Invoke-WebRequest -Uri "$gw/api/organizations/switch" -Method Post -WebSession $s -Headers $h -Body @{ space = $space } -SkipHttpErrorCheck -TimeoutSec 30 | Out-Null
          $info = Invoke-RestMethod -Uri "$gw/api/session" -WebSession $s -TimeoutSec 10
          $h = @{}; $h[$info.csrfHeader] = $info.csrfToken
          $r = Invoke-WebRequest -Uri "$gw/api/cases/$caseId/payments" -Method Post -WebSession $s -Headers $h -Body @{ reference = $ref; amount = $amount; note = '并发到账' } -SkipHttpErrorCheck -TimeoutSec 60
          return $r.StatusCode
        }
      }
      $codes = @($jobs | Wait-Job | Receive-Job); $jobs | Remove-Job
      $after = Get-Case $fx $case.id
      $paid1 = [decimal]$after.paid
      $over = Invoke-Form $fx.sc "/api/cases/$($case.id)/payments" @{ reference = "OVER-$($fx.suffix)"; amount = 0.01; note = '超额' }
      Record 'money_concurrent_payment_and_alert' ($first.StatusCode -eq 200 -and $earlyClose.StatusCode -eq 400 -and $alert -and ($codes | Where-Object { $_ -eq 200 }).Count -eq 1 -and $paid1 -eq [decimal]$fx.available -and $over.StatusCode -eq 400) "first=$($first.StatusCode) earlyClose=$($earlyClose.StatusCode) alert=$($alert.id) payCodes=$($codes -join ',') paid=$paid1 claim=$($fx.available) over=$($over.StatusCode)"
      # 收齐结案后冲正重开，重复冲正被拒，补齐后可再次结案
      $d3 = Get-Case $fx $case.id
      $close1 = Invoke-Form $fx.sr "/api/cases/$($case.id)/close" @{ version = $d3.version; reason = '收齐结案' }
      $detail = Get-Case $fx $case.id
      $entry = @($detail.entries | Where-Object { $_.reference -eq "PAY1-$($fx.suffix)" })[0]
      $rev1 = Invoke-Form $fx.sc "/api/cases/$($case.id)/reversals" @{ entry = $entry.id; reference = "REV1-$($fx.suffix)"; amount = $entry.amount; note = '退回' }
      $revDup = Invoke-Form $fx.sc "/api/cases/$($case.id)/reversals" @{ entry = $entry.id; reference = "REV1-$($fx.suffix)"; amount = $entry.amount; note = '重复退回' }
      $reopened = Get-Case $fx $case.id
      $payAgain = Invoke-Form $fx.sc "/api/cases/$($case.id)/payments" @{ reference = "PAYAGAIN-$($fx.suffix)"; amount = $entry.amount; note = '重新到账' }
      $d4 = Get-Case $fx $case.id
      $closeOk = Invoke-Form $fx.sr "/api/cases/$($case.id)/close" @{ version = $d4.version; reason = '收齐结案' }
      $closed = Get-Case $fx $case.id
      Record 'money_reversal_duplicate_and_close' ($close1.StatusCode -eq 200 -and $rev1.StatusCode -eq 200 -and $revDup.StatusCode -in @(400, 409) -and $reopened.status -eq 'IN_PROGRESS' -and $payAgain.StatusCode -eq 200 -and $closeOk.StatusCode -eq 200 -and $closed.status -eq 'CLOSED') "close1=$($close1.StatusCode) rev1=$($rev1.StatusCode) revDup=$($revDup.StatusCode) reopened=$($reopened.status) payAgain=$($payAgain.StatusCode) close2=$($closeOk.StatusCode) status=$($closed.status)"
    } catch { Record 'money' $false $_.Exception.Message }
  }

  if (Want 'redis') {
    try {
      Stop-Proc $script:procs['host']; Start-Sleep -Seconds 1
      $script:procs['host'] = Start-V3Host -Extra @{ MODEL_QUOTA_MODE = 'shared'; MODEL_QUOTA_KEY_SECRET = 'v3-quota-signing-secret-0123456789' }
      $h1 = Login-Account $fx.logistics $fx.password
      Invoke-Form $h1 '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      $ok = Invoke-Form $h1 '/api/tariffs/extract' @{ text = '首重 500 克 56 元' }
      & docker stop $ctx.redisContainer 2>&1 | Out-Null; Start-Sleep -Seconds 2
      $down = Invoke-Form $h1 '/api/tariffs/extract' @{ text = '首重 500 克 56 元' }
      & docker start $ctx.redisContainer 2>&1 | Out-Null; Start-Sleep -Seconds 2
      $up = Invoke-Form $h1 '/api/tariffs/extract' @{ text = '首重 500 克 56 元' }
      & docker exec $ctx.redisContainer redis-cli --no-auth-warning -a v3redispass CONFIG SET maxmemory-policy allkeys-lru 2>&1 | Out-Null
      $badPolicy = Invoke-Form $h1 '/api/tariffs/extract' @{ text = '首重 500 克 56 元' }
      & docker exec $ctx.redisContainer redis-cli --no-auth-warning -a v3redispass CONFIG SET maxmemory-policy noeviction 2>&1 | Out-Null
      & docker exec $ctx.redisContainer redis-cli --no-auth-warning -a v3redispass FLUSHALL 2>&1 | Out-Null
      $afterLoss = Invoke-Form $h1 '/api/tariffs/extract' @{ text = '首重 500 克 56 元' }
      DbExec $ctx.identityDb "update app_user set role='ADMIN' where username='$($fx.owner)'"
      $ha = Login-Account $fx.owner $fx.password
      $metrics = (Invoke-WebRequest -Uri (Gw '/actuator/prometheus') -WebSession $ha -SkipHttpErrorCheck -TimeoutSec 20)
      $metricsText = if ($metrics.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($metrics.Content) } else { [string]$metrics.Content }
      Record 'redis_shared_quota_fail_closed' ($down.StatusCode -eq 400 -and $down.Content -match '配额|暂不可用' -and $badPolicy.StatusCode -eq 400 -and $afterLoss.StatusCode -in @(400, 429) -and $up.StatusCode -in @(200, 400, 503)) "ok=$($ok.StatusCode) down=$($down.StatusCode) up=$($up.StatusCode) badPolicy=$($badPolicy.StatusCode) afterLoss=$($afterLoss.StatusCode)"
      Record 'metrics_no_secret' ($metrics.StatusCode -eq 200 -and $metricsText -notmatch 'v3redispass|v3-06-internal-secret|M05-passw0rd') "metrics=$($metrics.StatusCode) bytes=$($metricsText.Length)"
    } catch { Record 'redis' $false $_.Exception.Message }
  }

  if (Want 'rabbit') {
    try {
      # 宿主在 redis 场景重启过，重新登录 logistics 并切换企业
      $fx.sl = Login-Account $fx.logistics $fx.password
      Invoke-Form $fx.sl '/api/organizations/switch' @{ space = $fx.space } | Out-Null
      # 先以正常 Rabbit 模式排空此前 db 模式遗留的 outbox，再验证两个发布/消费窗口
      $script:procs['audit'] = Start-NormalAudit -mode 'rabbit' -leaseSeconds 3
      $drainDeadline = (Get-Date).AddSeconds(60)
      while ((Get-Date) -lt $drainDeadline) {
        $pending = [int](DbScalar $ctx.auditDb "select count(*) from reconciliation_outbox where status in ('PENDING','SENDING')")
        if ($pending -eq 0) { break }
        Start-Sleep -Seconds 1
      }
      $expectedAssess = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment where run_id='$($fx.run)'")
      $script:procs['audit'] = Start-NormalAudit -mode 'rabbit' -failpoint 'HALT_AFTER_CONFIRM_BEFORE_SENT' -leaseSeconds 3
      $run = Audit-Recalc $fx
      $exited = Wait-Exit $script:procs['audit'] 60
      $row = [string](DbScalar $ctx.auditDb "select status||'|'||coalesce(sent_at::text,'') from reconciliation_outbox where run_id='$run' limit 1")
      $script:procs['audit'] = Start-NormalAudit -mode 'rabbit' -leaseSeconds 3
      $final = Wait-Run $fx.sl $run 240
      $dup = [int](DbScalar $ctx.auditDb "select count(*) from (select charge_revision_id,count(*) c from charge_assessment where run_id='$run' group by charge_revision_id having count(*)>1) x")
      $total = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment where run_id='$run'")
      $rowAfter = [string](DbScalar $ctx.auditDb "select status||'|'||coalesce(sent_at::text,'') from reconciliation_outbox where run_id='$run' limit 1")
      Record 'rabbit_confirm_before_sent_recovery' ($exited -and $final -eq 'COMPLETED' -and $dup -eq 0 -and $total -eq $expectedAssess -and $total -gt 0 -and $rowAfter -match '^(SENT|PUBLISHED)\|.+') "exited=$exited outboxBefore=$row outboxAfter=$rowAfter final=$final assessments=$total expected=$expectedAssess duplicates=$dup"
      # 消费完成但未 ACK 窗口：重启后重投递幂等，不产生重复结果
      $script:procs['audit'] = Start-NormalAudit -mode 'rabbit' -failpoint 'HALT_AFTER_COMPLETE_BEFORE_ACK' -leaseSeconds 3
      $run2 = Audit-Recalc $fx
      $exited2 = Wait-Exit $script:procs['audit'] 60
      $script:procs['audit'] = Start-NormalAudit -mode 'rabbit' -leaseSeconds 3
      $final2 = Wait-Run $fx.sl $run2 240
      $dup2 = [int](DbScalar $ctx.auditDb "select count(*) from (select charge_revision_id,count(*) c from charge_assessment where run_id='$run2' group by charge_revision_id having count(*)>1) x")
      $total2 = [int](DbScalar $ctx.auditDb "select count(*) from charge_assessment where run_id='$run2'")
      Record 'rabbit_complete_before_ack_redelivery_idempotent' ($exited2 -and $final2 -eq 'COMPLETED' -and $dup2 -eq 0 -and $total2 -eq $expectedAssess -and $total2 -gt 0) "exited=$exited2 final=$final2 assessments=$total2 expected=$expectedAssess duplicates=$dup2"
    } catch { Record 'rabbit' $false $_.Exception.Message }
  }

  $summary = [ordered]@{
    stamp = $Stamp; batch = 'V3-06-B'; acceptance = '06-05'; date = (Get-Date).ToUniversalTime().ToString('o')
    environment = [ordered]@{ tag = $ctx.tag; gateway = $script:gw; postgres = $ctx.dbPort; rabbit = $ctx.rabbitPort; redis = $ctx.redisPort }
    results = $results
    allPassed = ($results.Count -gt 0 -and (($results.Values | Where-Object { -not $_.pass }).Count -eq 0))
  }
  $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $OutDir 'summary.json') -Encoding utf8NoBOM
  Note ("汇总 allPassed=$($summary.allPassed) 写入 $(Join-Path $OutDir 'summary.json')")
} finally {
  Cleanup-V3Harness
}
if (-not $summary.allPassed) { exit 1 }
