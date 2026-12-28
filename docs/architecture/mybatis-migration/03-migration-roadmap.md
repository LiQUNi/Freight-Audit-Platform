# 03 迁移路线（提案，不是实施授权）

基线见 [00](00-current-state.md)；SQL 到文件/方法映射 [01](01-jdbc-inventory.md)，风险见 [05](05-risk-register.md)。仅新建本方案目录；不改变 V3 已验收架构、既有迁移或角色。一个批次一次，只允许在独立分支/工作卡授权后进行。每批先前测再改，同源证据、完整门禁、不通过停工；实现 commit/push/部署按 AGENTS 单独授权。

## 批次和文件白名单建议

A/D/F/I/L 路径缩写见 00。Mapper 名为拟新增（不是已有类），同模块 java 包下 mapper/ 和 src/main/resources/mappers/<Mapper>.xml；与业务类映射一一对应，SQL ID 用原方法+具体操作后缀而非泛用 execute. 每批仅更换访问层，现有 Service/Repository 校验保留；新增 DTO/TypeHandler 局部使用。所有未列到的 01 条目通过文件匹配归入最后清账，不能视为已迁。

| 批次 | 类与拟新增 Mapper/XML，SQL 范围 | 风险/依赖/独立出口 |
|---|---|---|
| M00 只读基线与口径决策 | 01 逐项核对动态 helper、应用启动 wiring、实际 legacy 可达性；历史 tests 与 source hash；冻结 JDBC 基准、普通账号、角色、样本、权限；决定基础设施白名单 | 高；无代码改；保证基准可重放、所有 01 条目编号归属、用户确认迁移范围与门槛。 |
| M01 事务安全骨架 | A/L MyBatisPersistenceConfiguration；D/F/I POM、各自 PersistenceConfiguration；TenantTransactions/TenantScope、TenantContextMapper.xml，UuidTypeHandler 等；原代理、角色 guard 保留。先混合 JDBC+MyBatis smoke；事务管理器不并行新增 | 极高；M00；T01–T08 全部通过，同连接/同 transaction/回滚/多租户/普通账号/worker。未过严禁迁移写。 |
| M02 只读模型 | A/L QueueRepository→QueueMapper、AuditStore 的读方法→AuditQueryMapper、WorkspaceRepository→WorkspaceMapper、QueueComposer→QueueCompositionMapper，A/InternalAuditQueryController、L/AuditApplicationService 查询；A/L ContractVersionQueryMapper 已有，D/CaseRepository.search/cases/detail→CaseQueryMapper（D 新建）/L 已有 CaseQueryMapper；AlertRepository 查询 | 中；M01；动态筛选/NULL/Map alias/分页总数、RLS、SQL shape & latency 不劣化；不移动仍需锁定的读。 |
| M03 identity + document 普通事务 | I/InternalIdentityController、IdentityAuthority、IdentityDirectory→IdentityAuthorityMapper/IdentityDirectoryMapper；F/EnvelopeVerifier→EnvelopeMapper；F/DocumentRepository → DocumentMapper、CandidateWriter→CandidateMapper、BillExtractionService→ExtractionMapper、RateAttachmentService→RateAttachmentMapper、DocumentTaskWorker→DocumentTaskMapper、DocumentEventPublisher→DocumentHandoffMapper | 高；M01–02；注册/邀请/撤权、原件字节/哈希、租户、任务 lease/finish+handoff 同事务、断点恢复、模型边界；文件流须专测。逐个服务独立验收。 |
| M04 audit 源事实与合同 | A/ContractRepository、TariffAttachmentRules/Store→ContractWriteMapper/TariffAttachmentMapper；BillCandidateRepository→BillCandidateMapper；DocumentEventInbox→DocumentInboxMapper；ParcelRelationRepository 中 shipment/statement/chargeLine/revision/input/batch...→SourceFactMapper；ParcelRelationImportService/ParcelImportApplicationService、InternalAuditRelationController 继续用原事务 | 高；M03；候选/合同版本、稳定收费身份、历史费率、同源互斥、数组配对、批量 benchmark、修订和金额一致。 |
| M05 audit 复算与调度（作为一个完整事务专题分子批） | A/ParcelRelationRepository 的 manifest/lockRun/claim/commitChunk/batchExpected/batchAssessments/batchFindings/completeRun/cancelRun/recoverRuns→RunMapper/RatingWriteMapper；ReconciliationDispatchRepository→DispatchMapper；ReconciliationOutboxRepository→OutboxMapper；ReconciliationDispatchWorker/ReconciliationRabbitTransport、Batch/AuditStore、AlertRepository→AlertMapper；保留 SQL 函数/trigger | 极高；M04；优先迁移只读/claim，后整块替换写与 checkpoint、最后发布取消/queue；每子批保留相同事务与测试；R01–R09，P01–P06，broker outage/双 worker/ACK 崩溃/权限撤销，运行角色 all/web/worker。 |
| M06 资金与跨服务准入 | A/domain/ClaimGuardRepository→ClaimGuardMapper、SourceMutationRepository→SourceMutationMapper；D/domain/CaseRepository、LegacyCaseRepository、ClaimBindingRepository、BindingRetryWorker、RecoveryRepository→CaseWriteMapper/LegacyCaseMapper/ClaimBindingMapper/RecoveryMapper；HTTP 客户端/contract 不改 | 极高；M04–05；A/D 两端分开验证但保留协议版本与竞态；F01–F08 全过，行锁、余额、金额、幂等、恢复、权限、事件；实际服务调用验证。 |
| M07 legacy 兼容和配额 | L/contract ContractRepository/CandidateEvidence/DocumentTaskRepository/DocumentTaskWorker/RateAttachmentGate/TariffRateAttachmentRepository；L/dispute CaseRepository/RecoveryRepository/DisputeService；L/ingestion AuditStore/AuditApplicationService/InvoiceExtractionService/ParcelRelationImportService/ParcelImportApplicationService/SourceDocuments/Queue* /WorkspaceRepository；L/reconciliation BillCandidate/ParcelRelation/Dispatch/Outbox Repository；L/authority DocumentEventInbox；L/security AlertRepository/SharedModelQuota；L/batch AuditBatch。逐类按前述同名模块方案建立独立 Mapper，移除 AuditStore.jdbc() 转发；QuotaMapper 保留 epoch insert+select/Redis Lua | 高；M03–06；只改仍保留的兼容路径，确认 remote/fallback 语义、无意外恢复旧写者；shared quota fail closed、角色、全量旧测试。不能以代码重复为由未经授权删。 |
| M08 终审清账 | 01 各 SQL ID 映射目标 mapper.statementId/白名单理由；所有直接访问（web/Worker、RowMapper、callback）零残留业务 JDBC；MyBatis 配置一致性，基础设施例外记录，刷新 README 持久层说明 | 高；全部前置 PASS；重新静态扫描、完整隔离回归/普通账号浏览器、升级与回退、性能证据；没有业务代码外的改造。 |

