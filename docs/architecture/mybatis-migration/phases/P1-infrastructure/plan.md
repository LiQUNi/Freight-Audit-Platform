# P1 Plan：MyBatis 基础设施、事务与 RLS

状态：NOT_STARTED；当前仅规划。前置：P0 通过；真实基线、例外及版本选择确定；逐服务检查实际 Bean、starter/core 解析，必要官方资料核实。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P1-A 工厂与事务 wiring | 核对 A/L MyBatisPersistenceConfiguration；D/F/I 配置 POM/工厂/MapperScan；Same DataSource/SpringManagedTransactionFactory。 | 无直接 J 条目（门禁/集成验证） | 各模块 POM、MyBatis persistence configuration、真实组件 wiring 测试 | P1-01 |
| P1-B scope/角色专项 | TenantDataSource、TenantTransactions/TenantScope、RoleCheck、RuntimeDatabaseGuard/Provisioner；TenantContextMapper 的 set_config；验证旧代理/REQUIRES_NEW、系统函数。 | J0411–J0422、J0425–J0427、J0469、J0687–J0691、J0697、J0791–J0794、J0887–J0888、J0893 | security/context 配置、mapper/XML、RLS 测试；管理 DDL 默认仅审查 | P1-01、P1-02、P1-04 |
| P1-C 类型/异常与安全门禁 | UUID/数组/JSONB/时间、null、count、缓存、超时、错误翻译；覆盖多线程/池复用、普通账号/worker。 | 无直接 J 条目（门禁/集成验证） | 类型处理器、映射测试、事务/RLS 集成用例 | P1-01～04 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不删除 RLS/代理、不引入共享跨库工厂、不同时更换 Spring 事务管理器或升级框架；不移除 JDBC driver/Flyway/Batch。

K01–K03、K09–K11、K13、K15、K17。若同连接或 RLS 失败，不允许迁移一条业务写。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
