package com.example.freightaudit.dispute.security;

import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为所有 JDBC 连接绑定 RLS 上下文（与 audit/document 同一语义）。 */
@Configuration(proxyBeanMethods=false)
public class TenantDatabaseConfiguration {
    @Bean static BeanPostProcessor tenantConnections() {
        return new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){
                return name.equals("dataSource")&&bean instanceof DataSource source&&!(bean instanceof TenantDataSource)?new TenantDataSource(source):bean;
            }
        };
    }
}
