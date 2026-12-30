# Stage 04 验收报告 — 故障注入与验收

## 环境信息

- Git：分支 `trae/v4-monitoring`，base HEAD `f5ccd2d`（Stage 03 文档提交）；本阶段**未改业务源码/Compose/迁移/POM**，工作树只有本目录 Markdown 变化。
- Docker Engine 29.8.2；业务栈 Compose project `freight-audit-v3`（标签 `audit.scope: v3-isolated`），监控栈 `freight-audit-monitoring`（标签 `audit.scope: v4-monitoring-isolated`）。
- 镜像：`freight-audit-v3-{audit,dispute,document,identity,host,gateway}:local`（当前源码构建）；Java 21.0.13、Spring Boot 4.1.3；RabbitMQ 4.4.2（quorum 队列 `freight.reconciliation.run.v1`，`x-delivery-limit=10`）、PostgreSQL 16。
- 端口：gateway `127.0.0.1:18099`、Prometheus `127.0.0.1:19090`、Grafana `127.0.0.1:13000`。
- 未触碰用户 8086/8087 实例与其数据库；`DEEPSEEK_API_KEY`/`DOCUMENT_MODEL_KEY` 为空；证据不含口令、客户名称、任务内容。
- 故障注入手段：临时 override 与 failpoint 环境变量（`work/v4-monitoring/04/*.yml`，**不提交**）；默认拓扑与生产 profile 不含任何故障开关。

## 阶段

- [x] 00 Audit
- [x] 01 Instrumentation
- [x] 02 Prometheus
- [x] 03 Grafana
- [x] 04 Fault Validation（本文件）
- [ ] 05 README Update

## 1. 场景总览

| 场景 | 注入 | 预期 | 实际 | 业务断言 | 结论 |
|---|---|---|---|---|---|
| A RabbitMQ 不可用/恢复 | 隔离栈 `docker stop/start rabbitmq` | Outbox 积压与 oldest age 增长、发布失败计数增加、恢复后回落且任务完成 | pending=1、oldest age=43s、publish failed=6、retry(broker_unavailable)=6、`up{job="rabbitmq"}=0`；恢复后 pending=0、confirmed=3、consume success=3、任务 COMPLETED | run 终态 COMPLETED、assessments=3、重复 0、outbox=SENT | **通过** |
| B 消费者能力不足 | `AUDIT_CONSUMER_ENABLED=false`（发布者保留） | Ready/Consumers/queue depth 变化，恢复后积压消化 | Ready=3、Unacked=0、Consumers=0、app queue depth=3、dispatch ready=3、3 个 run QUEUED；恢复后 Ready=0、Consumers=2、全部 COMPLETED | 3 个 run assessments>0、重复 0 | **通过** |
| C1 批次中途崩溃（块事务提交前） | `AUDIT_FAILPOINT=HALT_MID_CHUNK`（`Runtime.halt`，容器 exit 137） | 该块与 checkpoint 一起回滚，租约到期后新执行者从 0 续跑 | 崩溃前 RUNNING/offset=0/assessments=0/dispatch CLAIMED；恢复后 COMPLETED/offset=1200/assessments=1200/重复 0/dispatch DONE|2 | 1200 票 3 块全部提交、无重复 | **通过** |
| C2 首块提交后崩溃 | `AUDIT_FAILPOINT=HALT_AFTER_CHUNK_1` | 已提交块不丢失，从 checkpoint=500 续跑 | 崩溃前 RUNNING/offset=500/assessments=500；恢复后 COMPLETED/offset=1200/assessments=1200/重复 0；恢复尝试只写 2 块 700 票 | 与前 500 票合并不重复 | **通过** |
| D 提交后未 ACK | `AUDIT_FAILPOINT=HALT_AFTER_COMPLETE_BEFORE_ACK` | 重投递幂等，不重复业务结果 | 日志：dispatch 领取→`outcome=DONE`→halt（exit 137）；重投递后 `consume_total{outcome="duplicate"}=1`，run 仍 COMPLETED、assessments 3→3、重复 0 | 已完成任务不再执行，配额不变 | **通过** |
| E1 取消与最终发布竞争 | `AUDIT_FAILPOINT=HOLD_BEFORE_FINAL_PUBLISH` + `AUDIT_FAILPOINT_HOLD_MS=10000` | 取消成功、不发布半批结果 | cancel=200 → 终态 CANCELLED；可建案差额 before=3/after=3/new=0/lost=0；`task_duration{outcome="cancelled"}`=1 | 未发布结果、未产生新差额 | **通过** |
| E2 已取消任务的消息 | 消费者关闭期间发布并入队，随后取消，再启用消费者 | 消费者基于数据库权威状态拒绝执行 | run=CANCELLED、assessments=0、重复 0、`consume_total{outcome="duplicate"}=1`、outbox SENT、dispatch DONE | 无结果写入 | **通过** |

