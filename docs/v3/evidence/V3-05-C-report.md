# V3-05-C 报告：宿主组合切换与普通账号全链

- 批次：V3-05-C（实现）；authorization 见[工作卡](V3-05-C-work-card.md)。base HEAD `03b8171`。
- 结论：宿主默认把案件/核销动作与读取交给 dispute 服务，页面与 JSON 形状不变；宿主 dispute 表零写入；dispute 不可达时 503 且不回退写库。

## 1. 交付物

| 类别 | 内容 |
|---|---|
| 远程客户端 | `disputeremote/DisputeServiceClient`（HMAC 信封、GET 摘要覆盖 `METHOD 路径`、20s 信封有效期、60s 调用超时）、`DisputeReplies`（非 2xx 保留状态码/中文提示）、`DisputeDeniedException`/`DisputeUnavailableException` |
| 组合 | `dispute/DisputeRemote`（案件、核销、LEGACY、`caseRecord/prior/runCases` 只读组合）；`CaseApplicationService`/`RecoveryApplicationService`/`DisputeService` 远程分支；`AuditApplicationService.detail/download/caseRedirect`；`QueueComposer.cases`；`WorkspaceRepository` 案件列表 |
| 开关 | `dispute.remote.enabled`（默认 true）+ `DISPUTE_SERVICE_URL` + 共享密钥；任一缺失自动走本地旧路径（回退演练，不双写） |
| dispute 只读端点 | `POST /internal/dispute/cases/by-shipment`、`/prior`、`/run-summary`；列表项补 `drafted` |
| 错误 | `ErrorAdvice` 新增 dispute 503/业务拒绝映射；远程拒绝不改写本地状态 |
| 文档 | 本报告、工作卡、ledger §12 |

## 2. 关键行为

- **单写者**：所有案件/占用/回执/到账/登记写入经 `DisputeRemote` 落到 dispute 库；宿主 `dispute_*` 表在远程模式下不参与读写（详情页/队列/工作台改为远程只读组合）。
- **只读组合**：详情页一次 `by-shipment` + 一次 `prior`；队列按 run 取 `run-summary`；工作台案件列表每请求一次 `GET /internal/dispute/cases`，失败只置空并标记 `casesUnavailable`，不影响其余面板。
- **LEGACY**：`open/edit/submit/generate/download/approve` 经 dispute；`generate` 仍在宿主调用模型（额度/脱敏不变），事实取 dispute 案件 + audit 结果。
- **无事务包远程**：`DisputeService` 的本地写入改用 `TransactionTemplate`，远程分支不在数据库事务内；`WorkspaceRepository` 的案件列表移出快照事务。
- **拒绝语义**：403/409/400 原样透出；5xx/连接失败→503，明确提示“dispute 服务不可达”，不返回陈旧数据。

## 3. 隔离验收（真实多进程）

脚本：[c-run.ps1](../../../work/v3-microservices/05/c-run.ps1)（容器 `dispute-v3-05-c-pg`，标签 `audit.scope=v5-isolated`，端口 55449/8064/8065/8067/8068/8160/8169；不使用 8086/8087）。
结果（`reports/v3-microservices/V3-05/C/<stamp>/`，由 `.gitignore` 忽略，摘要见下）：

| 检查 | 结果 |
|---|---|
| 普通账号注册/建企业/邀请 REVIEWER+LOGISTICS+CASHIER/切换 | 通过 |
| 合同 C-C05 上传/映射/送审/复核/发布；关系导入 2 运单；复算 COMPLETED 2/2 | 通过 |
| 关系案件：建案→送审→复核→登记→全额回执→到账→结案 | CLOSED，claim=9.12，remaining=0 |
| LEGACY：样例批次→open→函件保存→登记→回执→到账 | requested=14.5，paid=14.5，remaining=0，状态保持 DISPUTE_SENT（旧口径） |
| 宿主 dispute 表写入 | `dispute_case/case_allocation/confirmed_difference/carrier_decision/refund_entry/claim_registration` 全部 0 行 |
| dispute 事实 | cases=2、allocations=1、differences=1、decisions=2、entries=2、registrations=1、bindings=1 |
| 详情页渲染 | `/shipments/<run>/<tracking>` 200，包含运单号与案件区块 |
| dispute 停机 | `/api/cases`、`/api/recovery` 均 503 且提示 dispute；宿主 dispute 表仍 0 行 |
| dispute 重启 | 案件列表恢复 200 |
| 浏览器（Playwright，真实 Chromium） | 登录→组织页切到 C05 企业→`/cases` 显示 2 行、共 2 件→`/cases?case=<id>` 详情面板 479 字符，含“已结案”和金额；截图/证据在 `reports/v3-microservices/V3-05/C/browser/` |

## 4. 回归

- 宿主定向：`-Dtest=WorkspaceRepositoryTest,QueueComposerTest,CaseWorkflowTest,CaseSearchTest,CaseReadModelParityTest,RecoveryRepositoryTest,ApplicationFlowTest -Daudit.testcontainers=true` → 41/41 通过。
- 全量宿主套件此前 193 项中仅 2 项失败：`WorkspaceRepositoryTest`（已修复并复测通过）与 `ReconciliationRabbitHttpTest`（`NoClassDefFound`，增量编译残留，`clean` 后需复核；D 批全量 verify 覆盖）。
- dispute 18/18、audit 39/39、identity 14/14（B 批结果，未受 C 影响）。

## 5. 已知边界

- 队列/工作台的 `QueueRepository` 本地 SQL 仍在，仅当 `audit.remote.enabled=false` 时使用（回退演练）。
- 深度链接 `/cases/{id}` 不是既有路由，案件详情使用 `/cases?case=<id>`（与本批无关，浏览器验收按真实路由执行）。
- dispute 故障时工作台案件列表为空并标记，属于**可见降级**；不影响审计/合同面板。

## 6. 下一批

V3-05-D：隔离复制历史案件→dispute、双向对账、停宿主写权限、切默认远程后的全量回归与交接。
