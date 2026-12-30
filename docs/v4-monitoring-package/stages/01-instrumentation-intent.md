# Stage 01 — Instrumentation Intent

## 意图

在业务服务中采集可解释、低开销、低基数的真实指标，使 Prometheus 可以通过 Actuator endpoint 抓取。

本阶段只负责应用侧指标采集，不负责 Prometheus/Grafana 部署。

## 指标域

1. 复算任务：任务执行时长、完成/失败数量、运行/待执行数量。
2. RabbitMQ 应用侧：发布成功/失败、消费成功/失败、重复投递、发布至消费开始延迟。
3. Outbox：待发送数量、最老消息年龄、发布成功/失败、重试次数。
4. 批次处理：每批处理耗时、批次提交成功/失败、处理票数。

## 成功标准

各目标服务的 `/actuator/prometheus` 暴露真实指标；指标含义、单位、类型和标签已文档化。
