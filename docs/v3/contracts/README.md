# V3 内部契约目录（V3-01-C 冻结方向）

状态：V3-01-C 设计交付。**不是已上线 API，也没有远程实现**。V3-01 只有同进程本地适配（[boundary](../../../legacy-host/src/main/java/com/example/freightaudit/boundary/) + [V3-01-B 报告](../evidence/V3-01-B-report.md)）；远程端点、服务身份、部署拓扑在 02 起的阶段实现并另出证据。契约冻结不等于 AUTH/FIN 产品语义获批。

## 1. 通用规则

| 项 | 规则 |
|---|---|
| 信封字段 | `operationId`、`idempotencyKey`、`actor`、`space`、`correlationId`、`causationId`（事件）、`schemaVersion`、`occurredAt`；命令与查询都带，缺失即 400 |
| 身份 | `actor/space` 只能来自 authority 验证结果（见 [identity](identity-action-verification.md)）；服务令牌只证明调用方服务，不代办任意租户 |
| 金额与单位 | 十进制字符串 + `currency`（`CNY`/`USD`）；重量克、尺寸厘米、日期 `YYYY-MM-DD`、时间 UTC ISO-8601；禁止 JSON number/double 承载金额 |
| 幂等 | 范围 = `tenant + action + caller + idempotencyKey`；保存规范化请求摘要、状态、结果引用；同 key 同内容返回同结果，同 key 不同内容返回 `DUPLICATE_REQUEST`(409)；超时用原 key 查询/重试 |
| 并发 | 首次请求用数据库唯一性收敛；版本冲突 409；不做“读后写”式资格判断 |
| 错误 | 稳定 `code` + 中文 `message` + `correlationId` + `retryable`；区分 `IDENTITY_UNAVAILABLE`(503)、`ACTION_REVOKED`(403)、`RESOURCE_NOT_FOUND`(404)、`VERSION_CONFLICT`(409)、`SOURCE_CONFLICT`(409)、`VALIDATION_FAILED`(400)、`DEPENDENCY_UNAVAILABLE`(503) |
| 超时/重试 | 每个外呼有连接/响应/总时限；仅幂等命令有界重试；数据库写事务不包住模型/OCR/远程等待 |
| 载荷限制 | 不传密码/会话/模型原文/完整合同/原件字节；引用式载荷需 owner 受控读取 + 大小上限 + 摘要校验 |

## 2. 契约清单

| 文件 | 契约 | Owner → Consumer | 阶段 |
|---|---|---|---|
| [identity-action-verification](identity-action-verification.md) | Identity/ActionVerification（含撤权与失联） | 宿主 authority → document/audit/dispute/入口 | 01 设计，02 本地/远程，03 迁 identity |
| [identity-directory-and-session](identity-directory-and-session.md) | 认证委托、目录写/查询、会话与访问入口边界 | identity → 宿主/入口/业务服务 | 03-A 冻结，03-B/C 实现 |
| [document-intake-and-evidence](document-intake-and-evidence.md) | DocumentReceipt/TaskStatus/Cancel、EvidenceRead | document → 页面 facade / 业务服务 | 02 |
| [extraction-review-import](extraction-review-import.md) | ExtractionResult、ReviewImport、候选/旧 ID 映射 | document → audit 宿主 | 02 |
| [claim-admission](claim-admission.md) | ClaimAdmission、SourceMutationGuard、PublishedAssessmentSnapshot | audit ↔ dispute | 04 设计冻结，05 迁移 |
| [audit-core](audit-core.md) | 合同/费率与附件归属、数据集/运行/结果、关系与账单读取的内部接口 | audit → 宿主 facade / dispute | 04-C2 实现（C3/D 扩展） |

事件与任务通知的通用要求见 [服务契约通则](../service-contracts.md) §4：事件描述已提交事实、任务通知只唤醒领取；本地业务写入 + outbox 同事务，消费 inbox + 业务结果同事务。

## 3. 兼容与 N/N-1

- 兼容窗口：每个远程契约首次部署前冻结具体版本；至少验证 producer N / consumer N-1 与 consumer N / producer N-1 两组。
- 字段只能新增；删除/改名/收紧枚举须先发布兼容适配并完成消费者迁移，再退役；未知字段消费者必须忽略，未知枚举按 `UNKNOWN` 保留并告警，不得静默丢弃。
- 外部兼容：旧 URL、字段、错误码、金额/null/排序/分页与下载字节由 facade 保持；候选/原件 ID 映射存在后才允许新 URL 指向可读页面，禁止返回虚构 ID。
- 本地适配（V3-01）与未来远程实现必须共享同一错误语义；本地异常到契约 code 的映射表见各契约文件。

## 4. 契约测试计划

| 层级 | 内容 | 计划落点 |
|---|---|---|
| 本地适配正反例 | 接收幂等/同内容同任务；跨租户不可读证据；撤权后台不重建身份；交接失败不留 READY 无候选 | 已执行：`DocumentTaskTest.boundaryPortsKeepReceiptHandoffAtomicAndRejectRevokedWorker`、`BoundaryPortsTest`；见 [B 报告](../evidence/V3-01-B-report.md) |
| schema 契约 | 必需字段/类型/空值/错误 code；金额为字符串；未知字段忽略 | 02-B（ExtractionResult/ReviewImport）、03-A（identity） |
| 幂等与重复 | 同 key 同内容/不同内容、重复交付、响应丢失重试 | 02-B/02-C，INV-12/16 |
| N/N-1 | producer/consumer 双向组合 | 02-D/03-D/04-D/05-D，最终 06 |
| 故障 | authority 宕机/超时、撤权竞态、MQ 重复/乱序、DB 暂停 | 02-B/03-A/04-B/05-B，对应 validation §4 |

契约测试不得只断言 HTTP 200；必须核对数据库事实、事件水位与不变量。当前没有远程契约测试，只有本地适配反例。

## 5. 非目标

- 不在本阶段引入通用 RPC 框架、注册/配置中心或新中间件。
- 不用消息最终一致性承担金额准入；不把 MQ 完成当人工确认。
- 不在契约里放宽现有角色、撤权、金额上限、币种或 LEGACY 语义。
