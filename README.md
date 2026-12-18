# Java 运费核验与争议复核

2026-12-16：D01～D12已完成，P1～P6整改收口完成；29项验收28通过，R4-06-04仅“含库单批≤60秒”未达（单负载10万票/10万收费113.8秒）。交付证据见 `reports/r4/R4-06-06/20261216-164500/summary.json`（全量离线93项0失败与11组浏览器主流程）；部署与恢复见 `reports/r4/R4-06-05/`；留出见 `reports/r4/R4-06-03/`；性能见 `reports/r4/R4-06-04/`。最终JAR SHA `272ECE98…AD45`，迁移V34（新增实例原件字节聚合函数）。

模型默认使用 DeepSeek 的 deepseek-v4-flash。配置 DEEPSEEK_API_KEY、DEEPSEEK_BASE_URL 和 DEEPSEEK_MODEL。密钥通过环境变量提供。

面向物流财务的个人工程项目：将仓库称重、承运合同及账单关联，计算可解释的费用差异，留存证据，再由人工登记争议。实现独立 Java 应用，运行不需要 Python、dbt 或 Airflow。

所有样例为合成数据，发现差额不等于实际退款。

R4 已按既定开发及验收约定完成D01～D12：合同审核发布、新收费关系复算、调整补证、案件核销、PDF/DOCX/图片统一上传、账单候选、账单表CSV/XLSX映射、XLSX费率附件、分块批次恢复、业务告警、部署/恢复，以及P1～P6的批量导入、批后/混合、租户隔离、攻击与预算矩阵和交付收口。R4-06-04仅“含库单批≤60秒”未达（10万票/10万收费单负载113.8秒、两企业40万收费更慢）；结构化导入10万行中位105.9秒（≤120秒）、两企业40万收费25并发分页P95 228ms、批次刚结束50并发P95 266.2ms、核验期间50并发P95 298.9ms（均0错误）已达标。未完成的验收项不以本文件或已通过批次代替。

## 现在打开

