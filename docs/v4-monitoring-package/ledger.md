# V4 Monitoring 执行台账

本台账只记录 `docs/v4-monitoring-package/` 任务包的执行状态，不改写 [V3 台账](../v3/ledger.md) 与 MyBatis 台账。

## 1. 授权

- 2026-12-30 用户原文：“阅读v4-monitoring-package，现完整授权阶段00与阶段01，完成阶段00后自动进去阶段01，完成阶段01后停止”。
- 2026-12-30 用户原文：“继续执行stage02,03”。范围＝Stage 02（Prometheus 抓取/存储）与 Stage 03（Grafana datasource + Dashboard）完整执行；含门禁后的**本地提交**（根 AGENTS §6）。
- 2026-12-30 用户原文：“继续进行04阶段”。范围＝Stage 04（故障注入与验收）完整执行：5 个必测场景（RabbitMQ 不可用/恢复、消费者能力不足、批次中途崩溃、提交后未 ACK、取消与发布竞争）＋证据/报告；含门禁后**本地提交**（本阶段无源码改动，仅文档）。
- 2026-12-30 用户原文：“好的，执行吧”（承接“一共只有四个阶段吧，有第五阶段吗”的答复：Stage 05 无 `stages/05-*.md`，要求见 [README_MONITORING_UPDATE.md](README_MONITORING_UPDATE.md)，且 Stage 00–04 全部通过后才执行）。范围＝Stage 05（根 README 监控章节）完整执行＋门禁后**本地提交**（仅 Markdown）。
- 不含：push/PR/merge/tag/release、部署用户实例、真实外发、付费模型调用。
- 分支/基线：`trae/v4-monitoring`；Stage 00/01 基线 `dba3335`，Stage 02/03 基线 `4945ef0`，Stage 04 基线 `f5ccd2d`，Stage 05 基线 `ed2d12d`；各阶段开工工作区均干净。

## 2. 阶段状态

| 阶段 | 状态 | 验收/证据 | 备注 |
|---|---|---|---|
| 00 现状审计 | **PASSED** | [审计报告](evidence/00-audit-report.md)、[工作卡](evidence/00-work-card.md) | 只读；无运行证据 |
| 01 应用侧指标 | **PASSED** | [验收报告](evidence/01-report.md)、[工作卡](evidence/01-work-card.md)、[指标目录](metrics-catalog.md) | 端点真实 HTTP 证据 + 模块全量回归 |
| 02 Prometheus | **PASSED** | [验收报告](evidence/02-report.md)、[工作卡](evidence/02-work-card.md) | 5 目标全 UP + 重启后数据保留 |
| 03 Grafana | **PASSED** | [验收报告](evidence/03-report.md)、[工作卡](evidence/03-work-card.md) | provisioning 自动装载 + 35 个面板查询有真实数据 |
| 04 故障注入 | **PASSED** | [验收报告](evidence/04-report.md)、[工作卡](evidence/04-work-card.md) | 5 场景（含 C 两个崩溃点）真实注入；全局重复写入 0 |
| 05 README | **PASSED** | [工作卡](evidence/05-work-card.md)、根 [README](../../README.md) `## Monitoring（监控与可观测性）` | 唯一章节；6 项内容齐备；8/8 链接、指标名与端点实测输出一致 |

当前实施批次：**无**（任务包 Stage 00–05 全部完成，停点＝Stage 05 完成）。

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

## 6. Stage 03 记录

- 交付：`compose.monitoring.yml` 增加 Grafana（`127.0.0.1:13000`、命名卷、口令 env 注入）；provisioning 数据源（UID `freight-audit-prometheus`）与 Dashboard provider；`freight-audit-async-tasks.json`（27 面板 = 4 Row + 23 数据面板）；audit `application.properties` 新增 6 行 `management.metrics.distribution.*` 开启直方图。
- 自动装载（实际执行）：`/api/datasources` 返回 Prometheus（isDefault），`/api/dashboards/uid/freight-audit-async-tasks` 返回 27 面板、folder `Freight Audit`；重建容器无须手工导入。
- 正常业务流量：用 `scripts/v3/V3Harness.psm1` 的普通账号 HTTP 助手（临时脚本）跑通 合同（含费率附件映射）→ 关系导入 → 复算，`run` 终态 **COMPLETED**；产生任务 1、尝试 1、块票数 3、publish/confirm/consume 各 1。
- 面板验证：35 个 target 经 Grafana `/api/ds/query` 全部返回序列；P50/P95/P99 实测 1.611/1.772/1.786 s（E2E）、0.257/0.267/0.268 s（尝试）、0.123/0.133/0.134 s（块）；发布→消费延迟 1.029/1.069 s。
- 失败记录：`e2e-delivery.mjs` 在合同 `#rateUpload` 超时（改用 HTTP 链路脚本）；Docker Hub IPv6 不可达（改用镜像站 + 旧构建器重建 audit 镜像）；面板校验脚本两次自身缺陷（已修正）。
- 证据：`reports/v4-monitoring/03/`（panel-queries.json、traffic.json、3 张分段截图、失败 E2E 的 evidence.json；Git ignored）。

