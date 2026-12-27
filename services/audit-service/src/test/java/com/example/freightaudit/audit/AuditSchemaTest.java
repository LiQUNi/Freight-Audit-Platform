package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-04-B / 04-01/08 基础：audit 独立 Flyway、RLS 强制、运行账号隔离、不复制 dispute 金额账本。
 */
class AuditSchemaTest {
    static PostgreSQLContainer<?> pg;
    static JdbcTemplate owner;
    static JdbcTemplate runtime;
    static DataSource runtimeSource;
    static final String RUNTIME_ROLE="audit_v3_04_runtime";

    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_schema");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword())
            .locations("classpath:db/migration").load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()));
        String password=UUID.randomUUID().toString();
        owner.execute("create role "+RUNTIME_ROLE+" login password '"+password+"' nosuperuser nobypassrls");
        owner.execute("grant usage on schema public to "+RUNTIME_ROLE);
        owner.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
        owner.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
        runtimeSource=new DriverManagerDataSource(pg.getJdbcUrl(),RUNTIME_ROLE,password);
        runtime=new JdbcTemplate(runtimeSource);
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}

    @Test void freshSchemaCarriesClaimProtocolTablesWithForcedRls(){
        for(String table:List.of("audit_run","charge_line","charge_revision","charge_assessment",
                "charge_adjustment","source_claim_guard","audit_event")){
            var row=owner.queryForMap("select relrowsecurity,relforcerowsecurity from pg_class where oid=?::regclass",table);
            assertEquals(Boolean.TRUE,row.get("relrowsecurity"),table+" 未启用 RLS");
            assertEquals(Boolean.TRUE,row.get("relforcerowsecurity"),table+" 未强制 RLS");
        }
        assertEquals(0,owner.queryForObject("select count(*) from pg_tables where schemaname='public' and tablename in "
            +"('confirmed_difference','case_allocation','dispute_case','carrier_decision','refund_entry','recovery_balance')",
            Integer.class),"audit 库不得复制 dispute 金额账本");
    }

    @Test void runtimeRoleIsIsolatedFromOwnershipAndSuperuser(){
        var role=owner.queryForMap("select rolsuper,rolbypassrls from pg_roles where rolname=?",RUNTIME_ROLE);
        assertEquals(Boolean.FALSE,role.get("rolsuper"));
        assertEquals(Boolean.FALSE,role.get("rolbypassrls"));
        assertEquals(0,owner.queryForObject("select count(*) from pg_tables where schemaname='public' and tableowner=?",
            Integer.class,RUNTIME_ROLE),"运行账号不得拥有 audit 表");
        assertEquals(RUNTIME_ROLE,runtime.queryForObject("select current_user",String.class));
    }

    @Test void guardRowsAreHiddenAcrossTenants(){
        String space="org:rls-"+UUID.randomUUID().toString().substring(0,6);
        UUID run=UUID.randomUUID(),line=UUID.randomUUID();
        owner.update("insert into audit_run(id,space,status) values(?,?,'COMPLETED')",run,space);
        owner.update("insert into charge_line(id,space,identity_status) values(?,?,'CONFIRMED')",line,space);
        owner.update("""
            insert into source_claim_guard(space,charge_line_id,obligation_key,claim_key,guard_token,
             source_version,state,expires_at) values(?,?,?,?,?,1,'ACTIVE',now()+interval '1 minute')
            """,space,line,"EXPECTED","sha256:rls-"+UUID.randomUUID(),"g:rls");

        assertEquals(0,inConfig(null,()->runtime.queryForObject("select count(*) from source_claim_guard",Integer.class)),
            "没有 audit.tenant 时不得读取任何许可行");
        assertEquals(1,inConfig(space,()->runtime.queryForObject("select count(*) from source_claim_guard",Integer.class)));
        assertEquals(0,inConfig("org:other-"+UUID.randomUUID().toString().substring(0,6),
            ()->runtime.queryForObject("select count(*) from source_claim_guard",Integer.class)),"跨租户必须 0 行");
        assertThrows(Exception.class,()->inConfig("org:other-x",()->runtime.update(
            "insert into source_claim_guard(space,charge_line_id,obligation_key,claim_key,guard_token,source_version,state,expires_at) "
                +"values(?,?,?,?,?,1,'ACTIVE',now()+interval '1 minute')",space,line,"DUP","sha256:cross","g:cross")),
            "策略 with check 必须拒绝跨租户写入");
    }

    @Test void oneGuardPerObligationAndBoundRequiresCase(){
        String space="org:uniq-"+UUID.randomUUID().toString().substring(0,6);
        UUID line=UUID.randomUUID();
        owner.update("insert into charge_line(id,space,identity_status) values(?,?,'CONFIRMED')",line,space);
        inConfig(space,()->{
            runtime.update("""
                insert into source_claim_guard(space,charge_line_id,obligation_key,claim_key,guard_token,
                 source_version,state,expires_at) values(?,?,?,?,?,1,'ACTIVE',now()+interval '1 minute')
                """,space,line,"EXPECTED","sha256:one","g:one");
            return null;
        });
        assertThrows(Exception.class,()->inConfig(space,()->runtime.update("""
            insert into source_claim_guard(space,charge_line_id,obligation_key,claim_key,guard_token,
             source_version,state,expires_at) values(?,?,?,?,?,1,'ACTIVE',now()+interval '1 minute')
            """,space,line,"EXPECTED","sha256:two","g:two")),"同一义务至多一个许可");
        assertThrows(Exception.class,()->inConfig(space,()->runtime.update("""
            update source_claim_guard set state='BOUND' where space=? and charge_line_id=? and obligation_key='EXPECTED'
            """,space,line)),"BOUND 必须绑定案件");
        assertEquals(1,inConfig(space,()->runtime.queryForObject(
            "select count(*) from source_claim_guard where state='ACTIVE'",Integer.class)));
    }

    @Test void auditDomainSchemaIsLocalAndCrossDomainTablesAreAbsent(){
        for(String table:List.of("dataset","carrier","tariff_version","tariff_candidate_ref","tariff_field_review",
                "tariff_version_attachment","tariff_rate_mapping","parcel_input_revision","parcel_shipment",
                "parcel_shipment_revision","carrier_statement","input_charge","charge_duplicate_review",
                "expected_charge","charge_finding","bill_review","bill_review_line","audit_alert","shipment_result",
                "reconciliation_resource_lock")){
            var row=owner.queryForMap("select relrowsecurity,relforcerowsecurity from pg_class where oid=?::regclass",table);
            assertEquals(Boolean.TRUE,row.get("relrowsecurity"),table+" 未启用 RLS");
            assertEquals(Boolean.TRUE,row.get("relforcerowsecurity"),table+" 未强制 RLS");
        }
        assertEquals(0,owner.queryForObject("""
            select count(*) from pg_tables where schemaname='public' and tablename in
             ('source_document','extraction','document_task','tariff_candidate','tariff_candidate_page',
              'tariff_candidate_block','tariff_rate_attachment','tariff_rate_row','app_user','organization',
              'membership','invitation','dispute_case','claim_registration','legacy_case_mapping',
              'confirmed_difference','case_allocation','carrier_decision','refund_entry')
            """,Integer.class),"audit 库不得出现 document/identity/dispute 表");
        assertEquals(0,owner.queryForObject("""
            select count(*) from pg_constraint c join pg_class t on t.oid=c.conrelid
             where c.contype='f' and t.relname in ('charge_revision','parcel_shipment_revision','tariff_version',
              'tariff_field_review','bill_review','tariff_rate_mapping','tariff_version_attachment')
              and confrelid::regclass::text in ('source_document','tariff_candidate','document_task',
              'tariff_rate_attachment','tariff_rate_row')
            """,Integer.class),"跨域外键必须改为受控引用");
        assertEquals(1,owner.queryForObject("select count(*) from information_schema.columns "
            +"where table_name='parcel_shipment_revision' and column_name='source_digest'",Integer.class),
            "跨域原件引用必须保留本地摘要列");
    }

    static <T> T inConfig(String tenant,Supplier<T> action){
        var template=new JdbcTemplate(runtimeSource);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(runtimeSource));
        return tx.execute(status->{
            template.queryForList("select set_config('audit.actor','tester',true)");
            template.queryForList("select set_config('audit.tenant',?,true)",tenant==null?"":tenant);
            return action.get();
        });
    }
}
