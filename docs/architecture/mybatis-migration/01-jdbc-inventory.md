# 01 JDBC 操作逐位置清单

基线：96f9e712549281a960b35e5a1d3af5ff040568db。静态计数单位为一个带 SQL 参数的 Java 调用表达式（同一行多个分别计数；PreparedStatement 创建计一次，不重复计 execute/绑定；回调容器不计；函数调用计一次而非展开其内部 SQL）。不是运行次数，也不是表数。SQL 参数为单行化展示（空白已折叠，以源码为准），保留 Java 拼接/变量；动态 SQL 辅助函数见后附索引。

| 模块 | 位置 | 无下列复杂特征候选 | 复杂/需核验候选 | 文件数 |
|---|---:|---:|---:|---:|
| legacy-host | 427 | 81 | 346 | 29 |
| audit-service | 269 | 60 | 209 | 21 |
| dispute-service | 97 | 12 | 85 | 9 |
| document-service | 95 | 19 | 76 | 9 |
| identity-service | 35 | 12 | 23 | 4 |

**标记** Q 查询、I 插入、U 更新、D 删除（含 CTE/函数/混合时以 SQL 为准）；LOCK 行锁等；RET RETURNING；BATCH 批量；CAS候选 状态/版本/租约条件；PG PostgreSQL 扩展/函数；DYN 非单字面量表达式；TEN 显式租户字段；ERR/断言 方法内异常/行数检查；TX局部 方法包含事务调用，不代表所有语句在其闭包内；TX上游/待核 需要沿调用方确认（也可能是系统探针或单语句）。分类是保守静态候选，非已经执行的事务证明。调用链为同模块字段类型及本类调用的静态反向索引（截取最多五条、深度五，重载候选、lambda/HTTP/反射入口需人工核验），无候选不等于不可达。每项迁移方式：普通 Q/I/U/D 用具名 Mapper；LOCK/CAS 保留原 SQL 并检查实际行数、同事务；RET 用 affectData select；BATCH 用集合 SQL 或专门批处理；DYN 用 XML if/choose/foreach；PG 保留函数/cast；基础设施另见 02/05。

## legacy-host / DocumentEventInbox

源码：`legacy-host/src/main/java/com/example/freightaudit/authority/DocumentEventInbox.java`

- **J0001** L69 receive / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.receive_0001（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into document_event_inbox(event_id,consumer,space,event_type,aggregate_id,payload_digest,payload) values(?,?,?,?,?,?,?::jsonb) on conflict(event_id) do nothing """`
  - 调用索引：InternalDocumentEvents.receive:19 → DocumentEventInbox.receive:45。

- **J0002** L81 receive / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventInboxMapper.receive_0002（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select payload_digest from document_event_inbox where event_id=?::uuid"`
  - 调用索引：InternalDocumentEvents.receive:19 → DocumentEventInbox.receive:45。

- **J0003** L104 project / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.project_0003（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename, source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose) values(?,?,?,?,'','{}'::jsonb,'document','handoff-1',null,null,?,'','{}'::jsonb,?,?) on conflict(space,id) do nothing """`
  - 调用索引：InternalDocumentEvents.receive:19 → DocumentEventInbox.receive:45 → DocumentEventInbox.project:93。

- **J0004** L140 delivered / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.delivered_0004（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select 1 from document_event_inbox where space=? and payload->'payload'->>'candidateId'=?"`
  - 调用索引：ContractExtraction.candidate:211 → DocumentEventInbox.delivered:135。

- **J0005** L149 sourceCandidate / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.sourceCandidate_0005（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select payload->'payload'->>'candidateId' from document_event_inbox where space=? and payload->'payload'->>'sourceDocumentId'=? order by received_at desc limit 1 """`
  - 调用索引：DocumentEventInbox.sourceCandidate:143。

## legacy-host / AuditBatch

源码：`legacy-host/src/main/java/com/example/freightaudit/batch/AuditBatch.java`

- **J0006** L55 freightJob / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.freightJob_0006（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set completed_count=?,status='RUNNING' where id=?"`
  - 调用索引：AuditBatch.freightJob:43。

- **J0007** L58 freightJob / update / U / 专项/需核验 / CAS候选, PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.freightJob_0007（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set statistics=?::jsonb,status='COMPLETED',finished_at=now(),error=null where id=?"`
  - 调用索引：AuditBatch.freightJob:43。

- **J0008** L81 create / update / I / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.create_0008（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,'STARTING','java-3',?,?)"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.create:78；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.create:78；AuditBatch.dailyTask:141 → AuditBatch.create:78；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:78；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:78。

- **J0009** L97 execute / update / U / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0009（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update audit_run set job_execution_id=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:93；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.execute:93；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93。

- **J0010** L99 execute / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0010（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:93；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.execute:93；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93。

- **J0011** L102 execute / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0011（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:93；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.execute:93；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:93。

- **J0012** L108 recoverOrphans / queryForList / Q / 专项/需核验 / PG, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0012（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_open_runs()"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.recoverOrphans:106；AuditBatch.startupRecovery:132 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106；AuditBatch.dailyTask:141 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106。

- **J0013** L115 recoverOrphans / queryForObject / Q / 专项/需核验 / TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0013（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from audit_run where id=? and input_revision_id is null"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.recoverOrphans:106；AuditBatch.startupRecovery:132 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106；AuditBatch.dailyTask:141 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106。

- **J0014** L120 recoverOrphans / update / U / 专项/需核验 / CAS候选, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0014（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=? and input_revision_id is null"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.recoverOrphans:106；AuditBatch.startupRecovery:132 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106；AuditBatch.dailyTask:141 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106。

- **J0015** L127 recoverOrphans / update / U / 专项/需核验 / CAS候选, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0015（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=? and input_revision_id is null and status in ('STARTING','RUNNING')"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.recoverOrphans:106；AuditBatch.startupRecovery:132 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106；AuditBatch.dailyTask:141 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106。

- **J0016** L148 dailyTask / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.dailyTask_0016（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_due_datasets()"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口）；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口）。

- **J0017** L153 dailyTask / queryForObject / Q / 专项/需核验 / ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.dailyTask_0017（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=?"`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口）；AuditBatch.dailyTask:141 → AuditBatch.dailyTask（定时入口）。

## legacy-host / CandidateEvidence

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/CandidateEvidence.java`

- **J0018** L33 pages / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateEvidenceMapper.pages_0018（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate where space=? and id=?"`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.pages:29；ContractRepository.review:209 → CandidateEvidence.pages:29。

- **J0019** L34 pages / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateEvidenceMapper.pages_0019（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select page_number,width,height,method,text_content,anchors::text as anchors from tariff_candidate_page where space=? and candidate_id=? order by page_number"`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.pages:29；ContractRepository.review:209 → CandidateEvidence.pages:29。

- **J0020** L41 blocks / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateEvidenceMapper.blocks_0020（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate where space=? and id=? and source_kind='DOCX'"`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.blocks:37；ContractRepository.review:209 → CandidateEvidence.blocks:37。

- **J0021** L42 blocks / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateEvidenceMapper.blocks_0021（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select block_number,kind,label,text_content,anchors::text as anchors,width,height,(image is not null) as has_image from tariff_candidate_block where space=? and candidate_id=? order by block_number """`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.blocks:37；ContractRepository.review:209 → CandidateEvidence.blocks:37。

## legacy-host / ContractRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/ContractRepository.java`

- **J0022** L46 lock / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.lock_0022（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from tariff_version where space=? and id=? for update"`
  - 调用索引：ContractRepository.revise:80 → ContractRepository.lock:45；ContractRepository.submit:106 → ContractRepository.lock:45；ContractRepository.approve:122 → ContractRepository.lock:45；ContractRepository.returnToDraft:137 → ContractRepository.lock:45。

- **J0023** L72 draft / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.draft_0023（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate where space=? and id=? and parse_status<>'FAILED'"`
  - 调用索引：LocalCandidateConfirmation.confirmContractCandidate:21 → ContractRepository.draft:68。

- **J0024** L73 draft / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.draft_0024（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,candidate_id,revision_no) values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,1)"`
  - 调用索引：LocalCandidateConfirmation.confirmContractCandidate:21 → ContractRepository.draft:68。

- **J0025** L95 revise / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.revise_0025（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,candidate_id,revision_no,supersedes_id) values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)"""`
  - 调用索引：ContractRepository.revise:80。

- **J0026** L101 revise / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.revise_0026（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set status='REVISED' where space=? and id=? and status=?"`
  - 调用索引：ContractRepository.revise:80。

- **J0027** L113 submit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.submit_0027（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version set status='IN_REVIEW',submitted_by=?,submitted_at=now(), returned_by=null,returned_at=null,return_reason=null where space=? and id=? and status=?"""`
  - 调用索引：ContractRepository.submit:106。

- **J0028** L130 approve / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.approve_0028（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set reviewed_by=?,reviewed_at=now() where space=? and id=? and status='IN_REVIEW' and reviewed_at is null"`
  - 调用索引：ContractRepository.approve:122。

- **J0029** L144 returnToDraft / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.returnToDraft_0029（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version set status='RETURNED',returned_by=?,returned_at=now(),return_reason=?, reviewed_by=null,reviewed_at=null where space=? and id=? and status='IN_REVIEW'"""`
  - 调用索引：ContractRepository.returnToDraft:137。

- **J0030** L156 publish / queryForList / Q / 专项/需核验 / LOCK, PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ContractMapper.publish_0030（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法。
  - SQL 参数：`"select pg_advisory_xact_lock(hashtextextended(?,0))"`
  - 调用索引：ContractRepository.publish:153。

- **J0031** L157 publish / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.publish_0031（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from tariff_version where space=? and id=? for update"`
  - 调用索引：ContractRepository.publish:153。

- **J0032** L165 publish / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.publish_0032（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version v set status='PUBLISHED',published_at=now(),published_by=? where v.id=? and v.space=? and v.status='IN_REVIEW' and not exists(select 1 from tariff_version p where p.space=v.space and p.carrier=v.carrier and p.contract=v.contract and p.route=v.route and p.service=v.service and p.status='PUBLISHED' and p.id<>v.id and p.start_date<=v.end_date and p.end_date>=v.start_date) """`
  - 调用索引：ContractRepository.publish:153。

- **J0033** L180 withdraw / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.withdraw_0033（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set status='WITHDRAWN',withdrawn_by=?,withdrawn_at=now() where space=? and id=? and status='PUBLISHED'"`
  - 调用索引：ContractRepository.withdraw:177。

- **J0034** L189 requireEvidence / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.requireEvidence_0034（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select count(*) from tariff_field_review where space=? and version_id=? and terms_snapshot=?::jsonb"`
  - 调用索引：ContractRepository.approve:122 → ContractRepository.requireEvidence:187；ContractRepository.publish:153 → ContractRepository.requireEvidence:187。

- **J0035** L205 reviewDetails / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.reviewDetails_0035（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select id,reviewer,created_at,source_kind,items::text as items from tariff_field_review where space=? and version_id=? order by created_at,id"`
  - 调用索引：ContractRepository.reviewDetails:193。

- **J0036** L227 review / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.review_0036（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_field_review(id,space,version_id,candidate_id,terms_snapshot,source_hash,items,reviewer,source_kind) values(?,?,?,?,?::jsonb,?,?::jsonb,?,?)"`
  - 调用索引：ContractRepository.review:209。

- **J0037** L234 versionForReview / queryForList / U / 专项/需核验 / LOCK, CAS候选, PG, DYN, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.versionForReview_0037（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select v.terms::text as terms,v.candidate_id,v.published_at,v.evidence_required,v.status,v.reviewed_at, v.revision_no,v.supersedes_id,v.return_reason,c.source_hash,c.parse_status,c.source_kind from tariff_version v join tariff_candidate c on c.space=v.space and c.id=v.candidate_id where v.space=? and v.id=? """+(lock?" for update of v":"")`
  - 调用索引：ContractRepository.reviewDetails:193 → ContractRepository.versionForReview:233；ContractRepository.review:209 → ContractRepository.versionForReview:233。

- **J0038** L252 candidate / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidate_0038（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,source_bytes,parse_status,parse_diagnostic,parse_metrics) values(?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?::jsonb) """`
  - 调用索引：ContractExtractionApplicationService.candidate:54 → ContractRepository.candidate:249；ContractExtractionApplicationService.candidate:54 → ContractRepository.candidate:246 → ContractRepository.candidate:249。

- **J0039** L261 candidate / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidate_0039（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)"`
  - 调用索引：ContractExtractionApplicationService.candidate:54 → ContractRepository.candidate:249；ContractExtractionApplicationService.candidate:54 → ContractRepository.candidate:246 → ContractRepository.candidate:249。

- **J0040** L274 pages / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.pages_0040（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate where space=? and id=?"`
  - 调用索引：LocalExtractionEvidence.pages:23 → ContractRepository.pages:272。

- **J0041** L275 pages / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.pages_0041（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select page_number,width,height,method,text_content,anchors::text as anchors from tariff_candidate_page where space=? and candidate_id=? order by page_number"`
  - 调用索引：LocalExtractionEvidence.pages:23 → ContractRepository.pages:272。

- **J0042** L292 candidatePages / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidatePages_0042（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)"`
  - 调用索引：LocalCandidateHandoff.contractFromPdf:18 → ContractRepository.candidatePdfTask:279 → ContractRepository.candidatePages:286；LocalCandidateHandoff.contractFromImage:21 → ContractRepository.candidateImageTask:283 → ContractRepository.candidatePages:286。

- **J0043** L307 candidateDocxTask / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidateDocxTask_0043（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors) values(?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：LocalCandidateHandoff.contractFromDocx:24 → ContractRepository.candidateDocxTask:302。

- **J0044** L312 candidateDocxTask / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidateDocxTask_0044（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors,image,width,height) values(?,?,?,?,?,?,?::jsonb,?,?,?)"`
  - 调用索引：LocalCandidateHandoff.contractFromDocx:24 → ContractRepository.candidateDocxTask:302。

- **J0045** L326 candidateRow / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidateRow_0045（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind) values(?,?,?,?,?,?::jsonb,?,?,?,null,'READY','','{}'::jsonb,?) """`
  - 调用索引：LocalCandidateHandoff.contractFromPdf:18 → ContractRepository.candidatePdfTask:279 → ContractRepository.candidatePages:286 → ContractRepository.candidateRow:324；LocalCandidateHandoff.contractFromImage:21 → ContractRepository.candidateImageTask:283 → ContractRepository.candidatePages:286 → ContractRepository.candidateRow:324；LocalCandidateHandoff.contractFromDocx:24 → ContractRepository.candidateDocxTask:302 → ContractRepository.candidateRow:324。

- **J0046** L334 blocks / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.blocks_0046（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate where space=? and id=? and source_kind='DOCX'"`
  - 调用索引：LocalExtractionEvidence.blocks:24 → ContractRepository.blocks:332。

- **J0047** L335 blocks / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.blocks_0047（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select block_number,kind,label,text_content,anchors::text as anchors,width,height,(image is not null) as has_image from tariff_candidate_block where space=? and candidate_id=? order by block_number """`
  - 调用索引：LocalExtractionEvidence.blocks:24 → ContractRepository.blocks:332。

- **J0048** L342 requireBlock / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.requireBlock_0048（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select block_number from tariff_candidate_block where space=? and candidate_id=? and block_number=?"`
  - 调用索引：LocalExtractionEvidence.requireBlock:26 → ContractRepository.requireBlock:341。

- **J0049** L345 blockImage / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.blockImage_0049（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select image from tariff_candidate_block where space=? and candidate_id=? and block_number=? and image is not null"`
  - 调用索引：LocalExtractionEvidence.blockImage:30 → ContractRepository.blockImage:344。

- **J0050** L351 candidateSourceKind / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.candidateSourceKind_0050（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_kind from tariff_candidate where space=? and id=?"`
  - 调用索引：ContractRepository.candidateSourceKind:350。

- **J0051** L354 requirePage / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.requirePage_0051（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select page_number from tariff_candidate_page where space=? and candidate_id=? and page_number=?"`
  - 调用索引：LocalExtractionEvidence.requirePage:25 → ContractRepository.requirePage:353。

- **J0052** L357 pageImage / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.pageImage_0052（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select image from tariff_candidate_page where space=? and candidate_id=? and page_number=?"`
  - 调用索引：LocalExtractionEvidence.pageImage:27 → ContractRepository.pageImage:356。

- **J0053** L363 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.event_0053（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：LocalCandidateConfirmation.confirmContractCandidate:21 → ContractRepository.draft:68 → ContractRepository.event:362；ContractRepository.revise:80 → ContractRepository.event:362；ContractRepository.submit:106 → ContractRepository.event:362；ContractRepository.approve:122 → ContractRepository.event:362。

## legacy-host / DocumentTaskRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java`

- **J0054** L34 receive / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receive_0054（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0055** L37 receive / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receive_0055（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0056** L40 receive / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.receive_0056（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_document_backlog()"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0057** L43 receive / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receive_0057（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0058** L48 receive / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receive_0058（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0059** L55 receive / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receive_0059（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31。

- **J0060** L66 receiveImages / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0060（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0061** L69 receiveImages / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0061（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0062** L72 receiveImages / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.receiveImages_0062（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_document_backlog()"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0063** L79 receiveImages / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0063（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0064** L84 receiveImages / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0064（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0065** L96 receiveImages / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0065（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0066** L100 receiveImages / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.receiveImages_0066（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into document_task_image(space,task_id,ordinal,source_document_id) values(?,?,?,?)"`
  - 调用索引：DocumentTaskRepository.receiveImages:63。

- **J0067** L111 quota / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.quota_0067（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.quota:110；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.quota:110；DocumentTaskRepository.receiveImages:63 → DocumentTaskRepository.quota:110。

- **J0068** L116 quota / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.quota_0068（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_source_document_bytes()"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.quota:110；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.quota:110；DocumentTaskRepository.receiveImages:63 → DocumentTaskRepository.quota:110。

- **J0069** L120 sum / queryForObject / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.sum_0069（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`sql`（动态/复用 SQL：见本类 sum 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：DocumentTaskRepository.receiveImages:63 → DocumentTaskRepository.sum:119；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.quota:110 → DocumentTaskRepository.sum:119；DocumentTaskRepository.receiveImages:63 → DocumentTaskRepository.quota:110 → DocumentTaskRepository.sum:119。

- **J0070** L124 imageParts / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.imageParts_0070（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from document_task_image where space=? and task_id=? order by ordinal"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.imageParts:123。

- **J0071** L130 context / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.context_0071（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select context::text from document_task where space=? and id=?"`
  - 调用索引：检查源码直接入口。

- **J0072** L136 copySource / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.copySource_0072（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select content from source_document where space=? and id=? and content is not null"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.copySource:135。

- **J0073** L143 task / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.task_0073（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and id=?"`
  - 调用索引：LocalDocumentIntake.status:23 → DocumentTaskService.status:69 → DocumentTaskRepository.task:142；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskService.status:69 → DocumentTaskRepository.task:142；DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.task:142；BillCandidateImportService.status:84 → DocumentTaskRepository.task:142。

- **J0074** L147 recent / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.recent_0074（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,kind,status,filename,byte_size,progress_done,progress_total,diagnostic,candidate_id,created_at,started_at,finished_at,attempts from document_task where space=? order by created_at desc,id limit ? """`
  - 调用索引：DocumentTaskRepository.recent:145。

- **J0075** L153 claim / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.claim_0075（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='RUNNING',started_at=coalesce(started_at,now()),attempts=attempts+1, lease_owner=?,lease_expires_at=now()+(?*interval '1 second') where space=? and id=? and status='QUEUED' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskRepository.claim:152。

- **J0076** L160 progress / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.progress_0076（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update document_task set progress_done=?,progress_total=? where space=? and id=? and status='RUNNING'"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.progress:159。

- **J0077** L164 ready / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.ready_0077（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='READY',candidate_id=?,progress_done=?,progress_total=?,metrics=?::jsonb, finished_at=now(),lease_owner=null,lease_expires_at=null,diagnostic='' where space=? and id=? and status='RUNNING' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.ready:163。

- **J0078** L171 fail / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.fail_0078（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='FAILED',diagnostic=?,metrics=?::jsonb,finished_at=now(), lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.fail:170。

- **J0079** L178 completeCancel / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.completeCancel_0079（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()), lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.completeCancel:177。

- **J0080** L189 sourceForCandidate / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.sourceForCandidate_0080（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from document_task where space=? and candidate_id=? order by created_at desc limit 1"`
  - 调用索引：LocalExtractionEvidence.candidateOriginal:33 → DocumentTaskRepository.sourceForCandidate:188。

- **J0081** L194 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.cancel_0081（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update document_task set status='CANCELLED',finished_at=now(),cancelled_by=?,cancelled_at=now() where space=? and id=? and status='QUEUED'"`
  - 调用索引：DocumentTaskRepository.cancel:192。

- **J0082** L197 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.cancel_0082（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update document_task set cancel_requested=true,cancelled_by=? where space=? and id=? and status='RUNNING'"`
  - 调用索引：DocumentTaskRepository.cancel:192。

- **J0083** L205 cancellationRequested / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.cancellationRequested_0083（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select cancel_requested from document_task where space=? and id=?"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.cancellationRequested:204。

- **J0084** L208 sourceBytes / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.sourceBytes_0084（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select content from source_document where space=? and id=? and content is not null"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.sourceBytes:207。

- **J0085** L223 cancelOutsideTenant / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.cancelOutsideTenant_0085（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_cancel_document_task(?,?)"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskRepository.cancelOutsideTenant:222；DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskRepository.cancelOutsideTenant:222。

- **J0086** L226 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.event_0086（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:28 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.event:225；LocalDocumentIntake.receive:16 → DocumentTaskService.receive:25 → DocumentTaskRepository.receive:31 → DocumentTaskRepository.event:225；DocumentTaskRepository.receiveImages:63 → DocumentTaskRepository.event:225；DocumentTaskRepository.cancel:192 → DocumentTaskRepository.event:225。

## legacy-host / DocumentTaskWorker

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskWorker.java`

- **J0087** L79 processOneInBackground / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.processOneInBackground_0087（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_document_queue()"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75。

- **J0088** L98 recover / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.recover_0088（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_recover_document_tasks(?)"`
  - 调用索引：DocumentTaskWorker.recover:97。

- **J0089** L194 recordAlert / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentTaskMapper.recordAlert_0089（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status,diagnostic,kind,filename from document_task where space=? and id=?"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190。

## legacy-host / RateAttachmentGate

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/RateAttachmentGate.java`

- **J0090** L37 requireConsistent / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentGateMapper.requireConsistent_0090（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select attachment_id from tariff_version_attachment where space=? and version_id=?"`
  - 调用索引：ContractRepository.approve:122 → ContractRepository.requireRateConsistency:32 → RateAttachmentGate.requireConsistent:32；ContractRepository.publish:153 → ContractRepository.requireRateConsistency:32 → RateAttachmentGate.requireConsistent:32。

- **J0091** L44 requireConsistent / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentGateMapper.requireConsistent_0091（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select m.field,m.value_text,m.raw_text from tariff_rate_mapping m join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id where m.space=? and l.version_id=? order by m.field,m.attachment_id """`
  - 调用索引：ContractRepository.approve:122 → ContractRepository.requireRateConsistency:32 → RateAttachmentGate.requireConsistent:32；ContractRepository.publish:153 → ContractRepository.requireRateConsistency:32 → RateAttachmentGate.requireConsistent:32。

## legacy-host / TariffRateAttachmentRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/contract/TariffRateAttachmentRepository.java`

- **J0092** L92 requireEditable / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.requireEditable_0092（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from tariff_version where space=? and id=?"`
  - 调用索引：TariffRateAttachmentRepository.requireEditable:90。

- **J0093** L99 completed / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.completed_0093（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select a.id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at, l.version_id,l.content_sha256 from tariff_rate_attachment a join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id where l.space=? and l.version_id=? and l.content_sha256=? and a.diagnostic='' """`
  - 调用索引：TariffRateAttachmentRepository.completed:97。

- **J0094** L110 insertSource / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.insertSource_0094（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind='RATE_ATTACHMENT' and sha256=? and content is not null"`
  - 调用索引：TariffRateAttachmentRepository.insertSource:108。

- **J0095** L115 insertSource / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.insertSource_0095（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,'RATE_ATTACHMENT',?,?,?,?,?,?)"`
  - 调用索引：TariffRateAttachmentRepository.insertSource:108。

- **J0096** L129 begin / update / I / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.begin_0096（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into tariff_rate_attachment(id,space,source_document_id,sha256,filename,byte_size,uploaded_by) values(?,?,?,?,?,?,?) """`
  - 调用索引：TariffRateAttachmentRepository.begin:126。

- **J0097** L154 flushRows / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.flushRows_0097（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`"insert into tariff_rate_row(space,attachment_id,sheet_index,row_no,cells) values(?,?,?,?,?::jsonb)"`
  - 调用索引：TariffRateAttachmentRepository.storeRows:137 → TariffRateAttachmentRepository.flushRows:150。

- **J0098** L162 finish / update / U / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.finish_0098（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法。
  - SQL 参数：`""" update tariff_rate_attachment set sheets=?::jsonb,row_count=?,diagnostic='' where space=? and id=? and diagnostic='INCOMPLETE' """`
  - 调用索引：TariffRateAttachmentRepository.finish:158。

- **J0099** L173 fail / update / U / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.fail_0099（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update tariff_rate_attachment set diagnostic=? where space=? and id=? and diagnostic='INCOMPLETE'"`
  - 调用索引：TariffRateAttachmentRepository.fail:171。

- **J0100** L180 summary / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.summary_0100（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select a.id,l.version_id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at, a.sha256,a.source_document_id from tariff_rate_attachment a left join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id where a.space=? and a.id=? """`
  - 调用索引：TariffRateAttachmentRepository.completed:97 → TariffRateAttachmentRepository.summary:178；TariffRateAttachmentRepository.list:201 → TariffRateAttachmentRepository.summary:178。

- **J0101** L203 list / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.list_0101（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select a.id,l.version_id,a.filename,a.byte_size,a.sheets::text as sheets,a.row_count,a.diagnostic,a.uploaded_by,a.created_at, a.sha256,a.source_document_id from tariff_rate_attachment a join tariff_version_attachment l on l.space=a.space and l.attachment_id=a.id where l.space=? and l.version_id=? order by a.created_at,a.id """`
  - 调用索引：TariffRateAttachmentRepository.list:201。

- **J0102** L215 mappingsOf / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.mappingsOf_0102（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by,created_at from tariff_rate_mapping where space=? and attachment_id=? order by field """`
  - 调用索引：TariffRateAttachmentRepository.completed:97 → TariffRateAttachmentRepository.summary:190 → TariffRateAttachmentRepository.mappingsOf:214；TariffRateAttachmentRepository.completed:97 → TariffRateAttachmentRepository.summary:178 → TariffRateAttachmentRepository.summary:190 → TariffRateAttachmentRepository.mappingsOf:214；TariffRateAttachmentRepository.list:201 → TariffRateAttachmentRepository.summary:178 → TariffRateAttachmentRepository.summary:190 → TariffRateAttachmentRepository.mappingsOf:214；TariffRateAttachmentRepository.list:201 → TariffRateAttachmentRepository.summary:190 → TariffRateAttachmentRepository.mappingsOf:214；TariffRateAttachmentService.uploadRemote:96 → TariffRateAttachmentService.composeRemote:118 → TariffRateAttachmentRepository.compose:279 → TariffRateAttachmentRepository.mappings:221 → TariffRateAttachmentRepository.mappingsOf:214。

- **J0103** L226 attachments / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.attachments_0103（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select attachment_id,content_sha256,created_at from tariff_version_attachment where space=? and version_id=? order by created_at,attachment_id """`
  - 调用索引：TariffRateAttachmentRepository.attachments:225。

- **J0104** L233 attach / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.attach_0104（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256) values(?,?,?,?) on conflict(space,version_id,attachment_id) do nothing """`
  - 调用索引：TariffRateAttachmentRepository.begin:126 → TariffRateAttachmentRepository.attach:231；TariffRateAttachmentService.uploadRemote:96 → TariffRateAttachmentRepository.attach:231。

- **J0105** L242 versionOf / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.versionOf_0105（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select l.version_id,v.status,v.terms::text as terms from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id where l.space=? and l.attachment_id=? """`
  - 调用索引：TariffRateAttachmentRepository.versionOf:240。

- **J0106** L254 attachmentIdForContent / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.attachmentIdForContent_0106（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select attachment_id from tariff_version_attachment where space=? and version_id=? and content_sha256=?"`
  - 调用索引：TariffRateAttachmentService.uploadRemote:96 → TariffRateAttachmentRepository.attachmentIdForContent:252。

- **J0107** L263 recordMapping / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.recordMapping_0107（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by) values(?,?,?,?,?,?,?,?,?) on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no, col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text, confirmed_by=excluded.confirmed_by,created_at=now() """`
  - 调用索引：TariffRateAttachmentRepository.recordMapping:260。

- **J0108** L293 rows / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.rows_0108（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select sheets::text as sheets,row_count,diagnostic from tariff_rate_attachment where space=? and id=?"`
  - 调用索引：TariffRateAttachmentRepository.rows:289。

- **J0109** L296 rows / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.rows_0109（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from tariff_rate_row where space=? and attachment_id=? and sheet_index=? """`
  - 调用索引：TariffRateAttachmentRepository.rows:289。

- **J0110** L299 rows / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.rows_0110（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select row_no,cells::text as cells from tariff_rate_row where space=? and attachment_id=? and sheet_index=? order by row_no limit ? offset ? """`
  - 调用索引：TariffRateAttachmentRepository.rows:289。

- **J0111** L316 map / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.map_0111（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select l.version_id,a.diagnostic,v.status,v.terms::text as terms from tariff_version_attachment l join tariff_rate_attachment a on a.space=l.space and a.id=l.attachment_id join tariff_version v on v.space=l.space and v.id=l.version_id where l.space=? and l.attachment_id=? """`
  - 调用索引：TariffRateAttachmentRepository.storeRows:137 → TariffRateAttachmentRepository.map:312。

- **J0112** L327 map / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.map_0112（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select cells::text as cells from tariff_rate_row where space=? and attachment_id=? and sheet_index=? and row_no=?"`
  - 调用索引：TariffRateAttachmentRepository.storeRows:137 → TariffRateAttachmentRepository.map:312。

- **J0113** L340 map / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.map_0113（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by) values(?,?,?,?,?,?,?,?,?) on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no, col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text, confirmed_by=excluded.confirmed_by,created_at=now() """`
  - 调用索引：TariffRateAttachmentRepository.storeRows:137 → TariffRateAttachmentRepository.map:312。

- **J0114** L359 clear / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.clear_0114（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select v.status from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id where l.space=? and l.attachment_id=? """`
  - 调用索引：TariffRateAttachmentRepository.clear:357。

- **J0115** L366 clear / update / D / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.clear_0115（清单追踪名，最终以 03 工作卡命名）；delete int。
  - SQL 参数：`"delete from tariff_rate_mapping where space=? and attachment_id=? and field=?"`
  - 调用索引：TariffRateAttachmentRepository.clear:357。

- **J0116** L371 sourceDocument / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.sourceDocument_0116（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from tariff_rate_attachment where space=? and id=?"`
  - 调用索引：TariffRateAttachmentService.source:210 → TariffRateAttachmentRepository.sourceDocument:370。

- **J0117** L379 requireConsistent / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.requireConsistent_0117（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from tariff_version_attachment l join tariff_rate_attachment a on a.space=l.space and a.id=l.attachment_id where l.space=? and l.version_id=? and a.diagnostic='' """`
  - 调用索引：TariffRateAttachmentRepository.requireConsistent:378。

- **J0118** L385 requireConsistent / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.requireConsistent_0118（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select m.field,m.value_text,m.raw_text from tariff_rate_mapping m join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id join tariff_rate_attachment a on a.space=l.space and a.id=l.attachment_id where m.space=? and l.version_id=? and a.diagnostic='' order by m.field,m.attachment_id """`
  - 调用索引：TariffRateAttachmentRepository.requireConsistent:378。

- **J0119** L450 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffRateAttachmentMapper.event_0119（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：TariffRateAttachmentRepository.finish:158 → TariffRateAttachmentRepository.event:449；TariffRateAttachmentRepository.recordMapping:260 → TariffRateAttachmentRepository.event:449；TariffRateAttachmentRepository.storeRows:137 → TariffRateAttachmentRepository.map:312 → TariffRateAttachmentRepository.event:449。

## legacy-host / CaseRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java`

- **J0120** L37 eligible / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.eligible_0120（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? and status='COMPLETED' order by created_at desc limit 1 """`
  - 调用索引：CaseApplicationService.eligible:41 → CaseApplicationService.eligible:43 → CaseRepository.eligible:34；CaseApplicationService.eligible:41 → CaseApplicationService.eligible:43 → CaseRepository.eligible:30 → CaseRepository.eligible:34。

- **J0121** L42 eligible / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.eligible_0121（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select a.id,a.difference,a.currency,a.charge_revision_id,a.expected_charge_id, cr.fee_code,cr.original_amount,cr.original_tracking,cr.shipment_id, ps.tracking_normalized,d.id as difference_id, cl.id as charge_line_id,cl.external_line_id,st.statement_number, coalesce(d.confirmed_amount,a.difference) as confirmed_amount, coalesce(x.used,0) as used, coalesce((select sum(dd.confirmed_amount) from confirmed_difference dd where dd.space=a.space and dd.charge_line_id=cl.id),0) as line_confirmed, coalesce(y.used,0) as line_used from charge_assessment a join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id join carrier_statement st on st.space=cl.space and st.id=cl.statement_id left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id left join confirmed_difference d on d.space=a.space and d.charge_line_id=cl.id and d.obligation_key=coalesce(a.expected_charge_id::text,'DUPLICATE') left join lateral (select sum(ca.amount) as used from case_allocation ca where ca.space=a.space and ca.difference_id=d.id and ca.state in ('RESERVED','REGISTERED')) x on true left join lateral (select sum(ca.amount) as used from case_allocation ca join confirmed_difference dd on dd.space=ca.space and dd.id=ca.difference_id where ca.space=a.space and dd.charge_line_id=cl.id and ca.state in ('RESERVED','REGISTERED')) y on true where a.space=? and a.run_id=? and a.eligibility='ELIGIBLE' and a.charge_revision_id is not null and cr.shipment_id in ( select v.shipment_id from parcel_shipment_revision v where v.space=a.space and v.input_revision_id=? order by v.tracking_normalized limit ? offset ?) order by cr.original_tracking,cr.fee_code """`
  - 调用索引：CaseApplicationService.eligible:41 → CaseApplicationService.eligible:43 → CaseRepository.eligible:34；CaseApplicationService.eligible:41 → CaseApplicationService.eligible:43 → CaseRepository.eligible:30 → CaseRepository.eligible:34。

- **J0122** L117 create / queryForMap / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.create_0122（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.run_id,a.charge_revision_id,a.expected_charge_id,a.eligibility,a.quality, a.calculation_state,a.difference,a.currency,r.status as run_status, cr.charge_line_id,cr.shipment_id,cr.fee_code,cr.original_amount,cr.original_tracking, cl.identity_status,ps.tracking_normalized from charge_assessment a join audit_run r on r.space=a.space and r.id=a.run_id join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id where a.space=? and a.id=? """`
  - 调用索引：CaseRepository.create:112。

