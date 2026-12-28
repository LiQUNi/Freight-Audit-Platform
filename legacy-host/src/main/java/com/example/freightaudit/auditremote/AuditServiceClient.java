package com.example.freightaudit.auditremote;

import com.example.freightaudit.Json;
import com.example.freightaudit.security.TenantContext;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 过渡 facade → audit 远程调用（契约 audit-core 1.0）。
 * 每个请求都带短时签名信封（调用方/操作/动作/请求摘要），audit 收到后再向 identity 复核动作；
 * GET 摘要覆盖“METHOD 路径（不含查询串）”，写操作覆盖请求体字节，二者都与 audit 守卫一致。
 */
@Component
public class AuditServiceClient {
    public record Reply(int status,String contentType,byte[] body){}
    private static final String CALLER="legacy-host";
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final boolean enabled;
    private final Duration timeout;
    @Autowired
    public AuditServiceClient(@Value("${audit.remote.enabled:false}") boolean enabled,
            @Value("${audit.remote.base-url:}") String baseUrl,
            @Value("${audit.internal.secret:}") String secret,
            @Value("${audit.remote.timeout-ms:120000}") long timeoutMs){
        this.enabled=enabled;
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=(secret==null?"":secret).getBytes(StandardCharsets.UTF_8);
        this.timeout=Duration.ofMillis(timeoutMs>0?timeoutMs:120000);
    }
    public AuditServiceClient(boolean enabled,String baseUrl,String secret){this(enabled,baseUrl,secret,120000L);}
    public boolean enabled(){return enabled&&!baseUrl.isBlank()&&secret.length>=16;}

    /* ---------- 合同/费率 ---------- */

    public Reply contracts(TenantContext tenant){
        return get(tenant,"/internal/audit/contracts","AUDIT_CONTRACT_LIST");
    }
    public Reply contractSearch(TenantContext tenant,Map<String,String> query){
        String path="/internal/audit/contracts/search";
        return get(tenant,path+queryString(query),"AUDIT_CONTRACT_LIST");
    }
    public Reply contract(TenantContext tenant,UUID id){
        return get(tenant,"/internal/audit/contracts/"+id,"AUDIT_CONTRACT_VIEW");
    }
    public Reply draft(TenantContext tenant,String body){
        return send("POST","/internal/audit/contracts",tenant,"AUDIT_CONTRACT_DRAFT",body);
    }
    public Reply revise(TenantContext tenant,UUID id,String body){
        return send("PUT","/internal/audit/contracts/"+id,tenant,"AUDIT_CONTRACT_DRAFT",body);
    }
    public Reply submit(TenantContext tenant,UUID id){
        return send("POST","/internal/audit/contracts/"+id+":submit",tenant,"AUDIT_CONTRACT_SUBMIT","{}");
    }
    public Reply approve(TenantContext tenant,UUID id){
        return send("POST","/internal/audit/contracts/"+id+":approve",tenant,"AUDIT_CONTRACT_APPROVE","{}");
    }
    public Reply returnToDraft(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/audit/contracts/"+id+":return",tenant,"AUDIT_CONTRACT_RETURN",body);
    }
    public Reply publish(TenantContext tenant,UUID id){
        return send("POST","/internal/audit/contracts/"+id+":publish",tenant,"AUDIT_CONTRACT_PUBLISH","{}");
    }
    public Reply withdraw(TenantContext tenant,UUID id){
        return send("POST","/internal/audit/contracts/"+id+":withdraw",tenant,"AUDIT_CONTRACT_WITHDRAW","{}");
    }
    public Reply review(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/audit/contracts/"+id+"/reviews",tenant,"AUDIT_CONTRACT_REVIEW",body);
    }

    /* ---------- 费率附件归属与映射（原件/行归 document） ---------- */

    public Reply attachments(TenantContext tenant,UUID version){
        return get(tenant,"/internal/audit/contracts/"+version+"/attachments","AUDIT_CONTRACT_VIEW");
    }
    public Reply contractStatus(TenantContext tenant,UUID version){
        return get(tenant,"/internal/audit/contracts/"+version+"/status","AUDIT_CONTRACT_VIEW");
    }
    public Reply attachmentForContent(TenantContext tenant,UUID version,String sha256){
        return get(tenant,"/internal/audit/contracts/"+version+"/attachments?sha256="+sha256,"AUDIT_CONTRACT_VIEW");
    }
    public Reply attach(TenantContext tenant,UUID version,String body){
        return send("POST","/internal/audit/contracts/"+version+"/attachments",tenant,"AUDIT_CONTRACT_DRAFT",body);
    }
    public Reply attachmentVersion(TenantContext tenant,UUID attachment){
        return get(tenant,"/internal/audit/attachments/"+attachment,"AUDIT_CONTRACT_VIEW");
    }
    public Reply mappings(TenantContext tenant,UUID attachment){
        return get(tenant,"/internal/audit/attachments/"+attachment+"/mappings","AUDIT_CONTRACT_VIEW");
    }
    public Reply map(TenantContext tenant,UUID attachment,String body){
        return send("PUT","/internal/audit/attachments/"+attachment+"/mappings",tenant,"AUDIT_CONTRACT_DRAFT",body);
    }
    public Reply clearMapping(TenantContext tenant,UUID attachment,String field){
        return send("DELETE","/internal/audit/attachments/"+attachment+"/mappings/"+field,tenant,"AUDIT_CONTRACT_DRAFT","");
    }

