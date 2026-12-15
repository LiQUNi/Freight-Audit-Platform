$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$users=Get-Content work/local-users.json -Raw | ConvertFrom-Json
$dbSecret=(Get-Content work/runtime-db-password.txt -Raw).Trim()
@('DATABASE_URL=jdbc:postgresql://127.0.0.1:55435/freight_audit_java','DB_USER=freight_runtime',"DB_PASSWORD=$dbSecret",'FLYWAY_ENABLED=false','BATCH_SCHEMA_INITIALIZE=never','ADMIN_PASSWORD=','REVIEWER_PASSWORD=','VIEWER_PASSWORD=','NER_MODEL=tools/en-ner-person.bin','PORT=8086') | Set-Content work/idea.env -Encoding ascii
Write-Output 'Created work/idea.env. Load this file into the IDEA run configuration environment. Do not share it.'

if(Test-Path .env){ Get-Content .env | Where-Object {$_ -match '^DEEPSEEK_(API_KEY|BASE_URL|MODEL)='} | Add-Content work/idea.env -Encoding ascii }
