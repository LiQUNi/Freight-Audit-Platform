# Stage 03 — Grafana Specification

## Dashboard：Freight Audit Platform — Async Task Monitoring

### A. Task Overview

- Completed tasks rate/count
- Failed tasks rate/count
- Running tasks
- Pending tasks
- Success/failure ratio（必须明确时间窗口和分母）

### B. Task Performance

- End-to-end duration P50/P95/P99
- Execution-attempt duration P50/P95/P99
- Batch duration P50/P95/P99
- Processed items throughput

Histogram quantile 只有在应用端正确启用 histogram buckets 或 Prometheus histogram 采集后才可计算。若没有 histogram buckets，不得在 Dashboard 上伪造 P95/P99。

### C. RabbitMQ

- Ready messages
- Unacked messages
- Consumers
- Publish/consume rate（若实际有对应指标）
- Publish-to-consume-start delay（应用自定义指标）

### D. Outbox

- Pending records
- Oldest pending age
- Publish success/failure rate
- Retry rate

### E. Dashboard 质量要求

- 所有 Panel 有明确标题、单位、查询说明。
- 无数据时显示 No data，不显示伪造的 0 或静态数字。
- 对 Counter 使用 `rate()` / `increase()`，避免把累计值误当瞬时速率。
- 对多实例指标采用正确聚合方式。
- Dashboard JSON 由 provisioning 自动导入。
- datasource 使用稳定 UID，Dashboard 引用该 UID。
- 截图中不得出现密钥、内部敏感信息或真实客户数据。
