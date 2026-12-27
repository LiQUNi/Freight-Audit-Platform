package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.auditremote.AuditDeniedException;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.auditremote.AuditUnavailableException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/**
 * V3-04-C / 04-01：宿主 → audit 远程 facade 的信封与失败关闭。
 * 只验证传输契约（签名/摘要/状态映射），金额与状态机由 audit 模块的真实库测试覆盖。
 */
class AuditServiceClientTest {
    static final String SECRET="test-secret-audit-0123456789abcdef";

    @Test void getAndPostUseTheSameDigestRulesAsTheAuditGuard() throws Exception {
        try(var stub=new Stub()){
            var client=new AuditServiceClient(true,stub.url(),SECRET);
            var tenant=new TenantContext("org:c1","alice","LOGISTICS");
            client.contracts(tenant);
            assertEquals(sha256("GET /internal/audit/contracts"),stub.lastDigest.get());

            client.contractSearch(tenant,Map.of("carrier","UPS"));
            assertEquals(sha256("GET /internal/audit/contracts/search"),stub.lastDigest.get(),
                "查询串不参与授权摘要");

            String body="{\"carrier\":\"UPS\"}";
            client.draft(tenant,body);
            assertEquals(sha256(body),stub.lastDigest.get(),"写操作摘要覆盖请求体");
            assertEquals("legacy-host",stub.lastCaller.get());
            assertEquals("AUDIT_CONTRACT_DRAFT",stub.lastAction.get());
            assertEquals("alice",stub.lastActor.get());
            assertEquals("org:c1",stub.lastSpace.get());
            assertEquals(expectedSignature(stub.lastEnvelope.get()),stub.lastSignature.get(),
                "签名串与 AUTH 契约一致（角色不参与）");
        }
    }

    @Test void outageClosesWith503AndDeniedKeepsStatus() throws Exception {
        try(var stub=new Stub()){
            var tenant=new TenantContext("org:c2","alice","LOGISTICS");
            var replies=new com.example.freightaudit.auditremote.AuditReplies();
            stub.status=503;
            var down=new AuditServiceClient(true,stub.url(),SECRET);
            var failure=assertThrows(AuditUnavailableException.class,()->replies.list(down.contracts(tenant)));
            assertTrue(failure.getMessage().contains("相关源事实"),"5xx 保留 audit 的中文原因："+failure.getMessage());

            stub.status=409;
            var denied=new AuditServiceClient(true,stub.url(),SECRET);
            var conflict=assertThrows(AuditDeniedException.class,()->replies.object(denied.contracts(tenant)));
            assertEquals(409,conflict.status());
            assertEquals("相关源事实正在更新或复算，请待完成或取消后重试",conflict.getMessage());
        }
    }

    @Test void disabledOrUnconfiguredNeverFallsBackToLocalWrites() throws Exception {
        try(var stub=new Stub()){
            var tenant=new TenantContext("org:c3","alice","LOGISTICS");
            assertFalse(new AuditServiceClient(false,stub.url(),SECRET).enabled());
            assertFalse(new AuditServiceClient(true,stub.url(),"").enabled());
            assertThrows(AuditUnavailableException.class,
                ()->new AuditServiceClient(false,stub.url(),SECRET).contracts(tenant));
        }
    }

    @Test void multipartPartsCarryThePartNameAndFilename() throws Exception {
        try(var stub=new Stub()){
            var client=new AuditServiceClient(true,stub.url(),SECRET);
            var tenant=new TenantContext("org:c4","alice","LOGISTICS");
            var warehouse=new AuditServiceClient.Part("warehouse","warehouse.csv","text/csv",
                "运单号\nCN001\n".getBytes(StandardCharsets.UTF_8));
            var bills=new AuditServiceClient.Part("bills","bills.csv","text/csv",
                "账单号\nOCT1\n".getBytes(StandardCharsets.UTF_8));
            client.relationsPreview(tenant,"CN","C-E04",warehouse,bills);
            String body=new String(stub.lastBody.get(),StandardCharsets.UTF_8);
            assertTrue(body.contains("name=\"warehouse\"; filename=\"warehouse.csv\""),body);
            assertTrue(body.contains("name=\"bills\"; filename=\"bills.csv\""),body);
            assertTrue(body.contains("name=\"carrier\"\r\n\r\nCN"),body);
        }
    }

    private static String sha256(String text){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
    /** 重算期望签名：caller|operation|actor|space|action|digest|issued|expires|nonce。 */
    private static String expectedSignature(String envelope){
        var node=com.example.freightaudit.Json.parse(envelope);
        String canonical=String.join("|","legacy-host",node.path("operationId").asText(),node.path("actor").asText(),
            node.path("space").path("id").asText(),node.path("action").asText(),node.path("requestDigest").asText(),
            node.path("issuedAt").asText(),node.path("expiresAt").asText(),node.path("nonce").asText());
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    /** 过渡 audit 桩：记录信封/摘要，按状态码返回最小 JSON。 */
    static final class Stub implements AutoCloseable {
        final HttpServer server;
        final AtomicReference<String> lastEnvelope=new AtomicReference<>(),lastSignature=new AtomicReference<>(),
            lastDigest=new AtomicReference<>(),lastCaller=new AtomicReference<>(),lastAction=new AtomicReference<>(),
            lastActor=new AtomicReference<>(),lastSpace=new AtomicReference<>();
        final AtomicReference<byte[]> lastBody=new AtomicReference<>(new byte[0]);
        volatile int status=200;
        Stub(){
            try{
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                server.createContext("/",this::handle);
                server.start();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        @Override public void close(){server.stop(0);}
        private void handle(HttpExchange exchange) throws IOException {
            String envelope=exchange.getRequestHeaders().getFirst("X-Audit-Envelope");
            lastEnvelope.set(envelope);
            lastSignature.set(exchange.getRequestHeaders().getFirst("X-Audit-Signature"));
            if(envelope!=null){
                var node=com.example.freightaudit.Json.parse(envelope);
                lastCaller.set(node.path("callerService").asText());
                lastAction.set(node.path("action").asText());
                lastActor.set(node.path("actor").asText());
                lastSpace.set(node.path("space").path("id").asText());
                lastDigest.set(node.path("requestDigest").asText());
            }
            lastBody.set(exchange.getRequestBody().readAllBytes());
            byte[] body=(status>=400
                ?"{\"code\":\"SOURCE_CONFLICT\",\"detail\":\"相关源事实正在更新或复算，请待完成或取消后重试\"}"
                :"[]").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }
    }
}
