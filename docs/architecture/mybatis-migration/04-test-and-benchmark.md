# 04 测试与基准方案（未执行）

按 AGENTS、V3 validation/test-matrix 与既有验收衔接，不把只读审计视为测试通过。所有结果栏现在均为 NOT_RUN。未来仅使用经核对 Compose project/容器/库名/runtime role/volume/标签的隔离环境；不操作用户 8086/8087，不读取真实凭据或文档，不请求收费模型；确定性 mock 仅用于模型/HTTP 故障，PG/RLS/Rabbit/Redis 必须真实。固定 git base、迁移版本、数据摘要、JVM、PG/driver/MyBatis 版本、角色、硬件、连接池、并发和 MQ 模式。对比 JDBC 原版与 Mapper 版分别部署同 schema 的隔离克隆、同 seed；不要同时运行导致争用。

## 1. 事务 & 安全门禁（M01 之前）

| ID | 测试步骤与硬断言 |
|---|---|
| T01 | 每个服务获取 SqlSessionFactory.environment.dataSource 与事务管理器 dataSource 的实例/resource key；Spring transaction active；Mapper A、B 和过渡 JDBC 各读 pg_backend_pid、事务 ID、current_setting，锁验证同一连接/事务，REQUIRES_NEW 不同连接、外层恢复；事务外业务写拒绝。 |
| T02 | 原方法中间第二个 Mapper 人工触发约束/异常，检查前一个业务行、审计、outbox 都无变化；异常类型、SQLState、HTTP 错误与 JDBC 对齐；受检 IO/rollback-only、commit failure 实测。 |
| T03 | A/B 租户同业务键，显式 tenant 条件+RLS；故意漏条件测试 DB 策略，越权 insert/update/delete（WITH CHECK）、跨租户 JOIN/FK、id 猜测拒绝；同租户合法数据可见。 |
| T04 | 连接池 max=1，A commit→B→无 tenant，A rollback→B→无 tenant，重复 1000+ 轮；记录 pg_backend_pid 确认复用；current_setting(...,true) 为无有效 tenant，结果无串户，异常连接被正确复位。 |
| T05 | 嵌套 scope 同 tenant/actor 合法，试换 tenant/actor 拒绝，REQUIRES_NEW bind/restore；只读/REPEATABLE_READ/statement timeout 与 JDBC 等价，长事务取消释放连接，不共享会话。 |
| T06 | 线程池 max=1 依次 A/B/未授权，模拟解析失败、worker 抛异常、任务拒绝、取消；IdentityContext 清理、RLS 初始化正确、后台再次授权，消息篡改不能越权。 |
| T07 | runtime 账号实际查询 pg_roles/pg_auth_members/pg_class owner/pg_policy；非 super/bypass/owner/high privilege、无跨库权、函数 grant 最小；owner 故意连接启动拒绝（正常 bootstrap 独立验证）；身份系统函数只返回契约允许范围。 |
| T08 | 关闭缓存或 STATEMENT；同事务相同锁查询必须实际执行；跨 mapper 写后读新状态；同一 statement 不同租户无缓存泄露；set_config/写函数不能被缓存；Map/DTO 单行零行、多行、NULL、UUID/JSONB/timestamp/decimal 与 JDBC 比对。 |

## 2. 功能/并发/故障