- **J0123** L154 create / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.create_0123（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into dispute_case(id,status,version,space,case_source,currency,claim_amount,title,created_by,tracking_snapshot,updated_at) values(?, 'DRAFT',0,?, 'RELATION',?,?,?,?,?,now()) """`
  - 调用索引：CaseRepository.create:112。

- **J0124** L158 create / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.create_0124（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RESERVED')"`
  - 调用索引：CaseRepository.create:112。

- **J0125** L175 update / queryForMap / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0125（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,amount,difference_id from case_allocation where space=? and case_id=? and state<>'RELEASED' order by created_at limit 1 """`
  - 调用索引：CaseRepository.update:166。

- **J0126** L186 update / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0126（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update dispute_case set claim_amount=?,title=?,version=version+1,updated_at=now() where space=? and id=? and version=?"`
  - 调用索引：CaseRepository.update:166。

- **J0127** L188 update / update / U / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0127（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update case_allocation set amount=? where space=? and id=?"`
  - 调用索引：CaseRepository.update:166。

- **J0128** L189 update / update / U / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0128（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update dispute_case set returned_reason=? where space=? and id=?"`
  - 调用索引：CaseRepository.update:166。

- **J0129** L206 submit / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.submit_0129（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and case_id=? and state<>'RELEASED' """`
  - 调用索引：CaseRepository.submit:196。

- **J0130** L212 submit / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.submit_0130（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select d.charge_line_id from case_allocation a join confirmed_difference d on d.space=a.space and d.id=a.difference_id where a.space=? and a.case_id=? and a.state<>'RELEASED' """`
  - 调用索引：CaseRepository.submit:196。

- **J0131** L218 submit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.submit_0131（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='PENDING_REVIEW',submitted_by=?,submitted_at=now(), returned_reason=null,version=version+1,updated_at=now() where space=? and id=? and version=? and status=? """`
  - 调用索引：CaseRepository.submit:196。

- **J0132** L236 returnCase / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.returnCase_0132（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='RETURNED',returned_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status='PENDING_REVIEW' """`
  - 调用索引：CaseRepository.returnCase:228。

- **J0133** L252 approve / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.approve_0133（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='APPROVED',approved_by=?,approved_at=now(), version=version+1,updated_at=now() where space=? and id=? and version=? and status='PENDING_REVIEW' """`
  - 调用索引：CaseRepository.approve:245。

- **J0134** L270 reopenApproval / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reopenApproval_0134（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='RETURNED',approved_by=null,approved_at=null,returned_reason=?, version=version+1,updated_at=now() where space=? and id=? and version=? and status='APPROVED' """`
  - 调用索引：CaseRepository.reopenApproval:262。

- **J0135** L288 register / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0135（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and case_id=? and state<>'RELEASED' """`
  - 调用索引：CaseRepository.register:280。

- **J0136** L294 register / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0136（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update case_allocation set state='REGISTERED' where space=? and case_id=? and state='RESERVED'"`
  - 调用索引：CaseRepository.register:280。

- **J0137** L296 register / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0137（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='REGISTERED',registered_at=now(),registered_reference=?, version=version+1,updated_at=now() where space=? and id=? and version=? and status='APPROVED' """`
  - 调用索引：CaseRepository.register:280。

- **J0138** L318 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cancel_0138（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update case_allocation set state='RELEASED' where space=? and case_id=? and state<>'RELEASED'"`
  - 调用索引：CaseRepository.cancel:307。

- **J0139** L320 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cancel_0139（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='CANCELLED',returned_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status=? """`
  - 调用索引：CaseRepository.cancel:307。

- **J0140** L336 decision / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0140（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select reference,accepted,rejected,reason from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.decision:329。

- **J0141** L349 decision / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0141（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,?,?,?,?,?,?) """`
  - 调用索引：CaseRepository.decision:329。

- **J0142** L353 decision / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0142（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='IN_PROGRESS',version=version+1,updated_at=now() where space=? and id=? and status in ('REGISTERED','DISPUTE_SENT') """`
  - 调用索引：CaseRepository.decision:329。

- **J0143** L373 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0143（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select accepted from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.payment:363。

- **J0144** L377 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0144（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?"`
  - 调用索引：CaseRepository.payment:363。

- **J0145** L387 payment / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0145（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,null,?,?) """`
  - 调用索引：CaseRepository.payment:363。

- **J0146** L407 reverse / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0146（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?"`
  - 调用索引：CaseRepository.reverse:397。

- **J0147** L415 reverse / queryForMap / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0147（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id,amount from refund_entry where space=? and case_id=? and id=? for update"`
  - 调用索引：CaseRepository.reverse:397。

- **J0148** L420 reverse / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0148（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from refund_entry where space=? and reversal_of=?"`
  - 调用索引：CaseRepository.reverse:397。

- **J0149** L426 reverse / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0149（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,?,?,?) """`
  - 调用索引：CaseRepository.reverse:397。

- **J0150** L431 reverse / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0150（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='IN_PROGRESS',reopened_at=now(),reopen_reason=?, closed_at=null,close_reason=null,version=version+1,updated_at=now() where space=? and id=? and status='CLOSED' """`
  - 调用索引：CaseRepository.reverse:397。

- **J0151** L450 close / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.close_0151（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select accepted from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.close:444。

- **J0152** L459 close / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.close_0152（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='CLOSED',closed_at=now(),close_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status='IN_PROGRESS' """`
  - 调用索引：CaseRepository.close:444。

- **J0153** L488 lockCase / queryForMap / U / 专项/需核验 / LOCK, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.lockCase_0153（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合。
  - SQL 参数：`caseSql()+" where c.space=? and c.id=? for update of c"`（动态/复用 SQL：见本类 CASE_SQL / caseSql 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：CaseRepository.update:166 → CaseRepository.lockCase:487；CaseRepository.submit:196 → CaseRepository.lockCase:487；CaseRepository.returnCase:228 → CaseRepository.lockCase:487；CaseRepository.approve:245 → CaseRepository.lockCase:487。

- **J0154** L491 lockDifference / queryForMap / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.lockDifference_0154（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from confirmed_difference where space=? and id=? for update"`
  - 调用索引：CaseRepository.update:166 → CaseRepository.lockDifference:490。

- **J0155** L494 lockLine / queryForList / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.lockLine_0155（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from charge_line where space=? and id=? for update"`
  - 调用索引：CaseRepository.create:112 → CaseRepository.lockLine:493。

- **J0156** L498 confirmedDifference / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0156（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`""" select id,currency,confirmed_amount from confirmed_difference where space=? and charge_line_id=? and obligation_key=? for update """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.confirmedDifference:496。

- **J0157** L507 confirmedDifference / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0157（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from confirmed_difference where space=? and charge_line_id=?"`
  - 调用索引：CaseRepository.create:112 → CaseRepository.confirmedDifference:496。

- **J0158** L511 confirmedDifference / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0158（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version,reason, assessment_id,confirmed_by) values(?,?,?,?,?,?,0,?,?,?) """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.confirmedDifference:496。

- **J0159** L519 allocationLimit / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0159（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select confirmed_amount from confirmed_difference where space=? and id=?"`
  - 调用索引：CaseRepository.create:112 → CaseRepository.allocationLimit:518；CaseRepository.update:166 → CaseRepository.allocationLimit:518。

- **J0160** L521 allocationLimit / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0160（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and difference_id=? and state in ('RESERVED','REGISTERED') and (?::uuid is null or id<>?::uuid) """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.allocationLimit:518；CaseRepository.update:166 → CaseRepository.allocationLimit:518。

- **J0161** L525 allocationLimit / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0161（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(confirmed_amount),0) from confirmed_difference where space=? and charge_line_id=? """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.allocationLimit:518；CaseRepository.update:166 → CaseRepository.allocationLimit:518。

- **J0162** L528 allocationLimit / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0162（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select coalesce(sum(ca.amount),0) from case_allocation ca join confirmed_difference d on d.space=ca.space and d.id=ca.difference_id where ca.space=? and d.charge_line_id=? and ca.state in ('RESERVED','REGISTERED') and (?::uuid is null or ca.id<>?::uuid) """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.allocationLimit:518；CaseRepository.update:166 → CaseRepository.allocationLimit:518。

- **J0163** L539 requireNoPendingAdjustment / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.requireNoPendingAdjustment_0163（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from charge_adjustment a where a.space=? and a.state='PENDING' and ( a.source_revision_id in (select id from charge_revision where space=? and charge_line_id=?) or a.target_revision_id in (select id from charge_revision where space=? and charge_line_id=?)) """`
  - 调用索引：CaseRepository.create:112 → CaseRepository.requireNoPendingAdjustment:538；CaseRepository.submit:196 → CaseRepository.requireNoPendingAdjustment:538。

- **J0164** L548 paid / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.paid_0164（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select coalesce(sum(amount),0) from refund_entry where space=? and case_id=?"`
  - 调用索引：CaseRepository.payment:363 → CaseRepository.paid:547；CaseRepository.reverse:397 → CaseRepository.paid:547；CaseRepository.close:444 → CaseRepository.paid:547。

- **J0165** L591 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.event_0165（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：CaseRepository.create:112 → CaseRepository.event:590；CaseRepository.update:166 → CaseRepository.event:590；CaseRepository.submit:196 → CaseRepository.event:590；CaseRepository.returnCase:228 → CaseRepository.event:590。

## legacy-host / DisputeService

源码：`legacy-host/src/main/java/com/example/freightaudit/dispute/DisputeService.java`

- **J0166** L50 open / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.open_0166（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.open:45。

- **J0167** L54 open / update / I / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.open_0167（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dispute_case(id,run_id,tracking_id) values(?,?,?) on conflict(run_id,tracking_id) do nothing"`
  - 调用索引：DisputeService.approve:112 → DisputeService.open:45。

- **J0168** L55 open / queryForMap / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.open_0168（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from dispute_case where run_id=? and tracking_id=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.open:45。

- **J0169** L61 generate / queryForMap / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.generate_0169（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from dispute_case where id=?"`
  - 调用索引：DisputeService.generate:58。

- **J0170** L106 edit / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.edit_0170（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update dispute_case set draft=?,draft_by=?,returned_reason=null,version=version+1,updated_at=now() where id=? and version=? and status='PENDING_REVIEW'"`
  - 调用索引：DisputeService.generate:58 → DisputeService.edit:101；DisputeService.approve:112 → DisputeService.edit:101。

- **J0171** L144 submit / queryForMap / Q / 专项/需核验 / LOCK, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.submit_0171（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from dispute_case where id=? for update"`
  - 调用索引：DisputeService.approve:112 → DisputeService.submit:140。

- **J0172** L150 submit / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.submit_0172（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from shipment_result where run_id=? and tracking_id=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.submit:140。

- **J0173** L151 submit / update / I / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.submit_0173（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into claim_registration values(?,claim_key(?::jsonb),?) on conflict do nothing"`
  - 调用索引：DisputeService.approve:112 → DisputeService.submit:140。

- **J0174** L153 submit / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DisputeMapper.submit_0174（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update dispute_case set status='DISPUTE_SENT',approved_by=?,version=version+1,updated_at=now() where id=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.submit:140。

## legacy-host / RecoveryRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/dispute/RecoveryRepository.java`

- **J0175** L19 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0175（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from recovery_balance where space=? order by updated_at desc"`
  - 调用索引：RecoveryController.balances:29 → RecoveryApplicationService.balances:22 → RecoveryRepository.balances:16。

- **J0176** L20 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0176（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select e.*,exists(select 1 from refund_entry b where b.reversal_of=e.id) as reversed from refund_entry e where e.space=? order by created_at"`
  - 调用索引：RecoveryController.balances:29 → RecoveryApplicationService.balances:22 → RecoveryRepository.balances:16。

- **J0177** L21 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0177（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select currency,sum(requested) as requested,sum(coalesce(accepted,0)) as accepted,sum(coalesce(rejected,0)) as rejected, sum(paid) as paid,sum(coalesce(remaining,0)) as remaining, sum(case when accepted is null then requested else 0 end) as pending from recovery_balance where space=? group by currency """`
  - 调用索引：RecoveryController.balances:29 → RecoveryApplicationService.balances:22 → RecoveryRepository.balances:16。

- **J0178** L30 lock / queryForObject / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.lock_0178（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from dispute_case where id=? and space=? for update"`
  - 调用索引：RecoveryRepository.decision:44 → RecoveryRepository.lock:29；RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61 → RecoveryRepository.lock:29。

- **J0179** L31 lock / queryForMap / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.lock_0179（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from recovery_balance where id=? and space=?"`
  - 调用索引：RecoveryRepository.decision:44 → RecoveryRepository.lock:29；RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61 → RecoveryRepository.lock:29。

- **J0180** L38 returnDraft / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.returnDraft_0180（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update dispute_case set returned_reason=?,version=version+1,updated_at=now() where id=? and space=? and version=? and status='PENDING_REVIEW'"`
  - 调用索引：RecoveryRepository.returnDraft:35。

- **J0181** L54 decision / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.decision_0181（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,?,?,?,?,?,?) on conflict do nothing"`
  - 调用索引：RecoveryRepository.decision:44。

- **J0182** L68 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0182（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from refund_entry where space=? and reference=?"`
  - 调用索引：RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61。

- **J0183** L75 payment / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0183（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from refund_entry where space=? and case_id=? and id=? and amount=? and reversal_of is null"`
  - 调用索引：RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61。

- **J0184** L78 payment / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0184（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,?,?,?) on conflict do nothing"`
  - 调用索引：RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61。

- **J0185** L103 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.event_0185（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：RecoveryRepository.returnDraft:35 → RecoveryRepository.event:102；RecoveryRepository.decision:44 → RecoveryRepository.event:102；RecoveryRepository.importPayments:86 → RecoveryRepository.payment:61 → RecoveryRepository.event:102；RecoveryRepository.importPayments:86 → RecoveryRepository.event:102。

## legacy-host / AuditApplicationService

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/AuditApplicationService.java`

- **J0186** L97 databaseReachable / executeQuery / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.databaseReachable_0186（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select 1"`
  - 调用索引：AuditApplicationService.databaseReachable:91。

- **J0187** L131 detail / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditApplicationMapper.detail_0187（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select exists(select 1 from claim_registration k where k.space=? and k.fingerprint=claim_key(?::jsonb)) """`
  - 调用索引：AuditApplicationService.detail:126。

- **J0188** L138 detail / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditApplicationMapper.detail_0188（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select exists(select 1 from shipment_result s join claim_registration k on k.fingerprint=claim_key(s.body) where k.space=? and s.run_id=? and s.tracking_id=?) """`
  - 调用索引：AuditApplicationService.detail:126。

- **J0189** L146 localCase / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditApplicationMapper.localCase_0189（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from dispute_case where space=? and run_id=? and tracking_id=?"`
  - 调用索引：AuditApplicationService.detail:126 → AuditApplicationService.localCase:145。

- **J0190** L192 restart / queryForMap / U / 专项/需核验 / RET, CAS候选, PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.restart_0190（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='STARTING' where id=? and status='FAILED' returning dataset_id"`
  - 调用索引：检查源码直接入口。

- **J0191** L208 resultsPage / query / Q / 专项/需核验 / PG, DYN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.resultsPage_0191（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"with page as materialized (select tracking_id from shipment_result where run_id=?"+match+ " order by tracking_id limit ? offset ?) select s.queue_body::text from page p cross join lateral (select queue_body from shipment_result where run_id=? and tracking_id=p.tracking_id limit 1) s order by p.tracking_id"`
  - 调用索引：AuditApplicationService.resultsPage:198。

- **J0192** L211 resultsPage / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.resultsPage_0192（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select completed_count from audit_run where id=?"`
  - 调用索引：AuditApplicationService.resultsPage:198。

- **J0193** L212 resultsPage / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.resultsPage_0193（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from shipment_result where run_id=? and position(? in tracking_id)>0"`
  - 调用索引：AuditApplicationService.resultsPage:198。

- **J0194** L310 savedExtraction / queryForMap / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditApplicationMapper.savedExtraction_0194（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text,status,error from extraction where id=? and space=?"`
  - 调用索引：检查源码直接入口。

- **J0195** L338 download / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.download_0195（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select draft from dispute_case where id=?"`
  - 调用索引：检查源码直接入口。

- **J0196** L344 caseRedirect / queryForMap / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.caseRedirect_0196（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select run_id,tracking_id from dispute_case where id=?"`
  - 调用索引：AuditApplicationService.caseRedirect:342。

- **J0197** L349 isPublished / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditApplicationMapper.isPublished_0197（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=?"`
  - 调用索引：AuditApplicationService.detail:126 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347；AuditApplicationService.results:196 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347；AuditApplicationService.resultsPage:198 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347。

## legacy-host / AuditStore

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/AuditStore.java`

- **J0198** L47 requireRun / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.requireRun_0198（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select r.id from audit_run r join dataset d on d.id=r.dataset_id where r.id=? and d.space=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.open:45 → AuditStore.requireRun:46；AuditApplicationService.detail:126 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347 → AuditStore.requireRun:46；AuditApplicationService.results:196 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347 → AuditStore.requireRun:46；AuditApplicationService.resultsPage:198 → AuditApplicationService.requirePublished:351 → AuditApplicationService.isPublished:347 → AuditStore.requireRun:46；DisputeService.generate:58 → AuditStore.requireCase:49 → AuditStore.requireRun:46。

- **J0199** L50 requireCase / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.requireCase_0199（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select run_id from dispute_case where id=?"`
  - 调用索引：DisputeService.generate:58 → AuditStore.requireCase:49；DisputeService.generate:58 → DisputeService.edit:101 → AuditStore.requireCase:49；DisputeService.approve:112 → DisputeService.edit:101 → AuditStore.requireCase:49；DisputeService.approve:112 → DisputeService.submit:140 → AuditStore.requireCase:49。

- **J0200** L67 importDataset / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.importDataset_0200（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?) on conflict(space,kind,sha256) do nothing"`
  - 调用索引：AuditApplicationService.importDataset:74 → AuditStore.importDataset:57；InvoiceExtractionService.ingest:98 → InvoiceExtractionService.ingestReport:108 → AuditStore.importDataset:57；InvoiceExtractionService.ingestRemote:105 → InvoiceExtractionService.ingestReport:108 → AuditStore.importDataset:57；ParcelImportApplicationService.upload:58 → AuditStore.importDataset:57。

- **J0201** L68 importDataset / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.importDataset_0201（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where kind=? and sha256=? and space=?"`
  - 调用索引：AuditApplicationService.importDataset:74 → AuditStore.importDataset:57；InvoiceExtractionService.ingest:98 → InvoiceExtractionService.ingestReport:108 → AuditStore.importDataset:57；InvoiceExtractionService.ingestRemote:105 → InvoiceExtractionService.ingestReport:108 → AuditStore.importDataset:57；ParcelImportApplicationService.upload:58 → AuditStore.importDataset:57。

- **J0202** L93 dataset / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.dataset_0202（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from dataset where id=? and space=?"`
  - 调用索引：AuditBatch.freightJob:43 → AuditBatch.calculate:39 → AuditStore.dataset:92；AuditBatch.enqueue:66 → AuditBatch.create:78 → AuditStore.dataset:92；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.create:78 → AuditStore.dataset:92；AuditBatch.dailyTask:141 → AuditBatch.create:78 → AuditStore.dataset:92；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:78 → AuditStore.dataset:92。

- **J0203** L96 datasets / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.datasets_0203（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc"`
  - 调用索引：AuditApplicationService.datasets:216 → AuditApplicationService.datasetList:85 → AuditStore.datasets:95。

- **J0204** L100 saveResult / update / I / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.saveResult_0204（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id) do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable"`
  - 调用索引：AuditStore.saveResult:98。

- **J0205** L106 saveResults / batchUpdate / I / 专项/需核验 / BATCH, PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.saveResults_0205（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id) do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable """`
  - 调用索引：AuditBatch.freightJob:43 → AuditStore.saveResults:104。

- **J0206** L117 results / query / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.results_0206（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from shipment_result where run_id=? order by tracking_id"`
  - 调用索引：AuditApplicationService.results:196 → AuditStore.results:116。

- **J0207** L120 result / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.result_0207（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from shipment_result where run_id=? and tracking_id=?"`
  - 调用索引：DisputeService.approve:112 → DisputeService.open:45 → AuditStore.result:119；DisputeService.generate:58 → AuditStore.result:119；DisputeService.generate:58 → DisputeService.generateRemote:68 → DisputeService.result:75 → AuditStore.result:119；DisputeService.approve:112 → DisputeService.approveRemote:128 → DisputeService.result:75 → AuditStore.result:119；DisputeService.approve:112 → AuditStore.result:119。

- **J0208** L122 runs / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.runs_0208（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.id=r.dataset_id where d.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc"`
  - 调用索引：AuditApplicationService.runs:215 → AuditStore.runs:122。

- **J0209** L124 recoveryEvent / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.recoveryEvent_0209（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into audit_event(actor,action,resource_id,detail,space) select 'startup',?,?,?::jsonb,d.space from audit_run r join dataset d on d.id=r.dataset_id where r.id=?::uuid """`
  - 调用索引：AuditBatch.startupRecovery:132 → AuditBatch.recoverOrphans:106 → AuditStore.recoveryEvent:123；AuditBatch.startupRecovery:132 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106 → AuditStore.recoveryEvent:123；AuditBatch.dailyTask:141 → AuditBatch.Object:135 → AuditBatch.recoverOrphans:106 → AuditStore.recoveryEvent:123。

- **J0210** L130 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.event_0210（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditStore.event:129；AuditBatch.enqueue:66 → AuditBatch.create:78 → AuditStore.event:129；AuditBatch.freightJob:43 → AuditBatch.start:85 → AuditBatch.create:78 → AuditStore.event:129；AuditBatch.dailyTask:141 → AuditBatch.create:78 → AuditStore.event:129；AuditBatch.startupRecovery:132 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:78 → AuditStore.event:129。

## legacy-host / InvoiceExtractionService

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/InvoiceExtractionService.java`

- **J0211** L24 extract / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 InvoiceExtractionMapper.extract_0211（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into extraction(id,actor,filename,sha256,raw_bytes,raw_text,masked_text,status,space) values(?,?,?,?,?,?,?,'EXTRACTING',?)"`
  - 调用索引：InvoiceExtractionService.extract:19。

- **J0212** L45 extract / update / U / 专项/需核验 / CAS候选, PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InvoiceExtractionMapper.extract_0212（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update extraction set body=?::jsonb,status=? where id=?"`
  - 调用索引：InvoiceExtractionService.extract:19。

- **J0213** L52 extract / update / U / 专项/需核验 / CAS候选, PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InvoiceExtractionMapper.extract_0213（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update extraction set body=?::jsonb,status='FAILED',error=? where id=?"`
  - 调用索引：InvoiceExtractionService.extract:19。

- **J0214** L53 extract / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InvoiceExtractionMapper.extract_0214（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update extraction set status='FAILED',error=? where id=?"`
  - 调用索引：InvoiceExtractionService.extract:19。

- **J0215** L99 ingest / queryForMap / Q / 专项/需核验 / LOCK, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 InvoiceExtractionMapper.ingest_0215（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法。
  - SQL 参数：`"select *,body::text as body_json from extraction where id=? and space=? for update"`
  - 调用索引：InvoiceExtractionService.ingest:98。

- **J0216** L109 ingestReport / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InvoiceExtractionMapper.ingestReport_0216（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select detail->>'datasetId' as id from audit_event where action='INGEST_EXTRACTION' and resource_id=? order by id limit 1"`
  - 调用索引：InvoiceExtractionService.ingest:98 → InvoiceExtractionService.ingestReport:108；InvoiceExtractionService.ingestRemote:105 → InvoiceExtractionService.ingestReport:108。

## legacy-host / ParcelImportApplicationService

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/ParcelImportApplicationService.java`

- **J0217** L73 upload / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelImportApplicationMapper.upload_0217（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select terms::text from tariff_version where space=? and carrier=? and contract=? and divisor=? and status='PUBLISHED' order by start_date """`
  - 调用索引：ParcelImportApplicationService.upload:58。

## legacy-host / QueueComposer

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/QueueComposer.java`

- **J0218** L118 cases / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueComposerMapper.cases_0218（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select c.tracking_id,c.version,c.status, (k.case_id is not null or c.status='DISPUTE_SENT') as sent from dispute_case c left join claim_registration k on k.space=c.space and k.case_id=c.id where c.space=? and c.run_id=? """`
  - 调用索引：WorkspaceApplicationService.queuePage:80 → QueueComposer.page:40 → QueueComposer.apply:133 → QueueComposer.cases:108；WorkspaceApplicationService.queuePage:80 → QueueComposer.page:40 → QueueComposer.rows:68 → QueueComposer.apply:133 → QueueComposer.cases:108；WorkspaceApplicationService.export:93 → WorkspaceApplicationService.select:76 → QueueComposer.rows:68 → QueueComposer.apply:133 → QueueComposer.cases:108；WorkspaceApplicationService.queue:88 → QueueComposer.legacy:74 → QueueComposer.apply:133 → QueueComposer.cases:108。

## legacy-host / QueueRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/QueueRepository.java`

- **J0219** L24 query / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.query_0219（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=? and space=?"`
  - 调用索引：WorkspaceApplicationService.queuePage:80 → QueueRepository.page:90 → QueueRepository.rowsInSnapshot:73 → QueueRepository.query:23；WorkspaceApplicationService.export:93 → WorkspaceApplicationService.select:76 → QueueRepository.rows:116 → QueueRepository.rowsInSnapshot:73 → QueueRepository.query:23；WorkspaceApplicationService.queue:88 → QueueRepository.legacy:119 → QueueRepository.rowsInSnapshot:73 → QueueRepository.query:23；WorkspaceApplicationService.queuePage:80 → QueueRepository.page:90 → QueueRepository.query:23；WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98 → QueueRepository.query:23。

- **J0220** L80 rowsInSnapshot / query / Q/特殊? / 专项/需核验 / DYN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.rowsInSnapshot_0220（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`sql`（动态/复用 SQL：见本类 query 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：WorkspaceApplicationService.queuePage:80 → QueueRepository.page:90 → QueueRepository.rowsInSnapshot:73；WorkspaceApplicationService.export:93 → WorkspaceApplicationService.select:76 → QueueRepository.rows:116 → QueueRepository.rowsInSnapshot:73；WorkspaceApplicationService.queue:88 → QueueRepository.legacy:119 → QueueRepository.rowsInSnapshot:73。

- **J0221** L94 page / queryForObject / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.page_0221（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select count(*) from ("+q.sql()+") f"`
  - 调用索引：WorkspaceApplicationService.queuePage:80 → QueueRepository.page:90。

- **J0222** L101 summary / queryForMap / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0222（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select count(*) as total,count(*) filter(where eligible) as pending,count(*) filter(where bulk) as bulk"+from`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0223** L102 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0223（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select currency,count(*) as count,coalesce(sum(recoverable) filter(where eligible),0) as pending_amount"+from+" group by currency order by currency"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0224** L103 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0224（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select distinct review_state"+from+" order by review_state"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0225** L106 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0225（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select queue_carrier as value,count(*) as count"+from+" where queue_carrier<>'' group by queue_carrier order by queue_carrier"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0226** L107 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0226（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select queue_date as value,count(*) as count"+from+" where status<>'CLEAN' and queue_date<>'' group by queue_date order by queue_date"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0227** L108 summary / queryForList / Q / 专项/需核验 / PG, DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0227（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select reason,count(*) as count from (select "+reasonLabel("item->>'code'")+" as reason"+from+" cross join lateral jsonb_array_elements(queue_body->'findings') item) counts where reason<>'' group by reason order by reason"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0228** L110 summary / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.summary_0228（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where id=? and space=?"`
  - 调用索引：WorkspaceApplicationService.queueSummary:84 → QueueRepository.summary:98。

- **J0229** L122 legacy / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.legacy_0229（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where id=? and space=?"`
  - 调用索引：WorkspaceApplicationService.queue:88 → QueueRepository.legacy:119。

## legacy-host / SourceDocuments

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/SourceDocuments.java`

- **J0230** L19 list / query / Q / 专项/需核验 / DYN, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceDocumentsMapper.list_0230（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select "+COLUMNS+" from source_document where space=? order by created_at desc,id limit ? offset ?"`
  - 调用索引：SourceDocumentController.list:32 → SourceDocuments.list:17。

- **J0231** L22 get / queryForObject / Q / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceDocumentsMapper.get_0231（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select "+COLUMNS+" from source_document where space=? and id=?"`
  - 调用索引：LocalExtractionEvidence.candidateOriginal:33 → SourceDocuments.get:21；LocalExtractionEvidence.smallOriginal:45 → SourceDocuments.get:21；TariffRateAttachmentService.source:210 → SourceDocuments.get:21。

- **J0232** L25 forExtraction / queryForObject / Q / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceDocumentsMapper.forExtraction_0232（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select "+COLUMNS+" from source_document where space=? and extraction_id=?"`
  - 调用索引：SourceDocuments.forExtraction:24。

- **J0233** L28 forCandidate / queryForObject / Q / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceDocumentsMapper.forCandidate_0233（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select "+COLUMNS+" from source_document where space=? and candidate_id=?"`
  - 调用索引：LocalExtractionEvidence.candidateOriginal:33 → SourceDocuments.forCandidate:27。

- **J0234** L31 copyTo / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceDocumentsMapper.copyTo_0234（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(d.content,e.raw_bytes,c.source_bytes) from source_document d left join extraction e on e.space=d.space and e.id=d.extraction_id left join tariff_candidate c on c.space=d.space and c.id=d.candidate_id where d.space=? and d.id=? """`
  - 调用索引：LocalExtractionEvidence.copySource:42 → SourceDocuments.copyTo:30；TariffRateAttachmentService.source:210 → SourceDocuments.copyTo:30；LocalExtractionEvidence.smallOriginal:45 → SourceDocuments.legacyBytes:43 → SourceDocuments.copyTo:30。

## legacy-host / WorkspaceRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/ingestion/WorkspaceRepository.java`

- **J0235** L39 datasets / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.datasets_0235（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc"`
  - 调用索引：WorkspaceController.home:17 → WorkspaceApplicationService.home:37 → WorkspaceRepository.home:41 → WorkspaceRepository.datasets:38；WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50 → WorkspaceRepository.datasets:38。

- **J0236** L44 home / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.home_0236（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where space=? and id=?"`
  - 调用索引：WorkspaceController.home:17 → WorkspaceApplicationService.home:37 → WorkspaceRepository.home:41。

- **J0237** L66 snapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0237（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.space=r.space and d.id=r.dataset_id where r.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc"`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0238** L68 snapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0238（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select code,name from carrier where space=? order by code"`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0239** L69 snapshot / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0239（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from dataset where space=? and id=?"`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0240** L70 snapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0240（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,filename,status,created_at from extraction where space=? order by created_at desc"`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0241** L72 snapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0241（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select actor,action,created_at,resource_id from audit_event where space=? order by id desc limit 100"`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0242** L81 snapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.snapshot_0242（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,run_id,tracking_id,status,updated_at,version,draft is not null as drafted from dispute_case where space=? order by updated_at desc """`
  - 调用索引：WorkspaceApplicationService.info:54 → WorkspaceRepository.snapshot:50。

- **J0243** L124 schedule / update / U / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.schedule_0243（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update dataset set scheduled=? where id=? and space=?"`
  - 调用索引：WorkspaceRepository.schedule:121。

- **J0244** L132 carrier / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.carrier_0244（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into carrier(space,code,name) values(?,?,?) on conflict(space,code) do update set name=excluded.name"`
  - 调用索引：WorkspaceRepository.carrier:129。

- **J0245** L137 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 WorkspaceMapper.event_0245（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：WorkspaceRepository.user:111 → WorkspaceRepository.event:136；WorkspaceRepository.schedule:121 → WorkspaceRepository.event:136；WorkspaceRepository.carrier:129 → WorkspaceRepository.event:136。

## legacy-host / BillCandidateRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/reconciliation/BillCandidateRepository.java`

- **J0246** L30 candidateTask / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.candidateTask_0246（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename, source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose) values(?,?,?,?,?,'{}'::jsonb,'manual','source-1',?,null,'READY','','{}'::jsonb,?,'BILL') """`
  - 调用索引：LocalCandidateHandoff.billFromPdf:27 → BillCandidateRepository.candidateTask:27；LocalCandidateHandoff.billFromImage:31 → BillCandidateRepository.candidateTask:27。

- **J0247** L39 candidateTask / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.candidateTask_0247（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?) """`
  - 调用索引：LocalCandidateHandoff.billFromPdf:27 → BillCandidateRepository.candidateTask:27；LocalCandidateHandoff.billFromImage:31 → BillCandidateRepository.candidateTask:27。

- **J0248** L51 candidateTask / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.candidateTask_0248（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,carrier,contract_number, statement_number,source_kind,filled_by) values(?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：LocalCandidateHandoff.billFromPdf:27 → BillCandidateRepository.candidateTask:27；LocalCandidateHandoff.billFromImage:31 → BillCandidateRepository.candidateTask:27。

- **J0249** L61 list / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.list_0249（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select b.id,b.carrier,b.contract_number,b.statement_number,b.source_kind,b.status,b.candidate_id, b.filled_by,b.filled_at,b.confirmed_at,b.input_revision_id, (select count(*) from bill_candidate_line l where l.space=b.space and l.bill_id=b.id) as line_count, (select count(*) from tariff_candidate_page p where p.space=b.space and p.candidate_id=b.candidate_id) as page_count from bill_candidate b where b.space=? order by b.filled_at desc,b.id """`
  - 调用索引：BillCandidateRepository.list:60。

- **J0250** L72 byTask / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.byTask_0250（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,status,carrier,contract_number,statement_number,candidate_id from bill_candidate where space=? and task_id=? """`
  - 调用索引：BillCandidateImportService.status:84 → BillCandidateRepository.byTask:70。

- **J0251** L83 bySource / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.bySource_0251（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,status,carrier,contract_number,statement_number,source_kind from bill_candidate where space=? and source_document_id=? order by filled_at limit 1 """`
  - 调用索引：BillCandidateRepository.bySource:81。

- **J0252** L99 statementCandidate / update / I / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.statementCandidate_0252（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,carrier,contract_number, statement_number,source_kind,status,filled_by) values(?,?,null,null,?,?,?,?,?, 'READY',?) """`
  - 调用索引：BillCandidateRepository.statementCandidate:95。

