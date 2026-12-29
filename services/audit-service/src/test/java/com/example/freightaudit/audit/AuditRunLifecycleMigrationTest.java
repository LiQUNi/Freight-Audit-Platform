package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import com.example.freightaudit.audit.ingestion.mapper.ImportMapper;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationDispatchRepository;
import com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper;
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
import io.micrometer.observation.ObservationRegistry;
import java.time.LocalDate;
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
 * P4-A / P4-01：run 创建唯一性、输入闭包冻结与校验、调度提交（dispatch INSERT + outbox 触发器同事务）
 * 迁 MyBatis 后与原 JDBC 语义等价；真实 PG + 非 owner 运行账号验证行锁、CAS、RLS 与事务原子性。
 */
class AuditRunLifecycleMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p4a_run_lifecycle");
    static final String RUNTIME_ROLE="audit_p4a_runtime";
    static final String RUNTIME_PASSWORD="p4a-only";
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
    AuditStore store;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);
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
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        dispatch=new ReconciliationDispatchRepository(jdbc,tx,access,relations,
            template.getMapper(DispatchMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        store=new AuditStore(jdbc,ObservationRegistry.create(),template.getMapper(AuditQueryMapper.class),
            template.getMapper(ImportMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    record Seeded(UUID dataset,UUID input){}

    Seeded seed(String space){
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"rel","PARCEL","a".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
            values(?,?,?,'UPS','C-1','CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'alice')
            """,input,space,dataset);
        return new Seeded(dataset,input);
    }

    UUID start(TenantContext tenant,Seeded seeded,String digest){
        return tx.write(tenant,()->relations.startRun(tenant,seeded.dataset(),seeded.input(),"alice",
            LocalDate.parse("2026-12-29"),digest,IMPLEMENTATION,0,"RECALCULATE"));
    }

    @Test void startRunKeepsSingleActiveRunAndRejectsDifferentDigest(){
        String space=space("runs"),other=space("runs-other");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID run=start(tenant,seeded,"a".repeat(64));
        assertEquals(run,tx.read(tenant,()->relations.activeRun(tenant,seeded.input())));
        assertEquals(run,tx.read(tenant,()->relations.latestRun(tenant,seeded.input())));
        assertEquals(0,tx.read(tenant,()->relations.shipmentCount(tenant,seeded.input())));
        assertEquals(run,start(tenant,seeded,"a".repeat(64)),"同摘要重复提交必须复用同一 active run");
        var conflict=assertThrows(java.util.ConcurrentModificationException.class,
            ()->start(tenant,seeded,"b".repeat(64)));
        assertEquals("已有不同输入摘要或实现版本的复算任务，请完成或取消后重试",conflict.getMessage());
        assertEquals(1,admin.queryForObject("select count(*) from audit_run where space=? and input_revision_id=?",
            Integer.class,space,seeded.input()),"唯一 active run 约束必须保持");
        assertEquals("QUEUED",admin.queryForObject("select status from audit_run where space=? and id=?",String.class,space,run));
        assertEquals("alice",admin.queryForObject("select request_actor from audit_run where space=? and id=?",String.class,space,run));
        assertEquals("RECALCULATE",admin.queryForObject("select request_kind from audit_run where space=? and id=?",String.class,space,run));
        assertEquals(0,admin.queryForObject("select total_units from audit_run where space=? and id=?",Integer.class,space,run));

        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertNull(tx.read(stranger,()->relations.activeRun(stranger,seeded.input())));
        assertNull(tx.read(stranger,()->relations.run(stranger,run)));
        assertNull(tx.read(stranger,()->relations.latestRun(stranger,seeded.input())));
        assertThrows(EmptyResultDataAccessException.class,
            ()->tx.write(stranger,()->{relations.lockInput(stranger,seeded.input());return null;}));
        assertThrows(EmptyResultDataAccessException.class,
            ()->tx.write(stranger,()->{relations.lockRun(stranger,run);return null;}),"跨租户行锁读取必须零行");
    }

    @Test void freezeAndVerifyInputClosureAreIdempotentAndDetectDuplicates(){
        String space=space("closure");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID run=start(tenant,seeded,"c".repeat(64));
        tx.write(tenant,()->{relations.freezeRunInput(tenant,run);return null;});
        String frozen=admin.queryForObject("select input_manifest::text from audit_run where space=? and id=?",String.class,space,run);
        assertNotNull(frozen);
        assertEquals("1",admin.queryForObject("select input_manifest->>'version' from audit_run where space=? and id=?",
            String.class,space,run));
        tx.write(tenant,()->{relations.freezeRunInput(tenant,run);return null;});
        assertEquals(frozen,admin.queryForObject("select input_manifest::text from audit_run where space=? and id=?",String.class,space,run),
            "同清单重复冻结必须幂等");
        assertDoesNotThrow(()->tx.write(tenant,()->{relations.verifyRunInput(tenant,run);return null;}));
        assertEquals("c".repeat(64),tx.read(tenant,()->relations.run(tenant,run)).get("input_digest"));

        // 同一收费行重复计价：verifyRunInput 必须在发布前拒绝。
        UUID statement=UUID.randomUUID(),line=UUID.randomUUID(),revision=UUID.randomUUID();
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?)",
            statement,space,"UPS","ST-1");
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            line,space,statement,"L-1");
        admin.update("""
            insert into charge_revision(id,space,charge_line_id,line_kind,fee_code,original_amount)
            values(?,?,?,'ORIGINAL','FREIGHT',120.00)
            """,revision,space,line);
        for(int i=0;i<2;i++)admin.update("""
            insert into charge_assessment(id,space,run_id,charge_revision_id,difference,currency,
             calculation_state,quality,eligibility) values(?,?,?,?,25.00,'CNY','RATED','VALID','ELIGIBLE')
            """,UUID.randomUUID(),space,run,revision);
        var duplicated=assertThrows(IllegalStateException.class,
            ()->tx.write(tenant,()->{relations.verifyRunInput(tenant,run);return null;}));
        assertTrue(duplicated.getMessage().contains("重复计价"),duplicated.getMessage());
    }

    @Test void dispatchRequestIsIdempotentAndWritesOutboxWithDispatchInOneTransaction(){
        String space=space("dispatch");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID run=start(tenant,seeded,"c".repeat(64));
        tx.write(tenant,()->{relations.freezeRunInput(tenant,run);return null;});
        UUID id=dispatch.request(tenant,run,"RECALCULATE");
        assertNotNull(id);
        assertEquals("QUEUED",admin.queryForObject("select status from audit_run where space=? and id=?",String.class,space,run));
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where space=? and run_id=?",
            Integer.class,space,run));
        assertEquals(1,admin.queryForObject("select generation from reconciliation_dispatch where space=? and id=?",
            Integer.class,space,id));
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_outbox where space=? and dispatch_id=?",
            Integer.class,space,id),"outbox 行必须由同事务触发器创建");
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='RECONCILIATION_DISPATCH_REQUESTED'
             and resource_id=?
            """,Integer.class,space,run.toString()));
        assertEquals(id,dispatch.request(tenant,run,"RECALCULATE"),"同 run 重复请求必须复用 READY 调度");
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where space=? and run_id=?",
            Integer.class,space,run));

        // 失败路径整事务回滚：既有调度置 DEAD 后以非法 trigger_kind 重新提交，检查约束失败且不残留行。
        admin.update("update reconciliation_dispatch set state='DEAD',last_error_code='TEST' where space=? and id=?",space,id);
        long before=admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Long.class,space);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
            ()->dispatch.request(tenant,run,"BOGUS_KIND"));
        assertEquals(before,admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Long.class,space),
            "调度插入失败不得残留行");
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_outbox where space=?",Integer.class,space),
            "outbox 数量与调度行一致，回滚后不增加");
        assertEquals(id,admin.queryForObject("select id from reconciliation_dispatch where space=? and run_id=?",
            UUID.class,space,run));
    }

    @Test void requireRunUsesVerifiedTenantAndKeepsZeroRowSemantics(){
        String space=space("require"),other=space("require-other");
        var seeded=seed(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID run=start(tenant,seeded,"c".repeat(64));
        tx.read(tenant,()->{store.requireRun(run);return null;});
        assertThrows(EmptyResultDataAccessException.class,
            ()->tx.read(new TenantContext("eve",other,"LOGISTICS"),()->{store.requireRun(run);return null;}),
            "跨租户 run 必须 404");
        IdentityContext.clear();
        assertThrows(com.example.freightaudit.audit.security.AccessDeniedException.class,()->store.requireRun(run),
            "缺少已验证身份时不得回退到请求参数");
        assertThrows(EmptyResultDataAccessException.class,
            ()->tx.read(tenant,()->{store.requireRun(UUID.randomUUID());return null;}));
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
