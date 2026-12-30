# Stage 02 — Prometheus Specification

## 配置要求

- Scrape target 使用 Compose DNS service name 和容器内部端口，不使用容器动态 IP。
- 不要把宿主机映射端口误用于 Compose 内部通信。
- 每个 job 使用稳定、可读的名称。
- 为业务服务配置独立 job 或有明确 `job` 标签。
- 配置持久化 volume。
- 设定数据保留策略。
- Prometheus Web UI 端口仅绑定 localhost（若无需宿主机访问可不映射）。
- 不在 prometheus.yml 中写入长期明文凭据；如认证不可避免，使用受控 secret/config 方案。

## 交付证据

1. Prometheus `/targets` 截图或输出。
2. `up` 查询结果。
3. 至少一个任务指标查询结果。
4. 至少一个 Outbox 指标查询结果。
5. RabbitMQ 队列指标查询结果。
6. 容器重启后历史数据仍在的验证记录。

## 注意

RabbitMQ 原生 Prometheus 插件的启用方式和指标名称依版本而异。必须先核对实际 RabbitMQ 版本和插件状态，不能盲目套用配置。
