# P4 Spec：异步复算、任务租约与 Outbox

状态：待验证；下列验收不得通过降样本/改预期/跳过真实组件来满足。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 业务不变量与验收

| 验收 ID | 主题 | 必须达到的证据及断言 |
|---|---|---|
| P4-01 | 提交与闭包 | R06/R08：同 input request 并发，合法唯一 active run、源 facts/manifest 及锁序不变；dispatch 和 trigger outbox 同事务；新旧发布值可见。 |
| P4-02 | 认领与 fencing | R04/T01/T02：claim UPDATE RETURNING 多列同语句、旧 token/owner CAS 0，旧执行者整块回滚；续租及 dispatch horizon。 |
| P4-03 | 分块原子性 | R01/R02：0/1/499/500/501/1000/1001 边界；expected/assessment/finding/commitChunk 同事务，每处故障注入比较行数、金额、摘要、checkpoint；flush 不是 commit。 |
| P4-04 | 恢复与发布/取消 | R03/R05/R09：硬停后恢复、完成与取消竞争、权限撤销/DB故障、终态与旧 published_run_id；只合法完成发布，重投不重写。 |
| P4-05 | 异步可靠性 | R07/R08：确认/拒绝、broker outage、未 ACK、重复投递/lease、持久 finish/defer 先于 ACK；all/web/worker 及 db/rabbit 角色; 指标与日志不泄密。 |
| P4-06 | 基准与回退 | P01–P06：同资源同样本比较批量 SQL/round-trip/耗时/吞吐/内存/连接等待；旧版本恢复 checkpoint/outbox，保留失败证据。 |

## 阶段出口

- 各必选子批按顺序独立验收；本阶段所有上表断言有同源实际证据、失败/跳过保留。
- 如获实施授权，按 AGENTS/V3 validation 运行受影响定向测试、完整离线回归及相关普通账号、隔离升级/回退、必要故障与性能验证；P0 不实施代码变更。
- 未经授权不得改迁移/业务状态/数据写者；仍有关键未知或基准未过则 BLOCKED，不得作为下一阶段基线。
- 实际 Mapper/SQL ID、源码 hash、测试分母、环境与结果在工作卡、台账及交接记录。

下一步：[plan](plan.md)。
