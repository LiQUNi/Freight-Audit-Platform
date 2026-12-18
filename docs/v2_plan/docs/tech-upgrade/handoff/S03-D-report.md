# S03-D 批次验收报告

- 批次 / 状态 / UTC / base HEAD / tested source tree hash / JAR SHA / migration：S03-D / PASSED / 2026-12-18T12:10Z～12:37Z / base `9c37030c60628a2a5db94e2fd090851ae8835bc7` / 实现提交 `6dd24249a4c1cea0a181d6575d87779d572c6cf5`（tree `0d55dd939b6b65222e4b7f11a523c7a2c8d90c6e`） / JAR `target/freight-audit-platform-1.0.0.jar` SHA-256 `E85CB33A6E92E3ACDCF8CD5FA1108EB53DCF6190FAD3194D714C03FBBD9685F6` / Flyway V49（S03-D 未新增迁移，未编辑 V1～V49）。
- 业务缺口与实际解决方式、替代方案、源代码/SQL/UI 修改清单：S03 收口需要可复现隔离 Compose 部署/故障/回退证据、最终 JAR 的普通账号浏览器回归、运维/备份恢复/限制文档和阶段交接。新增 `compose.s03.yml`（postgres/rabbitmq/redis/migrate/web/web2/worker，独立项目 `freight-audit-s03` 与独立卷）和 `scripts/verify-s03-compose.mjs`；README 与 `.env.example` 增 S03 配置/运维/限制。实现过程中 Compose 停止 Redis 后 `/health` 仍显示 `quota=ready`（`SharedModelQuota.readiness()` 缓存 ready 未刷新），修复为 shared 模式每次健康检查执行 `checkReady()`（仍不串行并发请求）。未引入缓存替代方案（S03-A ADR-S03-01 已判定 NOT_NEEDED）；未新增表/SQL/UI 业务代码。
- 超出白名单的最小修复及必要性：① `src/main/java/com/example/freightaudit/security/SharedModelQuota.java` 的 `readiness()` 一行：Compose 实测 stop redis 后健康状态仍 ready，会误报共享配额可用；改为每次重新检查，必要且范围最小，重新执行全量 verify、两 JVM 验收、Compose 与浏览器回归。② `scripts/reconciliation-wait.mjs`：Playwright `page.waitForFunction(async ...)` 未等待返回 Promise，导致受影响复算未完成时提前继续并触发真实 409；改为 `page.evaluate` 显式轮询等待所有提交 run `COMPLETED`，保留原失败/取消/中断报错与超时语义，未修改业务预期。③ `scripts/{isolated,r4-isolated,accept-s02-input-guard,accept-s02-async-workflow}.mjs` 仅增加 `S03-D` 任务编号白名单与输出路径，不改变隔离校验、端口/角色/数据库/JAR 断言。
- API 兼容/有意变化、业务不变量逐项确认：无业务 API/金额/规则/状态机/权限/RLS/MQ/缓存变化；`/health` 的 `quota` 在 shared 模式下每次反映最新 readiness（故障后为 `degraded`/`misconfigured`，恢复后为 `ready`），local 仍为 `local`；`quota_mode` 与错误文案保持原样。INV-01～INV-14 全部保持：租户身份仍由服务器认证，RLS/FORCE/复合外键/运行角色非 owner-super-bypass 未放宽；金额/规则版本/Clock 未改；原账单/文件/修订/重复收费语义未改；合同版本/人工复核未改；模型调用仍在长事务外、失败不伪造成功/不退还配额；复算/统计/人工审核分离与 500 票检查点未改；案件/合同/审核状态机与自审限制未改；CSRF/脱敏/CSV 防注入/下载授权未改；普通账号 14 组浏览器通过；原版路径与冻结样本未改。
- 环境与数据：Windows 本机隔离环境；JDK 21；PostgreSQL 16（`audit-r4-preview-pg`，label `r4-isolated`，127.0.0.1:55441，`audit_r4_preview`，runtime `audit_r4_preview_runtime`；Compose 独立 `audit_s03`/`audit_s03_runtime` 55443）；RabbitMQ 4.4.2（隔离 `freight-audit-s02-mq-rabbitmq-1` 56796，Compose 56798）；Redis 7（隔离 `freight-audit-s03c-redis` 56379，Compose 56380，`noeviction`、`appendonly yes`、`appendfsync always`、64mb、密码认证、独立卷）；浏览器 Chromium（Playwright，1366×900 与 390×844）；所有数据为合成数据；凭据只存在 ignored `work/`，未写入仓库/文档/日志。
- 实际执行命令、退出码、test XML 路径、浏览器场景、DB 对照：

