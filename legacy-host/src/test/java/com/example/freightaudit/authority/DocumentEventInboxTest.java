package com.example.freightaudit.authority;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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

/** V3-02-B / 02-05：宿主 inbox 先验签、再按 eventId 幂等消费；同事件不同载荷拒绝。 */
class DocumentEventInboxTest {
    static final String SECRET="test-secret-0123456789abcdef";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("inbox_v3_02");
    static JdbcTemplate jdbc;
    static DocumentEventInbox inbox;
    @BeforeAll static void start(){
        PG.start();
        Flyway.configure().dataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()).load().migrate();
        jdbc=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        try{
            var dataSource=new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword());
            var template=new org.mybatis.spring.SqlSessionTemplate(
                com.example.freightaudit.security.MyBatisPersistenceConfiguration.sessionFactory(dataSource));
            inbox=new DocumentEventInbox(template.getMapper(com.example.freightaudit.authority.mapper.DocumentInboxMapper.class),SECRET);
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    @Test void signedEventIsConsumedOnceAndMapped() {
        String space="org:inbox-"+UUID.randomUUID().toString().substring(0,8);
        String candidate=UUID.randomUUID().toString(),source=UUID.randomUUID().toString();
        byte[] body=Json.write(event(space,candidate,source)).getBytes(StandardCharsets.UTF_8);
        var first=inbox.receive(body,hmac(body));
        assertEquals("CONSUMED",first.get("status"));
        var second=inbox.receive(body,hmac(body));
        assertEquals("DUPLICATE",second.get("status"),"同事件重复交付返回已有结果");
        assertEquals(1,jdbc.queryForObject("select count(*) from document_event_inbox where space=?",Integer.class,space));
        assertTrue(inbox.delivered(space,candidate),"只有已消费事件才让候选可见");
        assertFalse(inbox.delivered(space,UUID.randomUUID().toString()));
        assertEquals(candidate,inbox.sourceCandidate(space,source));
        assertNull(inbox.sourceCandidate(space,UUID.randomUUID().toString()));
    }

    @Test void tamperedSignatureAndConflictingPayloadAreRejected() {
        String space="org:inbox-"+UUID.randomUUID().toString().substring(0,8);
        String candidate=UUID.randomUUID().toString();
        byte[] body=Json.write(event(space,candidate,UUID.randomUUID().toString())).getBytes(StandardCharsets.UTF_8);
        var bad=assertThrows(InternalCallException.class,()->inbox.receive(body,hmac("other".getBytes(StandardCharsets.UTF_8))));
        assertEquals(401,bad.status());
        inbox.receive(body,hmac(body));
        String eventId=Json.parse(new String(body,StandardCharsets.UTF_8)).path("eventId").asText();
        var rebuilt=(com.fasterxml.jackson.databind.node.ObjectNode)Json.parse(
            Json.write(event(space,candidate,UUID.randomUUID().toString())));
        rebuilt.put("eventId",eventId);
        byte[] conflict=Json.write(rebuilt).getBytes(StandardCharsets.UTF_8);
        var rejected=assertThrows(InternalCallException.class,()->inbox.receive(conflict,hmac(conflict)));
        assertEquals(409,rejected.status());
        assertEquals("DUPLICATE_REQUEST",rejected.code());
    }

    @Test void candidateReferenceIsProjectedOnceForHostDraftReferences() {
        String space="org:proj-"+UUID.randomUUID().toString().substring(0,8);
        String candidate=UUID.randomUUID().toString();
        byte[] body=Json.write(event(space,candidate,UUID.randomUUID().toString())).getBytes(StandardCharsets.UTF_8);
        inbox.receive(body,hmac(body));
        UUID id=UUID.fromString(candidate);
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_candidate where id=?",Integer.class,id),
            "交接事件消费后宿主有只读候选投影，合同草稿/复核外键可用");
        assertEquals("READY",jdbc.queryForObject("select parse_status from tariff_candidate where id=?",String.class,id));
        assertEquals("CONTRACT",jdbc.queryForObject("select purpose from tariff_candidate where id=?",String.class,id));
        assertEquals("document",jdbc.queryForObject("select model from tariff_candidate where id=?",String.class,id));
        inbox.receive(body,hmac(body));
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_candidate where id=?",Integer.class,id),
            "重复交付不重复投影");
        assertEquals(1,jdbc.queryForObject("""
            select count(*) from pg_constraint
             where contype='f' and conrelid='tariff_version'::regclass and confrelid='tariff_candidate'::regclass
            """,Integer.class),"合同版本仍以候选引用受保护");
    }

    static Map<String,Object> event(String space,String candidate,String source){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("taskId",UUID.randomUUID().toString());
        payload.put("extractionId",candidate);
        payload.put("candidateId",candidate);
        payload.put("sourceDocumentId",source);
        payload.put("sourceSha256","a".repeat(64));
        payload.put("parseStatus","READY");
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",UUID.randomUUID().toString());event.put("eventType","ExtractionReady");
        event.put("schemaVersion","1.0");event.put("producer","document");
        event.put("occurredAt",Instant.now().toString());
        event.put("aggregateId",UUID.randomUUID().toString());event.put("aggregateVersion",1);
        event.put("space",space);event.put("payload",payload);
        return event;
    }
    static String hmac(byte[] body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        }catch(Exception failure){
            throw new IllegalStateException(failure);
        }
    }
}
