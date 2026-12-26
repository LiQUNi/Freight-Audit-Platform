package com.example.freightaudit.security;

import com.example.freightaudit.Json;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * identity 内部 API 客户端（契约 identity-directory-and-session 1.0）。
 * 每个请求带短时签名信封，连接/响应/总时限 ≤3 s；不可达 503、拒绝保留 reasonCode，不缓存也不回退本地身份表。
 */
@Component
@ConditionalOnProperty(name="audit.identity.mode",havingValue="remote",matchIfMissing=true)
public class HttpIdentityDirectory implements IdentityDirectory {
    public static final String HEADER_ENVELOPE="X-Audit-Envelope",HEADER_SIGNATURE="X-Audit-Signature";
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String baseUrl;
    private final byte[] secret;
    private final Duration timeout;
    public HttpIdentityDirectory(@Value("${audit.identity.base-url:}") String baseUrl,
            @Value("${audit.internal.secret:}") String secret,
            @Value("${audit.identity.timeout-ms:3000}") long timeoutMs){
        this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/+$","");
        this.secret=secret.getBytes(StandardCharsets.UTF_8);
        this.timeout=Duration.ofMillis(Math.min(Math.max(timeoutMs,200),3000));
    }
    private boolean configured(){return !baseUrl.isBlank()&&secret.length>=16;}

    @Override public Resolved authenticate(String actor,String password){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("password",password==null?"":password);
        JsonNode response=send("POST","/internal/identity/authenticate","IDENTITY_AUTHENTICATE",actor,"",payload);
        if(!"ALLOW".equals(response.path("decision").asText(""))){
            String code=response.path("reasonCode").asText("BAD_CREDENTIALS");
            throw new IdentityDeniedException("ACCOUNT_DISABLED".equals(code)?403:401,code,
                response.path("message").asText("用户名或密码错误"));
        }
        String personal="";
        for(JsonNode space:response.path("spaces"))if("PERSONAL".equals(space.path("kind").asText("")))
            personal=space.path("id").asText("");
        return new Resolved(personal,null,response.path("platformRole").asText(""),0);
    }

    @Override public Resolved resolve(String actor,String spaceKind,String spaceId,String organizationRole){
        Map<String,Object> payload=new LinkedHashMap<>();
        Map<String,Object> space=new LinkedHashMap<>();
        space.put("kind","ORGANIZATION".equals(spaceKind)?"ORGANIZATION":"PERSONAL");
        space.put("id",spaceId==null?"":spaceId);
        payload.put("space",space);
        payload.put("organizationRole",organizationRole);
        JsonNode response=send("POST","/internal/identity/space/resolve","IDENTITY_SPACE_RESOLVE",actor,
            spaceId==null?"":spaceId,payload);
        return new Resolved(response.path("space").path("id").asText(""),
            response.path("organizationRole").isNull()?null:response.path("organizationRole").asText(""),
            response.path("platformRole").asText(""),response.path("revocationEpoch").asLong(0));
    }

    @Override public Map<String,Object> spaces(String actor,String currentSpace){
        String query=currentSpace==null||currentSpace.isBlank()?"":"?space="+URLEncoder.encode(currentSpace,StandardCharsets.UTF_8);
        return get("/internal/identity/spaces"+query,"IDENTITY_SPACE_LIST",actor);
    }

    @Override public List<Map<String,Object>> users(String actor){
        Map<String,Object> body=get("/internal/identity/users","IDENTITY_USER_LIST",actor);
        List<Map<String,Object>> out=new ArrayList<>();
        Object rows=body.get("users");
        if(rows instanceof List<?> list)for(Object row:list)if(row instanceof Map<?,?> map)out.add(cast(map));
        return out;
    }

    @Override public Map<String,Object> register(String actor,String username,String password,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("username",username);payload.put("password",password);payload.put("idempotencyKey",idempotencyKey);
        return postWithKey("/internal/identity/accounts","IDENTITY_ACCOUNT_REGISTER",actor,payload);
    }

    @Override public Map<String,Object> createOrganization(String actor,String name,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("name",name);payload.put("idempotencyKey",idempotencyKey);
        return postWithKey("/internal/identity/organizations","IDENTITY_ORGANIZATION_CREATE",actor,payload);
    }

    @Override public Map<String,Object> invite(String actor,String space,String username,String role,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("space",space);payload.put("username",username);payload.put("role",role);
        payload.put("idempotencyKey",idempotencyKey);
        return postWithKey("/internal/identity/invitations","IDENTITY_INVITATION_CREATE",actor,payload);
    }

    @Override public Map<String,Object> acceptInvitation(String actor,String code,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("code",code);payload.put("idempotencyKey",idempotencyKey);
        return postWithKey("/internal/identity/invitations/accept","IDENTITY_INVITATION_ACCEPT",actor,payload);
    }

