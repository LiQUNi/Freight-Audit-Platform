# V3-02-D 报告：费率附件归属迁移、单写切换、在途收口与新写后回退

- 阶段/批次：V3-02-D（2026-12-26），分支 `v3/microservices`，base `9649350`，本批随 V3-02 阶段门禁统一逐文件 stage，阶段内不 push/部署/外发。
- 授权：用户原文“继续d阶段，完成V3-02阶段所有内容”（承接“好的，授权执行 V3-02 阶段”），含 A→D 全部批次与门禁后本地提交；不含 push/merge/tag/release、部署用户实例、真实外发、付费模型调用；不扩到 V3-03。
- 工作卡：[V3-02-D-work-card.md](V3-02-D-work-card.md)。上游：[C 报告](V3-02-C-report.md) §4 前置项、[data-ownership](../data-ownership.md) §3.2/§5、[document-intake-and-evidence](../contracts/document-intake-and-evidence.md) §9、[extraction-review-import](../contracts/extraction-review-import.md) §6.3。
- 证据根：`reports/v3-microservices/V3-02/D/20261226T142653Z/`（`result.json`、`browser-register.log`、`browser-remote.log`、`browser-register.json`、`browser-remote.json`、`contract-published.png`、`host-v50.log`、`host-v51.log`、`host-remote.log`、`document-*.log`、`copy-*.csv`、`recon-*.txt`、`fixture-*.txt`、`flyway`/授权/收口查询输出、`legacy-rate-attachment.xlsx`）。

## 1. 实际改动

### host（过渡单体，audit 归属）

| 文件 | 行为 |
|---|---|
| `db/migration/V51__document_ownership_handoff.sql`（新） | 新建 `tariff_version_attachment(space,version_id,attachment_id,content_sha256)`（FK→`tariff_version`、唯一键 `(space,version_id,content_sha256)`、FORCE RLS）；按空间回填历史附件归属；改写 `audit_rate_mapping_guard()` 只依赖归属与合同状态；按引用目标删除附件表到 `tariff_version` 的外键与按版本去重索引并删除 `version_id`；删除映射到 `tariff_rate_row` 的复合外键（写入时由 repository 经 document 校验存在与租户，行不可变） |
| `contract/TariffRateAttachmentRepository` | 归属读写（`attachments`/`attach`/`attachmentIdForContent`/`versionOf`）、远程映射快照（`recordMapping`）、远程摘要合成（`compose`）、本地分支继续保留；`requireConsistent` 新旧两个入口 |
| `contract/TariffRateAttachmentService` | 上传/列表/行/映射/原件：远程模式委托 document（`RemoteDocumentClient`），宿主只写归属与映射快照；本地模式保留原单体路径供回退 |
| `contract/RateAttachmentGate`（新） | 复核/发布门槛：远程模式在请求内读一次 document 摘要判定“可用附件”，映射一致性仍在宿主事务内校验 |
| `contract/ContractRepository` | 5 参构造注入门槛，保留 4 参兼容；复核/发布走 `RateAttachmentGate` |
| `document/RemoteDocumentClient` | 新增 `POST /internal/documents/rate-attachments`、`:summaries`、`GET .../{id}`、`/rows`、`/source` 的签名信封与摘要 |
| `web/TariffController` | 附件原件下载委托 service（远程由 document 提供同一授权流） |
| 测试 | 新增 `RemoteRateAttachmentFacadeTest`（5 方法：只写归属、归属幂等、远程映射与门槛、document 失败不留归属、列表/行/原件）；`ContractWorkflowTest`/`ContractEvidenceTest`/`ContractRepositoryTest`/`DocumentTaskTest` 运行角色补授权 `tariff_version_attachment` |

### document-service

| 文件 | 行为 |
|---|---|
| `db/migration/V4__rate_attachment_ownership.sql`（新） | 删除 `tariff_rate_attachment.version_id` 与按版本去重索引（归属与按版本去重移到 audit） |
| `domain/RateAttachmentService`（新） | 上传（≤20 MiB XLSX、ZIP 头校验、原件按内容去重、行分批 500、诊断冻结）、摘要/批量摘要、行分页、原件流；只读写本库 |
| `web/InternalRateAttachmentController`（新） | 内部端点与摘要约定（见契约 §9）；`DOCUMENT_EXTRACT`/`DOCUMENT_STATUS`/`DOCUMENT_DOWNLOAD` 动作 |
| 测试 | 新增 `RateAttachmentTest`（5 方法：原件/行/诊断、同内容原件去重与“无版本列”、批量摘要摘要绑定与跨空间隐藏、行分页/原件/跨空间 404、非法工作簿拒绝且不落事实） |

