package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.auditremote.AuditAuthorityClient;
import com.example.freightaudit.dispute.security.AccessDeniedException;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * V3-05-B 关系案件生命周期：金额、占用、状态、回执、到账与本地事件同一事务提交。
 * 来源事实只经由 audit 的只读快照与 FIN 准入取得，本库不 JOIN audit 表；
 * 准入绑定与释放不靠消息最终一致掩盖重复索赔：失败留 PENDING_BIND/RELEASE_PENDING 由后台显式重试。
 */
@Repository
public class CaseRepository {
    private final JdbcTemplate db;
    private final TenantTransactions transactions;
    private final AuditAuthorityClient audit;
    private final ClaimBindingRepository bindings;
    public CaseRepository(JdbcTemplate db,TenantTransactions transactions,AuditAuthorityClient audit,
            ClaimBindingRepository bindings){
        this.db=db;this.transactions=transactions;this.audit=audit;this.bindings=bindings;
    }

    /* ---------- 读模型 ---------- */

    private static final String CASE_SQL="""
        select c.id,c.status,c.case_source,c.version,c.updated_at,c.title,c.created_by,c.submitted_by,
         c.returned_reason,c.approved_by,c.approved_at,c.registered_at,c.registered_reference,
         c.closed_at,c.close_reason,c.reopened_at,c.reopen_reason,c.tracking_snapshot,c.tracking_id,c.run_id,
         c.origin,c.space,c.draft is not null as drafted,
         coalesce(c.claim_amount,c.requested_amount,0) as claim,
         coalesce(c.currency,c.requested_currency) as currency,
         d.accepted,d.rejected,d.reference as decision_reference,
         coalesce(p.paid,0) as paid
        from dispute_case c
        left join carrier_decision d on d.space=c.space and d.case_id=c.id
        left join lateral (select sum(e.amount) as paid from refund_entry e
           where e.space=c.space and e.case_id=c.id) p on true
        """;

    public List<Map<String,Object>> cases(TenantContext tenant){
        return transactions.read(tenant,()->db.queryForList(CASE_SQL+" where c.space=? order by c.updated_at desc",
            tenant.tenant()).stream().map(this::listItem).toList());
    }

    /** 计数与分页共用同一谓词片段；快照隔离保证 total 与 items 一致。 */
    public Map<String,Object> search(TenantContext tenant,CaseSearchQuery filter){
        return transactions.readSnapshot(tenant,()->{
            var args=new ArrayList<Object>();
            args.add(tenant.tenant());
            String where=filterSql(filter,args);
            Long total=db.queryForObject("select count(*) from dispute_case c where c.space=?"+where,Long.class,args.toArray());
            var pageArgs=new ArrayList<>(args);
            pageArgs.add(filter.limit());pageArgs.add(filter.offset());
            var items=db.queryForList(CASE_SQL+" where c.space=?"+where+" order by c.updated_at desc,c.id desc limit ? offset ?",
                pageArgs.toArray()).stream().map(this::listItem).toList();
            var out=new LinkedHashMap<String,Object>();
            out.put("items",items);
            out.put("total",total==null?0L:total);
            out.put("offset",filter.offset());
            out.put("limit",filter.limit());
            return out;
        });
    }

