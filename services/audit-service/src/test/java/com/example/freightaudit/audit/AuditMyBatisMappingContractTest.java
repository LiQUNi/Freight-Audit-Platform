package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.mapper.MappingProbeMapper;
import com.example.freightaudit.audit.security.mapper.MappingProbeMapper.MappingProbeRow;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P1-C / P1-03（T08）：STATEMENT 本地缓存、禁二级缓存、默认 30s，
 * UUID/JSONB/BigDecimal/TIMESTAMP/NULL 与零行/多行结果和 JDBC 逐字段一致；statement timeout 生效。
 */
class AuditMyBatisMappingContractTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p1c_mapping");
    static{PG.start();}
    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    JdbcTemplate jdbc;
    MappingProbeMapper mapper;
    SqlSessionTemplate template;

    @BeforeEach void open() throws Exception {
        DataSource source=new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
        jdbc=new JdbcTemplate(source);
        jdbc.execute("drop table if exists mybatis_mapping_probe");
        jdbc.execute("""
            create table mybatis_mapping_probe(id uuid primary key,space varchar(64) not null,
             amount numeric(12,2) not null,payload jsonb not null,created_at timestamptz not null,note varchar(64))
            """);
        SqlSessionFactory factory=MyBatisPersistenceConfiguration.sessionFactory(source);
        template=new SqlSessionTemplate(factory);
        mapper=template.getMapper(MappingProbeMapper.class);
    }

    @Test void configurationKeepsStatementCacheAndDisablesSecondLevelCache(){
        var configuration=template.getConfiguration();
        assertEquals(LocalCacheScope.STATEMENT,configuration.getLocalCacheScope());
        assertFalse(configuration.isCacheEnabled(),"禁止二级缓存");
        assertEquals(30,configuration.getDefaultStatementTimeout());
        assertTrue(configuration.getTypeHandlerRegistry().hasTypeHandler(UUID.class));
    }

    @Test void uuidJsonbDecimalTimestampAndNullMatchJdbc(){
        String space=space("map");
        UUID id=UUID.randomUUID();
        jdbc.update("insert into mybatis_mapping_probe(id,space,amount,payload,created_at,note) "
            +"values(?,?,?,'{\"a\": 1}'::jsonb,now(),null)",id,space,new BigDecimal("12.34"));

        MappingProbeRow row=mapper.find(id);
        assertNotNull(row);
        var expected=jdbc.queryForMap("select id,space,amount,payload::text as payload,created_at,note "
            +"from mybatis_mapping_probe where id=?",id);
        assertEquals(expected.get("id"),row.id());
        assertEquals(expected.get("space"),row.space());
        assertEquals(0,((BigDecimal)expected.get("amount")).compareTo(row.amount()));
        assertEquals(expected.get("payload"),row.payload());
        assertEquals(expected.get("created_at"),row.createdAt());
        assertNull(row.note(),"NULL 必须映射为 null 而不是空串");
        assertEquals(new BigDecimal("12.34"),row.amount());
    }

    @Test void singleZeroAndMultipleRowsAreDistinct(){
        String space=space("rows");
        assertNull(mapper.find(UUID.randomUUID()),"零行单值必须返回 null");
        assertEquals(0,mapper.list(space).size());
        for(int i=0;i<3;i++){
            jdbc.update("insert into mybatis_mapping_probe(id,space,amount,payload,created_at,note) "
                +"values(?,?,?,'{}'::jsonb,now()+interval '1 second',?)",UUID.randomUUID(),space,new BigDecimal(i+1),i==0?null:"n");
        }
        assertEquals(3,mapper.list(space).size());
    }

    @Test void repeatedStatementNeverServesStaleRows(){
        String space=space("cache");
        UUID id=UUID.randomUUID();
        jdbc.update("insert into mybatis_mapping_probe(id,space,amount,payload,created_at,note) "
            +"values(?,?,10.00,'{}'::jsonb,now(),null)",id,space);
        assertEquals(0,new BigDecimal("10.00").compareTo(mapper.find(id).amount()));
        jdbc.update("update mybatis_mapping_probe set amount=20.00 where id=?",id);
        assertEquals(0,new BigDecimal("20.00").compareTo(mapper.find(id).amount()),
            "同事务内 JDBC 写入后重复 mapper 查询必须重新查库（STATEMENT 缓存）");
        assertEquals(1,mapper.list(space).size());
    }

    @Test void statementTimeoutIsAppliedByDatabase(){
        var failure=assertThrows(org.springframework.dao.DataAccessException.class,()->mapper.slow());
        Throwable root=failure;
        while(root.getCause()!=null)root=root.getCause();
        assertTrue(root instanceof java.sql.SQLException error&&"57014".equals(error.getSQLState()),
            "超时必须由数据库取消（SQLSTATE 57014），实际："+root);
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
