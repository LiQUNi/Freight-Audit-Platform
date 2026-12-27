# AuditCore 契约（audit 内部业务接口）

关联决策：[ADR-003](../decisions/ADR-003-financial-boundary.md)、[claim-admission](claim-admission.md)。状态：**C2 范围已实现（V3-04-C，2026-12-26）；C3/D 扩展见 §6**。实现见 `services/audit-service`（V2 迁移 + `/internal/audit/**`），宿主经 `auditremote` facade 调用。

## 1. 范围与数据 owner

audit 拥有：合同/费率（`tariff_version`、字段复核、`tariff_version_attachment`、`tariff_rate_mapping`）、数据集与输入修订、交运/收费/调整/重复复核、期望收费/评估/发现、`audit_run`/`shipment_result`、告警与 `audit_event`、FIN 守卫（V1）。document 拥有原件/候选正文与解析行；dispute 拥有案件、`confirmed_difference`、`case_allocation`。**audit 不读 dispute/document/identity 业务表**。

## 2. 传输与授权

- 调用方 → audit：`POST/GET/PUT/DELETE /internal/audit/**`，头 `X-Audit-Envelope`、`X-Audit-Signature`。
- 信封：`schemaVersion=1.0`、`callerService`、`operationId`、`actor`、`space{kind,id}`、`organizationRole`、`action`、`requestDigest`、`issuedAt/expiresAt`（≤20 s）、`nonce`；签名 `HMAC-SHA256(secret, caller|operation|actor|space|action|digest|issued|expires|nonce)`，**角色不参与签名**。
- 摘要：GET 为 `sha256("GET 路径")`，**查询串不参与**；写操作为请求体 UTF-8 字节 SHA-256（DELETE 空体为空串摘要）。
- audit 守卫顺序：签名与动作 → 摘要 → `identity.resolve(actor, kind, space, role, identityAction)` 复核 → 线程绑定 → RLS。任一失败关闭请求；不回退信封内角色。

## 3. 端点（C2 已实现）

| 端点 | 方法 | 信封动作 | identity 动作 |
|---|---|---|---|
| `/internal/audit/contracts` | GET / POST（草稿） | `AUDIT_CONTRACT_LIST` / `AUDIT_CONTRACT_DRAFT` | `AUDIT_READ` / `CONTRACT_DRAFT` |
| `/internal/audit/contracts/search` | GET | `AUDIT_CONTRACT_LIST` | `AUDIT_READ` |
| `/internal/audit/contracts/{id}` | GET | `AUDIT_CONTRACT_VIEW` | `AUDIT_READ` |
| `/internal/audit/contracts/{id}` | PUT（修订） | `AUDIT_CONTRACT_DRAFT` | `CONTRACT_DRAFT` |
| `…/{id}:submit|:approve|:return|:publish|:withdraw` | POST | `AUDIT_CONTRACT_SUBMIT/APPROVE/RETURN/PUBLISH/WITHDRAW` | `CONTRACT_DRAFT` / `CONTRACT_REVIEW` / `CONTRACT_PUBLISH` |
| `/internal/audit/contracts/{id}/reviews` | POST | `AUDIT_CONTRACT_REVIEW` | `CONTRACT_REVIEW` |
| `/internal/audit/contracts/{v}/status` | GET | `AUDIT_CONTRACT_VIEW` | `AUDIT_READ` |
| `/internal/audit/contracts/{v}/attachments[?sha256=]` | GET | `AUDIT_CONTRACT_VIEW` | `AUDIT_READ` |
| `/internal/audit/contracts/{v}/attachments` | POST（归属） | `AUDIT_CONTRACT_DRAFT` | `CONTRACT_DRAFT` |
| `/internal/audit/attachments/{a}`、`…/mappings` | GET | `AUDIT_CONTRACT_VIEW` | `AUDIT_READ` |
| `/internal/audit/attachments/{a}/mappings` | PUT | `AUDIT_CONTRACT_DRAFT` | `CONTRACT_DRAFT` |
| `/internal/audit/attachments/{a}/mappings/{field}` | DELETE | `AUDIT_CONTRACT_DRAFT` | `CONTRACT_DRAFT` |
| `/internal/audit/datasets` | GET / POST（导入） | `AUDIT_DATASET_LIST` / `AUDIT_DATASET_IMPORT` | `AUDIT_READ` / `RECONCILIATION_SUBMIT` |
| `/internal/audit/datasets/{id}` | GET | `AUDIT_DATASET_VIEW` | `AUDIT_READ` |
| `/internal/audit/runs` | GET | `AUDIT_RUN_LIST` | `AUDIT_READ` |
| `/internal/audit/runs/{id}/results[/page]` | GET | `AUDIT_RESULT_LIST` | `AUDIT_READ` |
| `/internal/audit/runs/{id}/results/{tracking}` | GET | `AUDIT_RESULT_VIEW` | `AUDIT_READ` |
| `/internal/audit/runs/{id}/queue` | POST | `AUDIT_QUEUE_READ` | `AUDIT_READ` |
| `/internal/audit/relations`、`…/contracts` | GET | `AUDIT_READ` | `AUDIT_READ` |
| `/internal/audit/bills`、`/bills/{id}` | GET | `AUDIT_BILL_LIST` / `AUDIT_BILL_VIEW` | `AUDIT_READ` |
| `/internal/audit/bills/{id}/lines` | PUT | `AUDIT_BILL_LINES` | `CANDIDATE_REVIEW` |

