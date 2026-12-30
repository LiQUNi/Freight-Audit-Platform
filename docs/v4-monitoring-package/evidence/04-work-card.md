# 工作卡 — V4-Monitoring / Stage 04（故障注入与验收）

- 阶段/批次ID、状态：V4-MON-04 / **PASSED**（验收见 [04 报告](04-report.md)）
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“继续进行04阶段”。前置＝Stage 00–03 **PASSED**（[00](00-audit-report.md)、[01](01-report.md)、[02](02-report.md)、[03](03-report.md)）。范围＝按 `stages/04-fault-validation-{intent,plan,spec}.md` 在隔离栈内执行 5 个故障场景（RabbitMQ 不可用/恢复、消费者能力不足、批次中途崩溃与恢复、提交后未 ACK、取消与发布竞争），记录指标与业务断言证据；含门禁后**本地提交**（仅文档与证据说明）。不含 push/PR/merge/tag/release、部署用户实例、真实外发、付费模型调用，不含 Stage 05（根 README）。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `f5ccd2d`（Stage 03 文档提交）；开工 `git status --short` 为空；未 stash/reset/clean，未触碰用户改动。
- 业务问题、真实入口→调用者→事务/SQL/下游：验证“监控指标是否反映真实故障”与“故障下业务正确性是否保持”。入口＝网关 `http://127.0.0.1:18099`（gateway → legacy-host → audit）的普通账号合同/关系导入/复算链路；下游＝audit 库 `audit_run`/`reconciliation_dispatch`/`reconciliation_outbox`/`charge_assessment` 与 RabbitMQ 队列 `freight.reconciliation.run.v1`（quorum，`x-delivery-limit=10`）。本阶段**只注入故障与观测**，不改业务代码、状态机、SQL、迁移、Compose 默认拓扑。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝Stage 01 指标 + Stage 02 Prometheus + Stage 03 Dashboard；输出＝`reports/v4-monitoring/04/`（Prometheus 查询响应、DB 断言、容器退出码、截图）与本目录 Markdown。**不改变**任何错误码、超时、幂等、ack/confirm、租约/fencing、RLS 语义；故障开关只通过容器环境变量 `AUDIT_FAILPOINT`/`AUDIT_FAILPOINT_HOLD_MS`/`AUDIT_CONSUMER_ENABLED`/`AUDIT_RECONCILIATION_MODE` 在**临时 override（`work/`，不提交）**中启用，默认拓扑与生产 profile 不包含任何故障开关。
- 数据owner、受影响契约版本与消费者：无 owner/契约变更；只在隔离栈（Compose project `freight-audit-v3`，标签 `audit.scope: v3-isolated`）内写测试业务数据；不触碰用户 8086/8087 实例与其数据库。
- 允许文件（显式清单）：`docs/v4-monitoring-package/**/*.md`（工作卡、04 报告、台账、交接、指标目录如需口径补充）；临时脚本/override/大样本 CSV 放 `work/v4-monitoring/`（**不提交**）；证据放 `reports/v4-monitoring/04/`（Git ignored）。**禁止**：改 `compose.v3.yml`/`compose.monitoring.yml` 默认值、业务源码、POM、Flyway 迁移、`deploy/monitoring/**` 交付配置。
- 白名单外必要修复：无（若发现必须改源码才能验证的缺陷，先记录“失败断言→调用链→必要性→最小范围”，并停在决策点）。
- 全局不变量、spec验收ID及实际测试/DB断言映射：不触碰金额/权限/并发/租户/RLS/Outbox 语义；spec §业务正确性（500 票块与 checkpoint 原子提交、已提交块不丢失、未提交块可重试、重复消息不重复写入、已完成任务不再执行、已取消任务不启动、租约/fencing 阻止旧执行者）＋§监控正确性（Rabbit 不可用时 outbox pending/oldest age 真实、发布失败 Counter 真实增加、恢复后回落、Ready/等待指标变化、耗时统计符合定义、无数据不虚构、重启后 retention 内数据保留）。
- AUTH/FIN等决策状态、待用户决定项：无。故障注入不改变权限判定；不复算金额口径。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：隔离栈 `freight-audit-v3`（PG `127.0.0.1:55506`、Rabbit `127.0.0.1:56806`、Redis `127.0.0.1:56406`、gateway `127.0.0.1:18099`）＋监控栈 `freight-audit-monitoring`（Prometheus `127.0.0.1:19090`、Grafana `127.0.0.1:13000`）；仅操作本次创建且已核对标签的容器/卷；`DEEPSEEK_API_KEY`/`DOCUMENT_MODEL_KEY` 为空；证据不含口令与真实客户数据。
- 基线/失败反例及原始输入：基线＝Stage 03 结束时 5 个抓取目标 UP、Dashboard 35 个 target 有真实数据；失败反例（如有）原样记录在 04 报告 §失败与修正，不删样本、不改预期。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：无迁移；每个场景结束后把 audit 容器恢复默认拓扑（`compose.v3.yml` 无 override）并确认业务链路可用；监控栈可整体重建。
- 退出条件、风险、阻塞与恢复动作：退出＝5 个场景均有“注入方式 + 预期指标 + 真实观测 + 业务断言 + 证据”，且隔离资源用后 `down`（不加 `-v`）；风险＝容器被 failpoint `Runtime.halt(137)` 终止后需重建容器并等待租约到期，可能出现自动续跑或需 `resume`，按实际观测记录，不修饰结果。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：5 个场景全部在隔离栈真实注入并通过（含 C1/C2 两个崩溃点）；全局重复 assessment 0、dispatch/outbox 无异常残留；证据 `reports/v4-monitoring/04/`（scenario-A..E.json、raw/、prometheus-range.json、audit-*.log、4 张截图）。**未改任何源码/Compose/迁移/POM**，因此未重跑应用测试；阶段内只新增本目录 Markdown。失败与修正见 [04 报告](04-report.md) §8。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage（禁 `git add .`/`-A`），提交前 `git diff --cached --check/--stat`；本阶段不记录自身 SHA。
- 下一动作/交接：Stage 04 完成即停止，不进入 Stage 05。
