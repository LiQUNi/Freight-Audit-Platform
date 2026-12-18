# S02-D 验收报告（PASSED）

- 批次 / 状态：S02-D（部署、多实例与验证，S02 最后批次）/ PASSED；实际实现 commit `8f21e1a5093bb4ef783159ed0de5970ab0a3cea3`（`test(mq): verify redelivery leases and workload isolation`），随后纯文档提交补录 SHA 与状态。
- 授权边界：用户本次明确授权 S02-D；完成并提交后停止，不进入 S03/Redis。
- base / branch：`8a850d39e608395aa1ac79bd7e5d476d8cb2bfa4` / `main`；用户已有 `AGENTS.md` 修改及 `v2_plan/` → `docs/v2_plan/` 迁移保持未暂存，不 stash/reset/提交。
- 最终 JAR：`target/freight-audit-platform-1.0.0.jar`，SHA256 `7DA00512FB3232D16C8243888C38D02644A3FAE264AFBCE542EC47549200FFC3`（已同步为 `target/java-freight-audit-1.0.0.jar` 供既有启动/镜像脚本使用）；对比基线为 S02-A 同步 JAR `12D5A81B80E6A91FB268CBB52102DDDA79F2A6AEE88B96579A8828D22AF08111`（commit `07b99cd`）。
- 迁移：V1～V45 冻结未改写；新增前向 `V46__reconciliation_metrics.sql`、`V47__dispatch_claim_horizon.sql`、`V48__dispatch_claim_horizon_tenant.sql`。V46 提供 runtime 可执行的 `audit_reconciliation_metrics()` 低基数聚合；V47 增加 `audit_align_reconciliation_dispatch_claim(uuid,integer)`，V48 以 `create or replace` 修正为租户+运行中约束（不同角色 owner 不同，不能要求 owner 同名），保留 V47 为已应用历史不改写。新库、升级库与隔离预览前向迁移均通过。
- 正式证据：`reports/tech-upgrade/S02-D/20261218174500/`（`test-results/`、`cluster/`、`compose/`、`browser/`、`performance/`、`db/`、`summary.md`、`commands.txt`、`artifacts.sha256`）。证据大文件位于 ignored `reports/`，本机保存，不把缺失路径冒充证据。

## 业务缺口与实际实现

S02-C 结束时只有单个完整 web 进程承载 HTTP、文档任务、seed、恢复、outbox publisher 与 Rabbit consumer，无法独立扩容/隔离 worker；`/health` 只有固定 healthy；无低基数调度指标与生产默认关闭的故障点；无原同步/DB/Rabbit 三轮性能对照、十万票实测、Compose 独立部署或回退演练。D 按 04-mq §6 完成：