## 7. Stage 04 记录

- 交付：仅证据与文档（无源码/Compose/迁移改动）。故障通过**临时 override 与 failpoint 环境变量**在隔离栈启用，文件在 `work/v4-monitoring/04/`（不提交）；默认拓扑与生产 profile 不含任何故障开关。
- 场景（隔离栈实际执行，证据 `reports/v4-monitoring/04/`）：
  - **A RabbitMQ 停止/恢复**：outbox pending 1、oldest age 43 s、publish failed 6、retry(broker_unavailable) 6、`up{job="rabbitmq"}=0`，批次停留 QUEUED 42 s；恢复后 pending 0、confirmed/consume 3、任务 COMPLETED、outbox SENT。
  - **B 消费者能力不足**：Ready 3 / Unacked 0 / Consumers 0 / 应用 queue depth 3 / dispatch ready 3；恢复后全部 COMPLETED、队列清空，发布→消费延迟均值 **27.87 s**（正常路径 1.03 s）。
  - **C1 HALT_MID_CHUNK**（1200 票，exit 137）：崩溃时 offset 0、assessments 0（块与 checkpoint 同时回滚）；新执行者接管后 COMPLETED、1200 票、重复 0、dispatch 第 2 次尝试 DONE。
  - **C2 HALT_AFTER_CHUNK_1**：崩溃时 offset 500、assessments 500；恢复只写 2 块 700 票，最终 1200 票、重复 0（已提交块未丢失、未重算）。
  - **D HALT_AFTER_COMPLETE_BEFORE_ACK**：业务事务已提交（COMPLETED/3 条）后进程终止；重投递 `consume{outcome="duplicate"}=1`，assessments 3→3、无重复写入。
  - **E1 取消与最终发布竞争**：取消 200 → CANCELLED，可建案差额 before/after 均 3（new 0、lost 0），`task{cancelled}`=1；**E2 已取消任务的消息**被消费者拒绝执行（assessments 0、consume duplicate 1）。
- 全局一致性（隔离库直查）：重复 assessment 组 **0**；`audit_run` 15 COMPLETED / 2 CANCELLED；dispatch 17 DONE（无 CLAIMED/DEAD）；outbox 17 SENT（无 PENDING/SENDING/DEAD）。
- 失败与修正（详见 [04 报告](evidence/04-report.md) §8）：临时脚本 outbox 列名 `state→status`；B 首轮中断留下未消费消息（重跑前清空）；D 首轮因遗留投递导致 failpoint 启动即 halt（增加“队列必须为空”前置）；E 首轮 `$input` 与 PowerShell 自动变量冲突（400，改名）；`compose up -d audit` 连带重跑 migrate 依赖（后续统一 `--no-deps`）。
- 监控边界（供 Stage 05 文档）：指标为服务级累计，容器重建后计数器归零；15 s 采样无法证明毫秒级“未 ACK”窗口，必须以 DB 状态＋Counter 组合证明。
- 环境：隔离栈与监控栈用后 `down`（**不加 `-v`**），卷保留；恢复默认拓扑后 audit 为 `db` 模式、publisher/consumer=false、无 `AUDIT_FAILPOINT`，`/login` 200。

## 8. Stage 05 记录

