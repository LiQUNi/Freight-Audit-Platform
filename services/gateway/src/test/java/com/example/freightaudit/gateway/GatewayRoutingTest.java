package com.example.freightaudit.gateway;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * V3-03-06：入口真实路由（前缀剥离）、上传/下载流式转发、上游未配置/关闭 502、响应超时 504、
 * 健康分区（identity DOWN 时 document/host 与入口自身仍 UP）。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayRoutingTest {
    static final HttpServer HOST=server();
    static final HttpServer DOCUMENT=server();
    static final int CLOSED_PORT=closedPort();
    static final CopyOnWriteArrayList<String> HOST_PATHS=new CopyOnWriteArrayList<>();
    @LocalServerPort int port;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    static HttpServer server(){
        try{
            HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.start();
            return server;
        }catch(Exception failure){
            throw new IllegalStateException(failure);
        }
    }
    static int closedPort(){
        try(var socket=new ServerSocket(0)){return socket.getLocalPort();}
        catch(Exception failure){throw new IllegalStateException(failure);}
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){
        HOST.createContext("/",exchange->{
            HOST_PATHS.add(exchange.getRequestURI().getPath());
            if(exchange.getRequestURI().getPath().equals("/slow")){
                try{Thread.sleep(2500);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
            }
            if(exchange.getRequestURI().getPath().equals("/redirect")){
                exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:"+HOST.getAddress().getPort()+"/tasks?run=1");
                exchange.sendResponseHeaders(302,-1);
                exchange.close();
                return;
            }
            byte[] request=exchange.getRequestBody().readAllBytes();
            byte[] body=request.length>0?request:"host".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Upstream","host");
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        DOCUMENT.createContext("/",exchange->{
            exchange.getResponseHeaders().add("X-Upstream","document");
            byte[] body=("doc:"+exchange.getRequestURI().getPath()).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        registry.add("gateway.host-url",()->"http://127.0.0.1:"+HOST.getAddress().getPort());
        registry.add("gateway.document-url",()->"http://127.0.0.1:"+DOCUMENT.getAddress().getPort());
        registry.add("gateway.identity-url",()->"http://127.0.0.1:"+CLOSED_PORT);
        registry.add("gateway.response-timeout-ms",()->"2000");
    }
    @AfterAll static void stop(){
        HOST.stop(0);DOCUMENT.stop(0);
    }

    @Test void routesByPrefixAndStripsServiceMount() throws Exception {
        var host=client.send(get("/api/organizations"),HttpResponse.BodyHandlers.ofString());
        assertEquals("host",host.headers().firstValue("X-Upstream").orElse(""));
        assertEquals("/api/organizations",HOST_PATHS.getLast());
        var document=client.send(get("/document/internal/documents/extractions?limit=5"),HttpResponse.BodyHandlers.ofString());
        assertEquals("document",document.headers().firstValue("X-Upstream").orElse(""));
        assertEquals("doc:/internal/documents/extractions",document.body());
    }

    @Test void streamsUploadAndDownloadBodies() throws Exception {
        byte[] payload=new byte[512*1024];
        for(int i=0;i<payload.length;i++)payload[i]=(byte)(i%251);
        var response=client.send(HttpRequest.newBuilder(uri("/internal/documents/receipts"))
            .header("Content-Type","application/octet-stream")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build(),HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200,response.statusCode());
        assertArrayEquals(payload,response.body(),"上传字节必须原样转发，下载按流式返回");
    }

    @Test void forwardsMultipartUploadsWithoutConsumingTheBody() throws Exception {
        String boundary="----e04boundary";
        String body="--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"rates.xlsx\"\r\n"
            +"Content-Type: application/octet-stream\r\n\r\nE04-RATE-BYTES\r\n--"+boundary+"--\r\n";
        var response=client.send(HttpRequest.newBuilder(uri("/api/tariffs/x/attachments"))
            .header("Content-Type","multipart/form-data; boundary="+boundary)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());
        assertEquals(body,response.body(),"multipart 必须原样转发，不能被入口的 multipart 解析消费");
    }

    @Test void connectFailureAndTimeoutMapTo502And504() throws Exception {
        var unavailable=client.send(get("/identity/internal/identity/spaces"),HttpResponse.BodyHandlers.ofString());
        assertEquals(502,unavailable.statusCode());
        assertTrue(unavailable.body().contains("UPSTREAM_UNAVAILABLE"));
        var slow=client.send(get("/slow"),HttpResponse.BodyHandlers.ofString());
        assertEquals(504,slow.statusCode());
        assertTrue(slow.body().contains("UPSTREAM_TIMEOUT"));
    }

    @Test void healthIsPartitionedPerUpstream() throws Exception {
        var health=client.send(get("/health"),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,health.statusCode());
        assertTrue(health.body().contains("\"status\":\"UP\""));
        var upstreams=client.send(get("/health/upstreams"),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,upstreams.statusCode());
        assertTrue(upstreams.body().contains("\"status\":\"UP\""),"入口自身健康不因单个上游 DOWN 变化");
        assertTrue(upstreams.body().contains("\"host\":{\"configured\":true,\"up\":true}"));
        assertTrue(upstreams.body().contains("\"document\":{\"configured\":true,\"up\":true}"));
        assertTrue(upstreams.body().contains("\"identity\":{\"configured\":true,\"up\":false}"),
            "identity DOWN 只影响该上游，document 与其他页面不被误报");
    }

    @Test void rewritesAbsoluteRedirectsToEntryAddress() throws Exception {
        var response=client.send(get("/redirect"),HttpResponse.BodyHandlers.ofString());
        assertEquals(302,response.statusCode());
        assertEquals("http://127.0.0.1:"+port+"/tasks?run=1",response.headers().firstValue("Location").orElse(""),
            "上游绝对跳转必须改写为入口地址，不能把内部端口暴露给浏览器");
    }

    private HttpRequest get(String path){return HttpRequest.newBuilder(uri(path)).GET().build();}
    private URI uri(String path){return URI.create("http://127.0.0.1:"+port+path);}
}
