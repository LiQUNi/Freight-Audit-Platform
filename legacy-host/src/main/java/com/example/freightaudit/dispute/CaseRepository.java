package com.example.freightaudit.dispute;

import static com.example.freightaudit.Json.write;
import com.example.freightaudit.dispute.mapper.CaseQueryMapper;
import com.example.freightaudit.dispute.mapper.CaseWriteMapper;
import com.example.freightaudit.security.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;

/**
 * D04 case lifecycle on the stable charge identity. Status changes, allocation,
 * receipts and refund entries share one transaction and one case row lock.
 */
@Repository
public class CaseRepository {
    private final TenantTransactions transactions;
    private final CaseQueryMapper queries;
    private final CaseWriteMapper writes;
    public CaseRepository(TenantTransactions transactions,CaseQueryMapper queries,CaseWriteMapper writes){
        this.transactions=transactions;this.queries=queries;this.writes=writes;
    }
    private static <T> T required(List<T> rows){
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        return rows.getFirst();
    }
    private static Map<String,Object> one(List<Map<String,Object>> rows){return required(rows);}

    /** Read model from MyBatis; the write paths below stay on Spring JDBC. */
    public List<Map<String,Object>> cases(TenantContext tenant){
        return transactions.read(tenant,()->queries.cases(tenant.tenant()).stream().map(CaseRows::listItem).toList());
    }

    public List<Map<String,Object>> eligible(TenantContext tenant,UUID input){
        return eligible(tenant,input,0,200);
    }

    public List<Map<String,Object>> eligible(TenantContext tenant,UUID input,int offset,int limit){
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
        return transactions.read(tenant,()->{
            var run=writes.caseWriteEligibleRuns(tenant.tenant(),input);
            if(run.isEmpty())return List.of();
            var rows=writes.caseWriteEligible(tenant.tenant(),run.getFirst(),input,limit,offset);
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

    /** Count and page share one repeatable-read snapshot and one predicate fragment. */
    public Map<String,Object> search(TenantContext tenant,CaseSearchQuery filter){
        return transactions.readSnapshot(tenant,()->{
            long total=queries.countCases(tenant.tenant(),filter);
            var items=queries.searchCases(tenant.tenant(),filter).stream().map(CaseRows::listItem).toList();
            var out=new LinkedHashMap<String,Object>();
            out.put("items",items);
            out.put("total",total);
            out.put("offset",filter.offset());
            out.put("limit",filter.limit());
            return out;
        });
    }

    /** Fixed three queries (record, allocations, entries); unknown id keeps the old 404 body. */
    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var row=queries.detail(tenant.tenant(),id);
            if(row==null)throw new EmptyResultDataAccessException("记录不存在",1);
            return CaseRows.detail(row,queries.allocations(tenant.tenant(),id),queries.entries(tenant.tenant(),id));
        });
    }

