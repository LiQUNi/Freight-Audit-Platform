# P6 Plan：Legacy 兼容、余项清账与最终交付

状态：NOT_STARTED；当前仅规划。前置：P5 PASS；P0 的 legacy 范围与基础设施白名单确认；每个兼容路径仍具备合法 owner 和可测试入口；退役必须另有授权。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P6-A legacy 合同/文档/身份兼容 | DocumentEventInbox、CandidateEvidence、ContractRepository、DocumentTaskRepository/Worker、RateAttachmentGate、TariffRateAttachmentRepository、SourceDocuments、InvoiceExtractionService、BillCandidateRepository。 | J0001–J0005、J0018–J0119、J0211–J0216、J0230–J0234、J0246–J0263 | 独立 legacy mapper/XML 与兼容测试 | P6-01 |
| P6-B legacy 读模型和复算 | AuditBatch、AuditApplicationService、AuditStore、QueueComposer/Repository、WorkspaceRepository、ParcelImportApplicationService、ParcelRelationRepository、ReconciliationDispatch/OutboxRepository、AlertRepository；保留远端/fallback 与角色边界。 | J0006–J0017、J0186–J0210、J0217–J0229、J0235–J0245、J0264–J0410 | 独立 legacy mapper/XML、查询/分块/MQ 恢复测试 | P6-01、P6-03 |
| P6-C legacy 索赔、回款与配额 | CaseRepository、DisputeService、RecoveryRepository、SharedModelQuota；资金/Redis 独立验证。 | J0120–J0185、J0423–J0424 | Case/Recovery/Quota Mapper 与对应测试 | P6-01、P6-02 |
| P6-D 零残留清账 | 全仓 grep/Java 引用核对 01/06、去掉 AuditStore.jdbc() 子路径、逐项确认批准的白名单，README 与证据说明。 | 无直接 J 条目（门禁/集成验证） | 必要 Mapper/调用者修复、审计台账与项目 README 的持久层说明 | P6-03 |
| P6-E 整体回归/性能/回退/交接 | 全部模块、普通账号、角色、真实组件、基准性能与部署副本回退；工作树、证据、commit 门禁检查。 | 无直接 J 条目（门禁/集成验证） | 测试/证据与文档；真实实例发布不在授权内 | P6-04、P6-05 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不恢复旧写者、不删真实历史数据/旧表，不因重复代码做全站重构，不移除 JDBC driver/Batch/Flyway，不自动部署或推送。

K14–K18、全部前置风险回归。不能为达到零 JDBC 指标把角色 DDL/安全代理塞进业务 Mapper。若退役选择变更，更新决策及范围，而非自动删文件。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
