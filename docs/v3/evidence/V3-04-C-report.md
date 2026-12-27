# V3-04-C 报告：audit 实际服务/DB/迁移与调用方切换

- 批次：V3-04-C（进行中）。分支 `v3/microservices`，base `1b9d597`，开工 HEAD `471d181`。
- 依据：V3-04 [intent](../phases/V3-04-audit/intent.md)/[spec](../phases/V3-04-audit/spec.md)/[plan](../phases/V3-04-audit/plan.md)、[V3-04-A 报告](V3-04-A-report.md)、[data-ownership](../data-ownership.md)、[ADR-003](../decisions/ADR-003-financial-boundary.md)、[claim-admission](../contracts/claim-admission.md)。

## 1. C1：audit 独立模式（V2 迁移）——已完成并通过测试

新增 `services/audit-service/src/main/resources/db/migration/V2__audit_domain.sql`（约 830 行），由宿主 V1～V37 中属于 audit 的表/函数/触发器合并裁剪：

- 业务表：`dataset`、`carrier`、`tariff_version`、`tariff_candidate_ref`（G2 本地快照）、`tariff_field_review`、`tariff_version_attachment`、`tariff_rate_mapping`、`parcel_input_revision`、`parcel_shipment`、`parcel_shipment_revision`、`carrier_statement`、`input_charge`、`charge_duplicate_review`、`expected_charge`、`charge_finding`、`bill_review`/`bill_review_line`（G1）、`shipment_result`、`audit_run_directory`/`audit_schedule_directory`、`audit_alert`（G6 加 FORCE RLS）、`reconciliation_resource_lock`；扩展 V1 的 `audit_run`/`charge_line`/`charge_revision`/`charge_assessment`/`charge_adjustment`，不改 V1 文件。
- 函数/触发器：`audit_reject_source_mutation`、`audit_parent_tenant`、`audit_sync_directory`、`audit_due_datasets`/`audit_open_runs`、`audit_charge_facts_immutable`、`audit_tariff_review_guard`（改读 `tariff_candidate_ref`）、`audit_candidate_usable`（G5 本地快照）、`audit_rate_mapping_guard`（只读归属表）、`audit_bill_candidate_guard`/`audit_bill_line_guard`（G5 本地复核表）、`audit_run_terminal_guard`、V35 整组（`audit_reconciliation_manifest`、`audit_lock_reconciliation_resources`、`audit_assert_reconciliation_writable`、`audit_reconciliation_source_resources`、`audit_reconciliation_source_guard`、`audit_reconciliation_manifest_guard`）与 11 表 × 3 源守卫触发器。
- G4：`parcel_shipment_revision`/`charge_revision` 不再有 `source_document` 外键，保留 `source_document_id`+`source_anchor`+`source_digest` 受控引用；`tariff_version`/`tariff_field_review` 不再有 `tariff_candidate` 外键；`bill_review` 的 `candidate_id`/`task_id`/`source_document_id` 为受控引用。
- 测试：`mvn -B -pl services/audit-service test` BUILD SUCCESS，19/19（schema 5 + claim 14）。

### 1.1 与宿主语义的显式差异（必须保留记录）

