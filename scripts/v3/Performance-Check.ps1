# V3-06-C 性能与容量对照（06-06）
# 用法：pwsh -File scripts/v3/Performance-Check.ps1 -Topology monolith|four -Stamp <stamp>
param(
  [Parameter(Mandatory = $true)][ValidateSet('monolith', 'four')][string]$Topology,
  [string]$Stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'),
  [string]$OutDir = ''
)
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'V3Harness.psm1') -Force
if (-not $OutDir) { $OutDir = "reports/v3-microservices/V3-06/C/$Stamp/$Topology" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$env:JAVA_TOOL_OPTIONS = '-Xmx2g'
$node = 'node'
$script:bench = Join-Path $PSScriptRoot 'bench-v3.mjs'
$script:gw = ''
$script:direct = ''
$script:extraProcs = @()
$script:adminSession = $null
$script:procs = @{}
$script:startTime = (Get-Date).AddMinutes(-3)

function Start-Stack([string]$tag) {
  if ($Topology -eq 'monolith') {
    $script:ctx = Initialize-V3Harness -Stamp $tag -OutDir $OutDir -Tag $tag -DbPort 55470 -RabbitPort 56870 -RedisPort 56470 `
      -IdentityPort 8668 -DocumentPort 8667 -AuditPort 8665 -DisputePort 8664 -GatewayPort 8669 -HostPort 8660 -BootPort 8661
  } else {
    $script:ctx = Initialize-V3Harness -Stamp $tag -OutDir $OutDir -Tag $tag -DbPort 55471 -RabbitPort 56871 -RedisPort 56471 `
      -IdentityPort 8768 -DocumentPort 8767 -AuditPort 8765 -DisputePort 8764 -GatewayPort 8769 -HostPort 8760 -BootPort 8761
  }
  $script:gw = "http://127.0.0.1:$($script:ctx.gatewayPort)"
  $script:direct = "http://127.0.0.1:$($script:ctx.hostPort)"
  $script:procs = @{}; $script:extraProcs = @(); $script:adminSession = $null; $script:startTime = (Get-Date).AddMinutes(-3)
  Initialize-V3Migrations
  $script:procs['identity'] = First-Proc (Start-V3Identity)
  if ($Topology -eq 'monolith') {
    $script:procs['host'] = First-Proc (Start-V3Host -RemoteDisabled -Args @('--audit.role=all'))
    $script:procs['gateway'] = First-Proc (Start-V3Gateway)
  } else {
    $script:procs['document'] = First-Proc (Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' })
    $script:procs['audit'] = First-Proc (Start-V3Audit -Name 'audit' -Role 'web' -Port $script:ctx.auditPort -Mode 'db')
    $script:procs['dispute'] = First-Proc (Start-V3Dispute)
    $script:procs['host'] = First-Proc (Start-V3Host -Extra @{ AUDIT_REMOTE_TIMEOUT_MS = '3600000' })
    $script:procs['gateway'] = First-Proc (Start-V3Gateway)
    Set-Workers 1
  }
}
function Reset-Stack([string]$logSuffix) {
  Stop-ExtraWorkers
  Cleanup-V3Harness
  Get-ChildItem -LiteralPath $OutDir -Filter '*.log' -ErrorAction SilentlyContinue | ForEach-Object { Move-Item -LiteralPath $_.FullName -Destination (Join-Path $OutDir ($_.BaseName + $logSuffix + $_.Extension)) -Force }
}

function Pct($values, [double]$p) {
  $s = @($values | Where-Object { $_ -ne $null } | Sort-Object)
  if ($s.Count -eq 0) { return $null }
  $i = [Math]::Max(0, [Math]::Ceiling($s.Count * $p) - 1)
  return [double]$s[$i]
}
function Median($values) { $s = @($values | Where-Object { $_ -ne $null } | Sort-Object); if ($s.Count -eq 0) { return $null }; if ($s.Count % 2 -eq 1) { return [double]$s[[int](($s.Count - 1) / 2)] }; return ([double]$s[$s.Count / 2 - 1] + [double]$s[$s.Count / 2]) / 2 }
function Clean-SqlOutput([string]$raw) { return ((@($raw -split "\r?\n" | Where-Object { $_ -notmatch '^Picked up JAVA_TOOL_OPTIONS' -and $_.Trim() -ne '' })) -join "`n") }
function DbValue([string]$db, [string]$sql) { $lines = @((Clean-SqlOutput ([string](DbScalar $db $sql))) -split "`n"); return $lines[-1].Trim() }
function Run-Node([string]$cmd, [hashtable]$envs = @{}) {
  $all = @{ PERF_BASE = $script:gw }
  foreach ($k in $envs.Keys) { $all[$k] = $envs[$k] }
  $saved = @{}
  foreach ($k in $all.Keys) { $saved[$k] = [Environment]::GetEnvironmentVariable($k); [Environment]::SetEnvironmentVariable($k, [string]$all[$k]) }
  try {
    $out = & $node $script:bench $cmd $OutDir 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "node $cmd 失败($LASTEXITCODE): $($out.Substring(0, [Math]::Min(900, $out.Length)))" }
    Note ("node $cmd OK " + $out.Trim().Split("`n")[-1].Trim())
    return $out.Trim()
  } finally {
    foreach ($k in $saved.Keys) {
      if ($null -eq $saved[$k]) { Remove-Item -LiteralPath "Env:$k" -ErrorAction SilentlyContinue } else { [Environment]::SetEnvironmentVariable($k, $saved[$k]) }
    }
  }
}
function First-Proc($x) { return (@($x) | Where-Object { $_ -is [System.Diagnostics.Process] } | Select-Object -First 1) }
function Stop-ExtraWorkers {
  foreach ($p in $script:extraProcs) { $q = First-Proc $p; if ($q) { Stop-Proc $q } }
  $script:extraProcs = @()
  foreach ($f in Get-ChildItem -LiteralPath "work/$($script:ctx.tag)/run" -Filter '*.pid' -ErrorAction SilentlyContinue) {
    if ($f.BaseName -notmatch '^(host-extra-\d+|audit-w\d+)$') { continue }
    $pidText = Get-Content -LiteralPath $f.FullName -Raw -ErrorAction SilentlyContinue
    $procId = 0
    if ($pidText -and [int]::TryParse($pidText.Trim(), [ref]$procId)) {
      $p = Get-Process -Id $procId -ErrorAction SilentlyContinue
      if ($p -and $p.StartTime -ge $script:startTime) { Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue }
    }
    Remove-Item -LiteralPath $f.FullName -Force -ErrorAction SilentlyContinue
  }
}
function Set-Workers([int]$n) {
  Stop-ExtraWorkers
  if ($Topology -eq 'monolith') {
    for ($i = 1; $i -lt $n; $i++) {
      $p = First-Proc (Start-V3Host -Name "host-extra-$i" -Port ($script:ctx.hostPort + 10 + $i) -RemoteDisabled -Extra @{ SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = '8' } -Args @('--audit.role=all'))
      if ($p) { $script:extraProcs += $p }
    }
  } else {
    for ($i = 0; $i -lt $n; $i++) {
      $p = First-Proc (Start-V3Audit -Name "audit-w$i" -Role 'worker' -Port ($script:ctx.auditPort + 10 + $i) -Mode 'db')
      if ($p) { $script:extraProcs += $p }
    }
  }
}
function Init-AdminSession([string]$username, [string]$password) {
  DbExec $script:ctx.identityDb "update app_user set role='ADMIN' where username='$username'"
  $script:adminSession = Login-Account $username $password
}
function Get-GcMetrics([string]$baseUrl) {
  try {
    $r = Invoke-WebRequest -Uri "$baseUrl/actuator/prometheus" -WebSession $script:adminSession -SkipHttpErrorCheck -TimeoutSec 15
    if ($r.StatusCode -ne 200) { return @{ available = $false; status = $r.StatusCode } }
    $text = if ($r.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($r.Content) } else { [string]$r.Content }
    $sum = 0.0; $cnt = 0.0
    foreach ($line in ($text -split "`n")) {
      if ($line -match '^jvm_gc_pause_seconds_sum(\{[^}]*\})?\s+([0-9.eE+-]+)') { $sum += [double]$Matches[2] }
      if ($line -match '^jvm_gc_pause_seconds_count(\{[^}]*\})?\s+([0-9.eE+-]+)') { $cnt += [double]$Matches[2] }
    }
    return @{ available = $true; pauseSeconds = [Math]::Round($sum, 3); count = [int]$cnt }
  } catch { return @{ available = $false; error = $_.Exception.Message.Substring(0, [Math]::Min(120, $_.Exception.Message.Length)) } }
}
function Get-ResourceSnapshot([string]$label) {
  $procs = [ordered]@{}
  $runDir = "work/$($script:ctx.tag)/run"
  foreach ($f in Get-ChildItem -LiteralPath $runDir -Filter '*.pid' -ErrorAction SilentlyContinue) {
    $name = $f.BaseName
    if ($name -notmatch '^(host|host-extra-\d+|identity|gateway|document|audit|audit-w\d+|dispute)$') { continue }
    $pidText = Get-Content -LiteralPath $f.FullName -Raw -ErrorAction SilentlyContinue
    if (-not $pidText) { continue }
    $procId = 0; if (-not [int]::TryParse($pidText.Trim(), [ref]$procId)) { continue }
    $p = Get-Process -Id $procId -ErrorAction SilentlyContinue
    if ($p -and $p.StartTime -ge $script:startTime) {
      $procs[$name] = @{ pid = $procId; cpuSeconds = [Math]::Round($p.CPU, 2); rssBytes = $p.WorkingSet64; peakRssBytes = $p.PeakWorkingSet64; threads = $p.Threads.Count }
    }
  }
  $dbStats = [ordered]@{}
  foreach ($pair in @(@('host', $script:ctx.hostDb), @('audit', $script:ctx.auditDb))) {
    try {
      $json = Clean-SqlOutput ([string](Sql-Run 'postgres' "select json_build_object('commits',xact_commit,'rollbacks',xact_rollback,'connections',(select count(*) from pg_stat_activity where datname='$($pair[1])'),'active',(select count(*) from pg_stat_activity where datname='$($pair[1])' and state='active'),'lockWaits',(select count(*) from pg_stat_activity where wait_event_type='Lock'),'dbSizeBytes',pg_database_size('$($pair[1])')) from pg_stat_database where datname='$($pair[1])'"))
      $dbStats[$pair[0]] = ($json | ConvertFrom-Json)
    } catch { $dbStats[$pair[0]] = @{ error = $_.Exception.Message.Substring(0, [Math]::Min(120, $_.Exception.Message.Length)) } }
  }
  $gc = [ordered]@{ host = (Get-GcMetrics "http://127.0.0.1:$($script:ctx.hostPort)") }
  if ($Topology -eq 'four') { $gc['document'] = (Get-GcMetrics "http://127.0.0.1:$($script:ctx.documentPort)"); $gc['audit'] = (Get-GcMetrics "http://127.0.0.1:$($script:ctx.auditPort)") }
  $snap = [ordered]@{ label = $label; utc = (Get-Date).ToUniversalTime().ToString('o'); topology = $Topology; processes = $procs; database = $dbStats; gc = $gc }
  $snap | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $OutDir "snapshot-$label.json") -Encoding utf8NoBOM
  return $snap
}
function Enrich-W2([int]$workers, [string]$fileName, [bool]$thresholdGate = $false) {
  $j = Get-Content -LiteralPath (Join-Path $OutDir 'w2-result.json') -Raw | ConvertFrom-Json
  $db = if ($Topology -eq 'monolith') { $script:ctx.hostDb } else { $script:ctx.auditDb }
  $all = New-Object System.Collections.ArrayList
  foreach ($round in $j.rounds) {
    foreach ($s in $round.samples) {
      if ($s.error) { continue }
      $q = "select round(extract(epoch from (r.started_at-r.created_at))*1000,2)||'|'||round(extract(epoch from (r.finished_at-r.started_at))*1000,2)||'|'||coalesce(r.statistics->>'expected_total','')||'|'||(select count(*) from charge_assessment a where a.run_id=r.id)||'|'||(select count(distinct charge_revision_id) from charge_assessment a where a.run_id=r.id) from audit_run r where r.id='$($s.run)'"
      $parts = (DbValue $db $q) -split '\|'
      $s | Add-Member -NotePropertyName queueMs -NotePropertyValue ([double]$parts[0]) -Force
      $s | Add-Member -NotePropertyName executeMs -NotePropertyValue ([double]$parts[1]) -Force
      $s | Add-Member -NotePropertyName expectedTotal -NotePropertyValue $parts[2] -Force
      $s | Add-Member -NotePropertyName assessmentRows -NotePropertyValue ([int]$parts[3]) -Force
      $s | Add-Member -NotePropertyName distinctChargeRows -NotePropertyValue ([int]$parts[4]) -Force
      [void]$all.Add($s)
    }
    $ok = @($round.samples | Where-Object { -not $_.error })
    $round | Add-Member -NotePropertyName runs -NotePropertyValue $ok.Count -Force
    $round | Add-Member -NotePropertyName submitMs -NotePropertyValue @{ p50 = (Pct @($ok | ForEach-Object { $_.submitMs }) 0.5); p95 = (Pct @($ok | ForEach-Object { $_.submitMs }) 0.95); p99 = (Pct @($ok | ForEach-Object { $_.submitMs }) 0.99) } -Force
    $round | Add-Member -NotePropertyName queueMs -NotePropertyValue @{ p50 = (Pct @($ok | ForEach-Object { $_.queueMs }) 0.5); p95 = (Pct @($ok | ForEach-Object { $_.queueMs }) 0.95); p99 = (Pct @($ok | ForEach-Object { $_.queueMs }) 0.99) } -Force
    $round | Add-Member -NotePropertyName executeMs -NotePropertyValue @{ p50 = (Pct @($ok | ForEach-Object { $_.executeMs }) 0.5); p95 = (Pct @($ok | ForEach-Object { $_.executeMs }) 0.95); p99 = (Pct @($ok | ForEach-Object { $_.executeMs }) 0.99) } -Force
    $round | Add-Member -NotePropertyName endToEndMs -NotePropertyValue @{ p50 = (Pct @($ok | ForEach-Object { $_.e2eMs }) 0.5); p95 = (Pct @($ok | ForEach-Object { $_.e2eMs }) 0.95); p99 = (Pct @($ok | ForEach-Object { $_.e2eMs }) 0.99) } -Force
    $round | Add-Member -NotePropertyName completedRunsPerSecond -NotePropertyValue ([Math]::Round($ok.Count / ($round.durationMs / 1000), 4)) -Force
  }
  $expected = ''
  if ($all.Count -gt 0) { $expected = [string]$all[0].expectedTotal }
  $bad = @($all | Where-Object { $_.status -ne 'COMPLETED' -or $_.assessmentRows -ne 1200 -or $_.distinctChargeRows -ne 1200 -or $_.expectedTotal -ne $expected })
  $distinctRuns = @($all | ForEach-Object { $_.run } | Sort-Object -Unique).Count
  $j | Add-Member -NotePropertyName topology -NotePropertyValue $Topology -Force
  $j | Add-Member -NotePropertyName workerProcesses -NotePropertyValue $workers -Force
  $j | Add-Member -NotePropertyName correctness -NotePropertyValue @{ expectedTotal = $expected; checkedRuns = $all.Count; distinctRuns = $distinctRuns; badRuns = $bad.Count; ok = ($bad.Count -eq 0 -and $all.Count -gt 0 -and $distinctRuns -eq $all.Count -and $expected -ne '') } -Force
  $steady = @($j.rounds | Where-Object { $_.round -ge 2 })
  $eval = [ordered]@{
    executeP50SteadyMedian = (Median @($steady | ForEach-Object { $_.executeMs.p50 }))
    endToEndP95SteadyMedian = (Median @($steady | ForEach-Object { $_.endToEndMs.p95 }))
    endToEndP95Round1 = $j.rounds[0].endToEndMs.p95
    throughputSteadyMedian = (Median @($steady | ForEach-Object { $_.completedRunsPerSecond }))
    throughputRound1 = $j.rounds[0].completedRunsPerSecond
  }
  if ($thresholdGate) {
    $eval.pass = ($j.correctness.ok -and $j.errors.Count -eq 0 -and $eval.executeP50SteadyMedian -le 1300 -and $eval.endToEndP95SteadyMedian -le 5375 -and $eval.endToEndP95Round1 -le 13077 -and $eval.throughputSteadyMedian -ge 0.20)
  } else {
    $eval.pass = ($j.correctness.ok -and $j.errors.Count -eq 0)
  }
  $eval.thresholdGate = $thresholdGate
  $j | Add-Member -NotePropertyName thresholds -NotePropertyValue $eval -Force
  $j | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $OutDir $fileName) -Encoding utf8NoBOM
  return $j
}
function Evaluate-W1($j) {
  $errs = @($j.rounds | ForEach-Object { $_.errors } | Measure-Object -Sum).Sum
  $ops = @($j.rounds | ForEach-Object { $_.ops } | Measure-Object -Sum).Sum
  $cancelTotal = @($j.rounds | ForEach-Object { $_.cancel.count } | Measure-Object -Sum).Sum
  $cancelOk = @($j.rounds | ForEach-Object { $_.cancel.cancelled } | Measure-Object -Sum).Sum
  $steady = @($j.rounds | Where-Object { $_.round -ge 2 })
  $eval = [ordered]@{
    ops = $ops; errors = $errs; businessConflicts = $j.businessConflicts; conflictByGroup = $j.conflictByGroup
    cancelTotal = $cancelTotal; cancelCancelled = $cancelOk
    p50SteadyMedian = (Median @($steady | ForEach-Object { $_.latencyMs.p50 }))
    p95SteadyMedian = (Median @($steady | ForEach-Object { $_.latencyMs.p95 }))
    p99SteadyMedian = (Median @($steady | ForEach-Object { $_.latencyMs.p99 }))
    recalcE2eP95SteadyMedian = (Median @($steady | ForEach-Object { $_.recalcE2eMs.p95 }))
    throughputSteadyMedian = (Median @($steady | ForEach-Object { $_.opsPerSecond }))
    throughputRound1 = $j.rounds[0].opsPerSecond
    perRound = @($j.rounds | ForEach-Object { @{ round = $_.round; ops = $_.ops; errors = $_.errors; businessConflicts = $_.businessConflicts; opsPerSecond = $_.opsPerSecond; p50 = $_.latencyMs.p50; p95 = $_.latencyMs.p95; p99 = $_.latencyMs.p99; recalcE2eP95 = $_.recalcE2eMs.p95; cancel = $_.cancel } })
  }
  $eval.pass = ($errs -eq 0 -and $ops -ge 3000 -and $cancelTotal -gt 0 -and $cancelTotal -eq $cancelOk -and $eval.p50SteadyMedian -le 67 -and $eval.p95SteadyMedian -le 3494 -and $eval.recalcE2eP95SteadyMedian -le 5222 -and $eval.throughputSteadyMedian -ge 8.8)
  $j | Add-Member -NotePropertyName thresholds -NotePropertyValue $eval -Force
  $j | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $OutDir 'w1-result.json') -Encoding utf8NoBOM
  return $eval
}
function Enrich-Large {
  $j = Get-Content -LiteralPath (Join-Path $OutDir 'large-result.json') -Raw | ConvertFrom-Json
  $st = Get-Content -LiteralPath (Join-Path $OutDir 'large-state.json') -Raw | ConvertFrom-Json
  $db = if ($Topology -eq 'monolith') { $script:ctx.hostDb } else { $script:ctx.auditDb }
  $impQ = "select coalesce(r.statistics->>'expected_total','')||'|'||(select count(*) from charge_assessment a where a.run_id=r.id)||'|'||(select count(distinct charge_revision_id) from charge_assessment a where a.run_id=r.id) from audit_run r where r.id='$($st.importRun)'"
  $impParts = (DbValue $db $impQ) -split '\|'
  $expected = $impParts[0]
  foreach ($r in $j.rounds) {
    $q = "select round(extract(epoch from (r.started_at-r.created_at))*1000,2)||'|'||round(extract(epoch from (r.finished_at-r.started_at))*1000,2)||'|'||coalesce(r.statistics->>'expected_total','')||'|'||(select count(*) from charge_assessment a where a.run_id=r.id)||'|'||(select count(distinct charge_revision_id) from charge_assessment a where a.run_id=r.id) from audit_run r where r.id='$($r.run)'"
    $p = (DbValue $db $q) -split '\|'
    $r | Add-Member -NotePropertyName queueMs -NotePropertyValue ([double]$p[0]) -Force
    $r | Add-Member -NotePropertyName executeMs -NotePropertyValue ([double]$p[1]) -Force
    $r | Add-Member -NotePropertyName expectedTotal -NotePropertyValue $p[2] -Force
    $r | Add-Member -NotePropertyName assessmentRows -NotePropertyValue ([int]$p[3]) -Force
    $r | Add-Member -NotePropertyName distinctChargeRows -NotePropertyValue ([int]$p[4]) -Force
  }
  $rows = [int]$st.rows
  $bad = @($j.rounds | Where-Object { $_.status -ne 'COMPLETED' -or $_.assessmentRows -ne $rows -or $_.distinctChargeRows -ne $rows -or $_.expectedTotal -ne $expected })
  $w2Path = Join-Path $OutDir 'w2-fixed.json'
  $ratioOk = $true; $w2Expected = ''
  if (Test-Path -LiteralPath $w2Path) {
    $w2 = Get-Content -LiteralPath $w2Path -Raw | ConvertFrom-Json
    $w2Expected = [string]$w2.correctness.expectedTotal
    if ($w2Expected -and $expected) { $ratioOk = ([decimal]$w2Expected * [decimal]$rows / [decimal]1200 -eq [decimal]$expected) }
  }
  $j | Add-Member -NotePropertyName topology -NotePropertyValue $Topology -Force
  $j | Add-Member -NotePropertyName importRun -NotePropertyValue $st.importRun -Force
  $j | Add-Member -NotePropertyName correctness -NotePropertyValue @{ rows = $rows; expectedTotal = $expected; importAssessmentRows = [int]$impParts[1]; importDistinctChargeRows = [int]$impParts[2]; checkedRuns = $j.rounds.Count; badRuns = $bad.Count; ratioWith1200Ok = $ratioOk; w2Expected1200 = $w2Expected; ok = ($bad.Count -eq 0 -and $j.rounds.Count -ge 3 -and [int]$impParts[1] -eq $rows -and [int]$impParts[2] -eq $rows -and $ratioOk) } -Force
  $j | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $OutDir 'large-result.json') -Encoding utf8NoBOM
  return $j
}