    /* ---------- 数据集/运行/结果 ---------- */

    public Reply datasets(TenantContext tenant){
        return get(tenant,"/internal/audit/datasets","AUDIT_DATASET_LIST");
    }
    public Reply dataset(TenantContext tenant,UUID id){
        return get(tenant,"/internal/audit/datasets/"+id,"AUDIT_DATASET_VIEW");
    }
    public Reply importDataset(TenantContext tenant,String body){
        return send("POST","/internal/audit/datasets",tenant,"AUDIT_DATASET_IMPORT",body);
    }
    public Reply runs(TenantContext tenant){
        return get(tenant,"/internal/audit/runs","AUDIT_RUN_LIST");
    }
    public Reply results(TenantContext tenant,UUID run){
        return get(tenant,"/internal/audit/runs/"+run+"/results","AUDIT_RESULT_LIST");
    }
    public Reply result(TenantContext tenant,UUID run,String tracking){
        return get(tenant,"/internal/audit/runs/"+run+"/results/"+tracking,"AUDIT_RESULT_VIEW");
    }
    public Reply resultsPage(TenantContext tenant,UUID run,int offset,int limit,String q){
        String path="/internal/audit/runs/"+run+"/results/page";
        return get(tenant,path+queryString(Map.of("offset",Integer.toString(offset),"limit",Integer.toString(limit),
            "q",q==null?"":q)),"AUDIT_RESULT_LIST");
    }
    /** 队列页/统计/导出：view∈{page,summary,rows,legacy}，筛选与排序口径由 audit 统一。 */
    public Reply queue(TenantContext tenant,UUID run,String body){
        return send("POST","/internal/audit/runs/"+run+"/queue",tenant,"AUDIT_QUEUE_READ",body);
    }

    /* ---------- 账单候选 ---------- */

    public Reply bills(TenantContext tenant){
        return get(tenant,"/internal/audit/bills","AUDIT_BILL_LIST");
    }
    public Reply bill(TenantContext tenant,UUID id){
        return get(tenant,"/internal/audit/bills/"+id,"AUDIT_BILL_VIEW");
    }
    /* ---------- D：关系导入/run 生命周期/调整/重复复核/账单确认 ---------- */

    public record Part(String name,String filename,String mediaType,byte[] bytes){}

