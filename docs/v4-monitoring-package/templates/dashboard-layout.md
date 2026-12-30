# Dashboard Layout

## Dashboard 名称
Freight Audit Platform — Async Task Monitoring

## Row 1 — Task Overview
- Completed
- Failed
- Running
- Pending
- Success ratio

## Row 2 — Task Performance
- End-to-end P50/P95/P99
- Execution attempt P50/P95/P99
- Batch duration
- Processed items throughput

## Row 3 — RabbitMQ
- Ready
- Unacked
- Consumers
- Publish/consume rate
- Publish-to-consume-start delay

## Row 4 — Outbox
- Pending count
- Oldest pending age
- Publish success/failure
- Retry rate

每个 Panel 记录 PromQL、单位、数据来源、空数据行为和验证截图。
