# Stage 03 — Grafana Intent

## 意图

使用 Grafana 将 Prometheus 中真实采集的数据组织成面向运维定位的 Dashboard。

Dashboard 应回答：
- 复算是否变慢？
- 消费者是否跟不上生产速度？
- Outbox 是否持续积压？
- RabbitMQ 是否有大量 Ready/Unacked 消息？
- 故障恢复后系统是否回到正常状态？

## 成功标准

Grafana 自动配置 Prometheus datasource 并自动导入 Dashboard；容器重建后无需手动重复配置。
