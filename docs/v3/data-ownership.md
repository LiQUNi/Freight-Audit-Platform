# V3 数据权威与跨域依赖图（V3-01-A 交付）

状态：V3-01-A 静态分析结果，**不是迁移授权，也不是已实现契约**。事实来源：V1～V49 迁移、当前 Java 源码、[V3-00-B 报告](evidence/V3-00-B-report.md) 与 [V3-00-C 报告](evidence/V3-00-C-report.md) 的 fresh DB 动态计数。原始提取见 `work/v3-microservices/01/A/db-facts/`（忽略区，不入库）。

口径：

- 表 58 = 迁移静态 51 + Spring Batch 自动元数据 6 + `flyway_schema_history` 1（与 00-C fresh DB 一致）；视图 1；函数 46；触发器 40 个不同名、70 个实例；外键 79 条实例（静态 `references` 74 处，V9 复合键重写后为 79）。
- “写者”指当前会 insert/update/delete 的真实 Java/SQL 入口；“读者”只列主要依赖，不列全部。
- “迁移阶段”指该事实的权威写者迁出过渡单体的阶段；阶段 01 不迁任何数据。
- 本图不为将来假想需求造表：目标表名只在确有拆分决定时给出。

## 1. 目标 owner 判定与硬规则

| 规则 | 内容 |
|---|---|
| 唯一写者 | 每个业务事实任一时刻只有一个权威写者服务；同一表出现多个域的写者时必须拆表或改经 owner 契约 |
| 身份最小化 | identity 只拥有账号/组织/membership/邀请与撤权状态；各业务服务保留自己的资源授权判断 |
| 原件归 document | 原件字节、页图/段落/表格解析、任务、提取尝试、原始候选、证据定位 |
| 人工确认归 audit | 合同人工复核、正式合同发布、候选确认产生的正式事实；引用不可变 extraction/evidence 版本 |
| 金额账本归 dispute | `confirmed_difference`、`case_allocation`、案件/回执/到账/冲正/核销；audit 不保留第二份可写占用 |
| 本地技术表 | `audit_event`、`audit_alert`、inbox/outbox、迁移历史按服务本地同名表拆分，逻辑 ID 保持可追溯 |

## 2. 表级 owner 清单（58）

阶段列：02=document，03=identity，04=audit，05=dispute；“本地”表示各服务本地技术表，随所属域阶段建表。