- **J0253** L111 header / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.header_0253（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from bill_candidate where space=? and id=? for update"`
  - 调用索引：BillCandidateRepository.detail:122 → BillCandidateRepository.header:115 → BillCandidateRepository.header:111；BillCandidateRepository.lines:143 → BillCandidateRepository.header:115 → BillCandidateRepository.header:111；BillCandidateRepository.replaceLines:156 → BillCandidateRepository.header:115 → BillCandidateRepository.header:111；BillCandidateRepository.detail:122 → BillCandidateRepository.header:111；BillCandidateRepository.lines:143 → BillCandidateRepository.header:111。

- **J0254** L117 header / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.header_0254（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from bill_candidate where space=? and id=?"`
  - 调用索引：BillCandidateRepository.detail:122 → BillCandidateRepository.header:115；BillCandidateRepository.lines:143 → BillCandidateRepository.header:115；BillCandidateRepository.replaceLines:156 → BillCandidateRepository.header:115。

- **J0255** L126 detail / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.detail_0255（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line, billed_grams,amount_cents,source_page,anchors::text as anchors,note from bill_candidate_line where space=? and bill_id=? order by line_number """`
  - 调用索引：BillCandidateRepository.detail:122。

- **J0256** L131 detail / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.detail_0256（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select page_number,width,height,method,text_content,anchors::text as anchors from tariff_candidate_page where space=? and candidate_id=? order by page_number """`
  - 调用索引：BillCandidateRepository.detail:122。

- **J0257** L139 pageAnchors / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.pageAnchors_0257（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select anchors::text from tariff_candidate_page where space=? and candidate_id=? and page_number=? """`
  - 调用索引：BillCandidateImportService.validate:175 → BillCandidateRepository.pageAnchors:138。

- **J0258** L145 lines / query / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.lines_0258（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line, billed_grams,amount_cents,source_page,anchors::text as anchors,note from bill_candidate_line where space=? and bill_id=? order by line_number """`
  - 调用索引：BillCandidateRepository.lines:143。

- **J0259** L160 replaceLines / update / D / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.replaceLines_0259（清单追踪名，最终以 03 工作卡命名）；delete int。
  - SQL 参数：`"delete from bill_candidate_line where space=? and bill_id=?"`
  - 调用索引：BillCandidateRepository.replaceLines:156。

- **J0260** L168 insertLines / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.insertLines_0260（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into bill_candidate_line(space,bill_id,line_number,external_line_id,tracking_raw, tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note) values(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?) """`
  - 调用索引：BillCandidateRepository.statementCandidate:95 → BillCandidateRepository.insertLines:166；BillCandidateRepository.replaceLines:156 → BillCandidateRepository.insertLines:166。

- **J0261** L178 confirmed / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.confirmed_0261（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update bill_candidate set status='CONFIRMED',confirmed_by=?,confirmed_at=now(),input_revision_id=? where space=? and id=? and status='READY' """`
  - 调用索引：BillCandidateRepository.confirmed:177。

- **J0262** L185 sourceDocument / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.sourceDocument_0262（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from bill_candidate where space=? and id=?"`
  - 调用索引：BillCandidateRepository.sourceDocument:184。

- **J0263** L189 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.event_0263（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：LocalCandidateHandoff.billFromPdf:27 → BillCandidateRepository.candidateTask:27 → BillCandidateRepository.event:188；LocalCandidateHandoff.billFromImage:31 → BillCandidateRepository.candidateTask:27 → BillCandidateRepository.event:188；BillCandidateRepository.statementCandidate:95 → BillCandidateRepository.event:188；BillCandidateRepository.replaceLines:156 → BillCandidateRepository.event:188。

## legacy-host / ParcelRelationRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java`

- **J0264** L31 contracts / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.contracts_0264（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select carrier,contract,count(*) as versions,min(start_date) as from_date,max(end_date) as through_date from tariff_version where space=? and status='PUBLISHED' group by carrier,contract order by carrier,contract """`
  - 调用索引：ParcelRelationImportService.contracts:87 → ParcelRelationRepository.contracts:30。

- **J0265** L38 published / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.published_0265（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select id,start_date,end_date,terms::text as terms from tariff_version where space=? and carrier=? and contract=? and status='PUBLISHED' order by start_date,id """`
  - 调用索引：ParcelRelationImportService.preview:128 → ParcelRelationImportService.versions:107 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.versions:107 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.versions:107 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.versions:107 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.versions:107 → ParcelRelationRepository.published:37。

- **J0266** L48 inputs / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputs_0266（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at, i.published_run_id,d.name,d.sha256,r.id as run_id,r.status as run_status,r.completed_count, r.chunk_offset,r.total_units,r.error as run_error,r.cancel_requested, (select count(*) from parcel_shipment_revision v where v.space=i.space and v.input_revision_id=i.id) as shipments, (select count(*) from input_charge c where c.space=i.space and c.input_revision_id=i.id) as charges, (select count(*) from charge_assessment a where a.space=i.space and a.run_id=i.published_run_id) as assessments from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id left join lateral ( select r.id,r.status,r.completed_count,r.chunk_offset,r.total_units,r.error,r.cancel_requested from audit_run r where r.space=i.space and r.input_revision_id=i.id order by r.created_at desc,r.id desc limit 1 ) r on true where i.space=? order by i.created_at desc """`
  - 调用索引：ParcelRelationImportService.inputs:101 → ParcelRelationRepository.inputs:47。

- **J0267** L66 input / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.input_0267（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at, i.version,i.published_run_id,d.name,d.sha256,d.created_by, r.id as run_id,r.status as run_status,r.rule_version,r.completed_count,r.created_at as run_created_at, r.chunk_offset as run_offset,r.total_units as run_total,r.error as run_error, r.cancel_requested as run_cancel_requested,r.fencing_token as run_generation, r.lease_owner as run_lease_owner,r.lease_expires_at as run_lease_expires_at, r.started_at as run_started_at,r.finished_at as run_finished_at, r.input_digest as run_input_digest,r.implementation_id as run_implementation, p.completed_count as published_count from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id left join audit_run p on p.space=i.space and p.id=i.published_run_id left join lateral ( select r.id,r.status,r.rule_version,r.completed_count,r.created_at,r.chunk_offset,r.total_units, r.error,r.cancel_requested,r.fencing_token,r.lease_owner,r.lease_expires_at,r.started_at, r.finished_at,r.input_digest,r.implementation_id from audit_run r where r.space=i.space and r.input_revision_id=i.id order by r.created_at desc,r.id desc limit 1 ) r on true where i.space=? and i.id=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.input:65。

- **J0268** L95 usedContracts / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContracts_0268（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t" +" where t.space=? and t.id in ("+in+") order by t.start_date"`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.usedContracts:89。

- **J0269** L98 usedContracts / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContracts_0269（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t where t.space=? and t.id in ( select distinct v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null) order by t.start_date """`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.usedContracts:89。

- **J0270** L109 usedContractIds / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContractIds_0270（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select distinct tariff_version_id::text as id from parcel_shipment_revision" +" where space=? and input_revision_id=? and tariff_version_id is not null order by 1"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.usedContractIds:108。

- **J0271** L114 totals / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.totals_0271（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select (select count(*) from parcel_shipment_revision where space=? and input_revision_id=?) as shipments, (select count(*) from input_charge where space=? and input_revision_id=?) as charges, (select count(*) from charge_assessment where space=? and run_id=?) as assessments, (select count(*) from charge_assessment where space=? and run_id=? and calculation_state='UNRATEABLE') as unrateable, (select count(*) from charge_assessment where space=? and run_id=? and quality='NEEDS_EVIDENCE') as needs_evidence, (select count(*) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_count, (select coalesce(sum(amount),0) from expected_charge where space=? and run_id=?) as expected_total, (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_total, (select coalesce(sum(c.original_amount),0) from charge_assessment a join charge_revision c on c.space=a.space and c.id=a.charge_revision_id join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=? where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as billed_total, (select coalesce(sum(a.net_billed),0) from charge_assessment a join charge_revision c on c.space=a.space and c.id=a.charge_revision_id join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=? where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as net_billed_total, (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and difference>0) as over_total, (select count(*) from charge_adjustment where space=? and state='CONFIRMED' and shipment_id in (select shipment_id from parcel_shipment_revision where space=? and input_revision_id=?)) as confirmed_adjustments """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.totals:113；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.totals:113；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.totals:113；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.totals:113；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.totals:113。

- **J0272** L145 storedTotals / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.storedTotals_0272（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.storedTotals:144。

- **J0273** L151 shipmentPage / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentPage_0273（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select v.id as revision_id,v.shipment_id,s.tracking_normalized,v.original_tracking,v.ship_date,v.status, v.remote_authorized,v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id, t.start_date,t.end_date,t.terms::text as terms from ( select id from parcel_shipment_revision where space=? and input_revision_id=? order by tracking_normalized limit ? offset ? ) page join parcel_shipment_revision v on v.space=? and v.id=page.id join parcel_shipment s on s.space=v.space and s.id=v.shipment_id left join tariff_version t on t.space=v.space and t.id=v.tariff_version_id order by s.tracking_normalized """`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.shipmentPage:150。

- **J0274** L172 ratingPage / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.ratingPage_0274（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select v.id as revision_id,v.shipment_id,v.status,v.remote_authorized, v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? order by v.shipment_id limit ? offset ? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingPage:171。

- **J0275** L182 ratingTariffs / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.ratingTariffs_0275（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select t.id,t.terms::text as terms from tariff_version t where t.space=? and t.id in ( select distinct v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.ratingTariffs:181。

- **J0276** L192 expectedFor / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.expectedFor_0276（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`""" select id,shipment_revision_id,fee_code,amount,formula::text as formula from expected_charge where space=? and run_id=? and shipment_revision_id in (%s) order by shipment_revision_id,fee_code """.formatted(marks(revisions.size()))`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.expectedFor:190。

- **J0277** L209 obligationCharges / queryForList / Q/特殊? / 专项/需核验 / PG, DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.obligationCharges_0277（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"with "+obligationSql("in ("+marks(shipments.size())+")")`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.obligationCharges:204。

- **J0278** L219 obligationChargesPage / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.obligationChargesPage_0278（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"with page as materialized (select shipment_id from parcel_shipment_revision" +" where space=? and input_revision_id=? order by shipment_id limit ? offset ?), " +obligationSql("in (select shipment_id from page)")`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.obligationChargesPage:215。

- **J0279** L258 assessmentsFor / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.assessmentsFor_0279（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`assessmentByExpectedSql("e.shipment_revision_id in (" +marks(revisions.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.assessmentsFor:253。

- **J0280** L265 assessmentsFor / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.assessmentsFor_0280（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`assessmentSql("c.shipment_id in ("+marks(charges.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.assessmentsFor:253。

- **J0281** L311 findingsFor / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.findingsFor_0281（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select assessment_id,code,reason,evidence_status from charge_finding where space=? and assessment_id in (%s) order by code """.formatted(marks(assessments.size()))`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.findingsFor:308。

- **J0282** L319 assessmentsForCharges / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.assessmentsForCharges_0282（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion, a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee, c.shipment_id as charge_shipment,c.fee_code as charge_fee from charge_assessment a left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id where a.space=? and a.run_id=? and a.charge_revision_id in (%s) order by a.id """.formatted(marks(charges.size()))`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.assessmentsForCharges:316。

- **J0283** L331 unmatchedCharges / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.unmatchedCharges_0283（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select c.id as charge_revision_id,c.fee_code,c.line_kind,c.original_amount,c.currency, l.external_line_id,st.statement_number from charge_revision c join input_charge ic on ic.space=c.space and ic.charge_revision_id=c.id and ic.input_revision_id=? join charge_line l on l.space=c.space and l.id=c.charge_line_id join carrier_statement st on st.space=l.space and st.id=l.statement_id where c.space=? and c.shipment_id is null order by st.statement_number,l.external_line_id """`
  - 调用索引：ParcelRelationImportService.detail:1001 → ParcelRelationRepository.unmatchedCharges:330。

- **J0284** L354 adjustmentsForShipments / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.adjustmentsForShipments_0284（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`adjustmentSql("a.shipment_id in ("+marks(shipments.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349。

- **J0285** L358 adjustmentsForShipments / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.adjustmentsForShipments_0285（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`adjustmentSql("a.shipment_id is null and p.shipment_id in (" +marks(shipments.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.adjustmentsForShipments:349。

- **J0286** L403 duplicateReviews / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateReviews_0286（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at from charge_duplicate_review where space=? and charge_line_id in (%s) """.formatted(marks(lines.size()))`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationImportService.rateChunk:762 → ParcelRelationRepository.duplicateReviews:400。

- **J0287** L410 adjustment / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.adjustment_0287（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.state,a.kind,a.currency,a.shipment_id,a.reference_statement,a.reference_line,a.reason, a.source_revision_id,a.target_revision_id,a.resolved_by,a.resolved_at, s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount, s.fee_code as source_fee,s.original_tracking,s.line_kind as source_kind, sl.external_line_id as source_line,sst.statement_number as source_statement,sst.carrier from charge_adjustment a join charge_revision s on s.space=a.space and s.id=a.source_revision_id join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id where a.space=? and a.id=? """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.adjustment:409；ParcelRelationImportService.rejectAdjustment:1204 → ParcelRelationRepository.adjustment:409。

- **J0288** L425 resolveOriginal / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.resolveOriginal_0288（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select rc.id,rc.charge_line_id,rc.revision,rc.shipment_id,rc.currency,rc.fee_code,rc.original_amount,rc.line_kind from carrier_statement rst join charge_line rl on rl.space=rst.space and rl.statement_id=rst.id join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL' where rst.space=? and rst.carrier=? and rst.statement_number=? and rl.external_line_id=? order by rc.revision desc limit 1 """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationImportService.resolveTarget:1274 → ParcelRelationRepository.resolveOriginal:424。

- **J0289** L437 revision / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.revision_0289（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency, original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed from charge_revision where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.revision:436；ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationImportService.resolveTarget:1274 → ParcelRelationRepository.revision:436。

- **J0290** L446 revisionRow / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.revisionRow_0290（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency, original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed from charge_revision where space=? and charge_line_id=? order by revision desc limit 1 """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.revisionRow:445。

- **J0291** L455 lockAdjustment / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockAdjustment_0291（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合；保留条件及真实行数。
  - SQL 参数：`"select id,state,target_revision_id,source_revision_id,shipment_id,currency,kind " +"from charge_adjustment where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.lockAdjustment:454；ParcelRelationImportService.rejectAdjustment:1204 → ParcelRelationRepository.lockAdjustment:454。

- **J0292** L460 lockChargeLine / queryForList / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockChargeLine_0292（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from charge_line where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.lockChargeLine:459；ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.lockChargeLine:459。

- **J0293** L464 confirmedNet / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.confirmedNet_0293（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(s.original_amount),0) from charge_adjustment a join charge_revision s on s.space=a.space and s.id=a.source_revision_id where a.space=? and a.state='CONFIRMED' and a.target_revision_id in (select id from charge_revision where space=? and charge_line_id=?) """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.confirmedNet:463。

- **J0294** L473 confirmAdjustment / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.confirmAdjustment_0294（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update charge_adjustment set target_revision_id=?,shipment_id=?,state='CONFIRMED', reason=case when ?='' then reason else reason||E'\\n处理：'||? end, resolved_by=?,resolved_at=now(),version=version+1 where space=? and id=? and state='PENDING' """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.confirmAdjustment:472。

- **J0295** L482 rejectAdjustment / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.rejectAdjustment_0295（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update charge_adjustment set state='REJECTED', reason=reason||E'\\n处理：'||?,resolved_by=?,resolved_at=now(),version=version+1 where space=? and id=? and state='PENDING' """`
  - 调用索引：ParcelRelationImportService.rejectAdjustment:1204 → ParcelRelationRepository.rejectAdjustment:481。

- **J0296** L494 reviseRevision / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0296（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from charge_revision where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493；ParcelRelationImportService.importBillRow:707 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493。

- **J0297** L496 reviseRevision / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0297（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code, line_kind,currency,original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493；ParcelRelationImportService.importBillRow:707 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493。

- **J0298** L504 reviseRevision / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0298（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update charge_adjustment set source_revision_id=? where space=? and source_revision_id=? and state='PENDING'"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493；ParcelRelationImportService.importBillRow:707 → ParcelRelationImportService.reuseOrRevise:737 → ParcelRelationRepository.reviseRevision:493。

- **J0299** L512 inputsForShipment / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputsForShipment_0299（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select distinct input_revision_id from parcel_shipment_revision where space=? and shipment_id in (%s) """.formatted(marks(shipments.size()))`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1161 → ParcelRelationRepository.inputsForShipment:509；ParcelRelationImportService.rejectAdjustment:1204 → ParcelRelationRepository.inputsForShipment:509；ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.inputsForShipment:509。

- **J0300** L519 duplicateCandidates / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateCandidates_0300（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select * from ( select distinct on (c.charge_line_id) c.charge_line_id,c.id as charge_revision_id,c.original_amount,c.currency,c.revision, l.external_line_id,st.statement_number,c.created_at as charge_created_at from charge_revision c join charge_line l on l.space=c.space and l.id=c.charge_line_id join carrier_statement st on st.space=l.space and st.id=l.statement_id where c.space=? and c.shipment_id=? and c.line_kind='ORIGINAL' and upper(c.fee_code)=? order by c.charge_line_id,c.revision desc ) t order by charge_created_at,statement_number,external_line_id,charge_line_id """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.duplicateCandidates:518。

- **J0301** L534 duplicateReview / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateReview_0301（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at from charge_duplicate_review where space=? and charge_line_id=? """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.duplicateReview:533。

- **J0302** L542 insertDuplicateReview / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertDuplicateReview_0302（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into charge_duplicate_review(id,space,charge_line_id,canonical_line_id,state,reason,reviewed_by) values(?,?,?,?,?,?,?) on conflict(space,charge_line_id) do nothing """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1226 → ParcelRelationRepository.insertDuplicateReview:541。

- **J0303** L551 existingDataset / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.existingDataset_0303（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where space=? and kind=? and sha256=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationRepository.existingDataset:550；ParcelRelationImportService.confirm:166 → ParcelRelationRepository.dataset:554 → ParcelRelationRepository.existingDataset:550。

- **J0304** L558 dataset / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.dataset_0304（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?) on conflict(space,kind,sha256) do nothing"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationRepository.dataset:554。

- **J0305** L560 dataset / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.dataset_0305（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where space=? and kind=? and sha256=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationRepository.dataset:554。

- **J0306** L563 inputForDataset / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputForDataset_0306（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_input_revision where space=? and dataset_id=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationRepository.inputForDataset:562。

- **J0307** L568 insertInput / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertInput_0307（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by) values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE',?) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationRepository.insertInput:566。

- **J0308** L576 latestInput / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestInput_0308（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from parcel_input_revision where space=? and carrier=? and contract_number=? and status='PUBLISHED' order by published_at desc,id desc limit 1 """`
  - 调用索引：ParcelRelationRepository.latestInput:575。

- **J0309** L584 copyShipmentRevisions / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.copyShipmentRevisions_0309（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized, original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit, remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id) select gen_random_uuid(),space,?,shipment_id,tracking_normalized,original_tracking,ship_date,scale_grams, length_cm,width_cm,height_cm,mass_unit,dimension_unit,remote_authorized,status,source_document_id, source_anchor,origin,tariff_version_id from parcel_shipment_revision where space=? and input_revision_id=? """`
  - 调用索引：ParcelRelationRepository.copyShipmentRevisions:583。

- **J0310** L595 sourceDocument / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.sourceDocument_0310（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.sourceDocument:562 → ParcelRelationRepository.sourceDocument:594。

- **J0311** L600 sourceDocument / prepareStatement / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.sourceDocument_0311（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.sourceDocument:562 → ParcelRelationRepository.sourceDocument:594。

- **J0312** L613 activeRun / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.activeRun_0312（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? and status in ('QUEUED','RUNNING') order by created_at desc limit 1 """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633 → ParcelRelationRepository.activeRun:612；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633 → ParcelRelationRepository.activeRun:612；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633 → ParcelRelationRepository.activeRun:612；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633 → ParcelRelationRepository.activeRun:612；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723 → ParcelRelationRepository.activeRun:612。

- **J0313** L620 latestRun / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestRun_0313（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? order by created_at desc,id desc limit 1 """`
  - 调用索引：ParcelRelationRepository.latestRun:619。

- **J0314** L626 shipmentCount / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentCount_0314（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from parcel_shipment_revision where space=? and input_revision_id=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.shipmentCount:625；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.shipmentCount:625；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.shipmentCount:625；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.shipmentCount:625；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.shipmentCount:625。

- **J0315** L637 startRun / queryForList / I / 专项/需核验 / RET, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.startRun_0315（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法。
  - SQL 参数：`""" insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id, input_digest,implementation_id,total_units,request_actor,request_organization_role,request_kind) values(?,?,'QUEUED',?,?,?,?,?,?,?,?,?,?,?) on conflict(space,input_revision_id) where input_revision_id is not null and status in ('QUEUED','RUNNING') do nothing returning id """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.startRun:633。

- **J0316** L655 lockInput / queryForObject / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockInput_0316（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from parcel_input_revision where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationRepository.lockInput:654；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.lockInput:654；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.lockInput:654；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.lockInput:654；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationRepository.lockInput:654。

- **J0317** L673 freezeRunInput / update / U / 专项/需核验 / CAS候选, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.freezeRunInput_0317（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set input_manifest=?::jsonb where space=? and id=? and status='QUEUED' and input_manifest is null"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659。

- **J0318** L678 manifest / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.manifest_0318（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconciliation_manifest(?,?)::text"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659 → ParcelRelationRepository.manifest:677；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659 → ParcelRelationRepository.manifest:677；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.manifest:677；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.manifest:677；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.manifest:677。

- **J0319** L681 lockManifest / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.lockManifest_0319（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_lock_reconciliation_resources(?,?::jsonb)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659 → ParcelRelationRepository.lockManifest:680；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ParcelRelationRepository.freezeRunInput:659 → ParcelRelationRepository.lockManifest:680；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.lockManifest:680；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.lockManifest:680；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.verifyRunInput:684 → ParcelRelationRepository.lockManifest:680。

- **J0320** L696 run / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.run_0320（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select r.id,r.input_revision_id,r.status,r.chunk_offset,r.total_units,r.fencing_token,r.lease_owner, r.lease_expires_at,r.cancel_requested,r.error,r.input_digest,r.implementation_id,r.input_manifest::text, r.request_actor,r.request_organization_role,r.request_kind,r.created_at, r.started_at,r.finished_at,i.dataset_id,i.carrier,i.contract_number,d.sha256 as dataset_sha from audit_run r join parcel_input_revision i on i.space=r.space and i.id=r.input_revision_id join dataset d on d.space=i.space and d.id=i.dataset_id where r.space=? and r.id=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationRepository.run:695；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.run:695；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.run:695；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.run:695；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.run:695。

- **J0321** L709 lockRun / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockRun_0321（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select id,status,cancel_requested,fencing_token,chunk_offset,total_units,input_digest, lease_owner,lease_expires_at,lease_expires_at>clock_timestamp() as lease_valid, input_manifest->>'digest' as manifest_digest from audit_run where space=? and id=? for update """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.lockRun:708；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.lockRun:708；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.lockRun:708；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.lockRun:708；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.lockRun:708。

- **J0322** L733 claim / query / U / 专项/需核验 / RET, CAS候选, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.claim_0322（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='RUNNING',fencing_token=fencing_token+1,lease_owner=?, lease_expires_at=clock_timestamp()+(?*interval '1 second'),started_at=coalesce(started_at,now()),error=null, request_actor=?,request_organization_role=?,request_kind=coalesce(?,request_kind),finished_at=null where space=? and id=? and input_revision_id is not null and (status in ('QUEUED','INTERRUPTED','FAILED') or (status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()))) returning fencing_token,chunk_offset,total_units,input_manifest->>'digest' as manifest_digest,request_kind """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723。

- **J0323** L752 claim / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.claim_0323（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_align_reconciliation_dispatch_claim(?,?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.claim:723。

- **J0324** L760 commitChunk / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.commitChunk_0324（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set chunk_offset=?,completed_count=?,lease_expires_at=clock_timestamp()+(?*interval '1 second') where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and chunk_offset<=? and ?>=0 and ?<=total_units """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.commitChunk:759；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.commitChunk:759；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.commitChunk:759；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.commitChunk:759；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.commitChunk:759。

- **J0325** L768 cancelConfirmed / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelConfirmed_0325（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(), lease_owner=null,lease_expires_at=null,error=? where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and cancel_requested """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.cancelConfirmed:767；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.cancelConfirmed:767；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.cancelConfirmed:767；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.cancelConfirmed:767；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.cancelConfirmed:767。

- **J0326** L776 failRun / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.failRun_0326（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',error=?,finished_at=now(),lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRun:775；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRun:775；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRun:775；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRun:775；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRun:775。

- **J0327** L794 rejectQueuedAuthorization / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.rejectQueuedAuthorization_0327（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',finished_at=now(), error='AUTHORIZATION_REVOKED：复算请求者权限已撤销，请授权用户重新提交' where space=? and id=? and input_revision_id=? and status='QUEUED' and request_actor=? and lease_owner is null """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.rejectQueuedAuthorization:792；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.rejectQueuedAuthorization:792；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.rejectQueuedAuthorization:792；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.rejectQueuedAuthorization:792；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.rejectQueuedAuthorization:792。

- **J0328** L807 completeRun / update / U / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.completeRun_0328（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='COMPLETED',completed_count=?,statistics=?::jsonb,finished_at=now(), lease_owner=null,lease_expires_at=null,chunk_offset=total_units,error=null where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and not cancel_requested and input_revision_id=? and chunk_offset=total_units and total_units=? and total_units=(select count(*) from parcel_shipment_revision v where v.space=audit_run.space and v.input_revision_id=audit_run.input_revision_id) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806。

- **J0329** L816 completeRun / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.completeRun_0329（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update parcel_input_revision set status='PUBLISHED',published_at=coalesce(published_at,now()),published_run_id=? where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.completeRun:806。

- **J0330** L823 cancelRun / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0330（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select status,cancel_requested from audit_run where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.cancel:423 → ParcelRelationRepository.cancelRun:822。

- **J0331** L829 cancelRun / update / U / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0331（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update audit_run set cancel_requested=true where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.cancel:423 → ParcelRelationRepository.cancelRun:822。

- **J0332** L832 cancelRun / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0332（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(), error='用户取消，未发布任何结果' where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.cancel:423 → ParcelRelationRepository.cancelRun:822。

- **J0333** L841 resultDigest / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.resultDigest_0333（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select md5( coalesce((select string_agg('E|'||shipment_revision_id||'|'||fee_code||'|'||amount,',' order by shipment_revision_id,fee_code) from expected_charge where space=? and run_id=?),'')||'#'|| coalesce((select string_agg('A|'||coalesce(charge_revision_id::text,'-')||'|'||calculation_state||'|'||quality||'|' ||conclusion||'|'||eligibility||'|'||coalesce(net_billed::text,'-')||'|'||coalesce(difference::text,'-'), ',' order by coalesce(charge_revision_id::text,'-'),calculation_state,conclusion,quality) from charge_assessment where space=? and run_id=?),'')) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.resultDigest:840；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.resultDigest:840；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.resultDigest:840；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.resultDigest:840；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.resultDigest:840。

- **J0334** L855 recoverRuns / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0334（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select id,space from audit_open_runs()"`
  - 调用索引：ParcelRelationRepository.recoverRuns:854。

- **J0335** L861 recoverRuns / queryForList / U / 专项/需核验 / LOCK, CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0335（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select id from audit_run where space=? and id=? and input_revision_id is not null and status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()) for update skip locked """`
  - 调用索引：ParcelRelationRepository.recoverRuns:854。

- **J0336** L867 recoverRuns / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0336（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancelled_at=now(),finished_at=now(), lease_owner=null,lease_expires_at=null,error='运行中收到取消请求，已停止且未发布半批结果' where space=? and id=? and input_revision_id is not null and status='RUNNING' and cancel_requested """`
  - 调用索引：ParcelRelationRepository.recoverRuns:854。

- **J0337** L876 recoverRuns / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0337（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='INTERRUPTED',error='进程中断，检查点已保留，可从上次提交继续复算', lease_owner=null,lease_expires_at=null where space=? and id=? and input_revision_id is not null and status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()) """`
  - 调用索引：ParcelRelationRepository.recoverRuns:854。

- **J0338** L889 eventOutside / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.eventOutside_0338（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRevokedRun:784 → ParcelRelationRepository.eventOutside:888；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRevokedRun:784 → ParcelRelationRepository.eventOutside:888；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRevokedRun:784 → ParcelRelationRepository.eventOutside:888；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRevokedRun:784 → ParcelRelationRepository.eventOutside:888；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.failRevokedRun:784 → ParcelRelationRepository.eventOutside:888。

- **J0339** L893 findShipment / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.findShipment_0339（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.findShipment:892。

- **J0340** L898 shipment / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0340（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：ParcelRelationRepository.shipment:897。

- **J0341** L902 shipment / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0341（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?) on conflict(space,carrier,tracking_normalized) do nothing"`
  - 调用索引：ParcelRelationRepository.shipment:897。

- **J0342** L904 shipment / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0342（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：ParcelRelationRepository.shipment:897。

- **J0343** L908 statement / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0343（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from carrier_statement where space=? and carrier=? and statement_number=?"`
  - 调用索引：ParcelRelationRepository.statement:907。

- **J0344** L912 statement / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0344（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?) on conflict(space,carrier,statement_number) do nothing"`
  - 调用索引：ParcelRelationRepository.statement:907。

- **J0345** L914 statement / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0345（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from carrier_statement where space=? and carrier=? and statement_number=?"`
  - 调用索引：ParcelRelationRepository.statement:907。

- **J0346** L918 chargeLine / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLine_0346（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from charge_line where space=? and statement_id=? and external_line_id=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.chargeLine:917；ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.chargeLine:917。

- **J0347** L923 chargeLine / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLine_0347（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.chargeLine:917；ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.chargeLine:917。

- **J0348** L928 latestCharge / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestCharge_0348（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,fee_code,line_kind,original_amount,currency,shipment_id from charge_revision where space=? and charge_line_id=? order by revision desc limit 1 """`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.latestCharge:927。

- **J0349** L937 chargeRevision / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeRevision_0349（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind, currency,original_amount,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true) """`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.chargeRevision:934。

- **J0350** L945 inputCharge / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputCharge_0350（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing"`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.inputCharge:944。

- **J0351** L950 pendingAdjustment / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.pendingAdjustment_0351（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id, currency,state,reason,reference_statement,reference_line) values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?) on conflict(space,source_revision_id) do nothing """`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.pendingAdjustment:948。

- **J0352** L958 expected / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.expected_0352（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula) values(?,?,?,?,?,?,'CNY',?,?::jsonb) """`
  - 调用索引：ParcelRelationRepository.expected:957。

- **J0353** L966 assessment / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.assessment_0353（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality, conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.assessment:963。

- **J0354** L974 finding / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.finding_0354（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)"`
  - 调用索引：ParcelRelationImportService.importBillRow:707 → ParcelRelationRepository.finding:973。

- **J0355** L978 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.event_0355（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.event:977；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.event:977；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.event:977；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.event:977；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → ParcelRelationRepository.event:977。

- **J0356** L990 shipmentIds / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentIds_0356（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select id,tracking_normalized from parcel_shipment where space=? and carrier=?" +" and tracking_normalized in ("+marks(values.size())+")"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertWarehouse:567 → ParcelRelationImportService.flushWarehouse:583 → ParcelRelationRepository.shipmentIds:985；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.shipmentIds:985。

- **J0357** L999 insertShipments / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertShipments_0357（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?) on conflict(space,carrier,tracking_normalized) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertWarehouse:567 → ParcelRelationImportService.flushWarehouse:583 → ParcelRelationRepository.insertShipments:995。

- **J0358** L1006 batchShipmentRevisions / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchShipmentRevisions_0358（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized, original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit, remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id) values(?,?,?,?,?,?,?,?,?,?,?,'g','cm',?,?,?,?,'FILE',?) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertWarehouse:567 → ParcelRelationImportService.flushWarehouse:583 → ParcelRelationRepository.batchShipmentRevisions:1004。

- **J0359** L1018 statementIds / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statementIds_0359（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select id,statement_number from carrier_statement where space=? and carrier=?" +" and statement_number in ("+marks(values.size())+")"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.statementIds:1013。

- **J0360** L1027 insertStatements / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertStatements_0360（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?) on conflict(space,carrier,statement_number) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.insertStatements:1023。

- **J0361** L1043 chargeLineIds / prepareStatement / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLineIds_0361（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select c.id,c.statement_id,c.external_line_id from charge_line c join unnest(?::uuid[],?::text[]) as p(statement_id,external_line_id) on c.statement_id=p.statement_id and c.external_line_id=p.external_line_id where c.space=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.chargeLineIds:1033。

- **J0362** L1064 insertChargeLines / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertChargeLines_0362（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED') on conflict do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.insertChargeLines:1062。

- **J0363** L1074 latestCharges / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestCharges_0363（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select distinct on (charge_line_id) id,charge_line_id,revision,fee_code,line_kind,original_amount,shipment_id,currency from charge_revision where space=? and charge_line_id in (%s) order by charge_line_id,revision desc """.formatted(marks(values.size()))`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.latestCharges:1069。

- **J0364** L1085 batchChargeRevisions / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchChargeRevisions_0364（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind, currency,original_amount,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.batchChargeRevisions:1083。

- **J0365** L1093 batchInputCharges / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchInputCharges_0365（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`"insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.batchInputCharges:1091。

- **J0366** L1097 batchPendingAdjustments / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchPendingAdjustments_0366（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id, currency,state,reason,reference_statement,reference_line) values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?) on conflict(space,source_revision_id) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.batchPendingAdjustments:1095。

- **J0367** L1106 batchExpected / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchExpected_0367（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula) values(?,?,?,?,?,?,'CNY',?,?::jsonb) """`
  - 调用索引：ParcelRelationImportService.flush:790 → ParcelRelationRepository.batchExpected:1104。

- **J0368** L1113 batchAssessments / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchAssessments_0368（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality, conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.batchAssessments:1111；ParcelRelationImportService.flush:790 → ParcelRelationRepository.batchAssessments:1111。

- **J0369** L1121 batchFindings / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchFindings_0369（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`"insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.insertBills:612 → ParcelRelationImportService.flushBills:628 → ParcelRelationRepository.batchFindings:1119；ParcelRelationImportService.flush:790 → ParcelRelationRepository.batchFindings:1119。

## legacy-host / ReconciliationDispatchRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/reconciliation/ReconciliationDispatchRepository.java`

