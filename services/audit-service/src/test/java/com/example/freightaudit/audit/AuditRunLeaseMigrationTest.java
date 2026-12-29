package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationDispatchRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationOutboxRepository;
import com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper;
import com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RunMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.IdentityDirectory;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantAccess;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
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
 * P4-B / P4-02：领取（单语句 UPDATE RETURNING）、租约续期/接管、旧 token CAS 归零、
 * 调度领取互斥与 claim 视野对齐。真实 PG + 非 owner 运行账号，双 owner 竞争。
 */
class AuditRunLeaseMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p4b_run_lease");
    static final String RUNTIME_ROLE="audit_p4b_runtime";
    static final String RUNTIME_PASSWORD="p4b-only";
    static final String IMPLEMENTATION="parcel-relations-1";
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
    SqlSessionTemplate template;
    TenantTransactions tx;
    ParcelRelationRepository relations;
    ReconciliationDispatchRepository dispatch;
    ReconciliationOutboxRepository outbox;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(4);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        var jdbc=new JdbcTemplate(scoped);
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        var access=new TenantAccess(new IdentityDirectory("",AuditTestSupport.SECRET,1000){
            @Override public Decision resolve(String actor,String kind,String spaceId,String role,String action){
                return new Decision(actor,spaceId,role,null,1);
            }
        });
        relations=new ParcelRelationRepository(jdbc,tx,template.getMapper(RelationQueryMapper.class),
            template.getMapper(SourceFactMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        dispatch=new ReconciliationDispatchRepository(jdbc,tx,access,relations,
            template.getMapper(DispatchMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        outbox=new ReconciliationOutboxRepository(tx,template.getMapper(OutboxMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    record Seeded(UUID dataset,UUID input,UUID run){}

    Seeded seed(String space){
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"rel","PARCEL","a".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
            values(?,?,?,'UPS','C-1','CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'alice')
            """,input,space,dataset);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID run=tx.write(tenant,()->{
            UUID created=relations.startRun(tenant,dataset,input,"alice",LocalDate.parse("2026-12-29"),
                "b".repeat(64),IMPLEMENTATION,0,"RECALCULATE");
            relations.freezeRunInput(tenant,created);
            return created;
        });
        return new Seeded(dataset,input,run);
    }

    @Test void claimIsFencedByTokenOwnerAndLease(){
        String space=space("lease");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        Map<String,Object> first=relations.claim(tenant,seeded.run(),"owner-aaa1",60,"RECALCULATE");
        assertNotNull(first);
        assertEquals(1L,((Number)first.get("token")).longValue());
        assertEquals(0,((Number)first.get("offset")).intValue());
        assertEquals(0,((Number)first.get("total")).intValue());
        assertEquals("RECALCULATE",first.get("requestKind"));
        assertNotNull(first.get("manifestDigest"),"manifest 摘要必须与租约同语句返回");
        assertEquals("RUNNING",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals("owner-aaa1",admin.queryForObject("select lease_owner from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertTrue(admin.queryForObject("select lease_expires_at>clock_timestamp()+interval '30 seconds' from audit_run where space=? and id=?",
            Boolean.class,space,seeded.run()),"租约必须按请求秒数续期");

        assertNull(relations.claim(tenant,seeded.run(),"owner-bbb2",60,"RESUME"),"有效租约内其他执行者不得领取");
        var locked=tx.write(tenant,()->relations.lockRun(tenant,seeded.run()));
        assertEquals(1L,((Number)locked.get("fencing_token")).longValue());
        assertEquals(true,locked.get("lease_valid"));
        assertEquals("RUNNING",locked.get("status"));

        admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where space=? and id=?",
            space,seeded.run());
        var second=relations.claim(tenant,seeded.run(),"owner-bbb2",60,"RESUME");
        assertNotNull(second,"过期租约必须可被新执行者接管");
        assertEquals(2L,((Number)second.get("token")).longValue());
        assertEquals("RESUME",second.get("requestKind"));
        assertEquals("owner-bbb2",admin.queryForObject("select lease_owner from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals(0,admin.update("""
            update audit_run set chunk_offset=0 where space=? and id=? and status='RUNNING'
             and fencing_token=? and lease_owner=?
            """,space,seeded.run(),1L,"owner-aaa1"),"旧 token/owner 的写入必须 CAS 归零");
        assertEquals(1,admin.update("""
            update audit_run set chunk_offset=0 where space=? and id=? and status='RUNNING'
             and fencing_token=? and lease_owner=?
            """,space,seeded.run(),2L,"owner-bbb2"));
        assertThrows(EmptyResultDataAccessException.class,
            ()->tx.write(tenant,()->relations.lockRun(tenant,UUID.randomUUID())));
        TenantContext stranger=new TenantContext("eve",space("lease-other"),"LOGISTICS");
        assertNull(relations.claim(stranger,seeded.run(),"owner-ccc3",60,"RESUME"),"跨租户不可见即视为不存在");
    }

    @Test void dispatchClaimIsExclusiveAndOnlyVisibleToOwner(){
        String space=space("dispatch-claim");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID id=dispatch.request(tenant,seeded.run(),"RECALCULATE");
        var claimedByFirst=dispatch.claim("worker-aaaa");
        assertNotNull(claimedByFirst);
        assertEquals(id,claimedByFirst.get("id"));
        assertEquals(space,claimedByFirst.get("space"));
        assertNull(dispatch.claim("worker-bbbb"),"同一时刻只允许一个调度领取");
        var visible=dispatch.claimed(space,id,"worker-aaaa");
        assertNotNull(visible);
        assertEquals(seeded.run(),visible.get("run_id"));
        assertEquals(seeded.input(),visible.get("input_revision_id"));
        assertEquals("CLAIMED",visible.get("state"));
        assertNull(dispatch.claimed(space,id,"worker-bbbb"),"非领取者读取必须零行");
        TenantContext stranger=new TenantContext("eve",space("dispatch-other"),"LOGISTICS");
        assertNull(dispatch.claimed(stranger.space(),id,"worker-aaaa"),"跨租户空间为零行");

        assertEquals(1L,((Number)visible.get("attempts")).longValue(),"领取一次 attempts 必须递增一次");
        assertEquals("DEAD",dispatch.finish(space,id,"worker-aaaa",false,"EXECUTION_REJECTED","测试终止"));
        assertEquals("FAILED",admin.queryForObject("select status from audit_run where space=? and id=?",String.class,space,seeded.run()));
    }

    @Test void claimedRunExtendsDispatchHorizonToConfiguredLease(){
        String space=space("horizon");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID id=dispatch.request(tenant,seeded.run(),"RECALCULATE");
        assertNotNull(dispatch.claim("worker-aaaa"));
        assertEquals(true,admin.queryForObject("""
            select claim_until>clock_timestamp()+interval '400 seconds' from reconciliation_dispatch where space=? and id=?
            """,Boolean.class,space,id),"调度领取初始视野为函数内固定 600 秒");
        Map<String,Object> claim=relations.claim(tenant,seeded.run(),"owner-ddd4",30,"RECALCULATE");
        assertNotNull(claim);
        assertEquals(true,admin.queryForObject("""
            select claim_until>clock_timestamp()+interval '20 seconds' from reconciliation_dispatch where space=? and id=?
            """,Boolean.class,space,id),"run 领取后调度视野必须覆盖本次租约");
        assertEquals(true,admin.queryForObject("""
            select claim_until<clock_timestamp()+interval '120 seconds' from reconciliation_dispatch where space=? and id=?
            """,Boolean.class,space,id),"30 秒租约必须把视野从固定 600 秒收窄");
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
