package com.example.freightaudit.audit.ingestion;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.contract.ContractTerms;
import com.example.freightaudit.audit.document.RemoteDocumentClient;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.security.*;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-04-D / 04-05：复算执行权威迁入 audit 后，确认→分块计价→发布仍保持
 * “块提交 + checkpoint + 租约 fencing + 完整发布”语义；中断可从检查点恢复且不重复计价。
 * 原件字节由 document 保存，本用例用契约桩返回原件 id（document 侧原件测试在 02/03 已覆盖）。
 * 运行账号为非 owner、nosuperuser，跨租户断言由 FORCE RLS 真实过滤。
 */
class AuditRunAuthorityTest {
    static final String SECRET="test-secret-audit-0123456789abcdef";
    static final String RUNTIME_PASSWORD="runtime-only";
    static PostgreSQLContainer<?> pg;
    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_d_runs");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
        try(var connection=java.sql.DriverManager.getConnection(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
                var statement=connection.createStatement()){
            statement.execute("create role audit_runtime login password '"+RUNTIME_PASSWORD+"' nosuperuser nobypassrls");
            statement.execute("grant usage on schema public to audit_runtime");
            statement.execute("grant select,insert,update,delete on all tables in schema public to audit_runtime");
            statement.execute("grant usage,select on all sequences in schema public to audit_runtime");
            statement.execute("grant execute on all functions in schema public to audit_runtime");
        }
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}

    HikariDataSource raw;
    JdbcTemplate jdbc;
    TenantAccess access;
    TenantTransactions tx;
    ParcelRelationRepository relations;
    AlertRepository alerts;
    org.mybatis.spring.SqlSessionTemplate template;

