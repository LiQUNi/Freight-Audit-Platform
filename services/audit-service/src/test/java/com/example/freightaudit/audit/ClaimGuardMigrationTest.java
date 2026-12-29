package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.domain.ClaimGuardRepository;
import com.example.freightaudit.audit.domain.ClaimGuardRepository.ClaimRequest;
import com.example.freightaudit.audit.domain.SourceMutationRepository;
import com.example.freightaudit.audit.domain.mapper.ClaimGuardMapper;
import com.example.freightaudit.audit.domain.mapper.SourceMutationMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantScope;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P5-A / P5-01：索赔准入与源事实变动的 Mapper 等价（真实 PG + 非 owner 运行账号 + RLS）。
 * 线性化点仍是“同收费行行锁 + source_claim_guard 唯一约束”，断言以数据库净结果为准。
 */
class ClaimGuardMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p5a_claims");
    static final String RUNTIME_ROLE="audit_p5a_runtime";
    static final String RUNTIME_PASSWORD="p5a-only";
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
    JdbcTemplate jdbc;
    HikariDataSource raw;
    TenantTransactions tx;
    TenantScope scope;
    ClaimGuardRepository claims;
    SourceMutationRepository mutations;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        jdbc=new JdbcTemplate(scoped);
        var manager=new DataSourceTransactionManager(scoped);
        tx=new TenantTransactions(manager,template.getMapper(TenantContextMapper.class));
        scope=new TenantScope(manager,template.getMapper(TenantContextMapper.class));
        claims=new ClaimGuardRepository(template.getMapper(ClaimGuardMapper.class),
            template.getMapper(AuditEventMapper.class),scope,120);
        mutations=new SourceMutationRepository(template.getMapper(SourceMutationMapper.class),
            template.getMapper(AuditEventMapper.class),scope);
    }
    @AfterEach void close(){if(raw!=null)raw.close();}

    record Source(UUID run,UUID line,UUID revision,UUID assessment){}

    Source seed(String space){
        UUID run=UUID.randomUUID(),line=UUID.randomUUID(),revision=UUID.randomUUID(),assessment=UUID.randomUUID();
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        tx.write(tenant,()->{
            jdbc.update("insert into audit_run(id,space,status) values(?,?,'COMPLETED')",run,space);
            return null;
        });
        admin.update("insert into charge_line(id,space,statement_number,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            line,space,"ST-1","L-1");
        admin.update("""
            insert into charge_revision(id,space,charge_line_id,line_kind,fee_code,original_amount)
            values(?,?,?,'ORIGINAL','FREIGHT',120.00)
            """,revision,space,line);
        admin.update("""
            insert into charge_assessment(id,space,run_id,charge_revision_id,difference,currency,
             calculation_state,quality,eligibility) values(?,?,?,?,25.00,'CNY','RATED','VALID','ELIGIBLE')
            """,assessment,space,run,revision);
        return new Source(run,line,revision,assessment);
    }

    ClaimRequest request(String space,Source source,String claimKey,String obligation,Long expectedVersion){
        return new ClaimRequest(claimKey,source.line().toString(),obligation,source.assessment().toString(),
            source.run().toString(),"CNY",new BigDecimal("25.00"),expectedVersion);
    }
    String claimKey(String space,UUID line,String obligation){
        return "sha256:"+com.example.freightaudit.audit.security.EnvelopeVerifier.sha256(
            (space+"|"+line+"|"+obligation).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    static String text(Object value){return value==null?null:String.valueOf(value);}

    @Test void acquireIsPersistedWithEventAndTokenReuse(){
        String space="org:p5a-acq-"+UUID.randomUUID().toString().substring(0,8);
        Source source=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        String key=claimKey(space,source.line(),"EXPECTED");

        var first=claims.acquire(tenant,request(space,source,key,"EXPECTED",null));
        assertEquals("ALLOW",first.get("decision"));
        assertEquals("ACTIVE",first.get("state"));
        assertEquals(1L,((Number)first.get("sourceVersion")).longValue());
        String token=String.valueOf(first.get("guardToken"));
        assertTrue(token.startsWith("g:"),"许可令牌前缀不变："+token);
        assertTrue(Instant.parse(String.valueOf(first.get("expiresAt"))).isAfter(Instant.now()),"过期时间由 ttl 决定");
        assertNull(first.get("boundCaseId"));

        var row=admin.queryForMap("select state,claim_key,guard_token,source_version,bound_case_id,release_reason from source_claim_guard where space=? and charge_line_id=?",
            space,source.line());
        assertEquals("ACTIVE",row.get("state"));
        assertEquals(key,row.get("claim_key"));
        assertEquals(token,row.get("guard_token"));
        assertEquals(1L,((Number)row.get("source_version")).longValue());
        assertNull(row.get("bound_case_id"));
        assertNull(row.get("release_reason"));
        assertTrue(admin.queryForObject("""
            select expires_at between now()+interval '110 seconds' and now()+interval '130 seconds'
            from source_claim_guard where space=? and claim_key=?
            """,Boolean.class,space,key),"ttl 120 秒保持不变");

        var detail=admin.queryForObject("select detail::text from audit_event where space=? and action='CLAIM_ACQUIRED'",
            String.class,space);
        assertTrue(detail.contains(source.line().toString()),detail);
        assertTrue(detail.contains("\"obligation\": \"EXPECTED\""),detail);
        assertTrue(detail.contains("\"sourceVersion\": 1"),detail);
        assertTrue(detail.contains(source.assessment().toString()),detail);
        assertEquals("alice",admin.queryForObject("select actor from audit_event where space=? and action='CLAIM_ACQUIRED'",
            String.class,space));

        var again=claims.acquire(tenant,request(space,source,key,"EXPECTED",1L));
        assertEquals(token,again.get("guardToken"),"同 claimKey 重试必须复用同一许可");
        assertEquals(1,admin.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='CLAIM_RETRIED'",
            Integer.class,space),"重试写独立事件而不重复发放许可");

        String other=claimKey(space,source.line(),"EXPECTED")+"-other";
        var held=assertThrows(AuditApiException.class,()->claims.acquire(tenant,request(space,source,other,"EXPECTED",null)));
        assertEquals(409,held.status());
        assertEquals("CLAIM_HELD",held.code());
        assertEquals(1,admin.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
    }

    @Test void bindAndReleaseKeepStateMachineAndReasonRules(){
        String space="org:p5a-bind-"+UUID.randomUUID().toString().substring(0,8);
        Source source=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        String key=claimKey(space,source.line(),"EXPECTED");
        claims.acquire(tenant,request(space,source,key,"EXPECTED",null));

        UUID caseId=UUID.randomUUID(),allocation=UUID.randomUUID();
        var bound=claims.bind(tenant,key,caseId,allocation);
        assertEquals("BOUND",bound.get("state"));
        assertEquals(caseId.toString(),bound.get("boundCaseId"));
        var row=admin.queryForMap("select state,bound_case_id,bound_allocation_id from source_claim_guard where space=? and claim_key=?",space,key);
        assertEquals("BOUND",row.get("state"));
        assertEquals(caseId,row.get("bound_case_id"));
        assertEquals(allocation,row.get("bound_allocation_id"));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='CLAIM_BOUND'",Integer.class,space));

        assertEquals("BOUND",claims.bind(tenant,key,caseId,null).get("state"),"同案件重复绑定必须幂等");
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='CLAIM_BOUND'",Integer.class,space),
            "幂等绑定不重复写事件");
        var other=assertThrows(AuditApiException.class,()->claims.bind(tenant,key,UUID.randomUUID(),null));
        assertEquals("CLAIM_HELD",other.code());

        var noReason=assertThrows(AuditApiException.class,()->claims.release(tenant,key," "));
        assertEquals(400,noReason.status());
        assertEquals("VALIDATION_FAILED",noReason.code());
        assertEquals("BOUND",admin.queryForObject("select state from source_claim_guard where space=? and claim_key=?",String.class,space,key),
            "缺少原因的释放必须整体回滚");

        var released=claims.release(tenant,key,"案件取消");
        assertEquals("RELEASED",released.get("state"));
        assertNull(released.get("boundCaseId"));
        var after=admin.queryForMap("select state,release_reason,bound_case_id,bound_allocation_id from source_claim_guard where space=? and claim_key=?",space,key);
        assertEquals("RELEASED",after.get("state"));
        assertEquals("案件取消",after.get("release_reason"));
        assertNull(after.get("bound_case_id"));
        assertNull(after.get("bound_allocation_id"));
        String detail=admin.queryForObject("select detail::text from audit_event where space=? and action='CLAIM_RELEASED'",String.class,space);
        assertTrue(detail.contains("\"prior\": \"BOUND\""),detail);

        assertEquals("RELEASED",claims.release(tenant,key,null).get("state"),"重复释放按幂等返回");
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='CLAIM_RELEASED'",Integer.class,space));
    }

    @Test void expiredGuardLetsSourceMutationProceedAndBlocksStaleBind(){
        String space="org:p5a-exp-"+UUID.randomUUID().toString().substring(0,8);
        Source source=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        String key=claimKey(space,source.line(),"EXPECTED");
        String token=String.valueOf(claims.acquire(tenant,request(space,source,key,"EXPECTED",null)).get("guardToken"));
        admin.update("update source_claim_guard set expires_at=now()-interval '1 minute' where space=? and claim_key=?",space,key);

        var created=mutations.addAdjustment(tenant,source.line(),com.example.freightaudit.audit.Json.parse(
            com.example.freightaudit.audit.Json.write(Map.of("sourceRevisionId",source.revision().toString(),"amount","5.00"))));
        assertEquals("PENDING",created.get("state"));
        assertEquals(2L,((Number)created.get("sourceVersion")).longValue());
        assertEquals("EXPIRED",admin.queryForObject("select state from source_claim_guard where space=? and claim_key=?",String.class,space,key),
            "过期只作用于未绑定 ACTIVE");

        var resolved=mutations.resolveAdjustment(tenant,UUID.fromString(String.valueOf(created.get("adjustmentId"))),"CONFIRMED");
        assertEquals("CONFIRMED",resolved.get("state"));
        assertEquals(3L,((Number)resolved.get("sourceVersion")).longValue());
        assertEquals("CONFIRMED",admin.queryForObject("select state from charge_adjustment where space=?",String.class,space));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='ADJUSTMENT_RESOLVED'",Integer.class,space));

        var stale=assertThrows(AuditApiException.class,()->claims.bind(tenant,key,UUID.randomUUID(),null));
        assertEquals("CLAIM_INACTIVE",stale.code());

        var conflict=assertThrows(AuditApiException.class,()->claims.acquire(tenant,request(space,source,key,"EXPECTED",1L)));
        assertEquals("SOURCE_VERSION_CONFLICT",conflict.code());
        assertEquals(3L,((Number)((Map<?,?>)conflict.detail()).get("sourceVersion")).longValue());

        var renewed=claims.acquire(tenant,request(space,source,key,"EXPECTED",3L));
        assertEquals("ACTIVE",renewed.get("state"));
        assertEquals(3L,((Number)renewed.get("sourceVersion")).longValue());
        assertNotEquals(token,renewed.get("guardToken"),"重新取得资格必须换发新令牌");
        assertEquals(renewed.get("guardToken"),admin.queryForObject("select guard_token from source_claim_guard where space=? and claim_key=?",String.class,space,key),
            "新令牌必须落库");
        assertEquals(1,admin.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space),
            "同一义务复用同一 guard 行");
    }

    @Test void sourceMutationEnforcesOwnershipAndActiveGuard(){
        String space="org:p5a-mut-"+UUID.randomUUID().toString().substring(0,8);
        Source source=seed(space);
        UUID foreignLine=UUID.randomUUID(),foreignRevision=UUID.randomUUID();
        admin.update("insert into charge_line(id,space,statement_number,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            foreignLine,space,"ST-2","L-2");
        admin.update("""
            insert into charge_revision(id,space,charge_line_id,line_kind,fee_code,original_amount)
            values(?,?,?,'ORIGINAL','FREIGHT',10.00)
            """,foreignRevision,space,foreignLine);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");

        var foreign=assertThrows(AuditApiException.class,()->mutations.addAdjustment(tenant,source.line(),
            com.example.freightaudit.audit.Json.parse(com.example.freightaudit.audit.Json.write(
                Map.of("sourceRevisionId",foreignRevision.toString(),"amount","5.00")))));
        assertEquals("VALIDATION_FAILED",foreign.code());
        assertEquals(0,admin.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,space));

        String key=claimKey(space,source.line(),"EXPECTED");
        claims.acquire(tenant,request(space,source,key,"EXPECTED",null));
        var blocked=assertThrows(AuditApiException.class,()->mutations.addAdjustment(tenant,source.line(),
            com.example.freightaudit.audit.Json.parse(com.example.freightaudit.audit.Json.write(
                Map.of("sourceRevisionId",source.revision().toString(),"amount","5.00")))));
        assertEquals(409,blocked.status());
        assertEquals("SOURCE_CONFLICT",blocked.code());
        assertEquals(0,admin.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,space));
        assertEquals(1L,admin.queryForObject("select source_version from charge_line where space=? and id=?",Long.class,space,source.line()),
            "被拒绝的源变更不得递增版本");

        var negative=assertThrows(AuditApiException.class,()->mutations.addAdjustment(tenant,source.line(),
            com.example.freightaudit.audit.Json.parse("{\"sourceRevisionId\":\""+source.revision()+"\",\"amount\":\"-1.00\"}")));
        assertEquals("VALIDATION_FAILED",negative.code());
        var scale=assertThrows(AuditApiException.class,()->mutations.addAdjustment(tenant,source.line(),
            com.example.freightaudit.audit.Json.parse("{\"sourceRevisionId\":\""+source.revision()+"\",\"amount\":\"1.001\"}")));
        assertEquals("VALIDATION_FAILED",scale.code());
        var missing=assertThrows(AuditApiException.class,()->mutations.resolveAdjustment(tenant,UUID.randomUUID(),"CONFIRMED"));
        assertEquals("NOT_FOUND",missing.code());
        var badState=assertThrows(AuditApiException.class,()->mutations.resolveAdjustment(tenant,UUID.randomUUID(),"PENDING"));
        assertEquals("VALIDATION_FAILED",badState.code());
    }

    @Test void snapshotsAndEligibilityPagePreserveColumnsAndTenantIsolation(){
        String space="org:p5a-snap-"+UUID.randomUUID().toString().substring(0,8);
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),shipment=UUID.randomUUID();
        UUID statement=UUID.randomUUID(),line=UUID.randomUUID(),revision=UUID.randomUUID();
        UUID assessment=UUID.randomUUID(),run=UUID.randomUUID();
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"p5a","PARCEL","a".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
            values(?,?,?,'UPS','C-1','CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'alice')
            """,input,space,dataset);
        admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?)",
            shipment,space,"UPS","1Z-P5A-1");
        admin.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,
             ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin)
            values(?,?,?,?,?,?,?,?,?,?,?,true,'HANDED_OVER','LEGACY')
            """,UUID.randomUUID(),space,input,shipment,"1Z-P5A-1","1Z-P5A-1",java.sql.Date.valueOf("2026-03-01"),500,10,10,10);
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?)",
            statement,space,"UPS","ST-P5A");
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            line,space,statement,"L-P5A");
        admin.update("""
            insert into charge_revision(id,space,charge_line_id,shipment_id,line_kind,fee_code,original_amount,original_tracking)
            values(?,?,?,?,'ORIGINAL','BASE',120.00,?)
            """,revision,space,line,shipment,"1Z-P5A-1");
        tx.write(tenant,()->{
            jdbc.update("""
                insert into audit_run(id,space,status,input_revision_id,created_at)
                values(?,?,'COMPLETED',?,now()+interval '1 minute')
                """,run,space,input);
            return null;
        });
        admin.update("""
            insert into charge_assessment(id,space,run_id,charge_revision_id,difference,currency,
             calculation_state,quality,eligibility) values(?,?,?,?,25.00,'CNY','RATED','VALID','ELIGIBLE')
            """,assessment,space,run,revision);

        var snapshot=claims.assessmentSnapshot(tenant,assessment);
        assertEquals("1.0",snapshot.get("schemaVersion"));
        assertEquals(assessment.toString(),snapshot.get("assessmentId"));
        assertEquals(run.toString(),snapshot.get("runId"));
        assertEquals("COMPLETED",snapshot.get("runStatus"));
        assertEquals(line.toString(),snapshot.get("chargeLineId"));
        assertEquals("CONFIRMED",snapshot.get("identityStatus"));
        assertEquals(1L,((Number)snapshot.get("sourceVersion")).longValue());
        assertEquals(revision.toString(),snapshot.get("chargeRevisionId"));
        assertEquals("BASE",snapshot.get("feeCode"));
        assertEquals("120.00",snapshot.get("originalAmount"));
        assertEquals("1Z-P5A-1",snapshot.get("originalTracking"));
        assertEquals("1Z-P5A-1",snapshot.get("trackingNormalized"));
        assertEquals("L-P5A",snapshot.get("externalLineId"));
        assertEquals("ST-P5A",snapshot.get("statementNumber"));
        assertEquals("25.00",snapshot.get("difference"));
        assertEquals("CNY",snapshot.get("currency"));
        assertEquals("ELIGIBLE",snapshot.get("eligibility"));
        assertNull(snapshot.get("expectedChargeId"));
        assertEquals("DUPLICATE",snapshot.get("obligationKey"));

        var page=claims.eligibilityPage(tenant,input,0,10);
        assertEquals(input.toString(),page.get("inputRevisionId"));
        @SuppressWarnings("unchecked") var rows=(java.util.List<Map<String,Object>>)page.get("rows");
        assertEquals(1,rows.size());
        assertEquals(assessment.toString(),rows.getFirst().get("assessmentId"));
        assertEquals("BASE",rows.getFirst().get("feeCode"));
        assertEquals("120.00",rows.getFirst().get("originalAmount"));
        assertEquals("ST-P5A",rows.getFirst().get("statementNumber"));
        assertEquals("DUPLICATE",rows.getFirst().get("obligationKey"));
        @SuppressWarnings("unchecked") var offsetRows=(java.util.List<Map<String,Object>>)claims.eligibilityPage(tenant,input,10,10).get("rows");
        assertEquals(0,offsetRows.size(),"分页 offset 语义不变");
        @SuppressWarnings("unchecked") var emptyRows=(java.util.List<Map<String,Object>>)claims.eligibilityPage(tenant,UUID.randomUUID(),0,10).get("rows");
        assertEquals(0,emptyRows.size(),"无 COMPLETED 批次时返回空行而不是报错");

        var missing=assertThrows(AuditApiException.class,()->claims.resultSnapshot(tenant,run,"NOPE"));
        assertEquals("NOT_FOUND",missing.code());

        TenantContext stranger=new TenantContext("mallory","org:p5a-other-"+UUID.randomUUID().toString().substring(0,8),"LOGISTICS");
        var hidden=assertThrows(AuditApiException.class,()->claims.assessmentSnapshot(stranger,assessment));
        assertEquals("NOT_FOUND",hidden.code());
        @SuppressWarnings("unchecked") var isolated=(java.util.List<Map<String,Object>>)claims.eligibilityPage(stranger,input,0,10).get("rows");
        assertEquals(0,isolated.size(),"RLS 下其他租户看不到本租户可建案行");
    }
}
