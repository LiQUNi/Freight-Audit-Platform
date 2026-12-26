package com.example.freightaudit.audit.security;

import com.example.freightaudit.audit.Json;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 与 identity/document 相同的服务信封 v1.0：签名串
 * callerService|operationId|actor|space.id|action|requestDigest|issuedAt|expiresAt|nonce，
 * HMAC-SHA256，时限 ≤30 s，±5 s 时钟偏差。audit 只接受 dispute-host/legacy-host 的 FIN 动作。
 */
@Component
public class EnvelopeVerifier {
    public static final String HEADER_ENVELOPE="X-Audit-Envelope",HEADER_SIGNATURE="X-Audit-Signature";
    private final byte[] secret;
    private final Set<String> callers;
    public EnvelopeVerifier(@Value("${audit.internal.secret:}") String secret,
            @Value("${audit.internal.callers:dispute-host,legacy-host}") String callers){
        this.secret=secret.getBytes(StandardCharsets.UTF_8);
        this.callers=Arrays.stream(callers.split(",")).map(String::strip).filter(value->!value.isBlank())
            .collect(Collectors.toUnmodifiableSet());
    }

    public VerifiedEnvelope verify(String envelopeJson,String signature,String expectedAction){
        if(secret.length<16)throw AuditApiException.unavailable("服务间共享密钥未配置，已拒绝内部调用");
        JsonNode node=parse(envelopeJson);
        String schema=text(node,"schemaVersion"),caller=text(node,"callerService"),operation=text(node,"operationId");
        String actor=text(node,"actor"),spaceKind=node.path("space").path("kind").asText("");
        String spaceId=node.path("space").path("id").asText("");
        String role=node.path("organizationRole").isNull()?null:node.path("organizationRole").asText("");
        String action=text(node,"action"),digest=text(node,"requestDigest");
        String issued=text(node,"issuedAt"),expires=text(node,"expiresAt"),nonce=text(node,"nonce");
        if(!"1.0".equals(schema))throw AuditApiException.validation("信封版本不受支持");
        if(!callers.contains(caller))throw AuditApiException.denied("调用方服务未获授权");
        if(operation.isBlank()||actor.isBlank()||nonce.isBlank())throw AuditApiException.validation("信封字段不完整");
        if(!action.equals(expectedAction))throw AuditApiException.denied("信封动作与接口不一致");
        if(spaceId.isBlank())throw AuditApiException.validation("信封缺少空间");
        if(!Set.of("ORGANIZATION","PERSONAL").contains(spaceKind))throw AuditApiException.validation("空间类型无效");
        if(!"PERSONAL".equals(spaceKind)&&(role==null||role.isBlank()))throw AuditApiException.denied("企业空间缺少角色");
        if(!digest.matches("^[0-9a-f]{64}$"))throw AuditApiException.validation("请求摘要无效");
        Instant issuedAt,expiresAt;
        try{issuedAt=Instant.parse(issued);expiresAt=Instant.parse(expires);}
        catch(DateTimeParseException failure){throw AuditApiException.validation("信封时间格式无效");}
        if(Duration.between(issuedAt,expiresAt).isNegative()||Duration.between(issuedAt,expiresAt).getSeconds()>30)
            throw AuditApiException.denied("信封有效期超出允许范围");
        Instant now=Instant.now();
        if(issuedAt.isAfter(now.plusSeconds(5))||expiresAt.isBefore(now))throw AuditApiException.denied("信封已过期或尚未生效");
        String canonical=String.join("|",caller,operation,actor,spaceId,action,digest,issued,expires,nonce);
        String given=toHex(signature);
        if(!MessageDigest.isEqual(hmac(canonical).getBytes(StandardCharsets.UTF_8),given.getBytes(StandardCharsets.UTF_8)))
            throw AuditApiException.unauthenticated("信封签名无效");
        return new VerifiedEnvelope(operation,caller,actor,spaceKind,spaceId,role,action,digest,issuedAt,expiresAt,nonce,signature);
    }

    private static JsonNode parse(String json){
        if(json==null||json.isBlank())throw AuditApiException.unauthenticated("缺少服务信封");
        try{return Json.parse(json);}catch(IllegalArgumentException failure){throw AuditApiException.unauthenticated("信封格式无效");}
    }
    private static String text(JsonNode node,String key){return node==null?"":node.path(key).asText("");}
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw AuditApiException.unauthenticated("信封签名缺失");
        return value;
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算信封签名",failure);}
    }
    /** 供调用方与测试构造信封。 */
    public String sign(String canonical){return hmac(canonical);}
    public static String requestDigest(String method,String path){
        return sha256((method.toUpperCase(Locale.ROOT)+" "+path).getBytes(StandardCharsets.UTF_8));
    }
    public static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
