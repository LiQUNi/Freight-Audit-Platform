package com.example.freightaudit.document;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** 测试用过渡 authority：真实 HTTP 桩，可按调用顺序返回 ALLOW/DENY/UNAVAILABLE。 */
final class AuthorityStub {
    enum Mode{ALLOW,DENY_ROLE,DENY_MEMBER,UNAVAILABLE}
    static final AtomicInteger CALLS=new AtomicInteger();
    static final ConcurrentLinkedQueue<Mode> QUEUE=new ConcurrentLinkedQueue<>();
    static volatile Mode mode=Mode.ALLOW;
    private AuthorityStub(){}
    static void reset(Mode initial){mode=initial;CALLS.set(0);QUEUE.clear();}
    static HttpServer start(Mode initial){
        reset(initial);
        return startOnFreePort();
    }
    static HttpServer startOnFreePort(){
        try{
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/identity/verify",exchange->{
                CALLS.incrementAndGet();
                String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                var node=Json.parse(body);
                Mode effective=QUEUE.poll();
                if(effective==null)effective=mode;
                if(effective==Mode.UNAVAILABLE){
                    write(exchange,503,Map.of("schemaVersion","1.0","decision","DENY",
                        "reasonCode","IDENTITY_UNAVAILABLE","message","authority 不可用"));
                    return;
                }
                if(effective==Mode.DENY_MEMBER){
                    write(exchange,403,Map.of("schemaVersion","1.0","decision","DENY",
                        "reasonCode","MEMBERSHIP_REMOVED","message","成员权限已撤销"));
                    return;
                }
                if(effective==Mode.DENY_ROLE){
                    write(exchange,409,Map.of("schemaVersion","1.0","decision","DENY",
                        "reasonCode","ROLE_CHANGED","message","角色已变化"));
                    return;
                }
                var out=new LinkedHashMap<String,Object>();
                out.put("schemaVersion","1.0");
                out.put("operationId",node.path("operationId").asText(""));
                out.put("decision","ALLOW");
                out.put("reasonCode","");
                out.put("actor",node.path("actor").asText(""));
                var space=new LinkedHashMap<String,Object>();
                space.put("kind",node.path("space").path("kind").asText("ORGANIZATION"));
                space.put("id",node.path("space").path("id").asText(""));
                out.put("space",space);
                out.put("organizationRole",node.path("organizationRole").isNull()?null:node.path("organizationRole").asText(""));
                out.put("revocationEpoch",1);
                out.put("verifiedAt",java.time.Instant.now().toString());
                out.put("expiresAt",node.path("expiresAt").asText(""));
                write(exchange,200,out);
            });
            server.start();
            return server;
        }catch(IOException failure){throw new UncheckedIOException(failure);}
    }
    private static void write(com.sun.net.httpserver.HttpExchange exchange,int status,Map<String,Object> body){
        try{
            byte[] bytes=Json.write(body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }catch(IOException failure){throw new UncheckedIOException(failure);}
    }
}
