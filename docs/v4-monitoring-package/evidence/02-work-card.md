# 工作卡 — V4-Monitoring / Stage 02（Prometheus 抓取与存储）

- 阶段/批次ID、状态：V4-MON-02 / **PASSED**（验收见 [02 报告](02-report.md)）
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“继续执行stage02,03”。前置＝Stage 00/01 PASSED（[01 报告](01-report.md)）。范围＝Prometheus 配置、隔离 Compose、抓取验证、retention/volume 验证与证据；含门禁后**本地提交**（根 AGENTS §6）。不含 push/部署用户实例/真实外发/付费调用；不含 Stage 04/05。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `4945ef0`；开工工作区干净（`git status --short` 空），未 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：Stage 01 仅在应用内暴露 `/actuator/prometheus`；仓库无跨服务抓取配置、无时序存储与保留策略，RabbitMQ Broker 指标未采集。本阶段只增加**只读抓取**，不进入业务调用链、不改任何事务/SQL/消息语义。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝Stage 01 已实现指标与 V3 隔离栈；输出＝Prometheus 服务 + `deploy/monitoring/prometheus.yml` + 隔离抓取网络。**不改变**业务状态机、错误码、超时、幂等、ack/confirm、迁移。
- 数据owner、受影响契约版本与消费者：无数据 owner/契约变更；不写任何业务库表；Prometheus 只读抓取。
- 允许文件（显式清单）：`compose.monitoring.yml`（新增）、`deploy/monitoring/prometheus.yml`（新增）、`deploy/monitoring/rabbit-mode.override.yml`（新增，验证用）、本目录 Markdown（工作卡/报告/台账/指标目录/交接）。排除：`compose.v3.yml`、各服务源码与 POM、Flyway 迁移、`deploy/prometheus.yml`（旧 `compose.yml` 专用，保持不动）、legacy-host。
- 白名单外必要修复：无（RabbitMQ 4.4.2-alpine 自带 `rabbitmq_prometheus-4.4.2` 且 `/etc/rabbitmq/enabled_plugins` 默认已启用，无需改 `compose.v3.yml`）。
- 全局不变量、spec验收ID及实际测试/DB断言映射：不触碰金额/权限/并发/租户/RLS/Outbox 原子性；验收＝Spec 交付证据 1–6（targets、up、任务指标、Outbox 指标、RabbitMQ 队列指标、重启后保留）。
- AUTH/FIN等决策状态、待用户决定项：抓取目标范围＝audit/document/identity/dispute + rabbitmq。`gateway` 的 actuator 只暴露 `info`（无 prometheus 端点），`legacy-host` 的 `/actuator/**` 需 `ROLE_ADMIN` 会话/Basic（隔离栈无机器凭据，且不得把长期明文口令写入配置）→ 两者不纳入抓取，作为缺口记录并给出后续选项。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：仅操作本机 V3 隔离栈（Compose project `freight-audit-v3`，标签 `audit.scope: v3-isolated`）与新增监控栈（标签 `audit.scope: v4-monitoring-isolated`）；不触碰用户 8086/8087 实例与其库；模型 key 为空；证据只含指标名/数值/端口，不含口令。
- 基线/失败反例及原始输入：见报告 §5（如实记录失败与修正）。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：无迁移、无切换；监控栈可整体 `down`，不影响业务栈数据。
- 退出条件、风险、阻塞与恢复动作：退出＝5 个目标全 UP、任务/Outbox/Rabbit 指标可查询、容器重启后历史仍在；风险＝Prometheus 与 Grafana 宿主端口若已被占用需改端口；隔离栈首次构建耗时。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 [02 报告](02-report.md)。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage，本阶段不记录自身 SHA（由下次文档提交补录）。
- 下一动作/交接：Stage 02 完成即进入 Stage 03（Grafana），Stage 03 完成后停止。
