package com.example.freightaudit.document;

import static java.nio.charset.StandardCharsets.UTF_8;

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
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;

/** V3-02-B 测试公共支撑：真实 HTTP、签名信封、真实库断言。 */
abstract class DocumentTestSupport {
    static final String CALLER="legacy-host";
    static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired EnvelopeVerifier verifier;
    @Autowired JdbcTemplate jdbc;

    static void datasource(DynamicPropertyRegistry registry,org.testcontainers.containers.PostgreSQLContainer<?> pg,
            com.sun.net.httpserver.HttpServer authority){
        registry.add("spring.datasource.url",pg::getJdbcUrl);
        registry.add("spring.datasource.username",pg::getUsername);
        registry.add("spring.datasource.password",pg::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->6);
        registry.add("document.authority.url",()->"http://127.0.0.1:"+authority.getAddress().getPort());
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
    Response upload(String kind,String filename,String mediaType,byte[] bytes,String space,String actor,String role) throws Exception{
        return upload(kind,filename,mediaType,bytes,space,actor,role,EnvelopeVerifier.sha256(bytes));
    }
    Response upload(String kind,String filename,String mediaType,byte[] bytes,String space,String actor,String role,String digest) throws Exception{
        var envelope=envelope(actor,space,role,"DOCUMENT_UPLOAD",digest,nonce(),Instant.now(),30);
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);metadata.put("filename",filename);
        metadata.put("mediaType",mediaType);metadata.put("size",bytes.length);metadata.put("sha256",digest);
        var form=multipart(List.of(
            new Part("metadata",null,"application/json",Json.write(metadata).getBytes(UTF_8)),
            new Part("file",filename,mediaType,bytes)));
        return send("POST","/internal/documents/receipts",headers(envelope),form.body(),form.contentType());
    }
    Response get(String path,String space,String actor,String role,String action) throws Exception{
        var envelope=envelope(actor,space,role,action,EnvelopeVerifier.requestDigest("GET",path),nonce(),Instant.now(),30);
        return send("GET",path,headers(envelope),null,null);
    }
    Response cancel(String path,String space,String actor,String role) throws Exception{
        var envelope=envelope(actor,space,role,"DOCUMENT_CANCEL",EnvelopeVerifier.requestDigest("POST",path),nonce(),Instant.now(),30);
        return send("POST",path,headers(envelope),new byte[0],null);
    }
    /** 02-C 同步提取：JSON 体带签名信封，摘要由调用方约定（文本内容或原件 SHA）。 */
    Response postJson(String path,Map<String,Object> body,String space,String actor,String role,String action,String digest) throws Exception{
        var envelope=envelope(actor,space,role,action,digest,nonce(),Instant.now(),30);
        return send("POST",path,headers(envelope),Json.write(body).getBytes(UTF_8),"application/json");
    }
    Response postFile(String path,String filename,String mediaType,byte[] bytes,String space,String actor,String role,String action) throws Exception{
        var envelope=envelope(actor,space,role,action,EnvelopeVerifier.sha256(bytes),nonce(),Instant.now(),30);
        var form=multipart(List.of(new Part("file",filename,mediaType,bytes)));
        return send("POST",path,headers(envelope),form.body(),form.contentType());
    }
    Response send(String method,String path,Map<String,String> headers,byte[] body,String contentType) throws Exception{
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
        String boundary="----v302b"+UUID.randomUUID().toString().replace("-","");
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
            var out=new ByteArrayOutputStream();document.write(out);return out.toByteArray();
        }
    }
    static String space(String prefix){return "org:"+prefix+"-"+UUID.randomUUID().toString().substring(0,8);}
}
