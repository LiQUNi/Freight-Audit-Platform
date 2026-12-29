package com.example.freightaudit.ingestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.freightaudit.Json;
import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.auditremote.AuditUnavailableException;
import com.example.freightaudit.security.TenantContext;
import com.example.freightaudit.web.ChineseLabels;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * V3-04-C5 / 04-07：队列由 audit 只读数据 + 宿主案件状态组合而成。
 * 断言 sent/eligible/bulk/review_state 以本地案件为准；audit 失联时关闭页面，不返回陈旧案件状态。
 */
class QueueComposerTest {
    static final String SECRET="test-secret-audit-0123456789abcdef";
    static final TenantContext TENANT=tenant();
    private static TenantContext tenant(){
        try{
            var constructor=TenantContext.class.getDeclaredConstructor(String.class,String.class,String.class);
            constructor.setAccessible(true);
            return constructor.newInstance("org:q1","alice","OWNER");
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }

    @Test void overlayUsesLocalCaseStateAndRecomputesFlags() throws Exception {
        UUID run=UUID.randomUUID();
        try(var stub=new Stub()){
            stub.body=Json.write(Map.of("rows",List.of(row("T1"),row("T2")),"total",2,"offset",0,"limit",20));
            var composer=composer(stub,List.of(caseRow("T1",1,"DISPUTE_SENT",true)));
            var page=composer.page(TENANT,run,Map.of(),0,20);
            @SuppressWarnings("unchecked")
            var rows=(List<Map<String,Object>>)page.get("rows");
            assertEquals(2,rows.size());
            var sent=rows.stream().filter(r->"T1".equals(r.get("trackingId"))).findFirst().orElseThrow();
            assertEquals(true,sent.get("sent"));
            assertEquals(false,sent.get("eligible"));
            assertEquals(false,sent.get("bulk"));
            assertEquals("已登记提交",sent.get("state"));
            assertEquals("1",sent.get("revision"));
            var open=rows.stream().filter(r->"T2".equals(r.get("trackingId"))).findFirst().orElseThrow();
            assertEquals(false,open.get("sent"));
            assertEquals(true,open.get("eligible"));
            assertEquals("待复核",open.get("state"));
            assertEquals("-1",open.get("revision"));
        }
    }

    @Test void caseDependentFilterIsAppliedAfterOverlay() throws Exception {
        UUID run=UUID.randomUUID();
        try(var stub=new Stub()){
            stub.body=Json.write(Map.of("rows",List.of(row("T1"),row("T2")),"total",2,"offset",0,"limit",20));
            var composer=composer(stub,List.of(caseRow("T1",4,"DISPUTE_SENT",true)));
            var page=composer.page(TENANT,run,Map.of("state","已登记提交"),0,20);
            @SuppressWarnings("unchecked")
            var rows=(List<Map<String,Object>>)page.get("rows");
            assertEquals(1,rows.size());
            assertEquals("T1",rows.getFirst().get("trackingId"));
            assertEquals(1,page.get("total"));
            assertFalse(stub.lastBody.contains("\"state\""),"案件相关筛选不得下推给 audit："+stub.lastBody);
        }
    }

    @Test void auditOutageClosesInsteadOfReturningStaleRows() throws Exception {
        UUID run=UUID.randomUUID();
        try(var stub=new Stub()){
            stub.status=503;
            var composer=composer(stub,List.of());
            assertThrows(AuditUnavailableException.class,()->composer.page(TENANT,run,Map.of(),0,20));
            assertThrows(AuditUnavailableException.class,()->composer.rows(TENANT,run,Map.of()));
        }
    }

    private static QueueComposer composer(Stub stub,List<Map<String,Object>> cases){
        var client=new AuditServiceClient(true,stub.url(),SECRET);
        var mapper=mock(com.example.freightaudit.ingestion.mapper.QueueMapper.class);
        when(mapper.queueComposerCases(anyString(),any())).thenReturn(cases);
        var clock=Clock.fixed(Instant.parse("2026-12-27T00:00:00Z"),ZoneOffset.UTC);
        return new QueueComposer(client,new AuditReplies(),mapper,new ChineseLabels(),clock,null,true);
    }
    private static Map<String,Object> row(String tracking){
        var row=new LinkedHashMap<String,Object>();
        row.put("trackingId",tracking);row.put("eligible",true);row.put("bulk",true);row.put("sent",false);
        row.put("status","OVERBILLED");row.put("queue_date","2026-12-20");row.put("currency","USD");
        row.put("recoverable",20.00);row.put("state","待复核");row.put("urgency","有效期内");
        return row;
    }
    private static Map<String,Object> caseRow(String tracking,int version,String status,boolean sent){
        var row=new LinkedHashMap<String,Object>();
        row.put("tracking_id",tracking);row.put("version",version);row.put("status",status);row.put("sent",sent);
        return row;
    }

    static final class Stub implements AutoCloseable {
        final HttpServer server;
        volatile int status=200;
        volatile String body="{\"rows\":[],\"total\":0}";
        volatile String lastBody="";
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
            lastBody=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            byte[] bytes=(status>=400?"{\"message\":\"audit 不可达\"}":body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
