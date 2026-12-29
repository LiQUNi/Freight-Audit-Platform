# P1 Intent：MyBatis 基础设施、事务与 RLS

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

TenantDataSource 代理会初始化 scope；SqlSessionTemplate 可能在事务外自动提交，换 DataSource/执行器/缓存都会改变连接、锁和回滚行为。

**成功定义：**先证明 JDBC 和 MyBatis 在混合阶段使用相同事务连接与原有租户边界，并建立后续可复用映射规范。

## 范围

各服务的 DataSource/事务 Bean、MyBatis 配置、scope/context adapter、类型处理与角色 guard；三服务补充已锁定兼容 MyBatis 依赖；不触及业务 CRUD。

## 前置条件

P0 通过；真实基线、例外及版本选择确定；逐服务检查实际 Bean、starter/core 解析，必要官方资料核实。

## 非目标

不删除 RLS/代理、不引入共享跨库工厂、不同时更换 Spring 事务管理器或升级框架；不移除 JDBC driver/Flyway/Batch。

## 风险和退出

K01–K03、K09–K11、K13、K15、K17。若同连接或 RLS 失败，不允许迁移一条业务写。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