### 契约与文档

- [document-intake-and-evidence](../contracts/document-intake-and-evidence.md) 新增 §9 端点与摘要、归属/去重/错误/校验口径；§8 末尾“附件仍留宿主”改为仅数据集解析留宿主。
- [extraction-review-import](../contracts/extraction-review-import.md) 新增 §6.3 归属、写入口、门槛、迁移与剩余写者。
- [identity-action-verification](../contracts/identity-action-verification.md) 复用 `DOCUMENT_EXTRACT`/`DOCUMENT_STATUS`/`DOCUMENT_DOWNLOAD`，无新增动作。

## 2. 验收映射（02-09/02-10）

| 断言 | 证据 |
|---|---|
| 隔离复制/对账：行数、字节、摘要、关联、页块序 | `result.json`：宿主/文档附件 1=1、行 3=3、源字节 3965=3965、`factLinesEqual=true`（`id|sha|byte_size|row_count|diagnostic|sheets` 文本逐字相等）、两侧 `encode(sha256(content),'hex')=sha256` 各 1、孤儿行/源 0、`ownershipWithoutDocument=0` |
| 宿主 V51：归属回填与反向依赖解除 | `hostV51Flyway=51`、`ownershipBackfilled=1`、`versionIdColumnAfterV51=0`、`contentIndexAfterV51=0`、`mappingKeptAfterV51=7` |
| document V4：旧行保留、版本列与索引删除 | 迁移演练库 `migRowsBeforeV4=1`→`documentMigFlyway=4`→`migRowsAfterV4=1`、`migVersionIdAfterV4=0`、`migContentIndexAfterV4=0` |
| 在途任务收口 | 种子 RUNNING（过期租约）→`inflightBefore=RUNNING`→`recover_document_tasks(false)=1`→`document_queue()` 命中 1→`inflightAfter=QUEUED`、`lease_owner=NULL`；`cancel_document_task` → `CANCELLED`；outbox 待发 0 |
| 单写切换：旧写者停用、新写只落 document | 远端上传后 `hostAttachmentRowsAfterRemote=1`（与切换前相同）、`hostRateSourceRowsAfterRemote=1`（宿主不再存原件）、`documentAttachmentRowsAfterRemote=2`、`ownershipRowsAfterRemote=2`；三轮后宿主仍 1 |
| 旧本地解析写者停用（真实入口） | 浏览器远程上传经 `POST /api/tariffs/{id}/attachments` → document 解析（`row_count=3`），宿主附件/原件表不增行；宿主映射快照 7 项 |
| doc runtime 无法写原业务库 | 两库分离、不同库账号；`document_runtime` `rolsuper=false,rolbypassrls=false`（`documentRuntimeFlags=false,false`），document 仅本库表 |
| 新写后回退（失败停机+前向恢复） | 三轮：document 停机 → 上传 503（`document 服务不可达，已停止本次操作`）且归属数不变；恢复后上传 200、重复上传同 id（`dedupedSameId=true`）、历史附件列表 200 且仍可见；`fixtureUnchanged=true` |
| 真实多进程/PG、中文普通账号浏览器、原样数据 | 隔离容器双库 + 宿主 8111 + document 8098（运行账号）；`browser-remote.json` PASS（历史附件列表/行/原件 SHA 一致、7 项映射无冲突、远程上传、复核发布、截图）；`documentFixtureSourceSha=8e52c1d0…fdda`、`fixtureMappingsKept=7`、`finalOrphanRows=0` |
| 重启一致性（3 轮） | 每轮 document 重启后 `fixtureListStatus=200`、`fixtureStillVisible=true`；`recoveredAttachment` 每轮不同、`rowCount=3` |
| 全量离线回归 | `verify.log`：`.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"` → legacy-host 189/0/0/8skip、document-service 33/0/0/0，BUILD SUCCESS；被测源树（不含 docs/reports/work）`files=399 tree_sha256=6acf8a86…1227`（`tested-source-sha256.txt`、`files.txt`） |

## 3. 隔离演练环境与步骤

