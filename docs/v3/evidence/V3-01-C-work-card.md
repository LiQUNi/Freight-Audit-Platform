# 工作卡 V3-01-C：AUTH/FIN 契约、兼容与迁移/构建冻结

- 阶段/批次ID、状态：V3-01 / V3-01-C，IN_PROGRESS
- 用户授权原文/范围、提交权限、阶段前置证据：“现在授权完整执行 V3-01 阶段”；A/B 已完成。授权含门禁后本地提交。
- 分支/base HEAD：`main` / `e2fd3830`。
- 业务问题、真实入口→调用者→事务/SQL/下游：首次拆 document 前的身份桥（撤权/失联/重放）、audit↔dispute 来源与索赔并发、候选交接与确认的 schema/幂等/兼容、分域迁移与构建目录。
- 本批输入/输出：输入=A 依赖事实、B 端口与反例、现有源码；输出=[contracts](../contracts/README.md) 4 份契约 + README、ADR-002/003 补充、[migration §6](../migration.md)、[architecture §5](../architecture.md)、契约示例校验测试。
- 数据owner、受影响契约版本与消费者：schema 1.0；owner/consumer 与阶段见 contracts/README §2；不发布远程端点。
- 允许文件（显式清单）、排除项：新增 `docs/v3/contracts/*.md`、`src/test/java/com/example/freightaudit/ContractSamplesTest.java`；修改 `docs/v3/decisions/ADR-002*`、`ADR-003*`、`decisions/README.md`、`docs/v3/migration.md`、`docs/v3/architecture.md`、`docs/v3/README.md`、`docs/v3/ledger.md`。排除：源码业务逻辑、迁移 SQL、POM、配置。
- 白名单外必要修复：无。
- 全局不变量、spec验收ID及映射：V3-01-04（AUTH 逐字段/动作/时序/故障契约与关闭 02 决策）、01-05（FIN 双向依赖与 04 硬门）、01-06（schema/幂等/映射/兼容/N/N-1）、01-07（分域迁移/切换/回退、PG 原件、身份/配额归属、FK 替代）。示例校验由 `ContractSamplesTest` 承担。
- AUTH/FIN等决策状态、待用户决定项：协议技术细节冻结；撤权即时性/强制重登/OIDC 组件、重算减少后的金额政策、LEGACY 多币种、维护窗口仍 OPEN 且需用户批准；本批未改语义。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：仅文档与静态测试；无常驻资源。
- 基线/失败反例及原始输入：A 依赖事实（data-ownership）、B 反例（V3-01-B 报告）。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：①冻结 AUTH 协议与 02 范围；②冻结 FIN 候选与 04 硬门；③写 4 份契约（含示例/错误/幂等/兼容）；④写分域迁移、切换、在途与回退；⑤冻结构建目录与依赖规则；⑥示例可解析测试。无迁移执行。
- 退出条件、风险、阻塞与恢复动作：退出=01-04/05/06/07 的设计交付完成、OPEN 项明确、示例解析通过；风险=契约被误读为已实现（已显式声明）；阻塞=无。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：`ContractSamplesTest` 结果见 C 报告；被测源树=当前工作区。
- Git暂存文件清单、门禁、实际commit或未提交说明：随阶段门禁统一逐文件 stage。
- 下一动作/交接：D 批完整回归/浏览器/证据/交接。
