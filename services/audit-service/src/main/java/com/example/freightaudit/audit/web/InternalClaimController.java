package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.domain.ClaimGuardRepository;
import com.example.freightaudit.audit.domain.ClaimGuardRepository.ClaimRequest;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.VerifiedEnvelope;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** FIN 准入内部接口：只接受签名信封，actor/space 只来自签名内容。 */
@RestController
public class InternalClaimController {
    private final EnvelopeVerifier verifier;
    private final ClaimGuardRepository claims;
    public InternalClaimController(EnvelopeVerifier verifier,ClaimGuardRepository claims){
        this.verifier=verifier;this.claims=claims;
    }

    @PostMapping("/internal/audit/claims/acquire")
    public Map<String,Object> acquire(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_CLAIM_ACQUIRE",body);
        return claims.acquire(context(verified),ClaimRequest.parse(Json.parse(body)));
    }

    @PostMapping("/internal/audit/claims/{claimKey}/bind")
    public Map<String,Object> bind(@PathVariable String claimKey,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_CLAIM_BIND",body);
        var json=Json.parse(body);
        UUID caseId=uuid(json.path("caseId").asText(""),"caseId");
        UUID allocationId=json.path("allocationId").asText("").isBlank()?null
            :uuid(json.path("allocationId").asText(""),"allocationId");
        return claims.bind(context(verified),claimKey,caseId,allocationId);
    }

    @PostMapping("/internal/audit/claims/{claimKey}/release")
    public Map<String,Object> release(@PathVariable String claimKey,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_CLAIM_RELEASE",body);
        return claims.release(context(verified),claimKey,Json.parse(body).path("reason").asText(""));
    }

    @GetMapping("/internal/audit/claims/{claimKey}")
    public Map<String,Object> query(@PathVariable String claimKey,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/claims/"+claimKey;
        var verified=verifier.verify(envelope,signature,"AUDIT_CLAIM_QUERY");
        requireDigest(verified,EnvelopeVerifier.requestDigest("GET",path));
        return claims.query(context(verified),claimKey);
    }

    /* ---------- dispute 只读来源快照（05-B）：只验信封与摘要，不做角色裁决 ---------- */

    @PostMapping("/internal/audit/claims/snapshot")
    public Map<String,Object> snapshot(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_CLAIM_SNAPSHOT",body);
        var json=Json.parse(body);
        return claims.assessmentSnapshot(context(verified),uuid(json.path("assessmentId").asText(""),"assessmentId"));
    }

    @PostMapping("/internal/audit/claims/result-snapshot")
    public Map<String,Object> resultSnapshot(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_RESULT_SNAPSHOT",body);
        var json=Json.parse(body);
        String tracking=json.path("tracking").asText("");
        if(tracking.isBlank()||tracking.length()>120)throw AuditApiException.validation("运单号无效");
        return claims.resultSnapshot(context(verified),uuid(json.path("runId").asText(""),"runId"),tracking);
    }

    @PostMapping("/internal/audit/claims/eligibility")
    public Map<String,Object> eligibility(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verify(envelope,signature,"AUDIT_ELIGIBILITY_PAGE",body);
        var json=Json.parse(body);
        UUID input=uuid(json.path("inputRevisionId").asText(""),"inputRevisionId");
        int offset=json.path("offset").asInt(0),limit=json.path("limit").asInt(200);
        if(offset<0||limit<1||limit>200)throw AuditApiException.validation("分页范围无效");
        return claims.eligibilityPage(context(verified),input,offset,limit);
    }

    private VerifiedEnvelope verify(String envelope,String signature,String action,String body){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8)));
        return verified;
    }
    private static void requireDigest(VerifiedEnvelope verified,String digest){
        if(!verified.requestDigest().equals(digest))
            throw AuditApiException.unauthenticated("请求摘要与载荷不一致");
    }
    private static TenantContext context(VerifiedEnvelope verified){
        return new TenantContext(verified.actor(),verified.spaceId(),verified.organizationRole());
    }
    private static UUID uuid(String value,String field){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation(field+" 不是有效标识");}
    }
}
