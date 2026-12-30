# Metrics Catalog — V4 监控接入

以 `/actuator/prometheus` 实际暴露名称为准（下表为 Prometheus 名称；Micrometer 原始名去掉 `_total`/`_seconds` 后缀）。
证据：[prometheus-audit.txt](../../../reports/v4-monitoring/01/prometheus-audit.txt)、[prometheus-dispute.txt](../../../reports/v4-monitoring/01/prometheus-dispute.txt)（Stage 01 实测输出）。

## 复算任务

| 指标名称（最终暴露名） | 类型 | 单位 | 采集位置 | 标签 | 统计口径 | 验证方法 |
|---|---|---|---|---|---|---|
| `audit_reconciliation_task_duration_seconds` | Timer | 秒 | `ReconciliationDispatchWorker.recordTaskDuration`（audit） | `outcome=completed/failed/cancelled` | 任务端到端：`audit_run.created_at → finished_at`，每个终态任务一次 | 单测 + 端点存在性；值来自数据库时间列 |
| `audit_reconciliation_run_duration_seconds` | Timer | 秒 | 同上 `metrics.runDuration` | 无 | 单次执行尝试（dispatch 领取 → finish）；重试多次记录 | 单测 |
| `audit_reconciliation_dispatch_total` | Counter | 次 | `ReconciliationDispatchWorker` | `outcome=claimed/done/retry/dead` | 调度领取与终态事件；`done` 含 COMPLETED/CANCELLED，`dead` 为最终失败 | 单测 |
| `audit_reconciliation_active` | Gauge | 个 | `dispatchClaimed/Finished` | 无 | 本进程内正在执行的调度数（多实例需 sum by instance） | 单测 |
| `audit_reconciliation_dispatch_ready` | Gauge | 个 | `audit_reconciliation_metrics()` → `databaseSnapshot` | 无 | 数据库 `reconciliation_dispatch.state='READY'`（等待执行） | 端点实测（0） |
| `audit_reconciliation_dispatch_claimed` | Gauge | 个 | 同上 | 无 | `state='CLAIMED'`（在途执行占用） | 端点实测（0） |
| `audit_reconciliation_dispatch_dead` | Gauge | 个 | 同上 | 无 | `state='DEAD'`（调度最终失败） | 端点实测（0） |

## 批次处理

| 指标名称 | 类型 | 单位 | 采集位置 | 标签 | 口径 |
|---|---|---|---|---|---|
| `audit_reconciliation_chunk_duration_seconds` | Timer | 秒 | `ParcelRelationImportService` 分块事务 | 无 | 单个 500 票块事务（含 checkpoint 提交） |
| `audit_reconciliation_chunk_items` | DistributionSummary | 票 | 同上 | `outcome=committed` | 每个已提交块处理的票数（`offset` 增量） |
| `audit_reconciliation_chunk_outcome_total` | Counter | 次 | 同上 | `outcome=committed/failed/cancelled` | 块事务结果；`failed` 按失败尝试计一次 |

## Outbox（复算消息）

| 指标名称 | 类型 | 单位 | 采集位置 | 标签 | 口径 |
|---|---|---|---|---|---|
| `audit_reconciliation_outbox_pending` | Gauge | 条 | `audit_reconciliation_metrics()`，`ReconciliationMetricsPoller` 每 5 s | 无 | `status in ('PENDING','SENDING')` |
| `audit_reconciliation_outbox_oldest_age_seconds` | Gauge | 秒 | 同上 | 无 | `now - min(created_at)`（待发送最老记录）；**不是** Broker 排队时间 |
| `audit_reconciliation_outbox_dead` | Gauge | 条 | 同上 | 无 | `status='DEAD'` |
| `audit_reconciliation_publish_total` | Counter | 次 | `ReconciliationRabbitTransport.publish` | `outcome=confirmed/unconfirmed/failed` | 仅在 Publisher Confirm/Return 结果后计数，不在 `send()` 后立即记成功 |
| `audit_reconciliation_confirm_total` | Counter | 次 | 同上 `send` | `outcome=ack/nack/timeout` | Broker 确认结果 |
| `audit_reconciliation_return_total` | Counter | 次 | `send` | `outcome=returned` | mandatory return |
| `audit_reconciliation_outbox_retry_total` | Counter | 次 | `publish` | `reason_class=broker_unavailable/confirm_failed` | 未确认导致的 outbox 待重发；有限枚举 |
| `audit_reconciliation_dead_total` | Counter | 次 | `dispatchFinished(DEAD)` | `stage=outbox` | 调度 DEAD 事件（与 outbox DEAD 同源） |