    public Reply relationsPreview(TenantContext tenant,String carrier,String contract,Part warehouse,Part bills){
        return multipart("/internal/audit/relations/preview",tenant,"RELATIONS_PREVIEW",
            canonical("RELATIONS_PREVIEW",carrier,contract,sha256(warehouse.bytes()),sha256(bills.bytes())),
            Map.of("carrier",carrier,"contract",contract),java.util.List.of(warehouse,bills));
    }
    public Reply relationsConfirm(TenantContext tenant,String name,String carrier,String contract,
            Part warehouse,Part bills,String confirmation){
        return multipart("/internal/audit/relations/confirm",tenant,"RELATIONS_CONFIRM",
            canonical("RELATIONS_CONFIRM",name,carrier,contract,sha256(warehouse.bytes()),sha256(bills.bytes()),
                confirmation),
            Map.of("name",name,"carrier",carrier,"contract",contract,"confirmation",confirmation),
            java.util.List.of(warehouse,bills));
    }
    public Reply relationDetail(TenantContext tenant,UUID input,int offset,int limit){
        return get(tenant,"/internal/audit/relations/"+input+"/detail"+queryString(
            Map.of("offset",Integer.toString(offset),"limit",Integer.toString(limit))),"RELATIONS_DETAIL");
    }
    public Reply relationRecalculate(TenantContext tenant,UUID input){
        return send("POST","/internal/audit/relations/"+input+"/recalculate",tenant,"RELATIONS_RECALCULATE","");
    }
    public Reply runStatus(TenantContext tenant,UUID run){
        return get(tenant,"/internal/audit/runs/"+run+"/status","RUN_STATUS");
    }
    public Reply resumeRun(TenantContext tenant,UUID run){
        return send("POST","/internal/audit/runs/"+run+"/resume",tenant,"RUN_RESUME","");
    }
    public Reply cancelRun(TenantContext tenant,UUID run){
        return send("POST","/internal/audit/runs/"+run+"/cancel",tenant,"RUN_CANCEL","");
    }
    public Reply confirmAdjustment(TenantContext tenant,UUID id,UUID targetRevision,String reason){
        var fields=new LinkedHashMap<String,Object>();
        fields.put("targetRevision",targetRevision==null?"":targetRevision.toString());
        fields.put("reason",reason==null?"":reason);
        return send("POST","/internal/audit/adjustments/"+id+"/confirm",tenant,"ADJUSTMENT_CONFIRM",Json.write(fields));
    }
    public Reply rejectAdjustment(TenantContext tenant,UUID id,String reason){
        return send("POST","/internal/audit/adjustments/"+id+"/reject",tenant,"ADJUSTMENT_REJECT",
            Json.write(Map.of("reason",reason==null?"":reason)));
    }
    public Reply reviewDuplicate(TenantContext tenant,UUID revision,String decision,UUID canonicalLineId,String reason){
        var fields=new LinkedHashMap<String,Object>();
        fields.put("decision",decision);
        fields.put("canonicalLineId",canonicalLineId==null?"":canonicalLineId.toString());
        fields.put("reason",reason==null?"":reason);
        return send("POST","/internal/audit/duplicates/"+revision+"/review",tenant,"DUPLICATE_REVIEW_DECIDE",
            Json.write(fields));
    }
    public Reply billStatement(TenantContext tenant,String carrier,String contract,Part file){
        return multipart("/internal/audit/bills/statements",tenant,"BILL_STATEMENT_UPLOAD",
            canonical("BILL_STATEMENT_UPLOAD",carrier,contract,sha256(file.bytes())),
            Map.of("carrier",carrier,"contract",contract),java.util.List.of(file));
    }
    public Reply confirmBill(TenantContext tenant,UUID bill){
        return send("POST","/internal/audit/bills/"+bill+"/confirm",tenant,"BILL_CONFIRM_DECIDE","");
    }
    public Reply saveBillLines(TenantContext tenant,UUID bill,String body){
        return send("PUT","/internal/audit/bills/"+bill+"/lines",tenant,"AUDIT_BILL_LINES",body);
    }
    public Reply billByTask(TenantContext tenant,UUID task){
        return get(tenant,"/internal/audit/bills/by-task/"+task,"AUDIT_BILL_VIEW");
    }
    public Reply startDatasetRun(TenantContext tenant,UUID dataset){
        return send("POST","/internal/audit/dataset-runs",tenant,"DATASET_RUN",
            Json.write(Map.of("datasetId",dataset.toString())));
    }
    public Reply restartDatasetRun(TenantContext tenant,UUID run){
        return send("POST","/internal/audit/dataset-runs/"+run+"/restart",tenant,"DATASET_RUN_RESTART","");
    }

    /* ---------- 关系输入（只读列表） ---------- */

    public Reply relations(TenantContext tenant){
        return get(tenant,"/internal/audit/relations","AUDIT_READ");
    }
    public Reply relationContracts(TenantContext tenant){
        return get(tenant,"/internal/audit/relations/contracts","AUDIT_READ");
    }

    /* ---------- document 事件与候选可见性（C3） ---------- */