| # | 差异 | 原因 | 补偿 |
|---|---|---|---|
| D1 | `claim_key(jsonb)` 在 audit 库重建（同名同算法） | `shipment_result.claim_fingerprint` 生成列需要本地函数；纯哈希，不读 dispute 数据 | 05 迁移 dispute 时各自保留同名函数，不共享 |
| D2 | 不建宿主 `charge_assessment_once` 唯一索引 | 04-B 协议测试/复核路径允许同一 run 对同一收费行多次评估快照，宿主索引只在正式发布路径生效 | 由 run 发布逻辑（D 批）校验；报告 §3 跟踪 |
| D3 | `charge_assessment` 的 `unrated/matched/duplicate/eligible` CHECK 保留；测试夹具改用 `NEEDS_REVIEW` 表达“零差额不可索赔” | 宿主 CHECK 是真实业务不变量，不应为测试放宽 | 04-B 用例断言不变（仍要求 409 且 0 guard） |
| D4 | `charge_adjustment` 的 `kind` 允许 `ORIGINAL` 并由触发器从来源修订推导；去掉“CONFIRMED 必须有目标修订/交运”的 CHECK | 04-B 协议允许只登记来源修订+金额的待处理调整，确认时目标修订由复核流程补录 | 目标修订完整性由写入路径（C2 迁移的 `ParcelRelationImportService`）校验；报告 §3 跟踪 |
| D5 | `charge_adjustment.kind/currency/shipment_id` 允许列级 NULL，由 `audit_fill_adjustment_facts` 从来源修订补齐 | 04-B 客户端只提交来源修订与金额，不复制源事实 | 补齐后由 `charge_adjustment_kind_complete` 保证非空 |

## 2. C1 领域代码与内部 API（已完成，待门禁）

`services/audit-service` 新增 audit 本域代码（包 `com.example.freightaudit.audit.*`），源文件由宿主同源类迁移并按跨域边界裁剪：

- `security/`：`IdentityContext`（线程绑定已复核身份）、`TenantTransactions`（事务内 `set_config` 与 RLS）、`TenantDataSource`/`TenantDatabaseConfiguration`（连接期绑定，无浏览器会话）、`TenantAccess`（信封 + identity 复核后绑定；复算角色政策沿用 04-B）、`IdentityDirectory`（audit 调用方身份复核客户端，转发 `/internal/identity/verify`，拒绝 403、不可达 503）、`AccessDeniedException`、`UuidTypeHandler`、`MyBatisPersistenceConfiguration`（只扫描 `contract.mapper`）。
- `contract/`：`ContractRepository`（草稿/修订/送审/复核/退回/发布/撤回与 `tariff_field_review`）、`ContractTerms/ContractRows/ContractSearchQuery/ContractVersionRow/ContractFieldEvidence`、`CandidateEvidence`（页/段落证据改由 document 提供）、`TariffAttachmentRules`（附件映射一致性守卫，替代宿主对 `tariff_rate_attachment` 的直读）。
- `reconciliation/`：`BillCandidateRepository`（表名 `bill_review`/`bill_review_line`，候选页图移除）、`ParcelRelationRepository`、`Money`、`TrackingId`、`AuditResult`。
- `ingestion/`：`AuditStore`（数据集导入/去重、结果与 run 读取；`requireCase` 与 dispute 依赖删除）、`QueueRepository`（**G3**：去掉 `dispute_case`/`claim_registration` 连接，输出本域快照，案件状态由宿主组合）。
- `document/`：`RemoteDocumentClient` 与错误类型（audit→document 的唯一通道）；`web/ChineseLabels`（标签口径与宿主一致）。
- `web/`：`InternalAuditGuard`（签名 → 摘要 → identity 动作复核 → 线程绑定）、`InternalAuditContractController`（`GET /internal/audit/contracts[/search|/{id}]`、草稿/修订/送审/复核/退回/发布/撤回与字段复核）、`InternalAuditQueryController`（数据集列表/导入/读取、run 列表与结果、队列 page/summary/rows/legacy、账单列表/详情/行保存）。
- 资源：`mappers/ContractVersionQueryMapper.xml`；`application.properties` 增 `audit.authority.url`、`audit.authority.timeout-ms`、`audit.document.*`；pom 增 MyBatis starter。

### 2.1 与宿主路径的显式裁剪（记录原因与归属）

