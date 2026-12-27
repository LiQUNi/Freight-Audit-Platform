package com.example.freightaudit.dispute.web;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.domain.LegacyCaseRepository;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.EnvelopeVerifier;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** LEGACY 案件内部接口：建案（来源快照）、函件保存、登记提交与函件下载数据。 */
@RestController
public class InternalDisputeLegacyController {
    private final InternalDisputeGuard guard;
    private final LegacyCaseRepository legacy;
    public InternalDisputeLegacyController(InternalDisputeGuard guard,LegacyCaseRepository legacy){
        this.guard=guard;this.legacy=legacy;
    }

    public record OpenRequest(String runId,String tracking) {}
    public record EditRequest(long version,String draft) {}
    public record SubmitRequest(long version) {}

    @PostMapping("/internal/dispute/legacy/open")
    public Object open(@RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_LEGACY_OPEN",body,"LEGACY_CASE_OPEN");
        var request=parse(body,OpenRequest.class);
        if(request.runId()==null||request.runId().isBlank())throw DisputeApiException.validation("缺少复算批次");
        UUID run;
        try{run=UUID.fromString(request.runId());}
        catch(RuntimeException failure){throw DisputeApiException.validation("复算批次标识无效");}
        return guard.scoped(tenant,()->legacy.open(tenant,run,request.tracking()));
    }

    @PostMapping("/internal/dispute/legacy/{id}/edit")
    public Object edit(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_LEGACY_EDIT",body,"LEGACY_CASE_EDIT");
        var request=parse(body,EditRequest.class);
        guard.scoped(tenant,()->{legacy.edit(tenant,uuid(id),request.version(),request.draft());return null;});
        return Map.of("ok",true);
    }

    @PostMapping("/internal/dispute/legacy/{id}/submit")
    public Object submit(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DISPUTE_LEGACY_SUBMIT",body,"LEGACY_CASE_SUBMIT");
        var request=parse(body,SubmitRequest.class);
        guard.scoped(tenant,()->{legacy.submit(tenant,uuid(id),request.version());return null;});
        return Map.of("ok",true);
    }

    @GetMapping("/internal/dispute/legacy/{id}")
    public Object letterData(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/dispute/legacy/"+id;
        var tenant=guard.verifyGet(envelope,signature,"DISPUTE_LEGACY_VIEW",path,"LEGACY_CASE_READ");
        return guard.scoped(tenant,()->legacy.letterData(tenant,uuid(id)));
    }

    private static <T> T parse(String body,Class<T> type){
        if(body==null||body.isBlank())throw DisputeApiException.validation("缺少请求内容");
        try{return Json.MAPPER.convertValue(Json.parse(body),type);}
        catch(IllegalArgumentException failure){throw DisputeApiException.validation("请求格式无效");}
    }
    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw DisputeApiException.validation("标识无效");}
    }
}
