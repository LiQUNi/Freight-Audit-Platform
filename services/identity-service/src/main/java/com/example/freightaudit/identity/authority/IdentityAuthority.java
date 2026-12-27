package com.example.freightaudit.identity.authority;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.identity.Json;
import com.example.freightaudit.identity.security.EnvelopeVerifier;
import com.example.freightaudit.identity.security.IdentityApiException;
import com.example.freightaudit.identity.security.VerifiedEnvelope;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 动作复核（AUTH 契约 1.0）：按身份目录当前状态裁决 actor/space/role/action，
 * 并维护按 actor 单调递增的 revocationEpoch。不签发令牌、不持有浏览器会话、不做业务资源授权。
 * 角色政策与 01/02 冻结清单一致；DOCUMENT_PROCESS 只接受 document，DOCUMENT_EXTRACT 只接受 legacy-host。
 */
@Component
public class IdentityAuthority {
    /** 01 冻结的 24 个动作 + V3-05 dispute 新增 10 个；新增动作必须先改契约再由本表放行。 */
    public static final Map<String,Set<String>> ACTIONS=Map.ofEntries(
        Map.entry("DOCUMENT_UPLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS")),
        Map.entry("DOCUMENT_STATUS",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER")),
        Map.entry("DOCUMENT_DOWNLOAD",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER")),
        Map.entry("DOCUMENT_CANCEL",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS")),
        Map.entry("DOCUMENT_PROCESS",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS")),
        Map.entry("DOCUMENT_EXTRACT",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER")),
        Map.entry("CANDIDATE_REVIEW",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER")),
        Map.entry("CONTRACT_DRAFT",Set.of("OWNER","ADMIN","LOGISTICS")),
        Map.entry("CONTRACT_REVIEW",Set.of("OWNER","ADMIN","REVIEWER")),
        Map.entry("CONTRACT_PUBLISH",Set.of("OWNER","ADMIN","MANAGER")),
        Map.entry("AUDIT_READ",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER","CASHIER","VIEWER")),
        Map.entry("RECONCILIATION_SUBMIT",Set.of("OWNER","ADMIN","LOGISTICS")),
        Map.entry("BILL_CONFIRM",Set.of("OWNER","ADMIN","LOGISTICS","MANAGER")),
        Map.entry("DUPLICATE_REVIEW",Set.of("OWNER","ADMIN","LOGISTICS","REVIEWER")),
        Map.entry("CASE_CREATE",Set.of("LOGISTICS","OWNER","ADMIN")),
        Map.entry("CASE_SUBMIT",Set.of("LOGISTICS","OWNER","ADMIN")),
        Map.entry("CASE_APPROVE",Set.of("REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_RETURN",Set.of("REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_REGISTER",Set.of("REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_DECISION",Set.of("REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_CLOSE",Set.of("REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_PAYMENT",Set.of("CASHIER","OWNER","ADMIN")),
        Map.entry("CASE_REVERSE",Set.of("CASHIER","OWNER","ADMIN")),
        Map.entry("RECOVERY_READ",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER","CASHIER","VIEWER")),
        Map.entry("CASE_READ",Set.of("OWNER","ADMIN","MANAGER","LOGISTICS","REVIEWER","CASHIER","VIEWER")),
        Map.entry("CASE_UPDATE",Set.of("LOGISTICS","OWNER","ADMIN")),
        Map.entry("CASE_CANCEL",Set.of("LOGISTICS","REVIEWER","OWNER","ADMIN")),
        Map.entry("CASE_REOPEN",Set.of("LOGISTICS","OWNER","ADMIN")),
        Map.entry("RECOVERY_RETURN",Set.of("REVIEWER","ADMIN")),
        Map.entry("REFUND_IMPORT",Set.of("CASHIER","OWNER","ADMIN")),
        Map.entry("LEGACY_CASE_OPEN",Set.of("ADMIN","OWNER","LOGISTICS","REVIEWER")),
        Map.entry("LEGACY_CASE_EDIT",Set.of("ADMIN","OWNER","LOGISTICS","REVIEWER")),
        Map.entry("LEGACY_CASE_SUBMIT",Set.of("ADMIN","OWNER","REVIEWER")),
        Map.entry("LEGACY_CASE_READ",Set.of("ADMIN","OWNER","LOGISTICS","REVIEWER")));

    private final JdbcTemplate jdbc;
    private final EnvelopeVerifier verifier;
    public IdentityAuthority(JdbcTemplate jdbc,EnvelopeVerifier verifier){this.jdbc=jdbc;this.verifier=verifier;}

    /** 响应 schema 与契约 §3 一致；DENY 不返回可用授权，调用方不得回退到缓存。 */
    public Map<String,Object> verify(String body){
        JsonNode node=parse(body);
        String action=node.path("action").asText("");
        String signature=node.path("signature").asText("");
        if(!ACTIONS.containsKey(action))throw IdentityApiException.denied("动作不在已冻结清单内");
        VerifiedEnvelope envelope=verifier.verify(body,signature,action,allowedCallers(action));
        var accounts=jdbc.queryForList("select role,enabled from audit_login(?)",envelope.actor());
        if(accounts.isEmpty()){
            epoch(envelope.actor(),"DISABLED|"+envelope.spaceKind()+"|"+envelope.spaceId());
            throw IdentityApiException.accountDisabled("账号不存在或已停用");
        }
        var account=accounts.getFirst();
        if(!Boolean.TRUE.equals(account.get("enabled"))){
            epoch(envelope.actor(),"DISABLED|"+envelope.spaceKind()+"|"+envelope.spaceId());
            throw IdentityApiException.accountDisabled("账号已停用");
        }
        String role;
        if(envelope.personal()){
            var spaces=jdbc.queryForList("select space from audit_identity_space(?,null,null)",String.class,envelope.actor());
            String personal=spaces.isEmpty()?null:spaces.getFirst();
            if(personal==null||!personal.equals(envelope.spaceId()))
                throw IdentityApiException.spaceMismatch("个人空间与当前账号不一致");
            role=null;
        }else{
            role=memberRole(envelope.actor(),envelope.spaceId());
            if(role==null){
                epoch(envelope.actor(),"REMOVED|"+envelope.spaceId());
                throw IdentityApiException.membershipRemoved("成员权限已撤销");
            }
            if(!role.equalsIgnoreCase(envelope.organizationRole())){
                epoch(envelope.actor(),"ROLE_CHANGED|"+envelope.spaceId()+"|"+role);
                throw IdentityApiException.roleChanged("角色已变化");
            }
        }
        String effectiveRole=role!=null?role:String.valueOf(account.get("role"));
        if(!ACTIONS.get(action).contains(effectiveRole.toUpperCase(Locale.ROOT)))
            throw IdentityApiException.actionNotAllowed("当前角色不能执行该动作");
        long epoch=epoch(envelope.actor(),"ACTIVE|"+envelope.spaceKind()+"|"+envelope.spaceId()+"|"+effectiveRole);
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");
        response.put("operationId",envelope.operationId());
        response.put("decision","ALLOW");
        response.put("reasonCode","");
        response.put("actor",envelope.actor());
        response.put("space",Map.of("kind",envelope.spaceKind(),"id",envelope.spaceId()));
        response.put("organizationRole",role);
        response.put("platformRole",account.get("role"));
        response.put("revocationEpoch",epoch);
        response.put("verifiedAt",DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        response.put("expiresAt",DateTimeFormatter.ISO_INSTANT.format(envelope.expiresAt()));
        return response;
    }

    /** 供 space/resolve 复用：返回成员角色或 null（只读 security definer 函数，不经过 RLS）。 */
    public String memberRole(String actor,String space){
        var rows=jdbc.queryForList("select audit_member_role(?,?) as role",String.class,actor,space);
        return rows.isEmpty()?null:rows.getFirst();
    }

    /** 撤权序号：授权指纹变化时 +1；同一 actor 的并发复核由行锁串行化。 */
    public long epoch(String actor,String material){
        String fingerprint=EnvelopeVerifier.sha256(material.getBytes(UTF_8));
        Long epoch=jdbc.queryForObject("""
            insert into identity_revocation_epoch(actor,epoch,fingerprint) values(?,1,?)
            on conflict(actor) do update set
             epoch=identity_revocation_epoch.epoch+case when identity_revocation_epoch.fingerprint<>excluded.fingerprint then 1 else 0 end,
             fingerprint=excluded.fingerprint,updated_at=now()
            returning epoch
            """,Long.class,actor,fingerprint);
        return epoch==null?1:epoch;
    }

    private static Set<String> allowedCallers(String action){
        return switch(action){
            case "DOCUMENT_PROCESS" -> Set.of("document");
            case "DOCUMENT_EXTRACT" -> Set.of("legacy-host");
            default -> null;
        };
    }
    private static JsonNode parse(String body){
        if(body==null||body.isBlank())throw IdentityApiException.unauthenticated("缺少服务信封");
        try{return Json.parse(body);}catch(IllegalArgumentException failure){throw IdentityApiException.unauthenticated("信封格式无效");}
    }
}
