# 工作卡 — V4-Monitoring / Stage 05（根 README 监控章节）

- 阶段/批次ID、状态：V4-MON-05 / **PASSED**（验收见本文件 §实际执行记录）
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“好的，执行吧”（承接“一共只有四个阶段吧，有第五阶段吗”之后的 Stage 05 说明）。前置＝Stage 00–04 **PASSED**（[00](00-audit-report.md)、[01](01-report.md)、[02](02-report.md)、[03](03-report.md)、[04](04-report.md)），满足 `README_MONITORING_UPDATE.md` 的“Stage 00–04 全部验收通过后才执行”。范围＝按 [README 更新要求](../README_MONITORING_UPDATE.md) 在根 `README.md` 新增**唯一**一个 Monitoring 章节；含门禁后**本地提交**（本阶段仅 Markdown）。不含 push/PR/merge/tag/release、部署用户实例、真实外发、付费模型调用。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `ed2d12d`（Stage 04 文档提交）；开工 `git status --short` 为空；未 stash/reset/clean，未触碰用户改动。
- 业务问题、真实入口→调用者→事务/SQL/下游：无业务代码改动。文档事实来源＝现有实现与已验收证据：`compose.monitoring.yml`、`deploy/monitoring/**`、`services/audit-service/src/main/resources/application.properties`（直方图 6 行）、[指标目录](../metrics-catalog.md)、[02](02-report.md)/[03](03-report.md)/[04](04-report.md) 报告、`reports/v4-monitoring/{02,03,04}/`（Git ignored）。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝上述交付物与证据；输出＝根 `README.md` 的 Monitoring 章节（须含监控架构、本地启动、Dashboard、指标说明、故障验证、安全与数据保留）。**不改变**任何错误码、超时、幂等、ack/confirm、租约/fencing、RLS、金额语义；不新增指标、不改默认拓扑。
- 数据owner、受影响契约版本与消费者：无 owner/契约变更；README 只描述已实现能力，不把未抓取目标或未执行场景写成已支持。
- 允许文件（显式清单）：根 `README.md`；`docs/v4-monitoring-package/**/*.md`（本工作卡、台账、交接、必要口径补充）。**禁止**：业务源码、POM、Compose、`deploy/monitoring/**`、Flyway 迁移、脚本、`docs/v3/**` 与其他历史文档。
- 白名单外必要修复：无（若 README 与实现不一致而需改配置/代码，先记录“事实→冲突→必要性”并停在决策点，不在本阶段擅改）。
- 全局不变量、spec验收ID及实际测试/DB断言映射：`README_MONITORING_UPDATE.md` 的 6 项内容 + 5 条 README 验收（命令可在当前仓库复现、端口与 Compose 一致、Dashboard 名称与实际文件一致、指标名与 `/actuator/prometheus` 实际输出一致、故障描述有报告支持、无演示数据/虚构性能提升）。本阶段无应用测试可跑（纯文档），改为静态核对 + 引用既有证据。
- AUTH/FIN等决策状态、待用户决定项：无新增。README 只记录已知边界（gateway/legacy-host 未抓取、Broker 聚合指标、匿名 Viewer 仅本地），相关决策仍留给用户。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：本阶段**不启动任何容器/服务**（Stage 04 结束已 `down`，卷保留）；README 中端口与路径取自实际 Compose 与脚本，不写真实口令、密钥、客户数据；不触碰用户 8086/8087 实例与其数据库。
- 基线/失败反例及原始输入：基线＝Stage 04 结束时 5 个抓取目标 UP、Dashboard 35 个 target 有真实数据、5 个故障场景通过；README 中故障结论逐条对应 04 报告 §1 表格，未执行项显式标注“未验证”。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：无迁移、无在途任务；回退＝`git revert` 本节文档提交（不做，除非用户要求）。
- 退出条件、风险、阻塞与恢复动作：退出＝README 有且仅有一个 Monitoring 章节、6 项内容齐备、5 条验收全过、未覆盖其他章节；风险＝README 与实现漂移，若发现不一致按“文档服从实现”修正 README 而非改代码。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 §实际执行记录。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage（禁 `git add .`/`-A`），提交前 `git diff --cached --check/--stat`；本阶段不记录自身 SHA。
- 下一动作/交接：Stage 05 完成即停止（任务包 00–05 结束），交接见 [handoff/05.md](../handoff/05.md)。

