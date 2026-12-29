package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.QueueRepository;
import com.example.freightaudit.audit.ingestion.mapper.AuditQueryMapper;
import com.example.freightaudit.audit.ingestion.mapper.QueueQueryMapper;
import com.example.freightaudit.audit.security.AlertRepository;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantDataSource;
import com.example.freightaudit.audit.security.TenantTransactions;
import com.example.freightaudit.audit.security.mapper.AlertQueryMapper;
import com.example.freightaudit.audit.security.mapper.TenantContextMapper;
import com.example.freightaudit.audit.web.ChineseLabels;
import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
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
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P2-A / P2-01（G01、T03、T08）：audit 普通读模型迁 MyBatis 后，
 * 结果、键序、类型、NULL、分页总数、排序、显式租户条件与原 JDBC 逐项一致；
 * 空列表、零行、筛选校验与状态错误映射保持不变。使用真实 PG + 非 owner 运行账号。
 */
class AuditQueryMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_p2a_query");
    static final String RUNTIME_ROLE="audit_p2a_runtime";
    static final String RUNTIME_PASSWORD="p2a-only";
    static final Clock CLOCK=Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"),ZoneId.of("Asia/Shanghai"));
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
    JdbcTemplate jdbc;
    TenantTransactions tx;
    AuditStore store;
    QueueRepository queue;
    AlertRepository alerts;
    LegacyQueueOracle legacyQueue;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
            PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        jdbc=new JdbcTemplate(scoped);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        var scopeMapper=template.getMapper(TenantContextMapper.class);
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),scopeMapper);
        store=new AuditStore(jdbc,ObservationRegistry.create(),template.getMapper(AuditQueryMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.ImportMapper.class),
            template.getMapper(com.example.freightaudit.audit.reconciliation.mapper.RunMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditResultMapper.class),
            template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        var zh=new ChineseLabels();
        queue=new QueueRepository(template.getMapper(QueueQueryMapper.class),tx,zh,CLOCK);
        alerts=new AlertRepository(new SimpleMeterRegistry(),template.getMapper(AlertQueryMapper.class),template.getMapper(com.example.freightaudit.audit.security.mapper.AlertWriteMapper.class),template.getMapper(com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper.class));
        legacyQueue=new LegacyQueueOracle(jdbc,tx,zh,CLOCK);
    }
    @AfterEach void close(){
        IdentityContext.clear();
        if(raw!=null)raw.close();
    }

    @Test void auditStoreReadsMatchJdbcAndKeepZeroRowErrors(){
        String space=space("store"),other=space("other");
        UUID ups=UUID.randomUUID(),parcel=UUID.randomUUID(),ignored=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,created_at,scheduled) values(?,?,?,?,?::jsonb,?,?,now()-interval '3 seconds',false)",
            ups,"ups","UPS","a".repeat(64),"{\"kind\":\"UPS\",\"name\":\"ups\"}","alice",space);
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,created_at,scheduled) values(?,?,?,?,?::jsonb,?,?,now()-interval '2 seconds',true)",
            parcel,"parcel","PARCEL","b".repeat(64),"{\"kind\":\"PARCEL\",\"name\":\"parcel\"}","alice",space);
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,created_at,scheduled) values(?,?,?,?,?::jsonb,?,?,now()-interval '1 seconds',false)",
            ignored,"other","OTHER","c".repeat(64),"{}","alice",space);
        UUID run=UUID.randomUUID(),failed=UUID.randomUUID();
        admin.update("insert into audit_run(id,dataset_id,space,status,completed_count,created_at,error) values(?,?,?,'COMPLETED',2,now()-interval '2 seconds',null)",
            run,ups,space);
        admin.update("insert into audit_run(id,dataset_id,space,status,completed_count,created_at,error) values(?,?,?,'FAILED',0,now()-interval '1 seconds','bad')",
            failed,parcel,space);
        admin.update("insert into audit_run(id,dataset_id,space,status,completed_count) values(?,?,?,'COMPLETED',0)",
            UUID.randomUUID(),ignored,space);
        insertResult(run,space,"1Z-2","USD","CLEAN",new java.math.BigDecimal("0.00"),body("1Z-2","UPS","UPS_EDI","2026-10-15",List.of(),List.of(),Map.of("primaryInvoice","INV-2")));
        insertResult(run,space,"1Z-1","USD","ANOMALY_DETECTED",new java.math.BigDecimal("25.00"),body("1Z-1","UPS","UPS_EDI","2026-10-15",List.of(),List.of("WEIGHT_MISMATCH"),Map.of("primaryInvoice","INV-1")));

        IdentityContext.with(space,"alice","LOGISTICS",()->{
            assertEquals(Json.write(jdbc.queryForList("select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc",space)),
                Json.write(store.datasets()));
            assertEquals(Json.write(jdbc.queryForList("select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.id=r.dataset_id where d.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc",space)),
                Json.write(store.runs()));
            assertEquals(Json.write(jdbc.queryForList("select body::text from shipment_result where run_id=? order by tracking_id",String.class,run).stream().map(Json::parse).toList()),
                Json.write(store.results(run)));
            assertEquals(Json.write(Json.parse(jdbc.queryForObject("select body::text from shipment_result where run_id=? and tracking_id=?",String.class,run,"1Z-1"))),
                Json.write(store.result(run,"1Z-1")));
            assertEquals(Json.write(Json.parse(jdbc.queryForObject("select body::text from dataset where id=? and space=?",String.class,ups,space))),
                Json.write(store.dataset(ups)));
            assertThrows(EmptyResultDataAccessException.class,()->store.dataset(UUID.randomUUID()),"零行单值必须保持 404 语义");
            assertThrows(EmptyResultDataAccessException.class,()->store.result(run,"1Z-9"));
            assertTrue(store.datasets().stream().noneMatch(row->ignored.equals(row.get("id"))));
            return null;
        });
        IdentityContext.with(other,"bob","LOGISTICS",()->{
            assertTrue(store.datasets().isEmpty(),"空列表必须为空而不是 null");
            assertTrue(store.runs().isEmpty());
            assertTrue(store.results(run).isEmpty());
            assertThrows(EmptyResultDataAccessException.class,()->store.dataset(ups),"跨租户读取必须 404");
            return null;
        });
    }

    @Test void queuePageRowsSummaryLegacyMatchJdbcForAllFilters(){
        String space=space("queue");
        UUID dataset=UUID.randomUUID(),run=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"d","UPS","d".repeat(64),"{}","alice",space);
        admin.update("insert into audit_run(id,dataset_id,space,status,completed_count,statistics) values(?,?,?,'COMPLETED',6,?::jsonb)",
            run,dataset,space,"{\"channels\":{\"UPS_EDI:UPS\":{\"count\":6,\"outliers\":1,\"mean\":1.2,\"standardDeviation\":0.3}},\"flagged\":[\"1Z-1\"],\"zScores\":{\"1Z-1\":2.1}}");
        insertResult(run,space,"1Z-0001","USD","ANOMALY_DETECTED",new java.math.BigDecimal("25.00"),
            body("1Z-0001","UPS","UPS_EDI","2026-10-15",List.of(),List.of("WEIGHT_MISMATCH"),Map.of("primaryInvoice","INV-1")));
        insertResult(run,space,"1Z-0002","USD","CLEAN",new java.math.BigDecimal("0.00"),
            body("1Z-0002","UPS","UPS_EDI","2026-09-01",List.of(),List.of(),Map.of("primaryInvoice","INV-2")));
        insertResult(run,space,"1Z-0003","CNY","ANOMALY_DETECTED",new java.math.BigDecimal("20.00"),
            body("1Z-0003","UPS","UPS_EDI","2026-09-25",List.of("WEIGHT_MISMATCH"),List.of("BASE_VARIANCE"),Map.of("primaryInvoice","INV-3")));
        insertResult(run,space,"1Z-0004","USD","UNMATCHED_SHIPMENT",new java.math.BigDecimal("15.00"),
            body("1Z-0004","UPS","CARRIER_STATEMENT","",List.of(),List.of("UNKNOWN_SHIPMENT"),Map.of("billedLines",List.of(Map.of("statementId","ST-9")))));
        insertResult(run,space,"1Z-0005","USD","AWAITING_INVOICE",new java.math.BigDecimal("30.00"),
            body("1Z-0005","UPS","UPS_EDI","2026-10-15",List.of(),List.of("DUPLICATE_CHARGE"),Map.of("primaryInvoice","INV-5")));
        insertResult(run,space,"1Z-0006","USD","CLEAN",new java.math.BigDecimal("10.00"),
            body("1Z-0006","UPS","UPS_EDI","2026-10-15",List.of(),List.of("CUSTOM_CODE"),Map.of("primaryInvoice","INV-6")));

        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        List<Map<String,String>> filters=List.of(
            Map.of(),
            Map.of("q","1z-0001"),
            Map.of("invoice","inv-1"),
            Map.of("from","2026-10-01","to","2026-10-20"),
            Map.of("channel","UPS_EDI"),
            Map.of("urgency","已过期"),
            Map.of("urgency","即将到期"),
            Map.of("urgency","待核实"),
            Map.of("status","ANOMALY_DETECTED"),
            Map.of("state","待复核"),
            Map.of("state","核验正常"),
            Map.of("carrier","UPS"),
            Map.of("reason","计费重量不符"),
            Map.of("scope","pending"),
            Map.of("scope","proof"),
            Map.of("q","1Z","state","待复核","carrier","UPS"),
            Map.of("urgency","有效期内","status","CLEAN"));
        for(var filter:filters){
            assertEquals(Json.write(legacyQueue.rows(tenant,run,filter,null,null)),
                Json.write(queue.rows(tenant,run,filter,null,null)),"rows filters="+filter);
            assertEquals(Json.write(legacyQueue.rows(tenant,run,filter,1,2)),
                Json.write(queue.rows(tenant,run,filter,1,2)),"paged rows filters="+filter);
            var expected=legacyQueue.page(tenant,run,filter,1,2);
            var actual=queue.page(tenant,run,filter,1,2);
            assertEquals(Json.write(expected.get("rows")),Json.write(actual.get("rows")),"page rows filters="+filter);
            assertEquals(expected.get("total"),actual.get("total"),"page total filters="+filter);
            assertEquals(expected.get("offset"),actual.get("offset"));
            assertEquals(expected.get("limit"),actual.get("limit"));
            for(boolean charts:List.of(false,true)){
                assertEquals(Json.write(legacyQueue.summary(tenant,run,filter,charts)),
                    Json.write(queue.summary(tenant,run,filter,charts)),"summary charts="+charts+" filters="+filter);
            }
            assertEquals(Json.write(legacyQueue.legacy(tenant,run,filter)),
                Json.write(queue.legacy(tenant,run,filter)),"legacy filters="+filter);
        }
        // 空结果：不匹配筛选返回空列表与 0 总数
        Map<String,String> none=Map.of("q","NO-SUCH-TRACKING");
        assertTrue(queue.rows(tenant,run,none,null,null).isEmpty());
        assertEquals(0L,queue.page(tenant,run,none,0,50).get("total"));
    }

    @Test void queueKeepsValidationAndStateErrors(){
        String space=space("queue-err"),other=space("queue-other");
        UUID dataset=UUID.randomUUID(),completed=UUID.randomUUID(),running=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"d","UPS","e".repeat(64),"{}","alice",space);
        admin.update("insert into audit_run(id,dataset_id,space,status) values(?,?,?,'COMPLETED')",completed,dataset,space);
        admin.update("insert into audit_run(id,dataset_id,space,status) values(?,?,?,'RUNNING')",running,dataset,space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        assertEquals("任务尚未发布",assertThrows(IllegalStateException.class,
            ()->queue.page(tenant,running,Map.of(),0,10)).getMessage());
        assertThrows(EmptyResultDataAccessException.class,
            ()->queue.page(new TenantContext("bob",other,"LOGISTICS"),completed,Map.of(),0,10),"跨租户 run 必须 404");
        assertEquals("筛选内容不能超过120字符",assertThrows(IllegalArgumentException.class,
            ()->queue.page(tenant,completed,Map.of("q","x".repeat(121)),0,10)).getMessage());
        assertEquals("日期格式无效",assertThrows(IllegalArgumentException.class,
            ()->queue.page(tenant,completed,Map.of("from","2026/10/01"),0,10)).getMessage());
        assertEquals("分页范围无效",assertThrows(IllegalArgumentException.class,
            ()->queue.page(tenant,completed,Map.of(),0,0)).getMessage());
        assertEquals("分页范围无效",assertThrows(IllegalArgumentException.class,
            ()->queue.page(tenant,completed,Map.of(),0,201)).getMessage());
        assertEquals("分页范围无效",assertThrows(IllegalArgumentException.class,
            ()->queue.rows(tenant,completed,Map.of(),-1,10)).getMessage());
    }

    @Test void alertReadsMatchJdbcAndKeepTypes(){
        String space=space("alert"),other=space("alert-other");
        UUID open=UUID.randomUUID(),acked=UUID.randomUUID(),resolved=UUID.randomUUID();
        admin.update("insert into audit_alert(id,space,business_type,business_id,code,severity,message,state,occurrences,detail,first_seen_at,last_seen_at) values(?,?,?,?,?,?,?,'OPEN',2,?::jsonb,now()-interval '30 seconds',now()-interval '5 seconds')",
            open,space,"RUN","BIZ-1","RUN_FAILED","CRITICAL","失败", "{\"reason\":\"boom\",\"n\":1}");
        admin.update("insert into audit_alert(id,space,business_type,business_id,code,severity,message,state,occurrences,detail,first_seen_at,last_seen_at,acknowledged_by,acknowledged_at) values(?,?,?,?,?,?,?,'ACKNOWLEDGED',1,?::jsonb,now()-interval '20 seconds',now()-interval '10 seconds','bob',now()-interval '9 seconds')",
            acked,space,"RUN","BIZ-1","RUN_SLOW","WARNING","慢", "{}");
        admin.update("insert into audit_alert(id,space,business_type,business_id,code,severity,message,state,occurrences,detail,first_seen_at,last_seen_at,resolved_by,resolved_at) values(?,?,?,?,?,?,?,'RESOLVED',1,?::jsonb,now()-interval '40 seconds',now()-interval '30 seconds','system',now()-interval '29 seconds')",
            resolved,space,"RUN","BIZ-2","RUN_DONE","INFO","好", "{}");
        admin.update("insert into audit_event(actor,action,resource_id,detail,space,created_at) values(?,?,?,?::jsonb,?,now()-interval '3 seconds')",
            "alice","RUN_FAILED","BIZ-1","{\"a\":1}",space);
        admin.update("insert into audit_event(actor,action,resource_id,detail,space,created_at) values(?,?,?,?::jsonb,?,now()-interval '2 seconds')",
            "alice","ALERT_RAISED","OTHER","{\"ref\":\"BIZ-1\"}",space);
        admin.update("insert into audit_event(actor,action,resource_id,detail,space,created_at) values(?,?,?,?::jsonb,?,now()-interval '1 seconds')",
            "alice","OTHER","UNRELATED","{}",space);
        TenantContext tenant=new TenantContext("alice",space,"LOGISTICS");
        IdentityContext.with(space,"alice","LOGISTICS",()->{
            for(String state:Arrays.asList(null,"","OPEN","ACKNOWLEDGED","RESOLVED","  ")){
                for(int limit:List.of(0,1,50,500)){
                    String filter=state==null||state.isBlank()?"":" and state=?";
                    var args=new ArrayList<Object>();args.add(space);if(!filter.isEmpty())args.add(state);args.add(Math.min(Math.max(limit,1),200));
                    var expected=jdbc.queryForList("""
                        select id,business_type,business_id,code,severity,message,state,occurrences,detail,
                         first_seen_at,last_seen_at,acknowledged_by,acknowledged_at,resolved_by,resolved_at
                        from audit_alert where space=?"""+filter+"""
                         order by case state when 'OPEN' then 0 when 'ACKNOWLEDGED' then 1 else 2 end,last_seen_at desc limit ?
                        """,args.toArray());
                    var actual=alerts.list(tenant,state,limit);
                    assertEquals(Json.write(expected),Json.write(actual),"list state="+state+" limit="+limit);
                    actual.forEach(row->assertNotNull(row.get("detail"),"jsonb detail 类型与基线一致"));
                    assertTrue(actual.stream().allMatch(row->row.containsKey("acknowledged_by")&&row.containsKey("resolved_at")),
                        "NULL 列键必须保留，不能被 MyBatis 丢弃");
                }
            }
            var expectedSummary=jdbc.queryForMap("""
                select count(*) filter(where state='OPEN') as open,
                 count(*) filter(where state='ACKNOWLEDGED') as acknowledged,
                 count(*) filter(where state='RESOLVED') as resolved
                from audit_alert where space=?
                """,space);
            assertEquals(Json.write(expectedSummary),Json.write(alerts.summary(tenant)));
            var expectedEvents=jdbc.queryForList("""
                select created_at,actor,action,resource_id,detail from audit_event
                where space=? and (resource_id=? or detail::text like ?)
                order by created_at desc limit ?
                """,space,"BIZ-1","%BIZ-1%",50);
            var expectedAlerts=jdbc.queryForList("""
                select id,business_type,business_id,code,severity,message,state,occurrences,last_seen_at
                from audit_alert where space=? and business_id=? order by last_seen_at desc limit ?
                """,space,"BIZ-1",50);
            var actualTrace=alerts.trace(tenant," BIZ-1 ",50);
            assertEquals("BIZ-1",actualTrace.get("business"));
            assertEquals(Json.write(expectedEvents),Json.write(actualTrace.get("events")));
            assertEquals(Json.write(expectedAlerts),Json.write(actualTrace.get("alerts")));
            assertEquals(2,((List<?>)actualTrace.get("events")).size());
            assertThrows(IllegalArgumentException.class,()->alerts.trace(tenant,"",10));
            assertThrows(IllegalArgumentException.class,()->alerts.trace(tenant,"x".repeat(81),10));
            return null;
        });
        IdentityContext.with(other,"bob","LOGISTICS",()->{
            assertTrue(alerts.list(new TenantContext("bob",other,"LOGISTICS"),null,50).isEmpty());
            assertEquals(0L,((Number)alerts.summary(new TenantContext("bob",other,"LOGISTICS")).get("open")).longValue());
            var trace=alerts.trace(new TenantContext("bob",other,"LOGISTICS"),"BIZ-1",50);
            assertTrue(((List<?>)trace.get("events")).isEmpty());
            assertTrue(((List<?>)trace.get("alerts")).isEmpty());
            return null;
        });
    }

    /* ---------- 原 JDBC 读路径 oracle（迁移前逐字保留在测试中） ---------- */

    static final class LegacyQueueOracle {
        private final JdbcTemplate jdbc;
        private final TenantTransactions transactions;
        private final ChineseLabels zh;
        private final Clock clock;
        LegacyQueueOracle(JdbcTemplate jdbc,TenantTransactions transactions,ChineseLabels zh,Clock clock){
            this.jdbc=jdbc;this.transactions=transactions;this.zh=zh;this.clock=clock;
        }
        private record Query(String sql,List<Object> args) {}
        private Query query(TenantContext tenant,UUID run,Map<String,String> filters){
            if(!"COMPLETED".equals(jdbc.queryForObject("select status from audit_run where id=? and space=?",String.class,run,tenant.tenant())))throw new IllegalStateException("任务尚未发布");
            String today=java.time.LocalDate.now(clock).toString();
            List<Object> args=new ArrayList<>(List.of(run,tenant.tenant(),today,today));
            String sql="""
                with source as (
                  select s.*,null::int as version,null::varchar as case_state,false as sent
                  from shipment_result s
                  where s.run_id=? and s.space=?
                ), flags as (
                  select *, (not sent and queue_quality_ok and coalesce(recoverable,0)>0) as eligible,
                    case when sent then '已登记' when queue_date='' then '待核实'
                      when queue_date::date+30 < ?::date then '已过期'
                      when queue_date::date+30 <= ?::date+7 then '即将到期' else '有效期内' end as urgency
                  from source
                ), items as (
                  select *, (eligible and currency='USD' and recoverable>=15) as bulk,
                    case when sent then '已登记提交' when case_state is not null then '复核中'
                      when eligible then '待复核' else status end as review_state
                  from flags
                ) select * from items where true
                """;
            StringBuilder out=new StringBuilder(sql);
            for(String key:List.of("q","invoice","from","to","channel","urgency","status","state","carrier","reason")){
                String value=filters.getOrDefault(key,"");
                if(value.length()>120)throw new IllegalArgumentException("筛选内容不能超过120字符");
                if(value.isBlank())continue;
                switch(key){
                    case "q" -> {out.append(" and position(upper(?) in upper(tracking_id))>0");args.add(value);}
                    case "invoice" -> {out.append(" and position(upper(?) in upper(queue_invoice))>0");args.add(value);}
                    case "from","to" -> {try{java.time.LocalDate.parse(value);}catch(Exception e){throw new IllegalArgumentException("日期格式无效");}out.append(" and queue_date ").append(key.equals("from")?">=":"<=").append(" ?");args.add(value);}
                    case "reason" -> {
                        out.append(" and exists(select 1 from jsonb_array_elements(queue_body->'findings') f where position(? in ");
                        out.append(reasonLabel("f->>'code'")).append(")>0)");args.add(value);
                    }
                    case "state" -> {out.append(" and ").append(reasonLabel("review_state")).append("=?");args.add(value);}
                    default -> {out.append(" and ").append(switch(key){case "carrier"->"queue_carrier";case "channel"->"queue_channel";default->key;}).append("=?");args.add(value);}
                }
            }
            if("pending".equals(filters.get("scope")))out.append(" and eligible");
            if("proof".equals(filters.get("scope")))out.append(" and (not queue_quality_ok or status like 'UNMATCHED%' or status like 'AWAITING%' or status like 'UNRATEABLE%')");
            return new Query(out.toString(),args);
        }
        private String reasonLabel(String expression){
            StringBuilder b=new StringBuilder("case ").append(expression);
            for(var entry:ChineseLabels.LABELS.entrySet())b.append(" when '").append(entry.getKey().replace("'","''")).append("' then '").append(entry.getValue().replace("'","''")).append("'");
            return b.append(" else ").append(expression).append(" end").toString();
        }
        List<JsonNode> rows(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
            return transactions.readSnapshot(tenant,()->rowsInSnapshot(tenant,run,filters,offset,limit));
        }
        private List<JsonNode> rowsInSnapshot(TenantContext tenant,UUID run,Map<String,String> filters,Integer offset,Integer limit){
            Query q=query(tenant,run,filters);
            List<Object> args=new ArrayList<>(q.args());
            String paging="";
            if(limit!=null){if(offset==null||offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");paging=" limit ? offset ?";args.add(limit);args.add(offset);}
            String sql="with picked as materialized (select run_id,tracking_id,queue_invoice,urgency,eligible,sent,bulk,version,review_state from ("+q.sql()+") filtered order by tracking_id"+paging+") select s.queue_body::text as doc,p.* from picked p cross join lateral (select queue_body from shipment_result where run_id=p.run_id and tracking_id=p.tracking_id limit 1) s order by p.tracking_id";
            return jdbc.query(sql,(rs,index)->{
                var r=Json.object(Json.parse(rs.getString("doc")));
                r.put("invoice",rs.getString("queue_invoice")).put("urgency",rs.getString("urgency"));
                for(String flag:List.of("eligible","sent","bulk"))r.put(flag,rs.getBoolean(flag));
                r.put("revision",Objects.toString(rs.getObject("version"),"-1"));
                r.put("state",zh.label(rs.getString("review_state"))).put("channelName",zh.label(Json.s(r,"channel")));
                r.put("reasons",String.join("、",Json.rows(r.path("findings")).stream().map(f->zh.label(Json.s(f,"code"))).toList()));
                return (JsonNode)r;
            },args.toArray());
        }
        Map<String,Object> page(TenantContext tenant,UUID run,Map<String,String> filters,int offset,int limit){
            return transactions.readSnapshot(tenant,()->{
                var list=rowsInSnapshot(tenant,run,filters,offset,limit);
                Query q=query(tenant,run,filters);
                Long total=jdbc.queryForObject("select count(*) from ("+q.sql()+") f",Long.class,q.args().toArray());
                return Map.of("rows",list.stream().map(r->Json.MAPPER.convertValue(r,Map.class)).toList(),"total",total,"offset",offset,"limit",limit);
            });
        }
        Map<String,Object> summary(TenantContext tenant,UUID run,Map<String,String> filters,boolean charts){
            return transactions.readSnapshot(tenant,()->{
                Query q=query(tenant,run,filters);String from=" from ("+q.sql()+") f";
                var total=jdbc.queryForMap("select count(*) as total,count(*) filter(where eligible) as pending,count(*) filter(where bulk) as bulk"+from,q.args().toArray());
                var currencies=jdbc.queryForList("select currency,count(*) as count,coalesce(sum(recoverable) filter(where eligible),0) as pending_amount"+from+" group by currency order by currency",q.args().toArray());
                var states=jdbc.queryForList("select distinct review_state"+from+" order by review_state",String.class,q.args().toArray()).stream().map(zh::label).distinct().toList();
                Map<String,Object> result=new LinkedHashMap<>(total);result.put("currencies",currencies);result.put("states",states);
                if(charts){
                    result.put("carriers",jdbc.queryForList("select queue_carrier as value,count(*) as count"+from+" where queue_carrier<>'' group by queue_carrier order by queue_carrier",q.args().toArray()));
                    result.put("dates",jdbc.queryForList("select queue_date as value,count(*) as count"+from+" where status<>'CLEAN' and queue_date<>'' group by queue_date order by queue_date",q.args().toArray()));
                    var reasons=jdbc.queryForList("select reason,count(*) as count from (select "+reasonLabel("item->>'code'")+" as reason"+from+" cross join lateral jsonb_array_elements(queue_body->'findings') item) counts where reason<>'' group by reason order by reason",q.args().toArray());
                    result.put("reasons",reasons.stream().map(r->Map.of("value",r.get("reason"),"count",r.get("count"))).toList());
                    result.put("statistics",zh.statistics(jdbc.queryForObject("select statistics::text from audit_run where id=? and space=?",String.class,run,tenant.tenant())));
                }
                return result;
            });
        }
        Map<String,Object> legacy(TenantContext tenant,UUID run,Map<String,String> filters){
            return transactions.readSnapshot(tenant,()->{
                var list=rowsInSnapshot(tenant,run,filters,null,null);
                String summary=jdbc.queryForObject("select statistics::text from audit_run where id=? and space=?",String.class,run,tenant.tenant());
                return Map.of("rows",list.stream().map(r->{var item=Json.object(r);item.remove("evidence");return Json.MAPPER.convertValue(item,Map.class);}).toList(),"statistics",zh.statistics(summary));
            });
        }
    }

    private void insertResult(UUID run,String space,String tracking,String currency,String status,
            java.math.BigDecimal recoverable,JsonNode body){
        admin.update("insert into shipment_result(run_id,space,tracking_id,currency,status,recoverable,body) values(?,?,?,?,?,?,?::jsonb)",
            run,space,tracking,currency,status,recoverable,Json.write(body));
    }
    private static JsonNode body(String tracking,String carrier,String channel,String scanDate,
            List<String> qualityIssues,List<String> findingCodes,Map<String,Object> evidence){
        var node=Json.MAPPER.createObjectNode();
        node.put("trackingId",tracking);node.put("carrier",carrier);node.put("channel",channel);node.put("scanDate",scanDate);
        var quality=node.putArray("qualityIssues");qualityIssues.forEach(quality::add);
        var findings=node.putArray("findings");
        findingCodes.forEach(code->findings.addObject().put("code",code));
        node.set("evidence",Json.MAPPER.valueToTree(evidence));
        return node;
    }
    private static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
