package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import com.zaxxer.hikari.*;
import com.example.freightaudit.TestMappers;

class ReconciliationDispatchSchemaTest {
    @Test void twoSchedulersShareTwoGlobalSlotsAndOneSlotPerTenant() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispatch_slots")){
            pg.start();Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);
                for(int i=0;i<4;i++){
                    String space="user:quota_"+(i<2?0:i);
                    UUID data=UUID.randomUUID(),run=UUID.randomUUID();
                    admin.update("insert into dataset(id,space,name,kind,sha256,body,created_by) values(?,?,'quota','PARCEL_RELATIONS',?,'{}','fixture')",data,space,String.format("%064d",i+1));
                    admin.update("insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,?,'QUEUED','fixture',date '2026-12-17','fixture')",run,space,data);
                    admin.update("insert into reconciliation_dispatch(space,run_id,generation,actor,trigger_kind) values(?,?,1,'fixture','IMPORT')",space,run);
                }
                String role="quota_runtime",password=UUID.randomUUID().toString();
                new RuntimeDatabaseProvisioner().grantRuntime(admin,true,role,password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,role);
                try(var runtime=pool(pg,role,password)){
                    var jdbc=new JdbcTemplate(new TenantDataSource(runtime));
                    var claims=new ArrayList<Map<String,Object>>();
                    try(var executors=java.util.concurrent.Executors.newFixedThreadPool(4)){
                        var start=new java.util.concurrent.CountDownLatch(1);
                        var futures=new ArrayList<java.util.concurrent.Future<List<Map<String,Object>>>>();
                        for(int i=0;i<4;i++){
                            String scheduler="process-"+i;
                            futures.add(executors.submit(()->{assertTrue(start.await(10,java.util.concurrent.TimeUnit.SECONDS));return jdbc.queryForList("select * from audit_claim_reconciliation_dispatch(?)",scheduler);}));
                        }
                        start.countDown();
                        for(var future:futures)claims.addAll(future.get(15,java.util.concurrent.TimeUnit.SECONDS));
                    }
                    assertTrue(claims.size()<=2,"concurrent JDBC claims must respect the database global quota");
                    for(int retry=0;retry<10&&claims.size()<2;retry++)claims.addAll(jdbc.queryForList("select * from audit_claim_reconciliation_dispatch('process-retry')"));
                    assertEquals(2,claims.size(),"available tenants must eventually receive both slots");
                    var a=claims.getFirst();var b=claims.getLast();
                    assertNotEquals(a.get("space"),b.get("space"));
                    assertEquals(0,jdbc.queryForList("select * from audit_claim_reconciliation_dispatch('process-three')").size());
                    assertEquals(2,admin.queryForObject("select count(*) from reconciliation_dispatch where state='CLAIMED'",Integer.class));
                    UUID run=admin.queryForObject("select run_id from reconciliation_dispatch where id=?",UUID.class,a.get("id"));
                    admin.update("update audit_run set status='RUNNING',lease_owner='live-worker',lease_expires_at=clock_timestamp()+interval '10 minutes' where id=?",run);
                    admin.update("update reconciliation_dispatch set claim_until=clock_timestamp()-interval '1 second' where id=?",a.get("id"));
                    assertTrue(jdbc.queryForList("select * from audit_claim_reconciliation_dispatch('process-three')").isEmpty());
                    assertEquals("CLAIMED",admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,a.get("id")));
                    assertEquals(false,jdbc.queryForObject("select has_table_privilege(current_user,'reconciliation_dispatch_capacity','INSERT')",Boolean.class));
                }
            }
        }
    }
    @Test void dispatchUsesTenantForeignKeyUniqueGenerationAndSharedTransaction() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s02_dispatch")) {
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())) {
                var admin=new JdbcTemplate(owner);
                String actor="dispatch_owner",space="user:"+actor;
                UUID data=UUID.randomUUID(),run=UUID.randomUUID(),dispatch=UUID.randomUUID();
                admin.update("insert into app_user(username,password_hash,role,space) values(?,'synthetic','OWNER',?)",actor,space);
                admin.update("insert into dataset(id,space,name,kind,sha256,body,created_by) values(?,?,'before','PARCEL_RELATIONS',repeat('1',64),'{}',?)",data,space,actor);
                admin.update("insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,?,'QUEUED','test',date '2026-12-17',?)",run,space,data,actor);
                String role="dispatch_runtime",password=UUID.randomUUID().toString();
                new RuntimeDatabaseProvisioner().grantRuntime(admin,true,role,password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,role);
                try(var runtime=pool(pg,role,password)) {
                    var jdbc=new JdbcTemplate(new TenantDataSource(runtime));
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var tenant=access.worker(space,actor,null);
                    var tx=new TenantTransactions(new DataSourceTransactionManager(jdbc.getDataSource()),TestMappers.tenants(jdbc.getDataSource()),access);
                    assertEquals(true,admin.queryForObject("select relforcerowsecurity from pg_class where oid='reconciliation_dispatch'::regclass",Boolean.class));
                    assertThrows(IllegalStateException.class,()->tx.write(tenant,()->{
                        jdbc.update("update dataset set name='uncommitted' where id=?",data);
                        insert(jdbc,space,dispatch,run,actor);
                        throw new IllegalStateException("synthetic transaction failure");
                    }));
                    assertEquals("before",admin.queryForObject("select name from dataset where id=?",String.class,data));
                    assertEquals(0,admin.queryForObject("select count(*) from reconciliation_dispatch",Integer.class));
                    assertEquals(0,admin.queryForObject("select count(*) from reconciliation_outbox",Integer.class),"outbox must roll back with source and dispatch");
                    tx.write(tenant,()->{insert(jdbc,space,dispatch,run,actor);return null;});
                    assertEquals(1,tx.read(tenant,()->jdbc.queryForObject("select count(*) from reconciliation_outbox where dispatch_id=? and run_id=? and generation=1",Integer.class,dispatch,run)));
                    assertEquals(true,admin.queryForObject("select relforcerowsecurity from pg_class where oid='reconciliation_outbox'::regclass",Boolean.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(tenant,()->{insert(jdbc,space,UUID.randomUUID(),run,actor);return null;}));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update("insert into reconciliation_dispatch(space,id,run_id,generation,actor,trigger_kind) values('user:foreign',?,?,1,?,'IMPORT')",UUID.randomUUID(),run,actor));
                    assertEquals(0,jdbc.queryForObject("select count(*) from reconciliation_dispatch",Integer.class),"worker tenant must be cleared after transaction");
                    assertEquals(0,jdbc.queryForObject("select count(*) from reconciliation_outbox",Integer.class),"outbox is not a tenant bypass directory");
                    assertEquals(1,tx.read(tenant,()->jdbc.queryForObject("select count(*) from reconciliation_dispatch",Integer.class)));
                }
            }
        }
    }
    private static void insert(JdbcTemplate jdbc,String space,UUID id,UUID run,String actor){
        jdbc.update("insert into reconciliation_dispatch(space,id,run_id,generation,actor,trigger_kind) values(?,?,?,1,?,'IMPORT')",space,id,run,actor);
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
