# V3-02-A 报告：document 模块、受理/原件/任务与隔离库

执行：2026-12-26。授权原文“好的，授权执行 V3-02 阶段”（A→D 全部批次 + 门禁后本地提交）。分支 `v3/microservices`，base `9649350`（`main`）。本批只建 document 模块与隔离库证据，不接真实宿主流量、不迁历史数据、不做单写切换；identity/audit/dispute 未建空模块，历史迁移 V1～V49 未改。

证据根：[reports/v3-microservices/V3-02/A/20261226T090225Z](../../../reports/v3-microservices/V3-02/A/20261226T090225Z/)。被测源树 `files=269 tree_sha256=b763ca40ba35f98aedf71539edc8e1aa92c9cd622f541449a57230f99baca4cf`（`tested-source-sha256.txt`，含本批 244 个 `src/**`→`legacy-host/src/**` 移动）。

## 1. 构建与服务边界

| 变化 | 内容 |
|---|---|
| 根 `pom.xml` | 改为 `packaging=pom` 聚合器（Boot 4.1.3 / Java 21 / spring-ai-bom 2.0.3），模块 `legacy-host`、`services/document-service`；surefire 工作目录固定为仓库根，保持受限解析按仓库根解析 `tools/`、`config/` |
| `legacy-host/**` | 原 `src/**` 整体移动，业务代码不变；`legacy-host/target/legacy-host-1.0.0.jar` |
| `services/document-service/**` | 独立 Boot 应用、独立 Flyway 历史 `V1__document_schema.sql`、无 security/thymeleaf/amqp/redis 依赖；默认端口 8097 |
| 构建脚本路径 | `Dockerfile`（按模块构建 jar）、`Dockerfile.jar` 默认 ARG、`compose.s03.yml` JAR_FILE、`Start-Local.ps1`、`scripts/Start-R4Preview.ps1` 仅随模块化调整制品路径 |

白名单外必要修复（记录“失败断言→必要性→最小范围→补测”）：

| 失败断言 | 原因 | 最小修复 | 复测 |
|---|---|---|---|
| `BoundaryPortsTest` 3 项、`MixedPersistencePerformanceTest` 1 项 `NoSuchFile src/main/...` | 模块化后测试 CWD 仍须为仓库根（解析适配依赖 `tools/`），静态源码断言路径失效 | 仅把 4 处常量/读取路径前缀改为 `legacy-host/src/...`，断言内容不变 | 两测试 5/5（1 跳过）；完整回归 167/167 |

## 2. document 服务实现（本批）

- 迁移 `V1__document_schema.sql`：`extraction`、`tariff_candidate(_page/_block)`、`source_document`、`document_task(_image/_directory)`、`tariff_rate_attachment(_row)`、`bill_candidate`（仅信封列）、`audit_event`、`document_outbox/inbox`、`identity_envelope_nonce`、`audit_quota_day`；业务表 `enable+force row level security` 与 `tenant_boundary` 策略；原件/候选页块/解析事实不可变触发器；`document_queue/document_backlog/recover_document_tasks/cancel_document_task/instance_document_bytes/document_handoff_queue` 系统函数；`document_task_guard` 终态保护。跨域外键不复制（测试断言 0 条指向 charge/parcel/tariff 的外键）。
- 受理与任务：`DocumentRepository.receive/receiveImages` 在同一本地事务写 `source_document` 字节与 `document_task`；`finish` 把候选、页/块证据、`READY` 与 `ExtractionReady` outbox 行放在同一本地事务；`handoff_status` 独立表达交接（本批只写 `PENDING`）。
- 解析适配：复制受限子进程 `DocumentParser` 与 PDF/DOCX/图片/XLSX 四个 worker，资源与恶意内容限制原样保留。
- 内部 API：`/internal/documents/receipts`、`receipts:images`、`tasks`、`tasks/{id}`、`tasks/{id}:cancel`、`candidates/{id}/pages|blocks`、页/块图片、`candidates/{id}/original`、`health`；每次动作先校验服务信封（HMAC-SHA256、动作/角色表、≤30 s、±5 s、nonce 唯一），再做本地资源范围判断；错误码与旧文案保持一致。
- 运行账号检查：启动时拒绝 superuser/BYPASSRLS/表 owner（`document.database-allow-owner` 仅本机隔离调试可放开）。