注：M05 的精确 SQL 位于 01 对应文件节（原 XML/SQL 目标与实际 ID 在工作卡生成）；M06 不将跨服务调用合并成一个 mapper 或跨库事务。M07 若 legacy 实际已退役，仍需用户决定是迁移保留还是删除；默认迁移保留。M02 可以只迁移经确认只读的条目，不能把行锁读拆开。预计至少 72 个现行持久化文件需核对，其中基础设施可保留；新增 Mapper/XML 数按分组和实际审计 ID 确定，不承诺精确文件数量。POM 修改仅后续授权；禁止修改既有数据库迁移，除非另有授权和兼容证据。

## 退出与回退

每批工作卡记录 base HEAD、白名单、J IDs、测试分母/失败/跳过、源码 hash；Mapper SQL 原句、参数/结果/异常等价，保持接口、数据库 schema 和服务角色。可用前一已测 artifact 重新部署隔离副本回退，无双写和不兼容 schema；故障时停止新任务，在隔离中保留 checkpoint/outbox/lease 证明旧版本能继续，真实部署另行授权。不得为回退清数据或手工重置 token。

当前只交付文档；未运行 M00 的任何 DB/benchmark，M01–M08 未开始。


## P 阶段调度对照（2026-12-29）

本页 M00–M08 保留为前置审计原技术路线，不作为另一套可独立获授权任务。用户认可七阶段文档结构后，正式阶段调度采用 [P0–P6](README.md)：P0=M00，P1=M01，P2=M02+M03（仅现行服务），P3=M04，P4=M05，P5=M06，P6=M07+M08（含 legacy 业务读）。具体小批次、J ID 归属与验收见新入口和 [06](06-jdbc-allocation.md)。P2 延迟所有 legacy 业务读到 P6，P1 仍跨模块基础设施；不改变事务/业务要求，未授权实施。