- 交付：根 `README.md` 新增唯一 `## Monitoring（监控与可观测性）`（位于“快速运行 V3”之后、“V3 演进与验收”之前），6 个子章节＝监控架构、本地启动、Dashboard、指标说明、故障验证、安全与数据保留；未改动 README 其他章节。文档证据＝[工作卡](evidence/05-work-card.md)。
- 内容口径（全部取自实际文件与已验收证据）：
  - 架构：四个业务服务 `/actuator/prometheus` + RabbitMQ `15692/metrics`（`rabbitmq_prometheus` 默认启用）→ Prometheus `127.0.0.1:19090`（15 s、5 job、7 d/2 GB 命名卷）→ Grafana `127.0.0.1:13000`（provisioning 自动装载）。
  - 启动：`scripts/v3/New-V3Env.ps1` → `compose.v3.yml --env-file work/v3/compose.env up -d` → `compose.monitoring.yml up -d`；rabbit 模式验证用 `-f deploy/monitoring/rabbit-mode.override.yml ... --no-deps audit`；停止只用 `down`（不加 `-v`）。
  - Dashboard：`Freight Audit Platform — Async Task Monitoring`（uid `freight-audit-async-tasks`、folder `Freight Audit`、数据源 UID `freight-audit-prometheus`、27 面板/35 target），4 个 Row 的用途与数据来源逐行列出。
  - 指标：按任务/调度/分块/Outbox/Rabbit 应用侧/Broker 六组列名与类型/单位，写明口径（端到端、尝试、outbox 年龄≠Broker 排队）、直方图与 `histogram_quantile`、标签白名单、累计值/重建归零、15 s 采样、未纳入 gateway/legacy-host 与 Broker 聚合限制。
  - 故障验证：Stage 04 六个场景（含 C1/C2）与结果表；未验证项（多实例 fencing、Broker 节点级故障、数据库不可用、三域业务面板）显式标注。
  - 安全与保留：actuator 端点靠内网边界、UI 仅 `127.0.0.1`、匿名 Viewer 仅本地、`GRAFANA_ADMIN_PASSWORD` 注入、retention 与两个命名卷、禁用 `down -v`。
- 静态核对（本阶段验证手段，纯文档无应用测试）：`^## Monitoring` 计数 1；新章节相对链接 8/8 存在；指标名与 Stage 01 端点实测输出逐项命中；端口/镜像 tag/env 变量与 Compose 原文一致；Dashboard 标题/uid/folder/面板数与 JSON 及 Stage 03 报告一致。未启动容器或服务。
- 结果：与 [README 更新要求](README_MONITORING_UPDATE.md) 的 6 项内容及 5 条验收全部满足；未出现演示数据、虚构性能或未验证结论。

## 9. 本地提交

| 提交 | 内容 | SHA |
|---|---|---|
| Stage 01 实现 | 9 个修改（audit 8 + dispute pom）+ 3 个新增测试 | `f1392966ada3f9b61451e4acdbe92a4f417ccddb` |
| Stage 00/01 文档 | 台账、审计/验收报告、工作卡、指标目录、交接 | `4945ef0` |
| Stage 02 实现 | `compose.monitoring.yml`、`deploy/monitoring/prometheus.yml`、`deploy/monitoring/rabbit-mode.override.yml` | `7b9ad351d0bd21dfc99296fea7b7ffc193711cdc` |
| Stage 02 文档 | 本台账、02 报告/工作卡、指标目录 | `0db0e80` |
| Stage 03 实现 | Grafana 服务与 provisioning、Dashboard JSON、audit 直方图配置 | `ddb281c03e89324d397f41e2b9f416a6d4ef5f88` |
| Stage 03 文档 | 本台账、03 报告/工作卡、指标目录、交接 | `f5ccd2d` |
| Stage 04 文档 | 本台账、04 报告/工作卡、交接 | `ed2d12d` |
| Stage 05 文档 | 根 README Monitoring 章节、本台账、05 工作卡、交接 | 由后续提交补录 |

## 10. 未覆盖与后续

- Rabbit 模式已用 override 验证队列与 Rabbit 应用侧指标；默认拓扑仍为 `db` 模式（无队列声明）。
- `document_task.handoff_status` 交接 outbox 未纳入指标（需 SECURITY DEFINER 函数与迁移），待决策。
- `gateway`/`legacy-host` 未纳入抓取；Broker 指标未按队列拆分（见 [02 报告](evidence/02-report.md) §7）。
- Dashboard 只覆盖 audit + rabbitmq 域；dispute/document/identity 仅有基础 JVM/HTTP 指标，未建面板。
- Grafana 匿名 Viewer 仅限本地 `127.0.0.1`；对外暴露前必须关闭。
- 故障注入已完成（Stage 04）；根 README Monitoring 章节已完成（Stage 05），上述未纳入项均在 README §4 如实标注，未写成已支持。
- 故障注入只覆盖单实例隔离栈；多实例 fencing 竞争与 Broker 节点级故障未覆盖（见 [04 报告](evidence/04-report.md) §9）。
- 任务包 Stage 00–05 全部结束；后续如需补缺口（gateway/legacy-host 指标暴露方式、Broker 按队列指标、告警规则）需新的用户授权与决策。