FIN 守卫端点见 [claim-admission](claim-admission.md) §2（V1 已实现，动作不变）。

## 4. 幂等与并发

- 数据集：`(space, kind, sha256)` 唯一；重复导入返回同一 ID。
- 附件归属：`(space, version_id, content_sha256)` 唯一；同内容上传复用既有附件，不新增归属行。
- 费率映射：`(space, attachment_id, field)` 主键 upsert，保存最近一次确认人/单元格；合同离开 `DRAFT/RETURNED/IN_REVIEW` 后只读（403）。
- 合同发布：同承运商/合同/路线/服务生效日期不得重叠（已发布版本存在即拒绝）；状态机与并发由行锁 + `ConcurrentModificationException` → 409 `VERSION_CONFLICT`。
- 结果读取：仅 `COMPLETED` run 可读，否则 409 `INVALID_STATE`；队列行不携带 `evidence`。

## 5. 错误语义（稳定码）

| HTTP | code | 触发 |
|---|---|---|
| 400 | `VALIDATION_FAILED` | 参数/字段非法、状态机不允许的显式校验 |
| 401 | `UNAUTHENTICATED` | 签名/摘要/信封字段不一致 |
| 403 | `ACTION_DENIED` | 动作、角色或租户复核拒绝；合同已发布后的映射改写 |
| 404 | `NOT_FOUND` | 记录不存在或跨租户不可见 |
| 409 | `INVALID_STATE` / `VERSION_CONFLICT` / `SOURCE_CONFLICT` | 未发布读取、并发改写、源事实保护（P0206/P0207） |
| 503 | `UNAVAILABLE` | 依赖（identity/document）不可达；宿主 facade 统一 `AUDIT_UNAVAILABLE` |

## 6. 信封与载荷示例

```json
{
  "schemaVersion": "1.0",
  "callerService": "legacy-host",
  "operationId": "3f2c1a4e-8b7d-4c21-9a55-0e7b2d9f6a10",
  "actor": "alice",
  "space": {"kind": "ORGANIZATION", "id": "org:7d2a9c"},
  "organizationRole": "LOGISTICS",
  "action": "AUDIT_CONTRACT_DRAFT",
  "requestDigest": "9b1e0f5c2d7a4c83b6e1f0a9d2c5b8e7f4a1d0c9b8e7f6a5d4c3b2a1f0e9d8c7",
  "issuedAt": "2026-12-27T02:00:00Z",
  "expiresAt": "2026-12-27T02:00:20Z",
  "nonce": "c4f8e2b1-5a9d-4f6e-8c3b-2d1a0f9e8d7c"
}
```

```json
{
  "attachment_id": "b7c1e2d3-4f5a-6b7c-8d9e-0f1a2b3c4d5e",
  "version_id": "0a1b2c3d-4e5f-6a7b-8c9d-0e1f2a3b4c5d"
}
```

## 7. 未迁入 C2 的边界（后续批次）

| 能力 | 现状 | 批次 |
|---|---|---|
| 账单原件/结构化语句上传、提取任务状态、候选页图/锚点 | C3 起：原件与页锚点由 document 提供；audit 只收 `bill_review(_line)` | C3 |
| 关系预览/确认、调整确认/排除、重复复核、复算/恢复/取消 | D 起：audit 内部入口（§8） | D |
| run 提交/dispatch/outbox/worker/恢复/引擎 | D 起：audit | D |
| 页面组合（`/shipments`、工作台、队列叠加案件状态） | C5：宿主读 audit 契约 + 本地案件 | C5 |

