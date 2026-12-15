$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$line=Get-Content .env | Where-Object {$_ -match '^ADMIN_PASSWORD='} | Select-Object -First 1
if(-not $line){throw 'Missing local admin configuration'}
[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/v3/metrics-password'),$line.Substring('ADMIN_PASSWORD='.Length))
$config=@'
global:
  scrape_interval: 2s
scrape_configs:
  - job_name: audit-v3
    metrics_path: /actuator/prometheus
    basic_auth:
      username: admin
      password_file: /run/secrets/admin-password
    static_configs:
      - targets: ['audit-v3-web:8086']
'@
[IO.File]::WriteAllText((Join-Path (Get-Location) 'work/v3/prometheus.yml'),$config)
$root=(Get-Location).Path
if(-not(docker ps -aq --filter name=^audit-v3-prom$)){
    docker run -d --name audit-v3-prom --network audit-v3-net -p 127.0.0.1:8093:9090 --mount "type=bind,source=$root/work/v3/prometheus.yml,target=/etc/prometheus/prometheus.yml,readonly" --mount "type=bind,source=$root/work/v3/metrics-password,target=/run/secrets/admin-password,readonly" prom/prometheus:v3.8.1 | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Cannot start isolated metrics collector'}
}
$targets=@()
for($i=0;$i -lt 30;$i++){
    try{
        $targets=(Invoke-RestMethod http://127.0.0.1:8093/api/v1/targets -TimeoutSec 2).data.activeTargets
        if(@($targets|Where-Object health -eq 'up').Count){break}
    }catch{}
    Start-Sleep -Seconds 1
}
if(-not @($targets|Where-Object health -eq 'up').Count){throw 'V3 scrape failed'}
$answer=Invoke-RestMethod 'http://127.0.0.1:8093/api/v1/query?query=http_server_requests_seconds_count'
if($answer.status -ne 'success' -or -not $answer.data.result.Count){throw 'HTTP metrics missing'}
New-Item -ItemType Directory reports/v3/acceptance/deploy -Force | Out-Null
@{status='PASS';target='audit-v3-web:8086';scrapeUp=$true;httpSeries=$answer.data.result.Count;collector='http://127.0.0.1:8093';samples=$answer.data.result} |
    ConvertTo-Json -Depth 7 | Set-Content reports/v3/acceptance/deploy/prometheus.json -Encoding utf8
Write-Output 'V3 Prometheus scrape and HTTP metrics verified.'
