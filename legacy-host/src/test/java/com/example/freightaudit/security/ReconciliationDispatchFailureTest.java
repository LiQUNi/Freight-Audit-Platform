package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.TestMappers;
import com.zaxxer.hikari.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;

/** Actual PG/runtime-role scheduling transitions; network outage is separately tested. */
class ReconciliationDispatchFailureTest {
    @Test void transientFailuresKeepIntentAndStopAfterThreeAttemptsWithAuditAndAlert() throws Exception {
        try(var f=fixture()){
            for(int attempt=1;attempt<=3;attempt++){
                f.admin.update("update reconciliation_dispatch set available_at=clock_timestamp()-interval '1 second' where id=?",f.dispatch);
                assertEquals(f.dispatch,f.repository.claim("failure-process").get("id"));
                assertEquals(attempt,f.admin.queryForObject("select attempts from reconciliation_dispatch where id=?",Integer.class,f.dispatch));
                f.repository.finish(f.space,f.dispatch,"failure-process",true);
                assertEquals(attempt<3?"READY":"DEAD",f.admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,f.dispatch));
                assertEquals(attempt<3?"QUEUED":"FAILED",f.admin.queryForObject("select status from audit_run where id=?",String.class,f.run));
            }
            assertNull(f.repository.claim("another-process"));
            assertEquals(1,f.admin.queryForObject("select count(*) from audit_alert where code='RUN_DISPATCH_FAILED'",Integer.class));
            assertEquals(3,f.admin.queryForObject("select count(*) from audit_event where action='RECONCILIATION_DISPATCH_FINISHED'",Integer.class));
        }
    }
    @Test void expiredClaimsExhaustWithVisibleFailureAndExactlyOneAuditAlert() throws Exception {
        try(var f=fixture()){
            for(int attempt=1;attempt<=3;attempt++){
                f.admin.update("update reconciliation_dispatch set available_at=clock_timestamp()-interval '1 second' where id=?",f.dispatch);
                assertNotNull(f.repository.claim("crashed-process"));
                f.admin.update("update reconciliation_dispatch set claim_until=clock_timestamp()-interval '1 second' where id=?",f.dispatch);
                assertNull(f.repository.claim("recovery-process"));
            }
            assertEquals("DEAD",f.admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,f.dispatch));
            assertEquals("FAILED",f.admin.queryForObject("select status from audit_run where id=?",String.class,f.run));
            assertEquals(1,f.admin.queryForObject("select count(*) from audit_alert where code='RUN_DISPATCH_FAILED'",Integer.class));
            assertEquals(1,f.admin.queryForObject("select count(*) from audit_event where action='RECONCILIATION_DISPATCH_EXHAUSTED'",Integer.class));
            assertNull(f.repository.claim("recovery-process"));
            assertEquals(1,f.admin.queryForObject("select count(*) from audit_event where action='RECONCILIATION_DISPATCH_EXHAUSTED'",Integer.class));
        }
    }
    private record Fixture(PostgreSQLContainer<?> pg,HikariDataSource owner,HikariDataSource runtime,JdbcTemplate admin,
            ReconciliationDispatchRepository repository,String space,UUID run,UUID dispatch) implements AutoCloseable {
        public void close(){runtime.close();owner.close();pg.stop();}
    }
    private static Fixture fixture() throws Exception {
        var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispatch_failure");pg.start();
        var owner=pool(pg,pg.getUsername(),pg.getPassword());var admin=new JdbcTemplate(owner);
        Flyway.configure().dataSource(owner).load().migrate();
        String role="failure_runtime",password=UUID.randomUUID().toString(),space="user:failure_fixture";
        new RuntimeDatabaseProvisioner().grantRuntime(admin,true,role,password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,role);
        UUID data=UUID.randomUUID(),run=UUID.randomUUID(),dispatch=UUID.randomUUID();
        admin.update("insert into dataset(id,space,name,kind,sha256,body,created_by) values(?,?,'failure','PARCEL_RELATIONS',repeat('1',64),'{}','fixture')",data,space);
        admin.update("insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,?,'QUEUED','fixture',date '2026-12-17','fixture')",run,space,data);
        admin.update("insert into reconciliation_dispatch(space,id,run_id,generation,actor,trigger_kind) values(?,?,?,1,'fixture','IMPORT')",space,dispatch,run);
        var runtime=pool(pg,role,password);var jdbc=new JdbcTemplate(new TenantDataSource(runtime));var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
        var tx=new TenantTransactions(new DataSourceTransactionManager(jdbc.getDataSource()),TestMappers.tenants(jdbc.getDataSource()),access);
        var mappers=TestMappers.p6b(jdbc.getDataSource());
        return new Fixture(pg,owner,runtime,admin,new ReconciliationDispatchRepository(mappers.dispatch(),tx,access,new ParcelRelationRepository(mappers.relations(),tx)),space,run,dispatch);
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);config.setMaximumPoolSize(3);config.setMinimumIdle(0);
        return new HikariDataSource(config);
    }
}
