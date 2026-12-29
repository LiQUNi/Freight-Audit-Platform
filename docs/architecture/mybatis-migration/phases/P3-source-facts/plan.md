# P3 Plan：收费事实、合同、批量导入

状态：NOT_STARTED；当前仅规划。前置：P2 通过；文档交付与 audit 接收契约、历史合同、复算 input 依赖与 claim guard 当前行为确认。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

## 小批次顺序（仅同时一个 IN_PROGRESS）

| 批次 | 任务/入口与持久层实施 | J ID 归属（基线候选） | 允许路径类别（实施前细化为确切文件） | 验收 |
|---|---|---|---|---|
| P3-A 合同与候选投影 | ContractRepository、TariffAttachmentRules/Store、BillCandidateRepository、DocumentEventInbox；ParcelRelationRepository 的合同、input/usedContracts 查询（共享调用者保留权限与 tx）；ContractWriteMapper/TariffAttachmentMapper/BillCandidateMapper/DocumentInboxMapper。 | J0440–J0468、J0470–J0476、J0528–J0547 | 对应 repository/rules 与 Mapper/XML、合同/Inbox 测试 | P3-01、P3-02 |
| P3-B 导入/源事实/调整查询写 | ParcelRelationRepository 的 statement、chargeLine、revision、input 等；AuditStore.importDataset、ParcelImportApplicationService.upload；源身份、修订、调整、占用检查。 | J0505–J0506、J0516、J0561–J0586、J0615–J0627 | SourceFactMapper、ImportMapper、相关入口最小修改、源事实真实 PG 测试 | P3-01、P3-03 |
| P3-C 源事实批量与闭包验证 | 批量 shipment/revision/statement/chargeLine/inputCharge、createArrayOf/unnest；P4 仍旧运行路径读混合结果，对照 digest/history。 | J0632–J0642 | 同一 SourceFactMapper 的集合 SQL/TypeHandler/性能与对账测试 | P3-03、P3-04 |

## 实施步骤与证据

1. 明确授权并核验前置阶段、源码/暂存区、隔离环境，按 [工作卡模板](../../../../v3/templates/work-card.md) 逐项列出具体源码、Mapper/XML、J ID、SQLState/事务/锁/数据 owner、测试分母和退出；将计划候选更新为实际事实。
2. 先跑相关 JDBC/当前基线反例，保留原始数据库断言；迁移时保持原事务边界，关注跨批共享的 helper/锁/事件，必要时在同一批原子替换，更新归属并留理由，禁止重复迁移。
3. 执行本批及受影响的前置断言，核查实际 SQL/结果/异常/并发，证据对应 tested source tree。若不通过修复、重验；关键环境不足保留 BLOCKED。
4. 更新实际台账、工作卡与交接；实现批是否本地提交依 AGENTS/用户授权。无授权不 stage/commit，不 push/部署。
5. 阶段出口以 [spec](spec.md) 为准；完整回归后才进入下一阶段。

## 回退与停工

不调整金额舍入、币种、合同有效日期、收费稳定 ID、数据模型、sourceVersion/占用含义；不改变 P5 准入协议；不让候选成为正式事实。

K08、K09、K12。与准入相关的 sourceMutation/claim guard 仍原协议；不能以 P5 后续为借口跳过 F01 竞争。

回退到前一同源已测构建物/兼容 Mapper，只在本次创建的隔离资源验证；不清除数据、不重置 token、不改写历史，不跨服务双写；真实实例回退需另行授权。