- **J0370** L26 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0370（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from audit_run where space=? and input_revision_id=? and id<>? and status in ('QUEUED','RUNNING')"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0371** L30 request / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0371（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select * from reconciliation_dispatch where space=? and run_id=? and state in ('READY','CLAIMED') order by generation desc limit 1 for update"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0372** L39 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0372（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select exists(select 1 from reconciliation_outbox where space=? and dispatch_id=? and status='DEAD')"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0373** L42 request / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0373（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update reconciliation_dispatch set state='DEAD',last_error_code='SUPERSEDED',updated_at=now() where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0374** L44 request / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationDispatchMapper.request_0374（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_lock_dispatch_capacity(?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0375** L45 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0375（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from reconciliation_dispatch where space=? and state in ('READY','CLAIMED')"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0376** L48 request / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0376（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into reconciliation_dispatch(space,id,run_id,generation,actor,organization_role,trigger_kind) select ?,?,?,coalesce(max(generation),0)+1,?,?,? from reconciliation_dispatch where space=? and run_id=? """`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0377** L52 request / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0377（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null,error=null,finished_at=null where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.reusePrepared:218 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:229 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.prepareRun:232 → ParcelRelationImportService.prepareRun:235 → ParcelRelationImportService.freezeAndDispatch:248 → ReconciliationDispatchRepository.request:18。

- **J0378** L58 claim / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationDispatchMapper.claim_0378（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_dispatch(?)"`
  - 调用索引：ReconciliationDispatchRepository.claim:57。

- **J0379** L63 claimed / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.claimed_0379（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select d.*,r.input_revision_id from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=? and d.claim_until>clock_timestamp() """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.claimed:61；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.claimed:61。

- **J0380** L77 finish / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0380（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select r.id,r.input_revision_id from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=? """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0381** L83 finish / queryForList / Q / 专项/需核验 / LOCK, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0381（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from parcel_input_revision where space=? and id=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0382** L84 finish / queryForList / Q / 专项/需核验 / LOCK, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0382（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from audit_run where space=? and id=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0383** L85 finish / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0383（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select * from reconciliation_dispatch where space=? and id=? and state='CLAIMED' and claim_owner=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0384** L89 finish / queryForMap / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0384（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status,input_revision_id,lease_expires_at>clock_timestamp() as live from audit_run where space=? and id=?"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0385** L94 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0385（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_dispatch set state=?,claim_owner=null,claim_until=null, available_at=clock_timestamp()+interval '5 seconds',updated_at=now(),last_error_code=? where space=? and id=? and state='CLAIMED' and claim_owner=? """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0386** L99 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0386（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null where space=? and id=? and status not in ('COMPLETED','CANCELLED') and (status<>'RUNNING' or lease_expires_at<=clock_timestamp())"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0387** L100 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0387（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',error=coalesce(error,?), finished_at=now(),lease_owner=null,lease_expires_at=null where space=? and id=? and status not in ('COMPLETED','CANCELLED') and (status<>'RUNNING' or lease_expires_at<=clock_timestamp()) """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0388** L106 finish / update / I / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0388（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" insert into audit_alert(space,business_type,business_id,code,severity,message,detail) values(?,'RECONCILIATION',?,'RUN_DISPATCH_FAILED','WARNING','复算调度未完成，请检查任务详情后重试',?::jsonb) on conflict(space,business_type,business_id,code) where state<>'RESOLVED' do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0389** L112 finish / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0389（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(space,actor,action,resource_id,detail) values(?,'system','RECONCILIATION_DISPATCH_FINISHED',?,?::jsonb)"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

## legacy-host / ReconciliationOutboxRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/reconciliation/ReconciliationOutboxRepository.java`

- **J0390** L15 claim / queryForList / Q / 专项/需核验 / PG, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.claim_0390（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_outbox(?)"`
  - 调用索引：ReconciliationOutboxRepository.claim:14。

- **J0391** L19 claim / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.claim_0391（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from reconciliation_outbox where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp()"`
  - 调用索引：ReconciliationOutboxRepository.claim:14。

- **J0392** L26 published / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.published_0392（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_outbox set status=case when ? then 'SENT' else 'PENDING' end, sent_at=case when ? then clock_timestamp() else sent_at end, publish_count=publish_count+case when ? then 1 else 0 end, next_attempt_at=clock_timestamp()+make_interval(secs=>least(60,power(2,least(attempts-1,6)))::int), attempts=case when ? then 0 else attempts end,lease_owner=null,lease_until=null,last_error_code=? where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp() """`
  - 调用索引：ReconciliationOutboxRepository.published:25。

- **J0393** L36 space / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.space_0393（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_message_dispatch(?,?,?,?)"`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.space:35。

- **J0394** L40 claimDispatch / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.claimDispatch_0394（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_dispatch_for(?,?)"`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.claimDispatch:39。

- **J0395** L45 deferIfReady / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.deferIfReady_0395（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_outbox o set status='PENDING',lease_owner=null,lease_until=null, next_attempt_at=greatest(clock_timestamp()+interval '5 seconds',d.available_at),last_error_code='EXECUTION_DEFERRED' from reconciliation_dispatch d where d.space=o.space and d.id=o.dispatch_id and o.space=? and o.event_id=? and d.state='READY' and o.status<>'DEAD' and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation) """`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.deferIfReady:44。

- **J0396** L53 reconcile / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.reconcile_0396（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconcile_reconciliation_outbox(?)"`
  - 调用索引：ReconciliationOutboxRepository.reconcile:53。

- **J0397** L56 refreshMetrics / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.refreshMetrics_0397（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconciliation_metrics()::text"`
  - 调用索引：ReconciliationOutboxRepository.refreshMetrics:55。

## legacy-host / AlertRepository

源码：`legacy-host/src/main/java/com/example/freightaudit/security/AlertRepository.java`

- **J0398** L25 raise / update / I / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0398（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" insert into audit_alert(id,space,business_type,business_id,code,severity,message,detail) values(?,?,?,?,?,?,?,?::jsonb) on conflict (space,business_type,business_id,code) where state<>'RESOLVED' do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),severity=excluded.severity, message=excluded.message,detail=excluded.detail """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190 → AlertRepository.raise:20；CaseApplicationService.reject:144 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20。

- **J0399** L32 raise / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0399（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_alert where space=? and business_type=? and business_id=? and code=? and state<>'RESOLVED' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190 → AlertRepository.raise:20；CaseApplicationService.reject:144 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20。

- **J0400** L35 raise / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0400（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190 → AlertRepository.raise:20；CaseApplicationService.reject:144 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.raise:20。

- **J0401** L43 resolveByBusiness / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolveByBusiness_0401（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_alert where space=? and business_id=? and state<>'RESOLVED' and code like ? """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42。

- **J0402** L48 resolveByBusiness / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolveByBusiness_0402（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now() where space=? and id=? and state<>'RESOLVED' """`
  - 调用索引：DocumentTaskWorker.processOne:68 → DocumentTaskWorker.processOneInBackground:75 → DocumentTaskWorker.execute:106 → DocumentTaskWorker.recordAlert:190 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42。

- **J0403** L57 acknowledge / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.acknowledge_0403（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='ACKNOWLEDGED',acknowledged_by=?,acknowledged_at=now() where space=? and id=? and state='OPEN' """`
  - 调用索引：AlertRepository.acknowledge:56。

- **J0404** L65 resolve / update / U / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolve_0404（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now(), detail=detail||?::jsonb where space=? and id=? and state<>'RESOLVED' """`
  - 调用索引：AlertRepository.resolve:64。

- **J0405** L79 list / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.list_0405（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,business_type,business_id,code,severity,message,state,occurrences,detail, first_seen_at,last_seen_at,acknowledged_by,acknowledged_at,resolved_by,resolved_at from audit_alert where space=?"""+filter+""" order by case state when 'OPEN' then 0 when 'ACKNOWLEDGED' then 1 else 2 end,last_seen_at desc limit ? """`
  - 调用索引：AlertRepository.list:74。

- **J0406** L87 summary / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.summary_0406（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) filter(where state='OPEN') as open, count(*) filter(where state='ACKNOWLEDGED') as acknowledged, count(*) filter(where state='RESOLVED') as resolved from audit_alert where space=? """`
  - 调用索引：AlertRepository.summary:86。

- **J0407** L99 trace / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.trace_0407（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select created_at,actor,action,resource_id,detail from audit_event where space=? and (resource_id=? or detail::text like ?) order by created_at desc limit ? """`
  - 调用索引：AlertRepository.trace:95。

- **J0408** L104 trace / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.trace_0408（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,business_type,business_id,code,severity,message,state,occurrences,last_seen_at from audit_alert where space=? and business_id=? order by last_seen_at desc limit ? """`
  - 调用索引：AlertRepository.trace:95。

- **J0409** L111 businessOf / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.businessOf_0409（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select business_id from audit_alert where space=? and id=?"`
  - 调用索引：AlertRepository.acknowledge:56 → AlertRepository.businessOf:110；AlertRepository.resolve:64 → AlertRepository.businessOf:110。

- **J0410** L115 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.event_0410（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.confirm:166 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.executePrepared:252 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.resume:401 → ParcelRelationImportService.executeRun:259 → ParcelRelationImportService.executeRun:262 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114。

## legacy-host / RuntimeDatabaseGuard

源码：`legacy-host/src/main/java/com/example/freightaudit/security/RuntimeDatabaseGuard.java`

- **J0411** L17 requireRuntimeRole / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`""" select r.rolsuper or r.rolbypassrls or exists( select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind in ('r','p','v','S') and c.relowner=r.oid) from pg_roles r where r.rolname=current_user """`
  - 调用索引：检查源码直接入口。

## legacy-host / RuntimeDatabaseProvisioner

源码：`legacy-host/src/main/java/com/example/freightaudit/security/RuntimeDatabaseProvisioner.java`

- **J0412** L24 grantRuntime / executeQuery / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"select current_user"`
  - 调用索引：检查源码直接入口。

- **J0413** L27 grantRuntime / prepareStatement / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"select rolsuper or rolbypassrls or rolcreaterole or rolcreatedb or exists(select 1 from pg_auth_members where member=pg_roles.oid) or exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relowner=pg_roles.oid) from pg_roles where rolname=?"`
  - 调用索引：检查源码直接入口。

- **J0414** L34 grantRuntime / prepareStatement / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"select quote_literal(?)"`
  - 调用索引：检查源码直接入口。

- **J0415** L39 grantRuntime / execute / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`(exists?"alter":"create")+" role "+identifier+" login nosuperuser nobypassrls nocreatedb nocreaterole password "+literal`
  - 调用索引：检查源码直接入口。

- **J0416** L40 grantRuntime / execute / Q/特殊? / 专项/需核验 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"revoke create on schema public from public"`
  - 调用索引：检查源码直接入口。

- **J0417** L41 grantRuntime / execute / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"grant usage on schema public to "+identifier`
  - 调用索引：检查源码直接入口。

- **J0418** L43 grantRuntime / executeQuery / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"select quote_ident(c.relname) from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind='r' and c.relname not in ('reconciliation_resource_lock','reconciliation_dispatch_capacity') and (c.relrowsecurity or c.relname like 'batch\\_%' escape '\\')"`
  - 调用索引：检查源码直接入口。

- **J0419** L46 grantRuntime / execute / Q / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"grant select,insert,update,delete on "+table+" to "+identifier`
  - 调用索引：检查源码直接入口。

- **J0420** L47 grantRuntime / execute / Q / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"grant usage,select on all sequences in schema public to "+identifier`
  - 调用索引：检查源码直接入口。

- **J0421** L48 grantRuntime / execute / Q / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"grant select on recovery_balance to "+identifier`
  - 调用索引：检查源码直接入口。

- **J0422** L61 grantRuntime / execute / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`"grant execute on function "+function+" to "+identifier`
  - 调用索引：检查源码直接入口。

## legacy-host / SharedModelQuota

源码：`legacy-host/src/main/java/com/example/freightaudit/security/SharedModelQuota.java`

- **J0423** L76 acquire / update / I / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 SharedModelQuotaMapper.acquire_0423（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_quota_day(day,epoch) values(?,?) on conflict (day) do nothing"`
  - 调用索引：ContractExtractionApplicationService.candidate:54 → DemoQuota.acquire:40 → SharedModelQuota.acquire:63。

- **J0424** L82 acquire / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 SharedModelQuotaMapper.acquire_0424（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select epoch from audit_quota_day where day=?"`
  - 调用索引：ContractExtractionApplicationService.candidate:54 → DemoQuota.acquire:40 → SharedModelQuota.acquire:63。

## legacy-host / TenantDataSource

源码：`legacy-host/src/main/java/com/example/freightaudit/security/TenantDataSource.java`

- **J0425** L51 initialize / prepareStatement / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；基础设施专项/白名单（02）。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TenantDataSource.getConnection:20 → TenantDataSource.scoped:44 → TenantDataSource.initialize:47；TenantDataSource.getConnection:21 → TenantDataSource.scoped:44 → TenantDataSource.initialize:47；TenantDataSource.getConnection:20 → TenantDataSource.scoped:44 → TenantDataSource.invoke:56 → TenantDataSource.initialize:47；TenantDataSource.getConnection:21 → TenantDataSource.scoped:44 → TenantDataSource.invoke:56 → TenantDataSource.initialize:47。

## legacy-host / TenantTransactions

源码：`legacy-host/src/main/java/com/example/freightaudit/security/TenantTransactions.java`

- **J0426** L48 execute / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantTransactionsMapper.execute_0426（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.pages:29 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.review:209 → CandidateEvidence.pages:29 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.reviewDetails:193 → CandidateEvidence.blocks:37 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.review:209 → CandidateEvidence.blocks:37 → TenantTransactions.read:15 → TenantTransactions.execute:40；TariffController.list:29 → TariffApplicationService.list:36 → ContractRepository.list:51 → TenantTransactions.read:15 → TenantTransactions.execute:40。

- **J0427** L50 execute / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 TenantTransactionsMapper.execute_0427（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('statement_timeout',?,true),set_config('idle_in_transaction_session_timeout',?,true)"`
  - 调用索引：ContractRepository.reviewDetails:193 → CandidateEvidence.pages:29 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.review:209 → CandidateEvidence.pages:29 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.reviewDetails:193 → CandidateEvidence.blocks:37 → TenantTransactions.read:15 → TenantTransactions.execute:40；ContractRepository.review:209 → CandidateEvidence.blocks:37 → TenantTransactions.read:15 → TenantTransactions.execute:40；TariffController.list:29 → TariffApplicationService.list:36 → ContractRepository.list:51 → TenantTransactions.read:15 → TenantTransactions.execute:40。

## audit-service / AuditBatch

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/batch/AuditBatch.java`

- **J0428** L55 freightJob / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.freightJob_0428（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set completed_count=?,status='RUNNING' where id=?"`
  - 调用索引：AuditBatch.freightJob:43。

- **J0429** L58 freightJob / update / U / 专项/需核验 / CAS候选, PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.freightJob_0429（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set statistics=?::jsonb,status='COMPLETED',finished_at=now(),error=null where id=?"`
  - 调用索引：AuditBatch.freightJob:43。

- **J0430** L86 create / update / I / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.create_0430（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,'STARTING','java-3',?,?)"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.create:83；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.create:83；AuditBatch.dailyTask:146 → AuditBatch.create:83；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:83；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:83。

- **J0431** L102 execute / update / U / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0431（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update audit_run set job_execution_id=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:98；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.execute:98；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98。

- **J0432** L104 execute / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0432（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:98；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.execute:98；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98。

- **J0433** L107 execute / update / U / 专项/需核验 / CAS候选, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.execute_0433（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=?"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditBatch.execute:98；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.execute:98；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口） → AuditBatch.execute:98。

- **J0434** L113 recoverOrphans / queryForList / Q / 专项/需核验 / PG, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0434（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_open_runs()"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.recoverOrphans:111；AuditBatch.startupRecovery:137 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111；AuditBatch.dailyTask:146 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111。

- **J0435** L120 recoverOrphans / queryForObject / Q / 专项/需核验 / TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0435（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from audit_run where id=? and input_revision_id is null"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.recoverOrphans:111；AuditBatch.startupRecovery:137 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111；AuditBatch.dailyTask:146 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111。

- **J0436** L125 recoverOrphans / update / U / 专项/需核验 / CAS候选, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0436（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=? and input_revision_id is null"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.recoverOrphans:111；AuditBatch.startupRecovery:137 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111；AuditBatch.dailyTask:146 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111。

- **J0437** L132 recoverOrphans / update / U / 专项/需核验 / CAS候选, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.recoverOrphans_0437（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='FAILED',error=? where id=? and input_revision_id is null and status in ('STARTING','RUNNING')"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.recoverOrphans:111；AuditBatch.startupRecovery:137 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111；AuditBatch.dailyTask:146 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111。

- **J0438** L153 dailyTask / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.dailyTask_0438（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_due_datasets()"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口）；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口）。

- **J0439** L158 dailyTask / queryForObject / Q / 专项/需核验 / ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditBatchMapper.dailyTask_0439（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=?"`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口）；AuditBatch.dailyTask:146 → AuditBatch.dailyTask（定时入口）。

## audit-service / ContractRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/contract/ContractRepository.java`

- **J0440** L35 lock / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.lock_0440（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from tariff_version where space=? and id=? for update"`
  - 调用索引：TariffApplicationService.revise:29 → ContractRepository.revise:69 → ContractRepository.lock:34；TariffApplicationService.submit:33 → ContractRepository.submit:95 → ContractRepository.lock:34；TariffApplicationService.approve:37 → ContractRepository.approve:111 → ContractRepository.lock:34；TariffApplicationService.returnToDraft:41 → ContractRepository.returnToDraft:126 → ContractRepository.lock:34。

- **J0441** L61 draft / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.draft_0441（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from tariff_candidate_ref where space=? and id=? and parse_status<>'FAILED'"`
  - 调用索引：TariffApplicationService.draft:25 → ContractRepository.draft:57。

- **J0442** L62 draft / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.draft_0442（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,candidate_id,revision_no) values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,1)"`
  - 调用索引：TariffApplicationService.draft:25 → ContractRepository.draft:57。

- **J0443** L84 revise / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.revise_0443（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,candidate_id,revision_no,supersedes_id) values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?)"""`
  - 调用索引：TariffApplicationService.revise:29 → ContractRepository.revise:69。

- **J0444** L90 revise / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.revise_0444（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set status='REVISED' where space=? and id=? and status=?"`
  - 调用索引：TariffApplicationService.revise:29 → ContractRepository.revise:69。

- **J0445** L102 submit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.submit_0445（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version set status='IN_REVIEW',submitted_by=?,submitted_at=now(), returned_by=null,returned_at=null,return_reason=null where space=? and id=? and status=?"""`
  - 调用索引：TariffApplicationService.submit:33 → ContractRepository.submit:95。

- **J0446** L119 approve / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.approve_0446（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set reviewed_by=?,reviewed_at=now() where space=? and id=? and status='IN_REVIEW' and reviewed_at is null"`
  - 调用索引：TariffApplicationService.approve:37 → ContractRepository.approve:111。

- **J0447** L133 returnToDraft / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.returnToDraft_0447（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version set status='RETURNED',returned_by=?,returned_at=now(),return_reason=?, reviewed_by=null,reviewed_at=null where space=? and id=? and status='IN_REVIEW'"""`
  - 调用索引：TariffApplicationService.returnToDraft:41 → ContractRepository.returnToDraft:126。

- **J0448** L145 publish / queryForList / Q / 专项/需核验 / LOCK, PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ContractMapper.publish_0448（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法。
  - SQL 参数：`"select pg_advisory_xact_lock(hashtextextended(?,0))"`
  - 调用索引：TariffApplicationService.publish:45 → ContractRepository.publish:142。

- **J0449** L146 publish / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.publish_0449（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from tariff_version where space=? and id=? for update"`
  - 调用索引：TariffApplicationService.publish:45 → ContractRepository.publish:142。

- **J0450** L154 publish / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.publish_0450（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update tariff_version v set status='PUBLISHED',published_at=now(),published_by=? where v.id=? and v.space=? and v.status='IN_REVIEW' and not exists(select 1 from tariff_version p where p.space=v.space and p.carrier=v.carrier and p.contract=v.contract and p.route=v.route and p.service=v.service and p.status='PUBLISHED' and p.id<>v.id and p.start_date<=v.end_date and p.end_date>=v.start_date) """`
  - 调用索引：TariffApplicationService.publish:45 → ContractRepository.publish:142。

- **J0451** L169 withdraw / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.withdraw_0451（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update tariff_version set status='WITHDRAWN',withdrawn_by=?,withdrawn_at=now() where space=? and id=? and status='PUBLISHED'"`
  - 调用索引：TariffApplicationService.withdraw:49 → ContractRepository.withdraw:166。

- **J0452** L178 requireEvidence / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.requireEvidence_0452（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select count(*) from tariff_field_review where space=? and version_id=? and terms_snapshot=?::jsonb"`
  - 调用索引：TariffApplicationService.approve:37 → ContractRepository.approve:111 → ContractRepository.requireEvidence:176；TariffApplicationService.publish:45 → ContractRepository.publish:142 → ContractRepository.requireEvidence:176。

- **J0453** L194 reviewDetails / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.reviewDetails_0453（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select id,reviewer,created_at,source_kind,items::text as items from tariff_field_review where space=? and version_id=? order by created_at,id"`
  - 调用索引：TariffApplicationService.reviewDetails:21 → ContractRepository.reviewDetails:182。

- **J0454** L216 review / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.review_0454（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_field_review(id,space,version_id,candidate_id,terms_snapshot,source_hash,items,reviewer,source_kind) values(?,?,?,?,?::jsonb,?,?::jsonb,?,?)"`
  - 调用索引：TariffApplicationService.review:22 → ContractRepository.review:198。

- **J0455** L223 versionForReview / queryForList / U / 专项/需核验 / LOCK, CAS候选, PG, DYN, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.versionForReview_0455（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select v.terms::text as terms,v.candidate_id,v.published_at,v.evidence_required,v.status,v.reviewed_at, v.revision_no,v.supersedes_id,v.return_reason,c.source_hash,c.parse_status,c.source_kind from tariff_version v join tariff_candidate_ref c on c.space=v.space and c.id=v.candidate_id where v.space=? and v.id=? """+(lock?" for update of v":"")`
  - 调用索引：TariffApplicationService.reviewDetails:21 → ContractRepository.reviewDetails:182 → ContractRepository.versionForReview:222；TariffApplicationService.review:22 → ContractRepository.review:198 → ContractRepository.versionForReview:222。

- **J0456** L236 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ContractMapper.event_0456（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：TariffApplicationService.draft:25 → ContractRepository.draft:57 → ContractRepository.event:235；TariffApplicationService.revise:29 → ContractRepository.revise:69 → ContractRepository.event:235；TariffApplicationService.submit:33 → ContractRepository.submit:95 → ContractRepository.event:235；TariffApplicationService.approve:37 → ContractRepository.approve:111 → ContractRepository.event:235。

## audit-service / TariffAttachmentRules

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/contract/TariffAttachmentRules.java`

- **J0457** L61 requireConsistent / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentRulesMapper.requireConsistent_0457（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from tariff_version_attachment l where l.space=? and l.version_id=? """`
  - 调用索引：TariffAttachmentRules.requireConsistent:60。

- **J0458** L66 requireConsistent / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentRulesMapper.requireConsistent_0458（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select m.field,m.value_text,m.raw_text from tariff_rate_mapping m join tariff_version_attachment l on l.space=m.space and l.attachment_id=m.attachment_id where m.space=? and l.version_id=? order by m.field,m.attachment_id """`
  - 调用索引：TariffAttachmentRules.requireConsistent:60。

## audit-service / TariffAttachmentStore

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/contract/TariffAttachmentStore.java`

- **J0459** L27 attachments / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.attachments_0459（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select attachment_id,content_sha256,created_at from tariff_version_attachment where space=? and version_id=? order by created_at,attachment_id """`
  - 调用索引：TariffAttachmentStore.attachments:26。

- **J0460** L34 attachmentForContent / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.attachmentForContent_0460（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select attachment_id from tariff_version_attachment where space=? and version_id=? and content_sha256=?"`
  - 调用索引：TariffAttachmentStore.attach:39 → TariffAttachmentStore.attachmentForContent:32。

- **J0461** L45 attach / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.attach_0461（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_version_attachment(space,version_id,attachment_id,content_sha256) values(?,?,?,?) on conflict(space,version_id,attachment_id) do nothing """`
  - 调用索引：TariffAttachmentStore.attach:39。

- **J0462** L56 version / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.version_0462（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select l.version_id,l.content_sha256,v.status,v.terms::text as terms from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id where l.space=? and l.attachment_id=? """`
  - 调用索引：TariffAttachmentStore.recordMapping:79 → TariffAttachmentStore.version:54；TariffAttachmentStore.clear:102 → TariffAttachmentStore.version:54。

- **J0463** L68 status / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.status_0463（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,status from tariff_version where space=? and id=?"`
  - 调用索引：TariffAttachmentStore.status:66。

- **J0464** L74 mappings / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.mappings_0464（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by,created_at from tariff_rate_mapping where space=? and attachment_id=? order by field """`
  - 调用索引：TariffAttachmentStore.mappings:73。

- **J0465** L87 recordMapping / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.recordMapping_0465（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_rate_mapping(space,attachment_id,field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by) values(?,?,?,?,?,?,?,?,?) on conflict(space,attachment_id,field) do update set sheet_index=excluded.sheet_index,row_no=excluded.row_no, col_no=excluded.col_no,raw_text=excluded.raw_text,value_text=excluded.value_text, confirmed_by=excluded.confirmed_by,created_at=now() """`
  - 调用索引：TariffAttachmentStore.recordMapping:79。

- **J0466** L106 clear / update / D / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.clear_0466（清单追踪名，最终以 03 工作卡命名）；delete int。
  - SQL 参数：`"delete from tariff_rate_mapping where space=? and attachment_id=? and field=?"`
  - 调用索引：TariffAttachmentStore.clear:102。

- **J0467** L111 requireEditable / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.requireEditable_0467（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select status from tariff_version where space=? and id=? for update"`
  - 调用索引：TariffAttachmentStore.attach:39 → TariffAttachmentStore.requireEditable:110。

- **J0468** L119 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TariffAttachmentMapper.event_0468（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：TariffAttachmentStore.attach:39 → TariffAttachmentStore.event:118；TariffAttachmentStore.recordMapping:79 → TariffAttachmentStore.event:118。

## audit-service / DatabaseRoleCheck

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/DatabaseRoleCheck.java`

- **J0469** L21 run / queryForMap / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`""" select current_user as name,r.rolsuper,r.rolbypassrls, (select count(*) from pg_tables where schemaname='public' and tableowner=current_user) as owned from pg_roles r where r.rolname=current_user """`
  - 调用索引：DatabaseRoleCheck.run:20。

## audit-service / DocumentEventInbox

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/document/DocumentEventInbox.java`

- **J0470** L60 receive / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.receive_0470（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into audit_document_event_inbox(event_id,consumer,space,event_type,aggregate_id,payload_digest,payload) values(?,?,?,?,?,?,?::jsonb) on conflict(event_id) do nothing """`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39。

- **J0471** L69 receive / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.receive_0471（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select payload_digest from audit_document_event_inbox where event_id=? and space=?"`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39。

- **J0472** L97 project / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.project_0472（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate_ref(space,id,purpose,source_kind,parse_status,source_hash,extraction_version) values(?,?,?,?,?,?,?) on conflict(space,id) do nothing """`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39 → DocumentEventInbox.project:85。

- **J0473** L123 projectBill / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.projectBill_0473（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select 1 from bill_review where space=? and candidate_id=? limit 1"`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39 → DocumentEventInbox.project:85 → DocumentEventInbox.projectBill:110。

- **J0474** L127 projectBill / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.projectBill_0474（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into bill_review(id,space,task_id,candidate_id,source_document_id,source_kind,carrier, contract_number,statement_number,status,filled_by) values(?,?,?,?,?,?,?,?,?,'READY',?) """`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39 → DocumentEventInbox.project:85 → DocumentEventInbox.projectBill:110。

- **J0475** L140 delivered / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.delivered_0475（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select 1 from audit_document_event_inbox where space=? and payload->'payload'->>'candidateId'=? limit 1"`
  - 调用索引：DocumentEventInbox.delivered:139。

- **J0476** L144 sourceCandidate / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentEventInboxMapper.sourceCandidate_0476（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select payload->'payload'->>'candidateId' from audit_document_event_inbox where space=? and payload->'payload'->>'sourceDocumentId'=? order by received_at desc limit 1 """`
  - 调用索引：DocumentEventInbox.sourceCandidate:143。

## audit-service / ClaimGuardRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/domain/ClaimGuardRepository.java`

- **J0477** L82 acquire / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.acquire_0477（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update source_claim_guard set state='EXPIRED',updated_at=now() where space=? and charge_line_id=? and obligation_key=? and state='ACTIVE' and expires_at<=now() """`
  - 调用索引：ClaimGuardRepository.acquire:73。

- **J0478** L103 acquire / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.acquire_0478（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into source_claim_guard(space,charge_line_id,obligation_key,claim_key,guard_token, source_version,state,expires_at) values(?,?,?,?,?,?,'ACTIVE',?) """`
  - 调用索引：ClaimGuardRepository.acquire:73。

- **J0479** L109 acquire / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.acquire_0479（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update source_claim_guard set claim_key=?,guard_token=?,source_version=?,state='ACTIVE', expires_at=?,bound_case_id=null,bound_allocation_id=null,release_reason=null,updated_at=now() where space=? and charge_line_id=? and obligation_key=? """`
  - 调用索引：ClaimGuardRepository.acquire:73。

- **J0480** L141 bind / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.bind_0480（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update source_claim_guard set state='BOUND',bound_case_id=?,bound_allocation_id=?,updated_at=now() where space=? and claim_key=? and state='ACTIVE' """`
  - 调用索引：ClaimGuardRepository.bind:123。

- **J0481** L164 release / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.release_0481（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update source_claim_guard set state='RELEASED',release_reason=?,bound_case_id=null, bound_allocation_id=null,updated_at=now() where space=? and claim_key=? and state in ('ACTIVE','BOUND') """`
  - 调用索引：ClaimGuardRepository.release:152。

- **J0482** L179 query / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.query_0482（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update source_claim_guard set state='EXPIRED',updated_at=now() where space=? and claim_key=? and state='ACTIVE'"`
  - 调用索引：ClaimGuardRepository.query:174。

- **J0483** L198 assessmentSnapshot / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.assessmentSnapshot_0483（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id as assessment_id,a.run_id,a.difference,a.currency,a.calculation_state,a.quality, a.eligibility,a.expected_charge_id,cr.id as charge_revision_id,cr.revision,cr.fee_code, cr.original_amount,cr.original_tracking,cr.shipment_id,cl.id as charge_line_id, cl.identity_status,cl.source_version,cl.external_line_id, coalesce(st.statement_number,cl.statement_number) as statement_number, ps.tracking_normalized,r.status as run_status from charge_assessment a join audit_run r on r.space=a.space and r.id=a.run_id join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id left join carrier_statement st on st.space=cl.space and st.id=cl.statement_id left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id where a.space=? and a.id=? """`
  - 调用索引：ClaimGuardRepository.assessmentSnapshot:196。

- **J0484** L247 resultSnapshot / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.resultSnapshot_0484（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select r.status as run_status,s.recoverable,s.currency,s.status as result_status, s.claim_fingerprint,coalesce(s.body->'qualityIssues','[]'::jsonb)::text as quality_issues from audit_run r join shipment_result s on s.run_id=r.id where r.space=? and r.id=? and s.tracking_id=? """`
  - 调用索引：ClaimGuardRepository.resultSnapshot:245。

- **J0485** L277 eligibilityPage / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.eligibilityPage_0485（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? and status='COMPLETED' order by created_at desc limit 1 """`
  - 调用索引：ClaimGuardRepository.eligibilityPage:275。

- **J0486** L288 eligibilityPage / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.eligibilityPage_0486（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id as assessment_id,a.run_id,cr.charge_line_id,a.difference,a.currency,a.expected_charge_id, cr.id as charge_revision_id,cr.fee_code,cr.original_amount,cr.original_tracking,cr.shipment_id, ps.tracking_normalized,cl.external_line_id, coalesce(st.statement_number,cl.statement_number) as statement_number from charge_assessment a join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id left join carrier_statement st on st.space=cl.space and st.id=cl.statement_id left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id where a.space=? and a.run_id=? and a.eligibility='ELIGIBLE' and a.charge_revision_id is not null and cr.shipment_id in ( select v.shipment_id from parcel_shipment_revision v where v.space=a.space and v.input_revision_id=? order by v.tracking_normalized limit ? offset ?) order by cr.original_tracking,cr.fee_code """`
  - 调用索引：ClaimGuardRepository.eligibilityPage:275。

- **J0487** L339 sourceFor / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.sourceFor_0487（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.run_id,a.charge_revision_id,a.difference,a.currency,a.calculation_state,a.quality, a.eligibility,r.status as run_status,cr.charge_line_id,cl.identity_status from charge_assessment a join audit_run r on r.space=a.space and r.id=a.run_id join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id where a.space=? and a.id=? """`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.sourceFor:338。

- **J0488** L369 requireNoPendingAdjustment / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.requireNoPendingAdjustment_0488（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from charge_adjustment a join charge_revision r on r.space=a.space and r.id=a.source_revision_id where a.space=? and a.state='PENDING' and r.charge_line_id=? """`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.requireNoPendingAdjustment:368。

- **J0489** L377 lockLine / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.lockLine_0489（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from charge_line where space=? and id=? for update"`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.lockLine:376；ClaimGuardRepository.bind:123 → ClaimGuardRepository.lockLine:376。

- **J0490** L381 currentVersion / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.currentVersion_0490（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_version from charge_line where space=? and id=?"`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.currentVersion:380；ClaimGuardRepository.bind:123 → ClaimGuardRepository.currentVersion:380。

- **J0491** L384 guard / queryForList / Q / 专项/需核验 / LOCK, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.guard_0491（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合。
  - SQL 参数：`"select * from source_claim_guard where space=? and charge_line_id=? and obligation_key=?" +(lock?" for update":"")`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.guard:383。

- **J0492** L389 byClaim / queryForList / Q / 专项/需核验 / LOCK, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.byClaim_0492（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合。
  - SQL 参数：`"select * from source_claim_guard where space=? and claim_key=?" +(lock?" for update":"")`
  - 调用索引：ClaimGuardRepository.bind:123 → ClaimGuardRepository.byClaim:388；ClaimGuardRepository.release:152 → ClaimGuardRepository.byClaim:388；ClaimGuardRepository.query:174 → ClaimGuardRepository.byClaim:388。

- **J0493** L421 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimGuardMapper.event_0493（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ClaimGuardRepository.acquire:73 → ClaimGuardRepository.event:420；ClaimGuardRepository.bind:123 → ClaimGuardRepository.event:420；ClaimGuardRepository.release:152 → ClaimGuardRepository.event:420。

