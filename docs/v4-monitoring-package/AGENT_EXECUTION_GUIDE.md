# Agent 执行总指令

你正在修改 Freight Audit Platform V3。请严格遵循以下顺序。

## 0. 总原则

- 先读源码，后改代码。禁止仅凭 README 推断实现。
- 不得假设服务名、端口、Spring Boot 版本、RabbitMQ 版本、表名、字段名或状态值；必须从仓库核实。
- 不得擅自升级 Spring Boot、Spring Cloud、Spring AI、Java 或数据库版本。
- 先输出审计结论和文件改动计划，等待任务流程允许后再实施。
- 每阶段完成后运行对应测试，并报告真实结果。
- 不得把预期结果写成实测结果。
- 如果仓库现状与本任务包假设不同，以源码和实际配置为准，并记录差异及调整理由。

## 1. 必须保护的业务不变量

- PostgreSQL RLS 多租户隔离。
- Outbox 与业务任务的本地事务原子写入关系。
- RabbitMQ 发布确认、重试及消费幂等现有语义。
- 每 500 票结果与检查点原子提交。
- Lease 租约和 Fencing Token。
- 任务异常退出恢复。
- 取消与发布竞争控制。
- 争议服务行锁、幂等凭证和资金核销约束。

监控埋点不得改变这些机制的事务边界、锁顺序、状态机或异常处理语义。

## 2. 指标设计要求

- 任务总耗时、首次开始至最终完成耗时、单次执行尝试耗时必须分开定义。
- RabbitMQ Broker Ready/Unacked/Consumers 等优先使用 RabbitMQ 原生 Prometheus 插件或 exporter。
- 消息从发布到消费者开始处理的延迟，与 Broker 内部排队时间不是同一个概念，命名和文档必须准确。
- Outbox pending 数量与最老待发送消息年龄必须从真实 PostgreSQL 状态采集。
- 定时刷新 Gauge，避免 Prometheus 每次 scrape 都触发重型 SQL。
- 不要把 taskId、trackingNo、billNo、tenantId、异常文本等高基数或敏感值作为 Prometheus 标签。
- Counter 只增不减；当前状态数量用 Gauge；耗时分布用 Timer/Histogram。
- 计数器必须考虑服务重启后的 Prometheus counter reset 语义。

## 3. 安全要求

- Actuator 仅暴露必要的 health 和 prometheus 端点。
- 不暴露 env、configprops、beans、heapdump、logfile 等敏感端点。
- 不得通过关闭 Spring Security 来让 Prometheus 抓取成功。
- 监控端点只在本地/Compose 内部网络可访问；若需宿主机访问，限制绑定地址。
- Grafana 使用非默认强密码或通过环境变量注入，不在仓库提交真实密钥。
- 不把 PostgreSQL 或 RabbitMQ 管理端口额外暴露到公网。

## 4. 阶段交付格式

每个阶段结束必须输出：

1. 本阶段完成内容。
2. 修改/新增文件清单。
3. 指标或配置清单。
4. 执行的命令。
5. 测试结果（通过/失败/未执行）。
6. 证据（端点输出、Prometheus Targets、Grafana 截图或日志）。
7. 遗留风险。
8. 是否满足进入下一阶段条件。

## 5. 完成定义

只有阶段 00–04 的验收项全部完成，才允许更新项目根 README Monitoring 章节。README 更新必须反映实际实现，不得复制尚未完成的计划项。