| 命令/脚本 | 退出码 | 结果 | 证据 |
|---|---|---|---|
| `.\mvnw.cmd -B verify "-Daudit.testcontainers=true"` | 0 | 162 tests / 0F / 0E / 8S / BUILD SUCCESS | `reports/tech-upgrade/S03-D/20261218123712/test-results/verify.log`、`surefire/`（原始 `20261218201454/test-results/`） |
| `node scripts/accept-s03c-quota.mjs`（最终 JAR 复跑） | 0 | 16 场景通过（两 JVM + 真实 Redis/PG + fake model） | `.../quota-repeat/acceptance.json`（原始 `reports/tech-upgrade/S03-C/20261218122250/quota/acceptance.json`） |
| `node scripts/verify-s03-compose.mjs` | 0 | `passed=true`，8 项检查通过 | `.../compose/verification.json`（原始 `reports/tech-upgrade/S03-D/20261218122421/compose/`） |
| `AUDIT_TASK=S03-D node scripts/accept-s02-input-guard.mjs` | 0 | 普通账号输入互斥/修订 409/取消/恢复通过 | `.../browser/accept-s02-input-guard/` 与日志 |
| `AUDIT_TASK=S03-D node scripts/accept-s02-async-workflow.mjs` | 0 | 异步复算/发布流程通过 | `.../browser/accept-s02-async-workflow/` 与日志 |
| `AUDIT_TASK=S03-D node scripts/accept-r4-relations-workflow.mjs` | 0 | 关系导入/补收/冲销/案件流程通过 | `.../browser/accept-r4-relations-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-contract-workflow.mjs` | 0 | 合同审核发布流程通过 | `.../browser/accept-r4-contract-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-documents-workflow.mjs` | 0 | 文档任务/DOCX 流程通过 | `.../browser/accept-r4-documents-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-xlsx-attachment.mjs` | 0 | XLSX 费率附件流程通过 | `.../browser/accept-r4-xlsx-attachment/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-adjustments-workflow.mjs` | 0 | 补收/冲销关联、重复收费确认、1366/390、只读用户通过 | `.../browser/accept-r4-adjustments-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-cases-workflow.mjs` | 0 | 案件核销流程通过 | `.../browser/accept-r4-cases-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-images-workflow.mjs` | 0 | 图片合同/账单候选流程通过 | `.../browser/accept-r4-images-workflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-statement-bill.mjs` | 0 | 账单表映射流程通过 | `.../browser/accept-r4-statement-bill/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-security-matrix.mjs` | 0 | 安全矩阵通过 | `.../browser/accept-r4-security-matrix/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-page-overflow.mjs` | 0 | 页面溢出扫描通过 | `.../browser/accept-r4-page-overflow/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-alerts.mjs` | 0 | 业务告警通过 | `.../browser/accept-r4-alerts/` |
| `AUDIT_TASK=S03-D node scripts/accept-r4-run-recovery.mjs` | 0 | 批次恢复通过 | `.../browser/accept-r4-run-recovery/` |

| 测试 ID | 真实方法/脚本 | 实际结果 | 证据路径/hash |
|---|---|---|---|
| RD-00 | S03-A 采样脚本 + 两 JVM fake model | PASS（历史） | `reports/tech-upgrade/S03-A/20261218112602/performance/s03a-sampling.json`；detail P95 73.85/65.70/61.29ms、29.00～29.02 语句/请求、storedTotals 1 条 0.238ms/1.05% SQL；两 JVM 各 20 允许、fake model 40 |
| RD-01～RD-09 | 缓存批次 | NOT_NEEDED（不开发） | ADR-S03-01（`handoff/S03-A-decision.md`）：缓存收益未达门槛，无试验代码/依赖/表 |
| RD-10 | `accept-s03c-quota.mjs` global150/ipLimit20 | PASS | 160 并发允许 150/拒绝 10/fake model 150/Redis total 150/hash 453 字段；IP 允许 20/拒绝 1、伪造 XFF 无效 |
| RD-11 | `accept-s03c-quota.mjs` cooldownHttp + `SharedModelQuotaIntegrationTest` | PASS | 4999ms 拒绝、5000ms 允许；同 session 并发恰 1；拒绝不扣计数 |
| RD-12 | `SharedModelQuotaIntegrationTest` + `accept-s03c-quota.mjs` | PASS | UTC 日切/TTL 次日+3600/Redis TIME 忽略 ARGV[11] 时钟防伪造 |
| RD-13 | `accept-s03c-quota.mjs` modelFailure/redisTimeout | PASS | 模型失败仍计数 total=1、下一调用冷却；CLIENT PAUSE 超时拒绝 fake model 0、不盲重试 |
| RD-14 | `accept-s03c-quota.mjs` redisDown/misconfig/memoryRejection + Compose | PASS | Redis down/策略/AOF/内存拒绝 fail-closed，无 local fallback，无模型调用；Compose 停止 redis 后 `quota=degraded`、两容器 400 |
| RD-15 | `accept-s03c-quota.mjs` restartAof/dataLoss + Compose | PASS | AOF 重启计数保留（3→下一调用 4）；DEL 当日数据后当日阻断、fake model 0、`audit_quota_day` 1 行；Compose 重启后 total 2→3 |
| RD-16 | `accept-s03c-quota.mjs` pdfFallback/localMode/missingSecret/invalidMode | PASS | PDF 失败保留原件字节一致转人工；无 key 文本 503 模型配置；local 不依赖 Redis；缺密钥 400、非法模式启动失败 |
| RD-17 | `accept-s03c-quota.mjs` metricsPrivacy + 集成测试 | PASS | 日志无原始 session/IP；指标 `audit.quota.calls{mode,outcome,reason}` 低基数；hash 字段仅 HMAC 摘要 |
| RD-18 | 全量 verify + local/shared Compose 回退 | PASS | 162/0F/0E/8S；旧 `SecurityBoundaryTest` 通过；显式 local 回退后 `quota=local`、提取 503、Redis total 不变 |
| RD-19 | 收口：两 flag 独立、清理、报告、重复运行 | PASS | 默认 local 无 Redis 可启动/无密钥离线通过；shared 显式开启；无缓存残留/未使用试验分支；最终 JAR 重复两 JVM 16 场景通过；报告/阶段交接齐备 |
| BASE-01～BASE-10（相关） | 全量 verify + 14 组普通账号浏览器 | PASS | 无密钥离线回归通过；14/14 浏览器 exit 0（最终 JAR `E85CB33A…`） |

