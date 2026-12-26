package com.example.freightaudit.authority;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-B / 02-02：过渡 authority 对当前身份给出 ALLOW/DENY 与单调撤权序号。
 * 覆盖角色变化、成员移除、账号停用、空间不匹配、签名/时效、后台动作与 caller 限制。
 */
class DocumentAuthorityTest {
    static final String SECRET="test-secret-0123456789abcdef";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("authority_v3_02");
    static JdbcTemplate jdbc;
    static IdentityAuthority authority;
    @BeforeAll static void start(){
        PG.start();
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()).load().migrate();
        jdbc=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        authority=new IdentityAuthority(jdbc,SECRET);
        jdbc.update("insert into app_user(username,password_hash,role,space) values('alice','unused','OWNER','user:alice')");
        jdbc.update("insert into organization(space,name,created_by) values('org:acme','Acme','alice')");
        jdbc.update("insert into membership(username,space,role) values('alice','org:acme','LOGISTICS')");
    }

    @Test void allowsCurrentMembershipAndKeepsEpoch() {
        var allowed=authority.verify(signed("legacy-host","DOCUMENT_UPLOAD","alice","ORGANIZATION","org:acme","LOGISTICS"));
        assertEquals("ALLOW",allowed.get("decision"));
        assertEquals("LOGISTICS",allowed.get("organizationRole"));
        long epoch=((Number)allowed.get("revocationEpoch")).longValue();
        assertEquals(epoch,((Number)authority.verify(signed("legacy-host","DOCUMENT_STATUS","alice","ORGANIZATION",
            "org:acme","LOGISTICS")).get("revocationEpoch")).longValue(),"授权未变时序号不变");
    }

    @Test void roleChangeAndRemovalDenyAndBumpEpoch() {
        jdbc.update("update membership set role='REVIEWER' where username='alice' and space='org:acme'");
        var denied=assertThrows(InternalCallException.class,()->authority.verify(
            signed("legacy-host","DOCUMENT_UPLOAD","alice","ORGANIZATION","org:acme","LOGISTICS")));
        assertEquals(409,denied.status());
        assertEquals("ROLE_CHANGED",denied.code());
        long changed=((Number)authority.verify(signed("legacy-host","DOCUMENT_STATUS","alice","ORGANIZATION",
            "org:acme","REVIEWER")).get("revocationEpoch")).longValue();
        assertTrue(changed>=2,"角色变化后撤权序号增长");
        jdbc.update("delete from membership where username='alice' and space='org:acme'");
        var removed=assertThrows(InternalCallException.class,()->authority.verify(
            signed("legacy-host","DOCUMENT_STATUS","alice","ORGANIZATION","org:acme","REVIEWER")));
        assertEquals("MEMBERSHIP_REMOVED",removed.code());
        jdbc.update("insert into membership(username,space,role) values('alice','org:acme','LOGISTICS')");
    }

    @Test void disabledAccountAndSpaceMismatchAreClosed() {
        jdbc.update("update app_user set enabled=false where username='alice'");
        var disabled=assertThrows(InternalCallException.class,()->authority.verify(
            signed("legacy-host","DOCUMENT_STATUS","alice","ORGANIZATION","org:acme","LOGISTICS")));
        assertEquals("ACCOUNT_DISABLED",disabled.code());
        jdbc.update("update app_user set enabled=true where username='alice'");
        var mismatch=assertThrows(InternalCallException.class,()->authority.verify(
            signed("legacy-host","DOCUMENT_STATUS","alice","PERSONAL","user:other",null)));
        assertEquals("SPACE_MISMATCH",mismatch.code());
        var allowed=authority.verify(signed("legacy-host","DOCUMENT_UPLOAD","alice","PERSONAL","user:alice",null));
        assertEquals("ALLOW",allowed.get("decision"),"个人空间使用账号自身空间");
        assertNull(allowed.get("organizationRole"));
    }

    @Test void tamperedExpiredAndWrongCallerAreRejected() {
        var valid=signed("legacy-host","DOCUMENT_UPLOAD","alice","ORGANIZATION","org:acme","LOGISTICS");
        var tampered=Json.object(valid);
        tampered.put("actor","mallory");
        var bad=assertThrows(InternalCallException.class,()->authority.verify(tampered));
        assertEquals(401,bad.status());
        var expired=assertThrows(InternalCallException.class,()->authority.verify(
            signedAt("legacy-host","DOCUMENT_UPLOAD","alice","ORGANIZATION","org:acme","LOGISTICS",
                Instant.now().minusSeconds(300))));
        assertEquals(403,expired.status());
        var wrongCaller=assertThrows(InternalCallException.class,()->authority.verify(
            signed("document","DOCUMENT_UPLOAD","alice","ORGANIZATION","org:acme","LOGISTICS")));
        assertEquals(403,wrongCaller.status());
    }

    @Test void backgroundProcessUsesRecordedUploader() {
        var allowed=authority.verify(signed("document","DOCUMENT_PROCESS","alice","ORGANIZATION","org:acme","LOGISTICS"));
        assertEquals("ALLOW",allowed.get("decision"));
        jdbc.update("update membership set role='VIEWER' where username='alice' and space='org:acme'");
        var revoked=assertThrows(InternalCallException.class,()->authority.verify(
            signed("document","DOCUMENT_PROCESS","alice","ORGANIZATION","org:acme","LOGISTICS")));
        assertEquals("ROLE_CHANGED",revoked.code(),"后台复核按记录角色比对当前成员角色");
        jdbc.update("update membership set role='LOGISTICS' where username='alice' and space='org:acme'");
    }

    // ---- helpers ------------------------------------------------------------
    static com.fasterxml.jackson.databind.node.ObjectNode signed(String caller,String action,String actor,
            String kind,String space,String role){
        return signedAt(caller,action,actor,kind,space,role,Instant.now());
    }
    static com.fasterxml.jackson.databind.node.ObjectNode signedAt(String caller,String action,String actor,String kind,
            String space,String role,Instant issued){
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        String digest="a".repeat(64);
        String issuedAt=DateTimeFormatter.ISO_INSTANT.format(issued);
        String expiresAt=DateTimeFormatter.ISO_INSTANT.format(issued.plusSeconds(20));
        String canonical=String.join("|",caller,operation,actor,space,action,digest,issuedAt,expiresAt,nonce);
        var node=Json.MAPPER.createObjectNode();
        node.put("schemaVersion","1.0");node.put("callerService",caller);node.put("operationId",operation);
        node.put("actor",actor);
        node.putObject("space").put("kind",kind).put("id",space);
        if(role==null)node.putNull("organizationRole");else node.put("organizationRole",role);
        node.put("action",action);node.put("requestDigest",digest);
        node.put("issuedAt",issuedAt);node.put("expiresAt",expiresAt);node.put("nonce",nonce);
        node.put("signature",hmac(canonical));
        return node;
    }
    static String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
    static Map<String,Object> event(String eventId,String space,String candidate,String source){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("taskId",UUID.randomUUID().toString());
        payload.put("extractionId",candidate);
        payload.put("candidateId",candidate);
        payload.put("sourceDocumentId",source);
        payload.put("sourceSha256","a".repeat(64));
        payload.put("parseStatus","READY");
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",eventId);event.put("eventType","ExtractionReady");event.put("schemaVersion","1.0");
        event.put("producer","document");event.put("occurredAt",Instant.now().toString());
        event.put("aggregateId",UUID.randomUUID().toString());event.put("aggregateVersion",1);
        event.put("space",space);event.put("payload",payload);
        return event;
    }
}
