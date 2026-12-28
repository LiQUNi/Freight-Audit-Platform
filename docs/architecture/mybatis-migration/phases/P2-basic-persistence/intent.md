# P2 Intent：普通查询、身份与文档服务

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

查询和 DTO 映射较适合先迁；但 identity 登录/撤权与 document 原件、lease、候选和交付不可降格为普通 CRUD。

**成功定义：**用实际入口建立可复用的 CRUD/动态 SQL/DTO 映射范式，保留身份权威与文档原件/任务一致性。

## 范围

现行业务服务 audit/dispute 纯读入口、identity 持久层、document 全业务存储（流式字节、任务状态、handoff）；legacy-host 业务兼容路径统一 P6 处理。

## 前置条件

P1 所有真实断言过关；P0 逐项确认读方法无锁、无副作用、无准入依赖，未知项归后续专项批次。

## 非目标

不变更 Session/CSRF、身份/文档契约、外部模型与解析边界、不移对象存储；不迁移 audit/dispute 核心写。

## 风险和退出

K02/K03/K09/K10/K11/K12/K13/K14。C/D 同一原事务的语句可混合 JDBC/Mapper，不能拆事务；若 C/D 无法独立通过则收敛为同一批。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