    /** 原样转发已签名的 ExtractionReady：audit 用同一密钥验签并幂等消费。 */
    public Reply documentEvent(byte[] body,String signature){
        if(!enabled())throw new AuditUnavailableException("audit 远程访问未启用或未配置");
        var request=HttpRequest.newBuilder(URI.create(baseUrl+"/internal/audit/document-events"))
            .timeout(Duration.ofSeconds(30)).header("Content-Type","application/json")
            .header("X-Document-Signature",signature==null?"":signature)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body==null?new byte[0]:body));
        try{
            HttpResponse<byte[]> response=http.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
            String type=response.headers().firstValue("Content-Type").orElse("application/json");
            return new Reply(response.statusCode(),type,response.body());
        }catch(IOException failure){
            throw new AuditUnavailableException("audit 服务不可达，已停止事件交付",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new AuditUnavailableException("audit 调用被中断",failure);
        }
    }
    public Reply candidateDelivered(TenantContext tenant,UUID candidate){
        return get(tenant,"/internal/audit/candidates/"+candidate+"/delivered","AUDIT_CANDIDATE_DELIVERY");
    }
    public Reply sourceCandidate(TenantContext tenant,String sourceDocumentId){
        return get(tenant,"/internal/audit/candidates/source"+queryString(Map.of("sourceDocumentId",sourceDocumentId)),
            "AUDIT_CANDIDATE_DELIVERY");
    }

    /* ---------- 传输 ---------- */

    private Reply get(TenantContext tenant,String path,String action){
        String digestPath=path.contains("?")?path.substring(0,path.indexOf('?')):path;
        return send("GET",path,tenant,action,digestOf("GET",digestPath),null);
    }
    private Reply send(String method,String path,TenantContext tenant,String action,String body){
        return send(method,path,tenant,action,sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8)),body);
    }
    private Reply send(String method,String path,TenantContext tenant,String action,String digest,String body){
        return raw(method,path,tenant,action,digest,body==null?null:body.getBytes(StandardCharsets.UTF_8),
            body==null?null:"application/json");
    }

    /** multipart 上传：字段与文件同一次请求；摘要覆盖字段与各件内容哈希（与 audit 守卫同一规范串）。 */
    private Reply multipart(String path,TenantContext tenant,String action,String canonical,
            Map<String,String> fields,java.util.List<Part> files){
        String boundary="----v304"+UUID.randomUUID().toString().replace("-","");
        var out=new java.io.ByteArrayOutputStream();
        try{
            for(var field:fields.entrySet()){
                out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+field.getKey()+"\"\r\n\r\n"
                    +field.getValue()+"\r\n").getBytes(StandardCharsets.UTF_8));
            }
            for(var file:files){
                out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+file.name()+"\"; filename=\""
                    +file.filename()+"\"\r\nContent-Type: "+file.mediaType()+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(file.bytes());
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        }catch(IOException failure){throw new IllegalStateException("无法编码上传内容",failure);}
        return raw("POST",path,tenant,action,sha256(canonical.getBytes(StandardCharsets.UTF_8)),out.toByteArray(),
            "multipart/form-data; boundary="+boundary);
    }
    private static String canonical(String... parts){
        var text=new StringBuilder();
        for(var part:parts)text.append(part==null?"":part).append('\n');
        return text.toString();
    }
    private Reply raw(String method,String path,TenantContext tenant,String action,String digest,byte[] body,
            String contentType){
        if(!enabled())throw new AuditUnavailableException("audit 远程访问未启用或未配置");
        Map<String,String> headers=envelope(tenant,action,digest);
        HttpRequest.Builder builder=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout)
            .method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(builder::header);
        if(body!=null&&contentType!=null)builder.header("Content-Type",contentType);
        try{
            HttpResponse<byte[]> response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
            String type=response.headers().firstValue("Content-Type").orElse("application/json");
            return new Reply(response.statusCode(),type,response.body());
        }catch(IOException failure){
            throw new AuditUnavailableException("audit 服务不可达，已停止本次操作",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new AuditUnavailableException("audit 调用被中断",failure);
        }
    }

    /** 信封字段与签名串与 AUTH 契约一致；角色不参与签名，由 identity 复核当前值。 */
    private Map<String,String> envelope(TenantContext tenant,String action,String digest){
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now);
        String expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String canonical=String.join("|",CALLER,operation,tenant.actor(),tenant.tenant(),action,digest,issued,expires,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",CALLER);fields.put("operationId",operation);
        fields.put("actor",tenant.actor());
        fields.put("space",Map.of("kind",tenant.organization()?"ORGANIZATION":"PERSONAL","id",tenant.tenant()));
        fields.put("organizationRole",tenant.organizationRole());
        fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issued);fields.put("expiresAt",expires);fields.put("nonce",nonce);
        return Map.of("X-Audit-Envelope",Json.write(fields),"X-Audit-Signature",hmac(canonical));
    }
    private static String queryString(Map<String,String> query){
        if(query==null||query.isEmpty())return "";
        var out=new StringBuilder("?");
        boolean first=true;
        for(var entry:query.entrySet()){
            if(entry.getValue()==null)continue;
            if(!first)out.append('&');
            first=false;
            out.append(URLEncoder.encode(entry.getKey(),StandardCharsets.UTF_8)).append('=')
                .append(URLEncoder.encode(entry.getValue(),StandardCharsets.UTF_8));
        }
        return first?"":out.toString();
    }
    public static String digestOf(String method,String path){
        return sha256((method.toUpperCase(Locale.ROOT)+" "+path).getBytes(StandardCharsets.UTF_8));
    }
    public static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算信封签名",failure);}
    }
}
