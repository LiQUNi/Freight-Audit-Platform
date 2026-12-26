# DocumentReceipt / EvidenceRead 契约

Owner：document。Consumer：页面 facade、audit（证据读取）。阶段：02 实现；V3-01 只有本地适配。依据：[架构](../architecture.md) §3、[data-ownership](../data-ownership.md) §6。

## 1. 操作

| 操作 | 方法/路径（02 拟定） | 语义 |
|---|---|---|
| 受理原件 | `POST /internal/documents/receipts`（流式单件） | 保存不可变原件 + 持久任务；重复同内容返回同任务 |
| 受理图片组 | `POST /internal/documents/receipts:images`（1～10 件有序） | 每张为独立原件；组身份由 `kind + 各件 sha/filename` 派生 |
| 任务状态 | `GET /internal/documents/tasks/{taskId}` | 真实状态/进度/诊断/候选引用 |
| 最近任务 | `GET /internal/documents/tasks?limit=10` | 页面列表（稳定排序） |
| 取消 | `POST /internal/documents/tasks/{taskId}:cancel` | 排队直接取消；运行中置取消请求 |
| 证据列表 | `GET /internal/documents/candidates/{candidateId}/pages|blocks` | 页/段落元数据 |
| 证据图片 | `GET .../pages/{n}/image`、`.../blocks/{n}/image` | 单页/单块 PNG |
| 原件读取 | `GET /internal/documents/candidates/{candidateId}/original` | 候选对应不可变原件字节 |

所有操作先过 [Identity/ActionVerification](identity-action-verification.md)，再按资源 space 做本地资源授权；下载不返回任意文件路径。

## 2. 受理请求与响应

```json
{
  "schemaVersion": "1.0",
  "operationId": "…", "idempotencyKey": "…",
  "kind": "CONTRACT_PDF",
  "filename": "contract.pdf",
  "mediaType": "application/pdf",
  "size": 345678,
  "sha256": "6b1e…",
  "context": {"carrier": "CN", "contract": "CN-2026", "statement": "S-001"}
}
```

`kind ∈ {CONTRACT_PDF, CONTRACT_DOCX, CONTRACT_IMAGE, BILL_PDF, BILL_IMAGE}`；`context` 仅账单使用，作为回执快照（人工复核字段另存 audit）。

响应（与现页面字段一致，保留旧 URL 作为 facade 结果）：

```json
{
  "taskId": "1f3a…", "id": "c8d1…",
  "kind": "CONTRACT_PDF", "status": "QUEUED",
  "progressDone": 0, "progressTotal": 0, "attempts": 0,
  "sourceUrl": "/api/documents/2b7c…/source",
  "pagesUrl": "/api/tariffs/candidates/c8d1…/pages",
  "blocksUrl": "",
  "warning": "已进入处理队列，完成后自动载入页图/段落；可在本页取消。"
}
```

状态：`QUEUED → RUNNING → READY|FAILED`；`CANCELLED` 不产生候选；`READY` 必须伴随真实 `candidateId`（拆分后由交接状态另行表达）。

## 3. 现有资源预算（必须保持）

| 限制 | 值 |
|---|---|
| 单件 | 20 MiB；图片单张 10 MiB、组 ≤50 MiB、≤10 张 |
| 空间 | 未确认文档 ≤100；排队+处理中 ≤3；原件总量 ≤1 GiB |
| 实例 | 原件总量 ≤10 GiB；平台处理队列 ≤20 |
| 图片类型 | 仅 PNG/JPEG（按头字节），扩展名不参与信任 |

诊断码与中文提示保持现文案（`PAGE_LIMIT`、`PIXEL_LIMIT`、`ENCRYPTED_PDF`、`MACRO_DOCUMENT`、`FORMULA_CELL`、`ARCHIVE_LIMIT`、`AUTHORIZATION_REVOKED` 等）。

## 4. 幂等与错误

- 幂等键：`space + kind + sha256`（图片组为组 sha）；状态在 `QUEUED/RUNNING/READY` 时返回同一任务，不重复存原件、不重复扣额度。
- 错误：`VALIDATION_FAILED`(400)、`FILE_LIMIT`(413)、`RESOURCE_NOT_FOUND`(404，跨租户不泄露)、`ACTION_REVOKED`(403)、`QUEUE_FULL`(503)、`IDENTITY_UNAVAILABLE`(503)、`DUPLICATE_REQUEST`(409，同键不同内容)。
- 取消与完成竞态：取消请求先到 → 无候选；完成先提交 → 取消失败回 400；两者都不产生半份候选。

## 5. 证据读取与下载授权

- 每次下载重新验证 actor/space 与动作；跨租户按 404 处理（现状行为）。
- 响应头保持 `X-Content-Type-Options: nosniff`、`Cache-Control: no-store`；文件名清洗后输出。
- 原件字节必须与上传字节逐字节一致；候选页图/块图按页序/块序返回；≤2 MiB 旧原件可同步返回，较大流式。
- 原件默认保留在 PostgreSQL；对象存储需独立决策（本阶段不做）。

## 6. V3-01 本地映射（已实现，行为不变）

| 契约 | 本地端口 | 适配实现 | 现有实现 |
|---|---|---|---|
| 受理/状态/取消 | `DocumentIntake.receive/receiveImages/status/recent/cancel` | `LocalDocumentIntake` | `DocumentTaskService` |
| 证据 | `ExtractionEvidence.pages/blocks/requirePage/requireBlock/pageImage/blockImage/candidateOriginal/copySource/smallOriginal` | `LocalExtractionEvidence` | `ContractRepository`、`SourceDocuments`、`DocumentTaskRepository` |

