package com.example.freightaudit.dispute;

import static com.example.freightaudit.Json.write;
import com.example.freightaudit.dispute.mapper.RecoveryMapper;
import com.example.freightaudit.security.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/** Compatibility ledger: explicit tenant, row locks and facts/audit in one transaction. */
@Repository
public class RecoveryRepository {
    private final RecoveryMapper mapper;
    private final TenantTransactions transactions;
    public RecoveryRepository(RecoveryMapper mapper,TenantTransactions transactions){this.mapper=mapper;this.transactions=transactions;}

    private static <T> T required(List<T> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }

    public Map<String,Object> balances(TenantContext tenant){
        return transactions.read(tenant,()->{
            String space=tenant.tenant();
            return Map.of("cases",mapper.recoveryCases(space),
            "entries",mapper.recoveryEntries(space),
            "totals",mapper.recoveryTotals(space));
        });
    }
    private Map<String,Object> lock(TenantContext tenant,UUID id,String currency){
        required(mapper.recoveryLockCase(tenant.tenant(),id));
        var row=required(mapper.recoveryBalance(tenant.tenant(),id));
        if(!currency.equals(row.get("currency")))throw new IllegalArgumentException("凭证币种与原案不符");
        return row;
    }
    public Map<String,Boolean> returnDraft(TenantContext tenant, UUID id, long version, String reason){
        return transactions.write(tenant,()->{
            if(reason.isBlank()||reason.length()>400)throw new IllegalArgumentException("请填写退回原因");
            if(mapper.recoveryReturnDraft(reason,id,tenant.tenant(),version)!=1)
                throw new ConcurrentModificationException("记录已变更");
            event(tenant,"RETURN_DRAFT",id.toString(),Map.of("reason",reason));
            return Map.of("ok",true);
        });
    }
    public Map<String,Boolean> decision(TenantContext tenant, UUID id, String currency, String reference,
             BigDecimal amount, String note){
        return transactions.write(tenant,()->{
            var row=lock(tenant,id,currency);
            BigDecimal denied=((BigDecimal)row.get("requested")).subtract(amount);
            if(denied.signum()<0)throw new IllegalArgumentException("认可金额不能超过申诉金额");
            if(row.get("accepted")!=null){
                if(reference.equals(row.get("reference"))&&amount.compareTo((BigDecimal)row.get("accepted"))==0&&note.equals(row.get("reason")))return Map.of("duplicate",true);
                throw new ConcurrentModificationException("已存在最终回执");
            }
            if(mapper.recoveryInsertDecision(id,tenant.tenant(),reference,amount,denied,note,tenant.actor())!=1)
                throw new ConcurrentModificationException("回执已关联其他案件");
            event(tenant,"DECISION",id.toString(),Map.of("accepted",amount,"rejected",denied,"currency",currency));
            return Map.of("ok",true);
        });
    }
    public Map<String,Boolean> payment(TenantContext tenant, UUID id, String currency, String reference,
             BigDecimal amount, String note, UUID reverse){
        return transactions.write(tenant,()->{
            var row=lock(tenant,id,currency);
            if(row.get("accepted")==null||amount.signum()==0)throw new IllegalArgumentException("需先确认回执并填写正数到账金额");
            String space=tenant.tenant();
            BigDecimal signed=reverse==null?amount:amount.negate();
            var prior=mapper.recoveryPriorRefund(space,reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&Objects.equals(reverse,p.get("reversal_of"))&&note.equals(p.get("note"))&&signed.compareTo((BigDecimal)p.get("amount"))==0)
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            if(reverse!=null)required(mapper.recoveryLockEntry(space,id,reverse,amount));
            if(signed.compareTo((BigDecimal)row.get("remaining"))>0)throw new IllegalArgumentException("本次到账超过待核销余额");
            UUID entry=UUID.randomUUID();
            if(mapper.recoveryInsertRefund(entry,space,id,reference,signed,reverse,tenant.actor(),note)!=1)
                throw new ConcurrentModificationException("流水重复或原记录已经冲正");
            event(tenant,reverse==null?"REFUND":"REVERSAL",id.toString(),Map.of("entry",entry,"amount",signed,"currency",currency));
            return Map.of("ok",true);
        });
    }

    public Map<String,Integer> importPayments(TenantContext tenant,UUID id,List<RecoveryApplicationService.Payment> rows){
        return transactions.write(tenant,()->{
            int accepted=0,duplicates=0;
            for(int index=0;index<rows.size();index++){
                var row=rows.get(index);
                try{
                    var result=payment(tenant,id,row.currency(),row.reference(),row.amount(),row.note(),null);
                    if(result.containsKey("duplicate"))duplicates++;else accepted++;
                }catch(RuntimeException e){
                    throw new IllegalArgumentException("第 "+(index+2)+" 行未通过核验，整批未入账。"+e.getMessage(),e);
                }
            }
            event(tenant,"REFUND_IMPORT",id.toString(),Map.of("accepted",accepted,"duplicates",duplicates));
            return Map.of("accepted",accepted,"duplicates",duplicates);
        });
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        mapper.recoveryEvent(tenant.actor(),action,id,write(detail),tenant.tenant());
    }
}
