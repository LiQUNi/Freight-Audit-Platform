# V4 Monitoring 执行台账

本台账只记录 `docs/v4-monitoring-package/` 任务包的执行状态，不改写 [V3 台账](../v3/ledger.md) 与 MyBatis 台账。

## 1. 授权

- 2026-12-30 用户原文：“阅读v4-monitoring-package，现完整授权阶段00与阶段01，完成阶段00后自动进去阶段01，完成阶段01后停止”。
- 2026-12-30 用户原文：“继续执行stage02,03”。范围＝Stage 02（Prometheus 抓取/存储）与 Stage 03（Grafana datasource + Dashboard）完整执行；含门禁后的**本地提交**（根 AGENTS §6）。
- 不含：push/PR/merge/tag/release、部署用户实例、真实外发、付费模型调用、Stage 04–05。
- 分支/基线：`trae/v4-monitoring`；Stage 00/01 基线 `dba3335`，Stage 02/03 基线 `4945ef0`；各阶段开工工作区均干净。

## 2. 阶段状态

| 阶段 | 状态 | 验收/证据 | 备注 |
|---|---|---|---|
| 00 现状审计 | **PASSED** | [审计报告](evidence/00-audit-report.md)、[工作卡](evidence/00-work-card.md) | 只读；无运行证据 |
| 01 应用侧指标 | **PASSED** | [验收报告](evidence/01-report.md)、[工作卡](evidence/01-work-card.md)、[指标目录](metrics-catalog.md) | 端点真实 HTTP 证据 + 模块全量回归 |
| 02 Prometheus | **PASSED** | [验收报告](evidence/02-report.md)、[工作卡](evidence/02-work-card.md) | 5 目标全 UP + 重启后数据保留 |
| 03 Grafana | NOT_STARTED | — | 未授权 |
| 04 故障注入 | NOT_STARTED | — | 未授权 |
| 05 README | NOT_STARTED | — | 未授权 |

当前实施批次：**无**（停点＝授权终点）。

## 3. Stage 00 记录

- 只读审计仓库 POM、Compose、`application.properties`、Flyway 迁移、Java 源码与既有测试；未启动服务/容器/数据库，未读密钥。
- 关键事实：Spring Boot 4.1.3 / Java 21；6 模块；Compose 端口 55506/56806/56406/18099；RabbitMQ 4.4.2-alpine 未启用 prometheus 插件；`reconciliation_outbox` + `reconciliation_dispatch` + `audit_run` 状态模型；既有 `audit.reconciliation.*` 指标；发现 G-01～G-08（见报告 §G）。

## 4. Stage 01 记录

- 交付：任务端到端/尝试耗时拆分、块票数与结果、outbox 最老年龄与重试、Rabbit 消费结果与发布→消费延迟、dispute Prometheus Registry。
- 测试（实际执行）：
  - `ReconciliationMetricsTest` 5/5；
  - `AuditMetricsEndpointTest` 2/2（真实启动 + Testcontainers PG + 真实 HTTP）；
  - `DisputeMetricsEndpointTest` 2/2；
  - audit-service 全量 **96 / 0F / 0E / 2S**；
  - dispute-service 全量 **50 / 0F / 0E / 1S**；
  - 全仓 `-DskipTests package` 7/7 SUCCESS。
- 环境限制（如实记录）：第一次全仓 `verify` 因 `legacy-host` 测试要求 `127.0.0.1:55435` 本地库（Docker 引擎重启后容器未运行）而失败 33 errors；legacy-host 源码未改。未启动用户数据库，改用“全仓编译 + 受影响模块全量测试”。另一次端点测试断言 404 失败（实际 500），仅修正断言。
- 证据：`reports/v4-monitoring/01/prometheus-{audit,dispute}.txt`（Git ignored）、`work/v4-monitoring/{modules-test,package}.log`。

## 5. Stage 02 记录

- 交付：`compose.monitoring.yml`（Prometheus 加入 V3 内部网络、`127.0.0.1:19090`、命名卷、retention 7d/2GiB）、`deploy/monitoring/prometheus.yml`（audit/document/identity/dispute + rabbitmq 共 5 个 job，15s）、`deploy/monitoring/rabbit-mode.override.yml`（验证用 rabbit 模式）。
- 运行时（隔离栈，实际执行）：`compose.v3.yml` 全栈 healthy；Prometheus 5 个目标 `health=up`；`rabbitmq_prometheus` 默认已启用（15692，仅内网），队列 `freight.reconciliation.run.v1` 2 消费者。
- 抓取失败识别：停 `document` 25 s → `up=0` 且 target `lastError` 有值，恢复后回到 1。
- 持久化：同一 10 分钟窗口在重启前后各 4 点/序列一致；`storage.tsdb.retention.time=1w`、`size=2GiB`、`path=/prometheus`。
- 未纳入抓取：`gateway`（无 prometheus 端点）、`legacy-host`（`/actuator/**` 需 ADMIN，无机器凭据）；Broker 指标仅聚合值（`return_per_object_metrics=false` 默认）。均见 [02 报告](evidence/02-report.md) §2/§3。
- 证据：`reports/v4-monitoring/02/`（Git ignored）。

## 6. 本地提交

| 提交 | 内容 | SHA |
|---|---|---|
| Stage 01 实现 | 9 个修改（audit 8 + dispute pom）+ 3 个新增测试 | `f1392966ada3f9b61451e4acdbe92a4f417ccddb` |
| Stage 00/01 文档 | 台账、审计/验收报告、工作卡、指标目录、交接 | `4945ef0` |
| Stage 02 实现 | `compose.monitoring.yml`、`deploy/monitoring/prometheus.yml`、`deploy/monitoring/rabbit-mode.override.yml` | `7b9ad351d0bd21dfc99296fea7b7ffc193711cdc` |
| Stage 02 文档 | 本台账、02 报告/工作卡、指标目录 | 由后续提交补录 |

## 7. 未覆盖与后续

- Rabbit 模式已用 override 验证队列与 Rabbit 应用侧指标；默认拓扑仍为 `db` 模式（无队列声明）。
- `document_task.handoff_status` 交接 outbox 未纳入指标（需 SECURITY DEFINER 函数与迁移），待决策。
- `gateway`/`legacy-host` 未纳入抓取；Broker 指标未按队列拆分（见 [02 报告](evidence/02-report.md) §7）。
- Grafana、故障注入、根 README 尚未执行（Stage 03–05）。