    public UUID create(TenantContext tenant,UUID assessmentId,BigDecimal amount,String title,String reason){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        String cleanTitle=text(title,200,"请填写案件名称");
        String cleanReason=text(reason,400,"请填写建案依据");
        return transactions.write(tenant,()->{
            var source=one(writes.caseWriteSource(tenant.tenant(),assessmentId));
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
            writes.caseWriteInsertCase(id,tenant.tenant(),(String)source.get("currency"),requested,cleanTitle,
                tenant.actor(),source.get("tracking_normalized")==null?null:source.get("tracking_normalized").toString());
            writes.caseWriteInsertAllocation(UUID.randomUUID(),tenant.tenant(),id,differenceId,requested);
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
            var allocation=one(writes.caseWriteAllocationForUpdate(tenant.tenant(),id));
            UUID differenceId=(UUID)allocation.get("difference_id");
            var difference=lockDifference(tenant,differenceId);
            var limit=allocationLimit(tenant,(UUID)difference.get("charge_line_id"),differenceId,(UUID)allocation.get("id"));
            BigDecimal requested=amount==null?bd(allocation.get("amount")):amount;
            validateMoney(requested,"申诉金额");
            if(requested.signum()<=0||requested.compareTo(limit)>0)
                throw new IllegalArgumentException("申诉金额须大于 0 且不超过剩余可分配差额（最多 "+limit.toPlainString()+" 元）");
            writes.caseWriteUpdateCaseAmountTitle(requested,cleanTitle,tenant.tenant(),id,version);
            writes.caseWriteUpdateAllocationAmount(requested,tenant.tenant(),(UUID)allocation.get("id"));
            if(reason!=null&&!reason.isBlank())writes.caseWriteUpdateReturnedReason(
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
            BigDecimal allocated=required(writes.caseWriteAllocatedSum(tenant.tenant(),id));
            if(allocated.compareTo(claim)!=0)
                throw new IllegalArgumentException("案件分配金额与申诉金额不一致，请重新保存草稿");
            var lines=writes.caseWriteCaseLines(tenant.tenant(),id);
            for(UUID line:lines)requireNoPendingAdjustment(tenant,line);
            changed(writes.caseWriteSubmit(tenant.actor(),tenant.tenant(),id,version,(String)row.get("status")));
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
            changed(writes.caseWriteReturn(cleanReason,tenant.tenant(),id,version));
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
            changed(writes.caseWriteApprove(tenant.actor(),tenant.tenant(),id,version));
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
            changed(writes.caseWriteWithdraw(cleanReason,tenant.tenant(),id,version));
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
            BigDecimal allocated=required(writes.caseWriteAllocatedSum(tenant.tenant(),id));
            if(claim.signum()>0&&allocated.compareTo(claim)!=0)
                throw new IllegalArgumentException("案件分配金额与申诉金额不一致，请退回重审");
            writes.caseWriteRegisterAllocations(tenant.tenant(),id);
            changed(writes.caseWriteRegister(cleanReference,tenant.tenant(),id,version));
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
            writes.caseWriteReleaseAllocations(tenant.tenant(),id);
            changed(writes.caseWriteCancel(cleanReason,tenant.tenant(),id,version,(String)row.get("status")));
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
            var prior=writes.caseWritePriorDecision(tenant.tenant(),id);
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
            writes.caseWriteInsertDecision(id,tenant.tenant(),cleanReference,accepted,rejected,cleanNote,tenant.actor());
            changed(writes.caseWriteDecisionInProgress(tenant.tenant(),id));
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
            var decision=writes.caseWriteLatestDecision(tenant.tenant(),id);
            if(decision.isEmpty())throw new IllegalArgumentException("需先记录最终回执");
            BigDecimal accepted=bd(decision.getFirst().get("accepted"));
            var prior=writes.caseWritePriorRefund(tenant.tenant(),reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&p.get("reversal_of")==null&&amount.compareTo(bd(p.get("amount")))==0&&note.equals(p.get("note")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            BigDecimal paid=paid(tenant,id);
            if(paid.add(amount).compareTo(accepted)>0)throw new IllegalArgumentException("本次到账超过认可金额的待核销余额");
            writes.caseWriteInsertRefund(UUID.randomUUID(),tenant.tenant(),id,cleanReference,amount,tenant.actor(),cleanNote);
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
            var prior=writes.caseWritePriorRefund(tenant.tenant(),reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&entryId.equals(p.get("reversal_of"))&&amount.negate().compareTo(bd(p.get("amount")))==0
                    &&note.equals(p.get("note")))return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            var entry=one(writes.caseWriteLockRefund(tenant.tenant(),id,entryId));
            BigDecimal original=bd(entry.get("amount"));
            if(original.signum()<=0)throw new IllegalArgumentException("只能冲正正数到账流水");
            if(amount.compareTo(original)>0)throw new IllegalArgumentException("冲正金额不能超过原到账金额");
            int reversed=writes.caseWriteReversalCount(tenant.tenant(),entryId);
            if(reversed>0)throw new ConcurrentModificationException("该到账流水已经冲正");
            BigDecimal paid=paid(tenant,id);
            if(paid.subtract(amount).signum()<0)throw new IllegalArgumentException("冲正后净到账不能为负数");
            boolean reopen="CLOSED".equals(row.get("status"));
            writes.caseWriteInsertReversal(UUID.randomUUID(),tenant.tenant(),id,cleanReference,amount.negate(),entryId,tenant.actor(),cleanNote);
            if(reopen){
                changed(writes.caseWriteReopen(cleanNote,tenant.tenant(),id));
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
            var decision=writes.caseWriteLatestDecision(tenant.tenant(),id);
            if(decision.isEmpty())throw new IllegalArgumentException("没有最终回执不能结案");
            BigDecimal accepted=bd(decision.getFirst().get("accepted"));
            BigDecimal paid=paid(tenant,id);
            if(paid.compareTo(accepted)!=0)throw new IllegalArgumentException("净到账与认可金额不一致，不能结案");
            String cleanReason=reason==null?"":reason.strip();
            if(cleanReason.length()>400)throw new IllegalArgumentException("结案说明不能超过 400 字");
            if(accepted.signum()==0&&cleanReason.isBlank())throw new IllegalArgumentException("全部驳回的案件请填写结案原因");
            changed(writes.caseWriteClose(cleanReason,tenant.tenant(),id,version));
            event(tenant,"CASE_CLOSED",id.toString(),Map.of("accepted",accepted.toPlainString(),"paid",paid.toPlainString(),
                "reason",cleanReason,"version",version+1));
            return null;
        });
    }

    /* ---------- helpers ---------- */

    private Map<String,Object> lockCase(TenantContext tenant,UUID id){
        return one(writes.caseWriteLockCase(tenant.tenant(),id));
    }
    private Map<String,Object> lockDifference(TenantContext tenant,UUID id){
        return one(writes.caseWriteLockDifference(tenant.tenant(),id));
    }
    private void lockLine(TenantContext tenant,UUID line){
        writes.caseWriteLockLine(tenant.tenant(),line);
    }
    private UUID confirmedDifference(TenantContext tenant,UUID line,String obligation,UUID assessmentId,
            BigDecimal difference,String currency,String reason){
        var rows=writes.caseWriteConfirmedDifferences(tenant.tenant(),line,obligation);
        if(!rows.isEmpty()){
            var row=rows.getFirst();
            if(!Objects.equals(currency,row.get("currency")))throw new IllegalArgumentException("确认差额币种与当前收费不一致");
            return (UUID)row.get("id");
        }
        int other=writes.caseWriteConfirmedCount(tenant.tenant(),line);
        if(other>0)throw new IllegalArgumentException("该收费已按其他异常类别确认差额，同一笔金额不能重复建案");
        UUID id=UUID.randomUUID();
        writes.caseWriteInsertConfirmedDifference(id,tenant.tenant(),line,obligation,currency,difference,reason,
            assessmentId,tenant.actor());
        return id;
    }
    private BigDecimal allocationLimit(TenantContext tenant,UUID line,UUID differenceId,UUID exclude){
        var difference=one(writes.caseWriteConfirmedAmount(tenant.tenant(),differenceId));
        BigDecimal differenceUsed=required(writes.caseWriteDifferenceUsed(tenant.tenant(),differenceId,exclude));
        BigDecimal lineConfirmed=required(writes.caseWriteLineConfirmed(tenant.tenant(),line));
        BigDecimal lineUsed=required(writes.caseWriteLineUsed(tenant.tenant(),line,exclude));
        BigDecimal perDifference=bd(difference.get("confirmed_amount")).subtract(differenceUsed);
        BigDecimal perLine=lineConfirmed.subtract(lineUsed);
        return (perDifference.compareTo(perLine)<0?perDifference:perLine).max(BigDecimal.ZERO);
    }
    private void requireNoPendingAdjustment(TenantContext tenant,UUID line){
        int pending=writes.caseWritePendingAdjustments(tenant.tenant(),line);
        if(pending>0)throw new IllegalArgumentException("该收费存在未关联的补收/冲销，请先在复算页面处理");
    }
    private BigDecimal paid(TenantContext tenant,UUID id){
        return required(writes.caseWritePaid(tenant.tenant(),id));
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
        if(tenant.organization())return tenant.organizationRole();
        if(tenant.platformRole()==null)throw new AccessDeniedException("当前账号的平台角色未通过 identity 复核");
        return tenant.platformRole();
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
        writes.caseWriteInsertEvent(tenant.actor(),action,id,write(detail),tenant.tenant());
    }
}
