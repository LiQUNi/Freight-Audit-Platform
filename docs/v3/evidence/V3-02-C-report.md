# V3-02-C 报告：同步文本/合同与旧账单提取迁入 document、配额唯一权威与入口矩阵

- 阶段/批次：V3-02-C（2026-12-26），分支 `v3/microservices`，base `9649350`，本批未单独提交。
- 授权：用户原文“好的，授权执行 V3-02 阶段”（A→D 全部批次 + 门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用）。
- 工作卡：[V3-02-C-work-card.md](V3-02-C-work-card.md)。上游：[A 报告](V3-02-A-report.md)、[B 报告](V3-02-B-report.md)、[document-intake-and-evidence](../contracts/document-intake-and-evidence.md)、[extraction-review-import](../contracts/extraction-review-import.md)。
- 证据根：`reports/v3-microservices/V3-02/C/20261226T131459Z/`（`verify.log`、`browser.json`、`browser-output.log`、`result.json`、`host-projection.txt`、`document-candidate.txt`、`document-extraction.txt`、`outbox-delivered.txt`、`model-requests.log`、`outage-check.json`、`*.png`、`files.txt`、`tested-source-sha256.txt`）。被测源树（不含 docs/reports/work）：`files=392 tree_sha256=4ccb8f64…eb78`。

## 1. 实际改动

### document-service

| 文件 | 行为 |
|---|---|
| `extraction/ModelGateway.java`、`extraction/OpenAiModelGateway.java`（新） | 模型调用端口与 OpenAI 兼容实现：2000 tokens、45 s、不重试、只接受 JSON 对象；worker 角色或密钥缺失时不可用，保留人工录入路径；token 计数写入 `document.model.tokens` |
| `extraction/PrivacyMasker.java`（新） | 发送模型前去掉联系人行、邮箱、电话、地址与人名（OpenNLP 模型 `DOCUMENT_NER_MODEL`）；只保护有界运单号本身 |
| `domain/ContractExtractionService.java`（新） | 粘贴条款与 ≤2 MiB 合同 PDF：本地脱敏 → 受限 PDF 解析 → 模型字段逐字回查 → 不可变候选 + `source_document` + 待交付事件同事务；提交后立即交付一次，失败由 outbox 重试且不重做模型调用 |
| `domain/BillExtractionService.java`（新） | 旧 `InvoiceExtractionService` 迁入：`EXTRACTING→VALIDATED/QUARANTINED/FAILED`、最多 3 次校验尝试、票面总额优先、差额 > 0.01 失败、失败保留原件与候选；`saved/bytes/list` 供宿主页面代理 |
| `domain/CandidateWriter.contractSync`、`domain/DocumentRepository` | 同步候选写入（`model`/`prompt_version`/`source_bytes`/`parse_status`/`purpose`）、`source_document(candidate_id, content=null)` 沿用候选字节回落、`candidateHandoffPending`、候选原件按候选流式读取 |
| `domain/DocumentTaskWorker` | 交接事件补充 `purpose`/`actor`，使宿主只读候选投影能区分账单/合同与提交人 |
| `domain/DocumentEventPublisher.publishNow` | 提交后即时交付一次；`flush()` 仍用于重试 |
| `web/InternalExtractionController.java`（新） | `POST /internal/documents/contract-extractions[:file]`、`bill-extractions[:file]`、`GET /extractions`、`/{id}`、`/{id}/original`；摘要约定见契约 |
| `web/InternalDocumentController`、`web/ApiExceptionHandler`、`security/EnvelopeVerifier` | 新增 `GET /internal/documents/capabilities`；`IllegalStateException`→503 保留“请人工录入”；新增动作 `DOCUMENT_EXTRACT` |
| `db/migration/V3__document_sync_extraction.sql`（新） | `document_outbox` 取消 `FORCE`（发布器跨空间读取待发队列，runtime 直连仍受租户策略）；新增 `document_outbox_event`；`delivered/failed` 在 definer 内设置租户上下文后推进任务交接状态 |
| `pom.xml`、`application.properties` | 增加 `spring-ai-openai`、`spring-ai-client-chat`、`opennlp-tools`、actuator/prometheus；`DOCUMENT_MODEL_KEY`/`DOCUMENT_MODEL_BASE_URL`/`DOCUMENT_MODEL`/`DOCUMENT_NER_MODEL` 只从环境注入 |

### legacy-host

