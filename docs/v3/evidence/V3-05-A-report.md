# V3-05-A 报告：资金域重核与历史映射冻结

- 批次：V3-05-A（设计/盘点批，无业务代码、迁移、配置改动）。base `85be2a6`（分支 `v3/microservices`，工作区干净）。
- 依据：V3-05 [intent](../phases/V3-05-dispute/intent.md)/[spec](../phases/V3-05-dispute/spec.md)/[plan](../phases/V3-05-dispute/plan.md)、[ledger](../ledger.md)、[invariants](../invariants.md)、[ADR-003](../decisions/ADR-003-financial-boundary.md)、[claim-admission](../contracts/claim-admission.md)、[data-ownership](../data-ownership.md)、[migration](../migration.md)、[V3-04 交接](../handoff/V3-04.md)。
- 方法：只读源码与 V1～V51 迁移、audit/document/identity 服务迁移与 FIN 内部接口、`workspace.js` 页面调用点；静态引用提取（`Select-String`/`Grep`）与人工核对。不启动服务/容器/数据库，不造数，不写业务文件。
- 口径：本文“事实”指当前 HEAD 的源码/迁移可验证事实；“目标”指 V3-05-B/C/D 的设计约束；“保守”指不改变旧业务含义时的默认处理，需改产品语义的一律列出待决。

## 1. dispute 域代码清单（当前 HEAD 实现事实）

全部位于 `legacy-host/src/main/java/com/example/freightaudit/`；行数为实测。

| 入口（HTTP/页面） | 控制器 → 应用服务 | 持有域逻辑 | 主要表 |
|---|---|---|---|
| `GET /api/cases`、`/api/cases/search`、`/api/cases/eligible`、`/api/cases/{id}` | `web/Cases`(81，17 映射) → `dispute/CaseApplicationService`(128) → `dispute/CaseRepository`(573) + `dispute/mapper/CaseQueryMapper`(21)/`mappers/CaseQueryMapper.xml`(167) | 关系案件读模型（列表/分页/详情）与资格分页 | `dispute_case`、`case_allocation`、`confirmed_difference`、`carrier_decision`、`refund_entry`；只读 JOIN `audit_run`/`charge_assessment`/`charge_revision`/`charge_line`/`carrier_statement`/`parcel_shipment(_revision)`/`shipment_result` |
| `POST /api/cases`、`/{id}/update|submit|return|approve|reopen|register|cancel|decision|payments|reversals|close` | 同上（`Cases` 行 34-98） | 建案/改案/送审/退回/批准/撤回批准/登记/取消/回执/到账/冲正/结案；角色与禁止自审在 `CaseApplicationService` 与 `CaseRepository.requireRole` 双重校验 | 同上（写 `dispute_case`/`case_allocation`/`confirmed_difference`/`carrier_decision`/`refund_entry` + `audit_event`） |
| `GET /api/recovery`、`/api/recovery/template`、`POST /api/recovery/{id}/payments/import|return|decision|payment` | `web/RecoveryController`(60) → `dispute/RecoveryApplicationService`(47) → `dispute/RecoveryRepository`(103) | LEGACY 兼容核销：余额视图查询、回执、到账/冲正、批量导入（CSV 200 行以内、整批校验） | `recovery_balance`（视图）、`dispute_case`、`carrier_decision`、`refund_entry` + `audit_event` |
| `POST /cases/open`、`/cases/{id}/draft|generate|submit`、`GET /cases/{id}/download` | `web/AuditController`(109 行处) → `ingestion/AuditApplicationService`(328 行内) → `dispute/DisputeService`(86) | LEGACY 案件建案/函件草稿/模型生成/提交登记；`claim_registration` 指纹去重 | `dispute_case`、`claim_registration`；只读 `audit_run`、`shipment_result`（`body`/`recoverable`/`currency`/`qualityIssues`） |
| `POST /api/generate-dispute`（兼容） | `AuditController` → `AuditApplicationService.compatibleDispute` → `DisputeService.generateCompatible` | 旧请求体生成函件（`dollar_variance` 与 `tracking_id` 校验），不落库 | 无（模型 + 脱敏） |
| 批量登记（页面批次动作） | `web/WorkspaceApplicationService`(行 118) → `DisputeService.approve` | 队列批量登记：逐票 `open`→`edit`→`submit`，失败填“登记失败”不中断整批 | `dispute_case`、`claim_registration` |
| 只读投影（不属于 dispute 写者） | `ingestion/QueueRepository`(行 31)、`ingestion/QueueComposer`(行 110)、`ingestion/WorkspaceRepository`(行 66)、`ingestion/AuditApplicationService`(行 126/135/326/330)、`ingestion/AuditStore.requireCase`(行 49) | 队列 `case_state`/`sent`、工作台案件列表、运单详情案件块、函件下载、案件→run 权限校验 | `dispute_case`、`claim_registration` |
| 页面 | `static/js/workspace.js`（106 672 字节；行 190/244/532/563/612 案件，行 1143/1157/1163 核销与导入） | 单页应用内案件/资格/核销区块，全部调用上面 HTTP 入口 | — |
| 测试 | `CaseWorkflowTest`、`CaseSearchTest`、`CaseReadModelParityTest`、`RecoveryRepositoryTest`（各 1 个 `@Test` 方法承载完整场景）、`SecurityBoundaryTest`、`TenantDatabaseTest`、`ApplicationFlowTest`、`LegacyRuntimeMigrationTest`、`LiveDocumentFlowTest` | 状态机/分页/读模型等价/核销守恒/跨租户/迁移映射 | — |

