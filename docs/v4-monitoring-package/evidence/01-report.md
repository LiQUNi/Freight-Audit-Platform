# Stage 01 验收报告 — 应用侧指标采集

## 环境信息

- Git：分支 `trae/v4-monitoring`，HEAD `dba3335`（本阶段改动未提交；实现提交 SHA 由后续文档提交补录）
- OS：Windows（PowerShell 7）；Docker Engine 29.8.2（仅用于 Testcontainers 临时 `postgres:16-alpine`；未启动任何用户 Compose 容器）
- Java：21.0.11（Oracle JDK）；Spring Boot：4.1.3；Micrometer：**1.17.3**（Boot BOM 解析，`dependency:tree` 实测）
- 未使用 Compose 文件/profile；模型调用关闭；未读取任何密钥

## 阶段

- [x] 00 Audit（[报告](00-audit-report.md)）
- [x] 01 Instrumentation（本文件）
- [ ] 02 Prometheus
- [ ] 03 Grafana
- [ ] 04 Fault Validation
- [ ] 05 README Update

## 1. 本阶段完成内容

1. **任务域拆分**：`task.duration`（端到端，DB `created_at→finished_at`）与 `run.duration`（单次执行尝试）分开；新增 `dispatch.claimed` Gauge（等待/在途执行占用）。
2. **批次域**：新增 `chunk.items`（每块票数）与 `chunk.outcome`（committed/failed/cancelled）；原 `chunk.duration` 保留。
3. **Outbox 域**：新增 `outbox.oldest.age.seconds`，不再把 outbox 年龄写入 `queue.age.seconds`；新增 `outbox.retry`（reason_class=broker_unavailable/confirm_failed）。
4. **RabbitMQ 应用侧**：消费结果 `consume`（success/duplicate/rejected/unavailable/failure）、`message.delay`（发布端 `MessageProperties.timestamp` → 消费开始）；DLQ 隔离消息不再污染业务发布指标。
5. **dispute 服务**补充 `micrometer-registry-prometheus`，`/actuator/prometheus` 由 404 变为可用。
6. 指标目录归档：[metrics-catalog.md](../metrics-catalog.md)。

未实现（明确未做）：Prometheus 抓取、Grafana、RabbitMQ Broker 插件/exporter、document outbox 指标、告警规则——属 Stage 02–04 或后续决策。

## 2. 修改/新增文件清单

| 文件 | 说明 |
|---|---|
| `services/audit-service/.../reconciliation/ReconciliationMetrics.java` | 指标定义与口径 |
| `.../reconciliation/ReconciliationOutboxRepository.java` | 快照传参（claimed/最老年龄） |
| `.../reconciliation/ReconciliationDispatchRepository.java` | 只读 `runOutcome` |
| `.../reconciliation/mapper/DispatchMapper.java`、`src/main/resources/mappers/DispatchMapper.xml` | `runOutcome` 查询（新增 SELECT，不改既有语句） |
| `.../ingestion/ReconciliationDispatchWorker.java` | 端到端耗时读取（事务外，失败不影响业务） |
| `.../ingestion/ParcelRelationImportService.java` | 块票数/结果计数 |
| `.../ingestion/ReconciliationRabbitTransport.java` | 消费计数、延迟、DLQ 指标隔离、outbox 重试 |
| `services/dispute-service/pom.xml` | Prometheus Registry |
| `services/audit-service/.../test/.../ReconciliationMetricsTest.java`（新增） | 5 个指标口径单测 |
| `services/audit-service/.../test/.../AuditMetricsEndpointTest.java`（新增） | 2 个真实端点测试 |
| `services/dispute-service/.../test/.../DisputeMetricsEndpointTest.java`（新增） | 2 个真实端点测试 |

未改动：`legacy-host`（源码/指标）、任何 Flyway 迁移、Compose、Dockerfile、脚本、`docs/v3/**`。

## 3. 指标/配置清单

见 [Metrics Catalog](../metrics-catalog.md)。Actuator 配置未变（audit：`health,prometheus`；dispute：`health,prometheus`），未新增暴露端点。

## 4. 执行的命令

