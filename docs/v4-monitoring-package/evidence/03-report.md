# Stage 03 验收报告 — Grafana 数据源与 Dashboard

## 环境信息

- Git：分支 `trae/v4-monitoring`，base HEAD `0db0e80`（Stage 02 文档提交；本阶段改动在本报告生成时尚未提交）
- Grafana `grafana/grafana:12.2.0`（容器内 3000，宿主仅 `127.0.0.1:13000`）；Prometheus `prom/prometheus:v3.8.1`（`127.0.0.1:19090`）
- 隔离栈：Compose project `freight-audit-v3`（标签 `audit.scope: v3-isolated`）；监控栈 `freight-audit-monitoring`（标签 `audit.scope: v4-monitoring-isolated`）
- 业务流量：仓库既有 `scripts/v3/V3Harness.psm1` 的普通账号 HTTP 助手（临时脚本 `work/v4-monitoring/seed-traffic.ps1`，不提交）
- 未触碰用户 8086/8087 实例与其数据库；模型 key 为空；证据不含口令

## 阶段

- [x] 00 Audit
- [x] 01 Instrumentation
- [x] 02 Prometheus
- [x] 03 Grafana（本文件）
- [ ] 04 Fault Validation
- [ ] 05 README Update

## 1. 交付物

| 文件 | 说明 |
|---|---|
| `compose.monitoring.yml` | 新增 `grafana` 服务：命名卷 `monitoring-grafana-data`、`127.0.0.1:13000`、依赖 Prometheus healthy、管理口令由 `GRAFANA_ADMIN_PASSWORD` 注入（本地默认 `admin`） |
| `deploy/monitoring/grafana/provisioning/datasources/prometheus.yml` | 数据源 UID **`freight-audit-prometheus`**，`url=http://prometheus:9090`，`isDefault: true` |
| `deploy/monitoring/grafana/provisioning/dashboards/dashboards.yml` | 文件型 provider，目录 `/var/lib/grafana/dashboards`，`allowUiUpdates: false` |
| `deploy/monitoring/grafana/dashboards/freight-audit-async-tasks.json` | Dashboard「Freight Audit Platform — Async Task Monitoring」，uid `freight-audit-async-tasks`，27 个面板（4 个 Row + 23 个数据面板） |
| `services/audit-service/src/main/resources/application.properties` | 仅新增 6 行 `management.metrics.distribution.*`：4 个 Timer 开启 `percentiles-histogram`，task/run 的 `maximum-expected-value=30m` |

## 2. 自动装载验证

```text
GET /api/datasources  -> Prometheus uid=freight-audit-prometheus type=prometheus url=http://prometheus:9090 isDefault=True
GET /api/dashboards/uid/freight-audit-async-tasks
  -> title=Freight Audit Platform — Async Task Monitoring, panels=27, folder=Freight Audit
GET /api/health -> {"database":"ok","version":"12.2.0"}
```

容器重建只需 `docker compose -f compose.monitoring.yml up -d`，数据源与 Dashboard 由 provisioning 自动装载，无需手工操作（`monitoring-grafana-data` 卷仅保存 Grafana 自身状态）。

## 3. 正常业务流量

| 项 | 值 |
|---|---|
| 入口 | `http://127.0.0.1:18099`（gateway → legacy-host，普通账号会话） |
| 链路 | 注册 3 个普通账号 → 建企业/邀请 LOGISTICS+REVIEWER → 合同草稿 + 费率附件分列映射 + 送审/复核/发布 → 关系预览/导入 → 复算 |
| 结果 | `run=3fe7eda7-88bb-4502-9506-ac9acb56892a`，状态 **COMPLETED**（`traffic.json`） |
| 复算产物 | 任务终态 1、执行尝试 1、块提交票数 3、dispatch claimed/done 各 1 |

证据：[traffic.json](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/03/traffic.json)。

## 4. 面板逐项验证（Grafana 数据源代理执行真实 PromQL）

方式：读取 Dashboard JSON 中每个 target 的 `expr`（仅把 `$__range` 替换为 `1h`），通过 `POST /api/ds/query` 由 Grafana → Prometheus 执行，记录序列数与取值。
证据：[panel-queries.json](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/03/panel-queries.json)（原始响应）、`panel-queries.json.summary.txt`。