小计：dispute 写路径 2 条（关系案件 `CaseRepository`；LEGACY `DisputeService` + `RecoveryRepository`）、读路径 7 处、控制器 3 个、页面 1 个单页区块、相关测试 9 个类。

## 2. 数据对象清单（含约束、索引、视图、函数、触发器、RLS）

### 2.1 表（7 张，均属目标 dispute）

| 表 | 引入迁移 | 列数 | 关键约束/索引 |
|---|---|---|---|
| `dispute_case` | V1（基础）、V6、V9、V19 | 24 | PK `id`；`unique(space,id)`；`unique(run_id,tracking_id)`（V1，run/tracking 现可空）；`case_run_idx(run_id,status)`；`dispute_case_source(space,case_source,status)`；`dispute_case_status_check`=PENDING_REVIEW/DISPUTE_SENT/DRAFT/RETURNED/APPROVED/REGISTERED/IN_PROGRESS/CLOSED/CANCELLED；`dispute_case_relation_fields`（RELATION 必须有 currency/claim_amount/title/created_by）；触发器 `dispute_case_tenant`（`audit_parent_tenant`） |
| `confirmed_difference` | V12、V19 | 11 | PK `id`；`unique(space,charge_line_id,obligation_key)`；`confirmed_amount>=0` 且 scale≤2；`currency in (CNY,USD)`；`assessment_id → charge_assessment(space,id)`（跨域 FK）；`confirmed_at not null default now()`；**无 immutability 触发器**（仅代码不更新） |
| `case_allocation` | V12、V19 | 7 | PK `id`；`amount>0` 且 scale≤2；`state in (RESERVED,REGISTERED,RELEASED)`；`allocation_difference(space,difference_id,state)`；`case_allocation_case(space,case_id,state)`；部分唯一索引 `case_allocation_active(space,difference_id,case_id) where state in ('RESERVED','REGISTERED')` |
| `carrier_decision` | V6、V9 | 8 | PK `case_id`；`unique(space,reference)`；`unique(space,case_id)`；`accepted/rejected>=0`；触发器 `carrier_decision_immutable` |
| `refund_entry` | V6、V9 | 9 | PK `id`；`unique(space,reference)`；`reversal_of unique`；`amount<>0` 且 `(reversal_of is null)=(amount>0)`；`refund_case(case_id)`；FK `(space,case_id) → carrier_decision(space,case_id)`（先回执后到账）；触发器 `refund_entry_immutable` |
| `claim_registration` | V2、V9 | 3 | PK `(space,fingerprint)`；`case_id → dispute_case`；指纹由 `claim_key(jsonb)`（`sha256(convert_to(doc::text,'UTF8'))`）计算 |
| `legacy_case_mapping` | V11 | 8 | PK `(space,case_id)`；`initial_state in (PENDING_REVIEW,REGISTERED,IN_PROGRESS)`；`needs_evidence default true`；触发器 `legacy_case_mapping_immutable` |

### 2.2 视图/函数/RLS/授权

- 视图 `recovery_balance`（V6，V9 设 `security_invoker=true`）：`dispute_case` ⨝ `audit_run` ⨝ `dataset` ⨝ `shipment_result`，左连 `carrier_decision`/`refund_entry`，**过滤 `c.status='DISPUTE_SENT'`**，输出 `requested`（=`shipment_result.recoverable`）、`currency`、`accepted`、`rejected`、`paid`、`remaining`。
- 函数：`audit_parent_tenant()`（V9/V19，按 `audit_run` 反查 space；`dispute_case.run_id is null` 时要求显式 space）、`audit_backfill_legacy_cases()`（V11，一次性回填 `legacy_case_mapping`，已成历史不可重跑）、`claim_key(jsonb)`（V2，dispute 侧算法；audit V2 已复制同算法生成 `shipment_result.claim_fingerprint`）、`audit_reject_source_mutation()`（共享不可变拒绝函数）。
- RLS：7 张表全部 `enable+force row level security`，策略 `tenant_boundary`（`space=current_setting('audit.tenant','')`），见 V9（dispute_case/carrier_decision/refund_entry/claim_registration）、V11（legacy_case_mapping）、V12（confirmed_difference/case_allocation）。
- 运行账号授权（`security/RuntimeDatabaseProvisioner`）：对全部 RLS 表授 `select,insert,update,delete`，并 `grant select on recovery_balance`；**dispute 表当前在宿主运行账号可写**，这是 V3-05-D 必须关闭的写者面。

