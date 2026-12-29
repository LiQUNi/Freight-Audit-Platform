# P4 Plan：异步复算、任务租约与 Outbox

状态：NOT_STARTED；当前仅规划。前置：P3 PASS，源事实/合同一致且输入闭包测试通过；P1 同连接已证实；用真实 PG+Rabbit 和双 worker，锁定基准。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P4-A 复算查询、任务提交与闭包 | RunMapper：run/startRun/freezeRunInput/manifest/lockInput；request 与 dispatch INSERT/trigger 协同；AuditStore.requireRun、run 列表按实际入口。 | J0504、J0587–J0596、J0646–J0653 | RunMapper/DispatchMapper、原 Repository/Controller 最小修改 | P4-01 |
| P4-B 领取与续租/接管 | claim RETURNING、lockRun、dispatch claim/claimDispatch；CAS 与 lock、租约时间；retain immediate row count。 | J0597–J0599、J0654–J0655、J0670 | RunMapper/DispatchMapper/OutboxMapper 和真实双 worker 测试（commitChunk 续租留 C） | P4-02 |
| P4-C 结果批量与 checkpoint | rating/expected/assessment/finding、batchExpected/Assessments/Findings、commitChunk、event；AuditStore.saveResult(s)；在原 500 票 tx 内原子写。 | J0509–J0510、J0515、J0548–J0560、J0600、J0628–J0631、J0643–J0645 | RatingWriteMapper/RunMapper/AuditResultMapper、批次故障测试 | P4-02、P4-03、P4-06 |
| P4-D 恢复、终态与发布取消 | cancelConfirmed/failRun/rejectQueuedAuthorization/completeRun/cancelRun/recoverRuns/resultDigest/eventOutside；restartDatasetRun/AuditBatch 恢复入口。 | J0428–J0439、J0514、J0601–J0614、J0696 | RunMapper、AuditBatch/Controller、发布取消/硬停恢复测试 | P4-04 |
| P4-E Outbox、MQ 与任务观测 | ReconciliationDispatchRepository.finish、Outbox claim/published/deferIfReady 及其他方法，Transport/Worker，AlertRepository 写；不重复 Java INSERT trigger。 | J0656–J0665、J0666–J0669、J0671–J0673、J0674–J0680、J0685–J0686 | DispatchMapper/OutboxMapper/AlertMapper、真实 Rabbit 故障测试 | P4-05、P4-04 |
| P4-F 阶段综合验收 | 不新增业务功能；从普通账号提交、双角色/双 worker、完整回归与 04 性能数据、回退恢复；确保前面组全部完结。 | 无直接 J 条目（门禁/集成验证） | 证据/测试，必要缺口按工作卡最小修复 | P4-01～06 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不更换 Rabbit、任务协议、触发器、角色/租约机制；不把 500 票块放进全 run 事务，不拆 RETURNING，禁止逐条 SIMPLE mapper 写入，不改 Spring Batch 元数据。

K04–K07、K10/K12/K13/K15。跨批共享 Mapper/SQL 仅一个 owner，P4-A/E 或 B/E 耦合必须保持混用同连接；无法独立验证时先停并合并必要原子小批，不可跳验。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
