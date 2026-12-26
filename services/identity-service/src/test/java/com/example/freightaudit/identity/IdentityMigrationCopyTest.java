package com.example.freightaudit.identity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-03-B / 03-01、03-08 预演：隔离复制旧身份目录并逐项对账。
 * 源库按 V1/V2/V3/V10/V50 的身份子集建表；目标库用 identity 独立 Flyway V1。
 * 只复制身份表与撤权水位，不复制任何业务表；密码哈希原串迁移，不重置。
 */
class IdentityMigrationCopyTest {
    static PostgreSQLContainer<?> pg;
    static JdbcTemplate source;
    static JdbcTemplate target;
    static String targetUrl;
    static {
        System.setProperty("audit.testcontainers","true");
    }
    record Table(String name,String columns,String order){}
    static final List<Table> TABLES=List.of(
        new Table("app_user","username,password_hash,role,enabled,space","username"),
        new Table("organization","space,name,created_by,created_at","space"),
        new Table("membership","space,username,role","space,username"),
        new Table("invitation","digest,space,recipient,role,expires_at,used_at","digest"),
        new Table("identity_revocation_epoch","actor,epoch,fingerprint,updated_at","actor"));

    @BeforeAll static void start() throws Exception {
        pg=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("identity_copy_admin");pg.start();
        JdbcTemplate admin=template(pg.getJdbcUrl());
        admin.execute("create database identity_source");
        admin.execute("create database identity_target");
        String sourceUrl=pg.getJdbcUrl().replace("/identity_copy_admin","/identity_source");
        targetUrl=pg.getJdbcUrl().replace("/identity_copy_admin","/identity_target");
        source=template(sourceUrl);
        source.execute("""
            create table app_user(username varchar(80) primary key,password_hash text not null,role varchar(20) not null,
             enabled boolean not null default true,space varchar(100) not null default 'team');
            create table organization(space varchar(100) primary key,name varchar(80) not null,
             created_by varchar(80) not null references app_user(username),created_at timestamptz not null default now());
            create table membership(space varchar(100) references organization(space),username varchar(80) references app_user(username),
             role varchar(20) not null check(role in ('MANAGER','LOGISTICS','REVIEWER','CASHIER','VIEWER')),primary key(space,username));
            create table invitation(digest char(64) primary key,space varchar(100) not null references organization(space),
             recipient varchar(80) not null references app_user(username),
             role varchar(20) not null check(role in ('LOGISTICS','REVIEWER','CASHIER','VIEWER')),
             expires_at timestamptz not null,used_at timestamptz);
            create table identity_revocation_epoch(actor varchar(80) primary key,epoch bigint not null check(epoch>=1),
             fingerprint char(64) not null,updated_at timestamptz not null default now());
            """);
        Flyway.configure().dataSource(targetUrl,pg.getUsername(),pg.getPassword())
            .locations("classpath:db/migration").load().migrate();
        target=template(targetUrl);
        seedSource();
        for(Table table:TABLES)copy(new Template(source),new Template(target),table);
    }
    @AfterAll static void stop(){if(pg!=null)pg.stop();}

    @Test void identityRowsCopyOneToOneWithoutResettingPasswords(){
        for(Table table:TABLES){
            assertEquals(count(source,table.name()),count(target,table.name()),table.name()+" 行数");
            assertEquals(digest(source,table),digest(target,table),table.name()+" 内容摘要");
        }
        String sourceHash=source.queryForObject("select password_hash from app_user where username='alice'",String.class);
        String targetHash=target.queryForObject("select password_hash from app_user where username='alice'",String.class);
        assertEquals(sourceHash,targetHash,"密码哈希必须原串复制");
        assertTrue(new BCryptPasswordEncoder().matches("Passw0rd!",targetHash),"旧密码必须仍可校验");
        assertEquals(0,target.queryForObject("select count(*) from app_user where password_hash !~ '^\\$2[aby]\\$'",Integer.class),
            "目标库密码哈希格式必须保持 BCrypt");
    }

    @Test void reconciledDistributionsAndInvitationGroupsMatch(){
        assertDistribution("select enabled,count(*) as total from app_user group by enabled order by 1");
        assertDistribution("select role,count(*) as total from app_user group by role order by 1");
        assertDistribution("select role,count(*) as total from membership group by role order by 1");
        for(JdbcTemplate db:List.of(source,target)){
            assertEquals(0,db.queryForObject("select count(*) from app_user where space<>'user:'||username and space<>'team'",Integer.class),
                "个人空间必须为 user:<name>");
            assertEquals(0,db.queryForObject("select count(*) from membership m left join app_user u on u.username=m.username "
                +"left join organization o on o.space=m.space where u.username is null or o.space is null",Integer.class),
                "成员不得有孤儿");
            assertEquals(0,db.queryForObject("select count(*) from organization o left join app_user u on u.username=o.created_by "
                +"where u.username is null",Integer.class),"企业创建者不得为孤儿");
        }
        assertDistribution("""
            select case when used_at is not null then 'USED'
                        when expires_at<=now() then 'EXPIRED' else 'UNUSED' end as state,count(*) as total
            from invitation group by 1 order by 1""");
        assertEquals(5L,source.queryForObject("select epoch from identity_revocation_epoch where actor='alice'",Long.class));
        assertEquals(5L,target.queryForObject("select epoch from identity_revocation_epoch where actor='alice'",Long.class),
            "撤权水位必须延续，不回退为 0");
    }

