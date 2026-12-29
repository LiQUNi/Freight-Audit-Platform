package com.example.freightaudit.dispute;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.dispute.auditremote.AuditAuthorityClient;
import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.CaseRows;
import com.example.freightaudit.dispute.domain.CaseSearchQuery;
import com.example.freightaudit.dispute.domain.mapper.CaseQueryMapper;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantDataSource;
import com.example.freightaudit.dispute.security.TenantTransactions;
import com.example.freightaudit.dispute.security.mapper.TenantContextMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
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
 * P2-A / P2-01：dispute 案件读模型（cases/search/detail/eligible annotate/caseRecord/prior/runCases）
 * 迁 MyBatis 后与原 JDBC 在真实 PG（非 owner 运行账号 + FORCE RLS）逐项等价；
 * 保留空结果、NULL 类型、404、排序与分页 total 语义，且搜索不再逐行查询占用数。
 */
class CaseQueryMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispute_p2a_query");
    static final String RUNTIME_ROLE="dispute_p2a_runtime";
    static final String RUNTIME_PASSWORD="p2a-only";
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
    CaseRepository repository;
    Oracle oracle;
    AuditAuthorityClient auditStub;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        var scoped=new TenantDataSource(raw);
        jdbc=new JdbcTemplate(scoped);
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(scoped));
        tx=new TenantTransactions(new DataSourceTransactionManager(scoped),template.getMapper(TenantContextMapper.class));
        auditStub=new AuditAuthorityClient("","", "dispute-host",1000){
            @Override public JsonNode eligibilityPage(TenantContext tenant,UUID inputRevisionId,int offset,int limit){
                return eligibility;
            }
        };
        repository=new CaseRepository(jdbc,tx,auditStub,null,template.getMapper(CaseQueryMapper.class),
            template.getMapper(com.example.freightaudit.dispute.domain.mapper.CaseWriteMapper.class),
            template.getMapper(com.example.freightaudit.dispute.domain.mapper.EventWriteMapper.class));
        oracle=new Oracle(jdbc,tx);
        eligibility=Json.MAPPER.createObjectNode();
    }
    @AfterEach void close(){if(raw!=null)raw.close();}
    JsonNode eligibility;

    record Seed(String space,UUID run1,UUID run2,UUID c1,UUID c2,UUID c3,UUID l1,UUID l2,UUID l3,UUID l4) {}

    Seed seed(String prefix){
        String space="org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);
        UUID run1=UUID.randomUUID(),run2=UUID.randomUUID(),c1=UUID.randomUUID(),c2=UUID.randomUUID(),c3=UUID.randomUUID();
        UUID l1=UUID.randomUUID(),l2=UUID.randomUUID(),l3=UUID.randomUUID(),l4=UUID.randomUUID();
        admin.update("""
            insert into dispute_case(id,run_id,tracking_id,status,version,draft,space,case_source,currency,claim_amount,title,
             created_by,tracking_snapshot,updated_at,origin)
            values(?,?,?,'PENDING_REVIEW',2,'草稿内容',?,'LEGACY','USD',100.00,'案件一','alice','1Z-A',now()-interval '3 seconds','MIGRATED')
            """,c1,run1,"1Z-A",space);
        admin.update("""
            insert into dispute_case(id,run_id,tracking_id,status,version,space,case_source,currency,claim_amount,title,
             created_by,updated_at,origin)
            values(?,?,?,'DISPUTE_SENT',5,?,'RELATION','CNY',50.00,'Case B','alice',now()-interval '2 seconds','RUNTIME')
            """,c2,run1,"1Z-B",space);
        admin.update("""
            insert into dispute_case(id,run_id,tracking_id,status,version,space,case_source,currency,claim_amount,title,
             created_by,updated_at,origin)
            values(?,?,?,'DRAFT',0,?,'RELATION','USD',25.50,'Case C','bob',now()-interval '1 seconds','RUNTIME')
            """,c3,run2,"1Z-C",space);
        admin.update("insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor) values(?,?,?,?,?,?,?)",
            c2,space,"DEC-1",new BigDecimal("30.00"),new BigDecimal("20.00"),"部分认可","carrier");
        UUID e1=UUID.randomUUID(),e2=UUID.randomUUID();
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,null,?,?)",
            e1,space,c2,"R-1",new BigDecimal("20.00"),"cashier","到账");
        admin.update("insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note) values(?,?,?,?,?,?,?,?)",
            e2,space,c2,"R-2",new BigDecimal("-5.00"),e1,"cashier","冲正");
        admin.update("insert into claim_registration(space,fingerprint,case_id) values(?,?,?)",space,"a".repeat(64),c2);
        UUID d1=UUID.randomUUID(),d2=UUID.randomUUID(),d3=UUID.randomUUID(),d4=UUID.randomUUID();
        admin.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
             charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized)
            values(?,?,?,'DUPLICATE','USD',100.00,'重复收费',1,'BASE',120.00,'ST-1','EL-1','1Z-A')
            """,d1,space,l1);
        admin.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
             charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized)
            values(?,?,?,'WEIGHT_MISMATCH','USD',40.00,'计费重量不符',2,'BASE',50.00,'ST-1','EL-1','1Z-A')
            """,d2,space,l1);
        admin.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
             charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized)
            values(?,?,?,'DUPLICATE','USD',30.00,'重复收费',null,'FUEL',33.00,'ST-2','EL-2','1Z-B')
            """,d3,space,l2);
        admin.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
             charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized)
            values(?,?,?,'DUPLICATE','USD',60.00,'重复收费',3,'BASE',70.00,'ST-3','EL-3','1Z-C')
            """,d4,space,l3);
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RESERVED')",
            UUID.randomUUID(),space,c1,d1,new BigDecimal("40.00"));
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RELEASED')",
            UUID.randomUUID(),space,c1,d2,new BigDecimal("10.00"));
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'REGISTERED')",
            UUID.randomUUID(),space,c2,d3,new BigDecimal("25.50"));
        admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RELEASED')",
            UUID.randomUUID(),space,c3,d4,new BigDecimal("15.00"));
        return new Seed(space,run1,run2,c1,c2,c3,l1,l2,l3,l4);
    }

    @Test void casesAndSearchMatchJdbcAndKeepTotals(){
        Seed s=seed("cases");
        TenantContext tenant=new TenantContext("alice",s.space,"REVIEWER");
        assertEquals(Json.write(oracle.cases(tenant)),Json.write(repository.cases(tenant)),"cases 全量读模型");
        String today=LocalDate.now(ZoneOffset.UTC).toString();
        List<CaseSearchQuery> queries=List.of(
            CaseSearchQuery.parse(null,null,null,null,null,null,"0","25"),
            CaseSearchQuery.parse("DRAFT",null,null,null,null,null,"0","25"),
            CaseSearchQuery.parse("PENDING_REVIEW",null,null,null,null,null,"0","25"),
            CaseSearchQuery.parse(null,"RELATION",null,null,null,null,"0","25"),
            CaseSearchQuery.parse(null,"LEGACY",null,null,null,null,"0","25"),
            CaseSearchQuery.parse(null,null,"1Z",null,null,null,"0","25"),
            CaseSearchQuery.parse(null,null,"1z-",null,null,null,"0","25"),
            CaseSearchQuery.parse(null,null,null,"案件",null,null,"0","25"),
            CaseSearchQuery.parse(null,null,null,"case",null,null,"0","25"),
            CaseSearchQuery.parse(null,null,null,null,today,today,"0","25"),
            CaseSearchQuery.parse(null,null,null,null,"2999-01-01",null,"0","25"),
            CaseSearchQuery.parse(null,null,null,null,null,null,"1","1"),
            CaseSearchQuery.parse(null,"RELATION","1Z",null,null,null,"0","200"),
            CaseSearchQuery.parse(null,null,"NO-SUCH",null,null,null,"0","25"));
        for(var query:queries){
            var expected=oracle.search(tenant,query);
            var actual=repository.search(tenant,query);
            assertEquals(Json.write(expected.get("items")),Json.write(actual.get("items")),"items "+query);
            assertEquals(expected.get("total"),actual.get("total"),"total "+query);
            assertEquals(expected.get("offset"),actual.get("offset"));
            assertEquals(expected.get("limit"),actual.get("limit"));
        }
        var empty=repository.search(tenant,CaseSearchQuery.parse(null,null,"NO-SUCH",null,null,null,"0","25"));
        assertTrue(((List<?>)empty.get("items")).isEmpty());
        assertEquals(0L,empty.get("total"));
        // 通配符转义：字面量 % 不应匹配全部
        assertEquals(0L,repository.search(tenant,CaseSearchQuery.parse(null,null,"%",null,null,null,"0","25")).get("total"));
        // 跨租户：空列表与 0 总数，不抛错
        TenantContext other=new TenantContext("bob","org:other-"+UUID.randomUUID().toString().substring(0,8),"REVIEWER");
        assertTrue(repository.cases(other).isEmpty());
        var otherPage=repository.search(other,CaseSearchQuery.parse(null,null,null,null,null,null,"0","25"));
        assertTrue(((List<?>)otherPage.get("items")).isEmpty());
        assertEquals(0L,otherPage.get("total"));
    }

    @Test void detailMatchesJdbcAndKeepsNullAndNotFound(){
        Seed s=seed("detail");
        TenantContext tenant=new TenantContext("alice",s.space,"REVIEWER");
        for(UUID id:List.of(s.c1,s.c2,s.c3)){
            var expected=oracle.detail(tenant,id);
            var actual=repository.detail(tenant,id);
            expected.remove("actions");actual.remove("actions");
            assertEquals(Json.write(expected),Json.write(actual),"detail "+id);
        }
        var c2=repository.detail(tenant,s.c2);
        assertEquals(Map.ofEntries(Map.entry("edit",false),Map.entry("submit",false),Map.entry("return",false),
            Map.entry("approve",false),Map.entry("reopenApproval",false),Map.entry("register",false),
            Map.entry("cancel",false),Map.entry("decision",true),Map.entry("payment",false),
            Map.entry("reverse",false),Map.entry("close",false)),c2.get("actions"));
        var c3=repository.detail(tenant,s.c3);
        assertTrue(((List<?>)c3.get("entries")).isEmpty());
        @SuppressWarnings("unchecked") var c2Allocations=(List<Map<String,Object>>)c2.get("allocations");
        assertEquals(1,c2Allocations.size());
        assertNull(c2Allocations.getFirst().get("revision"),"charge_revision_no 为 NULL 时不得变成 0");
        @SuppressWarnings("unchecked") var c2Entries=(List<Map<String,Object>>)c2.get("entries");
        assertEquals(2,c2Entries.size());
        assertTrue((Boolean)c2Entries.get(0).get("reversed"),"被冲正的流水 reversed=true");
        assertFalse((Boolean)c2Entries.get(1).get("reversed"));
        var missing=assertThrows(DisputeApiException.class,()->repository.detail(tenant,UUID.randomUUID()));
        assertEquals(404,missing.status());assertEquals("记录不存在",missing.getMessage());
        TenantContext other=new TenantContext("bob","org:other-"+UUID.randomUUID().toString().substring(0,8),"REVIEWER");
        var cross=assertThrows(DisputeApiException.class,()->repository.detail(other,s.c1));
        assertEquals(404,cross.status());
    }

    @Test void eligibleAnnotateMatchesJdbc(){
        Seed s=seed("eligible");
        TenantContext tenant=new TenantContext("alice",s.space,"REVIEWER");
        var rows=Json.MAPPER.createArrayNode();
        rows.addObject().put("assessmentId",UUID.randomUUID().toString()).put("difference","100.00").put("currency","USD")
            .put("chargeLineId",s.l1.toString()).put("chargeRevisionId",UUID.randomUUID().toString())
            .put("expectedChargeId",UUID.randomUUID().toString()).put("feeCode","BASE").put("originalAmount","120.00")
            .put("originalTracking","1Z-A").put("shipmentId",UUID.randomUUID().toString()).put("trackingNormalized","1Z-A")
            .put("obligationKey","DUPLICATE").put("externalLineId","EL-1").put("statementNumber","ST-1");
        rows.addObject().put("assessmentId",UUID.randomUUID().toString()).put("difference","40.00").put("currency","USD")
            .put("chargeLineId",s.l1.toString()).put("chargeRevisionId",UUID.randomUUID().toString())
            .put("feeCode","BASE").put("originalTracking","1Z-A").put("trackingNormalized","1Z-A")
            .put("obligationKey","WEIGHT_MISMATCH").put("externalLineId","EL-1").put("statementNumber","ST-1");
        rows.addObject().put("assessmentId",UUID.randomUUID().toString()).put("difference","30.00").put("currency","USD")
            .put("chargeLineId",s.l2.toString()).put("chargeRevisionId",UUID.randomUUID().toString())
            .put("feeCode","FUEL").put("originalTracking","1Z-B").put("trackingNormalized","1Z-B")
            .put("obligationKey","DUPLICATE").put("externalLineId","EL-2").put("statementNumber","ST-2");
        rows.addObject().put("assessmentId",UUID.randomUUID().toString()).put("difference","12.00").put("currency","USD")
            .put("chargeLineId",s.l4.toString()).put("chargeRevisionId",UUID.randomUUID().toString())
            .put("feeCode","BASE").put("originalTracking","1Z-D").put("trackingNormalized","1Z-D")
            .put("obligationKey","DUPLICATE");
        var page=Json.MAPPER.createObjectNode();page.set("rows",rows);
        eligibility=page;
        var expected=oracle.annotate(tenant,rows);
        var actual=repository.eligible(tenant,UUID.randomUUID(),0,50);
        assertEquals(Json.write(expected),Json.write(actual),"eligible 注释与额度双口径");
        var empty=Json.MAPPER.createObjectNode();empty.set("rows",Json.MAPPER.createArrayNode());eligibility=empty;
        assertTrue(repository.eligible(tenant,UUID.randomUUID(),0,50).isEmpty());
    }

    @Test void caseRecordPriorRunCasesMatchJdbc(){
        Seed s=seed("record");
        TenantContext tenant=new TenantContext("alice",s.space,"REVIEWER");
        for(String tracking:List.of("1Z-A","1Z-B","1Z-C","NO-SUCH")){
            assertEquals(Json.write(oracle.caseRecord(tenant,s.run1,tracking)),
                Json.write(repository.caseRecord(tenant,s.run1,tracking)),"caseRecord "+tracking);
        }
        assertNull(repository.caseRecord(tenant,s.run1,"NO-SUCH"));
        assertFalse(repository.prior(tenant,s.run1,"1Z-A"));
        assertTrue(repository.prior(tenant,s.run1,"1Z-B"));
        assertFalse(repository.prior(tenant,s.run2,"1Z-C"));
        assertEquals(Json.write(sorted(oracle.runCases(tenant,s.run1))),
            Json.write(sorted(repository.runCases(tenant,s.run1))));
        assertEquals(Json.write(sorted(oracle.runCases(tenant,s.run2))),
            Json.write(sorted(repository.runCases(tenant,s.run2))));
        TenantContext other=new TenantContext("bob","org:other-"+UUID.randomUUID().toString().substring(0,8),"REVIEWER");
        assertNull(repository.caseRecord(other,s.run1,"1Z-A"));
        assertFalse(repository.prior(other,s.run1,"1Z-B"));
        assertTrue(repository.runCases(other,s.run1).isEmpty());
    }

    private static List<Map<String,Object>> sorted(List<Map<String,Object>> rows){
        return rows.stream().sorted(Comparator.comparing(row->String.valueOf(row.get("tracking_id")))).toList();
    }

    /* ---------- 迁移前原 JDBC 读路径 oracle（逐字保留在测试中） ---------- */

    static final class Oracle {
        private final JdbcTemplate db;
        private final TenantTransactions transactions;
        Oracle(JdbcTemplate db,TenantTransactions transactions){this.db=db;this.transactions=transactions;}
        private static final String CASE_SQL="""
            select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
             c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
             c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
             c.origin,c.space,c.draft is not null as drafted,
             coalesce(c.claim_amount,c.requested_amount,0) as claim,
             coalesce(c.currency,c.requested_currency) as currency,
             d.accepted,d.rejected,d.reference as decision_reference,
             coalesce(p.paid,0) as paid
            from dispute_case c
            left join carrier_decision d on d.space=c.space and d.case_id=c.id
            left join lateral (select sum(e.amount) as paid from refund_entry e
               where e.space=c.space and e.case_id=c.id) p on true
            """;
        private Map<String,Object> listItem(Map<String,Object> row){
            var item=CaseRows.listItem(row);
            item.put("allocations",db.queryForObject("""
                select count(*) from case_allocation a where a.space=? and a.case_id=? and a.state!='RELEASED'
                """,Long.class,row.get("space"),row.get("id")));
            return item;
        }
        List<Map<String,Object>> cases(TenantContext tenant){
            return transactions.read(tenant,()->db.queryForList(CASE_SQL+" where c.space=? order by c.updated_at desc",
                tenant.tenant()).stream().map(this::listItem).toList());
        }
        Map<String,Object> search(TenantContext tenant,CaseSearchQuery filter){
            return transactions.readSnapshot(tenant,()->{
                var args=new ArrayList<Object>();args.add(tenant.tenant());
                String where=filterSql(filter,args);
                Long total=db.queryForObject("select count(*) from dispute_case c where c.space=?"+where,Long.class,args.toArray());
                var pageArgs=new ArrayList<>(args);pageArgs.add(filter.limit());pageArgs.add(filter.offset());
                var items=db.queryForList(CASE_SQL+" where c.space=?"+where+" order by c.updated_at desc,c.id desc limit ? offset ?",
                    pageArgs.toArray()).stream().map(this::listItem).toList();
                var out=new LinkedHashMap<String,Object>();
                out.put("items",items);out.put("total",total==null?0L:total);
                out.put("offset",filter.offset());out.put("limit",filter.limit());
                return out;
            });
        }
        private static String filterSql(CaseSearchQuery filter,List<Object> args){
            var sql=new StringBuilder();
            if(filter.status()!=null){sql.append(" and c.status=?");args.add(filter.status());}
            if(filter.source()!=null){sql.append(" and c.case_source=?");args.add(filter.source());}
            if(filter.tracking()!=null){
                sql.append(" and coalesce(c.tracking_snapshot,c.tracking_id) ilike ('%'||?||'%') escape '\\'");
                args.add(filter.tracking());
            }
            if(filter.title()!=null){sql.append(" and c.title ilike ('%'||?||'%') escape '\\'");args.add(filter.title());}
            if(filter.updatedFrom()!=null){
                sql.append(" and c.updated_at >= (?::date::timestamp at time zone 'UTC')");
                args.add(filter.updatedFrom());
            }
            if(filter.updatedTo()!=null){
                sql.append(" and c.updated_at < ((?::date + 1)::timestamp at time zone 'UTC')");
                args.add(filter.updatedTo());
            }
            return sql.toString();
        }
        Map<String,Object> detail(TenantContext tenant,UUID id){
            return transactions.read(tenant,()->{
                var rows=db.queryForList(CASE_SQL+" where c.space=? and c.id=?",tenant.tenant(),id);
                if(rows.isEmpty())return null;
                var allocations=db.queryForList("""
                    select a.id,a.amount,a.state,d.id as difference_id,d.obligation_key,d.confirmed_amount,d.reason,
                     d.charge_line_id,d.external_line_id,d.statement_number,d.fee_code,d.original_amount,
                     d.charge_revision_no as revision,d.tracking_normalized
                    from case_allocation a
                    join confirmed_difference d on d.space=a.space and d.id=a.difference_id
                    where a.space=? and a.case_id=? order by a.created_at
                    """,tenant.tenant(),id);
                var entries=db.queryForList("""
                    select e.id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at,
                     exists(select 1 from refund_entry b where b.space=e.space and b.reversal_of=e.id) as reversed
                    from refund_entry e where e.space=? and e.case_id=? order by e.created_at,e.id
                    """,tenant.tenant(),id);
                return CaseRows.detail(rows.getFirst(),allocations,entries);
            });
        }
        List<Map<String,Object>> annotate(TenantContext tenant,JsonNode rows){
            return transactions.read(tenant,()->{
                var lineIds=new ArrayList<UUID>();
                for(var row:rows)lineIds.add(UUID.fromString(row.path("chargeLineId").asText()));
                String marks=String.join(",",Collections.nCopies(lineIds.size(),"?"));
                var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(lineIds);
                var differences=db.queryForList("""
                    select id,charge_line_id,obligation_key,confirmed_amount from confirmed_difference
                    where space=? and charge_line_id in ("""+marks+")",args.toArray());
                var differenceByKey=new HashMap<String,Map<String,Object>>();
                var differenceIds=new ArrayList<UUID>();
                for(var row:differences){
                    differenceByKey.put(row.get("charge_line_id")+"|"+row.get("obligation_key"),row);
                    differenceIds.add((UUID)row.get("id"));
                }
                var usedByDifference=new HashMap<UUID,BigDecimal>();
                if(!differenceIds.isEmpty()){
                    var usedArgs=new ArrayList<Object>();usedArgs.add(tenant.tenant());usedArgs.addAll(differenceIds);
                    db.queryForList("""
                        select difference_id,sum(amount) as used from case_allocation
                        where space=? and state in ('RESERVED','REGISTERED') and difference_id in ("""
                        +String.join(",",Collections.nCopies(differenceIds.size(),"?"))+") group by difference_id",
                        usedArgs.toArray()).forEach(row->usedByDifference.put((UUID)row.get("difference_id"),
                            CaseRows.bd(row.get("used"))));
                }
                var lineConfirmed=new HashMap<UUID,BigDecimal>();
                db.queryForList("""
                    select charge_line_id,sum(confirmed_amount) as confirmed from confirmed_difference
                    where space=? and charge_line_id in ("""+marks+") group by charge_line_id",args.toArray())
                    .forEach(row->lineConfirmed.put((UUID)row.get("charge_line_id"),CaseRows.bd(row.get("confirmed"))));
                var lineUsed=new HashMap<UUID,BigDecimal>();
                db.queryForList("""
                    select d.charge_line_id,sum(a.amount) as used from case_allocation a
                    join confirmed_difference d on d.space=a.space and d.id=a.difference_id
                    where a.space=? and a.state in ('RESERVED','REGISTERED')
                     and d.charge_line_id in ("""+marks+") group by d.charge_line_id",args.toArray())
                    .forEach(row->lineUsed.put((UUID)row.get("charge_line_id"),CaseRows.bd(row.get("used"))));
                var out=new ArrayList<Map<String,Object>>();
                for(var row:rows){
                    UUID line=UUID.fromString(row.path("chargeLineId").asText());
                    String obligation=row.path("obligationKey").asText("DUPLICATE");
                    var difference=differenceByKey.get(line+"|"+obligation);
                    UUID differenceId=difference==null?null:(UUID)difference.get("id");
                    BigDecimal differenceAmount=row.hasNonNull("difference")?new BigDecimal(row.path("difference").asText()):BigDecimal.ZERO;
                    BigDecimal confirmed=difference==null?differenceAmount:CaseRows.bd(difference.get("confirmed_amount"));
                    BigDecimal used=differenceId==null?BigDecimal.ZERO:usedByDifference.getOrDefault(differenceId,BigDecimal.ZERO);
                    BigDecimal available=confirmed.subtract(used);
                    BigDecimal lineConfirmedTotal=lineConfirmed.getOrDefault(line,BigDecimal.ZERO);
                    BigDecimal lineAvailable=lineConfirmedTotal.subtract(lineUsed.getOrDefault(line,BigDecimal.ZERO));
                    if(differenceId==null){
                        available=lineConfirmedTotal.signum()>0?BigDecimal.ZERO:available;
                    }else if(lineAvailable.compareTo(available)<0)available=lineAvailable;
                    var item=new LinkedHashMap<String,Object>();
                    item.put("id",UUID.fromString(row.path("assessmentId").asText()));
                    item.put("difference",differenceAmount);
                    item.put("currency",row.path("currency").asText(""));
                    item.put("charge_revision_id",UUID.fromString(row.path("chargeRevisionId").asText()));
                    item.put("expected_charge_id","DUPLICATE".equals(obligation)?null:uuidOrNull(row,"expectedChargeId"));
                    item.put("fee_code",row.path("feeCode").asText(""));
                    item.put("original_amount",row.hasNonNull("originalAmount")?new BigDecimal(row.path("originalAmount").asText()):null);
                    item.put("original_tracking",row.path("originalTracking").asText(""));
                    item.put("shipment_id",uuidOrNull(row,"shipmentId"));
                    item.put("tracking_normalized",row.path("trackingNormalized").asText(""));
                    item.put("difference_id",differenceId);
                    item.put("charge_line_id",line);
                    item.put("external_line_id",row.path("externalLineId").asText(""));
                    item.put("statement_number",row.path("statementNumber").asText(""));
                    item.put("confirmed_amount",confirmed);
                    item.put("used",used);
                    item.put("line_confirmed",lineConfirmedTotal);
                    item.put("line_used",lineUsed.getOrDefault(line,BigDecimal.ZERO));
                    item.put("available",available.max(BigDecimal.ZERO));
                    out.add(item);
                }
                return out;
            });
        }
        private static UUID uuidOrNull(JsonNode row,String field){
            return row.hasNonNull(field)?UUID.fromString(row.path(field).asText()):null;
        }
        Map<String,Object> caseRecord(TenantContext tenant,UUID run,String tracking){
            return transactions.read(tenant,()->{
                var rows=db.queryForList("select * from dispute_case where space=? and run_id=? and tracking_id=?",
                    tenant.tenant(),run,tracking);
                return rows.isEmpty()?null:rows.getFirst();
            });
        }
        boolean prior(TenantContext tenant,UUID run,String tracking){
            return Boolean.TRUE.equals(transactions.read(tenant,()->db.queryForObject("""
                select exists(select 1 from claim_registration k
                  join dispute_case c on c.space=k.space and c.id=k.case_id
                  where k.space=? and c.run_id=? and c.tracking_id=?)
                """,Boolean.class,tenant.tenant(),run,tracking)));
        }
        List<Map<String,Object>> runCases(TenantContext tenant,UUID run){
            return transactions.read(tenant,()->db.queryForList("""
                select c.tracking_id,c.version,c.status,
                  (exists(select 1 from claim_registration k where k.space=c.space and k.case_id=c.id)
                    or c.status='DISPUTE_SENT') as sent
                from dispute_case c where c.space=? and c.run_id=?
                """,tenant.tenant(),run));
        }
    }
}