| 裁剪 | 原因 | 归属 |
|---|---|---|
| 不迁 `DocumentParser` 及其调用的候选/页图/段落写入（`ContractRepository.candidate*`、`BillCandidateRepository.candidateTask`、`TariffRateAttachmentRepository.storeRows/finish`、`BillStatement*`、`PrivacyMasker`） | 原件、解析、候选正文归 document（V3-02）；audit 不保存原件字节 | C3（ExtractionReady 幂等接收） |
| 不迁 `ParcelRelationImportService`、`AuditBatch`、`ReconciliationDispatch*/Outbox/Recovery/Rabbit`、`ParcelAuditEngine/ParcelRating/UpsAuditEngine` | 属 run 提交/执行/恢复，plan 归 D | D |
| 不迁 `WorkspaceRepository`、`AuditApplicationService`（页面） | 案件/工作台组合由宿主完成 | C5 |
| `QueueRepository` 删除 dispute 连接 | G3：audit 不读 dispute；`sent`/`case_state` 由宿主叠加 | C5 |
| `BillCandidateImportService.confirm`（写收费事实 + 触发复算） | 依赖 D 的 run 提交路径 | D |

### 2.2 C1 测试证据

`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B -pl services/audit-service test` → **BUILD SUCCESS，23/23**：

- `AuditSchemaTest` 5：新表 FORCE RLS、无 document/identity/dispute 表、无跨域外键、`source_digest` 保留。
- `ClaimAdmissionTest` 14：04-B FIN 准入与源变更保护反例（未回归）。
- `AuditContractApiTest` 4（本批新增，真实 HTTP + 真实 PostgreSQL + identity 复核桩）：合同草稿→送审→复核→发布全链路与重复发布状态机拒绝；信封动作不符 403、签名伪造 401 且无副作用；数据集 `(space,kind,sha256)` 幂等与跨租户 0 行；未发布 run 的队列读取 409 `INVALID_STATE`。
- 全量 `clean verify` 尚未重跑（C 批未完成，留到 C 出口）；宿主代码本批未改。

## 3. C2 宿主远程 facade（已完成并通过测试）

开关 `audit.remote.enabled`（默认 false）+ `audit.remote.base-url`（`AUDIT_SERVICE_URL`）；关闭时保留原宿主实现，开启时页面/REST 只经签名信封调用 audit，`audit` 不可达统一 503，禁止回退写宿主库。

### 3.1 宿主新增/改造

| 文件 | 变更 |
|---|---|
| `auditremote/AuditServiceClient` | 信封与摘要口径同 AUTH 契约（GET 摘要不含查询串、写操作覆盖请求体）；连接/响应 120 s 超时；未启用或未配置直接失败关闭 |
| `auditremote/AuditReplies`、`AuditUnavailableException`、`AuditDeniedException` | 2xx 原样转 JSON；5xx → 503 且保留 audit 中文原因；4xx 保留状态码（409 语义不变） |
| `web/ErrorAdvice` | 新增两类异常映射（503 / 原状态码） |
| `contract/TariffApplicationService` | 合同列表/搜索/证据/复核/草稿/修订/送审/复核/退回/发布/撤回远程分支 |
| `contract/TariffRateAttachmentService` | 远程模式下附件归属与映射写 audit（`attachmentIdForContent`、`attach`、`status`、`mappings`、`map`、`clear`）；原件/行/诊断仍只经 document |
| `ingestion/AuditApplicationService` | 数据集导入/读取/列表、run 列表、结果列表与分页远程分支 |
| `ingestion/BillCandidateImportService` | 账单候选列表/详情远程分支 |
| `ingestion/ParcelRelationImportService` | 关系输入与已发布合同列表远程分支 |
| `web/TariffController` | 返回类型改为 `Object` 以原样透传 JSON（形状不变） |

### 3.2 audit 侧新增接口

- `GET /internal/audit/runs/{id}/results/page`：与旧查询同排序/筛选，返回 `{rows,total,offset,limit}`，行不含 `evidence`。
- `GET /internal/audit/relations`、`GET /internal/audit/relations/contracts`：只读列表。
- `GET /internal/audit/contracts/{v}/status`、`GET|POST /internal/audit/contracts/{v}/attachments[?sha256=]`、`GET /internal/audit/attachments/{a}[/mappings]`、`PUT /internal/audit/attachments/{a}/mappings`、`DELETE …/mappings/{field}`：归属（`tariff_version_attachment`）+ 映射（`tariff_rate_mapping`）快照；合同离开 `DRAFT/RETURNED/IN_REVIEW` 后只读。
- `ApiExceptionHandler`：`EmptyResultDataAccessException` → 404；P0206/P0207 → 409 `SOURCE_CONFLICT`（与宿主旧语义一致）。
- 新契约 [audit-core](../contracts/audit-core.md) 1.0（C2 范围；C3/D 扩展边界见 §6）。