1. **同 JAR 角色拆分**：`audit.role=all|web|worker`（默认 `all` 保持兼容）。`web` 承担 HTTP、原文档任务、bootstrap seed 与可选 outbox publisher，不启动复算 consumer；`worker` 使用 `WebApplicationType.NONE`，不启动 HTTP/用户 seed/模型调用/原文档任务恢复与定时/AuditBatch 启动恢复与定时，只运行复算 consumer 与必要恢复；`all` 行为不变。`SecurityFilterChain` 在 worker 下 denyAll，`ModelGateway` 在 worker 下 `available()=false` 且拒绝生成。IDEA 新增 Web/Worker 两个运行配置。
2. **健康区分**：`/health` 返回 `status/database/scheduling/scheduling_reason/role/mode`；核心 DB 不可用返回 HTTP 503（`database=down`、`scheduling=unknown`），DB 正常而 broker/调度不可用返回 HTTP 200（`status=healthy`、`scheduling=degraded`），普通登录/查询仍可用；DB 探测使用独立 rawConnection + 2s query timeout + 3s 总超时，避免 Hikari 池/长事务拖住健康检查。
3. **低基数指标**：`audit.reconciliation.dispatch`（claimed/done/retry/dead）、`publish`（confirmed/unconfirmed/failed）、`confirm`（ack/nack/timeout）、`return`、`retry`、`dead`、`queue.depth`、`queue.age.seconds`、`run.duration`、`chunk.duration`、`lease.lost`、`outbox.pending/dead`、`dispatch.ready/dead`。租户/空间绝不作为标签；active per tenant 只写诊断日志，日志只带 run/dispatch/event ID，不打印消息正文或凭据。V46 安全定义者聚合函数只授 runtime EXECUTE，不暴露租户行。
4. **故障点（默认全部关闭）**：`audit.failpoint` 为空时不触发；`AuditFailpoint` 支持 `HALT_MID_CHUNK`、`HALT_AFTER_CHUNK_2`、`HALT_AFTER_CONFIRM_BEFORE_SENT`、`HALT_AFTER_COMPLETE_BEFORE_ACK`、`HOLD_IN_CHUNK`、`HOLD_BEFORE_FINAL_PUBLISH`（配合 `AUDIT_FAILPOINT_HOLD_MS`），仅在隔离验收进程中使用，`halt()` 真实终止进程（137）。
5. **执行权/租约正确性修复**：真实集群场景暴露并修复两处生产缺陷：① `claim` 需要把 dispatch `claim_until` 对齐到可配置租约而非固定 600s，runtime 无调度表直接 DML 授权，改为 V47/V48 安全定义者函数（仅当前租户 RUNNING 运行可对齐，租约 1～86400s 校验）；② worker 失去 fencing token 时旧实现会 `finish` 成 DEAD/FAILED，违反 04-mq §5.3 “失去 fencing token 不得改他人状态”；现 `executeRun` 抛出专用 `ExecutionLostException`，worker 记录 `LOST` 指标并跳过 finish，由租约过期/对账恢复链接管，旧执行者写入 0 行且不发布。
6. **部署与文档**：新增 `compose.s02-d.yml`（独立 project/volume/端口 8098/55442/56797、migrate 先成功退出、web/worker 使用 runtime 角色、broker 健康不阻断 web 启动）、`scripts/verify-s02d-compose.mjs`、`scripts/Start-S02D.ps1`/`Stop-S02D.ps1`、`scripts/s02d-harness.mjs`、`scripts/accept-s02d-cluster.mjs`、`scripts/benchmark-s02d.mjs`；README 与 `.run/` 增加 Web/Worker 复现说明。

白名单补充与必要性：新增 `AuditRole`、`AuditFailpoint`、`ReconciliationSchedulingState`、`ReconciliationMetrics`、`ReconciliationMetricsPoller`、`V46`、`V47`、`V48`；修改 `AuditApplicationService`/`AuditController`/`TenantDataSource`（健康区分）、`AuditBatch`（dailyTask 保持原 4 参反射兼容，用字段注入角色）、`DocumentTaskWorker`/`SecurityConfiguration`/`ModelGateway`（角色隔离）、`ReconciliationRabbitConfiguration`/`Transport`/`DispatchWorker`/`OutboxRepository`/`DispatchRepository`（consumer/publisher 角色、超时、指标、fencing 语义）、`ParcelRelationImportService`（failpoint、指标、租约、ExecutionLostException）、`ParcelRelationRepository`（claim 对齐）、`RuntimeDatabaseProvisioner`（V46/V48 函数授权）；测试仅新增 `ReconciliationRoleAndHealthTest`，未改现有正确预期。

## API 兼容与不变量

- 既有普通账号 API 字段、202 异步契约、200 同步 S02-A 行为、金额 BigDecimal、规则版本、500 票 chunk 与检查点、发布指针、取消/终态不可复活、权限/RLS/FORCE RLS/复合 FK/审计/告警、CSRF 均保持不变；未引入 Redis，未改 MyBatis 读模型与任何资金/状态机公式。
- `/health` 为有意增强：健康 200 增加字段；DB 不可用 503；调度 degraded 仍 200。既有前端仅依赖状态码/健康判断，普通账号浏览器 14 组通过。
- worker 不提供普通业务 HTTP、不 seed 用户、不调用模型、不启动原文档任务/AuditBatch 恢复与定时；数据库迁移先由独立 bootstrap 完成，业务进程仅 runtime 非 owner/non-superuser/NOBYPASSRLS。

## 环境与实际执行

环境：Windows 11 家庭版、16 逻辑核 AMD Ryzen 7 8845HS、15.3GiB RAM、JDK 21.0.11、Node v24.21.0、Docker 29.8.2、PostgreSQL 16.16（容器 `audit-r4-preview-pg`，label `r4-isolated`，127.0.0.1:55441/`audit_r4_preview`）、RabbitMQ 4.4.2-alpine（容器 `freight-audit-s02-mq-rabbitmq-1`，label `s02-isolated`，127.0.0.1:56796，持久卷）。详细版本 `db/environment.json`。模型关闭（`DEEPSEEK_API_KEY` 空）；凭据只从 ignored `work/` 读取，不写入证据/日志；用户 8086/8087 与其数据库未触碰。

