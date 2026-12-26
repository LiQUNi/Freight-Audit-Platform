package com.example.freightaudit.document.security;

import com.example.freightaudit.document.Json;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 服务信封校验（AUTH 契约 v1.0）：
 * 签名串 callerService|operationId|actor|space.id|action|requestDigest|issuedAt|expiresAt|nonce，
 * HMAC-SHA256，时限 ≤30 s，±5 s 时钟偏差，nonce 在有效期内拒绝重放。
 * 本批只完成签名/动作/时效校验；每次动作向 authority 复核在 V3-02-B 接入。
 */
@Component
public class EnvelopeVerifier {
    public static final String HEADER_ENVELOPE="X-Audit-Envelope",HEADER_SIGNATURE="X-Audit-Signature";
    private static final Set<String> ACTIONS=Set.of("DOCUMENT_UPLOAD","DOCUMENT_STATUS","DOCUMENT_DOWNLOAD","DOCUMENT_CANCEL","CANDIDATE_REVIEW","DOCUMENT_EXTRACT");
    private static final Map<String,Set<String>> ROLES=Map.of(
        "DOCUMENT_UPLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS"),
        "DOCUMENT_STATUS",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "DOCUMENT_DOWNLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "DOCUMENT_CANCEL",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS"),
        "DOCUMENT_EXTRACT",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "CANDIDATE_REVIEW",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"));
    private final JdbcTemplate jdbc;
    private final AuthorityClient authority;
    private final byte[] secret;
    private final String caller;
    public EnvelopeVerifier(JdbcTemplate jdbc,AuthorityClient authority,@Value("${document.internal.secret:}") String secret,
            @Value("${document.internal.caller:legacy-host}") String caller){
        this.jdbc=jdbc;this.authority=authority;this.caller=caller;this.secret=secret.getBytes(StandardCharsets.UTF_8);
    }

    public TenantContext verify(String envelopeJson,String signature,String action,String expectedDigest){
        if(secret.length<16)throw DocumentApiException.identityUnavailable("服务间密钥未配置，已拒绝内部调用");
        JsonNode node=parse(envelopeJson);
        String schema=text(node,"schemaVersion"),callerService=text(node,"callerService"),operationId=text(node,"operationId");
        String actor=text(node,"actor"),spaceId=node.path("space").path("id").asText(""),spaceKind=node.path("space").path("kind").asText("");
        String role=node.path("organizationRole").isNull()?null:text(node,"organizationRole");
        String envelopeAction=text(node,"action"),requestDigest=text(node,"requestDigest");
        String issuedAt=text(node,"issuedAt"),expiresAt=text(node,"expiresAt"),nonce=text(node,"nonce");
        if(!"1.0".equals(schema))throw DocumentApiException.validation("信封版本不受支持");
        if(!caller.equals(callerService))throw DocumentApiException.denied("调用方服务未获授权");
        if(operationId.isBlank()||actor.isBlank()||spaceId.isBlank()||nonce.isBlank())throw DocumentApiException.validation("信封字段不完整");
        if(!Set.of("ORGANIZATION","PERSONAL").contains(spaceKind))throw DocumentApiException.validation("空间类型无效");
        if(!action.equals(envelopeAction))throw DocumentApiException.denied("信封动作与接口不一致");
        if(!ACTIONS.contains(action))throw DocumentApiException.denied("动作不在已冻结清单内");
        if(!"PERSONAL".equals(spaceKind)&&role==null)throw DocumentApiException.denied("企业空间缺少角色");
        String effectiveRole=role!=null?role:"OWNER";
        if(!ROLES.get(action).contains(effectiveRole.toUpperCase(Locale.ROOT)))throw DocumentApiException.denied("当前角色不能执行该文档动作");
        if(requestDigest.isBlank()||!requestDigest.equalsIgnoreCase(expectedDigest))throw DocumentApiException.denied("请求摘要与信封不一致");
        Instant issued,expires;
        try{issued=Instant.parse(issuedAt);expires=Instant.parse(expiresAt);}
        catch(DateTimeParseException failure){throw DocumentApiException.validation("信封时间格式无效");}
        if(Duration.between(issued,expires).isNegative()||Duration.between(issued,expires).getSeconds()>30)
            throw DocumentApiException.denied("信封有效期超出允许范围");
        Instant now=Instant.now();
        if(issued.isAfter(now.plusSeconds(5))||expires.isBefore(now))throw DocumentApiException.denied("信封已过期或尚未生效");
        String canonical=String.join("|",callerService,operationId,actor,spaceId,action,requestDigest,issuedAt,expiresAt,nonce);
        if(!MessageDigest.isEqual(hmac(canonical).getBytes(StandardCharsets.UTF_8),
                toHex(signature).getBytes(StandardCharsets.UTF_8)))
            throw DocumentApiException.unauthenticated("信封签名无效");
        int accepted=jdbc.update("insert into identity_envelope_nonce(nonce,caller_service) values(?,?) on conflict do nothing",nonce,callerService);
        if(accepted!=1)throw DocumentApiException.duplicate("信封已使用，拒绝重放");
        // 每次动作向 authority 复核当前身份与角色；拒绝/不可达都关闭，不回退到本地缓存授权。
        var decision=authority.verify(envelopeJson,signature);
        if(!actor.equals(decision.actor())||!spaceId.equals(decision.space()))
            throw DocumentApiException.denied("身份复核结果与信封不一致");
        return new TenantContext(spaceId,actor,decision.role());
    }

    private static JsonNode parse(String json){
        if(json==null||json.isBlank())throw DocumentApiException.unauthenticated("缺少服务信封");
        try{return Json.parse(json);}catch(IllegalArgumentException failure){throw DocumentApiException.unauthenticated("信封格式无效");}
    }
    private static String text(JsonNode node,String key){return node==null?"":node.path(key).asText("");}
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw DocumentApiException.unauthenticated("信封签名缺失");
        return value;
    }
    private String hmac(String canonical){
        try{
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算信封签名",failure);}
    }
    /** 供 facade/测试构造信封；角色不参与签名（AUTH 契约冻结字段），B 起由 authority 复核。 */
    public String sign(String canonical){return hmac(canonical);}
    /** 无请求体的读操作摘要：方法 + 路径。 */
    public static String requestDigest(String method,String path){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((method.toUpperCase(Locale.ROOT)+" "+path).getBytes(StandardCharsets.UTF_8)));
        }catch(Exception failure){throw new IllegalStateException("无法计算请求摘要",failure);}
    }
    public static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算文件摘要",failure);}
    }
}
