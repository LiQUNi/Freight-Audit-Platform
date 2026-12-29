# P6 Intent：Legacy 兼容、余项清账与最终交付

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

legacy-host 仍含大量源码，远端默认 true 不代表 fallback 可删；配额、Batch、历史案件及文档兼容路径不能遗漏。

**成功定义：**完成保留 legacy-host 的持久层迁移，明确基础设施例外并对整仓业务 SQL 零直接 JDBC 和回归性能给出可复核结论。

## 范围

legacy-host 保留业务所有 01 条目（除 P1 明确基础设施）；AuditStore.jdbc() 转发、quota 及未映射调用，最终跨模块扫描与文档更新。

## 前置条件

P5 PASS；P0 的 legacy 范围与基础设施白名单确认；每个兼容路径仍具备合法 owner 和可测试入口；退役必须另有授权。

## 非目标

不恢复旧写者、不删真实历史数据/旧表，不因重复代码做全站重构，不移除 JDBC driver/Batch/Flyway，不自动部署或推送。

## 风险和退出

K14–K18、全部前置风险回归。不能为达到零 JDBC 指标把角色 DDL/安全代理塞进业务 Mapper。若退役选择变更，更新决策及范围，而非自动删文件。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
