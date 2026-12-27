# V3-04-D 报告：复算执行权威迁入 audit（run/dispatch/outbox/worker/recovery）与账单确认

- 批次：V3-04-D（实现完成，门禁部分待 E）。分支 `v3/microservices`，阶段 base `1b9d597`，开工 HEAD `471d181`。
- 依据：[V3-04 plan](../phases/V3-04-audit/plan.md)、[spec](../phases/V3-04-audit/spec.md)、[C 报告](V3-04-C-report.md)、[audit-core 契约](../contracts/audit-core.md)、[ADR-003](../decisions/ADR-003-financial-boundary.md)、[data-ownership](../data-ownership.md)。

## 1. 本批范围与实现

D 批把“run 提交/执行/取消/恢复、调度（DB/Rabbit）、outbox、恢复、指标、旧数据集 Spring Batch 路径、关系导入确认、调整确认/排除、重复复核、账单表与账单确认”整体迁入 `services/audit-service`，宿主页面/REST 只经签名信封调用。

### 1.1 audit 新增代码（均由宿主同源类移植，包前缀 `com.example.freightaudit.audit.`）

| 类别 | 文件 | 说明 |
|---|---|---|
| 计价引擎 | `reconciliation/ParcelRating`、`ParcelAuditEngine`、`UpsAuditEngine`、`ParcelMeasures`、`Money`、`TrackingId` | 两条计价路径（PARCEL 逐项 / UPS 分段）原样移植，未改公式、舍入、单位 |
| run 执行 | `ingestion/ParcelRelationImportService` | 500 票分块、checkpoint、租约 fencing、完整发布、取消/恢复、调整确认/排除、重复复核、关系预览/确认 |
| 调度/恢复 | `reconciliation/ReconciliationDispatchRepository`、`ReconciliationOutboxRepository`、`ReconciliationMessage`、`ReconciliationRecovery`、`ReconciliationMetrics`、`ReconciliationMetricsPoller`、`ReconciliationSchedulingState`、`ingestion/ReconciliationDispatchWorker`、`ReconciliationRabbitTransport`、`ReconciliationRabbitConfiguration` | DB/Rabbit 双传输、outbox、租期、崩溃恢复与诊断；Rabbit 仅在 `consumer-enabled/publisher-enabled` 时启用 |
| 旧路径 | `batch/AuditBatch`、`ingestion/AuditStore`（C1 已有） | 旧数据集 run 的 Spring Batch 兼容路径；身份改为 `IdentityContext` 显式绑定（audit 无浏览器安全上下文） |
| 导入 | `ingestion/BillStatementParser`、`BillStatementImportService`、`BillCandidateImportService`、`ParcelImportApplicationService` | XLSX 先按共享工时表口径转 CSV 文本再确定性解析；账单行证据只读 document 页/文字位置 |
| 告警/指标 | `security/AlertRepository`、`AuditFailpoint`、`AuditRole` | 失败告警、故障注入点、后台角色门禁 |
| 原件引用 | `ParcelRelationImportService.sourceDocument` / `RemoteDocumentClient.storeOriginal` | audit 不再写 `source_document`；原件由 document 保存，audit 只保存受控引用 id |
| 内部入口 | `web/InternalAuditRunController` | 关系预览/确认/详情/复算、run 状态/恢复/取消、调整确认/排除、重复复核、账单表上传/确认、旧数据集 run 提交/重启 |

### 1.2 数据库

- `V4__run_dispatch_authority.sql`：宿主 V38～V48 整段移植（`reconciliation_dispatch`、容量/领取/诊断/恢复、`reconciliation_outbox`、指标、租期上限），只依赖 audit 本域表；未改宿主 V1～V51。
- `V2` 补齐两处与宿主 schema 的缺口（见 §4）：`parcel_shipment_revision.tracking_normalized` + 两个索引、`audit_run.initiated_by`。
- Spring Batch 元数据不写入 Flyway：默认 `spring.batch.jdbc.initialize-schema=never`，只在 bootstrap（`AUDIT_BATCH_SCHEMA=always`）创建，运行账号不授予 DDL。

### 1.3 跨域边界裁决

