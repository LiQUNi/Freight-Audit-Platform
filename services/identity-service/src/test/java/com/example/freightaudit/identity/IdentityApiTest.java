package com.example.freightaudit.identity;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-03-B / 03-01、03-02、03-04：真实 HTTP 的注册/认证/企业/邀请/成员/平台账号与动作复核。
 * 错误、重复、撤权与信封反例都必须在身份权威侧关闭，不产生业务事实。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"identity.database-allow-owner=true"})
class IdentityApiTest extends IdentityTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("identity_v3_03_api");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        IdentityTestSupport.datasource(registry,PG);
    }

    @Test void registerCreatesPersonalSpaceReplaysAndRejectsDuplicate() throws Exception {
        String username=user("reg");
        Map<String,Object> payload=write("username",username,"password","Passw0rd!","idempotencyKey","k-"+username);
        var first=post("/internal/identity/accounts",hostSigned(username,"IDENTITY_ACCOUNT_REGISTER",payload));
        assertEquals(200,first.status(),first.text());
        assertEquals("user:"+username,first.json().path("space").asText());
        var stored=jdbc.queryForMap("select password_hash,role,space,enabled from app_user where username=?",username);
        assertTrue(String.valueOf(stored.get("password_hash")).startsWith("$2"),"密码必须 BCrypt 存档");
        assertEquals("OWNER",stored.get("role"));
        assertEquals("user:"+username,stored.get("space"));
        assertEquals(Boolean.TRUE,stored.get("enabled"));

        var replay=post("/internal/identity/accounts",hostSigned(username,"IDENTITY_ACCOUNT_REGISTER",payload));
        assertEquals(200,replay.status(),replay.text());
        assertEquals(first.json(),replay.json(),"同幂等键必须返回同结果");

        var duplicate=post("/internal/identity/accounts",hostSigned(username,"IDENTITY_ACCOUNT_REGISTER",
            write("username",username,"password","OtherPass1!")));
        assertEquals(409,duplicate.status(),duplicate.text());
        assertEquals("DUPLICATE_REQUEST",duplicate.json().path("code").asText());
        assertEquals(1,jdbc.queryForObject("select count(*) from app_user where username=?",Integer.class,username));
        assertEquals(String.valueOf(stored.get("password_hash")),
            jdbc.queryForObject("select password_hash from app_user where username=?",String.class,username),
            "重复注册不得覆盖既有密码");

        String weakName=user("weak");
        var weak=post("/internal/identity/accounts",hostSigned(weakName,"IDENTITY_ACCOUNT_REGISTER",
            write("username",weakName,"password","short")));
        assertEquals(400,weak.status(),weak.text());
        assertEquals("VALIDATION_FAILED",weak.json().path("code").asText());
    }

    @Test void authenticatePreservesLoginSemantics() throws Exception {
        String username=user("auth"),password="Passw0rd!";
        seedAccount(username,password,"OWNER","user:"+username,true);
        var allowed=post("/internal/identity/authenticate",
            hostSigned(username,"IDENTITY_AUTHENTICATE",read("password",password)));
        assertEquals(200,allowed.status(),allowed.text());
        assertEquals("ALLOW",allowed.json().path("decision").asText());
        assertEquals("OWNER",allowed.json().path("platformRole").asText());
        JsonNode spaces=allowed.json().path("spaces");
        assertEquals("user:"+username,spaces.get(0).path("id").asText());
        assertEquals("PERSONAL",spaces.get(0).path("kind").asText());

        var bad=post("/internal/identity/authenticate",
            hostSigned(username,"IDENTITY_AUTHENTICATE",read("password","WrongPass1!")));
        assertEquals(200,bad.status());
        assertEquals("DENY",bad.json().path("decision").asText());
        assertEquals("BAD_CREDENTIALS",bad.json().path("reasonCode").asText());

        var unknown=post("/internal/identity/authenticate",
            hostSigned(user("nobody"),"IDENTITY_AUTHENTICATE",read("password",password)));
        assertEquals("BAD_CREDENTIALS",unknown.json().path("reasonCode").asText(),"不区分用户不存在与密码错误");

        jdbc.update("update app_user set enabled=false where username=?",username);
        var disabled=post("/internal/identity/authenticate",
            hostSigned(username,"IDENTITY_AUTHENTICATE",read("password",password)));
        assertEquals("ACCOUNT_DISABLED",disabled.json().path("reasonCode").asText());
    }

    @Test void organizationInvitationAndMembershipFlow() throws Exception {
        String manager=user("mgr"),member=user("mem");
        seedAccount(manager,"Passw0rd!","OWNER","user:"+manager,true);
        seedAccount(member,"Passw0rd!","OWNER","user:"+member,true);
        var created=post("/internal/identity/organizations",
            hostSigned(manager,"IDENTITY_ORGANIZATION_CREATE",write("name","测试企业")));
        assertEquals(200,created.status(),created.text());
        String space=created.json().path("space").asText();
        assertTrue(space.startsWith("org:"));
        assertEquals("MANAGER",jdbc.queryForObject("select role from membership where space=? and username=?",String.class,space,manager));

        var invited=post("/internal/identity/invitations",hostSigned(manager,"IDENTITY_INVITATION_CREATE",
            write("space",space,"username",member,"role","LOGISTICS")));
        assertEquals(200,invited.status(),invited.text());
        String code=invited.json().path("code").asText();
        assertFalse(code.isBlank());
        assertEquals(1,jdbc.queryForObject("select count(*) from invitation where space=? and recipient=?",Integer.class,space,member));

        var outsider=post("/internal/identity/invitations",hostSigned(member,"IDENTITY_INVITATION_CREATE",
            write("space",space,"username",manager,"role","VIEWER")));
        assertEquals(403,outsider.status(),outsider.text());

        var accepted=post("/internal/identity/invitations/accept",
            hostSigned(member,"IDENTITY_INVITATION_ACCEPT",write("code",code)));
        assertEquals(200,accepted.status(),accepted.text());
        assertEquals(space,accepted.json().path("space").asText());
        assertEquals("LOGISTICS",jdbc.queryForObject("select role from membership where space=? and username=?",String.class,space,member));

        var replay=post("/internal/identity/invitations/accept",
            hostSigned(member,"IDENTITY_INVITATION_ACCEPT",write("code",code)));
        assertEquals(400,replay.status(),replay.text());
        assertEquals("VALIDATION_FAILED",replay.json().path("code").asText());

        var spaces=get("/internal/identity/spaces?space="+space,hostSigned(manager,"IDENTITY_SPACE_LIST",read()));
        assertEquals(200,spaces.status(),spaces.text());
        assertEquals(1,spaces.json().path("spaces").size());
        assertEquals(2,spaces.json().path("members").size());

        var removed=delete("/internal/identity/memberships",hostSigned(manager,"IDENTITY_MEMBERSHIP_REMOVE",
            write("space",space,"username",member)));
        assertEquals(200,removed.status(),removed.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from membership where space=? and username=?",Integer.class,space,member));
        var revoked=post("/internal/identity/verify",signed("legacy-host",member,"ORGANIZATION",space,"LOGISTICS",
            "DOCUMENT_UPLOAD",read()).json());
        assertEquals(403,revoked.status(),revoked.text());
        assertEquals("MEMBERSHIP_REMOVED",revoked.json().path("reasonCode").asText());

        var selfRemoval=delete("/internal/identity/memberships",hostSigned(manager,"IDENTITY_MEMBERSHIP_REMOVE",
            write("space",space,"username",manager)));
        assertEquals(400,selfRemoval.status(),selfRemoval.text());

        jdbc.update("insert into invitation(digest,space,recipient,role,expires_at) values(?,?,?,?,now()-interval '1 hour')",
            com.example.freightaudit.identity.security.EnvelopeVerifier.sha256("expired-code".getBytes()),
            space,member,"VIEWER");
        var expired=post("/internal/identity/invitations/accept",
            hostSigned(member,"IDENTITY_INVITATION_ACCEPT",write("code","expired-code")));
        assertEquals(400,expired.status(),expired.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from membership where space=? and username=?",Integer.class,space,member));
    }

    @Test void platformAdminManagesAccountsWithoutTenantAccess() throws Exception {
        String admin=user("adm"),target=user("usr"),personal=user("per");
        seedAccount(admin,"Passw0rd!","ADMIN","team",true);
        seedAccount(target,"Passw0rd!","VIEWER","team",true);
        seedAccount(personal,"Passw0rd!","OWNER","user:"+personal,true);
        var listed=get("/internal/identity/users",hostSigned(admin,"IDENTITY_USER_LIST",read()));
        assertEquals(200,listed.status(),listed.text());
        boolean found=false;
        for(JsonNode row:listed.json().path("users"))if(target.equals(row.path("username").asText()))found=true;
        assertTrue(found,"平台管理员可见账号列表");

        var forbidden=get("/internal/identity/users",hostSigned(target,"IDENTITY_USER_LIST",read()));
        assertEquals(403,forbidden.status(),forbidden.text());

        var changed=post("/internal/identity/users",hostSigned(admin,"IDENTITY_USER_UPDATE",
            write("username",target,"enabled",true,"role","REVIEWER")));
        assertEquals(200,changed.status(),changed.text());
        assertEquals("REVIEWER",jdbc.queryForObject("select role from app_user where username=?",String.class,target));

        var promote=post("/internal/identity/users",hostSigned(admin,"IDENTITY_USER_UPDATE",
            write("username",target,"enabled",true,"role","OWNER")));
        assertEquals(400,promote.status(),promote.text());

        var personalDemote=post("/internal/identity/users",hostSigned(admin,"IDENTITY_USER_UPDATE",
            write("username",personal,"enabled",true,"role","VIEWER")));
        assertEquals(400,personalDemote.status(),personalDemote.text());
        assertEquals("OWNER",jdbc.queryForObject("select role from app_user where username=?",String.class,personal));

        var protectAdmin=post("/internal/identity/users",hostSigned(admin,"IDENTITY_USER_UPDATE",
            write("username",admin,"enabled",true,"role","OWNER")));
        assertEquals(400,protectAdmin.status(),protectAdmin.text());
        assertEquals("ADMIN",jdbc.queryForObject("select role from app_user where username=?",String.class,admin));
    }

    @Test void verifyEnforcesFrozenActionsCallersAndRevocation() throws Exception {
        String actor=user("ver"),space=org("ver");
        seedAccount(actor,"Passw0rd!","OWNER","user:"+actor,true);
        seedOrganization(space,actor,actor,"LOGISTICS");

        var allowed=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"LOGISTICS",
            "DOCUMENT_UPLOAD",read()).json());
        assertEquals(200,allowed.status(),allowed.text());
        assertEquals("ALLOW",allowed.json().path("decision").asText());
        assertTrue(allowed.json().path("revocationEpoch").asLong()>=1);
        assertEquals("OWNER",allowed.json().path("platformRole").asText());

        var personal=post("/internal/identity/verify",signed("legacy-host",actor,"PERSONAL","user:"+actor,null,
            "AUDIT_READ",read()).json());
        assertEquals(200,personal.status(),personal.text());

        jdbc.update("update membership set role='REVIEWER' where space=? and username=?",space,actor);
        var roleChanged=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"LOGISTICS",
            "DOCUMENT_UPLOAD",read()).json());
        assertEquals(409,roleChanged.status(),roleChanged.text());
        assertEquals("ROLE_CHANGED",roleChanged.json().path("reasonCode").asText());

        var reviewAllowed=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER",
            "CANDIDATE_REVIEW",read()).json());
        assertEquals(200,reviewAllowed.status(),reviewAllowed.text());
        var overreach=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER",
            "CONTRACT_PUBLISH",read()).json());
        assertEquals(403,overreach.status(),overreach.text());
        assertEquals("ACTION_NOT_ALLOWED",overreach.json().path("reasonCode").asText());

        var hostProcess=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER",
            "DOCUMENT_PROCESS",read()).json());
        assertEquals(403,hostProcess.status(),hostProcess.text());
        var documentExtract=post("/internal/identity/verify",signed("document",actor,"ORGANIZATION",space,"REVIEWER",
            "DOCUMENT_EXTRACT",read()).json());
        assertEquals(403,documentExtract.status(),documentExtract.text());

        var unknownAction=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER",
            "UNKNOWN_ACTION",read()).json());
        assertEquals(403,unknownAction.status(),unknownAction.text());

        var unknownCaller=post("/internal/identity/verify",signed("intruder",actor,"ORGANIZATION",space,"REVIEWER",
            "CANDIDATE_REVIEW",read()).json());
        assertEquals(403,unknownCaller.status(),unknownCaller.text());

        var tampered=signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER","CANDIDATE_REVIEW",read());
        String broken=tampered.json().replace(tampered.signature(),"0".repeat(64));
        var tamperedResponse=post("/internal/identity/verify",broken);
        assertEquals(401,tamperedResponse.status(),tamperedResponse.text());

        var expired=signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER","CANDIDATE_REVIEW",read(),
            Instant.now().minusSeconds(120),10);
        assertEquals(403,post("/internal/identity/verify",expired.json()).status());

        jdbc.update("delete from membership where space=? and username=?",space,actor);
        var removed=post("/internal/identity/verify",signed("legacy-host",actor,"ORGANIZATION",space,"REVIEWER",
            "CANDIDATE_REVIEW",read()).json());
        assertEquals(403,removed.status(),removed.text());
        assertEquals("MEMBERSHIP_REMOVED",removed.json().path("reasonCode").asText());

        jdbc.update("update app_user set enabled=false where username=?",actor);
        var disabled=post("/internal/identity/verify",signed("legacy-host",actor,"PERSONAL","user:"+actor,null,
            "AUDIT_READ",read()).json());
        assertEquals(403,disabled.status(),disabled.text());
        assertEquals("ACCOUNT_DISABLED",disabled.json().path("reasonCode").asText());
    }

    @Test void resolveSpaceMatchesTenantAccessSemantics() throws Exception {
        String actor=user("res"),space=org("res");
        seedAccount(actor,"Passw0rd!","OWNER","user:"+actor,true);
        seedOrganization(space,actor,actor,"MANAGER");
        var personal=post("/internal/identity/space/resolve",hostSigned(actor,"IDENTITY_SPACE_RESOLVE",
            read("space",Map.of("kind","PERSONAL","id",""))));
        assertEquals(200,personal.status(),personal.text());
        assertEquals("user:"+actor,personal.json().path("space").path("id").asText());
        assertTrue(personal.json().path("revocationEpoch").asLong()>=1);

        var organization=post("/internal/identity/space/resolve",hostSigned(actor,"IDENTITY_SPACE_RESOLVE",
            read("space",Map.of("kind","ORGANIZATION","id",space),"organizationRole","MANAGER")));
        assertEquals(200,organization.status(),organization.text());
        assertEquals(space,organization.json().path("space").path("id").asText());

        // 每请求重验可不带角色：按当前成员角色解析，并回传该角色（03-C 契约补充）。
        var anyRole=post("/internal/identity/space/resolve",hostSigned(actor,"IDENTITY_SPACE_RESOLVE",
            read("space",Map.of("kind","ORGANIZATION","id",space),"organizationRole",null)));
        assertEquals(200,anyRole.status(),anyRole.text());
        assertEquals("MANAGER",anyRole.json().path("organizationRole").asText());
        assertEquals(space,anyRole.json().path("space").path("id").asText());

        var mismatch=post("/internal/identity/space/resolve",hostSigned(actor,"IDENTITY_SPACE_RESOLVE",
            read("space",Map.of("kind","ORGANIZATION","id",space),"organizationRole","VIEWER")));
        assertEquals(409,mismatch.status(),mismatch.text());
        assertEquals("SPACE_MISMATCH",mismatch.json().path("code").asText());

        jdbc.update("update app_user set enabled=false where username=?",actor);
        var disabled=post("/internal/identity/space/resolve",hostSigned(actor,"IDENTITY_SPACE_RESOLVE",
            read("space",Map.of("kind","PERSONAL","id",""))));
        assertEquals(403,disabled.status(),disabled.text());
        assertEquals("ACCOUNT_DISABLED",disabled.json().path("code").asText());
    }

    private static String user(String prefix){return prefix+UUID.randomUUID().toString().substring(0,8);}
}