请求摘要约定（本批冻结，02-B facade 按此签名）：读操作与取消 `sha256("METHOD 路径(含查询串)")`；单件受理为原件字节 SHA-256；图片组为组身份 `sha256(kind+"\n"+Σ(sha+"\n"+文件名+"\n"))`，与受理算法一致。

## 3. 验收映射

| 验收 ID | 断言 | 实际证据 |
|---|---|---|
| V3-02-01 | 独立构建/启动/迁移/运行角色，只能访问 document DB | `verify.log` BUILD SUCCESS；独立启动 `result.json`：`migrations=1`、`runtimeRoleFlags=f,f`、`ownerRejectedAsRuntime=true`、health UP；`runtime-cross-domain.log` 显示运行账号访问原业务表不存在；`DocumentSchemaTest` 5/5 |
| V3-02-01 | 原件与受理同事务、逐件字节/SHA 相同 | `DocumentServiceTest.receiptEvidenceAndHandoffStayConsistent`（同内容重复上传同任务、单原件行、下载字节逐字节一致）；`imageGroupKeepsPerPartOriginalsAndLimits`（每张独立原件、逐件 SHA 对账、`bill_candidate` 1 行） |
| V3-02-02（基础） | 服务信封签名/受众/篡改/时效/重放/跨 space | `envelopeRejectsTamperExpiryReplayAndCrossSpace`：篡改 actor 401、过期 403、nonce 重放 409、跨 space 404、缺信封 400；authority 远程复核与撤权反例在 02-B |
| V3-02-03（基础） | PDF/DOCX/图片组解析适配与上传限制 | `receiptEvidenceAndHandoffStayConsistent`（PDF TEXT 页）、`docxAdapterKeepsBlocksAndCancelLeavesNoCandidate`（DOCX 块）、`imageGroupKeepsPerPartOriginalsAndLimits`（2 页 OCR）；XLSX/文本/旧提取入口在 02-C |
| V3-02-04（基础） | 重复上传、取消不产生候选 | 同上：重复上传同任务；排队取消 `CANCELLED` 且无候选；`DocumentSchemaTest` 验证终态不可回退、`cancel_document_task` 系统终止 |

限制反例（实际断言）：单件 >20 MiB → 413；单张图片 >10 MiB → 413；图片 11 张 → 400；非 PNG/JPEG 头 → 400；同键同内容 → 同任务；跨 space 原件/证据 → 404。

## 4. 完整回归

| 套件 | 结果 |
|---|---|
| `legacy-host`（过渡单体） | 167 运行，0 失败，0 错误，8 跳过 |
| `document-service` | 9 运行，0 失败（`DocumentSchemaTest` 5、`DocumentServiceTest` 4） |
| 构建 | `.\mvnw.cmd -B clean verify -Daudit.testcontainers=true`，BUILD SUCCESS |

环境：Docker Desktop + `work/v3-microservices/C/docker-relay.ps1`（127.0.0.1:2375）；隔离容器 `audit-v3-02-doc-pg`（55437，已删除）；未触碰 8086/8087 用户实例、历史 preview 卷与用户库；未开模型调用、未真实外发。

## 5. 未做与下一批

- 未做：authority 远程复核、多进程 claim/恢复实测、outbox 发布与 audit inbox 映射、facade 代理与旧 URL、同步文本/XLSX/附件/账单旧入口、配额唯一权威、浏览器链路、历史数据复制与单写切换（分别属 02-B/C/D）。
- 已知缺口（按契约保留）：`READY` 与候选跨服务可见性由 `handoff_status` 表达，本批只到 `PENDING`，`DELIVERED` 需 02-B 的 outbox/inbox 收敛。
- 下一动作：V3-02-B（AUTH 过渡 authority 客户端、远程任务/原件访问、多进程 claim 与恢复、outbox→inbox 与旧 ID 映射、交接失败反例）。
