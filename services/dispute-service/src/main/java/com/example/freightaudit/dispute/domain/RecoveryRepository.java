package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.domain.mapper.EventWriteMapper;
import com.example.freightaudit.dispute.domain.mapper.RecoveryMapper;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.ConcurrentModificationException;
import org.springframework.stereotype.Repository;

/**
 * LEGACY 兼容核销：余额视图、回执、到账/冲正与批量导入。
 * 视图只覆盖 DISPUTE_SENT（C3），金额/币种来自迁移时物化的 requested_*，不随复算变化；
 * 回执与流水是资金事实，行锁 + 唯一约束 + 同一事务保证守恒。
 */
@Repository
public class RecoveryRepository {
    public record Payment(String currency,String reference,BigDecimal amount,String note){}
    private final RecoveryMapper recovery;
    private final EventWriteMapper events;
    private final TenantTransactions transactions;
    public RecoveryRepository(RecoveryMapper recovery,EventWriteMapper events,TenantTransactions transactions){
        this.recovery=recovery;this.events=events;this.transactions=transactions;
    }

    public Map<String,Object> balances(TenantContext tenant){
        return transactions.read(tenant,()->{
            String space=tenant.tenant();
            return Map.of("cases",recovery.balancesCases(space),
                "entries",recovery.balancesEntries(space),
                "totals",recovery.balancesTotals(space));
        });
    }

    /** 兼容退回：只写退回原因与版本，不改状态（A 报告 C7）。 */
    public Map<String,Boolean> returnDraft(TenantContext tenant,UUID id,long version,String reason){
        if(reason==null||reason.isBlank()||reason.length()>400)throw new IllegalArgumentException("请填写退回原因");
        return transactions.write(tenant,()->{
            if(recovery.returnDraft(tenant.tenant(),id,version,reason)!=1)
                throw new ConcurrentModificationException("记录已变更");
            event(tenant,"RETURN_DRAFT",id.toString(),Map.of("reason",reason));
            return Map.of("ok",true);
        });
    }

    public Map<String,Boolean> decision(TenantContext tenant,UUID id,String currency,String reference,
            BigDecimal amount,String note){
        return transactions.write(tenant,()->{
            var row=lock(tenant,id,currency);
            BigDecimal requested=CaseRows.bd(row.get("requested"));
            BigDecimal denied=requested.subtract(amount);
            if(denied.signum()<0)throw new IllegalArgumentException("认可金额不能超过申诉金额");
            if(row.get("accepted")!=null){
                if(reference.equals(row.get("reference"))&&amount.compareTo(CaseRows.bd(row.get("accepted")))==0
                    &&note.equals(row.get("reason")))return Map.of("duplicate",true);
                throw new ConcurrentModificationException("已存在最终回执");
            }
            if(recovery.insertDecision(tenant.tenant(),id,reference,amount,denied,note,tenant.actor())!=1)
                throw new ConcurrentModificationException("回执已关联其他案件");
            event(tenant,"DECISION",id.toString(),Map.of("accepted",amount,"rejected",denied,"currency",currency));
            return Map.of("ok",true);
        });
    }

    public Map<String,Boolean> payment(TenantContext tenant,UUID id,String currency,String reference,
            BigDecimal amount,String note,UUID reverse){
        return transactions.write(tenant,()->{
            var row=lock(tenant,id,currency);
            if(row.get("accepted")==null||amount.signum()==0)
                throw new IllegalArgumentException("需先确认回执并填写正数到账金额");
            String space=tenant.tenant();
            BigDecimal signed=reverse==null?amount:amount.negate();
            var prior=recovery.entryByReference(space,reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&Objects.equals(reverse,p.get("reversal_of"))
                    &&note.equals(p.get("note"))&&signed.compareTo(CaseRows.bd(p.get("amount")))==0)
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            if(reverse!=null&&recovery.originalEntry(space,id,reverse,amount).isEmpty())
                throw DisputeApiException.notFound("原到账流水不存在或已冲正");
            if(signed.compareTo(CaseRows.bd(row.get("remaining")))>0)
                throw new IllegalArgumentException("本次到账超过待核销余额");
            UUID entry=UUID.randomUUID();
            if(recovery.insertEntry(entry,space,id,reference,signed,reverse,tenant.actor(),note)!=1)
                throw new ConcurrentModificationException("流水重复或原记录已经冲正");
            event(tenant,reverse==null?"REFUND":"REVERSAL",id.toString(),
                Map.of("entry",entry,"amount",signed,"currency",currency));
            return Map.of("ok",true);
        });
    }

    /** 整批导入：任一行失败整批不入账；重复行计入 duplicates 不覆盖。 */
    public Map<String,Integer> importPayments(TenantContext tenant,UUID id,List<Payment> rows){
        return transactions.write(tenant,()->{
            int accepted=0,duplicates=0;
            for(int index=0;index<rows.size();index++){
                var row=rows.get(index);
                try{
                    var result=payment(tenant,id,row.currency(),row.reference(),row.amount(),row.note(),null);
                    if(result.containsKey("duplicate"))duplicates++;else accepted++;
                }catch(RuntimeException failure){
                    throw new IllegalArgumentException("第 "+(index+2)+" 行未通过核验，整批未入账。"+failure.getMessage(),failure);
                }
            }
            event(tenant,"REFUND_IMPORT",id.toString(),Map.of("accepted",accepted,"duplicates",duplicates));
            return Map.of("accepted",accepted,"duplicates",duplicates);
        });
    }

    private Map<String,Object> lock(TenantContext tenant,UUID id,String currency){
        if(recovery.lockCase(tenant.tenant(),id)==null)
            throw DisputeApiException.notFound("记录不存在");
        var row=recovery.balanceRow(tenant.tenant(),id);
        if(row==null)throw DisputeApiException.notFound("记录不存在");
        if(!currency.equals(row.get("currency")))throw new IllegalArgumentException("凭证币种与原案不符");
        return row;
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        events.insert(tenant.tenant(),tenant.actor(),action,id,Json.write(detail));
    }
}
