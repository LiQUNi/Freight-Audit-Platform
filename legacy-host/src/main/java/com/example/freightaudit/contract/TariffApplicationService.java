package com.example.freightaudit.contract;

import com.example.freightaudit.auditremote.AuditReplies;
import com.example.freightaudit.auditremote.AuditServiceClient;
import com.example.freightaudit.boundary.CandidateConfirmation;
import com.example.freightaudit.security.TenantAccess;
import static com.example.freightaudit.Json.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;


@org.springframework.stereotype.Service


public class TariffApplicationService {
    private final ContractRepository contracts;
    private final CandidateConfirmation confirmation;
    private final TenantAccess access;
    private final AuditServiceClient audit;
    private final AuditReplies replies;
    public TariffApplicationService(ContractRepository contracts,CandidateConfirmation confirmation,TenantAccess access){
        this(contracts,confirmation,access,null,null,false);
    }
    @Autowired
    public TariffApplicationService(ContractRepository contracts,CandidateConfirmation confirmation,TenantAccess access,
            AuditServiceClient audit,AuditReplies replies,
            @Value("${audit.remote.enabled:false}") boolean remoteEnabled){
        this.contracts=contracts;this.confirmation=confirmation;this.access=access;
        this.audit=remoteEnabled?audit:null;this.replies=replies;
    }
    public record ReturnRequest(String reason){}
    private boolean remote(){return audit!=null&&audit.enabled();}

    public Object list(){
        if(remote())return replies.list(audit.contracts(access.current()));
        return contracts.list(access.current());
    }
    public Object search(ContractSearchQuery filter){
        if(remote()){
            var query=new LinkedHashMap<String,String>();
            query.put("carrier",filter.carrier());query.put("contract",filter.contract());
            query.put("status",filter.status());
            query.put("effectiveOn",filter.effectiveOn()==null?null:filter.effectiveOn().toString());
            query.put("offset",Integer.toString(filter.offset()));query.put("limit",Integer.toString(filter.limit()));
            return replies.object(audit.contractSearch(access.current(),query));
        }
        return contracts.search(access.current(),filter);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Object reviewDetails(UUID id){
        if(remote())return replies.object(audit.contract(access.current(),id));
        return contracts.reviewDetails(access.current(),id);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','REVIEWER')")
    public Object review(UUID id,ContractFieldEvidence.Review request){
        if(remote())return replies.object(audit.review(access.current(),id,write(request)));
        return Map.of("id",contracts.review(access.current(),id,request));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Object draft(ContractTerms.Request request){
        var tenant=access.current();
        var terms=request.toTerms();
        UUID id=UUID.randomUUID();
        if(remote())return replies.object(audit.draft(tenant,write(terms.toJson())));
        return Map.of("id",confirmation.confirmContractCandidate(tenant,id,terms,write(terms.toJson())));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Object revise(UUID id,ContractTerms.Request request){
        var terms=request.toTerms();
        if(remote())return replies.object(audit.revise(access.current(),id,write(terms.toJson())));
        return Map.of("id",contracts.revise(access.current(),id,terms));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Object submit(UUID id){
        if(remote())return replies.object(audit.submit(access.current(),id));
        contracts.submit(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Object approve(UUID id){
        if(remote())return replies.object(audit.approve(access.current(),id));
        contracts.approve(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Object returnToDraft(UUID id,ReturnRequest request){
        if(remote())return replies.object(audit.returnToDraft(access.current(),id,write(request==null?Map.of():request)));
        contracts.returnToDraft(access.current(),id,request==null?null:request.reason());
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Object publish(UUID id){
        if(remote())return replies.object(audit.publish(access.current(),id));
        contracts.publish(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Object withdraw(UUID id){
        if(remote())return replies.object(audit.withdraw(access.current(),id));
        contracts.withdraw(access.current(),id);
        return Map.of("ok",true);
    }
}
