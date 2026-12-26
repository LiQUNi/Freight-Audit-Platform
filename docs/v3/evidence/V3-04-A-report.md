# V3-04-A 报告：核验域依赖盘点与 FIN 前置冻结

- 批次：V3-04-A（设计/盘点批，无代码改动）。base `1b9d597`（分支 `v3/microservices`，工作区干净）。
- 依据：V3-04 [intent](../phases/V3-04-audit/intent.md)/[spec](../phases/V3-04-audit/spec.md)/[plan](../phases/V3-04-audit/plan.md)、[ledger](../ledger.md)、[invariants](../invariants.md)、[ADR-003](../decisions/ADR-003-financial-boundary.md)、[claim-admission](../contracts/claim-admission.md)、[data-ownership](../data-ownership.md)、[migration](../migration.md) §6.3。
- 方法：只读源码与 V1～V51 迁移、静态引用提取（`Select-String`）与人工核对；不启动服务/容器/数据库，不写业务文件。

## 1. audit 域代码清单（当前 HEAD 实现事实）

按入口分组，行数为实测。全部位于 `legacy-host/src/main/java/com/example/freightaudit/`。

| 入口（HTTP） | 控制器 | 持有域逻辑 | 主要表 |
|---|---|---|---|
| `POST /datasets/import`、`/datasets/csv`、`/datasets/sample`、`POST /runs`、`/runs/{id}/restart`、`GET /api/runs`、`/api/datasets`、`/api/results/{run}`、`/api/results/{run}/page`、`/shipments/{run}/{tracking}` | `web/AuditController`(21 映射) → `ingestion/AuditApplicationService`(288) → `batch/AuditBatch`(166)、`ingestion/AuditStore`(130)、`reconciliation/ParcelAuditEngine`(127)/`UpsAuditEngine`(158)/`ParcelRating`(125)/`CarrierStatistics`(98) | UPS JSON 旧路径 + `spring-batch` 执行、结果写入与分页 | `dataset`、`audit_run`、`shipment_result`、`carrier` |
| `POST /api/relations/import`、`/preview`、`/api/relations/{id}/recalculate`、`/runs/{run}/resume|cancel`、`adjustments/{id}/confirm|reject`、`duplicates/{revision}/review` | `web/ParcelRelations` → `ingestion/ParcelRelationImportService`(1310) → `reconciliation/ParcelRelationRepository`(1100) | 小包数据集、输入修订、交运/账单/收费/调整/重复复核/评估/发现、run 提交 | `parcel_input_revision`、`parcel_shipment(_revision)`、`carrier_statement`、`charge_line`、`charge_revision`、`input_charge`、`charge_adjustment`、`charge_duplicate_review`、`expected_charge`、`charge_assessment`、`charge_finding`、`tariff_version` |
| `GET/POST /tariffs/**`（含上传、复核、批准、发布、撤回、附件/映射/行） | `web/TariffController`(26 映射) → `contract/ContractRepository`(360)、`TariffRateAttachmentRepository`(448)、`TariffApplicationService`、`ContractTerms`(143)、`RateAttachmentGate`、`mapper/ContractVersionQueryMapper` | 合同版本/复核/发布、费率附件归属（V51 后附件在 document） | `tariff_version`、`tariff_field_review`、`tariff_rate_mapping`、`tariff_version_attachment`、`tariff_candidate`(投影) |
| `POST /api/tariffs/extract*`、`/api/tariffs/uploads/**` | `web/ContractExtraction`(207) → `contract/DocumentTaskService`(149)、`DocumentTaskWorker`(223)、`document/RemoteDocumentClient`(222) | 提取任务/候选读（02 后解析在 document） | `document_task`(document)、`tariff_candidate`(投影) |
| `POST /api/relations/bills/**` | `web/BillCandidates` → `ingestion/BillCandidateImportService`(215)、`reconciliation/BillCandidateRepository`(182)、`ingestion/BillStatementParser`(186)、`BillStatementImportService`(115) | 账单候选录入/确认 → 正式收费 | `bill_candidate`、`bill_candidate_line`、`carrier_statement`、`charge_*` |
| `GET /api/queue/{run}(/page|/summary)`、`POST /bulk/{run}`、`GET /export/{run}`、`GET /api/workspace` | `web/WorkspaceController`(17 页面) → `ingestion/QueueRepository`(121)、`WorkspaceRepository`(125)、`WorkspaceApplicationService` | 结果队列/汇总/导出/统计（读 audit + 读 dispute） | `audit_run`、`shipment_result`、`dataset`、`dispute_case`、`claim_registration` |
| 调度/恢复（无 HTTP） | `reconciliation/ReconciliationDispatchWorker`(110)、`ReconciliationDispatchRepository`(115)、`ReconciliationOutboxRepository`、`ReconciliationRabbitTransport`(147)、`ReconciliationRabbitConfiguration`、`ReconciliationRecovery`、`ReconciliationMetrics(Poller)`、`ReconciliationSchedulingState`、`ingestion/QueueRepository` | db/rabbit 模式、租约/fencing、checkpoint、outbox、恢复扫描 | `reconciliation_dispatch(_capacity)`、`reconciliation_outbox`、`reconciliation_resource_lock`、`audit_run` |
| 告警/审计（本地技术表） | `security/AlertRepository`(115)、`web/Alerts` | 告警确认/解决、事件回放 | `audit_alert`、`audit_event` |