### 全量回归（最终 JAR）

`.\mvnw.cmd -B verify '-Daudit.testcontainers=true'`：exit 0，**152 tests / 0 failures / 0 errors / 8 skipped**，BUILD SUCCESS；日志 `test-results/verify.log`、XML `test-results/surefire/`。8 项跳过为既有容量/规则性能/留出/LIVE/MyBatis 性能门控，逐项保留不计 PASS。首次完整 verify 曾 152 项 1F/25E（claim 直接写 dispatch 表无授权 + dailyTask 反射签名变化），日志保留 `test-results/verify-first-failure.log`；修复后定向 `ReconciliationOwnershipTest`/`ReconciliationRunTest`/`DocumentTaskTest`/`ApplicationFlowTest`/`ReconciliationRoleAndHealthTest` 通过（`targeted-*.log`），再全量通过。新增 `ReconciliationRoleAndHealthTest` 3 项真实 Testcontainers PG+Rabbit：worker-only 无 HTTP/seed/模型/文档任务/Batch 恢复但 consumer 运行；web seed/恢复/健康 200、broker degraded 200、DB pause 503；V46 runtime 角色调用、指标无 tenant/space 标签、failpoint 默认关闭。

### 真实多进程集群场景（16/16 PASS）

命令：`S02D_RESET=1 node scripts/accept-s02d-cluster.mjs`（exit 0），证据 `cluster/summary.json` 及各场景 `result.json` + 进程日志副本。全部在隔离 8097/55441/56796 运行，web/worker 为独立真实 JVM 进程，使用最终 JAR。

| 场景 | 断言/结果 | 关键观察（结果 JSON 保存前后状态/行数/token/offset/发布指针/摘要/审计/告警/重试） |
|---|---|---|
| role-isolation | PASS | worker 无监听端口、无 seed、无 Batch 恢复；web 执行恢复与发布，健康 `role=web` |
| commit-before-publish | PASS | 202 提交后杀 web，重启后同 event_id 只完成一次，源/评估行数一致 |
| confirm-before-sent | PASS | confirm 后 SENT 前 kill，重启复用同 event_id，重投幂等只完成一次 |
| complete-before-ack | PASS | 完成事务后 ACK 前 kill，broker 重投由第二 worker no-op，摘要/行数/发布不变 |
| active-lease-not-stolen | PASS | 两 worker 同事件，有效租约期间 dispatch attempts 不增、token 不变、第二 worker 不执行 |
| lease-expiry-old-token | PASS | 3s 租约过期旧 token 写入被 fencing 拒绝（0 行），旧 worker 不置 DEAD；第二 worker 接管并发布完整 1200 票 |
| mid-chunk-kill | PASS | chunk 事务写入中 halt，事务回滚 assessments=0/offset=0；租约过期后第二 worker 从头完成，无重复 |
| after-chunk2-kill | PASS | 1200 票第 2 块提交后 kill，检查点保留 1000，续算仅剩余 200 且无重复，摘要同完整计算 |
| cancel-final-publish-race | PASS | 最终发布事务前收到取消，仅确认取消，statistics 为空，不发布半批，旧 publishedInput 不变 |
| revoke-mid-execution | PASS | 执行中途禁用账号后任务失败且无结果；恢复授权后人工 resume 从检查点完成 |
| broker-restart-persist | PASS | 持久卷重启后未消费消息仍在队列并由新 worker 完成；停 broker 期间 web 查询 200、scheduling=degraded，恢复后 ready/COMPLETED |
| db-pause-recovery | PASS | 暂停 DB 时健康 503 区分核心故障；恢复后任务完成、无重复 |
| consumer-timeout | PASS | 真实 consumer timeout 触发重投，worker 日志出现 channel 取消/超时异常，任务最终只完成一次（broker 日志关键字未命中，字段 `brokerTimeoutObserved` 如实记录） |
| malicious-dlq | PASS | 非法/伪造消息隔离，DLQ 仅 `{"reason":"..."}` 无原文/无租户信息，无数据库伪造写入 |
| tenant-load-metrics | PASS | 两租户并发提交期间普通查询稳定、跨租户 403；指标低基数且无 tenant/space 标签 |
| mode-rollback | PASS | rabbit→db→rabbit 切换前排空，无重复执行；普通账号流程连续可用 |