| 表 | 现版本 | 目标 owner | 阶段 | 当前写者 | 当前读者/依赖 | 替代接口或风险 |
|---|---|---|---|---|---|---|
| app_user | V1 | identity | 03 | `audit_register_account`（RegistrationApplicationService）、RuntimeDatabaseProvisioner 引导、OrganizationApplicationService 企业管理员、SecurityConfiguration（改 enabled） | SecurityConfiguration 每请求、TenantAccess、AuditStore、CaseRepository、DocumentTaskRepository | Identity/ActionVerification；禁止业务服务直连身份表 |
| organization | V3 | identity | 03 | OrganizationApplicationService | SecurityConfiguration、TenantAccess、WorkspaceRepository、多业务查询 space | 同上 |
| membership | V3 | identity | 03 | OrganizationApplicationService | SecurityConfiguration 每请求、TenantAccess | 同上 |
| invitation | V3 | identity | 03 | OrganizationApplicationService | RuntimeDatabaseProvisioner（RLS 例外表） | 同上 |
| source_document | V11 | document | 02 | DocumentTaskRepository、TariffRateAttachmentRepository、**ParcelRelationRepository（跨域写入）** | SourceDocuments、ContractExtraction、BillCandidateImportService、ParcelRelationRepository、TariffRateAttachmentRepository | 02 起由 DocumentReceipt/EvidenceRead 替代跨域直写直读；原件字节见 §6 |
| extraction | V1 | document | 02 | InvoiceExtractionService（同步模型提取） | AuditApplicationService（旧 UPS 数据集回读）、SourceDocuments 字节回落 | 旧同步提取路径在 02-C 迁入 document；旧数据集只经 EvidenceRead 读取，不复制可写权威 |
| document_task | V20 | document | 02 | DocumentTaskRepository、DocumentTaskWorker | ContractExtraction、BillCandidateImportService、DocumentTaskWorker 查询 | 02 起 worker 独立 claim/lease；与候选同事务的假设必须重设计（02-B） |
| document_task_image | V21 | document | 02 | DocumentTaskRepository | DocumentTaskWorker、ContractExtraction | 同 document_task |
| document_task_directory | V20 | document | 02 | 触发器 `audit_sync_document_task` | 浏览目录查询 | 本地技术表，随 document 库 |
| tariff_candidate | V5 | document（原始候选）；人工复核字段见 §3 | 02 | ContractRepository（candidate*）、BillCandidateRepository（账单候选） | SourceDocuments 字节回落、ContractRepository.pages/blocks、BillCandidateRepository、触发器 `candidate_usable` | 只保存原始提取与证据；审阅结果不得回写本表 |
| tariff_candidate_page | V14 | document | 02 | ContractRepository、BillCandidateRepository | ContractExtraction 页图、BillCandidateImportService 锚点 | 页图二进制保留 PG；下载授权在 document |
| tariff_candidate_block | V20 | document | 02 | ContractRepository | ContractExtraction 段落/图片、DOCX 复核 | 同上 |
| tariff_rate_attachment | V22 | document | 02 | TariffRateAttachmentRepository | ContractRepository（版本详情）、映射复核 | 去掉 `version_id` FK，改 audit 侧关联表（§3） |
| tariff_rate_row | V22 | document | 02 | TariffRateAttachmentRepository | TariffRateAttachmentRepository、映射 | 原始解析行，随附件 |
| tariff_rate_mapping | V22 | audit | 04 | TariffRateAttachmentRepository（人工确认映射） | ContractRepository 版本/证据 | 业务映射归 audit；引用附件/行为受控引用（§3） |
| bill_candidate | V21 | document（信封/绑定）+ audit（复核字段） | 02/04 | BillCandidateRepository | BillCandidateImportService、DocumentTaskWorker 状态、CaseRepository 不涉及 | 逐列拆分见 §3 |
| bill_candidate_line | V21 | audit | 04 | BillCandidateRepository | BillCandidateImportService 校验/确认、确认后转收费事实 | 人工录入的账单行属审阅数据；确认仍只在 audit |
| carrier | V2 | audit | 04 | WorkspaceRepository（演示/初始化） | ParcelRelationRepository、UpsAuditEngine、合同、账单、统计 | 只读目录；其他服务经契约读取，不写 |
| tariff_version | V4 | audit | 04 | ContractRepository | ParcelRelationRepository 计价、TariffRateAttachmentRepository、案件 | 已发布不可变；触发器 `candidate_usable` 需改为契约校验（§5） |
| tariff_field_review | V15 | audit | 04 | ContractRepository（人工复核） | ContractRepository 发布校验 | 引用 document 候选/证据的不可变版本 |
| dataset | V1 | audit | 04 | AuditStore（旧 UPS）、ParcelRelationRepository（小包数据集信封） | AuditBatch、ParcelRelationImportService、InvoiceExtractionService、演示 | 旧 UPS JSON 与 PARCEL 信封并存，04 迁移时保留 ID/摘要 |
| audit_run | V1 | audit | 04 | AuditBatch、ParcelRelationRepository | ReconciliationDispatchRepository、QueueRepository、CaseRepository、WorkspaceRepository | run/租约/闭包同库同事务，04 迁移必须重设计锁（§8） |
| audit_run_directory | V9 | audit | 04 | 触发器 `run_directory`/`audit_sync_directory` | 列表查询 | 本地技术表 |
| audit_schedule_directory | V9 | audit | 04 | 触发器 `dataset_directory` | 调度查询 | 本地技术表 |
| shipment_result | V1 | audit | 04 | AuditStore（saveResult/saveResults） | QueueRepository、DisputeService、CaseRepository（`recoverable/currency` 回退） | 04 后 dispute 只读已发布快照，不 JOIN audit 表（§8） |
| parcel_input_revision | V12 | audit | 04 | ParcelRelationRepository | ReconciliationDispatchRepository、CaseRepository 资格分页 | 与 run 闭包同域 |
| parcel_shipment | V12 | audit | 04 | ParcelRelationRepository | CaseRepository create（tracking_normalized） | 同上 |
| parcel_shipment_revision | V12 | audit | 04 | ParcelRelationRepository | CaseRepository 资格分页 | 引用 `source_document` 需改受控引用 |
| carrier_statement | V12 | audit | 04 | ParcelRelationRepository | CaseRepository、账单确认 | 正式账单事实归 audit |
| charge_line | V12 | audit | 04 | ParcelRelationRepository | CaseRepository（lockLine）、重复复核、账单 | 稳定收费身份；跨库后锁语义见 §8 |
| charge_revision | V12 | audit | 04 | ParcelRelationRepository | CaseRepository、V35 源事实守卫 | 源事实互斥闭包 |
| input_charge | V12 | audit | 04 | ParcelRelationRepository | V35 源事实守卫 | 同上 |
| charge_adjustment | V12 | audit | 04 | ParcelRelationRepository | CaseRepository.requireNoPendingAdjustment | 待调整检查跨库后需协议（§8） |
| charge_duplicate_review | V18 | audit | 04 | ParcelRelationRepository | 复算 | 同域 |
| expected_charge | V12 | audit | 04 | ParcelRelationRepository | CaseRepository.obligation_key | 同域 |
| charge_assessment | V12 | audit | 04 | ParcelRelationRepository | CaseRepository 建案来源 | 已发布快照供 dispute 只读 |
| charge_finding | V12 | audit | 04 | ParcelRelationRepository | 证据/结论展示 | 同域 |
| confirmed_difference | V12/V19 | dispute | 05 | CaseRepository | CaseRepository（锁定/限额）、报表 | 金额占用权威；不得在 audit 保留第二份可写 |
| case_allocation | V12 | dispute | 05 | CaseRepository | CaseRepository | 同上 |
| dispute_case | V1 | dispute | 05 | CaseRepository、DisputeService（旧案件生成） | DisputeService 查询、WorkspaceRepository、AuditStore.requireCase | 旧 LEGACY 生成路径需映射到 dispute |
| claim_registration | V2 | dispute | 05 | DisputeService（旧指纹） | QueueRepository/AuditApplicationService 旧路径 | 指纹去重必须同域 |
| carrier_decision | V6 | dispute | 05 | CaseRepository、RecoveryRepository | 案件结案/余额 | 同域 |
| refund_entry | V6 | dispute | 05 | CaseRepository、RecoveryRepository | 余额视图/结案 | 唯一流水/冲正约束同域 |
| legacy_case_mapping | V11 | dispute | 05 | 迁移函数 `audit_backfill_legacy_cases`/`audit_capture_legacy_source` | 兼容查询 | 旧案映射保持原状态/权限 |
| recovery_balance（视图） | V6 | dispute | 05 | 视图 | RecoveryController 查询 | 迁移后视图在 dispute 库重建 |
| reconciliation_dispatch | V38 | audit | 04 | ReconciliationDispatchRepository | Worker/指标 | 调度意图，不跨域 |
| reconciliation_dispatch_capacity | V39 | audit | 04 | 函数 `audit_lock_dispatch_capacity` | 调度 | 同域 |
| reconciliation_outbox | V44 | audit | 04 | ReconciliationOutboxRepository | 发布/恢复 | Outbox 与业务写入同事务 |
| reconciliation_resource_lock | V35 | audit | 04 | 函数 `audit_lock_reconciliation_resources` | V35 源事实守卫 | 同域 |
| audit_quota_day | V49 | document | 02 | SharedModelQuota（模型调用配额控制标记） | ModelGateway 调用点、SharedQuotaStore | 02 起唯一计数权威随模型调用点迁移；Redis shared 模式不得重置额度 |
| audit_event | V1 | 本地（各服务同名表） | 02 起逐步 | 12 个 Java 类（合同/文档/账单/案件/核销/身份/核销调度等）+ SQL 函数 | 页面事件/审计回放 | 当前单表多域写；每个拆分阶段在 owner 库建同名表并停写旧表；保留原 event 语义与 actor |
| audit_alert | V24 | 本地（各服务同名表） | 02 起逐步 | AlertRepository、ReconciliationDispatchRepository | Alerts 页面 | 同上；当前不在 RLS 保护内，拆库时随 owner 建策略 |
| batch_job_instance 等 6 张 | Spring Batch 自动 | audit（仅旧 UPS 路径使用） | 04 | Spring Batch 框架 | AuditBatch | 技术元数据不复制到其他服务；不手工编辑 |
| flyway_schema_history | Flyway 自动 | 本地（每服务自己的迁移历史） | 02 起逐步 | Flyway | 迁移校验 | 新服务从自己的 V1 起；历史记录留在过渡宿主，不授予其他库 |