小计：audit 域（含合同/收费/复算/调度/统计）约 6 000 行 Java、8 个 HTTP 入口族；`web/AuditController` 同时含登录页/健康检查等非 audit 端点（拆库时只搬 audit 部分）。

## 2. 数据对象清单（与 data-ownership 核对）

审计业务表 28 个（26 业务 + `bill_candidate` 复核列/`bill_candidate_line`）：`carrier`、`tariff_version`、`tariff_field_review`、`tariff_rate_mapping`、`tariff_version_attachment`、`dataset`、`audit_run`、`audit_run_directory`、`audit_schedule_directory`、`shipment_result`、`parcel_input_revision`、`parcel_shipment`、`parcel_shipment_revision`、`carrier_statement`、`charge_line`、`charge_revision`、`input_charge`、`charge_adjustment`、`charge_duplicate_review`、`expected_charge`、`charge_assessment`、`charge_finding`、`reconciliation_dispatch`、`reconciliation_dispatch_capacity`、`reconciliation_outbox`、`reconciliation_resource_lock`、`bill_candidate_line`（+ `bill_candidate` 复核列）。另有本地技术表 `audit_event`、`audit_alert`、Spring Batch 6 张、`flyway_schema_history`（audit 本地）。

函数 25 个（名见 [data-ownership](../data-ownership.md) §4），其中 V35 源事实守卫整组随 audit：`audit_reconciliation_manifest`、`audit_lock_reconciliation_resources`、`audit_assert_reconciliation_writable`、`audit_reconciliation_source_resources`、`audit_reconciliation_source_guard`、`audit_reconciliation_manifest_guard`（[V35](../../../legacy-host/src/main/resources/db/migration/V35__reconciliation_input_manifest.sql)）；调度/outbox 组见 V39～V48。触发器：`reconciliation_source_{insert,update,delete}` × 11 表、`reconciliation_manifest_immutable`、`charge_facts_immutable` 等；`candidate_usable` 跨读 document 候选状态，需改契约校验（[data-ownership](../data-ownership.md) §5）。

策略：`tenant_boundary` 用 `space=current_setting('audit.tenant')`，不依赖身份函数，可在 audit 库原样重建；`audit_alert` 当前无策略，拆库时补齐（保持 §2 结论）。`audit_quota_day` 与模型调用点归 document（02-C 已切）。

## 3. 跨域依赖矩阵（本批新发现的行为事实）