| Row | 面板 | PromQL 口径 | 实测 |
|---|---|---|---|
| A | Completed tasks rate | `sum(rate(audit_reconciliation_task_duration_seconds_count{outcome="completed"}[5m]))` | 0.0034 req/s（1 次完成） |
| A | Failed tasks rate | 同上 `outcome="failed"` | 0 |
| A | Running tasks | `sum(audit_reconciliation_active)` | 0 |
| A | Pending dispatch | `sum(audit_reconciliation_dispatch_ready)` | 0 |
| A | Success ratio | `increase(completed[$__range]) / (completed+failed+cancelled)`，窗口＝Dashboard 范围 | 1（100%） |
| B | End-to-end P50/P95/P99 | `histogram_quantile(0.5/0.95/0.99, sum by (le) (rate(audit_reconciliation_task_duration_seconds_bucket[5m])))` | 1.611 / 1.772 / 1.786 s |
| B | Execution attempt P50/P95/P99 | `..._run_duration_seconds_bucket` | 0.257 / 0.267 / 0.268 s |
| B | Batch (chunk) P50/P95/P99 | `..._chunk_duration_seconds_bucket` | 0.123 / 0.133 / 0.134 s |
| B | Items throughput + chunk outcomes | `sum(rate(audit_reconciliation_chunk_items_sum[5m]))`、`sum by (outcome) (rate(...chunk_outcome_total[5m]))` | 0.0102 票/s；committed 0.0034/s，failed/cancelled 0 |
| C | Ready / Unacked | `sum(rabbitmq_queue_messages_ready|unacked)` | 0 / 0 |
| C | Consumers | `sum(rabbitmq_queue_consumers)` | 2 |
| C | App 队列深度/年龄 | `sum(audit_reconciliation_queue_depth|queue_age_seconds)` | 0 / **-1**（队列为空时年龄未观测，见 §6） |
| C | 发布/消费速率 | `publish_total{outcome="confirmed"}`、`consume_total{outcome="success"}`、`rabbitmq_global_messages_acknowledged_total` | 0.0034 / 0.0034 / 0.0033 req/s |
| C | 发布→消费开始延迟 P50/P95 | `..._message_delay_seconds_bucket` | 1.029 / 1.069 s |
| D | Outbox pending / oldest age / dead | `sum(audit_reconciliation_outbox_pending|outbox_oldest_age_seconds|outbox_dead)` | 0 / 0 / 0 |
| D | Dispatch dead | `sum(audit_reconciliation_dispatch_dead)` | 0 |
| D | Outbox retry rate | `sum by (reason_class) (rate(...outbox_retry_total[5m]))` | broker_unavailable 0、confirm_failed 0 |
| D | Publish result rate | `sum by (outcome) (rate(...publish_total[5m]))` | confirmed 0.0034、failed 0、unconfirmed 0 |
| D | Confirm result rate | `sum by (outcome) (rate(...confirm_total[5m]))` + `return_total` | ack 0.0034、nack 0、timeout 0、return 0 |

合计 **35 个 target 全部返回序列**（含真实任务/直方图/发布/消费数据），无一个面板是静态数字。

## 5. 截图证据

