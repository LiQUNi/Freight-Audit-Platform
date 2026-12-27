package com.example.freightaudit.dispute.security;

import com.example.freightaudit.dispute.Json;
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
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * dispute 的身份复核客户端（AUTH 契约 1.0）：每个内部入口在读写资金事实前向 identity 复核
 * actor/space/角色/动作；拒绝→403，identity 不可达→503，不回退到信封里的角色或缓存授权。
 */
@Component
public class IdentityDirectory {
    public record Decision(String actor,String space,String organizationRole,String platformRole,long revocationEpoch) {}
    public static final String CALLER="dispute";
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final Duration timeout;
    public IdentityDirectory(@Value("${dispute.identity.url:}") String baseUrl,
            @Value("${dispute.internal.secret:}") String secret,
            @Value("${dispute.authority.timeout-ms:3000}") long timeoutMs){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=secret==null?new byte[0]:secret.getBytes(StandardCharsets.UTF_8);
        this.timeout=Duration.ofMillis(timeoutMs);
    }
    public boolean configured(){return !baseUrl.isBlank()&&secret.length>=16;}

    /** 以 dispute 自己的调用方身份复核指定动作；space/角色只取自复核响应。 */
    public Decision resolve(String actor,String spaceKind,String spaceId,String organizationRole,String action){
        if(!configured())throw DisputeApiException.unavailable("identity 未配置，已拒绝内部调用");
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now),expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String digest=sha256((action+" "+spaceId).getBytes(StandardCharsets.UTF_8));
        String canonical=String.join("|",CALLER,operation,actor,spaceId,action,digest,issued,expires,nonce);
        var request=Json.MAPPER.createObjectNode();
        request.put("schemaVersion","1.0");request.put("callerService",CALLER);request.put("operationId",operation);
        request.put("actor",actor);
        request.putObject("space").put("kind",spaceKind).put("id",spaceId);
        request.put("organizationRole",organizationRole);
        request.put("action",action);request.put("requestDigest",digest);
        request.put("issuedAt",issued);request.put("expiresAt",expires);request.put("nonce",nonce);
        request.put("signature",hmac(canonical));
        return decision(post(request));
    }

    private Decision decision(JsonNode response){
        if(!"ALLOW".equals(response.path("decision").asText("")))
            throw DisputeApiException.denied("身份复核未通过："+response.path("reasonCode").asText(""));
        return new Decision(response.path("actor").asText(""),
            response.path("space").path("id").asText(""),
            response.path("organizationRole").isNull()?null:response.path("organizationRole").asText(""),
            response.path("platformRole").isNull()?null:response.path("platformRole").asText(""),
            response.path("revocationEpoch").asLong(0));
    }

    private JsonNode post(ObjectNode request){
        var builder=HttpRequest.newBuilder(URI.create(baseUrl+"/internal/identity/verify")).timeout(timeout)
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(request),StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try{response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
        catch(java.io.IOException failure){throw DisputeApiException.unavailable("identity 不可达，已关闭当前动作");}
        catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw DisputeApiException.unavailable("identity 调用被中断");
        }
        JsonNode body;
        try{body=Json.parse(response.body());}
        catch(RuntimeException failure){body=Json.MAPPER.createObjectNode();}
        if(response.statusCode()==200&&"ALLOW".equals(body.path("decision").asText("")))return body;
        String message=body.path("message").asText("身份复核未通过");
        if(response.statusCode()>=500)throw DisputeApiException.unavailable(message);
        throw DisputeApiException.denied(message);
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算复核签名",failure);}
    }
    public static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
