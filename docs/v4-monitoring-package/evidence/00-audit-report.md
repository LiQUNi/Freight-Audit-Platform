# Stage 00 — Monitoring Baseline Audit（V4 监控接入）

- 阶段：V4-Monitoring / Stage 00（只读审计，未改业务代码）
- 审计 base：分支 `trae/v4-monitoring`，HEAD `dba3335`（`docs(mybatis-migration): reflect P0-P6 completion in READMEs`）
- 开工工作区：`docs/v4-monitoring-package/` 未跟踪（本任务包本体），无其他未提交改动
- 事实来源：仓库 POM、`application.properties`、Compose、Flyway 迁移、Java 源码、既有测试；未启动服务、未连接数据库、未调用模型
- 结论：**审计完成，事实与改造边界明确；未发现需要改动业务事务/锁/状态机的项**

## A. 服务清单

| 服务 | 模块路径 | Spring Boot | 容器/Compose service | 内部端口 | 宿主机端口 | Actuator 暴露 |
|---|---|---|---|---|---|---|
| 过渡宿主 | `legacy-host` | 4.1.3（父 POM） | `legacy-host`（compose.v3.yml）/ `app`（compose.yml） | 8086（`PORT`） | compose.v3 未发布；compose.yml `127.0.0.1:8087→8086` | `health,info,prometheus`；`/actuator/**` 需 ADMIN 角色 |
| document | `services/document-service` | 4.1.3 | `document` | 8097 | 未发布 | `health,info,prometheus` |
| identity | `services/identity-service` | 4.1.3 | `identity` | 8098 | 未发布 | `health,info,prometheus` |
| audit | `services/audit-service` | 4.1.3 | `audit` | 8095 | 未发布 | `health,prometheus`（health details=never） |
| dispute | `services/dispute-service` | 4.1.3 | `dispute` | 8096（代码默认 8097，见 G-02） | 未发布 | `health,prometheus`，但**缺 Prometheus Registry**（G-01） |
| gateway | `services/gateway` | 4.1.3 | `gateway` | 8099 | `127.0.0.1:${V3_GATEWAY_PORT:-18099}→8099` | `info` only；`health` 禁用（入口自提供 `/health`） |

- 构建：根 [pom.xml](../../../pom.xml) 聚合 6 模块，`java.version=21`，Spring Boot 父 POM 4.1.3，Spring AI BOM 2.0.3，surefire `workingDirectory=仓库根`（受限解析适配按仓库根读 `tools/`、`config/`）。
- 镜像基础：[Dockerfile.v3](../../../Dockerfile.v3) `eclipse-temurin:21-jre` + `tesseract-ocr`，每服务独立 UID。
- 测试：JUnit 5 + Testcontainers `postgres:16-alpine`（`1.21.3`）；CI 为 `bash ./mvnw verify`（[ci.yml](../../../.github/workflows/ci.yml)）。
- 既有测试规模（基线，非本次复跑）：323 tests / 0F / 0E / 8S（见 V3-06 台账；本次 Stage 01 会重新实测受影响模块）。

## B. 基础设施清单

| 组件 | 实际版本/镜像 | Compose service | 网络 | 持久化 |
|---|---|---|---|---|
| PostgreSQL | `postgres:16-alpine` | `postgres` | `v3`（compose.v3.yml） | 卷 `v3-pg-data`；旧入口 `java-audit-db`（external） |
| RabbitMQ | `rabbitmq:4.4.2-alpine` | `rabbitmq` | `v3` | 卷 `v3-rabbit-data`；**未启用 management / prometheus 插件** |
| Redis | `redis:7`（`--appendonly yes`，`noeviction` 64mb） | `redis` | `v3` | 卷 `v3-redis-data` |
| Prometheus | `prom/prometheus:v3.8.1` | `prometheus`（compose.yml，profile `observability`） | 默认 | 无 retention/volume 声明；配置 [deploy/prometheus.yml](../../../deploy/prometheus.yml) 仅抓 `app:8086`，`basic_auth` 读 `/run/secrets/admin-password` |
| Grafana | 未接入 | 无 | — | — |
| Jaeger | `jaegertracing/all-in-one:1.76.0`（可选 profile） | `jaeger` | 默认 | 仅追踪，OTLP 导出默认关闭（`OTEL_ENABLED:false`） |

