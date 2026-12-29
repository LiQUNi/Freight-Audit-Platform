package com.example.freightaudit.dispute.security;

import javax.sql.DataSource;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * dispute 持久层：MyBatis 负责普通查询与 RLS 上下文绑定，金额写入、占用与行锁仍走 Spring JDBC。
 * SessionFactory 建在同一租户作用域 DataSource 上（TenantDataSource 代理），
 * mapper 语句加入既有 Spring 事务与 RLS 变量，不另建连接池或第二数据源。
 */
@org.springframework.context.annotation.Configuration(proxyBeanMethods=false)
@MapperScan(basePackages={"com.example.freightaudit.dispute.security.mapper","com.example.freightaudit.dispute.domain.mapper"},sqlSessionTemplateRef="sqlSessionTemplate")
public class MyBatisPersistenceConfiguration {
    public static final String MAPPER_LOCATIONS="classpath*:mappers/*.xml";
    @Bean public SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {return sessionFactory(dataSource);}
    @Bean public SqlSessionTemplate sqlSessionTemplate(SqlSessionFactory factory) {return new SqlSessionTemplate(factory);}
    public static SqlSessionFactory sessionFactory(DataSource dataSource) throws Exception {
        var resources=new PathMatchingResourcePatternResolver().getResources(MAPPER_LOCATIONS);
        var factory=new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration());
        factory.setMapperLocations(resources);
        return factory.getObject();
    }
    /** STATEMENT 一级缓存、禁二级缓存，保证同一事务内 JDBC 写入对 mapper 读立即可见。 */
    public static Configuration configuration() {
        var configuration=new Configuration();
        configuration.setMapUnderscoreToCamelCase(false);
        configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);
        configuration.setCacheEnabled(false);
        configuration.setCallSettersOnNulls(true);
        configuration.setDefaultStatementTimeout(30);
        configuration.getTypeHandlerRegistry().register(java.util.UUID.class,org.apache.ibatis.type.JdbcType.OTHER,new UuidTypeHandler());
        return configuration;
    }
}