| 方向 | 调用点 | 依赖内容 | 处理 |
|---|---|---|---|
| dispute → audit | `dispute/CaseRepository.create/submit`（573 行，行 112-226） | 同事务 JOIN `charge_assessment`/`audit_run`/`charge_revision`/`charge_line`/`parcel_shipment`；`lockLine` 行锁；`requireNoPendingAdjustment` 读 `charge_adjustment` | 04-B ClaimAdmission + SourceMutationGuard；C 切远程 |
| dispute → audit | `dispute/DisputeService`(86) | 旧 LEGACY 建案读 `audit_run.status`、`shipment_result.body`，写 `dispute_case`/`claim_registration`，用 `claim_key` 函数 | 05 迁 dispute；04 保持宿主（只读已发布结果，经 audit 契约） |
| dispute → audit | `dispute/mapper/CaseQueryMapper.xml`、`CaseRepository.eligible` | 资格分页 JOIN `audit_run`/`charge_assessment`/`charge_line`/`parcel_shipment(_revision)` | 04-C 改为 audit 契约分页接口（`/internal/audit/eligible`） |
| audit → dispute | `ingestion/QueueRepository`（结果队列） | JOIN `dispute_case`、`claim_registration` 得 `sent`/`case_state` | C 后由宿主组合：audit 提供结果行、宿主叠加本地案件状态（只读本域，不反向写） |
| audit → dispute | `ingestion/WorkspaceRepository`（工作台/批次列表） | `dispute_case` 列表（行 66） | 同上，宿主组合 |
| audit → dispute | `ingestion/AuditStore.requireCase`（行 49） | `dispute_case.run_id` 权限校验 | C 后由 dispute/宿主提供校验；audit 不直连 |
| audit → document | `contract/DocumentTaskService`、`RemoteDocumentClient`、`EvidenceRead` | 提取任务/候选/证据/原件字节 | 02 已远程；C 迁 audit 时改由 audit 直连 document（含 ExtractionReady 消费归属） |
| audit → identity | `AuditStore.space()`、`IdentityContext`、`TenantTransactions` | 已验证 space/actor/role | 03 已远程；audit 复用同一 `IdentityDirectory` 客户端语义 |

> 缺口：`data-ownership` §7 只列 dispute→audit，未登记 **audit→dispute** 的四处反向读。本报告登记为事实，C/D 必须按“宿主组合（只读本域）+ 不反向写”处理，不允许 audit 库读取 dispute 表。

## 4. 兼容、在途与调度事实（04-04/06/09 输入）

- 旧 UPS 路径：`dataset.kind='UPS'` + Spring Batch（`AuditBatch` 166 行，6 张 Batch 元数据表）与 `PARCEL` 信封并存；`AuditStore.importDataset` 校验两套结构，`saveResults` 分块 upsert `shipment_result`。
- 新路径：`ParcelRelations` → `ParcelRelationImportService`（1310 行）单事务提交输入/收费/评估并 `audit_run`；500 票块与 checkpoint 在 `ParcelRelationRepository`/`ReconciliationDispatchRepository`。
- 调度：`db`（表扫描 + 租约）与 `rabbit`（`ReconciliationRabbitTransport`）两模式；outbox 与业务同事务（V44/V45）；`ReconciliationRecovery` 恢复扫描；`reconciliation_dispatch_capacity` 提供容量锁。
- 源事实互斥：V35 触发器覆盖 11 张源表（`charge_revision`/`charge_adjustment`/`charge_duplicate_review`/`input_charge`/`parcel_shipment(_revision)`/`charge_line`/`carrier_statement`/`tariff_version`/`parcel_input_revision`/`dataset`），以资源键 `I:/S:/B:/C:` 加 `reconciliation_resource_lock` 行锁 + manifest 匹配，冲突返回 `P0206`（409 语义）。
- 已发布可见性：`shipment_result` 按 `run_id` 隔离，旧批次保留；`audit_run` 终态由 `audit_run_terminal_guard` 约束；`reconciliation_manifest_immutable` 禁止改输入清单。
- 跨库后失效点：`lockLine`（`charge_line ... for update`）与 `requireNoPendingAdjustment` 依赖同库锁；V35 触发器仍在 audit 库内有效，但**无法再约束** dispute 侧的建案。

## 5. 与文档的差异与缺口（需在后续批次闭合）