- 隔离资源（本批新建、已删除）：容器 `audit-v3-02-d-pg`（`127.0.0.1:55440`），库 `audit_v3_02_d`、`document_v3_02_d`，迁移演练库 `document_v3_02_d_mig`；宿主 8111、document 8098；`document_runtime` 运行账号（仅本库权限）；无 fake model、无真实外呼。未触碰 8086/8087/55435、历史 preview 卷与用户实例。
- 步骤：①宿主以 `spring.flyway.target=50` 启动历史结构（`hostV50Flyway=50`）→ 中文普通账号注册（`browser-register.json`）→ 以 V22 结构插入迁移前事实（1 版本、1 原件 3965 字节、1 附件、3 行、7 映射，`fixture-insert.txt`）；②宿主不带 target 重启应用 V51，核对回填/列/索引/映射；③document 迁移演练库 V3 建旧行→V4 去版本列，核对行保留；④主 document 库 bootstrap 至 V4，建运行账号；⑤`copy`（CSV 经 `/evidence`）复制 `source_document(kind=RATE_ATTACHMENT)`/`tariff_rate_attachment`/`tariff_rate_row` 并逐项对账；⑥启动 document 运行账号 + 宿主远程模式，浏览器远程流程 PASS；⑦三轮“停机→503→恢复→幂等/历史可读”；⑧在途 RUNNING 任务收口与取消；⑨终态对账与孤儿检查；⑩停止进程、删除容器。
- 浏览器远程流程（`browser-remote.json`，无 pageerror）：重新登录 → 历史附件列表/行/原件（SHA 一致）→ 历史附件 7 项映射（`conflict=false`）→ 新建草稿 → 远程上传（`diagnostic=''`、`row_count=3`）→ 行分页 → 7 项映射（值 5000/500/2800/100/400/1200/800）→ 送审/复核/发布全部 200 → 合同页截图。
- 三轮故障（`result.json`.rounds）：每轮新草稿独立；停机上传 503 且归属数不变；恢复后首次 200、重复 200 同 id；历史附件每轮可读。

## 4. 未做/限制（不宣称）

- 迁移演练中的“迁移前事实”是按 V22 结构用 SQL 合成的样本（非旧二进制导出），用于验证 V51/V4 结构与回填逻辑，不声称已迁移真实生产数据；真实用户数据迁移仍须按 validation 的副本/核对/窗口流程单独授权执行。
- 宿主 `tariff_rate_attachment`/`tariff_rate_row` 历史行保留为只读（触发器禁止删除），切换后不再新增；对账以“宿主不增行 + document 权威 + 归属表”证明单写。
- 复核/发布门槛在请求内有一次内部 HTTP 摘要读取（与 02-C 同类取舍）；跨库闭合后需重新设计为本地快照或批量预取。
- 同版本同内容去重由“仅完整工作簿”收紧为“按内容全量唯一”（`(space,version_id,content_sha256)`），上传诊断失败时同内容也不会重复收（比旧行为更严，已与用户可见语义核对：失败附件仍可修正后重传不同内容）。
- 账单/交运 CSV 与 XLSX 数据集解析及其 `source_document` 写入仍留宿主至 04（登记为剩余写者）。
- 本轮无真实模型、真实外发、付费调用；浏览器为本地 Playwright 中文界面，非用户实例。

## 5. 配置与回退

- 宿主：`audit.document.remote-enabled`（默认 false）、`audit.document.base-url`、`audit.internal.secret`；关闭即回本地表路径（本批保留本地分支供回退）。
- document：`DOCUMENT_DB_URL/USER/PASSWORD`、`DOCUMENT_ROLE=api`、`DOCUMENT_INTERNAL_SECRET`、`DOCUMENT_AUTHORITY_URL`、`DOCUMENT_HOST_URL`；`DOCUMENT_WORKER_ENABLED=false` 时只服务内部 API。
- 回退语义（已按演练口径）：切换后若要回退，先停写并保留新事实（document 附件/行/原件）与归属水位，不覆盖或删除新事实；恢复后以前向修复继续，不用旧备份覆盖。`V51`/`V4` 不可逆（删除列/外键），回退以新写路径而非回滚迁移实现。

## 6. 下一动作

02-09/02-10 证据齐备，V3-02 全部批次（A→D）完成；按门禁逐文件 stage 并本地提交（不 push），下一次文档提交补录本次实现 SHA。V3-03 未获授权，未开工。