## 2. 场景 A：RabbitMQ 不可用与恢复

audit 以 rabbit 模式（`deploy/monitoring/rabbit-mode.override.yml`）运行；先跑一次基线导入并确认 `COMPLETED`（outbox pending=0、confirmed=1）。

注入（`docker stop freight-audit-v3-rabbitmq-1`）后立即导入 3 票：

| 观测 | 值 | 来源 |
|---|---|---|
| `audit_reconciliation_outbox_pending` | **1** | Prometheus 瞬时值 |
| `audit_reconciliation_outbox_oldest_age_seconds` | **43 s** | 同上（积压真实年龄） |
| `audit_reconciliation_publish_total{outcome="failed"}` | **6** | 真实发布失败逐次累加（指数退避 `1,2,4,8…`） |
| `audit_reconciliation_outbox_retry_total{reason_class="broker_unavailable"}` | **6** | 同上 |
| `up{job="rabbitmq"}` | **0** | 抓取目标真实不可达 |
| `audit_reconciliation_dispatch_ready` | **1** | 调度未被消费 |
| 批次状态（42 s 轮询） | 始终 `QUEUED` | `GET /api/relations/runs/{id}` |

outbox 行：`PENDING|BROKER_UNAVAILABLE`（未确认，仍可重试，未进入 DEAD；`attempts<10`）。

恢复（`docker start`，broker `rabbitmq-diagnostics ping` 通过）后：

- 发布自动续传：outbox `SENT`，`publish_total{outcome="confirmed"}` 3、`consume_total{outcome="success"}` 3，`outbox_pending=0`、`oldest_age=0`。
- 业务结果：run **COMPLETED**、`charge_assessment`=3、重复组=0、`reconciliation_dispatch`=DONE。
- Broker 目标 `up=1`、队列 `messages_ready=0`、consumers=2。

## 3. 场景 B：消费者处理能力不足

注入：同一 rabbit 拓扑下 `AUDIT_CONSUMER_ENABLED=false`（发布者保留），随后连续 3 次关系导入（各 3 票）。

| 观测（积压 45 s 窗口内多次采样） | 值 |
|---|---|
| `rabbitmq_queue_messages_ready` | **3** |
| `rabbitmq_queue_messages_unacked` | 0 |
| `rabbitmq_queue_consumers` | **0** |
| `audit_reconciliation_queue_depth`（应用侧 RabbitAdmin 观测） | **3** |
| `audit_reconciliation_dispatch_ready` | **3** |
| `audit_reconciliation_publish_total{outcome="confirmed"}` | 3 |
| 3 个批次状态 / dispatch / outbox | `QUEUED` / `READY|0` ×3 / `SENT` ×3 |

恢复消费者后（重建 audit 为 rabbit 模式）：

- 3 个批次全部 **COMPLETED**，每个 `assessments>0` 且重复 0；`dispatch_ready=0`、`messages_ready=0`、consumers=2。
- 队列等待被真实记录：窗口内 `audit_reconciliation_message_delay_seconds` 平均 **27.87 s**（Stage 03 正常路径为 1.03 s），Dashboard「Publish → consume-start delay P50/P95」在同一时刻出现约 30 s 的矩形峰（见截图 3）。

## 4. 场景 C：批次中途异常退出与 checkpoint 恢复

