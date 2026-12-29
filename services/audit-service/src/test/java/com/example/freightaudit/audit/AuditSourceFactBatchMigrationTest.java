package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.mapper.RelationQueryMapper;
import com.example.freightaudit.audit.reconciliation.mapper.SourceFactMapper;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * P3-C / P3-03：集合批量（shipment/statement/chargeLine/inputCharge/chargeRevision/adjustment）
 * 与成对 unnest 查询迁 MyBatis 后，以真实 PG + 非 owner 运行账号验证：
 * 跨块（500 行）写入完整、on conflict 幂等、uuid[]/text[] 数组成对不交叉、与 JDBC oracle 结果等价、
 * 批量失败整域回滚与跨租户 RLS。
 */
class AuditSourceFactBatchMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p3c_batch");
    static final String RUNTIME_ROLE="audit_p3c_runtime";
    static final String RUNTIME_PASSWORD="p3c-only";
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
    TenantDataSource scoped;
    TenantTransactions tx;
    ParcelRelationRepository relations;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        scoped=new TenantDataSource(raw);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        relations=new ParcelRelationRepository(new JdbcTemplate(scoped),tx,
            template.getMapper(RelationQueryMapper.class),template.getMapper(SourceFactMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RatingReadMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
    }
    @AfterEach void close(){
        com.example.freightaudit.audit.security.IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    @Test void batchIdentityWritesAndPairingMatchJdbcOracle() throws Exception {
        String space=space("batch"),other=space("batch-other");
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        String body="{\"kind\":\"PARCEL\",\"name\":\"batch\"}";
        UUID dataset=relations.inWrite(tenant,()->relations.dataset(tenant,UUID.randomUUID(),"batch","a".repeat(64),body,"alice"));
        UUID input=relations.inWrite(tenant,()->relations.insertInput(tenant,dataset,"UPS","C-BATCH","alice"));
        UUID document=UUID.randomUUID();
        UUID tariff=UUID.randomUUID();
        admin.update("""
            insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author,status)
            values(?,?,?,?,date '2026-01-01',date '2026-12-31',5000,'{}'::jsonb,'alice','DRAFT')
            """,tariff,space,"UPS","C-BATCH");

        // 运单集合：620 行跨 500 行块；重复插入幂等
        var trackings=new ArrayList<String>();
        for(int i=0;i<620;i++)trackings.add(String.format("CN%06d",i));
        relations.inWrite(tenant,()->{relations.insertShipments(tenant,"UPS",trackings);return null;});
        assertEquals(620,admin.queryForObject("select count(*) from parcel_shipment where space=?",Integer.class,space));
        var shipments=relations.inRead(tenant,()->relations.shipmentIds(tenant,"UPS",trackings));
        assertEquals(620,shipments.size());
        var expectedShipments=new HashMap<String,UUID>();
        for(var row:admin.queryForList("select id,tracking_normalized from parcel_shipment where space=? and carrier=?",space,"UPS"))
            expectedShipments.put(String.valueOf(row.get("tracking_normalized")),(UUID)row.get("id"));
        assertEquals(Json.write(new java.util.TreeMap<>(expectedShipments)),Json.write(new java.util.TreeMap<>(shipments)));
        var before=admin.queryForList("select id,tracking_normalized from parcel_shipment where space=? order by tracking_normalized",space);
        relations.inWrite(tenant,()->{relations.insertShipments(tenant,"UPS",trackings);return null;});
        assertEquals(Json.write(before),Json.write(admin.queryForList("select id,tracking_normalized from parcel_shipment where space=? order by tracking_normalized",space)));
        assertTrue(relations.inRead(tenant,()->relations.shipmentIds(tenant,"UPS",List.<String>of())).isEmpty());

        // 运单修订批量写入（含空 tariff_version_id）
        var revisionRows=new ArrayList<Object[]>();
        for(int i=0;i<620;i++){
            revisionRows.add(new Object[]{UUID.randomUUID(),space,input,shipments.get(String.format("CN%06d",i)),
                String.format("CN%06d",i),"RAW-"+i,java.sql.Date.valueOf("2026-10-15"),new BigDecimal("500"),
                new BigDecimal("10"),new BigDecimal("10"),new BigDecimal("10"),i%2==0,
                i%7==0?"LABEL_CANCELLED_BEFORE_HANDOVER":"HANDED_OVER",document,"运单表第 "+(i+2)+" 行",
                i%3==0?null:tariff});
        }
        relations.inWrite(tenant,()->{relations.batchShipmentRevisions(tenant,revisionRows);return null;});
        assertEquals(620,admin.queryForObject("select count(*) from parcel_shipment_revision where space=? and input_revision_id=?",Integer.class,space,input));
        var sample=admin.queryForMap("""
            select shipment_id,original_tracking,tracking_normalized,ship_date,scale_grams,length_cm,width_cm,height_cm,
             mass_unit,dimension_unit,remote_authorized,status,source_document_id,source_anchor,origin,tariff_version_id
            from parcel_shipment_revision where space=? and input_revision_id=? and tracking_normalized='CN000007'
            """,space,input);
        assertEquals("RAW-7",sample.get("original_tracking"));
        assertEquals("LABEL_CANCELLED_BEFORE_HANDOVER",sample.get("status"));
        assertEquals("g",sample.get("mass_unit"));
        assertEquals("cm",sample.get("dimension_unit"));
        assertEquals("FILE",sample.get("origin"));
        assertEquals(Boolean.FALSE,sample.get("remote_authorized"));
        assertEquals(0,new BigDecimal("500").compareTo((BigDecimal)sample.get("scale_grams")));
        assertEquals(java.sql.Date.valueOf("2026-10-15"),sample.get("ship_date"));
        assertEquals(tariff,sample.get("tariff_version_id"));
        var nullTariff=admin.queryForMap("select tariff_version_id from parcel_shipment_revision where space=? and input_revision_id=? and tracking_normalized='CN000000'",space,input);
        assertNull(nullTariff.get("tariff_version_id"));

        // 对账单集合：620 行；重复幂等
        var statements=new ArrayList<String>();
        for(int i=0;i<620;i++)statements.add(String.format("S%06d",i));
        relations.inWrite(tenant,()->{relations.insertStatements(tenant,"UPS",statements);return null;});
        assertEquals(620,admin.queryForObject("select count(*) from carrier_statement where space=?",Integer.class,space));
        var statementIds=relations.inRead(tenant,()->relations.statementIds(tenant,"UPS",statements));
        assertEquals(620,statementIds.size());
        relations.inWrite(tenant,()->{relations.insertStatements(tenant,"UPS",statements);return null;});
        assertEquals(620,admin.queryForObject("select count(*) from carrier_statement where space=?",Integer.class,space));

        // charge_line 批量写入（跨块 520 行，含冲突忽略）与 (statement, line) 成对 unnest
        var lineRows=new ArrayList<Object[]>();
        for(int i=0;i<520;i++)lineRows.add(new Object[]{UUID.randomUUID(),space,statementIds.get(statements.get(i)),"L1"});
        relations.inWrite(tenant,()->{relations.insertChargeLines(tenant,lineRows);return null;});
        relations.inWrite(tenant,()->{relations.insertChargeLines(tenant,lineRows);return null;});
        assertEquals(520,admin.queryForObject("select count(*) from charge_line where space=?",Integer.class,space));
        // 交叉陷阱：A 只有 L1，B 只有 L2；查询 (A,L1),(B,L2) 只能返回 2 行
        UUID sa=statementIds.get(statements.get(0)),sb=statementIds.get(statements.get(1));
        UUID crossA=relations.inWrite(tenant,()->relations.chargeLine(tenant,sa,"X1"));
        UUID crossB=relations.inWrite(tenant,()->relations.chargeLine(tenant,sb,"X2"));
        var paired=relations.inRead(tenant,()->relations.chargeLineIds(tenant,List.<Object[]>of(new Object[]{sa,"X1"},new Object[]{sb,"X2"})));
        assertEquals(2,paired.size(),"成对 unnest 不得产生交叉匹配");
        assertEquals(crossA,paired.get(sa+"\u0000X1"));
        assertEquals(crossB,paired.get(sb+"\u0000X2"));
        var pairs=new ArrayList<Object[]>();
        for(int i=0;i<500;i++)pairs.add(new Object[]{statementIds.get(statements.get(i)),"L1"});
        for(int i=500;i<520;i++)pairs.add(new Object[]{statementIds.get(statements.get(i)),"L1"});
        for(int i=0;i<20;i++)pairs.add(new Object[]{statementIds.get(statements.get(0)),"MISSING-"+i});
        var found=relations.inRead(tenant,()->relations.chargeLineIds(tenant,pairs));
        assertEquals(520,found.size());
        assertTrue(relations.inRead(tenant,()->relations.chargeLineIds(tenant,List.<Object[]>of())).isEmpty());

        // 批量收费修订：每行 2 个修订，跨块；latestCharges 与 JDBC oracle 一致
        var lineIds=new ArrayList<UUID>();
        for(int i=0;i<520;i++)lineIds.add(found.get(statementIds.get(statements.get(i))+"\u0000L1"));
        UUID shipment0=shipments.get("CN000000");
        var chargeRows=new ArrayList<Object[]>();
        for(int index=0;index<520;index++){
            UUID line=lineIds.get(index);
            chargeRows.add(new Object[]{UUID.randomUUID(),space,line,1,shipment0,"CN000000","BASE","ORIGINAL","CNY",
                new BigDecimal("4500.00"),document,"第 1 版"});
            chargeRows.add(new Object[]{UUID.randomUUID(),space,line,2,shipment0,"CN000000","BASE","ORIGINAL","CNY",
                new BigDecimal("4000.00"),document,"第 2 版"});
        }
        relations.inWrite(tenant,()->{relations.batchChargeRevisions(tenant,chargeRows);return null;});
        assertEquals(1040,admin.queryForObject("select count(*) from charge_revision where space=?",Integer.class,space));
        var latest=relations.inRead(tenant,()->relations.latestCharges(tenant,lineIds));
        assertEquals(520,latest.size());
        for(var row:latest.values())assertEquals(2,((Number)row.get("revision")).intValue());
        var oracleLatest=new HashMap<UUID,Map<String,Object>>();
        for(var row:admin.queryForList("""
            select distinct on (charge_line_id)
             id,charge_line_id,revision,fee_code,line_kind,original_amount,shipment_id,currency
            from charge_revision where space=? order by charge_line_id,revision desc
            """,space))oracleLatest.put((UUID)row.get("charge_line_id"),row);
        assertEquals(Json.write(new java.util.TreeMap<>(oracleLatest).values()),Json.write(new java.util.TreeMap<>(latest).values()));
        assertTrue(relations.inRead(tenant,()->relations.latestCharges(tenant,List.<UUID>of())).isEmpty());

        // input_charge 批量幂等
        var inputChargeRows=new ArrayList<Object[]>();
        for(var row:chargeRows)if(((Number)row[3]).intValue()==2)inputChargeRows.add(new Object[]{space,input,row[0]});
        for(int i=0;i<20;i++)inputChargeRows.add(new Object[]{space,input,chargeRows.get(1)[0]});
        relations.inWrite(tenant,()->{relations.batchInputCharges(tenant,inputChargeRows);return null;});
        relations.inWrite(tenant,()->{relations.batchInputCharges(tenant,inputChargeRows);return null;});
        assertEquals(520,admin.queryForObject("select count(*) from input_charge where space=? and input_revision_id=?",Integer.class,space,input));

        // 待处理调整批量：唯一 source 冲突保留首次，创建人/状态/目标类型与 null 目标一致
        var adjustmentRows=new ArrayList<Object[]>();
        for(var row:chargeRows)if(((Number)row[3]).intValue()==1)adjustmentRows.add(new Object[]{UUID.randomUUID(),space,row[0],"ORIGINAL",shipment0,"CNY","待关联","S000001","L1"});
        adjustmentRows.add(new Object[]{UUID.randomUUID(),space,chargeRows.get(0)[0],"ORIGINAL",shipment0,"CNY","重复忽略","S000001","L1"});
        admin.execute("analyze charge_revision, charge_line, carrier_statement, charge_adjustment");
        relations.inWrite(tenant,()->{relations.batchPendingAdjustments(tenant,adjustmentRows);return null;});
        assertEquals(520,admin.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,space));
        var adj=admin.queryForMap("select state,target_kind,target_revision_id,reason,created_by,shipment_id,currency from charge_adjustment where space=? and source_revision_id=?",space,chargeRows.get(0)[0]);
        assertEquals("PENDING",adj.get("state"));
        assertEquals("ORIGINAL",adj.get("target_kind"));
        assertNull(adj.get("target_revision_id"));
        assertEquals("待关联",adj.get("reason"));
        assertEquals("alice",adj.get("created_by"));
        assertEquals(shipment0,adj.get("shipment_id"));
        assertEquals("CNY",adj.get("currency"));

        // 批量失败整域回滚：第二块唯一冲突时第一块也不得残留
        UUID dataset2=relations.inWrite(tenant,()->relations.dataset(tenant,UUID.randomUUID(),"batch2","b".repeat(64),body,"alice"));
        UUID input2=relations.inWrite(tenant,()->relations.insertInput(tenant,dataset2,"UPS","C-BATCH2","alice"));
        var failing=new ArrayList<Object[]>();
        for(int i=0;i<501;i++){
            String tracking=String.format("CN%06d",i%500);
            failing.add(new Object[]{UUID.randomUUID(),space,input2,shipments.get(tracking),tracking,"RAW-"+i,
                java.sql.Date.valueOf("2026-10-15"),new BigDecimal("500"),new BigDecimal("10"),new BigDecimal("10"),
                new BigDecimal("10"),true,"HANDED_OVER",document,"失败批次第 "+i+" 行",null});
        }
        assertThrows(RuntimeException.class,()->relations.inWrite(tenant,()->{relations.batchShipmentRevisions(tenant,failing);return null;}));
        assertEquals(0,admin.queryForObject("select count(*) from parcel_shipment_revision where space=? and input_revision_id=?",Integer.class,space,input2),"批量失败须整域回滚");

        // 跨租户：查询不可见，写入独立
        TenantContext stranger=new TenantContext("eve",other,"LOGISTICS");
        assertTrue(relations.inRead(stranger,()->relations.shipmentIds(stranger,"UPS",trackings)).isEmpty());
        assertTrue(relations.inRead(stranger,()->relations.statementIds(stranger,"UPS",statements)).isEmpty());
        assertTrue(relations.inRead(stranger,()->relations.chargeLineIds(stranger,List.<Object[]>of(new Object[]{sa,"X1"}))).isEmpty());
        assertTrue(relations.inRead(stranger,()->relations.latestCharges(stranger,lineIds)).isEmpty());
        relations.inWrite(stranger,()->{relations.insertShipments(stranger,"UPS",trackings.subList(0,10));return null;});
        var strangerShipments=relations.inRead(stranger,()->relations.shipmentIds(stranger,"UPS",trackings.subList(0,10)));
        assertEquals(10,strangerShipments.size());
        assertNotEquals(shipments.get("CN000000"),strangerShipments.get("CN000000"));
        assertEquals(10,admin.queryForObject("select count(*) from parcel_shipment where space=?",Integer.class,other));
    }

    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
