# V3-06：生成隔离环境所需随机凭据与本地运行配置（不打印任何秘密，不提交到 Git）。
# 产出（均位于 ignored work/v3/）：
#   work/v3/compose.env  —— docker compose -f compose.v3.yml --env-file 使用
#   work/v3/idea.env     —— IDEA 运行配置 / 本地 JVM 通过 spring.config.import 读取
param(
  [switch]$Force,
  [int]$DbPort = 55506,
  [int]$RabbitPort = 56806,
  [int]$RedisPort = 56406,
  [int]$GatewayPort = 18099
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$outDir = Join-Path $root 'work/v3'
New-Item -ItemType Directory -Path $outDir -Force | Out-Null
$composeEnv = Join-Path $outDir 'compose.env'
$ideaEnv = Join-Path $outDir 'idea.env'
if ((Test-Path $composeEnv) -and -not $Force) {
  Write-Host '已存在 work/v3/compose.env 与 work/v3/idea.env（未覆盖；如需重建请加 -Force）。'
  exit 0
}
function New-Secret([int]$bytes = 24) {
  $buffer = New-Object byte[] $bytes
  [System.Security.Cryptography.RandomNumberGenerator]::Fill($buffer)
  return ([Convert]::ToHexString($buffer)).ToLowerInvariant()
}
$dbPassword = 'v3db-' + (New-Secret 16)
$hostPw = 'v3host-' + (New-Secret 16)
$identityPw = 'v3id-' + (New-Secret 16)
$documentPw = 'v3doc-' + (New-Secret 16)
$auditPw = 'v3aud-' + (New-Secret 16)
$disputePw = 'v3dis-' + (New-Secret 16)
$internalSecret = New-Secret 32
$brokerUser = 'v3broker'
$brokerPassword = 'v3mq-' + (New-Secret 16)
$redisPassword = 'v3rd-' + (New-Secret 16)

$composeLines = @(
  '# V3 compose 隔离凭据（自动生成，勿提交）',
  "V3_DB_PASSWORD=$dbPassword",
  "V3_HOST_RUNTIME_PASSWORD=$hostPw",
  "V3_IDENTITY_RUNTIME_PASSWORD=$identityPw",
  "V3_DOCUMENT_RUNTIME_PASSWORD=$documentPw",
  "V3_AUDIT_RUNTIME_PASSWORD=$auditPw",
  "V3_DISPUTE_RUNTIME_PASSWORD=$disputePw",
  "V3_INTERNAL_SECRET=$internalSecret",
  "V3_BROKER_USER=$brokerUser",
  "V3_BROKER_PASSWORD=$brokerPassword",
  "V3_REDIS_PASSWORD=$redisPassword",
  "V3_DB_PORT=$DbPort",
  "V3_RABBIT_PORT=$RabbitPort",
  "V3_REDIS_PORT=$RedisPort",
  "V3_GATEWAY_PORT=$GatewayPort",
  'V3_SYNTHETIC_DIR=./work/v3/synthetic'
)
Set-Content -LiteralPath $composeEnv -Value $composeLines -Encoding utf8NoBOM

# 本地 JVM（IDEA .run 配置）读取：端口用 18xxx 避开用户既有 8086/8087 实例。
$ideaDb = "jdbc:postgresql://127.0.0.1:$DbPort"
$ideaLines = @(
  '# V3 IDEA/本地 JVM 运行配置（自动生成，勿提交）',
  "IDENTITY_DB_URL=$ideaDb/identity",
  'IDENTITY_DB_USER=identity_runtime',
  "IDENTITY_DB_PASSWORD=$identityPw",
  'IDENTITY_FLYWAY_ENABLED=false',
  'IDENTITY_DB_ALLOW_OWNER=false',
  'IDENTITY_BOOTSTRAP_ONLY=false',
  "IDENTITY_INTERNAL_SECRET=$internalSecret",
  'IDENTITY_INTERNAL_CALLERS=legacy-host,document,audit,dispute,gateway',
  "DOCUMENT_DB_URL=$ideaDb/document",
  'DOCUMENT_DB_USER=document_runtime',
  "DOCUMENT_DB_PASSWORD=$documentPw",
  'DOCUMENT_FLYWAY_ENABLED=false',
  'DOCUMENT_DB_ALLOW_OWNER=false',
  'DOCUMENT_BOOTSTRAP_ONLY=false',
  "DOCUMENT_INTERNAL_SECRET=$internalSecret",
  'DOCUMENT_AUTHORITY_URL=http://127.0.0.1:18098',
  'DOCUMENT_HOST_URL=http://127.0.0.1:18086',
  'DOCUMENT_WORKER_ENABLED=true',
  'DOCUMENT_HANDOFF_ENABLED=true',
  'DOCUMENT_ROLE=all',
  'DOCUMENT_MODEL_KEY=',
  "AUDIT_DB_URL=$ideaDb/audit",
  'AUDIT_DB_USER=audit_runtime',
  "AUDIT_DB_PASSWORD=$auditPw",
  'AUDIT_FLYWAY_ENABLED=false',
  'AUDIT_BOOTSTRAP_ONLY=false',
  'AUDIT_DATABASE_ALLOW_OWNER=false',
  "AUDIT_INTERNAL_SECRET=$internalSecret",
  'AUDIT_INTERNAL_CALLERS=legacy-host,dispute-host',
  'AUDIT_RECONCILIATION_MODE=db',
  'AUDIT_DISPATCH_ENABLED=true',
  'AUDIT_PUBLISHER_ENABLED=false',
  'AUDIT_CONSUMER_ENABLED=false',
  'AUDIT_ROLE=all',
  'AUDIT_RECOVER_ON_STARTUP=false',
  'DOCUMENT_SERVICE_URL=http://127.0.0.1:18097',
  "DOCUMENT_EVENT_SECRET=$internalSecret",
  "DISPUTE_DB_URL=$ideaDb/dispute",
  'DISPUTE_DB_USER=dispute_runtime',
  "DISPUTE_DB_PASSWORD=$disputePw",
  'DISPUTE_FLYWAY_ENABLED=false',
  'DISPUTE_BOOTSTRAP_ONLY=false',
  'DISPUTE_DATABASE_ALLOW_OWNER=false',
  "DISPUTE_INTERNAL_SECRET=$internalSecret",
  'DISPUTE_INTERNAL_CALLERS=legacy-host',
  'DISPUTE_AUDIT_CALLER=dispute-host',
  'IDENTITY_SERVICE_URL=http://127.0.0.1:18098',
  'AUDIT_SERVICE_URL=http://127.0.0.1:18095',
  'DISPUTE_SERVICE_URL=http://127.0.0.1:18096',
  "DATABASE_URL=$ideaDb/platform?reWriteBatchedInserts=true",
  'DB_USER=host_runtime',
  "DB_PASSWORD=$hostPw",
  'FLYWAY_ENABLED=false',
  'BATCH_SCHEMA_INITIALIZE=never',
  'SCHEDULE_ENABLED=false',
  'DEEPSEEK_API_KEY=',
  'OTEL_ENABLED=false',
  'AUDIT_REMOTE_ENABLED=true',
  'DISPUTE_REMOTE_ENABLED=true',
  'DOCUMENT_REMOTE_ENABLED=true',
  'RECONCILIATION_MODE=db',
  'RECONCILIATION_PUBLISHER_ENABLED=false',
  'RECONCILIATION_CONSUMER_ENABLED=false',
  'GATEWAY_HOST_URL=http://127.0.0.1:18086',
  'GATEWAY_IDENTITY_URL=http://127.0.0.1:18098',
  'GATEWAY_DOCUMENT_URL=http://127.0.0.1:18097'
)
Set-Content -LiteralPath $ideaEnv -Value $ideaLines -Encoding utf8NoBOM
Write-Host '已生成 work/v3/compose.env 与 work/v3/idea.env（随机凭据，未打印）。'
Write-Host "下一步：node scripts/v3/generate-synthetic.mjs；docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d --build"
