package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.contract.ContractFieldEvidence;
import com.example.freightaudit.audit.contract.ContractSearchQuery;
import com.example.freightaudit.audit.contract.ContractTerms;
import com.example.freightaudit.audit.contract.TariffApplicationService;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 正式合同/费率内部接口：宿主只经签名信封调用，不直连 audit 表。 */
@RestController
public class InternalAuditContractController {
    private final InternalAuditGuard guard;
    private final TariffApplicationService tariffs;
    public InternalAuditContractController(InternalAuditGuard guard,TariffApplicationService tariffs){
        this.guard=guard;this.tariffs=tariffs;
    }

    @GetMapping("/internal/audit/contracts")
    public Object list(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_LIST","/internal/audit/contracts","AUDIT_READ");
        return guard.scoped(tenant,tariffs::list);
    }

    @GetMapping("/internal/audit/contracts/search")
    public Object search(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestParam(value="carrier",required=false) String carrier,
            @RequestParam(value="contract",required=false) String contract,
            @RequestParam(value="status",required=false) String status,
            @RequestParam(value="effectiveOn",required=false) String effectiveOn,
            @RequestParam(value="offset",required=false) String offset,
            @RequestParam(value="limit",required=false) String limit){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_LIST","/internal/audit/contracts/search","AUDIT_READ");
        var filter=ContractSearchQuery.parse(carrier,contract,status,effectiveOn,offset,limit);
        return guard.scoped(tenant,()->tariffs.search(filter));
    }

    @GetMapping("/internal/audit/contracts/{id}")
    public Object reviewDetails(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/contracts/"+id;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_VIEW",path,"AUDIT_READ");
        UUID version=uuid(id);
        return guard.scoped(tenant,()->tariffs.reviewDetails(version));
    }

    @PostMapping("/internal/audit/contracts")
    public Object draft(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_DRAFT",body,"CONTRACT_DRAFT");
        var request=request(body);
        return guard.scoped(tenant,()->tariffs.draft(request));
    }

    @PutMapping("/internal/audit/contracts/{id}")
    public Object revise(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_DRAFT",body,"CONTRACT_DRAFT");
        UUID version=uuid(id);
        var request=request(body);
        return guard.scoped(tenant,()->tariffs.revise(version,request));
    }

    @PostMapping("/internal/audit/contracts/{id}:submit")
    public Object submit(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_SUBMIT",body,"CONTRACT_DRAFT");
        UUID version=uuid(id);
        return guard.scoped(tenant,()->tariffs.submit(version));
    }

    @PostMapping("/internal/audit/contracts/{id}:approve")
    public Object approve(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_APPROVE",body,"CONTRACT_REVIEW");
        UUID version=uuid(id);
        return guard.scoped(tenant,()->tariffs.approve(version));
    }

    @PostMapping("/internal/audit/contracts/{id}:return")
    public Object returnToDraft(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_RETURN",body,"CONTRACT_REVIEW");
        UUID version=uuid(id);
        var request=body==null||body.isBlank()?null
            :Json.MAPPER.convertValue(Json.parse(body),TariffApplicationService.ReturnRequest.class);
        return guard.scoped(tenant,()->tariffs.returnToDraft(version,request));
    }

    @PostMapping("/internal/audit/contracts/{id}:publish")
    public Object publish(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_PUBLISH",body,"CONTRACT_PUBLISH");
        UUID version=uuid(id);
        return guard.scoped(tenant,()->tariffs.publish(version));
    }

    @PostMapping("/internal/audit/contracts/{id}:withdraw")
    public Object withdraw(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_WITHDRAW",body,"CONTRACT_PUBLISH");
        UUID version=uuid(id);
        return guard.scoped(tenant,()->tariffs.withdraw(version));
    }

    @PostMapping("/internal/audit/contracts/{id}/reviews")
    public Object review(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_REVIEW",body,"CONTRACT_REVIEW");
        UUID version=uuid(id);
        var request=Json.MAPPER.convertValue(Json.parse(body),ContractFieldEvidence.Review.class);
        return guard.scoped(tenant,()->tariffs.review(version,request));
    }

    private static ContractTerms.Request request(String body){
        if(body==null||body.isBlank())throw com.example.freightaudit.audit.security.AuditApiException.validation("缺少合同参数");
        return Json.MAPPER.convertValue(Json.parse(body),ContractTerms.Request.class);
    }
    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw com.example.freightaudit.audit.security.AuditApiException.validation("合同标识无效");}
    }
}
