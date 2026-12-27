package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.contract.TariffAttachmentStore;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 合同—附件归属与人工映射的内部接口；原件/解析行仍由调用方经 document 取得。 */
@RestController
public class InternalAuditAttachmentController {
    private final InternalAuditGuard guard;
    private final TariffAttachmentStore attachments;
    public InternalAuditAttachmentController(InternalAuditGuard guard,TariffAttachmentStore attachments){
        this.guard=guard;this.attachments=attachments;
    }

    @GetMapping("/internal/audit/contracts/{version}/attachments")
    public Object list(@PathVariable String version,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestParam(value="sha256",required=false) String sha256){
        String path="/internal/audit/contracts/"+version+"/attachments";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_VIEW",path,"AUDIT_READ");
        UUID id=uuid(version);
        return guard.scoped(tenant,()->{
            if(sha256!=null&&!sha256.isBlank()){
                UUID found=attachments.attachmentForContent(tenant,id,sha256);
                return found==null?Map.of():Map.of("attachment_id",found.toString());
            }
            return attachments.attachments(tenant,id);
        });
    }

    @GetMapping("/internal/audit/contracts/{version}/status")
    public Object status(@PathVariable String version,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/contracts/"+version+"/status";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_VIEW",path,"AUDIT_READ");
        UUID id=uuid(version);
        return guard.scoped(tenant,()->attachments.status(tenant,id));
    }

    @PostMapping("/internal/audit/contracts/{version}/attachments")
    public Object attach(@PathVariable String version,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_DRAFT",body,"CONTRACT_DRAFT");
        UUID id=uuid(version);
        var request=Json.MAPPER.convertValue(Json.parse(body),AttachRequest.class);
        if(request==null||request.attachmentId()==null||request.sha256()==null)
            throw AuditApiException.validation("缺少附件标识或摘要");
        return guard.scoped(tenant,()->{
            UUID attachment=attachments.attach(tenant,id,uuid(request.attachmentId()),request.sha256());
            var out=new LinkedHashMap<String,Object>();
            out.put("attachment_id",attachment.toString());
            out.put("version_id",id.toString());
            return out;
        });
    }

    @GetMapping("/internal/audit/attachments/{id}")
    public Object version(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/attachments/"+id;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_VIEW",path,"AUDIT_READ");
        UUID attachment=uuid(id);
        return guard.scoped(tenant,()->attachments.version(tenant,attachment));
    }

    @GetMapping("/internal/audit/attachments/{id}/mappings")
    public Object mappings(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/attachments/"+id+"/mappings";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_CONTRACT_VIEW",path,"AUDIT_READ");
        UUID attachment=uuid(id);
        return guard.scoped(tenant,()->attachments.mappings(tenant,attachment));
    }

    @PutMapping("/internal/audit/attachments/{id}/mappings")
    public Object map(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_DRAFT",body,"CONTRACT_DRAFT");
        UUID attachment=uuid(id);
        var request=Json.MAPPER.convertValue(Json.parse(body),MappingRequest.class);
        if(request==null||request.field()==null)throw AuditApiException.validation("缺少费率字段");
        return guard.scoped(tenant,()->attachments.recordMapping(tenant,attachment,request.field(),
            request.sheet(),request.row(),request.col(),request.raw(),request.value()));
    }

    @DeleteMapping("/internal/audit/attachments/{id}/mappings/{field}")
    public Object clear(@PathVariable String id,@PathVariable String field,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_CONTRACT_DRAFT",body,"CONTRACT_DRAFT");
        UUID attachment=uuid(id);
        return guard.scoped(tenant,()->{
            attachments.clear(tenant,attachment,field);
            return Map.of("ok",true);
        });
    }

    public record AttachRequest(String attachmentId,String sha256){}
    public record MappingRequest(String field,int sheet,int row,int col,String raw,int value){}

    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation("标识无效");}
    }
}