样本：每次导入 1200 票（1 条 BASE 收费行/票 ⇒ 期望 1200 条 assessment），块大小 500 ⇒ 3 块（500/500/200）。`AUDIT_LEASE_SECONDS=20`，容器 `restart: "no"` 以便读取退出码。

### C1 `HALT_MID_CHUNK`（块事务提交前终止）

| 阶段 | 数据库实际 | 说明 |
|---|---|---|
| 崩溃瞬间 | 容器 `exited`、**exit code 137**；`audit_run.status=RUNNING`、`chunk_offset=0`、`charge_assessment=0`；dispatch `CLAIMED|1` | `Runtime.halt(137)` 在块事务内触发，事务随连接断开回滚，块与 checkpoint 一起未提交 |
| 恢复（默认 db 模式重建，不注入） | 新执行者自动接管，最终 `COMPLETED`、`chunk_offset=1200`、`total_units=1200`、`assessments=1200`、重复组 **0**；dispatch `DONE|2`（第 2 次尝试） | 调度领取租约与 run 租约对齐（`lease+5s`），到期后由 `audit_claim_reconciliation_dispatch` 归还并重新领取，从 offset=0 重跑 |

恢复进程内指标：`chunk_outcome{outcome="committed"}`=3、`chunk_items_sum`=1200、`task_duration{outcome="completed"}`=1、`lease_lost`=0（旧执行者已终止，未出现双写）。

### C2 `HALT_AFTER_CHUNK_1`（首块提交成功后终止）

| 阶段 | 数据库实际 |
|---|---|
| 崩溃瞬间 | exit code **137**；`status=RUNNING`、`chunk_offset=**500**`、`assessments=**500**`；dispatch `CLAIMED|1` |
| 恢复后 | `COMPLETED`、`chunk_offset=1200`、`assessments=1200`、重复组 **0**；dispatch `DONE|2` |
| 恢复尝试写入量 | `chunk_outcome{outcome="committed"}`=**2**、`chunk_items_sum`=**700**（=500+200） |

即：已提交的 500 票未丢失、未重算；只续跑剩余 700 票；最终结果无重复、无缺口。Dashboard 同一时刻出现 `Execution-attempt P99≈12.5 s`、`chunk P99≈400 ms`、`items throughput` 中 committed 与 cancelled 分列的真实曲线（截图 1）。

## 5. 场景 D：业务事务已提交、ACK 未发送

前置：先确认队列为空（`messages_ready=0`、`unacked=0`），否则 failpoint 会在启动时消费遗留消息并立即终止（首轮重试即因此失败，见 §8）。

| 阶段 | 证据 |
|---|---|
| 注入 | `AUDIT_FAILPOINT=HALT_AFTER_COMPLETE_BEFORE_ACK`（rabbit 模式 + 消费者） |
| 崩溃前 | 审计日志：`复算执行活跃 → 复算执行结束 outcome=DONE → AUDIT_FAILPOINT halt point=HALT_AFTER_COMPLETE_BEFORE_ACK`；容器 exit **137** |
| 崩溃时数据库 | `audit_run=COMPLETED`、`assessments=3`、dispatch `DONE|1`、outbox `SENT`（业务事务与消息状态均已落库，仅 ACK 未发送） |
| 重投递后 | `consume_total{outcome="duplicate"}=1`；run 仍 **COMPLETED**；`assessments` 仍为 **3**（3→3）、重复组 0；队列 ready/unacked 回到 0 |

结论：RabbitMQ 重投递被消费端以数据库权威状态识别为重复投递并直接确认，未产生第二次业务写入。

说明：Prometheus 采样间隔 15 s，单次瞬时 gauge 可能错过“未 ACK”窗口（本场景 `queue_*` 快照即落在窗口外），因此该场景以 **DB 状态 + `consume{outcome="duplicate"}` 计数 + 审计日志**为决定性证据，不用单帧 gauge 代替。

## 6. 场景 E：取消与发布竞争

### E1 最终发布暂停期间取消

`HOLD_BEFORE_FINAL_PUBLISH` + 10 s 暂停；导入 3 票后约 2 s 发起取消（HTTP 200），最终 `CANCELLED`：

