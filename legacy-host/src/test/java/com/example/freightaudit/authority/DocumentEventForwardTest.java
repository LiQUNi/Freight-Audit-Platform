package com.example.freightaudit.authority;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/**
 * V3-04-C3 / 04-01：audit.remote.enabled 时 ExtractionReady 原样转发给 audit。
 * 断言宿主不落本地事实、签名透传、audit 拒绝/失联时关闭交付。
 */
class DocumentEventForwardTest {
    static final String SECRET="test-secret-audit-0123456789abcdef";

    @Test void enabledModeForwardsSignedEventWithoutLocalWrite() throws Exception {
        try(var stub=new Stub()){
            var inbox=inbox(stub);
            String body=event();
            var result=inbox.receive(body.getBytes(StandardCharsets.UTF_8),hmac(body));
            assertEquals("CONSUMED",result.get("status"));
            assertEquals("/internal/audit/document-events",stub.lastPath.get());
            assertEquals(body,stub.lastBody.get());
            assertEquals(hmac(body),stub.lastSignature.get(),"原签名必须透传，audit 用同一密钥验签");
        }
    }

    @Test void auditRejectionAndOutageCloseDelivery() throws Exception {
        try(var stub=new Stub()){
            var inbox=inbox(stub);
            String body=event();
            stub.status=409;
            stub.response="{\"status\":\"REJECTED\",\"reasonCode\":\"DUPLICATE_REQUEST\",\"message\":\"同事件标识载荷不同，拒绝覆盖\"}";
            var conflict=assertThrows(InternalCallException.class,()->inbox.receive(body.getBytes(StandardCharsets.UTF_8),hmac(body)));
            assertEquals(409,conflict.status());
            assertEquals("DUPLICATE_REQUEST",conflict.code());

            stub.status=503;
            stub.response="{\"status\":\"REJECTED\",\"reasonCode\":\"AUDIT_UNAVAILABLE\",\"message\":\"事件共享密钥未配置，已拒绝交付\"}";
            var outage=assertThrows(InternalCallException.class,()->inbox.receive(body.getBytes(StandardCharsets.UTF_8),hmac(body)));
            assertEquals(503,outage.status());
            assertEquals("AUDIT_UNAVAILABLE",outage.code());
        }
    }

    @Test void invalidSignatureNeverReachesAudit() throws Exception {
        try(var stub=new Stub()){
            var inbox=inbox(stub);
            String body=event();
            var rejected=assertThrows(InternalCallException.class,()->inbox.receive(body.getBytes(StandardCharsets.UTF_8),"0".repeat(64)));
            assertEquals(401,rejected.status());
            assertNull(stub.lastPath.get(),"验签失败不得转发");
        }
    }

    private static DocumentEventInbox inbox(Stub stub){
        var client=new AuditServiceClient(true,stub.url(),SECRET);
        return new DocumentEventInbox(null,SECRET,client,new AuditReplies(),null,true);
    }
    private static String event(){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("candidateId",UUID.randomUUID().toString());
        payload.put("extractionId",UUID.randomUUID().toString());
        payload.put("sourceDocumentId",UUID.randomUUID().toString());
        payload.put("sourceSha256","a".repeat(64));
        payload.put("parseStatus","READY");
        payload.put("sourceKind","PDF");
        payload.put("purpose","CONTRACT");
        var event=new LinkedHashMap<String,Object>();
        event.put("eventId",UUID.randomUUID().toString());
        event.put("eventType","ExtractionReady");
        event.put("schemaVersion","1.0");
        event.put("producer","document");
        event.put("aggregateId",payload.get("extractionId"));
        event.put("space","org:forward");
        event.put("payload",payload);
        return Json.write(event);
    }
    private static String hmac(String body){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    /** audit 桩：记录转发路径/载荷/签名，按 status 返回最小 JSON。 */
    static final class Stub implements AutoCloseable {
        final HttpServer server;
        final AtomicReference<String> lastPath=new AtomicReference<>(),lastBody=new AtomicReference<>(),lastSignature=new AtomicReference<>();
        volatile int status=200;
        volatile String response="{\"status\":\"CONSUMED\",\"eventId\":\""+UUID.randomUUID()+"\"}";
        Stub(){
            try{
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                server.createContext("/",this::handle);
                server.start();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        @Override public void close(){server.stop(0);}
        private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
            lastPath.set(exchange.getRequestURI().getPath());
            lastSignature.set(exchange.getRequestHeaders().getFirst("X-Document-Signature"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body=response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }
    }
}
