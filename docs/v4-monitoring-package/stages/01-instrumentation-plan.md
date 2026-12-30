# Stage 01 — Instrumentation Plan

1. 根据 Stage 00 审计确定各模块依赖管理方式和兼容版本。
2. 为需要监控的 Spring Boot 服务添加 Actuator 与 Prometheus Registry。
3. 配置只暴露 health、prometheus 等必要端点。
4. 根据真实任务生命周期埋点，不要仅在 Controller 入口/出口计时。
5. 对任务总耗时、执行耗时、执行尝试耗时分别定义口径。
6. 对任务状态数量使用 Gauge；累计成功/失败事件使用 Counter；耗时使用 Timer。
7. 在 Outbox 发布器中埋点成功、失败、重试事件。
8. 通过低频调度刷新 Outbox Pending 数量和最老消息年龄 Gauge；确认 SQL 有合适索引。
9. 为 RabbitMQ 应用侧事件埋点；Broker 队列深度留给 RabbitMQ Prometheus 插件/exporter。
10. 对 500 票批次提交记录批次耗时、票数和提交结果，不增加事务内远程调用。
11. 编写指标单元/集成测试，验证指标被正确注册和更新。
12. 本地启动服务并访问 Prometheus endpoint，保存实际输出证据。
