package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.document.domain.DocumentEventPublisher;
import com.example.freightaudit.document.extraction.ModelGateway;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-C / 02-03、02-06、02-08：同步合同文本/PDF 与旧账单提取迁入 document。
 * fake model 记录实际调用次数：正常 1 次、账单最多 3 次、交接重试 0 次新增；
 * 提取事实、不可变原件与候选投影所需的交接事件都在真实 PG 上断言。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef",
    "document.handoff-ms=3600000"})
class SyncExtractionTest extends DocumentTestSupport {
    static final String SECRET="test-secret-0123456789abcdef";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_sync");
    static{PG.start();}
    static final HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    static final AtomicInteger HOST_ATTEMPTS=new AtomicInteger();
    static final List<Map<String,Object>> EVENTS=new CopyOnWriteArrayList<>();
    static volatile boolean hostUp=true;
    static final HttpServer HOST=host();
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
        registry.add("document.host.url",()->"http://127.0.0.1:"+HOST.getAddress().getPort());
    }
    @Autowired FakeModel model;
    @Autowired DocumentEventPublisher publisher;
    @BeforeEach void reset(){
        AuthorityStub.reset(AuthorityStub.Mode.ALLOW);
        model.reset();hostUp=true;HOST_ATTEMPTS.set(0);EVENTS.clear();
    }

    @Test void contractTextWritesCandidateAndDeliversOnce() throws Exception {
        String space=space("sync-text");
        model.contract(validContract());
        var response=postJson("/internal/documents/contract-extractions",Map.of("text",CONTRACT_TEXT),space,"alice","LOGISTICS",
            "DOCUMENT_EXTRACT",digest("CONTRACT_TEXT\n"+CONTRACT_TEXT));
        assertEquals(200,response.status(),response.text());
        var body=response.json();
        UUID candidate=UUID.fromString(body.path("id").asText());
        assertTrue(body.path("fields").path("carrier").path("quote").asText().contains("CN"));
        assertEquals("LEGACY",body.path("processingStatus").asText());
        assertEquals("",body.path("sourceUrl").asText(),"粘贴条款保持旧页面文案");
        assertEquals(1,model.calls("tariff"));
        assertEquals("fake-model",jdbc.queryForObject("select model from tariff_candidate where id=?",String.class,candidate));
        assertEquals("tariff-1",jdbc.queryForObject("select prompt_version from tariff_candidate where id=?",String.class,candidate));
        assertEquals("LEGACY",jdbc.queryForObject("select parse_status from tariff_candidate where id=?",String.class,candidate));
        assertEquals("CONTRACT",jdbc.queryForObject("select purpose from tariff_candidate where id=?",String.class,candidate));
        assertEquals(1,jdbc.queryForObject("select count(*) from source_document where candidate_id=?",Integer.class,candidate));
        assertEquals(1,EVENTS.size(),"同步提取立即交付一次");
        assertEquals(candidate.toString(),EVENTS.getFirst().get("candidateId"));
        assertEquals("alice",EVENTS.getFirst().get("actor"));
        assertEquals("CONTRACT",EVENTS.getFirst().get("purpose"));
        assertEquals(1,jdbc.queryForObject("select count(*) from document_outbox where aggregate_id=? and published_at is not null",
            Integer.class,candidate));
        var original=get("/internal/documents/candidates/"+candidate+"/original",space,"alice","LOGISTICS","DOCUMENT_DOWNLOAD");
        assertEquals(200,original.status(),original.text());
        assertEquals(CONTRACT_TEXT,original.text());
    }

    @Test void contractTextRejectsUnverifiableQuotes() throws Exception {
        String space=space("sync-quote");
        model.contract(Json.write(Map.of("carrier",Map.of("value","CN","quote","原文没有这一句"))));
        var response=postJson("/internal/documents/contract-extractions",Map.of("text",CONTRACT_TEXT),space,"alice","LOGISTICS",
            "DOCUMENT_EXTRACT",digest("CONTRACT_TEXT\n"+CONTRACT_TEXT));
        assertEquals(400,response.status(),response.text());
        assertTrue(response.text().contains("未找到可回查的引用"),response.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_candidate where space=?",Integer.class,space));
    }

    @Test void contractTextWithoutModelKeepsManualPath() throws Exception {
        String space=space("sync-nomodel");
        model.unavailable();
        var response=postJson("/internal/documents/contract-extractions",Map.of("text",CONTRACT_TEXT),space,"alice","LOGISTICS",
            "DOCUMENT_EXTRACT",digest("CONTRACT_TEXT\n"+CONTRACT_TEXT));
        assertEquals(503,response.status(),response.text());
        assertTrue(response.text().contains("请人工录入"),response.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from tariff_candidate where space=?",Integer.class,space));
        assertEquals(0,model.calls("tariff"));
    }

    @Test void contractPdfStoresPagesAndDelivers() throws Exception {
        String space=space("sync-pdf");
        model.contract(validContract());
        byte[] bytes=pdf("CONTRACT CN-2026 FIRST 500G 28.00 SECOND 100G 4.00");
        var response=postFile("/internal/documents/contract-extractions:file","contract.pdf","application/pdf",bytes,
            space,"alice","LOGISTICS","DOCUMENT_EXTRACT");
        assertEquals(200,response.status(),response.text());
        var body=response.json();
        UUID candidate=UUID.fromString(body.path("id").asText());
        assertEquals("READY",body.path("processingStatus").asText());
        assertTrue(body.path("pagesUrl").asText().endsWith("/pages"));
        assertEquals(1,jdbc.queryForObject("select count(*) from tariff_candidate_page where candidate_id=?",Integer.class,candidate));
        assertEquals(1,model.calls("tariff"));
        assertEquals(1,EVENTS.size());
    }

    @Test void handoffRetryDoesNotCallModelAgain() throws Exception {
        String space=space("sync-retry");
        model.contract(validContract());
        hostUp=false;
        var response=postJson("/internal/documents/contract-extractions",Map.of("text",CONTRACT_TEXT),space,"alice","LOGISTICS",
            "DOCUMENT_EXTRACT",digest("CONTRACT_TEXT\n"+CONTRACT_TEXT));
        assertEquals(200,response.status(),"候选已提交，交付失败不影响已受理事实");
        UUID candidate=UUID.fromString(response.json().path("id").asText());
        assertEquals(0,jdbc.queryForObject("select count(*) from document_outbox where aggregate_id=? and published_at is not null",
            Integer.class,candidate));
        assertEquals(1,model.calls("tariff"),"交接失败不重做模型调用");
        hostUp=true;
        assertEquals(1,publisher.flush(),"宿主恢复后重试交付成功");
        assertEquals(1,model.calls("tariff"),"重试交付不新增模型调用");
    }

    @Test void billExtractionValidatesOnceAndKeepsSource() throws Exception {
        String space=space("bill-ok");
        model.bill(validInvoice());
        var response=postJson("/internal/documents/bill-extractions",Map.of("text",BILL_TEXT),space,"alice","REVIEWER",
            "DOCUMENT_EXTRACT",digest("BILL_TEXT\n"+BILL_TEXT));
        assertEquals(200,response.status(),response.text());
        UUID id=UUID.fromString(response.json().path("extraction_id").asText());
        assertEquals(1,model.calls("invoice"));
        assertEquals("VALIDATED",jdbc.queryForObject("select status from extraction where id=?",String.class,id));
        assertTrue(response.json().path("privacy_stats").isObject());
        var saved=get("/internal/documents/extractions/"+id,space,"alice","REVIEWER","DOCUMENT_STATUS");
        assertEquals(200,saved.status(),saved.text());
        assertTrue(saved.json().path("body").asText("").contains("INV-1"),saved.text());
        var original=get("/internal/documents/extractions/"+id+"/original",space,"alice","REVIEWER","DOCUMENT_DOWNLOAD");
        assertEquals(BILL_TEXT,original.text());
    }

    @Test void billExtractionRetriesThreeTimesThenFails() throws Exception {
        String space=space("bill-fail");
        model.bill(Json.write(Map.of("invoice_number","INV-1","invoice_date","2026-01-05")));
        var response=postJson("/internal/documents/bill-extractions",Map.of("text",BILL_TEXT),space,"alice","REVIEWER",
            "DOCUMENT_EXTRACT",digest("BILL_TEXT\n"+BILL_TEXT));
        assertEquals(400,response.status(),response.text());
        assertTrue(response.text().contains("缺少承运商"),response.text());
        assertEquals(3,model.calls("invoice"),"最多 3 次校验尝试，不绕过额度也不无限重试");
        UUID id=jdbc.queryForObject("select id from extraction where space=?",UUID.class,space);
        assertEquals("FAILED",jdbc.queryForObject("select status from extraction where id=?",String.class,id));
        assertFalse(jdbc.queryForObject("select error from extraction where id=?",String.class,id).isBlank());
        var original=get("/internal/documents/extractions/"+id+"/original",space,"alice","REVIEWER","DOCUMENT_DOWNLOAD");
        assertEquals(BILL_TEXT,original.text(),"失败仍保留原件字节");
    }

    @Test void capabilitiesReportModelAndPrivacyForHostButtons() throws Exception {
        String space=space("caps");
        var response=get("/internal/documents/capabilities",space,"alice","OWNER","DOCUMENT_STATUS");
        assertEquals(200,response.status(),response.text());
        assertTrue(response.json().path("model").asBoolean(),"模型密钥存在时宿主才显示提取入口");
        assertTrue(response.json().path("privacy").asBoolean());
        model.unavailable();
        var offline=get("/internal/documents/capabilities",space,"alice","OWNER","DOCUMENT_STATUS");
        assertFalse(offline.json().path("model").asBoolean());
    }

    static final String CONTRACT_TEXT="合同号 CN-2026，承运商 CN，中国至美国标准小包。首重500克28.00元，续重100克4.00元。";
    static final String BILL_TEXT="Invoice INV-1\nCarrier UPS\nTracking 1Z999\nBase 100.00 Fuel 10.00 Tax 2.20\nTotal 112.20\n";
    static String validContract(){
        return Json.write(Map.of(
            "carrier",Map.of("value","CN","quote","承运商 CN"),
            "contract",Map.of("value","CN-2026","quote","合同号 CN-2026"),
            "firstGrams",Map.of("value","500","quote","首重500克"),
            "stepGrams",Map.of("value","100","quote","续重100克"),
            "firstCents",Map.of("value","2800","quote","28.00")));
    }
    static String validInvoice(){
        return Json.write(Map.of("invoice_number","INV-1","carrier_name","UPS","invoice_date","2026-01-05",
            "items",List.of(Map.of("tracking_id","1Z999","billed_weight",500,"base_charge",100,
                "fuel_surcharge",10,"tax",2.2,"grand_total",112.2))));
    }
    static String digest(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }

    @TestConfiguration
    static class FakeModelConfig{
        @Bean @Primary FakeModel fakeModel(){return new FakeModel();}
    }
    static class FakeModel implements ModelGateway {
        private final Map<String,List<String>> responses=new ConcurrentHashMap<>();
        private final Map<String,AtomicInteger> counts=new ConcurrentHashMap<>();
        private volatile boolean available=true;
        void reset(){responses.clear();counts.clear();available=true;}
        void unavailable(){available=false;}
        void contract(String json){responses.computeIfAbsent("tariff",key->new CopyOnWriteArrayList<>()).add(json);}
        void bill(String json){responses.computeIfAbsent("invoice",key->new CopyOnWriteArrayList<>()).add(json);}
        int calls(String scene){var count=counts.get(scene);return count==null?0:count.get();}
        @Override public boolean available(){return available;}
        @Override public String model(){return "fake-model";}
        @Override public String generate(String scene,String instructions,String input){
            counts.computeIfAbsent(scene,key->new AtomicInteger()).incrementAndGet();
            var queue=responses.get(scene);
            if(queue==null||queue.isEmpty())throw new IllegalStateException("fake model 未配置响应："+scene);
            return queue.size()>1?queue.removeFirst():queue.getFirst();
        }
    }

    private static HttpServer host(){
        try{
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/document-events",exchange->{
                HOST_ATTEMPTS.incrementAndGet();
                byte[] body=exchange.getRequestBody().readAllBytes();
                String signature=exchange.getRequestHeaders().getFirst("X-Document-Signature");
                if(!hmac(body).equals(signature)){exchange.sendResponseHeaders(401,-1);exchange.close();return;}
                if(!hostUp){exchange.sendResponseHeaders(500,-1);exchange.close();return;}
                var event=Json.parse(new String(body,UTF_8));
                EVENTS.add(Json.MAPPER.convertValue(event.path("payload"),Map.class));
                byte[] response=Json.write(Map.of("status","CONSUMED","eventId",event.path("eventId").asText())).getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            server.start();
            return server;
        }catch(IOException failure){throw new UncheckedIOException(failure);}
    }
    private static String hmac(byte[] body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