## audit-service / SourceMutationRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/domain/SourceMutationRepository.java`

- **J0494** L36 addAdjustment / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.addAdjustment_0494（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from charge_revision where space=? and id=? and charge_line_id=? """`
  - 调用索引：SourceMutationRepository.addAdjustment:28。

- **J0495** L42 addAdjustment / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.addAdjustment_0495（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_adjustment(id,space,source_revision_id,target_revision_id,state,amount,reference_line,created_by) values(?,?,?,?,'PENDING',?,?,?) """`
  - 调用索引：SourceMutationRepository.addAdjustment:28。

- **J0496** L63 resolveAdjustment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.resolveAdjustment_0496（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.state,r.charge_line_id from charge_adjustment a join charge_revision r on r.space=a.space and r.id=a.source_revision_id where a.space=? and a.id=? """`
  - 调用索引：SourceMutationRepository.resolveAdjustment:59。

- **J0497** L72 resolveAdjustment / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.resolveAdjustment_0497（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select state from charge_adjustment where space=? and id=? for update"`
  - 调用索引：SourceMutationRepository.resolveAdjustment:59。

- **J0498** L79 resolveAdjustment / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.resolveAdjustment_0498（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update charge_adjustment set state=?,updated_at=now() where space=? and id=? and state='PENDING'"`
  - 调用索引：SourceMutationRepository.resolveAdjustment:59。

- **J0499** L95 lockLine / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.lockLine_0499（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select source_version from charge_line where space=? and id=? for update"`
  - 调用索引：SourceMutationRepository.addAdjustment:28 → SourceMutationRepository.lockLine:94；SourceMutationRepository.resolveAdjustment:59 → SourceMutationRepository.lockLine:94。

- **J0500** L101 requireNoActiveClaim / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.requireNoActiveClaim_0500（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update source_claim_guard set state='EXPIRED',updated_at=now() where space=? and charge_line_id=? and state='ACTIVE' and expires_at<=now() """`
  - 调用索引：SourceMutationRepository.addAdjustment:28 → SourceMutationRepository.requireNoActiveClaim:100；SourceMutationRepository.resolveAdjustment:59 → SourceMutationRepository.requireNoActiveClaim:100。

- **J0501** L105 requireNoActiveClaim / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.requireNoActiveClaim_0501（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from source_claim_guard where space=? and charge_line_id=? and state in ('ACTIVE','BOUND') """`
  - 调用索引：SourceMutationRepository.addAdjustment:28 → SourceMutationRepository.requireNoActiveClaim:100；SourceMutationRepository.resolveAdjustment:59 → SourceMutationRepository.requireNoActiveClaim:100。

- **J0502** L112 bumpVersion / queryForObject / U / 专项/需核验 / RET, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.bumpVersion_0502（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法。
  - SQL 参数：`""" update charge_line set source_version=source_version+1 where space=? and id=? returning source_version """`
  - 调用索引：SourceMutationRepository.addAdjustment:28 → SourceMutationRepository.bumpVersion:111；SourceMutationRepository.resolveAdjustment:59 → SourceMutationRepository.bumpVersion:111。

- **J0503** L136 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 SourceMutationMapper.event_0503（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：SourceMutationRepository.addAdjustment:28 → SourceMutationRepository.event:135；SourceMutationRepository.resolveAdjustment:59 → SourceMutationRepository.event:135。

## audit-service / AuditStore

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/AuditStore.java`

- **J0504** L38 requireRun / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.requireRun_0504（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select r.id from audit_run r join dataset d on d.id=r.dataset_id where r.id=? and d.space=?"`
  - 调用索引：AuditStore.requireRun:37。

- **J0505** L55 importDataset / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.importDataset_0505（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?) on conflict(space,kind,sha256) do nothing"`
  - 调用索引：ParcelImportApplicationService.upload:55 → AuditStore.importDataset:45。

- **J0506** L56 importDataset / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.importDataset_0506（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where kind=? and sha256=? and space=?"`
  - 调用索引：ParcelImportApplicationService.upload:55 → AuditStore.importDataset:45。

- **J0507** L81 dataset / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.dataset_0507（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from dataset where id=? and space=?"`
  - 调用索引：AuditBatch.freightJob:43 → AuditBatch.calculate:39 → AuditStore.dataset:80；AuditBatch.enqueue:66 → AuditBatch.create:83 → AuditStore.dataset:80；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.create:83 → AuditStore.dataset:80；AuditBatch.dailyTask:146 → AuditBatch.create:83 → AuditStore.dataset:80；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:83 → AuditStore.dataset:80。

- **J0508** L84 datasets / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.datasets_0508（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc"`
  - 调用索引：AuditStore.datasets:83。

- **J0509** L88 saveResult / update / I / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.saveResult_0509（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id) do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable"`
  - 调用索引：AuditStore.saveResult:86。

- **J0510** L94 saveResults / batchUpdate / I / 专项/需核验 / BATCH, PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.saveResults_0510（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb) on conflict(run_id,tracking_id) do update set body=excluded.body,status=excluded.status,recoverable=excluded.recoverable """`
  - 调用索引：AuditBatch.freightJob:43 → AuditStore.saveResults:92。

- **J0511** L105 results / query / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.results_0511（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from shipment_result where run_id=? order by tracking_id"`
  - 调用索引：AuditStore.results:104。

- **J0512** L108 result / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 AuditMapper.result_0512（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select body::text from shipment_result where run_id=? and tracking_id=?"`
  - 调用索引：AuditStore.result:107。

- **J0513** L110 runs / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.runs_0513（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.id=r.dataset_id where d.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc"`
  - 调用索引：AuditStore.runs:110。

- **J0514** L112 recoveryEvent / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.recoveryEvent_0514（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into audit_event(actor,action,resource_id,detail,space) select 'startup',?,?,?::jsonb,d.space from audit_run r join dataset d on d.id=r.dataset_id where r.id=?::uuid """`
  - 调用索引：AuditBatch.startupRecovery:137 → AuditBatch.recoverOrphans:111 → AuditStore.recoveryEvent:111；AuditBatch.startupRecovery:137 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111 → AuditStore.recoveryEvent:111；AuditBatch.dailyTask:146 → AuditBatch.Object:140 → AuditBatch.recoverOrphans:111 → AuditStore.recoveryEvent:111。

- **J0515** L118 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AuditMapper.event_0515（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：AuditBatch.enqueue:66 → AuditBatch.dispatch:71 → AuditStore.event:117；AuditBatch.enqueue:66 → AuditBatch.create:83 → AuditStore.event:117；AuditBatch.freightJob:43 → AuditBatch.start:90 → AuditBatch.create:83 → AuditStore.event:117；AuditBatch.dailyTask:146 → AuditBatch.create:83 → AuditStore.event:117；AuditBatch.startupRecovery:137 → AuditBatch.dailyTask（定时入口） → AuditBatch.create:83 → AuditStore.event:117。

## audit-service / ParcelImportApplicationService

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/ParcelImportApplicationService.java`

- **J0516** L70 upload / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelImportApplicationMapper.upload_0516（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select terms::text from tariff_version where space=? and carrier=? and contract=? and divisor=? and status='PUBLISHED' order by start_date """`
  - 调用索引：ParcelImportApplicationService.upload:55。

## audit-service / QueueRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/QueueRepository.java`

- **J0517** L24 query / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.query_0517（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=? and space=?"`
  - 调用索引：QueueRepository.page:89 → QueueRepository.rowsInSnapshot:72 → QueueRepository.query:23；QueueRepository.rows:115 → QueueRepository.rowsInSnapshot:72 → QueueRepository.query:23；QueueRepository.legacy:118 → QueueRepository.rowsInSnapshot:72 → QueueRepository.query:23；QueueRepository.page:89 → QueueRepository.query:23；QueueRepository.summary:97 → QueueRepository.query:23。

- **J0518** L79 rowsInSnapshot / query / Q/特殊? / 专项/需核验 / DYN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.rowsInSnapshot_0518（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`sql`（动态/复用 SQL：见本类 query 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：QueueRepository.page:89 → QueueRepository.rowsInSnapshot:72；QueueRepository.rows:115 → QueueRepository.rowsInSnapshot:72；QueueRepository.legacy:118 → QueueRepository.rowsInSnapshot:72。

- **J0519** L93 page / queryForObject / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.page_0519（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select count(*) from ("+q.sql()+") f"`
  - 调用索引：QueueRepository.page:89。

- **J0520** L100 summary / queryForMap / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0520（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select count(*) as total,count(*) filter(where eligible) as pending,count(*) filter(where bulk) as bulk"+from`
  - 调用索引：QueueRepository.summary:97。

- **J0521** L101 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0521（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select currency,count(*) as count,coalesce(sum(recoverable) filter(where eligible),0) as pending_amount"+from+" group by currency order by currency"`
  - 调用索引：QueueRepository.summary:97。

- **J0522** L102 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0522（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select distinct review_state"+from+" order by review_state"`
  - 调用索引：QueueRepository.summary:97。

- **J0523** L105 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0523（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select queue_carrier as value,count(*) as count"+from+" where queue_carrier<>'' group by queue_carrier order by queue_carrier"`
  - 调用索引：QueueRepository.summary:97。

- **J0524** L106 summary / queryForList / Q / 专项/需核验 / DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0524（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select queue_date as value,count(*) as count"+from+" where status<>'CLEAN' and queue_date<>'' group by queue_date order by queue_date"`
  - 调用索引：QueueRepository.summary:97。

- **J0525** L107 summary / queryForList / Q / 专项/需核验 / PG, DYN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 QueueMapper.summary_0525（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select reason,count(*) as count from (select "+reasonLabel("item->>'code'")+" as reason"+from+" cross join lateral jsonb_array_elements(queue_body->'findings') item) counts where reason<>'' group by reason order by reason"`
  - 调用索引：QueueRepository.summary:97。

- **J0526** L109 summary / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.summary_0526（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where id=? and space=?"`
  - 调用索引：QueueRepository.summary:97。

- **J0527** L121 legacy / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 QueueMapper.legacy_0527（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where id=? and space=?"`
  - 调用索引：QueueRepository.legacy:118。

## audit-service / BillCandidateRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/BillCandidateRepository.java`

- **J0528** L25 list / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.list_0528（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select b.id,b.carrier,b.contract_number,b.statement_number,b.source_kind,b.status,b.candidate_id, b.filled_by,b.filled_at,b.confirmed_at,b.input_revision_id, (select count(*) from bill_review_line l where l.space=b.space and l.bill_id=b.id) as line_count from bill_review b where b.space=? order by b.filled_at desc,b.id """`
  - 调用索引：BillCandidateRepository.list:24。

- **J0529** L35 byTask / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.byTask_0529（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,status,carrier,contract_number,statement_number,candidate_id from bill_review where space=? and task_id=? """`
  - 调用索引：BillCandidateRepository.byTask:33。

- **J0530** L46 bySource / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.bySource_0530（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,status,carrier,contract_number,statement_number,source_kind from bill_review where space=? and source_document_id=? order by filled_at limit 1 """`
  - 调用索引：BillStatementImportService.upload:38 → BillCandidateRepository.bySource:44。

- **J0531** L62 statementCandidate / update / I / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.statementCandidate_0531（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into bill_review(id,space,task_id,candidate_id,source_document_id,carrier,contract_number, statement_number,source_kind,status,filled_by) values(?,?,null,null,?,?,?,?,?, 'READY',?) """`
  - 调用索引：BillStatementImportService.upload:38 → BillCandidateRepository.statementCandidate:58。

- **J0532** L74 header / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.header_0532（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from bill_review where space=? and id=? for update"`
  - 调用索引：BillCandidateImportService.saveLines:40 → BillCandidateRepository.header:74；BillCandidateImportService.confirm:125 → BillCandidateRepository.header:74；BillCandidateImportService.saveLines:40 → BillCandidateRepository.header:78 → BillCandidateRepository.header:74；BillCandidateImportService.confirm:125 → BillCandidateRepository.header:78 → BillCandidateRepository.header:74；BillCandidateImportService.saveLines:40 → BillCandidateRepository.detail:85 → BillCandidateRepository.header:78 → BillCandidateRepository.header:74。

- **J0533** L80 header / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.header_0533（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from bill_review where space=? and id=?"`
  - 调用索引：BillCandidateImportService.saveLines:40 → BillCandidateRepository.header:78；BillCandidateImportService.confirm:125 → BillCandidateRepository.header:78；BillCandidateImportService.saveLines:40 → BillCandidateRepository.detail:85 → BillCandidateRepository.header:78；BillCandidateImportService.confirm:125 → BillCandidateRepository.lines:97 → BillCandidateRepository.header:78。

- **J0534** L89 detail / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.detail_0534（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line, billed_grams,amount_cents,source_page,anchors::text as anchors,note from bill_review_line where space=? and bill_id=? order by line_number """`
  - 调用索引：BillCandidateImportService.saveLines:40 → BillCandidateRepository.detail:85。

- **J0535** L99 lines / query / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.lines_0535（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line, billed_grams,amount_cents,source_page,anchors::text as anchors,note from bill_review_line where space=? and bill_id=? order by line_number """`
  - 调用索引：BillCandidateImportService.confirm:125 → BillCandidateRepository.lines:97。

- **J0536** L114 replaceLines / update / D / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.replaceLines_0536（清单追踪名，最终以 03 工作卡命名）；delete int。
  - SQL 参数：`"delete from bill_review_line where space=? and bill_id=?"`
  - 调用索引：BillCandidateImportService.saveLines:40 → BillCandidateRepository.replaceLines:110。

- **J0537** L122 insertLines / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.insertLines_0537（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into bill_review_line(space,bill_id,line_number,external_line_id,tracking_raw, tracking_normalized,fee_code,line_kind,reference_line,billed_grams,amount_cents,source_page,anchors,note) values(?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?) """`
  - 调用索引：BillStatementImportService.upload:38 → BillCandidateRepository.statementCandidate:58 → BillCandidateRepository.insertLines:120；BillCandidateImportService.saveLines:40 → BillCandidateRepository.replaceLines:110 → BillCandidateRepository.insertLines:120。

- **J0538** L132 confirmed / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.confirmed_0538（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update bill_review set status='CONFIRMED',confirmed_by=?,confirmed_at=now(),input_revision_id=? where space=? and id=? and status='READY' """`
  - 调用索引：BillCandidateImportService.confirm:125 → BillCandidateRepository.confirmed:131。

- **J0539** L139 sourceDocument / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.sourceDocument_0539（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from bill_review where space=? and id=?"`
  - 调用索引：BillCandidateRepository.sourceDocument:138。

- **J0540** L143 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillCandidateMapper.event_0540（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：BillStatementImportService.upload:38 → BillCandidateRepository.statementCandidate:58 → BillCandidateRepository.event:142；BillCandidateImportService.saveLines:40 → BillCandidateRepository.replaceLines:110 → BillCandidateRepository.event:142。

## audit-service / ParcelRelationRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java`

- **J0541** L31 contracts / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.contracts_0541（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select carrier,contract,count(*) as versions,min(start_date) as from_date,max(end_date) as through_date from tariff_version where space=? and status='PUBLISHED' group by carrier,contract order by carrier,contract """`
  - 调用索引：ParcelRelationImportService.contracts:74 → ParcelRelationRepository.contracts:30。

- **J0542** L38 published / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.published_0542（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select id,start_date,end_date,terms::text as terms from tariff_version where space=? and carrier=? and contract=? and status='PUBLISHED' order by start_date,id """`
  - 调用索引：ParcelRelationImportService.preview:113 → ParcelRelationImportService.versions:92 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.versions:92 → ParcelRelationRepository.published:37；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.versions:92 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.versions:92 → ParcelRelationRepository.published:37；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.versions:92 → ParcelRelationRepository.published:37。

- **J0543** L48 inputs / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputs_0543（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at, i.published_run_id,d.name,d.sha256,r.id as run_id,r.status as run_status,r.completed_count, r.chunk_offset,r.total_units,r.error as run_error,r.cancel_requested, (select count(*) from parcel_shipment_revision v where v.space=i.space and v.input_revision_id=i.id) as shipments, (select count(*) from input_charge c where c.space=i.space and c.input_revision_id=i.id) as charges, (select count(*) from charge_assessment a where a.space=i.space and a.run_id=i.published_run_id) as assessments from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id left join lateral ( select r.id,r.status,r.completed_count,r.chunk_offset,r.total_units,r.error,r.cancel_requested from audit_run r where r.space=i.space and r.input_revision_id=i.id order by r.created_at desc,r.id desc limit 1 ) r on true where i.space=? order by i.created_at desc """`
  - 调用索引：ParcelRelationImportService.inputs:87 → ParcelRelationRepository.inputs:47。

- **J0544** L66 input / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.input_0544（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at, i.version,i.published_run_id,d.name,d.sha256,d.created_by, r.id as run_id,r.status as run_status,r.rule_version,r.completed_count,r.created_at as run_created_at, r.chunk_offset as run_offset,r.total_units as run_total,r.error as run_error, r.cancel_requested as run_cancel_requested,r.fencing_token as run_generation, r.lease_owner as run_lease_owner,r.lease_expires_at as run_lease_expires_at, r.started_at as run_started_at,r.finished_at as run_finished_at, r.input_digest as run_input_digest,r.implementation_id as run_implementation, p.completed_count as published_count from parcel_input_revision i join dataset d on d.space=i.space and d.id=i.dataset_id left join audit_run p on p.space=i.space and p.id=i.published_run_id left join lateral ( select r.id,r.status,r.rule_version,r.completed_count,r.created_at,r.chunk_offset,r.total_units, r.error,r.cancel_requested,r.fencing_token,r.lease_owner,r.lease_expires_at,r.started_at, r.finished_at,r.input_digest,r.implementation_id from audit_run r where r.space=i.space and r.input_revision_id=i.id order by r.created_at desc,r.id desc limit 1 ) r on true where i.space=? and i.id=? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationRepository.input:65；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.input:65；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.input:65；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.input:65。

- **J0545** L95 usedContracts / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContracts_0545（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t" +" where t.space=? and t.id in ("+in+") order by t.start_date"`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.usedContracts:89。

- **J0546** L98 usedContracts / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContracts_0546（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t where t.space=? and t.id in ( select distinct v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null) order by t.start_date """`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.usedContracts:89。

- **J0547** L109 usedContractIds / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.usedContractIds_0547（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"select distinct tariff_version_id::text as id from parcel_shipment_revision" +" where space=? and input_revision_id=? and tariff_version_id is not null order by 1"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.usedContractIds:108；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.usedContractIds:108；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.usedContractIds:108；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.usedContractIds:108。

- **J0548** L114 totals / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.totals_0548（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select (select count(*) from parcel_shipment_revision where space=? and input_revision_id=?) as shipments, (select count(*) from input_charge where space=? and input_revision_id=?) as charges, (select count(*) from charge_assessment where space=? and run_id=?) as assessments, (select count(*) from charge_assessment where space=? and run_id=? and calculation_state='UNRATEABLE') as unrateable, (select count(*) from charge_assessment where space=? and run_id=? and quality='NEEDS_EVIDENCE') as needs_evidence, (select count(*) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_count, (select coalesce(sum(amount),0) from expected_charge where space=? and run_id=?) as expected_total, (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and eligibility='ELIGIBLE') as eligible_total, (select coalesce(sum(c.original_amount),0) from charge_assessment a join charge_revision c on c.space=a.space and c.id=a.charge_revision_id join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=? where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as billed_total, (select coalesce(sum(a.net_billed),0) from charge_assessment a join charge_revision c on c.space=a.space and c.id=a.charge_revision_id join parcel_shipment_revision v on v.space=c.space and v.shipment_id=c.shipment_id and v.input_revision_id=? where a.space=? and a.run_id=? and c.line_kind='ORIGINAL') as net_billed_total, (select coalesce(sum(difference),0) from charge_assessment where space=? and run_id=? and difference>0) as over_total, (select count(*) from charge_adjustment where space=? and state='CONFIRMED' and shipment_id in (select shipment_id from parcel_shipment_revision where space=? and input_revision_id=?)) as confirmed_adjustments """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.totals:113；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.totals:113；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.totals:113；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.totals:113；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.totals:113。

- **J0549** L145 storedTotals / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.storedTotals_0549（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select statistics::text from audit_run where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.storedTotals:144。

- **J0550** L151 shipmentPage / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentPage_0550（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select v.id as revision_id,v.shipment_id,s.tracking_normalized,v.original_tracking,v.ship_date,v.status, v.remote_authorized,v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id, t.start_date,t.end_date,t.terms::text as terms from ( select id from parcel_shipment_revision where space=? and input_revision_id=? order by tracking_normalized limit ? offset ? ) page join parcel_shipment_revision v on v.space=? and v.id=page.id join parcel_shipment s on s.space=v.space and s.id=v.shipment_id left join tariff_version t on t.space=v.space and t.id=v.tariff_version_id order by s.tracking_normalized """`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.shipmentPage:150。

- **J0551** L172 ratingPage / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.ratingPage_0551（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select v.id as revision_id,v.shipment_id,v.status,v.remote_authorized, v.scale_grams,v.length_cm,v.width_cm,v.height_cm,v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? order by v.shipment_id limit ? offset ? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingPage:171；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingPage:171；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingPage:171。

- **J0552** L182 ratingTariffs / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.ratingTariffs_0552（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select t.id,t.terms::text as terms from tariff_version t where t.space=? and t.id in ( select distinct v.tariff_version_id from parcel_shipment_revision v where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingTariffs:181；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingTariffs:181；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.ratingTariffs:181。

- **J0553** L192 expectedFor / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.expectedFor_0553（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`""" select id,shipment_revision_id,fee_code,amount,formula::text as formula from expected_charge where space=? and run_id=? and shipment_revision_id in (%s) order by shipment_revision_id,fee_code """.formatted(marks(revisions.size()))`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.expectedFor:190。

- **J0554** L209 obligationCharges / queryForList / Q/特殊? / 专项/需核验 / PG, DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.obligationCharges_0554（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"with "+obligationSql("in ("+marks(shipments.size())+")")`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.obligationCharges:204。

- **J0555** L219 obligationChargesPage / queryForList / Q / 专项/需核验 / PG, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.obligationChargesPage_0555（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"with page as materialized (select shipment_id from parcel_shipment_revision" +" where space=? and input_revision_id=? order by shipment_id limit ? offset ?), " +obligationSql("in (select shipment_id from page)")`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.obligationChargesPage:215；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.obligationChargesPage:215；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.obligationChargesPage:215。

- **J0556** L258 assessmentsFor / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.assessmentsFor_0556（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`assessmentByExpectedSql("e.shipment_revision_id in (" +marks(revisions.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.assessmentsFor:253。

- **J0557** L265 assessmentsFor / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.assessmentsFor_0557（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`assessmentSql("c.shipment_id in ("+marks(charges.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.assessmentsFor:253。

- **J0558** L311 findingsFor / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.findingsFor_0558（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select assessment_id,code,reason,evidence_status from charge_finding where space=? and assessment_id in (%s) order by code """.formatted(marks(assessments.size()))`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.findingsFor:308。

- **J0559** L319 assessmentsForCharges / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.assessmentsForCharges_0559（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion, a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee, c.shipment_id as charge_shipment,c.fee_code as charge_fee from charge_assessment a left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id where a.space=? and a.run_id=? and a.charge_revision_id in (%s) order by a.id """.formatted(marks(charges.size()))`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.assessmentsForCharges:316。

- **J0560** L331 unmatchedCharges / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.unmatchedCharges_0560（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select c.id as charge_revision_id,c.fee_code,c.line_kind,c.original_amount,c.currency, l.external_line_id,st.statement_number from charge_revision c join input_charge ic on ic.space=c.space and ic.charge_revision_id=c.id and ic.input_revision_id=? join charge_line l on l.space=c.space and l.id=c.charge_line_id join carrier_statement st on st.space=l.space and st.id=l.statement_id where c.space=? and c.shipment_id is null order by st.statement_number,l.external_line_id """`
  - 调用索引：ParcelRelationImportService.detail:986 → ParcelRelationRepository.unmatchedCharges:330。

- **J0561** L354 adjustmentsForShipments / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.adjustmentsForShipments_0561（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`adjustmentSql("a.shipment_id in ("+marks(shipments.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349。

- **J0562** L358 adjustmentsForShipments / queryForList / Q/特殊? / 专项/需核验 / DYN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.adjustmentsForShipments_0562（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`adjustmentSql("a.shipment_id is null and p.shipment_id in (" +marks(shipments.size())+")")`（动态/复用 SQL：见本类 obligationSql / assessmentSql / assessmentByExpectedSql / adjustmentSql / marks 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.adjustmentsForShipments:349。

- **J0563** L403 duplicateReviews / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateReviews_0563（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at from charge_duplicate_review where space=? and charge_line_id in (%s) """.formatted(marks(lines.size()))`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.duplicateReviews:400；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.duplicateReviews:400；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationImportService.rateChunk:747 → ParcelRelationRepository.duplicateReviews:400。

- **J0564** L410 adjustment / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.adjustment_0564（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.state,a.kind,a.currency,a.shipment_id,a.reference_statement,a.reference_line,a.reason, a.source_revision_id,a.target_revision_id,a.resolved_by,a.resolved_at, s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount, s.fee_code as source_fee,s.original_tracking,s.line_kind as source_kind, sl.external_line_id as source_line,sst.statement_number as source_statement,sst.carrier from charge_adjustment a join charge_revision s on s.space=a.space and s.id=a.source_revision_id join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id where a.space=? and a.id=? """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.adjustment:409；ParcelRelationImportService.rejectAdjustment:1184 → ParcelRelationRepository.adjustment:409。

- **J0565** L425 resolveOriginal / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.resolveOriginal_0565（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select rc.id,rc.charge_line_id,rc.revision,rc.shipment_id,rc.currency,rc.fee_code,rc.original_amount,rc.line_kind from carrier_statement rst join charge_line rl on rl.space=rst.space and rl.statement_id=rst.id join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL' where rst.space=? and rst.carrier=? and rst.statement_number=? and rl.external_line_id=? order by rc.revision desc limit 1 """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationImportService.resolveTarget:1250 → ParcelRelationRepository.resolveOriginal:424。

- **J0566** L437 revision / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.revision_0566（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency, original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed from charge_revision where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.revision:436；ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationImportService.resolveTarget:1250 → ParcelRelationRepository.revision:436。

- **J0567** L446 revisionRow / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.revisionRow_0567（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency, original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed from charge_revision where space=? and charge_line_id=? order by revision desc limit 1 """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.revisionRow:445。

- **J0568** L455 lockAdjustment / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockAdjustment_0568（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合；保留条件及真实行数。
  - SQL 参数：`"select id,state,target_revision_id,source_revision_id,shipment_id,currency,kind " +"from charge_adjustment where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.lockAdjustment:454；ParcelRelationImportService.rejectAdjustment:1184 → ParcelRelationRepository.lockAdjustment:454。

- **J0569** L460 lockChargeLine / queryForList / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockChargeLine_0569（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from charge_line where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.lockChargeLine:459；ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.lockChargeLine:459。

- **J0570** L464 confirmedNet / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.confirmedNet_0570（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(s.original_amount),0) from charge_adjustment a join charge_revision s on s.space=a.space and s.id=a.source_revision_id where a.space=? and a.state='CONFIRMED' and a.target_revision_id in (select id from charge_revision where space=? and charge_line_id=?) """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.confirmedNet:463。

- **J0571** L473 confirmAdjustment / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.confirmAdjustment_0571（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update charge_adjustment set target_revision_id=?,shipment_id=?,state='CONFIRMED', reason=case when ?='' then reason else reason||E'\\n处理：'||? end, resolved_by=?,resolved_at=now(),version=version+1 where space=? and id=? and state='PENDING' """`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.confirmAdjustment:472。

- **J0572** L482 rejectAdjustment / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.rejectAdjustment_0572（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update charge_adjustment set state='REJECTED', reason=reason||E'\\n处理：'||?,resolved_by=?,resolved_at=now(),version=version+1 where space=? and id=? and state='PENDING' """`
  - 调用索引：ParcelRelationImportService.rejectAdjustment:1184 → ParcelRelationRepository.rejectAdjustment:481。

- **J0573** L494 reviseRevision / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0573（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from charge_revision where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493；BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493。

- **J0574** L496 reviseRevision / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0574（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code, line_kind,currency,original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493；BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493。

- **J0575** L504 reviseRevision / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.reviseRevision_0575（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update charge_adjustment set source_revision_id=? where space=? and source_revision_id=? and state='PENDING'"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493；BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationImportService.reuseOrRevise:722 → ParcelRelationRepository.reviseRevision:493。

- **J0576** L512 inputsForShipment / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputsForShipment_0576（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select distinct input_revision_id from parcel_shipment_revision where space=? and shipment_id in (%s) """.formatted(marks(shipments.size()))`
  - 调用索引：ParcelRelationImportService.confirmAdjustment:1142 → ParcelRelationRepository.inputsForShipment:509；ParcelRelationImportService.rejectAdjustment:1184 → ParcelRelationRepository.inputsForShipment:509；ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.inputsForShipment:509。

- **J0577** L519 duplicateCandidates / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateCandidates_0577（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select * from ( select distinct on (c.charge_line_id) c.charge_line_id,c.id as charge_revision_id,c.original_amount,c.currency,c.revision, l.external_line_id,st.statement_number,c.created_at as charge_created_at from charge_revision c join charge_line l on l.space=c.space and l.id=c.charge_line_id join carrier_statement st on st.space=l.space and st.id=l.statement_id where c.space=? and c.shipment_id=? and c.line_kind='ORIGINAL' and upper(c.fee_code)=? order by c.charge_line_id,c.revision desc ) t order by charge_created_at,statement_number,external_line_id,charge_line_id """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.duplicateCandidates:518。

- **J0578** L534 duplicateReview / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.duplicateReview_0578（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at from charge_duplicate_review where space=? and charge_line_id=? """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.duplicateReview:533。

- **J0579** L542 insertDuplicateReview / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertDuplicateReview_0579（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into charge_duplicate_review(id,space,charge_line_id,canonical_line_id,state,reason,reviewed_by) values(?,?,?,?,?,?,?) on conflict(space,charge_line_id) do nothing """`
  - 调用索引：ParcelRelationImportService.reviewDuplicate:1205 → ParcelRelationRepository.insertDuplicateReview:541。

- **J0580** L551 existingDataset / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.existingDataset_0580（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where space=? and kind=? and sha256=?"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationRepository.existingDataset:550；BillCandidateImportService.confirm:125 → ParcelRelationRepository.dataset:554 → ParcelRelationRepository.existingDataset:550；ParcelRelationImportService.confirm:149 → ParcelRelationRepository.dataset:554 → ParcelRelationRepository.existingDataset:550。

- **J0581** L558 dataset / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.dataset_0581（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?) on conflict(space,kind,sha256) do nothing"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.dataset:554；ParcelRelationImportService.confirm:149 → ParcelRelationRepository.dataset:554。

- **J0582** L560 dataset / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.dataset_0582（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from dataset where space=? and kind=? and sha256=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.dataset:554；ParcelRelationImportService.confirm:149 → ParcelRelationRepository.dataset:554。

- **J0583** L563 inputForDataset / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputForDataset_0583（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_input_revision where space=? and dataset_id=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.inputForDataset:562；ParcelRelationImportService.confirm:149 → ParcelRelationRepository.inputForDataset:562。

- **J0584** L568 insertInput / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertInput_0584（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by) values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE',?) """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.insertInput:566；ParcelRelationImportService.confirm:149 → ParcelRelationRepository.insertInput:566。

- **J0585** L576 latestInput / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestInput_0585（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from parcel_input_revision where space=? and carrier=? and contract_number=? and status='PUBLISHED' order by published_at desc,id desc limit 1 """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.latestInput:575。

- **J0586** L584 copyShipmentRevisions / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.copyShipmentRevisions_0586（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized, original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit, remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id) select gen_random_uuid(),space,?,shipment_id,tracking_normalized,original_tracking,ship_date,scale_grams, length_cm,width_cm,height_cm,mass_unit,dimension_unit,remote_authorized,status,source_document_id, source_anchor,origin,tariff_version_id from parcel_shipment_revision where space=? and input_revision_id=? """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.copyShipmentRevisions:583。

- **J0587** L597 activeRun / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.activeRun_0587（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? and status in ('QUEUED','RUNNING') order by created_at desc limit 1 """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617 → ParcelRelationRepository.activeRun:596；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617 → ParcelRelationRepository.activeRun:596；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617 → ParcelRelationRepository.activeRun:596；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617 → ParcelRelationRepository.activeRun:596；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617 → ParcelRelationRepository.activeRun:596。

- **J0588** L604 latestRun / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestRun_0588（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_run where space=? and input_revision_id=? order by created_at desc,id desc limit 1 """`
  - 调用索引：ParcelRelationRepository.latestRun:603。

- **J0589** L610 shipmentCount / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentCount_0589（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from parcel_shipment_revision where space=? and input_revision_id=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.shipmentCount:609；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.shipmentCount:609；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.shipmentCount:609；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.shipmentCount:609；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.shipmentCount:609。

- **J0590** L621 startRun / queryForList / I / 专项/需核验 / RET, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.startRun_0590（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法。
  - SQL 参数：`""" insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id, input_digest,implementation_id,total_units,request_actor,request_organization_role,request_kind) values(?,?,'QUEUED',?,?,?,?,?,?,?,?,?,?,?) on conflict(space,input_revision_id) where input_revision_id is not null and status in ('QUEUED','RUNNING') do nothing returning id """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.startRun:617。

- **J0591** L639 lockInput / queryForObject / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockInput_0591（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from parcel_input_revision where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationRepository.lockInput:638；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.lockInput:638；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.lockInput:638；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.lockInput:638；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:205 → ParcelRelationImportService.prepareRun:211 → ParcelRelationRepository.lockInput:638。

- **J0592** L657 freezeRunInput / update / U / 专项/需核验 / CAS候选, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.freezeRunInput_0592（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set input_manifest=?::jsonb where space=? and id=? and status='QUEUED' and input_manifest is null"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643。

- **J0593** L662 manifest / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.manifest_0593（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconciliation_manifest(?,?)::text"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.manifest:661；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.manifest:661；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.manifest:661；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.manifest:661；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668 → ParcelRelationRepository.manifest:661。

- **J0594** L665 lockManifest / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.lockManifest_0594（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_lock_reconciliation_resources(?,?::jsonb)"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.lockManifest:664；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.lockManifest:664；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.lockManifest:664；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ParcelRelationRepository.freezeRunInput:643 → ParcelRelationRepository.lockManifest:664；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668 → ParcelRelationRepository.lockManifest:664。

- **J0595** L679 verifyRunInput / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.verifyRunInput_0595（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from (select charge_revision_id from charge_assessment where space=? and run_id=? and charge_revision_id is not null group by 1 having count(*)>1) duplicates """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.verifyRunInput:668。

- **J0596** L688 run / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.run_0596（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select r.id,r.input_revision_id,r.status,r.chunk_offset,r.total_units,r.fencing_token,r.lease_owner, r.lease_expires_at,r.cancel_requested,r.error,r.input_digest,r.implementation_id,r.input_manifest::text, r.request_actor,r.request_organization_role,r.request_kind,r.created_at, r.started_at,r.finished_at,i.dataset_id,i.carrier,i.contract_number,d.sha256 as dataset_sha from audit_run r join parcel_input_revision i on i.space=r.space and i.id=r.input_revision_id join dataset d on d.space=i.space and d.id=i.dataset_id where r.space=? and r.id=? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationRepository.run:687；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.run:687；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.run:687；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.run:687；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.run:687。

- **J0597** L701 lockRun / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.lockRun_0597（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select id,status,cancel_requested,fencing_token,chunk_offset,total_units,input_digest, lease_owner,lease_expires_at,lease_expires_at>clock_timestamp() as lease_valid, input_manifest->>'digest' as manifest_digest from audit_run where space=? and id=? for update """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.lockRun:700；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.lockRun:700；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.lockRun:700；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.lockRun:700；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.lockRun:700。

- **J0598** L725 claim / query / U / 专项/需核验 / RET, CAS候选, PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.claim_0598（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='RUNNING',fencing_token=fencing_token+1,lease_owner=?, lease_expires_at=clock_timestamp()+(?*interval '1 second'),started_at=coalesce(started_at,now()),error=null, request_actor=?,request_organization_role=?,request_kind=coalesce(?,request_kind),finished_at=null where space=? and id=? and input_revision_id is not null and (status in ('QUEUED','INTERRUPTED','FAILED') or (status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()))) returning fencing_token,chunk_offset,total_units,input_manifest->>'digest' as manifest_digest,request_kind """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715。

- **J0599** L744 claim / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ParcelRelationMapper.claim_0599（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_align_reconciliation_dispatch_claim(?,?)"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.claim:715。

- **J0600** L752 commitChunk / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.commitChunk_0600（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set chunk_offset=?,completed_count=?,lease_expires_at=clock_timestamp()+(?*interval '1 second') where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and chunk_offset<=? and ?>=0 and ?<=total_units """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.commitChunk:751；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.commitChunk:751；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.commitChunk:751；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.commitChunk:751；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.commitChunk:751。

- **J0601** L760 cancelConfirmed / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelConfirmed_0601（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(), lease_owner=null,lease_expires_at=null,error=? where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and cancel_requested """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.cancelConfirmed:759；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.cancelConfirmed:759；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.cancelConfirmed:759；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.cancelConfirmed:759；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.cancelConfirmed:759。

- **J0602** L768 failRun / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.failRun_0602（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',error=?,finished_at=now(),lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRun:767；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRun:767；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRun:767；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRun:767；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRun:767。

- **J0603** L786 rejectQueuedAuthorization / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.rejectQueuedAuthorization_0603（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',finished_at=now(), error='AUTHORIZATION_REVOKED：复算请求者权限已撤销，请授权用户重新提交' where space=? and id=? and input_revision_id=? and status='QUEUED' and request_actor=? and lease_owner is null """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.rejectQueuedAuthorization:784；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.rejectQueuedAuthorization:784；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.rejectQueuedAuthorization:784；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.rejectQueuedAuthorization:784；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.rejectQueuedAuthorization:784。

- **J0604** L799 completeRun / update / U / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.completeRun_0604（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='COMPLETED',completed_count=?,statistics=?::jsonb,finished_at=now(), lease_owner=null,lease_expires_at=null,chunk_offset=total_units,error=null where space=? and id=? and status='RUNNING' and fencing_token=? and lease_owner=? and lease_expires_at>clock_timestamp() and not cancel_requested and input_revision_id=? and chunk_offset=total_units and total_units=? and total_units=(select count(*) from parcel_shipment_revision v where v.space=audit_run.space and v.input_revision_id=audit_run.input_revision_id) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798。

- **J0605** L808 completeRun / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.completeRun_0605（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update parcel_input_revision set status='PUBLISHED',published_at=coalesce(published_at,now()),published_run_id=? where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.completeRun:798。

- **J0606** L815 cancelRun / queryForMap / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0606（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select status,cancel_requested from audit_run where space=? and id=? for update"`
  - 调用索引：ParcelRelationImportService.cancel:398 → ParcelRelationRepository.cancelRun:814。

- **J0607** L821 cancelRun / update / U / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0607（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update audit_run set cancel_requested=true where space=? and id=?"`
  - 调用索引：ParcelRelationImportService.cancel:398 → ParcelRelationRepository.cancelRun:814。

- **J0608** L824 cancelRun / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.cancelRun_0608（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancel_requested=true,cancelled_at=now(),finished_at=now(), error='用户取消，未发布任何结果' where space=? and id=? """`
  - 调用索引：ParcelRelationImportService.cancel:398 → ParcelRelationRepository.cancelRun:814。

- **J0609** L833 resultDigest / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.resultDigest_0609（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select md5( coalesce((select string_agg('E|'||shipment_revision_id||'|'||fee_code||'|'||amount,',' order by shipment_revision_id,fee_code) from expected_charge where space=? and run_id=?),'')||'#'|| coalesce((select string_agg('A|'||coalesce(charge_revision_id::text,'-')||'|'||calculation_state||'|'||quality||'|' ||conclusion||'|'||eligibility||'|'||coalesce(net_billed::text,'-')||'|'||coalesce(difference::text,'-'), ',' order by coalesce(charge_revision_id::text,'-'),calculation_state,conclusion,quality) from charge_assessment where space=? and run_id=?),'')) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.resultDigest:832；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.resultDigest:832；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.resultDigest:832；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.resultDigest:832；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.resultDigest:832。

- **J0610** L847 recoverRuns / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0610（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select id,space from audit_open_runs()"`
  - 调用索引：ParcelRelationRepository.recoverRuns:846。

- **J0611** L853 recoverRuns / queryForList / U / 专项/需核验 / LOCK, CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0611（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" select id from audit_run where space=? and id=? and input_revision_id is not null and status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()) for update skip locked """`
  - 调用索引：ParcelRelationRepository.recoverRuns:846。

- **J0612** L859 recoverRuns / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0612（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='CANCELLED',cancelled_at=now(),finished_at=now(), lease_owner=null,lease_expires_at=null,error='运行中收到取消请求，已停止且未发布半批结果' where space=? and id=? and input_revision_id is not null and status='RUNNING' and cancel_requested """`
  - 调用索引：ParcelRelationRepository.recoverRuns:846。

- **J0613** L868 recoverRuns / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.recoverRuns_0613（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='INTERRUPTED',error='进程中断，检查点已保留，可从上次提交继续复算', lease_owner=null,lease_expires_at=null where space=? and id=? and input_revision_id is not null and status='RUNNING' and (lease_expires_at is null or lease_expires_at<clock_timestamp()) """`
  - 调用索引：ParcelRelationRepository.recoverRuns:846。

- **J0614** L881 eventOutside / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.eventOutside_0614（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → ParcelRelationRepository.eventOutside:880；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → ParcelRelationRepository.eventOutside:880；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → ParcelRelationRepository.eventOutside:880；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → ParcelRelationRepository.eventOutside:880；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → ParcelRelationRepository.eventOutside:880。

- **J0615** L885 findShipment / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.findShipment_0615（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.findShipment:884。

- **J0616** L890 shipment / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0616（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：ParcelRelationRepository.shipment:889。

- **J0617** L894 shipment / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0617（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?) on conflict(space,carrier,tracking_normalized) do nothing"`
  - 调用索引：ParcelRelationRepository.shipment:889。

- **J0618** L896 shipment / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipment_0618（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from parcel_shipment where space=? and carrier=? and tracking_normalized=?"`
  - 调用索引：ParcelRelationRepository.shipment:889。

- **J0619** L900 statement / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0619（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from carrier_statement where space=? and carrier=? and statement_number=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.statement:899。

- **J0620** L904 statement / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0620（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?) on conflict(space,carrier,statement_number) do nothing"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.statement:899。

- **J0621** L906 statement / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statement_0621（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from carrier_statement where space=? and carrier=? and statement_number=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.statement:899。

- **J0622** L910 chargeLine / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLine_0622（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from charge_line where space=? and statement_id=? and external_line_id=? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.chargeLine:909；BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.chargeLine:909。

- **J0623** L915 chargeLine / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLine_0623（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.chargeLine:909；BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.chargeLine:909。

- **J0624** L920 latestCharge / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestCharge_0624（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,fee_code,line_kind,original_amount,currency,shipment_id from charge_revision where space=? and charge_line_id=? order by revision desc limit 1 """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.latestCharge:919。

- **J0625** L929 chargeRevision / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeRevision_0625（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind, currency,original_amount,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true) """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.chargeRevision:926。

- **J0626** L937 inputCharge / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.inputCharge_0626（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.inputCharge:936。

- **J0627** L942 pendingAdjustment / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.pendingAdjustment_0627（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id, currency,state,reason,reference_statement,reference_line,created_by) values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?,?) on conflict(space,source_revision_id) do nothing """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.pendingAdjustment:940。

- **J0628** L950 expected / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.expected_0628（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula) values(?,?,?,?,?,?,'CNY',?,?::jsonb) """`
  - 调用索引：ParcelRelationRepository.expected:949。

- **J0629** L958 assessment / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.assessment_0629（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality, conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.assessment:955。

- **J0630** L966 finding / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.finding_0630（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.importBillRow:692 → ParcelRelationRepository.finding:965。

- **J0631** L970 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.event_0631（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationRepository.event:969；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.event:969；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.event:969；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.event:969；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.event:969。

- **J0632** L982 shipmentIds / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.shipmentIds_0632（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select id,tracking_normalized from parcel_shipment where space=? and carrier=?" +" and tracking_normalized in ("+marks(values.size())+")"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertWarehouse:552 → ParcelRelationImportService.flushWarehouse:568 → ParcelRelationRepository.shipmentIds:977；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.shipmentIds:977。

- **J0633** L991 insertShipments / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertShipments_0633（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?) on conflict(space,carrier,tracking_normalized) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertWarehouse:552 → ParcelRelationImportService.flushWarehouse:568 → ParcelRelationRepository.insertShipments:987。

- **J0634** L998 batchShipmentRevisions / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchShipmentRevisions_0634（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,tracking_normalized, original_tracking,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit, remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id) values(?,?,?,?,?,?,?,?,?,?,?,'g','cm',?,?,?,?,'FILE',?) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertWarehouse:552 → ParcelRelationImportService.flushWarehouse:568 → ParcelRelationRepository.batchShipmentRevisions:996。

- **J0635** L1010 statementIds / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.statementIds_0635（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select id,statement_number from carrier_statement where space=? and carrier=?" +" and statement_number in ("+marks(values.size())+")"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.statementIds:1005。

- **J0636** L1019 insertStatements / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertStatements_0636（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?) on conflict(space,carrier,statement_number) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.insertStatements:1015。

- **J0637** L1035 chargeLineIds / prepareStatement / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.chargeLineIds_0637（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select c.id,c.statement_id,c.external_line_id from charge_line c join unnest(?::uuid[],?::text[]) as p(statement_id,external_line_id) on c.statement_id=p.statement_id and c.external_line_id=p.external_line_id where c.space=? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.chargeLineIds:1025。

- **J0638** L1056 insertChargeLines / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.insertChargeLines_0638（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED') on conflict do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.insertChargeLines:1054。

- **J0639** L1066 latestCharges / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.latestCharges_0639（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select distinct on (charge_line_id) id,charge_line_id,revision,fee_code,line_kind,original_amount,shipment_id,currency from charge_revision where space=? and charge_line_id in (%s) order by charge_line_id,revision desc """.formatted(marks(values.size()))`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.latestCharges:1061。

- **J0640** L1077 batchChargeRevisions / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchChargeRevisions_0640（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind, currency,original_amount,source_document_id,source_anchor,origin,confirmed) values(?,?,?,?,?,?,?,?,?,?,?,?,'FILE',true) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.batchChargeRevisions:1075。

- **J0641** L1085 batchInputCharges / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchInputCharges_0641（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`"insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?) on conflict do nothing"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.batchInputCharges:1083。

