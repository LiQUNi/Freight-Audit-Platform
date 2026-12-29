package com.example.freightaudit;

import static com.example.freightaudit.Json.write;
import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.contract.CandidateEvidence;
import com.example.freightaudit.contract.ContractRepository;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.contract.RateAttachmentGate;
import com.example.freightaudit.contract.TariffRateAttachmentRepository;
import com.example.freightaudit.contract.TariffRateAttachmentService;
import com.example.freightaudit.document.RemoteCallException;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.ingestion.AuditStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * V3-02-D / 02-09：远程模式下宿主只写合同版本归属（audit），附件原件/解析行/诊断与
 * 映射用的单元格文本全部来自 document；document 不可用时不得留下宿主归属行。
 */
class RemoteRateAttachmentFacadeTest {
    static final String SECRET="test-secret-0123456789abcdef";
    static final String MEDIA="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final Map<String,Integer> COLUMNS=Map.of("divisor",1,"firstGrams",2,"firstCents",3,
        "stepGrams",4,"stepCents",5,"remoteFeeCents",6,"peakBps",7);
    @BeforeAll static void start(){DocumentTaskTest.start();}
    @AfterAll static void stop(){DocumentTaskTest.stop();}

    @Test void remoteUploadWritesOnlyOwnershipInAudit() throws Exception {
        var scope=DocumentTaskTest.scope("d08r1","d08r1_alice");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"d08r1_alice");
            try(var stub=new Stub()){
                var service=service(scope,stub);
                var contracts=contracts(scope,stub);
                UUID version=contracts.draft(alice,UUID.randomUUID(),terms(2800),write(terms(2800).toJson()));
                byte[] bytes=workbook("28.00");
                var uploaded=service.upload(version,file("rates.xlsx",bytes));
                assertEquals(stub.attachment.toString(),uploaded.get("id").toString());
                assertEquals(version,uploaded.get("version_id"));
                assertEquals("",uploaded.get("warning"));
                assertEquals(true,uploaded.get("usable"));
                assertEquals("/api/tariffs/attachments/"+stub.attachment+"/source",uploaded.get("sourceUrl"));
                assertEquals(AuditStore.hash(bytes),stub.lastUploadDigest.get(),"附件摘要覆盖原件字节");
                assertEquals(1,stub.uploads.get());
                assertEquals(0,admin.queryForObject("select count(*) from tariff_rate_attachment where space='user:d08r1_alice'",Integer.class),
                    "远程模式宿主不得再保存附件行");
                assertEquals(0,admin.queryForObject("select count(*) from source_document where space='user:d08r1_alice' and kind='RATE_ATTACHMENT'",Integer.class),
                    "原件只保存在 document");
                assertEquals(1,admin.queryForObject("select count(*) from tariff_version_attachment where version_id=?",
                    Integer.class,version),"归属关系仍由 audit 保存");
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void sameContentIsDeduplicatedByOwnershipBeforeCallingDocument() throws Exception {
        var scope=DocumentTaskTest.scope("d08r2","d08r2_alice");
        try{
            var alice=DocumentTaskTest.login(scope.access(),"d08r2_alice");
            try(var stub=new Stub()){
                var service=service(scope,stub);
                var contracts=contracts(scope,stub);
                UUID version=contracts.draft(alice,UUID.randomUUID(),terms(2800),write(terms(2800).toJson()));
                byte[] bytes=workbook("28.00");
                service.upload(version,file("rates.xlsx",bytes));
                var again=service.upload(version,file("rates.xlsx",bytes));
                assertEquals(stub.attachment.toString(),again.get("id").toString());
                assertEquals(1,stub.uploads.get(),"同版本同内容不得重复上传到 document");
                assertEquals(1,stub.summariesById.get(),"幂等返回改用 document 摘要");
                var admin=new JdbcTemplate(scope.owner());
                assertEquals(1,admin.queryForObject("select count(*) from tariff_version_attachment where version_id=?",
                    Integer.class,version));
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void mappingUsesDocumentRowsAndGateBlocksUntilConsistent() throws Exception {
        var scope=DocumentTaskTest.scope("d08r3","d08r3_alice");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"d08r3_alice");
            try(var stub=new Stub()){
                var service=service(scope,stub);
                var contracts=contracts(scope,stub);
                UUID version=contracts.draft(alice,UUID.randomUUID(),terms(2800),write(terms(2800).toJson()));
                UUID attachment=UUID.fromString(String.valueOf(service.upload(version,file("rates.xlsx",workbook("28.00"))).get("id")));
                contracts.submit(alice,version);
                var missing=assertThrows(IllegalArgumentException.class,()->contracts.approve(alice,version));
                assertTrue(missing.getMessage().contains("请先在费率附件中确认"),missing.getMessage());
                var first=service.map(attachment,"firstCents",1,2,3);
                assertEquals(2800,first.get("value"));
                assertEquals(2800,first.get("expected"));
                assertEquals(false,first.get("conflict"));
                assertEquals("28.00",first.get("raw"));
                assertEquals(1,stub.rows.get(),"单元格文本来自 document");
                for(var entry:COLUMNS.entrySet())service.map(attachment,entry.getKey(),1,2,entry.getValue());
                assertEquals(7,admin.queryForObject("select count(*) from tariff_rate_mapping where attachment_id=?",
                    Integer.class,attachment),"映射快照仍写 audit");
                contracts.approve(alice,version);
                contracts.publish(alice,version);
                assertEquals("PUBLISHED",admin.queryForObject("select status from tariff_version where id=?",String.class,version));
                assertEquals(0,admin.queryForObject("select count(*) from tariff_rate_attachment where space='user:d08r3_alice'",Integer.class));
                assertThrows(IllegalArgumentException.class,()->service.map(attachment,"firstCents",1,2,3));
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void documentOutageRejectsUploadWithoutOwnershipRow() throws Exception {
        var scope=DocumentTaskTest.scope("d08r4","d08r4_alice");
        try{
            var admin=new JdbcTemplate(scope.owner());
            var alice=DocumentTaskTest.login(scope.access(),"d08r4_alice");
            try(var stub=new Stub()){
                stub.uploadStatus=503;
                var service=service(scope,stub);
                var contracts=contracts(scope,stub);
                UUID version=contracts.draft(alice,UUID.randomUUID(),terms(2800),write(terms(2800).toJson()));
                var failure=assertThrows(RemoteCallException.class,
                    ()->service.upload(version,file("rates.xlsx",workbook("28.00"))));
                assertTrue(failure.getMessage().contains("document 暂不可用"),failure.getMessage());
                assertEquals(0,admin.queryForObject("select count(*) from tariff_version_attachment where space='user:d08r4_alice'",
                    Integer.class),"document 失败时不得留下宿主归属");
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void listRowsAndSourceKeepHostAuthorizationFlow() throws Exception {
        var scope=DocumentTaskTest.scope("d08r5","d08r5_alice");
        try{
            var alice=DocumentTaskTest.login(scope.access(),"d08r5_alice");
            try(var stub=new Stub()){
                var service=service(scope,stub);
                var contracts=contracts(scope,stub);
                UUID version=contracts.draft(alice,UUID.randomUUID(),terms(2800),write(terms(2800).toJson()));
                byte[] bytes=workbook("28.00");
                stub.sourceBytes=bytes;
                UUID attachment=UUID.fromString(String.valueOf(service.upload(version,file("rates.xlsx",bytes)).get("id")));
                var list=service.list(version);
                assertEquals(1,list.size());
                assertEquals(attachment.toString(),list.getFirst().get("id"));
                assertEquals(version,list.getFirst().get("version_id"));
                assertEquals(true,list.getFirst().get("usable"));
                var page=service.rows(attachment,1,1,1);
                assertEquals(2,((Number)page.get("total")).intValue());
                assertEquals(1,((List<?>)page.get("rows")).size());
                var download=service.source(attachment);
                assertEquals(200,download.getStatusCode().value());
                assertEquals(bytes.length,download.getHeaders().getContentLength());
                assertTrue(String.valueOf(download.getHeaders().getContentDisposition()).contains("attachment"));
                var output=new ByteArrayOutputStream();
                ((StreamingResponseBody)download.getBody()).writeTo(output);
                assertArrayEquals(bytes,output.toByteArray());
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    @Test void listReadsAttachmentIdsFromAuditRemoteJson() throws Exception {
        var scope=DocumentTaskTest.scope("d08r6","d08r6_alice");
        try{
            DocumentTaskTest.login(scope.access(),"d08r6_alice");
            try(var stub=new Stub();var auditStub=new AuditStub(stub.attachment)){
                var service=new TariffRateAttachmentService(new TariffRateAttachmentRepository(scope.mappers().rateAttachments(),scope.tx()),
                    scope.parser(),scope.access(),scope.documents(),new RemoteDocumentClient(stub.url(),SECRET),
                    new RemoteReplies(),true,new AuditServiceClient(true,auditStub.url(),SECRET),new AuditReplies(),true);
                var list=service.list(UUID.randomUUID());
                assertEquals(1,list.size(),"audit 远程返回的 attachment_id 为 JSON 字符串时应正确解析");
                assertEquals(stub.attachment.toString(),list.getFirst().get("id"));
                assertEquals(true,list.getFirst().get("usable"));
                assertEquals(1,stub.summaries.get(),"应通过摘要批量接口读取附件摘要");
            }
        }finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();scope.owner().close();}
    }

    /** 过渡 audit 桩：返回 JSON 字符串 id 的附件归属与空映射列表。 */
    static final class AuditStub implements AutoCloseable {
        final HttpServer server;
        AuditStub(UUID attachment){
            try{
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                server.createContext("/",exchange->{
                    String path=exchange.getRequestURI().getPath();
                    exchange.getRequestBody().readAllBytes();
                    String body=path.endsWith("/attachments")?"[{\"attachment_id\":\""+attachment+"\"}]":
                        path.endsWith("/mappings")?"[]":"{}";
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type","application/json");
                    exchange.sendResponseHeaders(200,bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
                server.start();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        String url(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        @Override public void close(){server.stop(0);}
    }

    private static TariffRateAttachmentService service(DocumentTaskTest.Scope scope,Stub stub) throws Exception {
        return new TariffRateAttachmentService(new TariffRateAttachmentRepository(scope.mappers().rateAttachments(),scope.tx()),
            scope.parser(),scope.access(),scope.documents(),new RemoteDocumentClient(stub.url(),SECRET),
            new RemoteReplies(),true);
    }
    private static ContractRepository contracts(DocumentTaskTest.Scope scope,Stub stub) throws Exception {
        var remote=new RemoteDocumentClient(stub.url(),SECRET);
        var gate=new RateAttachmentGate(scope.mappers().rateAttachments(),scope.tx(),remote,new RemoteReplies(),true);
        return new ContractRepository(scope.mappers().contractWrites(),scope.mappers().rateAttachments(),scope.tx(),TestMappers.contracts((DataSource)scope.jdbc().getDataSource()),
            new CandidateEvidence(scope.mappers().candidateEvidence(),scope.tx(),null,null,false),gate);
    }
    static ContractTerms terms(int firstCents){
        return new ContractTerms("CN","RATE-2026",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,firstCents,400,true,"合同约定偏远地区在交运时已确认授权方可收取",1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,ContractTerms.ROUNDING,null);
    }
    static byte[] workbook(String firstPrice) throws Exception {
        try(var wb=new XSSFWorkbook()){
            var rate=wb.createSheet("费率");
            fill(rate,0,new Object[]{"体积除数","首重克数","首重价格","续重克数","续重价格","偏远费","旺季费率"});
            fill(rate,1,new Object[]{5000,500,firstPrice,100,4.00,12.00,"8%"});
            var out=new ByteArrayOutputStream();wb.write(out);return out.toByteArray();
        }
    }
    private static void fill(org.apache.poi.ss.usermodel.Sheet sheet,int index,Object[] values){
        Row row=sheet.createRow(index);
        for(int c=0;c<values.length;c++){
            if(values[c]==null)continue;
            var cell=row.createCell(c);
            if(values[c] instanceof Number number)cell.setCellValue(number.doubleValue());
            else cell.setCellValue(values[c].toString());
        }
    }
    static MockMultipartFile file(String name,byte[] bytes){
        return new MockMultipartFile("file",name,MEDIA,bytes);
    }

    /** 过渡 document 桩：记录宿主实际请求，按路径返回附件摘要/行/原件。 */
    static final class Stub implements AutoCloseable {
        final HttpServer server;
        final UUID attachment=UUID.randomUUID();
        final UUID source=UUID.randomUUID();
        final AtomicInteger uploads=new AtomicInteger(),summariesById=new AtomicInteger(),
            summaries=new AtomicInteger(),rows=new AtomicInteger(),sources=new AtomicInteger();
        final AtomicReference<String> lastUploadDigest=new AtomicReference<>();
        volatile int uploadStatus=200;
        volatile byte[] sourceBytes=new byte[0];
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
            String path=exchange.getRequestURI().getPath();
            String method=exchange.getRequestMethod();
            byte[] body=exchange.getRequestBody().readAllBytes();
            if("POST".equals(method)&&path.equals("/internal/documents/rate-attachments")){
                uploads.incrementAndGet();
                String envelope=exchange.getRequestHeaders().getFirst("X-Audit-Envelope");
                lastUploadDigest.set(Json.parse(envelope).path("requestDigest").asText());
                if(uploadStatus>=400){send(exchange,uploadStatus,write(Map.of("code","UNAVAILABLE",
                    "message","document 暂不可用")));return;}
                send(exchange,200,write(summary(attachment)));
                return;
            }
            if("POST".equals(method)&&path.equals("/internal/documents/rate-attachments:summaries")){
                summaries.incrementAndGet();
                var ids=new ArrayList<Map<String,Object>>();
                for(var node:Json.parse(new String(body,StandardCharsets.UTF_8)).path("ids"))
                    ids.add(summary(UUID.fromString(node.asText())));
                send(exchange,200,write(ids));
                return;
            }
            if(path.endsWith("/rows")){
                rows.incrementAndGet();
                var cells=write(List.of(new Object[]{1,"5000","n"},new Object[]{2,"500","n"},
                    new Object[]{3,"28.00","n"},new Object[]{4,"100","n"},new Object[]{5,"4.00","n"},
                    new Object[]{6,"12.00","n"},new Object[]{7,"8%","t"}));
                var row=new LinkedHashMap<String,Object>();
                row.put("row_no",2);row.put("cells",cells);
                var out=new LinkedHashMap<String,Object>();
                out.put("sheets",List.of(Map.of("index",1,"name","费率","rows",2)));
                out.put("diagnostic","");out.put("sheet",1);out.put("offset",1);out.put("total",2);
                out.put("rows",List.of(row));
                send(exchange,200,write(out));
                return;
            }
            if(path.endsWith("/source")){
                sources.incrementAndGet();
                exchange.getResponseHeaders().add("Content-Type","application/octet-stream");
                exchange.sendResponseHeaders(200,sourceBytes.length);
                exchange.getResponseBody().write(sourceBytes);
                exchange.close();
                return;
            }
            summariesById.incrementAndGet();
            send(exchange,200,write(summary(attachment)));
        }
        private Map<String,Object> summary(UUID id){
            var out=new LinkedHashMap<String,Object>();
            out.put("id",id.toString());out.put("source_document_id",source.toString());
            out.put("sha256",lastUploadDigest.get()==null?"0".repeat(64):lastUploadDigest.get());out.put("filename","rates.xlsx");
            out.put("byte_size",sourceBytes.length);
            out.put("sheets",List.of(Map.of("index",1,"name","费率","rows",2)));
            out.put("row_count",3);out.put("diagnostic","");out.put("uploaded_by","alice");
            out.put("created_at","2026-12-26T00:00:00Z");
            return out;
        }
        private static void send(HttpExchange exchange,int status,String json) throws IOException {
            byte[] bytes=json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(status,bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
