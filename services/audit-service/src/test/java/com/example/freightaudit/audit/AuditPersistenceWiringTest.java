package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.mapper.WiringProbeMapper;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P1-A / P1-01（T01、T02）：audit 的 MyBatis 工厂与 JDBC 使用同一 DataSource、同一事务连接；
 * REQUIRES_NEW 换连接且外层恢复；事务内失败整事务回滚，不残留业务行。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditPersistenceWiringTest extends AuditTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p1a_wiring");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){AuditTestSupport.datasource(registry,PG);}

    @Autowired DataSource dataSource;
    @Autowired SqlSessionFactory sqlSessionFactory;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired WiringProbeMapper probe;

    @BeforeEach void probeTable(){
        jdbc.execute("create table if not exists mybatis_wiring_probe(space varchar(120) not null,"
            +"label varchar(40) not null)");
    }

    @Test void sessionFactoryAndTransactionManagerShareTheTenantDataSource(){
        assertInstanceOf(TenantDataSource.class,dataSource,"audit 必须保留连接期 RLS 代理");
        assertSame(dataSource,sqlSessionFactory.getConfiguration().getEnvironment().getDataSource(),
            "SqlSessionFactory 必须建在同一租户 DataSource 上");
        var manager=assertInstanceOf(DataSourceTransactionManager.class,transactionManager);
        assertSame(dataSource,manager.getDataSource(),"事务管理器必须使用同一 DataSource 实例");
    }

    @Test void mapperAndJdbcShareOneConnectionAndTransaction(){
        String space=space("wire");
        new TransactionTemplate(transactionManager).execute(status->{
            var info=probe.connection();
            assertEquals(pid(),number(info.get("pid")),"mapper 与 JDBC 必须是同一后端连接");
            assertEquals(txid(),number(info.get("txid")),"mapper 与 JDBC 必须在同一事务");
            assertEquals("",info.get("tenant"),"未绑定身份时代理按空租户初始化");
            probe.insert(space,"mapper");
            assertEquals(1,jdbc.queryForObject("select count(*) from mybatis_wiring_probe where space=?",Integer.class,space),
                "mapper 写入必须对同事务 JDBC 可见");
            jdbc.update("insert into mybatis_wiring_probe(space,label) values(?,'jdbc')",space);
            assertEquals(2,probe.count(space),"JDBC 写入必须对同事务 mapper 可见（STATEMENT 本地缓存）");
            return null;
        });
        assertEquals(2,jdbc.queryForObject("select count(*) from mybatis_wiring_probe where space=?",Integer.class,space));
    }

    @Test void requiresNewUsesAnotherConnectionAndOuterTransactionRecovers(){
        String space=space("requires-new");
        new TransactionTemplate(transactionManager).execute(status->{
            long outerPid=pid(),outerTxid=txid();
            var inner=new TransactionTemplate(transactionManager);
            inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            long innerPid=inner.execute(innerStatus->{
                assertEquals(pid(),number(probe.connection().get("pid")),"新事务内 mapper 与 JDBC 仍同连接");
                probe.insert(space,"inner");
                return pid();
            });
            assertNotEquals(outerPid,innerPid,"REQUIRES_NEW 必须换连接");
            assertEquals(outerPid,pid(),"外层事务必须恢复原连接");
            assertEquals(outerTxid,txid(),"外层事务必须恢复原事务");
            assertEquals(1,probe.count(space),"内层已提交的写入对外层可见");
            return null;
        });
    }

    @Test void failureAfterMapperWriteRollsBackWholeTransaction(){
        String space=space("rollback");
        var failure=assertThrows(IllegalStateException.class,()->new TransactionTemplate(transactionManager).execute(status->{
            probe.insert(space,"mapper");
            jdbc.update("insert into mybatis_wiring_probe(space,label) values(?,'jdbc')",space);
            throw new IllegalStateException("mapper 之后失败");
        }));
        assertEquals("mapper 之后失败",failure.getMessage());
        assertEquals(0,jdbc.queryForObject("select count(*) from mybatis_wiring_probe where space=?",Integer.class,space),
            "事务内失败必须整事务回滚，不残留 mapper 已写行");
    }

    private long pid(){return jdbc.queryForObject("select pg_backend_pid()",Long.class);}
    private long txid(){return jdbc.queryForObject("select txid_current()",Long.class);}
    private static long number(Object value){return ((Number)value).longValue();}
}
