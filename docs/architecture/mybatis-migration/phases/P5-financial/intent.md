# P5 Intent：索赔准入、案件状态与资金核销

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

跨库准入与持久绑定是业务协议，而不是一个跨库事务；回款/冲正不能靠最终一致性掩盖重复或超核销。

**成功定义：**将 audit 与 dispute 的资金业务持久层换为 Mapper，但保留正式准入协议、状态机、金额占用及审计一致性。

## 范围

A ClaimGuardRepository、SourceMutationRepository；D CaseRepository 写、ClaimBindingRepository、BindingRetryWorker、LegacyCaseRepository、RecoveryRepository；已迁纯读保持接口。

## 前置条件

P4 PASS；RLS、sourceVersion、正式结果及事实修订、并发与 recovery 基线有效；跨服务现行 FIN 契约明确。

## 非目标

不新增索赔资格，不把登记当送达，不改币种/舍入或删除业务检查；禁止跨库 JOIN、共享 DAO、改 HTTP 契约；不拆资金事务。

## 风险和退出

K08/K10/K13，资金不变量一项失败即停，不能降低验证或账款修正来过关；共享 lock/event 方法归 P5-C/D 需工作卡一次性明确以免双迁。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
