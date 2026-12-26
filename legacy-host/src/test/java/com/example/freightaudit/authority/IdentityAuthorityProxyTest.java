package com.example.freightaudit.authority;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.Json;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * V3-03-C：宿主过渡 authority 端点只做原样转发（决定权已迁 identity）。
 * 覆盖转发原文、ALLOW 透传、DENY 状态/原因保留、不可达与未配置的 503。
 */
class IdentityAuthorityProxyTest {
    private HttpServer server;
    @AfterEach void stop(){if(server!=null)server.stop(0);}

    @Test void forwardsSignedEnvelopeAndKeepsAllowFields() throws Exception {
        var seen=new AtomicReference<String>();
        start(exchange->{
            seen.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            respond(exchange,200,"{\"schemaVersion\":\"1.0\",\"decision\":\"ALLOW\",\"actor\":\"alice\","
                +"\"space\":{\"kind\":\"ORGANIZATION\",\"id\":\"org:acme\"},\"organizationRole\":\"LOGISTICS\","
                +"\"revocationEpoch\":7}");
        });
        var authority=new IdentityAuthority("http://127.0.0.1:"+server.getAddress().getPort(),3000);
        String body="{\"schemaVersion\":\"1.0\",\"actor\":\"alice\",\"signature\":\"deadbeef\"}";
        Map<String,Object> allowed=authority.verify(body);
        assertEquals("ALLOW",allowed.get("decision"));
        assertEquals(7,((Number)allowed.get("revocationEpoch")).intValue());
        assertEquals(body,seen.get(),"宿主不改写信封，签名原文转发 identity");
    }

    @Test void denyAndFailureStatusesArePreserved() throws Exception {
        start(exchange->respond(exchange,409,"{\"decision\":\"DENY\",\"reasonCode\":\"ROLE_CHANGED\",\"message\":\"角色已变化\"}"));
        var authority=new IdentityAuthority("http://127.0.0.1:"+server.getAddress().getPort(),3000);
        var denied=assertThrows(InternalCallException.class,()->authority.verify("{}"));
        assertEquals(409,denied.status());
        assertEquals("ROLE_CHANGED",denied.code());
        assertEquals("角色已变化",denied.getMessage());
    }

    @Test void unavailableAndUnconfiguredAreClosed() throws Exception {
        start(exchange->respond(exchange,500,"{\"code\":\"IDENTITY_UNAVAILABLE\",\"message\":\"数据库不可用\"}"));
        var authority=new IdentityAuthority("http://127.0.0.1:"+server.getAddress().getPort(),3000);
        var unavailable=assertThrows(InternalCallException.class,()->authority.verify("{}"));
        assertEquals(503,unavailable.status());
        server.stop(0);server=null;
        var closed=assertThrows(InternalCallException.class,()->authority.verify("{}"));
        assertEquals(503,closed.status());
        assertEquals("IDENTITY_UNAVAILABLE",closed.code());
        var unconfigured=new IdentityAuthority("",3000);
        assertEquals(503,assertThrows(InternalCallException.class,()->unconfigured.verify("{}")).status());
    }

    private interface Handler { void handle(com.sun.net.httpserver.HttpExchange exchange) throws Exception; }
    private void start(Handler handler) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/identity/verify",exchange->{
            try{handler.handle(exchange);}
            catch(Exception failure){
                try{respond(exchange,500,"{\"message\":\"stub failure\"}");}catch(Exception ignored){}
            }
        });
        server.start();
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange,int status,String body) throws Exception {
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type","application/json");
        exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
