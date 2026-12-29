package com.example.freightaudit.ingestion;

import com.example.freightaudit.TestMappers;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** Independent real scheduler JVM; deliberately starts no web, model or document worker. */
public final class ReconciliationDispatchProcessProbe {
    public static void main(String[] args) throws Exception {
        var config=new HikariConfig();config.setJdbcUrl(System.getenv("S02_TEST_JDBC_URL"));
        config.setUsername(System.getenv("S02_TEST_DB_USER"));config.setPassword(System.getenv("S02_TEST_DB_PASSWORD"));
        config.setMaximumPoolSize(4);config.setMinimumIdle(0);
        try(var pool=new HikariDataSource(config)){
            var source=new TenantDataSource(pool);var jdbc=new JdbcTemplate(source);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
            boolean safe=jdbc.queryForObject("select not rolsuper and not rolbypassrls and not exists(select 1 from pg_class where relowner=r.oid) from pg_roles r where rolname=current_user",Boolean.class);
            if(!safe)throw new IllegalStateException("调度探针拒绝特权数据库账号");
            var tx=new TenantTransactions(new DataSourceTransactionManager(source),TestMappers.tenants(source),access);
            var mappers=TestMappers.p6b(source);
            var relations=new ParcelRelationRepository(mappers.relations(),tx);
            var dispatch=new ReconciliationDispatchRepository(mappers.dispatch(),tx,access,relations);
            var alerts=new AlertRepository(mappers.alerts(),new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            var importer=new ParcelRelationImportService(relations,access,alerts,dispatch);
            var worker=new ReconciliationDispatchWorker(dispatch,importer,access,true,false);
            try{
                System.out.println("S02_DISPATCH_READY roleSafe=true");System.out.flush();
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(90);
                while(System.nanoTime()<deadline){worker.poll();Thread.sleep(100);}
            }finally{worker.close();}
        }
    }
}
