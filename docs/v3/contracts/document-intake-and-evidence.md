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
