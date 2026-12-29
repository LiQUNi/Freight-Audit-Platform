package com.example.freightaudit.identity;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.identity.authority.IdentityAuthority;
import com.example.freightaudit.identity.authority.mapper.IdentityAuthorityMapper;
import com.example.freightaudit.identity.directory.IdentityDirectory;
import com.example.freightaudit.identity.directory.mapper.IdentityDirectoryMapper;
import com.example.freightaudit.identity.security.EnvelopeVerifier;
import com.example.freightaudit.identity.security.IdentityApiException;
import com.example.freightaudit.identity.security.MyBatisPersistenceConfiguration;
import com.example.freightaudit.identity.security.mapper.TenantContextMapper;
import com.example.freightaudit.identity.web.mapper.IdentityIdempotencyMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.*;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * P2-B / P2-02：identity 三个 Mapper 迁 MyBatis 后，在真实 PG + 非 owner 运行账号（RLS 生效）
 * 下与迁移前 JDBC oracle 逐项等价：登录/空间/角色/成员/平台管理/注册/建企业/邀请/接受/移除/
 * 平台启停/幂等键冲突与事务回滚；显式 audit.actor/audit.tenant 绑定与 security definer 语义保持。
 */
class IdentityQueryMigrationTest {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("identity_p2b_query");
    static final String RUNTIME_ROLE="identity_p2b_runtime";
    static final String RUNTIME_PASSWORD="p2b-only";
    static final String SECRET="test-secret-0123456789abcdef";
    static final String PASSWORD="password123";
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
    TransactionTemplate tx;
    TenantContextMapper context;
    IdentityAuthorityMapper authorityMapper;
    IdentityDirectoryMapper directoryMapper;
    IdentityIdempotencyMapper idempotencyMapper;
    IdentityAuthority authority;
    IdentityDirectory directory;
    Oracle oracle;