- [grafana-01-task-overview.png](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/03/grafana-01-task-overview.png)：Row 1（完成率、失败率、运行中、待执行、成功率）+ Row 2 上半（E2E/尝试耗时折线）。
- [grafana-02-task-performance.png](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/03/grafana-02-task-performance.png)：Row 2 下半（块耗时、票数吞吐）+ Row 3 顶部（Ready/Unacked/Consumers/深度/年龄）。
- [grafana-03-outbox.png](file:///D:/project/Freight%20Audit%20Platform/reports/v4-monitoring/03/grafana-03-outbox.png)：Row 3 发布/消费速率与延迟 + Row 4 全部 Outbox 面板。

截图为匿名 Viewer（`127.0.0.1` 本地只读）访问，不含口令、客户名称或任务 ID；图中数值与 §4 的 API 查询一致。

## 6. 空数据与哨兵值行为

- 无样本时面板显示 **No data**（未配置 `noValue=0`），不使用静态 0 冒充数据；本次所有面板均有真实样本。
- `audit_reconciliation_queue_age_seconds = -1` 是 Stage 01 定义的“未观测”哨兵（Rabbit 队列为空时无年龄），面板按原值显示并在 description 说明；这是 Broker 观测值，不是 outbox 年龄。
- `Success ratio` 在窗口内无终态任务时分子分母同为 0，`0/0` 结果为 NaN → 面板显示 No data / NaN，不显示 100%。

## 7. 直方图启用（P50/P95/P99 的前提）

Stage 01 的 Timer 默认只导出 summary（`_count/_sum/_max`），无 `_bucket` 时不得计算分位数。本阶段在 `application.properties` 增加：

```properties
management.metrics.distribution.percentiles-histogram.audit.reconciliation.task.duration=true
management.metrics.distribution.percentiles-histogram.audit.reconciliation.run.duration=true
management.metrics.distribution.percentiles-histogram.audit.reconciliation.chunk.duration=true
management.metrics.distribution.percentiles-histogram.audit.reconciliation.message.delay=true
management.metrics.distribution.maximum-expected-value.audit.reconciliation.task.duration=30m
management.metrics.distribution.maximum-expected-value.audit.reconciliation.run.duration=30m
```

实测 `/actuator/prometheus` 出现 `audit_reconciliation_task_duration_seconds_bucket`，桶上界从 1 ms 递增到 **1800 s**（+Inf 收尾），因此分钟级任务不会被截断到 30 s。未修改任何指标名称、标签或业务代码。

## 8. 测试与回归

- `.\mvnw.cmd -B -pl services/audit-service test` → **96 tests / 0 Failures / 0 Errors / 2 Skipped**，BUILD SUCCESS（跳过项为既有性能基准）。
- 同一命令在受限沙箱 shell 内运行时，全部 Spring 上下文测试因 Testcontainers 无法访问 Docker 管道而报错（`Previous attempts to find a Docker environment failed`）；非沙箱重跑通过。属环境限制，不是代码缺陷。
- Dashboard JSON 通过 `ConvertFrom-Json` 语法校验；Grafana 装载与 35 个面板查询均以真实响应验证。

## 9. 执行的命令

```powershell
docker compose -f compose.monitoring.yml up -d
curl http://127.0.0.1:13000/api/datasources -u admin:admin
curl http://127.0.0.1:13000/api/dashboards/uid/freight-audit-async-tasks -u admin:admin
pwsh -NoProfile -File work/v4-monitoring/seed-traffic.ps1
pwsh -NoProfile -File work/v4-monitoring/check-panels.ps1
node work/v4-monitoring/shot3.mjs
```

## 10. 失败与修正（如实记录）

1. **Playwright 全链脚本失败**：`scripts/v3/e2e-delivery.mjs` 在合同步骤等待 `#rateUpload` 25 s 超时（`ok=false`，step 6/…）。该脚本是 V3 交付的全链演示，本次未调试其 UI 定位；改用手写 `seed-traffic.ps1`（复用 V3Harness 的普通账号 HTTP 助手）完成同样的“合同→关系导入→复算”真实链路并成功。失败产物保留在 `reports/v4-monitoring/03/browser/evidence.json`。
2. **镜像重建网络失败**：`docker compose build audit` 解析 `FROM eclipse-temurin:21-jre` 时 Docker Hub 走 IPv6 不可达（`dial tcp [2a03:...]:443`）。处理：从 `docker.m.daocloud.io/library/eclipse-temurin:21-jre` 拉取并本地打标签，再用旧构建器 `DOCKER_BUILDKIT=0 docker build` 重建；未改 Dockerfile/Compose。
3. **面板校验脚本两次自身缺陷**：先误读 `schema.fields[].values`（实际数据在 `data.values`），再因 PowerShell 单元素数组 `@(0)` 为假而漏计零值面板；修正后 35 个 target 全部返回序列。
4. **Grafana 全页截图空白**：headless + `fullPage` 对 Grafana 12 虚拟化列表截出空白；改为有头模式、滚轮分段视口截图，得到 §5 的有效证据。

## 11. 风险与遗留

1. **匿名 Viewer**：为本地截图/演示启用，仅绑定 `127.0.0.1:13000`；对外暴露前必须关闭（`GF_AUTH_ANONYMOUS_ENABLED=false`）并改用强口令。
2. **Broker 指标仍为聚合值**：`return_per_object_metrics=false` 默认，Row 3 只显示总量，无 `queue` 维度。
3. **queue age 哨兵 -1**：面板显示原值；若后续希望改为 No data，需要在应用侧改为不写哨兵（需改 Stage 01 语义，未在本阶段擅改）。
4. **gateway / legacy-host 无指标**（同 Stage 02 §2）：Dashboard 只覆盖 audit/rabbitmq 域；dispute/document/identity 仅有 JVM/HTTP 基础指标，未做面板。
5. Dashboard 未配置告警规则（任务包范围外）。
6. 面板数据来自隔离栈单实例；多实例部署下 Gauge 的 `sum` 语义需按部署方式复核（已在面板 description 标注）。

## 12. 是否满足阶段退出

**满足**：数据源与 Dashboard 由 provisioning 自动装载（重建无需手工）、四个 Row 全部使用真实 PromQL、35 个 target 均有真实数据、P50/P95/P99 有直方图桶支撑、截图与 API 证据一致、未改业务语义。Stage 04（故障注入）可在该基线上继续；按用户指令本阶段完成后停止。
