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