$summary = [ordered]@{ topology = $Topology; stamp = $Stamp; date = (Get-Date).ToUniversalTime().ToString('o'); javaToolOptions = '-Xmx2g'; base = ''; largeBase = ''; checks = [ordered]@{}; snapshots = [ordered]@{} }
try {
  # 栈 A：W2 1200 票（固定/扩容）；四服务另含文档隔离场景
  Start-Stack $(if ($Topology -eq 'monolith') { 'perf-mono' } else { 'perf-four' })
  $summary.base = $script:gw
  Run-Node 'seed-w2' | Out-Null
  $w2State = Get-Content -LiteralPath (Join-Path $OutDir 'w2-state.json') -Raw | ConvertFrom-Json
  Init-AdminSession $w2State.tenants[0].accounts.owner.username $w2State.tenants[0].accounts.owner.password
  $summary.snapshots['w2-before'] = Get-ResourceSnapshot 'w2-before'
  Set-Workers 1
  Run-Node 'run-w2' @{ PERF_ROUNDS = '3'; PERF_W2_RUNS = '30'; PERF_W2_CONCURRENCY = '1' } | Out-Null
  $w2fixed = Enrich-W2 1 'w2-fixed.json' $true
  $summary.checks['w2_fixed'] = [ordered]@{ pass = $w2fixed.thresholds.pass; correctness = $w2fixed.correctness.ok; executeP50 = $w2fixed.thresholds.executeP50SteadyMedian; e2eP95 = $w2fixed.thresholds.endToEndP95SteadyMedian; e2eP95Round1 = $w2fixed.thresholds.endToEndP95Round1; throughput = $w2fixed.thresholds.throughputSteadyMedian; throughputRound1 = $w2fixed.thresholds.throughputRound1; errors = $w2fixed.errors.Count }
  foreach ($w in @(1, 2, 4)) {
    Set-Workers $w
    Run-Node 'run-w2' @{ PERF_ROUNDS = '3'; PERF_W2_RUNS = '30'; PERF_W2_CONCURRENCY = '4' } | Out-Null
    $w2 = Enrich-W2 $w "w2-scale-$w.json" $false
    $summary.checks["w2_scale_$w"] = [ordered]@{ pass = $w2.thresholds.pass; correctness = $w2.correctness.ok; executeP50 = $w2.thresholds.executeP50SteadyMedian; e2eP95 = $w2.thresholds.endToEndP95SteadyMedian; throughput = $w2.thresholds.throughputSteadyMedian; errors = $w2.errors.Count }
    Stop-ExtraWorkers
  }
  $summary.snapshots['w2-after'] = Get-ResourceSnapshot 'w2-after'
  if ($Topology -eq 'four') { Set-Workers 1 }

  # 文档隔离（仅四服务拓扑，使用栈 A）
  if ($Topology -eq 'four') {
    Run-Node 'seed-isolation' | Out-Null
    $isoResults = [ordered]@{}
    function Invoke-Iso([string]$scenario) {
      $b = Get-ResourceSnapshot "iso-$scenario-before"
      Run-Node 'run-isolation' @{ PERF_SCENARIO = $scenario } | Out-Null
      $a = Get-ResourceSnapshot "iso-$scenario-after"
      $r = Get-Content -LiteralPath (Join-Path $OutDir "isolation-$scenario.json") -Raw | ConvertFrom-Json
      $isoResults[$scenario] = @{ result = $r; before = $b; after = $a }
      return $r
    }
    $normal = Invoke-Iso 'normal'
    $normalP95 = [double]$normal.latencyMs.p95
    $isoEval = [ordered]@{}
    foreach ($sc in @('normal', 'ocr_busy', 'model_timeout', 'worker_exit')) {
      if ($sc -eq 'normal') {
        $r = $normal
        $isoEval[$sc] = @{ pass = ($r.errors.Count -eq 0 -and $r.settlement.ok); p95 = $r.latencyMs.p95; p99 = $r.latencyMs.p99; errors = $r.errors.Count; settlement = $r.settlement }
      } elseif ($sc -eq 'ocr_busy') {
        Run-Node 'busy-upload' @{ PERF_UPLOAD_FILE = 'fixtures/acceptance/scanned.pdf'; PERF_UPLOAD_COUNT = '8' } | Out-Null
        $r = Invoke-Iso $sc
        $busy = Get-Content -LiteralPath (Join-Path $OutDir 'busy-upload.json') -Raw | ConvertFrom-Json
        $isoEval[$sc] = @{ pass = ($r.errors.Count -eq 0 -and $r.settlement.ok -and ([double]$r.latencyMs.p95 - $normalP95) / [Math]::Max($normalP95, 1) -le 0.5); p95 = $r.latencyMs.p95; p99 = $r.latencyMs.p99; errors = $r.errors.Count; settlement = $r.settlement; uploadStatuses = $busy.statuses }
      } elseif ($sc -eq 'model_timeout') {
        Stop-Proc $script:procs['document']; Start-Sleep -Milliseconds 600
        $hang = First-Proc (Start-Process -FilePath 'node' -ArgumentList @((Join-Path $PSScriptRoot 'hang-server.mjs'), '8799') -PassThru -WindowStyle Hidden)
        $script:extraProcs += $hang
        $script:procs['document'] = First-Proc (Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = 'local-test-key'; DOCUMENT_MODEL_BASE_URL = 'http://127.0.0.1:8799' })
        Run-Node 'busy-upload' @{ PERF_UPLOAD_FILE = 'fixtures/acceptance/normal.pdf'; PERF_UPLOAD_COUNT = '4' } | Out-Null
        Start-Sleep -Seconds 2
        $taskStatuses = DbValue $script:ctx.documentDb "select coalesce(string_agg(status,','),'') from document_task"
        $r = Invoke-Iso $sc
        $isoEval[$sc] = @{ pass = ($r.errors.Count -eq 0 -and $r.settlement.ok -and ([double]$r.latencyMs.p95 - $normalP95) / [Math]::Max($normalP95, 1) -le 0.5); p95 = $r.latencyMs.p95; p99 = $r.latencyMs.p99; errors = $r.errors.Count; settlement = $r.settlement; taskStatuses = $taskStatuses }
        Stop-Proc $script:procs['document']; Stop-Proc $hang; Start-Sleep -Milliseconds 600
        $script:procs['document'] = First-Proc (Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' })
      } elseif ($sc -eq 'worker_exit') {
        Stop-Proc $script:procs['document']; Start-Sleep -Milliseconds 600
        Run-Node 'busy-upload' @{ PERF_UPLOAD_FILE = 'fixtures/acceptance/normal.pdf'; PERF_UPLOAD_COUNT = '2' } | Out-Null
        $busy = Get-Content -LiteralPath (Join-Path $OutDir 'busy-upload.json') -Raw | ConvertFrom-Json
        $r = Invoke-Iso $sc
        $isoEval[$sc] = @{ pass = ($r.errors.Count -eq 0 -and $r.settlement.ok -and ([double]$r.latencyMs.p95 - $normalP95) / [Math]::Max($normalP95, 1) -le 0.5 -and @($busy.statuses | Where-Object { $_ -eq 503 }).Count -gt 0); p95 = $r.latencyMs.p95; p99 = $r.latencyMs.p99; errors = $r.errors.Count; settlement = $r.settlement; uploadStatuses = $busy.statuses }
        $script:procs['document'] = First-Proc (Start-V3Document -extra @{ DOCUMENT_WORKER_ENABLED = 'true'; DOCUMENT_MODEL_KEY = '' })
      } else {
        $r = Invoke-Iso $sc
        $isoEval[$sc] = @{ pass = ($r.errors.Count -eq 0 -and $r.settlement.ok); p95 = $r.latencyMs.p95; p99 = $r.latencyMs.p99; errors = $r.errors.Count; settlement = $r.settlement }
      }
    }
    $isoSummary = [ordered]@{ topology = $Topology; normalP95 = $normalP95; scenarios = $isoEval; details = $isoResults }
    $isoSummary | ConvertTo-Json -Depth 16 | Set-Content -LiteralPath (Join-Path $OutDir 'isolation-summary.json') -Encoding utf8NoBOM
    foreach ($k in $isoEval.Keys) { $summary.checks["isolation_$k"] = @{ pass = $isoEval[$k].pass; p95 = $isoEval[$k].p95; p99 = $isoEval[$k].p99; errors = $isoEval[$k].errors } }
  }

  # 栈 B：全新数据库运行 W1 在线混合（避免 W2 累积数据使 relation_detail 等延迟抬升）
  Reset-Stack '.stackA'
  Start-Stack $(if ($Topology -eq 'monolith') { 'perf-mono-w1' } else { 'perf-four-w1' })
  Run-Node 'seed-w1' | Out-Null
  $w1State = Get-Content -LiteralPath (Join-Path $OutDir 'w1-state.json') -Raw | ConvertFrom-Json
  Init-AdminSession $w1State.tenants[0].accounts.owner.username $w1State.tenants[0].accounts.owner.password
  $summary.snapshots['w1-before'] = Get-ResourceSnapshot 'w1-before'
  Run-Node 'run-w1' @{ PERF_ROUNDS = '3' } | Out-Null
  $w1 = Get-Content -LiteralPath (Join-Path $OutDir 'w1-result.json') -Raw | ConvertFrom-Json
  $w1Eval = Evaluate-W1 $w1
  $summary.checks['w1'] = [ordered]@{ pass = $w1Eval.pass; ops = $w1Eval.ops; errors = $w1Eval.errors; businessConflicts = $w1Eval.businessConflicts; conflictByGroup = $w1Eval.conflictByGroup; p50 = $w1Eval.p50SteadyMedian; p95 = $w1Eval.p95SteadyMedian; p99 = $w1Eval.p99SteadyMedian; recalcE2eP95 = $w1Eval.recalcE2eP95SteadyMedian; throughput = $w1Eval.throughputSteadyMedian; cancel = "$($w1Eval.cancelCancelled)/$($w1Eval.cancelTotal)" }
  $summary.snapshots['w1-after'] = Get-ResourceSnapshot 'w1-after'

  # 栈 C：全新数据库运行 100k 票（避免 W1/W2 历史运行清单放大导入触发器扫描）；长同步提交走 host 直连（网关默认响应超时 15s 会 504）
  Reset-Stack '.stackB'
  Start-Stack $(if ($Topology -eq 'monolith') { 'perf-mono-lg' } else { 'perf-four-lg' })
  $summary.largeBase = $script:direct
  Run-Node 'seed-large' @{ PERF_BASE = $script:direct } | Out-Null
  $largeState = Get-Content -LiteralPath (Join-Path $OutDir 'large-state.json') -Raw | ConvertFrom-Json
  if ($largeState.tenant -and $largeState.tenant.owner) { Init-AdminSession $largeState.tenant.owner.username $largeState.tenant.owner.password }
  $summary.snapshots['large-before'] = Get-ResourceSnapshot 'large-before'
  Run-Node 'run-large' @{ PERF_LARGE_RUNS = '3'; PERF_BASE = $script:direct } | Out-Null
  $large = Enrich-Large
  $summary.checks['large_100k'] = [ordered]@{ pass = $large.correctness.ok; rounds = $large.rounds.Count; expectedTotal = $large.correctness.expectedTotal; ratioOk = $large.correctness.ratioWith1200Ok; executeP50 = (Median @($large.rounds | ForEach-Object { $_.executeMs })); e2eP50 = (Median @($large.rounds | ForEach-Object { $_.e2eMs })); perRound = @($large.rounds | ForEach-Object { @{ round = $_.round; submitMs = $_.submitMs; queueMs = $_.queueMs; executeMs = $_.executeMs; e2eMs = $_.e2eMs; assessmentRows = $_.assessmentRows } }) }
  $summary.snapshots['large-after'] = Get-ResourceSnapshot 'large-after'

  $summary.allPassed = ($summary.checks.Count -gt 0 -and (($summary.checks.Values | Where-Object { -not $_.pass }).Count -eq 0))
  $summary | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $OutDir 'summary.json') -Encoding utf8NoBOM
  Note ("拓扑 $Topology 汇总 allPassed=$($summary.allPassed)")
} catch {
  $summary.error = $_.Exception.Message
  $summary.allPassed = $false
  $summary | ConvertTo-Json -Depth 14 | Set-Content -LiteralPath (Join-Path $OutDir 'summary.json') -Encoding utf8NoBOM
  throw
} finally {
  Stop-ExtraWorkers
  Cleanup-V3Harness
  Remove-Item -LiteralPath 'Env:JAVA_TOOL_OPTIONS' -ErrorAction SilentlyContinue
}
if (-not $summary.allPassed) { exit 1 }
