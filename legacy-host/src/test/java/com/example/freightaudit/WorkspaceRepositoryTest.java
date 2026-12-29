package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.security.*;
import com.example.freightaudit.web.ChineseLabels;
import com.zaxxer.hikari.*;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class WorkspaceRepositoryTest {
    @Test void restrictedWorkspaceAndQueueKeepTenantAuditAndSnapshotBoundaries() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_workspace_repository")){
            pg.start();Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);String password=UUID.randomUUID().toString();
                admin.execute("create role workspace_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to workspace_runtime");
                admin.execute("grant select,insert,update on app_user,dataset,carrier,audit_event to workspace_runtime");
                admin.execute("grant select on organization,audit_run,shipment_result,dispute_case,claim_registration,extraction to workspace_runtime");
                admin.execute("grant usage,select on all sequences in schema public to workspace_runtime");
                admin.execute("grant execute on all functions in schema public to workspace_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob'),('readonly','unused','VIEWER','team'),('platform','unused','ADMIN','team')");
                UUID[] a=fixture(admin,"alice"),b=fixture(admin,"bob");
                try(var runtime=pool(pg,"workspace_runtime",password);var scoped=new TenantDataSource(runtime)){
                    SecurityContextHolder.clearContext();
                    com.example.freightaudit.security.IdentityContext.clear();
                    var jdbc=new PageHookJdbc(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
                    var mappers=TestMappers.p6b(scoped);
                    var queueMapper=(com.example.freightaudit.ingestion.mapper.QueueMapper)java.lang.reflect.Proxy.newProxyInstance(
                        com.example.freightaudit.ingestion.mapper.QueueMapper.class.getClassLoader(),
                        new Class<?>[]{com.example.freightaudit.ingestion.mapper.QueueMapper.class},(proxy,method,args)->{
                            try{
                                Object value=method.invoke(mappers.queue(),args);
                                if(method.getName().equals("queueRows")&&jdbc.afterPage!=null){var hook=jdbc.afterPage;jdbc.afterPage=null;hook.run();}
                                return value;
                            }catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}
                        });
                    var workspace=new WorkspaceRepository(mappers.workspace(),tx,null,null,false,com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc),null);
                    var queue=new QueueRepository(queueMapper,tx,new ChineseLabels(),Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"),ZoneId.of("Asia/Shanghai")));
                    assertFalse(jdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class));
                    assertEquals(0,jdbc.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)",Integer.class));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->workspace.snapshot(null,null));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->queue.page(null,a[1],Map.of(),0,20));
                    login("alice");var alice=access.current();
                    assertEquals("user:alice",workspace.snapshot(alice,null).get("space"));
                    assertFalse((Boolean)workspace.snapshot(alice,null).get("admin"));
                    assertFalse(workspace.snapshot(alice,null).containsKey("users"));
                    assertEquals(2L,queue.page(alice,a[1],Map.of(),0,20).get("total"));
                    assertEquals(1L,queue.page(alice,a[1],Map.of("q","CN001"),0,20).get("total"));
                    assertEquals(0L,queue.page(alice,a[1],Map.of("q","' OR 1=1 --"),0,20).get("total"));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->workspace.snapshot(alice,b[0]));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->workspace.home(alice,b[1],true));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->queue.page(alice,b[1],Map.of(),0,20));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->queue.summary(alice,b[1],Map.of(),true));
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->workspace.schedule(alice,b[0],true));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->workspace.user(alice,"bob",false,"OWNER"));
                    // Commit another row precisely between the page read and its count query.
                    jdbc.afterPage=()->{
                        assertEquals("repeatable read",jdbc.queryForObject("show transaction_isolation",String.class));
                        assertEquals("on",jdbc.queryForObject("show transaction_read_only",String.class));
                        result(admin,a[1],"CN003");
                    };
                    var page=queue.page(alice,a[1],Map.of(),0,20);
                    assertEquals(2,((List<?>)page.get("rows")).size());assertEquals(2L,page.get("total"));
                    assertNull(jdbc.afterPage,"The concurrent insertion hook must have executed");
                    assertEquals(3L,queue.page(alice,a[1],Map.of(),0,20).get("total"));
                    assertEquals(3L,queue.summary(alice,a[1],Map.of(),true).get("total"));
                    admin.update("update audit_run set status='FAILED' where id=?",a[1]);
                    assertThrows(IllegalStateException.class,()->workspace.home(alice,a[1],false));
                    assertEquals(1,workspace.home(alice,a[1],true).size());
                    assertThrows(IllegalStateException.class,()->queue.page(alice,a[1],Map.of(),0,20));
                    admin.update("update audit_run set status='COMPLETED' where id=?",a[1]);
                    // Settings and their audit must roll back together, including account administration.
                    admin.execute("revoke insert on audit_event from workspace_runtime");
                    assertThrows(org.springframework.dao.DataAccessException.class,()->workspace.schedule(alice,a[0],true));
                    assertFalse(admin.queryForObject("select scheduled from dataset where id=?",Boolean.class,a[0]));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->workspace.carrier(alice,"CN","carrier"));
                    assertEquals(0,admin.queryForObject("select count(*) from carrier",Integer.class));
                    login("platform");var platform=access.current();
                    assertTrue((Boolean)workspace.snapshot(platform,null).get("admin"));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->workspace.user(platform,"bob",false,"OWNER"));
                    assertTrue(admin.queryForObject("select enabled from app_user where username='bob'",Boolean.class));
                    admin.execute("grant insert on audit_event to workspace_runtime");
                    workspace.user(platform,"bob",false,"OWNER");
                    assertFalse(admin.queryForObject("select enabled from app_user where username='bob'",Boolean.class));
                    login("readonly");var readonly=access.current();
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->workspace.carrier(readonly,"CN","carrier"));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->workspace.schedule(readonly,a[0],true));
                    assertFalse(workspace.snapshot(readonly,null).containsKey("extractions"));
                    login("alice");workspace.schedule(alice,a[0],true);workspace.carrier(alice,"CN","carrier");
                    assertEquals(3,admin.queryForObject("select count(*) from audit_event",Integer.class));
                    login("bob");assertThrows(org.springframework.security.access.AccessDeniedException.class,access::current);
                    login("alice");admin.update("update app_user set enabled=false where username='alice'");
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->workspace.snapshot(alice,null));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->queue.rows(alice,a[1],Map.of(),null,null));
                    SecurityContextHolder.clearContext();
                    assertEquals(0,jdbc.queryForObject("select count(*) from dataset",Integer.class));
                    assertEquals(0,jdbc.queryForObject("select count(*) from shipment_result",Integer.class));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    private static UUID[] fixture(JdbcTemplate admin,String user){
        UUID data=UUID.randomUUID(),run=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'synthetic','PARCEL',repeat('a',64),'{}',?,?)",data,user,"user:"+user);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)",run,data);
        result(admin,run,"CN001");result(admin,run,"CN002");return new UUID[]{data,run};
    }
    private static void result(JdbcTemplate admin,UUID run,String tracking){
        String body=Json.write(Map.of("trackingId",tracking,"carrier","CN","scanDate","2026-10-16","currency","CNY","status","ANOMALY_DETECTED","recoverable",2,"qualityIssues",List.of(),"findings",List.of()));
        admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,'CNY','ANOMALY_DETECTED',2,?::jsonb)",run,tracking,body);
    }
    private static void login(String user){SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));}
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);config.setMaximumPoolSize(1);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
    private static class PageHookJdbc extends JdbcTemplate {
        Runnable afterPage;
        PageHookJdbc(DataSource source){super(source);}
        @Override public <T> List<T> query(String sql,RowMapper<T> mapper,Object... args){
            var result=super.query(sql,mapper,args);
            if(sql.startsWith("with picked as materialized")&&afterPage!=null){var hook=afterPage;afterPage=null;hook.run();}
            return result;
        }
    }
}