## 3. 混合表逐列拆分

### 3.1 bill_candidate（当前一张表混合 document 绑定与 audit 复核）

| 列 | 目标 | 说明 |
|---|---|---|
| id、space | document | 稳定业务 ID，audit 侧同名引用 |
| task_id、candidate_id、source_document_id、source_kind | document | 原件/任务/候选绑定 |
| filled_by、filled_at | document | 谁在什么时间建立候选（接收事实） |
| carrier、contract_number、statement_number | audit | 人工选择/录入的复核输入；document 原始 context 仅作回执快照 |
| status、confirmed_by、confirmed_at、input_revision_id | audit | 确认状态与产生的正式事实 |
| bill_candidate_line 全列 | audit | 人工按原件录入的行，确认时转收费事实 |

替代：document 侧保留 `bill_candidate`（上表前两行）；audit 侧新表 `bill_review`/`bill_review_line` 以相同 `id` 关联，`task_id/candidate_id/source_document_id` 为受控引用（写入时经契约验证存在与租户）。触发器中 `bill_candidate_guard`/`bill_line_guard` 随 audit 复核表。

### 3.2 tariff_rate_attachment / tariff_rate_row / tariff_rate_mapping

| 对象 | 目标 | 说明 |
|---|---|---|
| tariff_rate_attachment 全列（除 version_id） | document | 原件、SHA、sheet/行数、上传人 |
| tariff_rate_attachment.version_id | audit 关联表 `tariff_version_attachment(space,version_id,attachment_id)` | 避免 document 反向依赖 audit；现有非空 FK 需数据迁移 |
| tariff_rate_row | document | 原始解析行（cells 原文） |
| tariff_rate_mapping | audit | 字段映射确认（field/sheet/row/col/value/confirmed_by），引用附件与行 |
| 触发器 `tariff_rate_attachment_guard`/`tariff_rate_mapping_guard`/`tariff_rate_row_immutable` | 按目标表 owner 拆分 | 附件/行不可变随 document；映射确认随 audit |

