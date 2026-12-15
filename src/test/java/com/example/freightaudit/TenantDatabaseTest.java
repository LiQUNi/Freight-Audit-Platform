package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.security.TenantDataSource;
import com.zaxxer.hikari.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class TenantDatabaseTest {
    @Test void runtimeRoleRlsCompositeKeysTransactionsPoolAndWorkers() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_tenant_test")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())) {
                var admin=new JdbcTemplate(owner);
                org.springframework.boot.ApplicationRunner ownerGuard=org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    new com.example.freightaudit.security.RuntimeDatabaseGuard(),"requireRuntimeRole",admin,false,false);
                assertThrows(IllegalStateException.class,()->Objects.requireNonNull(ownerGuard).run(new org.springframework.boot.DefaultApplicationArguments()));
                String password=UUID.randomUUID().toString();
                admin.execute("create role audit_runtime login password '"+password+"' nosuperuser nobypassrls nocreatedb nocreaterole");
                admin.execute("grant usage on schema public to audit_runtime");
                for(String table:List.of("app_user","membership","organization","invitation","dataset","audit_run","shipment_result","dispute_case",
                    "audit_event","extraction","carrier","claim_registration","tariff_version","tariff_candidate","carrier_decision","refund_entry","source_document","legacy_case_mapping"))
                    admin.execute("grant select,insert,update,delete on "+table+" to audit_runtime");
                admin.execute("grant usage,select on all sequences in schema public to audit_runtime");
                admin.execute("grant select on recovery_balance to audit_runtime");
                admin.execute("grant execute on function audit_due_datasets(),audit_open_runs() to audit_runtime");
                admin.execute("grant execute on all functions in schema public to audit_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                UUID a=UUID.randomUUID(),b=UUID.randomUUID();
                for(var entry:Map.of(a,"user:alice",b,"user:bob").entrySet())admin.update(
                    "insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled) values(?,'synthetic','PARCEL',repeat('a',64),'{}','fixture',?,true)",entry.getKey(),entry.getValue());
                UUID runA=UUID.randomUUID(),runB=UUID.randomUUID();
                for(var entry:Map.of(runA,a,runB,b).entrySet())admin.update(
                    "insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'STARTING','test',current_date)",entry.getKey(),entry.getValue());
                UUID caseA=UUID.randomUUID(),caseB=UUID.randomUUID();
                for(var entry:Map.of(runA,caseA,runB,caseB).entrySet()){
                    admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,'CN001','CNY','ANOMALY_DETECTED',1,'{}')",entry.getKey());
                    admin.update("insert into dispute_case(id,run_id,tracking_id,status) values(?,?,'CN001','DISPUTE_SENT')",entry.getValue(),entry.getKey());
                }
                try(var runtime=pool(pg,"audit_runtime",password);var scoped=new TenantDataSource(runtime)) {
                    var plain=new JdbcTemplate(runtime);var jdbc=new JdbcTemplate(scoped);
                    assertEquals(0,plain.queryForObject("select count(*) from dataset",Integer.class));
                    assertFalse(plain.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class));
                    assertEquals(0,plain.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)",Integer.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->plain.queryForList("select * from audit_run_directory"));
                    assertEquals(2,jdbc.queryForList("select * from audit_due_datasets()").size());
                    assertEquals(0,jdbc.queryForObject("select count(*) from shipment_result",Integer.class));
                    SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of()));
                    assertEquals(List.of(a),jdbc.queryForList("select id from dataset",UUID.class));
                    assertEquals(List.of(caseA),jdbc.queryForList("select id from recovery_balance",UUID.class));
                    var tx=new TransactionTemplate(new DataSourceTransactionManager(scoped));tx.setReadOnly(true);
                    tx.execute(status->{
                        assertEquals("user:alice",jdbc.queryForObject("select current_setting('audit.tenant')",String.class));
                        int backend=jdbc.queryForObject("select pg_backend_pid()",Integer.class);
                        assertEquals(backend,jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                        assertEquals(List.of(a),jdbc.queryForList("select id from dataset",UUID.class));return null;
                    });
                    tx.setReadOnly(false);
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.execute(status->{
                        jdbc.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space) values(?,?,'STARTING','test',current_date,'user:alice')",UUID.randomUUID(),b);return null;
                    }));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                        "insert into claim_registration values('user:alice','cross-tenant',?)",caseB));
                    assertEquals(1,jdbc.queryForObject("select count(*) from audit_run",Integer.class));
                    admin.update("update app_user set enabled=false where username='alice'");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->jdbc.queryForList("select * from dataset"));
                    SecurityContextHolder.clearContext();
                    assertEquals(0,jdbc.queryForObject("select count(*) from dataset",Integer.class));
                    try(var threads=Executors.newFixedThreadPool(2)){
                        for(int i=0;i<12;i++){
                            String tenant=i%2==0?"user:alice":"user:bob";UUID expected=i%2==0?a:b;
                            assertEquals(List.of(expected),threads.submit(()->TenantDataSource.inWorker(tenant,()->jdbc.queryForList("select id from dataset",UUID.class))).get());
                            assertEquals(0,threads.submit(()->jdbc.queryForObject("select count(*) from dataset",Integer.class)).get());
                        }
                    }
                    assertEquals(0,plain.queryForObject("select count(*) from dataset",Integer.class),"Pooled connections must not retain transaction context");
                    assertEquals(0,admin.queryForObject("select count(*) from claim_registration where fingerprint='cross-tenant'",Integer.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into charge_assessment(id,space,run_id,calculation_state,quality,conclusion,eligibility,currency,difference) values(?,'user:alice',?,'UNRATEABLE','VALID','MATCHED','ELIGIBLE','CNY',0)",UUID.randomUUID(),runA));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into charge_assessment(id,space,run_id,calculation_state,quality,conclusion,eligibility,currency,difference) values(?,'user:alice',?,'RATED','VALID','SUSPECTED_DUPLICATE','ELIGIBLE','CNY',1)",UUID.randomUUID(),runA));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,'user:alice','CONTRACT',repeat('a',64),'application/pdf','synthetic.pdf',2,'alice',decode('00','hex'))",UUID.randomUUID()));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String username,String password) {
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(username);config.setPassword(password);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
