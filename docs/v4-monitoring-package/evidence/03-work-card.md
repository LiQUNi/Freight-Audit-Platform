# 工作卡 — V4-Monitoring / Stage 03（Grafana 数据源与 Dashboard）

- 阶段/批次ID、状态：V4-MON-03 / **PASSED**（验收见 [03 报告](03-report.md)）
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“继续执行stage02,03”。前置＝Stage 02 PASSED（[02 报告](02-report.md)）。范围＝Grafana provisioning（数据源 + Dashboard）、四个 Row 面板、真实数据验证与截图证据；含门禁后**本地提交**。不含 push/部署/真实外发/付费调用；不含 Stage 04/05。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `0db0e80`（Stage 02 文档提交）；开工工作区干净，未 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：P50/P95/P99 无法从当前 summary 指标计算；Dashboard 需要可重复装载的数据源与面板。本阶段只增加**只读查询与可视化**，不改业务调用链、事务、消息语义。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝Stage 01/02 指标与 Prometheus；输出＝`compose.monitoring.yml` 的 Grafana 服务、provisioning 数据源/Dashboard、审计服务的直方图配置（`application.properties`）。**不改变**业务状态机、错误码、超时、幂等、ack/confirm、迁移。
- 数据owner、受影响契约版本与消费者：无 owner/契约变更；不写业务库；Grafana 只读匿名 Viewer 仅本地。
- 允许文件（显式清单）：`compose.monitoring.yml`、`deploy/monitoring/grafana/provisioning/**`、`deploy/monitoring/grafana/dashboards/freight-audit-async-tasks.json`、`services/audit-service/src/main/resources/application.properties`（仅新增 `management.metrics.distribution.*` 4+2 行）、本目录 Markdown。排除：`compose.v3.yml`、其他服务源码/POM、Flyway 迁移、legacy-host。
- 白名单外必要修复：无。构建镜像时 Docker Hub 解析失败（IPv6 不可达），用镜像站拉取 `eclipse-temurin:21-jre` 并本地打标签后用旧构建器重建，未修改 Dockerfile/Compose。
- 全局不变量、spec验收ID及实际测试/DB断言映射：不触碰金额/权限/并发/租户/RLS/Outbox；验收＝Spec A–D 四区面板 + E 质量要求（单位、No data、rate、多实例聚合、provisioning、固定 UID、截图无敏感信息）。
- AUTH/FIN等决策状态、待用户决定项：无。Chart 仅使用有限基数维度（outcome/reason_class/service），不引入 tenant/任务 ID。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：仅本机隔离栈 + 监控栈（`audit.scope` 标签）；Grafana 宿主 `127.0.0.1:13000`；管理口令默认本地 `admin`（允许用 `GRAFANA_ADMIN_PASSWORD` 覆盖），未提交真实口令；模型 key 为空。
- 基线/失败反例及原始输入：见 [03 报告](03-report.md) §5。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：无迁移/切换；监控栈可整体重建，业务栈数据不受影响。
- 退出条件、风险、阻塞与恢复动作：退出＝datasource/Dashboard 自动装载、每个面板有真实查询结果或明确 No data、截图证据齐备；风险＝隔离栈需先有正常任务流量（用仓库既有 `scripts/v3/e2e-delivery.mjs` 产生）。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 [03 报告](03-report.md)。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage；本阶段不记录自身 SHA。
- 下一动作/交接：Stage 03 完成即停止（不进入 Stage 04）。
