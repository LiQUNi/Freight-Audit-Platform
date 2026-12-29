package com.example.freightaudit.ingestion;

import com.example.freightaudit.TestMappers;
import com.example.freightaudit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** Test subprocess: invokes the real runtime-role recovery path; no web/document worker starts. */
public final class ReconciliationRecoveryProbe {
    public static void main(String[] args) throws Exception{
        var config=new HikariConfig();
        config.setJdbcUrl(System.getenv("S02_TEST_JDBC_URL"));
        config.setUsername(System.getenv("S02_TEST_DB_USER"));
        config.setPassword(System.getenv("S02_TEST_DB_PASSWORD"));
        config.setMaximumPoolSize(2);config.setMinimumIdle(0);
        try(var pool=new HikariDataSource(config)){
            var source=new TenantDataSource(pool);var jdbc=new JdbcTemplate(source);
            var tx=new TenantTransactions(new DataSourceTransactionManager(source),TestMappers.tenants(source),new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc)));
            int recovered=new ParcelRelationRepository(TestMappers.p6b(source).relations(),tx).recoverRuns();
            System.out.println("S02_RECOVERED="+recovered);
        }
    }
}
