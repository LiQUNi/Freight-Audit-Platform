# ExtractionResult / ReviewImport 契约

Owner：document（提取事实）→ audit 宿主（人工复核与正式事实）。阶段：02。V3-01 只有本地端口与同事务适配，**不宣称远程可保持原子性**。

## 1. 事实分工

- document 产生不可变 `extraction`：原件 SHA、解析器/模型版本、页/块/表格证据、原始候选字段、失败诊断与预算指标。
- audit 保存人工复核、确认与正式事实（合同草稿/发布、账单收费事实），引用 `extractionId + sourceSha256 + candidateId`，不得回写候选。
- 任务完成（MQ/任务状态）≠ 人工确认 ≠ 正式入批。

## 2. ExtractionReady 事件（schema 1.0）

```json
{
  "eventId": "3d9e…", "eventType": "ExtractionReady", "schemaVersion": "1.0",
  "producer": "document", "occurredAt": "2026-12-26T06:12:00Z",
  "aggregateId": "aa71…", "aggregateVersion": 1,
  "space": "org:7d2a…", "correlationId": "9f0c…", "causationId": "1f3a…",
  "payload": {
    "extractionId": "aa71…",
    "taskId": "1f3a…",
    "kind": "CONTRACT_PDF",
    "sourceDocumentId": "2b7c…",
    "sourceSha256": "6b1e…",
    "parser": "pdfbox", "parserVersion": "3.0.6", "model": null, "modelVersion": null,
    "parseStatus": "READY",
    "metrics": {"pages": 1, "ocrPages": 0, "millis": 812},
    "candidate": {"candidateId": "c8d1…", "sourceKind": "PDF", "immutable": true},
    "evidence": {"pages": [{"number": 1, "width": 1654, "height": 2339, "method": "TEXT"}]}
  }
}
```

规则：事件只描述已提交事实；`space` 必须与受信事件源、资源归属一致；载荷不携带原件字节、模型原文或完整合同；消费者未知字段忽略、未知枚举保留并告警。

## 3. ReviewImport 命令（schema 1.0）

```json
{
  "schemaVersion": "1.0",
  "operationId": "61b0…",
  "idempotencyKey": "review:bill:7ac2…:v3",
  "actor": "alice",
  "space": "org:7d2a…",
  "action": "CANDIDATE_REVIEW",
  "candidate": {"candidateId": "c8d1…", "extractionId": "aa71…", "sourceSha256": "6b1e…", "expectedCandidateVersion": 1},
  "target": {"type": "BILL", "id": "7ac2…"},
  "review": {
    "carrier": "CN", "contract": "CN-2026", "statement": "S-001",
    "lines": [{"number": 1, "externalLineId": "1", "tracking": "1Z999", "fee": "BASE",
               "kind": "ORIGINAL", "grams": 500, "amount": "30.00", "page": 1, "anchors": []}]
  }
}
```

金额为十进制字符串；`kind ∈ {ORIGINAL, SUPPLEMENT, CREDIT}`；补收/冲销必须引用原行；每行必须有原件锚点或 ≥8 字人工依据（现校验保持）。确认结果只产生审核候选/草稿，不发布、不自动入批。

## 4. 幂等、映射与旧 ID 兼容

| 项 | 规则 |
|---|---|
| 幂等范围 | `tenant + action + caller + idempotencyKey`；保存规范化请求摘要与结果引用 |
| 重复交付 | 同 `eventId` 或同 `candidateId+extractionId` 重复到达 → 返回已存在结果，不重复建候选/扣额度 |
| 不同内容同 key | 409 `DUPLICATE_REQUEST` |
| 旧 ID | 保留 `legacyCandidateId`、`legacyTaskId`、`sourceDocumentId`、`billId` 映射；旧 URL 在映射存在后才指向可读页面，禁止虚构 candidateId |
| 顺序 | 按 `aggregateId/aggregateVersion` 检测；乱序旧版本丢弃并告警，不覆盖新版本 |
| 未知/恶意事件 | 进隔离/死信，可诊断，重放需审批范围与审计 |

## 5. 交接状态机（拆分后必需）

```
document 任务:  QUEUED → RUNNING → PARSED(READY) ──handoff──> DELIVERED
                                          └──失败/超时──> HANDOFF_FAILED（可重试）
audit 接收:     inbox(eventId) → 本地候选投影 → CONSUMED
```

- 任务 READY 只表示解析成功；`handoffStatus` 单独暴露 `PENDING/DELIVERED/FAILED`，页面在 `DELIVERED` 前不得显示可确认候选。
- `DELIVERED` 前允许重试同一 extraction，不重做已成功解析、不重复扣模型额度。
- 交接失败可诊断但不伪造完成；取消与完成竞争以任务版本判定。

## 6. V3-01 本地映射

| 契约 | 本地端口 | 适配 | 现有实现 |
|---|---|---|---|
| 候选交接 | `CandidateHandoff.contractFromPdf/Image/Docx`、`billFromPdf/Image` | `LocalCandidateHandoff` | `ContractRepository.candidate*Task`、`BillCandidateRepository.candidateTask` |
| 人工确认 | `CandidateConfirmation.confirmContractCandidate`、`confirmBill` | `LocalCandidateConfirmation` | `ContractRepository.draft`、`BillCandidateImportService.confirm` |

当前仍在同一事务（`DocumentTaskRepository.finish`）；正例：候选与任务状态同事务；反例：撤销 `tariff_candidate` 写权限后任务 FAILED、且不存在 READY 却无候选的任务（见 [B 报告](../evidence/V3-01-B-report.md)）。这是本地事实，不证明跨服务原子性。

## 6.1 02-B 远程交接实现