| 文件 | 行为 |
|---|---|
| `web/ContractExtraction` | `audit.document.remote-enabled=true` 时 `/api/tariffs/extract`、`/extract-file` 走 document；宿主先做原有校验与 `@PreAuthorize`，再按用户动作扣减一次额度，再把 document 的响应原样返回（旧 JSON 形状不变） |
| `ingestion/AuditApplicationService` | `/api/extract`、`/extract`、`/extractions/{id}`、`/extractions/{id}/source`、`/extract/{id}/ingest` 远程分支：文本/PDF 由 document 提取，宿主只做数据集入库（`InvoiceExtractionService.ingestRemote` 读取 document 原文与候选） |
| `ingestion/WorkspaceRepository` | 远程模式下提取历史由 document 提供；document 故障只影响该列表（`extractionsUnavailable=true`），工作台其余查询不受影响 |
| `authority/DocumentEventInbox` | 消费事件后写宿主只读候选投影（同 id、`model='document'`、`prompt_version='handoff-1'`、内容列留空），使 `tariff_version.candidate_id`、字段复核与证据门槛沿用原外键/触发器；重复交付不重复投影 |
| `contract/CandidateEvidence`（新）、`contract/ContractRepository` | 候选页/块读取路由：本地读本库，远程由 document 提供；合同复核与发布仍在宿主事务内 |
| `document/RemoteDocumentClient` | 同步提取、提取读取/下载、能力探测的签名信封与摘要约定 |
| `document/DocumentCapabilities`（新）、`web/WorkspaceApplicationService` | 远程模式下“模型/脱敏可用”以 document 能力为准（缓存 30 s），页面按钮与真实能力一致；document 不可达按不可用处理 |
| `application.properties`、`InvoiceExtractionService` | 远程开关沿用 `DOCUMENT_REMOTE_ENABLED`；`ingest` 拆出 `ingestRemote` 复用同一数据集入库与幂等检查 |

### 契约与文档

- [identity-action-verification](../contracts/identity-action-verification.md)：新增 `DOCUMENT_EXTRACT`（仅 `legacy-host` 调用）与 02-C 实现记录。
- [extraction-review-import](../contracts/extraction-review-import.md)：新增 §6.2 同步提取与宿主候选投影、配额/隐私口径。
- [document-intake-and-evidence](../contracts/document-intake-and-evidence.md)：新增 §8 同步提取端点与摘要约定、原件回落与 outbox 发布说明。

## 2. 验收映射（证据）

| 断言 | 证据 |
|---|---|
| 02-03 文本/PDF/旧账单入口全覆盖；无密钥人工路径 | `SyncExtractionTest`（document，8 方法）：文本候选/字段回查、不可回查引用 400、模型缺失 503 且不落候选、PDF 页图与页 URL；`SyncExtractionFacadeTest`（host，4 方法） |
| 02-03 资源/无密钥：脱敏与模型缺失不伪造结果 | `SyncExtractionTest.contractTextWithoutModelKeepsManualPath`；`OpenAiModelGateway` 未配置即 `available=false` |
| 02-06 人工字段修正/证据确认/复核/发布留宿主；source/pages/blocks URL 可用 | `CandidateEvidence` 路由 + 浏览器 `browser.json`（候选原件 URL、提取页/原件 URL、工作台）；合同复核/发布相关既有测试（`ContractWorkflowTest` 等）全绿 |
| 02-08 模型隐私/预算/共享配额覆盖迁后调用点，重试不翻倍 | `SyncExtractionTest.handoffRetryDoesNotCallModelAgain`（交接失败/恢复模型调用仍 1 次）、`billExtractionRetriesThreeTimesThenFails`（最多 3 次）；`SyncExtractionFacadeTest.remoteTextExtractionKeepsSingleQuotaAndPassesThrough`（每次用户动作一次 `acquire`）、`sharedQuotaFailureRejectsBeforeAnyRemoteCall`（document 调用 0 次） |
| 02-08 不重置 `audit_quota_day` | document 不写配额、不初始化 epoch：`standalone/result.json` 的 `documentQuotaRows=0`（V1 的平台控制表保留但 0 行）；授权契约记录 |
| 02-05 交接事务性与幂等（同步候选） | `SyncExtractionTest.contractTextWritesCandidateAndDeliversOnce`（候选/原件/outbox 同事务、`published_at` 非空） |
| 宿主候选投影与既有外键可用 | `DocumentEventInboxTest.candidateReferenceIsProjectedOnceForHostDraftReferences`（同 id 投影、重复不重复、`tariff_version`→`tariff_candidate` 外键仍在） |
| outbox 发布器在 runtime 角色下跨空间读取、runtime 直连仍受租户约束 | `DocumentSchemaTest.publisherReadsCrossSpaceQueueButRuntimeStaysTenantBound` |
| 全量回归 | `.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`：legacy-host 184/0/0/8skip、document-service 28/0/0/0，BUILD SUCCESS（详见 `standalone/../verify.log`） |
| 真实入口矩阵（两进程、fake model、中文普通账号） | `standalone/`（见 §3） |

