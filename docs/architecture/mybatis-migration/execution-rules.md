# 迁移专用执行门禁（规划）

适用本目录 P0–P6；不替代 [AGENTS](../../../AGENTS.md)、[V3 不变量](../../v3/invariants.md)、[服务契约](../../v3/service-contracts.md)、[验证规范](../../v3/validation.md)、有效 ADR。P0 复核 01 的实际源码和调用链；02 技术架构及 04 测试矩阵是本项目迁移设计，不自动覆盖业务契约。规划与实施严格分开。

## 工作流

1. 明确用户授权的 P 阶段/连续范围与 commit 权限；“继续”仅接续已有效授权未完成批次。确认上一个阶段 PASSED；只允许一个批次 IN_PROGRESS。无授权不开启服务/测试/数据库。
2. 核对当前分支/HEAD、git status --short、git diff 和 git diff --cached；已有用户/旧审计文件不能覆盖；实施分支由用户或独立分支约定，禁止自动 stash/reset/clean 或改写已引用历史。复制 [工作卡模板](../../v3/templates/work-card.md) 生成实际批次工作卡；记录允许文件逐一列出、数据 owner、完整入口与调用链、J IDs、Mapper statementId、异常/事务/锁语义、验收 IDs、源树与证据。
3. 只在确认归属的本次隔离环境测量，记录 Compose project、端口、数据库、runtime role、volume、queue、标签以及版本锁。不得读/打印真实凭据、运行收费模型、真实外发，禁止操作用户 8086/8087 与任何在用库。临时文件/原始证据按现 AGENTS 放 work/v3-microservices/mybatis-migration 与 reports/v3-microservices/mybatis-migration，正式 Markdown 归本目录；目录中的命令仅后续授权可执行。
4. P0 先运行旧 JDBC 基线，按 04 原始测量/测试协议；旧源码无业务变更。后续每批先运行失败反例/相关基线，再实施最小 Mapper 替换，同事务内允许现有 JDBC 与 MyBatis 混合（不得新增业务直连），不提前重构后续模块。若调用链要求扩白名单：记录失败断言→实际调用链→必要性→最小范围→补测；涉及产品含义、授权、安全、资金、删除或兼容性冲突停止该部分并请用户决策。
5. 每小批执行该 spec ID、相关 T/G/R/F/Q/P 断言及受影响前序回归；真实 PG/RLS/锁/资金、Rabbit、Redis、普通账号和故障用例按 04，不以 mock/HTTP 200 替代数据库断言。不削弱锁、CAS、tenant/actor 条件、金额检查、唯一约束、Outbox/Inbox、任务角色、源闭包、撤权。历史版本/失败保持只读。
6. 阶段出口要求完整离线回归、相关普通账号浏览器、要求的真实组件/故障/隔离升级和回退；基线与目标同样本/硬件/环境/资源/并发/版本，实际分母、跳过、失败、指标、原始数据和摘要完整保留。不得根据编译/静态源码宣称性能等价。
7. 在授权和门禁均满足后方可 READY_TO_COMMIT；逐文件暂存（不 git add . / -A），检查 cached diff、check、stat、source tree/tested hash、证据，核验本地 commit SHA。一个实施完整阶段按 AGENTS 默认含门禁后的本地提交，但本轮仅写文档，未授权提交。测试后源码变化必须按影响重验。Push/merge/tag/release/部署真实实例每次独立授权。P0 是基线阶段、不造出业务实施 commit；若明确授权纯文档提交遵守 AGENTS 纯文档门禁。
8. 把实际完成/未完成、命令结果、source hash、证据、阻塞、下一动作写入 [ledger](ledger.md) 和 handoff；环境不足或安全/资金断言未过标 BLOCKED，不当成功基线。实施批次状态沿用 V3 validation；准备阶段 P0 用 NOT_STARTED / IN_PROGRESS / BLOCKED / PASSED 的证据性状态，若有文档 commit 授权另记录实际门禁/提交，不虚构 SHA。

## 范围稳定性及 SQL 原则

- 维持四独立业务服务 data owner，gateway 不直连 DB，legacy-host 不恢复旧权威写者；不共享 Repository/JAR/SqlSession 走跨库写。
- 禁止改历史迁移、RLS policy/role grants、触发器、既有数据结构来“适配”MyBatis；如确有不可同时满足的必要性，记录对应约束、验收 ID、最小方案及风险，另行决策。
- 保留 set_config(...,true) 的事务连接，禁止 session 全局 tenant 绑定，Mapper 缓存按 02，row lock、RETURNING、影响行数、SQLState、timeout、READ ONLY 与 REQUIRES_NEW 等语义原样；BATCH flush 不是 commit，避免同事务 ExecutorType 冲突，立即 CAS 用 SIMPLE 或等价集合 SQL。
- 01 的 923 条基线调用只是一种静态位置口径；06 为每条唯一计划批次，不代表可达性/已迁移。动态或共享方法须追踪调用者与同事务消费者，P0 后更新归属和证据（保留历史计数），同一次迁移不得多批重复改。结尾逐项核对原 J ID、目标 statementId/批准例外/获授权退役，并扫描新增位置。
- 性能阈值未被批准前只做对比与报告，不能自行调松/称 PASS。任何业务/安全/资金断言优先于性能指标。