端口归属（compose.v3.yml）：`V3_DB_PORT=55506`、`V3_RABBIT_PORT=56806`、`V3_REDIS_PORT=56406`、网关 `18099`，其余服务只在 `v3` 网络内暴露。

## C. 业务埋点位置（真实代码）

| 指标域 | 真实位置 | 现有可复用事件/字段 | 拟埋点位置（Stage 01） |
|---|---|---|---|
| 复算任务生命周期 | [ReconciliationDispatchWorker](../../../services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/ReconciliationDispatchWorker.java)、[ParcelRelationImportService](../../../services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/ParcelRelationImportService.java) | `audit_run.status/created_at/started_at/finished_at`、`reconciliation_dispatch.state`、既有 `dispatchClaimed/Finished`、`runDuration` | 新增端到端 `task.duration`（DB 时间戳）；`run.duration` 明确为单次执行尝试；Gauge 使用函数已有 `dispatch.claimed/ready` 字段 |
| 批次（500 票块） | `ParcelRelationImportService.executeRun` 分块循环 | 每块事务提交 + checkpoint，已有 `chunkDuration` | 新增每块票数 `chunk.items` 与提交结果 `chunk.outcome` |
| Outbox | [ReconciliationOutboxRepository](../../../services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ReconciliationOutboxRepository.java)、[ReconciliationRabbitTransport](../../../services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/ReconciliationRabbitTransport.java) | `audit_reconciliation_metrics()`：`outboxPending/outboxDead/oldestPendingAgeSeconds`；发布确认/返回计数 | 拆出独立 `outbox.oldest.age.seconds`（现被误写入 `queue.age.seconds`）；发布失败→`outbox.retry` |
| RabbitMQ 应用侧 | `ReconciliationRabbitTransport.receive/send`、[ReconciliationRabbitConfiguration](../../../services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/ReconciliationRabbitConfiguration.java) | Publisher Confirm/Return、MANUAL ack、DLQ 隔离；消息为最小 ID 信封 | 消费结果计数（success/duplicate/rejected/unavailable/failure）、发布→消费开始延迟；Broker 深度仍由插件/exporter（Stage 02） |
| 模型/解析（既有） | `ModelGateway`/`OpenAiModelGateway`、`AuditStore`、`AuditBatch` | `audit.model(.tokens)`、`document.model(.tokens)`、`audit.quota.calls`、Observation `audit.calculate/statistics/persist_result/persist_chunk/document.model` | 本次不改，仅在指标目录登记 |

## D. Outbox 与任务状态模型

### D-1 复算消息 outbox（`reconciliation_outbox`）

- 迁移：宿主 [V44](../../../legacy-host/src/main/resources/db/migration/V44__reconciliation_outbox.sql)～[V46](../../../legacy-host/src/main/resources/db/migration/V46__reconciliation_metrics.sql)；audit 服务同构迁入 [V4__run_dispatch_authority.sql](../../../services/audit-service/src/main/resources/db/migration/V4__run_dispatch_authority.sql)（272～417 行）。
- 字段：`space,event_id,dispatch_id,run_id,generation,event_type,schema_version,status,attempts,publish_count,recovery_count,next_attempt_at,lease_owner,lease_until,created_at,sent_at,last_error_code`。
- 状态：`PENDING → SENDING → SENT`，失败/耗尽 `DEAD`（`attempts>=10`、`recovery_count>=3` 且有 READY 调度）。
- 索引：`reconciliation_outbox_pending(status,next_attempt_at,event_id)`（聚合查询可走该索引，`status in ('PENDING','SENDING')` 为前缀）。
- 写入原子性：`reconciliation_dispatch` INSERT 触发器 `dispatch_outbox` 同事务插入；发布确认语义为 Publisher Confirm + mandatory return，**不是**调用 `send()` 即成功。
- 聚合函数：`audit_reconciliation_metrics()`（SECURITY DEFINER STABLE，仅全局计数/年龄，无租户行）。刷新由 `ReconciliationMetricsPoller` 每 `audit.reconciliation.metrics-ms`（默认 5000ms）执行，`bootstrap-only` 时停用。

