$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
function Read-Counts([string]$database) {
    $sql="select json_build_object('datasets',(select count(*) from dataset),'runs',(select count(*) from audit_run),'results',(select count(*) from shipment_result),'cases',(select count(*) from dispute_case),'events',(select count(*) from audit_event))::text;"
    $answer = $sql | docker compose exec -T postgres psql -U freight -d $database -At -v ON_ERROR_STOP=1
    if($LASTEXITCODE -ne 0) {throw 'Database count query failed'}
    return ($answer | ConvertFrom-Json)
}
$before=Read-Counts 'freight_audit_java'
docker compose restart app postgres | Out-Null
if($LASTEXITCODE -ne 0) {throw 'Container restart failed'}
$ready=$false
for($attempt=0;$attempt -lt 55;$attempt++) {
    try {$health=Invoke-RestMethod http://127.0.0.1:8087/health -TimeoutSec 2;if($health.status -eq 'healthy') {$ready=$true;break}} catch {}
    Start-Sleep -Seconds 1
}
if(-not $ready) {throw 'Application did not recover after restart'}
$after=Read-Counts 'freight_audit_java'
if(($before|ConvertTo-Json -Compress) -ne ($after|ConvertTo-Json -Compress)) {throw 'Counts changed after restart'}
New-Item -ItemType Directory -Path work/backups,reports/deploy -Force | Out-Null
docker compose exec -T postgres pg_dump -U freight -d freight_audit_java -Fc -f /tmp/java-audit.dump
if($LASTEXITCODE -ne 0) {throw 'Backup failed'}
docker compose cp postgres:/tmp/java-audit.dump work/backups/java-audit.dump | Out-Null
if($LASTEXITCODE -ne 0) {throw 'Backup copy failed'}
$restoreName='audit_restore_'+[DateTime]::UtcNow.ToString('yyyyMMddHHmmss')
docker compose exec -T postgres createdb -U freight $restoreName
if($LASTEXITCODE -ne 0) {throw 'Restore database creation failed'}
docker compose exec -T postgres pg_restore -U freight -d $restoreName --exit-on-error /tmp/java-audit.dump
if($LASTEXITCODE -ne 0) {throw 'Restore failed'}
$restored=Read-Counts $restoreName
if(($before|ConvertTo-Json -Compress) -ne ($restored|ConvertTo-Json -Compress)) {throw 'Restored counts differ'}
docker compose exec -T postgres dropdb -U freight $restoreName
if($LASTEXITCODE -ne 0) {throw 'Temporary restore database cleanup failed'}
$services=(Invoke-RestMethod http://127.0.0.1:16686/api/services).data
$traces=(Invoke-RestMethod 'http://127.0.0.1:16686/api/traces?service=java-freight-audit&limit=5').data
$targets=@()
for($attempt=0;$attempt -lt 15;$attempt++) {
    $targets=(Invoke-RestMethod http://127.0.0.1:9090/api/v1/targets).data.activeTargets
    if(@($targets | Where-Object health -eq 'up').Count -gt 0) {break}
    Start-Sleep -Seconds 2
}
if($services -notcontains 'java-freight-audit' -or $traces.Count -eq 0) {throw 'Trace verification failed'}
if(@($targets | Where-Object health -eq 'up').Count -eq 0) {throw 'Metrics verification failed'}
@{checkedAt=[DateTime]::UtcNow.ToString('o');restartPreserved=$true;backupRestoreVerified=$true;counts=$before;traceSamples=$traces.Count;prometheusUp=$true;backupPath='work/backups/java-audit.dump'} | ConvertTo-Json -Depth 6 | Set-Content reports/deploy/result.json -Encoding utf8
Write-Output 'Restart, backup/restore, trace and metrics checks passed.'
