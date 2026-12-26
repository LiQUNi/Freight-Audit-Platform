package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import com.example.freightaudit.Json;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.ingestion.ParcelRelationImportService;
import com.zaxxer.hikari.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(properties={"audit.identity.mode=embedded","spring.flyway.enabled=false","spring.batch.jdbc.initialize-schema=never","audit.model-key=","audit.schedule.enabled=false","management.tracing.export.otlp.enabled=false"})
class ReconciliationAsyncHttpTest {
    static PostgreSQLContainer<?> pg;
    static HikariDataSource owner;
    static JdbcTemplate admin;
    @Autowired WebApplicationContext application;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("async_http");pg.start();
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(pg.getUsername());config.setPassword(pg.getPassword());
        owner=new HikariDataSource(config);admin=new JdbcTemplate(owner);
        Flyway.configure().dataSource(owner).load().migrate();
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/batch/core/schema-postgresql.sql")).execute(owner);
        String password=UUID.randomUUID().toString();
        new RuntimeDatabaseProvisioner().grantRuntime(admin,true,"async_runtime",password).run(new DefaultApplicationArguments());
        com.example.freightaudit.support.IdentityFunctionGrants.grant(admin,"async_runtime");
        properties.add("spring.datasource.url",pg::getJdbcUrl);properties.add("spring.datasource.username",()->"async_runtime");properties.add("spring.datasource.password",()->password);
    }
    @AfterAll static void close(){if(owner!=null)owner.close();if(pg!=null)pg.stop();}
    private static void seed(String name){
        String space="user:"+name;
        admin.update("insert into app_user(username,password_hash,role,space) values(?,'unused','OWNER',?)",name,space);
        var terms=new ContractTerms("TEST","C-ASYNC",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,true,"synthetic remote evidence",1200,800,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
        admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by) values(?,?,'TEST','C-ASYNC',date '2026-01-01',date '2026-12-31',5000,?::jsonb,?,'PUBLISHED',now(),?)",UUID.randomUUID(),space,Json.write(terms.toJson()),name,name);
    }
    @Test void ordinaryOwnerGetsDurable202ThenWorkerPublishesAndDuplicateKeeps200() throws Exception {
        String name="async_owner";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String preview=mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String hash=Json.s(Json.parse(preview),"hash");
        var response=mvc.perform(form("import").param("name","async fixture").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED")).andReturn();
        var body=Json.parse(response.getResponse().getContentAsString());UUID run=UUID.fromString(body.path("run").asText());
        assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where run_id=?",Integer.class,run));
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while(admin.queryForObject("select count(*) from audit_run r join reconciliation_dispatch d on d.space=r.space and d.run_id=r.id where r.id=? and r.status='COMPLETED' and d.state='DONE'",Integer.class,run)!=1&&System.nanoTime()<deadline)Thread.sleep(50);
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        assertEquals("DONE",admin.queryForObject("select state from reconciliation_dispatch where run_id=?",String.class,run));
        assertEquals(run,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,UUID.fromString(body.path("id").asText())));
        mvc.perform(get("/api/relations/runs/"+run).with(user(name).roles("OWNER"))).andExpect(status().isOk()).andExpect(jsonPath("$.offset").value(1));
        mvc.perform(form("import").param("name","duplicate").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
        mvc.perform(form("import").param("name","csrf missing").param("confirmation",hash).with(user(name).roles("OWNER"))).andExpect(status().isForbidden());
    }
    @Test void revokedAfter202CannotExecuteAndAuthorizedResumeCreatesNewGeneration() throws Exception {
        String name="async_revoked";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=Json.s(Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        var gate=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(owner));
        UUID run=gate.execute(status->{
            admin.queryForObject("select pg_advisory_xact_lock(824701,2)",Object.class);
            try{
                var response=mvc.perform(form("import").param("name","revocation fixture").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
                    .andExpect(status().isAccepted()).andReturn();
                UUID value=UUID.fromString(Json.parse(response.getResponse().getContentAsString()).path("run").asText());
                admin.update("update app_user set enabled=false where username=?",name);
                return value;
            }catch(Exception failure){throw new IllegalStateException(failure);}
        });
        waitDispatch(run,"DEAD");
        assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
        assertEquals(1,admin.queryForObject("select count(*) from audit_alert where space=? and code='RUN_DISPATCH_FAILED'",Integer.class,"user:"+name));
        mvc.perform(post("/api/relations/runs/"+run+"/resume").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isForbidden());
        admin.update("update app_user set enabled=true where username=?",name);
        mvc.perform(post("/api/relations/runs/"+run+"/resume").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isAccepted());
        waitDispatch(run,"DONE");
        assertEquals(2L,admin.queryForObject("select max(generation) from reconciliation_dispatch where run_id=?",Long.class,run));
        assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
    }
    private static void waitDispatch(UUID run,String state) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while(!state.equals(admin.queryForObject("select state from reconciliation_dispatch where run_id=? order by generation desc limit 1",String.class,run))&&System.nanoTime()<deadline)Thread.sleep(50);
        assertEquals(state,admin.queryForObject("select state from reconciliation_dispatch where run_id=? order by generation desc limit 1",String.class,run));
    }
    @Test void secondAffectedIntentFailureRollsBackAdjustmentAndAllRuns() throws Exception {
        String name="atomic_owner",space="user:"+name;seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        for(String bill:List.of("OCT1,L1,ASYNC1,BASE,500,6960","NOV1,L1,ASYNC1,SUPPLEMENT:OCT1/L1,500,200")){
            String hash=Json.s(Json.parse(mvc.perform(form("preview",bill).with(user(name).roles("OWNER")).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
            var response=mvc.perform(form("import",bill).param("name","atomic fixture").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
                .andExpect(status().isAccepted()).andReturn();
            waitDispatch(UUID.fromString(Json.parse(response.getResponse().getContentAsString()).path("run").asText()),"DONE");
        }
        UUID adjustment=admin.queryForObject("select id from charge_adjustment where space=?",UUID.class,space);
        var before=admin.queryForMap("select * from charge_adjustment where id=?",adjustment);
        int runs=admin.queryForObject("select count(*) from audit_run where space=?",Integer.class,space);
        int intents=admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Integer.class,space);
        var published=admin.queryForList("select published_run_id from parcel_input_revision where space=? order by id",UUID.class,space);
        admin.execute("""
            create function test_second_dispatch_failure() returns trigger language plpgsql as $$
            begin
             if new.space='user:atomic_owner' and new.trigger_kind='ADJUST_CONFIRM' and exists(
              select 1 from reconciliation_dispatch where space=new.space and trigger_kind='ADJUST_CONFIRM') then
               raise exception 'synthetic second affected dispatch failure';
             end if;
             return new;
            end $$;
            create trigger test_second_dispatch_failure before insert on reconciliation_dispatch
             for each row execute function test_second_dispatch_failure();
            """);
        try{
            assertThrows(jakarta.servlet.ServletException.class,()->mvc.perform(post("/api/relations/adjustments/"+adjustment+"/confirm")
                .param("reason","合成故障测试补收关联").with(user(name).roles("OWNER")).with(csrf()))
                .andDo(result->System.out.println("S02_FAILPOINT_RESPONSE="+result.getResponse().getStatus()+" "+result.getResponse().getContentAsString())));
            assertEquals(before,admin.queryForMap("select * from charge_adjustment where id=?",adjustment));
            assertEquals(runs,admin.queryForObject("select count(*) from audit_run where space=?",Integer.class,space));
            assertEquals(intents,admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Integer.class,space));
            assertEquals(published,admin.queryForList("select published_run_id from parcel_input_revision where space=? order by id",UUID.class,space));
        }finally{
            admin.execute("drop trigger test_second_dispatch_failure on reconciliation_dispatch");
            admin.execute("drop function test_second_dispatch_failure()");
        }
        var accepted=mvc.perform(post("/api/relations/adjustments/"+adjustment+"/confirm").param("reason","恢复后真实补收关联")
            .with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isAccepted()).andReturn();
        var result=Json.parse(accepted.getResponse().getContentAsString());assertEquals(2,result.path("runs").size());
        for(var run:result.path("runs"))waitDispatch(UUID.fromString(run.asText()),"DONE");
        assertEquals("CONFIRMED",admin.queryForObject("select state from charge_adjustment where id=?",String.class,adjustment));
    }
    @Test void importDispatchFailureRollsBackOriginalsSourcesRunAndIntentTogether() throws Exception {
        String name="import_fault_owner",space="user:"+name;seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=Json.s(Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        admin.execute("""
            create function test_import_dispatch_failure() returns trigger language plpgsql as $$
            begin
             if new.space='user:import_fault_owner' then raise exception 'synthetic import dispatch failure'; end if;
             return new;
            end $$;
            create trigger test_import_dispatch_failure before insert on reconciliation_dispatch
             for each row execute function test_import_dispatch_failure();
            """);
        try{
            assertThrows(jakarta.servlet.ServletException.class,()->mvc.perform(form("import").param("name","failed import")
                .param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf())));
            for(String table:List.of("dataset","parcel_input_revision","parcel_shipment","parcel_shipment_revision",
                "carrier_statement","charge_line","charge_revision","source_document","audit_run","reconciliation_dispatch"))
                assertEquals(0,admin.queryForObject("select count(*) from "+table+" where space=?",Integer.class,space),table);
        }finally{
            admin.execute("drop trigger test_import_dispatch_failure on reconciliation_dispatch");
            admin.execute("drop function test_import_dispatch_failure()");
        }
    }
    @Test void queuedCancelBeatsDispatcherClaimAndCannotPublishNewInput() throws Exception {
        String name="queued_cancel_owner";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=Json.s(Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        UUID run=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(owner)).execute(status->{
            admin.queryForObject("select pg_advisory_xact_lock(824701,2)",Object.class);
            try{
                var response=mvc.perform(form("import").param("name","cancel fixture").param("confirmation",hash).with(user(name).roles("OWNER")).with(csrf()))
                    .andExpect(status().isAccepted()).andReturn();
                UUID value=UUID.fromString(Json.parse(response.getResponse().getContentAsString()).path("run").asText());
                UUID input=admin.queryForObject("select input_revision_id from audit_run where id=?",UUID.class,value);
                mvc.perform(get("/api/cases/eligible").param("input",input.toString()).with(user(name).roles("OWNER")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
                mvc.perform(post("/api/relations/runs/"+value+"/cancel").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isOk());
                return value;
            }catch(Exception failure){throw new IllegalStateException(failure);}
        });
        waitDispatch(run,"DONE");
        assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
        assertEquals(0,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
        assertNull(admin.queryForObject("select published_run_id from parcel_input_revision where space=?",UUID.class,"user:"+name));
        mvc.perform(post("/api/relations/runs/"+run+"/resume").with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isBadRequest());
    }
    @Test void queuedRecalculationKeepsOldPublishedResultAndItsLegalCaseAllocation() throws Exception {
        String name="old_case_owner";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=Json.s(Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        var imported=Json.parse(mvc.perform(form("import").param("name","old case fixture").param("confirmation",hash)
            .with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        UUID input=UUID.fromString(imported.path("id").asText()),old=UUID.fromString(imported.path("run").asText());waitDispatch(old,"DONE");
        UUID next=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(owner)).execute(status->{
            admin.queryForObject("select pg_advisory_xact_lock(824701,2)",Object.class);
            try{
                var response=Json.parse(mvc.perform(post("/api/relations/"+input+"/recalculate").with(user(name).roles("OWNER")).with(csrf()))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
                assertEquals(old,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
                mvc.perform(get("/api/relations/"+input).with(user(name).roles("OWNER")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(true)).andExpect(jsonPath("$.run.status").value("QUEUED"));
                var eligible=Json.parse(mvc.perform(get("/api/cases/eligible").param("input",input.toString()).with(user(name).roles("OWNER")))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
                assertEquals(1,eligible.size());
                mvc.perform(post("/api/cases").param("assessment",eligible.get(0).path("id").asText()).param("amount","9.12")
                    .param("title","旧发布差额案件").param("reason","按既有已发布差额确认申诉")
                    .with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isOk());
                return UUID.fromString(response.path("runs").get(0).asText());
            }catch(Exception failure){throw new IllegalStateException(failure);}
        });
        waitDispatch(next,"DONE");
        assertEquals(1,admin.queryForObject("select count(*) from dispute_case where space=?",Integer.class,"user:"+name));
        assertEquals(0,new java.math.BigDecimal("9.12").compareTo(admin.queryForObject("select sum(amount) from case_allocation where space=? and state='RESERVED'",java.math.BigDecimal.class,"user:"+name)));
    }
    @Test void concurrentIdenticalImportsJoinOnePendingRunWithoutRewritingSources() throws Exception {
        String name="concurrent_import_owner";seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        String hash=Json.s(Json.parse(mvc.perform(form("preview").with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        admin.execute("""
            create function test_concurrent_import_gate() returns trigger language plpgsql as $$
            begin
             if new.space='user:concurrent_import_owner' then perform pg_advisory_xact_lock(824701,99); end if;
             return new;
            end $$;
            create trigger test_concurrent_import_gate before insert on dataset for each row execute function test_concurrent_import_gate();
            """);
        try(var blocker=owner.getConnection();var statement=blocker.createStatement();var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            blocker.setAutoCommit(false);statement.execute("select pg_advisory_xact_lock(824701,99)");
            UUID run=new org.springframework.transaction.support.TransactionTemplate(new DataSourceTransactionManager(owner)).execute(status->{
                admin.queryForObject("select pg_advisory_xact_lock(824701,2)",Object.class);
                var futures=new ArrayList<java.util.concurrent.Future<MvcResult>>();
                for(int i=0;i<2;i++)futures.add(pool.submit(()->mvc.perform(form("import").param("name","concurrent fixture").param("confirmation",hash)
                    .with(user(name).roles("OWNER")).with(csrf())).andReturn()));
                try{
                    long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
                    while(admin.queryForObject("select count(*) from pg_stat_activity where wait_event='advisory'",Integer.class)<2&&System.nanoTime()<deadline)Thread.sleep(20);
                    assertTrue(admin.queryForObject("select count(*) from pg_stat_activity where wait_event='advisory'",Integer.class)>=2,"both imports must reach the actual DB insertion boundary");
                    blocker.rollback();
                    UUID same=null;
                    for(var future:futures){
                        var result=future.get(20,java.util.concurrent.TimeUnit.SECONDS);
                        assertEquals(202,result.getResponse().getStatus(),result.getResponse().getContentAsString());
                        UUID value=UUID.fromString(Json.parse(result.getResponse().getContentAsString()).path("run").asText());
                        if(same==null)same=value;else assertEquals(same,value);
                    }
                    return same;
                }catch(Exception failure){throw new IllegalStateException(failure);}
                finally{try{blocker.rollback();}catch(java.sql.SQLException failure){throw new IllegalStateException("failed to release synthetic import gate",failure);}}
            });
            waitDispatch(run,"DONE");
            assertEquals(1,admin.queryForObject("select count(*) from parcel_input_revision where space=?",Integer.class,"user:"+name));
            assertEquals(1,admin.queryForObject("select count(*) from reconciliation_dispatch where space=?",Integer.class,"user:"+name));
        }finally{
            admin.execute("drop trigger test_concurrent_import_gate on dataset");admin.execute("drop function test_concurrent_import_gate()");
        }
    }
    @Test void actualPostgresTransientFailureKeepsFiveHundredCheckpointAndRetriesOnce() throws Exception {
        String name="transient_owner",space="user:"+name;seed(name);
        var mvc=MockMvcBuilders.webAppContextSetup(application).apply(springSecurity()).build();
        var warehouse=new StringBuilder();var bill=new StringBuilder();
        for(int i=0;i<1200;i++){
            warehouse.append("TRANS").append(i).append(",2026-10-15,500,10,10,10,否,否\n");
            bill.append("OCT1,L").append(i).append(",TRANS").append(i).append(",BASE,500,6960\n");
        }
        String hash=Json.s(Json.parse(mvc.perform(form("preview",bill.toString(),warehouse.toString()).with(user(name).roles("OWNER")).with(csrf()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()),"hash");
        admin.execute("""
            create sequence test_transient_row;
            create function test_transient_chunk_failure() returns trigger language plpgsql as $$
            begin
             if new.space='user:transient_owner' then
              if nextval('test_transient_row')=501 then raise exception 'synthetic real serialization failure' using errcode='40001'; end if;
             end if;
             return new;
            end $$;
            create trigger test_transient_chunk_failure before insert on charge_assessment for each row execute function test_transient_chunk_failure();
            """);
        assertEquals(false,admin.queryForObject("select has_sequence_privilege('async_runtime','test_transient_row','USAGE')",Boolean.class));
        admin.execute("grant usage,select on sequence test_transient_row to async_runtime");
        try{
            var response=mvc.perform(form("import",bill.toString(),warehouse.toString()).param("name","transient checkpoint fixture").param("confirmation",hash)
                .with(user(name).roles("OWNER")).with(csrf())).andExpect(status().isAccepted()).andReturn();
            UUID run=UUID.fromString(Json.parse(response.getResponse().getContentAsString()).path("run").asText());
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
            boolean checkpoint=false;
            while(System.nanoTime()<deadline){
                var current=admin.queryForMap("select r.chunk_offset,d.state from audit_run r join reconciliation_dispatch d on d.space=r.space and d.run_id=r.id where r.id=?",run);
                if(((Number)current.get("chunk_offset")).intValue()==500&&"READY".equals(current.get("state"))){checkpoint=true;break;}
                if("DEAD".equals(current.get("state")))break;
                Thread.sleep(50);
            }
            assertTrue(checkpoint,()->"real SQLSTATE 40001 must preserve the second-chunk retry: "+admin.queryForMap("select r.status,r.error,r.chunk_offset,r.total_units,d.state,d.attempts,d.last_error_code from audit_run r join reconciliation_dispatch d on d.space=r.space and d.run_id=r.id where r.id=?",run));
            assertEquals(500,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
            waitDispatch(run,"DONE");
            assertEquals(2,admin.queryForObject("select attempts from reconciliation_dispatch where run_id=?",Integer.class,run));
            assertEquals(2L,admin.queryForObject("select fencing_token from audit_run where id=?",Long.class,run));
            assertEquals(1200,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
            assertEquals(1200,admin.queryForObject("select count(distinct charge_revision_id) from charge_assessment where run_id=?",Integer.class,run));
            assertEquals(0,admin.queryForObject("select count(*) from audit_alert where space=? and state<>'RESOLVED'",Integer.class,space));
        }finally{
            admin.execute("drop trigger test_transient_chunk_failure on charge_assessment");admin.execute("drop function test_transient_chunk_failure()");admin.execute("drop sequence test_transient_row");
        }
    }
    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder form(String action){
        return form(action,"OCT1,L1,ASYNC1,BASE,500,6960");
    }
    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder form(String action,String bill){
        return form(action,bill,"ASYNC1,2026-10-15,500,10,10,10,否,否");
    }
    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder form(String action,String bill,String warehouse){
        return multipart("/api/relations/"+action)
            .file(new MockMultipartFile("warehouse","warehouse.csv","text/csv",(ParcelRelationImportService.WAREHOUSE_HEADER+"\n"+warehouse+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .file(new MockMultipartFile("bills","bills.csv","text/csv",(ParcelRelationImportService.BILLS_HEADER+"\n"+bill+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .param("carrier","TEST").param("contract","C-ASYNC");
    }
}
