package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.security.mapper.WiringProbeMapper;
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
 * P1-A / P1-01（T01、T02）：document 的 MyBatis 工厂与 JDBC 使用同一 DataSource、同一事务连接；
 * REQUIRES_NEW 换连接且外层恢复；事务内失败整事务回滚。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef"})
class DocumentPersistenceWiringTest extends DocumentTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_p1a_wiring");
    static{PG.start();}
    static final com.sun.net.httpserver.HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
    }

    @Autowired DataSource dataSource;
    @Autowired SqlSessionFactory sqlSessionFactory;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired WiringProbeMapper probe;

    @BeforeEach void probeTable(){
        jdbc.execute("create table if not exists mybatis_wiring_probe(space varchar(120) not null,"
            +"label varchar(40) not null)");
    }

    @Test void sessionFactoryAndTransactionManagerShareTheApplicationDataSource(){
        assertSame(dataSource,sqlSessionFactory.getConfiguration().getEnvironment().getDataSource(),
            "SqlSessionFactory 必须使用应用自身的 DataSource");
        var manager=assertInstanceOf(DataSourceTransactionManager.class,transactionManager);
        assertSame(dataSource,manager.getDataSource(),"事务管理器必须使用同一 DataSource 实例");
    }

    @Test void mapperAndJdbcShareOneConnectionAndTransaction(){
        String space=space("wire");
        new TransactionTemplate(transactionManager).execute(status->{
            var info=probe.connection();
            assertEquals(pid(),number(info.get("pid")),"mapper 与 JDBC 必须是同一后端连接");
            assertEquals(txid(),number(info.get("txid")),"mapper 与 JDBC 必须在同一事务");
            probe.insert(space,"mapper");
            assertEquals(1,jdbc.queryForObject("select count(*) from mybatis_wiring_probe where space=?",Integer.class,space));
            jdbc.update("insert into mybatis_wiring_probe(space,label) values(?,'jdbc')",space);
            assertEquals(2,probe.count(space),"JDBC 写入必须对同事务 mapper 可见");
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
        assertEquals(0,jdbc.queryForObject("select count(*) from mybatis_wiring_probe where space=?",Integer.class,space));
    }

    private long pid(){return jdbc.queryForObject("select pg_backend_pid()",Long.class);}
    private long txid(){return jdbc.queryForObject("select txid_current()",Long.class);}
    private static long number(Object value){return ((Number)value).longValue();}
}
