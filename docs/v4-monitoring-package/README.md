# Freight Audit Platform V3：完整监控体系接入任务包

本文件包用于交给 Codex Agent / 开发 Agent，指导其在现有 V3 项目中接入：

- Micrometer：应用指标采集
- Prometheus：指标抓取与时序存储
- Grafana：监控可视化
- Docker Compose：本地开发与验收环境

## 重要边界

本包是**实施规格与交付任务包**，不是已经完成的代码改造。Agent 必须先审计实际源码、配置和数据库结构，再按阶段执行。不得把计划中的指标、图表或测试结果描述为已实现。

本次默认目标是本地 Docker Compose 环境，不要求公网部署或云服务器。

## 文件结构

```text
freight-audit-monitoring/
├── README.md
├── ROADMAP.md
├── AGENT_EXECUTION_GUIDE.md
├── README_MONITORING_UPDATE.md
├── stages/
│   ├── 00-audit-intent.md
│   ├── 00-audit-plan.md
│   ├── 00-audit-spec.md
│   ├── 01-instrumentation-intent.md
│   ├── 01-instrumentation-plan.md
│   ├── 01-instrumentation-spec.md
│   ├── 02-prometheus-intent.md
│   ├── 02-prometheus-plan.md
│   ├── 02-prometheus-spec.md
│   ├── 03-grafana-intent.md
│   ├── 03-grafana-plan.md
│   ├── 03-grafana-spec.md
│   ├── 04-fault-validation-intent.md
│   ├── 04-fault-validation-plan.md
│   └── 04-fault-validation-spec.md
└── templates/
    ├── metrics-catalog.md
    ├── dashboard-layout.md
    └── acceptance-report.md
```

## 推荐使用方式

1. 将整个目录放入项目 `docs/monitoring/`，或交给 Agent 作为任务上下文。
2. Agent 首先完成 Stage 00 审计，不得跳过。
3. 每阶段按 Intent → Plan → Spec 实施并验收。
4. 每阶段结束先汇报改动文件、测试结果和风险，再进入下一阶段。
5. 所有阶段通过后，按 `README_MONITORING_UPDATE.md` 更新项目根目录 README 的 Monitoring 章节。
6. 最后提交完整验收报告和真实截图。

## 核心验收原则

- 指标必须来自真实业务执行与真实数据库状态。
- Grafana 不允许使用静态演示数据冒充项目实测数据。
- 监控改造不得破坏 PostgreSQL RLS、Outbox、RabbitMQ 消费幂等、500 票原子提交、Lease、Fencing Token、任务恢复、取消竞争控制等业务不变量。
- 不能仅以“容器启动成功”作为完成标准。
