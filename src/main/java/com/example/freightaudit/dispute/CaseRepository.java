package com.example.freightaudit.dispute;

import static com.example.freightaudit.Json.write;
import com.example.freightaudit.security.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;

/**
 * D04 case lifecycle on the stable charge identity. Status changes, allocation,
 * receipts and refund entries share one transaction and one case row lock.
 */
@Repository
public class CaseRepository {
    private final JdbcTemplate db;
    private final TenantTransactions transactions;
    public CaseRepository(JdbcTemplate db,TenantTransactions transactions){this.db=db;this.transactions=transactions;}

    public List<Map<String,Object>> cases(TenantContext tenant){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("""
                select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
                 c.tracking_snapshot,c.tracking_id,c.run_id,
                 coalesce(c.claim_amount,s.recoverable,0) as claim,
                 coalesce(c.currency,s.currency) as currency,
                 d.accepted,d.rejected,d.reference as decision_reference,
                 coalesce(p.paid,0) as paid,
                 (select count(*) from case_allocation a where a.space=c.space and a.case_id=c.id and a.state<>'RELEASED') as allocations
                from dispute_case c
                left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
                left join carrier_decision d on d.space=c.space and d.case_id=c.id
                left join lateral (select sum(e.amount) as paid from refund_entry e
                   where e.space=c.space and e.case_id=c.id) p on true
                where c.space=? order by c.updated_at desc
                """,tenant.tenant());
            for(var row:rows)decorate(row);
            return rows;
        });
    }

    public List<Map<String,Object>> eligible(TenantContext tenant,UUID input){
        return eligible(tenant,input,0,200);
    }

    public List<Map<String,Object>> eligible(TenantContext tenant,UUID input,int offset,int limit){
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
        return transactions.read(tenant,()->{
            var run=db.queryForList("""
                select id from audit_run where space=? and input_revision_id=? and status='COMPLETED'
                order by created_at desc limit 1
                """,UUID.class,tenant.tenant(),input);
            if(run.isEmpty())return List.of();
            var rows=db.queryForList("""
                select a.id,a.difference,a.currency,a.charge_revision_id,a.expected_charge_id,
                 cr.fee_code,cr.original_amount,cr.original_tracking,cr.shipment_id,
                 ps.tracking_normalized,d.id as difference_id,
                 cl.id as charge_line_id,cl.external_line_id,st.statement_number,
                 coalesce(d.confirmed_amount,a.difference) as confirmed_amount,
                 coalesce(x.used,0) as used,
                 coalesce((select sum(dd.confirmed_amount) from confirmed_difference dd
                    where dd.space=a.space and dd.charge_line_id=cl.id),0) as line_confirmed,
                 coalesce(y.used,0) as line_used
                from charge_assessment a
                join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id
                join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id
                join carrier_statement st on st.space=cl.space and st.id=cl.statement_id
                left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id
                left join confirmed_difference d on d.space=a.space and d.charge_line_id=cl.id
                 and d.obligation_key=coalesce(a.expected_charge_id::text,'DUPLICATE')
                left join lateral (select sum(ca.amount) as used from case_allocation ca
                   where ca.space=a.space and ca.difference_id=d.id
                     and ca.state in ('RESERVED','REGISTERED')) x on true
                left join lateral (select sum(ca.amount) as used from case_allocation ca
                   join confirmed_difference dd on dd.space=ca.space and dd.id=ca.difference_id
                   where ca.space=a.space and dd.charge_line_id=cl.id
                     and ca.state in ('RESERVED','REGISTERED')) y on true
                where a.space=? and a.run_id=? and a.eligibility='ELIGIBLE' and a.charge_revision_id is not null
                 and cr.shipment_id in (
                   select v.shipment_id from parcel_shipment_revision v
                   where v.space=a.space and v.input_revision_id=?
                   order by v.tracking_normalized limit ? offset ?)
                order by cr.original_tracking,cr.fee_code
                """,tenant.tenant(),run.getFirst(),input,limit,offset);
            for(var row:rows){
                BigDecimal confirmed=bd(row.get("confirmed_amount"));
                BigDecimal used=bd(row.get("used"));
                BigDecimal available=confirmed.subtract(used);
                BigDecimal lineConfirmed=bd(row.get("line_confirmed"));
                BigDecimal lineAvailable=lineConfirmed.subtract(bd(row.get("line_used")));
                if(row.get("difference_id")==null){
                    // 尚未确认时以本行差额为准；同一收费已按其他类别确认则不得再建案。
                    available=lineConfirmed.signum()>0?BigDecimal.ZERO:available;
                }else if(lineAvailable.compareTo(available)<0)available=lineAvailable;
                row.put("available",available.max(BigDecimal.ZERO));
            }
            return rows;
        });
    }

    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var row=db.queryForMap(caseSql()+" where c.space=? and c.id=?",tenant.tenant(),id);
            decorate(row);
            row.put("allocations",db.queryForList("""
                select a.id,a.amount,a.state,d.id as difference_id,d.obligation_key,d.confirmed_amount,d.reason,
                 cl.id as charge_line_id,cl.external_line_id,st.statement_number,
                 cr.fee_code,cr.original_amount,cr.revision,ps.tracking_normalized
                from case_allocation a
                join confirmed_difference d on d.space=a.space and d.id=a.difference_id
                join charge_line cl on cl.space=d.space and cl.id=d.charge_line_id
                join carrier_statement st on st.space=cl.space and st.id=cl.statement_id
                left join lateral (select r.fee_code,r.original_amount,r.revision,r.shipment_id
                   from charge_revision r where r.space=d.space and r.charge_line_id=d.charge_line_id
                   order by r.revision desc limit 1) cr on true
                left join parcel_shipment ps on ps.space=cl.space and ps.id=cr.shipment_id
                where a.space=? and a.case_id=? order by a.created_at
                """,tenant.tenant(),id));
            row.put("entries",db.queryForList("""
                select e.id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at,
                 exists(select 1 from refund_entry b where b.space=e.space and b.reversal_of=e.id) as reversed
                from refund_entry e where e.space=? and e.case_id=? order by e.created_at,e.id
                """,tenant.tenant(),id));
            return row;
        });
    }

    public UUID create(TenantContext tenant,UUID assessmentId,BigDecimal amount,String title,String reason){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        String cleanTitle=text(title,200,"请填写案件名称");
        String cleanReason=text(reason,400,"请填写建案依据");
        return transactions.write(tenant,()->{
            var source=db.queryForMap("""
                select a.id,a.run_id,a.charge_revision_id,a.expected_charge_id,a.eligibility,a.quality,
                 a.calculation_state,a.difference,a.currency,r.status as run_status,
                 cr.charge_line_id,cr.shipment_id,cr.fee_code,cr.original_amount,cr.original_tracking,
                 cl.identity_status,ps.tracking_normalized
                from charge_assessment a
                join audit_run r on r.space=a.space and r.id=a.run_id
                join charge_revision cr on cr.space=a.space and cr.id=a.charge_revision_id
                join charge_line cl on cl.space=cr.space and cl.id=cr.charge_line_id
                left join parcel_shipment ps on ps.space=cr.space and ps.id=cr.shipment_id
                where a.space=? and a.id=?
                """,tenant.tenant(),assessmentId);
            if(!"COMPLETED".equals(source.get("run_status")))throw new IllegalArgumentException("复算批次尚未完成，不能建案");
            if(!"RATED".equals(source.get("calculation_state"))||!"VALID".equals(source.get("quality"))
                ||!"ELIGIBLE".equals(source.get("eligibility")))
                throw new IllegalArgumentException("该差额尚未确认可申诉，请先在复算页面补证或复核");
            BigDecimal difference=bd(source.get("difference"));
            if(difference.signum()<=0)throw new IllegalArgumentException("该差额没有可申诉金额");
            if(source.get("shipment_id")==null)throw new IllegalArgumentException("收费行尚未关联仓库交运记录，请先补齐仓库表");
            if(!"CONFIRMED".equals(source.get("identity_status")))
                throw new IllegalArgumentException("收费行身份未确认，请先人工关联旧案或补齐来源后再建案");
            if(!"CNY".equals(source.get("currency")))
                throw new IllegalArgumentException("本轮新关系案件仅支持人民币");
            UUID line=(UUID)source.get("charge_line_id");
            UUID expected=(UUID)source.get("expected_charge_id");
            String obligation=expected==null?"DUPLICATE":expected.toString();
            lockLine(tenant,line);
            requireNoPendingAdjustment(tenant,line);
            var differenceId=confirmedDifference(tenant,line,obligation,assessmentId,difference,
                (String)source.get("currency"),cleanReason);
            var limit=allocationLimit(tenant,line,differenceId,null);
            BigDecimal requested=amount==null?limit:amount;
            validateMoney(requested,"申诉金额");
            if(requested.signum()<=0)throw new IllegalArgumentException("本次可建案金额为 0，已有其他案件占用该差额");
            if(requested.compareTo(limit)>0)
                throw new IllegalArgumentException("建案金额超过剩余可分配差额（最多 "+limit.toPlainString()+" 元）");
            UUID id=UUID.randomUUID();
            db.update("""
                insert into dispute_case(id,status,version,space,case_source,currency,claim_amount,title,created_by,tracking_snapshot,updated_at)
                values(?, 'DRAFT',0,?, 'RELATION',?,?,?,?,?,now())
                """,id,tenant.tenant(),source.get("currency"),requested,cleanTitle,tenant.actor(),source.get("tracking_normalized"));
            db.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RESERVED')",
                UUID.randomUUID(),tenant.tenant(),id,differenceId,requested);
            event(tenant,"CASE_CREATED",id.toString(),Map.of("assessment",assessmentId.toString(),
                "difference",differenceId.toString(),"amount",requested.toPlainString(),"currency",source.get("currency")));
            return id;
        });
    }

    public Map<String,Object> update(TenantContext tenant,UUID id,long version,BigDecimal amount,String title,String reason){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        String cleanTitle=text(title,200,"请填写案件名称");
        return transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            requireRelation(row);
            if(!Set.of("DRAFT","RETURNED").contains(row.get("status")))
                throw new IllegalArgumentException("只有草稿或已退回的案件可以修改");
            requireVersion(row,version);
            var allocation=db.queryForMap("""
                select id,amount,difference_id from case_allocation
                where space=? and case_id=? and state<>'RELEASED' order by created_at limit 1
                """,tenant.tenant(),id);
            UUID differenceId=(UUID)allocation.get("difference_id");
            var difference=lockDifference(tenant,differenceId);
            var limit=allocationLimit(tenant,(UUID)difference.get("charge_line_id"),differenceId,(UUID)allocation.get("id"));
            BigDecimal requested=amount==null?bd(allocation.get("amount")):amount;
            validateMoney(requested,"申诉金额");
            if(requested.signum()<=0||requested.compareTo(limit)>0)
                throw new IllegalArgumentException("申诉金额须大于 0 且不超过剩余可分配差额（最多 "+limit.toPlainString()+" 元）");
            db.update("update dispute_case set claim_amount=?,title=?,version=version+1,updated_at=now() where space=? and id=? and version=?",
                requested,cleanTitle,tenant.tenant(),id,version);
            db.update("update case_allocation set amount=? where space=? and id=?",requested,tenant.tenant(),allocation.get("id"));
            if(reason!=null&&!reason.isBlank())db.update("update dispute_case set returned_reason=? where space=? and id=?",
                text(reason,400,"退回原因过长"),tenant.tenant(),id);
            event(tenant,"CASE_UPDATED",id.toString(),Map.of("amount",requested.toPlainString(),"version",version+1));
            return Map.of("id",id,"version",version+1);
        });
    }

    public void submit(TenantContext tenant,UUID id,long version){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            requireRelation(row);
            if(!Set.of("DRAFT","RETURNED").contains(row.get("status")))
                throw new IllegalArgumentException("只有草稿或已退回的案件可以送审");
            requireVersion(row,version);
            BigDecimal claim=bd(row.get("claim"));
            if(claim.signum()<=0)throw new IllegalArgumentException("申诉金额必须大于 0");
            BigDecimal allocated=bd(db.queryForObject("""
                select coalesce(sum(amount),0) from case_allocation
                where space=? and case_id=? and state<>'RELEASED'
                """,BigDecimal.class,tenant.tenant(),id));
            if(allocated.compareTo(claim)!=0)
                throw new IllegalArgumentException("案件分配金额与申诉金额不一致，请重新保存草稿");
            var lines=db.queryForList("""
                select d.charge_line_id from case_allocation a
                join confirmed_difference d on d.space=a.space and d.id=a.difference_id
                where a.space=? and a.case_id=? and a.state<>'RELEASED'
                """,UUID.class,tenant.tenant(),id);
            for(UUID line:lines)requireNoPendingAdjustment(tenant,line);
            changed(db.update("""
                update dispute_case set status='PENDING_REVIEW',submitted_by=?,submitted_at=now(),
                 returned_reason=null,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status=?
                """,tenant.actor(),tenant.tenant(),id,version,row.get("status")));
            event(tenant,"CASE_SUBMITTED",id.toString(),Map.of("version",version+1,"amount",claim.toPlainString()));
            return null;
        });
    }

    public void returnCase(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        String cleanReason=text(reason,400,"请填写退回原因");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"PENDING_REVIEW".equals(row.get("status")))throw new IllegalArgumentException("只有待复核案件可以退回");
            requireVersion(row,version);
            separate(tenant,row);
            changed(db.update("""
                update dispute_case set status='RETURNED',returned_reason=?,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='PENDING_REVIEW'
                """,cleanReason,tenant.tenant(),id,version));
            event(tenant,"CASE_RETURNED",id.toString(),Map.of("reason",cleanReason,"version",version+1));
            return null;
        });
    }

    public void approve(TenantContext tenant,UUID id,long version){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"PENDING_REVIEW".equals(row.get("status")))throw new IllegalArgumentException("只有待复核案件可以批准");
            requireVersion(row,version);
            separate(tenant,row);
            changed(db.update("""
                update dispute_case set status='APPROVED',approved_by=?,approved_at=now(),
                 version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='PENDING_REVIEW'
                """,tenant.actor(),tenant.tenant(),id,version));
            event(tenant,"CASE_APPROVED",id.toString(),Map.of("version",version+1));
            return null;
        });
    }

    public void reopenApproval(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        String cleanReason=text(reason,400,"请填写撤回批准原因");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            requireRelation(row);
            if(!"APPROVED".equals(row.get("status")))throw new IllegalArgumentException("只有已批准未登记案件可以撤回批准");
            requireVersion(row,version);
            changed(db.update("""
                update dispute_case set status='RETURNED',approved_by=null,approved_at=null,returned_reason=?,
                 version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='APPROVED'
                """,cleanReason,tenant.tenant(),id,version));
            event(tenant,"CASE_APPROVAL_WITHDRAWN",id.toString(),Map.of("reason",cleanReason,"version",version+1));
            return null;
        });
    }

    public void register(TenantContext tenant,UUID id,long version,String reference){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        String cleanReference=text(reference,160,"请填写登记凭据");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"APPROVED".equals(row.get("status")))throw new IllegalArgumentException("只有已批准案件可以登记");
            requireVersion(row,version);
            BigDecimal claim=bd(row.get("claim"));
            BigDecimal allocated=bd(db.queryForObject("""
                select coalesce(sum(amount),0) from case_allocation
                where space=? and case_id=? and state<>'RELEASED'
                """,BigDecimal.class,tenant.tenant(),id));
            if(claim.signum()>0&&allocated.compareTo(claim)!=0)
                throw new IllegalArgumentException("案件分配金额与申诉金额不一致，请退回重审");
            db.update("update case_allocation set state='REGISTERED' where space=? and case_id=? and state='RESERVED'",
                tenant.tenant(),id);
            changed(db.update("""
                update dispute_case set status='REGISTERED',registered_at=now(),registered_reference=?,
                 version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='APPROVED'
                """,cleanReference,tenant.tenant(),id,version));
            event(tenant,"CASE_REGISTERED",id.toString(),Map.of("reference",cleanReference,
                "externalDelivery","MANUAL","version",version+1));
            return null;
        });
    }

    public void cancel(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"LOGISTICS","REVIEWER","OWNER","ADMIN");
        String cleanReason=text(reason,400,"请填写取消原因");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!Set.of("DRAFT","RETURNED","APPROVED").contains(row.get("status")))
                throw new IllegalArgumentException("只有未登记案件可以取消");
            requireVersion(row,version);
            if(tenant.organization()&&"LOGISTICS".equals(tenant.organizationRole())
                &&!tenant.actor().equals(row.get("created_by")))
                throw new AccessDeniedException("企业经办只能取消自己创建的案件");
            db.update("update case_allocation set state='RELEASED' where space=? and case_id=? and state<>'RELEASED'",
                tenant.tenant(),id);
            changed(db.update("""
                update dispute_case set status='CANCELLED',returned_reason=?,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status=?
                """,cleanReason,tenant.tenant(),id,version,row.get("status")));
            event(tenant,"CASE_CANCELLED",id.toString(),Map.of("reason",cleanReason,"version",version+1));
            return null;
        });
    }

    public Map<String,Object> decision(TenantContext tenant,UUID id,String reference,BigDecimal accepted,String note){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        String cleanReference=text(reference,100,"请填写承运商回执编号");
        String cleanNote=text(note,400,"请填写回执说明");
        validateMoney(accepted,"认可金额");
        return transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            var prior=db.queryForList("select reference,accepted,rejected,reason from carrier_decision where space=? and case_id=?",
                tenant.tenant(),id);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(reference.equals(p.get("reference"))&&accepted.compareTo(bd(p.get("accepted")))==0&&note.equals(p.get("reason")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("已存在最终回执，不能改写");
            }
            if(!Set.of("REGISTERED","DISPUTE_SENT").contains(row.get("status")))
                throw new IllegalArgumentException("只有已登记案件可以记录最终回执");
            BigDecimal claim=bd(row.get("claim"));
            if(accepted.compareTo(claim)>0)throw new IllegalArgumentException("认可金额不能超过申诉金额");
            BigDecimal rejected=claim.subtract(accepted);
            db.update("""
                insert into carrier_decision(case_id,space,reference,accepted,rejected,reason,actor)
                values(?,?,?,?,?,?,?)
                """,id,tenant.tenant(),cleanReference,accepted,rejected,cleanNote,tenant.actor());
            changed(db.update("""
                update dispute_case set status='IN_PROGRESS',version=version+1,updated_at=now()
                where space=? and id=? and status in ('REGISTERED','DISPUTE_SENT')
                """,tenant.tenant(),id));
            event(tenant,"DECISION",id.toString(),Map.of("accepted",accepted.toPlainString(),
                "rejected",rejected.toPlainString(),"currency",row.get("currency")));
            return Map.of("ok",true);
        });
    }

    public Map<String,Object> payment(TenantContext tenant,UUID id,String reference,BigDecimal amount,String note){
        requireRole(tenant,"CASHIER","OWNER","ADMIN");
        String cleanReference=text(reference,100,"请填写到账流水号");
        String cleanNote=text(note,400,"请填写到账说明");
        validateMoney(amount,"到账金额");
        if(amount.signum()<=0)throw new IllegalArgumentException("到账金额必须大于 0");
        return transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"IN_PROGRESS".equals(row.get("status")))
                throw new IllegalArgumentException("只有处理中案件可以登记到账；已结案请先冲正重开");
            var decision=db.queryForList("select accepted from carrier_decision where space=? and case_id=?",
                tenant.tenant(),id);
            if(decision.isEmpty())throw new IllegalArgumentException("需先记录最终回执");
            BigDecimal accepted=bd(decision.getFirst().get("accepted"));
            var prior=db.queryForList("select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?",
                tenant.tenant(),reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&p.get("reversal_of")==null&&amount.compareTo(bd(p.get("amount")))==0&&note.equals(p.get("note")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            BigDecimal paid=paid(tenant,id);
            if(paid.add(amount).compareTo(accepted)>0)throw new IllegalArgumentException("本次到账超过认可金额的待核销余额");
            db.update("""
                insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note)
                values(?,?,?,?,?,null,?,?)
                """,UUID.randomUUID(),tenant.tenant(),id,cleanReference,amount,tenant.actor(),cleanNote);
            event(tenant,"REFUND",id.toString(),Map.of("reference",cleanReference,"amount",amount.toPlainString(),
                "currency",row.get("currency")));
            return Map.of("ok",true);
        });
    }

    public Map<String,Object> reverse(TenantContext tenant,UUID id,UUID entryId,String reference,BigDecimal amount,String note){
        requireRole(tenant,"CASHIER","OWNER","ADMIN");
        String cleanReference=text(reference,100,"请填写冲正流水号");
        String cleanNote=text(note,400,"请填写冲正原因");
        validateMoney(amount,"冲正金额");
        if(amount.signum()<=0)throw new IllegalArgumentException("冲正金额必须大于 0");
        return transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!Set.of("IN_PROGRESS","CLOSED").contains(row.get("status")))
                throw new IllegalArgumentException("只有处理中或已结案案件可以冲正");
            var prior=db.queryForList("select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?",
                tenant.tenant(),reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&entryId.equals(p.get("reversal_of"))&&amount.negate().compareTo(bd(p.get("amount")))==0
                    &&note.equals(p.get("note")))return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            var entry=db.queryForMap("select id,amount from refund_entry where space=? and case_id=? and id=? for update",
                tenant.tenant(),id,entryId);
            BigDecimal original=bd(entry.get("amount"));
            if(original.signum()<=0)throw new IllegalArgumentException("只能冲正正数到账流水");
            if(amount.compareTo(original)>0)throw new IllegalArgumentException("冲正金额不能超过原到账金额");
            int reversed=db.queryForObject("select count(*) from refund_entry where space=? and reversal_of=?",
                Integer.class,tenant.tenant(),entryId);
            if(reversed>0)throw new ConcurrentModificationException("该到账流水已经冲正");
            BigDecimal paid=paid(tenant,id);
            if(paid.subtract(amount).signum()<0)throw new IllegalArgumentException("冲正后净到账不能为负数");
            boolean reopen="CLOSED".equals(row.get("status"));
            db.update("""
                insert into refund_entry(id,space,case_id,reference,amount,reversal_of,actor,note)
                values(?,?,?,?,?,?,?,?)
                """,UUID.randomUUID(),tenant.tenant(),id,cleanReference,amount.negate(),entryId,tenant.actor(),cleanNote);
            if(reopen){
                changed(db.update("""
                    update dispute_case set status='IN_PROGRESS',reopened_at=now(),reopen_reason=?,
                     closed_at=null,close_reason=null,version=version+1,updated_at=now()
                    where space=? and id=? and status='CLOSED'
                    """,cleanNote,tenant.tenant(),id));
                event(tenant,"CASE_REOPENED",id.toString(),Map.of("reason",cleanNote,"reversal",entryId.toString()));
            }
            event(tenant,"REVERSAL",id.toString(),Map.of("entry",entryId.toString(),"reference",cleanReference,
                "amount",amount.negate().toPlainString()));
            return Map.of("ok",true,"reopened",reopen);
        });
    }

    public void close(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"IN_PROGRESS".equals(row.get("status")))throw new IllegalArgumentException("只有处理中案件可以结案");
            requireVersion(row,version);
            var decision=db.queryForList("select accepted from carrier_decision where space=? and case_id=?",
                tenant.tenant(),id);
            if(decision.isEmpty())throw new IllegalArgumentException("没有最终回执不能结案");
            BigDecimal accepted=bd(decision.getFirst().get("accepted"));
            BigDecimal paid=paid(tenant,id);
            if(paid.compareTo(accepted)!=0)throw new IllegalArgumentException("净到账与认可金额不一致，不能结案");
            String cleanReason=reason==null?"":reason.strip();
            if(cleanReason.length()>400)throw new IllegalArgumentException("结案说明不能超过 400 字");
            if(accepted.signum()==0&&cleanReason.isBlank())throw new IllegalArgumentException("全部驳回的案件请填写结案原因");
            changed(db.update("""
                update dispute_case set status='CLOSED',closed_at=now(),close_reason=?,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='IN_PROGRESS'
                """,cleanReason,tenant.tenant(),id,version));
            event(tenant,"CASE_CLOSED",id.toString(),Map.of("accepted",accepted.toPlainString(),"paid",paid.toPlainString(),
                "reason",cleanReason,"version",version+1));
            return null;
        });
    }

    /* ---------- helpers ---------- */

    private String caseSql(){
        return """
            select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
             c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
             c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
             coalesce(c.claim_amount,s.recoverable,0) as claim,
             coalesce(c.currency,s.currency) as currency,
             d.accepted,d.rejected,d.reference as decision_reference,
             coalesce(p.paid,0) as paid
            from dispute_case c
            left join shipment_result s on s.space=c.space and s.run_id=c.run_id and s.tracking_id=c.tracking_id
            left join carrier_decision d on d.space=c.space and d.case_id=c.id
            left join lateral (select sum(e.amount) as paid from refund_entry e
               where e.space=c.space and e.case_id=c.id) p on true
            """;
    }
    private static void decorate(Map<String,Object> row){
        BigDecimal claim=bd(row.get("claim"));
        BigDecimal paid=bd(row.get("paid"));
        row.put("claim",claim);
        row.put("paid",paid);
        BigDecimal target=row.get("accepted")==null?claim:bd(row.get("accepted"));
        row.put("remaining",target.subtract(paid));
        row.put("pendingReceipt",row.get("accepted")==null&&"REGISTERED".equals(row.get("status")));
        Object tracking=row.get("tracking_snapshot");
        row.put("tracking",tracking!=null?tracking:row.get("tracking_id"));
        if("DISPUTE_SENT".equals(row.get("status")))row.put("statusLabel","REGISTERED");
    }

    private Map<String,Object> lockCase(TenantContext tenant,UUID id){
        return db.queryForMap(caseSql()+" where c.space=? and c.id=? for update of c",tenant.tenant(),id);
    }
    private Map<String,Object> lockDifference(TenantContext tenant,UUID id){
        return db.queryForMap("select * from confirmed_difference where space=? and id=? for update",tenant.tenant(),id);
    }
    private void lockLine(TenantContext tenant,UUID line){
        db.queryForList("select id from charge_line where space=? and id=? for update",tenant.tenant(),line);
    }
    private UUID confirmedDifference(TenantContext tenant,UUID line,String obligation,UUID assessmentId,
            BigDecimal difference,String currency,String reason){
        var rows=db.queryForList("""
            select id,currency,confirmed_amount from confirmed_difference
            where space=? and charge_line_id=? and obligation_key=? for update
            """,tenant.tenant(),line,obligation);
        if(!rows.isEmpty()){
            var row=rows.getFirst();
            if(!Objects.equals(currency,row.get("currency")))throw new IllegalArgumentException("确认差额币种与当前收费不一致");
            return (UUID)row.get("id");
        }
        int other=db.queryForObject("select count(*) from confirmed_difference where space=? and charge_line_id=?",
            Integer.class,tenant.tenant(),line);
        if(other>0)throw new IllegalArgumentException("该收费已按其他异常类别确认差额，同一笔金额不能重复建案");
        UUID id=UUID.randomUUID();
        db.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version,reason,
             assessment_id,confirmed_by)
            values(?,?,?,?,?,?,0,?,?,?)
            """,id,tenant.tenant(),line,obligation,currency,difference,reason,assessmentId,tenant.actor());
        return id;
    }
    private BigDecimal allocationLimit(TenantContext tenant,UUID line,UUID differenceId,UUID exclude){
        var difference=db.queryForMap("select confirmed_amount from confirmed_difference where space=? and id=?",
            tenant.tenant(),differenceId);
        BigDecimal differenceUsed=bd(db.queryForObject("""
            select coalesce(sum(amount),0) from case_allocation
            where space=? and difference_id=? and state in ('RESERVED','REGISTERED') and (?::uuid is null or id<>?::uuid)
            """,BigDecimal.class,tenant.tenant(),differenceId,exclude,exclude));
        BigDecimal lineConfirmed=bd(db.queryForObject("""
            select coalesce(sum(confirmed_amount),0) from confirmed_difference where space=? and charge_line_id=?
            """,BigDecimal.class,tenant.tenant(),line));
        BigDecimal lineUsed=bd(db.queryForObject("""
            select coalesce(sum(ca.amount),0) from case_allocation ca
            join confirmed_difference d on d.space=ca.space and d.id=ca.difference_id
            where ca.space=? and d.charge_line_id=? and ca.state in ('RESERVED','REGISTERED')
             and (?::uuid is null or ca.id<>?::uuid)
            """,BigDecimal.class,tenant.tenant(),line,exclude,exclude));
        BigDecimal perDifference=bd(difference.get("confirmed_amount")).subtract(differenceUsed);
        BigDecimal perLine=lineConfirmed.subtract(lineUsed);
        return (perDifference.compareTo(perLine)<0?perDifference:perLine).max(BigDecimal.ZERO);
    }
    private void requireNoPendingAdjustment(TenantContext tenant,UUID line){
        int pending=db.queryForObject("""
            select count(*) from charge_adjustment a
            where a.space=? and a.state='PENDING' and (
              a.source_revision_id in (select id from charge_revision where space=? and charge_line_id=?)
              or a.target_revision_id in (select id from charge_revision where space=? and charge_line_id=?))
            """,Integer.class,tenant.tenant(),tenant.tenant(),line,tenant.tenant(),line);
        if(pending>0)throw new IllegalArgumentException("该收费存在未关联的补收/冲销，请先在复算页面处理");
    }
    private BigDecimal paid(TenantContext tenant,UUID id){
        return bd(db.queryForObject("select coalesce(sum(amount),0) from refund_entry where space=? and case_id=?",
            BigDecimal.class,tenant.tenant(),id));
    }
    private static void requireRelation(Map<String,Object> row){
        if(!"RELATION".equals(row.get("case_source")))throw new IllegalArgumentException("旧案件沿用原审批入口，仅可在本页记录回执、到账与结案");
    }
    private static void requireVersion(Map<String,Object> row,long version){
        if(((Number)row.get("version")).longValue()!=version)throw new ConcurrentModificationException("案件已更新，请刷新后重试");
    }
    private static void changed(int rows){
        if(rows!=1)throw new ConcurrentModificationException("案件状态已变化，请刷新后重试");
    }
    private static void separate(TenantContext tenant,Map<String,Object> row){
        if(!tenant.organization())return;
        if(tenant.actor().equals(row.get("created_by"))||tenant.actor().equals(row.get("submitted_by")))
            throw new IllegalArgumentException("企业案件须由另一人复核，不能批准或退回自己经办的材料");
    }
    public String role(TenantContext tenant){
        return tenant.organization()?tenant.organizationRole()
            :db.queryForObject("select role from app_user where username=? and enabled",String.class,tenant.actor());
    }
    private void requireRole(TenantContext tenant,String... roles){
        if(!Arrays.asList(roles).contains(role(tenant)))
            throw new AccessDeniedException("当前空间角色无权执行此操作");
    }
    private static String text(String value,int max,String message){
        if(value==null||value.isBlank())throw new IllegalArgumentException(message);
        String clean=value.strip();
        if(clean.length()>max)throw new IllegalArgumentException(message+"（最多 "+max+" 字）");
        return clean;
    }
    private static void validateMoney(BigDecimal value,String label){
        if(value==null)throw new IllegalArgumentException("请填写"+label);
        if(value.signum()<0)throw new IllegalArgumentException(label+"不能为负");
        if(value.scale()>2)throw new IllegalArgumentException(label+"最多两位小数");
        if(value.precision()>18)throw new IllegalArgumentException(label+"过大");
    }
    private static BigDecimal bd(Object value){
        if(value==null)return BigDecimal.ZERO.setScale(2);
        return value instanceof BigDecimal decimal?decimal:new BigDecimal(value.toString());
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        db.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id,write(detail),tenant.tenant());
    }
}