- **J0642** L1095 batchPendingAdjustments / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchPendingAdjustments_0642（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into charge_adjustment(id,space,source_revision_id,target_revision_id,kind,target_kind,shipment_id, currency,state,reason,reference_statement,reference_line,created_by) values(?,?,?,null,?,'ORIGINAL',?,?,'PENDING',?,?,?,?) on conflict(space,source_revision_id) do nothing """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.batchPendingAdjustments:1087。

- **J0643** L1104 batchExpected / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchExpected_0643（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`""" insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula) values(?,?,?,?,?,?,'CNY',?,?::jsonb) """`
  - 调用索引：ParcelRelationImportService.flush:775 → ParcelRelationRepository.batchExpected:1102。

- **J0644** L1111 batchAssessments / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchAssessments_0644（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`""" insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality, conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,?,?,?,?,?,?,?) """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.batchAssessments:1109；ParcelRelationImportService.flush:775 → ParcelRelationRepository.batchAssessments:1109。

- **J0645** L1119 batchFindings / batchUpdate / I / 专项/需核验 / BATCH, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ParcelRelationMapper.batchFindings_0645（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言。
  - SQL 参数：`"insert into charge_finding(id,space,assessment_id,code,reason,evidence_status) values(?,?,?,?,?,?)"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.insertBills:597 → ParcelRelationImportService.flushBills:613 → ParcelRelationRepository.batchFindings:1117；ParcelRelationImportService.flush:775 → ParcelRelationRepository.batchFindings:1117。

## audit-service / ReconciliationDispatchRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ReconciliationDispatchRepository.java`

- **J0646** L26 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0646（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from audit_run where space=? and input_revision_id=? and id<>? and status in ('QUEUED','RUNNING')"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0647** L30 request / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0647（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select * from reconciliation_dispatch where space=? and run_id=? and state in ('READY','CLAIMED') order by generation desc limit 1 for update"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0648** L39 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0648（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select exists(select 1 from reconciliation_outbox where space=? and dispatch_id=? and status='DEAD')"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0649** L42 request / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0649（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update reconciliation_dispatch set state='DEAD',last_error_code='SUPERSEDED',updated_at=now() where space=? and id=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0650** L44 request / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationDispatchMapper.request_0650（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_lock_dispatch_capacity(?)"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0651** L45 request / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0651（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from reconciliation_dispatch where space=? and state in ('READY','CLAIMED')"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0652** L48 request / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0652（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into reconciliation_dispatch(space,id,run_id,generation,actor,organization_role,trigger_kind) select ?,?,?,coalesce(max(generation),0)+1,?,?,? from reconciliation_dispatch where space=? and run_id=? """`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0653** L52 request / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.request_0653（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null,error=null,finished_at=null where space=? and id=?"`
  - 调用索引：BillCandidateImportService.confirm:125 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；BillCandidateImportService.confirm:125 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.reusePrepared:194 → ParcelRelationImportService.prepareRun:211 → ParcelRelationImportService.freezeAndDispatch:224 → ReconciliationDispatchRepository.request:18。

- **J0654** L58 claim / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationDispatchMapper.claim_0654（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_dispatch(?)"`
  - 调用索引：ReconciliationDispatchRepository.claim:57。

- **J0655** L63 claimed / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.claimed_0655（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select d.*,r.input_revision_id from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=? and d.claim_until>clock_timestamp() """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.claimed:61；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.claimed:61。

- **J0656** L77 finish / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0656（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select r.id,r.input_revision_id from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=? """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0657** L83 finish / queryForList / Q / 专项/需核验 / LOCK, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0657（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from parcel_input_revision where space=? and id=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0658** L84 finish / queryForList / Q / 专项/需核验 / LOCK, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0658（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from audit_run where space=? and id=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0659** L85 finish / queryForList / Q / 专项/需核验 / LOCK, CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0659（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；保留条件及真实行数。
  - SQL 参数：`"select * from reconciliation_dispatch where space=? and id=? and state='CLAIMED' and claim_owner=? for update"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0660** L89 finish / queryForMap / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0660（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status,input_revision_id,lease_expires_at>clock_timestamp() as live from audit_run where space=? and id=?"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0661** L94 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0661（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_dispatch set state=?,claim_owner=null,claim_until=null, available_at=clock_timestamp()+interval '5 seconds',updated_at=now(),last_error_code=? where space=? and id=? and state='CLAIMED' and claim_owner=? """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0662** L99 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0662（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null where space=? and id=? and status not in ('COMPLETED','CANCELLED') and (status<>'RUNNING' or lease_expires_at<=clock_timestamp())"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0663** L100 finish / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0663（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_run set status='FAILED',error=coalesce(error,?), finished_at=now(),lease_owner=null,lease_expires_at=null where space=? and id=? and status not in ('COMPLETED','CANCELLED') and (status<>'RUNNING' or lease_expires_at<=clock_timestamp()) """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0664** L106 finish / update / I / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0664（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" insert into audit_alert(space,business_type,business_id,code,severity,message,detail) values(?,'RECONCILIATION',?,'RUN_DISPATCH_FAILED','WARNING','复算调度未完成，请检查任务详情后重试',?::jsonb) on conflict(space,business_type,business_id,code) where state<>'RESOLVED' do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail """`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

- **J0665** L112 finish / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationDispatchMapper.finish_0665（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(space,actor,action,resource_id,detail) values(?,'system','RECONCILIATION_DISPATCH_FINISHED',?,?::jsonb)"`
  - 调用索引：ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:75；ReconciliationDispatchWorker.execute:62 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75；ReconciliationRabbitTransport.receive:109 → ReconciliationDispatchWorker.executeClaim:68 → ReconciliationDispatchRepository.finish:72 → ReconciliationDispatchRepository.finish:75。

## audit-service / ReconciliationOutboxRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ReconciliationOutboxRepository.java`

- **J0666** L15 claim / queryForList / Q / 专项/需核验 / PG, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.claim_0666（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_outbox(?)"`
  - 调用索引：ReconciliationOutboxRepository.claim:14。

- **J0667** L19 claim / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.claim_0667（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from reconciliation_outbox where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp()"`
  - 调用索引：ReconciliationOutboxRepository.claim:14。

- **J0668** L26 published / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.published_0668（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_outbox set status=case when ? then 'SENT' else 'PENDING' end, sent_at=case when ? then clock_timestamp() else sent_at end, publish_count=publish_count+case when ? then 1 else 0 end, next_attempt_at=clock_timestamp()+make_interval(secs=>least(60,power(2,least(attempts-1,6)))::int), attempts=case when ? then 0 else attempts end,lease_owner=null,lease_until=null,last_error_code=? where space=? and event_id=? and status='SENDING' and lease_owner=? and lease_until>clock_timestamp() """`
  - 调用索引：ReconciliationOutboxRepository.published:25。

- **J0669** L36 space / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.space_0669（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_message_dispatch(?,?,?,?)"`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.space:35。

- **J0670** L40 claimDispatch / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.claimDispatch_0670（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select * from audit_claim_reconciliation_dispatch_for(?,?)"`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.claimDispatch:39。

- **J0671** L45 deferIfReady / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ReconciliationOutboxMapper.deferIfReady_0671（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update reconciliation_outbox o set status='PENDING',lease_owner=null,lease_until=null, next_attempt_at=greatest(clock_timestamp()+interval '5 seconds',d.available_at),last_error_code='EXECUTION_DEFERRED' from reconciliation_dispatch d where d.space=o.space and d.id=o.dispatch_id and o.space=? and o.event_id=? and d.state='READY' and o.status<>'DEAD' and not exists(select 1 from reconciliation_dispatch n where n.space=d.space and n.run_id=d.run_id and n.generation>d.generation) """`
  - 调用索引：ReconciliationRabbitTransport.receive:109 → ReconciliationOutboxRepository.deferIfReady:44。

- **J0672** L53 reconcile / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.reconcile_0672（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconcile_reconciliation_outbox(?)"`
  - 调用索引：ReconciliationOutboxRepository.reconcile:53。

- **J0673** L56 refreshMetrics / queryForObject / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 ReconciliationOutboxMapper.refreshMetrics_0673（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_reconciliation_metrics()::text"`
  - 调用索引：ReconciliationOutboxRepository.refreshMetrics:55。

## audit-service / AlertRepository

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/security/AlertRepository.java`

- **J0674** L25 raise / update / I / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0674（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" insert into audit_alert(id,space,business_type,business_id,code,severity,message,detail) values(?,?,?,?,?,?,?,?::jsonb) on conflict (space,business_type,business_id,code) where state<>'RESOLVED' do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),severity=excluded.severity, message=excluded.message,detail=excluded.detail """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20。

- **J0675** L32 raise / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0675（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_alert where space=? and business_type=? and business_id=? and code=? and state<>'RESOLVED' """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20。

- **J0676** L35 raise / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.raise_0676（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.raise:20。

- **J0677** L43 resolveByBusiness / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolveByBusiness_0677（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from audit_alert where space=? and business_id=? and state<>'RESOLVED' and code like ? """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42。

- **J0678** L48 resolveByBusiness / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolveByBusiness_0678（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now() where space=? and id=? and state<>'RESOLVED' """`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42。

- **J0679** L57 acknowledge / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.acknowledge_0679（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='ACKNOWLEDGED',acknowledged_by=?,acknowledged_at=now() where space=? and id=? and state='OPEN' """`
  - 调用索引：AlertRepository.acknowledge:56。

- **J0680** L65 resolve / update / U / 专项/需核验 / CAS候选, PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.resolve_0680（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now(), detail=detail||?::jsonb where space=? and id=? and state<>'RESOLVED' """`
  - 调用索引：AlertRepository.resolve:64。

- **J0681** L79 list / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.list_0681（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,business_type,business_id,code,severity,message,state,occurrences,detail, first_seen_at,last_seen_at,acknowledged_by,acknowledged_at,resolved_by,resolved_at from audit_alert where space=?"""+filter+""" order by case state when 'OPEN' then 0 when 'ACKNOWLEDGED' then 1 else 2 end,last_seen_at desc limit ? """`
  - 调用索引：AlertRepository.list:74。

- **J0682** L87 summary / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.summary_0682（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) filter(where state='OPEN') as open, count(*) filter(where state='ACKNOWLEDGED') as acknowledged, count(*) filter(where state='RESOLVED') as resolved from audit_alert where space=? """`
  - 调用索引：AlertRepository.summary:86。

- **J0683** L99 trace / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.trace_0683（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select created_at,actor,action,resource_id,detail from audit_event where space=? and (resource_id=? or detail::text like ?) order by created_at desc limit ? """`
  - 调用索引：AlertRepository.trace:95。

- **J0684** L104 trace / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.trace_0684（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,business_type,business_id,code,severity,message,state,occurrences,last_seen_at from audit_alert where space=? and business_id=? order by last_seen_at desc limit ? """`
  - 调用索引：AlertRepository.trace:95。

- **J0685** L111 businessOf / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.businessOf_0685（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select business_id from audit_alert where space=? and id=?"`
  - 调用索引：AlertRepository.acknowledge:56 → AlertRepository.businessOf:110；AlertRepository.resolve:64 → AlertRepository.businessOf:110。

- **J0686** L115 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 AlertMapper.event_0686（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:238 → AlertRepository.resolveByBusiness:42 → AlertRepository.event:114。

## audit-service / TenantDataSource

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/security/TenantDataSource.java`

- **J0687** L41 initialize / prepareStatement / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；基础设施专项/白名单（02）。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TenantDataSource.getConnection:22 → TenantDataSource.scoped:34 → TenantDataSource.initialize:37；TenantDataSource.getConnection:23 → TenantDataSource.scoped:34 → TenantDataSource.initialize:37；TenantDataSource.getConnection:22 → TenantDataSource.scoped:34 → TenantDataSource.invoke:46 → TenantDataSource.initialize:37；TenantDataSource.getConnection:23 → TenantDataSource.scoped:34 → TenantDataSource.invoke:46 → TenantDataSource.initialize:37。

## audit-service / TenantScope

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/security/TenantScope.java`

- **J0688** L23 execute / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantScopeMapper.execute_0688（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：ClaimGuardRepository.assessmentSnapshot:196 → TenantScope.read:15 → TenantScope.execute:17；ClaimGuardRepository.resultSnapshot:245 → TenantScope.read:15 → TenantScope.execute:17；ClaimGuardRepository.eligibilityPage:275 → TenantScope.read:15 → TenantScope.execute:17；ClaimGuardRepository.acquire:73 → TenantScope.write:16 → TenantScope.execute:17；ClaimGuardRepository.bind:123 → TenantScope.write:16 → TenantScope.execute:17。

## audit-service / TenantTransactions

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/security/TenantTransactions.java`

- **J0689** L32 recovery / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantTransactionsMapper.recovery_0689（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：InternalAuditDocumentController.receive:33 → DocumentEventInbox.receive:39 → TenantTransactions.recovery:28；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → TenantTransactions.recovery:28；BillCandidateImportService.confirm:125 → ParcelRelationImportService.executePrepared:228 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → TenantTransactions.recovery:28；ParcelRelationImportService.confirm:149 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → TenantTransactions.recovery:28；ParcelRelationImportService.resume:377 → ParcelRelationImportService.executeRun:235 → ParcelRelationImportService.executeRun:238 → ParcelRelationRepository.failRevokedRun:776 → TenantTransactions.recovery:28。

- **J0690** L49 execute / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantTransactionsMapper.execute_0690（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TariffApplicationService.list:17 → ContractRepository.list:40 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.attachments:26 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.attach:39 → TariffAttachmentStore.attachmentForContent:32 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.recordMapping:79 → TariffAttachmentStore.version:54 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.clear:102 → TariffAttachmentStore.version:54 → TenantTransactions.read:18 → TenantTransactions.execute:40。

- **J0691** L51 execute / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 TenantTransactionsMapper.execute_0691（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('statement_timeout',?,true),set_config('idle_in_transaction_session_timeout',?,true)"`
  - 调用索引：TariffApplicationService.list:17 → ContractRepository.list:40 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.attachments:26 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.attach:39 → TariffAttachmentStore.attachmentForContent:32 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.recordMapping:79 → TariffAttachmentStore.version:54 → TenantTransactions.read:18 → TenantTransactions.execute:40；TariffAttachmentStore.clear:102 → TariffAttachmentStore.version:54 → TenantTransactions.read:18 → TenantTransactions.execute:40。

## audit-service / InternalAuditQueryController

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/web/InternalAuditQueryController.java`

- **J0692** L145 resultsPage / query / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalAuditQueryMapper.resultsPage_0692（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" with page as materialized (select tracking_id from shipment_result where run_id=?"""+match+""" order by tracking_id limit ? offset ?) select s.queue_body::text from page p cross join lateral (select queue_body from shipment_result where run_id=? and tracking_id=p.tracking_id limit 1) s order by p.tracking_id"""`
  - 调用索引：检查源码直接入口。

- **J0693** L153 resultsPage / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalAuditQueryMapper.resultsPage_0693（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select completed_count from audit_run where id=?"`
  - 调用索引：检查源码直接入口。

- **J0694** L154 resultsPage / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalAuditQueryMapper.resultsPage_0694（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from shipment_result where run_id=? and position(? in tracking_id)>0"`
  - 调用索引：检查源码直接入口。

- **J0695** L216 requirePublished / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalAuditQueryMapper.requirePublished_0695（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from audit_run where id=?"`
  - 调用索引：InternalAuditQueryController.requirePublished:215。

## audit-service / InternalAuditRunController

源码：`services/audit-service/src/main/java/com/example/freightaudit/audit/web/InternalAuditRunController.java`

- **J0696** L214 restartDatasetRun / queryForMap / U / 专项/需核验 / RET, CAS候选, PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalAuditRunMapper.restartDatasetRun_0696（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update audit_run set status='STARTING' where id=? and status='FAILED' returning dataset_id"`
  - 调用索引：检查源码直接入口。

## dispute-service / DatabaseRoleCheck

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/DatabaseRoleCheck.java`

- **J0697** L21 run / queryForMap / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`""" select current_user as name,r.rolsuper,r.rolbypassrls, (select count(*) from pg_tables where schemaname='public' and tableowner=current_user) as owned from pg_roles r where r.rolname=current_user """`
  - 调用索引：DatabaseRoleCheck.run:20。

## dispute-service / BindingRetryWorker

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/BindingRetryWorker.java`

- **J0698** L43 retry / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BindingRetryMapper.retry_0698（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select space from binding_work order by created_at limit 50"`
  - 调用索引：检查源码直接入口。

- **J0699** L79 retrySpace / update / D / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BindingRetryMapper.retrySpace_0699（清单追踪名，最终以 03 工作卡命名）；delete int；保留条件及真实行数。
  - SQL 参数：`""" delete from binding_work w where w.space=? and not exists( select 1 from claim_binding b where b.space=w.space and b.state in ('PENDING_BIND','RELEASE_PENDING')) """`
  - 调用索引：BindingRetryWorker.retrySpace:54。

## dispute-service / CaseRepository

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/CaseRepository.java`

- **J0700** L49 cases / queryForList / Q/特殊? / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cases_0700（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`CASE_SQL+" where c.space=? order by c.updated_at desc"`（动态/复用 SQL：见本类 CASE_SQL / caseSql 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：CaseRepository.cases:48。

- **J0701** L59 search / queryForObject / Q / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.search_0701（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`"select count(*) from dispute_case c where c.space=?"+where`
  - 调用索引：CaseRepository.search:54。

- **J0702** L62 search / queryForList / Q/特殊? / 专项/需核验 / DYN, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.search_0702（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`CASE_SQL+" where c.space=?"+where+" order by c.updated_at desc,c.id desc limit ? offset ?"`（动态/复用 SQL：见本类 CASE_SQL / caseSql 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：CaseRepository.search:54。

- **J0703** L75 detail / queryForList / Q/特殊? / 专项/需核验 / DYN, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.detail_0703（清单追踪名，最终以 03 工作卡命名）；核对函数/复合 SQL 后具名 statement；XML 动态组合。
  - SQL 参数：`CASE_SQL+" where c.space=? and c.id=?"`（动态/复用 SQL：见本类 CASE_SQL / caseSql 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：CaseRepository.detail:73。

- **J0704** L77 detail / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.detail_0704（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select a.id,a.amount,a.state,d.id as difference_id,d.obligation_key,d.confirmed_amount,d.reason, d.charge_line_id,d.external_line_id,d.statement_number,d.fee_code,d.original_amount, d.charge_revision_no as revision,d.tracking_normalized from case_allocation a join confirmed_difference d on d.space=a.space and d.id=a.difference_id where a.space=? and a.case_id=? order by a.created_at """`
  - 调用索引：CaseRepository.detail:73。

- **J0705** L85 detail / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.detail_0705（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select e.id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at, exists(select 1 from refund_entry b where b.space=e.space and b.reversal_of=e.id) as reversed from refund_entry e where e.space=? and e.case_id=? order by e.created_at,e.id """`
  - 调用索引：CaseRepository.detail:73。

- **J0706** L114 annotate / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.annotate_0706（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select id,charge_line_id,obligation_key,confirmed_amount from confirmed_difference where space=? and charge_line_id in ("""+marks+")"`
  - 调用索引：CaseRepository.eligible:100 → CaseRepository.annotate:109。

- **J0707** L126 annotate / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.annotate_0707（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select difference_id,sum(amount) as used from case_allocation where space=? and state in ('RESERVED','REGISTERED') and difference_id in (""" +String.join(",",Collections.nCopies(differenceIds.size(),"?"))+") group by difference_id"`
  - 调用索引：CaseRepository.eligible:100 → CaseRepository.annotate:109。