## 3. 状态机、角色与禁止自审（冻结）

### 3.1 RELATION（`CaseRepository`）

`DRAFT` →(submit)→ `PENDING_REVIEW` →(return)→ `RETURNED` →(submit)→ `PENDING_REVIEW` →(approve)→ `APPROVED` →(register)→ `REGISTERED` →(decision)→ `IN_PROGRESS` →(close)→ `CLOSED`；`APPROVED` →(reopenApproval)→ `RETURNED`；`DRAFT|RETURNED|APPROVED` →(cancel)→ `CANCELLED`；`CLOSED` →(reverse 触发)→ `IN_PROGRESS`（写 `reopened_at`/`reopen_reason` 并清空结案字段）。所有写操作 `version=version+1` 且带 `where version=?`（`register`/`decision` 以状态条件代替版本条件）。

### 3.2 LEGACY（`DisputeService` + `RecoveryRepository`）

`open` 幂等建案（默认 `PENDING_REVIEW`，`on conflict(run_id,tracking_id) do nothing`）→ `edit` 仅 `PENDING_REVIEW` 可存草稿（`version+1`）→ `submit` → `DISPUTE_SENT`（写 `approved_by`、插 `claim_registration`；已 `DISPUTE_SENT` 时静默返回，幂等）→(decision)→ `IN_PROGRESS`。`RecoveryRepository.returnDraft` **只写 `returned_reason` 并 `version+1`，不改状态**；`submit` 据此拒绝“已退回”或“经办人自审”的企业案件。LEGACY 无 `CANCELLED`/`APPROVED`/`REGISTERED` 写入路径，页面以 `statusLabel=REGISTERED` 展示 `DISPUTE_SENT`（`CaseRows.decorate`）。

### 3.3 角色（`@PreAuthorize` 与 `requireRole` 双重，冻结）

| 动作 | 允许角色 |
|---|---|
| create/update/submit/reopenApproval | OWNER、ADMIN、LOGISTICS |
| return/approve/register/close/decision | OWNER、ADMIN、REVIEWER |
| cancel | OWNER、ADMIN、LOGISTICS、REVIEWER |
| payment/reverse/importPayments | OWNER、ADMIN、CASHIER |
| 列表/详情/余额/模板/下载 | 任意已认证租户成员（页面级）；`/api/generate-dispute`、`/cases/*` 页面动作限 ADMIN/REVIEWER/OWNER/LOGISTICS（提交另限 ADMIN/REVIEWER/OWNER） |
| `recovery/decision` | OWNER、REVIEWER、ADMIN；`recovery/return` 限 REVIEWER、ADMIN |

角色来源：企业空间取 identity `membership.role`（MANAGER/LOGISTICS/REVIEWER/CASHIER/VIEWER），个人空间取平台角色（ADMIN/REVIEWER/VIEWER/OWNER）。**禁止自审**：企业空间下 `return`/`approve` 要求 `actor ≠ created_by 且 ≠ submitted_by`；LEGACY `submit` 要求 `actor ≠ draft_by` 且无 `returned_reason`；`cancel` 另限“企业经办只能取消自己创建的案件”。

## 4. 金额规则、幂等与错误语义（冻结）

- 金额校验 `validateMoney`：非空、非负、`scale≤2`、`precision≤18`；`claim_amount`/`allocation` 另要求 `>0`。
- 可分配额度 `allocationLimit` = `max(0, min(confirmed_amount − 该差额 RESERVED/REGISTERED 合计, 该收费行 confirmed 合计 − 该收费行占用合计))`；`update` 计算时排除自身 allocation。`eligible` 分页另用同类双重口径（未确认时以 `line_confirmed>0 → 0` 保守置零）。
- 建案：`amount` 省略取当前额度；`amount>limit` 拒绝；额度为 0 时提示“已有其他案件占用该差额”。确认差额按 `(space,charge_line_id,obligation_key)` 唯一；同一收费行若已按**其他** obligation 确认则拒绝（“同一笔金额不能重复建案”）。
- 送审/登记：`sum(allocation ≠ RELEASED) == claim_amount`；`register` 将 `RESERVED → REGISTERED`。
- 回执 `decision`：`accepted ≤ claim`，`rejected = claim − accepted`；同 `reference`+`accepted`+`note` → `{duplicate:true}`，否则 409；仅 `REGISTERED|DISPUTE_SENT` 可回执。LEGACY 兼容路径 `denied = requested − amount`，且 `on conflict do nothing` 失败即 409。
- 到账 `payment`：仅 `IN_PROGRESS`；`paid + amount ≤ accepted`；流水 `(space,reference)` 唯一，同案同额同 note → `duplicate`，异案/异额 → 409。批量导入整批校验（表头固定 `币种,流水号,金额元,凭证说明`、≤200 行、任一失败整批不入账并计重复数）。
- 冲正 `reverse`：仅 `IN_PROGRESS|CLOSED`；只能冲正正向流水、金额 ≤ 原额、每条至多一次、冲正后净额 ≥ 0；`CLOSED` 时重开为 `IN_PROGRESS` 并记 `reopened_at/reopen_reason` + `CASE_REOPENED` 事件。
- 结案 `close`：仅 `IN_PROGRESS` 且 `paid == accepted`；`accepted==0` 必填结案原因；失败时 `CaseApplicationService.reject` 落 `SETTLEMENT_REJECTED` 告警（告警失败不掩盖原异常）。
- 事件：全部写宿主 `audit_event`（`CASE_CREATED/UPDATED/SUBMITTED/RETURNED/APPROVED/APPROVAL_WITHDRAWN/REGISTERED/CANCELLED/DECISION/REFUND/REVERSAL/CASE_REOPENED/CASE_CLOSED/DRAFT_SAVED/DISPUTE_REGISTERED/RETURN_DRAFT/REFUND_IMPORT`），`externalDelivery` 恒为 `MANUAL`。