    @BeforeEach void open() throws Exception{
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername("audit_runtime");
        config.setPassword(RUNTIME_PASSWORD);config.setMaximumPoolSize(4);raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        jdbc=new JdbcTemplate(scoped);
        access=new TenantAccess(new IdentityDirectory("",SECRET,1000){
            @Override public Decision resolve(String actor,String kind,String spaceId,String role,String action){
                return new Decision(actor,spaceId,role,null,1);
            }
        });
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),new org.mybatis.spring.SqlSessionTemplate(
            MyBatisPersistenceConfiguration.sessionFactory(scoped)).getMapper(TenantContextMapper.class));
        var template=new org.mybatis.spring.SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        this.template=template;
        relations=new ParcelRelationRepository(jdbc,tx,
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        alerts=new AlertRepository(new SimpleMeterRegistry(),
            template.getMapper(com.example.freightaudit.audit.security.mapper.AlertQueryMapper.class),
            template.getMapper(com.example.freightaudit.audit.security.mapper.AlertWriteMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();if(raw!=null)raw.close();
    }

    /** document 契约桩：只返回稳定原件 id，不参与本用例断言的金额与并发语义。 */
    static RemoteDocumentClient contractDocuments(){
        return new RemoteDocumentClient("http://127.0.0.1:9",SECRET){
            @Override public Reply storeOriginal(TenantContext tenant,String kind,String filename,String mediaType,byte[] bytes){
                return new Reply(200,"application/json",
                    Json.write(Map.of("id",UUID.randomUUID().toString())).getBytes(StandardCharsets.UTF_8));
            }
        };
    }
    ParcelRelationImportService importer(){
        return new ParcelRelationImportService(relations,access,alerts,null,AuditFailpoint.NONE,null,
            ParcelRelationImportService.LEASE_SECONDS,contractDocuments());
    }
    static final class FailingImporter extends ParcelRelationImportService {
        private int calls;
        FailingImporter(ParcelRelationRepository relations,TenantAccess access,AlertRepository alerts){
            super(relations,access,alerts,null,AuditFailpoint.NONE,null,LEASE_SECONDS,contractDocuments());
        }
        @Override protected int rateChunk(TenantContext tenant,UUID run,UUID input,int offset,int limit){
            if(++calls==2)throw new IllegalStateException("injected crash");
            return super.rateChunk(tenant,run,input,offset,limit);
        }
    }
    static TenantContext user(String space,String actor){return new TenantContext(actor,space,"LOGISTICS");}
    static TenantContext fixture(String space){return new TenantContext("fixture",space,"ADMIN");}
    void login(String space,String actor){IdentityContext.open(new IdentityContext.Identity(space,actor,"LOGISTICS",null));}
    Object one(TenantContext context,String sql,Object... args){
        return tx.read(context,()->jdbc.queryForObject(sql,Object.class,args));
    }
    int count(TenantContext context,String sql,Object... args){
        return ((Number)one(context,sql,args)).intValue();
    }
    String text(TenantContext context,String sql,Object... args){
        return Objects.toString(one(context,sql,args),null);
    }
    void contract(String space,String carrier,String contract){
        var terms=new ContractTerms(carrier,contract,ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,true,"偏远地区以承运商公布清单为准",1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
        tx.write(fixture(space),()->jdbc.update("""
            insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
            values(?,?,?,?,date '2026-01-01',date '2026-12-31',5000,?::jsonb,?,'PUBLISHED',now(),?)
            """,UUID.randomUUID(),space,carrier,contract,Json.write(terms.toJson()),"fixture","fixture"));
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

    @Test void confirmedRunPublishesEveryShipmentAtomically(){
        String space="org:d-runs-"+UUID.randomUUID().toString().substring(0,8);
        contract(space,"TEST","C-RUN");
        login(space,"alice");
        var tenant=user(space,"alice");
        try{
            var service=importer();
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(service.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var confirmed=service.confirm("D 批确认","TEST","C-RUN",warehouse,bills,hash);
            UUID input=(UUID)confirmed.get("id"),run=(UUID)confirmed.get("run");
            assertEquals("COMPLETED",text(tenant,"select status from audit_run where id=?",run));
            assertEquals(1200,count(tenant,"select count(*) from charge_assessment where run_id=?",run));
            assertEquals(1200,count(tenant,"select count(distinct charge_revision_id) from charge_assessment where run_id=?",run),
                "同一运单不得被重复计价");
            assertEquals(run,one(tenant,"select published_run_id from parcel_input_revision where id=?",input));
            assertEquals("PUBLISHED",text(tenant,"select status from parcel_input_revision where id=?",input));
            var detail=service.detail(input,0,20);
            assertEquals(true,detail.get("published"));
            assertEquals(1200,((Number)detail.get("total")).intValue());
            assertEquals(0,new BigDecimal("72576.00").compareTo(Json.n(
                (com.fasterxml.jackson.databind.JsonNode)Json.MAPPER.valueToTree(detail.get("totals")),"expected_total")));
            String digest=text(tenant,"select statistics->>'resultDigest' from audit_run where id=?",run);
            assertNotNull(digest);
            assertEquals(1200,count(tenant,"select count(*) from parcel_shipment"));
            assertEquals(1200,count(tenant,"select count(*) from parcel_shipment_revision"));
            assertEquals(1,count(tenant,"select count(*) from carrier_statement"));
            assertEquals(1200,count(tenant,"select count(*) from charge_line"));
            assertEquals(1200,count(tenant,"select count(*) from charge_revision"));
            assertEquals(1200,count(tenant,"select count(*) from input_charge"));
            String oldStatistics=text(tenant,"select statistics::text from audit_run where id=?",run);
            assertEquals(digest,tx.read(tenant,()->relations.resultDigest(tenant,run)),"MyBatis 批量写后 JDBC 结果摘要读取一致");
            int oldAssessments=count(tenant,"select count(*) from charge_assessment where run_id=?",run);
            String oldDifferenceSum=text(tenant,"select coalesce(sum(difference),0)::text from charge_assessment where run_id=?",run);
            // 同源输入重复复算得到同一结果摘要，并把可见结果重新指向新 run；历史 run 结果不可变。
            var recalculated=service.recalculate(input);
            UUID second=((List<UUID>)recalculated.get("runs")).getFirst();
            assertEquals(digest,text(tenant,"select statistics->>'resultDigest' from audit_run where id=?",second));
            assertEquals(second,one(tenant,"select published_run_id from parcel_input_revision where id=?",input));
            assertEquals(oldStatistics,text(tenant,"select statistics::text from audit_run where id=?",run),"历史 run 统计不可变");
            assertEquals(digest,tx.read(tenant,()->relations.resultDigest(tenant,run)));
            assertEquals(oldAssessments,count(tenant,"select count(*) from charge_assessment where run_id=?",run));
            assertEquals(oldDifferenceSum,text(tenant,"select coalesce(sum(difference),0)::text from charge_assessment where run_id=?",run));
            assertEquals(1200,count(tenant,"select count(*) from charge_assessment where run_id=?",second));
            assertEquals(digest,tx.read(tenant,()->relations.resultDigest(tenant,second)));
        }finally{IdentityContext.clear();}
    }

    @Test void interruptedChunkResumesFromCheckpointWithoutRatingTwice(){
        String space="org:d-resume-"+UUID.randomUUID().toString().substring(0,8);
        contract(space,"TEST","C-RUN");
        login(space,"bob");
        var tenant=user(space,"bob");
        try{
            var normal=importer();
            var warehouse=warehouse(1200);var bills=bills(1200);
            String hash=String.valueOf(normal.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var failing=new FailingImporter(relations,access,alerts);
            var failure=assertThrows(IllegalStateException.class,()->failing.confirm("D 批中断","TEST","C-RUN",warehouse,bills,hash));
            assertTrue(failure.getMessage().contains("injected crash"),failure.getMessage());
            UUID input=(UUID)one(tenant,"select id from parcel_input_revision");
            UUID run=(UUID)one(tenant,"select id from audit_run where input_revision_id=?",input);
            assertEquals("FAILED",text(tenant,"select status from audit_run where id=?",run));
            assertEquals(500,count(tenant,"select chunk_offset from audit_run where id=?",run));
            assertEquals(500,count(tenant,"select count(*) from charge_assessment where run_id=?",run));
            assertEquals("DRAFT",text(tenant,"select status from parcel_input_revision where id=?",input));
            assertEquals(1,count(tenant,
                "select count(*) from audit_alert where business_id=? and code='RUN_FAILED' and state='OPEN'",input.toString()));
            var hidden=normal.detail(input,0,20);
            assertEquals(false,hidden.get("published"));
            assertEquals(0,((List<?>)hidden.get("rows")).size(),"半批结果不可见");
            // 从已提交的 checkpoint 继续，不会重复计价已提交块。
            var resumed=normal.resume(run);
            assertEquals("COMPLETED",text(tenant,"select status from audit_run where id=?",run));
            assertEquals(input,resumed.get("id"));
            assertEquals(1200,count(tenant,"select count(*) from charge_assessment where run_id=?",run));
            assertEquals(1200,count(tenant,"select count(distinct charge_revision_id) from charge_assessment where run_id=?",run));
            assertEquals(run,one(tenant,"select published_run_id from parcel_input_revision where id=?",input));
            assertEquals("RESOLVED",text(tenant,
                "select state from audit_alert where business_id=? and code='RUN_FAILED'",input.toString()));
            assertEquals(true,normal.detail(input,0,20).get("published"));
        }finally{IdentityContext.clear();}
    }

    @Test void dispatchClaimIsExclusiveAndFailureIsRecorded(){
        String space="org:d-dispatch-"+UUID.randomUUID().toString().substring(0,8);
        contract(space,"TEST","C-RUN");
        login(space,"erin");
        var tenant=user(space,"erin");
        try{
            var normal=importer();
            var warehouse=warehouse(600);var bills=bills(600);
            String hash=String.valueOf(normal.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var failing=new FailingImporter(relations,access,alerts);
            assertThrows(IllegalStateException.class,()->failing.confirm("D 批调度","TEST","C-RUN",warehouse,bills,hash));
            UUID input=(UUID)one(tenant,"select id from parcel_input_revision");
            UUID run=(UUID)one(tenant,"select id from audit_run where input_revision_id=?",input);
            assertEquals("FAILED",text(tenant,"select status from audit_run where id=?",run));
            var dispatch=new com.example.freightaudit.audit.reconciliation.ReconciliationDispatchRepository(jdbc,tx,access,relations,
                template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper.class),
                template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
                template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
            UUID id=dispatch.request(tenant,run,"RESUME");
            assertEquals("QUEUED",text(tenant,"select status from audit_run where id=?",run));
            var claimed=dispatch.claim("worker-1");
            assertNotNull(claimed,"调度应被首个 worker 领取");
            assertEquals(id,claimed.get("id"));
            assertNull(dispatch.claim("worker-2"),"领取必须相互排斥");
            assertEquals("DEAD",dispatch.finish(space,id,"worker-1",false,"EXECUTION_REJECTED","测试终止"));
            assertEquals("DEAD",text(tenant,"select state from reconciliation_dispatch where id=?",id));
            assertEquals("FAILED",text(tenant,"select status from audit_run where id=?",run));
            assertEquals(1,count(tenant,
                "select count(*) from audit_alert where business_id=? and code='RUN_DISPATCH_FAILED'",input.toString()));
        }finally{IdentityContext.clear();}
    }

    @Test void otherTenantCannotSeeOrResumeTheRun(){
        String space="org:d-own-"+UUID.randomUUID().toString().substring(0,8);
        contract(space,"TEST","C-RUN");
        login(space,"carol");
        UUID input,run;
        try{
            var service=importer();
            var warehouse=warehouse(10);var bills=bills(10);
            String hash=String.valueOf(service.preview("TEST","C-RUN",warehouse,bills).get("hash"));
            var confirmed=service.confirm("D 批归属","TEST","C-RUN",warehouse,bills,hash);
            input=(UUID)confirmed.get("id");run=(UUID)confirmed.get("run");
        }finally{IdentityContext.clear();}
        String other="org:d-other-"+UUID.randomUUID().toString().substring(0,8);
        login(other,"dave");
        try{
            var service=importer();
            var tenant=user(other,"dave");
            assertEquals(0,count(tenant,"select count(*) from parcel_input_revision where id=?",input));
            assertEquals(0,count(tenant,"select count(*) from audit_run where id=?",run));
            assertThrows(RuntimeException.class,()->service.detail(input,0,20));
            assertThrows(RuntimeException.class,()->service.resume(run));
        }finally{IdentityContext.clear();}
        assertEquals(10,count(user(space,"carol"),"select count(*) from charge_assessment where run_id=?",run));
    }
}
