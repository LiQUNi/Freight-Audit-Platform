# V4 Monitoring 执行台账

本台账只记录 `docs/v4-monitoring-package/` 任务包的执行状态，不改写 [V3 台账](../v3/ledger.md) 与 MyBatis 台账。

## 1. 授权

- 2026-12-30 用户原文：“阅读v4-monitoring-package，现完整授权阶段00与阶段01，完成阶段00后自动进去阶段01，完成阶段01后停止”。
- 授权范围：Stage 00（现状审计）与 Stage 01（Micrometer/Actuator 应用侧指标）完整执行；含门禁后的**本地提交**（根 AGENTS §6）。
- 不含：push/PR/merge/tag/release、部署用户实例、真实外发、付费模型调用、Stage 02–05。
- 分支/基线：`trae/v4-monitoring` / `dba3335`；开工仅 `docs/v4-monitoring-package/` 未跟踪，无 staged/unstaged 改动。

## 2. 阶段状态

| 阶段 | 状态 | 验收/证据 | 备注 |
|---|---|---|---|
| 00 现状审计 | **PASSED** | [审计报告](evidence/00-audit-report.md)、[工作卡](evidence/00-work-card.md) | 只读；无运行证据 |
| 01 应用侧指标 | **PASSED** | [验收报告](evidence/01-report.md)、[工作卡](evidence/01-work-card.md)、[指标目录](metrics-catalog.md) | 端点真实 HTTP 证据 + 模块全量回归 |
| 02 Prometheus | NOT_STARTED | — | 未授权 |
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

## 5. 本地提交

| 提交 | 内容 | SHA |
|---|---|---|
| 实现提交 | 9 个修改（audit 8 + dispute pom）+ 3 个新增测试 | `f1392966ada3f9b61451e4acdbe92a4f417ccddb` |
| 文档提交 | 本台账、审计/验收报告、工作卡、指标目录、交接 | 由后续文档提交补录 |

## 6. 未覆盖与后续

- Rabbit 模式指标（queue depth/age、message delay、consume）在默认 `db` 模式无真实样本，留待 Stage 02 用 `rabbit` 模式验证。
- `document_task.handoff_status` 交接 outbox 未纳入指标（需 SECURITY DEFINER 函数与迁移），待决策。
- RabbitMQ Broker 指标、Prometheus retention/多目标、Grafana、故障注入、根 README 均未执行（Stage 02–05）。
- `legacy-host` 旧指标未同步新口径；回退拓扑下的语义差异需在 Stage 02 文档标注。
