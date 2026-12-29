package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.batch.mapper.AuditBatchMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RunMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P4-D / P4-04、P4-05：完成/发布、取消确认、失败/撤权、启动恢复与旧数据集 run 入口
 * 迁 MyBatis 后错误语义（0 行、404、终态不可回退）与事件写入保持不变。
 */
class AuditRunRecoveryMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p4d_recovery");
    static final String RUNTIME_ROLE="audit_p4d_runtime";
    static final String RUNTIME_PASSWORD="p4d-only";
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

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        var jdbc=new JdbcTemplate(scoped);
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        relations=new ParcelRelationRepository(jdbc,tx,template.getMapper(RelationQueryMapper.class),
            template.getMapper(SourceFactMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(RatingReadMapper.class),template.getMapper(AuditResultMapper.class),
            template.getMapper(AuditEventMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    record Seeded(UUID dataset,UUID input,UUID run){}

    Seeded seed(String space,int totalUnits){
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
                "e".repeat(64),IMPLEMENTATION,totalUnits,"RECALCULATE");
            relations.freezeRunInput(tenant,created);
            return created;
        });
        return new Seeded(dataset,input,run);
    }

    @Test void completePublishesInputOnlyWhenCheckpointAndTotalMatch(){
        String space=space("complete");
        var seeded=seed(space,0);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var claim=relations.claim(tenant,seeded.run(),"owner-p4d1",60,"RECALCULATE");
        long token=((Number)claim.get("token")).longValue();
        assertEquals(0,tx.write(tenant,()->relations.completeRun(tenant,seeded.run(),token,"owner-p4d1",seeded.input(),1,Map.of("shipments",0))),
            "completed 与 total_units/运单数不一致必须拒绝");
        assertEquals(1,tx.write(tenant,()->relations.completeRun(tenant,seeded.run(),token,"owner-p4d1",seeded.input(),0,Map.of("shipments",0))));
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals("PUBLISHED",admin.queryForObject("select status from parcel_input_revision where space=? and id=?",
            String.class,space,seeded.input()));
        assertEquals(seeded.run(),admin.queryForObject("select published_run_id from parcel_input_revision where space=? and id=?",
            UUID.class,space,seeded.input()));
        assertEquals("0",admin.queryForObject("select statistics->>'shipments' from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals(0,tx.write(tenant,()->relations.completeRun(tenant,seeded.run(),token,"owner-p4d1",seeded.input(),0,Map.of())),"终态不可重复完成");
        String digest=tx.read(tenant,()->relations.resultDigest(tenant,seeded.run()));
        assertNotNull(digest);
        assertEquals(32,digest.length());
        assertEquals(digest,tx.read(tenant,()->relations.resultDigest(tenant,seeded.run())));
    }

    @Test void cancelConfirmAndRecoveryKeepTerminalSemantics(){
        String space=space("cancel");
        var seeded=seed(space,0);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var claim=relations.claim(tenant,seeded.run(),"owner-p4d2",60,"RECALCULATE");
        long token=((Number)claim.get("token")).longValue();
        var pending=tx.write(tenant,()->relations.cancelRun(tenant,seeded.run()));
        assertEquals("CANCEL_REQUESTED",pending.get("state"));
        assertEquals(1,tx.write(tenant,()->relations.cancelConfirmed(tenant,seeded.run(),token,"owner-p4d2","用户取消，未发布任何结果")));
        assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals(0,tx.write(tenant,()->relations.cancelConfirmed(tenant,seeded.run(),token,"owner-p4d2","再次取消")));
        assertThrows(IllegalArgumentException.class,()->tx.write(tenant,()->relations.cancelRun(tenant,seeded.run())),
            "已结束批次不可取消");

        // 取消请求 + 租约过期 → 启动恢复按取消收口并写 RUN_RECOVERED。
        String cancelled=space("recover-cancel");
        var cancelRun=seed(cancelled,0);
        TenantContext tenant2=new TenantContext("alice",cancelled,"LOGISTICS");
        relations.claim(tenant2,cancelRun.run(),"owner-p4d3",60,"RECALCULATE");
        admin.update("update audit_run set cancel_requested=true,lease_expires_at=clock_timestamp()-interval '1 second' where space=? and id=?",
            cancelled,cancelRun.run());
        relations.recoverRuns();
        assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,cancelled,cancelRun.run()));
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='RUN_RECOVERED' and resource_id=?
             and detail->>'status'='CANCELLED'
            """,Integer.class,cancelled,cancelRun.run().toString()));

        // 无取消但租约过期 → INTERRUPTED，检查点保留。
        String interrupted=space("recover-interrupt");
        var interruptRun=seed(interrupted,0);
        TenantContext tenant3=new TenantContext("alice",interrupted,"LOGISTICS");
        relations.claim(tenant3,interruptRun.run(),"owner-p4d4",60,"RECALCULATE");
        admin.update("update audit_run set lease_expires_at=clock_timestamp()-interval '1 second' where space=? and id=?",
            interrupted,interruptRun.run());
        relations.recoverRuns();
        assertEquals("INTERRUPTED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,interrupted,interruptRun.run()));
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='RUN_RECOVERED' and resource_id=?
             and detail->>'status'='INTERRUPTED'
            """,Integer.class,interrupted,interruptRun.run().toString()));
        assertEquals(1,admin.queryForObject("select fencing_token from audit_run where space=? and id=?",Integer.class,interrupted,interruptRun.run()),"恢复不得改动 fencing token");
    }

    @Test void failAndRevokedPathsWriteEventsOnce(){
        String space=space("fail");
        var seeded=seed(space,0);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var claim=relations.claim(tenant,seeded.run(),"owner-p4d5",60,"RECALCULATE");
        long token=((Number)claim.get("token")).longValue();
        assertEquals(0,tx.write(tenant,()->relations.failRun(tenant,seeded.run(),token-1,"owner-p4d5","错误 token")),"旧 token 必须 0 行");
        assertEquals(1,tx.write(tenant,()->relations.failRun(tenant,seeded.run(),token,"owner-p4d5","执行失败")));
        assertEquals("FAILED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,seeded.run()));
        assertEquals("执行失败",admin.queryForObject("select error from audit_run where space=? and id=?",
            String.class,space,seeded.run()));

        String revokedSpace=space("revoked");
        var queued=seed(revokedSpace,0);
        TenantContext revokedTenant=new TenantContext("alice",revokedSpace,"LOGISTICS");
        assertEquals(1,relations.rejectQueuedAuthorization(revokedTenant,queued.input(),queued.run()),
            "QUEUED 撤权必须可直接失败");
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='PARCEL_RELATION_AUTHORIZATION_REVOKED'
            """,Integer.class,revokedSpace));

        String runningSpace=space("revoked-running");
        var running=seed(runningSpace,0);
        TenantContext runningTenant=new TenantContext("alice",runningSpace,"LOGISTICS");
        var runningClaim=relations.claim(runningTenant,running.run(),"owner-p4d6",60,"RECALCULATE");
        long runningToken=((Number)runningClaim.get("token")).longValue();
        assertEquals(1,relations.failRevokedRun(runningTenant,running.run(),runningToken,"owner-p4d6"));
        assertEquals("FAILED",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,runningSpace,running.run()));
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='PARCEL_RELATION_AUTHORIZATION_REVOKED'
            """,Integer.class,runningSpace));
    }

    @Test void legacyDatasetRunsKeepStartupAndRestartContract(){
        AuditBatchMapper batches=template.getMapper(AuditBatchMapper.class);
        String space=space("legacy");
        UUID dataset=UUID.randomUUID(),run=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"legacy","UPS","b".repeat(64),"{}","alice",space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        tx.write(tenant,()->{
            assertEquals(1,batches.insertRun(run,dataset,LocalDate.parse("2026-12-29"),"alice"));
            assertEquals("STARTING",batches.status(run));
            assertEquals(1,batches.legacyRunCount(run));
            assertEquals(1,batches.setJobExecution(run,42L));
            assertEquals(1,batches.updateProgress(run,100));
            assertEquals("RUNNING",batches.status(run));
            assertNull(batches.restartFailedRun(run),"非 FAILED 不可重启");
            assertEquals(1,batches.failStaleLegacyRun(run,"进程启动时发现未完成批次"));
            assertEquals("FAILED",batches.status(run));
            assertEquals(1,batches.failLegacyOrphan(run,"上次进程异常退出"));
            assertEquals(dataset,batches.restartFailedRun(run),"FAILED 可回 STARTING 并返回 dataset");
            assertEquals("STARTING",batches.status(run));
            assertEquals(1,batches.completeRun(run,"{\"total\":1}"));
            assertEquals("COMPLETED",batches.status(run));
            assertTrue(batches.openRuns().stream().noneMatch(row->run.equals(row.get("id"))),
                "已完成批次必须从 open runs 目录消失");
            return null;
        });
        assertEquals(100,admin.queryForObject("select completed_count from audit_run where id=?",Integer.class,run));
        assertEquals(42L,admin.queryForObject("select job_execution_id from audit_run where id=?",Long.class,run));
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
