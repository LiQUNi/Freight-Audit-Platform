package com.example.freightaudit.dispute.web;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.CaseSearchQuery;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.EnvelopeVerifier;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 关系案件内部接口：每个动作先验信封与请求摘要，再由 identity 复核当前角色。 */
@RestController
public class InternalDisputeCaseController {
    private final InternalDisputeGuard guard;
    private final CaseRepository cases;
    public InternalDisputeCaseController(InternalDisputeGuard guard,CaseRepository cases){
        this.guard=guard;this.cases=cases;
    }

    public record CreateRequest(String assessmentId,BigDecimal amount,String title,String reason,String attemptKey) {}
    public record UpdateRequest(long version,BigDecimal amount,String title,String reason) {}
    public record VersionRequest(long version) {}
    public record ReasonRequest(long version,String reason) {}
    public record DecisionRequest(String reference,BigDecimal accepted,String note) {}
    public record PaymentRequest(String reference,BigDecimal amount,String note) {}
    public record ReverseRequest(String entry,String reference,BigDecimal amount,String note) {}
    public record EligibleRequest(String inputRevisionId,Integer offset,Integer limit) {}
    public record RegisterRequest(long version,String reference) {}
    public record ShipmentRequest(String runId,String tracking) {}
    public record SearchRequest(String status,String source,String tracking,String q,String updatedFrom,
            String updatedTo,Integer offset,Integer limit) {}

