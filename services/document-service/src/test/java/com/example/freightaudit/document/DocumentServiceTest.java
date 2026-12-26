package com.example.freightaudit.document;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.document.domain.DocumentTaskWorker;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-02-A：真实 HTTP 入口 + 独立库的受理/状态/取消/证据读取。
 * 覆盖 02-01（原件与受理同事务、逐件 SHA）、02-02 基础（信封签名/时效/重放/跨 space）
 * 与上传限制反例；authority 远程复核与交接交付在 02-B。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "document.worker.enabled=false",
    "document.database-allow-owner=true",
    "document.internal.secret=test-secret-0123456789abcdef",
    "document.internal.caller=legacy-host"})
class DocumentServiceTest {
    static final String CALLER="legacy-host";
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("document_v3_02_api");
    static{PG.start();}
    /** 过渡 authority 的本地桩：真实 HTTP，回显信封里的 actor/space/role 并允许。 */
    static final com.sun.net.httpserver.HttpServer AUTHORITY=AuthorityStub.start(AuthorityStub.Mode.ALLOW);
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        registry.add("spring.datasource.url",PG::getJdbcUrl);
        registry.add("spring.datasource.username",PG::getUsername);
        registry.add("spring.datasource.password",PG::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->6);
        registry.add("document.authority.url",()->"http://127.0.0.1:"+AUTHORITY.getAddress().getPort());
    }
    static JdbcTemplate admin;
    @BeforeAll static void adminConnection(){
        admin=new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
    }
    @LocalServerPort int port;
    @Autowired EnvelopeVerifier verifier;
    @Autowired DocumentTaskWorker worker;
    static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Test void receiptEvidenceAndHandoffStayConsistent() throws Exception {
        String space="org:acme-"+UUID.randomUUID().toString().substring(0,8),actor="alice",role="LOGISTICS";
        byte[] bytes=pdf("V3-02 CONTRACT FIRST 28.00");
        var first=upload("CONTRACT_PDF","contract.pdf","application/pdf",bytes,space,actor,role);
        assertEquals(200,first.status(),first.text());
        var body=first.json();
        assertEquals("QUEUED",body.path("status").asText());
        assertFalse(body.path("warning").asText().isBlank(),"旧页面提示保持");
        UUID task=UUID.fromString(body.path("taskId").asText());
        var same=upload("CONTRACT_PDF","renamed.pdf","application/pdf",bytes,space,actor,role);
        assertEquals(task.toString(),same.json().path("taskId").asText(),"同内容重复上传返回同一任务");
        assertEquals(1,admin.queryForObject("select count(*) from document_task where space=?",Integer.class,space));
        assertEquals(1,admin.queryForObject("select count(*) from source_document where space=? and content is not null",Integer.class,space));
        drainQueue();
        var status=get("/internal/documents/tasks/"+task,space,actor,role,"DOCUMENT_STATUS");
        assertEquals(200,status.status(),status.text());
        var done=status.json();
        assertEquals("READY",done.path("status").asText(),done.path("warning").asText());
        assertEquals("PENDING",done.path("handoffStatus").asText(),"交接状态独立于解析状态");
        UUID candidate=UUID.fromString(done.path("id").asText());
        assertTrue(done.path("blocksUrl").asText().isEmpty());
        assertEquals("/api/tariffs/candidates/"+candidate+"/pages",done.path("pagesUrl").asText());
        var recent=get("/internal/documents/tasks?limit=10",space,actor,role,"DOCUMENT_STATUS");
        assertEquals(200,recent.status(),recent.text());
        assertEquals(task.toString(),recent.json().get(0).path("id").asText(),"最近任务稳定排序");
        var pages=get("/internal/documents/candidates/"+candidate+"/pages",space,actor,role,"CANDIDATE_REVIEW");
        assertEquals(200,pages.status(),pages.text());
        assertEquals(1,pages.json().size());
        assertEquals("TEXT",pages.json().get(0).path("method").asText());
        var original=get("/internal/documents/candidates/"+candidate+"/original",space,actor,role,"DOCUMENT_DOWNLOAD");
        assertEquals(200,original.status(),original.text());
        assertArrayEquals(bytes,original.body(),"原件字节与上传逐字节一致");
        assertEquals(1,admin.queryForObject("select count(*) from document_outbox where aggregate_id=?",Integer.class,task));
        assertEquals(candidate.toString(),admin.queryForObject(
            "select payload->>'candidateId' from document_outbox where aggregate_id=?",String.class,task));
        assertEquals("PENDING",admin.queryForObject("select handoff_status from document_task where id=?",String.class,task));
        assertEquals(1,admin.queryForObject("select count(*) from tariff_candidate_page where space=? and candidate_id=?",Integer.class,space,candidate));
    }

    @Test void envelopeRejectsTamperExpiryReplayAndCrossSpace() throws Exception {
        String space="org:secure-"+UUID.randomUUID().toString().substring(0,8),actor="alice",role="LOGISTICS";
        byte[] bytes=pdf("V3-02 SECURITY 2800");
        String sha=EnvelopeVerifier.sha256(bytes);
        var valid=envelope(actor,space,role,"DOCUMENT_UPLOAD",sha,nonce(),Instant.now(),30);
        var tampered=new Envelope(valid.json().replace("\"actor\":\"alice\"","\"actor\":\"mallory\""),valid.signature());
        var rejected=postReceipt("CONTRACT_PDF","contract.pdf","application/pdf",bytes,sha,tampered);
        assertEquals(401,rejected.status(),"篡改 actor 后签名不再成立");
        // 同一份字节同时用于元数据与请求体：PDFBox 的文件 ID 含时间，重复生成会得到不同摘要。
        byte[] expiredBytes=pdf("V3-02 EXPIRED");
        var expired=envelope(actor,space,role,"DOCUMENT_UPLOAD",EnvelopeVerifier.sha256(expiredBytes),
            nonce(),Instant.now().minusSeconds(120),30);
        var late=postReceipt("CONTRACT_PDF","late.pdf","application/pdf",expiredBytes,
            EnvelopeVerifier.sha256(expiredBytes),expired);
        assertEquals(403,late.status(),"过期信封被拒绝："+late.text());
        var replay=envelope(actor,space,role,"DOCUMENT_UPLOAD",sha,nonce(),Instant.now(),30);
        assertEquals(200,postReceipt("CONTRACT_PDF","contract.pdf","application/pdf",bytes,sha,replay).status());
        assertEquals(409,postReceipt("CONTRACT_PDF","contract.pdf","application/pdf",bytes,sha,replay).status(),"nonce 重放被拒绝");
        drainQueue();
        UUID task=admin.queryForObject("select id from document_task where space=? order by created_at limit 1",
            (rows,index)->rows.getObject(1,UUID.class),space);
        UUID candidate=admin.queryForObject("select candidate_id from document_task where id=?",
            (rows,index)->rows.getObject(1,UUID.class),task);
        var cross=get("/internal/documents/candidates/"+candidate+"/original",
            "org:other-"+UUID.randomUUID().toString().substring(0,8),actor,role,"DOCUMENT_DOWNLOAD");
        assertEquals(404,cross.status(),"跨 space 读取按 404 处理，不泄露存在性");
        var anonymous=send("GET","/internal/documents/tasks/"+task,Map.of(),null,null);
        assertEquals(400,anonymous.status(),"缺少服务信封");
    }

    @Test void imageGroupKeepsPerPartOriginalsAndLimits() throws Exception {
        String space="org:images-"+UUID.randomUUID().toString().substring(0,8),actor="alice",role="LOGISTICS";
        byte[] one=png("BILL FIRST 42.00"),two=png("BILL REMOTE 12.00");
        var group=imageUpload("BILL_IMAGE",List.of(Map.entry("bill-1.png",one),Map.entry("bill-2.png",two)),space,actor,role);
        assertEquals(200,group.status(),group.text());
        UUID task=UUID.fromString(group.json().path("taskId").asText());
        var same=imageUpload("BILL_IMAGE",List.of(Map.entry("bill-1.png",one),Map.entry("bill-2.png",two)),space,actor,role);
        assertEquals(task.toString(),same.json().path("taskId").asText(),"同一有序图片组只受理一次");
        var notImage=imageUpload("BILL_IMAGE",List.of(Map.entry("fake.png","not an image".getBytes(UTF_8))),space,actor,role);
        assertEquals(400,notImage.status(),notImage.text());
        var tooMany=new ArrayList<Map.Entry<String,byte[]>>();
        for(int index=0;index<11;index++)tooMany.add(Map.entry("page-"+index+".png",one));
        assertEquals(400,imageUpload("BILL_IMAGE",tooMany,space,actor,role).status(),"一次最多 10 张");
        byte[] oversized=new byte[10*1024*1024+1];
        System.arraycopy(new byte[]{(byte)0x89,'P','N','G'},0,oversized,0,4);
        assertEquals(413,imageUpload("BILL_IMAGE",List.of(Map.entry("big.png",oversized)),space,actor,role).status(),
            "单张图片限 10 MiB");
        byte[] oversizedPdf=new byte[21*1024*1024];
        System.arraycopy("%PDF-".getBytes(UTF_8),0,oversizedPdf,0,5);
        var tooBigPdf=upload("CONTRACT_PDF","big.pdf","application/pdf",oversizedPdf,space,actor,role);
        assertEquals(413,tooBigPdf.status(),tooBigPdf.text());
        drainQueue();
        var status=get("/internal/documents/tasks/"+task,space,actor,role,"DOCUMENT_STATUS");
        assertEquals("READY",status.json().path("status").asText(),status.json().path("warning").asText());
        UUID candidate=UUID.fromString(status.json().path("id").asText());
        var pages=get("/internal/documents/candidates/"+candidate+"/pages",space,actor,role,"CANDIDATE_REVIEW");
        assertEquals(2,pages.json().size());
        assertEquals(2,admin.queryForObject("select count(*) from document_task_image where task_id=?",Integer.class,task));
        assertEquals(2,admin.queryForObject("select count(*) from source_document where space=? and kind='INVOICE'",Integer.class,space));
        for(byte[] part:List.of(one,two)){
            String partSha=EnvelopeVerifier.sha256(part);
            assertArrayEquals(part,admin.queryForObject("select content from source_document where space=? and sha256=?",
                byte[].class,space,partSha),"每张图片是独立不可变原件");
        }
        assertEquals(1,admin.queryForObject("select count(*) from bill_candidate where task_id=?",Integer.class,task),
            "账单候选只保存本地信封关联");
    }

    @Test void docxAdapterKeepsBlocksAndCancelLeavesNoCandidate() throws Exception {
        String space="org:docx-"+UUID.randomUUID().toString().substring(0,8),actor="alice",role="LOGISTICS";
        var uploaded=upload("CONTRACT_DOCX","contract.docx",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",docx(),space,actor,role);
        assertEquals(200,uploaded.status(),uploaded.text());
        UUID task=UUID.fromString(uploaded.json().path("taskId").asText());
        drainQueue();
        var status=get("/internal/documents/tasks/"+task,space,actor,role,"DOCUMENT_STATUS");
        assertEquals("READY",status.json().path("status").asText(),status.json().path("warning").asText());
        UUID candidate=UUID.fromString(status.json().path("id").asText());
        assertFalse(status.json().path("blocksUrl").asText().isEmpty());
        assertTrue(status.json().path("pagesUrl").asText().isEmpty());
        var blocks=get("/internal/documents/candidates/"+candidate+"/blocks",space,actor,role,"CANDIDATE_REVIEW");
        assertEquals(200,blocks.status(),blocks.text());
        assertTrue(blocks.json().size()>=2);
        assertTrue(blocks.json().toString().contains("首重 28.00 CNY"));
        byte[] queuedPdf=pdf("V3-02 CANCEL 3300");
        var queued=upload("CONTRACT_PDF","cancel.pdf","application/pdf",queuedPdf,space,actor,role);
        UUID cancelTask=UUID.fromString(queued.json().path("taskId").asText());
        var cancelled=cancel("/internal/documents/tasks/"+cancelTask+":cancel",space,actor,role);
        assertEquals(200,cancelled.status(),cancelled.text());
        assertEquals("CANCELLED",cancelled.json().path("status").asText());
        assertTrue(cancelled.json().path("id").isNull(),"取消不产生候选");
        drainQueue();
        assertEquals("CANCELLED",admin.queryForObject("select status from document_task where id=?",String.class,cancelTask));
        assertEquals(0,admin.queryForObject("select count(*) from document_task where id=? and candidate_id is not null",
            Integer.class,cancelTask));
    }

    // ---- helpers ------------------------------------------------------------
    void drainQueue(){
        for(int attempt=0;attempt<12;attempt++)if(!worker.processOne())return;
    }
    record Envelope(String json,String signature){}
    record Response(int status,byte[] body){
        String text(){return new String(body,UTF_8);}
        JsonNode json(){return Json.parse(text());}
    }
    Envelope envelope(String actor,String space,String role,String action,String digest,String nonce,
            Instant issued,long ttlSeconds){
        String operation=UUID.randomUUID().toString();
        String issuedAt=DateTimeFormatter.ISO_INSTANT.format(issued);
        String expiresAt=DateTimeFormatter.ISO_INSTANT.format(issued.plusSeconds(ttlSeconds));
        String canonical=String.join("|",CALLER,operation,actor,space,action,digest,issuedAt,expiresAt,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",CALLER);fields.put("operationId",operation);
        fields.put("actor",actor);fields.put("space",Map.of("kind","ORGANIZATION","id",space));
        fields.put("organizationRole",role);fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issuedAt);fields.put("expiresAt",expiresAt);fields.put("nonce",nonce);
        return new Envelope(Json.write(fields),verifier.sign(canonical));
    }
    static String nonce(){return UUID.randomUUID().toString();}
    Map<String,String> headers(Envelope envelope){
        return Map.of(EnvelopeVerifier.HEADER_ENVELOPE,envelope.json(),EnvelopeVerifier.HEADER_SIGNATURE,envelope.signature());
    }
    Response upload(String kind,String filename,String mediaType,byte[] bytes,String space,String actor,String role) throws Exception {
        String sha=EnvelopeVerifier.sha256(bytes);
        var envelope=envelope(actor,space,role,"DOCUMENT_UPLOAD",sha,nonce(),Instant.now(),30);
        return postReceipt(kind,filename,mediaType,bytes,sha,envelope);
    }
    Response postReceipt(String kind,String filename,String mediaType,byte[] bytes,String sha,Envelope envelope) throws Exception {
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);metadata.put("filename",filename);
        metadata.put("mediaType",mediaType);metadata.put("size",bytes.length);metadata.put("sha256",sha);
        var form=multipart(List.of(
            new Part("metadata",null,"application/json",Json.write(metadata).getBytes(UTF_8)),
            new Part("file",filename,mediaType,bytes)));
        return send("POST","/internal/documents/receipts",headers(envelope),form.body(),form.contentType());
    }
    Response imageUpload(String kind,List<Map.Entry<String,byte[]>> files,String space,String actor,String role) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        digest.update((kind+"\n").getBytes(UTF_8));
        var parts=new ArrayList<Part>();
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);
        parts.add(new Part("metadata",null,"application/json",Json.write(metadata).getBytes(UTF_8)));
        for(var file:files){
            digest.update((EnvelopeVerifier.sha256(file.getValue())+"\n"+file.getKey()+"\n").getBytes(UTF_8));
            parts.add(new Part("file",file.getKey(),"image/png",file.getValue()));
        }
        var envelope=envelope(actor,space,role,"DOCUMENT_UPLOAD",HexFormat.of().formatHex(digest.digest()),
            nonce(),Instant.now(),30);
        var form=multipart(parts);
        return send("POST","/internal/documents/receipts:images",headers(envelope),form.body(),form.contentType());
    }
    Response get(String path,String space,String actor,String role,String action) throws Exception {
        var envelope=envelope(actor,space,role,action,EnvelopeVerifier.requestDigest("GET",path),nonce(),Instant.now(),30);
        return send("GET",path,headers(envelope),null,null);
    }
    Response cancel(String path,String space,String actor,String role) throws Exception {
        var envelope=envelope(actor,space,role,"DOCUMENT_CANCEL",EnvelopeVerifier.requestDigest("POST",path),nonce(),Instant.now(),30);
        return send("POST",path,headers(envelope),new byte[0],null);
    }
    Response send(String method,String path,Map<String,String> headers,byte[] body,String contentType) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(180))
            .method(method,body==null||body.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(builder::header);
        if(contentType!=null)builder.header("Content-Type",contentType);
        var response=CLIENT.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
        return new Response(response.statusCode(),response.body());
    }
    record Part(String name,String filename,String type,byte[] bytes){}
    record Form(byte[] body,String contentType){}
    static Form multipart(List<Part> parts){
        String boundary="----v302"+UUID.randomUUID().toString().replace("-","");
        var out=new ByteArrayOutputStream();
        try{
            for(var part:parts){
                write(out,"--"+boundary+"\r\n");
                if(part.filename()==null)write(out,"Content-Disposition: form-data; name=\""+part.name()+"\"\r\n");
                else write(out,"Content-Disposition: form-data; name=\""+part.name()+"\"; filename=\""+part.filename()
                    +"\"\r\nContent-Type: "+part.type()+"\r\n");
                write(out,"\r\n");out.write(part.bytes());write(out,"\r\n");
            }
            write(out,"--"+boundary+"--\r\n");
        }catch(IOException failure){throw new UncheckedIOException(failure);}
        return new Form(out.toByteArray(),"multipart/form-data; boundary="+boundary);
    }
    private static void write(ByteArrayOutputStream out,String text){out.writeBytes(text.getBytes(UTF_8));}

    static byte[] pdf(String text) throws Exception {
        try(var document=new PDDocument()){
            var page=new PDPage();document.addPage(page);
            try(var content=new PDPageContentStream(document,page)){
                content.beginText();content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),16);
                content.newLineAtOffset(40,700);content.showText(text);content.endText();
            }
            var out=new ByteArrayOutputStream();document.save(out);return out.toByteArray();
        }
    }
    static byte[] png(String text) throws Exception {
        var image=new BufferedImage(900,260,BufferedImage.TYPE_INT_RGB);
        var graphics=image.createGraphics();
        graphics.setColor(Color.WHITE);graphics.fillRect(0,0,900,260);
        graphics.setColor(Color.BLACK);graphics.setFont(new Font("Arial",Font.PLAIN,60));
        graphics.drawString(text,40,150);graphics.dispose();
        var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);image.flush();
        return Arrays.copyOf(out.toByteArray(),out.size());
    }
    static byte[] docx() throws Exception {
        try(var document=new XWPFDocument()){
            document.createParagraph().createRun().setText("中美小包合同 DOCX-2026 中国至美国 人民币");
            document.createParagraph().createRun().setText("首重 28.00 CNY，首重 500 克，续重 100 克，续重 4.00 元");
            document.createParagraph().createRun().setText("偏远费 12.00 CNY，交运时已确认授权方可收取");
            var out=new ByteArrayOutputStream();document.write(out);return out.toByteArray();
        }
    }
}
