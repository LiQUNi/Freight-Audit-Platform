# Stage 02 — Prometheus Plan

1. 根据实际 Compose 网络和服务名编写 prometheus.yml。
2. 配置 Audit、Dispute 等实际需要监控的服务抓取目标。
3. 确认 RabbitMQ Prometheus 插件可用；按实际版本启用并配置抓取。
4. 配置 scrape_interval（建议先 15s，按指标刷新频率调整）。
5. 配置 Prometheus 数据目录 Volume。
6. 设置合理 retention time/size，避免本地磁盘无限增长。
7. 将 Prometheus 放入内部 Compose network。
8. 如需宿主机浏览器访问，端口只绑定 `127.0.0.1`。
9. 启动后检查 `/targets` 和查询页面。
10. 验证业务指标和 RabbitMQ 指标均可查询。