## RabbitMQ 应用侧

| 指标名称 | 类型 | 单位 | 采集位置 | 标签 | 口径 |
|---|---|---|---|---|---|
| `audit_reconciliation_consume_total` | Counter | 次 | `ReconciliationRabbitTransport.receive` | `outcome=success/duplicate/rejected/unavailable/failure` | `success` 在 ACK 后；`duplicate` 表示事件已被其他投递处理（claim 为空）；`rejected` 为非法信封/未知事件；`unavailable` 为数据库不可用隔离 |
| `audit_reconciliation_message_delay_seconds` | Timer | 秒 | `receive` 起始 | 无 | 发布端 `MessageProperties.timestamp` → 消费者开始处理；消息无时间戳时不记录 |
| `audit_reconciliation_queue_depth` | Gauge | 条 | `RabbitAdmin.getQueueInfo`（reconcile 周期 30 s） | 无 | **Broker 队列深度观测值**（仅 rabbit 模式；默认 db 模式不采集） |
| `audit_reconciliation_queue_age_seconds` | Gauge | 秒 | `queueObserved` | 无 | Broker 队列观测年龄；不再被 outbox 年龄覆盖（Stage 01 拆分） |
| `audit_reconciliation_lease_lost_total` | Counter | 次 | `ParcelRelationImportService` | `stage=execution` | 租约/fencing 失效 |

## RabbitMQ Broker（Stage 02 接入）

| 指标名称 | 类型 | 单位 | 来源 | 标签 | 口径 |
|---|---|---|---|---|---|
| `rabbitmq_queue_messages_ready` | Gauge | 条 | `rabbitmq:15692/metrics`（`rabbitmq_prometheus` 插件） | 仅聚合（默认 `return_per_object_metrics=false`，无 `queue` 标签） | 队列中可立即投递的消息 |
| `rabbitmq_queue_messages_unacked` | Gauge | 条 | 同上 | 同上 | 已投递未确认消息 |
| `rabbitmq_queue_messages` | Gauge | 条 | 同上 | 同上 | ready + unacked |
| `rabbitmq_queue_consumers` | Gauge | 个 | 同上 | 同上 | 队列消费者数 |
| `rabbitmq_queues_declared_total` / `rabbitmq_connections_opened_total` | Counter | 次 | 同上 | 同上 | 队列/连接生命周期计数 |

抓取拓扑与限制见 [Stage 02 报告](evidence/02-report.md)：`gateway` 无 prometheus 端点、`legacy-host` 需 ADMIN 鉴权，二者未纳入；`queue_depth`/`queue_age_seconds` 为应用侧 Gauge（仅 `rabbit` 模式有样本，验证见报告 §3）。

## 既有指标（Stage 01 未改动，仅登记）

| 指标 | 类型 | 位置 | 说明 |
|---|---|---|---|
| `audit_model_*` / `audit_model_tokens_total` | Timer/Counter | `legacy-host`、`audit-service` `ModelGateway` | 模型调用耗时与 token；`scene` 为低基数标签 |
| `document_model_*` / `document_model_tokens_total` | Timer/Counter | `document-service` `OpenAiModelGateway` | 同上（document 域） |
| `audit_quota_calls_total` | Counter | `legacy-host` `DemoQuota` | 模型配额调用结果 |
| `audit_calculate_*` / `audit_statistics_*` / `audit_persist_*` | Observation → Timer | `AuditBatch`/`AuditStore` | 由 Spring Boot Observation 自动转换；高基数 `run.id` 仅作 high-cardinality key，不进入 Prometheus 标签 |

## 约束与多实例语义

- 标签禁止：`taskId/trackingNo/billNo/tenantId/space/用户 ID/异常文本`（单测断言 `tenant`/`space` 不出现）。
- `outcome`/`reason_class`/`stage` 均为有限枚举；未知原因归入既有枚举，不新增标签值。
- Gauge 为**单实例视角**：数据库快照由各实例自己的 Poller 刷新，Prometheus 侧需 `sum`/`max` 明确聚合；`active` 系列是进程本地值，必须按 instance 聚合。
- Counter 语义遵循 Prometheus 重启 reset（不手工补偿、不写负值）。
- histogram/summary：Stage 03 起 audit 的 `task.duration`/`run.duration`/`chunk.duration`/`message.delay` 已开启 `percentiles-histogram`（产生 `_bucket`，Prometheus 名称如 `audit_reconciliation_task_duration_seconds_bucket`）；task/run 桶上界到 1800 s，其余按默认上界（30 s）。分位数由 `histogram_quantile` 计算，不使用客户端分位数。
