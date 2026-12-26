package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.Json;
import com.example.freightaudit.document.RemoteCallException;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** V3-02-B：facade 信封签名/摘要与远程回复保持（不构造本地候选、不吞上游错误）。 */
class RemoteDocumentClientTest {
    static final String SECRET="test-secret-0123456789abcdef";
    static final AtomicReference<String> BODY=new AtomicReference<>();
    static final AtomicReference<String> ENVELOPE=new AtomicReference<>();

    @Test void uploadSignsActorSpaceRoleAndOriginalDigest(){
        try(var stub=new Stub(200,"{\"status\":\"QUEUED\",\"taskId\":\"t\"}")){
            var client=new RemoteDocumentClient(stub.url(),SECRET);
            var tenant=new TenantContext("org:acme","alice","LOGISTICS");
            byte[] bytes="%PDF-1.4 synthetic".getBytes(UTF_8);
            var reply=client.upload(tenant,"CONTRACT_PDF","c.pdf","application/pdf",bytes,Map.of());
            assertEquals(200,reply.status());
            var envelope=Json.parse(ENVELOPE.get());
            assertEquals("legacy-host",envelope.path("callerService").asText());
            assertEquals("alice",envelope.path("actor").asText());
            assertEquals("org:acme",envelope.path("space").path("id").asText());
            assertEquals("ORGANIZATION",envelope.path("space").path("kind").asText());
            assertEquals("LOGISTICS",envelope.path("organizationRole").asText());
            assertEquals("DOCUMENT_UPLOAD",envelope.path("action").asText());
            assertEquals(sha256(bytes),envelope.path("requestDigest").asText(),"单件受理摘要为原件字节 SHA-256");
            String canonical=String.join("|",envelope.path("callerService").asText(),envelope.path("operationId").asText(),
                envelope.path("actor").asText(),envelope.path("space").path("id").asText(),
                envelope.path("action").asText(),envelope.path("requestDigest").asText(),
                envelope.path("issuedAt").asText(),envelope.path("expiresAt").asText(),envelope.path("nonce").asText());
            assertTrue(BODY.get().contains("filename=\"c.pdf\""));
            assertTrue(stub.signature().equals(hmac(canonical)),"签名覆盖冻结字段串");
        }
    }

    @Test void upstreamErrorIsPassedThrough() throws Exception {
        try(var stub=new Stub(409,"{\"code\":\"ROLE_CHANGED\",\"message\":\"角色已变化\"}")){
            var client=new RemoteDocumentClient(stub.url(),SECRET);
            var reply=client.get(new TenantContext("org:acme","alice","LOGISTICS"),
                "/internal/documents/tasks?limit=10","DOCUMENT_STATUS");
            assertEquals(409,reply.status());
            assertTrue(new String(reply.body(),UTF_8).contains("ROLE_CHANGED"));
        }
    }

    @Test void syncExtractionSignsContentDigestAndAction(){
        try(var stub=new Stub(200,"{\"id\":\"c1\",\"fields\":{},\"processingStatus\":\"LEGACY\",\"sourceUrl\":\"\"}")){
            var client=new RemoteDocumentClient(stub.url(),SECRET);
            var tenant=new TenantContext("org:acme","alice","LOGISTICS");
            String text="首重500克28.00元";
            assertEquals(200,client.extractContractText(tenant,text).status());
            var envelope=Json.parse(ENVELOPE.get());
            assertEquals("DOCUMENT_EXTRACT",envelope.path("action").asText());
            assertEquals(sha256(("CONTRACT_TEXT\n"+text).getBytes(UTF_8)),envelope.path("requestDigest").asText(),
                "文本摘要覆盖实际条款，避免同路径复用签名");
            assertTrue(Json.parse(BODY.get()).path("text").asText().contains("28.00"),BODY.get());
        }
    }

    @Test void extractionReadAndListUseRequestDigest(){
        try(var stub=new Stub(200,"[]")){
            var client=new RemoteDocumentClient(stub.url(),SECRET);
            var tenant=new TenantContext("org:acme","alice","REVIEWER");
            assertEquals(200,client.extractions(tenant,10).status());
            var envelope=Json.parse(ENVELOPE.get());
            assertEquals("DOCUMENT_STATUS",envelope.path("action").asText());
            assertEquals(sha256("GET /internal/documents/extractions?limit=10".getBytes(UTF_8)),
                envelope.path("requestDigest").asText());
        }
    }

    @Test void unreachableDocumentServiceClosesAttempt() {
        var client=new RemoteDocumentClient("http://127.0.0.1:1",SECRET);
        assertThrows(RemoteCallException.class,()->client.get(new TenantContext("org:acme","alice","LOGISTICS"),
            "/internal/documents/tasks","DOCUMENT_STATUS"));
    }

    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
    private static String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(UTF_8)));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    /** 单请求桩：记录正文与签名，按构造参数返回。 */
    static final class Stub implements AutoCloseable {
        private final HttpServer server;
        private final AtomicReference<String> signature=new AtomicReference<>();
        Stub(int status,String response){
            try{
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                server.createContext("/",exchange->{
                    byte[] body=exchange.getRequestBody().readAllBytes();
                    BODY.set(new String(body,UTF_8));
                    ENVELOPE.set(exchange.getRequestHeaders().getFirst("X-Audit-Envelope"));
                    signature.set(exchange.getRequestHeaders().getFirst("X-Audit-Signature"));
                    byte[] bytes=response.getBytes(UTF_8);
                    exchange.getResponseHeaders().add("Content-Type","application/json");
                    exchange.sendResponseHeaders(status,bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
                server.start();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        String signature(){return signature.get();}
        @Override public void close(){server.stop(0);}
    }
}