## 3. 独立环境与入口矩阵

- 隔离资源：`audit-v3-02-c-pg`（`127.0.0.1:55439`，库 `audit_v3_02_c` + `document_v3_02_c`，已删除），宿主 8110、document 8097（运行账号 `document_runtime`，`rolsuper=false, rolbypassrls=false`、自有表 0），fake model 仅监听本机 8103（不产生真实外呼/费用）。
- 入口矩阵（`result.json`、`browser.json`、`browser-output.log`、`*.png`）：中文普通账号注册登录 → `/api/tariffs/extract`（document 模型、字段 2800、旧 JSON 形状、`sourceUrl` 为空）→ 候选原件 URL 200 → `/tariffs` 页面粘贴条款“提取并填写草稿”（引用“首重500克”、草稿首重价格 2800）→ `/extract` 账单提取（`VALIDATED`）→ `/extractions/{id}` 与原件 URL → `/api/workspace` 模型标志 true 且提取历史来自 document；浏览器 7 步全 PASS、无 pageerror。
- 宿主只读投影：`host-projection.txt` = `3f59aca3…|CONTRACT|LEGACY|document`；document 候选：`document-candidate.txt` = `fake-model|tariff-1|LEGACY|CONTRACT`；账单：`document-extraction.txt` = `VALIDATED|0`（error 为空）；`outbox-delivered.txt` = 1；fake model 共 3 次（API 文本、页面文本、账单各 1 次，见 `model-requests.log`）。
- document 故障（`outage-check.json`）：提取返回 503；`/api/workspace` 仍 200（extractions 列表降级），不拖垮其他查询。
- 环境还原：两个进程与容器已停止/删除，未触碰 8086/8087/55435 与历史 preview 卷。

## 4. 未做/限制（不宣称）

- `tariff_rate_attachment*` 费率附件解析与账单 CSV/XLSX 数据集解析仍留宿主：附件行迁移需要把 `tariff_rate_mapping` 的复合外键、`tariff_rate_attachment` 归属与金额发布门槛触发器改为 audit 关联表（[data-ownership](../data-ownership.md) §3.2/§5、01-07），属 D 的单写切换与迁移范围；本批以全量回归和浏览器证据证明该路径未退化，并登记为 D 前置项。
- 宿主候选投影与本地表同名：只由 inbox 消费者写入，内容列（`masked_source`/`prediction`/`source_bytes`）在远程模式为空，页图/块与候选正文以 document 为权威；D 切换后如需改名/拆分引用表，随迁移方案处理。
- 合同复核在远程模式下读取页/块走一次内部 HTTP（在写入事务内），属过渡实现的已知取舍；D 的页面代理与预取方案负责消除。
- `DOCUMENT_EXTRACT` 角色校验为 document 侧并集，入口级更细的角色仍由宿主 `@PreAuthorize` 保证；未新增独立配额端点。
- 争议函模型调用仍留宿主（host 密钥为空时该入口关闭），未在本批迁移；真实模型、真实外发、付费调用均未执行。

## 5. 配置与运行

- document 新增：`DOCUMENT_MODEL_KEY`（未配置→模型不可用）、`DOCUMENT_MODEL_BASE_URL`、`DOCUMENT_MODEL`、`DOCUMENT_NER_MODEL`（默认 `tools/en-ner-person.bin`）；`DOCUMENT_AUTHORITY_URL`/`DOCUMENT_HOST_URL` 未配置时动作 503、交接保持 PENDING。
- 宿主远程模式：`DOCUMENT_REMOTE_ENABLED=true`、`DOCUMENT_SERVICE_URL=http://host:8097`、`AUDIT_INTERNAL_SECRET` 与 `DOCUMENT_INTERNAL_SECRET` 相同（≥16 字节，只从环境注入，不入 Git、不打印）。
- 回退：关闭 `DOCUMENT_REMOTE_ENABLED` 即回到单体本地表；已消费事件与投影保留为只读事实，不自动回写。

## 6. 下一动作

进入 V3-02-D：隔离复制/对账/在途任务收口、按窗口切换单写者与新写后回退、完整回归与 3 轮资源隔离实验；同时处理本节 §4 的附件跨库引用前置项。C 的改动随 V3-02 阶段门禁逐文件 stage，不单独提交。
