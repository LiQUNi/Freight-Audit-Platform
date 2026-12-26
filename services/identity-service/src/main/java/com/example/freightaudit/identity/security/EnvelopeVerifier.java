package com.example.freightaudit.identity.security;

import com.example.freightaudit.identity.Json;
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
 * 服务信封校验（AUTH 契约 v1.0）：签名串
 * callerService|operationId|actor|space.id|action|requestDigest|issuedAt|expiresAt|nonce，
 * HMAC-SHA256，时限 ≤30 s，±5 s 时钟偏差。
 * nonce 由最终消费者去重（document 已有 nonce 表）；identity 对目录写操作按 operationId 幂等。
 */
@Component
public class EnvelopeVerifier {
    public static final String HEADER_ENVELOPE="X-Audit-Envelope",HEADER_SIGNATURE="X-Audit-Signature";
    private final byte[] secret;
    private final Set<String> callers;
    public EnvelopeVerifier(@Value("${identity.internal.secret:}") String secret,
            @Value("${identity.internal.callers:legacy-host,document,audit,dispute}") String callers){
        this.secret=secret.getBytes(StandardCharsets.UTF_8);
        this.callers=Arrays.stream(callers.split(",")).map(String::strip).filter(v->!v.isBlank())
            .collect(Collectors.toUnmodifiableSet());
    }

    /** 校验签名、时效、调用方与信封动作；返回的可信字段供业务使用。 */
    public VerifiedEnvelope verify(String envelopeJson,String signature,String expectedAction,Set<String> allowedCallers){
        if(secret.length<16)throw IdentityApiException.unavailable("服务间密钥未配置，已拒绝内部调用");
        JsonNode node=parse(envelopeJson);
        String schema=text(node,"schemaVersion"),caller=text(node,"callerService"),operation=text(node,"operationId");
        String actor=text(node,"actor"),spaceKind=node.path("space").path("kind").asText("");
        String spaceId=node.path("space").path("id").asText("");
        String role=node.path("organizationRole").isNull()?null:text(node,"organizationRole");
        String action=text(node,"action"),digest=text(node,"requestDigest");
        String issued=text(node,"issuedAt"),expires=text(node,"expiresAt"),nonce=text(node,"nonce");
        if(!"1.0".equals(schema))throw IdentityApiException.validation("信封版本不受支持");
        if(!callers.contains(caller))throw IdentityApiException.denied("调用方服务未获授权");
        if(allowedCallers!=null&&!allowedCallers.contains(caller))throw IdentityApiException.denied("该动作不接受此调用方");
        if(operation.isBlank()||actor.isBlank()||nonce.isBlank())throw IdentityApiException.validation("信封字段不完整");
        if(!action.equals(expectedAction))throw IdentityApiException.denied("信封动作与接口不一致");
        boolean identityAction=action.startsWith("IDENTITY_");
        if(!identityAction){
            if(spaceId.isBlank())throw IdentityApiException.validation("信封缺少空间");
            if(!Set.of("ORGANIZATION","PERSONAL").contains(spaceKind))throw IdentityApiException.validation("空间类型无效");
            if(!"PERSONAL".equals(spaceKind)&&role==null)throw IdentityApiException.denied("企业空间缺少角色");
        }
        if(!digest.matches("^[0-9a-f]{64}$"))throw IdentityApiException.validation("请求摘要无效");
        Instant issuedAt,expiresAt;
        try{issuedAt=Instant.parse(issued);expiresAt=Instant.parse(expires);}
        catch(DateTimeParseException failure){throw IdentityApiException.validation("信封时间格式无效");}
        if(Duration.between(issuedAt,expiresAt).isNegative()||Duration.between(issuedAt,expiresAt).getSeconds()>30)
            throw IdentityApiException.denied("信封有效期超出允许范围");
        Instant now=Instant.now();
        if(issuedAt.isAfter(now.plusSeconds(5))||expiresAt.isBefore(now))
            throw IdentityApiException.denied("信封已过期或尚未生效");
        String canonical=String.join("|",caller,operation,actor,spaceId,action,digest,issued,expires,nonce);
        String given=toHex(signature);
        if(!MessageDigest.isEqual(hmac(canonical).getBytes(StandardCharsets.UTF_8),given.getBytes(StandardCharsets.UTF_8)))
            throw IdentityApiException.unauthenticated("信封签名无效");
        return new VerifiedEnvelope(operation,caller,actor,spaceKind,spaceId,role,action,digest,issuedAt,expiresAt,nonce,signature);
    }

    private static JsonNode parse(String json){
        if(json==null||json.isBlank())throw IdentityApiException.unauthenticated("缺少服务信封");
        try{return Json.parse(json);}catch(IllegalArgumentException failure){throw IdentityApiException.unauthenticated("信封格式无效");}
    }
    private static String text(JsonNode node,String key){return node==null?"":node.path(key).asText("");}
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw IdentityApiException.unauthenticated("信封签名缺失");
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
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((method.toUpperCase(Locale.ROOT)+" "+path).getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算请求摘要",failure);}
    }
    public static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }
}
