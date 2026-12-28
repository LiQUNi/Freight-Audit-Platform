# 00 当前持久层审计（只读前置评估）

状态：静态审计，未授权实施。基线 main / 96f9e712549281a960b35e5a1d3af5ff040568db，开工工作区及暂存区干净。日期 2026-12-28。用户允许本目录 Markdown，不允许源码/POM/配置/迁移/脚本/测试/服务或数据操作。V3-00～06 已完成是既有台账记录，不是本审计重新验证的结果。本方案不更改 ADR 或历史不变量。

## 1. 范围和口径

根 pom 聚合 legacy-host、identity、document、audit、dispute、gateway；Java 21，Boot 4.1.3，Spring AI 2.0.3；仅 legacy-host 和 audit-service 的 POM 已声明 MyBatis starter 4.1.0，二者还有 Batch JDBC。其他三个业务服务目前 JDBC，gateway 无直接 JDBC 数据访问。不能按旧单体结构迁移。当前源码 288 个 Git 跟踪的生产 Java 文件；逐 SQL 参数位置清单见 [01](01-jdbc-inventory.md)。原先预期的单 JAR all/web/worker 需要按实际各模块角色保留，不是合并独立服务。

| 模块 | SQL 访问位置 | 直接 Mapper 候选 | 专项/需核验候选 | 涉及文件 |
|---|---:|---:|---:|---:|
| legacy-host | 427 | 81 | 346 | 29 |
| audit-service | 269 | 60 | 209 | 21 |
| dispute-service | 97 | 12 | 85 | 9 |
| document-service | 95 | 19 | 76 | 9 |
| identity-service | 35 | 12 | 23 | 4 |
| gateway | 0 | 0 | 0 | 0 |
| 合计 | 923 | 184 | 739 | 72 |

现行四个服务 496 处；legacy-host 427 处。按用途再拆：明确的连接代理初始化 3、角色检查 5、bootstrap DDL/查询 11、TenantScope/TenantTransactions 事务上下文 SQL 10、raw 健康探针 1（共 30）；其余 893 是业务/系统任务/其他访问候选，不代表全部需要重写。关键 Repository：audit ParcelRelationRepository 105、legacy 同名 106；audit Dispatch 20/Outbox 8，legacy 同名亦 20/8；dispute CaseRepository 59、RecoveryRepository 11、LegacyCaseRepository 8；document DocumentRepository 49、audit ClaimGuardRepository 17。位置≠独立 SQL、运行次数、业务事务数。复杂候选包含 PG cast、动态条件、事务包装等，不是 739 个复杂事务；静态 SQL 特征统计：50 LOCK、9 RET、24 batchUpdate/BATCH、161 CAS 候选、327 PG、77 DYN、763 TEN、414 方法含可识别事务调用、509 上游/待核（多标签可重叠，动态函数内部语义不在 SQL 文本统计内）。部分直接候选也可能在上游复杂事务中，不能据此拆分原子提交。按 SQL 参数计数，排除 JDBC callback 容器重复计数（16 个），保留 raw Statement 直接 SQL 和数据库引导管理语句。类型、参数、源码行、反向调用候选及标记见 01，复杂链路以本文件人工追踪为准。没有运行应用、编译、数据库连接、基准或真实模型调用。动态执行路径及真实容器配置尚需在后续隔离验证。

搜索：git ls-files '*/src/main/*.java'；git grep -n -E 'JdbcTemplate|NamedParameterJdbcTemplate|DataSource|java\.sql\.|ConnectionCallback|JdbcClient|EntityManager|DriverManager|SqlSession' -- '*/src/main/*.java'；追加 .jdbc()、prepareStatement、createStatement、executeBatch、query/update、setBinaryStream、createArrayOf、SQLState、事务、Redis、Batch 和 resources SQL 检查。没有发现生产 Java 使用 NamedParameterJdbcTemplate/JdbcClient/JPA EntityManager/DriverManager/jOOQ 作为另外的业务 ORM 路径；脚本另有 scripts/CreateDatabase.java（DriverManager）、Verify-* 和 accept-*（psql），迁移/测试/运维不计入生产业务访问。ResultSet DTO、UuidTypeHandler、DataAccessException catch、DataSource 注入本身不计作一次 SQL。Flyway SQL、PG trigger/function 内部语句和 Spring Batch JDBC 元数据不是 Java 业务 SQL 位置，仍必须保留权限及事务契约。

## 2. 现有 MyBatis

