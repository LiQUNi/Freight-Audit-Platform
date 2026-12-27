package com.example.freightaudit.disputeremote;

import com.example.freightaudit.Json;
import com.example.freightaudit.security.TenantContext;
import java.io.IOException;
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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 过渡 facade → dispute 远程调用（DisputeInternal 1.0）。
 * 金额、占用、状态与登记事实只在 dispute 库写入；宿主只发动作并读取投影。
 * 每个请求带短时签名信封，dispute 收到后再向 identity 复核当前角色；GET 摘要覆盖“METHOD 路径”。
 */
@Component
public class DisputeServiceClient {
    public record Reply(int status,String contentType,byte[] body){}
    private static final String CALLER="legacy-host";
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final boolean enabled;
    public DisputeServiceClient(@Value("${dispute.remote.enabled:true}") boolean enabled,
            @Value("${dispute.remote.base-url:}") String baseUrl,
            @Value("${dispute.internal.secret:}") String secret){
        this.enabled=enabled;
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=(secret==null?"":secret).getBytes(StandardCharsets.UTF_8);
    }
    public boolean enabled(){return enabled&&!baseUrl.isBlank()&&secret.length>=16;}

    /* ---------- 案件 ---------- */

    public Reply cases(TenantContext tenant){
        return get(tenant,"/internal/dispute/cases","DISPUTE_CASE_LIST");
    }
    public Reply search(TenantContext tenant,String body){
        return send("POST","/internal/dispute/cases/search",tenant,"DISPUTE_CASE_SEARCH",body);
    }
    public Reply eligible(TenantContext tenant,String body){
        return send("POST","/internal/dispute/cases/eligible",tenant,"DISPUTE_CASE_ELIGIBLE",body);
    }
    public Reply detail(TenantContext tenant,UUID id){
        return get(tenant,"/internal/dispute/cases/"+id,"DISPUTE_CASE_VIEW");
    }
    public Reply create(TenantContext tenant,String body){
        return send("POST","/internal/dispute/cases",tenant,"DISPUTE_CASE_CREATE",body);
    }
    public Reply update(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/update",tenant,"DISPUTE_CASE_UPDATE",body);
    }
    public Reply submit(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/submit",tenant,"DISPUTE_CASE_SUBMIT",body);
    }
    public Reply returnCase(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/return",tenant,"DISPUTE_CASE_RETURN",body);
    }
    public Reply approve(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/approve",tenant,"DISPUTE_CASE_APPROVE",body);
    }
    public Reply reopen(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/reopen",tenant,"DISPUTE_CASE_REOPEN",body);
    }
    public Reply register(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/register",tenant,"DISPUTE_CASE_REGISTER",body);
    }
    public Reply cancel(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/cancel",tenant,"DISPUTE_CASE_CANCEL",body);
    }
    public Reply decision(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/decision",tenant,"DISPUTE_CASE_DECISION",body);
    }
    public Reply payment(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/payments",tenant,"DISPUTE_CASE_PAYMENT",body);
    }
    public Reply reverse(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/reversals",tenant,"DISPUTE_CASE_REVERSE",body);
    }
    public Reply close(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/cases/"+id+"/close",tenant,"DISPUTE_CASE_CLOSE",body);
    }

    /* ---------- 只读组合（详情页/队列/工作台） ---------- */

    public Reply byShipment(TenantContext tenant,UUID run,String tracking){
        return send("POST","/internal/dispute/cases/by-shipment",tenant,"DISPUTE_CASE_BY_SHIPMENT",
            Json.write(Map.of("runId",run.toString(),"tracking",tracking)));
    }
    public Reply prior(TenantContext tenant,UUID run,String tracking){
        return send("POST","/internal/dispute/cases/prior",tenant,"DISPUTE_CASE_PRIOR",
            Json.write(Map.of("runId",run.toString(),"tracking",tracking)));
    }
    public Reply runCases(TenantContext tenant,UUID run){
        return send("POST","/internal/dispute/cases/run-summary",tenant,"DISPUTE_CASE_RUN_SUMMARY",
            Json.write(Map.of("runId",run.toString())));
    }

    /* ---------- 兼容核销 ---------- */

    public Reply balances(TenantContext tenant){
        return get(tenant,"/internal/dispute/recovery","DISPUTE_RECOVERY_READ");
    }
    public Reply returnDraft(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/recovery/"+id+"/return",tenant,"DISPUTE_RECOVERY_RETURN",body);
    }
    public Reply recoveryDecision(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/recovery/"+id+"/decision",tenant,"DISPUTE_RECOVERY_DECISION",body);
    }
    public Reply recoveryPayment(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/recovery/"+id+"/payment",tenant,"DISPUTE_RECOVERY_PAYMENT",body);
    }
    public Reply importPayments(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/recovery/"+id+"/import",tenant,"DISPUTE_RECOVERY_IMPORT",body);
    }

    /* ---------- LEGACY 案件 ---------- */

    public Reply legacyOpen(TenantContext tenant,UUID run,String tracking){
        return send("POST","/internal/dispute/legacy/open",tenant,"DISPUTE_LEGACY_OPEN",
            Json.write(Map.of("runId",run.toString(),"tracking",tracking)));
    }
    public Reply legacyEdit(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/legacy/"+id+"/edit",tenant,"DISPUTE_LEGACY_EDIT",body);
    }
    public Reply legacySubmit(TenantContext tenant,UUID id,String body){
        return send("POST","/internal/dispute/legacy/"+id+"/submit",tenant,"DISPUTE_LEGACY_SUBMIT",body);
    }
    public Reply letterData(TenantContext tenant,UUID id){
        return get(tenant,"/internal/dispute/legacy/"+id,"DISPUTE_LEGACY_VIEW");
    }

    /* ---------- 传输 ---------- */

    private Reply get(TenantContext tenant,String path,String action){
        String digestPath=path.contains("?")?path.substring(0,path.indexOf('?')):path;
        return raw("GET",path,tenant,action,digestOf("GET",digestPath),null);
    }
    private Reply send(String method,String path,TenantContext tenant,String action,String body){
        return raw(method,path,tenant,action,sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8)),
            body==null?"":body);
    }
    private Reply raw(String method,String path,TenantContext tenant,String action,String digest,String body){
        if(!enabled())throw new DisputeUnavailableException("dispute 远程访问未启用或未配置");
        Map<String,String> headers=envelope(tenant,action,digest);
        var builder=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(Duration.ofSeconds(60))
            .method(method,body==null?HttpRequest.BodyPublishers.noBody()
                :HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        if(body!=null)builder.header("Content-Type","application/json");
        try{
            HttpResponse<byte[]> response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
            String type=response.headers().firstValue("Content-Type").orElse("application/json");
            return new Reply(response.statusCode(),type,response.body());
        }catch(IOException failure){
            throw new DisputeUnavailableException("dispute 服务不可达，已停止本次操作",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new DisputeUnavailableException("dispute 调用被中断",failure);
        }
    }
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
        return Map.of("X-Dispute-Envelope",Json.write(fields),"X-Dispute-Signature",hmac(canonical));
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
