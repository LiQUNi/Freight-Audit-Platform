package com.example.freightaudit.authority;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 过渡 authority（AUTH 契约 1.0）：单体在 document 远程复核时给出当前 actor/space/role 与撤权序号。
 * 只读身份目录并维护按 actor 单调递增的 revocationEpoch；不签发令牌、不保存 Session、不做业务资源授权。
 * 角色/动作与 document 侧保持同一清单；后台领取使用 DOCUMENT_PROCESS（按记录的上传者复核）。
 */
@Component
public class IdentityAuthority {
    public static final String HEADER_SIGNATURE="X-Audit-Signature";
    private static final Set<String> CALLERS=Set.of("legacy-host","document");
    private static final Set<String> ACTIONS=Set.of("DOCUMENT_UPLOAD","DOCUMENT_STATUS","DOCUMENT_DOWNLOAD",
        "DOCUMENT_CANCEL","CANDIDATE_REVIEW","DOCUMENT_PROCESS","DOCUMENT_EXTRACT");
    private static final Map<String,Set<String>> ROLES=Map.of(
        "DOCUMENT_UPLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS"),
        "DOCUMENT_STATUS",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "DOCUMENT_DOWNLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "DOCUMENT_CANCEL",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS"),
        "CANDIDATE_REVIEW",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"),
        "DOCUMENT_PROCESS",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS"),
        "DOCUMENT_EXTRACT",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER"));
    private final JdbcTemplate jdbc;
    private final byte[] secret;
    public IdentityAuthority(JdbcTemplate jdbc,@Value("${audit.internal.secret:}") String secret){
        this.jdbc=jdbc;this.secret=secret.getBytes(StandardCharsets.UTF_8);
    }

    /** 响应 schema 与契约 §3 一致；DENY 不返回可用授权，调用方不得回退到缓存。 */
    public Map<String,Object> verify(JsonNode request){
        if(secret.length<16)throw new InternalCallException(503,"IDENTITY_UNAVAILABLE","authority 共享密钥未配置，已关闭内部复核");
        Envelope envelope=parse(request);
        // 身份目录只经 security definer 函数读取：运行账号不拥有 app_user/membership，也不得越过 RLS。
        var accounts=jdbc.queryForList("select role,enabled from audit_login(?)",envelope.actor());
        if(accounts.isEmpty())throw new InternalCallException(503,"ACCOUNT_DISABLED","账号不存在或已停用");
        var account=accounts.getFirst();
        if(!Boolean.TRUE.equals(account.get("enabled"))){
            epoch(envelope.actor(),"DISABLED|"+envelope.spaceKind()+"|"+envelope.spaceId());
            throw new InternalCallException(503,"ACCOUNT_DISABLED","账号已停用");
        }
        String role;
        if("PERSONAL".equals(envelope.spaceKind())){
            var spaces=jdbc.queryForList("select space from audit_identity_space(?,null,null)",String.class,envelope.actor());
            String personalSpace=spaces.isEmpty()?null:spaces.getFirst();
            if(personalSpace==null||!personalSpace.equals(envelope.spaceId()))
                throw new InternalCallException(409,"SPACE_MISMATCH","个人空间与当前账号不一致");
            role=null;
        }else{
            var roles=jdbc.queryForList("select audit_member_role(?,?) as role",String.class,envelope.actor(),envelope.spaceId());
            role=roles.isEmpty()?null:roles.getFirst();
            if(role==null){
                epoch(envelope.actor(),"REMOVED|"+envelope.spaceId());
                throw new InternalCallException(403,"MEMBERSHIP_REMOVED","成员权限已撤销");
            }
            if(!role.equalsIgnoreCase(envelope.role())){
                epoch(envelope.actor(),"ROLE_CHANGED|"+envelope.spaceId()+"|"+role);
                throw new InternalCallException(409,"ROLE_CHANGED","角色已变化");
            }
        }
        String effectiveRole=role!=null?role:String.valueOf(account.get("role"));
        if(!ROLES.get(envelope.action()).contains(effectiveRole.toUpperCase(Locale.ROOT)))
            throw new InternalCallException(403,"ACTION_NOT_ALLOWED","当前角色不能执行该动作");
        long epoch=epoch(envelope.actor(),"ACTIVE|"+envelope.spaceKind()+"|"+envelope.spaceId()+"|"+effectiveRole);
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");
        response.put("operationId",envelope.operationId());
        response.put("decision","ALLOW");
        response.put("reasonCode","");
        response.put("actor",envelope.actor());
        response.put("space",Map.of("kind",envelope.spaceKind(),"id",envelope.spaceId()));
        response.put("organizationRole",role);
        response.put("revocationEpoch",epoch);
        response.put("verifiedAt",DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        response.put("expiresAt",envelope.expiresAt());
        return response;
    }

    /** 撤权序号：授权指纹变化时 +1；同一 actor 的并发复核由行锁串行化。 */
    private long epoch(String actor,String material){
        String fingerprint=sha256(material.getBytes(StandardCharsets.UTF_8));
        Long epoch=jdbc.queryForObject("""
            insert into identity_revocation_epoch(actor,epoch,fingerprint) values(?,1,?)
            on conflict(actor) do update set
             epoch=identity_revocation_epoch.epoch+case when identity_revocation_epoch.fingerprint<>excluded.fingerprint then 1 else 0 end,
             fingerprint=excluded.fingerprint,updated_at=now()
            returning epoch
            """,Long.class,actor,fingerprint);
        return epoch==null?1:epoch;
    }

    private record Envelope(String operationId,String caller,String actor,String spaceKind,String spaceId,String role,
            String action,String requestDigest,Instant issuedAt,Instant expiresAt,String nonce){}

    private Envelope parse(JsonNode node){
        if(node==null||!node.isObject())throw new InternalCallException(401,"UNAUTHENTICATED","复核请求不是 JSON 对象");
        String schema=text(node,"schemaVersion"),operation=text(node,"operationId"),caller=text(node,"callerService");
        String actor=text(node,"actor"),spaceKind=node.path("space").path("kind").asText("");
        String spaceId=node.path("space").path("id").asText("");
        String role=node.path("organizationRole").isNull()?null:text(node,"organizationRole");
        String action=text(node,"action"),digest=text(node,"requestDigest");
        String issued=text(node,"issuedAt"),expires=text(node,"expiresAt"),nonce=text(node,"nonce");
        String signature=text(node,"signature");
        if(!"1.0".equals(schema))throw new InternalCallException(400,"VALIDATION","信封版本不受支持");
        if(!CALLERS.contains(caller))throw new InternalCallException(403,"DENIED","调用方服务未获授权");
        if("document".equals(caller)&&!"DOCUMENT_PROCESS".equals(action))
            throw new InternalCallException(403,"DENIED","document 只能复核后台进程动作");
        if("legacy-host".equals(caller)&&"DOCUMENT_PROCESS".equals(action))
            throw new InternalCallException(403,"DENIED","后台动作只接受 document 复核");
        if(operation.isBlank()||actor.isBlank()||spaceId.isBlank()||nonce.isBlank())
            throw new InternalCallException(400,"VALIDATION","信封字段不完整");
        if(!Set.of("ORGANIZATION","PERSONAL").contains(spaceKind))
            throw new InternalCallException(400,"VALIDATION","空间类型无效");
        if(!ACTIONS.contains(action))throw new InternalCallException(403,"DENIED","动作不在已冻结清单内");
        if(!"PERSONAL".equals(spaceKind)&&role==null)
            throw new InternalCallException(403,"DENIED","企业空间缺少角色");
        if(!digest.matches("^[0-9a-f]{64}$"))throw new InternalCallException(400,"VALIDATION","请求摘要无效");
        Instant issuedAt,expiresAt;
        try{issuedAt=Instant.parse(issued);expiresAt=Instant.parse(expires);}
        catch(DateTimeParseException failure){throw new InternalCallException(400,"VALIDATION","信封时间格式无效");}
        if(Duration.between(issuedAt,expiresAt).isNegative()||Duration.between(issuedAt,expiresAt).getSeconds()>30)
            throw new InternalCallException(403,"DENIED","信封有效期超出允许范围");
        Instant now=Instant.now();
        if(issuedAt.isAfter(now.plusSeconds(5))||expiresAt.isBefore(now))
            throw new InternalCallException(403,"DENIED","信封已过期或尚未生效");
        String canonical=String.join("|",caller,operation,actor,spaceId,action,digest,issued,expires,nonce);
        if(!MessageDigest.isEqual(hmac(canonical).getBytes(StandardCharsets.UTF_8),toHex(signature).getBytes(StandardCharsets.UTF_8)))
            throw new InternalCallException(401,"UNAUTHENTICATED","信封签名无效");
        return new Envelope(operation,caller,actor,spaceKind,spaceId,role,action,digest,issuedAt,expiresAt,nonce);
    }
    private static String text(JsonNode node,String key){return node==null?"":node.path(key).asText("");}
    private static String toHex(String signature){
        String value=signature==null?"":signature.trim().toLowerCase(Locale.ROOT);
        if(value.startsWith("hmac-sha256:"))value=value.substring("hmac-sha256:".length());
        if(!value.matches("^[0-9a-f]{64}$"))throw new InternalCallException(401,"UNAUTHENTICATED","信封签名缺失");
        return value;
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