- 关系/账单表原件：host 把 multipart 原样转给 audit，audit 再调 document `POST /internal/documents/originals`（新增，`DOCUMENT_UPLOAD`，仅 `WAREHOUSE/INVOICE` CSV/XLSX，按 `(space,kind,sha256)` 幂等）取回原件 id。audit 不保存字节，`source_document_id` 只是受控引用。
- 账单页/文字证据：audit `saveLines` 只读 document `GET /internal/documents/candidates/{id}/pages`；页码不存在按 400，document 不可达按 503。
- 账单候选行：audit inbox 消费 `purpose=BILL` 的 ExtractionReady 事件时创建 `bill_review` 快照（`READY`、0 行、candidate/task/原件受控引用），页图/正文仍留 document。
- D2（同 run 重复计价）：04-B 允许同一收费行多次评估快照，因此不加全局唯一索引；改为发布前在 `verifyRunInput` 拒绝 `(run, charge_revision_id)` 重复（`IllegalStateException`，不发布半批）。
- D4（目标修订完整性）：`confirmAdjustment` 校验目标修订存在、同一运单、同币种、目标必须是 `ORIGINAL`，并重算净额不得为负。

## 2. 宿主调用方切换

| 文件 | 变更 |
|---|---|
| `auditremote/AuditServiceClient` | 新增 multipart/裸字节传输与 D 批 15 个调用：关系预览/确认/详情/复算、run 状态/恢复/取消、调整确认/排除、重复复核、账单表上传/确认/行保存/按任务查账单、旧数据集 run 提交/重启 |
| `ingestion/ParcelRelationImportService` | 上述动作在 `audit.remote.enabled=true` 时只调 audit；关闭时保留旧实现 |
| `ingestion/AuditApplicationService` | 旧数据集 run 提交/重启用 audit 内部入口 |
| `ingestion/BillStatementImportService` | 远程模式下解析/原件/账单快照全部由 audit 完成 |
| `ingestion/BillCandidateImportService` | 账单行保存（先本地校验再交 audit）、确认、原件下载（走 document 候选原件）、任务状态（document 任务 + audit 账单快照） |

关闭开关时宿主旧路径与旧测试基座不变；开启时 audit 不可达统一 503，禁止回退写宿主库。

## 3. 测试证据

- `mvn -B -pl services/audit-service test` → **BUILD SUCCESS，34/34**：schema 5、claim 14、contract 4、attachment 4、document 事件 3、**新增 `AuditRunAuthorityTest` 4**。
  - `confirmedRunPublishesEveryShipmentAtomically`：1200 票确认→分块计价→发布；`charge_assessment` 1200 行且 `distinct(charge_revision_id)=1200`；`published_run_id` 指向本 run；详情 `total=1200`、`expected_total=72576.00`；复算 `resultDigest` 相同并重指可见 run。
  - `interruptedChunkResumesFromCheckpointWithoutRatingTwice`：第二块注入失败→run `FAILED`、`chunk_offset=500`、只 500 条评估、输入仍 `DRAFT`、半批不可见、告警 `RUN_FAILED` OPEN；`resume` 后 `COMPLETED`、1200 条、无重复、告警 `RESOLVED`。
  - `otherTenantCannotSeeOrResumeTheRun`：运行账号为 `nosuperuser nobypassrls` 非 owner，FORCE RLS 下他租户读 0 行、详情/恢复被拒，原租户结果不变。
  - `dispatchClaimIsExclusiveAndFailureIsRecorded`：失败 run 请求调度后为 `QUEUED`；`worker-1` 领取成功、`worker-2` 领取为空（互斥）；`finish(EXECUTION_REJECTED)` → 调度 `DEAD`、run `FAILED`、`RUN_DISPATCH_FAILED` 告警 1 条。
