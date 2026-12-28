package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantScope;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P1-B / P1-02（T03、T04、T05）：set_config 迁入 TenantContextMapper 后，
 * 租户绑定仍发生在同一连接同一事务的首条业务 SQL 之前，连接复用不串户、超时不跨事务残留。
 * 使用非 owner/nosuperuser/nobypassrls 的运行账号，RLS 由数据库真实强制。
 */
class AuditTenantScopeIsolationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p1b_scope");
    static final String RUNTIME_ROLE="audit_scope_runtime";
    static final String RUNTIME_PASSWORD="scope-only";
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

    HikariDataSource raw;
    JdbcTemplate jdbc;
    TenantTransactions tx;
    TenantScope scope;

    @BeforeEach void open() throws Exception {
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        jdbc=new JdbcTemplate(scoped);
        var mapper=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped))
            .getMapper(TenantContextMapper.class);
        var manager=new DataSourceTransactionManager(scoped);
        tx=new TenantTransactions(manager,mapper);
        scope=new TenantScope(manager,mapper);
    }
    @AfterEach void close(){
        com.example.freightaudit.audit.security.IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    @Test void mapperBindingIsVisibleToTheFirstBusinessStatement(){
        String space=space("bind");
        tx.write(user(space,"alice"),()->{
            assertEquals(space,jdbc.queryForObject("select current_setting('audit.tenant',true)",String.class),
                "mapper 绑定必须先于业务 SQL 生效");
            assertEquals("alice",jdbc.queryForObject("select current_setting('audit.actor',true)",String.class));
            return null;
        });
        assertEquals("",jdbc.queryForObject("select current_setting('audit.tenant',true)",String.class),
            "事务结束后连接代理回到空租户，不残留上一租户");
    }

    @Test void readsAndWritesStayInsideTheBoundTenant(){
        String a=space("a"),b=space("b");
        tx.write(user(a,"alice"),()->{insertRun(a);return null;});
        assertEquals(1,tx.read(user(a,"alice"),()->jdbc.queryForObject("select count(*) from audit_run",Integer.class)));
        assertEquals(0,tx.read(user(b,"bob"),()->jdbc.queryForObject("select count(*) from audit_run",Integer.class)),
            "跨租户读必须 0 行");
        assertEquals(0,jdbc.queryForObject("select count(*) from audit_run",Integer.class),"未绑定租户不得读取任何行");
        assertThrows(DataAccessException.class,()->tx.write(user(b,"bob"),()->{insertRun(a);return null;}),
            "策略 WITH CHECK 必须拒绝跨租户写入");
        assertEquals(0,tx.read(user(b,"bob"),()->jdbc.queryForObject("select count(*) from audit_run",Integer.class)));
    }

    @Test void pooledConnectionReuseNeverLeaksTenantOverThousandTransactions(){
        String a=space("leak-a"),b=space("leak-b");
        tx.write(user(a,"alice"),()->{insertRun(a);return null;});
        tx.write(user(b,"bob"),()->{insertRun(b);return null;});
        Set<Long> pids=new HashSet<>();
        for(int round=0;round<1000;round++){
            final int current=round;
            boolean first=round%2==0;
            String tenant=first?a:b,actor=first?"alice":"bob";
            int seen=tx.read(user(tenant,actor),()->{
                pids.add(jdbc.queryForObject("select pg_backend_pid()",Long.class));
                assertEquals(tenant,jdbc.queryForObject("select current_setting('audit.tenant',true)",String.class),
                    "第 "+current+" 轮绑定值必须与租户一致");
                return jdbc.queryForObject("select count(*) from audit_run",Integer.class);
            });
            assertEquals(1,seen,"第 "+round+" 轮不得看到其他租户行");
        }
        assertEquals(1,pids.size(),"max=1 连接池必须复用同一后端连接，且不残留旧租户");
    }

    @Test void executionBindsStatementTimeoutWithoutLeakingToNextTransaction(){
        String space=space("timeout");
        tx.execution(user(space,"alice"),1,()->{
            assertEquals("1000",jdbc.queryForObject("select setting from pg_settings where name='statement_timeout'",String.class),
                "mapper 必须绑定秒级 statement_timeout");
            assertEquals("1000",jdbc.queryForObject(
                "select setting from pg_settings where name='idle_in_transaction_session_timeout'",String.class));
            return null;
        });
        var failure=assertThrows(DataAccessException.class,()->tx.execution(user(space("timeout-slow"),"alice"),1,
            ()->jdbc.queryForObject("select pg_sleep(3)",Object.class)));
        var cause=failure.getMostSpecificCause();
        assertTrue(cause instanceof java.sql.SQLException error&&"57014".equals(error.getSQLState()),
            "超时必须由数据库取消（SQLState 57014），实际："+cause);
        assertEquals("0",tx.read(user(space("timeout-next"),"alice"),
            ()->jdbc.queryForObject("select setting from pg_settings where name='statement_timeout'",String.class)),
            "超时设置只在当前事务生效");
    }

    private void insertRun(String space){
        jdbc.update("insert into audit_run(id,space,status) values(?,?,'COMPLETED')",UUID.randomUUID(),space);
    }
    private static TenantContext user(String space,String actor){return new TenantContext(actor,space,"LOGISTICS");}
    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