    @Override public Map<String,Object> removeMember(String actor,String space,String username,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("space",space);payload.put("username",username);payload.put("idempotencyKey",idempotencyKey);
        return deleteWithKey("/internal/identity/memberships","IDENTITY_MEMBERSHIP_REMOVE",actor,space,payload);
    }

    @Override public Map<String,Object> updateUser(String actor,String username,boolean enabled,String role,String idempotencyKey){
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("username",username);payload.put("enabled",enabled);payload.put("role",role);
        payload.put("idempotencyKey",idempotencyKey);
        return postWithKey("/internal/identity/users","IDENTITY_USER_UPDATE",actor,payload);
    }

    private Map<String,Object> postWithKey(String path,String action,String actor,Map<String,Object> payload){
        return toMap(send("POST",path,action,actor,"",payload));
    }
    private Map<String,Object> deleteWithKey(String path,String action,String actor,String space,Map<String,Object> payload){
        return toMap(send("DELETE",path,action,actor,space,payload));
    }

    /** 信封字段 + payload 同一请求体；签名串与 identity 侧 EnvelopeVerifier 完全一致。 */
    private JsonNode send(String method,String path,String action,String actor,String spaceId,Map<String,Object> payload){
        if(!configured())throw new IdentityUnavailableException("identity 未配置，已关闭身份相关操作");
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now);
        String expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String digest=sha256(Json.write(payload==null?Map.of():payload).getBytes(StandardCharsets.UTF_8));
        String canonical=String.join("|","legacy-host",operation,actor,spaceId,action,digest,issued,expires,nonce);
        var body=new LinkedHashMap<String,Object>();
        body.put("schemaVersion","1.0");body.put("callerService","legacy-host");body.put("operationId",operation);
        body.put("actor",actor);
        body.put("space",Map.of("kind",spaceId==null||spaceId.isBlank()?"PERSONAL":"ORGANIZATION",
            "id",spaceId==null?"":spaceId));
        body.put("organizationRole",null);
        body.put("action",action);body.put("requestDigest",digest);
        body.put("issuedAt",issued);body.put("expiresAt",expires);body.put("nonce",nonce);
        if(payload!=null)body.put("payload",payload);
        body.put("signature",hmac(canonical));
        HttpRequest request=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout)
            .header("Content-Type","application/json")
            .method(method,HttpRequest.BodyPublishers.ofString(Json.write(body),StandardCharsets.UTF_8)).build();
        return exchange(request);
    }

    private Map<String,Object> get(String path,String action,String actor){
        if(!configured())throw new IdentityUnavailableException("identity 未配置，已关闭身份相关操作");
        String operation=UUID.randomUUID().toString(),nonce=UUID.randomUUID().toString();
        Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String issued=DateTimeFormatter.ISO_INSTANT.format(now);
        String expires=DateTimeFormatter.ISO_INSTANT.format(now.plusSeconds(20));
        String digest=sha256(("GET "+path).getBytes(StandardCharsets.UTF_8));
        String canonical=String.join("|","legacy-host",operation,actor,"",action,digest,issued,expires,nonce);
        var envelope=new LinkedHashMap<String,Object>();
        envelope.put("schemaVersion","1.0");envelope.put("callerService","legacy-host");envelope.put("operationId",operation);
        envelope.put("actor",actor);envelope.put("space",Map.of("kind","PERSONAL","id",""));
        envelope.put("organizationRole",null);envelope.put("action",action);envelope.put("requestDigest",digest);
        envelope.put("issuedAt",issued);envelope.put("expiresAt",expires);envelope.put("nonce",nonce);
        HttpRequest request=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout)
            .header(HEADER_ENVELOPE,Json.write(envelope)).header(HEADER_SIGNATURE,hmac(canonical))
            .GET().build();
        return toMap(exchange(request));
    }

    private JsonNode exchange(HttpRequest request){
        HttpResponse<String> response;
        try{
            response=http.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }catch(java.io.IOException failure){
            throw new IdentityUnavailableException("identity 不可达，已关闭当前操作",failure);
        }catch(InterruptedException failure){
            Thread.currentThread().interrupt();
            throw new IdentityUnavailableException("identity 调用被中断",failure);
        }
        JsonNode body;
        try{body=Json.parse(response.body());}
        catch(RuntimeException failure){body=Json.MAPPER.createObjectNode();}
        int status=response.statusCode();
        if(status/100==2)return body;
        String code=body.path("code").asText(body.path("reasonCode").asText("DENIED"));
        String message=body.path("message").asText("身份服务拒绝了本次操作");
        if(status>=500)throw new IdentityUnavailableException(message);
        throw new IdentityDeniedException(status,code,message);
    }
    private static Map<String,Object> toMap(JsonNode node){
        if(node==null||!node.isObject())return Map.of();
        return Json.MAPPER.convertValue(node,Map.class);
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> cast(Map<?,?> map){return (Map<String,Object>)map;}
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算身份请求签名",failure);}
    }
    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算请求摘要",failure);}
    }
}
