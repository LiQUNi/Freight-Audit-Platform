package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.security.TenantDataSource;
import com.zaxxer.hikari.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.PostgreSQLContainer;

class TenantDatabaseTest {
    @Test void runtimeRoleRlsCompositeKeysTransactionsPoolAndWorkers() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_tenant_test")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())) {
                var admin=new JdbcTemplate(owner);
                org.springframework.boot.ApplicationRunner ownerGuard=org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    new com.example.freightaudit.security.RuntimeDatabaseGuard(),"requireRuntimeRole",admin,false,false);
                assertThrows(IllegalStateException.class,()->Objects.requireNonNull(ownerGuard).run(new org.springframework.boot.DefaultApplicationArguments()));
                String password=UUID.randomUUID().toString();
                admin.execute("create role audit_runtime login password '"+password+"' nosuperuser nobypassrls nocreatedb nocreaterole");
                admin.execute("grant usage on schema public to audit_runtime");
                for(String table:List.of("app_user","membership","organization","invitation","dataset","audit_run","shipment_result","dispute_case",
                    "audit_event","extraction","carrier","claim_registration","tariff_version","tariff_candidate","carrier_decision","refund_entry","source_document","legacy_case_mapping"))
                    admin.execute("grant select,insert,update,delete on "+table+" to audit_runtime");
                admin.execute("grant usage,select on all sequences in schema public to audit_runtime");
                admin.execute("grant select on recovery_balance to audit_runtime");
                admin.execute("grant execute on function audit_due_datasets(),audit_open_runs() to audit_runtime");
                admin.execute("grant execute on all functions in schema public to audit_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                UUID a=UUID.randomUUID(),b=UUID.randomUUID();
                for(var entry:Map.of(a,"user:alice",b,"user:bob").entrySet())admin.update(
                    "insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled) values(?,'synthetic','PARCEL',repeat('a',64),'{}','fixture',?,true)",entry.getKey(),entry.getValue());
                UUID runA=UUID.randomUUID(),runB=UUID.randomUUID();
                for(var entry:Map.of(runA,a,runB,b).entrySet())admin.update(
                    "insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'STARTING','test',current_date)",entry.getKey(),entry.getValue());
                UUID caseA=UUID.randomUUID(),caseB=UUID.randomUUID();
                for(var entry:Map.of(runA,caseA,runB,caseB).entrySet()){
                    admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,'CN001','CNY','ANOMALY_DETECTED',1,'{}')",entry.getKey());
                    admin.update("insert into dispute_case(id,run_id,tracking_id,status) values(?,?,'CN001','DISPUTE_SENT')",entry.getValue(),entry.getKey());
                }
                try(var runtime=pool(pg,"audit_runtime",password);var scoped=new TenantDataSource(runtime)) {
                    SecurityContextHolder.clearContext();
                    com.example.freightaudit.security.IdentityContext.clear();
                    var plain=new JdbcTemplate(runtime);var jdbc=new JdbcTemplate(scoped);
                    assertEquals(0,plain.queryForObject("select count(*) from dataset",Integer.class));
                    assertFalse(plain.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class));
                    assertEquals(0,plain.queryForObject("select count(*) from pg_class where relowner=(select oid from pg_roles where rolname=current_user)",Integer.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->plain.queryForList("select * from audit_run_directory"));
                    assertEquals(2,jdbc.queryForList("select * from audit_due_datasets()").size());
                    assertEquals(0,jdbc.queryForObject("select count(*) from shipment_result",Integer.class));
                    SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of()));
                    com.example.freightaudit.security.IdentityContext.clear();
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,
                        ()->jdbc.queryForList("select id from dataset"),
                        "已认证但没有已解析租户时必须拒绝：连接期不再查询身份表");
                    try(var bound=com.example.freightaudit.security.IdentityContext.open("user:alice","alice",null)){
                    assertEquals(List.of(a),jdbc.queryForList("select id from dataset",UUID.class));
                    assertEquals(List.of(caseA),jdbc.queryForList("select id from recovery_balance",UUID.class));
                    var tx=new TransactionTemplate(new DataSourceTransactionManager(scoped));tx.setReadOnly(true);
                    tx.execute(status->{
                        assertEquals("user:alice",jdbc.queryForObject("select current_setting('audit.tenant')",String.class));
                        int backend=jdbc.queryForObject("select pg_backend_pid()",Integer.class);
                        assertEquals(backend,jdbc.queryForObject("select pg_backend_pid()",Integer.class));
                        assertEquals(List.of(a),jdbc.queryForList("select id from dataset",UUID.class));return null;
                    });
                    tx.setReadOnly(false);
                    assertThrows(org.springframework.dao.DataAccessException.class,()->tx.execute(status->{
                        jdbc.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,space) values(?,?,'STARTING','test',current_date,'user:alice')",UUID.randomUUID(),b);return null;
                    }));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                        "insert into claim_registration values('user:alice','cross-tenant',?)",caseB));
                    assertEquals(1,jdbc.queryForObject("select count(*) from audit_run",Integer.class));
                    }
                    // 撤权在 identity 校验点生效：禁用账号后 current()/revalidate 立即拒绝（连接期不再读取身份表）。
                    admin.update("update app_user set enabled=false where username='alice'");
                    var identityAccess=new com.example.freightaudit.security.TenantAccess(
                        com.example.freightaudit.support.EmbeddedIdentityDirectory.of(jdbc));
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,identityAccess::current);
                    assertThrows(org.springframework.security.access.AccessDeniedException.class,()->jdbc.queryForList("select * from dataset"));
                    SecurityContextHolder.clearContext();
                    assertEquals(0,jdbc.queryForObject("select count(*) from dataset",Integer.class));
                    try(var threads=Executors.newFixedThreadPool(2)){
                        for(int i=0;i<12;i++){
                            String tenant=i%2==0?"user:alice":"user:bob";UUID expected=i%2==0?a:b;
                            assertEquals(List.of(expected),threads.submit(()->TenantDataSource.inWorker(tenant,()->jdbc.queryForList("select id from dataset",UUID.class))).get());
                            assertEquals(0,threads.submit(()->jdbc.queryForObject("select count(*) from dataset",Integer.class)).get());
                        }
                    }
                    assertEquals(0,plain.queryForObject("select count(*) from dataset",Integer.class),"Pooled connections must not retain transaction context");
                    assertEquals(0,admin.queryForObject("select count(*) from claim_registration where fingerprint='cross-tenant'",Integer.class));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into charge_assessment(id,space,run_id,calculation_state,quality,conclusion,eligibility,currency,difference) values(?,'user:alice',?,'UNRATEABLE','VALID','MATCHED','ELIGIBLE','CNY',0)",UUID.randomUUID(),runA));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into charge_assessment(id,space,run_id,calculation_state,quality,conclusion,eligibility,currency,difference) values(?,'user:alice',?,'RATED','VALID','SUSPECTED_DUPLICATE','ELIGIBLE','CNY',1)",UUID.randomUUID(),runA));
                    assertThrows(org.springframework.dao.DataAccessException.class,()->admin.update(
                        "insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,'user:alice','CONTRACT',repeat('a',64),'application/pdf','synthetic.pdf',2,'alice',decode('00','hex'))",UUID.randomUUID()));
                }finally{SecurityContextHolder.clearContext();}
            }
        }
    }
    /**
     * R4-02-02 matrix: the new relation, finance and document tables must be closed by RLS for
     * the runtime role, cross-tenant composite keys must reject joins, and scheduling/async
     * execution must stay per tenant. Structural checks make sure a future table with a space
     * column cannot silently ship without a policy.
     */
    @Test void relationChainAndTenantMatrix() throws Exception {
        try(var pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("r4_tenant_matrix")){
            pg.start();
            Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).load().migrate();
            try(var owner=pool(pg,pg.getUsername(),pg.getPassword())) {
                var admin=new JdbcTemplate(owner);
                String password=UUID.randomUUID().toString();
                admin.execute("create role audit_runtime login password '"+password+"' nosuperuser nobypassrls nocreatedb nocreaterole");
                admin.execute("grant usage on schema public to audit_runtime");
                admin.execute("do $$declare r record;begin for r in select table_name from information_schema.tables"
                    +" where table_schema='public' and table_type='BASE TABLE'"
                    +" and table_name not in ('audit_run_directory','audit_schedule_directory','document_task_directory')"
                    +" loop execute 'grant select,insert,update,delete on public.'"
                    +"||quote_ident(r.table_name)||' to audit_runtime'; end loop; end$$");
                admin.execute("grant usage,select on all sequences in schema public to audit_runtime");
                admin.execute("grant execute on all functions in schema public to audit_runtime");
                admin.update("insert into app_user(username,password_hash,role,space) values"
                    +"('alice','unused','OWNER','user:alice'),('bob','unused','OWNER','user:bob')");
                var keys=List.of("dataset","tariff","input","shipment","revision","statement","line","charge","supplement_line",
                    "supplement_charge","run","expected","assessment","finding","difference","case","decision","allocation","refund",
                    "document","alert","adjustment");
                var ids=new HashMap<String,Map<String,UUID>>();
                for(String tenant:List.of("user:alice","user:bob")){
                    var m=new HashMap<String,UUID>();
                    for(String key:keys)m.put(key,UUID.randomUUID());
                    ids.put(tenant,m);
                    admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space,scheduled)"
                        +" values(?,'fixture','PARCEL',repeat('a',64),'{}','fixture',?,true)",m.get("dataset"),tenant);
                    admin.update("insert into tariff_version(id,space,carrier,contract,start_date,end_date,divisor,terms,author)"
                        +" values(?,?,'CN','P4',date '2026-10-01',date '2026-10-31',5000,'{}'::jsonb,'fixture')",m.get("tariff"),tenant);
                    admin.update("insert into parcel_input_revision(id,space,dataset_id,carrier,contract_number,route,service,currency,origin,created_by)"
                        +" values(?,?,?,'CN','P4','CN-US','STANDARD_PARCEL','CNY','LEGACY','fixture')",m.get("input"),tenant,m.get("dataset"));
                    admin.update("insert into parcel_shipment(id,space,carrier,tracking_normalized) values(?,?,'CN','CN001')",m.get("shipment"),tenant);
                    admin.update("insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,"
                        +"ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin)"
                        +" values(?,?,?,?,'CN001','CN001',current_date,500,1,1,1,false,'HANDED_OVER','LEGACY')",
                        m.get("revision"),tenant,m.get("input"),m.get("shipment"));
                    admin.update("insert into carrier_statement(id,space,carrier,statement_number) values(?,?,'CN','S1')",m.get("statement"),tenant);
                    admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status)"
                        +" values(?,?,?,'L1','CONFIRMED')",m.get("line"),tenant,m.get("statement"));
                    admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,original_amount,origin)"
                        +" values(?,?,?,1,?,'CN001','BASE','ORIGINAL','CNY',69.60,'LEGACY')",
                        m.get("charge"),tenant,m.get("line"),m.get("shipment"));
                    admin.update("insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?)",
                        tenant,m.get("input"),m.get("charge"));
                    admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date)"
                        +" values(?,?,'STARTING','fixture',current_date)",m.get("run"),m.get("dataset"));
                    admin.update("insert into expected_charge(id,space,run_id,shipment_revision_id,tariff_version_id,fee_code,currency,amount,formula)"
                        +" values(?,?,?,?,?,'BASE','CNY',60.48,'{}'::jsonb)",
                        m.get("expected"),tenant,m.get("run"),m.get("revision"),m.get("tariff"));
                    admin.update("insert into charge_assessment(id,space,run_id,expected_charge_id,charge_revision_id,calculation_state,"
                        +"quality,conclusion,eligibility,currency,net_billed,difference)"
                        +" values(?,?,?,?,?,'RATED','VALID','OVERBILLED','ELIGIBLE','CNY',69.60,9.12)",
                        m.get("assessment"),tenant,m.get("run"),m.get("expected"),m.get("charge"));
                    admin.update("insert into charge_finding(id,space,assessment_id,code,reason,evidence_status)"
                        +" values(?,?,?,'OVERBILLED','fixture','CONFIRMED')",m.get("finding"),tenant,m.get("assessment"));
                    admin.update("insert into confirmed_difference(id,space,charge_line_id,assessment_id,obligation_key,currency,confirmed_amount,reason)"
                        +" values(?,?,?,?,'k1','CNY',9.12,'fixture')",m.get("difference"),tenant,m.get("line"),m.get("assessment"));
                    admin.update("insert into dispute_case(id,space) values(?,?)",m.get("case"),tenant);
                    admin.update("insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor)"
                        +" values(?,?,'R1',9.12,0,'fixture','fixture')",m.get("case"),tenant);
                    admin.update("insert into case_allocation(id,space,case_id,difference_id,amount,state)"
                        +" values(?,?,?,?,9.12,'RESERVED')",m.get("allocation"),tenant,m.get("case"),m.get("difference"));
                    admin.update("insert into refund_entry(id,space,case_id,reference,amount,actor,note)"
                        +" values(?,?,?,'R1',9.12,'fixture','fixture')",m.get("refund"),tenant,m.get("case"));
                    admin.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content)"
                        +" values(?,?,'INVOICE',repeat('a',64),'text/csv','a.csv',1,'fixture',decode('00','hex'))",m.get("document"),tenant);
                    admin.update("insert into audit_alert(id,space,business_type,business_id,code,severity,message)"
                        +" values(?,?,'RUN','x','CODE','WARNING','fixture')",m.get("alert"),tenant);
                    admin.update("insert into audit_event(space,actor,action,resource_id,detail)"
                        +" values(?,'fixture','fixture','x','{}'::jsonb)",tenant);
                    admin.update("insert into charge_line(id,space,statement_id,external_line_id,identity_status)"
                        +" values(?,?,?,'L2','CONFIRMED')",m.get("supplement_line"),tenant,m.get("statement"));
                    admin.update("insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,original_amount,origin)"
                        +" values(?,?,?,1,?,'CN001','BASE','SUPPLEMENT','CNY',1.00,'LEGACY')",
                        m.get("supplement_charge"),tenant,m.get("supplement_line"),m.get("shipment"));
                    admin.update("insert into charge_adjustment(id,space,source_revision_id,kind,currency,state,reason)"
                        +" values(?,?,?,'SUPPLEMENT','CNY','PENDING','fixture')",m.get("adjustment"),tenant,m.get("supplement_charge"));
                }
                var a=ids.get("user:alice");var b=ids.get("user:bob");
                String tables="dataset,tariff_version,parcel_input_revision,parcel_shipment,parcel_shipment_revision,carrier_statement,"
                    +"charge_line,charge_revision,input_charge,audit_run,expected_charge,charge_assessment,charge_finding,"
                    +"confirmed_difference,dispute_case,carrier_decision,case_allocation,refund_entry,source_document,audit_alert,"
                    +"audit_event,charge_adjustment";
                // The three scheduler directories stay global on purpose; they are reachable only
                // through SECURITY DEFINER functions and are not granted to the runtime role.
                assertEquals(0,admin.queryForObject("select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace"
                    +" where n.nspname='public' and c.relkind='r' and exists(select 1 from information_schema.columns col"
                    +" where col.table_schema='public' and col.table_name=c.relname and col.column_name='space')"
                    +" and c.relname not in ('audit_run_directory','audit_schedule_directory','document_task_directory')"
                    +" and (not c.relrowsecurity or not exists(select 1 from pg_policies p where p.schemaname='public' and p.tablename=c.relname))",
                    Integer.class),"Every tenant table with a space column needs RLS and a policy");
                try(var runtime=pool(pg,"audit_runtime",password);var scoped=new TenantDataSource(runtime)) {
                    SecurityContextHolder.clearContext();
                    com.example.freightaudit.security.IdentityContext.clear();
                    var plain=new JdbcTemplate(runtime);var jdbc=new JdbcTemplate(scoped);
                    for(String table:tables.split(","))
                        assertEquals(0,plain.queryForObject("select count(*) from "+table,Integer.class),"missing tenant "+table);
                    SecurityContextHolder.getContext().setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of()));
                    try(var bound=com.example.freightaudit.security.IdentityContext.open("user:alice","alice",null)){
                        for(String table:tables.split(",")){
                            int expected=table.equals("charge_line")||table.equals("charge_revision")?2:1;
                            assertEquals(expected,jdbc.queryForObject("select count(*) from "+table,Integer.class),"alice "+table);
                        }
                        assertEquals(0,jdbc.queryForObject("select count(*) from parcel_shipment where space='user:bob'",Integer.class));
                        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                            "insert into parcel_shipment_revision(id,space,input_revision_id,shipment_id,original_tracking,tracking_normalized,"
                            +"ship_date,scale_grams,length_cm,width_cm,height_cm,remote_authorized,status,origin)"
                            +" values(?,?,?,?,'X','X',current_date,1,1,1,1,false,'HANDED_OVER','LEGACY')",
                            UUID.randomUUID(),"user:alice",a.get("input"),b.get("shipment")));
                        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                            "insert into input_charge(space,input_revision_id,charge_revision_id) values(?,?,?)",
                            "user:alice",a.get("input"),b.get("charge")));
                        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                            "insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,1,'RESERVED')",
                            UUID.randomUUID(),"user:alice",a.get("case"),b.get("difference")));
                        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                            "insert into charge_revision(id,space,charge_line_id,revision,shipment_id,original_tracking,fee_code,line_kind,currency,original_amount,origin)"
                            +" values(?,?,?,2,?,'X','BASE','ORIGINAL','CNY',1,'LEGACY')",
                            UUID.randomUUID(),"user:alice",a.get("line"),b.get("shipment")));
                        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update(
                            "insert into refund_entry(id,space,case_id,reference,amount,actor,note) values(?,?,?,'R2',1,'fixture','fixture')",
                            UUID.randomUUID(),"user:alice",b.get("case")));
                    }
                    SecurityContextHolder.clearContext();
                    assertThrows(org.springframework.dao.DataAccessException.class,()->plain.execute("create table p4_ddl_probe(id int)"));
                    for(String directory:List.of("audit_run_directory","audit_schedule_directory","document_task_directory"))
                        assertThrows(org.springframework.dao.DataAccessException.class,()->plain.queryForList("select * from "+directory),
                            "runtime must not enumerate "+directory);
                    assertEquals(2,jdbc.queryForList("select * from audit_due_datasets()").size());
                    assertEquals(2,jdbc.queryForList("select * from audit_open_runs()").size());
                    try(var threads=Executors.newFixedThreadPool(4)){
                        for(int i=0;i<8;i++){
                            assertEquals(0,threads.submit(()->plain.queryForObject("select count(*) from parcel_shipment",Integer.class)).get());
                            assertEquals(1,threads.submit(()->TenantDataSource.inWorker("user:alice",
                                ()->jdbc.queryForObject("select count(*) from parcel_shipment",Integer.class))).get());
                        }
                    }
                    assertEquals(0,plain.queryForObject("select count(*) from parcel_shipment",Integer.class));
                }
            }
        }
    }
    private static HikariDataSource pool(PostgreSQLContainer<?> pg,String username,String password) {
        var config=new HikariConfig();config.setJdbcUrl(pg.getJdbcUrl());config.setUsername(username);config.setPassword(password);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);return new HikariDataSource(config);
    }
}
