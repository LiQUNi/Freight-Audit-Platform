package com.example.freightaudit.audit.contract;

import com.example.freightaudit.audit.security.TenantAccess;
import static com.example.freightaudit.audit.Json.*;
import java.util.*;

/** 合同/费率复核与发布的应用服务：只接收已复核租户上下文，不承载 document 上传/解析。 */
@org.springframework.stereotype.Service
public class TariffApplicationService {
    private final ContractRepository contracts;
    private final TenantAccess access;
    public TariffApplicationService(ContractRepository contracts,TenantAccess access){
        this.contracts=contracts;this.access=access;
    }
    public record ReturnRequest(String reason){}

    public List<Map<String,Object>> list(){
        return contracts.list(access.current());
    }
    public Map<String,Object> search(ContractSearchQuery filter){return contracts.search(access.current(),filter);}
    public Map<String,Object> reviewDetails(UUID id){return contracts.reviewDetails(access.current(),id);}
    public Map<String,UUID> review(UUID id,ContractFieldEvidence.Review request){
        return Map.of("id",contracts.review(access.current(),id,request));
    }
    public Map<String,UUID> draft(ContractTerms.Request request){
        var terms=request.toTerms();
        return Map.of("id",contracts.draft(access.current(),UUID.randomUUID(),terms,write(terms.toJson())));
    }
    public Map<String,UUID> revise(UUID id,ContractTerms.Request request){
        var terms=request.toTerms();
        return Map.of("id",contracts.revise(access.current(),id,terms));
    }
    public Map<String,Boolean> submit(UUID id){
        contracts.submit(access.current(),id);
        return Map.of("ok",true);
    }
    public Map<String,Boolean> approve(UUID id){
        contracts.approve(access.current(),id);
        return Map.of("ok",true);
    }
    public Map<String,Boolean> returnToDraft(UUID id,ReturnRequest request){
        contracts.returnToDraft(access.current(),id,request==null?null:request.reason());
        return Map.of("ok",true);
    }
    public Map<String,Boolean> publish(UUID id){
        contracts.publish(access.current(),id);
        return Map.of("ok",true);
    }
    public Map<String,Boolean> withdraw(UUID id){
        contracts.withdraw(access.current(),id);
        return Map.of("ok",true);
    }
}