    public Map<String,Object> detail(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=db.queryForList(CASE_SQL+" where c.space=? and c.id=?",tenant.tenant(),id);
            if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
            var allocations=db.queryForList("""
                select a.id,a.amount,a.state,d.id as difference_id,d.obligation_key,d.confirmed_amount,d.reason,
                 d.charge_line_id,d.external_line_id,d.statement_number,d.fee_code,d.original_amount,
                 d.charge_revision_no as revision,d.tracking_normalized
                from case_allocation a
                join confirmed_difference d on d.space=a.space and d.id=a.difference_id
                where a.space=? and a.case_id=? order by a.created_at
                """,tenant.tenant(),id);
            var entries=db.queryForList("""
                select e.id,e.reference,e.amount,e.reversal_of,e.actor,e.note,e.created_at,
                 exists(select 1 from refund_entry b where b.space=e.space and b.reversal_of=e.id) as reversed
                from refund_entry e where e.space=? and e.case_id=? order by e.created_at,e.id
                """,tenant.tenant(),id);
            var detail=CaseRows.detail(rows.getFirst(),allocations,entries);
            detail.put("actions",actions(tenant,rows.getFirst()));
            return detail;
        });
    }

    /**
     * 可建案分页：audit 提供评估/收费/交运事实，本地算额度（差额已用与该收费行已用双口径）。
     * audit 不可达→503；不返回陈旧额度。
     */
    public List<Map<String,Object>> eligible(TenantContext tenant,UUID input,int offset,int limit){
        if(input==null)throw DisputeApiException.validation("请选择复算记录");
        if(offset<0||limit<1||limit>200)throw DisputeApiException.validation("分页范围无效");
        var page=audit.eligibilityPage(tenant,input,offset,limit);
        var rows=page.path("rows");
        if(!rows.isArray()||rows.isEmpty())return List.of();
        return transactions.read(tenant,()->annotate(tenant,rows));
    }

    private List<Map<String,Object>> annotate(TenantContext tenant,JsonNode rows){
        var lineIds=new ArrayList<UUID>();
        for(var row:rows)lineIds.add(uuid(row,"chargeLineId"));
        String marks=String.join(",",Collections.nCopies(lineIds.size(),"?"));
        var args=new ArrayList<Object>();args.add(tenant.tenant());args.addAll(lineIds);
        var differences=db.queryForList("""
            select id,charge_line_id,obligation_key,confirmed_amount from confirmed_difference
            where space=? and charge_line_id in ("""+marks+")",args.toArray());
        var differenceByKey=new HashMap<String,Map<String,Object>>();
        var differenceIds=new ArrayList<UUID>();
        for(var row:differences){
            differenceByKey.put(row.get("charge_line_id")+"|"+row.get("obligation_key"),row);
            differenceIds.add((UUID)row.get("id"));
        }
        var usedByDifference=new HashMap<UUID,BigDecimal>();
        if(!differenceIds.isEmpty()){
            var usedArgs=new ArrayList<Object>();usedArgs.add(tenant.tenant());usedArgs.addAll(differenceIds);
            db.queryForList("""
                select difference_id,sum(amount) as used from case_allocation
                where space=? and state in ('RESERVED','REGISTERED') and difference_id in ("""
                +String.join(",",Collections.nCopies(differenceIds.size(),"?"))+") group by difference_id",
                usedArgs.toArray()).forEach(row->usedByDifference.put((UUID)row.get("difference_id"),
                    CaseRows.bd(row.get("used"))));
        }
        var lineConfirmed=new HashMap<UUID,BigDecimal>();
        db.queryForList("""
            select charge_line_id,sum(confirmed_amount) as confirmed from confirmed_difference
            where space=? and charge_line_id in ("""+marks+") group by charge_line_id",args.toArray())
            .forEach(row->lineConfirmed.put((UUID)row.get("charge_line_id"),CaseRows.bd(row.get("confirmed"))));
        var lineUsed=new HashMap<UUID,BigDecimal>();
        db.queryForList("""
            select d.charge_line_id,sum(a.amount) as used from case_allocation a
            join confirmed_difference d on d.space=a.space and d.id=a.difference_id
            where a.space=? and a.state in ('RESERVED','REGISTERED')
             and d.charge_line_id in ("""+marks+") group by d.charge_line_id",args.toArray())
            .forEach(row->lineUsed.put((UUID)row.get("charge_line_id"),CaseRows.bd(row.get("used"))));

        var out=new ArrayList<Map<String,Object>>();
        for(var row:rows){
            UUID line=uuid(row,"chargeLineId");
            String obligation=row.path("obligationKey").asText("DUPLICATE");
            var difference=differenceByKey.get(line+"|"+obligation);
            UUID differenceId=difference==null?null:(UUID)difference.get("id");
            BigDecimal differenceAmount=row.hasNonNull("difference")?new BigDecimal(row.path("difference").asText()):BigDecimal.ZERO;
            BigDecimal confirmed=difference==null?differenceAmount:CaseRows.bd(difference.get("confirmed_amount"));
            BigDecimal used=differenceId==null?BigDecimal.ZERO:usedByDifference.getOrDefault(differenceId,BigDecimal.ZERO);
            BigDecimal available=confirmed.subtract(used);
            BigDecimal lineConfirmedTotal=lineConfirmed.getOrDefault(line,BigDecimal.ZERO);
            BigDecimal lineAvailable=lineConfirmedTotal.subtract(lineUsed.getOrDefault(line,BigDecimal.ZERO));
            if(differenceId==null){
                // 尚未确认时以本行差额为准；同一收费已按其他类别确认则不得再建案。
                available=lineConfirmedTotal.signum()>0?BigDecimal.ZERO:available;
            }else if(lineAvailable.compareTo(available)<0)available=lineAvailable;
            var item=new LinkedHashMap<String,Object>();
            item.put("id",uuid(row,"assessmentId"));
            item.put("difference",differenceAmount);
            item.put("currency",row.path("currency").asText(""));
            item.put("charge_revision_id",uuid(row,"chargeRevisionId"));
            item.put("expected_charge_id","DUPLICATE".equals(obligation)?null:uuidOrNull(row,"expectedChargeId"));
            item.put("fee_code",row.path("feeCode").asText(""));
            item.put("original_amount",row.hasNonNull("originalAmount")?new BigDecimal(row.path("originalAmount").asText()):null);
            item.put("original_tracking",row.path("originalTracking").asText(""));
            item.put("shipment_id",uuidOrNull(row,"shipmentId"));
            item.put("tracking_normalized",row.path("trackingNormalized").asText(""));
            item.put("difference_id",differenceId);
            item.put("charge_line_id",line);
            item.put("external_line_id",row.path("externalLineId").asText(""));
            item.put("statement_number",row.path("statementNumber").asText(""));
            item.put("confirmed_amount",confirmed);
            item.put("used",used);
            item.put("line_confirmed",lineConfirmedTotal);
            item.put("line_used",lineUsed.getOrDefault(line,BigDecimal.ZERO));
            item.put("available",available.max(BigDecimal.ZERO));
            out.add(item);
        }
        return out;
    }

    private Map<String,Object> listItem(Map<String,Object> row){
        var item=CaseRows.listItem(row);
        item.put("allocations",db.queryForObject("""
            select count(*) from case_allocation a where a.space=? and a.case_id=? and a.state!='RELEASED'
            """,Long.class,row.get("space"),row.get("id")));
        return item;
    }

    /* ---------- 建案（FIN 准入时序） ---------- */

    /**
     * 建案：audit 快照 → acquire（锁收费行/源版本）→ 本地同事务（差额/占用/案件/绑定/事件）→ bind。
     * 同一 attemptKey 重发返回同一案件；绑定 503 留 PENDING_BIND 后台重试，业务拒绝则补偿取消。
     */
    public Map<String,Object> create(TenantContext tenant,UUID assessmentId,BigDecimal amount,String title,
            String reason,String attemptKey){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        String cleanTitle=text(title,200,"请填写案件名称");
        String cleanReason=text(reason,400,"请填写建案依据");
        var source=audit.assessmentSnapshot(tenant,assessmentId);
        UUID line=uuid(source,"chargeLineId");
        String obligation=source.path("obligationKey").asText("DUPLICATE");
        String attempt=attemptKey==null||attemptKey.isBlank()?"a:"+assessmentId:text(attemptKey,120,"建案请求标识无效");
        var prior=bindings.byAttempt(tenant,attempt);
        if(prior!=null&&!"CANCELLED".equals(status(tenant,prior.caseId()))){
            var out=new LinkedHashMap<String,Object>();
            out.put("id",prior.caseId());
            out.put("existing",true);
            out.put("binding",prior.state());
            return out;
        }
        if(prior!=null)attempt="a:"+assessmentId+":"+UUID.randomUUID();
        String claimKey=ClaimBindingRepository.claimKey(tenant.tenant(),line.toString(),obligation,attempt);

        var request=new LinkedHashMap<String,Object>();
        request.put("claimKey",claimKey);
        request.put("chargeLineId",line.toString());
        request.put("obligationKey",obligation);
        request.put("assessmentId",assessmentId.toString());
        request.put("publishedRunId",source.path("runId").asText(""));
        request.put("currency",source.path("currency").asText(""));
        request.put("difference",source.path("difference").asText("0.00"));
        request.put("expectedSourceVersion",source.path("sourceVersion").asLong());
        var acquired=audit.acquire(tenant,request);
        String guardState=acquired.path("state").asText("");
        if(!"ACTIVE".equals(guardState)&&!"BOUND".equals(guardState))
            throw DisputeApiException.held("该收费义务已有生效中的索赔准入（state="+guardState+"）");
        long guardVersion=acquired.path("sourceVersion").asLong();
        long expectedVersion=source.path("sourceVersion").asLong();
        if(guardVersion!=expectedVersion)throw DisputeApiException.stale("来源收费行版本已变化，请刷新后重试");
        String guardToken=acquired.path("guardToken").asText("");

        BigDecimal difference=new BigDecimal(source.path("difference").asText("0"));
        String currency=source.path("currency").asText("");
        String snapshotHash=snapshotHash(source);
        String attemptKeyFinal=attempt;
        var ids=transactions.write(tenant,()->{
            UUID differenceId=confirmedDifference(tenant,line,obligation,assessmentId,difference,currency,
                cleanReason,source,snapshotHash);
            var limit=allocationLimit(tenant,line,differenceId,null);
            BigDecimal requested=amount==null?limit:amount;
            validateMoney(requested,"申诉金额");
            if(requested.signum()<=0)
                throw new IllegalArgumentException("本次可建案金额为 0，已有其他案件占用该差额");
            if(requested.compareTo(limit)>0)
                throw new IllegalArgumentException("建案金额超过剩余可分配差额（最多 "+limit.toPlainString()+" 元）");
            UUID id=UUID.randomUUID(),allocation=UUID.randomUUID();
            db.update("""
                insert into dispute_case(id,status,version,space,case_source,currency,claim_amount,title,created_by,
                 tracking_snapshot,updated_at,evidence_digest,origin)
                values(?, 'DRAFT',0,?, 'RELATION',?,?,?,?,?,now(),?, 'RUNTIME')
                """,id,tenant.tenant(),currency,requested,cleanTitle,tenant.actor(),
                source.path("trackingNormalized").asText(""),snapshotHash);
            db.update("insert into case_allocation(id,space,case_id,difference_id,amount,state) values(?,?,?,?,?,'RESERVED')",
                allocation,tenant.tenant(),id,differenceId,requested);
            bindings.insert(tenant,claimKey,attemptKeyFinal,id,allocation,guardVersion,guardToken);
            event(tenant,"CASE_CREATED",id.toString(),Map.of("assessment",assessmentId.toString(),
                "difference",differenceId.toString(),"amount",requested.toPlainString(),"currency",currency,
                "claimKey",claimKey));
            return Map.of("case",id,"allocation",allocation);
        });
        UUID caseId=(UUID)ids.get("case"),allocationId=(UUID)ids.get("allocation");
        try{
            audit.bind(tenant,claimKey,caseId,allocationId);
            bindings.markBound(tenant,claimKey);
        }catch(DisputeApiException failure){
            if(failure.status()>=500){
                var out=new LinkedHashMap<String,Object>();
                out.put("id",caseId);
                out.put("binding","PENDING_BIND");
                out.put("message","案件已建立，准入绑定待 audit 恢复后自动重试");
                return out;
            }
            compensateBindFailure(tenant,caseId,claimKey,"准入绑定失败："+failure.getMessage());
            throw failure;
        }
        var out=new LinkedHashMap<String,Object>();
        out.put("id",caseId);
        out.put("binding","BOUND");
        return out;
    }

    private void compensateBindFailure(TenantContext tenant,UUID caseId,String claimKey,String reason){
        transactions.write(tenant,()->{
            db.update("""
                update dispute_case set status='CANCELLED',returned_reason=?,version=version+1,updated_at=now()
                where space=? and id=? and status='DRAFT'
                """,reason,tenant.tenant(),caseId);
            db.update("update case_allocation set state='RELEASED' where space=? and case_id=? and state='RESERVED'",
                tenant.tenant(),caseId);
            bindings.markReleasePending(tenant,claimKey,"建案绑定失败，释放准入");
            event(tenant,"CASE_CANCELLED",caseId.toString(),Map.of("reason",reason,"compensation",true));
            return null;
        });
        releaseQuietly(tenant,claimKey,"建案绑定失败，释放准入");
    }

    /* ---------- 状态机 ---------- */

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
            BigDecimal requested=amount==null?CaseRows.bd(allocation.get("amount")):amount;
            validateMoney(requested,"申诉金额");
            if(requested.signum()<=0||requested.compareTo(limit)>0)
                throw new IllegalArgumentException("申诉金额须大于 0 且不超过剩余可分配差额（最多 "+limit.toPlainString()+" 元）");
            db.update("update dispute_case set claim_amount=?,title=?,version=version+1,updated_at=now() where space=? and id=? and version=?",
                requested,cleanTitle,tenant.tenant(),id,version);
            db.update("update case_allocation set amount=? where space=? and id=?",requested,tenant.tenant(),allocation.get("id"));
            if(reason!=null&&!reason.isBlank())
                db.update("update dispute_case set returned_reason=? where space=? and id=?",
                    text(reason,400,"退回原因过长"),tenant.tenant(),id);
            event(tenant,"CASE_UPDATED",id.toString(),Map.of("amount",requested.toPlainString(),"version",version+1));
            return Map.of("id",id,"version",version+1);
        });
    }

    /** 送审：重新复核准入仍为 BOUND 且源版本未变；audit 不可达→503，不送审。 */
    public void submit(TenantContext tenant,UUID id,long version){
        requireRole(tenant,"LOGISTICS","OWNER","ADMIN");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            requireRelation(row);
            if(!Set.of("DRAFT","RETURNED").contains(row.get("status")))
                throw new IllegalArgumentException("只有草稿或已退回的案件可以送审");
            requireVersion(row,version);
            BigDecimal claim=CaseRows.bd(row.get("claim"));
            if(claim.signum()<=0)throw new IllegalArgumentException("申诉金额必须大于 0");
            BigDecimal allocated=CaseRows.bd(db.queryForObject("""
                select coalesce(sum(amount),0) from case_allocation
                where space=? and case_id=? and state<>'RELEASED'
                """,BigDecimal.class,tenant.tenant(),id));
            if(allocated.compareTo(claim)!=0)
                throw new IllegalArgumentException("案件分配金额与申诉金额不一致，请重新保存草稿");
            if(!"MIGRATED".equals(row.get("origin")))requireAdmission(tenant,id);
            changed(db.update("""
                update dispute_case set status='PENDING_REVIEW',submitted_by=?,submitted_at=now(),
                 returned_reason=null,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status=?
                """,tenant.actor(),tenant.tenant(),id,version,row.get("status")));
            event(tenant,"CASE_SUBMITTED",id.toString(),Map.of("version",version+1,"amount",claim.toPlainString()));
            return null;
        });
    }

    /** 迁移前的 RELATION 案件没有本地 claim_binding，沿用原审批语义；运行期案件必须 BOUND。 */
    private void requireAdmission(TenantContext tenant,UUID caseId){
        var rows=db.queryForList("""
            select claim_key,source_version from claim_binding
            where space=? and case_id=? and state<>'RELEASED' order by created_at
            """,tenant.tenant(),caseId);
        if(rows.isEmpty())throw DisputeApiException.conflict("缺少索赔准入绑定，请取消后重新建案");
        for(var row:rows){
            var guard=audit.query(tenant,String.valueOf(row.get("claim_key")));
            String state=guard.path("state").asText("");
            if(!"BOUND".equals(state))
                throw DisputeApiException.conflict("索赔准入已释放或过期（state="+state+"），请取消后重新建案");
            if(guard.path("sourceVersion").asLong()!=((Number)row.get("source_version")).longValue())
                throw DisputeApiException.stale("来源收费行已变化，请取消后按最新差额重新建案");
        }
    }

    public void returnCase(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"REVIEWER","OWNER","ADMIN");
        String cleanReason=text(reason,400,"请填写退回原因");
        transactions.write(tenant,()->{
            var row=lockCase(tenant,id);
            if(!"PENDING_REVIEW".equals(row.get("status")))
                throw new IllegalArgumentException("只有待复核案件可以退回");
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
            if(!"PENDING_REVIEW".equals(row.get("status")))
                throw new IllegalArgumentException("只有待复核案件可以批准");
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
            if(!"APPROVED".equals(row.get("status")))
                throw new IllegalArgumentException("只有已批准未登记案件可以撤回批准");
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
            if(!"APPROVED".equals(row.get("status")))
                throw new IllegalArgumentException("只有已批准案件可以登记");
            requireVersion(row,version);
            BigDecimal claim=CaseRows.bd(row.get("claim"));
            BigDecimal allocated=CaseRows.bd(db.queryForObject("""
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

    /** 取消：本地先释放占用并转 RELEASE_PENDING，再调 audit release；失败留在本地重试，不假装成功。 */
    public void cancel(TenantContext tenant,UUID id,long version,String reason){
        requireRole(tenant,"LOGISTICS","REVIEWER","OWNER","ADMIN");
        String cleanReason=text(reason,400,"请填写取消原因");
        var claimKeys=transactions.write(tenant,()->{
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
            var keys=db.queryForList("""
                select claim_key from claim_binding where space=? and case_id=? and state in ('PENDING_BIND','BOUND')
                """,String.class,tenant.tenant(),id);
            for(String claimKey:keys)bindings.markReleasePending(tenant,claimKey,"案件取消");
            event(tenant,"CASE_CANCELLED",id.toString(),Map.of("reason",cleanReason,"version",version+1));
            return keys;
        });
        for(String claimKey:claimKeys)releaseQuietly(tenant,claimKey,"案件取消");
    }

    private void releaseQuietly(TenantContext tenant,String claimKey,String reason){
        try{
            audit.release(tenant,claimKey,reason);
            bindings.markReleased(tenant,claimKey);
        }catch(DisputeApiException failure){
            // 保留 RELEASE_PENDING：准入不回滚为可用额度，后台重试直到 audit 明确释放。
        }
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
                if(reference.equals(p.get("reference"))&&accepted.compareTo(CaseRows.bd(p.get("accepted")))==0
                    &&note.equals(p.get("reason")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("已存在最终回执，不能改写");
            }
            if(!Set.of("REGISTERED","DISPUTE_SENT").contains(row.get("status")))
                throw new IllegalArgumentException("只有已登记案件可以记录最终回执");
            BigDecimal claim=CaseRows.bd(row.get("claim"));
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
            BigDecimal accepted=CaseRows.bd(decision.getFirst().get("accepted"));
            var prior=db.queryForList("select case_id,amount,reversal_of,note from refund_entry where space=? and reference=?",
                tenant.tenant(),reference);
            if(!prior.isEmpty()){
                var p=prior.getFirst();
                if(id.equals(p.get("case_id"))&&p.get("reversal_of")==null
                    &&amount.compareTo(CaseRows.bd(p.get("amount")))==0&&note.equals(p.get("note")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            BigDecimal paid=paid(tenant,id);
            if(paid.add(amount).compareTo(accepted)>0)
                throw new IllegalArgumentException("本次到账超过认可金额的待核销余额");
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
                if(id.equals(p.get("case_id"))&&entryId.equals(p.get("reversal_of"))
                    &&amount.negate().compareTo(CaseRows.bd(p.get("amount")))==0&&note.equals(p.get("note")))
                    return Map.of("duplicate",true);
                throw new ConcurrentModificationException("流水已使用，不能分配两次");
            }
            var entries=db.queryForList("select id,amount from refund_entry where space=? and case_id=? and id=? for update",
                tenant.tenant(),id,entryId);
            if(entries.isEmpty())throw DisputeApiException.notFound("原到账流水不存在");
            var entry=entries.getFirst();
            BigDecimal original=CaseRows.bd(entry.get("amount"));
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
            if(!"IN_PROGRESS".equals(row.get("status")))
                throw new IllegalArgumentException("只有处理中案件可以结案");
            requireVersion(row,version);
            var decision=db.queryForList("select accepted from carrier_decision where space=? and case_id=?",
                tenant.tenant(),id);
            if(decision.isEmpty())throw new IllegalArgumentException("没有最终回执不能结案");
            BigDecimal accepted=CaseRows.bd(decision.getFirst().get("accepted"));
            BigDecimal paid=paid(tenant,id);
            if(paid.compareTo(accepted)!=0)throw new IllegalArgumentException("净到账与认可金额不一致，不能结案");
            String cleanReason=reason==null?"":reason.strip();
            if(cleanReason.length()>400)throw new IllegalArgumentException("结案说明不能超过 400 字");
            if(accepted.signum()==0&&cleanReason.isBlank())
                throw new IllegalArgumentException("全部驳回的案件请填写结案原因");
            changed(db.update("""
                update dispute_case set status='CLOSED',closed_at=now(),close_reason=?,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='IN_PROGRESS'
                """,cleanReason,tenant.tenant(),id,version));
            event(tenant,"CASE_CLOSED",id.toString(),Map.of("accepted",accepted.toPlainString(),
                "paid",paid.toPlainString(),"reason",cleanReason,"version",version+1));
            return null;
        });
    }

    /** 详情页只读投影：按 批次+运单 取唯一案件（LEGACY 与 RELATION 共用），无记录返回 null。 */
    public Map<String,Object> caseRecord(TenantContext tenant,UUID run,String tracking){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("select * from dispute_case where space=? and run_id=? and tracking_id=?",
                tenant.tenant(),run,tracking);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }

    /** 详情页“是否已登记”：只看本库登记事实，不用事件或状态推断。 */
    public boolean prior(TenantContext tenant,UUID run,String tracking){
        return Boolean.TRUE.equals(transactions.read(tenant,()->db.queryForObject("""
            select exists(select 1 from claim_registration k
              join dispute_case c on c.space=k.space and c.id=k.case_id
              where k.space=? and c.run_id=? and c.tracking_id=?)
            """,Boolean.class,tenant.tenant(),run,tracking)));
    }

    /** 队列/工作台叠加所需的案件状态（按运单）：sent 只来自登记或已登记提交。 */
    public List<Map<String,Object>> runCases(TenantContext tenant,UUID run){
        return transactions.read(tenant,()->db.queryForList("""
            select c.tracking_id,c.version,c.status,
              (exists(select 1 from claim_registration k where k.space=c.space and k.case_id=c.id)
                or c.status='DISPUTE_SENT') as sent
            from dispute_case c where c.space=? and c.run_id=?
            """,tenant.tenant(),run));
    }

    /* ---------- helpers ---------- */

    /** 列表与计数共用同一谓词片段；用户输入只作参数，通配符已转义。 */
    private static String filterSql(CaseSearchQuery filter,List<Object> args){
        var sql=new StringBuilder();
        if(filter.status()!=null){sql.append(" and c.status=?");args.add(filter.status());}
        if(filter.source()!=null){sql.append(" and c.case_source=?");args.add(filter.source());}
        if(filter.tracking()!=null){
            sql.append(" and coalesce(c.tracking_snapshot,c.tracking_id) ilike ('%'||?||'%') escape '\\'");
            args.add(filter.tracking());
        }
        if(filter.title()!=null){sql.append(" and c.title ilike ('%'||?||'%') escape '\\'");args.add(filter.title());}
        if(filter.updatedFrom()!=null){
            sql.append(" and c.updated_at >= (?::date::timestamp at time zone 'UTC')");
            args.add(filter.updatedFrom());
        }
        if(filter.updatedTo()!=null){
            sql.append(" and c.updated_at < ((?::date + 1)::timestamp at time zone 'UTC')");
            args.add(filter.updatedTo());
        }
        return sql.toString();
    }

    private Map<String,Object> lockCase(TenantContext tenant,UUID id){
        var rows=db.queryForList(CASE_SQL+" where c.space=? and c.id=? for update of c",tenant.tenant(),id);
        if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
        return rows.getFirst();
    }
    private Map<String,Object> lockDifference(TenantContext tenant,UUID id){
        return db.queryForMap("select * from confirmed_difference where space=? and id=? for update",tenant.tenant(),id);
    }
    private UUID confirmedDifference(TenantContext tenant,UUID line,String obligation,UUID assessmentId,
            BigDecimal difference,String currency,String reason,JsonNode source,String snapshotHash){
        var rows=db.queryForList("""
            select id,currency,confirmed_amount from confirmed_difference
            where space=? and charge_line_id=? and obligation_key=? for update
            """,tenant.tenant(),line,obligation);
        if(!rows.isEmpty()){
            var row=rows.getFirst();
            if(!Objects.equals(currency,row.get("currency")))
                throw new IllegalArgumentException("确认差额币种与当前收费不一致");
            return (UUID)row.get("id");
        }
        int other=db.queryForObject("select count(*) from confirmed_difference where space=? and charge_line_id=?",
            Integer.class,tenant.tenant(),line);
        if(other>0)throw new IllegalArgumentException("该收费已按其他异常类别确认差额，同一笔金额不能重复建案");
        UUID id=UUID.randomUUID();
        db.update("""
            insert into confirmed_difference(id,space,charge_line_id,obligation_key,currency,confirmed_amount,version,
             reason,assessment_id,confirmed_by,charge_revision_id,charge_revision_no,fee_code,original_amount,
             statement_number,external_line_id,shipment_id,tracking_normalized,identity_status,source_version,
             snapshot_hash,origin)
            values(?,?,?,?,?,?,0,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'RUNTIME')
            """,id,tenant.tenant(),line,obligation,currency,difference,reason,assessmentId,tenant.actor(),
            uuidOrNull(source,"chargeRevisionId"),source.path("revision").isNumber()?source.path("revision").asInt():null,
            source.path("feeCode").asText(""),
            source.hasNonNull("originalAmount")?new BigDecimal(source.path("originalAmount").asText()):null,
            source.path("statementNumber").asText(""),source.path("externalLineId").asText(""),
            uuidOrNull(source,"shipmentId"),source.path("trackingNormalized").asText(""),
            source.path("identityStatus").asText(""),source.path("sourceVersion").asLong(),snapshotHash);
        return id;
    }
    private BigDecimal allocationLimit(TenantContext tenant,UUID line,UUID differenceId,UUID exclude){
        var difference=db.queryForMap("select confirmed_amount from confirmed_difference where space=? and id=?",
            tenant.tenant(),differenceId);
        BigDecimal differenceUsed=CaseRows.bd(db.queryForObject("""
            select coalesce(sum(amount),0) from case_allocation
            where space=? and difference_id=? and state in ('RESERVED','REGISTERED') and (?::uuid is null or id<>?::uuid)
            """,BigDecimal.class,tenant.tenant(),differenceId,exclude,exclude));
        BigDecimal lineConfirmed=CaseRows.bd(db.queryForObject("""
            select coalesce(sum(confirmed_amount),0) from confirmed_difference where space=? and charge_line_id=?
            """,BigDecimal.class,tenant.tenant(),line));
        BigDecimal lineUsed=CaseRows.bd(db.queryForObject("""
            select coalesce(sum(ca.amount),0) from case_allocation ca
            join confirmed_difference d on d.space=ca.space and d.id=ca.difference_id
            where ca.space=? and d.charge_line_id=? and ca.state in ('RESERVED','REGISTERED')
             and (?::uuid is null or ca.id<>?::uuid)
            """,BigDecimal.class,tenant.tenant(),line,exclude,exclude));
        BigDecimal perDifference=CaseRows.bd(difference.get("confirmed_amount")).subtract(differenceUsed);
        BigDecimal perLine=lineConfirmed.subtract(lineUsed);
        return (perDifference.compareTo(perLine)<0?perDifference:perLine).max(BigDecimal.ZERO);
    }
    private BigDecimal paid(TenantContext tenant,UUID id){
        return CaseRows.bd(db.queryForObject("select coalesce(sum(amount),0) from refund_entry where space=? and case_id=?",
            BigDecimal.class,tenant.tenant(),id));
    }
    private String status(TenantContext tenant,UUID id){
        var rows=db.queryForList("select status from dispute_case where space=? and id=?",String.class,tenant.tenant(),id);
        return rows.isEmpty()?null:rows.getFirst();
    }
    private static void requireRelation(Map<String,Object> row){
        if(!"RELATION".equals(row.get("case_source")))
            throw new IllegalArgumentException("旧案件沿用原审批入口，仅可在本页记录回执、到账与结案");
    }
    private static void requireVersion(Map<String,Object> row,long version){
        if(((Number)row.get("version")).longValue()!=version)
            throw new ConcurrentModificationException("案件已更新，请刷新后重试");
    }
    private static void changed(int rows){
        if(rows!=1)throw new ConcurrentModificationException("案件状态已变化，请刷新后重试");
    }
    private static void separate(TenantContext tenant,Map<String,Object> row){
        if(!tenant.organization())return;
        if(tenant.actor().equals(row.get("created_by"))||tenant.actor().equals(row.get("submitted_by")))
            throw new IllegalArgumentException("企业案件须由另一人复核，不能批准或退回自己经办的材料");
    }
    private static Map<String,Boolean> actions(TenantContext tenant,Map<String,Object> detail){
        boolean organization=tenant.organization();
        String role=tenant.role();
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
    private void event(TenantContext tenant,String action,String id,Object detail){
        db.update("insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id,Json.write(detail),tenant.tenant());
    }
    /** 来源证据摘要：规范化字段后 SHA-256，用于迁移对账与核查快照未被改写。 */
    static String snapshotHash(JsonNode source){
        String canonical=String.join("|",source.path("assessmentId").asText(""),source.path("chargeLineId").asText(""),
            source.path("sourceVersion").asText(""),source.path("chargeRevisionId").asText(""),
            source.path("revision").asText(""),source.path("feeCode").asText(""),
            source.path("originalAmount").asText(""),source.path("difference").asText(""),
            source.path("currency").asText(""),source.path("obligationKey").asText(""),
            source.path("trackingNormalized").asText(""));
        return com.example.freightaudit.dispute.security.IdentityDirectory.sha256(
            canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    static UUID uuid(JsonNode node,String field){
        String value=node.path(field).asText("");
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw DisputeApiException.validation("来源快照缺少有效的 "+field);}
    }
    static UUID uuidOrNull(JsonNode node,String field){
        String value=node.path(field).asText("");
        if(value.isBlank())return null;
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw DisputeApiException.validation("来源快照的 "+field+" 无效");}
    }
}
