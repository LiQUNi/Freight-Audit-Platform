package com.example.freightaudit.dispute;

import com.example.freightaudit.security.TenantAccess;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/** V3-05-C：默认把兼容核销交给 dispute 服务；本地路径只用于回退演练（不双写）。 */
@Service
public class RecoveryApplicationService {
    private final RecoveryRepository repository;
    private final TenantAccess access;
    private final DisputeRemote remote;
    public RecoveryApplicationService(RecoveryRepository repository,TenantAccess access,DisputeRemote remote){
        this.repository=repository;this.access=access;this.remote=remote;
    }
    public record Payment(String currency,String reference,BigDecimal amount,String note){}

    private boolean remote(){return remote!=null&&remote.enabled();}
    public void requireAccess(){access.current();}
    public Map<String,Object> balances(){
        return remote()?remote.balances():repository.balances(access.current());
    }

    @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Integer> importPayments(UUID id,List<Payment> rows){
        var tenant=access.current();
        if(rows==null||rows.isEmpty()||rows.size()>200)throw new IllegalArgumentException("退款表须有1至200条数据行");
        var immutable=List.copyOf(rows);
        for(int i=0;i<immutable.size();i++){
            try{validate(immutable.get(i));}
            catch(IllegalArgumentException e){throw new IllegalArgumentException("第 "+(i+2)+" 行未通过核验，整批未入账。"+e.getMessage(),e);}
        }
        if(remote()){
            var mapped=new ArrayList<Payment>();
            for(var row:immutable)mapped.add(new Payment(row.currency(),row.reference(),
                row.amount(),row.note()));
            return cast(remote.importPayments(id,mapped));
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
        if(remote())return cast(remote.recoveryReturn(id,version,reason));
        return repository.returnDraft(access.current(),id,version,reason);
    }
    @PreAuthorize("hasAnyRole('OWNER','REVIEWER','ADMIN')")
    public Map<String,Boolean> decision(UUID id,Payment receipt){
        validate(receipt);
        if(remote())return cast(remote.recoveryDecision(id,receipt.currency(),receipt.reference(),
            receipt.amount(),receipt.note()));
        return repository.decision(access.current(),id,receipt.currency(),receipt.reference(),receipt.amount(),receipt.note());
    }
    @PreAuthorize("hasAnyRole('OWNER','CASHIER','ADMIN')")
    public Map<String,Boolean> payment(UUID id,Payment payment,UUID reverse){
        validate(payment);
        if(remote())return cast(remote.recoveryPayment(id,payment.currency(),payment.reference(),
            payment.amount(),payment.note(),reverse));
        return repository.payment(access.current(),id,payment.currency(),payment.reference(),payment.amount(),payment.note(),reverse);
    }
    @SuppressWarnings("unchecked")
    private static <T> Map<String,T> cast(Map<String,Object> source){
        return (Map<String,T>)source;
    }
}
