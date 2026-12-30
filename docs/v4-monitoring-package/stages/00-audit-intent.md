# Stage 00 — Audit Intent

## 意图

在任何代码修改前，建立 V3 项目的真实技术基线，避免 Agent 根据历史描述或 README 猜测实现。

## 必须回答的问题

- 实际有哪些 Spring Boot 服务？哪些服务承载复算任务、Outbox 发布和 RabbitMQ 消费？
- 各服务实际 Spring Boot、Micrometer、Java 版本是多少？
- Docker Compose 使用哪个文件、profile、env 文件和网络？
- 各服务容器端口、宿主机映射端口是什么？
- RabbitMQ 是否已启用 Prometheus 插件？版本和管理方式是什么？
- Outbox 表的真实表名、状态字段、索引、发布时间字段是什么？
- 任务表的真实状态机、时间字段和检查点字段是什么？
- 是否已有 Actuator、Micrometer、Prometheus、Grafana 或自定义指标？
- 当前测试如何启动，哪些测试依赖容器或外部模型？

## 成功标准

形成有源码/配置依据的审计报告，列出所有需要新增或修改的文件，并明确不改动的业务模块。