    @BeforeEach void open() throws Exception {
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        admin.execute("truncate table audit_event,identity_idempotency,identity_revocation_epoch,invitation,membership,organization,app_user restart identity cascade");
        var config=new HikariConfig();
        config.setJdbcUrl(PG.getJdbcUrl());config.setUsername(RUNTIME_ROLE);config.setPassword(RUNTIME_PASSWORD);
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);
        raw=new HikariDataSource(config);
        jdbc=new JdbcTemplate(raw);
        tx=new TransactionTemplate(new DataSourceTransactionManager(raw));
        var template=new SqlSessionTemplate(MyBatisPersistenceConfiguration.sessionFactory(raw));
        context=template.getMapper(TenantContextMapper.class);
        authorityMapper=template.getMapper(IdentityAuthorityMapper.class);
        directoryMapper=template.getMapper(IdentityDirectoryMapper.class);
        idempotencyMapper=template.getMapper(IdentityIdempotencyMapper.class);
        var verifier=new EnvelopeVerifier(SECRET,"legacy-host,document,audit,dispute,gateway");
        authority=new IdentityAuthority(authorityMapper,verifier);
        directory=new IdentityDirectory(tx,authority,directoryMapper,context);
        oracle=new Oracle(jdbc,tx);
    }
    @AfterEach void close(){if(raw!=null)raw.close();}

    record Seed(String org1,String org2) {}
    Seed seed(){
        String org1="org:one-"+UUID.randomUUID().toString().substring(0,8);
        String org2="org:two-"+UUID.randomUUID().toString().substring(0,8);
        var encoder=new BCryptPasswordEncoder();
        String hash=encoder.encode(PASSWORD);
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","alice",hash,"ADMIN",true,"team");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","bob",hash,"OWNER",true,"user:bob");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","carol",hash,"OWNER",true,"user:carol");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","dave",hash,"OWNER",true,"user:dave");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","frank",hash,"OWNER",true,"user:frank");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","erin",hash,"OWNER",false,"user:erin");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","teamuser",hash,"OWNER",true,"team");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","team1",hash,"VIEWER",true,"team");
        admin.update("insert into app_user(username,password_hash,role,enabled,space) values(?,?,?,?,?)","team2",hash,"VIEWER",true,"team");
        admin.update("insert into organization(space,name,created_by,created_at) values(?,?,?,now()-interval '2 seconds')",org1,"Org One","bob");
        admin.update("insert into organization(space,name,created_by,created_at) values(?,?,?,now()-interval '1 seconds')",org2,"Org Two","carol");
        admin.update("insert into membership(space,username,role) values(?,?,?)",org1,"bob","MANAGER");
        admin.update("insert into membership(space,username,role) values(?,?,?)",org1,"carol","REVIEWER");
        admin.update("insert into membership(space,username,role) values(?,?,?)",org2,"carol","MANAGER");
        admin.update("insert into membership(space,username,role) values(?,?,?)",org2,"bob","LOGISTICS");
        admin.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)","bob","SEED","x","{\"a\":1}",org1);
        admin.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)","carol","SEED","y","{}",org2);
        return new Seed(org1,org2);
    }

    @Test void mapperReadsMatchJdbcUnderRuntimeRoleAndRls(){
        Seed s=seed();
        Map<String,Object> bound=tx.execute(status->{
            context.bindActor("bob");context.bindTenant(s.org1);
            assertEquals(Json.write(jdbc.queryForList("select role,enabled from audit_login(?)","bob")),
                Json.write(List.of(authorityMapper.login("bob"))));
            assertEquals(Json.write(jdbc.queryForList("select password_hash,role,enabled from audit_login(?)","bob")),
                Json.write(List.of(directoryMapper.login("bob"))));
            assertNull(authorityMapper.login("nobody"));
            assertNull(directoryMapper.login("nobody"));
            assertFalse((Boolean)authorityMapper.login("erin").get("enabled"));
            assertEquals(jdbc.queryForList("select space from audit_identity_space(?,null,null)",String.class,"bob"),
                authorityMapper.identitySpaces("bob",null,null));
            assertEquals(List.of(s.org1),authorityMapper.identitySpaces("bob",s.org1,"MANAGER"));
            assertTrue(authorityMapper.identitySpaces("bob",s.org1,"REVIEWER").isEmpty());
            assertEquals(jdbc.queryForObject("select audit_member_role(?,?) as role",String.class,"bob",s.org1),
                authorityMapper.memberRole("bob",s.org1));
            assertNull(authorityMapper.memberRole("dave",s.org1));
            assertNull(authorityMapper.memberRole("erin",s.org1));
            var expectedMemberships=jdbc.queryForList("select o.name,m.role,m.space from membership m join organization o using(space) where m.username=? order by o.created_at","bob");
            assertEquals(Json.write(expectedMemberships),Json.write(directoryMapper.memberships("bob")));
            assertEquals(Json.write(jdbc.queryForList("select username,role from membership where space=? order by username",s.org1)),
                Json.write(directoryMapper.members(s.org1)));
            assertEquals(jdbc.queryForList("select username,role,enabled from app_user order by username"),
                directoryMapper.appUsers());
            assertEquals(jdbc.queryForList("select space from app_user where username=?",String.class,"bob"),
                directoryMapper.userSpaces("bob"));
            assertNull(authorityMapper.memberRole("alice",s.org1));
            assertEquals("ADMIN",authorityMapper.login("alice").get("role"));
            assertTrue(directoryMapper.platformAdmin("alice"));
            assertFalse(directoryMapper.platformAdmin("bob"));
            assertEquals(jdbc.queryForObject("select audit_account_invitable(?,?)",Boolean.class,"dave",s.org1),
                directoryMapper.accountInvitable("dave",s.org1));
            assertEquals(jdbc.queryForObject("select audit_account_invitable(?,?)",Boolean.class,"bob",s.org1),
                directoryMapper.accountInvitable("bob",s.org1));
            assertEquals(jdbc.queryForObject("select audit_account_invitable(?,?)",Boolean.class,"erin",s.org1),
                directoryMapper.accountInvitable("erin",s.org1));
            assertNull(idempotencyMapper.find("missing-key"));
            idempotencyMapper.insert("k-read","a".repeat(64),"{\"ok\":true}");
            var expectedIdem=jdbc.queryForList("select request_digest,response::text as response from identity_idempotency where idem_key=?","k-read");
            assertEquals(Json.write(expectedIdem),Json.write(List.of(idempotencyMapper.find("k-read"))));
            return Map.of();
        });
        // RLS：同一运行账号换 actor 后只能看到自身；经理仅能看本企业成员
        tx.executeWithoutResult(status->{
            context.bindActor("carol");context.bindTenant(s.org1);
            var visible=directoryMapper.memberships("bob");
            assertEquals(1,visible.size(),"RLS 只允许本人行或自己担任经理的空间");
            assertEquals(s.org2,visible.getFirst().get("space"),"org1 非 carol 经理空间的行必须被 RLS 过滤");
            assertEquals(1,directoryMapper.members(s.org1).size(),"REVIEWER 只能看到自己的成员行");
            assertEquals("carol",directoryMapper.members(s.org1).getFirst().get("username"));
            assertEquals(1,directoryMapper.appUsers().size(),"非平台管理员只能看到自己");
            assertFalse(directoryMapper.platformAdmin("bob"));
            assertEquals(Boolean.FALSE,directoryMapper.accountInvitable("dave",s.org1));
            assertEquals("REVIEWER",authorityMapper.memberRole("carol",s.org1));
        });
        tx.executeWithoutResult(status->{
            context.bindActor("alice");context.bindTenant(s.org1);
            assertTrue(directoryMapper.platformAdmin("alice"));
            assertEquals(9,directoryMapper.appUsers().size());
            assertEquals(List.of("user:bob"),directoryMapper.userSpaces("bob"),"平台管理员可见账号空间");
        });
    }

    @Test void authenticateAndResolveSpaceMatchJdbc(){
        Seed s=seed();
        Map<String,Object> auth=directory.authenticate("bob",PASSWORD);
        Map<String,Object> expectedAuth=oracle.authenticate("bob",PASSWORD);
        assertEquals(expectedAuth.get("decision"),auth.get("decision"));
        assertEquals(Json.write(expectedAuth.get("spaces")),Json.write(auth.get("spaces")));
        assertEquals(expectedAuth.get("platformRole"),auth.get("platformRole"));
        assertEquals(expectedAuth.get("enabled"),auth.get("enabled"));
        assertEquals("BAD_CREDENTIALS",directory.authenticate("bob","wrong-password").get("reasonCode"));
        assertEquals("BAD_CREDENTIALS",directory.authenticate("nobody",PASSWORD).get("reasonCode"));
        assertEquals("ACCOUNT_DISABLED",directory.authenticate("erin",PASSWORD).get("reasonCode"));
        for(var args:List.of(new String[]{"bob","ORGANIZATION",s.org1,"MANAGER"},
                new String[]{"bob","ORGANIZATION",s.org2,"LOGISTICS"},
                new String[]{"bob","ORGANIZATION",s.org1,null},
                new String[]{"bob","PERSONAL","user:bob",null},
                new String[]{"bob","PERSONAL","",null})){
            var actual=directory.resolveSpace(args[0],args[1],args[2],args[3]);
            var expected=oracle.resolveSpace(args[0],args[1],args[2],args[3]);
            assertEquals(expected.get("decision"),actual.get("decision"),Arrays.toString(args));
            assertEquals(Json.write(expected.get("space")),Json.write(actual.get("space")));
            assertEquals(expected.get("organizationRole"),actual.get("organizationRole"));
            assertEquals(expected.get("platformRole"),actual.get("platformRole"));
        }
        assertEquals("SPACE_MISMATCH",assertThrows(IdentityApiException.class,
            ()->directory.resolveSpace("bob","ORGANIZATION",s.org1,"REVIEWER")).code());
        assertEquals("SPACE_MISMATCH",assertThrows(IdentityApiException.class,
            ()->directory.resolveSpace("bob","PERSONAL","user:carol",null)).code());
        assertEquals("ACCOUNT_DISABLED",assertThrows(IdentityApiException.class,
            ()->directory.resolveSpace("erin","PERSONAL","user:erin",null)).code());
    }

    @Test void directoryWritesMatchJdbcOracleAndKeepAtomicity(){
        Seed s=seed();
        // 注册：mapper 路径 vs oracle 路径
        var registered=directory.register("newuser1","newuser1",PASSWORD);
        var expectedRegistered=oracle.register("newuser2","newuser2",PASSWORD);
        assertEquals("ALLOW",registered.get("decision"));
        assertEquals("ALLOW",expectedRegistered.get("decision"));
        assertEquals("user:newuser1",registered.get("space"));
        assertEquals("user:newuser2",expectedRegistered.get("space"));
        assertThrows(IdentityApiException.class,()->directory.register("newuser1","newuser1",PASSWORD));
        for(String user:List.of("newuser1","newuser2")){
            var row=admin.queryForMap("select role,enabled,space from app_user where username=?",user);
            assertEquals("OWNER",row.get("role"));assertEquals(true,row.get("enabled"));assertEquals("user:"+user,row.get("space"));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='REGISTER' and resource_id=?",
                Integer.class,"user:"+user,user));
        }
        // 建企业：名称 strip、首个 MANAGER、事件
        String orgA=String.valueOf(directory.createOrganization("bob"," Acme ").get("space"));
        String orgB=String.valueOf(oracle.createOrganization("carol"," Acme ").get("space"));
        assertTrue(orgA.startsWith("org:")&&orgB.startsWith("org:"));
        for(String[] pair:List.of(new String[]{orgA,"bob"},new String[]{orgB,"carol"})){
            assertEquals("Acme",admin.queryForObject("select name from organization where space=?",String.class,pair[0]));
            assertEquals("MANAGER",admin.queryForObject("select role from membership where space=? and username=?",String.class,pair[0],pair[1]));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='CREATE_ORG'",Integer.class,pair[0]));
        }
        // 邀请：仅 MANAGER 且受邀人可加入；只存摘要
        var invited=directory.invite("bob",orgA,"dave","REVIEWER");
        var expectedInvited=oracle.invite("carol",orgB,"frank","CASHIER");
        String code=String.valueOf(invited.get("code"));
        String expectedCode=String.valueOf(expectedInvited.get("code"));
        assertEquals(86400,invited.get("expiresInSeconds"));
        assertEquals(86400,expectedInvited.get("expiresInSeconds"));
        assertEquals(36,code.length());
        assertEquals(1,admin.queryForObject("select count(*) from invitation where space=? and recipient='dave' and role='REVIEWER' and digest=? and used_at is null and expires_at>now()+interval '23 hours'",
            Integer.class,orgA,EnvelopeVerifier.sha256(code.getBytes(UTF_8))));
        assertEquals(1,admin.queryForObject("select count(*) from invitation where space=? and recipient='frank' and role='CASHIER' and digest=?",
            Integer.class,orgB,EnvelopeVerifier.sha256(expectedCode.getBytes(UTF_8))));
        assertEquals("ACTION_REVOKED",assertThrows(IdentityApiException.class,
            ()->directory.invite("carol",s.org1,"dave","REVIEWER")).code());
        assertThrows(IdentityApiException.class,()->directory.invite("bob",orgA,"bob","REVIEWER"));
        assertThrows(IdentityApiException.class,()->directory.invite("bob",orgA,"erin","REVIEWER"));
        // 接受邀请：成员/邀请/事件/撤权序号同事务；二次使用拒绝
        long epochBefore=admin.queryForObject("select coalesce((select epoch from identity_revocation_epoch where actor='dave'),0)",Long.class);
        var accepted=directory.acceptInvitation("dave",code);
        assertEquals(orgA,accepted.get("space"));
        assertEquals("REVIEWER",admin.queryForObject("select role from membership where space=? and username='dave'",String.class,orgA));
        assertNotNull(admin.queryForObject("select used_at from invitation where digest=?",java.sql.Timestamp.class,EnvelopeVerifier.sha256(code.getBytes(UTF_8))));
        assertEquals(1,admin.queryForObject("select count(*) from audit_event where space=? and action='JOIN_ORG' and resource_id=?",Integer.class,orgA,orgA));
        assertTrue(admin.queryForObject("select epoch from identity_revocation_epoch where actor='dave'",Long.class)>epochBefore);
        assertEquals(orgB,oracle.acceptInvitation("frank",expectedCode).get("space"));
        assertThrows(IdentityApiException.class,()->directory.acceptInvitation("dave",code));
        assertThrows(IdentityApiException.class,()->directory.acceptInvitation("carol",code));
        assertThrows(IdentityApiException.class,()->directory.acceptInvitation("dave","   "));
        // 已加入冲突：事务回滚，邀请保持未使用且不写事件
        var inviteAgain=directory.invite("bob",orgA,"frank","LOGISTICS");
        String frankCode=String.valueOf(inviteAgain.get("code"));
        admin.update("insert into membership(space,username,role) values(?,?,?)",orgA,"frank","VIEWER");
        int eventsBefore=admin.queryForObject("select count(*) from audit_event where space=? and action='JOIN_ORG' and resource_id=?",Integer.class,orgA,orgA);
        var conflict=assertThrows(IdentityApiException.class,()->directory.acceptInvitation("frank",frankCode));
        assertEquals("VALIDATION_FAILED",conflict.code());
        assertNull(admin.queryForObject("select used_at from invitation where digest=?",java.sql.Timestamp.class,
            EnvelopeVerifier.sha256(frankCode.getBytes(UTF_8))),"失败事务必须回滚邀请消费");
        assertEquals(eventsBefore,admin.queryForObject("select count(*) from audit_event where space=? and action='JOIN_ORG' and resource_id=?",Integer.class,orgA,orgA));
        // 移除成员：不得移除 MANAGER；撤销成员与邀请、事件、序号同事务
        var removed=directory.removeMember("bob",orgA,"dave");
        assertEquals(true,removed.get("ok"));
        assertEquals(0,admin.queryForObject("select count(*) from membership where space=? and username='dave'",Integer.class,orgA));
        assertThrows(IdentityApiException.class,()->directory.removeMember("bob",orgA,"bob"));
        assertThrows(IdentityApiException.class,()->directory.removeMember("dave",orgA,"frank"));
        assertEquals(true,oracle.removeMember("carol",orgB,"frank").get("ok"));
    }

    @Test void platformUsersUpdateUserMatchOracle(){
        Seed s=seed();
        directory.register("newuser1","newuser1",PASSWORD);
        oracle.register("newuser2","newuser2",PASSWORD);
        var users=directory.users("alice");
        assertEquals(Json.write(oracle.users("alice")),Json.write(users));
        assertEquals("ACTION_REVOKED",assertThrows(IdentityApiException.class,()->directory.users("bob")).code());
        var updated=directory.updateUser("alice","team1",false,"REVIEWER");
        var expectedUpdated=oracle.updateUser("alice","team2",false,"REVIEWER");
        assertEquals(expectedUpdated.get("ok"),updated.get("ok"));
        for(String user:List.of("team1","team2")){
            var row=admin.queryForMap("select enabled,role from app_user where username=?",user);
            assertEquals(false,row.get("enabled"));assertEquals("REVIEWER",row.get("role"));
            assertEquals(1,admin.queryForObject("select count(*) from audit_event where action='USER_CHANGED' and resource_id=?",Integer.class,user));
            assertTrue(admin.queryForObject("select epoch from identity_revocation_epoch where actor=?",Long.class,user)>=1);
        }
        assertThrows(IdentityApiException.class,()->directory.updateUser("bob","team1",true,"VIEWER"));
        assertThrows(IdentityApiException.class,()->directory.updateUser("alice","nobody",true,"VIEWER"));
        assertThrows(IdentityApiException.class,()->directory.updateUser("alice","teamuser",true,"OWNER"));
        assertThrows(IdentityApiException.class,()->directory.updateUser("alice","newuser1",true,"VIEWER"),"个人空间账号不得降级");
        assertThrows(IdentityApiException.class,()->directory.updateUser("alice","alice",true,"VIEWER"));
        assertThrows(IdentityApiException.class,()->directory.updateUser("alice","team1",true,"ADMIN"));
    }

    @Test void authorityEpochAndIdempotencyConflictKeepSemantics(){
        Seed s=seed();
        long first=authority.epoch("bob","A");
        long same=authority.epoch("bob","A");
        long second=authority.epoch("bob","B");
        long sameSecond=authority.epoch("bob","B");
        assertEquals(1,first);assertEquals(1,same);assertEquals(2,second);assertEquals(2,sameSecond);
        long oracleFirst=oracle.epoch("carol","A");
        long oracleSame=oracle.epoch("carol","A");
        long oracleSecond=oracle.epoch("carol","B");
        assertEquals(oracleFirst,first);assertEquals(oracleSame,same);assertEquals(oracleSecond,second);
        assertEquals(EnvelopeVerifier.sha256("B".getBytes(UTF_8)),
            admin.queryForObject("select fingerprint from identity_revocation_epoch where actor='bob'",String.class));
        assertEquals("MANAGER",authority.memberRole("bob",s.org1));
        assertNull(authority.memberRole("dave",s.org1));

        idempotencyMapper.insert("idem-1","b".repeat(64),"{\"decision\":\"ALLOW\"}");
        assertThrows(DuplicateKeyException.class,()->idempotencyMapper.insert("idem-1","c".repeat(64),"{}"),
            "主键冲突必须翻译为 DuplicateKeyException 以驱动控制器幂等重放");
        assertThrows(IllegalStateException.class,()->tx.execute(status->{
            idempotencyMapper.insert("idem-rollback","d".repeat(64),"{}");
            throw new IllegalStateException("boom");
        }));
        assertEquals(0,admin.queryForObject("select count(*) from identity_idempotency where idem_key='idem-rollback'",Integer.class));
    }

    /* ---------- 迁移前原 JDBC 路径 oracle（逐字保留在测试中） ---------- */

    static final class Oracle {
        private final JdbcTemplate jdbc;
        private final TransactionTemplate tx;
        private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder();
        Oracle(JdbcTemplate jdbc,TransactionTemplate tx){this.jdbc=jdbc;this.tx=tx;}
        private <T> T inTx(String actor,String tenant,Supplier<T> work){
            return tx.execute(status->{
                jdbc.queryForList("select set_config('audit.actor',?,true)",actor);
                jdbc.queryForList("select set_config('audit.tenant',?,true)",tenant==null?"":tenant);
                return work.get();
            });
        }
        private void event(String actor,String action,String resource,Object detail,String space){
            jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
                actor,action,resource,Json.write(detail),space);
        }
        private long epoch(String actor,String material){
            String fingerprint=EnvelopeVerifier.sha256(material.getBytes(UTF_8));
            Long epoch=jdbc.queryForObject("""
                insert into identity_revocation_epoch(actor,epoch,fingerprint) values(?,1,?)
                on conflict(actor) do update set
                 epoch=identity_revocation_epoch.epoch+case when identity_revocation_epoch.fingerprint<>excluded.fingerprint then 1 else 0 end,
                 fingerprint=excluded.fingerprint,updated_at=now()
                returning epoch
                """,Long.class,actor,fingerprint);
            return epoch==null?1:epoch;
        }
        Map<String,Object> authenticate(String actor,String password){
            var accounts=jdbc.queryForList("select password_hash,role,enabled from audit_login(?)",actor);
            if(accounts.isEmpty())return Map.of("decision","DENY","reasonCode","BAD_CREDENTIALS");
            var account=accounts.getFirst();
            if(!Boolean.TRUE.equals(account.get("enabled")))return Map.of("decision","DENY","reasonCode","ACCOUNT_DISABLED");
            if(password==null||!encoder.matches(password,String.valueOf(account.get("password_hash"))))
                return Map.of("decision","DENY","reasonCode","BAD_CREDENTIALS");
            var spaces=new ArrayList<Map<String,Object>>();
            var personalSpaces=jdbc.queryForList("select space from audit_identity_space(?,null,null)",String.class,actor);
            if(!personalSpaces.isEmpty()){
                Map<String,Object> personal=new LinkedHashMap<>();
                personal.put("kind","PERSONAL");personal.put("id",personalSpaces.getFirst());personal.put("role",null);
                spaces.add(personal);
            }
            var rows=inTx(actor,null,()->jdbc.queryForList(
                "select o.name,m.role,m.space from membership m join organization o using(space) where m.username=? order by o.created_at",actor));
            for(var row:rows){
                Map<String,Object> organization=new LinkedHashMap<>();
                organization.put("kind","ORGANIZATION");organization.put("id",row.get("space"));
                organization.put("role",row.get("role"));organization.put("name",row.get("name"));
                spaces.add(organization);
            }
            var response=new LinkedHashMap<String,Object>();
            response.put("decision","ALLOW");response.put("actor",actor);
            response.put("platformRole",account.get("role"));response.put("enabled",true);response.put("spaces",spaces);
            return response;
        }
        Map<String,Object> resolveSpace(String actor,String kind,String spaceId,String organizationRole){
            var accounts=jdbc.queryForList("select role,enabled from audit_login(?)",actor);
            if(accounts.isEmpty()||!Boolean.TRUE.equals(accounts.getFirst().get("enabled")))
                throw IdentityApiException.accountDisabled("账号不存在或已停用");
            boolean personal="PERSONAL".equals(kind);
            if(personal&&spaceId!=null&&!spaceId.isBlank()){
                var own=jdbc.queryForList("select space from audit_identity_space(?,null,null)",String.class,actor);
                if(own.isEmpty()||!own.getFirst().equals(spaceId))
                    throw IdentityApiException.spaceMismatch("个人空间与当前账号不一致");
            }
            String role=personal?null:jdbc.queryForList("select audit_member_role(?,?) as role",String.class,actor,spaceId).getFirst();
            if(!personal){
                if(role==null)throw IdentityApiException.spaceMismatch("账号或工作空间权限已失效");
                if(organizationRole!=null&&!organizationRole.isBlank()&&!organizationRole.equals(role))
                    throw IdentityApiException.spaceMismatch("成员角色已变化，请重新选择工作空间");
            }
            var rows=jdbc.queryForList("select space from audit_identity_space(?,?,?)",String.class,actor,
                personal?null:spaceId,personal?null:role);
            if(rows.size()!=1)throw IdentityApiException.spaceMismatch("账号或工作空间权限已失效");
            String resolved=rows.getFirst();
            String effectiveRole=personal?String.valueOf(accounts.getFirst().get("role")):role;
            long epoch=epoch(actor,"ACTIVE|"+(personal?"PERSONAL":"ORGANIZATION")+"|"+resolved+"|"+effectiveRole);
            var response=new LinkedHashMap<String,Object>();
            response.put("decision","ALLOW");response.put("actor",actor);
            response.put("space",Map.of("kind",personal?"PERSONAL":"ORGANIZATION","id",resolved));
            response.put("organizationRole",role);response.put("platformRole",accounts.getFirst().get("role"));
            response.put("revocationEpoch",epoch);
            return response;
        }
        Map<String,Object> register(String actor,String username,String password){
            String digest=encoder.encode(password);
            Integer inserted=inTx(actor,"user:"+username,()->{
                Integer count=jdbc.queryForObject("select audit_register_account(?,?)",Integer.class,username,digest);
                if(count!=null&&count==1)event(actor,"REGISTER",username,Map.of(),"user:"+username);
                return count;
            });
            if(inserted==null||inserted!=1)throw IdentityApiException.duplicate("该用户名已被使用，请更换用户名或直接登录");
            return Map.of("decision","ALLOW","actor",username,"space","user:"+username);
        }
        Map<String,Object> createOrganization(String actor,String name){
            String id="org:"+UUID.randomUUID();
            inTx(actor,id,()->{
                jdbc.update("insert into organization(space,name,created_by) values(?,?,?)",id,name.strip(),actor);
                jdbc.update("insert into membership(space,username,role) values(?,?,'MANAGER')",id,actor);
                event(actor,"CREATE_ORG",id,Map.of(),id);
                return null;
            });
            return Map.of("space",id);
        }
        Map<String,Object> invite(String actor,String space,String username,String role){
            String code=inTx(actor,space,()->{
                if(!"MANAGER".equals(jdbc.queryForList("select audit_member_role(?,?) as role",String.class,actor,space).getFirst()))
                    throw IdentityApiException.denied("仅企业管理员可邀请成员");
                Boolean invitable=jdbc.queryForObject("select audit_account_invitable(?,?)",Boolean.class,username,space);
                if(!Boolean.TRUE.equals(invitable))
                    throw IdentityApiException.validation("请核实受邀账号已注册、可用且尚未加入");
                String value=UUID.randomUUID().toString();
                jdbc.update("insert into invitation(digest,space,recipient,role,expires_at) values(?,?,?,?,now()+interval '24 hours')",
                    EnvelopeVerifier.sha256(value.getBytes(UTF_8)),space,username,role);
                event(actor,"INVITE",username,Map.of("role",role),space);
                return value;
            });
            return Map.of("code",code,"expiresInSeconds",86400);
        }
        Map<String,Object> acceptInvitation(String actor,String code){
            String space=inTx(actor,null,()->{
                String digest=EnvelopeVerifier.sha256(code.strip().getBytes(UTF_8));
                var found=jdbc.queryForList(
                    "update invitation set used_at=now() where digest=? and recipient=? and expires_at>now() and used_at is null "
                        +"returning space,role",digest,actor);
                if(found.isEmpty())throw IdentityApiException.validation("邀请码无效、已使用、已过期或账号不匹配");
                String target=String.valueOf(found.getFirst().get("space"));
                String role=String.valueOf(found.getFirst().get("role"));
                jdbc.queryForList("select set_config('audit.tenant',?,true)",target);
                int inserted=jdbc.update("insert into membership(space,username,role) values(?,?,?) on conflict do nothing",
                    target,actor,role);
                if(inserted==0)throw IdentityApiException.validation("已经加入该企业");
                jdbc.update("update invitation set used_at=now() where space=? and recipient=? and used_at is null",target,actor);
                event(actor,"JOIN_ORG",target,Map.of("role",role),target);
                epoch(actor,"JOINED|"+target+"|"+role);
                return target;
            });
            return Map.of("space",space);
        }
        Map<String,Object> removeMember(String actor,String space,String username){
            inTx(actor,space,()->{
                if(!"MANAGER".equals(jdbc.queryForList("select audit_member_role(?,?) as role",String.class,actor,space).getFirst()))
                    throw IdentityApiException.denied("仅企业管理员可移除成员");
                int removed=jdbc.update("delete from membership where space=? and username=? and role<>'MANAGER'",space,username);
                if(removed!=1)throw IdentityApiException.validation("无法移除此成员（不存在或为企业管理员）");
                jdbc.update("update invitation set used_at=now() where space=? and recipient=? and used_at is null",space,username);
                event(actor,"REMOVE_MEMBER",username,Map.of(),space);
                epoch(username,"REMOVED|"+space);
                return null;
            });
            return Map.of("ok",true);
        }
        Map<String,Object> users(String actor){
            var rows=inTx(actor,null,()->{
                Boolean admin=jdbc.queryForObject("select audit_platform_admin(?)",Boolean.class,actor);
                if(!Boolean.TRUE.equals(admin))throw IdentityApiException.denied("仅平台管理员可执行该目录操作");
                return jdbc.queryForList("select username,role,enabled from app_user order by username");
            });
            return Map.of("users",rows);
        }
        Map<String,Object> updateUser(String actor,String username,boolean enabled,String role){
            if(!Set.of("OWNER","VIEWER","REVIEWER").contains(role))throw IdentityApiException.validation("角色无效");
            inTx(actor,null,()->{
                Boolean admin=jdbc.queryForObject("select audit_platform_admin(?)",Boolean.class,actor);
                if(!Boolean.TRUE.equals(admin))throw IdentityApiException.denied("仅平台管理员可执行该目录操作");
                var spaces=jdbc.queryForList("select space from app_user where username=?",String.class,username);
                if(spaces.isEmpty())throw IdentityApiException.validation("账号不存在");
                String targetSpace=spaces.getFirst();
                jdbc.queryForList("select set_config('audit.tenant',?,true)",targetSpace);
                int updated=jdbc.update("""
                    update app_user set enabled=?,role=? where username=? and role<>'ADMIN'
                     and ((space='team' and ?<>'OWNER') or (space<>'team' and ?='OWNER'))
                    """,enabled,role,username,role,role);
                if(updated!=1)throw IdentityApiException.validation("不能跨空间授权");
                event(actor,"USER_CHANGED",username,Map.of("role",role,"enabled",enabled),targetSpace);
                epoch(username,"USER_CHANGED|"+role+"|"+enabled);
                return null;
            });
            return Map.of("ok",true);
        }
    }
}