### 3.3 C2 证据

`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B -pl services/audit-service test` → **BUILD SUCCESS 27/27**：

- `AuditAttachmentApiTest` 4：附件归属同内容幂等（1 行）、未确认映射时复核 400 “请先在费率附件中确认栏目”、逐字段确认后可复核/发布、发布后映射改写/删除 403 且快照只读、错误动作信封 403 且 0 归属行；结果分页形状/筛选/跨租户 404；关系列表空集与错误动作 403。
- `AuditServiceClientTest`（宿主）3：GET/POST 摘要与签名重算一致、查询串不参与摘要、503/409 映射、未启用/未配置失败关闭且无本地回退。

全量 `clean verify` 结果见 §7。本批未启动真实多进程页面链路，页面级切换与复制对账留到 C4（本批只有开关默认关闭的 facade 与模块级证据）。

### 3.4 C2 显式未迁边界（避免误判为已完成）

| 仍走宿主/其他服务 | 原因 | 批次 |
|---|---|---|
| 关系预览/导入确认、调整确认/排除、重复复核、复算/恢复/取消 | 依赖 run 创建/执行与引擎（`ParcelRelationImportService`） | D |
| 账单原件/结构化语句上传、任务状态、账单行保存、账单确认 | 依赖 document 候选正文/页锚点与 run 提交 | C3/D |
| `/shipments/{run}/{tracking}` 详情页、工作台/队列页面叠加案件状态 | 需宿主组合 audit 只读数据与本地案件（G3/C5） | C5 |
| run 提交/重启、dispatch/outbox/worker/恢复 | 调度与执行权威迁移 | D |

## 4. C3 document 引用与候选投影（已完成并通过测试）

- audit 新增 `V3__document_candidate_projection.sql`：`audit_document_event_inbox`（eventId 主键、载荷摘要、FORCE RLS）与 `tariff_candidate_ref` 投影口径；不保存原件字节/模型原文。
- `document/DocumentEventInbox`：HMAC-SHA256 验签 → `TenantTransactions.recovery(space)` 内幂等插入 → 投影 `(space,id)`（`on conflict do nothing`）；同 eventId 不同摘要 409 `DUPLICATE_REQUEST`；未配置密钥 503。
- `web/InternalAuditDocumentController`：`POST /internal/document-events` 与 `POST /internal/audit/document-events` 共用验签/幂等；`GET /internal/audit/candidates/{id}/delivered`、`GET /internal/audit/candidates/source?sourceDocumentId=` 走签名信封与 identity 复核，只返回本租户已消费事件。
- 宿主 `DocumentEventInbox`：`audit.remote.enabled` 时原样转发（同签名）给 audit，成功/重复按 2xx 返回；audit 4xx 保留状态与 reasonCode，5xx/不可达映射 503 `AUDIT_UNAVAILABLE`；宿主不再写本地 inbox/投影。`delivered/sourceCandidate` 远程模式改查 audit，失败关闭。
- 宿主 `AuditServiceClient` 增 `documentEvent`（原始字节+签名透传）、`candidateDelivered`、`sourceCandidate`。

证据：`mvn -B -pl services/audit-service test` → 30/30（新增 `AuditDocumentEventTest` 3：幂等消费与投影、同 ID 不同载荷 409、投影使合同草稿可用且跨租户 404/不可见）；`mvn -B -pl legacy-host test -Dtest=DocumentEventForwardTest` → 3/3（签名透传、409/503 关闭、验签失败不转发）。

