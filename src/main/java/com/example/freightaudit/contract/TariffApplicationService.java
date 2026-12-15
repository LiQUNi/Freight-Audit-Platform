package com.example.freightaudit.contract;

import com.example.freightaudit.security.TenantAccess;
import static com.example.freightaudit.Json.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;


@org.springframework.stereotype.Service


public class TariffApplicationService {
    private final ContractRepository contracts;
    private final TenantAccess access;
    public TariffApplicationService(ContractRepository contracts,TenantAccess access){this.contracts=contracts;this.access=access;}
    public record Terms(String carrier,String contract,LocalDate from,LocalDate through,int divisor,
        int firstGrams,int stepGrams,int firstCents,int stepCents,int remoteFeeCents,int peakBps,UUID candidateId){}
    
    public List<Map<String,Object>> list(){
        return contracts.list(access.current());
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> reviewDetails(UUID id){return contracts.reviewDetails(access.current(),id);}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','REVIEWER')")
    public Map<String,UUID> review(UUID id,ContractFieldEvidence.Review request){
        return Map.of("id",contracts.review(access.current(),id,request));
    }
     @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,UUID> draft(Terms t){
        var tenant=access.current();
        if(t.carrier()==null||!t.carrier().matches("[a-zA-Z0-9_-]{1,80}")||t.contract()==null||t.contract().isBlank()||t.contract().length()>80||
           t.from()==null||t.through()==null||t.from().isAfter(t.through())||t.divisor()<1||t.firstGrams()<1||t.stepGrams()<1||
           t.firstCents()<=0||t.stepCents()<0||t.remoteFeeCents()<0||t.peakBps()<0||t.peakBps()>10000)
            throw new IllegalArgumentException("检查合同编号、首续重、起止日期、价格和旺季费率");
        UUID id=UUID.randomUUID();
        var terms=MAPPER.createObjectNode().put("carrier",t.carrier()).put("contract",t.contract()).put("divisor",t.divisor())
            .put("firstGrams",t.firstGrams()).put("stepGrams",t.stepGrams()).put("firstCents",t.firstCents()).put("stepCents",t.stepCents())
            .put("remoteFeeCents",t.remoteFeeCents()).put("peakBps",t.peakBps()).put("from",t.from().toString()).put("through",t.through().toString()).put("rateId",id.toString());
        return Map.of("id",contracts.draft(tenant,id,t,write(terms)));
    }
     @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> publish(UUID id){
        contracts.publish(access.current(),id);
        return Map.of("ok",true);
    }
}