### D-2 任务（`audit_run`）与调度（`reconciliation_dispatch`）

- `audit_run`：`status`（实际取值 `QUEUED/RUNNING/COMPLETED/FAILED/INTERRUPTED/CANCELLED`）、`created_at/started_at/finished_at/cancelled_at`、`chunk_offset/total_units/completed_count`、`fencing_token/lease_owner/lease_expires_at/cancel_requested`、`input_digest/statistics`。
- `reconciliation_dispatch`：`state ∈ READY/CLAIMED/DONE/DEAD`、`attempts`、`available_at`、`claim_owner/claim_until`、`trigger_kind`、`generation`（单调递增，旧代次 `SUPERSEDED`）。
- 不变量：500 票块提交与 checkpoint 同事务；租约 + fencing token 保证旧执行者零写入；取消与发布竞争由 `cancel_requested` + `completeRun` 条件兜底；终态不可回退（触发器）。监控只在事务外记录，不进入事务、不改变锁顺序。

### D-3 文档交接 outbox（`document_task.handoff_status` + `document_outbox`）

- document 服务以 `document_task.handoff_status ∈ PENDING/DELIVERED/FAILED` 作为交接待发状态，索引 `document_task_handoff(handoff_status,created_at) where status='READY'`；另有 `document_outbox(published_at)` 索引。
- **本阶段不改**：其交付通道是 HTTP（`/internal/document-events`）而非 Broker；聚合需新增 SECURITY DEFINER 函数。列为后续阶段/决策项（G-03），不在 Stage 01 擅自扩表。

## E. 安全与兼容性

- 宿主：`SecurityConfiguration` 中 `/actuator/**` 要求 `ADMIN`（`/actuator/health` 放行），`GET /actuator/prometheus` 对 VIEWER 返回 403（[ApplicationFlowTest](../../../legacy-host/src/test/java/com/example/freightaudit/ApplicationFlowTest.java) 既有断言）；Prometheus 侧用 admin basic auth，密码来自 secret 文件，不入库不入 Git。
- 四个微服务无 Spring Security 依赖、无 `SecurityFilterChain`：Actuator 与业务内部端点均依赖 `v3` 网络隔离 + 签名信封；服务端口未映射宿主机。**Stage 01 不新增全局 `permitAll`，也不为抓取关闭任何安全机制**；仅核对“未暴露敏感端点”。
- 版本兼容：已有 `spring-boot-starter-actuator` 于全部 6 模块；`micrometer-registry-prometheus` 已存在于 legacy-host、audit、document、identity；dispute 缺失（G-01），gateway 有意只暴露 `info`（G-04，保持不动）。
- 敏感信息：仓库内无 Prometheus/Grafana/RabbitMQ 明文密码；`.env`/`work` 凭据不读取不打印。审计未读取任何密钥值。
- 指标安全：禁止把 `taskId/trackingNo/billNo/tenantId/space/异常文本` 作为标签；既有指标已遵守（`ReconciliationRoleAndHealthTest` 断言不得出现 tenant/space 标签）。

## F. 改造清单（Stage 01，逐文件）