### 3.3 tariff_candidate / extraction（原始与业务不混写）

当前 `tariff_candidate` 只存原始提取与解析视图（prediction 为提取候选值），**没有**人工复核列；人工复核结果在 `tariff_field_review` 与 `tariff_version.terms`。因此：

- `tariff_candidate`、`tariff_candidate_page`、`tariff_candidate_block`、`extraction` 全列归 document，保存不可变 extractionVersion + 证据定位。
- audit 只保存 `tariff_field_review`（引用候选/证据版本）与 `tariff_version`（人工确认后的正式参数），不得回写候选。
- 旧 `extraction.raw_text/masked_text/body` 供旧 UPS 数据集路径读取；02 起只经 EvidenceRead 读，不复制为 audit 可写表。

### 3.4 audit_event / audit_alert

当前 12 个 Java 类与 SQL 函数共同写单表。目标：每个服务在自身库建同名 `audit_event`/`audit_alert`，只写本域事件；跨域聚合页面通过契约/投影重建。迁移时保留原事件 ID、actor、action、space 与时间，禁止把多域事件合并成新的可写共享表。

## 4. 函数、触发器、策略与批处理元数据 owner

| owner | 函数 |
|---|---|
| identity（10） | audit_login、audit_identity_space、audit_member_role、audit_register_account、audit_account_invitable、audit_initial_manager、audit_sync_directory、audit_platform_admin、audit_parent_tenant、audit_invitation_consumed |
| document（8） | audit_document_backlog、audit_document_queue、audit_recover_document_tasks、audit_cancel_document_task、audit_document_task_guard、audit_sync_document_task、audit_source_document_bytes、audit_rate_attachment_guard（随 §3.2 附件不可变） |
| audit（25） | audit_due_datasets、audit_open_runs、audit_run_terminal_guard、audit_charge_facts_immutable、audit_candidate_usable、audit_tariff_review_guard、audit_bill_candidate_guard、audit_bill_line_guard（随 §3.1 复核表）、audit_rate_mapping_guard、audit_assert_reconciliation_writable、audit_reconciliation_manifest、audit_reconciliation_manifest_guard、audit_reconciliation_source_resources、audit_reconciliation_source_guard、audit_reject_source_mutation、audit_lock_reconciliation_resources、audit_lock_dispatch_capacity、audit_claim_reconciliation_dispatch、audit_claim_reconciliation_dispatch_for、audit_dispatch_outbox、audit_message_dispatch、audit_claim_reconciliation_outbox、audit_reconcile_reconciliation_outbox、audit_reconciliation_metrics、audit_align_reconciliation_dispatch_claim |
| dispute（3） | claim_key、audit_backfill_legacy_cases、audit_capture_legacy_source |

