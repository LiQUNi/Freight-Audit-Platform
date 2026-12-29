package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.contract.CandidateEvidence;
import com.example.freightaudit.audit.contract.ContractRepository;
import com.example.freightaudit.audit.contract.ContractTerms;
import com.example.freightaudit.audit.contract.TariffAttachmentStore;
import com.example.freightaudit.audit.contract.mapper.ContractVersionQueryMapper;
import com.example.freightaudit.audit.contract.mapper.ContractWriteMapper;
import com.example.freightaudit.audit.contract.mapper.TariffAttachmentMapper;
import com.example.freightaudit.audit.document.DocumentEventInbox;
import com.example.freightaudit.audit.document.mapper.DocumentInboxMapper;
import com.example.freightaudit.audit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.BillCandidateMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.security.AccessDeniedException;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P3-A / P3-01、P3-02：合同状态机、附件归属/映射守卫、文档事件收件箱、账单候选与关系查询
 * 迁 MyBatis 后与原 JDBC 语句逐项等价；真实 PG + 非 owner 运行账号验证行锁、状态 CAS、
 * 证据/费率一致性、inbox 幂等与 409、零行 404 与跨租户 RLS 拒绝。
 */
class AuditSourceFactMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p3a_source_facts");
    static final String RUNTIME_ROLE="audit_p3a_runtime";
    static final String RUNTIME_PASSWORD="p3a-only";
    static final String EVENT_SECRET="document-event-secret-0123456789";
    static{PG.start();}

    @BeforeAll static void migrateAndProvision() throws Exception {
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()).load().migrate();
        try(var connection=java.sql.DriverManager.getConnection(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
                var statement=connection.createStatement()){
            statement.execute("create role "+RUNTIME_ROLE+" login password '"+RUNTIME_PASSWORD+"' nosuperuser nobypassrls");
            statement.execute("grant usage on schema public to "+RUNTIME_ROLE);
            statement.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
            statement.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
            statement.execute("grant execute on all functions in schema public to "+RUNTIME_ROLE);
        }
    }
    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    JdbcTemplate admin;
    HikariDataSource raw;
    TenantTransactions tx;
    ContractRepository contracts;
    TariffAttachmentStore attachments;
    DocumentEventInbox inbox;
    BillCandidateRepository bills;
    ParcelRelationRepository relations;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        contracts=new ContractRepository(tx,template.getMapper(ContractVersionQueryMapper.class),
            template.getMapper(ContractWriteMapper.class),template.getMapper(TariffAttachmentMapper.class),
            new CandidateEvidence(null));
        attachments=new TariffAttachmentStore(tx,template.getMapper(TariffAttachmentMapper.class));
        inbox=new DocumentEventInbox(tx,template.getMapper(DocumentInboxMapper.class),EVENT_SECRET);
        bills=new BillCandidateRepository(tx,template.getMapper(BillCandidateMapper.class));
        relations=new ParcelRelationRepository(new JdbcTemplate(scoped),tx,
            template.getMapper(RelationQueryMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    /* ---------- 合同状态机：锁、CAS、证据与重叠发布 ---------- */

    @Test void contractLifecycleLocksCasEvidenceAndOverlapMatchBaseline(){
        String space=space("contract"),other=space("contract-other");
        TenantContext author=new TenantContext("alice",space,"LOGISTICS");
        TenantContext reviewer=new TenantContext("bob",space,"REVIEWER");
        TenantContext adminRole=new TenantContext("carol",space,"ADMIN");

        UUID draftId=UUID.randomUUID();
        var terms=terms("C-1",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),null,4500);
        contracts.draft(author,draftId,terms,Json.write(terms.toJson()));
        assertEquals("DRAFT",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,draftId));
        assertEquals(1,admin.queryForObject("select revision_no from tariff_version where space=? and id=?",Integer.class,space,draftId));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='TARIFF_DRAFT' and resource_id=?",Integer.class,space,draftId.toString()));

        // 角色拒绝与候选缺失/FAILED 保持原错误语义（404 零行，非法状态 400）
        assertThrows(AccessDeniedException.class,()->contracts.draft(reviewer,UUID.randomUUID(),terms,Json.write(terms.toJson())));
        UUID missing=UUID.randomUUID();
        var withMissing=terms("C-2",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),missing,4500);
        assertThrows(EmptyResultDataAccessException.class,()->contracts.draft(author,UUID.randomUUID(),withMissing,Json.write(withMissing.toJson())));
        UUID failed=UUID.randomUUID();
        seedCandidate(space,failed,"FAILED","PDF","b".repeat(64));
        var withFailed=terms("C-2",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),failed,4500);
        assertThrows(EmptyResultDataAccessException.class,()->contracts.draft(author,UUID.randomUUID(),withFailed,Json.write(withFailed.toJson())));

        // 修订：旧版本 REVISED，新版本 revision_no+1 并保留 supersedes_id 与差异审计
        var revisedTerms=terms("C-1",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),null,4600);
        UUID revised=contracts.revise(author,draftId,revisedTerms);
        assertEquals("REVISED",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,draftId));
        assertEquals(2,admin.queryForObject("select revision_no from tariff_version where space=? and id=?",Integer.class,space,revised));
        assertEquals(draftId,admin.queryForObject("select supersedes_id from tariff_version where space=? and id=?",UUID.class,space,revised));
        var revisionEvent=admin.queryForMap("select detail::text as detail from audit_event where space=? and action='TARIFF_REVISION' and resource_id=?",space,revised.toString());
        assertTrue(revisionEvent.get("detail").toString().contains("firstCents"));
        assertThrows(IllegalArgumentException.class,()->contracts.revise(author,draftId,revisedTerms));
        var wrongContract=terms("C-9",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),null,4600);
        assertThrows(IllegalArgumentException.class,()->contracts.revise(author,revised,wrongContract));

        // 送审/退回/复核状态机与 CAS
        contracts.submit(author,revised);
        assertEquals("IN_REVIEW",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,revised));
        assertThrows(IllegalArgumentException.class,()->contracts.submit(author,revised));
        assertThrows(IllegalArgumentException.class,()->contracts.returnToDraft(reviewer,revised,"短"));
        contracts.returnToDraft(reviewer,revised,"请补充附件依据");
        var returned=admin.queryForMap("select status,returned_by,return_reason from tariff_version where space=? and id=?",space,revised);
        assertEquals("RETURNED",returned.get("status"));
        assertEquals("bob",returned.get("returned_by"));
        assertEquals("请补充附件依据",returned.get("return_reason"));
        contracts.submit(author,revised);
        contracts.approve(reviewer,revised);
        assertEquals("bob",admin.queryForObject("select reviewed_by from tariff_version where space=? and id=?",String.class,space,revised));
        assertNotNull(admin.queryForObject("select reviewed_at from tariff_version where space=? and id=?",java.sql.Timestamp.class,space,revised));
        assertThrows(java.util.ConcurrentModificationException.class,()->contracts.approve(reviewer,revised),"重复复核必须 CAS 失败");
        contracts.publish(adminRole,revised);
        assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,revised));
        assertEquals("carol",admin.queryForObject("select published_by from tariff_version where space=? and id=?",String.class,space,revised));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='TARIFF_PUBLISH' and resource_id=?",Integer.class,space,revised.toString()));
        assertThrows(IllegalArgumentException.class,()->contracts.publish(adminRole,revised));

        // 重叠生效区间发布失败；撤回后可发布
        UUID overlap=UUID.randomUUID();
        var overlapTerms=terms("C-1",LocalDate.parse("2026-06-01"),LocalDate.parse("2027-05-31"),null,4500);
        contracts.draft(author,overlap,overlapTerms,Json.write(overlapTerms.toJson()));
        contracts.submit(author,overlap);
        contracts.approve(reviewer,overlap);
        var blocked=assertThrows(IllegalArgumentException.class,()->contracts.publish(adminRole,overlap));
        assertEquals("发布失败：已有重叠生效日期的已发布版本，请先撤回旧版本",blocked.getMessage());
        contracts.withdraw(adminRole,revised);
        assertEquals("WITHDRAWN",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,revised));
        assertThrows(IllegalArgumentException.class,()->contracts.withdraw(adminRole,revised));
        contracts.publish(adminRole,overlap);
        assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,overlap));

        // 证据复核门槛：candidate READY 触发 evidence_required，无匹配快照拒绝，补录后通过
        UUID candidate=UUID.randomUUID();
        seedCandidate(space,candidate,"READY","PDF","c".repeat(64));
        UUID evidenceId=UUID.randomUUID();
        var evidenceTerms=terms("C-EVID",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),candidate,4500);
        contracts.draft(author,evidenceId,evidenceTerms,Json.write(evidenceTerms.toJson()));
        assertTrue(admin.queryForObject("select evidence_required from tariff_version where space=? and id=?",Boolean.class,space,evidenceId));
        contracts.submit(author,evidenceId);
        var missingEvidence=assertThrows(IllegalArgumentException.class,()->contracts.approve(reviewer,evidenceId));
        assertEquals("请先完成当前合同全部字段的证据复核",missingEvidence.getMessage());
        String items="["+String.join(",",java.util.Collections.nCopies(11,"{}"))+"]";
        admin.update("""
            insert into tariff_field_review(id,space,version_id,candidate_id,terms_snapshot,source_hash,items,reviewer,source_kind)
            select ?,?,?,?,v.terms,? ,?::jsonb,?,'PDF' from tariff_version v where v.space=? and v.id=?
            """,UUID.randomUUID(),space,evidenceId,candidate,"c".repeat(64),items,"bob",space,evidenceId);
        contracts.approve(reviewer,evidenceId);
        contracts.publish(adminRole,evidenceId);

        // 跨租户不可见：显式租户条件 + RLS
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertTrue(contracts.list(stranger).isEmpty());
        assertThrows(IllegalArgumentException.class,()->contracts.submit(stranger,overlap));
        assertThrows(AccessDeniedException.class,()->contracts.withdraw(stranger,overlap));
        TenantContext strangerAdmin=new TenantContext("eve",other,"ADMIN");
        assertThrows(IllegalArgumentException.class,()->contracts.withdraw(strangerAdmin,overlap));
    }

    /* ---------- 附件归属/映射守卫 ---------- */

    @Test void attachmentOwnershipAndRateConsistencyMatchBaseline(){
        String space=space("attach"),other=space("attach-other");
        TenantContext author=new TenantContext("alice",space,"LOGISTICS");
        TenantContext reviewer=new TenantContext("bob",space,"REVIEWER");
        TenantContext adminRole=new TenantContext("carol",space,"ADMIN");
        UUID version=UUID.randomUUID();
        var terms=terms("C-ATT",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),null,4500);
        contracts.draft(author,version,terms,Json.write(terms.toJson()));

        assertTrue(attachments.attachments(author,version).isEmpty());
        assertNull(attachments.attachmentForContent(author,version,"a".repeat(64)));
        UUID attachment=UUID.randomUUID();
        String sha="a".repeat(64);
        assertEquals(attachment,attachments.attach(author,version,attachment,sha));
        assertEquals(attachment,attachments.attach(author,version,UUID.randomUUID(),sha),"同内容收敛到既有附件");
        assertEquals(1,admin.queryForObject("select count(*) from tariff_version_attachment where space=? and version_id=?",Integer.class,space,version));
        assertEquals(attachment,attachments.attachmentForContent(author,version,sha));
        assertEquals(Json.write(admin.queryForList("""
            select attachment_id,content_sha256,created_at from tariff_version_attachment
            where space=? and version_id=? order by created_at,attachment_id
            """,space,version)),Json.write(attachments.attachments(author,version)));
        var versionRow=attachments.version(author,attachment);
        assertEquals(version,(UUID)versionRow.get("version_id"));
        assertEquals("DRAFT",versionRow.get("status"));
        assertEquals(Json.write(admin.queryForMap("""
            select l.version_id,l.content_sha256,v.status,v.terms::text as terms
            from tariff_version_attachment l join tariff_version v on v.space=l.space and v.id=l.version_id
            where l.space=? and l.attachment_id=?
            """,space,attachment)),Json.write(versionRow));
        assertEquals(Json.write(admin.queryForMap("select id,status from tariff_version where space=? and id=?",space,version)),
            Json.write(attachments.status(author,version)));
        assertThrows(IllegalArgumentException.class,()->attachments.attach(author,version,UUID.randomUUID(),"short"));
        assertThrows(IllegalArgumentException.class,()->attachments.recordMapping(author,attachment,"bogus",1,2,1,"1",1));
        assertThrows(IllegalArgumentException.class,()->attachments.recordMapping(author,attachment,"divisor",0,2,1,"1",5000));

        // 附件存在但未确认栏目：复核拒绝
        contracts.submit(author,version);
        var blocked=assertThrows(IllegalArgumentException.class,()->contracts.approve(reviewer,version));
        assertTrue(blocked.getMessage().contains("请先在费率附件中确认栏目"),blocked.getMessage());

        // 写入/覆盖/清除映射与数据库触发器守卫
        attachments.recordMapping(author,attachment,"divisor",1,2,1,"5000",5000);
        attachments.recordMapping(author,attachment,"divisor",2,3,2,"5,000",5000);
        assertEquals(1,admin.queryForObject("select count(*) from tariff_rate_mapping where space=? and attachment_id=? and field='divisor'",Integer.class,space,attachment));
        assertEquals("2",admin.queryForObject("select sheet_index::text from tariff_rate_mapping where space=? and attachment_id=? and field='divisor'",String.class,space,attachment));
        attachments.recordMapping(author,attachment,"firstGrams",1,2,1,"500",500);
        attachments.recordMapping(author,attachment,"firstCents",1,2,1,"4500",4500);
        attachments.recordMapping(author,attachment,"stepGrams",1,2,1,"500",500);
        attachments.recordMapping(author,attachment,"stepCents",1,2,1,"1200",1200);
        attachments.recordMapping(author,attachment,"peakBps",1,2,1,"0",0);
        assertEquals(6,attachments.mappings(author,attachment).size());
        attachments.clear(author,attachment,"peakBps");
        assertEquals(5,attachments.mappings(author,attachment).size());
        attachments.recordMapping(author,attachment,"peakBps",1,2,1,"0",0);
        assertEquals(Json.write(admin.queryForList("""
            select field,sheet_index,row_no,col_no,raw_text,value_text,confirmed_by,created_at
            from tariff_rate_mapping where space=? and attachment_id=? order by field
            """,space,attachment)),Json.write(attachments.mappings(author,attachment)));

        // 冲突：合同参数不一致 / 多附件确认值不一致
        attachments.recordMapping(author,attachment,"stepCents",1,2,1,"1300",1300);
        var conflict=assertThrows(IllegalArgumentException.class,()->contracts.approve(reviewer,version));
        assertTrue(conflict.getMessage().contains("附件费率与合同参数冲突"),conflict.getMessage());
        attachments.recordMapping(author,attachment,"stepCents",1,2,1,"1200",1200);
        UUID second=UUID.randomUUID();
        attachments.attach(author,version,second,"b".repeat(64));
        attachments.recordMapping(author,second,"stepCents",1,2,1,"1300",1300);
        var disagree=assertThrows(IllegalArgumentException.class,()->contracts.approve(reviewer,version));
        assertTrue(disagree.getMessage().contains("不同附件对续重价格（分）的确认值不一致"),disagree.getMessage());
        attachments.clear(author,second,"stepCents");
        contracts.approve(reviewer,version);
        contracts.publish(adminRole,version);

        // 发布后映射/附件只读
        assertThrows(AccessDeniedException.class,()->attachments.recordMapping(author,attachment,"divisor",1,2,1,"5000",5000));
        assertThrows(AccessDeniedException.class,()->attachments.clear(author,attachment,"divisor"));
        assertThrows(AccessDeniedException.class,()->attachments.attach(author,version,UUID.randomUUID(),"c".repeat(64)));
        assertEquals(6,admin.queryForObject("select count(*) from tariff_rate_mapping where space=? and attachment_id=?",Integer.class,space,attachment));

        // 零行与跨租户语义
        assertThrows(EmptyResultDataAccessException.class,()->attachments.status(author,UUID.randomUUID()));
        assertThrows(EmptyResultDataAccessException.class,()->attachments.version(author,UUID.randomUUID()));
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertTrue(attachments.attachments(stranger,version).isEmpty());
        assertNull(attachments.attachmentForContent(stranger,version,sha));
        assertThrows(EmptyResultDataAccessException.class,()->attachments.version(stranger,attachment));
        assertThrows(EmptyResultDataAccessException.class,()->attachments.status(stranger,version));
    }

    /* ---------- 文档事件收件箱 ---------- */

    @Test void documentInboxDedupProjectionAndRollback(){
        String space=space("inbox"),other=space("inbox-other");
        String candidate=UUID.randomUUID().toString(),extraction=UUID.randomUUID().toString(),source=UUID.randomUUID().toString();
        String body=event(UUID.randomUUID().toString(),space,candidate,extraction,source,"d".repeat(64),"CONTRACT",null);
        assertEquals("CONSUMED",inbox.receive(body.getBytes(StandardCharsets.UTF_8),hmac(body)).get("status"));
        assertEquals(1,admin.queryForObject("select count(*) from audit_document_event_inbox where space=?",Integer.class,space));
        assertEquals("READY",admin.queryForObject("select parse_status from tariff_candidate_ref where space=? and id=?",String.class,space,UUID.fromString(candidate)));

        assertEquals("DUPLICATE",inbox.receive(body.getBytes(StandardCharsets.UTF_8),hmac(body)).get("status"));
        String different=event(Json.parse(body).path("eventId").asText(),space,candidate,UUID.randomUUID().toString(),source,"e".repeat(64),"CONTRACT",null);
        var conflict=assertThrows(AuditApiException.class,()->inbox.receive(different.getBytes(StandardCharsets.UTF_8),hmac(different)));
        assertEquals(409,conflict.status());
        assertEquals("DUPLICATE_REQUEST",conflict.code());
        assertEquals("d".repeat(64),admin.queryForObject("select source_hash from tariff_candidate_ref where space=? and id=?",String.class,space,UUID.fromString(candidate)));

        // 同 eventId 跨空间不可见 → DUPLICATE_EVENT（保留显式 space 条件）
        String crossSpace=event(Json.parse(body).path("eventId").asText(),other,candidate,extraction,source,"d".repeat(64),"CONTRACT",null);
        var hidden=assertThrows(AuditApiException.class,()->inbox.receive(crossSpace.getBytes(StandardCharsets.UTF_8),hmac(crossSpace)));
        assertEquals(409,hidden.status());
        assertEquals("DUPLICATE_EVENT",hidden.code());

        IdentityContext.with(space,"alice","LOGISTICS",()->{
            assertTrue(inbox.delivered(space,candidate));
            assertEquals(candidate,inbox.sourceCandidate(space,source));
            return null;
        });
        IdentityContext.with(other,"eve","LOGISTICS",()->{
            assertFalse(inbox.delivered(other,candidate),"跨租户候选不可见");
            assertNull(inbox.sourceCandidate(other,source));
            return null;
        });
        var badSignature=assertThrows(AuditApiException.class,()->inbox.receive(body.getBytes(StandardCharsets.UTF_8),"0".repeat(64)));
        assertEquals(401,badSignature.status());

        // 账单事件投影：创建 READY 复核快照；重复候选不再新建
        String billCandidate=UUID.randomUUID().toString(),task=UUID.randomUUID().toString(),billSource=UUID.randomUUID().toString();
        String billBody=event(UUID.randomUUID().toString(),space,billCandidate,UUID.randomUUID().toString(),billSource,"f".repeat(64),"BILL",
            Map.of("carrier","UPS","contract","C-BILL","statement","ST-1","taskId",task,"actor","document"));
        assertEquals("CONSUMED",inbox.receive(billBody.getBytes(StandardCharsets.UTF_8),hmac(billBody)).get("status"));
        var bill=admin.queryForMap("select status,carrier,contract_number,statement_number,source_kind,task_id,candidate_id,source_document_id,filled_by from bill_review where space=? and candidate_id=?",space,UUID.fromString(billCandidate));
        assertEquals("READY",bill.get("status"));
        assertEquals("UPS",bill.get("carrier"));
        assertEquals(UUID.fromString(task),bill.get("task_id"));
        assertEquals(UUID.fromString(billSource),bill.get("source_document_id"));
        assertEquals("BILL",admin.queryForObject("select purpose from tariff_candidate_ref where space=? and id=?",String.class,space,UUID.fromString(billCandidate)));
        String repeatBill=event(UUID.randomUUID().toString(),space,billCandidate,UUID.randomUUID().toString(),billSource,"f".repeat(64),"BILL",
            Map.of("carrier","UPS","contract","C-BILL","statement","ST-1","taskId",task,"actor","document"));
        assertEquals("CONSUMED",inbox.receive(repeatBill.getBytes(StandardCharsets.UTF_8),hmac(repeatBill)).get("status"));
        assertEquals(1,admin.queryForObject("select count(*) from bill_review where space=? and candidate_id=?",Integer.class,space,UUID.fromString(billCandidate)));

        // 投影校验失败：整事务回滚，inbox/候选引用不残留
        long before=admin.queryForObject("select count(*) from audit_document_event_inbox where space=?",Long.class,space);
        String badCandidate=UUID.randomUUID().toString();
        String badBill=event(UUID.randomUUID().toString(),space,badCandidate,UUID.randomUUID().toString(),UUID.randomUUID().toString(),
            "1".repeat(64),"BILL",Map.of("carrier","","contract","C","statement","ST","taskId",UUID.randomUUID().toString()));
        var invalid=assertThrows(AuditApiException.class,()->inbox.receive(badBill.getBytes(StandardCharsets.UTF_8),hmac(badBill)));
        assertEquals(400,invalid.status());
        assertEquals(before,admin.queryForObject("select count(*) from audit_document_event_inbox where space=?",Long.class,space));
        assertEquals(0,admin.queryForObject("select count(*) from tariff_candidate_ref where space=? and id=?",Integer.class,space,UUID.fromString(badCandidate)));
    }

    /* ---------- 账单候选 ---------- */

    @Test void billCandidatePersistenceMatchesJdbc(){
        String space=space("bill"),other=space("bill-other");
        TenantContext author=new TenantContext("alice",space,"LOGISTICS");
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),source=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"d","PARCEL","a".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
            values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'alice')
            """,input,space,dataset,"UPS","C-1");

        List<BillCandidateRepository.Line> lines=List.of(
            new BillCandidateRepository.Line(1,"EXT-1","1z-1","1Z-1","BASE","ORIGINAL","",500,4500,null,"[]","人工录入依据说明"),
            new BillCandidateRepository.Line(2,"EXT-2","1z-1","1Z-1","ADJUSTMENT","SUPPLEMENT","EXT-1",500,1200,3,"[{\"id\":\"a1\"}]","补收说明说明"));
        UUID bill=bills.statementCandidate(author,source,"UPS","C-1","ST-1","SHEET",lines);
        var stored=admin.queryForMap("select status,task_id,candidate_id,source_document_id,source_kind,carrier,contract_number,statement_number,filled_by from bill_review where space=? and id=?",space,bill);
        assertEquals("READY",stored.get("status"));
        assertEquals("SHEET",stored.get("source_kind"));
        assertEquals("alice",stored.get("filled_by"));
        assertEquals(2,admin.queryForObject("select count(*) from bill_review_line where space=? and bill_id=?",Integer.class,space,bill));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='BILL_STATEMENT_READY' and resource_id=?",Integer.class,space,bill.toString()));

        assertEquals(Json.write(admin.queryForList("""
            select b.id,b.carrier,b.contract_number,b.statement_number,b.source_kind,b.status,b.candidate_id,
             b.filled_by,b.filled_at,b.confirmed_at,b.input_revision_id,
             (select count(*) from bill_review_line l where l.space=b.space and l.bill_id=b.id) as line_count
            from bill_review b where b.space=? order by b.filled_at desc,b.id
            """,space)),Json.write(bills.list(author)));
        assertNull(bills.byTask(author,UUID.randomUUID()));
        assertNull(bills.bySource(author,UUID.randomUUID()));
        UUID task=UUID.randomUUID();
        admin.update("update bill_review set task_id=? where space=? and id=?",task,space,bill);
        assertEquals(Json.write(admin.queryForMap("""
            select id,status,carrier,contract_number,statement_number,candidate_id from bill_review
            where space=? and task_id=?
            """,space,task)),Json.write(bills.byTask(author,task)));
        assertEquals(Json.write(admin.queryForMap("""
            select id,status,carrier,contract_number,statement_number,source_kind from bill_review
            where space=? and source_document_id=? order by filled_at limit 1
            """,space,source)),Json.write(bills.bySource(author,source)));

        assertEquals(Json.write(admin.queryForMap("""
            select space,id,candidate_id,task_id,source_document_id,source_kind,carrier,contract_number,
             statement_number,status,filled_by,filled_at,confirmed_by,confirmed_at,input_revision_id
            from bill_review where space=? and id=?
            """,space,bill)),Json.write(bills.header(author,bill,false)));
        var detail=bills.detail(author,bill);
        assertEquals(Json.write(admin.queryForList("""
            select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,
             billed_grams,amount_cents,source_page,anchors::text as anchors,note
            from bill_review_line where space=? and bill_id=? order by line_number
            """,space,bill)),Json.write(detail.get("lines")));
        var records=IdentityContext.with(space,"alice","LOGISTICS",()->bills.lines(author,bill));
        var expectedLines=admin.query("""
            select line_number,external_line_id,tracking_raw,tracking_normalized,fee_code,line_kind,reference_line,
             billed_grams,amount_cents,source_page,anchors::text as anchors,note
            from bill_review_line where space=? and bill_id=? order by line_number
            """,(rows,index)->new BillCandidateRepository.Line(rows.getInt("line_number"),rows.getString("external_line_id"),
            rows.getString("tracking_raw"),rows.getString("tracking_normalized"),rows.getString("fee_code"),
            rows.getString("line_kind"),rows.getString("reference_line"),rows.getInt("billed_grams"),
            rows.getInt("amount_cents"),rows.getObject("source_page",Integer.class),rows.getString("anchors"),
            rows.getString("note")),space,bill);
        assertEquals(expectedLines,records,"NULL source_page 与字段映射必须与原 RowMapper 一致");
        assertEquals(2,records.size());
        assertEquals(source,bills.sourceDocument(author,bill));
        assertThrows(EmptyResultDataAccessException.class,()->bills.sourceDocument(author,UUID.randomUUID()));
        UUID noSource=UUID.randomUUID();
        admin.update("""
            insert into bill_review(id,space,source_document_id,source_kind,carrier,contract_number,statement_number,status,filled_by)
            values(?,?,null,'SHEET','UPS','C-1','ST-2','READY','alice')
            """,noSource,space);
        assertNull(bills.sourceDocument(author,noSource),"存在行但无原件引用时返回 null");

        // 改写明细：READY 可替换并写审计；确认后只读
        bills.replaceLines(author,bill,List.of(new BillCandidateRepository.Line(1,"EXT-9","1z-9","1Z-9","BASE","ORIGINAL","",700,4600,2,"[]","替换后的人工依据")));
        assertEquals(1,admin.queryForObject("select count(*) from bill_review_line where space=? and bill_id=?",Integer.class,space,bill));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='BILL_CANDIDATE_LINES' and resource_id=?",Integer.class,space,bill.toString()));
        assertNotNull(tx.write(author,()->bills.header(author,bill)),"行锁读取在写事务内可用");
        tx.write(author,()->{bills.confirmed(author,bill,input);return null;});
        var confirmed=admin.queryForMap("select status,confirmed_by,input_revision_id from bill_review where space=? and id=?",space,bill);
        assertEquals("CONFIRMED",confirmed.get("status"));
        assertEquals("alice",confirmed.get("confirmed_by"));
        assertEquals(input,confirmed.get("input_revision_id"));
        assertThrows(java.util.ConcurrentModificationException.class,()->tx.write(author,()->{bills.confirmed(author,bill,input);return null;}));
        assertThrows(IllegalArgumentException.class,()->bills.replaceLines(author,bill,List.of()));

        assertThrows(EmptyResultDataAccessException.class,()->bills.header(author,UUID.randomUUID()));
        assertThrows(EmptyResultDataAccessException.class,()->bills.header(author,UUID.randomUUID(),false));
        assertThrows(EmptyResultDataAccessException.class,()->bills.detail(author,UUID.randomUUID()));
        assertThrows(EmptyResultDataAccessException.class,()->bills.lines(author,UUID.randomUUID()));
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertTrue(bills.list(stranger).isEmpty());
        assertNull(bills.bySource(stranger,source));
        assertThrows(EmptyResultDataAccessException.class,()->bills.header(stranger,bill,false));
        assertThrows(EmptyResultDataAccessException.class,()->bills.sourceDocument(stranger,bill));
    }

    /* ---------- 关系输入/合同查询 ---------- */

    @Test void relationQueriesMatchJdbcOracleAndKeepZeroRowErrors(){
        String space=space("relation"),other=space("relation-other");
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),run=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"rel","PARCEL","b".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by,published_at)
            values(?,?,?,?,?,'CN-US','STANDARD_PARCEL','CNY','FILE','PUBLISHED',2,'alice',now()-interval '1 hour')
            """,input,space,dataset,"UPS","C-REL");
        admin.update("""
            insert into audit_run(id,space,status,input_revision_id,created_at,completed_count,chunk_offset,total_units,rule_version)
            values(?,?,'COMPLETED',?,now()-interval '10 minutes',5,5,5,'parcel-relations-1')
            """,run,space,input);
        admin.update("update parcel_input_revision set published_run_id=? where space=? and id=?",run,space,input);
        UUID contract1=UUID.randomUUID(),contract2=UUID.randomUUID(),unused=UUID.randomUUID();
        seedPublishedContract(space,contract1,"UPS","C-REL","2026-01-01","2026-06-30");
        seedPublishedContract(space,contract2,"UPS","C-REL","2026-07-01","2026-12-31");
        seedPublishedContract(space,unused,"UPS","C-OTHER","2026-01-01","2026-12-31");
        UUID shipment=UUID.randomUUID(),revision=UUID.randomUUID();
        admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?)",
            shipment,space,"UPS","1Z-REL-1");
        admin.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,
             ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin,tariff_version_id)
            values(?,?,?,?,?,?,?,?,?,?,?,true,'HANDED_OVER','LEGACY',?)
            """,revision,space,input,shipment,"1Z-REL-1","1Z-REL-1",java.sql.Date.valueOf("2026-03-01"),
            500,10,10,10,contract1);

        IdentityContext.with(space,"alice","LOGISTICS",()->{
        assertEquals(Json.write(admin.queryForList("""
            select carrier,contract,count(*) as versions,min(start_date) as from_date,max(end_date) as through_date
            from tariff_version where space=? and status='PUBLISHED'
            group by carrier,contract order by carrier,contract
            """,space)),Json.write(relations.contracts(tenant)));
        var contractRows=relations.contracts(tenant);
        assertEquals(2,contractRows.size());
        assertEquals(2L,((Number)contractRows.stream().filter(row->"C-REL".equals(row.get("contract"))).findFirst().orElseThrow().get("versions")).longValue());
        assertInstanceOf(java.sql.Date.class,contractRows.getFirst().get("from_date"),"日期类型必须保持 java.sql.Date");

        assertEquals(Json.write(admin.queryForList("""
            select id,start_date,end_date,terms::text as terms
            from tariff_version where space=? and carrier=? and contract=? and status='PUBLISHED'
            order by start_date,id
            """,space,"UPS","C-REL")),Json.write(relations.published(tenant,"UPS","C-REL")));
        assertEquals(Json.write(admin.queryForList("""
            select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at,
             i.published_run_id,d.name,d.sha256,r.id as run_id,r.status as run_status,r.completed_count,
             r.chunk_offset,r.total_units,r.error as run_error,r.cancel_requested,
             (select count(*) from parcel_shipment_revision v where v.space=i.space and v.input_revision_id=i.id) as shipments,
             (select count(*) from input_charge c where c.space=i.space and c.input_revision_id=i.id) as charges,
             (select count(*) from charge_assessment a where a.space=i.space and a.run_id=i.published_run_id) as assessments
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join lateral (
             select r.id,r.status,r.completed_count,r.chunk_offset,r.total_units,r.error,r.cancel_requested
             from audit_run r where r.space=i.space and r.input_revision_id=i.id
             order by r.created_at desc,r.id desc limit 1
            ) r on true
            where i.space=? order by i.created_at desc
            """,space)),Json.write(relations.inputs(tenant)));
        assertEquals(Json.write(admin.queryForMap("""
            select i.id,i.dataset_id,i.carrier,i.contract_number,i.status,i.created_at,i.published_at,
             i.version,i.published_run_id,d.name,d.sha256,d.created_by,
             r.id as run_id,r.status as run_status,r.rule_version,r.completed_count,r.created_at as run_created_at,
             r.chunk_offset as run_offset,r.total_units as run_total,r.error as run_error,
             r.cancel_requested as run_cancel_requested,r.fencing_token as run_generation,
             r.lease_owner as run_lease_owner,r.lease_expires_at as run_lease_expires_at,
             r.started_at as run_started_at,r.finished_at as run_finished_at,
             r.input_digest as run_input_digest,r.implementation_id as run_implementation,
             p.completed_count as published_count
            from parcel_input_revision i
            join dataset d on d.space=i.space and d.id=i.dataset_id
            left join audit_run p on p.space=i.space and p.id=i.published_run_id
            left join lateral (
             select r.id,r.status,r.rule_version,r.completed_count,r.created_at,r.chunk_offset,r.total_units,
              r.error,r.cancel_requested,r.fencing_token,r.lease_owner,r.lease_expires_at,r.started_at,
              r.finished_at,r.input_digest,r.implementation_id
             from audit_run r where r.space=i.space and r.input_revision_id=i.id
             order by r.created_at desc,r.id desc limit 1
            ) r on true
            where i.space=? and i.id=?
            """,space,input)),Json.write(relations.input(tenant,input)));
        assertEquals(Json.write(admin.queryForList("""
            select t.id,t.start_date,t.end_date,t.terms::text as terms
            from tariff_version t
            where t.space=? and t.id in (
             select distinct v.tariff_version_id from parcel_shipment_revision v
             where v.space=? and v.input_revision_id=? and v.tariff_version_id is not null)
            order by t.start_date
            """,space,space,input)),Json.write(relations.usedContracts(tenant,input,null)));
        assertEquals(Json.write(relations.usedContracts(tenant,input,null)),Json.write(relations.usedContracts(tenant,input,List.of())));
        assertEquals(Json.write(admin.queryForList("""
            select t.id,t.start_date,t.end_date,t.terms::text as terms from tariff_version t
            where t.space=? and t.id in (?::uuid,?::uuid) order by t.start_date
            """,space,contract1.toString(),unused.toString())),
            Json.write(relations.usedContracts(tenant,input,List.of(contract1.toString(),unused.toString()))));
        assertEquals(Json.write(admin.queryForList("""
            select distinct tariff_version_id::text as id from parcel_shipment_revision
            where space=? and input_revision_id=? and tariff_version_id is not null order by 1
            """,String.class,space,input)),Json.write(relations.usedContractIds(tenant,input)));

        assertThrows(EmptyResultDataAccessException.class,()->relations.input(tenant,UUID.randomUUID()));
        return null;
        });
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        IdentityContext.with(other,"eve","LOGISTICS",()->{
            assertTrue(relations.contracts(stranger).isEmpty());
            assertTrue(relations.published(stranger,"UPS","C-REL").isEmpty());
            assertTrue(relations.inputs(stranger).isEmpty());
            assertTrue(relations.usedContractIds(stranger,input).isEmpty());
            assertTrue(relations.usedContracts(stranger,input,List.of(contract1.toString())).isEmpty());
            assertThrows(EmptyResultDataAccessException.class,()->relations.input(stranger,input));
            return null;
        });
    }

    /* ---------- fixtures ---------- */

    private void seedCandidate(String space,UUID id,String parseStatus,String sourceKind,String hash){
        admin.update("""
            insert into tariff_candidate_ref(space,id,purpose,source_kind,parse_status,source_hash,extraction_version)
            values(?,?,'CONTRACT',?,?,?,'v1')
            """,space,id,sourceKind,parseStatus,hash);
    }
    private void seedPublishedContract(String space,UUID id,String carrier,String contract,String from,String through){
        var terms=terms(contract,LocalDate.parse(from),LocalDate.parse(through),null,4500);
        admin.update("""
            insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,
             status,revision_no,published_at,published_by,submitted_by,reviewed_by)
            values(?,?,?,?,'CN-US','STANDARD_PARCEL','CNY',?,?,5000,?::jsonb,'alice','PUBLISHED',1,now(),'carol','alice','bob')
            """,id,space,carrier,contract,LocalDate.parse(from),LocalDate.parse(through),Json.write(terms.toJson()));
    }
    private static ContractTerms terms(String contract,LocalDate from,LocalDate through,UUID candidate,int firstCents){
        return new ContractTerms("UPS",contract,"CN-US","STANDARD_PARCEL","CNY",from,through,5000,"CM","G",
            500,500,firstCents,1200,false,"",0,0,"WEIGHT_SUBTOTAL","BUNDLED_IN_BASE","STEP_CEIL_HALF_UP",candidate);
    }
    private static String event(String eventId,String space,String candidate,String extraction,String source,
            String sha256,String purpose,Map<String,Object> billContext){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("extractionId",extraction);payload.put("taskId",UUID.randomUUID().toString());
        payload.put("kind","CONTRACT_PDF");payload.put("sourceDocumentId",source);payload.put("sourceSha256",sha256);
        payload.put("parser","pdfbox");payload.put("parserVersion","3.0.6");payload.put("parseStatus","READY");
        payload.put("candidate",Map.of("candidateId",candidate,"sourceKind","PDF","immutable",true));
        payload.put("candidateId",candidate);payload.put("sourceKind","PDF");
        payload.put("purpose",purpose);
        if(billContext!=null){
            payload.put("taskId",billContext.get("taskId"));
            payload.put("actor",billContext.getOrDefault("actor","document"));
            payload.put("context",Map.of("carrier",billContext.get("carrier"),
                "contract",billContext.get("contract"),"statement",billContext.get("statement")));
        }
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",eventId);event.put("eventType","ExtractionReady");event.put("schemaVersion","1.0");
        event.put("producer","document");event.put("occurredAt","2026-12-27T02:00:00Z");
        event.put("aggregateId",extraction);event.put("aggregateVersion",1);event.put("space",space);
        event.put("correlationId",eventId);event.put("causationId",UUID.randomUUID().toString());
        event.put("payload",payload);
        return Json.write(event);
    }
    private static String hmac(String body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(EVENT_SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
