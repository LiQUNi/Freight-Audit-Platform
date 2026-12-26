package com.example.freightaudit.identity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-03-B / 03-01：identity 独立 Flyway 历史、身份表 RLS 与运行账号隔离。
 * fresh 库从 V1 起迁移，不复制业务表；运行账号非 superuser、非 BYPASSRLS、非表 owner。
 */
class IdentitySchemaTest {
    static PostgreSQLContainer<?> pg;
    static JdbcTemplate owner;
    static JdbcTemplate runtime;
    static DataSource runtimeSource;
    static final String RUNTIME_ROLE="identity_v3_03_runtime";

    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("identity_v3_03");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword())
            .locations("classpath:db/migration").load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()));
        String password=UUID.randomUUID().toString();
        owner.execute("create role "+RUNTIME_ROLE+" login password '"+password+"' nosuperuser nobypassrls");
        owner.execute("grant usage on schema public to "+RUNTIME_ROLE);
        owner.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
        owner.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
        owner.execute("grant execute on all functions in schema public to "+RUNTIME_ROLE);
        runtimeSource=new DriverManagerDataSource(pg.getJdbcUrl(),RUNTIME_ROLE,password);
        runtime=new JdbcTemplate(runtimeSource);
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}

    @Test void freshSchemaCarriesIdentityTablesAndRls(){
        var tables=List.of("app_user","organization","membership","invitation","identity_revocation_epoch",
            "identity_idempotency","audit_event");
        for(String table:tables){
            var row=owner.queryForMap("select relrowsecurity,relforcerowsecurity from pg_class where oid=?::regclass",table);
            assertEquals(Boolean.TRUE,row.get("relrowsecurity"),table+" 未启用 RLS");
            assertEquals("audit_event".equals(table),row.get("relforcerowsecurity"),table+" 强制 RLS 状态不符");
        }
        assertEquals(8,owner.queryForObject("select count(*) from pg_proc where proname in "
            +"('audit_identity_space','audit_login','audit_platform_admin','audit_member_role','audit_initial_manager',"
            +"'audit_invitation_consumed','audit_account_invitable','audit_register_account') and prosecdef",Integer.class),
            "身份目录函数必须全部为 security definer");
        assertEquals(0,owner.queryForObject("select count(*) from pg_tables where schemaname='public' "
            +"and tablename in ('dataset','audit_run','dispute_case','extraction','tariff_candidate')",Integer.class),
            "identity 库不得复制业务表");
    }

    @Test void runtimeRoleIsIsolatedFromOwnershipAndSuperuser(){
        var role=owner.queryForMap("select rolsuper,rolbypassrls from pg_roles where rolname=?",RUNTIME_ROLE);
        assertEquals(Boolean.FALSE,role.get("rolsuper"));
        assertEquals(Boolean.FALSE,role.get("rolbypassrls"));
        assertEquals(0,owner.queryForObject("select count(*) from pg_tables where schemaname='public' and tableowner=?",
            Integer.class,RUNTIME_ROLE),"运行账号不得拥有身份表");
        assertEquals(RUNTIME_ROLE,runtime.queryForObject("select current_user",String.class));
    }

    @Test void directoryRowsAreHiddenWithoutVerifiedActor(){
        seed("alice");
        assertEquals(0,runtime.queryForObject("select count(*) from app_user",Integer.class),
            "没有 audit.actor 时不得读取任何账号行");
        assertEquals(1,inConfig("alice","",()->runtime.queryForObject(
            "select count(*) from app_user where username='alice'",Integer.class)));
        assertEquals(0,inConfig("alice","",()->runtime.queryForObject(
            "select count(*) from app_user where username='bob'",Integer.class)));
    }

    @Test void auditEventsAreTenantBound(){
        seed("alice");
        inConfig("alice","org:tenant-a",()->{
            runtime.update("insert into audit_event(actor,action,resource_id,detail,space) values('alice','TEST','row-a','{}','org:tenant-a')");
            return null;
        });
        assertEquals(1,inConfig("alice","org:tenant-a",()->runtime.queryForObject(
            "select count(*) from audit_event",Integer.class)));
        assertEquals(0,inConfig("alice","org:tenant-b",()->runtime.queryForObject(
            "select count(*) from audit_event",Integer.class)));
    }

    @Test void idempotencyKeyIsUnique(){
        inConfig("alice","",()->{
            runtime.update("insert into identity_idempotency(idem_key,request_digest,response) values('k1',repeat('a',64),'{}'::jsonb)");
            assertThrows(Exception.class,()->runtime.update(
                "insert into identity_idempotency(idem_key,request_digest,response) values('k1',repeat('b',64),'{}'::jsonb)"),
                "同一幂等键不得插入两次");
            return null;
        });
    }

    static void seed(String username){
        owner.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,true,?) "
            +"on conflict(username) do nothing",username,"$2a$10$abcdefghijklmnopqrstuv",username.equals("alice")?"OWNER":"VIEWER",
            "user:"+username);
        owner.update("insert into app_user(username,password_hash,role,enabled,space) values('bob',?, 'VIEWER',true,'user:bob') "
            +"on conflict(username) do nothing","$2a$10$abcdefghijklmnopqrstuv");
    }
    static <T> T inConfig(String actor,String tenant,Supplier<T> action){
        var template=new JdbcTemplate(runtimeSource);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(runtimeSource));
        return tx.execute(status->{
            template.queryForList("select set_config('audit.actor',?,true)",actor);
            template.queryForList("select set_config('audit.tenant',?,true)",tenant);
            return action.get();
        });
    }
}
