# P6 Spec：Legacy 兼容、余项清账与最终交付

状态：待验证；下列验收不得通过降样本/改预期/跳过真实组件来满足。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 业务不变量与验收

| 验收 ID | 主题 | 必须达到的证据及断言 |
|---|---|---|
| P6-01 | legacy 等价 | G01–G04、R01–R09、F01–F08 按实际兼容入口执行；默认远端、禁用路径及 owner 检查不变，不能复活退役写者。 |
| P6-02 | 配额及基础设施 | Q01/T07/R08：SharedModelQuota epoch/Redis Lua 故障拒绝、quota 限额及配额边界、Batch 角色保持；所有基础设施直接 JDBC 均按批准白名单。 |
| P6-03 | 清账 | 01 全部 J ID 有 Mapper statement 或有证据的例外/获授权退役；新增调用另登记，重新静态扫描 jdbc/db/Connection/PreparedStatement/.jdbc()，业务直接访问为零。 |
| P6-04 | 全量交付 | T/G/R/F/Q/P 全组、同源完整离线回归、真实普通账号浏览器、真实 PG/Rabbit/Redis、故障、隔离升级/回退及相同数据性能；保留分母、失败与历史证据。 |
| P6-05 | 交接与 Git | 明确文件与证据 hash，符合 AGENTS/validation 的 READY_TO_COMMIT/本地 commit/SHA 检查，未授权不 push/部署。 |

## 阶段出口

- 各必选子批按顺序独立验收；本阶段所有上表断言有同源实际证据、失败/跳过保留。
- 如获实施授权，按 AGENTS/V3 validation 运行受影响定向测试、完整离线回归及相关普通账号、隔离升级/回退、必要故障与性能验证；P0 不实施代码变更。
- 未经授权不得改迁移/业务状态/数据写者；仍有关键未知或基准未过则 BLOCKED，不得作为下一阶段基线。
- 实际 Mapper/SQL ID、源码 hash、测试分母、环境与结果在工作卡、台账及交接记录。

下一步：[plan](plan.md)。