| # | 事实 | 文档预期 | 最小方案 | 归属 |
|---|---|---|---|---|
| G1 | `bill_candidate` 现为 document inbox 投影（V3-02-B/C），复核字段与确认仍在同表（`BillCandidateRepository` 182 行） | data-ownership §3.1 要求拆 envelope/review | C 时在 audit 建 `bill_review(_line)`（同 ID），宿主页面经 audit API；V21/V25 约束重建 | 04-C |
| G2 | `tariff_candidate` 已是宿主投影（`DocumentEventInbox.project`），合同 FK 仍引用它 | 候选归 document | C 时由 audit 建本地投影表（只存引用/状态），ExtractionReady 消费者归属写入 ADR（audit 直连优先） | 04-C 决策 |
| G3 | audit→dispute 四处反向读（§3） | 文档只列正向 | C/D 用宿主组合，禁止 audit 读 dispute | 04-C/D |
| G4 | `charge_revision.source_document_id`、`parcel_shipment_revision.source_document_id` 为跨域 FK | data-ownership §5 要求受控引用 | C 迁移时删除 FK，写入经 document EvidenceRead（存在/租户/SHA）+ 本地摘要列 | 04-C |
| G5 | `candidate_usable`/`bill_line_guard` 触发器跨读 document 状态 | 契约校验替代 | C 时改为本地快照校验（候选/解析状态/版本在 audit 投影） | 04-C |
| G6 | `audit_alert` 无 RLS | 拆库补策略 | C 建表时补 `tenant_boundary` + FORCE RLS | 04-C |
| G7 | `audit_event` 现由 12 类混写（含 dispute/身份/文档） | 各域本地同名表 | C 在 audit 库建同名表，`CaseRepository`/`RecoveryRepository` 事件在 05 前留宿主 | 04-C/05 |
| G8 | Spring Batch 元数据 6 表 | audit 技术元数据 | C 独立库自动建表，不复制宿主行；旧 UPS 结果只迁业务表 | 04-C |

无“必须改变金额/撤权语义”的缺口；FIN 产品语义仍 OPEN，本批未改。

## 6. 04-B 必须闭合的反例（隔离双进程）

前置：audit-service 最小垂直链路（guard 表 + acquire/bind/release/query + 源变更写入），真实 PostgreSQL 16，两个独立进程（audit 进程 + dispute 侧客户端进程），禁止 mock 金额。

1. 两案争同一 `chargeLine+obligation`：第二个 `claimKey` 的 acquire 返回 `HELD`（409 语义），不同 obligation 各自成功；金额上限在 dispute 侧本地计算（本批用同一验证客户端模拟其 `confirmed_difference`/`allocation` 限额）。
2. 同收费换类别/跨 run：稳定身份仍是 `chargeLine+obligation`，跨 run 不复用额度；`confirmed_difference` 唯一性在客户端侧验证。
3. adjustment 与 create/submit 竞争：`ACTIVE/BOUND` guard 存在时源变更写入返回 `SOURCE_CONFLICT`，无部分提交；guard 释放后可写入。
4. 响应丢失：同 `claimKey` 重试 acquire 返回同一 guard/token（幂等），不同 key 不得复用。
5. 协调者退出/崩溃：guard 持久化；重启后用 `claimKey` 查询到原状态；`BOUND` 不因过期清理释放。
6. 许可过期：仅 `ACTIVE` 且未绑定可过期；过期后源变更可写；再次 acquire 得到新 token，旧 token 被拒。
7. 旧执行者/版本错：`expectedSourceVersion` 不匹配返回 409；绑定失败要求重新取得资格。
8. 重算后旧案继续核销：08/09 阶段验证（本批只验证 guard 不被新 run 重置）。

安全结果口径：有效操作至多一次、金额不超限、拒绝/待处理可诊断；0 跨租户、0 超额、0 半批。

## 7. 隔离环境与批次计划

- 新模块 `services/audit-service`（端口 8095，独立 Flyway，运行账号 `audit_runtime` 非 owner）；隔离容器沿用 `audit.scope=r4-isolated` 约定与 `127.0.0.1:2375` Docker relay。
- 04-C 分片（保持每片可构建/可回退）：C1 合同/费率/数据集/输入/收费/评估表与 API；C2 调用方切换（Tariff/Parcel/Relations/Bill 页面 + `CaseRepository.eligible`）；C3 document 引用与候选投影、ExtractionReady 消费者；C4 数据复制/对账（只读影子 → 单写切换）；C5 页面组合（队列/工作台反向读改为宿主叠加）。
- 04-D：run/dispatch/outbox/recovery/worker 迁移与多 JVM 故障矩阵；04-E：全量切换/回退/回归/扩展实验。

## 8. 结论

- audit 域边界与 dispute 的资金边界可在 04 保持：audit 只写收费与已发布计算，`confirmed_difference`/`allocation`/案件留宿主至 05。
- 已定位 8 处文档/实现缺口（§5），其中 G1/G2/G4/G5 是 04-C 的实现前提；G3 是页面组合设计前提。
- 本批未改代码、未运行服务或数据库，不将任何验收标为通过；04-01/02/07/08 仍需 C 批真实迁移/对照证据，04-03 由 04-B 反例闭合。
- 下一步：04-B（guard 协议 + 双进程反例）。
