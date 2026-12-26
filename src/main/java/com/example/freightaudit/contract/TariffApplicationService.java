package com.example.freightaudit.contract;

import com.example.freightaudit.boundary.CandidateConfirmation;
import com.example.freightaudit.security.TenantAccess;
import static com.example.freightaudit.Json.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;


@org.springframework.stereotype.Service


public class TariffApplicationService {
    private final ContractRepository contracts;
    private final CandidateConfirmation confirmation;
    private final TenantAccess access;
    public TariffApplicationService(ContractRepository contracts,CandidateConfirmation confirmation,TenantAccess access){
        this.contracts=contracts;this.confirmation=confirmation;this.access=access;
    }
    public record ReturnRequest(String reason){}

    public List<Map<String,Object>> list(){
        return contracts.list(access.current());
    }
    public Map<String,Object> search(ContractSearchQuery filter){return contracts.search(access.current(),filter);}
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> reviewDetails(UUID id){return contracts.reviewDetails(access.current(),id);}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','REVIEWER')")
    public Map<String,UUID> review(UUID id,ContractFieldEvidence.Review request){
        return Map.of("id",contracts.review(access.current(),id,request));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,UUID> draft(ContractTerms.Request request){
        var tenant=access.current();
        var terms=request.toTerms();
        UUID id=UUID.randomUUID();
        return Map.of("id",confirmation.confirmContractCandidate(tenant,id,terms,write(terms.toJson())));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,UUID> revise(UUID id,ContractTerms.Request request){
        var terms=request.toTerms();
        return Map.of("id",contracts.revise(access.current(),id,terms));
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Boolean> submit(UUID id){
        contracts.submit(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Boolean> approve(UUID id){
        contracts.approve(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Boolean> returnToDraft(UUID id,ReturnRequest request){
        contracts.returnToDraft(access.current(),id,request==null?null:request.reason());
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> publish(UUID id){
        contracts.publish(access.current(),id);
        return Map.of("ok",true);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> withdraw(UUID id){
        contracts.withdraw(access.current(),id);
        return Map.of("ok",true);
    }
}
