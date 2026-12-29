package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.dispute.*;
import com.example.freightaudit.dispute.RecoveryApplicationService.Payment;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class RecoveryRepositoryTest {
    @Test void restrictedLedgerIsTenantScopedAtomicAndSerializesPayments() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_recovery_repository")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);
                String password=UUID.randomUUID().toString();
                admin.execute("create role recovery_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to recovery_runtime");
                admin.execute("grant select on dataset,audit_run,shipment_result,recovery_balance to recovery_runtime");
                admin.execute("grant select,insert,update on dispute_case,carrier_decision,refund_entry,audit_event to recovery_runtime");
                admin.execute("grant usage,select on all sequences in schema public to recovery_runtime");
                admin.execute("grant execute on all functions in schema public to recovery_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                UUID a=fixture(admin,"alice"),b=fixture(admin,"bob");
                UUID draft=admin.queryForObject("select id from dispute_case where space='user:alice' and status='PENDING_REVIEW'",UUID.class);
                try(var runtime=pool(pg,"recovery_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var repository=new RecoveryRepository(TestMappers.p6c(scoped).recovery(),new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access));
                    assertFalse(jdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class));
                    assertEquals(0,jdbc.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)",Integer.class));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.balances(null));
                    login("alice");var alice=access.current();
                    var view=repository.balances(alice);
                    assertEquals(a,((List<Map<String,Object>>)view.get("cases")).getFirst().get("id"));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->repository.decision(alice,b,"CNY","cross",money("8"),"receipt"));
                    login("bob");var bob=access.current();
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.balances(alice));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->repository.payment(bob,a,"CNY","cross",money("1"),"payment",null));
                    login("alice");
                    // A denied audit insert must roll back the receipt and draft change too.
                    admin.execute("revoke insert on audit_event from recovery_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.decision(alice,a,"CNY","receipt",money("8"),"receipt"));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.returnDraft(alice,draft,0,"needs evidence"));
                    assertEquals(0,admin.queryForObject("select count(*) from carrier_decision",Integer.class));
                    assertEquals(0,admin.queryForObject("select version from dispute_case where id=?",Integer.class,draft));
                    admin.execute("grant insert on audit_event to recovery_runtime");
                    repository.decision(alice,a,"CNY","receipt",money("8"),"receipt");
                    assertEquals(Map.of("duplicate",true),repository.decision(alice,a,"CNY","receipt",money("8"),"receipt"));
                    assertThrows(IllegalArgumentException.class,()->repository.importPayments(alice,a,List.of(payment("one","5"),payment("two","4"))));
                    assertEquals(0,admin.queryForObject("select count(*) from refund_entry",Integer.class));
                    assertEquals(1,admin.queryForObject("select count(*) from audit_event",Integer.class));
                    // Fail only the summary audit, after all payment facts and their audit rows.
                    admin.execute("create function reject_import_audit() returns trigger language plpgsql as $$ begin if new.action='REFUND_IMPORT' then raise exception 'synthetic import audit failure'; end if; return new; end $$");
                    admin.execute("create trigger reject_import_audit before insert on audit_event for each row execute function reject_import_audit()");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.importPayments(alice,a,List.of(payment("one","2"),payment("two","3"))));
                    assertEquals(0,admin.queryForObject("select count(*) from refund_entry",Integer.class));
                    assertEquals(1,admin.queryForObject("select count(*) from audit_event",Integer.class));
                    admin.execute("drop trigger reject_import_audit on audit_event");
                    assertEquals(Map.of("accepted",2,"duplicates",0),repository.importPayments(alice,a,List.of(payment("one","2"),payment("two","3"))));
                    assertEquals(Map.of("accepted",0,"duplicates",2),repository.importPayments(alice,a,List.of(payment("one","2"),payment("two","3"))));
                    UUID entry=admin.queryForObject("select id from refund_entry where reference='two'",UUID.class);
                    admin.execute("revoke insert on audit_event from recovery_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->repository.payment(alice,a,"CNY","reverse",money("3"),"reverse",entry));
                    assertMoney("5",admin.queryForObject("select paid from recovery_balance where id=?",BigDecimal.class,a));
                    admin.execute("grant insert on audit_event to recovery_runtime");
                    repository.payment(alice,a,"CNY","reverse",money("3"),"reverse",entry);
                    assertEquals(Map.of("duplicate",true),repository.payment(alice,a,"CNY","reverse",money("3"),"reverse",entry));
                    assertThrows(ConcurrentModificationException.class,()->repository.payment(alice,a,"CNY","another-reverse",money("3"),"reverse",entry));
                    // Two competing payments of four, with only six remaining: exactly one wins.
                    try(var threads=Executors.newFixedThreadPool(2)){
                        var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
                        var tasks=new ArrayList<Future<Boolean>>();
                        for(int i=0;i<2;i++){
                            String ref="concurrent-"+i;
                            tasks.add(threads.submit(()->{
                                login("alice");ready.countDown();go.await();
                                try{repository.payment(alice,a,"CNY",ref,money("4"),"payment",null);return true;}
                                catch(IllegalArgumentException expected){return false;}
                                finally{SecurityContextHolder.clearContext();}
                            }));
                        }
                        assertTrue(ready.await(10,TimeUnit.SECONDS));go.countDown();
                        int successes=0;for(var result:tasks)if(result.get(20,TimeUnit.SECONDS))successes++;
                        assertEquals(1,successes);
                    }
                    assertMoney("6",admin.queryForObject("select paid from recovery_balance where id=?",BigDecimal.class,a));
                    assertMoney("2",admin.queryForObject("select remaining from recovery_balance where id=?",BigDecimal.class,a));
                    admin.update("update app_user set enabled=false where username='alice'");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->repository.payment(alice,a,"CNY","revoked",money("1"),"payment",null));
                    SecurityContextHolder.clearContext();
                    assertEquals(0,jdbc.queryForObject("select count(*) from refund_entry",Integer.class));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    private static Payment payment(String ref,String amount){return new Payment("CNY",ref,money(amount),"payment");}
    private static BigDecimal money(String value){return new BigDecimal(value);}
    private static void assertMoney(String expected,BigDecimal actual){assertEquals(0,money(expected).compareTo(actual));}
    private static UUID fixture(JdbcTemplate admin,String user){
        UUID data=UUID.randomUUID(),run=UUID.randomUUID(),registered=UUID.randomUUID(),draft=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'synthetic','PARCEL',repeat('a',64),'{}',?,?)",data,user,"user:"+user);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)",run,data);
        for(String tracking:List.of("CN001","CN002"))admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,'CNY','ANOMALY_DETECTED',10,'{}')",run,tracking);
        admin.update("insert into dispute_case(id,run_id,tracking_id,status) values(?,?,'CN001','DISPUTE_SENT'),(?,?,'CN002','PENDING_REVIEW')",registered,run,draft,run);
        return registered;
    }
    private static void login(String user){SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));}
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(2);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