- legacy-host/src/main/java/com/example/freightaudit/security/MyBatisPersistenceConfiguration.java：扫描 contract.mapper/dispute.mapper；resources/mappers/ContractVersionQueryMapper.xml 和 CaseQueryMapper.xml；ContractRepository、CaseRepository 把部分读委托给 mapper，其他写仍用 JdbcTemplate。
- services/audit-service/src/main/java/com/example/freightaudit/audit/security/MyBatisPersistenceConfiguration.java：扫描 contract.mapper，ContractVersionQueryMapper.xml；sessionFactory(DataSource) 显式绑定注入的数据源，SqlSessionTemplate；localCacheScope=STATEMENT、cacheEnabled=false、默认 30 秒、UuidTypeHandler(OTHER)。保持这些安全默认值。
- 没有共同的跨服务 SqlSessionFactory/事务；gateway 走 HTTP；V3 各 owner 独立数据库与迁移，禁止共享 repository 或跨库读写。

## 3. 实际核心链路（路径简写约定）

下文 A = services/audit-service/src/main/java/com/example/freightaudit/audit/，D = services/dispute-service/src/main/java/com/example/freightaudit/dispute/，F = services/document-service/src/main/java/com/example/freightaudit/document/，I = services/identity-service/src/main/java/com/example/freightaudit/identity/，L = legacy-host/src/main/java/com/example/freightaudit/。每行类按该前缀定位，完整路径在 01。

| 入口 → 下游（人工核对关键连线） | 当前操作、事务/依赖 |
|---|---|
| A/web/InternalAuditRunController.confirm、recalculate、resume → ingestion/ParcelRelationImportService.prepareRun、freezeAndDispatch → reconciliation/ParcelRelationRepository.lockInput/startRun/freezeRunInput → ReconciliationDispatchRepository.request | input 锁、run 版本/manifest、拒绝重复活动 run、dispatch generation、容量函数、run QUEUED、audit event；在 inWrite/TenantTransactions.write 中原子。Outbox 由 services/audit-service/src/main/resources/db/migration/V4__run_dispatch_authority.sql:301–306 trigger dispatch_outbox 在 reconciliation_dispatch INSERT 时写入；禁止再加重复 Java insert。 |
| A/ingestion/ReconciliationDispatchWorker.poll → dispatch.claim → executeClaim → dispatch.claimed → TenantAccess.worker → importer.executeRun；Rabbit 路径由 ReconciliationRabbitTransport → outbox.space/claimDispatch → executeClaim/deferIfReady | 数据库 claim 函数、授权重验、持久 finish 后 ACK；重投不是重复执行许可；SQLState 08/40/53/57P/55P03/P0206 判断 retryable，保留错误因果链。 |
| A/ingestion/ParcelRelationImportService.executeRun → relations.claim → inExecution → lockInput/lockRun → rateChunk → batchExpected/batchAssessments/batchFindings → commitChunk | CHUNK=500（核对常量）；claim 更新 fencing_token+1，RETURNING token/offset/total/manifest；chunk 按 lease timeout 的独立事务，读锁和计算写入与 checkpoint/续租同事务。commitChunk 必须返回 1，否则 FencingLost 回滚整块。不要把循环包成一个大事务。 |
| 同 executeRun → 下一次 inExecution → verifyRunInput/totals/usedContractIds/resultDigest/completeRun/event；InternalAuditRunController.cancel → importer → cancelRun | 最后一块提交后另开发布事务（源码注释不作为边界依据）；完成检查 token/owner/clock_timestamp/cancel_requested/offset/total 与实际票数；完成和 published_run_id 更新同事务，旧结果继续可见；取消与发布竞争保持锁序。 |
| A/reconciliation/ParcelRelationRepository.recoverRuns、ReconciliationDispatchRepository.finish、ReconciliationOutboxRepository.reconcile | 系统目录/claim/恢复函数与 scoped recovery；finish 锁 input→run→dispatch，依据终态/lease/attempts 重排或 DEAD；不把 DB 故障误作成功。 |
| A/web/InternalAuditRunController.uploadStatement/confirmBill → bill/parcel 服务与 reconciliation/BillCandidateRepository、ParcelRelationRepository | carrier_statement、charge_line、charge_revision、input_charge 的稳定身份，多行补收冲销；批量插入及查回 ID，chargeLineIds 使用 createArrayOf + unnest(uuid[],text[]) 双数组；保留配对而不是两个独立 IN。源事实闭包、审计事件、合同历史匹配。 |
| A/contract/ContractRepository、TariffAttachmentStore、TariffAttachmentRules.requireConsistent；A/document/DocumentEventInbox | 版本发布/状态/费率、候选投影、行锁/版本、JSONB、事件 digest/唯一键。投影不等于正式发布。 |
| D/web/InternalDisputeCaseController.create → domain/CaseRepository.create → auditremote/AuditAuthorityClient → A/web/InternalClaimController → ClaimGuardRepository.acquire；D/ClaimBindingRepository | audit 先准入/锁 charge_line、sourceVersion/obligation；dispute 本地案件与 allocation/binding 同事务；远端 bind/release 重试保留独立步骤，不伪造分布式事务。A/SourceMutationRepository.addAdjustment/resolveAdjustment lockLine/requireNoActiveClaim/bumpVersion 与准入竞争。 |
| D/web/InternalDisputeCaseController.update/submit/returnCase/approve/reopen/register/cancel/close → CaseRepository 同名方法 | 保持状态机、禁止自审、版本 CAS、占用与审计；ClaimBindingRepository.markBound/markReleasePending/markReleased，BindingRetryWorker.retry/retrySpace 持久恢复，不能仅返回 HTTP 200。 |
| D/web/InternalDisputeCaseController.decision/payment/reverse → CaseRepository.decision/payment/reverse；domain/RecoveryRepository.decision/payment/importPayments、LegacyCaseRepository | 案件行锁，认可上限、回款余额、唯一引用与冲正、BigDecimal；重入要保留同一幂等语义。legacy 来源与现行来源不能混用。 |
| F/web/InternalDocumentController、InternalExtractionController、InternalRateAttachmentController → domain/DocumentRepository、BillExtractionService、RateAttachmentService → DocumentTaskWorker → CandidateWriter → DocumentRepository.finish/ready/handoffPending → DocumentEventPublisher | 原件 bytea 流、候选页/块/账单、配额、任务 claim/lease/取消；候选落库和状态/交付事件同事务，模型调用/解析在长事务之外；发布/重试与 audit inbox 幂等。 |
| I/web/InternalIdentityController → authority/IdentityAuthority、directory/IdentityDirectory | 注册/登录、邀请、成员权限、identity 目录函数；IdentityDirectory TransactionTemplate，内部凭证与撤销状态，不能迁移到其他服务数据源。 |
| A/web/InternalAuditQueryController.resultsPage → AuditStore.jdbc()，QueueRepository 动态查询；L/ingestion/QueueComposer/WorkspaceRepository、AuditStore、AlertRepository | 分页 count、聚合、CTE/LATERAL、投影与提示。非所有统计都用 Redis。AuditBatch.cache 是 JVM 缓存；ParcelRelationImportService.runTerms 是线程局部，不能误称 Redis。 |
| L/ingestion/ModelGateway → security/SharedModelQuota.acquire → SharedQuotaStore | Redis Lua + PG audit_quota_day epoch，SharedModelQuota 的 insert on conflict/select epoch；数据库出错保持拒绝而非放行。F/extraction/OpenAiModelGateway 与 F/domain/DocumentRepository.quota 是独立 document 路径（不能假定共享旧 Redis quota 实现）。 |

