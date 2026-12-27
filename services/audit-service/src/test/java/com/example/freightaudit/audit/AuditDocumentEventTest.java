package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.security.IdentityDirectory;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-04-C3 / 04-01、04-05：document ExtractionReady 的 audit 幂等消费与候选引用。
 * 覆盖验签失败关闭、eventId 幂等/同 ID 不同载荷 409、跨租户不可见、候选投影使合同草稿可用。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditDocumentEventTest extends AuditTestSupport {
    static final String EVENT_SECRET="document-event-secret-0123456789";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_c3_event");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        AuditTestSupport.datasource(registry,PG);
        registry.add("audit.document.event-secret",()->EVENT_SECRET);
    }
    @TestConfiguration
    static class StubIdentity {
        @Bean @Primary IdentityDirectory identityDirectory(){
            return new IdentityDirectory("",SECRET,1000){
                @Override public Decision verify(String envelopeJson,String signature){
                    var node=Json.parse(envelopeJson);
                    return new Decision(node.path("actor").asText(""),node.path("space").path("id").asText(""),
                        node.path("organizationRole").isNull()?null:node.path("organizationRole").asText(""),null,1);
                }
                @Override public Decision resolve(String actor,String kind,String spaceId,String role,String action){
                    return new Decision(actor,spaceId,role,role,1);
                }
            };
        }
    }

    private static String sha(char c){return String.valueOf(c).repeat(64);}

    private String event(String eventId,String space,String candidate,String extraction,String source,
            String sha256,String parseStatus,String sourceKind,String purpose){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("extractionId",extraction);payload.put("taskId",UUID.randomUUID().toString());
        payload.put("kind","CONTRACT_PDF");payload.put("sourceDocumentId",source);payload.put("sourceSha256",sha256);
        payload.put("parser","pdfbox");payload.put("parserVersion","3.0.6");payload.put("parseStatus",parseStatus);
        payload.put("candidate",Map.of("candidateId",candidate,"sourceKind",sourceKind,"immutable",true));
        payload.put("candidateId",candidate);payload.put("sourceKind",sourceKind);
        payload.put("purpose",purpose);
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",eventId);event.put("eventType","ExtractionReady");event.put("schemaVersion","1.0");
        event.put("producer","document");event.put("occurredAt","2026-12-27T02:00:00Z");
        event.put("aggregateId",extraction);event.put("aggregateVersion",1);event.put("space",space);
        event.put("correlationId",eventId);event.put("causationId",UUID.randomUUID().toString());
        event.put("payload",payload);
        return Json.write(event);
    }

    private Response deliver(String body,String signature) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/audit/document-events"))
            .timeout(Duration.ofSeconds(30)).header("Content-Type","application/json")
            .header("X-Document-Signature",signature)
            .POST(HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8)).build();
        var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(),response.body());
    }
    private static String hmac(String body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(EVENT_SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    @Test void extractionReadyProjectsCandidateOnceAndIsVisibleToOwnerTenant() throws Exception {
        String space=space("cand");
        String candidate=UUID.randomUUID().toString(),extraction=UUID.randomUUID().toString(),source=UUID.randomUUID().toString();
        String body=event(UUID.randomUUID().toString(),space,candidate,extraction,source,sha('a'),"READY","PDF","CONTRACT");

        var accepted=deliver(body,hmac(body));
        assertEquals(200,accepted.status(),accepted.text());
        assertEquals("CONSUMED",accepted.json().path("status").asText());
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_candidate_ref where space=? and id=?",
            Integer.class,space,UUID.fromString(candidate)));
        assertEquals("READY",jdbc.queryForObject("select parse_status from tariff_candidate_ref where space=? and id=?",
            String.class,space,UUID.fromString(candidate)));

        var duplicate=deliver(body,hmac(body));
        assertEquals(200,duplicate.status(),duplicate.text());
        assertEquals("DUPLICATE",duplicate.json().path("status").asText());
        assertEquals(1,jdbc.queryForObject("select count(*) from audit_document_event_inbox where space=?",Integer.class,space));

        var malformed=deliver(body,"0".repeat(64));
        assertEquals(401,malformed.status(),malformed.text());
    }

    @Test void sameEventDifferentPayloadIsRejectedWithoutOverwrite() throws Exception {
        String space=space("dup");
        String eventId=UUID.randomUUID().toString(),candidate=UUID.randomUUID().toString();
        String first=event(eventId,space,candidate,UUID.randomUUID().toString(),UUID.randomUUID().toString(),sha('b'),"READY","PDF","CONTRACT");
        assertEquals(200,deliver(first,hmac(first)).status());
        String second=event(eventId,space,candidate,UUID.randomUUID().toString(),UUID.randomUUID().toString(),sha('c'),"READY","PDF","CONTRACT");
        var conflict=deliver(second,hmac(second));
        assertEquals(409,conflict.status(),conflict.text());
        assertEquals("DUPLICATE_REQUEST",conflict.json().path("reasonCode").asText());
        assertEquals(sha('b'),jdbc.queryForObject("select source_hash from tariff_candidate_ref where space=? and id=?",
            String.class,space,UUID.fromString(candidate)));
    }

    @Test void projectedCandidateEnablesContractDraftAndStaysTenantScoped() throws Exception {
        String space=space("use");
        String candidate=UUID.randomUUID().toString();
        String body=event(UUID.randomUUID().toString(),space,candidate,UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),sha('d'),"READY","PDF","CONTRACT");
        assertEquals(200,deliver(body,hmac(body)).status());

        var draft=post("/internal/audit/contracts",terms("C-REL-1",UUID.fromString(candidate)),"alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(200,draft.status(),draft.text());
        assertEquals(UUID.fromString(candidate),jdbc.queryForObject("select candidate_id from tariff_version where space=? and id=?",
            UUID.class,space,UUID.fromString(draft.json().path("id").asText())));

        String other=space("use-other");
        var otherDraft=post("/internal/audit/contracts",terms("C-REL-2",UUID.fromString(candidate)),"eve",other,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(404,otherDraft.status(),otherDraft.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_version where space=?",Integer.class,other));

        var delivered=get("/internal/audit/candidates/"+candidate+"/delivered","alice",space,"LOGISTICS","AUDIT_CANDIDATE_DELIVERY");
        assertEquals(200,delivered.status(),delivered.text());
        assertTrue(delivered.json().path("delivered").asBoolean());
        var otherDelivered=get("/internal/audit/candidates/"+candidate+"/delivered","eve",other,"LOGISTICS","AUDIT_CANDIDATE_DELIVERY");
        assertFalse(otherDelivered.json().path("delivered").asBoolean(),otherDelivered.text());

        var sourceId=jdbc.queryForObject("select payload->'payload'->>'sourceDocumentId' from audit_document_event_inbox where space=? limit 1",
            String.class,space);
        var bySource=get("/internal/audit/candidates/source?sourceDocumentId="+sourceId,"alice",space,"LOGISTICS","AUDIT_CANDIDATE_DELIVERY");
        assertEquals(candidate,bySource.json().path("candidateId").asText(),bySource.text());
    }

    private static String terms(String contract,UUID candidate){
        return Json.write(Map.ofEntries(
            Map.entry("carrier","UPS"),Map.entry("contract",contract),Map.entry("route","CN-US"),
            Map.entry("service","STANDARD_PARCEL"),Map.entry("currency","CNY"),
            Map.entry("from","2026-01-01"),Map.entry("through","2026-12-31"),Map.entry("divisor","5000"),
            Map.entry("dimensionUnit","CM"),Map.entry("weightUnit","G"),
            Map.entry("firstGrams","500"),Map.entry("stepGrams","500"),
            Map.entry("firstCents","4500"),Map.entry("stepCents","1200"),
            Map.entry("remoteAuthorized",false),Map.entry("remoteCondition",""),Map.entry("remoteFeeCents","0"),
            Map.entry("peakBps","0"),Map.entry("peakBase","WEIGHT_SUBTOTAL"),
            Map.entry("peakBillingMode","BUNDLED_IN_BASE"),Map.entry("rounding","STEP_CEIL_HALF_UP"),
            Map.entry("candidateId",candidate.toString())));
    }
}
