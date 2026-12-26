package com.example.freightaudit.document.security;

import com.example.freightaudit.document.Json;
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
 * 过渡 authority 客户端（AUTH 契约 1.0）：document 每次用户动作、每次后台领取与交接前复核。
 * 拒绝→保留 reasonCode 并以 403/409 关闭；不可达→503 IDENTITY_UNAVAILABLE，不回退到缓存授权。
 */
@Component
public class AuthorityClient {
    public record Decision(String actor,String space,String role,long revocationEpoch){}
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final Duration timeout;
    public AuthorityClient(@Value("${document.authority.url:}") String baseUrl,
            @Value("${document.internal.secret:}") String secret,
            @Value("${document.authority.timeout-ms:3000}") long timeoutMs){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=secret.getBytes(StandardCharsets.UTF_8);
        this.timeout=Duration.ofMillis(timeoutMs);
    }
    public boolean configured(){return !baseUrl.isBlank();}

    /** 转发 facade 的原始信封（含签名），由 authority 判定当前角色与撤权序号。 */
    public Decision verify(String envelopeJson,String signature){
        ObjectNode request;
        try{request=(ObjectNode)Json.parse(envelopeJson);}
        catch(RuntimeException failure){throw DocumentApiException.unauthenticated("信封格式无效");}
        request.put("signature",signature);
        JsonNode response=post(request);
        String decision=response.path("decision").asText("");
        if(!"ALLOW".equals(decision))throw DocumentApiException.denied("身份复核未通过");
        return new Decision(response.path("actor").asText(""),
            response.path("space").path("id").asText(""),
            response.path("organizationRole").isNull()?null:response.path("organizationRole").asText(""),
            response.path("revocationEpoch").asLong(0));
    }

    /** 后台领取/交接前复核：以记录的上传者身份向 authority 复核，不复用用户会话。 */
    public Decision verifyBackground(String space,String actor,String role,UUID taskId){
        if(!configured())throw DocumentApiException.identityUnavailable("authority 未配置，后台暂停领取");
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now),expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String action="DOCUMENT_PROCESS",digest=sha256(("DOCUMENT_PROCESS "+taskId).getBytes(StandardCharsets.UTF_8));
        String canonical=String.join("|","document",operation,actor,space,action,digest,issued,expires,nonce);
        var request=Json.MAPPER.createObjectNode();
        request.put("schemaVersion","1.0");request.put("callerService","document");request.put("operationId",operation);
        request.put("actor",actor);
        request.putObject("space").put("kind",role==null?"PERSONAL":"ORGANIZATION").put("id",space);
        request.put("organizationRole",role);
        request.put("action",action);request.put("requestDigest",digest);
        request.put("issuedAt",issued);request.put("expiresAt",expires);request.put("nonce",nonce);
        request.put("signature",hmac(canonical));
        JsonNode response=post(request);
        if(!"ALLOW".equals(response.path("decision").asText("")))
            throw DocumentApiException.denied("后台任务的上传账号权限已撤销");
        return new Decision(response.path("actor").asText(""),response.path("space").path("id").asText(""),
            response.path("organizationRole").isNull()?null:response.path("organizationRole").asText(""),
            response.path("revocationEpoch").asLong(0));
    }

    private JsonNode post(ObjectNode request){
        if(!configured())throw DocumentApiException.identityUnavailable("authority 未配置，已拒绝内部调用");
        var builder=HttpRequest.newBuilder(URI.create(baseUrl+"/internal/identity/verify")).timeout(timeout)
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(request),StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try{response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
        catch(java.io.IOException failure){
            throw DocumentApiException.identityUnavailable("authority 不可达，已关闭当前动作");
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw DocumentApiException.identityUnavailable("authority 调用被中断");
        }
        JsonNode body;
        try{body=Json.parse(response.body());}
        catch(RuntimeException failure){body=Json.MAPPER.createObjectNode();}
        if(response.statusCode()==200&&"ALLOW".equals(body.path("decision").asText("")))return body;
        String reason=body.path("reasonCode").asText("DENIED");
        String message=body.path("message").asText("身份复核未通过");
        if(response.statusCode()>=500)throw DocumentApiException.identityUnavailable(message);
        int status=response.statusCode()==409?409:403;
        throw new DocumentApiException(status,reason,message);
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算复核签名",failure);}
    }
    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