| 方案/轮次 | 数据量/负载/预热 | 样本/错误/超时 | P50/P95/P99/吞吐 | DB/排队/计算/缓存指标 |
|---|---|---|---|---|
| S03-A 缓存收益采样（历史，不改口径） | 合成 1200 票/100k 收费，三租户，固定分布，3 轮×60，预热后采样 | 0 错误/0 超时 | detail P95 73.85/65.70/61.29ms；fallback P95 16.273/1098.705ms | 29.00～29.02 语句/请求；storedTotals 1 条/请求 0.238ms，占 SQL 时间 1.05%；未达缓存门槛 |
| S03-D Compose 共享配额 | 两 web 容器各 1 次无密钥提取 + 故障/恢复/回退 | 无业务错误；预期 503/400 | 未做吞吐/延迟压测（不宣称生产性能） | Redis total 1→2→3；停止 redis 后 degraded/400；重启后 AOF 保留；local 回退 total 不变 |

- 故障注入时间/位置、前后状态、行数、摘要、租约/token/重试、告警：S03-D Compose 停止 `redis` 服务（约 12:24Z），两 web `/health` 从 `quota=ready` 变为 `degraded`，受保护 `/api/extract` 返回 400“模型配额服务暂不可用，请稍后重试或人工录入”，不进入模型配置、不回落 local；启动 redis 后恢复 `ready`，AOF 保留 total=2，再调用后 total=3。显式回退：停 web/web2/worker，以 `MODEL_QUOTA_MODE=local` 启动单容器，`quota=local`，提取 503 模型配置错误，Redis total 仍为 3；`compose down` 后三卷保留。S03-C 历史故障注入（CLIENT PAUSE、Redis down/策略/AOF/内存、DEL 数据丢失、AOF 重启、PDF 原件 fallback）在最终 JAR 复跑通过，见 `quota-repeat/acceptance.json`。无告警规则变更，无业务租约/token 语义变化。
- 原历史失败、跳过及未验事项（不得隐藏）：全量 verify 8 项跳过为原 LIVE/容量/性能/留出门控项（未授权 LIVE 模型、未做付费调用），不计 PASS；S03-B 缓存未开发（NOT_NEEDED 有采样证据）；浏览器首次运行 2 组因脚本白名单拒绝、`accept-r4-adjustments-workflow` 因等待助手 Promise 缺陷 409、预览后台会话过期一次，修复后最终 14 组全部通过，失败中间输出目录保留但不计 PASS；S03-C 原 JAR `9B0825B7…` 的 162 tests 证据保留，本批因 health readiness 修复产生新 JAR `E85CB33A…`，已在最终 JAR 重跑全量 verify、16 场景与浏览器；未重跑 R4 留出集/十万票性能（历史 R4-06-04 ≤60 秒未达与 R4 其他历史结论继续保留，不因本批改变）；未验证生产容量、跨主机 Redis 高可用、真实外部模型、真实退款/客户收益。
- 安全检查、diff 检查、是否满足提交门禁：实现/部署提交 `6dd24249a4c1cea0a181d6575d87779d572c6cf5` 显式暂存 10 文件（`.env.example`、`README.md`、`compose.s03.yml`、`scripts/{accept-s02-async-workflow,accept-s02-input-guard,isolated,r4-isolated,reconciliation-wait,verify-s03-compose}.mjs`、`SharedModelQuota.java`），`git diff --cached --check` 通过，`git diff --cached --stat` 仅上述文件；无真实凭据/密钥（`.env.example` 全占位、Compose 变量来自 ignored `work/s03-d/compose.env`）；用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移未暂存、未提交、未 amend/push/merge。报告/台账/交接与证据一致，满足提交门禁；最终文档提交 `docs(redis): close measured resource governance acceptance`（本提交自身 SHA 由后续纯文档台账补录，不自引用）。
- 实际实现 commit（提交后另行登记）、报告 SHA 与下一步：实现/部署 commit `6dd24249a4c1cea0a181d6575d87779d572c6cf5`；报告 SHA 见 `artifacts.sha256`/台账补录；下一步按用户要求停止，S03 阶段 PASSED，不进入 S04（S04 未授权）。
