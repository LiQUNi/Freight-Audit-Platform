package com.example.freightaudit;

import com.example.freightaudit.ingestion.ModelGateway;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeepSeekGatewayTest {
    @Test void providerFailuresAreBoundedWithoutImplicitRetry() throws Exception {
        for(int status:new int[]{401,429,500,504}){
            var count=new java.util.concurrent.atomic.AtomicInteger();
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",e->{
                count.incrementAndGet();e.getRequestBody().readAllBytes();
                byte[] body="{\"error\":{\"message\":\"synthetic failure\",\"type\":\"test\"}}".getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().set("Content-Type","application/json");e.sendResponseHeaders(status,body.length);
                e.getResponseBody().write(body);e.close();
            });
            server.start();
            try{
                var gateway=new ModelGateway("test","http://127.0.0.1:"+server.getAddress().getPort(),"deepseek-v4-flash",ObservationRegistry.create(),new SimpleMeterRegistry(),java.time.Duration.ofSeconds(1));
                assertThrows(RuntimeException.class,()->gateway.generate("invoice","JSON","test"));
                assertEquals(1,count.get(),"No hidden supplier retry for "+status);
            }finally{server.stop(0);}
        }
        var slow=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        slow.createContext("/",e->{try{Thread.sleep(3000);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{e.close();}});
        slow.start();
        try{
            var gateway=new ModelGateway("test","http://127.0.0.1:"+slow.getAddress().getPort(),"deepseek-v4-flash",ObservationRegistry.create(),new SimpleMeterRegistry(),java.time.Duration.ofMillis(200));
            long began=System.nanoTime();
            assertThrows(RuntimeException.class,()->gateway.generate("invoice","JSON","test"));
            assertTrue((System.nanoTime()-began)/1_000_000<2500,"Timeout must bound the request");
        }finally{slow.stop(0);}
    }
    @Test void deepSeekWireFormatAndInvalidResponses() throws Exception {
        var input=new AtomicReference<String>();
        var finish=new AtomicReference<>("stop");
        var content=new AtomicReference<>("{\"amount\":23}");
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            assertEquals("/chat/completions",exchange.getRequestURI().getPath());
            assertEquals("Bearer local-test-only",exchange.getRequestHeaders().getFirst("Authorization"));
            input.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            String response=Json.write(java.util.Map.of("id","test","object","chat.completion","created",1,
                "model","deepseek-v4-flash","choices",java.util.List.of(java.util.Map.of("index",0,"finish_reason",finish.get(),
                    "message",java.util.Map.of("role","assistant","content",content.get()))),
                "usage",java.util.Map.of("prompt_tokens",10,"completion_tokens",5,"total_tokens",15)));
            byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,bytes.length);
            exchange.getResponseBody().write(bytes);exchange.close();
        });
        server.start();
        var metrics=new SimpleMeterRegistry();
        try{
            var gateway=new ModelGateway("local-test-only","http://127.0.0.1:"+server.getAddress().getPort(),
                "deepseek-v4-flash",ObservationRegistry.create(),metrics);
            assertEquals("{\"amount\":23}",gateway.generate("invoice","Extract totals","sample"));
            var payload=Json.parse(input.get());
            assertEquals("deepseek-v4-flash",payload.path("model").asText());
            assertEquals("disabled",payload.at("/thinking/type").asText());
            assertEquals("json_object",payload.at("/response_format/type").asText());
            assertEquals(2000,payload.path("max_tokens").asInt(),"approved per-call output budget");
            assertFalse(payload.has("max_completion_tokens"));
            assertEquals(10,metrics.get("audit.model.tokens").tag("direction","input").counter().count());
            finish.set("length");
            assertThrows(IllegalArgumentException.class,()->gateway.generate("tariff","JSON","sample"));
            finish.set("stop");content.set("   ");
            assertThrows(IllegalArgumentException.class,()->gateway.generate("dispute","JSON","sample"));
            content.set("[]");
            assertThrows(IllegalArgumentException.class,()->gateway.generate("invoice","JSON","sample"));
        }finally{server.stop(0);metrics.close();}
        var disabled=new ModelGateway("","https://api.deepseek.com","deepseek-v4-flash",ObservationRegistry.create(),new SimpleMeterRegistry());
        assertFalse(disabled.available());
    }
}
