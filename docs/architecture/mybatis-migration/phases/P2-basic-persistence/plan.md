# P2 Plan：普通查询、身份与文档服务

状态：NOT_STARTED；当前仅规划。前置：P1 所有真实断言过关；P0 逐项确认读方法无锁、无副作用、无准入依赖，未知项归后续专项批次。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P2-A 普通业务查询 | A/AuditStore 的纯读、QueueRepository、InternalAuditQueryController、AlertRepository 纯读；D/CaseRepository 仅确认无锁的查询。 | J0507–J0508、J0511–J0513、J0517–J0527、J0681–J0684、J0692–J0695、J0700–J0710、J0744–J0746 | Query Mapper/XML、DTO/resultMap、原调用者最小修改 | P2-01、P2-04 |
| P2-B identity | IdentityAuthority、IdentityDirectory、InternalIdentityController：每个方法的权限与事务。 | J0889–J0892、J0894–J0923 | IdentityAuthorityMapper/IdentityDirectoryMapper、内部 API 集成测试 | P2-02 |
| P2-C document 原件与候选 | DocumentRepository、CandidateWriter、BillExtractionService、RateAttachmentService 的流、候选及附件；保留 quota、文件 IO 异常。 | J0795–J0813、J0822–J0870、J0872–J0885 | DocumentMapper/CandidateMapper/ExtractionMapper/RateAttachmentMapper、流处理器与测试 | P2-03、P2-04 |
| P2-D document 任务与交付 | DocumentTaskWorker、DocumentEventPublisher、EnvelopeVerifier；与 DocumentRepository 的 READY、handoff、租约共同验证。 | J0814–J0821、J0871、J0886 | Task/Handoff/Envelope Mapper、Worker/Publisher 局部改动与测试 | P2-02、P2-03 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不变更 Session/CSRF、身份/文档契约、外部模型与解析边界、不移对象存储；不迁移 audit/dispute 核心写。

K02/K03/K09/K10/K11/K12/K13/K14。C/D 同一原事务的语句可混合 JDBC/Mapper，不能拆事务；若 C/D 无法独立通过则收敛为同一批。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