| ID | 场景与可审计断言 |
|---|---|
| G01 | CRUD/动态筛选：空列表、空/NULL、特殊字符、非法排序/分页、稳定排序、count 与 page 一致，非法参数拒绝；锁语句保持。 |
| G02 | identity 注册/登录/邀请/成员/撤权、普通用户跨服务链路，Session/CSRF、文件下载授权、原权限和错误码一致。 |
| G03 | document 原件、候选页/块/影像/bytea 流、费率 attachment，SHA/长度/解析字段相同，事务中间异常无孤儿原件/候选，任务 READY 与 handoff/outbox 原子；租约过期、旧 worker 恢复、取消故障点。 |
| G04 | 账单多行、补收/冲销、相同账单/收费身份重复、历史合同有效日期/币种/单位/舍入、确认与发布版本；比较所有源事实/结果/审计，绝不按运单去重。 |
| R01 | 正常复算 0/1/499/500/501/1000/1001 等边界，结果行/金额/输入 manifest/resultDigest/检查点/状态一致；最后不足块，缺票禁止发布。 |
| R02 | batchExpected 后、batchAssessments 后、batchFindings 后、commitChunk 前/后分别失败，前面子批都回滚；成功块与 offset 同时存在，后块不泄露；BATCH flush 不是 commit。 |
| R03 | HALT_AFTER_CHUNK_n 硬停，再启动同库恢复，从提交 offset 接续；相同 digest，期待行数与金额，旧结果仍可看；不重复已提交块。 |
| R04 | 双执行者 HOLD_IN_CHUNK 过租约→接管→旧 token 再写，claim RETURNING 正确，旧 owner/token CAS 0，所有旧 chunk 变更回滚；续期时间/lease 与 dispatch horizon 对齐。 |
| R05 | HOLD_BEFORE_FINAL_PUBLISH 同时 cancel，验证终态只一条合法路径，published_run_id 和完成审计同事务，取消无发布，旧结果保留。 |
| R06 | request 同 input 并发、源 revision/合同变更与闭包竞争；输入锁顺序、manifest/版本、容量上限与 PG 函数行为；没有双 active run。 |
| R07 | broker outage、publish confirm/nack、重复投递、完成后 ACK 前断进程、broker restart、outbox SENDING lease 到期；同事件/dispatch generation 重投仅唤醒合法任务，终态/事件/结果不重复，持久 finish/defer 先于 ACK。 |
| R08 | 调度 DB/rabbit + all/web/worker，web 不执行 worker、worker 不吞 web 权限；真实两个进程，队列等待/积压/耗时指标不带敏感租户标签，恢复时授权撤销和失败状态。 |
| R09 | PG deadlock/statement timeout/connection reset/SQLSTATE P0206、重试次数与 DEAD/fail 行为；旧版本回退接续 checkpoint/outbox，持久终态不回退。 |
| F01 | acquire 与 add/resolveAdjustment 并发，锁同 charge_line，sourceVersion 校验，禁止建案与源事实变动同时越界。 |
| F02 | 相同 attempt/claimKey、并发 create，连接中断前后重试；只能有一笔合法占用，无重复 allocation，audit permit 与 dispute binding 状态可恢复。 |
| F03 | bind/release 远端超时和恢复；BindingRetryWorker 幂等，不用 stale cache 授权，不把 PENDING 当 BOUND。 |
| F04 | submit/approve/reopen/register/cancel/close 状态与版本冲突，禁止自审，事件同事务；登记不等于送达。 |
| F05 | 决策/回款并发，金额、币种、余额上限、唯一 reference、重复幂等，第二个请求被拒绝/等价重放；不能超额。 |
| F06 | 冲正幂等/余额恢复、错误币种/负数/旧版本，原流水不可篡改，资金冲正与案件状态/审计原子。 |
| F07 | importPayments 中一行错误时按既有批次合同回滚；legacy 来源与正式来源分开，原核销余额/收据一致。 |
| F08 | 各业务账号跨租户请求、撤权/并发撤权、外部失败、资金账与 claim source snapshot 对账。 |
| Q01 | SharedModelQuota 首次 day epoch 并发、同日重复、Redis 不可用/PG 不可用，保持原 fail closed，Lua/TTL/限额不变；document quota 原件字节/任务数量边界。 |

## 3. 现有测试证据入口（仅列仓库存在的文件名）