- 该批次 `charge_assessment=3`（首块已随 checkpoint 提交）但**结果未发布**：`/api/cases/eligible` 返回的可建案差额 before=3、after=3、新增 0、丢失 0。
- `audit_reconciliation_task_duration_seconds_count{outcome="cancelled"}`=1；本场景 `chunk_outcome{outcome="cancelled"}`=0（取消在最终发布阶段被确认，而非块内取消），符合代码路径。
- 截图 1 中 `Success ratio` = **92.857%**（窗口内 14 个终态任务含 1 个取消），是真实数据而非固定值。

### E2 消息已入队但批次已取消

1. 消费者关闭期间导入 → `run=QUEUED`、dispatch `READY|0`、outbox `SENT`（消息已发布进队列）。
2. 取消该批次（HTTP 200）→ `run=CANCELLED`、dispatch `DONE|0`。
3. 启用消费者后消费该消息：`run` 保持 **CANCELLED**、`assessments=0`、重复组 0、`consume_total{outcome="duplicate"}=1`、队列清空。

即：消费者以数据库权威状态拒绝执行已取消任务，未写入任何结果、未产生 DLQ 垃圾（`freight.reconciliation.dlq.v1` 全程为 0）。

## 7. 全局业务一致性（全部场景结束后，隔离库直查）

```text
重复 assessment 组（run_id + charge_revision_id 计数>1）     0
audit_run 状态分布                                          COMPLETED 15 / CANCELLED 2
reconciliation_dispatch 状态分布                            DONE 17（无 CLAIMED / DEAD 残留）
reconciliation_outbox 状态分布                              SENT 17（无 PENDING / SENDING / DEAD）
```

## 8. 失败与修正（如实记录）

1. **临时脚本 SQL 列名错误**：首轮 A 与首轮 B 把 `reconciliation_outbox.status` 写成 `state`，脚本中断（A 在基线后、B 在积压观测后）。修正后重跑；两轮均未产生错误业务数据。
2. **B 首轮中断留下 3 条已发布未消费消息**：重跑前先以干净 rabbit 模式消费清空（`messages_ready=0`），再开始新一轮，避免污染积压基线。
3. **D 首轮注入未生效**：队列中仍有 2 条遗留投递，failpoint 容器一启动即消费并 halt（日志两条 `HALT_AFTER_COMPLETE_BEFORE_ACK`），健康检查超时。处理：为 D 增加“队列必须为空”的前置守卫（ready=0 且 unacked=0），重新执行。
4. **E 首轮 400**：临时脚本把函数参数命名为 `$input`，与 PowerShell 自动变量冲突，URL 变成枚举器文本导致 `/api/cases/eligible` 返回 400。重命名参数后重跑。
5. **`docker compose up -d audit` 会连带重跑 migrate/roles 依赖**：首次注入时导致整栈重建（数据卷保留、无数据变化）。后续统一加 `--no-deps`，使注入只影响 audit。
6. **Grafana 全页截图空白**：沿用 Stage 03 结论，改有头模式 + 滚轮分段截图（4 张）。

## 9. 监控正确性结论与已知边界

1. **Rabbit 不可用**：outbox pending / oldest age 为数据库真实积压（43 s），发布失败与 broker_unavailable 重试计数逐次增加，broker target `up=0`；恢复后全部回落，无残留 DEAD。
2. **消费者不足**：Broker Ready、应用侧 queue depth、dispatch ready 同步增长；恢复后消费成功并清空，发布→消费延迟从约 1 s 升至约 28 s，符合“能力不足导致等待”的语义（不是 Broker 内部延迟）。
3. **崩溃与恢复**：`task/run/chunk` 耗时只反映真实执行；崩溃进程退出后其计数随进程消失，Prometheus 以计数器重置处理，需按 `rate`/`increase` 解读（见边界 2）。
4. **无数据不虚构**：无样本面板显示 No data；`queue_age=-1` 为 Stage 01 定义的“未观测”哨兵，未被改写。
5. **Retention**：同一查询窗口（近 90 min，15 s 步长）可连续取回 5 个场景的序列，Prometheus 重启后的持久化结论沿用 Stage 02 实测（7 d / 2 GiB）。

