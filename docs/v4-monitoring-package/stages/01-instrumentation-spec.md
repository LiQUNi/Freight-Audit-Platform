# Stage 01 — Instrumentation Specification

## 指标目录（建议名，最终以项目命名规范为准）

| 指标名（Prometheus 展示名通常带 _total/_seconds） | 类型 | 标签允许值 | 口径 |
|---|---|---|---|
| `freight_recalculate_task_duration` | Timer | `outcome`、`service` | 任务端到端时长；明确起止时间 |
| `freight_recalculate_execution_duration` | Timer | `outcome` | 一次执行尝试的时长 |
| `freight_recalculate_tasks_completed` | Counter | `service` | 完成事件累计数 |
| `freight_recalculate_tasks_failed` | Counter | `reason_class`（有限枚举） | 失败事件累计数 |
| `freight_recalculate_tasks_running` | Gauge | `service` | 当前 RUNNING 任务数 |
| `freight_recalculate_tasks_pending` | Gauge | `service` | 当前等待执行任务数 |
| `freight_recalculate_batch_duration` | Timer | `outcome` | 单个批次处理耗时 |
| `freight_recalculate_batch_items` | DistributionSummary/Counter | `outcome` | 每批处理票数 |
| `freight_outbox_pending` | Gauge | `service` | 当前待发送记录数 |
| `freight_outbox_oldest_pending_age` | Gauge | `service` | 最老待发送记录年龄（秒） |
| `freight_outbox_publish` | Counter | `result` | 发布成功/失败事件 |
| `freight_outbox_retry` | Counter | `reason_class`（有限枚举） | 重试事件 |
| `freight_message_publish_to_consume_start` | Timer | `service` | 生产端确认/时间戳至消费者开始处理的延迟，不能误称 Broker 纯排队时间 |

说明：
- Micrometer 会对 Timer/Counter 名称进行 Prometheus 命名转换，最终暴露名需以实际 endpoint 为准。
- 任务状态 Gauge 可通过缓存/周期性数据库快照更新，不能每次 scrape 执行重 SQL。
- 对多实例部署，Gauge 的采集和聚合策略必须明确；不要把单实例缓存误当成全局值。
- 不得将 taskId、billNo、trackingNo、tenantId、用户 ID、异常消息作为标签。
- `reason_class` 必须是有限枚举，例如 `timeout`、`database`、`business`、`unknown`。

## Actuator 配置要求

- 仅暴露 `health,prometheus`（如有必要可按审计结果增加 info）。
- Health details 不向未授权访问者泄露连接信息或敏感配置。
- 通过现有 SecurityFilterChain 精确放行或使用独立内部访问策略；不得全局 permitAll。
- 不启用 env、configprops、beans、heapdump、logfile 等端点。
- 指标端点不得暴露到公网。

## 事务与异常边界

- 不能在核心业务事务内执行 HTTP 请求或调用 Prometheus。
- Micrometer 本地记录不应改变业务提交结果。
- 对任务恢复，避免重复累计“任务完成”Counter；Counter 记录事件还是最终状态必须定义清楚。
- 对发布成功的定义必须与 Publisher Confirm/Return 处理语义一致，不能在调用发送方法后立即误记成功。
- 对消费成功的定义必须与业务提交和 ACK 顺序一致。
