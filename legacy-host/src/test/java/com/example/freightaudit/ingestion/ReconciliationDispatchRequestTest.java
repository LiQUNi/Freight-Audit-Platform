package com.example.freightaudit.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.ingestion.ReconciliationRunTest.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.freightaudit.reconciliation.ReconciliationDispatchRepository;

class ReconciliationDispatchRequestTest {
    @BeforeAll static void database(){ReconciliationRunTest.start();}
    @AfterAll static void stop(){ReconciliationRunTest.stop();}
    @AfterEach void clear(){org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    @Test void requestsJoinGenerationAndOuterBusinessFailureRollsBackIntent() throws Exception {
        try(var s=scope("dispatch_request","dispatch_request_owner")) {
            var admin=new JdbcTemplate(s.owner);
            admin.execute("grant select,insert,update,delete on reconciliation_dispatch,reconciliation_outbox to "+s.role);
            contract(admin,"user:dispatch_request_owner","TEST","C-RUN");
            login(s.access,"dispatch_request_owner");
            var warehouse=warehouse(2);var bills=bills(2);
            String hash=Objects.toString(s.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=(UUID)s.importer.confirm("dispatch fixture","TEST","C-RUN",warehouse,bills,hash).get("id");
            var tenant=s.access.current();
            UUID run=s.relations.inWrite(tenant,()->s.importer.prepareRun(tenant,input));
            var repository=new ReconciliationDispatchRepository(com.example.freightaudit.TestMappers.p6b(s.jdbc.getDataSource()).dispatch(),s.tx,s.access,s.relations);
            assertThrows(IllegalStateException.class,()->s.tx.write(tenant,()->{
                repository.request(tenant,run,"RECALCULATE");
                throw new IllegalStateException("synthetic business failure after dispatch insert");
            }));
            assertEquals(0,admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Integer.class,tenant.tenant()));
            UUID first=repository.request(tenant,run,"RECALCULATE");
            assertEquals(first,repository.request(tenant,run,"RECALCULATE"));
            var row=admin.queryForMap("select * from reconciliation_dispatch where id=?",first);
            assertEquals(1L,((Number)row.get("generation")).longValue());
            assertEquals(tenant.actor(),row.get("actor"));
            assertEquals("READY",row.get("state"));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='RECONCILIATION_DISPATCH_REQUESTED'",Integer.class,tenant.tenant()));
            UUID resumed=repository.request(tenant,run,"RESUME");
            assertNotEquals(first,resumed);
            assertEquals(2L,admin.queryForObject("select generation from reconciliation_dispatch where id=?",Long.class,resumed));
            assertEquals("DEAD",admin.queryForObject("select state from reconciliation_dispatch where id=?",String.class,first));
            assertEquals(resumed,repository.request(tenant,run,"RESUME"),"same pending resume must remain idempotent");
            admin.update("update audit_run set status='FAILED' where id=?",run);
            admin.update("update reconciliation_dispatch set state='DEAD' where id=?",resumed);
            UUID fresh=s.relations.inWrite(tenant,()->s.importer.prepareRun(tenant,input));
            repository.request(tenant,fresh,"RECALCULATE");
            assertThrows(ConcurrentModificationException.class,()->repository.request(tenant,run,"RESUME"));
            assertEquals(2L,admin.queryForObject("select max(generation) from reconciliation_dispatch where run_id=?",Long.class,run));
        }
    }
    @Test void fullTenantQueueRejectsWholeRunPreparationWithoutOrphanIntent() throws Exception {
        try(var s=scope("dispatch_full","dispatch_full_owner")){
            var admin=new JdbcTemplate(s.owner);admin.execute("grant select,insert,update,delete on reconciliation_dispatch,reconciliation_outbox to "+s.role);
            contract(admin,"user:dispatch_full_owner","TEST","C-RUN");login(s.access,"dispatch_full_owner");
            var warehouse=warehouse(2);var bills=bills(2);
            String hash=Objects.toString(s.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=(UUID)s.importer.confirm("capacity fixture","TEST","C-RUN",warehouse,bills,hash).get("id");
            UUID data=admin.queryForObject("select dataset_id from parcel_input_revision where id=?",UUID.class,input);
            var tenant=s.access.current();
            admin.update("""
                with queued as (
                 insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date,initiated_by)
                 select gen_random_uuid(),?,?,'QUEUED','capacity',date '2026-12-17','fixture' from generate_series(1,1000)
                 returning id,space
                ) insert into reconciliation_dispatch(space,run_id,generation,actor,trigger_kind)
                 select space,id,1,'fixture','IMPORT' from queued
                """,tenant.tenant(),data);
            int before=admin.queryForObject("select count(*) from audit_run where space=?",Integer.class,tenant.tenant());
            var repository=new ReconciliationDispatchRepository(com.example.freightaudit.TestMappers.p6b(s.jdbc.getDataSource()).dispatch(),s.tx,s.access,s.relations);
            assertThrows(IllegalStateException.class,()->s.tx.write(tenant,()->{
                UUID run=s.importer.prepareRun(tenant,input);repository.request(tenant,run,"RECALCULATE");return run;
            }));
            assertEquals(before,admin.queryForObject("select count(*) from audit_run where space=?",Integer.class,tenant.tenant()));
            assertEquals(1000,admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Integer.class,tenant.tenant()));
            assertEquals(0,admin.queryForObject("select count(*) from audit_run where input_revision_id=? and status in ('QUEUED','RUNNING')",Integer.class,input));
        }
    }
}
