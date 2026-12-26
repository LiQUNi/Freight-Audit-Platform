package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.domain.SourceMutationRepository;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.VerifiedEnvelope;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 源事实变更内部接口：受 source_claim_guard 保护，冲突返回 SOURCE_CONFLICT 且不部分提交。 */
@RestController
public class InternalSourceController {
    private final EnvelopeVerifier verifier;
    private final SourceMutationRepository sources;
    public InternalSourceController(EnvelopeVerifier verifier,SourceMutationRepository sources){
        this.verifier=verifier;this.sources=sources;
    }

    @PostMapping("/internal/audit/sources/{lineId}/adjustments")
    public Map<String,Object> adjust(@PathVariable String lineId,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verified(envelope,signature,"AUDIT_SOURCE_ADJUST",body);
        return sources.addAdjustment(context(verified),uuid(lineId,"lineId"),Json.parse(body));
    }

    @PostMapping("/internal/audit/source-adjustments/{id}/resolve")
    public Map<String,Object> resolve(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var verified=verified(envelope,signature,"AUDIT_SOURCE_RESOLVE",body);
        return sources.resolveAdjustment(context(verified),uuid(id,"id"),Json.parse(body).path("state").asText(""));
    }

    private VerifiedEnvelope verified(String envelope,String signature,String action,String body){
        var verified=verifier.verify(envelope,signature,action);
        String digest=EnvelopeVerifier.sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8));
        if(!verified.requestDigest().equals(digest))throw AuditApiException.unauthenticated("请求摘要与载荷不一致");
        return verified;
    }
    private static TenantContext context(VerifiedEnvelope verified){
        return new TenantContext(verified.actor(),verified.spaceId(),verified.organizationRole());
    }
    private static UUID uuid(String value,String field){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation(field+" 不是有效标识");}
    }
}
