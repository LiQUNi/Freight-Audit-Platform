package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.dispute.*;
import com.example.freightaudit.security.*;
import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class CaseWorkflowTest {
    @Test void alertsResolveAllowsOrganizationManagerRole(){
        var resolve=Arrays.stream(com.example.freightaudit.web.Alerts.class.getDeclaredMethods())
            .filter(m->m.getName().equals("resolve")).findFirst().orElseThrow();
        var pre=resolve.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class);
        assertNotNull(pre);
        assertTrue(pre.value().contains("'MANAGER'"),"organization creator role MANAGER must be able to resolve alerts: "+pre.value());
    }
    @Test void casesAllocateOnceApproveSeparatelyAndReopenOnReversal() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_case_workflow")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);
                String password=UUID.randomUUID().toString();
                admin.execute("create role case_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to case_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to case_runtime");
                admin.execute("grant usage,select on all sequences in schema public to case_runtime");
                admin.execute("grant execute on all functions in schema public to case_runtime");
                accounts(admin);
                var fixture=fixture(admin,"user:alice");
                admin.update("insert into organization(space,name,created_by) values('org:acme','Acme','logistics1')");
                admin.update("insert into membership values('org:acme','logistics1','LOGISTICS'),('org:acme','reviewer1','REVIEWER'),"
                    +"('org:acme','cashier1','CASHIER'),('org:acme','viewer1','VIEWER')");
                var team=fixture(admin,"org:acme");
                try(var runtime=pool(pg,"case_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var alerts=new com.example.freightaudit.security.AlertRepository(TestMappers.p6b(scoped).alerts(),
                        new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
                    var cases=new CaseApplicationService(new CaseRepository(jdbc,
                        new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access),
                        new org.mybatis.spring.SqlSessionTemplate(
                            com.example.freightaudit.security.MyBatisPersistenceConfiguration.sessionFactory(scoped))
                            .getMapper(com.example.freightaudit.dispute.mapper.CaseQueryMapper.class)),access,alerts);
                    assertEquals(0,jdbc.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)",Integer.class));

                    /* Personal owner: one allocation, full settlement, reversal reopens. */
                    login("alice",null,null);
                    var open=cases.eligible((UUID)fixture.get("input"));
                    assertEquals(0,new BigDecimal("9.12").compareTo((BigDecimal)open.getFirst().get("available")));
                    var created=cases.create((UUID)fixture.get("assessment"),null,"CN001 BASE 差额","人工确认差额");
                    UUID caseId=(UUID)created.get("id");
                    assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)cases.eligible((UUID)fixture.get("input")).getFirst().get("available")));
                    var detail=cases.detail(caseId);
                    assertEquals("DRAFT",detail.get("status"));
                    assertEquals(0,new BigDecimal("9.12").compareTo((BigDecimal)detail.get("claim")));
                    assertEquals(1,((List<?>)detail.get("allocations")).size());
                    cases.submit(caseId,0);
                    assertThrows(ConcurrentModificationException.class,()->cases.approve(caseId,0));
                    cases.approve(caseId,1);
                    cases.register(caseId,2,"REG-001");
                    cases.decision(caseId,"ACK-001",money("8.00"),"承运商认可 8 元");
                    assertEquals(Map.of("duplicate",true),cases.decision(caseId,"ACK-001",money("8.00"),"承运商认可 8 元"));
                    cases.payment(caseId,"PAY-5",money("5.00"),"首笔到账");
                    assertEquals(Map.of("duplicate",true),cases.payment(caseId,"PAY-5",money("5.00"),"首笔到账"));
                    assertThrows(IllegalArgumentException.class,()->cases.close(caseId,4,""));
                    cases.payment(caseId,"PAY-3",money("3.00"),"第二笔到账");
                    assertThrows(IllegalArgumentException.class,()->cases.payment(caseId,"PAY-4",money("0.01"),"超额"));
                    // D10: the refused write-off is durable and traceable by its case id.
                    assertEquals(1,jdbc.queryForObject("""
                        select count(*) from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,Integer.class,caseId.toString()));
                    assertTrue(jdbc.queryForObject("""
                        select occurrences from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,Integer.class,caseId.toString())>=2,"close and over-limit rejections accumulate on one alert");
                    assertEquals("payment",jdbc.queryForObject("""
                        select detail->>'operation' from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,String.class,caseId.toString()));
                    cases.close(caseId,4,"全部收齐");
                    assertEquals("CLOSED",cases.detail(caseId).get("status"));
                    assertEquals("REGISTERED",admin.queryForObject("select state from case_allocation where case_id=?",String.class,caseId));
                    assertThrows(IllegalArgumentException.class,()->cases.create((UUID)fixture.get("assessment"),null,"重复建案","重复"));
                    UUID entry=admin.queryForObject("select id from refund_entry where reference='PAY-3'",UUID.class);
                    cases.reverse(caseId,entry,"REV-3",money("3.00"),"承运商退回 3 元");
                    var reopened=cases.detail(caseId);
                    assertEquals("IN_PROGRESS",reopened.get("status"));
                    assertEquals(0,new BigDecimal("5.00").compareTo((BigDecimal)reopened.get("paid")));
                    assertEquals(0,new BigDecimal("3.00").compareTo((BigDecimal)reopened.get("remaining")));
                    cases.payment(caseId,"PAY-6",money("3.00"),"重新到账");
                    long reopenedVersion=((Number)cases.detail(caseId).get("version")).longValue();
                    cases.close(caseId,reopenedVersion,"再次收齐");
                    assertEquals("CLOSED",cases.detail(caseId).get("status"));
                    assertTrue(admin.queryForObject("select count(*) from audit_event where resource_id=? and action like 'CASE_%'",Integer.class,caseId.toString())>=6);
                    assertEquals("MANUAL",admin.queryForObject("select detail->>'externalDelivery' from audit_event "
                        +"where resource_id=? and action='CASE_REGISTERED'",String.class,caseId.toString()));

                    /* Two cases cannot take the same confirmed difference concurrently. */
                    try(var threads=Executors.newFixedThreadPool(2)){
                        var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
                        var tasks=new ArrayList<Future<Boolean>>();
                        for(int i=0;i<2;i++){
                            tasks.add(threads.submit(()->{
                                login("alice",null,null);ready.countDown();go.await();
                                try{cases.create((UUID)fixture.get("assessment"),money("9.12"),"并发建案","并发");
                                    return true;}catch(IllegalArgumentException expected){return false;}
                                finally{SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}
                            }));
                        }
                        assertTrue(ready.await(10,TimeUnit.SECONDS));go.countDown();
                        int successes=0;for(var task:tasks)if(task.get(20,TimeUnit.SECONDS))successes++;
                        assertEquals(0,successes);
                    }

                    /* A revised charge keeps the same case allocation and cannot be claimed again. */
                    UUID revised=revisedAssessment(admin,"user:alice",fixture);
                    login("alice",null,null);
                    var kept=assertThrows(IllegalArgumentException.class,
                        ()->cases.create(revised,null,"修订重复","修订"));
                    assertTrue(kept.getMessage().contains("不能重复建案"));
                    var closedAllocations=(List<?>)cases.detail(caseId).get("allocations");
                    assertEquals("REGISTERED",((Map<?,?>)closedAllocations.getFirst()).get("state"));
                    assertEquals(0,new BigDecimal("19.12").compareTo(
                        (BigDecimal)((Map<?,?>)closedAllocations.getFirst()).get("original_amount")));

                    /* A new batch for the same obligation cannot allocate the confirmed amount again. */
                    UUID again=sameObligationAssessment(admin,"user:alice",fixture);
                    login("alice",null,null);
                    var reused=assertThrows(IllegalArgumentException.class,
                        ()->cases.create(again,null,"跨批次重复","跨批次"));
                    assertTrue(reused.getMessage().contains("占用"));

                    /* Full rejection closes with zero payment, but only with a reason;
                       an approved case cannot silently change its amount. */
                    UUID rejectedCase=(UUID)cases.create(thirdAssessment(admin,"user:alice",fixture),null,"全驳回案件","承运商否认").get("id");
                    var tooMuch=assertThrows(IllegalArgumentException.class,
                        ()->cases.update(rejectedCase,0,money("3.00"),"全驳回案件","超额"));
                    assertTrue(tooMuch.getMessage().contains("剩余可分配差额"));
                    cases.submit(rejectedCase,0);
                    cases.approve(rejectedCase,1);
                    var approved=assertThrows(IllegalArgumentException.class,
                        ()->cases.update(rejectedCase,2,money("2.00"),"全驳回案件","批准后改金额"));
                    assertTrue(approved.getMessage().contains("草稿"));
                    cases.register(rejectedCase,2,"ZERO-REG");
                    cases.decision(rejectedCase,"ZERO-ACK",money("0.00"),"承运商全部驳回");
                    assertThrows(IllegalArgumentException.class,()->cases.close(rejectedCase,4,""));
                    cases.close(rejectedCase,4,"全部驳回，零到账结案");
                    assertEquals("CLOSED",cases.detail(rejectedCase).get("status"));
                    assertEquals("REGISTERED",admin.queryForObject("select state from case_allocation where case_id=?",String.class,rejectedCase));

                    /* A second anomaly category cannot reuse the same charge amount. */
                    UUID peak=secondAssessment(admin,"user:alice",fixture);
                    login("alice",null,null);
                    var cross=assertThrows(IllegalArgumentException.class,
                        ()->cases.create(peak,money("2.00"),"跨类别","跨类别"));
                    assertTrue(cross.getMessage().contains("其他异常类别"));

                    /* Unconfirmed charge identity cannot become a case. */
                    UUID unknown=unconfirmedAssessment(admin,"user:alice",fixture);
                    login("alice",null,null);
                    var identity=assertThrows(IllegalArgumentException.class,
                        ()->cases.create(unknown,money("1.00"),"缺身份","身份未确认"));
                    assertTrue(identity.getMessage().contains("身份未确认"));

                    /* Enterprise: logistics drafts and submits, reviewer approves, cashier settles. */
                    login("logistics1","org:acme","LOGISTICS");
                    UUID teamCase=(UUID)cases.create((UUID)team.get("assessment"),null,"团队案件","经办建案").get("id");
                    cases.submit(teamCase,0);
                    login("logistics1","org:acme","LOGISTICS");
                    assertThrows(AccessDeniedException.class,()->cases.approve(teamCase,1));
                    login("cashier1","org:acme","CASHIER");
                    assertThrows(AccessDeniedException.class,()->cases.decision(teamCase,"A",money("8.00"),"x"));
                    login("reviewer1","org:acme","REVIEWER");
                    cases.approve(teamCase,1);
                    cases.register(teamCase,2,"TEAM-REG");
                    cases.decision(teamCase,"TEAM-ACK",money("8.00"),"认可 8 元");
                    assertThrows(AccessDeniedException.class,()->cases.payment(teamCase,"T-PAY",money("8.00"),"x"));
                    login("cashier1","org:acme","CASHIER");
                    try(var threads=Executors.newFixedThreadPool(2)){
                        var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
                        var tasks=new ArrayList<Future<String>>();
                        for(int i=0;i<2;i++)tasks.add(threads.submit(()->{
                            login("cashier1","org:acme","CASHIER");ready.countDown();go.await();
                            try{return cases.payment(teamCase,"T-PAY",money("8.00"),"到账").containsKey("duplicate")?"duplicate":"ok";}
                            catch(ConcurrentModificationException expected){return "rejected";}
                        }));
                        assertTrue(ready.await(10,TimeUnit.SECONDS));go.countDown();
                        var outcomes=new ArrayList<String>();
                        for(var task:tasks)outcomes.add(task.get(20,TimeUnit.SECONDS));
                        assertTrue(outcomes.contains("ok"));
                        assertEquals(1,admin.queryForObject("select count(*) from refund_entry where case_id=? and reversal_of is null",
                            Integer.class,teamCase));
                        assertEquals(0,new BigDecimal("8.00").compareTo(admin.queryForObject(
                            "select sum(amount) from refund_entry where case_id=?",BigDecimal.class,teamCase)));
                    }
                    login("reviewer1","org:acme","REVIEWER");
                    cases.close(teamCase,4,"收齐");
                    login("viewer1","org:acme","VIEWER");
                    var viewer=cases.detail(teamCase);
                    assertEquals(Boolean.FALSE,((Map<?,?>)viewer.get("actions")).get("edit"));
                    assertThrows(AccessDeniedException.class,
                        ()->cases.create((UUID)team.get("assessment"),null,"只读建案","x"));
                    login("bob",null,null);
                    assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,()->cases.detail(teamCase));

                    /* A read-only account in a personal space cannot create or act. */
                    UUID plain=(UUID)fixture(admin,"user:carol").get("assessment");
                    login("carol",null,null);
                    assertThrows(AccessDeniedException.class,
                        ()->cases.create(plain,null,"只读建案","x"));

                    /* Legacy registered cases continue through the new settlement service. */
                    UUID legacy=legacyCase(admin,"user:bob");
                    login("bob",null,null);
                    var old=cases.detail(legacy);
                    assertEquals("LEGACY",old.get("case_source"));
                    assertEquals(Boolean.FALSE,((Map<?,?>)old.get("actions")).get("edit"));
                    assertEquals(Boolean.TRUE,((Map<?,?>)old.get("actions")).get("decision"));
                    cases.decision(legacy,"OLD-ACK",money("10.00"),"旧案认可");
                    cases.payment(legacy,"OLD-PAY",money("10.00"),"旧案到账");
                    long oldVersion=((Number)cases.detail(legacy).get("version")).longValue();
                    cases.close(legacy,oldVersion,"旧案结清");
                    assertEquals("CLOSED",cases.detail(legacy).get("status"));
                    SecurityContextHolder.clearContext();
                }finally{SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}
            }
        }
    }

    @Test void remoteSettlementRejectionRaisesDurableAlert() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_remote_alert")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())){
                var admin=new JdbcTemplate(owner);
                String password=UUID.randomUUID().toString();
                admin.execute("create role remote_alert_runtime login password '"+password+"' nosuperuser nobypassrls");
                admin.execute("grant usage on schema public to remote_alert_runtime");
                admin.execute("grant select,insert,update,delete on all tables in schema public to remote_alert_runtime");
                admin.execute("grant usage,select on all sequences in schema public to remote_alert_runtime");
                admin.execute("grant execute on all functions in schema public to remote_alert_runtime");
                accounts(admin);
                var fixture=fixture(admin,"user:alice");
                try(var runtime=pool(pg,"remote_alert_runtime",password);var scoped=new TenantDataSource(runtime)){
                    var jdbc=new JdbcTemplate(scoped);
                    var access=new TenantAccess(com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    var alerts=new AlertRepository(TestMappers.p6b(scoped).alerts(),new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
                    var repository=new CaseRepository(jdbc,
                        new TenantTransactions(new DataSourceTransactionManager(scoped),TestMappers.tenants(scoped),access),
                        new org.mybatis.spring.SqlSessionTemplate(
                            com.example.freightaudit.security.MyBatisPersistenceConfiguration.sessionFactory(scoped))
                            .getMapper(com.example.freightaudit.dispute.mapper.CaseQueryMapper.class));
                    var local=new CaseApplicationService(repository,access,alerts);
                    var remote=new DisputeRemote(null,null,null){
                        @Override public boolean enabled(){return true;}
                        @Override public Map<String,Object> close(UUID id,long version,String reason){
                            throw new com.example.freightaudit.disputeremote.DisputeDeniedException(400,"净到账与认可金额不一致");
                        }
                        @Override public Map<String,Object> payment(UUID id,String reference,BigDecimal amount,String note){
                            throw new com.example.freightaudit.disputeremote.DisputeDeniedException(400,"超额到账");
                        }
                    };
                    var service=new CaseApplicationService(repository,access,alerts,remote);
                    login("alice",null,null);
                    UUID caseId=(UUID)local.create((UUID)fixture.get("assessment"),null,"远程告警案件","远程拒绝告警").get("id");
                    local.submit(caseId,0);
                    local.approve(caseId,1);
                    local.register(caseId,2,"REMOTE-REG");
                    local.decision(caseId,"REMOTE-ACK",money("8.00"),"认可");
                    assertThrows(com.example.freightaudit.disputeremote.DisputeDeniedException.class,
                        ()->service.payment(caseId,"R-PAY",money("9.00"),"超额"));
                    assertThrows(com.example.freightaudit.disputeremote.DisputeDeniedException.class,
                        ()->service.close(caseId,4,"未收齐"));
                    assertEquals(1,jdbc.queryForObject("""
                        select count(*) from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,Integer.class,caseId.toString()));
                    assertEquals(2,jdbc.queryForObject("""
                        select occurrences from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,Integer.class,caseId.toString()));
                    assertEquals("close",jdbc.queryForObject("""
                        select detail->>'operation' from audit_alert where space='user:alice' and business_id=? and code='SETTLEMENT_REJECTED'
                        """,String.class,caseId.toString()));
                    SecurityContextHolder.clearContext();
                }finally{SecurityContextHolder.clearContext();com.example.freightaudit.security.IdentityContext.clear();}
            }
        }
    }

    private static void accounts(JdbcTemplate admin){
        for(String name:List.of("alice","bob","logistics1","reviewer1","cashier1","viewer1"))
            admin.update("insert into app_user(username,password_hash,role,space) values(?, 'unused','OWNER',?)",name,"user:"+name);
        admin.update("insert into app_user(username,password_hash,role,space) values('carol','unused','VIEWER','user:carol')");
    }
    private static Map<String,Object> fixture(JdbcTemplate admin,String space){
        UUID dataset=UUID.randomUUID(),input=UUID.randomUUID(),shipment=UUID.randomUUID(),revision=UUID.randomUUID(),
            statement=UUID.randomUUID(),line=UUID.randomUUID(),charge=UUID.randomUUID(),tariff=UUID.randomUUID(),
            run=UUID.randomUUID(),expected=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'synthetic','PARCEL',?, '{}','fixture',?)",
            dataset,hex(space),space);
        admin.update("insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by)"
            +" values(?,?,?,'TEST','C1','CN-US','STANDARD_PARCEL','CNY','LEGACY','fixture')",input,space,dataset);
        admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,'TEST','CN001')",shipment,space);
        admin.update("insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,"
            +"tracking_normalized,ship_date,scale_grams,length_cm,width_cm,height_cm,mass_unit,dimension_unit,"
            +"remote_authorized,status,origin)"
            +" values(?,?,?,?,'CN001','CN001',current_date,500,1,1,1,'g','cm',false,'HANDED_OVER','LEGACY')",
            revision,space,input,shipment);
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,'TEST','S1')",statement,space);
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,'L1','CONFIRMED')",
            line,space,statement);
        admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,"
            +"original_amount,origin) values(?,?,?,1,?,'CN001','BASE','ORIGINAL','CNY',19.12,'LEGACY')",charge,space,line,shipment);
        admin.update("insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?)",space,input,charge);
        admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author)"
            +" values(?,?,'TEST','C1',current_date,current_date,5000,'{}','fixture')",tariff,space);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" values(?,?,'COMPLETED','test',current_date,?,?)",run,dataset,space,input);
        admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
            +" values(?,?,?,?,?,'BASE','CNY',10.00,'{}')",expected,space,run,revision,tariff);
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',19.12,9.12)",
            assessment,space,run,expected,charge);
        return Map.of("input",input,"run",run,"revision",revision,"shipment",shipment,"line",line,"charge",charge,
            "tariff",tariff,"expected",expected,"assessment",assessment);
    }
    private static UUID secondAssessment(JdbcTemplate admin,String space,Map<String,Object> fixture){
        UUID run=UUID.randomUUID(),expected=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" select ?,dataset_id,'COMPLETED','test',current_date,space,input_revision_id from audit_run where id=?",
            run,fixture.get("run"));
        admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
            +" values(?,?,?,?,?,'PEAK','CNY',0,'{}')",expected,space,run,fixture.get("revision"),fixture.get("tariff"));
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',2.00,2.00)",
            assessment,space,run,expected,fixture.get("charge"));
        return assessment;
    }
    private static UUID sameObligationAssessment(JdbcTemplate admin,String space,Map<String,Object> fixture){
        UUID run=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" select ?,dataset_id,'COMPLETED','test',current_date,space,input_revision_id from audit_run where id=?",
            run,fixture.get("run"));
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',19.12,9.12)",
            assessment,space,run,fixture.get("expected"),fixture.get("charge"));
        return assessment;
    }
    private static UUID thirdAssessment(JdbcTemplate admin,String space,Map<String,Object> fixture){
        UUID statement=UUID.randomUUID(),line=UUID.randomUUID(),charge=UUID.randomUUID(),run=UUID.randomUUID(),
            expected=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,'TEST','S3')",statement,space);
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,'L3','CONFIRMED')",
            line,space,statement);
        admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,"
            +"original_amount,origin) values(?,?,?,1,?,'CN001','BASE','ORIGINAL','CNY',12.00,'LEGACY')",charge,space,line,fixture.get("shipment"));
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" select ?,dataset_id,'COMPLETED','test',current_date,space,input_revision_id from audit_run where id=?",
            run,fixture.get("run"));
        admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
            +" values(?,?,?,?,?,'BASE','CNY',10.00,'{}')",expected,space,run,fixture.get("revision"),fixture.get("tariff"));
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',12.00,2.00)",
            assessment,space,run,expected,charge);
        return assessment;
    }
    private static UUID revisedAssessment(JdbcTemplate admin,String space,Map<String,Object> fixture){
        UUID charge=UUID.randomUUID(),run=UUID.randomUUID(),expected=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,"
            +"original_amount,origin) values(?,?,?,2,?,'CN001','BASE','ORIGINAL','CNY',19.12,'LEGACY')",
            charge,space,fixture.get("line"),fixture.get("shipment"));
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" select ?,dataset_id,'COMPLETED','test',current_date,space,input_revision_id from audit_run where id=?",
            run,fixture.get("run"));
        admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
            +" values(?,?,?,?,?,'BASE','CNY',10.00,'{}')",expected,space,run,fixture.get("revision"),fixture.get("tariff"));
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',19.12,9.12)",
            assessment,space,run,expected,charge);
        return assessment;
    }
    private static UUID unconfirmedAssessment(JdbcTemplate admin,String space,Map<String,Object> fixture){
        UUID statement=UUID.randomUUID(),line=UUID.randomUUID(),charge=UUID.randomUUID(),run=UUID.randomUUID(),
            expected=UUID.randomUUID(),assessment=UUID.randomUUID();
        admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,'TEST','S2')",statement,space);
        admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status) values(?,?,?,'L2','UNCONFIRMED')",
            line,space,statement);
        admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,"
            +"original_amount,origin) values(?,?,?,1,?,'CN001','BASE','ORIGINAL','CNY',11.00,'LEGACY')",charge,space,line,fixture.get("shipment"));
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space,input_revision_id)"
            +" select ?,dataset_id,'COMPLETED','test',current_date,space,input_revision_id from audit_run where id=?",
            run,fixture.get("run"));
        admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
            +" values(?,?,?,?,?,'BASE','CNY',10.00,'{}')",expected,space,run,fixture.get("revision"),fixture.get("tariff"));
        admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,quality,"
            +"conclusion,eligibility,currency,net_billed,difference) values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',11.00,1.00)",
            assessment,space,run,expected,charge);
        return assessment;
    }
    private static UUID legacyCase(JdbcTemplate admin,String space){
        UUID dataset=UUID.randomUUID(),run=UUID.randomUUID(),caseId=UUID.randomUUID();
        admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'legacy','PARCEL',?, '{}','fixture',?)",
            dataset,hex(space),space);
        admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space) values(?,?,'COMPLETED','legacy',current_date,?)",
            run,dataset,space);
        admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body,space)"
            +" values(?,'CN009','CNY','ANOMALY_DETECTED',10.00,'{}',?)",run,space);
        admin.update("insert into dispute_case(id,run_id,tracking_id,status,space) values(?,?,'CN009','DISPUTE_SENT',?)",
            caseId,run,space);
        return caseId;
    }
    private static String hex(String seed){
        String clean=seed.replaceAll("[^A-Za-z0-9]","");
        return (clean+"0".repeat(64)).substring(0,64);
    }
    private static void login(String user,String org,String role){
        var token=UsernamePasswordAuthenticationToken.authenticated(user,null,List.of());
        if(org!=null)token.setDetails(new SecurityConfiguration.Organization(org,role));
        SecurityContextHolder.getContext().setAuthentication(token);
        // V3-03-C：连接期不再查身份表，测试直接读写时显式绑定已解析租户（等价请求过滤器/事务绑定）。
        com.example.freightaudit.security.IdentityContext.clear();
        com.example.freightaudit.security.IdentityContext.open(org==null?"user:"+user:org,user,role);
    }
    private static BigDecimal money(String value){return new BigDecimal(value);}
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String user,String password){
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(user);config.setPassword(password);
        config.setMaximumPoolSize(3);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
