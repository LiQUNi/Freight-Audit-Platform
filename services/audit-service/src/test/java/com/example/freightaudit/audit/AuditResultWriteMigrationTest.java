package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper;
import com.example.freightaudit.audit.ingestion.mapper.ImportMapper;
import com.example.freightaudit.audit.reconciliation.AuditResult;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.RunMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P4-C / P4-03：结果批量写入、`commitChunk` 检查点 CAS 与 chunk 事务原子性、结果/明细读模型等价。
 * 真实 PG + 非 owner 运行账号；批量失败与检查点失败都必须整事务回滚。
 */
class AuditResultWriteMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p4c_results");
    static final String RUNTIME_ROLE="audit_p4c_runtime";
    static final String RUNTIME_PASSWORD="p4c-only";
    static final String IMPLEMENTATION="parcel-relations-1";
    static{PG.start();}

    @BeforeAll static void migrateAndProvision() throws Exception {
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()).load().migrate();
        try(var connection=java.sql.DriverManager.getConnection(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
                var statement=connection.createStatement()){
            statement.execute("create role "+RUNTIME_ROLE+" login password '"+RUNTIME_PASSWORD+"' nosuperuser nobypassrls");
            statement.execute("grant usage on schema public to "+RUNTIME_ROLE);
            statement.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
            statement.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
            statement.execute("grant execute on all functions in schema public to "+RUNTIME_ROLE);
        }
    }
    @AfterAll static void stop(){if(PG!=null)PG.stop();}

    JdbcTemplate admin;
    HikariDataSource raw;
    TenantTransactions tx;
    ParcelRelationRepository relations;
    AuditStore store;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        var jdbc=new JdbcTemplate(scoped);
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        relations=new ParcelRelationRepository(tx,template.getMapper(RelationQueryMapper.class),
            template.getMapper(SourceFactMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(RatingReadMapper.class),template.getMapper(AuditResultMapper.class),
            template.getMapper(AuditEventMapper.class));
        store=new AuditStore(ObservationRegistry.create(),template.getMapper(AuditQueryMapper.class),
            template.getMapper(ImportMapper.class),template.getMapper(RunMapper.class),
            template.getMapper(AuditResultMapper.class),template.getMapper(AuditEventMapper.class));
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    record Inputs(UUID dataset,UUID input){}

    Inputs input(String space){
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"rel","PARCEL","a".repeat(64),"{}","alice",space);
        admin.update("""
            insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,status,version,created_by)
            values(?,?,?,'UPS','C-1','CN-US','STANDARD_PARCEL','CNY','FILE','DRAFT',1,'alice')
            """,input,space,dataset);
        return new Inputs(dataset,input);
    }

    UUID startRun(String space,Inputs base,int totalUnits){
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        return tx.write(tenant,()->{
            UUID created=relations.startRun(tenant,base.dataset(),base.input(),"alice",LocalDate.parse("2026-12-29"),
                "d".repeat(64),IMPLEMENTATION,totalUnits,"RECALCULATE");
            relations.freezeRunInput(tenant,created);
            return created;
        });
    }

    @Test void checkpointAdvancesOnlyForCurrentTokenAndRollsBackWholeChunk(){
        String space=space("checkpoint");
        var base=input(space);
        UUID run=startRun(space,base,2);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var claim=relations.claim(tenant,run,"owner-p4c1",60,"RECALCULATE");
        assertNotNull(claim);
        long token=((Number)claim.get("token")).longValue();
        assertEquals(2,((Number)claim.get("total")).intValue());
        assertEquals("RUNNING",admin.queryForObject("select status from audit_run where space=? and id=?",
            String.class,space,run));
        assertEquals(2,admin.queryForObject("select total_units from audit_run where space=? and id=?",
            Integer.class,space,run));
        assertEquals(0,admin.queryForObject("select chunk_offset from audit_run where space=? and id=?",
            Integer.class,space,run));
        assertEquals(1L,admin.queryForObject("select fencing_token from audit_run where space=? and id=?",
            Long.class,space,run));
        assertEquals("owner-p4c1",admin.queryForObject("select lease_owner from audit_run where space=? and id=?",
            String.class,space,run));
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_run where space=? and id=? and status='RUNNING' and fencing_token=?
             and lease_owner=? and lease_expires_at>clock_timestamp() and chunk_offset<=1
             and 1>=0 and 1<=total_units
            """,Integer.class,space,run,1L,"owner-p4c1"),"原 JDBC 谓词必须命中当前 run");
        assertEquals(1,tx.write(tenant,()->relations.commitChunk(tenant,run,token,"owner-p4c1",1,1,60)));
        assertEquals(1,admin.queryForObject("select chunk_offset from audit_run where space=? and id=?",
            Integer.class,space,run));
        assertTrue(admin.queryForObject("select lease_expires_at>clock_timestamp()+interval '30 seconds' from audit_run where space=? and id=?",
            Boolean.class,space,run),"检查点提交必须续租");
        assertEquals(0,tx.write(tenant,()->relations.commitChunk(tenant,run,token-1,"owner-p4c1",2,2,60)),"旧 token 必须 0 行");
        assertEquals(0,tx.write(tenant,()->relations.commitChunk(tenant,run,token,"owner-other",2,2,60)),"非租约持有者必须 0 行");
        assertEquals(0,tx.write(tenant,()->relations.commitChunk(tenant,run,token,"owner-p4c1",5,5,60)),"越过 total_units 必须 0 行");
        assertEquals(1,admin.queryForObject("select chunk_offset from audit_run where space=? and id=?",
            Integer.class,space,run));

        var failure=assertThrows(IllegalStateException.class,()->tx.write(tenant,()->{
            relations.event(tenant,"CHUNK_ROLLBACK_PROBE",run.toString(),Map.of());
            if(relations.commitChunk(tenant,run,token-1,"owner-p4c1",2,2,60)!=1)
                throw new IllegalStateException("检查点已被其他执行者推进");
            return null;
        }));
        assertEquals("检查点已被其他执行者推进",failure.getMessage());
        assertEquals(0,admin.queryForObject("select count(*) from audit_event where space=? and action='CHUNK_ROLLBACK_PROBE'",
            Integer.class,space),"检查点失败必须回滚同事务写入");
        assertEquals(1,admin.queryForObject("select chunk_offset from audit_run where space=? and id=?",
            Integer.class,space,run));
    }

    @Test void batchWritesAndResultReadsKeepContract(){
        String space=space("results");
        var base=input(space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        UUID shipment=UUID.randomUUID(),revision=UUID.randomUUID(),statement=UUID.randomUUID();
        UUID line=UUID.randomUUID(),charge=UUID.randomUUID();
        admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,?,?)",
            shipment,space,"UPS","1Z-RES-1");
        admin.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,
             ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin)
            values(?,?,?,?,?,?,?,?,?,?,?,true,'HANDED_OVER','LEGACY')
            """,revision,space,base.input(),shipment,"1Z-RES-1","1Z-RES-1",java.sql.Date.valueOf("2026-03-01"),500,10,10,10);
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,?,?)",
            statement,space,"UPS","ST-1");
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,?,'CONFIRMED')",
            line,space,statement,"L-1");
        admin.update("""
            insert into charge_revision(id,space,charge_line_id,shipment_id,line_kind,fee_code,original_amount)
            values(?,?,?,?,'ORIGINAL','FREIGHT',120.00)
            """,charge,space,line,shipment);
        admin.update("insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?)",
            space,base.input(),charge);
        UUID tariff=UUID.randomUUID();
        admin.update("""
            insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status,published_at,published_by)
            values(?,?,?,?,date '2026-01-01',date '2026-12-31',5000,'{}'::jsonb,'alice','PUBLISHED',now(),'carol')
            """,tariff,space,"UPS","C-1");
        UUID run=startRun(space,base,0);

        UUID expectedId=UUID.randomUUID();
        tx.write(tenant,()->{
            relations.expected(tenant,expectedId,run,revision,tariff,"BASE",new BigDecimal("100.00"),Map.of("bracket",1));
            relations.assessment(tenant,run,expectedId,charge,"RATED","VALID","OVERBILLED","ELIGIBLE","CNY",
                new BigDecimal("120.00"),new BigDecimal("20.00"));
            return null;
        });
        UUID expectedFuel=UUID.randomUUID(),assessmentFuel=UUID.randomUUID();
        tx.write(tenant,()->{
            relations.batchExpected(tenant,List.<Object[]>of(new Object[]{expectedFuel,tenant.tenant(),run,revision,tariff,
                "REMOTE",new BigDecimal("30.00"),"{\"bracket\":2}"}));
            relations.batchAssessments(tenant,List.<Object[]>of(new Object[]{assessmentFuel,tenant.tenant(),run,
                expectedFuel,null,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW","CNY",null,null}));
            relations.batchFindings(tenant,List.<Object[]>of(new Object[]{UUID.randomUUID(),tenant.tenant(),assessmentFuel,
                "UNRATED_FEE","缺少费率行","NEEDS_EVIDENCE"}));
            return null;
        });

        assertEquals(2,admin.queryForObject("select count(*) from expected_charge where space=? and run_id=?",
            Integer.class,space,run));
        assertEquals(2,admin.queryForObject("select count(*) from charge_assessment where space=? and run_id=?",
            Integer.class,space,run));
        assertEquals(1,admin.queryForObject("select count(*) from charge_finding where space=?",Integer.class,space));

        var totals=tx.read(tenant,()->relations.totals(tenant,base.input(),run));
        assertEquals(1,((Number)totals.get("shipments")).intValue());
        assertEquals(2,((Number)totals.get("assessments")).intValue());
        assertEquals(0,new BigDecimal("130.00").compareTo(new BigDecimal(totals.get("expected_total").toString())));
        assertEquals(0,new BigDecimal("20.00").compareTo(new BigDecimal(totals.get("eligible_total").toString())));
        assertEquals(0,new BigDecimal("120.00").compareTo(new BigDecimal(totals.get("billed_total").toString())));
        assertEquals(0,new BigDecimal("0.00").compareTo(new BigDecimal(totals.get("adjustment_total").toString())),
            "adjustment_total = net_billed - billed");
        assertEquals(run,totals.get("run"));

        var expectedRows=tx.read(tenant,()->relations.expectedFor(tenant,run,List.of(revision)));
        assertEquals(2,expectedRows.size());
        assertEquals("BASE",expectedRows.getFirst().get("fee_code"));
        var assessments=tx.read(tenant,()->relations.assessmentsFor(tenant,run,List.of(revision),List.of()));
        assertEquals(2,assessments.size());
        var findings=tx.read(tenant,()->relations.findingsFor(tenant,List.of(assessmentFuel)));
        assertEquals(1,findings.size());
        assertEquals("UNRATED_FEE",findings.getFirst().get("code"));
        var chargeAssessments=tx.read(tenant,()->relations.assessmentsForCharges(tenant,run,List.of(charge)));
        assertEquals(1,chargeAssessments.size());
        var obligations=tx.read(tenant,()->relations.obligationCharges(tenant,base.input(),List.of(shipment)));
        assertEquals(1,obligations.size());
        assertEquals(charge,obligations.getFirst().get("charge_revision_id"));
        assertTrue(tx.read(tenant,()->relations.unmatchedCharges(tenant,base.input())).isEmpty());
        assertNull(tx.read(tenant,()->relations.storedTotals(tenant,run)),"未完成 run 无冻结统计");
        var page=tx.read(tenant,()->relations.shipmentPage(tenant,base.input(),0,10));
        assertEquals(1,page.size());
        assertEquals("1Z-RES-1",page.getFirst().get("tracking_normalized"));
        var rating=tx.read(tenant,()->relations.ratingPage(tenant,base.input(),0,10));
        assertEquals(1,rating.size());
        assertEquals(0,tx.read(tenant,()->relations.ratingTariffs(tenant,base.input())).size());
    }

    @Test void resultUpsertAndAuditEventKeepOriginalSemantics(){
        String space=space("upsert");
        var base=input(space);
        UUID run=startRun(space,base,0);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var first=new AuditResult("1Z-1","UPS","FILE","CNY","2026-03-01","OVERBILLED","NORMAL",
            new BigDecimal("10.00"),new BigDecimal("10.00"),BigDecimal.ZERO,BigDecimal.ZERO,List.of(),Map.of(),List.of());
        var second=new AuditResult("1Z-2","UPS","FILE","CNY","2026-03-01","VARIANCE","NORMAL",
            new BigDecimal("10.00"),new BigDecimal("12.00"),new BigDecimal("2.00"),new BigDecimal("2.00"),List.of(),Map.of(),List.of());
        tx.write(tenant,()->{store.saveResults(run,List.of(first,second));return null;});
        assertEquals(2,admin.queryForObject("select count(*) from shipment_result where run_id=?",Integer.class,run));
        var updated=new AuditResult("1Z-2","UPS","FILE","CNY","2026-03-01","RESOLVED","NORMAL",
            BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,BigDecimal.ZERO,List.of(),Map.of(),List.of());
        tx.write(tenant,()->{store.saveResult(run,updated);return null;});
        assertEquals(2,admin.queryForObject("select count(*) from shipment_result where run_id=?",Integer.class,run),
            "同 tracking 必须 upsert 而不是新增行");
        assertEquals("RESOLVED",admin.queryForObject("select status from shipment_result where run_id=? and tracking_id=?",
            String.class,run,"1Z-2"));
        assertEquals(2,tx.read(tenant,()->store.results(run)).size());
        tx.write(tenant,()->{
            store.event("alice","TEST_EVENT",run.toString(),Map.of("k","v"));
            return null;
        });
        assertEquals(1,admin.queryForObject("""
            select count(*) from audit_event where space=? and action='TEST_EVENT' and actor='alice'
             and detail->>'k'='v'
            """,Integer.class,space));
    }

    @Test void totalsKeepEmptyNullNegativeAndTenantIsolationSemantics(){
        String space=space("totals");
        var base=input(space);
        UUID run=startRun(space,base,0);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        var empty=tx.read(tenant,()->relations.totals(tenant,base.input(),run));
        assertEquals(0,((Number)empty.get("assessments")).intValue());
        assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)empty.get("eligible_total")));
        assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)empty.get("net_billed_total")));
        tx.write(tenant,()->{
            relations.batchAssessments(tenant,List.<Object[]>of(
                new Object[]{UUID.randomUUID(),space,run,null,null,"RATED","VALID","OVERBILLED","ELIGIBLE","CNY",
                    new BigDecimal("22.34"),new BigDecimal("12.34")},
                new Object[]{UUID.randomUUID(),space,run,null,null,"RATED","NEEDS_EVIDENCE","UNDERBILLED","NEEDS_REVIEW","CNY",
                    new BigDecimal("7.66"),new BigDecimal("-2.34")},
                new Object[]{UUID.randomUUID(),space,run,null,null,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW","CNY",null,null}));
            return null;
        });
        var totals=tx.read(tenant,()->relations.totals(tenant,base.input(),run));
        assertEquals(3,((Number)totals.get("assessments")).intValue());
        assertEquals(1,((Number)totals.get("unrateable")).intValue());
        assertEquals(2,((Number)totals.get("needs_evidence")).intValue());
        assertEquals(1,((Number)totals.get("eligible_count")).intValue());
        assertEquals(0,new BigDecimal("12.34").compareTo((BigDecimal)totals.get("eligible_total")));
        assertEquals(0,new BigDecimal("12.34").compareTo((BigDecimal)totals.get("over_total")),
            "negative and unknown differences must not reduce the positive overcharge total");
        assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)totals.get("billed_total")),
            "unmatched assessments do not invent original charge amounts");
        TenantContext other=new TenantContext("eve",space("totals-other"),"LOGISTICS");
        var hidden=tx.read(other,()->relations.totals(other,base.input(),run));
        assertEquals(0,((Number)hidden.get("assessments")).intValue());
        assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)hidden.get("eligible_total")));
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