## 5. C4 复制对账与单写切换（已完成复制/对账演练）

范围决策：C4 复制/对账覆盖 audit 全部本域表；单写切换只对 C 批已迁写入口（合同/费率与附件归属映射、数据集、账单行保存与附件归属）生效，交运/收费/run 写入随 D 批迁移后再切换（否则会形成双写者）。剩余切换证据并入 E。

执行结果（2026-12-27，隔离容器 `audit-v3-04-c4-pg`，标签 `audit.scope=r4-isolated`，端口 55447，结束即删除）：

- 源库应用宿主 V1～V51 并写入同源样本；audit 库应用 V1～V4；按共同列（排除生成列）复制 15 张 audit 本域表。
- 对账通过：逐表行数一致；`charge_revision` 合计 69.60、`charge_assessment` 合计 12.34、`expected_charge` 合计 72.96 两侧相等；`charge_revision` 有序摘要 `3fc1fd228d06db5a7a7eb8e3fad3fba4` 相等；audit 库无 dispute/document/identity 域表（0）。
- 证据：`reports/v3-microservices/V3-04/C4/20261227T045104Z/reconciliation.json`；脚本 `work/v3-microservices/D/c4-drill.ps1`。
- 单写切换：宿主写入口在 `audit.remote.enabled=true` 时只经签名信封调用 audit（C2/C5/D 的 facade 与测试证明失败关闭、不回退写宿主库）；默认开关与停旧写者、切换后回退演练归 E。

## 6. C5 页面组合（已完成并通过单元测试）

- `QueueComposer`：audit 只提供结果快照；宿主同请求内读取 `dispute_case`/`claim_registration`（`k.case_id=c.id`）叠加 `sent/case_state/revision`，重算 `eligible/bulk/urgency/review_state/state`；`state`/`scope=pending` 等依赖案件的筛选不下推 audit，取有界页后在宿主过滤（响应增 `caseFiltered=true`，属显式有界语义）；audit 不可达直接抛 503，禁止返回不带案件叠加的陈旧页面。
- `WorkspaceApplicationService`：远程模式下 home/`/api/workspace` 的数据集、run 列表与 dataset 正文改由 audit 提供；queue page/summary/legacy/export/bulk 走组合层。
- `AuditApplicationService.detail`：远程模式从 audit 读取结果，本地按 `run_id+tracking_id` 读案件、按 `claim_key(result)` 读登记判断 `prior`；其余渲染口径不变。

证据：`QueueComposerTest` 3/3（sent 叠加与重算、案件相关筛选本地过滤且不下推、audit 503 关闭）。

## 7. 全量验证与待闭合风险

`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B clean verify '-Daudit.testcontainers=true'` → **BUILD SUCCESS**（源码 496 文件，tree `e94ec4c0da119808d28567700f9be35afed5e489efc29fa79a943a81d8d4fe6d`；证据 `reports/v3-microservices/V3-04/C/20261227T034022Z/`）。分母：legacy-host 195（跳过 8，含 Holdout 1）、document 33、identity 14、audit 27、gateway 5，合计 274；失败 0。

- `ApplicationFlowTest` 需 `-Daudit.testcontainers=true`（或历史 `work/pg-password.txt` 指向的隔离 PG 运行中）；本轮使用一次性容器，未触碰 8086/8087 与历史预览容器。
- 未运行：真实 identity→gateway→audit 多进程页面链路（C 批页面级切换由 C4/C5 证据承接）。
- D2/D4 的写入路径校验必须在 D 批迁移 `ParcelRelationImportService`/`BillCandidateImportService.confirm` 时补上并由测试断言。
- `shipment_result` 的 `space` 允许由触发器推导，需在 D 批写入路径显式提供，避免隐式依赖。
- 宿主在 `audit.remote.enabled=true` 下尚未覆盖详情/工作台页面（C5）；在 C3～C5、D 完成前不得把开关作为默认生产配置。
- 宿主仍保留旧实现（回退开关），E 批停用旧写者后才算迁移完成。
