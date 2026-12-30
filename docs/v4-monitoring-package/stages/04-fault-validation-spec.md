# Stage 04 — Fault Validation Specification

## 验收要求

### 业务正确性

- 500 票批次结果与 checkpoint 原子提交。
- 已提交批次不会因后续批次失败而丢失。
- 未提交批次可安全重试。
- 重复消息不会造成重复业务写入或重复计费。
- 已完成任务不会再次执行。
- 已取消任务不会被消费者启动执行。
- Lease/Fencing Token 仍能阻止旧执行者写入。

### 监控正确性

- RabbitMQ 不可用时 Outbox pending 和 oldest age 反映真实状态。
- 发布失败 Counter 在真实失败事件发生时增加。
- RabbitMQ 恢复后积压指标回落。
- 消费者能力不足时 Ready/等待指标变化符合预期。
- 任务执行/恢复的耗时统计符合定义。
- Grafana 无数据时不显示虚构数据。
- 监控组件重启后 Prometheus 历史数据保留在配置的 retention 范围内。

### 不允许

- 为了让图表“好看”而写入测试假数据到正式指标。
- 将异常测试的临时故障开关暴露到生产 profile。
- 为了测试而删除或绕过租约、fencing、幂等、RLS。
- 用单次成功截图代替重复故障测试。
