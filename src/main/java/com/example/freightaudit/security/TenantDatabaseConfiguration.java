package com.example.freightaudit.security;

import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.*;

@Configuration
public class TenantDatabaseConfiguration {
    @Bean static BeanPostProcessor tenantConnections() {
        return new BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){
                return name.equals("dataSource")&&bean instanceof DataSource source&&!(bean instanceof TenantDataSource)?new TenantDataSource(source):bean;
            }
        };
    }
}