services/audit-service/src/test/java/com/example/freightaudit/audit/：AuditAttachmentApiTest、AuditContractApiTest、AuditDocumentEventTest、AuditSchedulingWiringTest、AuditSchemaTest、ClaimAdmissionTest、AuditRunAuthorityTest。
services/dispute-service/src/test/java/com/example/freightaudit/dispute/：DisputeAdmissionCompetitionTest、DisputeBindingRetryTest、DisputeCaseWorkflowTest、DisputeLegacyRecoveryTest、DisputeSchemaTest、DisputeSettlementCompetitionTest。
services/document-service/src/test/java/com/example/freightaudit/document/：DocumentAuthorityTest、DocumentClaimFencingTest、DocumentHandoffTest、DocumentSchemaTest、DocumentServiceTest、RateAttachmentTest、SyncExtractionTest。
services/identity-service/src/test/java/com/example/freightaudit/identity/：IdentityApiTest、IdentityMigrationCopyTest、IdentitySchemaTest；gateway GatewayRoutingTest。
legacy-host/src/test/java/com/example/freightaudit/：ingestion/ReconciliationDispatchProcessTest、ReconciliationDispatchRequestTest、ReconciliationOwnershipTest、ReconciliationRunTest；security/ReconciliationAsyncHttpTest、ReconciliationDispatchFailureTest、ReconciliationDispatchSchemaTest、ReconciliationDispatchUpgradeTest、ReconciliationMigrationTest、ReconciliationRabbitHttpTest、ReconciliationRoleAndHealthTest、SharedModelQuotaIntegrationTest。脚本 scripts/accept-s02-async-workflow.mjs、accept-r4-run-recovery.mjs 等仅参考与适配隔离实例，不能硬编码旧 port 或直接运行历史脚本。上述文件存在不等于涵盖本矩阵；新增定向集成测试或增强现有测试，记录实际分母/跳过/失败。

## 4. 性能对比

P01 JDBC/Mapper 每类 SQL 执行次数（PG pg_stat_statements calls + 应用计数器，区分 server statement/批处理调用）；P02 数据库网络往返（驱动/代理 trace，在隔离环境统计协议 round-trip，不能用 SQL 数代替）；P03 500 票 chunk wall time 与全 run elapsed/吞吐（票/秒、收费行/秒）；P04 API/任务 P50/P95/P99（分别计排队、执行、发布）；P05 连接池 acquire/usage、活跃/等待、事务 duration/锁等待；P06 批量源事实/expected/assessment/finding/图片原件的 rows/s、网络字节/内存/GC、PG WAL、错误率，explain plan 和索引启用。测试 500、5千、5万、10万票，收费明细比例来自同固定合成样本，单线程、2/4/8 并发（明确角色与资源），warmup 至稳定，至少 5 次独立运行、每组足量样本计算 P99，记录原始测量与异常值；冷、热分开。两版本相同 DB snapshot、连接池、驱动、DB 配置、硬件、索引、数据、并发、缓存状态；顺序交替，记录 WAL、锁等待与资源漂移。

| 指标 | JDBC baseline | MyBatis target | 拟议门槛（需用户确认） |
|---|---|---|---|
| SQL / round-trip per chunk | 未测 | 未测 | 无 N+1；集合批量往返不得因逐条 Mapper 增长 |
| chunk p95 / p99 | 未测 | 未测 | 相对基线 P95 ≤ 1.10x、P99 ≤ 1.15x |
| end-to-end 吞吐 | 未测 | 未测 | ≥ baseline 95% |
| connection hold p95 | 未测 | 未测 | ≤ 1.10x，无连接泄露 |
| batch write rows/s、heap | 未测 | 未测 | rows/s ≥95%；峰值内存/GC 不出现非预期回归 |
| correctness/error count | 未测 | 未测 | 业务/安全/资金断言零失败；错误率不因迁移上升 |

门槛为建议，不是已承诺数据。任何正确性失败优先于性能通过；未测或环境不一致不能认定等价。历史性能未达项保留，不使用旧报告的绝对秒数当当前 baseline。未达指标记录并回退当前批，不能降样本/放宽门槛来“过”。全量验证经授权后使用模块 verify + 根 reactor verify；以 AGENTS 的实际命令/环境记录为准，随后普通账号浏览器、隔离升级和回退试验。当前未运行任何测试。
