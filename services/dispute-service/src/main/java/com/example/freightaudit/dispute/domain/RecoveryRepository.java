package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.ConcurrentModificationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * LEGACY 兼容核销：余额视图、回执、到账/冲正与批量导入。
 * 视图只覆盖 DISPUTE_SENT（C3），金额/币种来自迁移时物化的 requested_*，不随复算变化；
 * 回执与流水是资金事实，行锁 + 唯一约束 + 同一事务保证守恒。
 */
@Repository
public class RecoveryRepository {
    public record Payment(String currency,String reference,BigDecimal amount,String note){}
    private final JdbcTemplate db;
    private final TenantTransactions transactions;
    public RecoveryRepository(JdbcTemplate db,TenantTransactions transactions){this.db=db;this.transactions=transactions;}

    public Map<String,Object> balances(TenantContext tenant){
        return transactions.read(tenant,()->{
            String space=tenant.tenant();
            return Map.of("cases",db.queryForList("select * from recovery_balance where space=? order by updated_at desc",space),
                "entries",db.queryForList("""
                    select e.*,exists(select 1 from refund_entry b where b.reversal_of=e.id) as reversed
                    from refund_entry e where e.space=? order by created_at
                    """,space),
                "totals",db.queryForList("""
                    select currency,sum(requested) as requested,sum(coalesce(accepted,0)) as accepted,
                           sum(coalesce(rejected,0)) as rejected,sum(paid) as paid,
                           sum(coalesce(remaining,0)) as remaining,
                           sum(case when accepted is null then requested else 0 end) as pending
                    from recovery_balance where space=? group by currency
                    """,space));
        });
    }

    /** 兼容退回：只写退回原因与版本，不改状态（A 报告 C7）。 */
    public Map<String,Boolean> returnDraft(TenantContext tenant,UUID id,long version,String reason){
        if(reason==null||reason.isBlank()||reason.length()>400)throw new IllegalArgumentException("请填写退回原因");
        return transactions.write(tenant,()->{
            if(db.update("""
                update dispute_case set returned_reason=?,version=version+1,updated_at=now()
                where id=? and space=? and version=? and status='PENDING_REVIEW'
                """,reason,id,tenant.tenant(),version)!=1)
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
            if(db.update("""
                insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor)
                values(?,?,?,?,?,?,?) on conflict do nothing
                """,id,tenant.tenant(),reference,amount,denied,note,tenant.actor())!=1)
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
            var prior=db.queryForList("select * from refund_entry where space=? and reference=?",space,reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&Objects.equals(reverse,p.get("reversal_of"))
                    &&note.equals(p.get("note"))&&signed.compareTo(CaseRows.bd(p.get("amount")))==0)
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            if(reverse!=null&&db.queryForList("""
                select id from refund_entry where space=? and case_id=? and id=? and amount=? and reversal_of is null
                """,space,id,reverse,amount).isEmpty())
                throw DisputeApiException.notFound("原到账流水不存在或已冲正");
            if(signed.compareTo(CaseRows.bd(row.get("remaining")))>0)
                throw new IllegalArgumentException("本次到账超过待核销余额");
            UUID entry=UUID.randomUUID();
            if(db.update("""
                insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note)
                values(?,?,?,?,?,?,?,?) on conflict do nothing
                """,entry,space,id,reference,signed,reverse,tenant.actor(),note)!=1)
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
        if(db.queryForList("select id from dispute_case where id=? and space=? for update",UUID.class,id,tenant.tenant())
            .isEmpty())
            throw DisputeApiException.notFound("记录不存在");
        var rows=db.queryForList("select * from recovery_balance where id=? and space=?",id,tenant.tenant());
        if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
        var row=rows.getFirst();
        if(!currency.equals(row.get("currency")))throw new IllegalArgumentException("凭证币种与原案不符");
        return row;
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        db.update("insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id,Json.write(detail),tenant.tenant());
    }
}
