package com.example.freightaudit.audit.security;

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
 * audit 读模型：MyBatis 只读；写、行锁、批量与 checkpoint 仍用 Spring JDBC。
 * SessionFactory 建在同一租户作用域 DataSource 上，mapper 语句加入既有事务与 RLS 上下文。
 */
@org.springframework.context.annotation.Configuration(proxyBeanMethods=false)
@MapperScan(basePackages={"com.example.freightaudit.audit.contract.mapper","com.example.freightaudit.audit.security.mapper","com.example.freightaudit.audit.ingestion.mapper","com.example.freightaudit.audit.reconciliation.mapper","com.example.freightaudit.audit.document.mapper","com.example.freightaudit.audit.batch.mapper","com.example.freightaudit.audit.domain.mapper"},sqlSessionTemplateRef="sqlSessionTemplate")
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
