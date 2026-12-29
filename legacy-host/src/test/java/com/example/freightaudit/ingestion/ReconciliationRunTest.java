package com.example.freightaudit.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.TestMappers;
import com.example.freightaudit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockMultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * D09: a quantified confirmation runs in leased chunks. Only the current generation can
 * commit, a checkpoint survives interruption, and results become visible atomically.
 */
class ReconciliationRunTest {
    static PostgreSQLContainer<?> pg;
    @BeforeAll static void start(){
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_reconciliation_runs");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}
    @AfterEach void clear(){SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}

    static HikariDataSource pool(String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(4);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
    static final class Scope implements AutoCloseable {
        final String role;final HikariDataSource owner,runtime;final TenantAccess access;final JdbcTemplate jdbc;
        final TenantTransactions tx;final ParcelRelationRepository relations;final ParcelRelationImportService importer;
        final AlertRepository alerts;final io.micrometer.core.instrument.simple.SimpleMeterRegistry meter;
        Scope(String role,HikariDataSource owner,HikariDataSource runtime,TenantAccess access,JdbcTemplate jdbc,TenantTransactions tx,
                ParcelRelationRepository relations,ParcelRelationImportService importer,AlertRepository alerts,
                io.micrometer.core.instrument.simple.SimpleMeterRegistry meter){
            this.role=role;this.owner=owner;this.runtime=runtime;this.access=access;this.jdbc=jdbc;this.tx=tx;this.relations=relations;
            this.importer=importer;this.alerts=alerts;this.meter=meter;
        }
        public void close(){runtime.close();owner.close();}
    }
    static Scope scope(String prefix,String... users) throws Exception {
        HikariDataSource owner=pool(pg.getUsername(),pg.getPassword());var admin=new JdbcTemplate(owner);
        String role=prefix+"_runtime",password=UUID.randomUUID().toString();
        admin.execute("create role "+role+" login password '"+password+"' nosuperuser nobypassrls");
        admin.execute("grant usage on schema public to "+role);
        admin.execute("grant select,insert,update,delete on tariff_version,tariff_candidate,tariff_candidate_page,"
            +"tariff_candidate_block,tariff_field_review,source_document,audit_event,audit_alert,audit_run,dataset,parcel_input_revision,"
            +"parcel_shipment,parcel_shipment_revision,carrier_statement,charge_line,charge_revision,input_charge,"
            +"charge_adjustment,expected_charge,charge_assessment,charge_finding,charge_duplicate_review,confirmed_difference,"
            +"case_allocation,dispute_case,audit_run_directory to "+role);
        admin.execute("grant usage,select on all sequences in schema public to "+role);
        admin.execute("grant execute on all functions in schema public to "+role);
        for(String user:users)admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",user,"user:"+user);
        var runtime=pool(role,password);var scoped=new TenantDataSource(runtime);
        var jdbc=new JdbcTemplate(scoped);var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
        var tx=new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access);
        var mappers=TestMappers.p6b(scoped);
        var relations=new ParcelRelationRepository(mappers.relations(),tx);
        var meter=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var alerts=new AlertRepository(mappers.alerts(),meter);
        var importer=new ParcelRelationImportService(relations,access,alerts);
        return new Scope(role,owner,runtime,access,jdbc,tx,relations,importer,alerts,meter);
    }
    static void login(TenantAccess access,String user){
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user,null,List.of()));
        // V3-03-C：连接期不再查身份表，测试直读时显式绑定已解析租户。
        com.example.freightaudit.security.IdentityContext.clear();
        com.example.freightaudit.security.IdentityContext.open("user:"+user,user,null);
    }
    static void contract(JdbcTemplate admin,String space,String carrier,String contract){
        var terms=new ContractTerms(carrier,contract,ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,true,"偏远地区以承运商公布清单为准",1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
        admin.update("""
            insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
            values(?,?,?,?,date '2026-01-01',date '2026-12-31',5000,?::jsonb,?,'PUBLISHED',now(),?)
            """,UUID.randomUUID(),space,carrier,contract,com.example.freightaudit.Json.write(terms.toJson()),"fixture","fixture");
    }
    static MockMultipartFile warehouse(int rows){
        var text=new StringBuilder(ParcelRelationImportService.WAREHOUSE_HEADER).append('\n');
        for(int i=0;i<rows;i++)text.append(String.format(Locale.ROOT,"CN%06d,2026-10-15,500,10,10,10,否,否%n",i));
        return new MockMultipartFile("warehouse","warehouse.csv","text/csv",text.toString().getBytes(StandardCharsets.UTF_8));
    }
    static MockMultipartFile bills(int rows){
        var text=new StringBuilder(ParcelRelationImportService.BILLS_HEADER).append('\n');
        for(int i=0;i<rows;i++)text.append(String.format(Locale.ROOT,"OCT1,L%06d,CN%06d,BASE,500,6960%n",i,i));
        return new MockMultipartFile("bills","bills.csv","text/csv",text.toString().getBytes(StandardCharsets.UTF_8));
    }
    /** Crashes on the second chunk, so the first chunk is durable and the rest is not. */
    static final class CrashingImporter extends ParcelRelationImportService {
        private int calls;
        CrashingImporter(ParcelRelationRepository relations,TenantAccess access,AlertRepository alerts){super(relations,access,alerts);}
        @Override int rateChunk(TenantContext tenant,UUID run,UUID input,int offset,int limit){
            if(++calls==2)throw new IllegalStateException("injected crash");
            return super.rateChunk(tenant,run,input,offset,limit);
        }
    }

    @Test void interruptedRunResumesFromCheckpointAndPublishesAtomically() throws Exception {
        try(var scope=scope("d09resume","d09_resume")){
            var admin=new JdbcTemplate(scope.owner);
            contract(admin,"user:d09_resume","TEST","C-RUN");
            login(scope.access,"d09_resume");
            var crashing=new CrashingImporter(scope.relations,scope.access,scope.alerts);
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var failure=assertThrows(IllegalStateException.class,
                ()->crashing.confirm("D09 中断","TEST","C-RUN",warehouse,bills,hash));
            assertTrue(failure.getMessage().contains("injected crash"),failure.getMessage());
            UUID input=admin.queryForObject("select id from parcel_input_revision where space='user:d09_resume'",UUID.class);
            UUID run=admin.queryForObject("select id from audit_run where input_revision_id=?",UUID.class,input);
            assertEquals("FAILED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals(500,admin.queryForObject("select chunk_offset from audit_run where id=?",Integer.class,run));
            assertEquals(500,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
            // D10: the failure is durable in the alert inbox and the trace.
            assertEquals(1,admin.queryForObject("select count(*) from audit_alert where business_id=? and code='RUN_FAILED' and state='OPEN'",
                Integer.class,input.toString()));
            assertTrue(admin.queryForObject("select count(*) from audit_event where resource_id=? and action='PARCEL_RELATION_RUN_FAILED'",
                Integer.class,run.toString())>=1);
            // Half a batch is never visible: the input stays DRAFT and the page has no rows or totals.
            assertEquals("DRAFT",admin.queryForObject("select status from parcel_input_revision where id=?",String.class,input));
            assertNull(admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
            var hidden=scope.importer.detail(input,0,20);
            assertEquals(false,hidden.get("published"));
            assertEquals(0,((List<?>)hidden.get("rows")).size());
            assertEquals("FAILED",((Map<?,?>)hidden.get("run")).get("status"));
            // Resuming continues from the committed checkpoint; no chunk is rated twice.
            var resumed=scope.importer.resume(run);
            assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertEquals(input,resumed.get("id"));
            assertEquals(1200,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
            assertEquals(1200,admin.queryForObject("select count(distinct charge_revision_id) from charge_assessment where run_id=?",Integer.class,run));
            assertEquals(run,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
            // A successful resume resolves the open failure alert instead of hiding it.
            assertEquals("RESOLVED",admin.queryForObject("select state from audit_alert where business_id=? and code='RUN_FAILED'",
                String.class,input.toString()));
            String resumedDigest=admin.queryForObject("select statistics->>'resultDigest' from audit_run where id=?",String.class,run);
            assertNotNull(resumedDigest);
            var published=scope.importer.detail(input,0,20);
            assertEquals(true,published.get("published"));
            assertEquals(1200,((Number)published.get("total")).intValue());
            assertEquals(0,new java.math.BigDecimal("72576.00").compareTo(com.example.freightaudit.Json.n(
                (com.fasterxml.jackson.databind.JsonNode)com.example.freightaudit.Json.MAPPER.valueToTree(published.get("totals")),"expected_total")));
            // The same fixed input produces the same result digest on an independent run.
            var recalculated=scope.importer.recalculate(input);
            UUID second=((List<UUID>)recalculated.get("runs")).getFirst();
            assertEquals(resumedDigest,admin.queryForObject("select statistics->>'resultDigest' from audit_run where id=?",String.class,second));
            assertEquals(second,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input),
                "a completed recompute repoints the visible run");
            // Another tenant can neither read nor resume the batch.
            admin.update("insert into app_user(username,password_hash,role,space) values('d09_other','unused','OWNER','user:d09_other')");
            login(scope.access,"d09_other");
            assertEquals("批次不存在",assertThrows(IllegalArgumentException.class,()->scope.importer.runStatus(run)).getMessage());
            var denied=assertThrows(IllegalArgumentException.class,()->scope.importer.resume(run));
            assertEquals("批次不存在",denied.getMessage());
        }
    }

    @Test void staleGenerationCannotCommitAndLeaseIsExclusive() throws Exception {
        try(var scope=scope("d09fence","d09_fence")){
            var admin=new JdbcTemplate(scope.owner);
            contract(admin,"user:d09_fence","TEST","C-RUN");
            login(scope.access,"d09_fence");
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=UUID.fromString(String.valueOf(scope.importer.confirm("D09 竞态","TEST","C-RUN",warehouse,bills,hash).get("id")));
            UUID run=admin.queryForObject("select id from audit_run where input_revision_id=?",UUID.class,input);
            assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            // Prepare an unfinished run for the same confirmed input, then let two generations compete.
            UUID fresh=scope.relations.inWrite(scope.access.current(),()->scope.importer.prepareRun(scope.access.current(),input));
            var first=scope.relations.claim(scope.access.current(),fresh,"executor-a",600);
            assertNotNull(first);
            assertEquals(0,((Number)first.get("offset")).intValue());
            // A second executor cannot claim a live lease and no result row is written by it.
            assertEquals("该批次正在由其他执行者处理，请稍后刷新；释放租约后可继续",
                assertThrows(IllegalStateException.class,()->scope.importer.resume(fresh)).getMessage());
            // Generation A commits chunk 1 and then pauses; its lease expires.
            long stale=((Number)first.get("token")).longValue();
            var owner=scope.access.current();
            scope.relations.inWrite(owner,()->{
                scope.importer.rateChunk(owner,fresh,input,0,500);
                scope.relations.commitChunk(owner,fresh,stale,"executor-a",500,500,600);
                return null;
            });
            assertEquals(500,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,fresh));
            admin.update("update audit_run set lease_expires_at=now()-interval '1 second' where id=?",fresh);
            var second=scope.relations.claim(scope.access.current(),fresh,"executor-b",600);
            assertNotNull(second);
            assertEquals(stale+1,((Number)second.get("token")).longValue());
            assertEquals(500,((Number)second.get("offset")).intValue());
            // The revived stale generation writes nothing and is rejected at the checkpoint.
            assertEquals(0,scope.relations.commitChunk(scope.access.current(),fresh,stale,"executor-a",1000,1000,600));
            assertEquals(500,admin.queryForObject("select chunk_offset from audit_run where id=?",Integer.class,fresh));
            // Generation B finishes the remaining chunks from the checkpoint.
            admin.update("update audit_run set lease_expires_at=now()-interval '1 second' where id=?",fresh);
            scope.importer.resume(fresh);
            assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,fresh));
            assertEquals(1200,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,fresh));
            assertEquals(1200,admin.queryForObject("select count(distinct charge_revision_id) from charge_assessment where run_id=?",Integer.class,fresh));
            // A completed batch cannot be claimed or resumed a second time.
            assertNull(scope.relations.claim(scope.access.current(),fresh,"executor-c",600));
            assertEquals("该批次已结束，不能继续执行",
                assertThrows(IllegalArgumentException.class,()->scope.importer.resume(fresh)).getMessage());
        }
    }

    @Test void cancellationIsConfirmedByTheExecutorAndNeverPublishes() throws Exception {
        try(var scope=scope("d09cancel","d09_cancel")){
            var admin=new JdbcTemplate(scope.owner);
            contract(admin,"user:d09_cancel","TEST","C-RUN");
            login(scope.access,"d09_cancel");
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=UUID.fromString(String.valueOf(scope.importer.confirm("D09 取消","TEST","C-RUN",warehouse,bills,hash).get("id")));
            UUID done=admin.queryForObject("select id from audit_run where input_revision_id=?",UUID.class,input);
            assertEquals("该批次已结束，不能取消",
                assertThrows(IllegalArgumentException.class,()->scope.importer.cancel(done)).getMessage());
            // A queued run is cancelled immediately and stays unpublished.
            UUID queued=scope.relations.inWrite(scope.access.current(),()->scope.importer.prepareRun(scope.access.current(),input));
            assertEquals("CANCELLED",scope.importer.cancel(queued).get("state"));
            assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where id=?",String.class,queued));
            // A running run only records the request; the lease holder confirms the stop.
            UUID running=scope.relations.inWrite(scope.access.current(),()->scope.importer.prepareRun(scope.access.current(),input));
            var claim=scope.relations.claim(scope.access.current(),running,"executor-a",600);
            assertNotNull(claim);
            assertEquals("CANCEL_REQUESTED",scope.importer.cancel(running).get("state"));
            assertEquals("RUNNING",admin.queryForObject("select status from audit_run where id=?",String.class,running),
                "a requested cancel is not reported as CANCELLED before the chunk closes");
            assertEquals(true,admin.queryForObject("select cancel_requested from audit_run where id=?",Boolean.class,running));
            // The executor picks the request up at its next chunk boundary and stops without publishing.
            admin.update("update audit_run set lease_expires_at=now()-interval '1 second' where id=?",running);
            scope.importer.resume(running);
            assertEquals("CANCELLED",admin.queryForObject("select status from audit_run where id=?",String.class,running));
            assertEquals("用户取消，未发布半批结果",admin.queryForObject("select error from audit_run where id=?",String.class,running));
            var uniqueCompleted=admin.queryForObject("select count(*) from audit_run where input_revision_id=? and status='COMPLETED'",Integer.class,input);
            assertEquals(1,uniqueCompleted);
            assertEquals(done,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input),
                "cancelling a recompute never replaces the previously published result");
        }
    }

    @Test void startupRecoveryLocatesInterruptedRunsAndRejectsChangedIdentity() throws Exception {
        try(var scope=scope("d09recover","d09_recover")){
            var admin=new JdbcTemplate(scope.owner);
            contract(admin,"user:d09_recover","TEST","C-RUN");
            login(scope.access,"d09_recover");
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            UUID input=UUID.fromString(String.valueOf(scope.importer.confirm("D09 恢复","TEST","C-RUN",warehouse,bills,hash).get("id")));
            UUID run=scope.relations.inWrite(scope.access.current(),()->scope.importer.prepareRun(scope.access.current(),input));
            admin.update("update audit_run set status='RUNNING',lease_owner='dead-worker',lease_expires_at=now() where id=?",run);
            assertEquals(1,scope.relations.recoverRuns());
            assertEquals("INTERRUPTED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
            assertNull(admin.queryForObject("select lease_owner from audit_run where id=?",String.class,run));
            assertTrue(admin.queryForObject("select error from audit_run where id=?",String.class,run).contains("检查点"));
            // A changed implementation or input refuses the old checkpoint.
            admin.update("update audit_run set implementation_id='parcel-relations-old' where id=?",run);
            assertEquals("实现版本已变化，不能沿用旧检查点；请重新复算",
                assertThrows(IllegalArgumentException.class,()->scope.importer.resume(run)).getMessage());
            admin.update("update audit_run set implementation_id=? where id=?",ParcelRelationImportService.IMPLEMENTATION,run);
            admin.update("update audit_run set input_digest=repeat('0',64) where id=?",run);
            assertEquals("输入或合同版本已变化，不能沿用旧检查点；请重新复算",
                assertThrows(IllegalArgumentException.class,()->scope.importer.resume(run)).getMessage());
            admin.update("update audit_run set input_digest=(select input_digest from audit_run where id=?) where id=?",run,run);
        }
    }

    /** R4-05-04: one durable alert per business failure, traceable by business id. */
    @Test void alertsAreDurableAcknowledgedResolvedAndTraced() throws Exception {
        try(var scope=scope("d10alerts","d10_alerts")){
            login(scope.access,"d10_alerts");
            var tenant=scope.access.current();
            UUID first=scope.alerts.raise(tenant,"RUN","biz-1","RUN_FAILED","CRITICAL","复算失败",Map.of("attempt",1));
            UUID again=scope.alerts.raise(tenant,"RUN","biz-1","RUN_FAILED","WARNING","复算再次失败",Map.of("attempt",2));
            assertEquals(first,again,"the same open failure is one alert");
            assertEquals(2,scope.alerts.list(tenant,"OPEN",50).getFirst().get("occurrences"));
            assertEquals("WARNING",scope.alerts.list(tenant,"OPEN",50).getFirst().get("severity"));
            assertEquals(1,scope.alerts.acknowledge(tenant,first));
            assertEquals(0,scope.alerts.acknowledge(tenant,first),"only an open alert can be acknowledged");
            assertEquals("ACKNOWLEDGED",scope.alerts.list(tenant,"ACKNOWLEDGED",50).getFirst().get("state"));
            var trace=scope.alerts.trace(tenant,"biz-1",50);
            assertEquals(3,((List<?>)trace.get("events")).size(),"two raised and one acknowledged event");
            assertEquals(1,((List<?>)trace.get("alerts")).size());
            assertEquals(1,scope.alerts.resolveByBusiness(tenant,"biz-1","RUN_"));
            assertEquals("RESOLVED",scope.alerts.list(tenant,"RESOLVED",50).getFirst().get("state"));
            // A later failure opens a new alert instead of reopening the resolved one.
            UUID later=scope.alerts.raise(tenant,"RUN","biz-1","RUN_FAILED","CRITICAL","再次复算失败",Map.of());
            assertNotEquals(first,later);
            assertEquals(1,((Number)scope.alerts.summary(tenant).get("open")).intValue());
            double raised=scope.meter.find("audit.business.alerts").tag("code","RUN_FAILED").counters().stream()
                .mapToDouble(io.micrometer.core.instrument.Counter::count).sum();
            assertEquals(3.0,raised,0.001);
            // Another tenant can neither read the alert nor acknowledge it.
            var admin=new JdbcTemplate(scope.owner);
            admin.update("insert into app_user(username,password_hash,role,space) values('d10_other','unused','OWNER','user:d10_other')");
            login(scope.access,"d10_other");
            assertTrue(scope.alerts.list(scope.access.current(),"OPEN",50).isEmpty());
            assertEquals(0,scope.alerts.acknowledge(scope.access.current(),later));
            assertEquals(0,((List<?>)scope.alerts.trace(scope.access.current(),"biz-1",50).get("events")).size());
        }
    }

    /**
     * R4-05-01: the documented confirmation path streams 1k/10k/100k rows and rates them
     * in fixed 500-row chunks. Only the run state, page and checkpoint are held per chunk;
     * no list of charges or results is retained. Enable with -Daudit.capacity=true.
     */
    @Test @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="audit.capacity",matches="true")
    void largeImportsStayWithinBoundedChunks() throws Exception {
        var measurements=new java.util.ArrayList<Map<String,Object>>();
        String sizes=System.getProperty("audit.capacity.sizes","1000,10000,100000");
        for(String size:sizes.split(",")){
            int rows=Integer.parseInt(size.trim());
            String user="d09_cap_"+rows;
            try(var scope=scope("d09cap"+rows,user)){
                var admin=new JdbcTemplate(scope.owner);
                contract(admin,"user:"+user,"TEST","C-RUN");
                login(scope.access,user);
                var warehouse=warehouse(rows);var bills=bills(rows);
                String hash=String.valueOf(scope.importer.preview("TEST","C-RUN",warehouse,bills).get("hash"));
                var sampler=new HeapSampler();sampler.start();
                long started=System.nanoTime();
                UUID input=UUID.fromString(String.valueOf(scope.importer.confirm("容量 "+rows,"TEST","C-RUN",warehouse,bills,hash).get("id")));
                long elapsed=(System.nanoTime()-started)/1_000_000;
                sampler.stop();
                UUID run=admin.queryForObject("select id from audit_run where input_revision_id=?",UUID.class,input);
                assertEquals("COMPLETED",admin.queryForObject("select status from audit_run where id=?",String.class,run));
                assertEquals(rows,admin.queryForObject("select count(*) from parcel_shipment_revision where input_revision_id=?",Integer.class,input));
                assertEquals(rows,admin.queryForObject("select count(*) from charge_assessment where run_id=?",Integer.class,run));
                assertEquals(rows,admin.queryForObject("select count(distinct charge_revision_id) from charge_assessment where run_id=?",Integer.class,run));
                assertEquals(rows,admin.queryForObject("select chunk_offset from audit_run where id=?",Integer.class,run));
                assertEquals(run,admin.queryForObject("select published_run_id from parcel_input_revision where id=?",UUID.class,input));
                var values=new LinkedHashMap<String,Object>();
                values.put("rows",rows);values.put("chunkSize",ParcelRelationImportService.CHUNK);
                values.put("chunks",(int)Math.ceil(rows/(double)ParcelRelationImportService.CHUNK));
                values.put("importAndRateMillis",elapsed);
                values.put("peakHeapMb",Math.round(sampler.peak()/1048576.0));
                values.put("heapDeltaMb",Math.round(sampler.delta()/1048576.0));
                values.put("gcCount",sampler.gcCount());values.put("gcMillis",sampler.gcMillis());
                values.put("rssMb",sampler.rssMb());values.put("workingSetMb",sampler.workingSetMb());
                values.put("assessments",rows);
                measurements.add(values);
                writeCapacity(measurements);
                assertTrue(sampler.peak()<Runtime.getRuntime().maxMemory(),
                    "the import must not hold a whole-batch result set in heap");
                org.junit.jupiter.api.Assertions.assertTrue(sampler.delta()<512L*1024*1024,
                    "heap growth must stay bounded for "+rows+" rows");
            }
        }
        writeCapacity(measurements);
    }
    private static void writeCapacity(java.util.List<Map<String,Object>> measurements) throws Exception {
        var report=new LinkedHashMap<String,Object>();
        report.put("kind","R4-05-01 streaming import and chunked reconciliation");
        report.put("jvm",System.getProperty("java.version")+" "+System.getProperty("java.vm.name"));
        report.put("maxHeapMb",Runtime.getRuntime().maxMemory()/1048576);
        report.put("processors",Runtime.getRuntime().availableProcessors());
        report.put("chunkSize",ParcelRelationImportService.CHUNK);
        report.put("measurements",new java.util.ArrayList<>(measurements));
        report.put("heldPerChunk","run row, one 500-row page and its expected/assessment rows");
        var file=java.nio.file.Path.of("reports/metrics/r4-reconciliation-capacity.json");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file,com.example.freightaudit.Json.write(report));
    }
    static final class HeapSampler {
        private final Thread thread;
        private volatile boolean running=true;
        private volatile long peak=used(),startUsed=used();
        private final long gcStart=collectorCount(),gcTimeStart=collectorMillis();
        HeapSampler(){
            thread=new Thread(()->{
                while(running){
                    peak=Math.max(peak,used());
                    try{Thread.sleep(50);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
                }
            },"heap-sampler");
            thread.setDaemon(true);
        }
        void start(){thread.start();}
        void stop() throws InterruptedException{running=false;thread.join(2000);}
        long peak(){return peak;}
        long delta(){return Math.max(0,peak-startUsed);}
        long gcCount(){return collectorCount()-gcStart;}
        long gcMillis(){return collectorMillis()-gcTimeStart;}
        static long used(){
            var memory=java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
            return memory.getUsed();
        }
        static long collectorCount(){
            long total=0;
            for(var gc:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans())if(gc.getCollectionCount()>0)total+=gc.getCollectionCount();
            return total;
        }
        static long collectorMillis(){
            long total=0;
            for(var gc:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans())if(gc.getCollectionTime()>0)total+=gc.getCollectionTime();
            return total;
        }
        Long rssMb(){return processMetric("WorkingSet64",1048576L);}
        Long workingSetMb(){return rssMb();}
        private static Long processMetric(String field,long divisor){
            try{
                var process=new ProcessBuilder("powershell","-NoProfile","-Command",
                    "$p=Get-Process -Id "+ProcessHandle.current().pid()+" -ErrorAction Stop; [string]$p."+field)
                    .redirectErrorStream(true).start();
                String value=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).trim();
                process.waitFor();
                return value.isEmpty()?null:Long.parseLong(value)/divisor;
            }catch(Exception unavailable){
                return null;
            }
        }
    }
}