反例证据：同内容重复上传返回同任务；跨租户证据读取 404；交接失败任务 FAILED 且无候选；撤权上传者任务 CANCELLED/AUTHORIZATION_REVOKED（见 [B 报告](../evidence/V3-01-B-report.md)）。

## 7. 拆出 document 后的已知缺口

1. 任务 READY 与候选可见不再同事务：必须维护 `PENDING/DELIVERED/FAILED` 交接状态与幂等映射（[extraction-review-import](extraction-review-import.md)），不允许 READY 无候选。
2. 旧 `extraction`/`source_document` 兼容读取（invoice 旧路径）只经 EvidenceRead；audit 不再直连 document 表。
3. `ParcelRelationRepository.sourceDocument(...)` 的交运/账单 CSV 原件写入改走 receipt 契约的 `storeOriginal` 变体（02-C 落实），不保留跨域直写。
4. 配额：`audit_quota_day` 与 Redis 共享计数随模型调用点归 document，过渡期不得双写或重置 epoch。

## 8. 同步提取与提取读取（02-C 实现）

| 端点 | 请求摘要 | 响应 |
|---|---|---|
| `POST /internal/documents/contract-extractions`（JSON `{text}`） | `sha256("CONTRACT_TEXT\n"+text)` | 旧 `/api/tariffs/extract` 同形：`id`/`fields`/`processingStatus`/`pagesUrl`/`sourceUrl`/`warning` |
| `POST /internal/documents/contract-extractions:file`（multipart，≤2 MiB PDF） | 原件 SHA-256 | 同上（PDF 有页图时 `pagesUrl` 非空） |
| `POST /internal/documents/bill-extractions[:file]` | `sha256("BILL_TEXT\n"+text)` / 原件 SHA-256 | 旧 `extract` 同形：`extracted_data`/`math_verification`/`privacy_stats`/`extraction_id` |
| `GET /internal/documents/extractions?limit=10`、`/{id}`、`/{id}/original` | `sha256("METHOD 路径含查询串")` | 提取历史/正文与状态/原件字节 |

- 动作均为 `DOCUMENT_EXTRACT`（写）或 `DOCUMENT_STATUS`/`DOCUMENT_DOWNLOAD`（读），需要合法签名信封；角色由信封复核，入口级更细的角色检查仍在宿主 `@PreAuthorize`。
- 原件字节：同步合同候选写入 `tariff_candidate.source_bytes` 并建 `source_document(candidate_id, content=null)`，下载按候选流式返回（沿用“跨旧表字节回落”，不复制第二份原件）。
- 交接：同步候选与 `document_outbox` 同事务，提交后立即交付一次；`document_outbox` 是跨空间发布队列，V3 迁移取消 `FORCE` 使 definer 发布器可在 runtime 角色下读取并推进 `DELIVERED/FAILED`，runtime 直连仍只看到本空间行。
- 未走此路径：账单 CSV/XLSX 数据集解析仍留宿主至 04（见 [C 报告](../evidence/V3-02-C-report.md) §3 与台账风险）；费率附件已在 02-D 迁入本契约 §9。

## 9. 费率附件上传、解析与读取（02-D 实现）

| 端点 | 请求摘要 | 响应 |
|---|---|---|
| `POST /internal/documents/rate-attachments`（multipart `file`，≤20 MiB XLSX） | 原件 SHA-256 | 附件摘要：`id`/`source_document_id`/`sha256`/`filename`/`byte_size`/`sheets`/`row_count`/`diagnostic`/`uploaded_by`/`created_at` |
| `POST /internal/documents/rate-attachments:summaries`（JSON `{ids}`，1～20 个） | `sha256("RATE_ATTACHMENT_IDS\n"+逗号连接的 id)` | 按请求顺序排列的摘要列表；不属于本空间的 id 直接省略（不泄漏存在性） |
| `GET /internal/documents/rate-attachments/{id}` | `sha256("GET 路径含查询串")` | 单个附件摘要 |
| `GET /internal/documents/rate-attachments/{id}/rows?sheet=&offset=&limit=` | 同上 | `sheets`/`diagnostic`/`sheet`/`offset`/`total`/`rows`（`row_no` 与 `cells` JSON 文本，行不可变） |
| `GET /internal/documents/rate-attachments/{id}/source` | 同上 | 原件字节流（`no-store`、`nosniff`、`Content-Disposition: attachment`） |

- 动作：上传 `DOCUMENT_EXTRACT`；摘要/行 `DOCUMENT_STATUS`；原件 `DOCUMENT_DOWNLOAD`。一次上传=一次签名请求，不接受分片或续传。
- 数据归属：`source_document(kind='RATE_ATTACHMENT')`、`tariff_rate_attachment`、`tariff_rate_row` 归 document；`tariff_version_attachment`（合同版本归属）与 `tariff_rate_mapping`（人工确认快照）归 audit，本库不再保存 `version_id`（document V4）。
- 去重：document 内同内容原件只保存一次（`space+sha256`）；同一合同版本的“同工作簿只收一次”改由 audit 归属表的唯一键 `(space,version_id,content_sha256)` 完成，比旧“仅完整工作簿去重”更严（已登记于 [D 报告](../evidence/V3-02-D-report.md)）。
- 错误：非 XLSX/空文件/超 20 MiB/非 ZIP 头 → 400 且不落任何事实；解析诊断（如 `FORMULA_CELL`/`MACRO_DOCUMENT`/`EXTERNAL_LINK`）随附件保存并提供 `warning`；document 不可达 → 宿主 503，且不写归属行与映射。
- 校验：映射确认前宿主经 `DOCUMENT_STATUS` 读取所选行单元格文本；单元格不可解释为该字段时 400 并指出工作表/行/列。发布与复核门槛（`RateAttachmentGate`）在请求内读取一次摘要判定可用性，映射一致性仍在宿主事务内校验；该跨域读不放入业务长事务。
