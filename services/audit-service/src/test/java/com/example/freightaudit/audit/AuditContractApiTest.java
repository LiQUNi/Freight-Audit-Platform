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
 * V3-04-C / 04-01、04-07：audit 内部契约的真实 HTTP + 真实库验证。
 * 覆盖签名信封/身份复核失败关闭、合同草稿→送审→复核→发布的状态机、数据集幂等与租户隔离。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditContractApiTest extends AuditTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_c_api");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        AuditTestSupport.datasource(registry,PG);
    }
    /** identity 复核桩：只替代身份服务，金额/状态/RLS 仍走真实库与真实事务。 */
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

    private static String terms(String contract){
        return Json.write(Map.ofEntries(
            Map.entry("carrier","UPS"),Map.entry("contract",contract),Map.entry("route","CN-US"),
            Map.entry("service","STANDARD_PARCEL"),Map.entry("currency","CNY"),
            Map.entry("from","2026-01-01"),Map.entry("through","2026-12-31"),Map.entry("divisor","5000"),
            Map.entry("dimensionUnit","CM"),Map.entry("weightUnit","G"),
            Map.entry("firstGrams","500"),Map.entry("stepGrams","500"),
            Map.entry("firstCents","4500"),Map.entry("stepCents","1200"),
            Map.entry("remoteAuthorized",false),Map.entry("remoteCondition",""),Map.entry("remoteFeeCents","0"),
            Map.entry("peakBps","0"),Map.entry("peakBase","WEIGHT_SUBTOTAL"),
            Map.entry("peakBillingMode","BUNDLED_IN_BASE"),Map.entry("rounding","STEP_CEIL_HALF_UP")));
    }

    @Test void listAndSearchReadOnlyTheAuditCandidateSnapshot() throws Exception {
        String space=space("list");
        var draft=post("/internal/audit/contracts",terms("C-LIST"),"alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(200,draft.status(),draft.text());
        var list=get("/internal/audit/contracts","alice",space,"LOGISTICS","AUDIT_CONTRACT_LIST");
        assertEquals(200,list.status(),list.text());
        assertEquals(1,list.json().size(),list.text());
        assertEquals("C-LIST",Json.parse(list.json().get(0).path("terms").asText()).path("contract").asText());
        assertEquals("",list.json().get(0).path("source_filename").asText(),"候选文件名归 document，audit 只读快照");
        var search=get("/internal/audit/contracts/search?contract=C-LIST","alice",space,"LOGISTICS","AUDIT_CONTRACT_LIST");
        assertEquals(200,search.status(),search.text());
        assertEquals(1,search.json().path("total").asInt(),search.text());
        assertEquals("C-LIST",Json.parse(search.json().path("items").get(0).path("terms").asText())
            .path("contract").asText());
    }

    @Test void contractLifecyclePublishesOnce() throws Exception {
        String space=space("ctr");
        var draft=post("/internal/audit/contracts",terms("C-1"),"alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT");
        assertEquals(200,draft.status(),draft.text());
        String id=draft.json().path("id").asText();
        assertFalse(id.isBlank());

        assertEquals(200,post("/internal/audit/contracts/"+id+":submit","{}","alice",space,"LOGISTICS","AUDIT_CONTRACT_SUBMIT").status());
        var approved=post("/internal/audit/contracts/"+id+":approve","{}","bob",space,"REVIEWER","AUDIT_CONTRACT_APPROVE");
        assertEquals(200,approved.status(),approved.text());
        var published=post("/internal/audit/contracts/"+id+":publish","{}","carol",space,"ADMIN","AUDIT_CONTRACT_PUBLISH");
        assertEquals(200,published.status(),published.text());

        assertEquals("PUBLISHED",jdbc.queryForObject("select status from tariff_version where space=? and id=?",String.class,space,UUID.fromString(id)));
        // 同一租户重复送审/发布必须被状态机拒绝，不产生第二条正式事实
        var again=post("/internal/audit/contracts/"+id+":publish","{}","carol",space,"ADMIN","AUDIT_CONTRACT_PUBLISH");
        assertEquals(400,again.status(),again.text());
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_version where space=? and status='PUBLISHED'",Integer.class,space));
    }

    @Test void identityAndEnvelopeFailuresClose() throws Exception {
        String space=space("deny");
        var wrongAction=post("/internal/audit/contracts",terms("C-2"),"alice",space,"LOGISTICS","AUDIT_CLAIM_ACQUIRE");
        assertEquals(403,wrongAction.status(),wrongAction.text());

        var noSignature=postSigned("/internal/audit/contracts",terms("C-3"),
            new Signed(signed("alice",space,"LOGISTICS","AUDIT_CONTRACT_DRAFT","",20).json(),"0".repeat(64)));
        assertEquals(401,noSignature.status(),noSignature.text());

        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_version where space=?",Integer.class,space));
    }

    @Test void datasetsAreIdempotentAndTenantIsolated() throws Exception {
        String space=space("ds");
        String body=Json.write(Map.of("kind","UPS","name","原始仓库表",
            "tables",Map.of("raw_wms_package_scans",List.of(Map.of("tracking_id","1Z999AA10123456784"))),
            "seeds",Map.of()));
        var first=post("/internal/audit/datasets",body,"alice",space,"LOGISTICS","AUDIT_DATASET_IMPORT");
        assertEquals(200,first.status(),first.text());
        var second=post("/internal/audit/datasets",body,"alice",space,"LOGISTICS","AUDIT_DATASET_IMPORT");
        assertEquals(200,second.status(),second.text());
        assertEquals(first.json().path("dataset").asText(),second.json().path("dataset").asText());
        assertEquals(1,jdbc.queryForObject("select count(*) from dataset where space=?",Integer.class,space));

        var list=get("/internal/audit/datasets","alice",space,"LOGISTICS","AUDIT_DATASET_LIST");
        assertEquals(200,list.status(),list.text());
        assertFalse(list.json().isEmpty());

        String other=space("other");
        var otherList=get("/internal/audit/datasets","eve",other,"LOGISTICS","AUDIT_DATASET_LIST");
        assertEquals(200,otherList.status(),otherList.text());
        assertTrue(otherList.json().isEmpty(),otherList.text());
    }

    @Test void queueRequiresPublishedRun() throws Exception {
        String space=space("q");
        UUID run=UUID.randomUUID();
        UUID dataset=UUID.randomUUID();
        jdbc.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,?,?,?,?::jsonb,?,?)",
            dataset,"d","UPS","0".repeat(64),"{}","alice",space);
        jdbc.update("insert into audit_run(id,dataset_id,space,status) values(?,?,?,'RUNNING')",run,dataset,space);
        var body=Json.write(Map.of("view","page","filters",Map.of(),"offset",0,"limit",10));
        var response=post("/internal/audit/runs/"+run+"/queue",body,"alice",space,"LOGISTICS","AUDIT_QUEUE_READ");
        assertEquals(409,response.status(),response.text());
        assertEquals("INVALID_STATE",response.code(),response.text());
    }
}
