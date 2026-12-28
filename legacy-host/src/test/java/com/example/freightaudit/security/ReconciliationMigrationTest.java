package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.Json;
import com.example.freightaudit.TestMappers;
import com.zaxxer.hikari.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;

class ReconciliationMigrationTest {
    @Test void upgradePreservesLegacyRunAndResourceLocksHaveNoRuntimeTableGrantOrAdvisoryLimit() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("s02_migration")) {
            pg.start();
            var config=Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
            config.target("34").load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())) {
                var admin=new JdbcTemplate(owner);
                UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),run=UUID.randomUUID();
                String space="user:s02_upgrade",actor="s02_upgrade";
                admin.update("insert into app_user(username,password_hash,role,space) values(?,'unused','OWNER',?)",actor,space);
                admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'legacy S02 fixture','PARCEL_RELATIONS',repeat('1',64),'{}',?,?)",dataset,actor,space);
                admin.update("insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by) values(?,?,?,'TEST','C-UP','CN-US','STANDARD_PARCEL','CNY','FILE',?)",input,space,dataset,actor);
                admin.update("""
                    insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by,space,input_revision_id,
                     input_digest,implementation_id,chunk_offset,total_units,fencing_token,lease_owner,lease_expires_at)
                    values(?,?,'RUNNING','parcel-relations-1',date '2026-12-17',?,?,?,repeat('2',64),
                     'parcel-relations-chunked-1',500,1200,7,'legacy-worker',clock_timestamp()+interval '10 minutes')
                    """,run,dataset,actor,space,input);
                var before=admin.queryForMap("select * from audit_run where id=?",run);
                Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
                var after=admin.queryForMap("select * from audit_run where id=?",run);
                for(var entry:before.entrySet())assertEquals(entry.getValue(),after.get(entry.getKey()),entry.getKey());
                assertNull(after.get("input_manifest"),"old checkpoint is preserved but never silently upgraded");
                String role="s02_upgrade_runtime",password=UUID.randomUUID().toString();
                new RuntimeDatabaseProvisioner().grantRuntime(admin,true,role,password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,role);
                try(var runtime=pool(pg,role,password)) {
                    var jdbc=new JdbcTemplate(new TenantDataSource(runtime));
                    new RuntimeDatabaseGuard().requireRuntimeRole(jdbc,false,false).run(new DefaultApplicationArguments());
                    assertEquals(false,jdbc.queryForObject("select has_table_privilege(current_user,'reconciliation_resource_lock','INSERT')",Boolean.class));
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var tenant=access.worker(space,actor,null);
                    var tx=new TenantTransactions(new DataSourceTransactionManager(jdbc.getDataSource()),TestMappers.tenants(jdbc.getDataSource()),access);
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(tenant,()->jdbc.queryForObject(
                        "select audit_lock_reconciliation_resources('user:other','[\"S:foreign\"]'::jsonb)",Object.class)));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.write(tenant,()->jdbc.queryForObject(
                        "select audit_assert_reconciliation_writable('user:other','[\"S:foreign\"]'::jsonb)",Object.class)));
                    var resources=Json.MAPPER.createArrayNode();
                    for(int i=0;i<100000;i++)resources.add("S:"+new UUID(35,i));
                    tx.write(tenant,()->jdbc.queryForObject("select audit_lock_reconciliation_resources(?,?::jsonb)",Object.class,
                        space,Json.write(resources)));
                    assertEquals(100000,admin.queryForObject("select count(*) from reconciliation_resource_lock where space=?",Integer.class,space));
                    assertEquals(0,admin.queryForObject("select count(*) from reconciliation_resource_lock where space='user:other'",Integer.class));
                    assertEquals(0,tx.read(tenant,()->jdbc.queryForObject("select count(*) from audit_run where space='user:other'",Integer.class)));
                }
            }
        }
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
