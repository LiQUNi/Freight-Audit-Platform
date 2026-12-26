package com.example.freightaudit.dispute;

import com.example.freightaudit.security.TenantAccess;
import com.example.freightaudit.security.TenantContext;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/** D04 case approval and settlement. Role checks are repeated in the repository. */
@Service
public class CaseApplicationService {
    private final CaseRepository repository;
    private final TenantAccess access;
    private final com.example.freightaudit.security.AlertRepository alerts;
    public CaseApplicationService(CaseRepository repository,TenantAccess access){
        this(repository,access,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public CaseApplicationService(CaseRepository repository,TenantAccess access,
            com.example.freightaudit.security.AlertRepository alerts){
        this.repository=repository;this.access=access;this.alerts=alerts;
    }

    public List<Map<String,Object>> cases(){return repository.cases(access.current());}

    public Map<String,Object> search(CaseSearchQuery filter){return repository.search(access.current(),filter);}

    public List<Map<String,Object>> eligible(UUID input){return eligible(input,0,200);}

    public List<Map<String,Object>> eligible(UUID input,int offset,int limit){
        if(input==null)throw new IllegalArgumentException("请选择复算记录");
        return repository.eligible(access.current(),input,offset,limit);
    }

    public Map<String,Object> detail(UUID id){
        var tenant=access.current();
        var detail=repository.detail(tenant,id);
        detail.put("actions",actions(tenant,repository.role(tenant),detail));
        return detail;
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> create(UUID assessment,BigDecimal amount,String title,String reason){
        return Map.of("id",repository.create(access.current(),assessment,amount,title,reason));
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> update(UUID id,long version,BigDecimal amount,String title,String reason){
        return repository.update(access.current(),id,version,amount,title,reason);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> submit(UUID id,long version){
        repository.submit(access.current(),id,version);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Object> returnCase(UUID id,long version,String reason){
        repository.returnCase(access.current(),id,version,reason);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Object> approve(UUID id,long version){
        repository.approve(access.current(),id,version);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> reopenApproval(UUID id,long version,String reason){
        repository.reopenApproval(access.current(),id,version,reason);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Object> register(UUID id,long version,String reference){
        repository.register(access.current(),id,version,reference);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS','REVIEWER')")
    public Map<String,Object> cancel(UUID id,long version,String reason){
        repository.cancel(access.current(),id,version,reason);return Map.of("ok",true);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Object> decision(UUID id,String reference,BigDecimal accepted,String note){
        return repository.decision(access.current(),id,reference,accepted,note);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','CASHIER')")
    public Map<String,Object> payment(UUID id,String reference,BigDecimal amount,String note){
        try{
            return repository.payment(access.current(),id,reference,amount,note);
        }catch(IllegalArgumentException rejected){
            reject(id,"payment",rejected);
            throw rejected;
        }
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','CASHIER')")
    public Map<String,Object> reverse(UUID id,UUID entry,String reference,BigDecimal amount,String note){
        return repository.reverse(access.current(),id,entry,reference,amount,note);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Object> close(UUID id,long version,String reason){
        try{
            repository.close(access.current(),id,version,reason);return Map.of("ok",true);
        }catch(IllegalArgumentException rejected){
            reject(id,"close",rejected);
            throw rejected;
        }
    }
    /** D10: a settlement rejection is durable and traceable, not only a toast message. */
    private void reject(UUID id,String operation,IllegalArgumentException rejected){
        if(alerts==null)return;
        try{
            alerts.raise(access.current(),"CASE",id.toString(),"SETTLEMENT_REJECTED","WARNING",
                "核销被拒绝："+rejected.getMessage(),Map.of("operation",operation));
        }catch(Exception ignored){
            // The original business rejection stays authoritative.
        }
    }

    private static Map<String,Boolean> actions(TenantContext tenant,String role,Map<String,Object> detail){
        boolean organization=tenant.organization();
        boolean owner="OWNER".equals(role)||"ADMIN".equals(role);
        String status=String.valueOf(detail.get("status"));
        boolean relation="RELATION".equals(detail.get("case_source"));
        boolean logistics=owner||"LOGISTICS".equals(role);
        boolean reviewer=owner||"REVIEWER".equals(role);
        boolean cashier=owner||"CASHIER".equals(role);
        boolean draft=Set.of("DRAFT","RETURNED").contains(status);
        boolean notSelf=!organization||(!tenant.actor().equals(detail.get("created_by"))
            &&!tenant.actor().equals(detail.get("submitted_by")));
        var out=new LinkedHashMap<String,Boolean>();
        out.put("edit",relation&&draft&&logistics);
        out.put("submit",relation&&draft&&logistics);
        out.put("return",relation&&"PENDING_REVIEW".equals(status)&&reviewer&&notSelf);
        out.put("approve",relation&&"PENDING_REVIEW".equals(status)&&reviewer&&notSelf);
        out.put("reopenApproval",relation&&"APPROVED".equals(status)&&logistics);
        out.put("register",relation&&"APPROVED".equals(status)&&reviewer);
        out.put("cancel",relation&&Set.of("DRAFT","RETURNED","APPROVED").contains(status)&&(logistics||reviewer));
        out.put("decision",Set.of("REGISTERED","DISPUTE_SENT").contains(status)&&reviewer);
        out.put("payment","IN_PROGRESS".equals(status)&&cashier);
        out.put("reverse",Set.of("IN_PROGRESS","CLOSED").contains(status)&&cashier);
        out.put("close","IN_PROGRESS".equals(status)&&reviewer);
        return out;
    }
}
