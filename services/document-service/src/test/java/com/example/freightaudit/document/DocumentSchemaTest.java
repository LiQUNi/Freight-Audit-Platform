package com.example.freightaudit.document;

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
 * V3-02-A：document 独立 Flyway 历史、RLS/不可变事实与运行账号隔离。
 * fresh 库从 V1 起迁移，不复制旧 V1～V49；运行账号非 superuser、非 BYPASSRLS、非表 owner。
 */
class DocumentSchemaTest {
    static PostgreSQLContainer<?> pg;
    static JdbcTemplate owner;
    static JdbcTemplate runtime;
    static DataSource runtimeSource;
    static String runtimeRole="document_v3_02_runtime";

    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02");pg.start();
        Flyway.configure().dataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()).locations("classpath:db/migration").load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword()));
        String password=UUID.randomUUID().toString();
        owner.execute("create role "+runtimeRole+" login password '"+password+"' nosuperuser nobypassrls");
        owner.execute("grant usage on schema public to "+runtimeRole);
        owner.execute("grant select,insert,update,delete on all tables in schema public to "+runtimeRole);
        owner.execute("grant usage,select on all sequences in schema public to "+runtimeRole);
        owner.execute("grant execute on all functions in schema public to "+runtimeRole);
        runtimeSource=new DriverManagerDataSource(pg.getJdbcUrl(),runtimeRole,password);
        runtime=new JdbcTemplate(runtimeSource);
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}

    @Test void freshSchemaCarriesDocumentTablesAndForcedRls(){
        var tables=List.of("extraction","tariff_candidate","tariff_candidate_page","tariff_candidate_block","source_document",
            "document_task","document_task_image","tariff_rate_attachment","tariff_rate_row","bill_candidate",
            "audit_event","document_outbox","document_inbox","audit_quota_day");
        for(String table:tables){
            var row=owner.queryForMap("select relrowsecurity,relforcerowsecurity from pg_class where oid=?::regclass",table);
            assertEquals(Boolean.TRUE,row.get("relrowsecurity"),table+" 未启用 RLS");
            // 02-C：document_outbox 是跨空间发布队列，发布器（security definer）需要读取全部待发事件；
            // 取消 FORCE 只让维护 owner 跨空间读取，runtime 直连仍受租户策略约束。
            assertEquals(!"document_outbox".equals(table),row.get("relforcerowsecurity"),table+" 强制 RLS 状态改变");
        }
        assertEquals(1,owner.queryForObject("select count(*) from pg_proc where proname='document_queue'",Integer.class));
        assertEquals(1,owner.queryForObject("select count(*) from pg_proc where proname='document_handoff_queue'",Integer.class));
        assertEquals(0,owner.queryForObject("select count(*) from pg_constraint c join pg_class t on t.oid=c.conrelid "
            +"where c.contype='f' and t.relname in ('bill_candidate','document_task') "
            +"and confrelid::regclass::text in ('charge_revision','parcel_shipment','tariff_version')",Integer.class),
            "document 库不得保留跨域外键");
    }

    @Test void runtimeRoleIsIsolatedFromOwnershipAndSuperuser(){
        var role=owner.queryForMap("select rolsuper,rolbypassrls from pg_roles where rolname=?",runtimeRole);
        assertEquals(Boolean.FALSE,role.get("rolsuper"));
        assertEquals(Boolean.FALSE,role.get("rolbypassrls"));
        assertEquals(0,owner.queryForObject("select count(*) from pg_tables where schemaname='public' and tableowner=?",Integer.class,runtimeRole),
            "运行账号不得拥有业务表");
        assertEquals(runtimeRole,runtime.queryForObject("select current_user",String.class));
    }

    @Test void publisherReadsCrossSpaceQueueButRuntimeStaysTenantBound(){
        String space="org:outbox-"+UUID.randomUUID();
        UUID event=UUID.randomUUID();
        inTenant(space,owner.getDataSource(),()->{
            owner.update("""
                insert into document_outbox(event_id,space,event_type,aggregate_id,aggregate_version,payload)
                values(?,?,'ExtractionReady',?,1,'{}'::jsonb)
                """,event,space,UUID.randomUUID());
            return null;
        });
        assertEquals(0,runtime.queryForObject("select count(*) from document_outbox where event_id=?",Integer.class,event),
            "runtime 直连仍只看到本空间行");
        assertEquals(1,runtime.queryForObject("select count(*) from document_outbox_pending(10)",Integer.class),
            "发布器 definer 函数必须能跨空间读取待发事件");
        assertEquals(Boolean.TRUE,runtime.queryForObject("select document_outbox_delivered(?)",Boolean.class,event));
        assertEquals(0,runtime.queryForObject("select count(*) from document_outbox_pending(10)",Integer.class));
    }

    @Test void originalsAndParsedFactsAreImmutable(){
        String space="org:schema-"+UUID.randomUUID();
        UUID source=UUID.randomUUID();
        inTenant(space,owner.getDataSource(),()->{
            owner.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content)"
                +" values(?,?,'CONTRACT',repeat('a',64),'application/pdf','c.pdf',4,'alice',decode('25504446','hex'))",source,space);
            return null;
        });
        inTenant(space,owner.getDataSource(),()->{
            assertThrows(Exception.class,()->owner.update("update source_document set media_type='text/plain' where id=?",source),
                "原件不可覆盖");
            return null;
        });
        inTenant(space,owner.getDataSource(),()->{
            assertThrows(Exception.class,()->owner.update("delete from source_document where id=?",source),"原件不可删除");
            return null;
        });
        UUID candidate=UUID.randomUUID();
        inTenant(space,owner.getDataSource(),()->{
            owner.update("insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,parse_status)"
                +" values(?,?,'alice',repeat('b',64),'','{}'::jsonb,'manual','source-1','READY')",candidate,space);
            return null;
        });
        inTenant(space,owner.getDataSource(),()->{
            assertThrows(Exception.class,()->owner.update("update tariff_candidate set parse_status='FAILED' where id=?",candidate),
                "解析事实不可改写");
            return null;
        });
    }

    @Test void tenantBoundaryHidesOtherSpaces(){
        String first="org:queue-a",second="org:queue-b";
        UUID taskA=queueTask(first),taskB=queueTask(second);
        assertEquals(1,intFor(first,"select count(*) from document_task where space=?",first));
        assertEquals(0,intFor(first,"select count(*) from document_task where space=?",second));
        assertEquals(0,intFor(first,"select count(*) from source_document where space=?",second));
        assertEquals(1,intFor(second,"select count(*) from document_task where id=?",taskB));
        assertEquals(0,intFor(second,"select count(*) from document_task where id=?",taskA));
    }

    @Test void workerQueueAndCancellationStayConsistent(){
        String space="org:state";
        UUID task=queueTask(space);
        assertEquals(1,owner.queryForObject("select count(*) from document_queue() where id=?",Integer.class,task),
            "系统队列按 created_at 暴露排队任务");
        inTenant(space,runtimeSource,()->{
            assertEquals(Boolean.TRUE,runtime.queryForObject("select cancel_document_task(?,'AUTHORIZATION_REVOKED')",Boolean.class,task),
                "撤权任务可由系统函数终止");
            assertEquals("CANCELLED",runtime.queryForObject("select status from document_task where id=?",String.class,task));
            return null;
        });
        inTenant(space,runtimeSource,()->{
            assertThrows(Exception.class,()->runtime.update("update document_task set status='QUEUED' where id=?",task),
                "已结束任务不可回到排队");
            return null;
        });
        assertEquals("CANCELLED",owner.queryForObject("select status from document_task where id=?",String.class,task));
        assertEquals(0,owner.queryForObject("select count(*) from document_task where id=? and status='QUEUED'",Integer.class,task));
        assertEquals(0,owner.queryForObject("select recover_document_tasks(false)",Integer.class));
    }

    static UUID queueTask(String space){
        UUID source=UUID.randomUUID(),task=UUID.randomUUID();
        String sha=String.format("%064x",task.hashCode()&0x7fffffff);
        inTenant(space,owner.getDataSource(),()->{
            owner.update("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content)"
                +" values(?,?,'CONTRACT',?,'application/pdf','c.pdf',1,'alice',decode('00','hex'))",source,space,sha);
            owner.update("insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,"
                +"created_by,created_role,context) values(?,?,'CONTRACT_PDF',?,'c.pdf','application/pdf',1,?,"
                +"'alice','OWNER','{}'::jsonb)",task,space,sha,source);
            return null;
        });
        return task;
    }
    static <T> T inTenant(String space,DataSource source,Supplier<T> action){
        var template=new JdbcTemplate(source);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        return tx.execute(status->{
            template.queryForList("select set_config('audit.tenant',?,true) as tenant",space);
            template.queryForList("select set_config('audit.actor','schema-test',true) as actor");
            return action.get();
        });
    }
    static int intFor(String space,String sql,Object... args){
        return inTenant(space,runtimeSource,()->runtime.queryForObject(sql,Integer.class,args));
    }
}
