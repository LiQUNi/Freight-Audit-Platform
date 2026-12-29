package com.example.freightaudit.security;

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
 * S01 mixed persistence: MyBatis owns read models only. The session factory is
 * built on the same tenant-scoped DataSource that JdbcTemplate wraps, so mapper
 * statements join the existing Spring transaction and its RLS context. Writes,
 * row locks, batch paths and checkpoints stay on Spring JDBC.
 */
@org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
@MapperScan(basePackages = {"com.example.freightaudit.dispute.mapper", "com.example.freightaudit.contract.mapper",
        "com.example.freightaudit.security.mapper", "com.example.freightaudit.authority.mapper",
        "com.example.freightaudit.ingestion.mapper", "com.example.freightaudit.reconciliation.mapper"},
        sqlSessionTemplateRef = "sqlSessionTemplate")
public class MyBatisPersistenceConfiguration {
    /** Explicit mapper locations; no component scan of repositories or second business DataSource. */
    public static final String MAPPER_LOCATIONS = "classpath*:mappers/*.xml";

    @Bean
    public SqlSessionFactory sqlSessionFactory(DataSource dataSource) throws Exception {
        return sessionFactory(dataSource);
    }

    @Bean
    public SqlSessionTemplate sqlSessionTemplate(SqlSessionFactory factory) {
        return new SqlSessionTemplate(factory);
    }

    /** Shared builder so integration tests exercise the same factory as the application. */
    public static SqlSessionFactory sessionFactory(DataSource dataSource) throws Exception {
        var resources = new PathMatchingResourcePatternResolver().getResources(MAPPER_LOCATIONS);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration());
        factory.setMapperLocations(resources);
        return factory.getObject();
    }

    /** No second-level cache and statement-scoped first-level cache keep JDBC updates visible. */
    public static Configuration configuration() {
        var configuration = new Configuration();
        configuration.setMapUnderscoreToCamelCase(false);
        configuration.setCallSettersOnNulls(true);
        configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);
        configuration.setCacheEnabled(false);
        configuration.setDefaultStatementTimeout(30);
        configuration.getTypeHandlerRegistry().register(java.util.UUID.class, org.apache.ibatis.type.JdbcType.OTHER,
                new UuidTypeHandler());
        return configuration;
    }
}
