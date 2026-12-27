package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 关系输入的只读列表（C2）；预览/确认/复算属 run 执行，随 D 批迁移。 */
@RestController
public class InternalAuditRelationController {
    private final InternalAuditGuard guard;
    private final ParcelRelationRepository relations;
    public InternalAuditRelationController(InternalAuditGuard guard,ParcelRelationRepository relations){
        this.guard=guard;this.relations=relations;
    }

    @GetMapping("/internal/audit/relations")
    public Object inputs(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_READ","/internal/audit/relations","AUDIT_READ");
        return guard.scoped(tenant,()->relations.inRead(tenant,()->relations.inputs(tenant)));
    }

    @GetMapping("/internal/audit/relations/contracts")
    public Object contracts(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_READ","/internal/audit/relations/contracts","AUDIT_READ");
        return guard.scoped(tenant,()->relations.inRead(tenant,()->{
            List<Map<String,Object>> out=new ArrayList<>();
            for(var row:relations.contracts(tenant)){
                var copy=new LinkedHashMap<String,Object>(row);
                copy.put("from_date",((java.sql.Date)row.get("from_date")).toLocalDate().toString());
                copy.put("through_date",((java.sql.Date)row.get("through_date")).toLocalDate().toString());
                out.add(copy);
            }
            return out;
        }));
    }
}
