# V3-02-B 报告：过渡 authority、远程 facade、多进程领取与 outbox→inbox

- 阶段/批次：V3-02-B（2026-12-26），分支 `v3/microservices`，base `9649350`，本批未单独提交。
- 授权：用户原文“好的，授权执行 V3-02 阶段”（A→D 全部批次 + 门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用）。
- 工作卡：[V3-02-B-work-card.md](V3-02-B-work-card.md)。上游：[A 报告](V3-02-A-report.md)、[AUTH 契约](../contracts/identity-action-verification.md)、[ExtractionResult 契约](../contracts/extraction-review-import.md)。
- 证据根：`reports/v3-microservices/V3-02/B/20261226T102546Z/`（verify.log、files.txt、tested-source-sha256.txt、standalone/**）。

## 1. 实际改动

### document-service

| 文件 | 行为 |
|---|---|
| `security/AuthorityClient.java`（新） | 转发 facade 原始信封到 `POST /internal/identity/verify`；后台用 `DOCUMENT_PROCESS` 自签信封按记录上传者复核；拒绝→403/409 保留 reasonCode，不可达→503 `IDENTITY_UNAVAILABLE` |
| `security/EnvelopeVerifier.java` | 签名/摘要/时效/nonce 之后每次动作向 authority 复核，权威角色替换信封角色，actor/space 不一致即拒绝 |
| `domain/DocumentRepository.java` | `claim` 排除已请求取消；`progress/ready/fail/completeCancel` 携带 `lease_owner`，被接管后写入 0 行；`ready` 额外要求未请求取消 |
| `domain/DocumentTaskWorker.java` | 领取前与交接前复核 authority；拒绝→`CANCELLED/AUTHORIZATION_REVOKED`（无候选）；不可达→暂停领取/保持 RUNNING 等租约恢复；租约丢失→停止写入（取消优先时转 CANCELLED） |
| `domain/DocumentEventPublisher.java`（新） | 轮询 `document_outbox_pending`，HMAC 签名 HTTP 交付宿主；`CONSUMED`/`DUPLICATE`→`DELIVERED`；失败→`FAILED`+`handoff_attempts` 并重试 |
| `db/migration/V2__document_handoff_delivery.sql`（新） | `document_outbox_pending/delivered/failed`（security definer），只有宿主确认才推进交接状态 |
| `application.properties` | `document.authority.url/timeout-ms`、`document.host.url`、`document.handoff.enabled/ms` |

### legacy-host

| 文件 | 行为 |
|---|---|
| `authority/IdentityAuthority.java`（新） | 校验信封签名/时效/caller/动作/摘要；仅经 `audit_login`/`audit_identity_space`/`audit_member_role` 读取身份（运行账号不越 RLS）；按 actor 单调维护 `identity_revocation_epoch`；`DOCUMENT_PROCESS` 只接受 `document`，用户动作只接受 `legacy-host` |
| `authority/InternalIdentityController.java` | `POST /internal/identity/verify`（ALLOW/DENY + reasonCode + revocationEpoch） |
| `authority/DocumentEventInbox.java` | 验签后按 `eventId` 幂等写 `document_event_inbox`；同 id 不同载荷 409 `DUPLICATE_REQUEST`；提供 `delivered(space,candidateId)`、`sourceCandidate(space,sourceDocumentId)` |
| `authority/InternalDocumentEvents.java` | `POST /internal/document-events`（HMAC：`X-Document-Signature`） |
| `document/RemoteDocumentClient.java`（新） | 短时签名信封调用 document；摘要约定与 A 冻结一致（读/取消 `METHOD 路径`、单件原件 SHA、图片组身份）；流式/错误保留 |
| `document/RemoteReplies.java`、`RemoteDeniedException.java` | 保留上游状态码/内容类型；小原件同步、页图/大原件仍异步流式 |
| `web/ContractExtraction.java`、`web/SourceDocumentController.java` | `audit.document.remote-enabled=true` 时旧 URL（上传/状态/取消/候选证据/原件）代理到 document；候选证据要求宿主已消费交接事件，缺映射返回 409 真实待交接状态 |
| `security/SecurityConfiguration.java` | 仅放行两个 `/internal` 端点并跳过其 CSRF（共享密钥自证，不携带会话） |
| `db/migration/V50__document_handoff_authority.sql`（新） | `identity_revocation_epoch`、`document_event_inbox`（平台控制表策略，同 `audit_quota_day`），不改 V1～V49 |

契约与文档：AUTH 契约新增后台动作 `DOCUMENT_PROCESS` 与 02-B 实现记录；ExtractionResult 契约 §6.1 记录 outbox/inbox 实现与配置。远程 facade 默认关闭（`audit.document.remote-enabled=false`），D 批次切换单写者时开启，A/B 的本地链路保持可运行。

## 2. 验收映射（证据）

| 断言 | 证据 |
|---|---|
| 02-02 角色变化/成员移除/停用/空间不匹配/签名/过期/caller 限制；后台动作按记录角色 | `DocumentAuthorityTest`（legacy-host，5 方法，真实 PG + V50） |
| 02-02 撤权在交接前拒绝、无候选、原件保留；authority 宕机 503 且不落任务；不可达暂停领取、恢复继续 | `DocumentAuthorityTest`（document-service，4 方法，真实 HTTP + 独立 PG） |
| 02-04 两 worker 同库仅一个领取；租约过期恢复后旧执行者写入/完成被拒；取消优先于完成 | `DocumentClaimFencingTest`（3 方法） |
| 02-04 真实两进程：6 任务、两 worker 各 3、无任务出现两个 owner、attempts=1 | `standalone/result.json`、`tasks-final.txt`、`owner-distribution.txt`、`worker-*.log` |
| 02-05 outbox 同事务、宿主确认后 DELIVERED、宿主故障 FAILED+重试、响应丢失重试幂等、同事件重复确认 | `DocumentHandoffTest`（3 方法，真实 HTTP 宿主桩） |
| 02-05 宿主 inbox 验签、eventId 幂等、冲突 409、候选/原件映射 | `DocumentEventInboxTest`（2 方法） |
| 02-07 旧 URL 代理、缺映射真实状态、上游错误保留 | `RemoteDocumentClientTest`（3 方法）+ facade 实现；端到端 façade↔document 未在真实双进程运行（见 §3） |
| 全量回归 | `.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`：legacy-host 177 run/0 fail/0 err/8 skip；document-service 19 run/0 fail/0 err/0 skip；BUILD SUCCESS。被测源树 `files=289 tree_sha256=350ed564ba293526011c2278e6cb7ce62838c3a1114c0b35462072f90ae394d3` |

独立环境（`standalone/`，`audit-v3-02-b-pg`，55438，已删除）：迁移 2 个；运行账号 `document_runtime` `rolsuper=false,rolbypassrls=false`、自有表 0；authority 置为不可用时上传返回 `{"code":"IDENTITY_UNAVAILABLE"}` 且该空间任务数 0；恢复后再次受理返回 QUEUED；未开启模型调用（`modelCalls=0`），未触碰用户 8086/8087/55435 实例或库。容器 `/evidence` 挂载取自 `docker exec` stdout 在 relay 下不可用的绕行，不改变数据库事实。

## 3. 未做/限制（不宣称）

- facade 远程模式默认关闭，未做“宿主 CLI/浏览器 → facade → document → authority”全链路双进程实测；D 批次切换单写者时按迁移与切换方案验证。
- 旧 ID 映射仅覆盖 02 新产生的 `eventId/taskId/candidateId/sourceDocumentId`；历史候选数据的映射与复制属 D 的迁移范围。
- 宿主 inbox 只记录交接事实与可见性，不复制候选明细；审核页面在远程模式通过代理读取 document 证据（D 验收页面）。
- `document_outbox_failed` 只在首次 PENDING→FAILED 时累加 `handoff_attempts`；后续重试次数以 `document_outbox.attempts` 为准。
- 真实两进程未做租约到期接管（竞态已由 `DocumentClaimFencingTest` 在真实 PG 上覆盖）；进程级故障注入留 D。

## 4. 配置与运行

- 共享密钥：`AUDIT_INTERNAL_SECRET`（host）与 `DOCUMENT_INTERNAL_SECRET`（document）必须相同且 ≥16 字节，只从环境注入，不入 Git、不打印。
- 远程关闭（默认）：`DOCUMENT_REMOTE_ENABLED=false`、`DOCUMENT_SERVICE_URL` 空；document 的 `DOCUMENT_AUTHORITY_URL` 未配置时用户动作 503、后台暂停领取。
- 远程开启（D 切换后）：`DOCUMENT_REMOTE_ENABLED=true`、`DOCUMENT_SERVICE_URL=http://host:8097`、`DOCUMENT_HOST_URL=http://host:8086`、`DOCUMENT_AUTHORITY_URL=http://host:8086`。
- 回退：关闭远程开关即回到单体本地 document 表；已交接事件保留为只读事实，不自动回写。

## 5. 下一动作

进入 V3-02-C（同步文本/合同、InvoiceExtractionService 旧路径、附件/账单解析、配额唯一权威与全部入口矩阵、中文浏览器）。B 的改动随 V3-02 阶段门禁逐文件 stage，不单独提交。