## 5. 跨域依赖矩阵（本批核对结论）

| 方向 | 调用点 | 依赖内容 | 处理归属 |
|---|---|---|---|
| dispute → audit（写准入） | `CaseRepository.create`(112-164)、`submit`(196-226)、`update`、`eligible`(30-87) | 同库 JOIN `charge_assessment`/`audit_run`/`charge_revision`/`charge_line`/`parcel_shipment(_revision)`/`carrier_statement`；`lockLine`、`requireNoPendingAdjustment` | 05-B 改 ClaimAdmission（acquire/bind/release/query）+ 本地快照；额度仍本地算 |
| dispute → audit（读快照） | `CaseQueryMapper.allocations`(160-173)、`caseSql`/`list` 的 `shipment_result` 回退 | 展示用 `fee_code`/`external_line_id`/`statement_number`/`original_amount`/`revision`/`tracking_normalized`；LEGACY 的 `recoverable`/`currency` | 05-B 建案件时快照展示字段；LEGACY 金额/币种迁移时物化，之后只读 |
| dispute → audit（LEGACY 建案） | `DisputeService.open/generate/submit` | `audit_run.status`、`shipment_result.body`（指纹与函件事实）、`qualityIssues`、`recoverable`、`currency`、`evidence` | 05-B/C 经 audit 结果快照契约（含 `claimFingerprint`，见 §6.3）；audit 不可达 → fail closed |
| audit → dispute（只读投影） | `QueueRepository`(31)、`QueueComposer`(110)、`WorkspaceRepository`(66)、`AuditApplicationService`(126/135/326/330)、`AuditStore.requireCase`(50) | `dispute_case` 状态/草稿标志、`claim_registration` 指纹、案件→run 权限 | 05-C 由宿主组合（audit 结果 + dispute 案件）或 dispute 提供 SettlementQuery；**禁止 audit 库读 dispute 表** |
| dispute → identity | `TenantAccess`/`TenantTransactions`/`AuditStore.space()` | 已验证 space/actor/角色，事务内重验 | 复用 V3-03 现状（`IdentityContext` + `revalidate`） |
| dispute → document | 无直接依赖 | 函件正文为模型文本，不含原件字节 | 05-C 函件/证据下载若需原件，经 document 契约 |

> 差异登记：V3-04-A 报告 §3 已列 audit→dispute 四处反向读；本批新增第 5 处 `AuditStore.requireCase`（LEGACY 权限校验）与 `WorkspaceRepository` 事件流依赖宿主 `audit_event`。

## 6. 历史映射冻结（源宿主库 → 目标 dispute 库）

### 6.1 表级映射与不可变约束

