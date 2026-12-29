package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationDispatchRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationOutboxRepository;
import com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper;
import com.example.freightaudit.audit.reconciliation.mapper.OutboxMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RunMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.AlertRepository;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.IdentityDirectory;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantAccess;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.AlertQueryMapper;
import com.example.freightaudit.audit.security.mapper.AlertWriteMapper;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P4-E / P4-06：Outbox 发布/退避、调度结束收口（DONE/READY/DEAD + 告警 + 事件）与告警状态机。
 * 真实 PG + 非 owner 运行账号；发布失败必须保留重试计数与错误码，结束不得覆盖活跃租约。
 */
class AuditOutboxAlertMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p4e_outbox");
    static final String RUNTIME_ROLE="audit_p4e_runtime";
    static final String RUNTIME_PASSWORD="p4e-only";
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
    TenantTransactions tx;
    ParcelRelationRepository relations;
    ReconciliationDispatchRepository dispatch;
    ReconciliationOutboxRepository outbox;
    AlertRepository alerts;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(4);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        var jdbc=new JdbcTemplate(scoped);
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        var access=new TenantAccess(new IdentityDirectory("",AuditTestSupport.SECRET,1000){
            @Override public Decision resolve(String actor,String kind,String spaceId,String role,String action){
                return new Decision(actor,spaceId,role,null,1);
            }
        });
        relations=new ParcelRelationRepository(jdbc,tx,template.getMapper(RelationQueryMapper.class),
            template.getMapper(SourceFactMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(RatingReadMapper.class),template.getMapper(AuditResultMapper.class),
            template.getMapper(AuditEventMapper.class));
        dispatch=new ReconciliationDispatchRepository(jdbc,tx,access,relations,
            template.getMapper(DispatchMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(AuditEventMapper.class));
        outbox=new ReconciliationOutboxRepository(tx,template.getMapper(OutboxMapper.class));
        alerts=new AlertRepository(new SimpleMeterRegistry(),template.getMapper(AlertQueryMapper.class),
            template.getMapper(AlertWriteMapper.class),template.getMapper(AuditEventMapper.class));
        // 领取队列是全库范围；每个用例先把上一个用例留下的待处理项收口，保证本用例只看到自己的事件。
        for(int i=0;i<50;i++){
            var pending=outbox.claim("drainer-0001");
            if(pending==null)break;
            outbox.published(pending,"drainer-0001",true,null);
        }
        for(int i=0;i<50;i++){
            var claimed=dispatch.claim("drainer-0001");
            if(claimed==null)break;
            dispatch.finish(String.valueOf(claimed.get("space")),(UUID)claimed.get("id"),"drainer-0001",
                false,"DRAINED","用例清理");
        }
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    record Seeded(UUID input,UUID run,UUID dispatch){}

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
                "f".repeat(64),IMPLEMENTATION,0,"RECALCULATE");
            relations.freezeRunInput(tenant,created);
            return created;
        });
        UUID id=dispatch.request(tenant,run,"RECALCULATE");
        return new Seeded(input,run,id);
    }

    @Test void outboxPublishConfirmsAndRetainsFailureAccounting(){
        String space=space("publish");
        var seeded=seed(space);
        var pending=outbox.claim("worker-aaaa");
        assertNotNull(pending);
        assertEquals(space,pending.space());
        assertEquals(seeded.dispatch(),pending.message().dispatchId());
        assertEquals(seeded.run(),pending.message().runId());
        assertEquals(1L,pending.message().generation());
        assertNull(outbox.claim("worker-bbbb"),"同一事件只允许一个发布者");
        outbox.published(pending,"worker-aaaa",true,null);
        assertEquals("SENT",admin.queryForObject("select status from reconciliation_outbox where space=? and event_id=?",
            String.class,space,pending.message().eventId()));
        assertEquals(1,admin.queryForObject("select publish_count from reconciliation_outbox where space=? and event_id=?",
            Integer.class,space,pending.message().eventId()));
        assertEquals(0,admin.queryForObject("select attempts from reconciliation_outbox where space=? and event_id=?",
            Integer.class,space,pending.message().eventId()));
        assertNull(outbox.claim("worker-cccc"),"已发送事件不再领取，且队列中无其他待处理事件");

        // 失败发布：保留 attempts 与错误码，下一次尝试时间退避。
        String retrySpace=space("publish-retry");
        var retrySeed=seed(retrySpace);
        var retry=outbox.claim("worker-aaaa");
        assertNotNull(retry);
        assertEquals(retrySpace,outbox.space(retry.message()));
        outbox.published(retry,"worker-aaaa",false,"TRANSPORT_DOWN");
        assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where space=? and event_id=?",
            String.class,retrySpace,retry.message().eventId()));
        assertEquals("TRANSPORT_DOWN",admin.queryForObject("""
            select last_error_code from reconciliation_outbox where space=? and event_id=?
            """,String.class,retrySpace,retry.message().eventId()));
        assertEquals(true,admin.queryForObject("""
            select next_attempt_at>clock_timestamp() from reconciliation_outbox where space=? and event_id=?
            """,Boolean.class,retrySpace,retry.message().eventId()));
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_outbox where space=? and event_id=?",
            Integer.class,retrySpace,retry.message().eventId()));
        assertEquals(retrySeed.dispatch(),retry.message().dispatchId());
        assertDoesNotThrow(()->outbox.reconcile(Boolean.TRUE));
    }

    @Test void deferIfReadyReturnsMessageToPendingForReadyDispatch(){
        String space=space("defer");
        var seeded=seed(space);
        var pending=outbox.claim("worker-aaaa");
        assertNotNull(pending);
        outbox.deferIfReady(space,pending.message());
        assertEquals("PENDING",admin.queryForObject("select status from reconciliation_outbox where space=? and event_id=?",
            String.class,space,pending.message().eventId()));
        assertEquals("EXECUTION_DEFERRED",admin.queryForObject("""
            select last_error_code from reconciliation_outbox where space=? and event_id=?
            """,String.class,space,pending.message().eventId()));
        assertTrue(admin.queryForObject("""
            select next_attempt_at>=clock_timestamp()+interval '4 seconds' from reconciliation_outbox where space=? and event_id=?
            """,Boolean.class,space,pending.message().eventId()));
        assertEquals("READY",admin.queryForObject("select state from reconciliation_dispatch where space=? and id=?",
            String.class,space,seeded.dispatch()));
    }

    @Test void finishClosesDispatchWithRetryFailAndAlertOnce(){
        String space=space("finish");
        var seeded=seed(space);
        assertNotNull(outbox.claim("worker-aaaa"));
        assertNotNull(dispatch.claim("worker-aaaa"));
        assertEquals("READY",dispatch.finish(space,seeded.dispatch(),"worker-aaaa",true,"EXECUTION_REJECTED","瞬时失败"));
        assertEquals("READY",admin.queryForObject("select state from reconciliation_dispatch where space=? and id=?",
            String.class,space,seeded.dispatch()));
        assertEquals("TRANSIENT_FAILURE",admin.queryForObject("""
            select last_error_code from reconciliation_dispatch where space=? and id=?
            """,String.class,space,seeded.dispatch()));
        assertEquals(1,admin.queryForObject("select attempts from reconciliation_dispatch where space=? and id=?",
            Integer.class,space,seeded.dispatch()));
        assertEquals("QUEUED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals(0,admin.queryForObject("select count(*) from audit_alert where space=?",Integer.class,space),
            "可重试失败不产生告警");

        // attempts 达到 3 后不再重试，转 DEAD + run FAILED + 告警。
        admin.update("update reconciliation_dispatch set available_at=clock_timestamp()-interval '1 second' where space=? and id=?",
            space,seeded.dispatch());
        assertNotNull(dispatch.claim("worker-bbbb"));
        assertEquals("READY",dispatch.finish(space,seeded.dispatch(),"worker-bbbb",true,"EXECUTION_REJECTED","瞬时失败"));
        assertEquals(2,admin.queryForObject("select attempts from reconciliation_dispatch where space=? and id=?",
            Integer.class,space,seeded.dispatch()));
        admin.update("update reconciliation_dispatch set available_at=clock_timestamp()-interval '1 second' where space=? and id=?",
            space,seeded.dispatch());
        assertNotNull(dispatch.claim("worker-cccc"));
        assertEquals("DEAD",dispatch.finish(space,seeded.dispatch(),"worker-cccc",true,"EXECUTION_REJECTED","瞬时失败"),
            "第三次可重试失败必须转 DEAD");
        assertEquals("DEAD",admin.queryForObject("select state from reconciliation_dispatch where space=? and id=?",
            String.class,space,seeded.dispatch()));
        assertEquals("FAILED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals("瞬时失败",admin.queryForObject("""
            select error from audit_run where space=? and id=?
            """,String.class,space,seeded.run()));
        assertEquals(1,admin.queryForObject("""
            select occurrences from audit_alert where space=? and business_id=? and code='RUN_DISPATCH_FAILED'
            """,Integer.class,space,seeded.input().toString()));
        assertEquals(3,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='RECONCILIATION_DISPATCH_FINISHED'
            """,Integer.class,space));
        assertNull(dispatch.finish(space,seeded.dispatch(),"worker-cccc",false,"X","再次结束"),"非 CLAIMED 必须返回 null");
    }

    @Test void alertLifecycleKeepsStateMachineAndEvents(){
        String space=space("alerts");
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID first=tx.write(tenant,()->alerts.raise(tenant,"RECONCILIATION","biz-1","RUN_DISPATCH_FAILED","WARNING",
            "调度失败",Map.of("run","r1")));
        UUID again=tx.write(tenant,()->alerts.raise(tenant,"RECONCILIATION","biz-1","RUN_DISPATCH_FAILED","WARNING",
            "调度失败",Map.of("run","r1")));
        assertEquals(first,again,"未解决告警必须幂等复用同一行");
        assertEquals(2,admin.queryForObject("select occurrences from audit_alert where space=? and id=?",
            Integer.class,space,first));
        assertEquals(2,admin.queryForObject("select count(*) from audit_event where space=? and action='ALERT_RAISED'",
            Integer.class,space));
        assertEquals(1,tx.write(tenant,()->alerts.acknowledge(tenant,first)));
        assertEquals("ACKNOWLEDGED",admin.queryForObject("select state from audit_alert where space=? and id=?",
            String.class,space,first));
        assertEquals(0,tx.write(tenant,()->alerts.acknowledge(tenant,first)),"非 OPEN 不可重复确认");
        assertEquals("alice",admin.queryForObject("select acknowledged_by from audit_alert where space=? and id=?",
            String.class,space,first));
        assertEquals(1,tx.write(tenant,()->alerts.resolve(tenant,first,"已处理")));
        assertEquals("RESOLVED",admin.queryForObject("select state from audit_alert where space=? and id=?",
            String.class,space,first));
        assertEquals("已处理",admin.queryForObject("select detail->>'resolution' from audit_alert where space=? and id=?",
            String.class,space,first));
        assertEquals(0,tx.write(tenant,()->alerts.resolve(tenant,first,"再次解决")));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='ALERT_RESOLVED'",
            Integer.class,space));

        // 业务号前缀解决：系统恢复成功时关闭同类未解决告警。
        tx.write(tenant,()->{alerts.raise(tenant,"RECONCILIATION","biz-2","RUN_DISPATCH_FAILED","WARNING","x",Map.of());return null;});
        tx.write(tenant,()->{alerts.raise(tenant,"RECONCILIATION","biz-2","RUN_OTHER","WARNING","y",Map.of());return null;});
        assertEquals(1,tx.write(tenant,()->alerts.resolveByBusiness(tenant,"biz-2","RUN_DISPATCH")));
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_alert where space=? and business_id='biz-2' and state<>'RESOLVED'
            """,Integer.class,space));
        assertEquals(1,tx.write(tenant,()->alerts.resolveByBusiness(tenant,"biz-2","RUN_")));
        assertEquals(0,admin.queryForObject("""
            select count(*) from audit_alert where space=? and business_id='biz-2' and state<>'RESOLVED'
            """,Integer.class,space));
        assertEquals(0,tx.write(tenant,()->alerts.resolveByBusiness(tenant,"biz-2","RUN_")));
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