合计 10+8+25+3 = 46，逐名核对见 `db-facts/functions.txt`。

触发器 40 个不同名（70 实例）按目标 owner：

- identity：无独立触发器（策略负责）。
- document：source_document_immutable、extraction_bytes_immutable、extraction_source、document_task_guard、document_task_image_immutable、document_task_directory_sync、candidate_page_immutable、candidate_block_immutable、candidate_parse_immutable、candidate_bytes_immutable、tariff_rate_attachment_guard、tariff_rate_row_immutable。
- audit：audit_run_tenant、audit_run_terminal_guard、run_directory、dataset_directory、shipment_result_tenant、shipment_revision_immutable、charge_facts_immutable、charge_revision_delete、charge_assessment_immutable、charge_finding_immutable、charge_duplicate_review_immutable、expected_charge_immutable、candidate_usable、candidate_source、tariff_review_guard、tariff_review_immutable、tariff_rate_mapping_guard、bill_candidate_guard、bill_line_guard、dispatch_outbox、reconciliation_manifest_immutable、reconciliation_source_insert/update/delete（3 个名）。
- dispute：dispute_case_tenant、carrier_decision_immutable、refund_entry_immutable、legacy_case_mapping_immutable。

策略 56 条实例按表 owner 迁移：`tenant_boundary` 覆盖 43 张 `tenant_*` 表随各自 owner；身份/告警表的动作拆分策略随 identity / 本地告警表；`reconciliation_*` 四条随 audit。批处理 6 张表归 audit 本地技术元数据，`flyway_schema_history` 每服务本地。

## 5. 跨域外键与触发器替代清单

保留域内 FK（不因拆库删除同域约束）；以下跨域引用必须逐条替代，禁止只留 UUID 字段：