## 实际执行记录

1. **开工核对**：`git status --short` 为空、HEAD `ed2d12d`（Stage 04 文档提交）；通读 [README 更新要求](../README_MONITORING_UPDATE.md)、根 `README.md` 全文、[指标目录](../metrics-catalog.md)、[02](02-report.md)/[03](03-report.md)/[04](04-report.md) 报告，以及 `compose.monitoring.yml`、`deploy/monitoring/prometheus.yml`、`deploy/monitoring/rabbit-mode.override.yml`、`deploy/monitoring/grafana/provisioning/{datasources,dashboards}/*.yml`、`freight-audit-async-tasks.json`。
2. **README 变更**：在“快速运行 V3”（含 IDEA 与测试）之后、“V3 演进与验收”之前新增**唯一** `## Monitoring（监控与可观测性）` 章节（原第 147 行起），含 6 个子章节：监控架构（Micrometer/Actuator → Prometheus → Grafana + `rabbitmq_prometheus` + Compose）、本地启动（真实命令/端口/env 覆盖/rabbit 模式 override/停止方式）、Dashboard（名称、uid、folder、数据源 UID、4 个 Row 与主要面板、数据来源）、指标说明（分组指标名/类型/单位、统计口径、直方图与分位数、标签约束、读取语义、未纳入项）、故障验证（Stage 04 六个场景与未验证项）、安全与数据保留（端点访问、UI 绑定、凭据注入、retention 与卷）。未改动 README 其他任何章节。
3. **静态核对（本阶段的实际验证手段）**：
   - `^## Monitoring` 计数 = **1**；
   - 新章节内相对链接 **8/8** 目标文件存在（compose.monitoring.yml、deploy/monitoring/prometheus.yml、Dashboard JSON、ledger、metrics-catalog、02/03/04 报告）；
   - 指标名对照 Stage 01 端点实测输出 `reports/v4-monitoring/01/prometheus-audit.txt` 逐一命中：`task_duration_seconds`、`run_duration_seconds`、`dispatch_total`、`active`、`dispatch_ready/claimed/dead`、`chunk_duration_seconds`、`chunk_items`、`chunk_outcome_total`、`outbox_pending`、`outbox_oldest_age_seconds`、`outbox_dead`、`publish_total`、`confirm_total`、`return_total`、`outbox_retry_total`、`dead_total`、`consume_total`、`message_delay_seconds`、`queue_depth`、`queue_age_seconds`、`lease_lost_total`；
   - 端口 `19090`/`13000`、镜像 `prom/prometheus:v3.8.1`、`grafana/grafana:12.2.0`、`rabbitmq:4.4.2-alpine`、env 变量名（`MONITORING_PROMETHEUS_PORT`/`MONITORING_GRAFANA_PORT`/`MONITORING_RETENTION_TIME`/`MONITORING_RETENTION_SIZE`/`V3_MONITORING_NETWORK`/`GRAFANA_ADMIN_PASSWORD`）与 Compose 原文一致；
   - Dashboard 标题 `Freight Audit Platform — Async Task Monitoring`、uid `freight-audit-async-tasks`、folder `Freight Audit`（provisioning `dashboards.yml`）、27 面板/35 target 与 JSON 及 Stage 03 报告一致。
4. **反向核对**：README 未列出未实现指标；`gateway`/`legacy-host` 未抓取、Broker 聚合指标、匿名 Viewer 仅本地、多实例 fencing 与 Broker 节点级故障未验证，均按事实标注。
5. **测试**：本阶段仅 Markdown，无源码/配置变更，按根 AGENTS §6 不重跑应用测试；未启动任何容器或服务（Stage 04 结束后保持 `down`，卷保留）。
6. **提交范围**：`README.md`、`docs/v4-monitoring-package/ledger.md`、`docs/v4-monitoring-package/evidence/05-work-card.md`、`docs/v4-monitoring-package/handoff/05.md`；逐文件 stage，本文件不记录自身 SHA。
