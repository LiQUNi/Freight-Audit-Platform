# P4 Intent：异步复算、任务租约与 Outbox

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

claim UPDATE RETURNING、lease/fencing、chunk checkpoint、发布/取消竞争、Outbox trigger 和 Rabbit ACK 都有特定时序，不能按表机械迁移。

**成功定义：**迁移复算、任务状态和可靠消息，保持 500 票实际事务边界、旧结果、终态和恢复。

## 范围

A ParcelRelationRepository run/manifest/lock/run 写与恢复、AuditStore run/result/event、AuditBatch、InternalAuditRunController、ReconciliationDispatchRepository、ReconciliationOutboxRepository、ReconciliationDispatchWorker、ReconciliationRabbitTransport、AlertRepository task 写。

## 前置条件

P3 PASS，源事实/合同一致且输入闭包测试通过；P1 同连接已证实；用真实 PG+Rabbit 和双 worker，锁定基准。

## 非目标

不更换 Rabbit、任务协议、触发器、角色/租约机制；不把 500 票块放进全 run 事务，不拆 RETURNING，禁止逐条 SIMPLE mapper 写入，不改 Spring Batch 元数据。

## 风险和退出

K04–K07、K10/K12/K13/K15。跨批共享 Mapper/SQL 仅一个 owner，P4-A/E 或 B/E 耦合必须保持混用同连接；无法独立验证时先停并合并必要原子小批，不可跳验。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