首次全量集群运行在 `broker-restart-persist` 暴露测试脚本重启就绪判断仅用 `ping`（rabbit 应用尚未启动导致 `list_queues` 失败），改为 `rabbitmq-diagnostics -q check_running` 后单场景与全量 16 项通过；首次失败结果保留 `cluster/history-broker-restart-first-failure.json`。`lease-expiry-old-token` 首跑失败暴露真实生产缺陷（旧 worker fencing 后置 DEAD/FAILED），已按上文最小修复并通过。

### Compose 隔离部署

`node scripts/verify-s02d-compose.mjs`（exit 0），最终 JAR 重建镜像后验证，证据 `compose/verification.json`：migrate 容器先成功退出（exit 0）→ web/worker 启动；pg_stat_activity 应用连接仅 `audit_s02d_runtime`（无 owner `freight`）；普通账号注册登录、合同发布、5 票导入发布；`docker compose stop rabbitmq` 后 recalculate 返回 202、outbox=PENDING、`/health` HTTP 200 `database=up scheduling=degraded reason=BROKER_UNAVAILABLE`、业务查询 200；`start rabbitmq` 后自动恢复 `scheduling=ready`、run COMPLETED、outbox SENT。验证后 `docker compose down`（未删 volume）释放容器；独立 volume `freight-audit-s02-d_s02d-pg-data`/`s02d-rabbit-data` 保留。镜像构建曾因本地镜像名先尝试 pull 失败后自动 build 成功，已如实记录日志。

### 普通账号浏览器（14/14 PASS）

最终 JAR（SHA `7DA005…FFC3`）部署隔离预览 8096/55441（rabbit 模式，runtime 角色，`recover-on-startup` 默认关闭在脚本中显式关闭 bootstrap；V48 前向迁移），14 组脚本串行各 exit 0：`s02-input-guard`、`s02-async-workflow`、`r4-relations-workflow`、`r4-contract-workflow`、`r4-documents-workflow`、`r4-xlsx-attachment`、`r4-adjustments-workflow`、`r4-cases-workflow`、`r4-images-workflow`、`r4-statement-bill`、`r4-security-matrix`、`r4-page-overflow`、`r4-alerts`、`r4-run-recovery`。`browser/summary.json` 记录命令/时刻/退出码/输出目录，各组输出与截图/API/DB 证据归档在 `browser/*-final`。首次执行 `s02-input-guard` 因预览子进程随命令会话退出（测试环境启动方式问题，非产品缺陷）退出 1，已保留 `browser/history/s02-input-guard-environment.log`；同一会话内启动预览并执行全部套件后 14 组通过。文档类串行避免既有 DocumentParser 单槽冲突；金额/角色/20 秒导航期限未改。

### 性能对照（原始样本见 performance/benchmark.json）

命令：`node scripts/benchmark-s02d.mjs`（exit 0），最终证据 `performance/benchmark.json` 与 `run.log`。同一隔离环境/同一 1200 票数据集；3 轮 × 10 样本 + 3 预热（30 样本），JVM `-Xms1g -Xmx2g`，chunk 500、lease 600s；同步基线为 S02-A commit `07b99cd` 构建 JAR（SHA `12D5A81B…8111`），异步为最终 JAR（SHA `7DA00512…FFC3`）；DB 模式 1 worker、Rabbit 模式 2 worker；`metrics-ms=5000`。错误率均为 0%，Hikari 最大 active=1、pending=0（三模式均无池等待压力）；LIVE 模型未参与。

**1200 票（MQ-28 主对照，三轮汇总）**