| 源 | 目标 | 迁移规则 | 不可变/一致性 |
|---|---|---|---|
| `dispute_case` | `dispute_case`（保留全部 24 列）+ 新增快照列 | **主键 UUID 不变**；`run_id/tracking_id` 保留为外部引用（不建 FK）；新增 `requested_amount numeric(20,2)`、`requested_currency varchar(3)`、`claim_source varchar(10)`、`source_snapshot jsonb`、`source_snapshot_hash char(64)`、`legacy_requested_null boolean` | 迁移后金额/币种只读；旧 `claim=coalesce(claim_amount,s.recoverable,0)` 物化为 `claim_amount`（LEGACY 且原为空时填 `requested_amount`） |
| `confirmed_difference` | 同名 + `source_snapshot jsonb` | 保留 `charge_line_id`/`assessment_id` 值，**删除跨域 FK**；保留 `unique(space,charge_line_id,obligation_key)` | 新增触发器拒绝 UPDATE/DELETE（现仅代码约束） |
| `case_allocation` | 同名 + `source_display jsonb`（`fee_code`/`external_line_id`/`statement_number`/`original_amount`/`revision`/`tracking_normalized`） | **主键不变**；保留 `case_allocation_active` 部分唯一索引；`state` 语义不变 | 展示字段只是快照，不参与额度计算 |
| `carrier_decision` | 同名 | 主键、`unique(space,reference)`、`unique(space,case_id)` 不变 | 保留 `carrier_decision_immutable` |
| `refund_entry` | 同名 | 主键、`unique(space,reference)`、`reversal_of unique`、`(reversal_of is null)=(amount>0)`、FK→`carrier_decision` 不变 | 保留 `refund_entry_immutable` |
| `claim_registration` | 同名 | `(space,fingerprint)` 不变；`claim_key(jsonb)` 保留同算法 | 指纹由 audit 侧 `shipment_result.claim_fingerprint` 提供，不重算 |
| `legacy_case_mapping` | 同名 | 原样复制，**不重跑** `audit_backfill_legacy_cases()` | 保留 immutability 触发器与 `initial_state` 历史值 |
| `recovery_balance`（视图） | 本地重建视图 | 用本地 `requested_amount`/`requested_currency` 替代 `shipment_result.recoverable/currency`；**保留 `status='DISPUTE_SENT'` 过滤** | 只读视图；`security_invoker=true` 语义由本地 RLS 承担 |

### 6.2 空间与 RLS

- `dispute_case_tenant` 触发器不再反查 `audit_run`：目标库 space 只来自请求内已验证上下文（`set_config('audit.tenant')`），`dispute_case.space not null` 由应用写入 + RLS `with check` 双重约束；LEGACY 历史 space 原值复制，不重算。
- 7 张表全部 `force row level security` + `tenant_boundary` 策略；运行账号仅授予本库权限，无 `audit`/`identity`/`document` 库连接凭据（05-01 断言）。

### 6.3 源证据快照（每个案件冻结一次）

`dispute_case.source_snapshot`（jsonb）+ `source_snapshot_hash`（sha256 规范化文本），字段：

| 类别 | 字段 |
|---|---|
| 稳定收费身份 | `chargeLineId`、`statementNumber`、`externalLineId`、`identityStatus`、`sourceVersion` |
| 已发布计算 | `publishedRunId`、`runStatus`、`assessmentId`、`calculationState`、`quality`、`eligibility`、`difference`、`currency`、`chargeRevisionId`、`revision`、`feeCode`、`originalAmount` |
| 义务与确认 | `obligationKey`、`confirmedAmount`、`confirmedAt`、`confirmedBy`、`pendingAdjustment=false` |
| 交运/跟踪 | `shipmentId`、`trackingNormalized`、`trackingSnapshot` |
| 结果快照（LEGACY） | `recoverable`、`resultCurrency`、`claimFingerprint`、`evidenceDigest`（`shipment_result.body` 的 sha256，用于旧指纹核对与函件事实） |
| 准入许可 | `claimKey`、`guardToken`、`guardState`、`guardSourceVersion`、`acquiredAt`、`boundAt` |
| 迁移标记 | `origin`（`MIGRATED`/`RUNTIME`）、`migrationBatch`、`legacyInitialState` |

规则：运行期新建案的快照在本地事务内与 `confirmed_difference`/`case_allocation` 同事务写入；迁移行由只读导出生成；**快照只增不改**，`source_snapshot_hash` 用于双向对账；快照不是额度，额度仍由本地 `confirmed_difference`/`case_allocation` 计算（沿用 claim-admission §2）。

## 7. 双向数据对账设计（05-07 出口的可执行口径）

### 7.1 对账输入与运行阶段

- 输入：迁移窗口内从宿主库导出的**只读**基线（7 表全列 + `recovery_balance` 逐行 + 相关 `audit_event` 中案件事件）与目标库迁移后同口径导出；两侧均按 `space` 分组。
- 阶段：B 批建库后跑“空库→全量复制→对账”；C 批切写后跑“增量对账”；D 批跑“停写前后 + 回退演练”对账。对账脚本与输出放 `work/v3-microservices/`（Git 忽略），结论摘要进 `reports/v3-microservices/V3-05/`。

### 7.2 断言集合

