# P1 Spec：MyBatis 基础设施、事务与 RLS

状态：待验证；下列验收不得通过降样本/改预期/跳过真实组件来满足。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 业务不变量与验收

| 验收 ID | 主题 | 必须达到的证据及断言 |
|---|---|---|
| P1-01 | 同连接 | T01/T02：验证同一个 DataSource resource key、同事务 backend PID/txid，过渡 JDBC 与不同 Mapper 共享连接；失败整事务回滚，REQUIRES_NEW 外层恢复。 |
| P1-02 | 租户与权限 | T03–T07：set_config true 在首业务 SQL 前调用；同租户嵌套合法、跨租户拒绝，池/线程复用后无泄漏；普通账号非 owner/superuser/BYPASSRLS，系统函数权限不扩张。 |
| P1-03 | 映射/事务契约 | T08：STATEMENT local cache、禁二级缓存、正确 UUID/JSONB/BigDecimal/NULL/时间、只读、隔离、timeout、异常 SQLState、空/多行结果。 |
| P1-04 | 基础设施例外 | 仅经 P0 批准的角色检查、DDL、health/proxy、TypeHandler 等按白名单保留；scope bind 迁移证明等价后才替换；不因消 JDBC 降低安全。 |

## 阶段出口

- 各必选子批按顺序独立验收；本阶段所有上表断言有同源实际证据、失败/跳过保留。
- 如获实施授权，按 AGENTS/V3 validation 运行受影响定向测试、完整离线回归及相关普通账号、隔离升级/回退、必要故障与性能验证；P0 不实施代码变更。
- 未经授权不得改迁移/业务状态/数据写者；仍有关键未知或基准未过则 BLOCKED，不得作为下一阶段基线。
- 实际 Mapper/SQL ID、源码 hash、测试分母、环境与结果在工作卡、台账及交接记录。

下一步：[plan](plan.md)。