| 原约束 | 原断言 | 替代 | 验收 |
|---|---|---|---|
| `tariff_version.candidate_id → tariff_candidate` | 合同只能引用存在且未失败的候选 | audit 写入时经 ExtractionResult/ReviewImport 契约校验 candidate/version/SHA/租户，并保存不可变快照；触发器 `candidate_usable` 改为本地校验或契约校验 | V3-01-01/06、V3-04-01 |
| `tariff_field_review.candidate_id → tariff_candidate` | 复核引用真实候选 | 同上，review 行保存 candidateId+extractionVersion+SHA | V3-01-06、V3-04 |
| `parcel_shipment_revision.source_document_id → source_document` | 交运事实必须有原件来源 | audit 保存受控引用 + 写入时 EvidenceRead 存在/租户/版本校验 + 本地摘要；删除保护由 document 侧保留策略保证 | V3-01-07、V3-04 |
| `charge_revision.source_document_id → source_document` | 收费修订有原件证据 | 同上 | V3-01-07、V3-04 |
| `tariff_rate_attachment.version_id → tariff_version` | 附件属于某合同版本 | 改 audit 关联表，document 附件无版本列 | V3-01-07、V3-02/04 |
| `tariff_rate_mapping.attachment_id → tariff_rate_attachment` | 映射引用真实附件行 | audit 引用附件/行 ID，写入时经 EvidenceRead 校验；本地保存 sheet/row/col/value 快照 | V3-01-07、V3-04 |
| `bill_candidate.task_id/candidate_id/source_document_id → document 表` | 候选绑定真实原件 | document 侧保留；audit 复核表引用 candidateId/taskId 并校验 | V3-01-06、V3-02 |
| `bill_candidate.input_revision_id → parcel_input_revision` | 确认产生正式输入 | 复核表在 audit 侧，同域 FK 保留（audit 库内） | V3-04 |
| `confirmed_difference.charge_line_id → charge_line` | 确认差额引用稳定收费行 | dispute 引用稳定 chargeLine/obligation，写入前经 ClaimAdmission/SourceMutationGuard 取得许可；本地保存来源版本/资格快照 | V3-01-05、V3-04-03 |
| `confirmed_difference.assessment_id → charge_assessment` | 差额来自已发布评估 | 引用 publishedRun/assessment/version + 摘要；准入由 audit 侧协议校验 | V3-01-05、V3-04 |
| `dispute_case.run_id → shipment_result(run_id,tracking_id)` | 旧案件回退读取已发布结果 | dispute 本地保存 tracking/run 引用与金额快照；不再 JOIN audit 表；LEGACY 兼容读取走只读投影 | V3-01-05、V3-05 |
| `claim_registration.case_id → dispute_case` | 指纹与案件一致 | 同域 FK 保留 | V3-05 |
| `audit_event/audit_alert` 多域写 | 业务事实与审计同事务 | 各域本地同名表 + Outbox/Inbox；跨域聚合只读重建 | V3-INV-12、02/04/05 |

触发器级跨域依赖：`candidate_usable`（audit 表写入时读 document 候选状态）与 `bill_line_guard`（复核行依赖复核信封状态）必须在拆库前改为“契约校验 + 本地不可变快照”，否则跨库后触发器无法执行。V35 源事实守卫只覆盖 audit 表（charge/parcel/statement/tariff_version/dataset/input），不覆盖 document 表，拆库时随 audit 整体迁移，不需要跨域触发。

## 6. 原件字节与提取/候选回落（拆 document 时的硬事实）

1. 原件字节分散在 `source_document.content`、`extraction.raw_bytes`、`tariff_candidate.source_bytes`，由 `SourceDocuments.copyTo` 以 `coalesce(d.content,e.raw_bytes,c.source_bytes)` 读取；只复制元数据会导致空原件。
2. 候选页图在 `tariff_candidate_page.image`，DOCX 段落图在 `tariff_candidate_block.image`，账单候选同样落 `tariff_candidate_page`；迁移必须逐件校验 SHA/字节数/页序/块序。
3. `source_document` 当前有 3 个写路径：`DocumentTaskRepository`、`TariffRateAttachmentRepository`、`ParcelRelationRepository.sourceDocument`（交运/账单 CSV 原件）。02 起第三条必须改走 document 的 storeOriginal 契约。
4. 旧同步提取 `extraction` 由 `InvoiceExtractionService` 写入并由旧 UPS 数据集路径读取；02 迁移时保留 ID 与状态（EXTRACTING/VALIDATED/QUARANTINED/FAILED），旧路径只读。
5. `document_task` 的 READY 与候选可见当前同事务（`tasks.finish`）；跨库后拆开，必须保留“任务状态—交接状态—候选可见”的可解释中间态（02-B 反例）。