    @Test void targetKeepsOnlyIdentityOwnedTablesAndLocalAudit(){
        assertEquals(0,target.queryForObject("select count(*) from pg_tables where schemaname='public' "
            +"and tablename in ('dataset','audit_run','dispute_case','extraction','tariff_candidate','source_document')",Integer.class),
            "identity 库不得出现业务表");
        assertEquals(0,target.queryForObject("select count(*) from audit_event",Integer.class));
        inTenant("alice","org:copy",()->{
            target.update("insert into audit_event(actor,action,resource_id,detail,space) values('alice','JOIN_ORG','org:copy','{}','org:copy')");
            return null;
        });
        assertEquals(1,inTenant("alice","org:copy",()->target.queryForObject("select count(*) from audit_event",Integer.class)),
            "identity 本地审计随复制后的身份库可写");
    }

    static void seedSource(){
        String hash=new BCryptPasswordEncoder().encode("Passw0rd!");
        source.update("insert into app_user(username,password_hash,role,enabled,space) values('alice',?,'OWNER',true,'user:alice')",hash);
        source.update("insert into app_user(username,password_hash,role,enabled,space) values('bob',?,'VIEWER',true,'user:bob')",hash);
        source.update("insert into app_user(username,password_hash,role,enabled,space) values('admin',?,'ADMIN',true,'team')",hash);
        source.update("insert into app_user(username,password_hash,role,enabled,space) values('stale',?,'OWNER',false,'user:stale')",hash);
        source.update("insert into organization(space,name,created_by) values('org:copy','复制企业','alice')");
        source.update("insert into membership(space,username,role) values('org:copy','alice','MANAGER')");
        source.update("insert into membership(space,username,role) values('org:copy','bob','LOGISTICS')");
        source.update("insert into invitation(digest,space,recipient,role,expires_at,used_at) values(?,?,?,'VIEWER',now()+interval '24 hours',null)",
            "a".repeat(64),"org:copy","stale");
        source.update("insert into invitation(digest,space,recipient,role,expires_at,used_at) values(?,?,?,'REVIEWER',now()+interval '24 hours',now())",
            "b".repeat(64),"org:copy","bob");
        source.update("insert into invitation(digest,space,recipient,role,expires_at,used_at) values(?,?,?,'CASHIER',now()-interval '24 hours',null)",
            "c".repeat(64),"org:copy","bob");
        source.update("insert into identity_revocation_epoch(actor,epoch,fingerprint) values('alice',5,?)","d".repeat(64));
    }

    static void copy(Template from,Template to,Table table){
        String[] columns=table.columns().split(",");
        String placeholders=String.join(",",Collections.nCopies(columns.length,"?"));
        var rows=from.jdbc().queryForList("select "+table.columns()+" from "+table.name()+" order by "+table.order());
        for(var row:rows){
            Object[] values=Arrays.stream(columns).map(column->row.get(column.trim())).toArray();
            to.jdbc().update("insert into "+table.name()+"("+table.columns()+") values("+placeholders+")",values);
        }
    }
    record Template(JdbcTemplate jdbc){}
    static int count(JdbcTemplate db,String table){
        return db.queryForObject("select count(*) from "+table,Integer.class);
    }
    static String digest(JdbcTemplate db,Table table){
        return db.queryForObject("select md5(coalesce(string_agg(x::text,'|' order by "+table.order()+"),'')) "
            +"from (select "+table.columns()+" from "+table.name()+") x",String.class);
    }
    void assertDistribution(String sql){
        assertEquals(source.queryForList(sql),target.queryForList(sql),"分布不一致："+sql);
    }
    static <T> T inTenant(String actor,String tenant,java.util.function.Supplier<T> action){
        var tx=new TransactionTemplate(new DataSourceTransactionManager(target.getDataSource()));
        return tx.execute(status->{
            target.queryForList("select set_config('audit.actor',?,true)",actor);
            target.queryForList("select set_config('audit.tenant',?,true)",tenant);
            return action.get();
        });
    }
    static JdbcTemplate template(String url){
        return new JdbcTemplate(new DriverManagerDataSource(url,pg.getUsername(),pg.getPassword()));
    }
}
