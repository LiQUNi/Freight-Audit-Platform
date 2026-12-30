# 工作卡 — V4-Monitoring / Stage 01（应用侧指标接入）

- 阶段/批次ID、状态：V4-MON-01 / **IN_PROGRESS → 验收后 PASSED**
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现完整授权阶段00与阶段01，完成阶段00后自动进去阶段01，完成阶段01后停止”。前置＝Stage 00 审计完成（[报告](00-audit-report.md)）。范围＝Actuator/Micrometer 指标采集与端点，不含 Prometheus/Grafana 部署（Stage 02/03）、不含 push/部署/真实外发/付费调用；本地提交按根 AGENTS §6 门禁（完整、测试通过、逐文件 stage）执行。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `dba3335`；开工仅有任务包未跟踪文件；未 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：复算任务、500 票块、outbox、Rabbit 唤醒消息缺少统一口径；`outbox` 最老年龄被写入 Broker 队列年龄；dispute 无 Prometheus Registry。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝Stage 00 审计事实；输出＝低基数指标与 `/actuator/prometheus` 端点。**不改变**任何业务状态、错误码、超时、幂等或 ack/confirm 顺序；指标记录均在业务提交之后或事务外。
- 数据owner、受影响契约版本与消费者：无 owner/契约变更；`ReconciliationMessage` 载荷（最小 ID 信封）不变，仅新增 AMQP `timestamp` 属性。
- 允许文件（显式清单）：`services/dispute-service/pom.xml`；`services/audit-service/src/main/java/.../reconciliation/ReconciliationMetrics.java`、`ReconciliationDispatchRepository.java`、`ReconciliationOutboxRepository.java`、`mapper/DispatchMapper.java`、`src/main/resources/mappers/DispatchMapper.xml`、`ingestion/ReconciliationDispatchWorker.java`、`ingestion/ParcelRelationImportService.java`、`ingestion/ReconciliationRabbitTransport.java`；`services/audit-service/src/test/java/.../reconciliation/ReconciliationMetricsTest.java`、`.../AuditMetricsEndpointTest.java`；`services/dispute-service/src/test/java/.../DisputeMetricsEndpointTest.java`；本目录 Markdown。排除：legacy-host 源码、迁移、Compose、其他模块。
- 白名单外必要修复：`/actuator/env` 等未暴露端点被统一异常处理映射为 500（非本阶段引入）；仅调整测试断言为“非 200 且无配置内容”，未改业务异常映射。
- 全局不变量、spec验收ID及实际测试/DB断言映射：RLS/Outbox 原子写/Publisher Confirm/块提交/Fencing/恢复/取消竞争均未改；`AuditRunAuthorityTest` 4/4 复跑通过。
- AUTH/FIN等决策状态、待用户决定项：无。G-03（document outbox 指标）、G-05（RabbitMQ 插件）留待 Stage 02+。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：仅 Testcontainers 临时容器 `postgres:16-alpine`（随机端口、用后销毁）；未触碰 8086/8087 及用户卷；模型关闭；证据只含指标名与数值。
- 基线/失败反例及原始输入：首次端点测试因未暴露端点返回 500 失败；修正断言后通过（未改变量语义）。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：无迁移/切换；不启动常驻服务。
- 退出条件、风险、阻塞与恢复动作：退出＝指标端点可访问、口径审查、模块回归通过；风险＝默认 db 模式不产生 Rabbit 队列深度/延迟样本（代码路径已实现，需 Stage 02 用 rabbit 模式验证）。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 [01 报告](01-report.md)。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage；本阶段不记录自身 SHA，由下次文档提交补录。
- 下一动作/交接：Stage 01 完成即停止，不进入 Stage 02；交接见 [handoff](handoff/00-01.md)。
