package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.TestMappers;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P1-B / P1-02（T01、T05 子集）：legacy 的 set_config 迁入 TenantContextMapper 后，
 * 绑定仍发生在当前事务的连接上；is_local=true 的超时/租户变量不残留到复用连接的下一个事务。
 */
class TenantContextMapperTest {
    @Test void bindsScopeAndTimeoutsInTheCurrentTransactionOnly() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("p1b_tenant_context")){
            pg.start();
            var config=new HikariConfig();
            config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
            config.setMaximumPoolSize(1);config.setMinimumIdle(0);
            try(var pool=new HikariDataSource(config)){
                var jdbc=new JdbcTemplate(pool);
                var mapper=TestMappers.tenants(pool);
                var tx=new TransactionTemplate(new DataSourceTransactionManager(pool));
                tx.execute(status->{
                    mapper.bindScope("user:p1b","alice");
                    mapper.bindTimeouts("1500");
                    assertEquals("user:p1b",jdbc.queryForObject("select current_setting('audit.tenant',true)",String.class),
                        "mapper 绑定必须在同事务同连接生效");
                    assertEquals("alice",jdbc.queryForObject("select current_setting('audit.actor',true)",String.class));
                    assertEquals("1500",jdbc.queryForObject(
                        "select setting from pg_settings where name='statement_timeout'",String.class));
                    assertEquals("1500",jdbc.queryForObject(
                        "select setting from pg_settings where name='idle_in_transaction_session_timeout'",String.class));
                    return null;
                });
                tx.execute(status->{
                    assertEquals("",jdbc.queryForObject("select current_setting('audit.tenant',true)",String.class),
                        "max=1 复用同一连接时不得残留上一事务租户");
                    assertEquals("0",jdbc.queryForObject(
                        "select setting from pg_settings where name='statement_timeout'",String.class));
                    return null;
                });
            }
        }
    }
}
