# Stage 02 — Prometheus Intent

## 意图

部署本地 Prometheus 服务，周期性抓取应用和 RabbitMQ Broker 指标，并将时序数据持久化到 Docker volume。

## 成功标准

- Prometheus 可访问。
- 预期抓取目标均为 UP。
- 重启容器后保留配置要求范围内的历史数据。
- 抓取失败能够被识别。
