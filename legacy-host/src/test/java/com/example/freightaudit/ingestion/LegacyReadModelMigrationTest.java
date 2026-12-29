package com.example.freightaudit.ingestion;

import static com.example.freightaudit.ingestion.ReconciliationRunTest.*;
import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.Json;
import com.example.freightaudit.TestMappers;
import com.example.freightaudit.reconciliation.AuditResult;
import com.example.freightaudit.security.AlertRepository;
import com.example.freightaudit.web.ChineseLabels;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** P6-B：legacy 读模型/批次/队列/工作台/告警经 MyBatis Mapper 的等价语义与分块。 */
class LegacyReadModelMigrationTest {
    @BeforeAll static void database(){ReconciliationRunTest.start();}
    @AfterAll static void stop(){ReconciliationRunTest.stop();}
    @AfterEach void clear(){org.springframework.security.core.context.SecurityContextHolder.clearContext();
        com.example.freightaudit.security.IdentityContext.clear();}

    @Test void auditStoreDatasetResultsAndRecoveryEventKeepIdempotencyAndChunking() throws Exception {
        try(var s=scope("p6b_read_model","p6b_read")){
            var admin=new JdbcTemplate(s.owner);
            admin.execute("grant select,insert,update,delete on shipment_result,claim_registration to "+s.role);
            admin.execute("grant select on extraction to "+s.role);
            login(s.access,"p6b_read");
            var tenant=s.access.current();
            var source=s.jdbc.getDataSource();
            var mapper=TestMappers.p6b(source).auditStore();
            var store=new AuditStore(mapper,ObservationRegistry.create(),
                com.example.freightaudit.support.EmbeddedIdentityDirectory.of(s.jdbc));
            String payload=Json.write(Map.of(
                "name","legacy-parcel","kind","PARCEL",
                "contract",Map.of("currency","CNY","billingIncrementGrams",500,"volumetricDivisorCm3PerKg",5000),
                "shipments",List.of(Map.of("trackingId","CN900")),
                "statements",List.of(Map.of("statementNumber","S1","lines",
                    List.of(Map.of("lineId","L1","trackingId","CN900","chargeCode","BASE","amountCents",1000))))));
            UUID first=s.tx.write(tenant,()->store.importDataset(payload,"fixture"));
            UUID second=s.tx.write(tenant,()->store.importDataset(payload,"fixture"));
            assertEquals(first,second,"同一数据集重复导入必须幂等");
            assertEquals(1,admin.queryForObject("select count(*) from dataset where space=? and kind='PARCEL'",Integer.class,tenant.tenant()));
            assertEquals(2,admin.queryForObject("select count(*) from audit_event where space=? and action='IMPORT'",Integer.class,tenant.tenant()));
            assertTrue(store.datasets().stream().anyMatch(row->first.equals(row.get("id"))));
            assertEquals("PARCEL",store.dataset(first).path("kind").asText());

            UUID run=UUID.randomUUID();
            admin.update("insert into audit_run(id,space,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,?,'COMPLETED','test',current_date,'fixture')",
                run,tenant.tenant(),first);
            store.requireRun(run);
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->store.requireRun(UUID.randomUUID()));
            var results=new ArrayList<AuditResult>(520);
            for(int i=0;i<520;i++)results.add(new AuditResult(String.format("T%04d",i),"CN","FILE","CNY","2026-10-16",
                "ANOMALY_DETECTED","NORMAL",BigDecimal.TEN,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,
                List.of(new AuditResult.Finding("OVERBILLED",BigDecimal.ONE,"x")),Map.of("k",i),List.of()));
            s.tx.write(tenant,()->{store.saveResults(run,results);return null;});
            assertEquals(520,admin.queryForObject("select count(*) from shipment_result where run_id=?",Integer.class,run));
            assertEquals(520,store.results(run).size());
            assertEquals("T0007",store.result(run,"T0007").path("trackingId").asText());
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->store.result(run,"MISSING"));
            store.recoveryEvent("P6B_RECOVERY",run.toString(),Map.of("k","v"));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='P6B_RECOVERY'",Integer.class,tenant.tenant()));
            assertTrue(store.runs().stream().anyMatch(row->run.equals(row.get("id"))));
        }
    }

    @Test void queueFiltersSummaryAndChartsUseMapperWithNullKeys() throws Exception {
        try(var s=scope("p6b_queue","p6b_queue")){
            var admin=new JdbcTemplate(s.owner);
            admin.execute("grant select on extraction to "+s.role);
            admin.execute("grant select,insert,update,delete on carrier,shipment_result,claim_registration to "+s.role);
            login(s.access,"p6b_queue");
            var tenant=s.access.current();
            var source=s.jdbc.getDataSource();
            var mappers=TestMappers.p6b(source);
            var queue=new QueueRepository(mappers.queue(),s.tx,new ChineseLabels(),
                Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"),ZoneId.of("Asia/Shanghai")));
            UUID data=UUID.randomUUID(),run=UUID.randomUUID();
            admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'q','PARCEL',repeat('b',64),'{}',?,?)",data,"p6b_queue",tenant.tenant());
            admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)",run,data);
            result(admin,run,"CN900","ANOMALY_DETECTED",2,List.of(Map.of("code","OVERBILLED","amount",2,"evidence","x")),List.of());
            result(admin,run,"CN901","ANOMALY_DETECTED",2,List.of(Map.of("code","OVERBILLED","amount",2,"evidence","y")),List.of());
            result(admin,run,"CN902","CLEAN",0,List.of(),List.of());
            assertEquals(3L,queue.page(tenant,run,Map.of(),0,20).get("total"));
            assertEquals(1L,queue.page(tenant,run,Map.of("q","cn901"),0,20).get("total"));
            assertEquals(0L,queue.page(tenant,run,Map.of("q","' OR 1=1 --"),0,20).get("total"));
            assertEquals(2L,queue.page(tenant,run,Map.of("state","待复核"),0,20).get("total"));
            assertEquals(2L,queue.page(tenant,run,Map.of("reason",new ChineseLabels().label("OVERBILLED")),0,20).get("total"));
            assertEquals(2L,queue.page(tenant,run,Map.of("scope","pending"),0,20).get("total"));
            assertEquals(0L,queue.page(tenant,run,Map.of("scope","proof"),0,20).get("total"));
            var page=queue.page(tenant,run,Map.of("q","CN900"),0,20);
            @SuppressWarnings("unchecked")
            var row=((List<Map<String,Object>>)page.get("rows")).getFirst();
            assertEquals("CN900",row.get("trackingId"));
            assertEquals("-1",row.get("revision"));
            assertEquals("待复核",row.get("state"));
            assertEquals("有效期内",row.get("urgency"));
            assertEquals(Boolean.TRUE,row.get("eligible"));
            assertEquals(Boolean.FALSE,row.get("bulk"));
            assertEquals("有效期内",queue.rows(tenant,run,Map.of("q","CN900"),0,1).getFirst().path("urgency").asText());
            var summary=queue.summary(tenant,run,Map.of(),true);
            assertEquals(3L,summary.get("total"));
            assertEquals(2L,summary.get("pending"));
            assertEquals("暂无统计结果",summary.get("statistics"));
            assertTrue(((List<?>)summary.get("states")).contains("待复核"));
            assertEquals(1,((List<?>)summary.get("carriers")).size());
            assertEquals(1,((List<?>)summary.get("dates")).size());
            assertEquals(1,((List<?>)summary.get("reasons")).size());
            assertTrue(summary.containsKey("currencies"));

            var workspace=new WorkspaceRepository(mappers.workspace(),s.tx,null,null,false,
                com.example.freightaudit.support.EmbeddedIdentityDirectory.of(s.jdbc),null);
            var snapshot=workspace.snapshot(tenant,data);
            assertEquals(tenant.tenant(),snapshot.get("space"));
            assertEquals(Boolean.TRUE,snapshot.get("publish"));
            assertTrue(snapshot.containsKey("datasets"));
            assertTrue(snapshot.containsKey("runs"));
            assertTrue(snapshot.containsKey("cases"));
            workspace.schedule(tenant,data,true);
            assertTrue(admin.queryForObject("select scheduled from dataset where id=?",Boolean.class,data));
            workspace.carrier(tenant,"CN","测试承运商");
            assertEquals("测试承运商",admin.queryForObject("select name from carrier where space=? and code='CN'",String.class,tenant.tenant()));
            assertTrue(admin.queryForObject("select count(*) from audit_event where space=? and action in ('SCHEDULE_CHANGED','CARRIER_SAVED')",Integer.class,tenant.tenant())>=2);
            assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->workspace.schedule(tenant,UUID.randomUUID(),true));

            AlertRepository alerts=s.alerts;
            UUID alert=alerts.raise(tenant,"DOCUMENT","BIZ-1","DOC_FAIL","WARNING","处理失败",Map.of("x",1));
            assertEquals(1,((Number)alerts.summary(tenant).get("open")).intValue());
            assertEquals(1,alerts.acknowledge(tenant,alert));
            assertEquals("ACKNOWLEDGED",admin.queryForObject("select state from audit_alert where id=?",String.class,alert));
            assertEquals(1,alerts.resolve(tenant,alert,"已修复"));
            assertEquals("RESOLVED",admin.queryForObject("select state from audit_alert where id=?",String.class,alert));
            assertEquals(1,((Number)alerts.summary(tenant).get("resolved")).intValue());
            var trace=alerts.trace(tenant,"BIZ-1",20);
            assertFalse(((List<?>)trace.get("alerts")).isEmpty());
            assertTrue(((List<?>)trace.get("events")).size()>=3);
            assertEquals(1,alerts.list(tenant,"RESOLVED",20).size());
            assertThrows(IllegalArgumentException.class,()->alerts.trace(tenant,"",20));
        }
    }

    private static void result(JdbcTemplate admin,UUID run,String tracking,String status,int recoverable,
            List<Map<String,Object>> findings,List<String> qualityIssues){
        String body=Json.write(Map.of("trackingId",tracking,"carrier","CN","channel","FILE","scanDate","2026-10-16",
            "currency","CNY","status",status,"recoverable",recoverable,"qualityIssues",qualityIssues,"findings",findings));
        admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?::jsonb)",
            run,tracking,"CNY",status,recoverable,body);
    }
}
