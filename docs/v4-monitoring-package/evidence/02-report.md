# Stage 02 验收报告 — Prometheus 抓取与存储

## 环境信息

- Git：分支 `trae/v4-monitoring`，base HEAD `4945ef0`（本阶段改动在本报告生成时尚未提交）
- OS：Windows（PowerShell 7）；Docker Engine 29.8.2（Docker Desktop）
- 隔离栈：`docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d --build`（Compose project `freight-audit-v3`，标签 `audit.scope: v3-isolated`）；未触碰用户 8086/8087 实例与其数据库
- 监控栈：`docker compose -f compose.monitoring.yml up -d`（project `freight-audit-monitoring`，标签 `audit.scope: v4-monitoring-isolated`）
- 镜像：`prom/prometheus:v3.8.1`（digest `sha256:2b6f734e…`）、`rabbitmq:4.4.2-alpine`（自带 `rabbitmq_prometheus-4.4.2`，`/etc/rabbitmq/enabled_plugins` 默认已启用）
- 模型调用关闭；未读取或写入任何长期明文口令；证据不含凭据

## 阶段

- [x] 00 Audit
- [x] 01 Instrumentation
- [x] 02 Prometheus（本文件）
- [ ] 03 Grafana
- [ ] 04 Fault Validation
- [ ] 05 README Update

## 1. 交付物

| 文件 | 说明 |
|---|---|
| `compose.monitoring.yml`（新增） | Prometheus 服务；加入 V3 内部网络（`external: freight-audit-v3_v3`）；命名卷 `monitoring-prometheus-data`；Web UI 仅绑定 `127.0.0.1:19090` |
| `deploy/monitoring/prometheus.yml`（新增） | 5 个抓取 job：audit/document/identity/dispute 的 `/actuator/prometheus` + rabbitmq 的 `/metrics`；`scrape_interval: 15s` |
| `deploy/monitoring/rabbit-mode.override.yml`（新增） | 仅验证用的 Compose override：把隔离栈 audit 切到 `rabbit` 模式以产生真实队列与 Rabbit 应用侧指标；默认拓扑不变 |
| `deploy/prometheus.yml`（未改动） | 旧 `compose.yml`（R4 单体）专用配置，保持原样 |

保留策略：`--storage.tsdb.retention.time=7d`、`--storage.tsdb.retention.size=2GB`（可用 `MONITORING_RETENTION_TIME/SIZE` 覆盖），数据目录 `/prometheus` 挂命名卷。

## 2. 抓取目标

| job | target（Compose DNS:容器端口） | 结果 |
|---|---|---|
| `audit-service` | `audit:8095/actuator/prometheus` | **UP** |
| `dispute-service` | `dispute:8096/actuator/prometheus` | **UP** |
| `document-service` | `document:8097/actuator/prometheus` | **UP** |
| `identity-service` | `identity:8098/actuator/prometheus` | **UP** |
| `rabbitmq` | `rabbitmq:15692/metrics` | **UP** |

证据：`targets-active.json`（`/api/v1/targets?state=active` 原始 JSON，5 条 `health=up`、`lastError` 空）、`query-up.txt`（`up` 全为 1）。

### 未纳入的目标（如实记录）

| 目标 | 原因 | 后续选项 |
|---|---|---|
| `gateway:8099` | `application.properties` 仅暴露 `info`，且 `management.endpoint.health.enabled=false`，无 `/actuator/prometheus` | 若需要网关指标，需在网关新增 `micrometer-registry-prometheus` 与暴露项（属新决策，未在本阶段改） |
| `legacy-host:8086` | `SecurityConfiguration` 将 `/actuator/**` 限制为 `hasRole("ADMIN")`（表单/Basic 登录委托 identity）；隔离栈无机器可用的 ADMIN 账号，且不得把长期明文口令写入 `prometheus.yml` | 方案 A：为宿主指标单独开管理端口并只绑内网；方案 B：用受控 secret 挂 `password_file` 并建立专用只读指标账号。两者都需用户决策 |

> 说明：`legacy-host` 在 V3 拓扑下复算调度已关闭（`SCHEDULE_ENABLED=false`、db 模式、publisher/consumer 关闭），其旧指标口径与 audit 不同；不抓取不会造成业务指标缺口。

## 3. 指标查询证据

| 证据 | 查询 | 结果 |
|---|---|---|
| [query-task.json](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/02/query-task.json) | `audit_reconciliation_dispatch_ready` | 0（数据库 `state='READY'` 快照，job=`audit-service`） |
| [query-outbox.json](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/02/query-outbox.json) | `audit_reconciliation_outbox_pending` | 0（outbox 待发送记录） |
| [query-rabbitmq.json](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/02/query-rabbitmq.json) | `rabbitmq_queue_messages_ready` | 0（Broker 队列 ready 消息，job=`rabbitmq`） |
| `audit_reconciliation_queue_depth` | 0 | Rabbit 模式下的应用侧队列深度 Gauge（Stage 01 指标，抓取链路连通） |

