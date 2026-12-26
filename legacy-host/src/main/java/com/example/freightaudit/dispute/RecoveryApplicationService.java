package com.example.freightaudit.dispute;

import com.example.freightaudit.security.TenantAccess;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

@Service
public class RecoveryApplicationService {
    private final RecoveryRepository repository;
    private final TenantAccess access;
    public RecoveryApplicationService(RecoveryRepository repository,TenantAccess access){this.repository=repository;this.access=access;}
    public record Payment(String currency,String reference,BigDecimal amount,String note){}

    public void requireAccess(){access.current();}
    public Map<String,Object> balances(){return repository.balances(access.current());}

    @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Integer> importPayments(UUID id,List<Payment> rows){
        var tenant=access.current();
        if(rows==null||rows.isEmpty()||rows.size()>200)throw new IllegalArgumentException("退款表须有1至200条数据行");
        var immutable=List.copyOf(rows);
        for(int i=0;i<immutable.size();i++){
            try{validate(immutable.get(i));}
            catch(IllegalArgumentException e){throw new IllegalArgumentException("第 "+(i+2)+" 行未通过核验，整批未入账。"+e.getMessage(),e);}
        }
        return repository.importPayments(tenant,id,immutable);
    }
    private void validate(Payment row){
        if(row==null||row.currency()==null||!row.currency().matches("[A-Z]{3}")||row.reference()==null||row.note()==null||row.amount()==null||
            row.reference().isBlank()||!row.reference().equals(row.reference().strip())||row.reference().length()>100||row.note().isBlank()||row.note().length()>400||
            row.amount().signum()<0||row.amount().scale()>2||row.amount().precision()>18)
            throw new IllegalArgumentException("请核实币种、流水编号、凭证说明和金额（最多两位小数）");
    }
    @PreAuthorize("hasAnyRole('REVIEWER','ADMIN')")
    public Map<String,Boolean> returnDraft(UUID id,long version,String reason){
        if(reason==null||reason.isBlank()||reason.length()>400)throw new IllegalArgumentException("请填写退回原因");
        return repository.returnDraft(access.current(),id,version,reason);
    }
    @PreAuthorize("hasAnyRole('OWNER','REVIEWER','ADMIN')")
    public Map<String,Boolean> decision(UUID id,Payment receipt){
        validate(receipt);
        return repository.decision(access.current(),id,receipt.currency(),receipt.reference(),receipt.amount(),receipt.note());
    }
    @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Boolean> payment(UUID id,Payment payment,UUID reverse){
        validate(payment);
        return repository.payment(access.current(),id,payment.currency(),payment.reference(),payment.amount(),payment.note(),reverse);
    }
}
