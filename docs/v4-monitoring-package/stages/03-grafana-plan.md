# Stage 03 — Grafana Plan

1. 在 Compose 中增加 Grafana 服务和持久化 volume。
2. 使用环境变量注入管理员密码，不提交真实密码。
3. 通过 provisioning 自动配置 Prometheus datasource。
4. 通过 provisioning 自动导入 Dashboard JSON。
5. 创建任务概览、任务耗时、RabbitMQ、Outbox 四个区域。
6. 使用 PromQL 查询真实指标，验证每个 panel 的数据来源。
7. 设置合理的时间范围、刷新间隔和单位。
8. 增加变量时只使用有限基数维度（例如 service）。
9. 在本地制造正常任务流量，验证 Dashboard 非空。
10. 导出/保存截图作为验收证据。