- document：`document_outbox` 与候选同事务写入（`handoff_status=PENDING`）；`DocumentEventPublisher` 轮询 `document_outbox_pending`，以 HMAC 签名的 HTTP `POST /internal/document-events` 交付宿主；宿主确认（`CONSUMED`/`DUPLICATE`）后调用 `document_outbox_delivered` 推进 `DELIVERED`，失败调用 `document_outbox_failed` 记 `FAILED`+`handoff_attempts` 并重试（迁移 `services/document-service/.../V2__document_handoff_delivery.sql`）。
- 宿主：`document_event_inbox`（`legacy-host` V50）以 `eventId` 主键幂等；同 `eventId` 不同载荷 409 `DUPLICATE_REQUEST`；`delivered(space,candidateId)` 与 `sourceCandidate(space,sourceDocumentId)` 构成旧 URL 的可见性映射。
- 配置：`DOCUMENT_HOST_URL`/`DOCUMENT_HANDOFF_ENABLED`/`DOCUMENT_HANDOFF_MS`；未配置时保持 `PENDING`（A 的默认行为）。

## 6.2 02-C 同步提取与宿主候选投影

- 迁移范围：`POST /api/tariffs/extract`（粘贴条款）、`POST /api/tariffs/extract-file`（≤2 MiB 合同 PDF）、`POST /api/extract`/`/extract`（旧账单文本/PDF）的**脱敏、受限解析、模型调用**与不可变候选/`extraction` 写入迁入 document；人工字段修正、证据确认、合同复核发布、数据集入库与收费确认仍归宿主（业务映射不改）。
- document：合同文本/PDF 经 `POST /internal/documents/contract-extractions[:file]` 生成 `tariff_candidate`（`purpose=CONTRACT`，`model`/`prompt_version` 记录实际口径，`source_bytes` 保留原件，`source_document` 关联且 `content=null` 以沿用“候选字节回落”）并同事务写 `document_outbox`；提交后立即交付一次，失败保留 `FAILED` 重试，**重试不重做模型调用**。账单经 `POST /internal/documents/bill-extractions[:file]` 写 `extraction`（`EXTRACTING→VALIDATED/QUARANTINED/FAILED`，最多 3 次校验尝试），`GET /internal/documents/extractions/{id}`、`.../original` 供宿主页面代理。
- 宿主候选投影：`DocumentEventInbox` 消费事件后按 `candidateId` 写只读投影行（`tariff_candidate`，`model='document'`、`prompt_version='handoff-1'`、`masked_source=''`、`prediction='{}'`、`parse_status`/`source_kind`/`purpose` 来自事件），使 `tariff_version.candidate_id`、字段复核与证据门槛沿用原外键与触发器；投影只由 inbox 写入，内容与页图/块仍以 document 为权威（`CandidateEvidence` 远程读取）。
- 配额/隐私：额度唯一权威仍是宿主 `audit_quota_day` + 共享 Redis 计数；每次用户动作在 facade 扣减一次，共享模式不可用时在远程调用与模型调用之前拒绝；document 不写配额表、不初始化 epoch，模型密钥缺失时返回 503“请人工录入”。

## 6.3 02-D 费率附件归属与复核/发布门槛

- 归属：附件原件、解析行与诊断归 document（`POST/GET /internal/documents/rate-attachments*`，见 [document-intake-and-evidence](document-intake-and-evidence.md) §9）；合同版本归属 `tariff_version_attachment(space,version_id,attachment_id,content_sha256)` 与人工映射快照 `tariff_rate_mapping` 归 audit（本阶段仍在过渡宿主），document 不再保存 `version_id`。
- 宿主写入口：上传只写归属行与映射快照。远程模式下上传前先在归属表按 `(space,version_id,content_sha256)` 判幂等，命中即用 document 摘要返回；document 失败（503/5xx）不写归属与映射。旧“仅完整工作簿去重”被更严的全内容唯一键取代，属有意收紧。
- 门槛：合同提交后，`RateAttachmentGate` 在宿主事务内读取归属与映射快照，并按请求内一次 `DOCUMENT_STATUS` 摘要判定“是否存在可用（`diagnostic=''`）附件”；无归属行=无门槛（沿用旧行为），有归属但无可用附件=不拦截（与旧“仅完整工作簿参与门槛”一致），可用附件存在时必须每个必填字段有且仅有一个一致值，否则复核/发布被拒（文案与 08 一致）。跨域读有一次内部 HTTP，未放入业务长事务。
- 迁移：宿主 V51 建归属表并按空间回填历史附件、改写 `audit_rate_mapping_guard()` 只依赖归属与合同状态、按引用目标删除附件表到 `tariff_version` 的外键与去重索引并删除 `version_id`、删除映射到 `tariff_rate_row` 的复合外键（写入时经 document 读取校验行与租户，行不可变）；document V4 删除 `version_id` 列与按版本去重索引。复制/对账、在途任务收口、单写切换与新写后回退见 [D 报告](../evidence/V3-02-D-report.md)。
- 剩余写者：账单/交运 CSV 与 XLSX 数据集解析、`source_document` 对应写入仍留宿主至 04（登记于台账风险），本契约不宣称其已迁移。

## 7. 契约测试计划（02-B）

| 用例 | 期望 |
|---|---|
| 正常交付 | task READY 且候选可见；金额/证据/锚点与 00 一致 |
| 重复交付/重复确认 | 同结果，无第二份候选/收费事实 |
| 交付失败（消费者不可用） | 不产生确认入口；保留 extraction；可重试 |
| 响应丢失 | 同 key 查询结果，不重复扣额度 |
| 撤权/版本冲突 | 拒绝，无正式事实 |
| 乱序/未知 schema | 隔离可诊断 |
| N/N-1 | 新增字段可忽略；枚举新增按 UNKNOWN 保留 |