    @GetMapping("/internal/dispute/cases")
    public Object list(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"DISPUTE_CASE_LIST","/internal/dispute/cases","CASE_READ");
        return guard.scoped(tenant,()->cases.cases(tenant));
    }

    @PostMapping("/internal/dispute/cases/search")
    public Object search(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_SEARCH",body,"CASE_READ");
        var request=parse(body,SearchRequest.class);
        var filter=CaseSearchQuery.parse(request.status(),request.source(),request.tracking(),request.q(),
            request.updatedFrom(),request.updatedTo(),number(request.offset()),number(request.limit()));
        return guard.scoped(tenant,()->cases.search(tenant,filter));
    }

    @PostMapping("/internal/dispute/cases/eligible")
    public Object eligible(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_ELIGIBLE",body,"CASE_READ");
        var request=parse(body,EligibleRequest.class);
        int offset=request.offset()==null?0:request.offset(),limit=request.limit()==null?200:request.limit();
        return guard.scoped(tenant,()->cases.eligible(tenant,uuid(request.inputRevisionId(),"inputRevisionId"),offset,limit));
    }

    @GetMapping("/internal/dispute/cases/{id}")
    public Object detail(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/dispute/cases/"+id;
        var tenant=guard.verifyGet(envelope,signature,"DISPUTE_CASE_VIEW",path,"CASE_READ");
        return guard.scoped(tenant,()->cases.detail(tenant,uuid(id,"id")));
    }

    /* ---------- 宿主详情/队列/工作台只读组合（05-C） ---------- */

    @PostMapping("/internal/dispute/cases/by-shipment")
    public Object byShipment(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_BY_SHIPMENT",body,"CASE_READ");
        var request=parse(body,ShipmentRequest.class);
        var out=new java.util.LinkedHashMap<String,Object>();
        out.put("case",guard.scoped(tenant,()->cases.caseRecord(tenant,
            uuid(request.runId(),"runId"),request.tracking())));
        return out;
    }

    @PostMapping("/internal/dispute/cases/prior")
    public Object prior(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_PRIOR",body,"CASE_READ");
        var request=parse(body,ShipmentRequest.class);
        return Map.of("prior",guard.scoped(tenant,()->cases.prior(tenant,
            uuid(request.runId(),"runId"),request.tracking())));
    }

    @PostMapping("/internal/dispute/cases/run-summary")
    public Object runSummary(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_RUN_SUMMARY",body,"CASE_READ");
        var request=parse(body,ShipmentRequest.class);
        return Map.of("cases",guard.scoped(tenant,()->cases.runCases(tenant,uuid(request.runId(),"runId"))));
    }

    @PostMapping("/internal/dispute/cases")
    public Object create(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_CREATE",body,"CASE_CREATE");
        var request=parse(body,CreateRequest.class);
        return guard.scoped(tenant,()->cases.create(tenant,uuid(request.assessmentId(),"assessmentId"),
            request.amount(),request.title(),request.reason(),request.attemptKey()));
    }

    @PostMapping("/internal/dispute/cases/{id}/update")
    public Object update(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_UPDATE",body,"CASE_UPDATE");
        var request=parse(body,UpdateRequest.class);
        return guard.scoped(tenant,()->cases.update(tenant,uuid(id,"id"),request.version(),request.amount(),
            request.title(),request.reason()));
    }

    @PostMapping("/internal/dispute/cases/{id}/submit")
    public Object submit(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_SUBMIT",body,"CASE_SUBMIT");
        var request=parse(body,VersionRequest.class);
        guard.scoped(tenant,()->{cases.submit(tenant,uuid(id,"id"),request.version());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/return")
    public Object returnCase(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_RETURN",body,"CASE_RETURN");
        var request=parse(body,ReasonRequest.class);
        guard.scoped(tenant,()->{cases.returnCase(tenant,uuid(id,"id"),request.version(),request.reason());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/approve")
    public Object approve(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_APPROVE",body,"CASE_APPROVE");
        var request=parse(body,VersionRequest.class);
        guard.scoped(tenant,()->{cases.approve(tenant,uuid(id,"id"),request.version());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/reopen")
    public Object reopen(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_REOPEN",body,"CASE_REOPEN");
        var request=parse(body,ReasonRequest.class);
        guard.scoped(tenant,()->{cases.reopenApproval(tenant,uuid(id,"id"),request.version(),request.reason());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/register")
    public Object register(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_REGISTER",body,"CASE_REGISTER");
        var request=parse(body,RegisterRequest.class);
        guard.scoped(tenant,()->{cases.register(tenant,uuid(id,"id"),request.version(),request.reference());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/cancel")
    public Object cancel(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_CANCEL",body,"CASE_CANCEL");
        var request=parse(body,ReasonRequest.class);
        guard.scoped(tenant,()->{cases.cancel(tenant,uuid(id,"id"),request.version(),request.reason());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/cases/{id}/decision")
    public Object decision(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_DECISION",body,"CASE_DECISION");
        var request=parse(body,DecisionRequest.class);
        return guard.scoped(tenant,()->cases.decision(tenant,uuid(id,"id"),request.reference(),
            request.accepted(),request.note()==null?"":request.note()));
    }

    @PostMapping("/internal/dispute/cases/{id}/payments")
    public Object payment(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_PAYMENT",body,"CASE_PAYMENT");
        var request=parse(body,PaymentRequest.class);
        return guard.scoped(tenant,()->cases.payment(tenant,uuid(id,"id"),request.reference(),
            request.amount(),request.note()==null?"":request.note()));
    }

    @PostMapping("/internal/dispute/cases/{id}/reversals")
    public Object reverse(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_REVERSE",body,"CASE_REVERSE");
        var request=parse(body,ReverseRequest.class);
        return guard.scoped(tenant,()->cases.reverse(tenant,uuid(id,"id"),uuid(request.entry(),"entry"),
            request.reference(),request.amount(),request.note()==null?"":request.note()));
    }

    @PostMapping("/internal/dispute/cases/{id}/close")
    public Object close(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_CASE_CLOSE",body,"CASE_CLOSE");
        var request=parse(body,ReasonRequest.class);
        guard.scoped(tenant,()->{cases.close(tenant,uuid(id,"id"),request.version(),request.reason());return null;});
        return Map.of("ok",true);
    }

    private static String number(Integer value){return value==null?null:value.toString();}
    static <T> T parse(String body,Class<T> type){
        if(body==null||body.isBlank())throw DisputeApiException.validation("缺少请求内容");
        try{return Json.MAPPER.convertValue(Json.parse(body),type);}
        catch(IllegalArgumentException failure){throw DisputeApiException.validation("请求格式无效");}
    }
    static UUID uuid(String value,String field){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw DisputeApiException.validation(field+" 不是有效标识");}
    }
}