| 方向 | 断言 |
|---|---|
| 行数 | 7 表逐表 `count(*)` 相等；`dispute_case` 按 `(case_source,status)`、`case_allocation` 按 `state`、`legacy_case_mapping` 按 `initial_state` 分组相等；`refund_entry` 正/负分流相等 |
| 金额 | `sum(claim_amount)`、`sum(requested_amount)`、`sum(confirmed_amount)`、`sum(case_allocation.amount)`（分 state）、`sum(carrier_decision.accepted/rejected)`、`sum(refund_entry.amount)`（正/负）逐 space 相等，`numeric(20,2)` 全等不比浮点 |
| 主键 | 源主键集合与目标主键集合**完全相等**（含 `dispute_case`/`case_allocation`/`confirmed_difference`/`refund_entry`/`carrier_decision` 的 UUID），保证 `source_claim_guard.bound_case_id/bound_allocation_id` 仍有效 |
| 摘要 | 每 space 对规范化元组排序后 `sha256`：`dispute_case(id,status,version,claim_amount,currency,case_source,tracking_snapshot)`、`case_allocation(id,case_id,difference_id,amount,state)`、`refund_entry(id,case_id,reference,amount,reversal_of)`、`legacy_case_mapping(case_id,original_status,original_version,initial_state)` |
| 业务守恒 | ①每案件 `sum(未释放 allocation) == claim_amount`（LEGACY `claim_amount` 为 0 且无 allocation 除外）；②每 `(charge_line,obligation)` `sum(RESERVED+REGISTERED) ≤ confirmed_amount`；③每收费行 `sum(confirmed_amount) ≥ sum(该行 allocation)`；④`paid == sum(refund_entry.amount)`；⑤`paid ≤ accepted`（有回执时）；⑥`remaining == accepted − paid` 与 `recovery_balance` 原值逐行相等；⑦`CLOSED` ⇒ `paid == accepted`；⑧`REGISTERED`（RELATION）⇒ 存在 `state='REGISTERED'` allocation；⑨`claim_registration.fingerprint` 在目标库无重复且 `case_id` 均存在 |
| 反向 | 目标库不得存在源基线之外的业务行（除迁移标记/快照列）；不得出现新 UUID 的 `confirmed_difference` 或 allocation；不得有 `amount` 差异 > 0 的行 |
| 跨域一致性 | 抽样（全量）核对 `confirmed_difference.charge_line_id`/`assessment_id` 在 audit 只读快照中存在且 `space` 一致；不一致者计入“不可映射收费身份”清单，**不得**用新 id 重建额度 |

### 7.3 失败处理

- 任一金额/主键/摘要断言不通过 → 停止迁移与切换，保留双侧导出与差异行清单，记录到报告，不进入 C/D。
- 不可映射收费身份（audit 侧无该 `charge_line`，或 `identity_status≠CONFIRMED`）：保留原 id 与原金额，标 `source_unresolved=true`；旧案只能继续走 LEGACY 核销（回执/到账/结案），不得新建关系案件、不得以新 assessment 重开额度。

## 8. 保守处理清单（未解决映射与行为差异，禁止静默改语义）

| # | 事实/差异 | 保守处理 | 需决策？ |
|---|---|---|---|
| C1 | 旧 `claim=coalesce(claim_amount, shipment_result.recoverable, 0)` 会**随复算结果动态变化**；拆库后无法 JOIN | 迁移时物化 `claim_amount`/`requested_amount`，之后冻结；符合 spec“旧案余额/币种精度不变” | 否（但须在 B 报告显式声明不再动态跟随） |
| C2 | `claim_registration` 指纹依赖 `shipment_result.body` | 只接受 audit 提供的 `claimFingerprint`（同算法已在 audit V2 生成列）；audit 不可达 → 拒绝登记（fail closed），不本地重算 | 否 |
| C3 | `recovery_balance` 仅覆盖 `DISPUTE_SENT` | 目标视图保留同一过滤；RELATION 案件不进入核销兼容视图（现状不变） | 否 |
| C4 | LEGACY USD 与 `confirmed_difference.currency in (CNY,USD)`；新关系案件代码限 CNY | 迁移保留原币种与原精度；不因拆分放宽任何新币种 | 否（扩展属 OPEN） |
| C5 | `confirmed_difference` 无 DB 不可变保护（仅代码不更新） | 目标库补 UPDATE/DELETE 拒绝触发器，不改变可见行为 | 否 |
| C6 | `dispute_case_tenant` 依赖 `audit_run` 反查 space | 目标库改由已验证上下文写入 + RLS check，历史 space 原样复制 | 否（技术实现） |
| C7 | `recovery/returnDraft` 不改状态、只写 `returned_reason` | 原样保留该语义；不得借机改成 RETURNED 状态 | 否 |
| C8 | `audit_event` 为 12 类混写；工作台事件流与告警读取宿主表 | dispute 建本地 `dispute_event`（同结构：actor/action/resource_id/detail/space/created_at）；宿主事件流在 C 批改为组合（或经 outbox 投影），不双写金额/状态 | 是（C 批页面口径） |
| C9 | 队列/工作台/运单详情 4 处直读 `dispute_case` | C 批由宿主组合（audit 结果 + dispute 案件只读查询）；期间保留只读兼容，不反向写 | 否（实现路径） |
| C10 | LEGACY 建案读 `audit_run.status`/`qualityIssues`/`recoverable` | B 批经 audit 结果快照契约；audit 不可达 → 建案失败并提示，不降级用陈旧数据 | 否 |
| C11 | 旧 `open()` 可对任意 COMPLETED run 建案，不校验收费身份 | 原样保留（LEGACY 无稳定收费身份）；但不得据此生成 `confirmed_difference`/allocation | 否 |
| C12 | 重算减少已确认/已登记差额、结案后新证据、LEGACY 多币种扩展、维护窗口/在线迁移 | 全部保持现语义，不新增自动动作；变更须先回 ADR/spec 决策 | **是（OPEN）** |
| C13 | `claim-admission` §2.1 文案“同一义务至多一个有效索赔键” | 澄清：有效键=状态 `ACTIVE/BOUND`；`RELEASED/EXPIRED` 后新尝试换新 `claimKey`，guard 行仍按 `(space,charge_line,obligation)` 唯一（实现事实，见 `ClaimGuardRepository.acquire`） | 否（文档澄清） |
| C14 | 批量登记 `DisputeService.approve` 逐票吞异常只回“登记失败” | 保留批量语义；C 批不得把单票失败升级为整批成功或静默 | 否 |

