package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * V3-03-C / V3-03-04：宿主 identity 客户端按契约签名（与 identity 校验同串）、3 s 关闭、
 * 拒绝保留 reasonCode、不可达/未配置抛 {@link IdentityUnavailableException}（不降级放行）。
 */
class HttpIdentityDirectoryTest {
    static final String SECRET="test-secret-0123456789abcdef";
    private HttpServer server;
    private final List<JsonNode> received=new CopyOnWriteArrayList<>();
    @AfterEach void stop(){if(server!=null)server.stop(0);}

    @Test void authenticateSignsCanonicalAndMapsAllow() throws Exception {
        start(exchange->{
            JsonNode body=read(exchange);
            assertEquals("IDENTITY_AUTHENTICATE",body.path("action").asText());
            assertEquals("alice",body.path("actor").asText());
            assertEquals("legacy-host",body.path("callerService").asText());
            assertTrue(verifySignature(body),"签名串必须与 identity 校验的 canonical 完全一致");
            assertEquals("s3cret-pass",body.path("payload").path("password").asText());
            respond(exchange,200,"{\"schemaVersion\":\"1.0\",\"decision\":\"ALLOW\",\"actor\":\"alice\","
                +"\"platformRole\":\"OWNER\",\"enabled\":true,"
                +"\"spaces\":[{\"kind\":\"PERSONAL\",\"id\":\"user:alice\",\"role\":null}]}");
        });
        var directory=new HttpIdentityDirectory(base(),SECRET,3000);
        var resolved=directory.authenticate("alice","s3cret-pass");
        assertEquals("user:alice",resolved.space());
        assertEquals("OWNER",resolved.platformRole());
        assertNull(resolved.organizationRole());
    }

    @Test void denyAndUnavailableAreClosed() throws Exception {
        start(exchange->respond(exchange,200,
            "{\"decision\":\"DENY\",\"reasonCode\":\"BAD_CREDENTIALS\",\"message\":\"用户名或密码错误\"}"));
        var directory=new HttpIdentityDirectory(base(),SECRET,3000);
        var denied=assertThrows(IdentityDeniedException.class,()->directory.authenticate("alice","wrong"));
        assertEquals(401,denied.status());
        assertEquals("BAD_CREDENTIALS",denied.code());
        server.stop(0);server=null;
        assertThrows(IdentityUnavailableException.class,()->directory.authenticate("alice","x"));
        assertThrows(IdentityUnavailableException.class,()->new HttpIdentityDirectory("",SECRET,3000)
            .resolve("alice","PERSONAL",null,null));
    }

    @Test void disabledAccountAndDownstreamFailureKeepCodes() throws Exception {
        start(exchange->{
            if(exchange.getRequestURI().getPath().endsWith("/space/resolve"))
                respond(exchange,409,"{\"code\":\"SPACE_MISMATCH\",\"message\":\"账号或工作空间权限已失效\"}");
            else respond(exchange,503,"{\"code\":\"IDENTITY_UNAVAILABLE\",\"message\":\"数据库不可用\"}");
        });
        var directory=new HttpIdentityDirectory(base(),SECRET,3000);
        var mismatch=assertThrows(IdentityDeniedException.class,()->directory.resolve("alice","ORGANIZATION","org:acme","MANAGER"));
        assertEquals(409,mismatch.status());
        assertEquals("SPACE_MISMATCH",mismatch.code());
        assertThrows(IdentityUnavailableException.class,()->directory.users("admin"));
    }

    @Test void directoryWritesCarryIdempotencyKeysAndActor() throws Exception {
        start(exchange->{
            JsonNode body=read(exchange);
            String action=body.path("action").asText();
            assertFalse(body.path("payload").path("idempotencyKey").asText("").isBlank(),action+" 必须带幂等键");
            assertTrue(verifySignature(body),action+" 签名必须有效");
            if("IDENTITY_MEMBERSHIP_REMOVE".equals(action))
                respond(exchange,200,"{\"ok\":true}");
            else respond(exchange,409,"{\"code\":\"DUPLICATE_REQUEST\",\"message\":\"该用户名已被使用，请更换用户名或直接登录。\"}");
        });
        var directory=new HttpIdentityDirectory(base(),SECRET,3000);
        var duplicate=assertThrows(IdentityDeniedException.class,
            ()->directory.register("alice","alice","password-123","key-1"));
        assertEquals(409,duplicate.status());
        assertTrue(directory.removeMember("boss","org:acme","bob","key-2").containsKey("ok"));
    }

    @Test void resolveReturnsVerifiedSpaceAndPlatformRole() throws Exception {
        start(exchange->{
            JsonNode body=read(exchange);
            assertTrue(verifySignature(body));
            assertEquals("ORGANIZATION",body.path("payload").path("space").path("kind").asText());
            respond(exchange,200,"{\"decision\":\"ALLOW\",\"space\":{\"kind\":\"ORGANIZATION\",\"id\":\"org:acme\"},"
                +"\"organizationRole\":\"LOGISTICS\",\"platformRole\":\"OWNER\",\"revocationEpoch\":4}");
        });
        var directory=new HttpIdentityDirectory(base(),SECRET,3000);
        var resolved=directory.resolve("alice","ORGANIZATION","org:acme","LOGISTICS");
        assertEquals("org:acme",resolved.space());
        assertEquals("LOGISTICS",resolved.organizationRole());
        assertEquals("OWNER",resolved.platformRole());
        assertEquals(4,resolved.revocationEpoch());
    }

    private interface Handler { void handle(com.sun.net.httpserver.HttpExchange exchange) throws Exception; }
    private void start(Handler handler) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/identity",exchange->{
            try{handler.handle(exchange);}
            catch(Exception failure){
                try{respond(exchange,500,"{\"code\":\"INTERNAL\",\"message\":\"stub failure\"}");}catch(Exception ignored){}
            }
        });
        server.start();
    }
    private String base(){return "http://127.0.0.1:"+server.getAddress().getPort();}
    private JsonNode read(com.sun.net.httpserver.HttpExchange exchange){
        try{
            JsonNode node=Json.parse(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            received.add(node);
            return node;
        }catch(Exception failure){
            throw new IllegalStateException(failure);
        }
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange,int status,String body) throws Exception {
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type","application/json");
        exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
    static boolean verifySignature(JsonNode body){
        String canonical=String.join("|",body.path("callerService").asText(),body.path("operationId").asText(),
            body.path("actor").asText(),body.path("space").path("id").asText(),body.path("action").asText(),
            body.path("requestDigest").asText(),body.path("issuedAt").asText(),body.path("expiresAt").asText(),
            body.path("nonce").asText());
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            String expected=HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                body.path("signature").asText("").getBytes(StandardCharsets.UTF_8));
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
