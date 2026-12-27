package com.example.freightaudit.dispute.auditremote;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * dispute → audit 的只读快照与 FIN 准入客户端。
 * 1) 评估快照/结果快照/资格分页都是只读查询，用于本地事务内写入来源证据，不做跨库 JOIN；
 * 2) acquire/bind/release/query 复用 04-B 冻结的 FIN 契约 1.0，claimKey 由 dispute 生成；
 * 3) audit 不可达一律 503 关闭动作，不回退到陈旧快照，也不在本地伪造准入。
 */
@Component
public class AuditAuthorityClient {
    public static final String HEADER_ENVELOPE="X-Audit-Envelope",HEADER_SIGNATURE="X-Audit-Signature";
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final String caller;
    private final Duration timeout;
    public AuditAuthorityClient(@Value("${dispute.audit.url:}") String baseUrl,
            @Value("${dispute.internal.secret:}") String secret,
            @Value("${dispute.audit.caller:dispute-host}") String caller,
            @Value("${dispute.audit.timeout-ms:5000}") long timeoutMs){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=secret==null?new byte[0]:secret.getBytes(StandardCharsets.UTF_8);
        this.caller=caller==null||caller.isBlank()?"dispute-host":caller;
        this.timeout=Duration.ofMillis(timeoutMs);
    }
    public boolean configured(){return !baseUrl.isBlank()&&secret.length>=16;}

    /* ---------- 只读来源快照 ---------- */

    /** 稳定收费身份 + 已发布评估快照；不存在/不可见返回 404，资格不符返回 422。 */
    public JsonNode assessmentSnapshot(TenantContext tenant,UUID assessmentId){
        return post(tenant,"/internal/audit/claims/snapshot","AUDIT_CLAIM_SNAPSHOT",
            Json.write(Map.of("assessmentId",assessmentId.toString())));
    }

    /** LEGACY 结果快照：run 状态、可申诉金额、币种、质量问题、登记指纹与证据摘要。 */
    public JsonNode resultSnapshot(TenantContext tenant,UUID run,String tracking){
        var body=new LinkedHashMap<String,Object>();
        body.put("runId",run.toString());body.put("tracking",tracking);
        return post(tenant,"/internal/audit/claims/result-snapshot","AUDIT_RESULT_SNAPSHOT",Json.write(body));
    }

    /** 可建案收费行分页（audit 只提供评估/收费/交运事实，额度由 dispute 本地计算）。 */
    public JsonNode eligibilityPage(TenantContext tenant,UUID inputRevisionId,int offset,int limit){
        var body=new LinkedHashMap<String,Object>();
        body.put("inputRevisionId",inputRevisionId.toString());
        body.put("offset",offset);body.put("limit",limit);
        return post(tenant,"/internal/audit/claims/eligibility","AUDIT_ELIGIBILITY_PAGE",Json.write(body));
    }

    /* ---------- FIN 准入 ---------- */

    public JsonNode acquire(TenantContext tenant,Map<String,Object> request){
        return post(tenant,"/internal/audit/claims/acquire","AUDIT_CLAIM_ACQUIRE",Json.write(request));
    }
    public JsonNode bind(TenantContext tenant,String claimKey,UUID caseId,UUID allocationId){
        var body=new LinkedHashMap<String,Object>();
        body.put("caseId",caseId.toString());
        if(allocationId!=null)body.put("allocationId",allocationId.toString());
        return post(tenant,"/internal/audit/claims/"+claimKey+"/bind","AUDIT_CLAIM_BIND",Json.write(body));
    }
    public JsonNode release(TenantContext tenant,String claimKey,String reason){
        return post(tenant,"/internal/audit/claims/"+claimKey+"/release","AUDIT_CLAIM_RELEASE",
            Json.write(Map.of("reason",reason==null?"":reason)));
    }
    /** 后台补偿没有用户身份：仍以本服务调用方签名，audit 的 FIN 端点只验信封不查角色。 */
    public JsonNode releaseAsSystem(String space,String claimKey,String reason){
        return post(new TenantContext("system",space,"SYSTEM"),"/internal/audit/claims/"+claimKey+"/release",
            "AUDIT_CLAIM_RELEASE",Json.write(Map.of("reason",reason==null?"":reason)));
    }
    public JsonNode query(TenantContext tenant,String claimKey){
        String path="/internal/audit/claims/"+claimKey;
        return get(tenant,path,"AUDIT_CLAIM_QUERY",sha256(("GET "+path).getBytes(StandardCharsets.UTF_8)));
    }

    /* ---------- 传输 ---------- */

    private JsonNode post(TenantContext tenant,String path,String action,String body){
        return send("POST",path,tenant,action,sha256(body.getBytes(StandardCharsets.UTF_8)),body);
    }
    private JsonNode get(TenantContext tenant,String path,String action,String digest){
        return send("GET",path,tenant,action,digest,null);
    }
    private JsonNode send(String method,String path,TenantContext tenant,String action,String digest,String body){
        if(!configured())throw DisputeApiException.unavailable("audit 访问未配置，已拒绝当前动作");
        Map<String,String> headers=envelope(tenant,action,digest);
        var builder=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout)
            .method(method,body==null?HttpRequest.BodyPublishers.noBody()
                :HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        if(body!=null)builder.header("Content-Type","application/json");
        HttpResponse<String> response;
        try{response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
        catch(java.io.IOException failure){throw DisputeApiException.unavailable("audit 不可达，已关闭当前动作");}
        catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw DisputeApiException.unavailable("audit 调用被中断");
        }
        JsonNode parsed;
        try{parsed=Json.parse(response.body());}
        catch(RuntimeException failure){parsed=Json.MAPPER.createObjectNode();}
        if(response.statusCode()>=200&&response.statusCode()<300)return parsed;
        String code=parsed.path("code").asText("UPSTREAM_ERROR");
        String message=parsed.path("message").asText("audit 拒绝了当前动作");
        if(response.statusCode()>=500)throw DisputeApiException.unavailable(message);
        throw DisputeApiException.upstream(response.statusCode(),code,message,
            parsed.has("detail")?Json.MAPPER.convertValue(parsed.get("detail"),Object.class):null);
    }

    private Map<String,String> envelope(TenantContext tenant,String action,String digest){
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now),expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String canonical=String.join("|",caller,operation,tenant.actor(),tenant.tenant(),action,digest,issued,expires,nonce);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("schemaVersion","1.0");fields.put("callerService",caller);fields.put("operationId",operation);
        fields.put("actor",tenant.actor());
        fields.put("space",Map.of("kind",tenant.organization()?"ORGANIZATION":"PERSONAL","id",tenant.tenant()));
        fields.put("organizationRole",tenant.organizationRole());
        fields.put("action",action);fields.put("requestDigest",digest);
        fields.put("issuedAt",issued);fields.put("expiresAt",expires);fields.put("nonce",nonce);
        return Map.of(HEADER_ENVELOPE,Json.write(fields),HEADER_SIGNATURE,hmac(canonical));
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算信封签名",failure);}
    }
    static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