```powershell
.\mvnw.cmd -B -pl services/audit-service test-compile
.\mvnw.cmd -B -pl services/dispute-service test-compile
.\mvnw.cmd -B -pl services/audit-service -Dtest=ReconciliationMetricsTest -DfailIfNoTests=false test
.\mvnw.cmd -B -pl services/audit-service -Dtest=AuditMetricsEndpointTest -DfailIfNoTests=false test
.\mvnw.cmd -B -pl services/dispute-service -Dtest=DisputeMetricsEndpointTest -DfailIfNoTests=false test
.\mvnw.cmd -B -DskipTests package
.\mvnw.cmd -B -pl services/audit-service,services/dispute-service test
```

## 5. 测试结果

| 范围 | 结果 | 说明 |
|---|---|---|
| `ReconciliationMetricsTest` | **5/5 通过** | 名称/类型/标签/口径拆分/无租户标签 |
| `AuditMetricsEndpointTest` | **2/2 通过** | 真实启动 + 真实 PG；`/actuator/prometheus` 200 且含复算指标；未暴露端点非 200 且无配置内容 |
| `DisputeMetricsEndpointTest` | **2/2 通过** | 真实启动；`/actuator/prometheus` 200 且含 JVM/HTTP 指标 |
| audit-service 全量 | **96 tests / 0F / 0E / 2S**，BUILD SUCCESS | 跳过为既有性能基准（`AuditReadPerformanceTest`、`AuditSourceFactBatchPerformanceTest`） |
| dispute-service 全量 | **50 tests / 0F / 0E / 1S**，BUILD SUCCESS | 跳过为既有 `DisputeReadPerformanceTest` |
| 全仓 `-DskipTests package` | **7/7 模块 SUCCESS** | 证明跨模块编译无影响 |

**失败的尝试（如实记录）**：第一次运行全仓 `mvn -B verify` 时，`legacy-host` 的 `ApplicationFlowTest` 因 `Connection to 127.0.0.1:55435 refused` 导致 Spring 上下文启动失败（33 errors）。该端口是 `compose.yml` 的本地 PostgreSQL，Docker 引擎重启后容器未运行；**不是本阶段改动导致**（`git status` 显示 legacy-host 无任何修改）。全仓 verify 因此停止，改为“全仓编译 + 受影响模块全量测试”。未启动用户数据库以避免写入其数据。

另：首次端点测试断言 `/actuator/env` 必须 404，实际被应用统一异常处理映射为 500；仅把测试断言改为“非 200 且不返回配置内容”，未改业务异常映射。

## 6. 证据

- `reports/v4-monitoring/01/prometheus-audit.txt`（26 924 字节）：真实 `/actuator/prometheus` 输出，含
  `audit_reconciliation_task_duration_seconds{outcome=...}`、`audit_reconciliation_outbox_oldest_age_seconds`、
  `audit_reconciliation_dispatch_claimed`、`audit_reconciliation_chunk_outcome_total`、`audit_reconciliation_consume_total` 等。
- `reports/v4-monitoring/01/prometheus-dispute.txt`（16 873 字节）：含 `jvm_memory_used_bytes`、`http_server_requests_seconds`。
- 测试日志：`work/v4-monitoring/modules-test.log`、`work/v4-monitoring/package.log`（均被 Git ignore）。
- 证据目录 `reports/` 整体被 Git ignore；报告引用路径为本地路径。

## 7. 遗留风险

1. 默认 `db` 调度模式下 Rabbit 相关指标（queue depth/age、message delay、consume）为 0；代码路径已实现，需 Stage 02 以 `rabbit` 模式真实验证。
2. `task.duration` 的结束时间依赖 `audit_run.finished_at`；`INTERRUPTED` 状态不会产生终态样本（设计如此，进程中断由恢复链继续）。
3. Gauge 为单实例数据库快照；多实例时 Prometheus 侧需明确聚合（`max`/`sum`），Stage 02/03 落实。
4. `/actuator/prometheus` 在微服务内无应用层鉴权，仅靠 `v3` 网络隔离且未映射宿主机；若未来跨网络抓取需增加内部鉴权。
5. `legacy-host` 的旧指标（含被覆盖的 `queue.age.seconds` 语义）未改动；默认拓扑下其复算路径停用，回退时口径与 audit 不同，需在 Stage 02 文档标注。

## 8. 是否满足进入下一阶段条件

**满足**：指标端点可访问（真实 HTTP 证据）、指标口径经审查并文档化、受影响模块全量回归通过、跨模块编译通过、未改变业务不变量。Stage 02（Prometheus）可在此基线上继续。
