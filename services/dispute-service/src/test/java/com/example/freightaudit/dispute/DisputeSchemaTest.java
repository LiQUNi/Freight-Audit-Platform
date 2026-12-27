package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 05-01：独立 Flyway 只创建 dispute 域；运行账号非属主、无 BYPASSRLS，强制 RLS；
 * 资金事实不可改写；无跨域源表。用独立容器与真实运行角色验证，不用超级用户绕过策略。
 */
class DisputeSchemaTest {
    static PostgreSQLContainer<?> postgres;
    static JdbcTemplate owner;
    static JdbcTemplate runtime;
    static final String RUNTIME_ROLE="dispute_v3_05_runtime";

    @BeforeAll static void start(){
        postgres=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("dispute_v3_05_schema");
        postgres.start();
        Flyway.configure().dataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())
            .locations("classpath:db/migration").load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),
            postgres.getPassword()));
        String password=UUID.randomUUID().toString();
        owner.execute("create role "+RUNTIME_ROLE+" login password '"+password+"' nosuperuser nobypassrls");
        owner.execute("grant usage on schema public to "+RUNTIME_ROLE);
        owner.execute("grant select,insert,update,delete on all tables in schema public to "+RUNTIME_ROLE);
        owner.execute("grant usage,select on all sequences in schema public to "+RUNTIME_ROLE);
        runtime=new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(),RUNTIME_ROLE,password));
    }
    @AfterAll static void stop(){if(postgres!=null)postgres.stop();}

    @Test void migrationsCreateOnlyTheDisputeDomain(){
        for(String table:List.of("dispute_case","confirmed_difference","case_allocation","carrier_decision",
            "refund_entry","claim_registration","legacy_case_mapping","dispute_event","claim_binding","binding_work")){
            assertThat(owner.queryForObject("select to_regclass(?)::text",String.class,"public."+table))
                .as(table).isEqualTo(table);
        }
        assertThat(owner.queryForObject("select to_regclass('public.recovery_balance')::text",String.class))
            .isEqualTo("recovery_balance");
        // 拆库不复制 audit 的源表；跨域只能走契约。
        for(String foreign:List.of("charge_line","charge_assessment","charge_revision","shipment_result","audit_run",
            "carrier_statement","parcel_shipment","source_claim_guard")){
            assertThat(owner.queryForObject("select to_regclass(?)::text",String.class,"public."+foreign))
                .as(foreign).isNull();
        }
    }

    @Test void runtimeRoleIsIsolatedFromOwnershipAndSuperuser(){
        var role=owner.queryForMap("select rolsuper,rolbypassrls from pg_roles where rolname=?",RUNTIME_ROLE);
        assertThat(role.get("rolsuper")).isEqualTo(false);
        assertThat(role.get("rolbypassrls")).isEqualTo(false);
        assertThat(owner.queryForObject("select count(*) from pg_tables where schemaname='public' and tableowner=?",
            Integer.class,RUNTIME_ROLE)).isZero();
        assertThat(runtime.queryForObject("select current_user",String.class)).isEqualTo(RUNTIME_ROLE);
    }

    @Test void forcedRlsHidesRowsAcrossTenants(){
        for(String table:List.of("dispute_case","confirmed_difference","case_allocation","carrier_decision",
            "refund_entry","claim_registration","legacy_case_mapping","dispute_event","claim_binding")){
            var row=owner.queryForMap("select relrowsecurity,relforcerowsecurity from pg_class where oid=?::regclass",table);
            assertThat(row.get("relrowsecurity")).as(table).isEqualTo(true);
            assertThat(row.get("relforcerowsecurity")).as(table).isEqualTo(true);
        }
        assertThat(owner.queryForMap("select relrowsecurity from pg_class where oid='binding_work'::regclass")
            .get("relrowsecurity")).isEqualTo(false);

        String space="org:rls-"+UUID.randomUUID().toString().substring(0,6);
        String other="org:other-"+UUID.randomUUID().toString().substring(0,6);
        UUID id=UUID.randomUUID();
        owner.update("""
            insert into dispute_case(id,status,space,case_source,currency,claim_amount,title,created_by)
            values(?, 'DRAFT',?, 'RELATION','CNY',10.00,'隔离测试','tester')
            """,id,space);
        assertThat(count(runtime,space,"select count(*) from dispute_case where space=?",space)).isEqualTo(1);
        assertThat(count(runtime,other,"select count(*) from dispute_case where space=?",space)).isZero();
    }

    @Test void confirmedFactsCannotBeRewrittenOrDeleted(){
        String space="org:fact-"+UUID.randomUUID().toString().substring(0,6);
        UUID difference=UUID.randomUUID();
        owner.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,reason,
             charge_revision_no,fee_code,original_amount,statement_number,external_line_id,tracking_normalized,
             identity_status,source_version,origin)
            values(?,?,?,'DUPLICATE','CNY',10.00,'测试确认',1,'BASE',20.00,'ST-1','L-1','CN-1','CONFIRMED',3,'RUNTIME')
            """,difference,space,UUID.randomUUID());
        assertThatThrownBy(()->withTenant(space,()->
            runtime.update("update confirmed_difference set confirmed_amount=11.00 where id=?",difference)))
            .hasMessageContaining("不可改写");
        assertThatThrownBy(()->withTenant(space,()->
            runtime.update("delete from confirmed_difference where id=?",difference)))
            .hasMessageContaining("不可改写");
        assertThat(count(runtime,space,"select count(*) from confirmed_difference where id=?",difference)).isEqualTo(1);
    }

    @Test void recoveryBalanceOnlyCoversSentLegacyCases(){
        String space="org:view-"+UUID.randomUUID().toString().substring(0,6);
        UUID sent=UUID.randomUUID();
        owner.update("""
            insert into dispute_case(id,status,space,case_source,requested_amount,requested_currency,run_id,tracking_id)
            values(?, 'DISPUTE_SENT',?, 'LEGACY',80.00,'CNY',?,?)
            """,sent,space,UUID.randomUUID(),"CN-V1");
        owner.update("""
            insert into dispute_case(id,status,space,case_source,requested_amount,requested_currency)
            values(?, 'PENDING_REVIEW',?, 'LEGACY',50.00,'CNY')
            """,UUID.randomUUID(),space);
        var rows=withTenant(space,()->runtime.queryForList(
            "select id,requested,currency from recovery_balance where space=?",space));
        assertThat(rows).hasSize(1);
        assertThat((UUID)rows.getFirst().get("id")).isEqualTo(sent);
        assertThat((BigDecimal)rows.getFirst().get("requested")).isEqualByComparingTo("80.00");
        assertThat(rows.getFirst().get("currency")).isEqualTo("CNY");
    }

    @Test void snapshotColumnsExistForMigration(){
        assertThat(owner.queryForList("select column_name from information_schema.columns where table_name='confirmed_difference'",
            String.class)).contains("charge_revision_id","charge_revision_no","fee_code","original_amount",
            "statement_number","external_line_id","shipment_id","tracking_normalized","identity_status",
            "source_version","snapshot_hash","source_unresolved","origin","migration_batch");
        assertThat(owner.queryForList("select column_name from information_schema.columns where table_name='dispute_case'",
            String.class)).contains("requested_amount","requested_currency","evidence_digest","origin","migration_batch");
    }

    private static int count(JdbcTemplate template,String space,String sql,Object... args){
        return withTenant(space,()->template.queryForObject(sql,Integer.class,args));
    }
    /** 运行角色显式设置 RLS 变量：与生产一致，不靠连接池默认值。 */
    private static <T> T withTenant(String space,java.util.function.Supplier<T> work){
        var source=(javax.sql.DataSource)java.util.Objects.requireNonNull(runtime.getDataSource());
        var transaction=new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        return transaction.execute(status->{
            runtime.queryForObject("select set_config('audit.tenant',?,true),set_config('audit.actor','tester',true)",
                (rs,index)->rs.getString(1),space);
            return work.get();
        });
    }
}
