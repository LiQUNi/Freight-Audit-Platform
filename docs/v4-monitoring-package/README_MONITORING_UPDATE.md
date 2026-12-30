# README Monitoring 章节更新要求（最终阶段执行）

**只有 Stage 00–04 全部验收通过后，才执行本文件。**

Agent 必须读取项目根目录当前 README 的实际内容，在合适位置新增或更新 `## Monitoring` 章节。不要覆盖 README 其他内容，不要重复创建多个 Monitoring 章节。

## README 应包含

### 1. 监控架构

简述：

- Micrometer/Actuator 负责应用指标采集与暴露。
- Prometheus 负责抓取与存储。
- Grafana 负责可视化。
- RabbitMQ Broker 指标使用实际启用的插件/exporter。
- Docker Compose 负责本地运行。

### 2. 本地启动

使用项目实际 Compose 文件、profile、env 文件和启动命令。不得照搬示例路径或虚构命令。

说明监控组件的访问地址和端口，以实际配置为准。

### 3. Dashboard

说明 Dashboard 名称、主要面板和数据来源。

### 4. 指标说明

列出已实际实现的指标名称、类型、单位和口径。未实现指标不得列入“支持指标”。

### 5. 故障验证

只记录真实执行过的故障场景和结果。未执行的场景明确标注未验证，不得写成已通过。

### 6. 安全与数据保留

说明端点访问限制、凭据注入方式、Prometheus retention 和本地 volume。

## README 更新验收

- README 命令可以在当前仓库环境复现。
- 端口与 Compose 一致。
- Dashboard 名称与实际文件一致。
- 指标名与 `/actuator/prometheus` 实际输出一致。
- 故障测试描述有报告或截图支持。
- 不包含演示数据、虚构性能提升或未验证结论。
