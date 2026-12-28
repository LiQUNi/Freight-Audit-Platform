# 05 风险登记与回退方案

状态：静态风险假设，均 OPEN/待隔离验证；不是已证实漏洞。项目基线 main 96f9e712549281a960b35e5a1d3af5ff040568db。A/D/F/I/L 缩写见 00，所有源码 SQL 位置见 01。风险不得通过降低业务预期关闭。

| ID / 风险 | 证据和影响 | 预防与验收 | 失败时动作 |
|---|---|---|---|
| K01 极高：Mapper 与 tx 不同 DataSource | A/L MyBatisPersistenceConfiguration.sessionFactory；A/D/L TenantDatabaseConfiguration 包装 dataSource，TenantTransactions.execute；错误 resource key 使 RLS/行锁/rollback 分离 | 同 bean 实例、SpringManagedTransaction、T01/T02 | 停 M01，回退配置。 |
| K02 极高：租户绑定时序/连接泄漏 | TenantDataSource.scoped.initialize/close、TenantScope.execute、TenantTransactions.recovery。set_config local 只在当前事务；autoCommit 代理关闭时 commit；Spring 外 Mapper 自动提交可能改变行为 | 原显式 scope、不在无事务写；测试 commit/rollback/复用/异常、嵌套 tenant、cache；T03–T06/T08 | 禁止迁移后续写；恢复原代理和 wrapper；不是改 RLS 策略。 |
| K03 极高：高权限绕 RLS | L RuntimeDatabaseGuard、RuntimeDatabaseProvisioner，四服务 DatabaseRoleCheck；PG policy 与 SECURITY DEFINER；allow-owner 非默认但配置可能开启 | runtime 实际角色/成员/owner/FORCE RLS/函数 grant 验证，T07；bootstrap 独立，拒绝任意租户系统查询 | 停部署，不尝试高权限“修复”。 |
| K04 极高：checkpoint 与结果失去原子性 | A ParcelRelationImportService.executeRun、rateChunk；ParcelRelationRepository.batchExpected/batchAssessments/batchFindings/commitChunk；500 票 | 保持事务、flush 不 commit、CAS 返回 1；R01–R03/P03 | 回退整组，保留已提交块，不能清 run。 |
| K05 极高：fencing/CAS 受 BATCH 影响 | A ParcelRelationRepository.claim/commitChunk/completeRun/cancelConfirmed/failRun、D CaseRepository version；BATCH 返回占位 | 立即行数检查，RETURNING select affectData，BATCH 不混用；R04/R05/F04 | 回退 Mapper，拒绝已失 token。 |
| K06 极高：锁与发布/取消竞争 | lockInput/lockRun/completeRun 与 cancellation；最后独立发布事务；旧结果 pointer | FOR UPDATE 不缓存，维持锁序、完成条件、manifest 和 terminal 限制；R05/R06 | 保持旧 published_run_id，回退。 |
| K07 极高：outbox/ACK/重试 | A ReconciliationDispatchRepository.request/finish、ReconciliationOutboxRepository.claim/published/deferIfReady/reconcile，V4__run_dispatch_authority.sql，ReconciliationRabbitTransport | 保留 SQL function/trigger、generation、lease、confirm/defer 先持久后 ACK；R07–R09 | 停 worker、可恢复重投，禁止删除队列或 outbox。 |
| K08 极高：资金超占用/超核销 | A ClaimGuardRepository.acquire/lockLine/currentVersion、SourceMutationRepository.requireNoActiveClaim；D CaseRepository.create/payment/reverse，RecoveryRepository | 保留跨库 permit/binding/retry 协议与本地锁/金额/唯一引用；F01–F08 | 停受影响操作，持久绑定恢复，不手改账。 |
| K09 高：数组/动态 SQL 注入 | A ParcelRelationRepository.chargeLineIds unnest uuid[]/text[]；QueueRepository.query；D CaseRepository.search | TypeHandler 或配对 VALUES，动态 if/foreach/固定排序；G01/G04 | 回退 query mapper，不放宽 WHERE。 |
| K10 高：RETURNING/结果和空值变化 | A claim；L AuditApplicationService.restart；PG JSONB/UUID/BigDecimal；JdbcTemplate queryForMap vs Mapper selectOne | 显式 resultMap、异常转换、RET 0/1 行；T08/R04 | 回退，不能拆成两个 SQL。 |
| K11 高：文件流堆内存/资源 | F DocumentRepository.receive/storeOriginal/receiveImages、CandidateWriter、RateAttachmentService；L 相同原件 | bounded handler，事务内消费，异常关闭，G03/P06 | 原低层 adapter 暂留白名单，禁止全量 byte[] 无测试。 |
| K12 高：批量性能退化 | batchUpdate 多处、ParcelRelationRepository.chargeLineIds、AuditStore | 固定批次、多值 SQL/UNNEST；控制参数和 payload，P01–P06；异常计数真实 | 当前批回退，重新设计不逐条。 |
| K13 高：异常分类丢失/事务失败被吞 | A ReconciliationDispatchWorker.retryable；L ErrorAdvice/A ApiExceptionHandler；SQLException cause | SQLState/错误码对等，rollback/timeout、retry 可预测，T02/R09 | 继续保留 JDBC 原实现，修复 exception mapping 后再测。 |
| K14 高：Redis 阈值 fail-open | L SharedModelQuota（audit_quota_day）/SharedQuotaStore；F DocumentRepository.quota 不等同前者 | 同日 epoch 一致、Lua 不改、quota db 故障保持拒绝；Q01 | 回退 quota Mapper，不能降级放行。 |
| K15 高：角色/Batch 基础设施断裂 | A/L AuditBatch、AuditRole、ReconciliationDispatchWorker、ReconciliationRabbitTransport；POM Batch JDBC | 不移除 DataSource/JDBC driver、Batch/Flyway 依赖；R08 与各角色启动测试 | 回退 POM/config，不改运行角色。 |
| K16 高：legacy 范围误判或恢复双写 | 根 pom 保留 legacy-host；AuditApplicationService remote fallback；V3 ADR/data-ownership | 对照实际 deployment contract，按 owner 分别迁移，禁止共享 DAO、不得擅删旧路径；G02/R08 | 保留原跨服务契约，停止不明写路径改造。 |
| K17 高：管理 DDL/密码日志 | L RuntimeDatabaseProvisioner.grantRuntime raw Statement 使用 quote_literal/白名单角色名并避免日志密码；脚本 CreateDatabase | 基础设施独立留存、最小角色，不经过业务 mapper，不打印参数/真实密钥。授权后隔离检查 | 不因“零 JDBC”将凭据写进 XML/日志；暂停并向用户确认例外。 |
| K18 中高：追踪口径不等于可达性 | 01 逐调用参数静态清单，反向索引不是完整运行图 | M00 人工核对重载、函数、副作用、lambda、HTTP、profile、动态 helper；对源代码重新扫描 | 不声称所有运行路径已测；不把未确认项迁移标记 PASS。 |

## 决策点

1. 批准“业务代码零直接 JDBC、基础设施最小例外”的目标，否则需另立安全方案；不替换 PostgreSQL、Flyway、Batch、连接池、事务管理。
2. 先定 legacy-host 保留或退役（退役需独立业务/兼容授权；默认保留迁移），不抹掉现有实际 owner/数据事实。
3. 采用 SIMPLE + 集合 SQL 为基准选型；只在 benchmark 证明必要时批准 BATCH 专题，禁止不同 ExecutorType 混在同一事务。
4. 性能相对门槛按 04 待确认，不能提前认定等价；实际 POM 解析 MyBatis core 后才能锁定 affectData 与 type handler。
5. 源事实/RLS/资金正式风险须真实组件通过，任何未达停批次而非更改历史 spec；当前无开发授权。

回退原则：每次仅单批改源码，无 schema 变化；保留 JDBC 基线构建产物、配置与可复现测试，隔离回退验证普通账号、事务、锁、run/dispatch state、资金流水和摘要；生产发布/迁移/重启另需授权。不能用失败后清数据、移除 RLS、强制 reset 或虚假 PASS 作为回退。
