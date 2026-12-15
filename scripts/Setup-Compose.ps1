$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if(Test-Path -LiteralPath '.env') { throw 'Existing .env retained. Update it manually if needed.' }
$dbSecret=[guid]::NewGuid().ToString('N')
$runtimeSecret=[guid]::NewGuid().ToString('N')
$adminSecret=[guid]::NewGuid().ToString('N')
$reviewSecret=[guid]::NewGuid().ToString('N')
$viewSecret=[guid]::NewGuid().ToString('N')
@("DB_PASSWORD=$dbSecret","RUNTIME_DB_PASSWORD=$runtimeSecret","ADMIN_PASSWORD=$adminSecret","REVIEWER_PASSWORD=$reviewSecret","VIEWER_PASSWORD=$viewSecret",'DEEPSEEK_API_KEY=','DEEPSEEK_BASE_URL=https://api.deepseek.com','DEEPSEEK_MODEL=deepseek-v4-flash','OTEL_ENABLED=false') | Set-Content -LiteralPath '.env' -Encoding ascii
New-Item -ItemType Directory -Path '.secrets' -Force | Out-Null
[IO.File]::WriteAllText((Join-Path (Get-Location).Path '.secrets\admin-password'),$adminSecret)
Write-Output 'Created local Compose configuration. Login credentials are in .env.'