- `mvn -B -pl legacy-host test -Dtest=AuditServiceClientTest,DocumentEventForwardTest,QueueComposerTest,BillStatementImportTest,RemoteRateAttachmentFacadeTest` → **16/16**（远程摘要/签名/503/409、document 事件转发、C5 组合、旧账单表导入、费率附件 facade）。
- 全量回归：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B clean verify "-Daudit.testcontainers=true"` → **BUILD SUCCESS，287 测试、失败 0、跳过 8**（legacy-host 201/跳过 8、document 33、identity 14、audit 34、gateway 5）；源码 tree `3614e62e8aa074d7a8288644bdaee0de0890be0fe5f5e03b147cfa0f4bfe3d73`；证据 `reports/v3-microservices/V3-04/D/20261227T051754Z/`（`clean-verify.log`、`git-status.txt`、`tracked.diff`、`files.txt`、`tested-source-sha256.txt`）。本批未启动真实多进程页面链路。
- 默认开关切换后复核：宿主 `audit.remote.enabled` 默认改为 `true`（测试基座用 surefire 系统属性固定 `false`），`mvn -B -pl legacy-host test "-Daudit.testcontainers=true"` → **201 测试、失败 0、跳过 8**；证据同目录 `host-tests-after-default-true.log`。其余模块源码本批未再变动。

## 4. schema 对齐证据（隔离容器，非用户库）

`work/v3-microservices/D/schema-diff.ps1` 在隔离容器 `audit-v3-04-d-schema`（标签 `audit.scope=r4-isolated`，端口 55446）分别应用宿主 V1～V51 与 audit V1～V4，对比 33 张 audit 本域表列集合：

- 仅宿主存在：`audit_run.initiated_by`（已补到 audit V2）。
- 仅审计侧存在：`bill_review/bill_review_line`（G1 本地快照）、`tariff_candidate_ref`（G2 投影）、`audit_document_event_inbox`（C3）、`charge_line.source_version/statement_number/created_at`、`charge_revision.source_digest`、`parcel_shipment_revision.source_digest`、`charge_adjustment.amount/created_at/updated_at` 等受控引用与协议列，均为有意差异。
- 另发现 `parcel_shipment_revision.tracking_normalized`（宿主 V29 增加）未在 audit V2 出现，已补列与两个索引；此前会直接导致分块计价插入失败。

## 5. C4 隔离复制/对账演练

脚本 `work/v3-microservices/D/c4-drill.ps1`，隔离容器 `audit-v3-04-c4-pg`（`audit.scope=r4-isolated`，端口 55447，结束即删除）：

- 源库 `c4_source` 应用宿主 V1～V51 并写入同源样本（1 数据集 / 1 合同 / 1 交运 / 1 run / 1 收费行 / 1 评估 / 1 期望收费 / 1 差异 / 1 账单行 / 1 结果）。
- 目标库 `c4_audit` 应用 audit V1～V4；按两库共同列（排除生成列）逐表 `\copy` 复制 15 张 audit 本域表。
- 对账：逐表行数一致（空表也一致）；金额合计 `charge_revision=69.60`、`charge_assessment=12.34`、`expected_charge=72.96` 两侧相等；`charge_revision` 有序摘要 `3fc1fd228d06db5a7a7eb8e3fad3fba4` 两侧相等；audit 库不存在 `dispute_case/source_document/app_user/tariff_candidate/document_task/case_allocation/confirmed_difference` 等跨域表（0）。
- 证据：`reports/v3-microservices/V3-04/C4/20261227T045104Z/reconciliation.json`（含逐表 rows 与 commonColumns）。

## 6. 未完成与需决策项（不得按已完成计）

1. **E 批已执行完毕**：默认远程模式下的普通账号浏览器端到端、停 audit 的 503 与宿主不写、切换后回退（旧读路径 200、无双写）、1/2/4 执行者 × 3 轮与 Rabbit 2 执行者均已在隔离多进程环境通过，见 `docs/v3/evidence/V3-04-E-report.md` 与 `reports/v3-microservices/V3-04/E/20261227T101703Z/matrix.json`。
2. **Rabbit 传输与 outbox**：E 批用真实 RabbitMQ 4.4.2（隔离容器，`audit.scope=r4-isolated`）跑 2 执行者 × 1 轮，3/3 完成、`dispatch` 全 `DONE`、无重复执行。
3. **账单表上传/确认远程链路**：E 批已在默认远程模式跑通上传（3 行 `READY`）、重复上传幂等（`duplicate=true`）与确认后复算 `COMPLETED 2/2`；`BillStatementImportTest` 仍只覆盖关闭开关的旧路径，远程路径由 E 的主链路脚本覆盖。
4. **旧数据集 Spring Batch 路径**：E 批在真实运行进程完成样例数据集导入 → 批次 `COMPLETED` → `/results` 队列 252 行 → 运单详情 200；未验证进程崩溃后的 run 重启。
5. **默认开关/部署拓扑**：用户已决定宿主 `audit.remote.enabled` 默认 `true`（2026-12-27）；测试基座通过 surefire 系统属性固定为 `false`，远程模式由用例显式构造。宿主 8086 实例重启后默认需要 audit/document/identity 在线；单进程调试需显式 `AUDIT_REMOTE_ENABLED=false`。
6. **本批出口的未覆盖项（留待 V3-05/后续决策，不按已完成计）**：取消（cancel）与发布竞争的专用用例、旧 `fencing_token` 旧执行者提交被拒的专用用例、运行中撤权用例、真实 PG+MQ 多 JVM 的取消/重投/版本错演练、原 S02 故障矩阵复跑均未执行；Rabbit 只跑正常路径。明细与证据边界见 [E 报告](V3-04-E-report.md) §7.1。
