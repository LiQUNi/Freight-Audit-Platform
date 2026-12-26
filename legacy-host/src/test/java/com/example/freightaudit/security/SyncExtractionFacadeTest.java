package com.example.freightaudit.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.example.freightaudit.Json;
import com.example.freightaudit.boundary.DocumentIntake;
import com.example.freightaudit.boundary.ExtractionEvidence;
import com.example.freightaudit.boundary.IdentityAccess;
import com.example.freightaudit.contract.ContractExtractionApplicationService;
import com.example.freightaudit.contract.DocumentTaskWorker;
import com.example.freightaudit.document.RemoteCallException;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.web.ContractExtraction;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * V3-02-C / 02-06、02-08：远程模式下同步合同提取由 document 执行，宿主只保留会话/角色与
 * 配额唯一权威；每次用户动作只扣一次额度，共享配额故障在远程调用前拒绝。
 */
class SyncExtractionFacadeTest {
    static final String SECRET="test-secret-0123456789abcdef";

    @Test void remoteTextExtractionKeepsSingleQuotaAndPassesThrough() {
        try(var stub=new Stub(200,"{\"id\":\"c1\",\"fields\":{\"carrier\":{\"value\":\"CN\",\"quote\":\"承运商 CN\"}},"+
                "\"processingStatus\":\"LEGACY\",\"sourceUrl\":\"\",\"warning\":\"\"}")){
            DemoQuota quota=mock(DemoQuota.class);
            var facade=facade(stub,quota);
            var result=facade.extract("承运商 CN 首重500克28.00元",request());
            assertEquals("c1",result.get("id"));
            assertEquals(1,stub.calls.get());
            verify(quota,times(1)).acquire(anyString(),anyString());
            var envelope=Json.parse(stub.envelope.get());
            assertEquals("DOCUMENT_EXTRACT",envelope.path("action").asText());
            assertEquals("legacy-host",envelope.path("callerService").asText());
        }
    }

    @Test void sharedQuotaFailureRejectsBeforeAnyRemoteCall() {
        try(var stub=new Stub(200,"{}")){
            DemoQuota quota=mock(DemoQuota.class);
            doThrow(new IllegalStateException("共享模型配额不可用")).when(quota).acquire(anyString(),anyString());
            var facade=facade(stub,quota);
            var failure=assertThrows(IllegalStateException.class,()->facade.extract("承运商 CN",request()));
            assertTrue(failure.getMessage().contains("共享模型配额不可用"));
            assertEquals(0,stub.calls.get(),"配额拒绝时不得调用 document 或模型");
        }
    }

    @Test void documentRejectionPropagatesWithUpstreamMessage() {
        try(var stub=new Stub(503,"{\"code\":\"UNAVAILABLE\",\"message\":\"模型或脱敏组件未配置，请人工录入\"}")){
            DemoQuota quota=mock(DemoQuota.class);
            var facade=facade(stub,quota);
            var failure=assertThrows(RemoteCallException.class,()->facade.extract("承运商 CN",request()));
            assertTrue(failure.getMessage().contains("请人工录入"),failure.getMessage());
            verify(quota,times(1)).acquire(anyString(),anyString());
        }
    }

    @Test void capabilitiesComeFromDocumentNotLocalKey() {
        try(var stub=new Stub(200,"{\"model\":true,\"privacy\":true}")){
            var access=mock(TenantAccess.class);
            when(access.current()).thenReturn(new TenantContext("org:acme","alice","OWNER"));
            var capabilities=new com.example.freightaudit.document.DocumentCapabilities(
                new RemoteDocumentClient(stub.url(),SECRET),new RemoteReplies(),access,true);
            assertTrue(capabilities.model(),"远程模式下入口标志以 document 能力为准");
            assertTrue(capabilities.privacy());
        }
    }

    private static ContractExtraction facade(Stub stub,DemoQuota quota){
        IdentityAccess identity=new IdentityAccess(){
            @Override public TenantContext current(){return new TenantContext("org:acme","alice","LOGISTICS");}
            @Override public TenantContext backgroundActor(String space,String actor,String role){return new TenantContext(space,actor,role);}
        };
        return new ContractExtraction(mock(ContractExtractionApplicationService.class),mock(ExtractionEvidence.class),identity,
            mock(DocumentIntake.class),mock(DocumentTaskWorker.class),new RemoteDocumentClient(stub.url(),SECRET),
            new RemoteReplies(),mock(com.example.freightaudit.authority.DocumentEventInbox.class),quota,true);
    }
    private static HttpServletRequest request(){
        var session=mock(HttpSession.class);
        when(session.getId()).thenReturn("session-1");
        var request=mock(HttpServletRequest.class);
        when(request.getSession()).thenReturn(session);
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        return request;
    }

    static final class Stub implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger calls=new AtomicInteger();
        private final AtomicReference<String> envelope=new AtomicReference<>();
        Stub(int status,String response){
            try{
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                server.createContext("/",exchange->{
                    calls.incrementAndGet();
                    exchange.getRequestBody().readAllBytes();
                    envelope.set(exchange.getRequestHeaders().getFirst("X-Audit-Envelope"));
                    byte[] bytes=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type","application/json");
                    exchange.sendResponseHeaders(status,bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
                server.start();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        @Override public void close(){server.stop(0);}
    }
}
