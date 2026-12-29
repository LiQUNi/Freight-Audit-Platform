package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.contract.ContractTerms;
import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.ParcelImportApplicationService;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import com.example.freightaudit.audit.ingestion.mapper.ImportMapper;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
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
import java.nio.charset.StandardCharsets;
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
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P3-B / P3-01、P3-03：数据集导入、上传费率回退与源事实/调整/重复复核写路径迁 MyBatis 后，
 * 以真实 PG + 非 owner 运行账号验证与原 JDBC 行/类型/幂等/锁/修订/状态 CAS/RLS 等价。
 */
class AuditSourceFactWriteMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p3b_source_write");
    static final String RUNTIME_ROLE="audit_p3b_runtime";
    static final String RUNTIME_PASSWORD="p3b-only";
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
    ParcelImportApplicationService uploads;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        var jdbc=new JdbcTemplate(scoped);
        var imports=template.getMapper(ImportMapper.class);
        relations=new ParcelRelationRepository(jdbc,tx,template.getMapper(RelationQueryMapper.class),
            template.getMapper(SourceFactMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        store=new AuditStore(jdbc,ObservationRegistry.create(),template.getMapper(AuditQueryMapper.class),imports,
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        uploads=new ParcelImportApplicationService(store,imports);
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    @Test void datasetImportAndUploadUsePublishedContractTerms() throws Exception {
        String space=space("import"),other=space("import-other");
        String payload="{\"kind\":\"PARCEL\",\"name\":\"ds\",\"contract\":{\"currency\":\"CNY\",\"billingIncrementGrams\":500,\"volumetricDivisorCm3PerKg\":6000},"
            +"\"shipments\":[{\"trackingId\":\"1Z-1\"}],\"statements\":[{\"lines\":[{\"lineId\":\"L1\",\"trackingId\":\"1Z-1\",\"chargeCode\":\"BASE\",\"amountCents\":100}]}]}";
        IdentityContext.with(space,"alice","LOGISTICS",()->{
            UUID first=store.importDataset(payload,"alice");
            UUID second=store.importDataset(payload,"alice");
            assertEquals(first,second,"同摘要重复导入收敛同数据集");
            assertEquals("ds",admin.queryForObject("select name from dataset where space=? and id=?",String.class,space,first));
            assertEquals("PARCEL",admin.queryForObject("select kind from dataset where space=? and id=?",String.class,space,first));
            assertEquals(1,admin.queryForObject("select count(*) from dataset where space=?",Integer.class,space));
            assertEquals(2,admin.queryForObject("select count(*) from audit_event where space=? and action='IMPORT' and resource_id=?",Integer.class,space,first.toString()));
            assertEquals("1Z-1",admin.queryForObject("select body->'shipments'->0->>'trackingId' from dataset where space=? and id=?",String.class,space,first));
            var invalid=assertThrows(IllegalArgumentException.class,()->store.importDataset("{\"kind\":\"BAD\"}","alice"));
            assertEquals("kind 必须为 UPS 或 PARCEL",invalid.getMessage());
            return null;
        });
        IdentityContext.with(other,"eve","LOGISTICS",()->{
            UUID otherDataset=store.importDataset(payload,"eve");
            assertNotEquals(admin.queryForObject("select id from dataset where space=?",UUID.class,space),otherDataset,"跨租户同摘要为独立数据集");
            return null;
        });

        // 上传未带费率表：回退到同租户/承运商/合同/除数的已发布合同 terms
        var terms=terms("C-UP",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),6000);
        admin.update("""
            insert into tariff_version(id,space,carrier,contract,route,service,currency,start_date,end_date,divisor,terms,author,
             status,revision_no,published_at,published_by,submitted_by,reviewed_by)
            values(?,?,?,?,'CN-US','STANDARD_PARCEL','CNY',?,?,6000,?::jsonb,'alice','PUBLISHED',1,now(),'carol','alice','bob')
            """,UUID.randomUUID(),space,"UPS","C-UP",LocalDate.parse("2026-01-01"),LocalDate.parse("2026-12-31"),Json.write(terms.toJson()));
        var warehouse=new MockMultipartFile("warehouse","warehouse.csv","text/csv",
            ("运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\n1Z-1,2026-03-01,500,10,10,10,否,否\n").getBytes(StandardCharsets.UTF_8));
        var bills=new MockMultipartFile("bills","bills.csv","text/csv",
            ("账单号,行号,运单号,费目,计费克,收费分\nST1,L1,1Z-1,BASE,500,4500\n").getBytes(StandardCharsets.UTF_8));
        IdentityContext.with(space,"alice","LOGISTICS",()->{
            var preview=upload("upload-test","UPS","C-UP",6000,warehouse,bills,"");
            String hash=String.valueOf(preview.get("hash"));
            assertEquals(64,hash.length());
            assertTrue(String.valueOf(preview.get("preview")).contains("1 个费率版本"));
            assertThrows(IllegalArgumentException.class,()->upload("upload-test","UPS","C-UP",6000,warehouse,bills,"wrong"));
            var imported=upload("upload-test","UPS","C-UP",6000,warehouse,bills,hash);
            UUID dataset=(UUID)imported.get("id");
            assertEquals("PARCEL",admin.queryForObject("select kind from dataset where space=? and id=?",String.class,space,dataset));
            assertEquals(1,admin.queryForObject("select jsonb_array_length(body->'contract'->'rates') from dataset where space=? and id=?",Integer.class,space,dataset));
            assertEquals("2026-01-01",admin.queryForObject("select body->'contract'->'rates'->0->>'from' from dataset where space=? and id=?",String.class,space,dataset));
            assertEquals(1,admin.queryForObject("select jsonb_array_length(body->'shipments') from dataset where space=? and id=?",Integer.class,space,dataset));
            assertEquals(1,admin.queryForObject("select jsonb_array_length(body->'statements') from dataset where space=? and id=?",Integer.class,space,dataset));
            var missing=assertThrows(IllegalArgumentException.class,()->upload("upload-test","UPS","C-NONE",6000,warehouse,bills,""));
            assertTrue(missing.getMessage().contains("未找到匹配的已发布合同"),missing.getMessage());
            return null;
        });
    }

    @Test void sourceFactIdentityRevisionAdjustmentAndDuplicateParity(){
        String space=space("source"),other=space("source-other");
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        String body="{\"kind\":\"PARCEL\",\"name\":\"rel\"}";

        UUID dataset=relations.inWrite(tenant,()->{
            UUID created=relations.dataset(tenant,UUID.randomUUID(),"rel","a".repeat(64),body,"alice");
            assertEquals(created,relations.dataset(tenant,UUID.randomUUID(),"rel","a".repeat(64),body,"alice"));
            assertNull(relations.inputForDataset(tenant,created));
            assertEquals(created,relations.existingDataset(tenant,"a".repeat(64)));
            assertNull(relations.existingDataset(tenant,"b".repeat(64)));
            return created;
        });
        assertEquals(1,admin.queryForObject("select count(*) from dataset where space=?",Integer.class,space));
        assertEquals("rel",admin.queryForObject("select body->>'name' from dataset where space=? and id=?",String.class,space,dataset));
        UUID input=relations.inWrite(tenant,()->relations.insertInput(tenant,dataset,"UPS","C-1","alice"));
        assertNull(relations.inRead(tenant,()->relations.latestInput(tenant,"UPS","C-1")));
        admin.update("update parcel_input_revision set status='PUBLISHED',published_at=now() where space=? and id=?",space,input);
        assertEquals(input,relations.inRead(tenant,()->relations.latestInput(tenant,"UPS","C-1")));
        assertEquals(input,relations.inRead(tenant,()->relations.inputForDataset(tenant,dataset)));
        assertEquals("CN-US",admin.queryForObject("select route from parcel_input_revision where space=? and id=?",String.class,space,input));

        UUID shipment=relations.inWrite(tenant,()->relations.shipment(tenant,"UPS","1Z-1"));
        assertNull(relations.inRead(tenant,()->relations.findShipment(tenant,"UPS","1Z-NONE")));
        assertEquals(shipment,relations.inRead(tenant,()->relations.findShipment(tenant,"UPS","1Z-1")));
        assertEquals(shipment,relations.inWrite(tenant,()->relations.shipment(tenant,"UPS","1Z-1")));
        assertEquals(1,admin.queryForObject("select count(*) from parcel_shipment where space=?",Integer.class,space));
        UUID statement=relations.inWrite(tenant,()->relations.statement(tenant,"UPS","ST-1"));
        assertEquals(statement,relations.inWrite(tenant,()->relations.statement(tenant,"UPS","ST-1")));
        assertEquals(1,admin.queryForObject("select count(*) from carrier_statement where space=?",Integer.class,space));

        UUID line1=relations.inWrite(tenant,()->relations.chargeLine(tenant,statement,"L1"));
        assertEquals(line1,relations.inWrite(tenant,()->relations.chargeLine(tenant,statement,"L1")));
        UUID line2=relations.inWrite(tenant,()->relations.chargeLine(tenant,statement,"L2"));
        assertEquals("CONFIRMED",admin.queryForObject("select identity_status from charge_line where space=? and id=?",String.class,space,line1));

        UUID sourceDoc=UUID.randomUUID();
        UUID rev1=relations.inWrite(tenant,()->relations.chargeRevision(tenant,line1,1,shipment,"1Z-1","BASE","ORIGINAL","CNY",new BigDecimal("4500.00"),sourceDoc,"p1"));
        UUID rev2=relations.inWrite(tenant,()->relations.chargeRevision(tenant,line2,1,shipment,"1Z-1","BASE","ORIGINAL","CNY",new BigDecimal("4500.00"),sourceDoc,"p2"));
        assertEquals(Json.write(admin.queryForMap("select id,fee_code,line_kind,original_amount,currency,shipment_id from charge_revision where space=? and charge_line_id=? order by revision desc limit 1",space,line1)),
            Json.write(relations.inRead(tenant,()->relations.latestCharge(tenant,line1))));
        assertEquals(Json.write(admin.queryForMap("""
            select id,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,
             original_amount,reported_grams,source_document_id,source_anchor,origin,confirmed
            from charge_revision where space=? and id=?
            """,space,rev1)),Json.write(relations.inRead(tenant,()->relations.revision(tenant,rev1))));
        assertNull(relations.inRead(tenant,()->relations.revision(tenant,UUID.randomUUID())));
        assertNull(relations.inRead(tenant,()->relations.revisionRow(tenant,UUID.randomUUID())));
        assertEquals(rev1,relations.inRead(tenant,()->relations.revisionRow(tenant,line1)).get("id"));
        assertEquals(rev1,relations.inRead(tenant,()->relations.resolveOriginal(tenant,"UPS","ST-1","L1")).get("id"));
        assertNull(relations.inRead(tenant,()->relations.resolveOriginal(tenant,"UPS","ST-1","L9")));

        relations.inWrite(tenant,()->{relations.inputCharge(tenant,input,rev1);relations.inputCharge(tenant,input,rev1);return null;});
        assertEquals(1,admin.queryForObject("select count(*) from input_charge where space=? and input_revision_id=? and charge_revision_id=?",Integer.class,space,input,rev1));

        // 待处理调整：on conflict(space,source_revision_id) 保留首次；修订后待处理调整跟随新修订
        relations.inWrite(tenant,()->{
            relations.pendingAdjustment(tenant,rev1,shipment,"ORIGINAL","CNY","ST-1","L2","补收差异");
            relations.pendingAdjustment(tenant,rev1,shipment,"ORIGINAL","CNY","ST-1","L2","重复忽略");
            return null;
        });
        UUID adj=admin.queryForObject("select id from charge_adjustment where space=? and source_revision_id=?",UUID.class,space,rev1);
        assertEquals("补收差异",admin.queryForObject("select reason from charge_adjustment where space=? and id=?",String.class,space,adj));
        assertEquals(1,admin.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,space));
        assertEquals(Json.write(admin.queryForMap("""
            select a.id,a.state,a.kind,a.currency,a.shipment_id,a.reference_statement,a.reference_line,a.reason,
             a.source_revision_id,a.target_revision_id,a.resolved_by,a.resolved_at,
             s.charge_line_id as source_line_id,s.shipment_id as source_shipment,s.original_amount as source_amount,
             s.fee_code as source_fee,s.original_tracking,s.line_kind as source_kind,
             sl.external_line_id as source_line,sst.statement_number as source_statement,sst.carrier
            from charge_adjustment a
            join charge_revision s on s.space=a.space and s.id=a.source_revision_id
            join charge_line sl on sl.space=s.space and sl.id=s.charge_line_id
            join carrier_statement sst on sst.space=sl.space and sst.id=sl.statement_id
            where a.space=? and a.id=?
            """,space,adj)),Json.write(relations.inRead(tenant,()->relations.adjustment(tenant,adj))));
        var locked=relations.inWrite(tenant,()->relations.lockAdjustment(tenant,adj));
        assertEquals("PENDING",locked.get("state"));
        assertThrows(EmptyResultDataAccessException.class,()->relations.inRead(tenant,()->relations.adjustment(tenant,UUID.randomUUID())));
        assertThrows(EmptyResultDataAccessException.class,()->relations.inWrite(tenant,()->relations.lockAdjustment(tenant,UUID.randomUUID())));
        relations.inWrite(tenant,()->{relations.lockChargeLine(tenant,line1);return null;});

        UUID revised=relations.inWrite(tenant,()->relations.reviseRevision(tenant,rev1,shipment,new BigDecimal("4000.00")));
        assertEquals(2,admin.queryForObject("select revision from charge_revision where space=? and id=?",Integer.class,space,revised));
        assertEquals(0,new BigDecimal("4000.00").compareTo(admin.queryForObject("select original_amount from charge_revision where space=? and id=?",BigDecimal.class,space,revised)));
        assertEquals(0,new BigDecimal("4500.00").compareTo(admin.queryForObject("select original_amount from charge_revision where space=? and id=?",BigDecimal.class,space,rev1)),"旧修订不可变");
        assertEquals(adj,admin.queryForObject("select id from charge_adjustment where space=? and source_revision_id=? and state='PENDING'",UUID.class,space,revised));
        assertThrows(EmptyResultDataAccessException.class,()->relations.inWrite(tenant,()->relations.reviseRevision(tenant,UUID.randomUUID(),shipment,BigDecimal.ONE)));

        // 重复收费候选与人工复核：冲突保留首次
        var duplicates=relations.inRead(tenant,()->relations.duplicateCandidates(tenant,shipment,"base"));
        assertEquals(2,duplicates.size());
        assertEquals(Json.write(admin.queryForList("""
            select * from (
             select distinct on (c.charge_line_id)
              c.charge_line_id,c.id as charge_revision_id,c.original_amount,c.currency,c.revision,
              l.external_line_id,st.statement_number,c.created_at as charge_created_at
             from charge_revision c
             join charge_line l on l.space=c.space and l.id=c.charge_line_id
             join carrier_statement st on st.space=l.space and st.id=l.statement_id
             where c.space=? and c.shipment_id=? and c.line_kind='ORIGINAL' and upper(c.fee_code)=?
             order by c.charge_line_id,c.revision desc
            ) t order by charge_created_at,statement_number,external_line_id,charge_line_id
            """,space,shipment,"BASE")),Json.write(duplicates));
        assertNull(relations.inRead(tenant,()->relations.duplicateReview(tenant,line2)));
        assertEquals(1,relations.inWrite(tenant,()->relations.insertDuplicateReview(tenant,line2,line1,"CONFIRMED","重复收费","bob")));
        assertEquals(0,relations.inWrite(tenant,()->relations.insertDuplicateReview(tenant,line2,line1,"REJECTED","重复忽略","bob")));
        assertEquals("CONFIRMED",relations.inRead(tenant,()->relations.duplicateReview(tenant,line2)).get("state"));
        var reviews=relations.inRead(tenant,()->relations.duplicateReviews(tenant,List.of(line1,line2)));
        assertEquals(1,reviews.size());
        assertEquals(Json.write(admin.queryForList("""
            select charge_line_id,canonical_line_id,state,reason,reviewed_by,created_at
            from charge_duplicate_review where space=? and charge_line_id in (?,?)
            """,space,line1,line2)),Json.write(reviews));

        // 运单输入关联与跨输入复制
        UUID dataset2=relations.inWrite(tenant,()->relations.dataset(tenant,UUID.randomUUID(),"rel2","b".repeat(64),body,"alice"));
        UUID input2=relations.inWrite(tenant,()->relations.insertInput(tenant,dataset2,"UPS","C-2","alice"));
        admin.update("""
            insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,
             ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin)
            values(?,?,?,?,?,?,?,?,?,?,?,true,'HANDED_OVER','LEGACY')
            """,UUID.randomUUID(),space,input,shipment,"1Z-1","1Z-1",java.sql.Date.valueOf("2026-03-01"),500,10,10,10);
        assertEquals(1,relations.inWrite(tenant,()->relations.copyShipmentRevisions(tenant,input,input2)));
        assertEquals(1,admin.queryForObject("select count(*) from parcel_shipment_revision where space=? and input_revision_id=?",Integer.class,space,input2));
        assertEquals("1Z-1",admin.queryForObject("select tracking_normalized from parcel_shipment_revision where space=? and input_revision_id=?",String.class,space,input2));
        var inputs=relations.inRead(tenant,()->relations.inputsForShipment(tenant,List.of(shipment)));
        assertEquals(2,inputs.size());
        assertTrue(inputs.containsAll(List.of(input,input2)));

        // 调整：直接关联与未匹配运单的待处理分支；确认/驳回状态 CAS 与 reason 追加
        UUID line3=relations.inWrite(tenant,()->relations.chargeLine(tenant,statement,"L3"));
        UUID rev3=relations.inWrite(tenant,()->relations.chargeRevision(tenant,line3,1,null,"1Z-1","BASE","ORIGINAL","CNY",new BigDecimal("100.00"),sourceDoc,"p3"));
        relations.inWrite(tenant,()->{relations.pendingAdjustment(tenant,rev3,null,"ORIGINAL","CNY","ST-1","L2","未匹配运单");return null;});
        UUID pendingAdj=admin.queryForObject("select id from charge_adjustment where space=? and source_revision_id=?",UUID.class,space,rev3);
        assertNull(admin.queryForObject("select shipment_id from charge_adjustment where space=? and id=?",UUID.class,space,pendingAdj));
        var adjustments=relations.inRead(tenant,()->relations.adjustmentsForShipments(tenant,List.of(shipment)));
        assertEquals(2,adjustments.size(),"直接分支与经引用行解析的待处理分支都要返回");
        var adjustmentIds=adjustments.stream().map(row->(UUID)row.get("id")).toList();
        assertTrue(adjustmentIds.containsAll(List.of(adj,pendingAdj)));

        assertEquals(1,relations.inWrite(tenant,()->relations.rejectAdjustment(tenant,pendingAdj,"不符合规则","bob")));
        var rejected=admin.queryForMap("select state,reason,resolved_by,version from charge_adjustment where space=? and id=?",space,pendingAdj);
        assertEquals("REJECTED",rejected.get("state"));
        assertEquals("未匹配运单\n处理：不符合规则",rejected.get("reason"));
        assertEquals("bob",rejected.get("resolved_by"));
        assertEquals(1L,((Number)rejected.get("version")).longValue());
        assertEquals(0,relations.inWrite(tenant,()->relations.rejectAdjustment(tenant,pendingAdj,"再次","bob")));

        UUID line4=relations.inWrite(tenant,()->relations.chargeLine(tenant,statement,"L4"));
        UUID rev4=relations.inWrite(tenant,()->relations.chargeRevision(tenant,line4,1,shipment,"1Z-1","BASE","ORIGINAL","CNY",new BigDecimal("100.00"),sourceDoc,"p4"));
        relations.inWrite(tenant,()->{relations.pendingAdjustment(tenant,rev4,shipment,"ORIGINAL","CNY","ST-1","L1","补收");return null;});
        UUID confirmAdj=admin.queryForObject("select id from charge_adjustment where space=? and source_revision_id=?",UUID.class,space,rev4);
        assertEquals(1,relations.inWrite(tenant,()->relations.confirmAdjustment(tenant,confirmAdj,rev2,shipment,"人工确认","carol")));
        var confirmed=admin.queryForMap("select state,reason,resolved_by,target_revision_id,version from charge_adjustment where space=? and id=?",space,confirmAdj);
        assertEquals("CONFIRMED",confirmed.get("state"));
        assertEquals("补收\n处理：人工确认",confirmed.get("reason"));
        assertEquals("carol",confirmed.get("resolved_by"));
        assertEquals(rev2,confirmed.get("target_revision_id"));
        assertEquals(0,relations.inWrite(tenant,()->relations.confirmAdjustment(tenant,confirmAdj,rev2,shipment,"重复","carol")));
        BigDecimal net=relations.inRead(tenant,()->relations.confirmedNet(tenant,line2));
        assertEquals(0,new BigDecimal("100.00").compareTo(net));
        assertEquals(0,BigDecimal.ZERO.compareTo(relations.inRead(tenant,()->relations.confirmedNet(tenant,line1))));

        // 跨租户：RLS 隔离，读不可见、写不命中
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertNull(relations.inRead(stranger,()->relations.findShipment(stranger,"UPS","1Z-1")));
        assertNull(relations.inRead(stranger,()->relations.revision(stranger,rev1)));
        assertNull(relations.inRead(stranger,()->relations.latestInput(stranger,"UPS","C-1")));
        assertTrue(relations.inRead(stranger,()->relations.duplicateCandidates(stranger,shipment,"BASE")).isEmpty());
        assertTrue(relations.inRead(stranger,()->relations.inputsForShipment(stranger,List.of(shipment))).isEmpty());
        assertEquals(0,relations.inRead(stranger,()->relations.adjustmentsForShipments(stranger,List.of(shipment))).size());
        assertThrows(EmptyResultDataAccessException.class,()->relations.inRead(stranger,()->relations.adjustment(stranger,adj)));
        assertThrows(EmptyResultDataAccessException.class,()->relations.inWrite(stranger,()->relations.lockAdjustment(stranger,adj)));
        assertEquals(0,relations.inWrite(stranger,()->relations.confirmAdjustment(stranger,confirmAdj,rev2,shipment,"越权","eve")));
        assertEquals(0,relations.inWrite(stranger,()->relations.rejectAdjustment(stranger,confirmAdj,"越权","eve")));
        assertEquals(0,BigDecimal.ZERO.compareTo(relations.inRead(stranger,()->relations.confirmedNet(stranger,line2))));
        UUID strangerShipment=relations.inWrite(stranger,()->relations.shipment(stranger,"UPS","1Z-1"));
        assertNotEquals(shipment,strangerShipment,"跨租户同运单号各自独立");
    }

    private Map<String,Object> upload(String name,String carrier,String contract,int divisor,
            org.springframework.web.multipart.MultipartFile warehouse,org.springframework.web.multipart.MultipartFile bills,
            String confirmation){
        try{
            return uploads.upload(name,carrier,contract,divisor,null,warehouse,bills,confirmation,()->"alice");
        }catch(java.io.IOException failure){
            throw new java.io.UncheckedIOException(failure);
        }
    }
    private static ContractTerms terms(String contract,LocalDate from,LocalDate through,int divisor){
        return new ContractTerms("UPS",contract,"CN-US","STANDARD_PARCEL","CNY",from,through,divisor,"CM","G",
            500,500,4500,1200,false,"",0,0,"WEIGHT_SUBTOTAL","BUNDLED_IN_BASE","STEP_CEIL_HALF_UP",null);
    }
    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