## 9. 05-01/03/07 设计出口

### 9.1 V3-05-01：独立模块/DB/迁移

- 模块：`services/dispute-service`（与 identity/document/audit 同构：Java 21、Spring Boot 锁定版本、JDBC/MyBatis、Thymeleaf 不需要、RabbitMQ 仅事件投影用）。独立 Flyway 历史：`V1__dispute_domain.sql`（7 表 + 视图 + 触发器 + RLS）、`V2__dispute_binding.sql`（快照列 + `dispute_event` + `claim_binding` 幂等键）。
- 数据：仅本库 7 表 + 视图 + 事件表；运行账号只连接 dispute 库；audit/identity/document 只能经签名信封内部接口访问（复用 V3-04 的 `EnvelopeVerifier` 语义），**不引入跨库 JDBC**。
- 宿主：B 批起 `Cases`/`RecoveryController` 保持兼容外壳但停止本地写；C 批切为远程 facade；D 批回收宿主运行账号对 7 表的写权限并可反证零写（对应 V3-04 未覆盖项⑥的收口）。
- 断言：迁移后 `runtime` 角色对 7 表有写权限仅在 dispute 库；宿主库对同名表只读（D）；`dispute-service` 启动不需 audit 库凭据。

### 9.2 V3-05-03：复用 04 准入的建案/送审时序

```text
页面 create ──▶ dispute: 生成 claimAttemptId → claimKey = sha256(space|line|obligation|attemptId)
             ├─▶ audit ClaimAdmission.acquire(claimKey, line, obligation, assessment, run, currency, difference, expectedSourceVersion)
             │      （audit 内：锁 charge_line → 读 source_version → 拒绝待调整 → 校验 RATED/VALID/ELIGIBLE/CONFIRMED/CNY/difference>0 → 写/复用 guard）
             ├─▶ dispute 本地事务：sourceVersion 一致 → confirmed_difference(按 line+obligation 幂等) → allocationLimit → 建案 + allocation(RESERVED) + snapshot + event
             └─▶ audit ClaimAdmission.bind(claimKey, caseId, allocationId) → BOUND
```

- 失败语义（与现状对齐，不放大额度）：`404` 来源不可见；`422/notEligible` 状态/资格/币种不符（保留原文案）；`409 held` 同义务已有生效许可或已绑定其他案件；`409 versionConflict` 源在获取后变化（要求重新确认资格）；`503` audit 不可达 → **不建案、不写 allocation**，返回可重试提示。
- 重试/幂等：同 `claimAttemptId` 重发 `acquire` 得到同一 guard（`CLAIM_RETRIED`）；响应丢失用 `query(claimKey)` 判定是否已 `ACTIVE/BOUND`；禁止换 key 绕过。本地以 `claim_binding(space, claim_key unique, case_id, allocation_id, state)` 保证同 key 只建一案，重试返回同一 `caseId`。
- 送审/登记：`submit` 复用“重新检查来源”的旧语义，改为对每个 allocation 调 `query(claimKey)`（状态须 `BOUND` 且 `sourceVersion` 未变）；`requireNoPendingAdjustment` 由 audit 在 acquire/bind 时保证，submit 只做状态复核。
- 取消/释放：`cancel` 时对每个 allocation 调 `release(claimKey, reason)`；`release` 失败（audit 不可达）不得假装成功——本地先取消并记 `release_pending`，由 outbox 重试，guard 侧 `BOUND` 不会自动过期（沿用 04-B 语义）。
- 登记后不再自动释放：`REGISTERED` allocation 不随结案/换 run 释放（沿用现状与 spec）。

### 9.3 V3-05-07：历史案件与旧占用迁移