| 文件 | 变更 | 理由 | 风险 |
|---|---|---|---|
| `services/dispute-service/pom.xml` | 增加 `io.micrometer:micrometer-registry-prometheus` | `/actuator/prometheus` 当前会 404 | 极低（BOM 管理版本） |
| `services/audit-service/.../reconciliation/ReconciliationMetrics.java` | 新增 `task.duration` Timer、`chunk.items` Summary、`chunk.outcome`/`consume`/`outbox.retry` Counter、`dispatch.claimed` 与 `outbox.oldest.age.seconds` Gauge；拆分 `queue.age.seconds` 语义；修正 outbox retry 误计 | 满足指标目录口径 | 低（仅本地记录，无事务参与） |
| `.../ingestion/ReconciliationDispatchWorker.java` | 结束后按 DB 时间戳记录端到端耗时；保持现有 attempt 计时 | 区分任务总耗时与单次执行尝试 | 低（结束后一次只读查询） |
| `.../ingestion/ParcelRelationImportService.java` | 每块记录票数与提交结果 | 批次域指标 | 低 |
| `.../ingestion/ReconciliationRabbitTransport.java` | 消费结果计数、重复投递识别、发布→消费开始延迟；DLQ 发送不计入业务发布指标；发布失败计 outbox 重试 | RabbitMQ 应用侧口径 | 中（仅计数，不改 ack/confirm 顺序） |
| `.../reconciliation/ReconciliationDispatchRepository.java`、`mapper/DispatchMapper.java`、`mappers/DispatchMapper.xml` | 新增只读 `runOutcome(space,run)`（`status,created_at,finished_at`） | 端到端耗时需真实 DB 时间 | 低（新增 SELECT，不改既有语句） |
| `services/audit-service/.../test/.../ReconciliationMetricsTest.java`（新增） | 指标注册/取值/无租户标签/语义单测 | 验收证据 | 无 |
| `services/audit-service/.../test/.../AuditMetricsEndpointTest.java`（新增） | 真实启动后 `GET /actuator/prometheus` 200、含 `audit_reconciliation_*`、敏感端点 404 | 端点可访问证据 | 无 |
| `services/dispute-service/.../test/.../DisputeMetricsEndpointTest.java`（新增） | `GET /actuator/prometheus` 200 且含 JVM/HTTP 指标 | dispute 端点证据 | 无 |

不改动：`legacy-host` 源码与指标（其既有 `audit.reconciliation.*` 保持可用，作为回退路径，不新增系列）；数据库迁移；Compose；RabbitMQ 镜像/插件（Stage 02）；gateway。

## G. 审计发现与未决项

- **G-01** dispute 缺 Prometheus Registry（本阶段修复）。
- **G-02** `document-service` 与 `dispute-service` 的 `server.port` 默认值同为 8097（compose 分别指定 8097/8096）。本地不经 Compose 同时启动会端口冲突；本阶段只登记，不改默认端口（避免影响既有启动脚本）。
- **G-03** `document_task.handoff_status` 交接 outbox 无聚合指标函数；其通道为 HTTP。是否纳入监控需后续决策（需新增 SECURITY DEFINER 函数 + 迁移）。
- **G-04** gateway 有意只暴露 `info`（入口自提供 `/health`）；不纳入 Prometheus 抓取目标，保持现状。
- **G-05** RabbitMQ 镜像未启用 `rabbitmq_prometheus` 插件；Broker Ready/Unacked/Consumers 指标由 Stage 02 决策（换 `-management` 镜像或 exporter）。
- **G-06** 既有 `deploy/prometheus.yml` 只抓宿主 `app:8086`；Stage 02 需扩展为全部目标并处理 multi-target。
- **G-07** `audit.reconciliation.queue.age.seconds` 当前被 outbox 最老年龄覆盖（`databaseSnapshot`），语义混淆；本阶段拆分为独立 outbox 年龄 Gauge。
- **G-08** 指标 `audit.reconciliation.run.duration` 实际口径为“单次执行尝试”，文档需明确，避免与端到端任务耗时混淆。
- **未核实**：Micrometer 实际解析版本、Prometheus 抓取运行证据、Grafana 均不在 Stage 00 范围，留待后续阶段以真实运行验证。

## 阶段通过条件核对

- 服务名/端口/版本/表名/字段名均来自仓库源码、POM、Compose 与迁移，无推测值（Micrometer 版本明确标注“BOM 管理、待实测”）。
- 关键业务不变量（RLS、Outbox 原子写、Publisher Confirm、500 票块提交、Lease/Fencing、恢复、取消竞争）均有源码/迁移定位。
- 改造清单限定在指标记录与只读聚合，不含事务、锁、状态机变更。
