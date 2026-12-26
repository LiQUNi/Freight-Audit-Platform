package com.example.freightaudit.document;

import static org.junit.jupiter.api.Assertions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.document.domain.DocumentEventPublisher;
import com.example.freightaudit.document.domain.DocumentTaskWorker;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-B / 02-05：ExtractionReady 事务 outbox → 宿主 inbox。
 * 覆盖正常交付、宿主不可用→FAILED→重试、消费后响应丢失（重试幂等）、重复发布不产生第二份。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef",
    "document.handoff-ms=3600000"})
class DocumentHandoffTest extends DocumentTestSupport {
    static final String SECRET="test-secret-0123456789abcdef";
    enum HostMode{OK,DUPLICATE,FAIL,LOST}
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_handoff");
    static{PG.start();}
    static final AtomicInteger ATTEMPTS=new AtomicInteger();
    static final Map<String,Integer> RECEIVED=new ConcurrentHashMap<>();
    static volatile HostMode hostMode=HostMode.OK;
    static final HttpServer HOST=host();
    static final HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        DocumentTestSupport.datasource(registry,PG,AUTHORITY);
        registry.add("document.host.url",()->"http://127.0.0.1:"+HOST.getAddress().getPort());
    }
    @Autowired DocumentTaskWorker worker;
    @Autowired DocumentEventPublisher publisher;
    @BeforeEach void reset(){
        AuthorityStub.reset(AuthorityStub.Mode.ALLOW);
        hostMode=HostMode.OK;ATTEMPTS.set(0);RECEIVED.clear();
    }

    @Test void handoffDeliveredOnlyAfterHostAcks() throws Exception {
        String space=space("handoff");
        UUID task=uploadReady(space,"V3-02 HANDOFF 28.00");
        assertEquals("PENDING",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        assertEquals(1,publisher.flush());
        assertEquals("DELIVERED",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        assertNotNull(jdbc.queryForObject("select published_at from document_outbox where aggregate_id=?",java.sql.Timestamp.class,task));
        assertEquals(1,RECEIVED.size(),"同一事件只交付一次");
        assertEquals(0,publisher.flush(),"已发布事件不再出现在待发队列");
    }

    @Test void hostOutageKeepsFailedThenRetries() throws Exception {
        String space=space("outage");
        UUID task=uploadReady(space,"V3-02 OUTAGE 28.00");
        hostMode=HostMode.FAIL;
        assertEquals(0,publisher.flush());
        assertEquals("FAILED",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        assertEquals(1,jdbc.queryForObject("select handoff_attempts from document_task where id=?",Integer.class,task));
        hostMode=HostMode.OK;
        assertEquals(1,publisher.flush(),"宿主恢复后重试成功");
        assertEquals("DELIVERED",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
    }

    @Test void lostResponseRetriesIdempotently() throws Exception {
        String space=space("lost");
        UUID task=uploadReady(space,"V3-02 LOST 28.00");
        hostMode=HostMode.LOST;
        assertEquals(0,publisher.flush(),"响应丢失按失败处理");
        assertEquals("FAILED",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        hostMode=HostMode.DUPLICATE;
        assertEquals(1,publisher.flush(),"宿主幂等重复确认后推进 DELIVERED");
        assertEquals("DELIVERED",jdbc.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        assertEquals(2,ATTEMPTS.get(),"同一事件重试两次");
        assertEquals(1,RECEIVED.size(),"宿主只保留一份已消费事件");
        assertEquals(1,jdbc.queryForObject("select count(*) from document_outbox where aggregate_id=?",Integer.class,task));
    }

    private UUID uploadReady(String space,String text) throws Exception {
        var uploaded=upload("CONTRACT_PDF","contract.pdf","application/pdf",pdf(text),space,"alice","LOGISTICS");
        assertEquals(200,uploaded.status(),uploaded.text());
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        assertTrue(worker.processOne());
        assertEquals("READY",jdbc.queryForObject("select status from document_task where id=?",String.class,task));
        return task;
    }

    private static HttpServer host(){
        try{
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/document-events",exchange->{
                ATTEMPTS.incrementAndGet();
                byte[] body=exchange.getRequestBody().readAllBytes();
                String signature=exchange.getRequestHeaders().getFirst("X-Document-Signature");
                if(!hmac(body).equals(signature)){
                    exchange.sendResponseHeaders(401,-1);exchange.close();return;
                }
                String eventId=Json.parse(new String(body,UTF_8)).path("eventId").asText("");
                HostMode mode=hostMode;
                if(mode==HostMode.FAIL){exchange.sendResponseHeaders(500,-1);exchange.close();return;}
                if(mode==HostMode.LOST){
                    RECEIVED.put(eventId,RECEIVED.getOrDefault(eventId,0)+1);
                    exchange.close();return;
                }
                boolean duplicate=RECEIVED.containsKey(eventId);
                RECEIVED.put(eventId,RECEIVED.getOrDefault(eventId,0)+1);
                byte[] response=Json.write(Map.of("status",duplicate?"DUPLICATE":"CONSUMED","eventId",eventId)).getBytes(UTF_8);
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
    static String sha256(byte[] body){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