| 指标 | 原同步 S02-A | DB async | Rabbit async | 结论 |
|---|---:|---:|---:|---|
| 提交 P50 / P95 (ms) | 1504.1 / 1864.5 | 475.3 / 653.8 | 485.8 / 577.3 | P95 降幅 DB **64.93%**、Rabbit **69.04%**（均 ≥50%） |
| 复算执行 P50 / P95 (ms) | 995.3 / 1208.1 | 916.4 / 1044.6 | 964.4 / 1206.7 | 变化 DB **-13.53%**、Rabbit **-0.12%**（均未退化 >10%） |
| 队列等待 P95 (ms) | 395.1 | 1497.4 | 1497.4 | 异步排队真实存在，未用 202 冒充复算耗时 |
| 端到端 P95 (ms) | 1644.9 | 2488.7 | 2621.4 | 异步增加排队；提交响应显著下降、执行不退化 |
| 顺序样本吞吐（样本/秒，1/平均端到端） | 0.5576 | 0.3846 | 0.3510 | 串行逐样本测量，不代表并发容量 |
| 错误率 / 最大池 active / pending | 0 / 1 / 0 | 0 / 1 / 0 | 0 / 1 / 0 | 无错误、无池排队 |

**十万票原规模（各模式 1 次，真实导入+复算；摘要均一致 `7ee1ccfd…e88f7`，offset=100000）**

| 模式 | 导入 (ms) | 提交 (ms) | 队列等待 (ms) | 复算执行 (ms) | 端到端 (ms) | 状态/摘要 |
|---|---:|---:|---:|---:|---:|---|
| 原同步 S02-A | 326134.5 | 173190.0 | 18519.0 | 137776.5 | 156327.3 | COMPLETED / 一致 |
| DB async | 326134.5 | 34210.2 | 35256.3 | 169067.1 | 204364.1 | COMPLETED / 一致 |
| Rabbit async | 326134.5 | 40384.1 | 41614.4 | 171489.0 | 213139.7 | COMPLETED / 一致 |

说明：十万票异步提交本身观测到 34.2s（DB）/40.4s（Rabbit）的请求处理耗时（数据规模相关，样本如实保留，不将其当 1200 票提交指标）；十万票复算执行 137.8s（原同步）/169.1s（DB）/171.5s（Rabbit），高于历史 R4-06-04 的 113.8s，更未达到 ≤60s 目标，**历史未达继续保留，不宣称十万票性能改善**；本轮仅验证同数据同语义下摘要一致、异步执行未明显偏离原同步、提交阶段在 1200 票规模显著下降。所有耗时来自真实隔离 PostgreSQL/RabbitMQ 与真实 JAR，未估算、未改变统计口径。

## 历史未达、未验与限制（不得隐藏）

- R4-06-04 含库单批 10 万票/10 万收费历史 113.8s 对 ≤60s 目标未达，原记录保留；本轮十万票原规模实测见上，不通过 HTTP 202 冒充复算提速，不改变历史分母。
- LIVE 模型评测无密钥/未授权，未执行；原冻结留出与 OCR 3 份整份全字段失败保留。
- IDEA 图形界面按钮未点击验证（无桌面环境）；已提供 Web/Worker `.run` 配置与真实 JVM 多角色脚本/Compose 验证。
- RabbitMQ 单 broker 持久卷，不宣称高可用或 exactly-once；消息至少一次由数据库幂等收敛；consumer timeout 场景 broker 日志未命中关键字，按 worker 实际 channel 取消/超时日志记录，未伪造。
- 当前未引入 Redis（S03 未授权）；未改 V1～V45、未改金额/规则/权限/RLS/状态机；未 push/merge/amend。
- 测试中 `tenant-load-metrics` 的查询并发为场景内普通查询压力样本，不等同生产容量承诺；性能结论仅限本机隔离环境与同数据三轮。

## 安全检查与提交门禁

- 差异检查：仅本批源码/测试/脚本/Compose/README/.run/台账/报告/交接；用户 `AGENTS.md` 与 `docs/v2_plan` 其他迁移文件未暂存；无真实密码/密钥/模型输入/原件进入 Git 或证据；日志脱敏。
- 提交门禁：最终全量 verify、16 场景集群、Compose、14 组浏览器、三轮/十万票性能证据齐全；显式暂存文件后 `git diff --cached --check`/`--stat` 通过。
- 实际实现 commit：`8f21e1a5093bb4ef783159ed0de5970ab0a3cea3`（45 文件显式暂存，staged diff --check 通过，无敏感凭据，用户改动未暂存）；纯文档提交补录真实 SHA 并更新台账为 PASSED。S02 阶段 A～D 全部 PASSED；下一阶段 S03 需用户另行授权，不得自动进入。