- **J0708** L134 annotate / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.annotate_0708（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select charge_line_id,sum(confirmed_amount) as confirmed from confirmed_difference where space=? and charge_line_id in ("""+marks+") group by charge_line_id"`
  - 调用索引：CaseRepository.eligible:100 → CaseRepository.annotate:109。

- **J0709** L139 annotate / queryForList / Q / 专项/需核验 / DYN, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.annotate_0709（清单追踪名，最终以 03 工作卡命名）；select + resultMap；XML 动态组合。
  - SQL 参数：`""" select d.charge_line_id,sum(a.amount) as used from case_allocation a join confirmed_difference d on d.space=a.space and d.id=a.difference_id where a.space=? and a.state in ('RESERVED','REGISTERED') and d.charge_line_id in ("""+marks+") group by d.charge_line_id"`
  - 调用索引：CaseRepository.eligible:100 → CaseRepository.annotate:109。

- **J0710** L189 listItem / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.listItem_0710（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from case_allocation a where a.space=? and a.case_id=? and a.state!='RELEASED' """`
  - 调用索引：CaseRepository.listItem:187。

- **J0711** L254 create / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.create_0711（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into dispute_case(id,status,version,space,case_source,currency,claim_amount,title,created_by, tracking_snapshot,updated_at,evidence_digest,origin) values(?, 'DRAFT',0,?, 'RELATION',?,?,?,?,?,now(),?, 'RUNTIME') """`
  - 调用索引：CaseRepository.create:201。

- **J0712** L260 create / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.create_0712（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RESERVED')"`
  - 调用索引：CaseRepository.create:201。

- **J0713** L291 compensateBindFailure / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.compensateBindFailure_0713（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='CANCELLED',returned_reason=?,version=version+1,updated_at=now() where space=? and id=? and status='DRAFT' """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.compensateBindFailure:289。

- **J0714** L295 compensateBindFailure / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.compensateBindFailure_0714（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update case_allocation set state='RELEASED' where space=? and case_id=? and state='RESERVED'"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.compensateBindFailure:289。

- **J0715** L315 update / queryForMap / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0715（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,amount,difference_id from case_allocation where space=? and case_id=? and state<>'RELEASED' order by created_at limit 1 """`
  - 调用索引：CaseRepository.update:306。

- **J0716** L326 update / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0716（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update dispute_case set claim_amount=?,title=?,version=version+1,updated_at=now() where space=? and id=? and version=?"`
  - 调用索引：CaseRepository.update:306。

- **J0717** L328 update / update / U / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0717（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update case_allocation set amount=? where space=? and id=?"`
  - 调用索引：CaseRepository.update:306。

- **J0718** L330 update / update / U / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.update_0718（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update dispute_case set returned_reason=? where space=? and id=?"`
  - 调用索引：CaseRepository.update:306。

- **J0719** L348 submit / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.submit_0719（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and case_id=? and state<>'RELEASED' """`
  - 调用索引：CaseRepository.submit:338。

- **J0720** L355 submit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.submit_0720（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='PENDING_REVIEW',submitted_by=?,submitted_at=now(), returned_reason=null,version=version+1,updated_at=now() where space=? and id=? and version=? and status=? """`
  - 调用索引：CaseRepository.submit:338。

- **J0721** L367 requireAdmission / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.requireAdmission_0721（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key,source_version from claim_binding where space=? and case_id=? and state<>'RELEASED' order by created_at """`
  - 调用索引：CaseRepository.submit:338 → CaseRepository.requireAdmission:366。

- **J0722** L391 returnCase / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.returnCase_0722（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='RETURNED',returned_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status='PENDING_REVIEW' """`
  - 调用索引：CaseRepository.returnCase:382。

- **J0723** L408 approve / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.approve_0723（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='APPROVED',approved_by=?,approved_at=now(), version=version+1,updated_at=now() where space=? and id=? and version=? and status='PENDING_REVIEW' """`
  - 调用索引：CaseRepository.approve:400。

- **J0724** L427 reopenApproval / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reopenApproval_0724（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='RETURNED',approved_by=null,approved_at=null,returned_reason=?, version=version+1,updated_at=now() where space=? and id=? and version=? and status='APPROVED' """`
  - 调用索引：CaseRepository.reopenApproval:418。

- **J0725** L446 register / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0725（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and case_id=? and state<>'RELEASED' """`
  - 调用索引：CaseRepository.register:437。

- **J0726** L452 register / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0726（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update case_allocation set state='REGISTERED' where space=? and case_id=? and state='RESERVED'"`
  - 调用索引：CaseRepository.register:437。

- **J0727** L454 register / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.register_0727（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='REGISTERED',registered_at=now(),registered_reference=?, version=version+1,updated_at=now() where space=? and id=? and version=? and status='APPROVED' """`
  - 调用索引：CaseRepository.register:437。

- **J0728** L477 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cancel_0728（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update case_allocation set state='RELEASED' where space=? and case_id=? and state<>'RELEASED'"`
  - 调用索引：CaseRepository.cancel:466。

- **J0729** L479 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cancel_0729（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='CANCELLED',returned_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status=? """`
  - 调用索引：CaseRepository.cancel:466。

- **J0730** L483 cancel / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.cancel_0730（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key from claim_binding where space=? and case_id=? and state in ('PENDING_BIND','BOUND') """`
  - 调用索引：CaseRepository.cancel:466。

- **J0731** L509 decision / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0731（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select reference,accepted,rejected,reason from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.decision:502。

- **J0732** L523 decision / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0732（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,?,?,?,?,?,?) """`
  - 调用索引：CaseRepository.decision:502。

- **J0733** L527 decision / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.decision_0733（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='IN_PROGRESS',version=version+1,updated_at=now() where space=? and id=? and status in ('REGISTERED','DISPUTE_SENT') """`
  - 调用索引：CaseRepository.decision:502。

- **J0734** L547 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0734（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select accepted from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.payment:537。

- **J0735** L551 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0735（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?"`
  - 调用索引：CaseRepository.payment:537。

- **J0736** L563 payment / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.payment_0736（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,null,?,?) """`
  - 调用索引：CaseRepository.payment:537。

- **J0737** L583 reverse / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0737（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?"`
  - 调用索引：CaseRepository.reverse:573。

- **J0738** L592 reverse / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0738（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id,amount from refund_entry where space=? and case_id=? and id=? for update"`
  - 调用索引：CaseRepository.reverse:573。

- **J0739** L599 reverse / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0739（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from refund_entry where space=? and reversal_of=?"`
  - 调用索引：CaseRepository.reverse:573。

- **J0740** L605 reverse / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0740（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,?,?,?) """`
  - 调用索引：CaseRepository.reverse:573。

- **J0741** L610 reverse / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.reverse_0741（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='IN_PROGRESS',reopened_at=now(),reopen_reason=?, closed_at=null,close_reason=null,version=version+1,updated_at=now() where space=? and id=? and status='CLOSED' """`
  - 调用索引：CaseRepository.reverse:573。

- **J0742** L630 close / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.close_0742（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select accepted from carrier_decision where space=? and case_id=?"`
  - 调用索引：CaseRepository.close:623。

- **J0743** L640 close / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.close_0743（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='CLOSED',closed_at=now(),close_reason=?,version=version+1,updated_at=now() where space=? and id=? and version=? and status='IN_PROGRESS' """`
  - 调用索引：CaseRepository.close:623。

- **J0744** L653 caseRecord / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.caseRecord_0744（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from dispute_case where space=? and run_id=? and tracking_id=?"`
  - 调用索引：CaseRepository.caseRecord:651。

- **J0745** L661 prior / queryForObject / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.prior_0745（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select exists(select 1 from claim_registration k join dispute_case c on c.space=k.space and c.id=k.case_id where k.space=? and c.run_id=? and c.tracking_id=?) """`
  - 调用索引：CaseRepository.prior:660。

- **J0746** L670 runCases / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.runCases_0746（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select c.tracking_id,c.version,c.status, (exists(select 1 from claim_registration k where k.space=c.space and k.case_id=c.id) or c.status='DISPUTE_SENT') as sent from dispute_case c where c.space=? and c.run_id=? """`
  - 调用索引：CaseRepository.runCases:669。

- **J0747** L702 lockCase / queryForList / U / 专项/需核验 / LOCK, DYN, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.lockCase_0747（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存；XML 动态组合。
  - SQL 参数：`CASE_SQL+" where c.space=? and c.id=? for update of c"`（动态/复用 SQL：见本类 CASE_SQL / caseSql 的定义及其传参；不能直接使用任意 SQL 字符串 Mapper。）
  - 调用索引：CaseRepository.update:306 → CaseRepository.lockCase:701；CaseRepository.submit:338 → CaseRepository.lockCase:701；CaseRepository.returnCase:382 → CaseRepository.lockCase:701；CaseRepository.approve:400 → CaseRepository.lockCase:701。

- **J0748** L707 lockDifference / queryForMap / Q / 专项/需核验 / LOCK, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.lockDifference_0748（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from confirmed_difference where space=? and id=? for update"`
  - 调用索引：CaseRepository.update:306 → CaseRepository.lockDifference:706。

- **J0749** L711 confirmedDifference / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0749（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`""" select id,currency,confirmed_amount from confirmed_difference where space=? and charge_line_id=? and obligation_key=? for update """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.confirmedDifference:709。

- **J0750** L721 confirmedDifference / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0750（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from confirmed_difference where space=? and charge_line_id=?"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.confirmedDifference:709。

- **J0751** L725 confirmedDifference / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.confirmedDifference_0751（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version, reason,assessment_id,confirmed_by,charge_revision_id,charge_revision_no,fee_code,original_amount, statement_number,external_line_id,shipment_id,tracking_normalized,identity_status,source_version, snapshot_hash,origin) values(?,?,?,?,?,?,0,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'RUNTIME') """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.confirmedDifference:709。

- **J0752** L741 allocationLimit / queryForMap / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0752（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select confirmed_amount from confirmed_difference where space=? and id=?"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.allocationLimit:740；CaseRepository.update:306 → CaseRepository.allocationLimit:740。

- **J0753** L743 allocationLimit / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0753（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select coalesce(sum(amount),0) from case_allocation where space=? and difference_id=? and state in ('RESERVED','REGISTERED') and (?::uuid is null or id<>?::uuid) """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.allocationLimit:740；CaseRepository.update:306 → CaseRepository.allocationLimit:740。

- **J0754** L747 allocationLimit / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0754（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select coalesce(sum(confirmed_amount),0) from confirmed_difference where space=? and charge_line_id=? """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.allocationLimit:740；CaseRepository.update:306 → CaseRepository.allocationLimit:740。

- **J0755** L750 allocationLimit / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.allocationLimit_0755（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select coalesce(sum(ca.amount),0) from case_allocation ca join confirmed_difference d on d.space=ca.space and d.id=ca.difference_id where ca.space=? and d.charge_line_id=? and ca.state in ('RESERVED','REGISTERED') and (?::uuid is null or ca.id<>?::uuid) """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.allocationLimit:740；CaseRepository.update:306 → CaseRepository.allocationLimit:740。

- **J0756** L761 paid / queryForObject / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.paid_0756（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select coalesce(sum(amount),0) from refund_entry where space=? and case_id=?"`
  - 调用索引：CaseRepository.payment:537 → CaseRepository.paid:760；CaseRepository.reverse:573 → CaseRepository.paid:760；CaseRepository.close:623 → CaseRepository.paid:760。

- **J0757** L765 status / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.status_0757（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from dispute_case where space=? and id=?"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.status:764。

- **J0758** L832 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CaseMapper.event_0758（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.event:831；CaseRepository.create:201 → CaseRepository.compensateBindFailure:289 → CaseRepository.event:831；CaseRepository.update:306 → CaseRepository.event:831；CaseRepository.submit:338 → CaseRepository.event:831。

## dispute-service / ClaimBindingRepository

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/ClaimBindingRepository.java`

- **J0759** L37 byAttempt / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.byAttempt_0759（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason from claim_binding where space=? and attempt_key=? """`
  - 调用索引：CaseRepository.create:201 → ClaimBindingRepository.byAttempt:35。

- **J0760** L47 byClaim / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.byClaim_0760（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason from claim_binding where space=? and claim_key=? """`
  - 调用索引：ClaimBindingRepository.byClaim:45。

- **J0761** L56 byCase / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.byCase_0761（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason from claim_binding where space=? and case_id=? order by created_at """`
  - 调用索引：ClaimBindingRepository.byCase:55。

- **J0762** L65 insert / update / I / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.insert_0762（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into claim_binding(space,claim_key,attempt_key,case_id,allocation_id,source_version,guard_token,state) values(?,?,?,?,?,?,?,'PENDING_BIND') """`
  - 调用索引：CaseRepository.create:201 → ClaimBindingRepository.insert:63。

- **J0763** L69 insert / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.insert_0763（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into binding_work(space) values(?) on conflict do nothing"`
  - 调用索引：CaseRepository.create:201 → ClaimBindingRepository.insert:63。

- **J0764** L73 markBound / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.markBound_0764（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update claim_binding set state='BOUND',updated_at=now() where space=? and claim_key=? and state='PENDING_BIND'"`
  - 调用索引：BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.markBound:72；CaseRepository.create:201 → ClaimBindingRepository.markBound:72。

- **J0765** L78 markReleasePending / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.markReleasePending_0765（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update claim_binding set state='RELEASE_PENDING',release_reason=?,updated_at=now() where space=? and claim_key=? and state in ('PENDING_BIND','BOUND') """`
  - 调用索引：CaseRepository.create:201 → CaseRepository.compensateBindFailure:289 → ClaimBindingRepository.markReleasePending:77；CaseRepository.cancel:466 → ClaimBindingRepository.markReleasePending:77。

- **J0766** L82 markReleasePending / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.markReleasePending_0766（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into binding_work(space) values(?) on conflict do nothing"`
  - 调用索引：CaseRepository.create:201 → CaseRepository.compensateBindFailure:289 → ClaimBindingRepository.markReleasePending:77；CaseRepository.cancel:466 → ClaimBindingRepository.markReleasePending:77。

- **J0767** L85 markReleased / update / U / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.markReleased_0767（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update claim_binding set state='RELEASED',updated_at=now() where space=? and claim_key=? and state='RELEASE_PENDING'"`
  - 调用索引：BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.markReleased:84；CaseRepository.create:201 → CaseRepository.compensateBindFailure:289 → CaseRepository.releaseQuietly:493 → ClaimBindingRepository.markReleased:84；CaseRepository.cancel:466 → CaseRepository.releaseQuietly:493 → ClaimBindingRepository.markReleased:84。

- **J0768** L92 clearWork / update / D / 专项/需核验 / CAS候选, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.clearWork_0768（清单追踪名，最终以 03 工作卡命名）；delete int；保留条件及真实行数。
  - SQL 参数：`""" delete from binding_work w where w.space=? and not exists( select 1 from claim_binding b where b.space=w.space and b.state in ('PENDING_BIND','RELEASE_PENDING')) """`
  - 调用索引：BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.markBound:72 → ClaimBindingRepository.clearWork:91；CaseRepository.create:201 → ClaimBindingRepository.markBound:72 → ClaimBindingRepository.clearWork:91；BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.markReleased:84 → ClaimBindingRepository.clearWork:91；CaseRepository.create:201 → CaseRepository.compensateBindFailure:289 → CaseRepository.releaseQuietly:493 → ClaimBindingRepository.markReleased:84 → ClaimBindingRepository.clearWork:91；CaseRepository.cancel:466 → CaseRepository.releaseQuietly:493 → ClaimBindingRepository.markReleased:84 → ClaimBindingRepository.clearWork:91。

- **J0769** L99 pending / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.pending_0769（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason from claim_binding where space=? and state=? order by created_at limit ? """`
  - 调用索引：BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.pending:98。

- **J0770** L107 event / update / I / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.event_0770（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：BindingRetryWorker.retrySpace:54 → ClaimBindingRepository.event:105。

- **J0771** L115 spacesWithPending / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 ClaimBindingMapper.spacesWithPending_0771（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select space from binding_work order by created_at limit 50"`
  - 调用索引：ClaimBindingRepository.spacesWithPending:114。

## dispute-service / LegacyCaseRepository

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/LegacyCaseRepository.java`

- **J0772** L46 open / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.open_0772（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into dispute_case(id,run_id,tracking_id,space,requested_amount,requested_currency, evidence_digest,origin) values(?,?,?,?,?,?,?, 'RUNTIME') on conflict(run_id,tracking_id) do nothing """`
  - 调用索引：LegacyCaseRepository.open:31。

- **J0773** L61 edit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.edit_0773（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set draft=?,draft_by=?,returned_reason=null,version=version+1,updated_at=now() where space=? and id=? and version=? and status='PENDING_REVIEW' and case_source='LEGACY' """`
  - 调用索引：LegacyCaseRepository.edit:57。

- **J0774** L76 submit / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.submit_0774（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select * from dispute_case where space=? and id=? for update"`
  - 调用索引：LegacyCaseRepository.submit:74。

- **J0775** L95 submit / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.submit_0775（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into claim_registration(space,fingerprint,case_id) values(?,?,?) on conflict do nothing """`
  - 调用索引：LegacyCaseRepository.submit:74。

- **J0776** L99 submit / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.submit_0776（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set status='DISPUTE_SENT',approved_by=?,version=version+1,updated_at=now() where space=? and id=? """`
  - 调用索引：LegacyCaseRepository.submit:74。

- **J0777** L111 letterData / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.letterData_0777（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,run_id,tracking_id,status,version,draft,draft_by,created_by,requested_amount,requested_currency from dispute_case where space=? and id=? and case_source='LEGACY' """`
  - 调用索引：LegacyCaseRepository.letterData:109。

- **J0778** L124 row / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.row_0778（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from dispute_case where space=? and run_id=? and tracking_id=?"`
  - 调用索引：LegacyCaseRepository.open:31 → LegacyCaseRepository.row:122。

- **J0779** L131 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 LegacyCaseMapper.event_0779（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：LegacyCaseRepository.edit:57 → LegacyCaseRepository.event:130；LegacyCaseRepository.submit:74 → LegacyCaseRepository.event:130。

## dispute-service / RecoveryRepository

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/RecoveryRepository.java`

- **J0780** L31 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0780（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from recovery_balance where space=? order by updated_at desc"`
  - 调用索引：RecoveryRepository.balances:28。

- **J0781** L32 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0781（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select e.*,exists(select 1 from refund_entry b where b.reversal_of=e.id) as reversed from refund_entry e where e.space=? order by created_at """`
  - 调用索引：RecoveryRepository.balances:28。

- **J0782** L36 balances / queryForList / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.balances_0782（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select currency,sum(requested) as requested,sum(coalesce(accepted,0)) as accepted, sum(coalesce(rejected,0)) as rejected,sum(paid) as paid, sum(coalesce(remaining,0)) as remaining, sum(case when accepted is null then requested else 0 end) as pending from recovery_balance where space=? group by currency """`
  - 调用索引：RecoveryRepository.balances:28。

- **J0783** L50 returnDraft / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.returnDraft_0783（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update dispute_case set returned_reason=?,version=version+1,updated_at=now() where id=? and space=? and version=? and status='PENDING_REVIEW' """`
  - 调用索引：RecoveryRepository.returnDraft:47。

- **J0784** L72 decision / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.decision_0784（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,?,?,?,?,?,?) on conflict do nothing """`
  - 调用索引：RecoveryRepository.decision:60。

- **J0785** L90 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0785（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from refund_entry where space=? and reference=?"`
  - 调用索引：RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82。

- **J0786** L98 payment / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0786（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id from refund_entry where space=? and case_id=? and id=? and amount=? and reversal_of is null """`
  - 调用索引：RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82。

- **J0787** L105 payment / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.payment_0787（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,?,?,?) on conflict do nothing """`
  - 调用索引：RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82。

- **J0788** L135 lock / queryForList / Q / 专项/需核验 / LOCK, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.lock_0788（清单追踪名，最终以 03 工作卡命名）；select 原锁 SQL，同事务、禁缓存。
  - SQL 参数：`"select id from dispute_case where id=? and space=? for update"`
  - 调用索引：RecoveryRepository.decision:60 → RecoveryRepository.lock:134；RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82 → RecoveryRepository.lock:134。

- **J0789** L138 lock / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.lock_0789（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from recovery_balance where id=? and space=?"`
  - 调用索引：RecoveryRepository.decision:60 → RecoveryRepository.lock:134；RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82 → RecoveryRepository.lock:134。

- **J0790** L145 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RecoveryMapper.event_0790（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：RecoveryRepository.returnDraft:47 → RecoveryRepository.event:144；RecoveryRepository.decision:60 → RecoveryRepository.event:144；RecoveryRepository.importPayments:117 → RecoveryRepository.payment:82 → RecoveryRepository.event:144；RecoveryRepository.importPayments:117 → RecoveryRepository.event:144。

## dispute-service / TenantDataSource

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/security/TenantDataSource.java`

- **J0791** L41 initialize / prepareStatement / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；基础设施专项/白名单（02）。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TenantDataSource.getConnection:22 → TenantDataSource.scoped:34 → TenantDataSource.initialize:37；TenantDataSource.getConnection:23 → TenantDataSource.scoped:34 → TenantDataSource.initialize:37；TenantDataSource.getConnection:22 → TenantDataSource.scoped:34 → TenantDataSource.invoke:46 → TenantDataSource.initialize:37；TenantDataSource.getConnection:23 → TenantDataSource.scoped:34 → TenantDataSource.invoke:46 → TenantDataSource.initialize:37。

## dispute-service / TenantScope

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/security/TenantScope.java`

- **J0792** L23 execute / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantScopeMapper.execute_0792（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TenantScope.read:15 → TenantScope.execute:17；TenantScope.write:16 → TenantScope.execute:17。

## dispute-service / TenantTransactions

源码：`services/dispute-service/src/main/java/com/example/freightaudit/dispute/security/TenantTransactions.java`

- **J0793** L51 setContext / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantTransactionsMapper.setContext_0793（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：BindingRetryWorker.retrySpace:54 → TenantTransactions.system:24 → TenantTransactions.setContext:50；CaseRepository.cases:48 → TenantTransactions.read:18 → TenantTransactions.execute:37 → TenantTransactions.setContext:50；CaseRepository.detail:73 → TenantTransactions.read:18 → TenantTransactions.execute:37 → TenantTransactions.setContext:50；CaseRepository.eligible:100 → TenantTransactions.read:18 → TenantTransactions.execute:37 → TenantTransactions.setContext:50；CaseRepository.caseRecord:651 → TenantTransactions.read:18 → TenantTransactions.execute:37 → TenantTransactions.setContext:50。

## document-service / DatabaseRoleCheck

源码：`services/document-service/src/main/java/com/example/freightaudit/document/DatabaseRoleCheck.java`

- **J0794** L24 run / queryForMap / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`""" select current_user as name,r.rolsuper,r.rolbypassrls, (select count(*) from pg_tables where schemaname='public' and tableowner=current_user) as owned from pg_roles r where r.rolname=current_user """`
  - 调用索引：DatabaseRoleCheck.run:23。

## document-service / BillExtractionService

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/BillExtractionService.java`

- **J0795** L56 extract / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.extract_0795（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into extraction(id,space,actor,filename,sha256,raw_bytes,raw_text,masked_text,status,error) values(?,?,?,?,?,?,?,?,'EXTRACTING','')"`
  - 调用索引：BillExtractionService.file:108 → BillExtractionService.extract:47。

- **J0796** L80 extract / update / U / 专项/需核验 / CAS候选, PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.extract_0796（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update extraction set body=?::jsonb,status=? where id=? and space=?"`
  - 调用索引：BillExtractionService.file:108 → BillExtractionService.extract:47。

- **J0797** L94 extract / update / U / 专项/需核验 / CAS候选, PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.extract_0797（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`"update extraction set body=?::jsonb,status='FAILED',error=? where id=? and space=?"`
  - 调用索引：BillExtractionService.file:108 → BillExtractionService.extract:47。

- **J0798** L97 extract / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.extract_0798（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update extraction set status='FAILED',error=? where id=? and space=?"`
  - 调用索引：BillExtractionService.file:108 → BillExtractionService.extract:47。

- **J0799** L123 saved / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.saved_0799（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select status,error,filename,raw_text,body::text as body,created_at from extraction where space=? and id=? """`
  - 调用索引：BillExtractionService.saved:121。

- **J0800** L132 bytes / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.bytes_0800（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select raw_bytes from extraction where space=? and id=?"`
  - 调用索引：BillExtractionService.bytes:131。

- **J0801** L139 list / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.list_0801（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,filename,status,created_at from extraction where space=? order by created_at desc limit ?"`
  - 调用索引：BillExtractionService.list:137。

- **J0802** L195 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 BillExtractionMapper.event_0802（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：BillExtractionService.file:108 → BillExtractionService.extract:47 → BillExtractionService.event:194。

## document-service / CandidateWriter

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/CandidateWriter.java`

- **J0803** L37 pages / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.pages_0803（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.complete:178 → CandidateWriter.contractFromPdf:25 → CandidateWriter.pages:31；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.complete:178 → CandidateWriter.contractFromImage:28 → CandidateWriter.pages:31。

- **J0804** L55 contractSync / query / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.contractSync_0804（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind='CONTRACT' and sha256=? and candidate_id is not null"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52。

- **J0805** L59 contractSync / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.contractSync_0805（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,candidate_id) values(?,?,'CONTRACT',?,?,?,?,?,?) """`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52。

- **J0806** L68 contractSync / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.contractSync_0806（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52。

- **J0807** L83 contractFromDocx / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.contractFromDocx_0807（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors) values(?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → CandidateWriter.contractFromDocx:79。

- **J0808** L88 contractFromDocx / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.contractFromDocx_0808（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors,image,width,height) values(?,?,?,?,?,?,?::jsonb,?,?,?)"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → CandidateWriter.contractFromDocx:79。

- **J0809** L118 bill / prepareStatement / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.bill_0809（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?) """`
  - 调用索引：检查源码直接入口。

- **J0810** L130 bill / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.bill_0810（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,source_kind,filled_by) values(?,?,?,?,?,?,?) """`
  - 调用索引：检查源码直接入口。

- **J0811** L141 candidateRowSync / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.candidateRowSync_0811（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename, source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose) values(?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?::jsonb,'PDF','CONTRACT') """`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52 → CandidateWriter.candidateRowSync:138；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52 → CandidateWriter.candidateRowSync:138。

- **J0812** L152 candidateRow / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.candidateRow_0812（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename, source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose) values(?,?,?,?,?,'{}'::jsonb,'manual','source-1',?,null,'READY','','{}'::jsonb,?,?) """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → CandidateWriter.contractFromDocx:79 → CandidateWriter.candidateRow:150。

- **J0813** L160 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 CandidateWriterMapper.event_0813（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52 → CandidateWriter.event:159；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → CandidateWriter.contractSync:52 → CandidateWriter.event:159；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → CandidateWriter.contractFromDocx:79 → CandidateWriter.event:159。

## document-service / DocumentEventPublisher

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/DocumentEventPublisher.java`

- **J0814** L57 publishNow / queryForList / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.publishNow_0814（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_outbox_event(?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55。

- **J0815** L64 publishNow / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.publishNow_0815（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_delivered(?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55。

- **J0816** L67 publishNow / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.publishNow_0816（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_failed(?,?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55。

- **J0817** L71 publishNow / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.publishNow_0817（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_failed(?,?)"`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → DocumentEventPublisher.publishNow:55。

- **J0818** L79 flush / queryForList / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.flush_0818（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_outbox_pending(20)"`
  - 调用索引：DocumentEventPublisher.flush:77。

- **J0819** L86 flush / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.flush_0819（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_delivered(?)"`
  - 调用索引：DocumentEventPublisher.flush:77。

- **J0820** L89 flush / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.flush_0820（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_failed(?,?)"`
  - 调用索引：DocumentEventPublisher.flush:77。

- **J0821** L93 flush / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentEventPublisherMapper.flush_0821（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_outbox_failed(?,?)"`
  - 调用索引：DocumentEventPublisher.flush:77。

## document-service / DocumentRepository

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/DocumentRepository.java`

- **J0822** L33 receive / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receive_0822（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0823** L36 receive / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receive_0823（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0824** L39 receive / queryForObject / Q / 专项/需核验 / ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentMapper.receive_0824（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_backlog()"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0825** L42 receive / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receive_0825（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0826** L47 receive / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receive_0826（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0827** L54 receive / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receive_0827（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30。

- **J0828** L68 storeOriginal / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.storeOriginal_0828（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：DocumentRepository.storeOriginal:64。

- **J0829** L74 storeOriginal / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.storeOriginal_0829（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)"`
  - 调用索引：DocumentRepository.storeOriginal:64。

- **J0830** L91 receiveImages / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0830（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0831** L94 receiveImages / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0831（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0832** L97 receiveImages / queryForObject / Q / 专项/需核验 / ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentMapper.receiveImages_0832（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select document_backlog()"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0833** L104 receiveImages / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0833（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind=? and sha256=? and content is not null"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0834** L109 receiveImages / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0834（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0835** L121 receiveImages / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0835（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0836** L125 receiveImages / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.receiveImages_0836（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into document_task_image(space,task_id,ordinal,source_document_id) values(?,?,?,?)"`
  - 调用索引：DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88。

- **J0837** L133 quota / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.quota_0837（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30 → DocumentRepository.quota:132；DocumentRepository.storeOriginal:64 → DocumentRepository.quota:132；DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88 → DocumentRepository.quota:132。

- **J0838** L136 quota / queryForObject / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.quota_0838（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select coalesce(sum(byte_size),0) from source_document where space=?"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30 → DocumentRepository.quota:132；DocumentRepository.storeOriginal:64 → DocumentRepository.quota:132；DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88 → DocumentRepository.quota:132。

- **J0839** L138 quota / queryForObject / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentMapper.quota_0839（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select instance_document_bytes()"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30 → DocumentRepository.quota:132；DocumentRepository.storeOriginal:64 → DocumentRepository.quota:132；DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88 → DocumentRepository.quota:132。

- **J0840** L142 imageParts / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.imageParts_0840（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from document_task_image where space=? and task_id=? order by ordinal"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.imageParts:141。

- **J0841** L148 context / queryForObject / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.context_0841（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select context::text from document_task where space=? and id=?"`
  - 调用索引：检查源码直接入口。

- **J0842** L154 copySource / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.copySource_0842（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select content from source_document where space=? and id=? and content is not null"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.copySource:153。

- **J0843** L161 task / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.task_0843（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_task where space=? and id=?"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentIntakeService.status:81 → DocumentRepository.task:160；DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentIntakeService.status:81 → DocumentRepository.task:160；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.task:160。

- **J0844** L169 handoffPending / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.handoffPending_0844（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into document_outbox(event_id,space,event_type,aggregate_id,aggregate_version,payload) values(?,?,'ExtractionReady',?,1,?::jsonb) """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.handoff:204 → DocumentRepository.handoffPending:168；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.complete:178 → DocumentTaskWorker.handoff:204 → DocumentRepository.handoffPending:168。

- **J0845** L177 candidateHandoffPending / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.candidateHandoffPending_0845（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`""" insert into document_outbox(event_id,space,event_type,aggregate_id,aggregate_version,payload) values(?,?,'ExtractionReady',?,1,?::jsonb) """`
  - 调用索引：ContractExtractionService.file:51 → ContractExtractionService.text:42 → ContractExtractionService.candidate:79 → DocumentRepository.candidateHandoffPending:175；ContractExtractionService.file:51 → ContractExtractionService.candidate:79 → DocumentRepository.candidateHandoffPending:175。

- **J0846** L186 candidateOriginal / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.candidateOriginal_0846（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select s.id,s.media_type,s.filename,s.byte_size from document_task t join source_document s on s.space=t.space and s.id=t.source_document_id where t.space=? and t.candidate_id=? order by t.created_at desc limit 1 """`
  - 调用索引：DocumentRepository.candidateOriginal:184。

- **J0847** L193 candidateOriginal / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.candidateOriginal_0847（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select s.id,s.media_type,s.filename,s.byte_size from source_document s where s.space=? and s.candidate_id=? and s.candidate_id is not null order by s.created_at desc limit 1 """`
  - 调用索引：DocumentRepository.candidateOriginal:184。

- **J0848** L206 copyCandidateSource / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.copyCandidateSource_0848（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_bytes from tariff_candidate where space=? and id=? and source_bytes is not null"`
  - 调用索引：DocumentRepository.candidateSourceBytes:212 → DocumentRepository.copyCandidateSource:205。

- **J0849** L219 requireCandidate / query / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.requireCandidate_0849（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select 1 from tariff_candidate where space=? and id=?"`
  - 调用索引：DocumentRepository.pages:222 → DocumentRepository.requireCandidate:218；DocumentRepository.blocks:231 → DocumentRepository.requireCandidate:218；DocumentRepository.pageImage:240 → DocumentRepository.requireCandidate:218；DocumentRepository.blockImage:252 → DocumentRepository.requireCandidate:218。

- **J0850** L225 pages / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.pages_0850（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select page_number,width,height,method,text_content,anchors::text as anchors from tariff_candidate_page where space=? and candidate_id=? order by page_number """`
  - 调用索引：DocumentRepository.pages:222。

- **J0851** L234 blocks / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.blocks_0851（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select block_number,kind,label,text_content,anchors::text as anchors,width,height,(image is not null) as has_image from tariff_candidate_block where space=? and candidate_id=? order by block_number """`
  - 调用索引：DocumentRepository.blocks:231。

- **J0852** L243 pageImage / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.pageImage_0852（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select image from tariff_candidate_page where space=? and candidate_id=? and page_number=?"`
  - 调用索引：DocumentRepository.pageImage:240。

- **J0853** L255 blockImage / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.blockImage_0853（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select image from tariff_candidate_block where space=? and candidate_id=? and block_number=? and image is not null"`
  - 调用索引：DocumentRepository.blockImage:252。

- **J0854** L266 recent / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.recent_0854（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select id,kind,status,filename,byte_size,progress_done,progress_total,diagnostic,candidate_id,created_at,started_at,finished_at,attempts,handoff_status from document_task where space=? order by created_at desc,id limit ? """`
  - 调用索引：DocumentIntakeService.recent:103 → DocumentRepository.recent:264。

- **J0855** L273 claim / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.claim_0855（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='RUNNING',started_at=coalesce(started_at,now()),attempts=attempts+1, lease_owner=?,lease_expires_at=now()+(?*interval '1 second') where space=? and id=? and status='QUEUED' and not cancel_requested """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentRepository.claim:272。

- **J0856** L281 progress / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.progress_0856（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set progress_done=?,progress_total=? where space=? and id=? and status='RUNNING' and lease_owner=? """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.progress:280。

- **J0857** L288 ready / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.ready_0857（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='READY',candidate_id=?,progress_done=?,progress_total=?,metrics=?::jsonb, finished_at=now(),lease_owner=null,lease_expires_at=null,diagnostic='', handoff_status='PENDING',handoff_error='' where space=? and id=? and status='RUNNING' and lease_owner=? and not cancel_requested """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.ready:287；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.complete:178 → DocumentRepository.ready:287。

- **J0858** L296 fail / update / U / 专项/需核验 / CAS候选, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.fail_0858（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='FAILED',diagnostic=?,metrics=?::jsonb,finished_at=now(), lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' and lease_owner=? """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.fail:295；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentTaskWorker.complete:178 → DocumentRepository.fail:295。

- **J0859** L303 completeCancel / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.completeCancel_0859（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()), lease_owner=null,lease_expires_at=null where space=? and id=? and status='RUNNING' and lease_owner=? """`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.completeCancel:302。

- **J0860** L310 cancelling / update / U / 专项/需核验 / CAS候选, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.cancelling_0860（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`""" update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()), diagnostic=?,lease_owner=null,lease_expires_at=null where space=? and id=? and status in ('QUEUED','RUNNING') """`
  - 调用索引：DocumentRepository.cancelling:309。

- **J0861** L317 sourceForCandidate / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.sourceForCandidate_0861（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select source_document_id from document_task where space=? and candidate_id=? order by created_at desc limit 1"`
  - 调用索引：DocumentRepository.sourceForCandidate:316。

- **J0862** L323 cancel / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.cancel_0862（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select status from document_task where space=? and id=?"`
  - 调用索引：DocumentIntakeService.cancel:102 → DocumentRepository.cancel:321。

- **J0863** L325 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.cancel_0863（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update document_task set status='CANCELLED',finished_at=now(),cancelled_by=?,cancelled_at=now() where space=? and id=? and status='QUEUED'"`
  - 调用索引：DocumentIntakeService.cancel:102 → DocumentRepository.cancel:321。

- **J0864** L328 cancel / update / U / 专项/需核验 / CAS候选, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.cancel_0864（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留条件及真实行数。
  - SQL 参数：`"update document_task set cancel_requested=true,cancelled_by=? where space=? and id=? and status='RUNNING'"`
  - 调用索引：DocumentIntakeService.cancel:102 → DocumentRepository.cancel:321。

- **J0865** L336 cancellationRequested / query / Q / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.cancellationRequested_0865（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select cancel_requested from document_task where space=? and id=?"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.cancellationRequested:335。

- **J0866** L341 sourceBytes / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.sourceBytes_0866（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select content from source_document where space=? and id=? and content is not null"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.sourceBytes:340。

- **J0867** L356 cancelOutsideTenant / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentMapper.cancelOutsideTenant_0867（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select cancel_document_task(?,?)"`
  - 调用索引：DocumentTaskWorker.processOne:74 → DocumentRepository.cancelOutsideTenant:355；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.cancelOutsideTenant:355。

- **J0868** L358 recover / queryForObject / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentMapper.recover_0868（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select recover_document_tasks(?)"`
  - 调用索引：DocumentTaskWorker.recover:101 → DocumentRepository.recover:358。

- **J0869** L360 handoffQueue / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.handoffQueue_0869（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id,space from document_handoff_queue(?)"`
  - 调用索引：DocumentRepository.handoffQueue:359。

- **J0870** L363 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 DocumentMapper.event_0870（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：DocumentIntakeService.receive:29 → DocumentRepository.receive:30 → DocumentRepository.event:362；DocumentRepository.storeOriginal:64 → DocumentRepository.event:362；DocumentIntakeService.receiveImages:77 → DocumentIntakeService.receiveImages:71 → DocumentRepository.receiveImages:88 → DocumentRepository.event:362；DocumentIntakeService.cancel:102 → DocumentRepository.cancel:321 → DocumentRepository.event:362。

## document-service / DocumentTaskWorker

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/DocumentTaskWorker.java`

- **J0871** L78 processOne / queryForList / Q / 直接 Mapper 候选 / ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 DocumentTaskMapper.processOne_0871（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select * from document_queue()"`
  - 调用索引：DocumentTaskWorker.processOne:74。

## document-service / RateAttachmentService

源码：`services/document-service/src/main/java/com/example/freightaudit/document/domain/RateAttachmentService.java`

- **J0872** L47 upload / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.upload_0872（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select id from source_document where space=? and kind='RATE_ATTACHMENT' and sha256=? and content is not null"`
  - 调用索引：RateAttachmentService.upload:36。

- **J0873** L52 upload / prepareStatement / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.upload_0873（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?, 'RATE_ATTACHMENT',?,?,?,?,?,?) """`
  - 调用索引：RateAttachmentService.upload:36。

- **J0874** L64 upload / update / I / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.upload_0874（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`""" insert into tariff_rate_attachment(id,space,source_document_id,sha256,filename,byte_size,uploaded_by) values(?,?,?,?,?,?,?) """`
  - 调用索引：RateAttachmentService.upload:36。

- **J0875** L97 flush / batchUpdate / I / 专项/需核验 / BATCH, PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.flush_0875（清单追踪名，最终以 03 工作卡命名）；集合 INSERT/UPDATE 或专用 BATCH；flush 后断言；保留 PG 语法。
  - SQL 参数：`"insert into tariff_rate_row(space,attachment_id,sheet_index,row_no,cells) values(?,?,?,?,?::jsonb)"`
  - 调用索引：RateAttachmentService.upload:36 → RateAttachmentService.storeRows:81 → RateAttachmentService.flush:93。

- **J0876** L105 finish / update / U / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.finish_0876（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS；保留 PG 语法。
  - SQL 参数：`""" update tariff_rate_attachment set sheets=?::jsonb,row_count=?,diagnostic='' where space=? and id=? and diagnostic='INCOMPLETE' """`
  - 调用索引：RateAttachmentService.upload:36 → RateAttachmentService.finish:101。

- **J0877** L117 fail / update / U / 专项/需核验 / TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.fail_0877（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update tariff_rate_attachment set diagnostic=? where space=? and id=? and diagnostic='INCOMPLETE'"`
  - 调用索引：RateAttachmentService.upload:36 → RateAttachmentService.fail:114。

- **J0878** L125 summary / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.summary_0878（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select id,source_document_id,sha256,filename,byte_size,sheets::text as sheets,row_count,diagnostic, uploaded_by,created_at from tariff_rate_attachment where space=? and id=? """`
  - 调用索引：RateAttachmentService.upload:36 → RateAttachmentService.summary:123。

- **J0879** L139 summaries / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.summaries_0879（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select id,source_document_id,sha256,filename,byte_size,sheets::text as sheets,row_count,diagnostic, uploaded_by,created_at from tariff_rate_attachment where space=? and id=? """`
  - 调用索引：RateAttachmentService.summaries:134。

- **J0880** L153 rows / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.rows_0880（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select sheets::text as sheets,row_count,diagnostic from tariff_rate_attachment where space=? and id=?"`
  - 调用索引：RateAttachmentService.rows:149。

- **J0881** L156 rows / queryForObject / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.rows_0881（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select count(*) from tariff_rate_row where space=? and attachment_id=? and sheet_index=? """`
  - 调用索引：RateAttachmentService.rows:149。

- **J0882** L159 rows / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.rows_0882（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`""" select row_no,cells::text as cells from tariff_rate_row where space=? and attachment_id=? and sheet_index=? order by row_no limit ? offset ? """`
  - 调用索引：RateAttachmentService.rows:149。

- **J0883** L174 source / queryForList / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.source_0883（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select d.id,d.filename,d.media_type,d.byte_size from tariff_rate_attachment a join source_document d on d.space=a.space and d.id=a.source_document_id where a.space=? and a.id=? """`
  - 调用索引：RateAttachmentService.source:172。

- **J0884** L184 copySource / query / Q / 专项/需核验 / TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.copySource_0884（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`""" select d.content from tariff_rate_attachment a join source_document d on d.space=a.space and d.id=a.source_document_id where a.space=? and a.id=? and d.content is not null """`
  - 调用索引：RateAttachmentService.copySource:183。

- **J0885** L201 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 RateAttachmentMapper.event_0885（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：RateAttachmentService.upload:36 → RateAttachmentService.finish:101 → RateAttachmentService.event:200。

## document-service / EnvelopeVerifier

源码：`services/document-service/src/main/java/com/example/freightaudit/document/security/EnvelopeVerifier.java`

- **J0886** L75 verify / update / I / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 EnvelopeVerifierMapper.verify_0886（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into identity_envelope_nonce(nonce,caller_service) values(?,?) on conflict do nothing"`
  - 调用索引：EnvelopeVerifier.verify:46。

## document-service / TenantScope

源码：`services/document-service/src/main/java/com/example/freightaudit/document/security/TenantScope.java`

- **J0887** L21 system / queryForObject / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantScopeMapper.system_0887（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：TenantScope.system:18。

- **J0888** L31 execute / queryForObject / Q / 专项/需核验 / PG, TEN, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 TenantScopeMapper.execute_0888（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)"`
  - 调用索引：BillExtractionService.saved:121 → TenantScope.read:15 → TenantScope.execute:26；BillExtractionService.bytes:131 → TenantScope.read:15 → TenantScope.execute:26；BillExtractionService.list:137 → TenantScope.read:15 → TenantScope.execute:26；DocumentTaskWorker.processOne:74 → DocumentTaskWorker.execute:110 → DocumentRepository.imageParts:141 → TenantScope.read:15 → TenantScope.execute:26；BillExtractionService.file:108 → BillExtractionService.extract:47 → TenantScope.write:16 → TenantScope.execute:26。

