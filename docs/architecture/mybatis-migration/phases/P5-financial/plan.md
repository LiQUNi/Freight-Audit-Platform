# P5 Plan：索赔准入、案件状态与资金核销

状态：NOT_STARTED；当前仅规划。前置：P4 PASS；RLS、sourceVersion、正式结果及事实修订、并发与 recovery 基线有效；跨服务现行 FIN 契约明确。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P5-A audit 准入与源变动 | ClaimGuardRepository.acquire/bind/release/query、SourceMutationRepository.addAdjustment/resolveAdjustment 等；锁同 charge line、版本检查。 | J0477–J0503 | ClaimGuardMapper、SourceMutationMapper、真实 PG 并发测试 | P5-01 |
| P5-B dispute 建案与绑定重试 | CaseRepository.create/compensateBindFailure/requireAdmission、ClaimBindingRepository、BindingRetryWorker；同 attempt/claimKey、远端超时恢复。 | J0698–J0699、J0711–J0714、J0721、J0759–J0771 | CaseWriteMapper/ClaimBindingMapper、实际 HTTP+DB 故障测试 | P5-01、P5-04 |
| P5-C 案件状态机与 Legacy case | CaseRepository.update/submit/approve/reopen/register/cancel/close 等、LegacyCaseRepository；保留本地锁、CAS、审计；资金共享函数不改变。 | J0715–J0720、J0722–J0730、J0742–J0743、J0772–J0779 | CaseWriteMapper/LegacyCaseMapper、状态/权限/并发测试 | P5-02 |
| P5-D 回款、冲正与余额 | CaseRepository.decision/payment/reverse/paid，RecoveryRepository、lockDifference/confirmedDifference/allocationLimit/lockCase 等共享事务读；保持原修订和核销。 | J0731–J0741、J0747–J0758、J0780–J0790 | RecoveryMapper、CaseWriteMapper、真实金额断言和并发测试 | P5-03、P5-04 |
| P5-E 跨服务综合验收 | 普通账号真实 audit→dispute 建案/认可/回款/冲正；源变动争抢、非法越权、远端超时恢复与回退。 | 无直接 J 条目（门禁/集成验证） | 证据、测试及必要最小修复 | P5-01～04 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不新增索赔资格，不把登记当送达，不改币种/舍入或删除业务检查；禁止跨库 JOIN、共享 DAO、改 HTTP 契约；不拆资金事务。

K08/K10/K13，资金不变量一项失败即停，不能降低验证或账款修正来过关；共享 lock/event 方法归 P5-C/D 需工作卡一次性明确以免双迁。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