数值为 0 是事实（隔离栈无在途任务），不代表未采集：三类指标均带 `job`/`instance`/`service` 标签返回，说明抓取、存储、查询链路完整。

### RabbitMQ 队列级指标的边界

`rabbitmq:4.4.2` 的 prometheus 插件默认 `prometheus.return_per_object_metrics = false`，因此只导出聚合值（`rabbitmq_queue_messages_ready` 无 `queue` 标签）。本阶段未改 Broker 配置；如需按队列拆分，需在隔离栈加 `rabbitmq.conf` 开启该开关（一行配置，属后续可选增强，已在风险中登记）。

### Rabbit 模式验证（override）

默认 `db` 拓扑不声明队列，因此按 [metrics-catalog](../metrics-catalog.md) 的遗留项，用 override 在隔离栈启动 `rabbit` 模式验证：

```powershell
docker compose -f compose.v3.yml -f deploy/monitoring/rabbit-mode.override.yml --env-file work/v3/compose.env up -d audit
```

实际结果（`rabbitmqctl list_queues`）：

```text
name                              messages  consumers
freight.reconciliation.run.v1     0         2
freight.reconciliation.dlq.v1     0         0
```

`audit_reconciliation_queue_depth` 由 `0`（db 模式缺省）变为**有真实样本的 0**（每 30 s 从 `RabbitAdmin.getQueueInfo` 采集），证明 Stage 01 的 Rabbit 应用侧采集路径可用。

## 4. 抓取失败识别

在隔离栈内停止 `document` 容器 25 s，Prometheus 侧：

- `up-during-document-down.txt`：`document:8097 up=0`，其余 4 个目标仍为 1；
- `targets-document-down.json`：该 target `health=down` 并带 `lastError`；
- 恢复容器后 `up-after-document-restore.txt`：`document:8097 up=1`。

即“抓取失败可被识别且可自动恢复”，不需要人工介入。

## 5. 重启后历史数据保留

1. 取重启前 10 分钟窗口 `query_range(up, step=60s)` → `retention-before-restart.json`（5 条序列 × 4 点）。
2. `docker restart freight-audit-monitoring-prometheus-1`，等待 healthy。
3. 用**同一时间窗口**再查 → `retention-after-restart.json`：同样 5 × 4 点，最早样本 epoch `1798603842`（2026-12-30 12:10:42 +08:00）仍可读。
4. `prometheus-flags.json`：`storage.tsdb.path=/prometheus`、`storage.tsdb.retention.time=1w`、`storage.tsdb.retention.size=2GiB`。
5. `prometheus-mounts.json`：命名卷 `freight-audit-monitoring_monitoring-prometheus-data` → `/prometheus`（`RW`）；配置文件只读挂载。

结论：容器重建/重启后时序数据仍在，保留策略生效。

## 6. 执行的命令

```powershell
docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d --build
docker compose -f compose.monitoring.yml up -d
docker compose -f compose.v3.yml -f deploy/monitoring/rabbit-mode.override.yml --env-file work/v3/compose.env up -d audit
docker exec freight-audit-v3-rabbitmq-1 rabbitmqctl list_queues name messages consumers
curl http://127.0.0.1:19090/api/v1/targets?state=active
curl "http://127.0.0.1:19090/api/v1/query?query=up"
docker stop freight-audit-v3-document-1 ; docker start freight-audit-v3-document-1
docker restart freight-audit-monitoring-prometheus-1
```

## 7. 风险与遗留

1. **网关无 prometheus 端点**、**legacy-host 需 ADMIN 鉴权**：未纳入抓取（见 §2），需用户决定是否新增管理端口/指标账号。
2. **Broker 指标仅聚合值**：未开启 `return_per_object_metrics`，Dashboard 只能显示总量，不能按队列拆分。
3. 监控栈宿主端口 `127.0.0.1:19090`（Prometheus）；若与本地其他进程冲突，用 `MONITORING_PROMETHEUS_PORT` 覆盖。
4. `rabbit-mode.override.yml` 只用于验证；日常拓扑仍为 `db` 模式，两者指标差异已在 [metrics-catalog](../metrics-catalog.md) 标注。
5. Prometheus 未配置告警规则/Alertmanager（不在本任务包范围，Stage 04 只做故障验证）。
6. 隔离栈与监控栈均未删除；后续如需清理，使用 `docker compose ... down`（不自动 `-v`，避免丢卷）。

## 8. 是否满足进入 Stage 03

**满足**：5 个目标全部 UP、任务/Outbox/Broker 三类指标可查询、抓取失败可识别并可恢复、容器重启后历史保留、保留策略与命名卷已配置。Stage 03（Grafana）可在该基线上继续。