## 7. FIN 反向依赖事实（V3-01-05 输入，不构成批准）

`CaseRepository` 在建案/送审/回执/到账/冲正/结案中直接读写 audit 表：

| 动作 | 反向依赖（dispute → audit） | 保护 |
|---|---|---|
| create | JOIN `charge_assessment`+`audit_run`+`charge_revision`+`charge_line`+`parcel_shipment`，校验 run COMPLETED、RATED/VALID/ELIGIBLE、身份 CONFIRMED、币种 CNY、`difference>0`、shipment 存在 | `lockLine`（`charge_line ... for update`）、`requireNoPendingAdjustment`、`confirmedDifference`（按 charge_line+obligation 锁定/唯一）、`allocationLimit`（按 confirmed_difference 与 charge_line 双重限额） |
| submit | 重新校验每个 allocation 的来源行无待调整，且分配金额=申诉金额 | 同事务 |
| register/decision/payment/reverse/close | 读 `carrier_decision`/`refund_entry`，锁流水，净到账≤认可金额，冲正至多一次，结案净到账=认可金额 | 同事务 + `for update` |

跨库后的必需协议（01-C 产出候选，04-B 冻结）：

1. **ClaimAdmission**：以稳定 chargeLine/obligation 为键，audit 与 dispute 双方在写入前取得可恢复的持久许可；dispute 本地串行化确认差额与占用，拒绝“先 GET 资格再无保护 INSERT”。
2. **SourceMutationGuard**：调整、重复复核、合同/收费修订到达时，对已占用来源返回 409 或待处理，保持现有语义；不得用 Redis 锁或自动过期释放已登记占用。
3. **资格线性化点**：明确 run 发布、assessment 快照、charge 修订与 pending adjustment 的先后；04 跨库前未闭合则 04-B 停。
4. 产品语义（已确认/已登记差额遇到重算减少、新证据、LEGACY/多币种）保持现状，变更需用户批准；本阶段不改变金额政策。

## 8. 迁移阶段、单写与回退义务

| 阶段 | 迁移对象 | 前置/停点 |
|---|---|---|
| 02 | document 全部表 + 原件字节 + 配额控制标记（模型调用点） | 02-D 切换前只读影子校验；切换单写者后原解析/提取写者停用；新写后回退须先停写并保存事件水位（[migration](migration.md) §4） |
| 03 | identity 表、会话转换、角色映射 | 旧身份写路径停用前完成会话/撤权验证；不能强推重登而不告知 |
| 04 | audit 表、旧 UPS 批处理元数据、复算闭包/租约/Outbox | FIN 协议冻结后才可拆；在途 run/dispatch 单归属 |
| 05 | dispute 表、LEGACY 映射、余额视图 | 保留已登记占用与历史流水，不自动结案；结束过渡单体业务写入 |

本阶段（01）不迁移、不切换、不建服务；数据复制/对账细节与回退演练在 02～05 的 D 批执行并出证据。

## 9. 已知未知与限制

- Spring Batch 6 张表由框架自动建表，未在迁移中声明；本图按 00-C 计数归 audit 技术元数据，未逐列核对其索引/序列。
- 触发器 70 个实例由 DO 循环展开，静态提取只能得到 40 个不同名（`db-facts/triggers.txt` 37 条，缺循环内 3 个），以 00-C 动态计数与 `db-objects.txt` 为准。
- `audit_quota_day` 归 document 是“模型调用点迁移后唯一计数权威”的推论；02-C 须以实际调用矩阵确认，不得在过渡期双写额度。
- 表行数、金额分组、原件 SHA 等迁移对账基线在 02 起的迁移批次建立；本批没有运行数据库。
- 本图不改变任何 AUTH/FIN 决策状态，也不表示用户已批准金额或撤权语义变更。