## identity-service / IdentityAuthority

源码：`services/identity-service/src/main/java/com/example/freightaudit/identity/authority/IdentityAuthority.java`

- **J0889** L74 verify / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityAuthorityMapper.verify_0889（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select role,enabled from audit_login(?)"`
  - 调用索引：IdentityAuthority.verify:68。

- **J0890** L86 verify / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityAuthorityMapper.verify_0890（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_identity_space(?,null,null)"`
  - 调用索引：IdentityAuthority.verify:68。

- **J0891** L123 memberRole / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityAuthorityMapper.memberRole_0891（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_member_role(?,?) as role"`
  - 调用索引：IdentityAuthority.verify:68 → IdentityAuthority.memberRole:122；IdentityDirectory.resolveSpace:77 → IdentityAuthority.memberRole:122；IdentityDirectory.spaces:111 → IdentityAuthority.memberRole:122；IdentityDirectory.invite:151 → IdentityAuthority.memberRole:122。

- **J0892** L130 epoch / queryForObject / I / 专项/需核验 / RET, PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityAuthorityMapper.epoch_0892（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；保留 PG 语法。
  - SQL 参数：`""" insert into identity_revocation_epoch(actor,epoch,fingerprint) values(?,1,?) on conflict(actor) do update set epoch=identity_revocation_epoch.epoch+case when identity_revocation_epoch.fingerprint<>excluded.fingerprint then 1 else 0 end, fingerprint=excluded.fingerprint,updated_at=now() returning epoch """`
  - 调用索引：IdentityAuthority.verify:68 → IdentityAuthority.epoch:128；IdentityDirectory.resolveSpace:77 → IdentityAuthority.epoch:128；IdentityDirectory.acceptInvitation:171 → IdentityAuthority.epoch:128；IdentityDirectory.removeMember:194 → IdentityAuthority.epoch:128。

## identity-service / DatabaseRoleCheck

源码：`services/identity-service/src/main/java/com/example/freightaudit/identity/DatabaseRoleCheck.java`

- **J0893** L24 run / queryForMap / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；基础设施专项/白名单（02）。
  - SQL 参数：`""" select current_user as name,r.rolsuper,r.rolbypassrls, (select count(*) from pg_tables where schemaname='public' and tableowner=current_user) as owned from pg_roles r where r.rolname=current_user """`
  - 调用索引：DatabaseRoleCheck.run:23。

## identity-service / IdentityDirectory

源码：`services/identity-service/src/main/java/com/example/freightaudit/identity/directory/IdentityDirectory.java`

- **J0894** L43 authenticate / queryForList / Q / 专项/需核验 / PG, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.authenticate_0894（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select password_hash,role,enabled from audit_login(?)"`
  - 调用索引：IdentityDirectory.authenticate:42。

- **J0895** L50 authenticate / queryForList / Q / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.authenticate_0895（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_identity_space(?,null,null)"`
  - 调用索引：IdentityDirectory.authenticate:42。

- **J0896** L56 authenticate / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.authenticate_0896（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select o.name,m.role,m.space from membership m join organization o using(space) where m.username=? order by o.created_at"`
  - 调用索引：IdentityDirectory.authenticate:42。

- **J0897** L78 resolveSpace / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.resolveSpace_0897（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select role,enabled from audit_login(?)"`
  - 调用索引：IdentityDirectory.resolveSpace:77。

- **J0898** L83 resolveSpace / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.resolveSpace_0898（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_identity_space(?,null,null)"`
  - 调用索引：IdentityDirectory.resolveSpace:77。

- **J0899** L93 resolveSpace / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.resolveSpace_0899（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select space from audit_identity_space(?,?,?)"`
  - 调用索引：IdentityDirectory.resolveSpace:77。

- **J0900** L113 spaces / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.spaces_0900（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select o.name,m.role,m.space from membership m join organization o using(space) where m.username=? order by o.created_at"`
  - 调用索引：IdentityDirectory.spaces:111。

- **J0901** L118 spaces / queryForList / Q / 直接 Mapper 候选 / TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.spaces_0901（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select username,role from membership where space=? order by username"`
  - 调用索引：IdentityDirectory.spaces:111。

- **J0902** L130 register / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.register_0902（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_register_account(?,?)"`
  - 调用索引：IdentityDirectory.register:125。

- **J0903** L142 createOrganization / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.createOrganization_0903（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into organization(space,name,created_by) values(?,?,?)"`
  - 调用索引：IdentityDirectory.createOrganization:138。

- **J0904** L143 createOrganization / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.createOrganization_0904（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into membership(space,username,role) values(?,?,'MANAGER')"`
  - 调用索引：IdentityDirectory.createOrganization:138。

- **J0905** L158 invite / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.invite_0905（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_account_invitable(?,?)"`
  - 调用索引：IdentityDirectory.invite:151。

- **J0906** L162 invite / update / I / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.invite_0906（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突。
  - SQL 参数：`"insert into invitation(digest,space,recipient,role,expires_at) values(?,?,?,?,now()+interval '24 hours')"`
  - 调用索引：IdentityDirectory.invite:151。

- **J0907** L175 acceptInvitation / queryForList / U / 专项/需核验 / RET, PG, DYN, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.acceptInvitation_0907（清单追踪名，最终以 03 工作卡命名）；select affectData + resultMap；XML 动态组合；保留 PG 语法。
  - SQL 参数：`"update invitation set used_at=now() where digest=? and recipient=? and expires_at>now() and used_at is null " +"returning space,role"`
  - 调用索引：IdentityDirectory.acceptInvitation:171。

- **J0908** L181 acceptInvitation / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.acceptInvitation_0908（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true)"`
  - 调用索引：IdentityDirectory.acceptInvitation:171。

- **J0909** L182 acceptInvitation / update / I / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.acceptInvitation_0909（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into membership(space,username,role) values(?,?,?) on conflict do nothing"`
  - 调用索引：IdentityDirectory.acceptInvitation:171。

- **J0910** L185 acceptInvitation / update / U / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.acceptInvitation_0910（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update invitation set used_at=now() where space=? and recipient=? and used_at is null"`
  - 调用索引：IdentityDirectory.acceptInvitation:171。

- **J0911** L200 removeMember / update / D / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.removeMember_0911（清单追踪名，最终以 03 工作卡命名）；delete int。
  - SQL 参数：`"delete from membership where space=? and username=? and role<>'MANAGER'"`
  - 调用索引：IdentityDirectory.removeMember:194。

- **J0912** L202 removeMember / update / U / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.removeMember_0912（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`"update invitation set used_at=now() where space=? and recipient=? and used_at is null"`
  - 调用索引：IdentityDirectory.removeMember:194。

- **J0913** L214 users / queryForList / Q / 直接 Mapper 候选 / TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.users_0913（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select username,role,enabled from app_user order by username"`
  - 调用索引：IdentityDirectory.users:211。

- **J0914** L224 updateUser / queryForList / Q / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.updateUser_0914（清单追踪名，最终以 03 工作卡命名）；select + resultMap。
  - SQL 参数：`"select space from app_user where username=?"`
  - 调用索引：IdentityDirectory.updateUser:220。

- **J0915** L227 updateUser / queryForList / Q / 专项/需核验 / PG, TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.updateUser_0915（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true)"`
  - 调用索引：IdentityDirectory.updateUser:220。

- **J0916** L228 updateUser / update / U / 直接 Mapper 候选 / TEN, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.updateUser_0916（清单追踪名，最终以 03 工作卡命名）；update int，保留 CAS。
  - SQL 参数：`""" update app_user set enabled=?,role=? where username=? and role<>'ADMIN' and ((space='team' and ?<>'OWNER') or (space<>'team' and ?='OWNER')) """`
  - 调用索引：IdentityDirectory.updateUser:220。

- **J0917** L241 requirePlatformAdmin / queryForObject / Q / 专项/需核验 / PG, ERR/断言, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 IdentityDirectoryMapper.requirePlatformAdmin_0917（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select audit_platform_admin(?)"`
  - 调用索引：IdentityDirectory.users:211 → IdentityDirectory.requirePlatformAdmin:240；IdentityDirectory.updateUser:220 → IdentityDirectory.requirePlatformAdmin:240。

- **J0918** L245 event / update / I / 专项/需核验 / PG, TEN, TX上游/待核
  - 边界/方案：沿索引核对上游 Spring 事务或单语句系统入口；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.event_0918（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)"`
  - 调用索引：IdentityDirectory.register:125 → IdentityDirectory.event:244；IdentityDirectory.createOrganization:138 → IdentityDirectory.event:244；IdentityDirectory.invite:151 → IdentityDirectory.event:244；IdentityDirectory.acceptInvitation:171 → IdentityDirectory.event:244。

- **J0919** L250 inTx / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.inTx_0919（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.actor',?,true)"`
  - 调用索引：IdentityDirectory.authenticate:42 → IdentityDirectory.inTx:248；IdentityDirectory.spaces:111 → IdentityDirectory.inTx:248；IdentityDirectory.register:125 → IdentityDirectory.inTx:248；IdentityDirectory.createOrganization:138 → IdentityDirectory.inTx:248。

- **J0920** L251 inTx / queryForList / Q / 专项/需核验 / PG, TEN, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；SQL 有 space/tenant 证据，仍验 scoped connection；拟 IdentityDirectoryMapper.inTx_0920（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select set_config('audit.tenant',?,true)"`
  - 调用索引：IdentityDirectory.authenticate:42 → IdentityDirectory.inTx:248；IdentityDirectory.spaces:111 → IdentityDirectory.inTx:248；IdentityDirectory.register:125 → IdentityDirectory.inTx:248；IdentityDirectory.createOrganization:138 → IdentityDirectory.inTx:248。

## identity-service / InternalIdentityController

源码：`services/identity-service/src/main/java/com/example/freightaudit/identity/web/InternalIdentityController.java`

- **J0921** L149 idempotent / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalIdentityMapper.idempotent_0921（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select request_digest,response::text as response from identity_idempotency where idem_key=?"`
  - 调用索引：InternalIdentityController.idempotent:142。

- **J0922** L156 idempotent / update / I / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalIdentityMapper.idempotent_0922（清单追踪名，最终以 03 工作卡命名）；insert，保留行数/冲突；保留 PG 语法。
  - SQL 参数：`"insert into identity_idempotency(idem_key,request_digest,response) values(?,?,?::jsonb)"`
  - 调用索引：InternalIdentityController.idempotent:142。

- **J0923** L161 idempotent / queryForList / Q / 专项/需核验 / PG, ERR/断言, TX局部
  - 边界/方案：本方法含 scope；须核验闭包内位置；未检出显式租户词；检查 RLS-only、函数/系统入口或动态 SQL，不表示无隔离；拟 InternalIdentityMapper.idempotent_0923（清单追踪名，最终以 03 工作卡命名）；select + resultMap；保留 PG 语法。
  - SQL 参数：`"select request_digest,response::text as response from identity_idempotency where idem_key=?"`
  - 调用索引：InternalIdentityController.idempotent:142。

## SQL 生成辅助方法

- `legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java:471 caseSql`：

```java
caseSql(){
        return """
            select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
             c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
             c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
             coalesce(c.claim_amount,s.recoverable,0) as claim,
             coalesce(c.currency,s.currency) as currency,
             d.accepted,d.rejected,d.reference as decision_reference,
             coalesce(p.paid,0) as paid
            from dispute_case c
            left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
            left join carrier_decision d on d.space=c.space and d.case_id=c.id
            left join lateral (select sum(e.amount) as paid from refund_entry e
               where e.space=c.space and e.case_id=c.id) p on true
            """;
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java:223 obligationSql`：

```java
obligationSql(String filter){
        return """
            input_lines as (
             select c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s
              and exists(select 1 from input_charge ic where ic.space=c.space
               and ic.charge_revision_id=c.id and ic.input_revision_id=?)
            ), history as (
             select distinct on (c.charge_line_id)
              c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s and c.line_kind='ORIGINAL'
             order by c.charge_line_id,c.revision desc
            )
            select * from input_lines
            union all
            select h.* from history h
            where not exists(select 1 from input_lines i where i.charge_line_id=h.charge_line_id)
            order by statement_number,external_line_id
            """.formatted(filter,filter);
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java:271 assessmentSql`：

```java
assessmentSql(String filter){
        return """
            with targets as materialized (
             select c.id from charge_revision c where c.space=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.charge_revision_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java:290 assessmentByExpectedSql`：

```java
assessmentByExpectedSql(String filter){
        return """
            with targets as materialized (
             select e.id from expected_charge e where e.space=? and e.run_id=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.expected_charge_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java:364 adjustmentSql`：

```java
adjustmentSql(String filter){
        return """
            select a.id,a.state,a.kind,a.shipment_id,a.currency,a.reference_statement,a.reference_line,
             a.reason,a.target_revision_id,a.source_revision_id,a.resolved_by,a.resolved_at,
             s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount,
             s.fee_code as source_fee,s.original_tracking,sl.external_line_id as source_line,
             sst.statement_number as source_statement,
             t.charge_line_id as target_line_id,t.original_amount as target_amount,t.fee_code as target_fee,
             tl.external_line_id as target_line,tst.statement_number as target_statement,
             p.id as proposed_revision_id,p.charge_line_id as proposed_line_id,p.original_amount as proposed_amount,
             p.fee_code as proposed_fee,pl.external_line_id as proposed_line,pst.statement_number as proposed_statement
            from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
            join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id
            left join charge_revision t on t.space=a.space and t.id=a.target_revision_id
            left join charge_line tl on tl.space=t.space and tl.id=t.charge_line_id
            left join carrier_statement tst on tst.space=tl.space and tst.id=tl.statement_id
            left join lateral (
             select rc.id,rc.charge_line_id,rc.original_amount,rc.fee_code,rc.shipment_id
             from charge_line rl
             join carrier_statement rst on rst.space=rl.space and rst.id=rl.statement_id
             join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL'
             where rl.space=a.space and rst.carrier=sst.carrier
              and rl.external_line_id=a.reference_line
              and rst.statement_number=coalesce(a.reference_statement,sst.statement_number)
              and rc.shipment_id is not null
             order by rc.revision desc limit 1
            ) p on true
            left join charge_line pl on pl.space=a.space and pl.id=p.charge_line_id
            left join carrier_statement pst on pst.space=pl.space and pst.id=pl.statement_id
            where a.space=? and a.state in ('PENDING','CONFIRMED','REJECTED') and (%s)
            order by sst.statement_number,sl.external_line_id
            """.formatted(filter);
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java:1124 marks`：

```java
marks(int count){return String.join(",",Collections.nCopies(count,"?"));}
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java:223 obligationSql`：

```java
obligationSql(String filter){
        return """
            input_lines as (
             select c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s
              and exists(select 1 from input_charge ic where ic.space=c.space
               and ic.charge_revision_id=c.id and ic.input_revision_id=?)
            ), history as (
             select distinct on (c.charge_line_id)
              c.charge_line_id,c.id as charge_revision_id,c.shipment_id,c.fee_code,c.line_kind,
              c.original_amount,c.currency,c.original_tracking,c.revision,
              l.external_line_id,st.statement_number,st.carrier,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id %s and c.line_kind='ORIGINAL'
             order by c.charge_line_id,c.revision desc
            )
            select * from input_lines
            union all
            select h.* from history h
            where not exists(select 1 from input_lines i where i.charge_line_id=h.charge_line_id)
            order by statement_number,external_line_id
            """.formatted(filter,filter);
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java:271 assessmentSql`：

```java
assessmentSql(String filter){
        return """
            with targets as materialized (
             select c.id from charge_revision c where c.space=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.charge_revision_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java:290 assessmentByExpectedSql`：

```java
assessmentByExpectedSql(String filter){
        return """
            with targets as materialized (
             select e.id from expected_charge e where e.space=? and e.run_id=? and (%s)
            )
            select a.id,a.charge_revision_id,a.expected_charge_id,a.calculation_state,a.quality,a.conclusion,
             a.eligibility,a.currency,a.net_billed,a.difference,e.fee_code as expected_fee,
             c.shipment_id as charge_shipment,c.fee_code as charge_fee
            from targets t
            cross join lateral (
             select x.* from charge_assessment x
             where x.space=? and x.run_id=? and x.expected_charge_id=t.id offset 0
            ) a
            left join expected_charge e on e.space=a.space and e.id=a.expected_charge_id
            left join charge_revision c on c.space=a.space and c.id=a.charge_revision_id
            order by a.id
            """.formatted(filter);
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java:364 adjustmentSql`：

```java
adjustmentSql(String filter){
        return """
            select a.id,a.state,a.kind,a.shipment_id,a.currency,a.reference_statement,a.reference_line,
             a.reason,a.target_revision_id,a.source_revision_id,a.resolved_by,a.resolved_at,
             s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount,
             s.fee_code as source_fee,s.original_tracking,sl.external_line_id as source_line,
             sst.statement_number as source_statement,
             t.charge_line_id as target_line_id,t.original_amount as target_amount,t.fee_code as target_fee,
             tl.external_line_id as target_line,tst.statement_number as target_statement,
             p.id as proposed_revision_id,p.charge_line_id as proposed_line_id,p.original_amount as proposed_amount,
             p.fee_code as proposed_fee,pl.external_line_id as proposed_line,pst.statement_number as proposed_statement
            from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
            join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id
            left join charge_revision t on t.space=a.space and t.id=a.target_revision_id
            left join charge_line tl on tl.space=t.space and tl.id=t.charge_line_id
            left join carrier_statement tst on tst.space=tl.space and tst.id=tl.statement_id
            left join lateral (
             select rc.id,rc.charge_line_id,rc.original_amount,rc.fee_code,rc.shipment_id
             from charge_line rl
             join carrier_statement rst on rst.space=rl.space and rst.id=rl.statement_id
             join charge_revision rc on rc.space=rl.space and rc.charge_line_id=rl.id and rc.line_kind='ORIGINAL'
             where rl.space=a.space and rst.carrier=sst.carrier
              and rl.external_line_id=a.reference_line
              and rst.statement_number=coalesce(a.reference_statement,sst.statement_number)
              and rc.shipment_id is not null
             order by rc.revision desc limit 1
            ) p on true
            left join charge_line pl on pl.space=a.space and pl.id=p.charge_line_id
            left join carrier_statement pst on pst.space=pl.space and pst.id=pl.statement_id
            where a.space=? and a.state in ('PENDING','CONFIRMED','REJECTED') and (%s)
            order by sst.statement_number,sl.external_line_id
            """.formatted(filter);
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/reconciliation/ParcelRelationRepository.java:1122 marks`：

```java
marks(int count){return String.join(",",Collections.nCopies(count,"?"));}
```

## 复核补充：不计入 SQL 位置的低层能力与动态定义

- TenantDataSource.rawConnection/getConnection/scoped 与 TenantDatabaseConfiguration：连接设施；初始化 set_config 的 PreparedStatement 已在清单。AuditApplicationService.databaseReachable 的 raw health select 1 计入；角色 DDL 单独归基础设施。
- AuditStore.jdbc() 的转发调用已按调用位置计入；非 SQL getter 不另计。TypeHandler、ResultSet getter、SQLException 分类、PreparedStatement 参数设置及 callback 本身不另计。
- QueueRepository.query 构造动态 SQL（两套）；DocumentTaskRepository.sum(sql, args) 的 SQL 由 quota 调用方给出；CaseRepository 的 CASE_SQL 或 caseSql()（按各模块实际定义）。以下附实际源代码位置/片段，引用变量不能被 Mapper 执行任意字符串。

- `legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java:110`：

```java
    private void quota(TenantContext tenant,long size){
        int saved=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')",
            Integer.class,tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw new IllegalStateException("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=sum("select coalesce(sum(byte_size),0) from source_document where space=?",tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw new IllegalStateException("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=jdbc.queryForObject("select audit_source_document_bytes()",Long.class);
        if(total+size>MAX_INSTANCE_BYTES)throw new IllegalStateException("平台原件已达 10 GiB 上限，请稍后重试");
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java:119`：

```java
    private long sum(String sql,Object... args){
        Number value=jdbc.queryForObject(sql,Number.class,args);
        return value==null?0:value.longValue();
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java:471`：

```java
    private String caseSql(){
        return """
            select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
             c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
             c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
             coalesce(c.claim_amount,s.recoverable,0) as claim,
             coalesce(c.currency,s.currency) as currency,
             d.accepted,d.rejected,d.reference as decision_reference,
             coalesce(p.paid,0) as paid
            from dispute_case c
            left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
            left join carrier_decision d on d.space=c.space and d.case_id=c.id
            left join lateral (select sum(e.amount) as paid from refund_entry e
               where e.space=c.space and e.case_id=c.id) p on true
            """;
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/ingestion/QueueRepository.java:23`：

```java
    private Query query(TenantContext tenant,UUID run,Map<String,String> filters){
        if(!"COMPLETED".equals(jdbc.queryForObject("select status from audit_run where id=? and space=?",String.class,run,tenant.tenant())))throw new IllegalStateException("任务尚未发布");
        String today=LocalDate.now(clock).toString();
        List<Object> args=new ArrayList<>(List.of(tenant.tenant(),run,tenant.tenant(),today,today));
        String sql="""
            with source as (
              select s.*,c.version,c.status as case_state,
                (k.case_id is not null or coalesce(c.status='DISPUTE_SENT',false)) as sent
              from shipment_result s left join dispute_case c on c.space=s.space and c.run_id=s.run_id and c.tracking_id=s.tracking_id
              left join claim_registration k on k.space=? and k.fingerprint=s.claim_fingerprint
              where s.run_id=? and s.space=?
            ), flags as (
              select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                case when sent then '已登记' when queue_date='' then '待核实'
                  when queue_date::date+30 < ?::date then '已过期'
                  when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
              from source
            ), items as (
              select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                case when sent then '已登记提交' when case_state is not null then '复核中'
                  when eligible then '待复核' else status end as review_state
              from flags
            ) select * from items where true
            """;
        StringBuilder out=new StringBuilder(sql);
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
```

- `legacy-host/src/main/java/com/example/freightaudit/ingestion/QueueRepository.java:27`：

```java
        String sql="""
            with source as (
              select s.*,c.version,c.status as case_state,
                (k.case_id is not null or coalesce(c.status='DISPUTE_SENT',false)) as sent
              from shipment_result s left join dispute_case c on c.space=s.space and c.run_id=s.run_id and c.tracking_id=s.tracking_id
              left join claim_registration k on k.space=? and k.fingerprint=s.claim_fingerprint
              where s.run_id=? and s.space=?
            ), flags as (
              select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                case when sent then '已登记' when queue_date='' then '待核实'
                  when queue_date::date+30 < ?::date then '已过期'
                  when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
              from source
            ), items as (
              select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                case when sent then '已登记提交' when case_state is not null then '复核中'
                  when eligible then '待复核' else status end as review_state
              from flags
            ) select * from items where true
            """;
        StringBuilder out=new StringBuilder(sql);
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
        if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
        return new Query(out.toString(),args);
    }
```

- `legacy-host/src/main/java/com/example/freightaudit/ingestion/QueueRepository.java:79`：

```java
        String sql="with picked as materialized (select run_id,tracking_id,queue_invoice,urgency,eligible,sent,bulk,version,review_state from ("+q.sql()+") filtered order by tracking_id"+paging+") select s.queue_body::text as doc,p.* from picked p cross join lateral (select queue_body from shipment_result where run_id=p.run_id and tracking_id=p.tracking_id limit 1) s order by p.tracking_id";
        return jdbc.query(sql,(rs,index)->{
            var r=object(parse(rs.getString("doc")));
            r.put("invoice",rs.getString("queue_invoice")).put("urgency",rs.getString("urgency"));
            for(String flag:List.of("eligible","sent","bulk"))r.put(flag,rs.getBoolean(flag));
            r.put("revision",Objects.toString(rs.getObject("version"),"-1"));
            r.put("state",zh.label(rs.getString("review_state"))).put("channelName",zh.label(s(r,"channel")));
            r.put("reasons",String.join("、",com.example.freightaudit.Json.rows(r.path("findings")).stream().map(f->zh.label(s(f,"code"))).toList()));
            return (JsonNode)r;
        },args.toArray());
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/QueueRepository.java:23`：

```java
    private Query query(TenantContext tenant,UUID run,Map<String,String> filters){
        if(!"COMPLETED".equals(jdbc.queryForObject("select status from audit_run where id=? and space=?",String.class,run,tenant.tenant())))throw new IllegalStateException("任务尚未发布");
        String today=LocalDate.now(clock).toString();
        List<Object> args=new ArrayList<>(List.of(run,tenant.tenant(),today,today));
        // G3：audit 不读 dispute。案件状态/登记标记由宿主组合（C5）叠加，此处只输出本域快照。
        String sql="""
            with source as (
              select s.*,null::int as version,null::varchar as case_state,false as sent
              from shipment_result s
              where s.run_id=? and s.space=?
            ), flags as (
              select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                case when sent then '已登记' when queue_date='' then '待核实'
                  when queue_date::date+30 < ?::date then '已过期'
                  when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
              from source
            ), items as (
              select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                case when sent then '已登记提交' when case_state is not null then '复核中'
                  when eligible then '待复核' else status end as review_state
              from flags
            ) select * from items where true
            """;
        StringBuilder out=new StringBuilder(sql);
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
        if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/QueueRepository.java:28`：

```java
        String sql="""
            with source as (
              select s.*,null::int as version,null::varchar as case_state,false as sent
              from shipment_result s
              where s.run_id=? and s.space=?
            ), flags as (
              select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                case when sent then '已登记' when queue_date='' then '待核实'
                  when queue_date::date+30 < ?::date then '已过期'
                  when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
              from source
            ), items as (
              select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                case when sent then '已登记提交' when case_state is not null then '复核中'
                  when eligible then '待复核' else status end as review_state
              from flags
            ) select * from items where true
            """;
        StringBuilder out=new StringBuilder(sql);
        for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
            String value=filters.getOrDefault(key,"");
            if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
            if(value.isBlank())continue;
            switch(key){
                case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                case "from","to" -> {try{LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                case "reason" -> {
                    out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                    out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                }
                case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
            }
        }
        if("pending".equals(filters.get("scope")))out.append(" and eligible");
        if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
        return new Query(out.toString(),args);
    }
```

- `services/audit-service/src/main/java/com/example/freightaudit/audit/ingestion/QueueRepository.java:78`：

```java
        String sql="with picked as materialized (select run_id,tracking_id,queue_invoice,urgency,eligible,sent,bulk,version,review_state from ("+q.sql()+") filtered order by tracking_id"+paging+") select s.queue_body::text as doc,p.* from picked p cross join lateral (select queue_body from shipment_result where run_id=p.run_id and tracking_id=p.tracking_id limit 1) s order by p.tracking_id";
        return jdbc.query(sql,(rs,index)->{
            var r=object(parse(rs.getString("doc")));
            r.put("invoice",rs.getString("queue_invoice")).put("urgency",rs.getString("urgency"));
            for(String flag:List.of("eligible","sent","bulk"))r.put(flag,rs.getBoolean(flag));
            r.put("revision",Objects.toString(rs.getObject("version"),"-1"));
            r.put("state",zh.label(rs.getString("review_state"))).put("channelName",zh.label(s(r,"channel")));
            r.put("reasons",String.join("、",com.example.freightaudit.audit.Json.rows(r.path("findings")).stream().map(f->zh.label(s(f,"code"))).toList()));
            return (JsonNode)r;
        },args.toArray());
    }
```

- `services/dispute-service/src/main/java/com/example/freightaudit/dispute/domain/CaseRepository.java:33`：

```java
    private static final String CASE_SQL="""
        select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
         c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
         c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
         c.origin,c.space,c.draft is not null as drafted,
         coalesce(c.claim_amount,c.requested_amount,0) as claim,
         coalesce(c.currency,c.requested_currency) as currency,
         d.accepted,d.rejected,d.reference as decision_reference,
         coalesce(p.paid,0) as paid
        from dispute_case c
        left join carrier_decision d on d.space=c.space and d.case_id=c.id
        left join lateral (select sum(e.amount) as paid from refund_entry e
           where e.space=c.space and e.case_id=c.id) p on true
        """;

```

- `services/document-service/src/main/java/com/example/freightaudit/document/domain/DocumentRepository.java:132`：

```java
    private void quota(TenantContext tenant,long size){
        int saved=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')",
            Integer.class,tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw DocumentApiException.fileLimit("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=jdbc.queryForObject("select coalesce(sum(byte_size),0) from source_document where space=?",Long.class,tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw DocumentApiException.fileLimit("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=jdbc.queryForObject("select instance_document_bytes()",Long.class);
        if(total+size>MAX_INSTANCE_BYTES)throw DocumentApiException.fileLimit("平台原件已达 10 GiB 上限，请稍后重试");
    }
```
