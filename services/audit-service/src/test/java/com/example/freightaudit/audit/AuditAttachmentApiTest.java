package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.IdentityDirectory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-04-C / 04-01、04-02：合同附件归属/映射、结果分页与关系只读列表的内部契约。
 * 附件原件/解析行归 document；这里只验证 audit 拥有的归属、映射快照与发布门槛。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditAttachmentApiTest extends AuditTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_c_attach");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        AuditTestSupport.datasource(registry,PG);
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

    @Test void attachmentOwnershipGatesReviewUntilMappingsAreConsistent() throws Exception {
        String space=space("att");
        UUID version=draft(space,"C-ATT");
        assertEquals("DRAFT",get("/internal/audit/contracts/"+version+"/status","alice",space,"LOGISTICS","AUDIT_CONTRACT_VIEW")
            .json().path("status").asText());
        assertTrue(get("/internal/audit/contracts/"+version+"/attachments","alice",space,"LOGISTICS","AUDIT_CONTRACT_VIEW")
            .json().isEmpty(),"新合同没有附件归属");

        UUID attachment=UUID.randomUUID();
        String sha="a".repeat(64);
        assertEquals(200,post("/internal/audit/contracts/"+version+"/attachments",
            Json.write(Map.of("attachmentId",attachment.toString(),"sha256",sha)),
            "alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT").status());
        assertEquals(attachment.toString(),get("/internal/audit/contracts/"+version+"/attachments?sha256="+sha,
            "alice",space,"LOGISTICS","AUDIT_CONTRACT_VIEW").json().path("attachment_id").asText());
        assertEquals(1,get("/internal/audit/contracts/"+version+"/attachments","alice",space,"LOGISTICS","AUDIT_CONTRACT_VIEW")
            .json().size());
        // 同内容收敛到同一附件，不再新增归属行
        post("/internal/audit/contracts/"+version+"/attachments",Json.write(Map.of("attachmentId",
            UUID.randomUUID().toString(),"sha256",sha)),"alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_version_attachment where space=? and version_id=?",
            Integer.class,space,version));

        post("/internal/audit/contracts/"+version+":submit","{}","alice",space,"LOGISTICS","AUDIT_CONTRACT_SUBMIT");
        var blocked=post("/internal/audit/contracts/"+version+":approve","{}","bob",space,"REVIEWER","AUDIT_CONTRACT_APPROVE");
        assertEquals(400,blocked.status(),blocked.text());
        assertTrue(blocked.text().contains("请先在费率附件中确认栏目"),blocked.text());

        for(var entry:Map.of("divisor",5000,"firstGrams",500,"firstCents",4500,
                "stepGrams",500,"stepCents",1200,"peakBps",0).entrySet()){
            var saved=put("/internal/audit/attachments/"+attachment+"/mappings",
                Json.write(Map.of("field",entry.getKey(),"sheet",1,"row",2,"col",1,
                    "raw",Integer.toString(entry.getValue()),"value",entry.getValue())),
                "alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
            assertEquals(200,saved.status(),saved.text());
            assertEquals(entry.getKey(),saved.json().path("field").asText());
        }
        assertEquals(6,jdbc.queryForObject("select count(*) from tariff_rate_mapping where space=? and attachment_id=?",
            Integer.class,space,attachment));

        assertEquals(200,post("/internal/audit/contracts/"+version+":approve","{}","bob",space,"REVIEWER","AUDIT_CONTRACT_APPROVE").status());
        assertEquals(200,post("/internal/audit/contracts/"+version+":publish","{}","carol",space,"ADMIN","AUDIT_CONTRACT_PUBLISH").status());
        assertEquals("PUBLISHED",jdbc.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,version));

        var frozen=put("/internal/audit/attachments/"+attachment+"/mappings",
            Json.write(Map.of("field","divisor","sheet",1,"row",2,"col",1,"raw","5000","value",5000)),
            "alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(403,frozen.status(),frozen.text());
        var clearDenied=delete("/internal/audit/attachments/"+attachment+"/mappings/divisor","",
            "alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(403,clearDenied.status(),clearDenied.text());
        assertEquals(6,jdbc.queryForObject("select count(*) from tariff_rate_mapping where space=? and attachment_id=?",
            Integer.class,space,attachment),"发布后映射快照只读");
    }

    @Test void attachmentWritesRequireTheSignedAction() throws Exception {
        String space=space("attdeny");
        UUID version=draft(space,"C-DENY");
        var denied=post("/internal/audit/contracts/"+version+"/attachments",
            Json.write(Map.of("attachmentId",UUID.randomUUID().toString(),"sha256","b".repeat(64))),
            "alice",space,"LOGISTICS","AUDIT_CONTRACT_VIEW");
        assertEquals(403,denied.status(),denied.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_version_attachment where space=?",Integer.class,space));
    }

    @Test void resultsPageKeepsLegacyShapeAndTenantIsolation() throws Exception {
        String space=space("page");
        UUID dataset=UUID.randomUUID(),run=UUID.randomUUID();
        jdbc.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"d","UPS","0".repeat(64),"{}","alice",space);
        jdbc.update("insert into audit_run(id,dataset_id,space,status,completed_count) values(?,?,?,'COMPLETED',2)",
            run,dataset,space);
        for(String tracking:List.of("1Z-1","1Z-2"))
            jdbc.update("""
                insert into shipment_result(run_id,space,tracking_id,currency,status,recoverable,body)
                values(?,?,?,'USD','ELIGIBLE',25.00,?::jsonb)
                """,run,space,tracking,Json.write(Map.of("trackingId",tracking,"carrier","UPS",
                    "evidence",Map.of("primaryInvoice","INV-1"))));
        var page=get("/internal/audit/runs/"+run+"/results/page?offset=0&limit=1&q=","alice",space,"LOGISTICS","AUDIT_RESULT_LIST");
        assertEquals(200,page.status(),page.text());
        assertEquals(2,page.json().path("total").asInt());
        assertEquals(1,page.json().path("rows").size());
        assertFalse(page.json().path("rows").get(0).has("evidence"),"队列行不携带原件证据");

        var filtered=get("/internal/audit/runs/"+run+"/results/page?offset=0&limit=10&q=1Z-2",
            "alice",space,"LOGISTICS","AUDIT_RESULT_LIST");
        assertEquals(1,filtered.json().path("total").asInt(),filtered.text());

        String other=space("otherPage");
        var isolated=get("/internal/audit/runs/"+run+"/results/page?offset=0&limit=10&q=","eve",other,"LOGISTICS","AUDIT_RESULT_LIST");
        assertEquals(404,isolated.status(),isolated.text());
    }

    @Test void relationListsAreEmptyForAFreshSpace() throws Exception {
        String space=space("rel");
        var inputs=get("/internal/audit/relations","alice",space,"LOGISTICS","AUDIT_READ");
        assertEquals(200,inputs.status(),inputs.text());
        assertTrue(inputs.json().isEmpty(),inputs.text());
        var contracts=get("/internal/audit/relations/contracts","alice",space,"LOGISTICS","AUDIT_READ");
        assertEquals(200,contracts.status(),contracts.text());
        assertTrue(contracts.json().isEmpty(),contracts.text());
        var denied=get("/internal/audit/relations","alice",space,"LOGISTICS","AUDIT_CONTRACT_LIST");
        assertEquals(403,denied.status(),denied.text());
    }

    private UUID draft(String space,String contract) throws Exception {
        var response=post("/internal/audit/contracts",Json.write(terms(contract)),"alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(200,response.status(),response.text());
        return UUID.fromString(response.json().path("id").asText());
    }
    private static Map<String,Object> terms(String contract){
        return Map.ofEntries(
            Map.entry("carrier","UPS"),Map.entry("contract",contract),Map.entry("route","CN-US"),
            Map.entry("service","STANDARD_PARCEL"),Map.entry("currency","CNY"),
            Map.entry("from","2026-01-01"),Map.entry("through","2026-12-31"),Map.entry("divisor","5000"),
            Map.entry("dimensionUnit","CM"),Map.entry("weightUnit","G"),
            Map.entry("firstGrams","500"),Map.entry("stepGrams","500"),
            Map.entry("firstCents","4500"),Map.entry("stepCents","1200"),
            Map.entry("remoteAuthorized",false),Map.entry("remoteCondition",""),Map.entry("remoteFeeCents","0"),
            Map.entry("peakBps","0"),Map.entry("peakBase","WEIGHT_SUBTOTAL"),
            Map.entry("peakBillingMode","BUNDLED_IN_BASE"),Map.entry("rounding","STEP_CEIL_HALF_UP"));
    }

    private Response put(String path,String body,String actor,String space,String role,String action) throws Exception {
        var signed=signed(actor,space,role,action,body,20);
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+path))
            .timeout(java.time.Duration.ofSeconds(60)).header("Content-Type","application/json")
            .header(EnvelopeVerifier.HEADER_ENVELOPE,signed.json())
            .header(EnvelopeVerifier.HEADER_SIGNATURE,signed.signature())
            .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(body))
            .build();
        var response=CLIENT.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),response.body());
    }
    private Response delete(String path,String body,String actor,String space,String role,String action) throws Exception {
        var signed=signed(actor,space,role,action,body,20);
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+path))
            .timeout(java.time.Duration.ofSeconds(60)).header("Content-Type","application/json")
            .header(EnvelopeVerifier.HEADER_ENVELOPE,signed.json())
            .header(EnvelopeVerifier.HEADER_SIGNATURE,signed.signature())
            .DELETE().build();
        var response=CLIENT.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),response.body());
    }
}
