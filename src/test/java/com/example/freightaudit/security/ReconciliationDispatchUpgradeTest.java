package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import com.zaxxer.hikari.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

class ReconciliationDispatchUpgradeTest {
    @Test void upgradeRetainsCheckpointAndQueuesOnlyCompatibleRecordedIdentities() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispatch_upgrade")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).target("37").load().migrate();
            var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
            try(var owner=new HikariDataSource(config)){
                var admin=new JdbcTemplate(owner);var runs=new ArrayList<UUID>();
                for(boolean compatible:List.of(true,false)){
                    UUID data=UUID.randomUUID(),input=UUID.randomUUID(),run=UUID.randomUUID();runs.add(run);
                    String space="user:upgrade_"+compatible;
                    admin.update("insert into dataset(id,space,name,kind,sha256,body,created_by) values(?,?,'upgrade','PARCEL_RELATIONS',?,'{}','fixture')",data,space,compatible?"a".repeat(64):"b".repeat(64));
                    admin.update("insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by) values(?,?,?,'TEST','UP','CN-US','STANDARD_PARCEL','CNY','FILE','fixture')",input,space,data);
                    admin.update("""
                        insert into audit_run(id,space,dataset_id,input_revision_id,status,rule_version,as_of_date,
                         chunk_offset,total_units,fencing_token,implementation_id,request_actor,request_kind,input_manifest)
                        values(?,?,?,?,'QUEUED','fixture',date '2026-12-17',500,1200,7,?,'fixture','IMPORT',?::jsonb)
                        """,run,space,data,input,compatible?"parcel-relations-chunked-3":"parcel-relations-chunked-1",
                        compatible?"{\"version\":1,\"resources\":[],\"digest\":\""+"a".repeat(64)+"\"}":null);
                }
                Flyway.configure().dataSource(owner).load().migrate();
                assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where run_id=? and generation=1 and actor='fixture'",Integer.class,runs.getFirst()));
                assertEquals(0,admin.queryForObject("select count(*) from reconciliation_dispatch where run_id=?",Integer.class,runs.getLast()));
                assertEquals("QUEUED",admin.queryForObject("select status from audit_run where id=?",String.class,runs.getFirst()));
                assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,runs.getLast()));
                for(UUID run:runs){
                    assertEquals(500,admin.queryForObject("select chunk_offset from audit_run where id=?",Integer.class,run));
                    assertEquals(7L,admin.queryForObject("select fencing_token from audit_run where id=?",Long.class,run));
                }
            }
        }
    }
}