其他追踪：L/ingestion/AuditApplicationService、L/dispute/DisputeService、L/batch/AuditBatch、L/ingestion/InvoiceExtractionService、L/ingestion/ParcelImportApplicationService 通过 AuditStore.jdbc() 绕开 DAO。逐步移除 accessor 而非只迁移 AuditStore 内部 SQL。L/web/OrganizationController、RegistrationController 需核实是否仍走远端权威并只留异常/兼容代码；没有仅凭类名宣称活跃。L/authority/DocumentEventInbox 和 A 同名类各计其 SQL。历史路径不够证据证明可删，默认保留且覆盖兼容行为。

## 4. 结论与范围决策

建议批准的后续目标是业务 SQL 零直接 JdbcTemplate/Connection，仍保留 JDBC driver、DataSource、Spring JdbcTransactionManager（或当前实测同等事务管理器）、Spring Batch 内部 JDBC、Flyway 和必要的基础设施低层操作，不能声称彻底去掉 JDBC 技术。角色 DDL/原始健康探针/代理/TypeHandler 分开审查；将角色 DDL 移入业务 Mapper 会引入密码日志及 SQL 标识符注入风险。用户若要求连这些都替换需单独决策。V3-06 交接明确默认远端 owner、历史旧表/旧写路径未实际裁撤，legacy-host/src/main/resources/application.properties:43/47 audit/dispute remote 默认 true；legacy-host 当前是否仍部署、哪些 fallback 正式保留由部署契约决定，非本次授权删除项。

参见 [02 目标](02-mybatis-target-architecture.md)、[03 路线](03-migration-roadmap.md)、[04 验证](04-test-and-benchmark.md)、[05 风险](05-risk-register.md)。

## 5. 对照 V3 门禁与交接

已对照 V3 README/ledger/roadmap/architecture/baseline、V3-06 intent/spec/plan、invariants/service-contracts、FIN ADR 和 V3-06 handoff。V3-INV-02（RLS 权限）→ T03–T07；V3-INV-07（分块/令牌/检查点）→ R01–R06；V3-INV-12（审计及 outbox/inbox）→ R07–R09/F01–F08/G03。V3-06-01～09 原验收仍适用；尤其 04/05/06/07/08 不得以此静态审计替代。历史台账记录已通过和性能未达项仍保留，不重标 PASS。

本次未重新启动服务或访问 DB、未改任何源码/配置/测试/脚本，无部署或远端操作。下一步只在用户明确授权后执行 M00（隔离 baseline 和逐项动态路径核对）及批准的基础设施例外、legacy 范围、性能阈值。