在 E 完成前，宿主仍保留本地写者（`audit.remote.enabled=false` 可完整回退）；E 批关闭旧写者后本契约成为唯一写入口。

## 8. D 批扩展（run 执行权威与账单确认，版本仍为 1.0 的增量路径）

所有路径均为 `/internal/audit/**`，签名信封 + identity 动作复核；audit 不可达→503，动作不符/撤权→403，业务冲突→409/400。

| 方法与路径 | 动作 | identity 动作 | 摘要口径 | 说明 |
|---|---|---|---|---|
| `POST /internal/audit/relations/preview` (multipart) | `RELATIONS_PREVIEW` | `AUDIT_READ` | `RELATIONS_PREVIEW\n{carrier}\n{contract}\n{warehouseSha}\n{billsSha}\n` 的 SHA-256 | 只预览，不写业务事实 |
| `POST /internal/audit/relations/confirm` (multipart) | `RELATIONS_CONFIRM` | `RECONCILIATION_SUBMIT` | 同上再加 `name` 与 `confirmation` | 确认后建输入/分块 run；原件经 document 保存 |
| `GET /internal/audit/relations/{input}/detail?offset&limit` | `RELATIONS_DETAIL` | `AUDIT_READ` | GET 路径（不含查询串） | 半批结果不可见 |
| `POST /internal/audit/relations/{input}/recalculate` | `RELATIONS_RECALCULATE` | `RECONCILIATION_SUBMIT` | 空体 SHA-256 | 同源输入复算，结果摘要须一致 |
| `GET /internal/audit/runs/{run}/status` | `RUN_STATUS` | `AUDIT_READ` | GET 路径 | 返回 run 状态/检查点/失败原因 |
| `POST /internal/audit/runs/{run}/resume` | `RUN_RESUME` | `RECONCILIATION_SUBMIT` | 空体 SHA-256 | 从 checkpoint 继续，不重复计价 |
| `POST /internal/audit/runs/{run}/cancel` | `RUN_CANCEL` | `RECONCILIATION_SUBMIT` | 空体 SHA-256 | 未发布半批结果 |
| `POST /internal/audit/adjustments/{id}/confirm` | `ADJUSTMENT_CONFIRM` | `RECONCILIATION_SUBMIT` | JSON 体 | 目标修订须同运单/同币种/`ORIGINAL`，净额不得为负 |
| `POST /internal/audit/adjustments/{id}/reject` | `ADJUSTMENT_REJECT` | `RECONCILIATION_SUBMIT` | JSON 体 | 排除理由必填 |
| `POST /internal/audit/duplicates/{revision}/review` | `DUPLICATE_REVIEW_DECIDE` | `DUPLICATE_REVIEW` | JSON 体 | `CONFIRMED/REJECTED` 与规范行 |
| `POST /internal/audit/bills/statements` (multipart) | `BILL_STATEMENT_UPLOAD` | `CANDIDATE_REVIEW` | `BILL_STATEMENT_UPLOAD\n{carrier}\n{contract}\n{fileSha}\n` 的 SHA-256 | CSV/XLSX 解析 + 账单快照 READY |
| `PUT /internal/audit/bills/{bill}/lines` | `AUDIT_BILL_LINES` | `CANDIDATE_REVIEW` | JSON 体 | 页/锚点只读 document；未选页须 ≥8 字人工依据 |
| `POST /internal/audit/bills/{bill}/confirm` | `BILL_CONFIRM_DECIDE` | `BILL_CONFIRM` | 空体 SHA-256 | 写收费事实 + 复用交运输入 + 触发复算 |
| `GET /internal/audit/bills/by-task/{task}` | `AUDIT_BILL_VIEW` | `AUDIT_READ` | GET 路径 | 任务对应账单快照 |
| `POST /internal/audit/dataset-runs` | `DATASET_RUN` | `RECONCILIATION_SUBMIT` | JSON 体 `{datasetId}` | 旧数据集 Spring Batch 兼容路径 |
| `POST /internal/audit/dataset-runs/{run}/restart` | `DATASET_RUN_RESTART` | `RECONCILIATION_SUBMIT` | 空体 SHA-256 | 仅 `FAILED` 可重启 |

multipart 摘要规范串以 `\n` 分隔并按顺序拼接各字段与文件 SHA-256（末尾保留 `\n`），宿主与 audit 必须完全一致；文件不落宿主磁盘。

D2/D4 约束：同 run 对同一收费行重复计价在发布前拒绝（不建全局唯一索引，兼容 04-B 多次评估快照）；补收/冲销确认要求目标修订完整（同运单、同币种、原始收费、净额非负）。
