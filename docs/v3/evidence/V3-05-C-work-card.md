# V3-05-C 工作卡：宿主组合切换与普通账号全链

- 阶段/批次ID、状态：V3-05-C，IN_PROGRESS。前置：V3-05-B PASSED（`03b8171`）。
- 用户授权原文/范围、提交权限、阶段前置证据：同 B；“完整完成 05”，含每批门禁后本地提交；不含 push/部署用户实例/真实外发/付费模型。
- 分支/base HEAD、保护：`v3/microservices`，base HEAD `03b8171`；不 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：宿主 `Cases`/`RecoveryController`、`AuditApplicationService`（LEGACY open/edit/submit/generate/download/detail/caseRedirect）、`QueueComposer`、`WorkspaceRepository`、`WorkspaceApplicationService.approve` 仍读写宿主 `dispute_*`。C 批改为默认调用 dispute 服务，页面/JSON 形状不变；捕获返回宿主 503 时不回退写库。
- 本批输入/输出、状态/错误/超时/幂等语义：输入=dispute 内部契约 1.0（B 批）、宿主现有控制器/服务签名、workspace.js 使用的字段。输出=`disputeremote/DisputeServiceClient`（签名信封、GET 摘要、60s 超时）、`DisputeReplies`、`DisputeRemote`、`DisputeDeniedException`/`DisputeUnavailableException`、服务分支与错误映射。语义：`dispute.remote.enabled` 默认 true 但需 base-url + 共享密钥才生效；未配置=本地旧路径（仅回退演练、不双写）；403/409/400 原样透出，5xx→503。
- 数据 owner、受影响契约版本与消费者：写 owner=dispute；宿主不再写案件/核销表；详情页/队列/工作台通过只读组合读取；`GET /api/cases/{id}/download` 改由 dispute 校验空间。
- 允许文件：`legacy-host/src/main/java/com/example/freightaudit/disputeremote/**`（新）、`dispute/{DisputeRemote,DisputeService,CaseApplicationService,RecoveryApplicationService}.java`、`ingestion/{AuditApplicationService,QueueComposer,WorkspaceRepository}.java`、`web/ErrorAdvice.java`、`src/main/resources/application.properties`、相关测试调用点、`services/dispute-service` 三个只读端点与 `drafted` 字段、`docs/v3/evidence/V3-05-C-*.md`、`docs/v3/ledger.md`。排除：V1～V51 迁移、部署脚本、用户实例。
- 白名单外必要修复：无；`WorkspaceRepository` 因远程不可在事务内执行，改为事务外只读组合并单独标记 `casesUnavailable`（记录于报告）。
- 全局不变量、spec 验收 ID：V3-05-01（宿主零写入 dispute 域）、V3-05-02/03（页面动作仍走同一事务边界与准入）、V3-05-06（角色/禁止自审由 dispute 复核）、V3-05-08（普通账号浏览器全链）。
- AUTH/FIN 决策状态：不新增语义；远程拒绝保留原状态码与文案。
- 隔离进程/端口/库/账号：复用 `work/v3-microservices/E` 隔离编排（独立容器 + 非 8086/8087 端口），新增 dispute 进程与环境变量；仅操作本次创建资源。
- 基线/失败反例：B 批前宿主写自己的 `dispute_case`；C 批若 dispute 不可达必须 503，不得回退写宿主（避免双写）。
- 实施步骤、迁移/单写切换/在途任务/回退：C 默认远程 + 本地开关；迁移/复制仍在 D。
- 退出条件、风险、阻塞：退出=宿主 200+ 测试通过（本地路径）、隔离多进程下普通账号完成「建案→送审→复核→登记→回执→到账→结案」与 LEGACY 流程、浏览器检查通过、报告与 ledger 更新、逐文件提交。风险=读写形状漂移（用 CaseRows 与页面字段对齐，D 对账兜底）；远程单点（503 明确，不静默）。
- 实际执行记录、证据与提交：见 [V3-05-C 报告](V3-05-C-report.md)。
- 下一动作/交接：V3-05-D 迁移与单写切换。
