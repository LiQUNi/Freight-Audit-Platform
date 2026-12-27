package com.example.freightaudit.audit.document;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.security.TenantContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 过渡 facade → document 远程调用（契约 document-intake-and-evidence 1.0）。
 * 每个请求都用短时签名信封携带已验证的 actor/space/role；document 会再向 authority 复核。
 * 请求摘要约定：读/取消 sha256("METHOD 路径含查询串")，单件受理为原件字节 SHA-256，
 * 图片组为 sha256(kind+"\n"+Σ(sha+"\n"+文件名+"\n"))。
 */
@Component
public class RemoteDocumentClient {
    public record Reply(int status,String contentType,byte[] body){}
    public record Part(String filename,String mediaType,byte[] bytes){}
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final byte[] secret;
    public RemoteDocumentClient(@Value("${audit.document.base-url:}") String baseUrl,
            @Value("${audit.internal.secret:}") String secret){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=secret.getBytes(StandardCharsets.UTF_8);
    }
    public boolean configured(){return !baseUrl.isBlank()&&secret.length>=16;}

    public Reply upload(TenantContext tenant,String kind,String filename,String mediaType,byte[] bytes,
            Map<String,Object> context){
        String sha=sha256(bytes);
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);metadata.put("filename",filename);
        metadata.put("mediaType",mediaType);metadata.put("size",bytes.length);metadata.put("sha256",sha);
        if(context!=null&&!context.isEmpty())metadata.put("context",context);
        var form=new ArrayList<Part>();
        form.add(new Part(null,"application/json",Json.write(metadata).getBytes(StandardCharsets.UTF_8)));
        form.add(new Part(filename,mediaType,bytes));
        return send("POST","/internal/documents/receipts",tenant,"DOCUMENT_UPLOAD",sha,form);
    }
    public Reply uploadImages(TenantContext tenant,String kind,List<Part> files,Map<String,Object> context){
        var digest=newDigest();
        digest.update((kind+"\n").getBytes(StandardCharsets.UTF_8));
        var form=new ArrayList<Part>();
        for(var file:files)
            digest.update((sha256(file.bytes())+"\n"+file.filename()+"\n").getBytes(StandardCharsets.UTF_8));
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);
        if(context!=null&&!context.isEmpty())metadata.put("context",context);
        form.add(new Part(null,"application/json",Json.write(metadata).getBytes(StandardCharsets.UTF_8)));
        form.addAll(files);
        return send("POST","/internal/documents/receipts:images",tenant,"DOCUMENT_UPLOAD",
            HexFormat.of().formatHex(digest.digest()),form);
    }
    public Reply get(TenantContext tenant,String path,String action){
        return send("GET",path,tenant,action,requestDigest("GET",path),null);
    }
    public Reply post(TenantContext tenant,String path,String action){
        return send("POST",path,tenant,action,requestDigest("POST",path),null);
    }
    /** 同步合同文本提取：摘要覆盖文本内容，避免同路径不同条款复用签名。 */
    public Reply extractContractText(TenantContext tenant,String text){
        return sendJson("/internal/documents/contract-extractions",tenant,"DOCUMENT_EXTRACT",
            sha256Hex(("CONTRACT_TEXT\n"+text).getBytes(StandardCharsets.UTF_8)),Map.of("text",text));
    }
    public Reply extractContractFile(TenantContext tenant,String filename,byte[] bytes){
        return send("POST","/internal/documents/contract-extractions:file",tenant,"DOCUMENT_EXTRACT",sha256(bytes),
            List.of(new Part(filename,"application/pdf",bytes)));
    }
    public Reply extractBillText(TenantContext tenant,String text){
        return sendJson("/internal/documents/bill-extractions",tenant,"DOCUMENT_EXTRACT",
            sha256Hex(("BILL_TEXT\n"+text).getBytes(StandardCharsets.UTF_8)),Map.of("text",text));
    }
    public Reply extractBillFile(TenantContext tenant,String filename,byte[] bytes){
        return send("POST","/internal/documents/bill-extractions:file",tenant,"DOCUMENT_EXTRACT",sha256(bytes),
            List.of(new Part(filename,"application/pdf",bytes)));
    }
    public Reply extraction(TenantContext tenant,UUID id){
        return get(tenant,"/internal/documents/extractions/"+id,"DOCUMENT_STATUS");
    }
    public Reply extractions(TenantContext tenant,int limit){
        return get(tenant,"/internal/documents/extractions?limit="+limit,"DOCUMENT_STATUS");
    }
    public Reply extractionOriginal(TenantContext tenant,UUID id){
        return get(tenant,"/internal/documents/extractions/"+id+"/original","DOCUMENT_DOWNLOAD");
    }
    public Reply capabilities(TenantContext tenant){
        return get(tenant,"/internal/documents/capabilities","DOCUMENT_STATUS");
    }
    /** V3-02-D：费率附件上传/读取；版本归属仍由宿主写 tariff_version_attachment。 */
    public Reply uploadRateAttachment(TenantContext tenant,String filename,byte[] bytes){
        return send("POST","/internal/documents/rate-attachments",tenant,"DOCUMENT_EXTRACT",sha256(bytes),
            List.of(new Part(filename,"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes)));
    }
    public Reply rateAttachment(TenantContext tenant,UUID id){
        return get(tenant,"/internal/documents/rate-attachments/"+id,"DOCUMENT_STATUS");
    }
    public Reply rateAttachmentRows(TenantContext tenant,UUID id,int sheet,int offset,int limit){
        return get(tenant,"/internal/documents/rate-attachments/"+id+"/rows?sheet="+sheet+"&offset="+offset+"&limit="+limit,
            "DOCUMENT_STATUS");
    }
    public Reply rateAttachmentSource(TenantContext tenant,UUID id){
        return get(tenant,"/internal/documents/rate-attachments/"+id+"/source","DOCUMENT_DOWNLOAD");
    }
    public Reply rateAttachmentSummaries(TenantContext tenant,List<UUID> ids){
        String canonical="RATE_ATTACHMENT_IDS\n"+String.join(",",ids.stream().map(UUID::toString).toList());
        return sendJson("/internal/documents/rate-attachments:summaries",tenant,"DOCUMENT_STATUS",
            sha256Hex(canonical.getBytes(StandardCharsets.UTF_8)),Map.of("ids",ids));
    }
    /**
     * V3-04-D：交运/账单表原件（CSV/XLSX）登记到 document，返回原件 id 供 audit 受控引用。
     * 请求摘要为原件字节 SHA-256；document 同内容幂等复用。
     */
    public Reply storeOriginal(TenantContext tenant,String kind,String filename,String mediaType,byte[] bytes){
        String sha=sha256(bytes);
        var metadata=new LinkedHashMap<String,Object>();
        metadata.put("schemaVersion","1.0");metadata.put("kind",kind);metadata.put("filename",filename);
        metadata.put("mediaType",mediaType);metadata.put("size",bytes.length);metadata.put("sha256",sha);
        var form=new ArrayList<Part>();
        form.add(new Part(null,"application/json",Json.write(metadata).getBytes(StandardCharsets.UTF_8)));
        form.add(new Part(filename,mediaType,bytes));
        return send("POST","/internal/documents/originals",tenant,"DOCUMENT_UPLOAD",sha,form);
    }
    /** 候选页与文字位置：账单行证据校验只读 document，不在 audit 复制页内容。 */
    public Reply candidatePages(TenantContext tenant,UUID candidate){
        return get(tenant,"/internal/documents/candidates/"+candidate+"/pages","CANDIDATE_REVIEW");
    }

    private Reply sendJson(String path,TenantContext tenant,String action,String digest,Object body){
        if(!configured())throw new RemoteCallException("document 远程访问未配置");
        Map<String,String> headers=envelope(tenant,action,digest);
        byte[] payload=Json.write(body).getBytes(StandardCharsets.UTF_8);
        HttpRequest.Builder builder=HttpRequest.newBuilder(URI.create(baseUrl+path))
            .timeout(Duration.ofSeconds(300)).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        headers.forEach(builder::header);
        try{
            HttpResponse<byte[]> response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
            String type=response.headers().firstValue("Content-Type").orElse("application/json");
            return new Reply(response.statusCode(),type,response.body());
        }catch(IOException failure){
            throw new RemoteCallException("document 服务不可达，已停止本次操作",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new RemoteCallException("document 调用被中断",failure);
        }
    }

    private Reply send(String method,String path,TenantContext tenant,String action,String digest,List<Part> form){
        if(!configured())throw new RemoteCallException("document 远程访问未配置");
        Form encoded=form==null?null:multipart(form);
        Map<String,String> headers=envelope(tenant,action,digest);
        HttpRequest.Builder builder=HttpRequest.newBuilder(URI.create(baseUrl+path))
            .timeout(Duration.ofSeconds(300)).method(method,encoded==null
                ?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(encoded.body()));
        headers.forEach(builder::header);
        if(encoded!=null)builder.header("Content-Type",encoded.contentType());
        try{
            HttpResponse<byte[]> response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
            String type=response.headers().firstValue("Content-Type").orElse("application/json");
            return new Reply(response.statusCode(),type,response.body());
        }catch(IOException failure){
            throw new RemoteCallException("document 服务不可达，已停止本次操作",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new RemoteCallException("document 调用被中断",failure);
        }
    }

    /** 信封字段与签名串与 AUTH 契约一致；角色不参与签名，由 authority 复核当前值。 */
    private Map<String,String> envelope(TenantContext tenant,String action,String digest){
        String caller="legacy-host",operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now);
        String expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String canonical=String.join("|",caller,operation,tenant.actor(),tenant.tenant(),action,digest,issued,expires,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",caller);fields.put("operationId",operation);
        fields.put("actor",tenant.actor());
        fields.put("space",Map.of("kind",tenant.organization()?"ORGANIZATION":"PERSONAL","id",tenant.tenant()));
        fields.put("organizationRole",tenant.organizationRole());
        fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issued);fields.put("expiresAt",expires);fields.put("nonce",nonce);
        return Map.of("X-Audit-Envelope",Json.write(fields),"X-Audit-Signature",hmac(canonical));
    }
    public static String requestDigest(String method,String path){
        return sha256Hex((method.toUpperCase(Locale.ROOT)+" "+path).getBytes(StandardCharsets.UTF_8));
    }
    public static String sha256(byte[] bytes){return sha256Hex(bytes);}
    private static String sha256Hex(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
    private static MessageDigest newDigest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算信封签名",failure);}
    }

    private record Form(byte[] body,String contentType){}
    private static Form multipart(List<Part> parts){
        String boundary="----v302"+UUID.randomUUID().toString().replace("-","");
        var out=new ByteArrayOutputStream();
        try{
            for(var part:parts){
                out.write(("--"+boundary+"\r\n").getBytes(StandardCharsets.UTF_8));
                if(part.filename()==null)
                    out.write(("Content-Disposition: form-data; name=\"metadata\"\r\n").getBytes(StandardCharsets.UTF_8));
                else
                    out.write(("Content-Disposition: form-data; name=\"file\"; filename=\""+part.filename()
                        +"\"\r\nContent-Type: "+part.mediaType()+"\r\n").getBytes(StandardCharsets.UTF_8));
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                out.write(part.bytes());
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        }catch(IOException failure){throw new UncheckedIOException(failure);}
        return new Form(out.toByteArray(),"multipart/form-data; boundary="+boundary);
    }
}