- 迁移顺序：停写窗口 → 只读导出（7 表 + 视图 + 事件）→ 目标库空库迁移 → 对账（§7.2 全断言）→ 单写切换（dispute 写，宿主只读）→ 新旧读一致性抽查 → 回退演练（`dispute.remote.enabled=false` 或等价开关，保持旧读、禁止双写）。
- 在途状态：`PENDING_REVIEW/DISPUTE_SENT/DRAFT/RETURNED/APPROVED/REGISTERED/IN_PROGRESS/CLOSED/CANCELLED` 原样保留，`version` 原值保留（否则页面乐观锁立即失效）。
- 旧占用：`RESERVED/REGISTERED` allocation 原样保留且**不释放**；`source_claim_guard` 中 `BOUND` 行因主键不变继续有效，无需重建；`RELEASED` 历史的 guard 不复活。
- 币种/精度：`numeric(20,2)` 原值搬运，不重算、不四舍五入、不做 CNY 归一。
- 审计/原件引用：`audit_event` 中案件事件迁为 `dispute_event`（保留 `created_at` 与 `actor`，`resource_id` 不变），宿主事件流在 C 批组合；函件正文 `draft` 文本原样保留，原件（`source_document`）引用只在 LEGACY 证据摘要中保留摘要值，不复制字节。
- 不可映射收费身份：见 §7.3，保留原 id/金额并标记，旧案只能继续核销。
- 回退：新写后回退只保证“旧读可用 + 无双写”，回退期间新产生的案件在 dispute 库，前滚后继续可见；不以旧备份覆盖新事实（沿用 migration §6 与 V3-04 口径）。

## 10. 与文档的差异与缺口

| # | 事实 | 文档预期 | 最小方案 | 归属 |
|---|---|---|---|---|
| G1 | `recovery_balance` 依赖 audit 的 `shipment_result`，且只覆盖 `DISPUTE_SENT` | data-ownership §3 “迁移后视图在 dispute 库重建” | 物化 `requested_amount/requested_currency` 后重建，保留过滤 | 05-B |
| G2 | `confirmed_difference` 仅代码级不可变 | invariants 金额事实不变 | 目标库补触发器 | 05-B |
| G3 | audit→dispute 反向读 5 处（含 `AuditStore.requireCase`） | 文档只列 4 处 | C 批改宿主组合或 SettlementQuery | 05-C |
| G4 | 宿主 `audit_event` 混写案件事件，工作台/告警读取 | data-ownership §4 各域本地事件 | dispute 建 `dispute_event` + C 批组合/投影 | 05-B/C |
| G5 | `DisputeService.open` 不校验收费身份即可对任意 COMPLETED run 建案 | spec 要求“来源或身份不可确认时拒绝” | 该规则只对新 RELATION 建案生效；LEGACY 保持旧语义并在报告声明 | 05-B（声明）/05-C（页面提示） |
| G6 | `RecoveryRepository.returnDraft` 不改状态 | 状态机图未区分兼容路径 | 保留语义并在页面文案与文档标注“仅标记退回原因” | 05-C |
| G7 | `claim-admission` §2.1 措辞与 `acquire` 复用行为不完全一致 | 契约表述 | 本批澄清为“有效键=ACTIVE/BOUND” | 05-A（本文） |

无“必须改变金额/权限语义”的缺口；FIN 产品语义仍 OPEN，本批未改。

## 11. 退出条件核对与未执行项

| 出口要求（V3-05 plan A 行） | 本批结果 |
|---|---|
| 重核 FIN 协议、`CaseRepository`/`RecoveryRepository`/旧 `DisputeService`、视图/约束/状态/角色 | 完成（§1～§5） |
| 冻结历史映射与源证据快照、双向数据对账 | 完成设计（§6～§7），运行证据在 B/D 产生 |
| 05-01/03/07 设计出口 | 完成（§9） |
| 旧政策不变、未解决映射保守处理 | 完成（§8） |
| 代码/迁移/配置改动 | **无**（本批为纯文档） |

未执行（按授权与批次边界）：未启动服务/容器/数据库；未导出真实数据、未跑对账 SQL；未创建 `services/dispute-service`、未写任何迁移；未改宿主与页面；未 push/部署/外发/付费调用。以上属 V3-05-B 及之后。

## 12. 实际执行记录与 Git

- 只读命令：`git status --short --untracked-files=all`、`git branch --show-current`、`git log --oneline -5`（HEAD `85be2a6`，工作区干净）；`Get-ChildItem`/`Select-String`/`Grep` 提取 dispute 表与迁移归属（7 表 → V1/V2/V6/V9/V11/V12/V13/V19）、测试类计数（4 个案件/核销测试类各 1 个 `@Test` 场景方法）、`workspace.js` 调用点行号。
- 未改动任何 `.java`/`.sql`/POM/配置/脚本/测试。
- 本批改动文件（纯文档）：`docs/v3/evidence/V3-05-A-work-card.md`（新增）、`docs/v3/evidence/V3-05-A-report.md`（新增）、`docs/v3/ledger.md`、`docs/v3/decisions/ADR-003-financial-boundary.md`、`docs/v3/contracts/claim-admission.md`。
- 门禁：逐文件 `git add`，`git diff --cached --check`/`--stat` 通过后本地提交，不 push；证据目录 `reports/`/`work/` 仍由 Git 忽略。
- 下一步：V3-05-B（dispute 模块/独立迁移/同域事务/双 JVM 建案·回款·冲正与超时重试）。
