# Monitoring Integration Roadmap

## 目标

为 Freight Audit Platform V3 建立可在本地 Docker Compose 环境运行的完整监控闭环：

业务服务埋点 → Micrometer → Actuator Prometheus Endpoint → Prometheus 抓取与存储 → Grafana Dashboard → 故障注入验证 → README 文档更新。

## 总体阶段

| 阶段 | 名称 | 主要产出 | 进入下一阶段的门槛 |
|---|---|---|---|
| 00 | 现状审计与基线确认 | 架构/版本/端口/表结构/现有指标审计报告 | 事实和改造边界明确 |
| 01 | Micrometer 指标采集 | Audit/Dispute 等目标服务暴露真实指标 | 指标端点可访问、指标口径通过审查 |
| 02 | Prometheus 存储 | 抓取配置、持久化卷、目标健康 | Prometheus Targets 全部预期 UP |
| 03 | Grafana 可视化 | 自动配置数据源和 Dashboard | 图表查询真实指标，无静态伪造数据 |
| 04 | 故障注入与验收 | 故障测试报告、截图、遗留问题 | 关键故障场景验证通过 |
| 05 | README 收尾 | 根 README Monitoring 章节 | 文档与实际实现一致 |

## 端到端验收目标

1. 本地 Docker Compose 可启动业务服务和监控组件。
2. Prometheus 能抓取实际需要监控的 Spring Boot 服务及 RabbitMQ Broker 指标。
3. Grafana 自动加载 Prometheus 数据源和 Dashboard。
4. 可观察复算任务耗时、任务状态数量、消息发布/消费、队列状态、Outbox 积压。
5. 停止/恢复 RabbitMQ 时，Outbox 指标能反映真实积压变化。
6. 消费者异常退出、任务恢复、重复投递等测试不破坏业务正确性。
7. README Monitoring 章节仅记录已验证的能力、访问地址、启动方式和指标定义。

## 非目标

- 本次不要求部署到公网、云服务器或 Kubernetes。
- 不要求引入 ELK、Loki、Tempo、Jaeger、SkyWalking 等完整观测平台。
- 不要求建设复杂告警通知渠道；本次可以先提供 Prometheus alert rules 并验证规则加载。
- 不改变现有业务服务拆分、数据库边界、消息可靠性设计。
- 不为展示图表而生成模拟业务指标。