已知边界（不改语义、供 Stage 05 文档说明）：

- 指标是**服务级累计**（`instance=audit:8095`，无 tenant/dispatch 标签）；容器重建后计数器归零，累计型面板跨越重建时不能当作单调总量读取。本阶段每次重建后均重新取基线。
- gauge 采样间隔 15 s：毫秒级窗口（如“未 ACK”瞬间）不能靠单帧 gauge 证明，必须以数据库状态与 Counter 组合证明（本报告已按此执行）。
- 故障开关默认关闭（`audit.failpoint=` 空、`audit.reconciliation.*-enabled=false`），只通过 `work/` 下的临时 override 在隔离栈启用；未将任何故障开关写入 Compose 交付文件或生产 profile。
- 未覆盖：多实例/多节点同时执行的 fencing 竞争、数据库不可用（V3 故障矩阵已覆盖）、Broker 节点级故障。

## 10. 证据清单

| 文件 | 说明 |
|---|---|
| `reports/v4-monitoring/04/scenario-{A,B,C,D,E}.json` | 每个场景的步骤、Prometheus 快照值、DB 断言、容器退出码、关键日志路径 |
| `reports/v4-monitoring/04/raw/*.json` | 每次快照的 Prometheus 原始响应（逐表达式） |
| `reports/v4-monitoring/04/prometheus-range.json` | 近 90 min 关键序列（queue ready/consumers、outbox pending/age、publish failed、consume duplicate、broker up） |
| `reports/v4-monitoring/04/audit-*.log` | 崩溃与恢复窗口的 audit 日志（含 `AUDIT_FAILPOINT halt` 行） |
| `reports/v4-monitoring/04/grafana-0{1..4}-*.png` | Dashboard 分段截图：任务概览/性能、RabbitMQ 队列与发布消费速率、Outbox 与故障计数 |

证据目录在 `reports/`（Git ignored）；临时脚本与 override 在 `work/v4-monitoring/04/`（不提交）。

## 11. 执行的命令（摘要）

```powershell
docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d
docker compose -f compose.monitoring.yml up -d
pwsh -NoProfile -File work/v4-monitoring/04/scenario-a.ps1   # RabbitMQ 停止/恢复
pwsh -NoProfile -File work/v4-monitoring/04/scenario-b.ps1   # 消费者关闭/恢复
pwsh -NoProfile -File work/v4-monitoring/04/scenario-c.ps1   # HALT_MID_CHUNK / HALT_AFTER_CHUNK_1
pwsh -NoProfile -File work/v4-monitoring/04/scenario-d.ps1   # HALT_AFTER_COMPLETE_BEFORE_ACK
pwsh -NoProfile -File work/v4-monitoring/04/scenario-e.ps1   # 取消竞争 + 已取消消息
node work/v4-monitoring/shot4.mjs                            # Grafana 分段截图
docker compose -f compose.monitoring.yml down
docker compose -f compose.v3.yml --env-file work/v3/compose.env down
```

隔离资源用后 `down`（**不加 `-v`**）：容器与网络已移除，卷 `freight-audit-v3_v3-{pg,rabbit,redis}-data` 与 `freight-audit-monitoring_monitoring-{prometheus,grafana}-data` 保留。恢复默认拓扑后确认 `audit` 环境为 `AUDIT_RECONCILIATION_MODE=db`、publisher/consumer=false、无 `AUDIT_FAILPOINT`，健康 `healthy`，`/login` 200。

## 12. 是否满足阶段退出

**满足**：5 个必测场景（含 C 的两个崩溃点）均完成“注入方式 → 预期指标 → 真实观测 → 业务断言 → 证据”，监控指标在故障时真实变化、恢复后回落，业务侧无重复写入、无结果丢失、无非法状态；全局重复检查为 0，dispatch/outbox 无残留异常态；未改业务语义与交付配置，故障开关未进入默认拓扑。Stage 04 完成，按用户指令停止，不进入 Stage 05。
