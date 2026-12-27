package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.document.DocumentEventInbox;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantTransactions;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * document ExtractionReady 的 audit 消费入口（C3）。
 * 直接入口 `/internal/document-events` 与宿主转发的 `/internal/audit/document-events` 使用同一验签与幂等语义；
 * 候选可见性查询走签名信封，只返回本租户已消费事件。
 */
@RestController
public class InternalAuditDocumentController {
    private final DocumentEventInbox inbox;
    private final InternalAuditGuard guard;
    private final TenantTransactions transactions;
    public InternalAuditDocumentController(DocumentEventInbox inbox,InternalAuditGuard guard,TenantTransactions transactions){
        this.inbox=inbox;this.guard=guard;this.transactions=transactions;
    }

    @PostMapping({"/internal/document-events","/internal/audit/document-events"})
    public ResponseEntity<Map<String,Object>> receive(@RequestBody(required=false) byte[] body,
            @RequestHeader(value="X-Document-Signature",required=false) String signature){
        try{
            return ResponseEntity.ok(inbox.receive(body,signature));
        }catch(AuditApiException failure){
            return ResponseEntity.status(failure.status()).body(Map.of("status","REJECTED",
                "reasonCode",failure.code(),"message",String.valueOf(failure.getMessage())));
        }
    }

    @GetMapping("/internal/audit/candidates/{candidate}/delivered")
    public Object delivered(@PathVariable String candidate,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/candidates/"+candidate+"/delivered";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CANDIDATE_DELIVERY",path,"AUDIT_READ");
        UUID id=uuid(candidate);
        return guard.scoped(tenant,()->transactions.read(tenant,()->Map.of("delivered",inbox.delivered(tenant.tenant(),id.toString()))));
    }

    @GetMapping("/internal/audit/candidates/source")
    public Object sourceCandidate(@RequestParam("sourceDocumentId") String sourceDocumentId,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/candidates/source";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CANDIDATE_DELIVERY",path,"AUDIT_READ");
        if(sourceDocumentId==null||sourceDocumentId.isBlank())throw AuditApiException.validation("缺少原件标识");
        return guard.scoped(tenant,()->transactions.read(tenant,()->{
            String candidate=inbox.sourceCandidate(tenant.tenant(),sourceDocumentId);
            return candidate==null?Map.of():Map.of("candidateId",candidate);
        }));
    }

    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation("标识无效");}
    }
}