在[登录页](http://127.0.0.1:8087/login)注册账号并登录。系统自动进入个人工作台。选择“导入中美小包合成样例” → “运行对账” → “查看结果”，进入有争议金额的运单，创建复核记录、编辑和下载函件、登记提交。重登后在“处理历史”查询。

自带数据请在“导入与提取”下载三个模板。合同费率、仓库运单和账单按版本保存，修改时重新导入。

- Docker 版工作台：<http://127.0.0.1:8087>。内部共享空间用户名 `admin`，密码为 `.env` 中的 `ADMIN_PASSWORD`（由首次 `Setup-Compose.ps1` 生成）。审核员 `reviewer`、只读用户 `viewer` 对应同文件的密码。
- 本机 JVM 版：<http://127.0.0.1:8086>。登录密码查看首次初始化后生成的 `work/local-users.json`。两种方式使用独立数据库，导入与审核记录分别保存。
- Jaeger：<http://127.0.0.1:16686>，服务选择 `java-freight-audit`。
- Prometheus：<http://127.0.0.1:9090>，搜索 `http_server_requests_seconds_count` 等指标。

上述端口仅绑定本机。首次进入后点“导入 UPS 合成样例”或“导入中美小包合成样例”，选择版本，点“运行对账”。

## 技术与结构

Java 21、Maven Wrapper 3.9.16、Spring Boot 4.1.3、Spring AI 2.0.3、Spring Batch JDBC、PostgreSQL 16、Flyway、Spring JDBC、Spring Security、Thymeleaf、PDFBox、OpenNLP、OpenTelemetry、Prometheus；S03 起使用 Spring Data Redis/Lettuce 连接 Redis 7，仅用于显式启用的共享模型配额（默认 `local` 不连接 Redis）。

`ingestion` 负责导入、脱敏、模型编排与算术校验；`reconciliation` 为两套确定性规则；`analytics` 负责统计；`batch` 负责事务分段及检查点；`dispute` 负责审核状态；`security`、`web` 为权限和页面。合同作为不可变数据集的一部分保存。

```mermaid
flowchart LR
  A[仓库记录 / 合同 / 承运账单] --> B[不可变数据版本]
  P[文本或文本PDF] --> M[本地脱敏 → AI提取 → 票面回查与算术验证]
  M -->|人工确认且验证通过| B
  M -->|不一致| Q[隔离保存 / 修正]
  B --> C[规则计算 → 每100条事务提交]
  C --> D[成功后发布结果与统计]
  D --> E[证据复核 → 编辑争议函 → 登记提交]
```

## Docker 启动

需要 Docker Desktop 运行。首次准备模型文件执行 `powershell -ExecutionPolicy Bypass -File scripts/Setup-Model.ps1`。

```powershell
cd freight-billing-audit
# 生成或补齐 .env 中缺失的口令（已有值不会被覆盖）
powershell -ExecutionPolicy Bypass -File scripts/Setup-Compose.ps1
docker compose up -d --build
```

默认只绑定 `127.0.0.1:8087`。端口冲突时在 `.env` 增加 `APP_PORT=8099`（或执行 `$env:APP_PORT=8099`），`docker compose up -d` 后访问对应端口。`COMPOSE_PROJECT_NAME` 可让验证实例使用独立项目和数据库卷，不影响已有数据。

开启追踪和指标：将 `.env` 的 `OTEL_ENABLED` 改为 `true`，执行 `docker compose --profile observability up -d --build`。模型密钥可以留空；规则、统计、人工编函和审核可用，AI 提取/生成给出配置提示。

R4的Compose先执行一次性`migrate`服务，以迁移账号升级、初始化账号并授权`freight_runtime`，退出后再启动应用。应用只接收`RUNTIME_DB_PASSWORD`，不持有迁移口令。`Setup-Compose.ps1`会为已有`.env`补齐缺少的`RUNTIME_DB_PASSWORD`并保留原值；修改`.env`不会修改数据库里已初始化的账号口令。

容器镜像内置 tesseract-ocr，并使用与Windows相同的 `tools/tessdata` 冻结语言模型（SHA登记在`config/ocr-lock.json`）。PDF、DOCX、图片与费率XLSX在容器内使用受限进程组执行，超时、内存与磁盘上限和本地一致；没有外部OCR服务依赖。

本机已有Maven环境时也可执行 `powershell -ExecutionPolicy Bypass -File scripts/Build-LocalDocker.ps1`：先测试打包，再用 `Dockerfile.jar` 构建运行镜像。注意完整测试依赖本地 `fixtures/` 样例数据（本仓库未包含）。

数据库使用专用 `java-audit-db` volume。停止使用 `docker compose stop`，启动使用 `docker compose up -d`。不要使用 `down -v`，它会删除数据库。初始化密码写入数据库后，修改 `.env` 不会自动修改数据库账号或已有应用账号的密码。

## 本机 Java 与 IDEA

准备 JDK 21。首次执行下列命令将下载并初始化本项目专用 PostgreSQL 和英文姓名模型；已有库保留。

```powershell
cd freight-billing-audit
powershell -ExecutionPolicy Bypass -File scripts/Setup-Local.ps1
.\mvnw.cmd -DskipTests package
# 完整测试依赖本地 fixtures/ 样例数据（本仓库未包含）
# 一次性迁移/初始化：在用库先完成备份与副本升级核验
powershell -ExecutionPolicy Bypass -File scripts/Initialize-LocalRuntime.ps1
powershell -ExecutionPolicy Bypass -File Start-Local.ps1
```

`Start-Local.ps1` 在后台启动 JVM，日志在 `work/app.log`，进程号在 `work/app.pid`。重新构建前使用 `Stop-Local.ps1` 停止本项目 JVM，数据库保留。

IDEA 打开当前目录的 `pom.xml`，Project SDK 选21，等待Maven导入。执行一次性初始化后，停止后台JVM，执行`scripts/Prepare-Idea.ps1`，在主类`com.example.freightaudit.FreightAuditApplication`的新运行配置中加载`work/idea.env`；不支持环境文件时填入其中环境变量。Working directory设为项目目录，使用`r4-runtime`配置名，避免继承旧`local`配置中的迁移账号和口令。应用会拒绝以表所有者、SUPERUSER或BYPASSRLS身份运行。D11已用同一构建验证JVM启动、登录与运行账号分离；IDEA图形界面按钮本身在无桌面环境中仍未点击验证，按外部阻塞记录。

## 测试、评测与观测

完整回归依赖本地 `fixtures/` 样例数据（本仓库未包含）；仅构建可执行 `.\mvnw.cmd -DskipTests package`。

```powershell
# PostgreSQL 集成测试使用独立测试库；下列参数强制用全新 Testcontainers 数据库
.\mvnw.cmd verify '-Daudit.testcontainers=true'
# 纯规则性能，含预热与3次实测，排除数据库、模型和HTTP
.\mvnw.cmd test '-Dtest=BenchmarkTest' '-Daudit.performance=true'
# 实际浏览器流程（下列Node工具只用于验收，不是应用运行依赖）
npm install --prefix work/browser playwright
node work/browser/node_modules/playwright/cli.js install chromium
# 先在 8089 启动隔离验收实例，脚本会注册两个账号并写入合成数据
node scripts/accept-workspace.mjs
# 已开启 observability 时验证重启、数据库备份/恢复、追踪与指标
powershell -ExecutionPolicy Bypass -File scripts/Verify-Deploy.ps1
```

性能结果不能称作接口 QPS 或生产能力。

真实模型测试默认跳过。配置密钥后，在明确接受模型费用时自行设置 `AUDIT_LIVE_AUTHORIZED=true`，执行 `.\mvnw.cmd test '-Dtest=LiveModelTest'`。它只跑一个合成烟测案例，不能证明独立留出集准确率；默认不执行付费模型调用。

## 复算异步与多角色部署（S02-D）

同一 JAR 通过 `audit.role` 拆分角色，默认 `all` 保持单进程兼容；`web` 运行 HTTP、原文档任务与 outbox publisher，`worker` 只运行复算 consumer/DB 执行与必要恢复，不启动 HTTP、用户 seed、原文档任务恢复/定时、AuditBatch 恢复/定时与模型调用。数据库迁移先由独立 bootstrap 进程完成，业务进程统一使用 runtime 角色（非 owner/non-superuser/NOBYPASSRLS）。

```powershell
# 1) 打包并初始化迁移/运行角色（owner 仅 bootstrap）
.\mvnw.cmd -DskipTests package
# 2) 隔离集群（复用 r4-isolated PostgreSQL 与 s02-isolated RabbitMQ，端口 8097）
powershell -ExecutionPolicy Bypass -File scripts/Start-S02D.ps1 -Reuse -Workers 2 -ReconciliationMode rabbit
powershell -ExecutionPolicy Bypass -File scripts/Stop-S02D.ps1
# 3) 独立 Compose 部署（独立 volume/端口 8098/55442/56797）
node scripts/verify-s02d-compose.mjs
```

IDEA 可使用 `.run/Java Freight Audit Web (S02).run.xml` 与 `.run/Java Freight Audit Worker (S02).run.xml`：主类均为 `com.example.freightaudit.FreightAuditApplication`，加载与 `work/idea.env` 等价的 runtime 角色连接变量，并分别追加 `--audit.role=web` 与 `--audit.role=worker --spring.main.web-application-type=none`；worker 使用 `RECONCILIATION_MODE=rabbit` 连接 RabbitMQ。`RECONCILIATION_MODE=db` 可在不依赖 broker 时回退到数据库调度（切换前先排空在途任务并停止旧角色进程）。

- 健康检查：`GET /health` 在核心数据库不可用时返回 503（`database=down`）；数据库可用而 broker 不可用时仍返回 200（`status=healthy`、`scheduling=degraded`），普通查询与登录保持可用。
- 低基数指标：`audit_reconciliation_dispatch/publish/confirm/return/retry/dead`、`queue_depth`、`queue_age_seconds`、`run_duration`、`chunk_duration`、`lease_lost`、`outbox_pending/dead`、`dispatch_ready/dead`；租户身份不进入标签，active per tenant 仅输出诊断日志，日志只含 run/dispatch/event ID，不含消息正文。
- 故障点：`AUDIT_FAILPOINT` 默认空（全部关闭），仅用于隔离验收进程级 kill/pause（如 `HALT_MID_CHUNK`、`HALT_AFTER_CHUNK_2`、`HALT_AFTER_CONFIRM_BEFORE_SENT`、`HALT_AFTER_COMPLETE_BEFORE_ACK`、`HOLD_IN_CHUNK`、`HOLD_BEFORE_FINAL_PUBLISH`，配合 `AUDIT_FAILPOINT_HOLD_MS`）。
- 验收：`node scripts/accept-s02d-cluster.mjs`（真实多进程故障/租约/回退/多租户负载）、`node scripts/benchmark-s02d.mjs`（原同步/DB/Rabbit 对照）。仅可在隔离数据库与隔离 RabbitMQ 上执行。

## 共享模型配额与 Redis（S03）

S03-A 采样结论：已发布统计读取 `storedTotals` 仅占详情约 1/29 条 SQL、约 1.05% SQL 时间，缓存收益远未达到门槛，按规格记录为 NOT_NEEDED（未引入缓存依赖/代码/配置）。多实例模型配额实测存在共享预算缺陷，S03-C 仅替换原 `DemoQuota` 已保护路径的计数实现，保持 UTC 日 150 / session 5 / IP 20 / 同 session 冷却 5 秒原政策，不新增企业级额度或收费政策。

- 开关：`audit.quota.mode=${MODEL_QUOTA_MODE:local}`；默认 `local` 保持原 JVM `DemoQuota`，无 Redis 依赖；`shared` 显式启用 Redis Lua 原子计数。切换模式需重启实例，不能故障自动切换。
- `shared` 必填：`MODEL_QUOTA_KEY_SECRET`（所有实例一致、至少 16 字符的 HMAC 密钥，用于 session/IP 摘要，不存储/不打印原始 IP 或 session）、`REDIS_HOST`、`REDIS_PORT`、`REDIS_PASSWORD`，超时默认 200ms（`REDIS_TIMEOUT`/`REDIS_CONNECT_TIMEOUT`）。
- Redis 要求：独立隔离实例/端口/持久卷，`maxmemory-policy noeviction`、`appendonly yes`（建议 `appendfsync always`）、密码认证、内存上限。启动与每次 `acquire`/健康检查校验 Redis 可达及上述配置；不满足时 fail-closed 拒绝受保护模型调用，不回落每实例额度。禁止 `FLUSHALL`。
- 行为：单 hash key `freight:{modelquota}` 保存当日 day/epoch/total 与 HMAC 摘要的 session/IP 计数和 last；Redis `TIME` 计算 UTC 日、毫秒与 TTL（次日 UTC 边界 + 3600s 清理缓冲）；拒绝不扣任何计数；已批准调用上游模型失败仍计数、不退还；网络超时保守拒绝、不盲重试不重复扣、不发起模型调用。
- 数据丢失检测：迁移 V49 新增全局控制表 `audit_quota_day(day, epoch)`（无租户/用户/IP/session/原文数据，强制 RLS 全局策略，运行时角色仅最小权限）。当日已初始化后若 Redis 当日 hash 缺失或 epoch 不符，阻断受保护调用直至 UTC 换日或可信恢复，不宣称额度强一致。
- 原功能兼容：配额不可用时文本提取返回“模型配额服务暂不可用，请稍后重试或人工录入”；合同 PDF 上传仍按原 catch/fallback 保留原件并转人工填写；规则计算、统计、人工审核、无模型密钥路径不依赖 Redis。`GET /health` 追加 `quota`（`local`/`ready`/`degraded`/`misconfigured`）与 `quota_mode`；指标 `audit.quota.calls{mode,outcome,reason}` 为低基数标签，不含 IP/session/tenant/space。
- 隔离部署验证：`node scripts/verify-s03-compose.mjs` 使用独立项目 `freight-audit-s03`（`compose.s03.yml`，端口默认 8090/8091/55443/56798/56380，独立 volume `s03-pg-data`/`s03-rabbit-data`/`s03-redis-data`），验证两 web 容器共享计数、Redis 故障 fail-closed、AOF 重启保留、显式 local 回退与卷保留。凭据由 ignored `work/s03-d/compose.env` 生成，不写入仓库；示例变量见 `.env.example`。
- 真实两 JVM 验收：`node scripts/accept-s03c-quota.mjs`（仅隔离 PG `audit-r4-preview-pg` 与隔离 Redis `freight-audit-s03c-redis`，含 160 并发全局 150、IP 20/伪造 XFF、冷却、模型失败仍计数、CLIENT PAUSE 超时、Redis down/策略/AOF/内存拒绝、AOF 重启、数据丢失阻断、PDF 原件 fallback、指标/日志隐私、local 模式与缺密钥/非法模式）。`SharedModelQuotaIntegrationTest` 使用真实 Testcontainers PG16+Redis7 验证精确边界、UTC 日切、并发与隐私。
- 备份/恢复与回退：备份 `audit_quota_day` 表与 Redis AOF/volume（含 `appendonly.aof*` 文件）；恢复时先停所有实例，恢复 Redis volume 与 PG 控制表后启动，校验 day/epoch 一致与 `/health` `quota=ready`。回退到 `local` 须先停止所有 web/worker 实例、明确设置 `MODEL_QUOTA_MODE=local` 再启动（不做自动回退），保留 V49 表与 Redis volume 不删；如需清理当日额度只能由运维在确认隔离/授权后按流程处理，禁止 `FLUSHALL`。轮换 `MODEL_QUOTA_KEY_SECRET` 应在 UTC 日边界或同步重置当日额度，避免当日摘要字段不一致。
- 已知限制：未引入缓存（S03-B NOT_NEEDED）；未实现企业级额度/收费；会话计数/冷却基于单实例服务器会话，未引入会话迁移；共享模式依赖 Redis 持久化与 `CONFIG GET`；验收为合成数据/本机隔离环境，无生产容量或真实外部模型结论。

## 业务边界

当前已验证个人空间、多企业成员协作、授权隔离、补收/冲销和分次到账流程；仍是单应用实例的个人工程项目。兼容JSON/CSV/XLSX导入和对账仍全量载入内存，原入口上限2MB；新关系入口已接入PDF/DOCX/图片合同附件、账单PDF/图片/CSV/XLSX与XLSX费率附件，均经人工复核后写入收费事实。批次分块恢复、业务告警与部署/恢复已完成；性能目标未达，不能把功能通过视为容量已达标。无真实承运商提交、自动退款或真实收益证据。

R4本地OCR依赖可执行`scripts/Setup-OcrWindows.ps1`安装并核对SHA。版本和语言模型固定在`config/ocr-lock.json`，不在上传时下载。容器使用镜像内tesseract与同一份冻结tessdata，`config/ocr-lock.json`同时登记Linux引擎版本；同一扫描合同在本地与容器的OCR关键金额一致，文本差异仅来自引擎分词。OCR质量留出已执行（R4-06-03）：40份冻结留出中结构化25/25文档逐字段通过、OCR 15份结构15/15且关键金额与单位100/100、整份全字段12/15（3份为0→O身份串错误，如实保留）、DOCX嵌图20/20、确定性规则40/40；LIVE 30份无模型授权未执行，不以离线结果冒充模型准确率。

仓库内未确认到上游 LICENSE 文件，尚未对本地实现和参考数据做公开再分发授权结论。
