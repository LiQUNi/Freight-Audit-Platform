package com.example.freightaudit.identity.security;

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
 * identity 持久层：MyBatis 负责目录查询与租户/动作变量的语句内绑定，身份权威写入与撤权序号仍走 Spring JDBC。
 * SessionFactory 使用应用自身的 DataSource（与事务管理器同源）。
 */
@org.springframework.context.annotation.Configuration(proxyBeanMethods=false)
@MapperScan(basePackages={"com.example.freightaudit.identity.security.mapper",
        "com.example.freightaudit.identity.authority.mapper",
        "com.example.freightaudit.identity.directory.mapper",
        "com.example.freightaudit.identity.web.mapper"},sqlSessionTemplateRef="sqlSessionTemplate")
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
